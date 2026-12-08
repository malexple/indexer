package ru.mcs.mcpsql.users;

import ru.mcs.mcpsql.config.MultiUserProperties;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Issues, checks, extends and revokes keys. Only SHA-256 hashes of the keys are stored. A read key can be extended
 * (same key, fresh lifetime); a write key is always replaced by a new one. The caller passes the current time,
 * which keeps expiry testable. Writes are serialised in this process; SQLite does the rest.
 */
public class KeyService {

    /** A freshly issued single key; the secrets are shown once and never stored. */
    public record IssuedKey(long userId, Scope scope, String key, String statsToken, TtlKind ttl, Instant expiresAt) {
        @Override
        public String toString() {
            return "IssuedKey[userId=" + userId + ", scope=" + scope + ", ttl=" + ttl.label()
                    + ", expiresAt=" + expiresAt + "]";
        }
    }

    public record ActiveKey(Scope scope, TtlKind ttl, Instant createdAt, Instant expiresAt) {
    }

    /** A read key that is about to run out and whose owner has not been told yet. */
    public record KeyNotice(long keyId, long tgId, TtlKind ttl, Instant expiresAt, String lang) {
    }

    private record Created(long userId, String readKey, String writeKey, String statsToken, Instant expiresAt) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserDb db;
    private final MultiUserProperties properties;

    public KeyService(UserDb db, MultiUserProperties properties) {
        this.db = db;
        this.properties = properties;
    }

    /** A read key and a write key with the same lifetime; replaces the user's active keys of both kinds. */
    public synchronized IssuedKeys issue(long tgId, TtlKind ttl, Instant now) {
        Created created = create(tgId, ttl, now, true, true);
        return new IssuedKeys(created.userId(), created.readKey(), created.writeKey(), created.statsToken(), ttl,
                created.expiresAt());
    }

    /** A new read key; replaces the user's active read key. */
    public synchronized IssuedKey issueRead(long tgId, TtlKind ttl, Instant now) {
        Created created = create(tgId, ttl, now, true, false);
        return new IssuedKey(created.userId(), Scope.READ, created.readKey(), created.statsToken(), ttl,
                created.expiresAt());
    }

    /** A new write key; replaces the user's active write key. */
    public synchronized IssuedKey issueWrite(long tgId, TtlKind ttl, Instant now) {
        Created created = create(tgId, ttl, now, false, true);
        return new IssuedKey(created.userId(), Scope.WRITE, created.writeKey(), null, ttl, created.expiresAt());
    }

    private synchronized Created create(long tgId, TtlKind ttl, Instant now, boolean read, boolean write) {
        long t = now.getEpochSecond();
        String day = day(now);
        try (Connection c = db.open()) {
            c.setAutoCommit(false);
            try {
                update(c, "INSERT OR IGNORE INTO users(tg_id, created_at) VALUES (?, ?)", tgId, t);
                long userId = longOf(c, "SELECT id FROM users WHERE tg_id = ?", tgId);
                if (longOf(c, "SELECT banned FROM users WHERE id = ?", userId) != 0) {
                    throw new QuotaException(QuotaException.Kind.BANNED, "this account is blocked");
                }
                long issuedToday = longOf(c,
                        "SELECT COALESCE(SUM(key_issues), 0) FROM usage_daily WHERE user_id = ? AND day = ?",
                        userId, day);
                if (issuedToday >= properties.keyIssuesPerDay()) {
                    throw new QuotaException(QuotaException.Kind.KEY_ISSUE_LIMIT,
                            "key issue limit reached for today (" + properties.keyIssuesPerDay() + ")");
                }
                boolean hasActive = longOf(c, "SELECT COUNT(*) FROM keys "
                        + "WHERE user_id = ? AND revoked_at IS NULL AND expires_at > ?", userId, t) > 0;
                if (!hasActive && activeUsers(c, t) >= properties.maxActiveUsers()) {
                    throw new QuotaException(QuotaException.Kind.CAPACITY,
                            "the server is full, please come back later");
                }
                long expires = t + ttl.duration().getSeconds();
                String readKey = null;
                String writeKey = null;
                String statsToken = null;
                if (read) {
                    update(c, "UPDATE keys SET revoked_at = ? WHERE user_id = ? AND scope = 'read' AND revoked_at IS NULL",
                            t, userId);
                    readKey = "mcp_r_" + token();
                    statsToken = "mcp_s_" + token();
                    update(c, "INSERT INTO keys(user_id, scope, ttl_kind, hash, stats_hash, created_at, expires_at) "
                                    + "VALUES (?, 'read', ?, ?, ?, ?, ?)",
                            userId, ttl.label(), sha256(readKey), sha256(statsToken), t, expires);
                }
                if (write) {
                    update(c, "UPDATE keys SET revoked_at = ? WHERE user_id = ? AND scope = 'write' AND revoked_at IS NULL",
                            t, userId);
                    writeKey = "mcp_w_" + token();
                    update(c, "INSERT INTO keys(user_id, scope, ttl_kind, hash, created_at, expires_at) "
                                    + "VALUES (?, 'write', ?, ?, ?, ?)",
                            userId, ttl.label(), sha256(writeKey), t, expires);
                }
                update(c, "INSERT INTO usage_daily(user_id, day, key_issues) VALUES (?, ?, 1) "
                        + "ON CONFLICT(user_id, day) DO UPDATE SET key_issues = key_issues + 1", userId, day);
                c.commit();
                return new Created(userId, readKey, writeKey, statsToken, Instant.ofEpochSecond(expires));
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot issue keys: " + e.getMessage(), e);
        }
    }

    /**
     * Gives the live read key of the user a fresh lifetime of its own length; the key stays the same. Empty when
     * the user has no live read key (unknown user, expired or revoked key).
     */
    public synchronized Optional<Instant> extendRead(long tgId, Instant now) {
        long t = now.getEpochSecond();
        try (Connection c = db.open()) {
            c.setAutoCommit(false);
            try {
                List<Long> users = longs(c, "SELECT id FROM users WHERE tg_id = ?", tgId);
                if (users.isEmpty()) {
                    c.rollback();
                    return Optional.empty();
                }
                long userId = users.get(0);
                if (longOf(c, "SELECT banned FROM users WHERE id = ?", userId) != 0) {
                    throw new QuotaException(QuotaException.Kind.BANNED, "this account is blocked");
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT id, ttl_kind FROM keys WHERE user_id = ? "
                        + "AND scope = 'read' AND revoked_at IS NULL AND expires_at > ? ORDER BY id DESC LIMIT 1")) {
                    ps.setLong(1, userId);
                    ps.setLong(2, t);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            return Optional.empty();
                        }
                        long keyId = rs.getLong(1);
                        long expires = t + TtlKind.parse(rs.getString(2)).duration().getSeconds();
                        update(c, "UPDATE keys SET expires_at = ?, notified_at = NULL WHERE id = ?", expires, keyId);
                        c.commit();
                        return Optional.of(Instant.ofEpochSecond(expires));
                    }
                }
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot extend the key: " + e.getMessage(), e);
        }
    }

    /** The owner and scope of a valid key; empty for unknown, expired, revoked or blocked keys. */
    public Optional<Principal> authenticate(String token, Instant now) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        byte[] hash = sha256(token.strip());
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement("SELECT k.id, k.user_id, k.scope "
                     + "FROM keys k JOIN users u ON u.id = k.user_id "
                     + "WHERE k.hash = ? AND k.revoked_at IS NULL AND k.expires_at > ? AND u.banned = 0")) {
            ps.setBytes(1, hash);
            ps.setLong(2, now.getEpochSecond());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Scope scope = "read".equals(rs.getString(3)) ? Scope.READ : Scope.WRITE;
                return Optional.of(new Principal(rs.getLong(2), scope, rs.getLong(1)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot check a key: " + e.getMessage(), e);
        }
    }

    /** The user behind a statistics link, while the read key it belongs to is alive. */
    public Optional<Long> userByStatsToken(String token, Instant now) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement("SELECT k.user_id FROM keys k "
                     + "JOIN users u ON u.id = k.user_id WHERE k.stats_hash = ? AND k.scope = 'read' "
                     + "AND k.revoked_at IS NULL AND k.expires_at > ? AND u.banned = 0")) {
            ps.setBytes(1, sha256(token.strip()));
            ps.setLong(2, now.getEpochSecond());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getLong(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot check a link: " + e.getMessage(), e);
        }
    }

    /**
     * Revokes every key of the user and gives back today's key issues, so a compromised user can start again.
     * Returns the user id so the caller can delete the user's databases.
     */
    public synchronized Optional<Long> reset(long tgId, Instant now) {
        long t = now.getEpochSecond();
        try (Connection c = db.open()) {
            c.setAutoCommit(false);
            try {
                List<Long> ids = longs(c, "SELECT id FROM users WHERE tg_id = ?", tgId);
                if (ids.isEmpty()) {
                    c.rollback();
                    return Optional.empty();
                }
                long userId = ids.get(0);
                update(c, "UPDATE keys SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL", t, userId);
                update(c, "UPDATE usage_daily SET key_issues = 0 WHERE user_id = ? AND day = ?", userId, day(now));
                c.commit();
                return Optional.of(userId);
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot reset: " + e.getMessage(), e);
        }
    }

    /** Users that had keys once and have no live key now; their key rows are due for deletion. */
    public List<Long> usersWithoutActiveKeys(Instant now) {
        try (Connection c = db.open()) {
            return longs(c, "SELECT u.id FROM users u "
                    + "WHERE EXISTS (SELECT 1 FROM keys k WHERE k.user_id = u.id) "
                    + "AND NOT EXISTS (SELECT 1 FROM keys k WHERE k.user_id = u.id "
                    + "AND k.revoked_at IS NULL AND k.expires_at > ?) ORDER BY u.id", now.getEpochSecond());
        } catch (SQLException e) {
            throw new IllegalStateException("cannot list users: " + e.getMessage(), e);
        }
    }

    /** Active read keys by lifetime (the map keeps its old name "pairs"). */
    public PublicStats stats(Instant now) {
        long t = now.getEpochSecond();
        try (Connection c = db.open()) {
            Map<String, Long> pairs = new LinkedHashMap<>();
            for (TtlKind kind : TtlKind.values()) {
                pairs.put(kind.label(), 0L);
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT ttl_kind, COUNT(*) FROM keys "
                    + "WHERE scope = 'read' AND revoked_at IS NULL AND expires_at > ? GROUP BY ttl_kind")) {
                ps.setLong(1, t);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        pairs.put(rs.getString(1), rs.getLong(2));
                    }
                }
            }
            return new PublicStats(longOf(c, "SELECT COUNT(*) FROM users"), activeUsers(c, t), pairs);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read statistics: " + e.getMessage(), e);
        }
    }

    public Optional<Long> userIdOf(long tgId) {
        try (Connection c = db.open()) {
            List<Long> ids = longs(c, "SELECT id FROM users WHERE tg_id = ?", tgId);
            return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
        } catch (SQLException e) {
            throw new IllegalStateException("cannot look up a user: " + e.getMessage(), e);
        }
    }

    /** The newest read key that is alive now, if any. */
    public Optional<ActivePair> activePair(long userId, Instant now) {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement("SELECT ttl_kind, created_at, expires_at FROM keys "
                     + "WHERE user_id = ? AND scope = 'read' AND revoked_at IS NULL AND expires_at > ? "
                     + "ORDER BY id DESC LIMIT 1")) {
            ps.setLong(1, userId);
            ps.setLong(2, now.getEpochSecond());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        ? Optional.of(new ActivePair(TtlKind.parse(rs.getString(1)),
                                Instant.ofEpochSecond(rs.getLong(2)), Instant.ofEpochSecond(rs.getLong(3))))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read the key: " + e.getMessage(), e);
        }
    }

    /** The newest live key of each kind. */
    public List<ActiveKey> activeKeys(long userId, Instant now) {
        List<ActiveKey> result = new ArrayList<>();
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement("SELECT scope, ttl_kind, created_at, expires_at FROM keys "
                     + "WHERE user_id = ? AND revoked_at IS NULL AND expires_at > ? ORDER BY id DESC")) {
            ps.setLong(1, userId);
            ps.setLong(2, now.getEpochSecond());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Scope scope = "read".equals(rs.getString(1)) ? Scope.READ : Scope.WRITE;
                    if (result.stream().noneMatch(k -> k.scope() == scope)) {
                        result.add(new ActiveKey(scope, TtlKind.parse(rs.getString(2)),
                                Instant.ofEpochSecond(rs.getLong(3)), Instant.ofEpochSecond(rs.getLong(4))));
                    }
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read the keys: " + e.getMessage(), e);
        }
    }

    public boolean hasActiveKeys(long userId, Instant now) {
        try (Connection c = db.open()) {
            return longOf(c, "SELECT COUNT(*) FROM keys WHERE user_id = ? "
                    + "AND revoked_at IS NULL AND expires_at > ?", userId, now.getEpochSecond()) > 0;
        } catch (SQLException e) {
            throw new IllegalStateException("cannot check keys: " + e.getMessage(), e);
        }
    }

    /** Deletes all key rows of a user who has no live key; the user row and the counters stay. */
    public synchronized int purgeKeys(long userId, Instant now) {
        try (Connection c = db.open()) {
            c.setAutoCommit(false);
            try {
                if (longOf(c, "SELECT COUNT(*) FROM keys WHERE user_id = ? "
                        + "AND revoked_at IS NULL AND expires_at > ?", userId, now.getEpochSecond()) > 0) {
                    c.rollback();
                    return 0;
                }
                int count = (int) longOf(c, "SELECT COUNT(*) FROM keys WHERE user_id = ?", userId);
                update(c, "DELETE FROM keys WHERE user_id = ?", userId);
                c.commit();
                return count;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot purge keys: " + e.getMessage(), e);
        }
    }

    /**
     * Read keys that are inside their reminder window (a week-long key: the last 24 hours, the others: the last
     * hour) and whose owner has not been reminded yet.
     */
    public List<KeyNotice> noticesDue(Instant now) {
        long t = now.getEpochSecond();
        List<KeyNotice> result = new ArrayList<>();
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement("SELECT k.id, u.tg_id, k.ttl_kind, k.expires_at, "
                     + "COALESCE(l.lang, 'en') FROM keys k JOIN users u ON u.id = k.user_id "
                     + "LEFT JOIN user_lang l ON l.tg_id = u.tg_id "
                     + "WHERE k.scope = 'read' AND k.revoked_at IS NULL AND k.notified_at IS NULL "
                     + "AND k.expires_at > ? AND u.banned = 0 ORDER BY k.expires_at")) {
            ps.setLong(1, t);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    TtlKind ttl = TtlKind.parse(rs.getString(3));
                    long expires = rs.getLong(4);
                    if (expires - t <= ttl.noticeLead().getSeconds()) {
                        result.add(new KeyNotice(rs.getLong(1), rs.getLong(2), ttl, Instant.ofEpochSecond(expires),
                                rs.getString(5)));
                    }
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException("cannot list reminders: " + e.getMessage(), e);
        }
    }

    public synchronized void markNoticed(List<Long> keyIds, Instant now) {
        try (Connection c = db.open()) {
            c.setAutoCommit(false);
            try {
                for (long id : keyIds) {
                    update(c, "UPDATE keys SET notified_at = ? WHERE id = ?", now.getEpochSecond(), id);
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot mark reminders: " + e.getMessage(), e);
        }
    }

    /** The language the user chose in the bot; empty means the default (English). */
    public Optional<String> language(long tgId) {
        try (Connection c = db.open();
             PreparedStatement ps = c.prepareStatement("SELECT lang FROM user_lang WHERE tg_id = ?")) {
            ps.setLong(1, tgId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read the language: " + e.getMessage(), e);
        }
    }

    public synchronized void setLanguage(long tgId, String lang) {
        if (!"en".equals(lang) && !"ru".equals(lang)) {
            throw new IllegalArgumentException("language must be en or ru");
        }
        try (Connection c = db.open()) {
            update(c, "INSERT INTO user_lang(tg_id, lang) VALUES (?, ?) "
                    + "ON CONFLICT(tg_id) DO UPDATE SET lang = excluded.lang", tgId, lang);
        } catch (SQLException e) {
            throw new IllegalStateException("cannot save the language: " + e.getMessage(), e);
        }
    }

    private static long activeUsers(Connection c, long t) throws SQLException {
        return longOf(c, "SELECT COUNT(DISTINCT user_id) FROM keys WHERE revoked_at IS NULL AND expires_at > ?", t);
    }

    private static String day(Instant now) {
        return LocalDate.ofInstant(now, ZoneOffset.UTC).toString();
    }

    private static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            ps.executeUpdate();
        }
    }

    private static long longOf(Connection c, String sql, Object... params) throws SQLException {
        List<Long> values = longs(c, sql, params);
        return values.isEmpty() ? 0 : values.get(0);
    }

    private static List<Long> longs(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            List<Long> values = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.add(rs.getLong(1));
                }
            }
            return values;
        }
    }

    private static void bind(PreparedStatement ps, Object[] params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }
}
