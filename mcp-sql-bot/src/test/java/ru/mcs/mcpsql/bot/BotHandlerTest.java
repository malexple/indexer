package ru.mcs.mcpsql.bot;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BotHandlerTest {

    private record Sent(long chat, String html, List<List<TelegramApi.Button>> keyboard) {
    }

    private static final class FakeApi implements TelegramApi {
        final List<Sent> sent = new ArrayList<>();
        final List<String> answered = new ArrayList<>();

        @Override
        public Updates getUpdates(long offset, int timeoutSeconds) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void sendMessage(long chatId, String html, List<List<Button>> keyboard) {
            sent.add(new Sent(chatId, html, keyboard));
        }

        @Override
        public void answerCallback(String callbackId) {
            answered.add(callbackId);
        }
    }

    private static final class FakeService implements ServiceClient {
        final List<String> calls = new ArrayList<>();
        ServiceException failure;
        String lang = "en";
        Account account = new Account(true, new KeyView("1d", "2026-11-28T10:00:00Z"), null, 24,
                List.of(new WorkspaceItem("indexer", 2, List.of("indexer"), 5 * 1048576L, "2026-11-28T10:00:00Z")),
                new Usage(1, 2, 3 * 1048576L, 40, 1),
                new Limits(10, 300 * 1048576L, 30, 5000, 5, 3, 20 * 1048576L));

        @Override
        public IssuedKeys issueKeys(long tgId, String ttl) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Me me(long tgId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public IssuedKey issueKey(long tgId, String scope, String ttl) throws ServiceException {
            calls.add("issue " + tgId + " " + scope + " " + ttl);
            if (failure != null) {
                throw failure;
            }
            return new IssuedKey("read".equals(scope) ? "mcp_r_READ" : "mcp_w_WRITE", ttl, "2026-11-28T10:00:00Z");
        }

        @Override
        public String extendRead(long tgId) throws ServiceException {
            calls.add("extend " + tgId);
            if (failure != null) {
                throw failure;
            }
            return "2026-12-05T10:00:00Z";
        }

        @Override
        public Account account(long tgId) {
            calls.add("account " + tgId);
            return account;
        }

        @Override
        public String language(long tgId) {
            return lang;
        }

        @Override
        public void setLanguage(long tgId, String newLang) {
            calls.add("lang " + tgId + " " + newLang);
        }

        @Override
        public void deleteWorkspace(long tgId, String name) throws ServiceException {
            calls.add("delete " + tgId + " " + name);
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public ResetResult reset(long tgId) {
            calls.add("reset " + tgId);
            return new ResetResult(true, 2);
        }

        @Override
        public Stats stats() {
            calls.add("stats");
            return new Stats(7, 3, 1, 2, 0);
        }
    }

    private FakeApi api;
    private FakeService service;
    private Instant now;
    private BotHandler handler;

    @BeforeEach
    void setUp() {
        api = new FakeApi();
        service = new FakeService();
        now = Instant.parse("2026-11-27T10:00:00Z");
        handler = new BotHandler(api, service,
                new BotProperties("t", "http://s", "k", "https://mcp.example.org/", "http://tg", 50), () -> now);
    }

    private static Update text(long user, String text) {
        return new Update(1, user, true, user, text, null, null);
    }

    private static Update press(long user, String data) {
        return new Update(2, user, true, user, null, "cb-" + data, data);
    }

    private Sent last() {
        return api.sent.get(api.sent.size() - 1);
    }

    private static List<String> buttons(Sent sent) {
        return sent.keyboard().stream().flatMap(List::stream).map(TelegramApi.Button::data).toList();
    }

    @Test
    void startShowsTheMenu() {
        handler.handle(text(42, "/start"));

        assertThat(last().chat()).isEqualTo(42);
        assertThat(last().html()).contains("mcp-sql");
        assertThat(buttons(last())).contains("key:read", "key:write", "extend", "me", "delete", "lang", "stats",
                "help", "reset");
    }

    @Test
    void commandsWithTheBotNameWork() {
        handler.handle(text(42, "/stats@mcp_sql_bot"));

        assertThat(service.calls).containsExactly("stats");
        assertThat(last().html()).contains("Registered: 7");
    }

    @Test
    void groupChatsAreIgnored() {
        handler.handle(new Update(1, -100, false, 42, "/start", null, null));

        assertThat(api.sent).isEmpty();
    }

    @Test
    void aReadKeyIsIssuedForTheChosenTtlAndShownOnce() {
        handler.handle(press(42, "key:read"));
        assertThat(last().keyboard().get(0)).extracting(TelegramApi.Button::data)
                .containsExactly("issue:read:5h", "issue:read:1d", "issue:read:7d");

        handler.handle(press(42, "issue:read:1d"));

        assertThat(service.calls).containsExactly("issue 42 read 1d");
        assertThat(last().html()).contains("<code>mcp_r_READ</code>", "https://mcp.example.org/mcp/DATABASE_NAME",
                "2026-11-28 10:00 UTC");
        assertThat(api.answered).contains("cb-key:read", "cb-issue:read:1d");
    }

    @Test
    void aWriteKeyHasItsOwnMenuAndMessage() {
        handler.handle(text(42, "/writekey"));
        assertThat(last().keyboard().get(0)).extracting(TelegramApi.Button::data)
                .containsExactly("issue:write:5h", "issue:write:1d", "issue:write:7d");

        handler.handle(press(42, "issue:write:7d"));

        assertThat(service.calls).containsExactly("issue 42 write 7d");
        assertThat(last().html()).contains("<code>mcp_w_WRITE</code>", "cannot be extended");
    }

    @Test
    void anUnknownScopeOrTtlIsNotSentToTheServer() {
        handler.handle(press(42, "issue:read:99y"));
        handler.handle(press(42, "issue:admin:1d"));
        handler.handle(press(42, "issue:read"));

        assertThat(service.calls).isEmpty();
        assertThat(last().html()).contains("did not understand");
    }

    @Test
    void refusalsAreExplained() {
        service.failure = new ServiceException(429, "KEY_ISSUE_LIMIT", "limit");
        handler.handle(press(42, "issue:read:1d"));
        assertThat(last().html()).contains("limit of key issues").contains("Delete everything");

        service.failure = new ServiceException(503, "CAPACITY", "full");
        handler.handle(press(42, "issue:read:1d"));
        assertThat(last().html()).contains("server is full");

        service.failure = new ServiceException(0, "UNAVAILABLE", "connection refused");
        handler.handle(press(42, "issue:read:1d"));
        assertThat(last().html()).contains("temporarily unavailable").doesNotContain("refused");
    }

    @Test
    void textFromTheServerIsEscaped() {
        service.failure = new ServiceException(400, "", "<script>alert(1)</script>");

        handler.handle(press(42, "issue:read:1d"));

        assertThat(last().html()).contains("&lt;script&gt;").doesNotContain("<script>");
    }

    @Test
    void extendingKeepsTheKeyAndExplainsAMissingOne() {
        handler.handle(press(42, "extend"));

        assertThat(service.calls).containsExactly("extend 42");
        assertThat(last().html()).contains("stays the same", "2026-12-05 10:00 UTC");

        service.failure = new ServiceException(404, "NO_ACTIVE_KEY", "none");
        handler.handle(text(42, "/extend"));

        assertThat(last().html()).contains("no live read key");
    }

    @Test
    void theLanguageCanBeChangedAndIsUsedStraightAway() {
        handler.handle(text(42, "/lang"));
        assertThat(buttons(last())).containsExactly("lang:en", "lang:ru");

        handler.handle(press(42, "lang:ru"));
        assertThat(service.calls).containsExactly("lang 42 ru");
        assertThat(last().html()).contains("Язык: русский");

        handler.handle(text(42, "/help"));
        assertThat(last().html()).contains("Справка");

        handler.handle(press(42, "lang:de"));
        assertThat(service.calls).containsExactly("lang 42 ru");
    }

    @Test
    void aRussianUserGetsRussianTexts() {
        service.lang = "ru";

        handler.handle(text(42, "/stats"));

        assertThat(last().html()).contains("Зарегистрировано: 7");
        assertThat(last().keyboard().get(0).get(0).text()).isEqualTo("Ключ записи");
    }

    @Test
    void resetNeedsAConfirmation() {
        handler.handle(text(42, "/reset"));
        assertThat(service.calls).isEmpty();
        assertThat(last().keyboard().get(0)).extracting(TelegramApi.Button::data)
                .containsExactly("reset:yes", "reset:no");

        handler.handle(press(42, "reset:no"));
        assertThat(service.calls).isEmpty();
        assertThat(last().html()).contains("nothing was deleted");

        handler.handle(press(42, "reset:yes"));
        assertThat(service.calls).containsExactly("reset 42");
        assertThat(last().html()).contains("files: 2");
    }

    @Test
    void oneDatabaseIsDeletedOnlyAfterAConfirmation() {
        handler.handle(text(42, "/delete"));
        assertThat(buttons(last())).contains("wsdel:indexer");

        handler.handle(press(42, "wsdel:indexer"));
        assertThat(last().html()).contains("Delete the database", "<code>indexer</code>");
        assertThat(buttons(last())).contains("wsdel:yes:indexer");
        assertThat(service.calls).containsExactly("account 42");

        handler.handle(press(42, "wsdel:yes:indexer"));
        assertThat(service.calls).containsExactly("account 42", "delete 42 indexer");
        assertThat(last().html()).contains("<code>indexer</code> is deleted");

        service.failure = new ServiceException(404, "NOT_FOUND", "gone");
        handler.handle(press(42, "wsdel:yes:indexer"));
        assertThat(last().html()).contains("no longer exists");
    }

    @Test
    void withoutDatabasesTheDeleteListSaysSo() {
        service.account = new ServiceClient.Account(false, null, null, 0, List.of(), null, null);

        handler.handle(text(42, "/delete"));

        assertThat(last().html()).contains("no databases");
    }

    @Test
    void myDataShowsKeysDatabasesAndUsage() {
        handler.handle(press(42, "me"));

        assertThat(last().html()).contains("Read: 1d, valid until 2026-11-28 10:00 UTC", "Write: none",
                "<code>indexer</code>", "5.0 MB", "deleted 2026-11-28 10:00 UTC", "24 h",
                "MCP requests: 40 of 5000", "Key issues: 1 of 5", "Write volume: 3.0 MB of 300.0 MB");
    }

    @Test
    void myDataWithoutKeysSaysSo() {
        service.account = new ServiceClient.Account(false, null, null, 0, List.of(), null, null);

        handler.handle(press(42, "me"));

        assertThat(last().html()).contains("no keys or databases");
    }

    @Test
    void tooManyActionsAreDroppedUntilTheWindowPasses() {
        for (int i = 0; i < 12; i++) {
            handler.handle(press(42, "stats"));
        }
        assertThat(service.calls).hasSize(12);

        handler.handle(press(42, "stats"));
        assertThat(service.calls).hasSize(12);
        handler.handle(press(43, "stats"));
        assertThat(service.calls).hasSize(13);

        now = now.plus(Duration.ofMinutes(2));
        handler.handle(press(42, "stats"));
        assertThat(service.calls).hasSize(14);
    }

    @Test
    void sendFailuresDoNotBreakTheHandler() {
        TelegramApi failing = new TelegramApi() {
            @Override
            public Updates getUpdates(long offset, int timeoutSeconds) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void sendMessage(long chatId, String html, List<List<Button>> keyboard) throws IOException {
                throw new IOException("blocked by the user");
            }

            @Override
            public void answerCallback(String callbackId) {
            }
        };
        BotHandler h = new BotHandler(failing, service,
                new BotProperties("t", "http://s", "k", "", "http://tg", 50), () -> now);

        h.handle(text(42, "/start"));
    }
}