package ru.mcs.mcpsql.bot;

import java.util.List;

public interface ServiceClient {

    record ResetResult(boolean reset, int deletedFiles) {
    }

    record Usage(long uploads, long patches, long writeBytes, long requests, long keyIssues) {
    }

    record Limits(long uploadsPerDay, long writeBytesPerDay, long patchIntervalSeconds, long requestsPerDay,
                  long keyIssuesPerDay, long maxWorkspaces, long maxDbBytes) {
    }

    record Stats(long registered, long activeUsers, long pairs5h, long pairs1d, long pairs7d) {
    }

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
    IssuedKey issueKey(long tgId, String scope, String ttl) throws ServiceException;

    /** Extends the live read key; returns the new expiry. */
    String extendRead(long tgId) throws ServiceException;

    Account account(long tgId) throws ServiceException;

    List<Notice> notices() throws ServiceException;

    void acknowledge(List<Long> keyIds) throws ServiceException;

    String language(long tgId) throws ServiceException;

    void setLanguage(long tgId, String lang) throws ServiceException;

    void deleteWorkspace(long tgId, String name) throws ServiceException;

    ResetResult reset(long tgId) throws ServiceException;

    Stats stats() throws ServiceException;
}