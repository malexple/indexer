package ru.mcs.mcpsql.bot;

import java.util.List;

public interface ServiceClient {

    record IssuedKeys(String readKey, String writeKey, String statsToken, String ttl, String expiresAt) {
    }

    record ResetResult(boolean reset, int deletedFiles) {
    }

    record WorkspaceView(String name, long seq, List<String> projects, long bytes) {
    }

    record Usage(long uploads, long patches, long writeBytes, long requests, long keyIssues) {
    }

    record Limits(long uploadsPerDay, long writeBytesPerDay, long patchIntervalSeconds, long requestsPerDay,
                  long keyIssuesPerDay, long maxWorkspaces, long maxDbBytes) {
    }

    record Me(boolean registered, boolean active, String ttl, String expiresAt, List<WorkspaceView> workspaces,
              Usage usage, Limits limits) {
    }

    record Stats(long registered, long activeUsers, long pairs5h, long pairs1d, long pairs7d) {
    }

    IssuedKeys issueKeys(long tgId, String ttl) throws ServiceException;

    ResetResult reset(long tgId) throws ServiceException;

    Me me(long tgId) throws ServiceException;

    Stats stats() throws ServiceException;

    // ---- separate read and write keys, reminders, language, deleting one database ----

    record IssuedKey(String key, String ttl, String expiresAt) {
    }

    record KeyView(String ttl, String expiresAt) {
    }

    record WorkspaceItem(String name, long seq, List<String> projects, long bytes, String deleteAt) {
    }

    record Account(boolean registered, KeyView read, KeyView write, int retentionHours,
                   List<WorkspaceItem> workspaces, Usage usage, Limits limits) {
    }

    record Notice(long keyId, long tgId, String ttl, String expiresAt, String lang) {
    }

    /** scope is "read" or "write". */
    default IssuedKey issueKey(long tgId, String scope, String ttl) throws ServiceException {
        throw new UnsupportedOperationException("issueKey");
    }

    /** Extends the live read key; returns the new expiry. */
    default String extendRead(long tgId) throws ServiceException {
        throw new UnsupportedOperationException("extendRead");
    }

    default Account account(long tgId) throws ServiceException {
        throw new UnsupportedOperationException("account");
    }

    default List<Notice> notices() throws ServiceException {
        throw new UnsupportedOperationException("notices");
    }

    default void acknowledge(List<Long> keyIds) throws ServiceException {
        throw new UnsupportedOperationException("acknowledge");
    }

    default String language(long tgId) throws ServiceException {
        throw new UnsupportedOperationException("language");
    }

    default void setLanguage(long tgId, String lang) throws ServiceException {
        throw new UnsupportedOperationException("setLanguage");
    }

    default void deleteWorkspace(long tgId, String name) throws ServiceException {
        throw new UnsupportedOperationException("deleteWorkspace");
    }
}
