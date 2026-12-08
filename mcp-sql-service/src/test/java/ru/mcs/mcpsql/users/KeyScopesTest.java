package ru.mcs.mcpsql.users;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.mcs.mcpsql.config.MultiUserProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeyScopesTest {

    private static final Instant T0 = Instant.parse("2026-11-27T10:00:00Z");

    @TempDir
    Path tmp;

    private UserDb db;
    private KeyService keys;

    @BeforeEach
    void setUp() throws IOException {
        db = new UserDb(tmp.resolve("system/user.db"));
        keys = new KeyService(db, MultiUserProperties.of(true, 50, 5));
    }

    private static byte[] sha256(String value) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void readAndWriteKeysAreIssuedSeparatelyWithTheirOwnLifetimes() {
        KeyService.IssuedKey read = keys.issueRead(1, TtlKind.D7, T0);
        KeyService.IssuedKey write = keys.issueWrite(1, TtlKind.H5, T0);

        assertThat(read.expiresAt()).isEqualTo(T0.plus(Duration.ofDays(7)));
        assertThat(write.expiresAt()).isEqualTo(T0.plus(Duration.ofHours(5)));
        assertThat(keys.authenticate(read.key(), T0).orElseThrow().scope()).isEqualTo(Scope.READ);
        assertThat(keys.authenticate(write.key(), T0).orElseThrow().scope()).isEqualTo(Scope.WRITE);

        Instant later = T0.plus(Duration.ofHours(6));
        assertThat(keys.authenticate(write.key(), later)).isEmpty();
        assertThat(keys.authenticate(read.key(), later)).isPresent();
        assertThat(keys.activeKeys(read.userId(), later)).extracting(KeyService.ActiveKey::scope)
                .containsExactly(Scope.READ);
        assertThat(read.toString()).doesNotContain(read.key());
    }

    @Test
    void aNewKeyOfOneKindLeavesTheOtherAlone() {
        KeyService.IssuedKey firstRead = keys.issueRead(1, TtlKind.D1, T0);
        KeyService.IssuedKey write = keys.issueWrite(1, TtlKind.D1, T0);
        KeyService.IssuedKey secondRead = keys.issueRead(1, TtlKind.D1, T0.plusSeconds(1));

        Instant later = T0.plusSeconds(2);
        assertThat(keys.authenticate(firstRead.key(), later)).isEmpty();
        assertThat(keys.authenticate(secondRead.key(), later)).isPresent();
        assertThat(keys.authenticate(write.key(), later)).isPresent();
    }

    @Test
    void extendingKeepsTheKeyAndRestartsItsLifetimeWithoutCostingAnIssue() {
        KeyService one = new KeyService(db, MultiUserProperties.of(true, 50, 1));
        KeyService.IssuedKey read = one.issueRead(1, TtlKind.D1, T0);
        Instant later = T0.plus(Duration.ofHours(10));

        assertThat(one.extendRead(1, later)).contains(later.plus(Duration.ofDays(1)));
        assertThat(one.authenticate(read.key(), T0.plus(Duration.ofHours(30)))).isPresent();
        assertThat(one.authenticate(read.key(), later.plus(Duration.ofDays(1)))).isEmpty();
        assertThatThrownBy(() -> one.issueRead(1, TtlKind.D1, later)).isInstanceOf(QuotaException.class);
    }

    @Test
    void anExpiredOrUnknownKeyCannotBeExtended() {
        assertThat(keys.extendRead(999, T0)).isEmpty();
        keys.issueRead(1, TtlKind.H5, T0);

        assertThat(keys.extendRead(1, T0.plus(Duration.ofHours(6)))).isEmpty();
    }

    @Test
    void remindersComeOnceInsideTheirWindowAndAnExtensionRearmsThem() {
        keys.issueRead(1, TtlKind.D7, T0);
        keys.issueRead(2, TtlKind.H5, T0);

        assertThat(keys.noticesDue(T0.plus(Duration.ofHours(3)))).isEmpty();

        Instant fourHours = T0.plus(Duration.ofHours(4));
        List<KeyService.KeyNotice> short5 = keys.noticesDue(fourHours);
        assertThat(short5).extracting(KeyService.KeyNotice::tgId).containsExactly(2L);
        assertThat(short5.get(0).lang()).isEqualTo("en");
        keys.markNoticed(short5.stream().map(KeyService.KeyNotice::keyId).toList(), fourHours);
        assertThat(keys.noticesDue(fourHours)).isEmpty();

        Instant sixDays = T0.plus(Duration.ofDays(6));
        List<KeyService.KeyNotice> week = keys.noticesDue(sixDays);
        assertThat(week).extracting(KeyService.KeyNotice::tgId).containsExactly(1L);
        keys.markNoticed(week.stream().map(KeyService.KeyNotice::keyId).toList(), sixDays);
        assertThat(keys.noticesDue(sixDays)).isEmpty();

        keys.extendRead(1, sixDays);
        assertThat(keys.noticesDue(sixDays.plus(Duration.ofDays(6)))).extracting(KeyService.KeyNotice::tgId)
                .containsExactly(1L);
    }

    @Test
    void theLanguageIsOptionalAndReachesTheReminders() {
        assertThat(keys.language(5)).isEmpty();
        keys.setLanguage(5, "ru");
        assertThat(keys.language(5)).contains("ru");
        assertThatThrownBy(() -> keys.setLanguage(5, "de")).isInstanceOf(IllegalArgumentException.class);

        keys.issueRead(5, TtlKind.H5, T0);
        assertThat(keys.noticesDue(T0.plus(Duration.ofHours(4))).get(0).lang()).isEqualTo("ru");
    }

    @Test
    void aVersion2DatabaseIsMigrated() throws Exception {
        Path file = tmp.resolve("old/user.db");
        Files.createDirectories(file.getParent());
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE users (id INTEGER PRIMARY KEY, tg_id INTEGER NOT NULL UNIQUE, "
                    + "created_at INTEGER NOT NULL, banned INTEGER NOT NULL DEFAULT 0)");
            s.execute("CREATE TABLE key_pairs (id INTEGER PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id), "
                    + "ttl_kind TEXT NOT NULL, read_hash BLOB NOT NULL UNIQUE, write_hash BLOB NOT NULL UNIQUE, "
                    + "stats_hash BLOB NOT NULL UNIQUE, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, "
                    + "revoked_at INTEGER)");
            s.execute("INSERT INTO users(id, tg_id, created_at) VALUES (1, 77, 1000)");
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO key_pairs(user_id, ttl_kind, read_hash, "
                    + "write_hash, stats_hash, created_at, expires_at) VALUES (1, '1d', ?, ?, ?, ?, ?)")) {
                ps.setBytes(1, sha256("mcp_r_old"));
                ps.setBytes(2, sha256("mcp_w_old"));
                ps.setBytes(3, sha256("mcp_s_old"));
                ps.setLong(4, T0.getEpochSecond());
                ps.setLong(5, T0.plus(Duration.ofDays(1)).getEpochSecond());
                ps.executeUpdate();
            }
            s.execute("PRAGMA user_version = 2");
        }

        UserDb migrated = new UserDb(file);
        KeyService old = new KeyService(migrated, MultiUserProperties.of(true, 50, 5));

        assertThat(old.authenticate("mcp_r_old", T0).orElseThrow().scope()).isEqualTo(Scope.READ);
        assertThat(old.authenticate("mcp_w_old", T0).orElseThrow().scope()).isEqualTo(Scope.WRITE);
        assertThat(old.userByStatsToken("mcp_s_old", T0)).isPresent();
        assertThat(old.language(77)).contains("ru");
        assertThat(old.activePair(1, T0).orElseThrow().ttl()).isEqualTo(TtlKind.D1);
        try (Connection c = migrated.open(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name = 'key_pairs'")) {
            rs.next();
            assertThat(rs.getInt(1)).isZero();
        }

        UserDb again = new UserDb(file);
        try (Connection c = again.open(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM keys")) {
            rs.next();
            assertThat(rs.getInt(1)).isEqualTo(2);
        }
    }
}
