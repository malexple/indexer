package ru.mcs.mcpsql.bot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The whole conversation. Text commands and buttons map to the same actions. The Telegram user id is the
 * identity on the server; the bot never stores keys. The language of each user lives on the server and is only
 * cached here.
 */
@Component
public class BotHandler {

    private static final Logger LOG = LoggerFactory.getLogger(BotHandler.class);
    private static final Set<String> SCOPES = Set.of("read", "write");
    private static final Set<String> TTLS = Set.of("5h", "1d", "7d");
    /** Telegram allows 64 bytes in callback data; the longest prefix is "wsdel:yes:". */
    private static final int MAX_NAME_BYTES = 50;

    private final TelegramApi api;
    private final ServiceClient service;
    private final BotProperties properties;
    private final Supplier<Instant> clock;
    private final Throttle throttle = new Throttle(12, Duration.ofMinutes(1));
    private final Map<Long, String> languages = new ConcurrentHashMap<>();

    @Autowired
    public BotHandler(TelegramApi api, ServiceClient service, BotProperties properties) {
        this(api, service, properties, Instant::now);
    }

    BotHandler(TelegramApi api, ServiceClient service, BotProperties properties, Supplier<Instant> clock) {
        this.api = api;
        this.service = service;
        this.properties = properties;
        this.clock = clock;
    }

    public void handle(Update update) {
        if (!update.privateChat()) {
            return;
        }
        if (update.callbackId() != null) {
            try {
                api.answerCallback(update.callbackId());
            } catch (IOException e) {
                LOG.debug("answerCallback failed: {}", e.getMessage());
            }
        }
        if (!throttle.allow(update.userId(), clock.get())) {
            return;
        }
        String action = update.callbackData() != null ? update.callbackData() : commandOf(update.text());
        long chat = update.chatId();
        long user = update.userId();
        Messages m = messages(user);

        if (action.startsWith("wsdel:yes:")) {
            deleteWorkspace(chat, user, m, action.substring("wsdel:yes:".length()));
            return;
        }
        if (action.startsWith("wsdel:")) {
            send(chat, m.confirmDelete(action.substring("wsdel:".length())), List.of(List.of(
                    btn(m.btnYesDelete(), "wsdel:yes:" + action.substring("wsdel:".length())),
                    btn(m.btnCancel(), "menu"))));
            return;
        }
        if (action.startsWith("issue:")) {
            issue(chat, user, m, action.substring("issue:".length()));
            return;
        }
        if (action.startsWith("lang:")) {
            setLanguage(chat, user, m, action.substring("lang:".length()));
            return;
        }
        switch (action) {
            case "start", "menu", "keys" -> send(chat, m.start(), mainMenu(m));
            case "help" -> send(chat, m.help(), mainMenu(m));
            case "readkey", "key:read" -> ttlMenu(chat, m, "read");
            case "writekey", "key:write" -> ttlMenu(chat, m, "write");
            case "extend" -> extend(chat, user, m);
            case "me" -> me(chat, user, m);
            case "stats" -> stats(chat, m);
            case "lang" -> send(chat, m.chooseLanguage(), List.of(List.of(
                    btn("English", "lang:en"), btn("Русский", "lang:ru"))));
            case "delete" -> chooseWorkspace(chat, user, m);
            case "reset" -> send(chat, m.confirmReset(), List.of(List.of(
                    btn(m.btnYesReset(), "reset:yes"), btn(m.btnCancel(), "reset:no"))));
            case "reset:yes" -> reset(chat, user, m);
            case "reset:no" -> send(chat, m.resetCancelled(), mainMenu(m));
            default -> send(chat, m.unknown(), mainMenu(m));
        }
    }

    private Messages messages(long user) {
        String lang = languages.get(user);
        if (lang == null) {
            try {
                lang = service.language(user);
                languages.put(user, lang);
            } catch (ServiceException | RuntimeException e) {
                return Messages.of("en");
            }
        }
        return Messages.of(lang);
    }

    private void setLanguage(long chat, long user, Messages current, String lang) {
        if (!"en".equals(lang) && !"ru".equals(lang)) {
            send(chat, current.unknown(), mainMenu(current));
            return;
        }
        try {
            service.setLanguage(user, lang);
            languages.put(user, lang);
            Messages chosen = Messages.of(lang);
            send(chat, chosen.languageSaved(), mainMenu(chosen));
        } catch (ServiceException e) {
            send(chat, current.unavailable(), mainMenu(current));
        }
    }

    private void ttlMenu(long chat, Messages m, String scope) {
        send(chat, m.chooseTtl("write".equals(scope)), List.of(
                List.of(btn(m.ttlLabel("5h"), "issue:" + scope + ":5h"),
                        btn(m.ttlLabel("1d"), "issue:" + scope + ":1d"),
                        btn(m.ttlLabel("7d"), "issue:" + scope + ":7d")),
                List.of(btn(m.btnBack(), "menu"))));
    }

    private void issue(long chat, long user, Messages m, String spec) {
        String[] parts = spec.split(":");
        if (parts.length != 2 || !SCOPES.contains(parts[0]) || !TTLS.contains(parts[1])) {
            send(chat, m.unknown(), mainMenu(m));
            return;
        }
        try {
            ServiceClient.IssuedKey key = service.issueKey(user, parts[0], parts[1]);
            String text = "write".equals(parts[0])
                    ? m.keyWrite(key, properties.publicUrl())
                    : m.keyRead(key, properties.publicUrl());
            send(chat, text, mainMenu(m));
        } catch (ServiceException e) {
            send(chat, m.issueError(e), mainMenu(m));
        }
    }

    private void extend(long chat, long user, Messages m) {
        try {
            send(chat, m.extended(service.extendRead(user)), mainMenu(m));
        } catch (ServiceException e) {
            send(chat, m.issueError(e), mainMenu(m));
        }
    }

    private void me(long chat, long user, Messages m) {
        try {
            send(chat, m.me(service.account(user)), mainMenu(m));
        } catch (ServiceException e) {
            send(chat, m.unavailable(), mainMenu(m));
        }
    }

    private void stats(long chat, Messages m) {
        try {
            send(chat, m.stats(service.stats()), mainMenu(m));
        } catch (ServiceException e) {
            send(chat, m.unavailable(), mainMenu(m));
        }
    }

    private void chooseWorkspace(long chat, long user, Messages m) {
        try {
            List<List<TelegramApi.Button>> rows = new ArrayList<>();
            for (ServiceClient.WorkspaceItem w : service.account(user).workspaces()) {
                if (w.name().getBytes(StandardCharsets.UTF_8).length <= MAX_NAME_BYTES) {
                    rows.add(List.of(btn(w.name(), "wsdel:" + w.name())));
                }
            }
            boolean any = !rows.isEmpty();
            rows.add(List.of(btn(m.btnBack(), "menu")));
            send(chat, m.chooseWorkspace(any), rows);
        } catch (ServiceException e) {
            send(chat, m.unavailable(), mainMenu(m));
        }
    }

    private void deleteWorkspace(long chat, long user, Messages m, String name) {
        try {
            service.deleteWorkspace(user, name);
            send(chat, m.deleted(name), mainMenu(m));
        } catch (ServiceException e) {
            send(chat, "NOT_FOUND".equals(e.code()) ? m.workspaceMissing() : m.issueError(e), mainMenu(m));
        }
    }

    private void reset(long chat, long user, Messages m) {
        try {
            send(chat, m.resetDone(service.reset(user)), mainMenu(m));
        } catch (ServiceException e) {
            send(chat, m.resetFailed(), mainMenu(m));
        }
    }

    private void send(long chat, String html, List<List<TelegramApi.Button>> keyboard) {
        try {
            api.sendMessage(chat, html, keyboard);
        } catch (IOException e) {
            LOG.warn("cannot send a message: {}", e.getMessage());
        }
    }

    static String commandOf(String text) {
        if (text == null) {
            return "";
        }
        String first = text.strip().split("\\s+", 2)[0];
        if (!first.startsWith("/")) {
            return "";
        }
        int at = first.indexOf('@');
        return (at > 0 ? first.substring(1, at) : first.substring(1)).toLowerCase(Locale.ROOT);
    }

    private static TelegramApi.Button btn(String text, String data) {
        return new TelegramApi.Button(text, data);
    }

    private static List<List<TelegramApi.Button>> mainMenu(Messages m) {
        return List.of(
                List.of(btn(m.btnWriteKey(), "key:write"), btn(m.btnReadKey(), "key:read")),
                List.of(btn(m.btnExtend(), "extend"), btn(m.btnMe(), "me")),
                List.of(btn(m.btnDeleteWorkspace(), "delete"), btn(m.btnLanguage(), "lang")),
                List.of(btn(m.btnStats(), "stats"), btn(m.btnHelp(), "help")),
                List.of(btn(m.btnReset(), "reset")));
    }
}