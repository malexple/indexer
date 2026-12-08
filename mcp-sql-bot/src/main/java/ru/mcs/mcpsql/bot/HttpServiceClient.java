package ru.mcs.mcpsql.bot;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Calls /internal/** of mcp-sql-service with the internal key. */
@Component
public class HttpServiceClient implements ServiceClient {

    private final HttpClient http;
    private final JsonMapper json;
    private final String base;
    private final String internalKey;

    public HttpServiceClient(BotProperties properties, JsonMapper json, HttpClient http) {
        this.http = http;
        this.json = json;
        String url = properties.serviceUrl();
        this.base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.internalKey = properties.internalKey();
    }

    @Override
    public IssuedKeys issueKeys(long tgId, String ttl) throws ServiceException {
        ObjectNode body = json.createObjectNode();
        body.put("tgId", tgId);
        body.put("ttl", ttl);
        JsonNode r = send("POST", "/internal/keys", body);
        return new IssuedKeys(str(r.path("readKey")), str(r.path("writeKey")), str(r.path("statsToken")),
                str(r.path("ttl")), str(r.path("expiresAt")));
    }

    @Override
    public ResetResult reset(long tgId) throws ServiceException {
        ObjectNode body = json.createObjectNode();
        body.put("tgId", tgId);
        JsonNode r = send("POST", "/internal/reset", body);
        return new ResetResult(r.path("reset").asBoolean(), r.path("deletedFiles").intValue());
    }

    @Override
    public Me me(long tgId) throws ServiceException {
        JsonNode r = send("GET", "/internal/me?tgId=" + tgId, null);
        List<WorkspaceView> workspaces = new ArrayList<>();
        for (JsonNode w : r.path("workspaces")) {
            List<String> projects = new ArrayList<>();
            for (JsonNode p : w.path("projects")) {
                projects.add(str(p));
            }
            workspaces.add(new WorkspaceView(str(w.path("name")), w.path("seq").longValue(), projects,
                    w.path("bytes").longValue()));
        }
        JsonNode u = r.path("usage");
        JsonNode l = r.path("limits");
        return new Me(r.path("registered").asBoolean(), r.path("active").asBoolean(), str(r.path("ttl")),
                str(r.path("expiresAt")), workspaces,
                new Usage(u.path("uploads").longValue(), u.path("patches").longValue(),
                        u.path("writeBytes").longValue(), u.path("requests").longValue(),
                        u.path("keyIssues").longValue()),
                new Limits(l.path("uploadsPerDay").longValue(), l.path("writeBytesPerDay").longValue(),
                        l.path("patchIntervalSeconds").longValue(), l.path("requestsPerDay").longValue(),
                        l.path("keyIssuesPerDay").longValue(), l.path("maxWorkspaces").longValue(),
                        l.path("maxDbBytes").longValue()));
    }

    @Override
    public Stats stats() throws ServiceException {
        JsonNode r = send("GET", "/internal/stats", null);
        JsonNode pairs = r.path("activePairs");
        return new Stats(r.path("registered").longValue(), r.path("activeUsers").longValue(),
                pairs.path("5h").longValue(), pairs.path("1d").longValue(), pairs.path("7d").longValue());
    }

    @Override
    public IssuedKey issueKey(long tgId, String scope, String ttl) throws ServiceException {
        if (!"read".equals(scope) && !"write".equals(scope)) {
            throw new IllegalArgumentException("scope must be read or write");
        }
        ObjectNode body = json.createObjectNode();
        body.put("tgId", tgId);
        body.put("ttl", ttl);
        JsonNode r = send("POST", "/internal/keys/" + scope, body);
        return new IssuedKey(str(r.path("key")), str(r.path("ttl")), str(r.path("expiresAt")));
    }

    @Override
    public String extendRead(long tgId) throws ServiceException {
        ObjectNode body = json.createObjectNode();
        body.put("tgId", tgId);
        return str(send("POST", "/internal/keys/extend", body).path("expiresAt"));
    }

    @Override
    public Account account(long tgId) throws ServiceException {
        JsonNode r = send("GET", "/internal/me?tgId=" + tgId, null);
        List<WorkspaceItem> items = new ArrayList<>();
        for (JsonNode w : r.path("workspaces")) {
            List<String> projects = new ArrayList<>();
            for (JsonNode p : w.path("projects")) {
                projects.add(str(p));
            }
            items.add(new WorkspaceItem(str(w.path("name")), w.path("seq").longValue(), projects,
                    w.path("bytes").longValue(), str(w.path("deleteAt"))));
        }
        JsonNode u = r.path("usage");
        JsonNode l = r.path("limits");
        return new Account(r.path("registered").asBoolean(), keyView(r.path("read")), keyView(r.path("write")),
                r.path("retentionHours").intValue(), items,
                new Usage(u.path("uploads").longValue(), u.path("patches").longValue(),
                        u.path("writeBytes").longValue(), u.path("requests").longValue(),
                        u.path("keyIssues").longValue()),
                new Limits(l.path("uploadsPerDay").longValue(), l.path("writeBytesPerDay").longValue(),
                        l.path("patchIntervalSeconds").longValue(), l.path("requestsPerDay").longValue(),
                        l.path("keyIssuesPerDay").longValue(), l.path("maxWorkspaces").longValue(),
                        l.path("maxDbBytes").longValue()));
    }

    @Override
    public List<Notice> notices() throws ServiceException {
        JsonNode r = send("GET", "/internal/notices", null);
        List<Notice> list = new ArrayList<>();
        for (JsonNode n : r.path("notices")) {
            list.add(new Notice(n.path("keyId").longValue(), n.path("tgId").longValue(), str(n.path("ttl")),
                    str(n.path("expiresAt")), str(n.path("lang"))));
        }
        return list;
    }

    @Override
    public void acknowledge(List<Long> keyIds) throws ServiceException {
        if (keyIds.isEmpty()) {
            return;
        }
        ObjectNode body = json.createObjectNode();
        var ids = body.putArray("keyIds");
        for (long id : keyIds) {
            ids.add(id);
        }
        send("POST", "/internal/notices/ack", body);
    }

    @Override
    public String language(long tgId) throws ServiceException {
        return str(send("GET", "/internal/lang?tgId=" + tgId, null).path("lang"));
    }

    @Override
    public void setLanguage(long tgId, String lang) throws ServiceException {
        ObjectNode body = json.createObjectNode();
        body.put("tgId", tgId);
        body.put("lang", lang);
        send("POST", "/internal/lang", body);
    }

    @Override
    public void deleteWorkspace(long tgId, String name) throws ServiceException {
        ObjectNode body = json.createObjectNode();
        body.put("tgId", tgId);
        body.put("name", name);
        send("POST", "/internal/workspaces/delete", body);
    }

    private static KeyView keyView(JsonNode node) {
        return node.isMissingNode() || node.isNull() ? null
                : new KeyView(str(node.path("ttl")), str(node.path("expiresAt")));
    }

    private JsonNode send(String method, String path, ObjectNode body) throws ServiceException {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path))
                    .timeout(Duration.ofSeconds(15))
                    .header("X-Internal-Key", internalKey);
            if (body == null) {
                builder.GET();
            } else {
                builder.header("Content-Type", "application/json")
                        .method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            }
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode root = response.body() == null || response.body().isBlank()
                    ? json.createObjectNode() : json.readTree(response.body());
            if (response.statusCode() / 100 != 2) {
                throw new ServiceException(response.statusCode(), str(root.path("code")), str(root.path("error")));
            }
            return root;
        } catch (IOException | RuntimeException e) {
            throw new ServiceException(0, "UNAVAILABLE", String.valueOf(e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceException(0, "UNAVAILABLE", "interrupted");
        }
    }

    private static String str(JsonNode node) {
        return node.isMissingNode() || node.isNull() ? "" : node.asString();
    }
}
