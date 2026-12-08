package ru.mcs.mcpsql.bot;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpServiceClientTest {

    private HttpServer server;
    private HttpServiceClient client;
    private final AtomicReference<String> seenKey = new AtomicReference<>();
    private final AtomicReference<String> seenRequest = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String answer = "{}";

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seenKey.set(exchange.getRequestHeaders().getFirst("X-Internal-Key"));
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seenRequest.set(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + requestBody);
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        BotProperties properties = new BotProperties("t", "http://127.0.0.1:" + server.getAddress().getPort(),
                "internal-secret", "", "http://unused", 50);
        client = new HttpServiceClient(properties, JsonMapper.builder().build(), HttpClient.newHttpClient());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void aReadKeyIsRequestedWithTheInternalKey() throws Exception {
        answer = "{\"key\":\"mcp_r_a\",\"ttl\":\"7d\",\"expiresAt\":\"2026-12-15T10:00:00Z\"}";

        ServiceClient.IssuedKey key = client.issueKey(1001, "read", "7d");

        assertThat(seenKey.get()).isEqualTo("internal-secret");
        assertThat(seenRequest.get()).startsWith("POST /internal/keys/read ")
                .contains("\"tgId\":1001").contains("\"ttl\":\"7d\"");
        assertThat(key.key()).isEqualTo("mcp_r_a");
        assertThat(key.expiresAt()).isEqualTo("2026-12-15T10:00:00Z");
    }

    @Test
    void aWriteKeyUsesItsOwnPath() throws Exception {
        answer = "{\"key\":\"mcp_w_b\",\"ttl\":\"5h\",\"expiresAt\":\"2026-12-08T20:00:00Z\"}";

        ServiceClient.IssuedKey key = client.issueKey(1001, "write", "5h");

        assertThat(seenRequest.get()).startsWith("POST /internal/keys/write ");
        assertThat(key.key()).isEqualTo("mcp_w_b");
    }

    @Test
    void anUnknownScopeNeverReachesTheServer() {
        assertThatThrownBy(() -> client.issueKey(1, "admin", "1d")).isInstanceOf(IllegalArgumentException.class);
        assertThat(seenRequest.get()).isNull();
    }

    @Test
    void refusalsKeepTheirCode() {
        status = 429;
        answer = "{\"code\":\"KEY_ISSUE_LIMIT\",\"error\":\"key issue limit reached for today (5)\"}";

        assertThatThrownBy(() -> client.issueKey(1, "read", "5h")).isInstanceOfSatisfying(ServiceException.class, e -> {
            assertThat(e.status()).isEqualTo(429);
            assertThat(e.code()).isEqualTo("KEY_ISSUE_LIMIT");
        });
    }

    @Test
    void anUnreachableServiceIsReportedAsUnavailable() {
        BotProperties closed = new BotProperties("t", "http://127.0.0.1:1", "k", "", "http://unused", 50);
        HttpServiceClient offline = new HttpServiceClient(closed, JsonMapper.builder().build(), HttpClient.newHttpClient());

        assertThatThrownBy(() -> offline.stats()).isInstanceOfSatisfying(ServiceException.class, e -> {
            assertThat(e.status()).isZero();
            assertThat(e.code()).isEqualTo("UNAVAILABLE");
        });
    }

    @Test
    void extendingReturnsTheNewExpiryAndAMissingKeyKeepsItsCode() throws Exception {
        answer = "{\"extended\":true,\"expiresAt\":\"2026-12-15T10:00:00Z\"}";

        assertThat(client.extendRead(42)).isEqualTo("2026-12-15T10:00:00Z");
        assertThat(seenRequest.get()).startsWith("POST /internal/keys/extend ").contains("\"tgId\":42");

        status = 404;
        answer = "{\"code\":\"NO_ACTIVE_KEY\",\"error\":\"none\"}";
        assertThatThrownBy(() -> client.extendRead(42)).isInstanceOfSatisfying(ServiceException.class,
                e -> assertThat(e.code()).isEqualTo("NO_ACTIVE_KEY"));
    }

    @Test
    void theAccountIsParsed() throws Exception {
        answer = """
                {"registered":true,"active":true,"ttl":"7d","expiresAt":"2026-12-15T10:00:00Z",
                 "read":{"ttl":"7d","expiresAt":"2026-12-15T10:00:00Z"},
                 "retentionHours":24,
                 "workspaces":[{"name":"indexer","seq":2,"projects":["indexer"],"bytes":1048576,
                                "deleteAt":"2026-12-09T10:00:00Z"}],
                 "usage":{"uploads":1,"patches":0,"writeBytes":10,"requests":4,"keyIssues":1},
                 "limits":{"uploadsPerDay":10,"writeBytesPerDay":314572800,"patchIntervalSeconds":30,
                           "requestsPerDay":5000,"keyIssuesPerDay":5,"maxWorkspaces":3,"maxDbBytes":20971520}}
                """;

        ServiceClient.Account account = client.account(42);

        assertThat(seenRequest.get()).startsWith("GET /internal/me?tgId=42");
        assertThat(account.registered()).isTrue();
        assertThat(account.read().ttl()).isEqualTo("7d");
        assertThat(account.write()).isNull();
        assertThat(account.retentionHours()).isEqualTo(24);
        assertThat(account.workspaces()).hasSize(1);
        assertThat(account.workspaces().get(0).projects()).containsExactly("indexer");
        assertThat(account.workspaces().get(0).deleteAt()).isEqualTo("2026-12-09T10:00:00Z");
        assertThat(account.usage().requests()).isEqualTo(4);
        assertThat(account.limits().requestsPerDay()).isEqualTo(5000);
    }

    @Test
    void remindersAreParsedAndAcknowledged() throws Exception {
        answer = """
                {"notices":[{"keyId":7,"tgId":100,"ttl":"1d","expiresAt":"2026-12-09T10:00:00Z","lang":"ru"}]}
                """;

        List<ServiceClient.Notice> notices = client.notices();

        assertThat(notices).containsExactly(new ServiceClient.Notice(7, 100, "1d", "2026-12-09T10:00:00Z", "ru"));

        answer = "{\"acked\":2}";
        client.acknowledge(List.of(7L, 8L));
        assertThat(seenRequest.get()).startsWith("POST /internal/notices/ack ").contains("\"keyIds\":[7,8]");

        seenRequest.set(null);
        client.acknowledge(List.of());
        assertThat(seenRequest.get()).isNull();
    }

    @Test
    void theLanguageIsReadAndSaved() throws Exception {
        answer = "{\"lang\":\"ru\",\"chosen\":true}";
        assertThat(client.language(42)).isEqualTo("ru");
        assertThat(seenRequest.get()).startsWith("GET /internal/lang?tgId=42");

        client.setLanguage(42, "en");
        assertThat(seenRequest.get()).startsWith("POST /internal/lang ")
                .contains("\"tgId\":42").contains("\"lang\":\"en\"");
    }

    @Test
    void aDatabaseIsDeletedByName() throws Exception {
        answer = "{\"deleted\":true,\"name\":\"indexer\"}";

        client.deleteWorkspace(42, "indexer");

        assertThat(seenRequest.get()).startsWith("POST /internal/workspaces/delete ")
                .contains("\"tgId\":42").contains("\"name\":\"indexer\"");
    }

    @Test
    void statsAreParsed() throws Exception {
        answer = "{\"registered\":2,\"activeUsers\":2,\"activePairs\":{\"5h\":0,\"1d\":2,\"7d\":0}}";

        ServiceClient.Stats stats = client.stats();

        assertThat(stats.registered()).isEqualTo(2);
        assertThat(stats.pairs1d()).isEqualTo(2);
    }

    @Test
    void resetIsParsed() throws Exception {
        answer = "{\"reset\":true,\"deletedFiles\":3}";

        ServiceClient.ResetResult result = client.reset(42);

        assertThat(seenRequest.get()).startsWith("POST /internal/reset ").contains("\"tgId\":42");
        assertThat(result.reset()).isTrue();
        assertThat(result.deletedFiles()).isEqualTo(3);
    }
}