package ru.mcs.mcpsql.users;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.mcs.indexer.db.Schema;
import ru.mcs.mcpsql.config.MultiUserProperties;
import ru.mcs.mcpsql.config.ServiceProperties;
import ru.mcs.mcpsql.workspace.WorkspaceService;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ExpiryJobTest {

    private static final Instant T0 = Instant.parse("2026-11-27T10:00:00Z");

    @TempDir
    Path tmp;

    private MultiUserProperties properties;
    private UserDb db;
    private KeyService keys;
    private UsageService usage;
    private WorkspaceService workspaces;
    private ExpiryJob job;

    @BeforeEach
    void setUp() throws IOException {
        properties = MultiUserProperties.of(true, 50, 5).withMinFreeDiskMb(0);
        ServiceProperties service = new ServiceProperties(tmp.resolve("data"), "r", "w", 8000, 3, 200, 50);
        db = new UserDb(tmp.resolve("data/system/user.db"));
        keys = new KeyService(db, properties);
        usage = new UsageService(db, properties);
        workspaces = new WorkspaceService(service, properties);
        job = new ExpiryJob(keys, workspaces, usage, properties);
    }

    /** Puts a database on disk without telling the usage service. */
    private void put(long owner, String name) throws Exception {
        Path file = tmp.resolve("up-" + System.nanoTime() + ".db");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + file); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE meta (scope TEXT NOT NULL, key TEXT NOT NULL, value TEXT, PRIMARY KEY (scope, key))");
            s.execute("INSERT INTO meta VALUES ('', 'schema_version', '" + Schema.VERSION + "')");
            s.execute("INSERT INTO meta VALUES ('', 'db_id', 'test-db')");
            s.execute("CREATE TABLE projects (slug TEXT)");
        }
        try (InputStream in = Files.newInputStream(file)) {
            workspaces.putDatabase(owner + "/" + name, in);
        }
    }

    private void upload(long owner, String name, Instant at) throws Exception {
        put(owner, name);
        usage.recordDatabase(owner, name, at);
    }

    @Test
    void everyWorkspaceGoesOnItsOwnScheduleWhateverTheKeys() throws Exception {
        IssuedKeys issued = keys.issue(1, TtlKind.D7, T0);
        long id = issued.userId();
        upload(id, "a", T0);
        upload(id, "b", T0.plus(Duration.ofHours(10)));

        assertThat(job.cleanup(T0.plus(Duration.ofHours(23)))).isZero();
        assertThat(workspaces.list(id)).containsExactly("a", "b");

        assertThat(job.cleanup(T0.plus(Duration.ofHours(25)))).isEqualTo(1);
        assertThat(workspaces.list(id)).containsExactly("b");
        assertThat(keys.authenticate(issued.readKey(), T0.plus(Duration.ofHours(25)))).isPresent();

        assertThat(job.cleanup(T0.plus(Duration.ofHours(35)))).isEqualTo(1);
        assertThat(workspaces.list(id)).isEmpty();
        assertThat(workspaces.ownersOnDisk()).isEmpty();
    }

    @Test
    void aNewFullUploadRestartsTheClock() throws Exception {
        long id = keys.issue(1, TtlKind.D7, T0).userId();
        upload(id, "a", T0);
        upload(id, "a", T0.plus(Duration.ofHours(20)));

        assertThat(job.cleanup(T0.plus(Duration.ofHours(25)))).isZero();
        assertThat(job.cleanup(T0.plus(Duration.ofHours(45)))).isEqualTo(1);
    }

    @Test
    void patchesDoNotRestartTheClock() throws Exception {
        long id = keys.issue(1, TtlKind.D7, T0).userId();
        upload(id, "a", T0);
        usage.recordPatch(id, 100, T0.plus(Duration.ofHours(20)));

        assertThat(usage.databaseUploadedAt(id, "a")).contains(T0);
        assertThat(job.cleanup(T0.plus(Duration.ofHours(25)))).isEqualTo(1);
    }

    @Test
    void aWorkspaceTheServerHasNotSeenGetsAFullPeriodFromTheFirstSighting() throws Exception {
        put(5, "a");

        assertThat(job.cleanup(T0)).isZero();
        assertThat(job.cleanup(T0.plus(Duration.ofHours(23)))).isZero();
        assertThat(job.cleanup(T0.plus(Duration.ofHours(25)))).isEqualTo(1);
    }

    @Test
    void theRetentionIsAServerSetting() throws Exception {
        ExpiryJob shortJob = new ExpiryJob(keys, workspaces, usage, properties.withDbRetentionHours(5));
        upload(7, "a", T0);

        assertThat(shortJob.cleanup(T0.plus(Duration.ofHours(4)))).isZero();
        assertThat(shortJob.cleanup(T0.plus(Duration.ofHours(5)))).isEqualTo(1);
    }

    @Test
    void deadKeysArePurgedButTheUserRecordStays() {
        keys.issue(1, TtlKind.H5, T0);
        Instant later = T0.plus(Duration.ofHours(6));
        assertThat(keys.usersWithoutActiveKeys(later)).hasSize(1);

        try {
            job.cleanup(later);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }

        assertThat(keys.usersWithoutActiveKeys(later)).isEmpty();
        assertThat(keys.stats(later).registered()).isEqualTo(1);
    }
}
