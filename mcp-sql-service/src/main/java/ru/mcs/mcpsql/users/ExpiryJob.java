package ru.mcs.mcpsql.users;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import ru.mcs.mcpsql.config.MultiUserProperties;
import ru.mcs.mcpsql.workspace.WorkspaceService;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * Deletes every workspace on its own schedule: a fixed time (mcpsql.multi.db-retention-hours, 24 by default) after
 * its last full upload, whatever the state of the keys. Patches and reads do not restart the clock. A workspace
 * the server has not seen yet gets a full period from the first time it is seen. Keys of users who have no live
 * key left are cleaned up as well; the user row with the Telegram id and the counters stays.
 */
public class ExpiryJob {

    private static final Logger LOG = LoggerFactory.getLogger(ExpiryJob.class);

    private final KeyService keys;
    private final WorkspaceService workspaces;
    private final UsageService usage;
    private final MultiUserProperties properties;

    public ExpiryJob(KeyService keys, WorkspaceService workspaces, UsageService usage, MultiUserProperties properties) {
        this.keys = keys;
        this.workspaces = workspaces;
        this.usage = usage;
        this.properties = properties;
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 60_000)
    public void run() {
        try {
            int deleted = cleanup(Instant.now());
            if (deleted > 0) {
                LOG.info("workspaces past their retention deleted: {}", deleted);
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("cleanup failed: {}", e.getMessage());
        }
    }

    /** Returns the number of databases deleted. */
    public int cleanup(Instant now) throws IOException {
        Duration keep = Duration.ofHours(properties.dbRetentionHours());
        int deleted = 0;
        for (long owner : workspaces.ownersOnDisk()) {
            for (String name : workspaces.list(owner)) {
                Optional<Instant> uploaded = usage.databaseUploadedAt(owner, name);
                if (uploaded.isEmpty()) {
                    usage.trackDatabase(owner, name, now);
                    continue;
                }
                if (!uploaded.get().plus(keep).isAfter(now)) {
                    try {
                        workspaces.delete(owner + "/" + name);
                        deleted++;
                    } catch (NoSuchElementException e) {
                        // already gone
                    }
                    usage.forgetDatabase(owner, name);
                }
            }
            workspaces.removeUserDirIfEmpty(owner);
        }
        for (long userId : keys.usersWithoutActiveKeys(now)) {
            keys.purgeKeys(userId, now);
        }
        return deleted;
    }
}
