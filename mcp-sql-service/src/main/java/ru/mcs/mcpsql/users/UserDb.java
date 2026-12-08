package ru.mcs.mcpsql.users;

import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * The small SQLite file with users, keys, upload dates and daily counters. Times are epoch seconds.
 * Version 3 replaced the key pairs by one row per key and added the upload dates and the bot language.
 */
public final class UserDb {

    static final int VERSION = 3;

    private static final List<String> SCHEMA = List.of(
            "CREATE TABLE IF NOT EXISTS users ("
                    + "id INTEGER PRIMARY KEY, "
                    + "tg_id INTEGER NOT NULL UNIQUE, "
                    + "created_at INTEGER NOT NULL, "
                    + "banned INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS keys ("
                    + "id INTEGER PRIMARY KEY, "
                    + "user_id INTEGER NOT NULL REFERENCES users(id), "
                    + "scope TEXT NOT NULL CHECK (scope IN ('read','write')), "
                    + "ttl_kind TEXT NOT NULL CHECK (ttl_kind IN ('5h','1d','7d')), "
                    + "hash BLOB NOT NULL UNIQUE, "
                    + "stats_hash BLOB UNIQUE, "
                    + "created_at INTEGER NOT NULL, "
                    + "expires_at INTEGER NOT NULL, "
                    + "revoked_at INTEGER, "
                    + "notified_at INTEGER)",
            "CREATE INDEX IF NOT EXISTS keys_user ON keys(user_id, scope, expires_at)",
            "CREATE TABLE IF NOT EXISTS usage_daily ("
                    + "user_id INTEGER NOT NULL REFERENCES users(id), "
                    + "day TEXT NOT NULL, "
                    + "uploads INTEGER NOT NULL DEFAULT 0, "
                    + "upload_bytes INTEGER NOT NULL DEFAULT 0, "
                    + "patches INTEGER NOT NULL DEFAULT 0, "
                    + "requests INTEGER NOT NULL DEFAULT 0, "
                    + "response_bytes INTEGER NOT NULL DEFAULT 0, "
                    + "key_issues INTEGER NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (user_id, day))",
            "CREATE TABLE IF NOT EXISTS user_state ("
                    + "user_id INTEGER PRIMARY KEY REFERENCES users(id), "
                    + "last_patch_at INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS db_uploads ("
                    + "user_id INTEGER NOT NULL, "
                    + "name TEXT NOT NULL, "
                    + "uploaded_at INTEGER NOT NULL, "
                    + "PRIMARY KEY (user_id, name))",
            "CREATE TABLE IF NOT EXISTS user_lang ("
                    + "tg_id INTEGER PRIMARY KEY, "
                    + "lang TEXT NOT NULL)");

    private final String url;

    public UserDb(Path file) throws IOException {
        Path absolute = file.toAbsolutePath().normalize();
        Files.createDirectories(absolute.getParent());
        this.url = "jdbc:sqlite:" + absolute;
        try (Connection c = open(); Statement s = c.createStatement()) {
            int version = 0;
            try (ResultSet rs = s.executeQuery("PRAGMA user_version")) {
                if (rs.next()) {
                    version = rs.getInt(1);
                }
            }
            c.setAutoCommit(false);
            try {
                for (String ddl : SCHEMA) {
                    s.execute(ddl);
                }
                if (version < VERSION) {
                    migrate(s);
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
            c.setAutoCommit(true);
            s.execute("PRAGMA user_version = " + VERSION);
        } catch (SQLException e) {
            throw new IOException("cannot open " + absolute + ": " + e.getMessage(), e);
        }
    }

    /** Version 2 had one row per pair of keys; each pair becomes a read key and a write key. */
    private static void migrate(Statement s) throws SQLException {
        boolean hasPairs;
        try (ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'key_pairs'")) {
            hasPairs = rs.next() && rs.getInt(1) > 0;
        }
        if (!hasPairs) {
            return;
        }
        s.execute("INSERT INTO keys(user_id, scope, ttl_kind, hash, stats_hash, created_at, expires_at, revoked_at) "
                + "SELECT user_id, 'read', ttl_kind, read_hash, stats_hash, created_at, expires_at, revoked_at FROM key_pairs");
        s.execute("INSERT INTO keys(user_id, scope, ttl_kind, hash, stats_hash, created_at, expires_at, revoked_at) "
                + "SELECT user_id, 'write', ttl_kind, write_hash, NULL, created_at, expires_at, revoked_at FROM key_pairs");
        s.execute("DROP TABLE key_pairs");
        s.execute("INSERT OR IGNORE INTO user_lang(tg_id, lang) SELECT tg_id, 'ru' FROM users");
    }

    public Connection open() throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
        config.setBusyTimeout(5000);
        config.enforceForeignKeys(true);
        return config.createConnection(url);
    }
}
