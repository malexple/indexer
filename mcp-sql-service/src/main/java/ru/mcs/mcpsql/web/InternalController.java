package ru.mcs.mcpsql.web;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.mcs.mcpsql.users.IssuedKeys;
import ru.mcs.mcpsql.users.KeyService;
import ru.mcs.mcpsql.users.PublicStats;
import ru.mcs.mcpsql.users.QuotaException;
import ru.mcs.mcpsql.users.Scope;
import ru.mcs.mcpsql.users.TtlKind;
import ru.mcs.mcpsql.users.UsageService;
import ru.mcs.mcpsql.workspace.WorkspaceInfo;
import ru.mcs.mcpsql.workspace.WorkspaceService;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.function.Supplier;

/** For the Telegram bot only: needs the X-Internal-Key header and is never routed from the internet. */
@RestController
@ConditionalOnProperty(name = "mcpsql.multi.enabled", havingValue = "true")
public class InternalController {

    public record IssueRequest(long tgId, String ttl) {
    }

    public record ResetRequest(long tgId) {
    }

    public record AckRequest(List<Long> keyIds) {
    }

    public record LangRequest(long tgId, String lang) {
    }

    public record DeleteRequest(long tgId, String name) {
    }

    private final KeyService keys;
    private final WorkspaceService workspaces;
    private final UsageService usage;

    public InternalController(KeyService keys, WorkspaceService workspaces, UsageService usage) {
        this.keys = keys;
        this.workspaces = workspaces;
        this.usage = usage;
    }

    /** A read key and a write key with the same lifetime (the original call, kept for older bots). */
    @PostMapping("/internal/keys")
    public ResponseEntity<Map<String, Object>> issue(@RequestBody IssueRequest request) {
        try {
            IssuedKeys issued = keys.issue(request.tgId(), TtlKind.parse(request.ttl()), Instant.now());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("readKey", issued.readKey());
            body.put("writeKey", issued.writeKey());
            body.put("ttl", issued.ttl().label());
            body.put("expiresAt", issued.expiresAt().toString());
            return ResponseEntity.ok(body);
        } catch (QuotaException e) {
            return refused(e);
        }
    }

    @PostMapping("/internal/keys/read")
    public ResponseEntity<Map<String, Object>> issueRead(@RequestBody IssueRequest request) {
        return single(() -> keys.issueRead(request.tgId(), TtlKind.parse(request.ttl()), Instant.now()));
    }

    @PostMapping("/internal/keys/write")
    public ResponseEntity<Map<String, Object>> issueWrite(@RequestBody IssueRequest request) {
        return single(() -> keys.issueWrite(request.tgId(), TtlKind.parse(request.ttl()), Instant.now()));
    }

    /** Gives the live read key a fresh lifetime; the key stays the same. */
    @PostMapping("/internal/keys/extend")
    public ResponseEntity<Map<String, Object>> extend(@RequestBody ResetRequest request) {
        try {
            Optional<Instant> expires = keys.extendRead(request.tgId(), Instant.now());
            if (expires.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("code", "NO_ACTIVE_KEY", "error", "no active read key, issue a new one"));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("extended", true);
            body.put("expiresAt", expires.get().toString());
            return ResponseEntity.ok(body);
        } catch (QuotaException e) {
            return refused(e);
        }
    }

    @PostMapping("/internal/reset")
    public Map<String, Object> reset(@RequestBody ResetRequest request) throws IOException {
        Optional<Long> userId = keys.reset(request.tgId(), Instant.now());
        if (userId.isEmpty()) {
            return Map.of("reset", false);
        }
        int deleted = workspaces.deleteAllOf(userId.get());
        return Map.of("reset", true, "deletedFiles", deleted);
    }

    /** What the bot shows in "My data": the live keys, the user's databases and today's counters. */
    @GetMapping("/internal/me")
    public Map<String, Object> me(@RequestParam("tgId") long tgId) throws IOException {
        Instant now = Instant.now();
        Map<String, Object> body = new LinkedHashMap<>();
        Optional<Long> user = keys.userIdOf(tgId);
        body.put("registered", user.isPresent());
        if (user.isEmpty()) {
            return body;
        }
        long userId = user.get();
        List<KeyService.ActiveKey> alive = keys.activeKeys(userId, now);
        body.put("active", !alive.isEmpty());
        for (KeyService.ActiveKey key : alive) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("ttl", key.ttl().label());
            item.put("expiresAt", key.expiresAt().toString());
            if (key.scope() == Scope.READ) {
                body.put("read", item);
                body.put("ttl", key.ttl().label());
                body.put("expiresAt", key.expiresAt().toString());
            } else {
                body.put("write", item);
            }
        }
        body.put("retentionHours", usage.retentionHours());
        List<Map<String, Object>> list = new ArrayList<>();
        for (String name : workspaces.list(userId)) {
            String key = userId + "/" + name;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            try {
                WorkspaceInfo info = workspaces.info(key);
                item.put("seq", info.seq());
                item.put("projects", info.projects());
            } catch (SQLException | RuntimeException e) {
                item.put("seq", -1);
                item.put("projects", List.of());
            }
            item.put("bytes", workspaces.sizeBytes(key));
            usage.databaseUploadedAt(userId, name).ifPresent(at ->
                    item.put("deleteAt", at.plus(Duration.ofHours(usage.retentionHours())).toString()));
            list.add(item);
        }
        body.put("workspaces", list);
        body.put("usage", usage.today(userId, now));
        body.put("limits", usage.limits());
        return body;
    }

    @GetMapping("/internal/stats")
    public PublicStats stats() {
        return keys.stats(Instant.now());
    }

    /** Read keys that are about to run out and whose owners have not been told yet. */
    @GetMapping("/internal/notices")
    public Map<String, Object> notices() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (KeyService.KeyNotice notice : keys.noticesDue(Instant.now())) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("keyId", notice.keyId());
            item.put("tgId", notice.tgId());
            item.put("ttl", notice.ttl().label());
            item.put("expiresAt", notice.expiresAt().toString());
            item.put("lang", notice.lang());
            list.add(item);
        }
        return Map.of("notices", list);
    }

    @PostMapping("/internal/notices/ack")
    public Map<String, Object> ack(@RequestBody AckRequest request) {
        List<Long> ids = request.keyIds() == null ? List.of() : request.keyIds();
        keys.markNoticed(ids, Instant.now());
        return Map.of("acked", ids.size());
    }

    @GetMapping("/internal/lang")
    public Map<String, Object> lang(@RequestParam("tgId") long tgId) {
        Optional<String> lang = keys.language(tgId);
        return Map.of("lang", lang.orElse("en"), "chosen", lang.isPresent());
    }

    @PostMapping("/internal/lang")
    public Map<String, Object> setLang(@RequestBody LangRequest request) {
        keys.setLanguage(request.tgId(), request.lang());
        return Map.of("lang", request.lang());
    }

    /** Deletes one workspace of the user at the user's request. */
    @PostMapping("/internal/workspaces/delete")
    public ResponseEntity<Map<String, Object>> deleteWorkspace(@RequestBody DeleteRequest request) throws IOException {
        Optional<Long> user = keys.userIdOf(request.tgId());
        if (user.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("code", "NOT_FOUND", "error", "no such workspace"));
        }
        workspaces.delete(user.get() + "/" + request.name());
        usage.forgetDatabase(user.get(), request.name());
        return ResponseEntity.ok(Map.of("deleted", true, "name", request.name()));
    }

    private ResponseEntity<Map<String, Object>> single(Supplier<KeyService.IssuedKey> issue) {
        try {
            KeyService.IssuedKey issued = issue.get();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("key", issued.key());
            body.put("ttl", issued.ttl().label());
            body.put("expiresAt", issued.expiresAt().toString());
            return ResponseEntity.ok(body);
        } catch (QuotaException e) {
            return refused(e);
        }
    }

    private static ResponseEntity<Map<String, Object>> refused(QuotaException e) {
        HttpStatus status = switch (e.kind()) {
            case KEY_ISSUE_LIMIT -> HttpStatus.TOO_MANY_REQUESTS;
            case CAPACITY -> HttpStatus.SERVICE_UNAVAILABLE;
            case BANNED -> HttpStatus.FORBIDDEN;
            default -> HttpStatus.TOO_MANY_REQUESTS;
        };
        return ResponseEntity.status(status).body(Map.of("code", e.kind().name(), "error", e.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("code", "NOT_FOUND", "error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Map<String, String>> failure(IOException e) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
