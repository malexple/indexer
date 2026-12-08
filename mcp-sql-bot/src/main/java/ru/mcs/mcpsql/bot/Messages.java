package ru.mcs.mcpsql.bot;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * All user-visible texts in English (default) and Russian, as Telegram HTML. Every English text stands next to
 * its Russian twin. Everything that comes from outside goes through {@link #esc}.
 */
final class Messages {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final Messages ENGLISH = new Messages(false);
    private static final Messages RUSSIAN = new Messages(true);

    private final boolean ru;

    private Messages(boolean ru) {
        this.ru = ru;
    }

    static Messages of(String lang) {
        return "ru".equalsIgnoreCase(lang) ? RUSSIAN : ENGLISH;
    }

    boolean russian() {
        return ru;
    }

    private String t(String en, String ruText) {
        return ru ? ruText : en;
    }

    static String esc(String value) {
        return value == null ? "" : value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String time(String iso) {
        try {
            return TIME.format(Instant.parse(iso));
        } catch (RuntimeException e) {
            return esc(iso);
        }
    }

    private String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / 1048576.0) + t(" MB", " МБ");
    }

    // ---- buttons ----

    String btnReadKey() {
        return t("Read key", "Ключ чтения");
    }

    String btnWriteKey() {
        return t("Write key", "Ключ записи");
    }

    String btnExtend() {
        return t("Extend read key", "Продлить ключ чтения");
    }

    String btnExtendNow() {
        return t("Extend", "Продлить");
    }

    String btnMe() {
        return t("My data", "Мои данные");
    }

    String btnLanguage() {
        return t("Language", "Язык");
    }

    String btnDeleteWorkspace() {
        return t("Delete a database", "Удалить базу");
    }

    String btnStats() {
        return t("Statistics", "Статистика");
    }

    String btnHelp() {
        return t("Help", "Помощь");
    }

    String btnReset() {
        return t("Delete everything and revoke keys", "Удалить всё и отозвать ключи");
    }

    String btnBack() {
        return t("Back", "Назад");
    }

    String btnCancel() {
        return t("Cancel", "Отмена");
    }

    String btnYesReset() {
        return t("Yes, delete everything", "Да, удалить всё");
    }

    String btnYesDelete() {
        return t("Yes, delete", "Да, удалить");
    }

    String ttlLabel(String ttl) {
        return switch (ttl) {
            case "5h" -> t("5 hours", "5 часов");
            case "1d" -> t("1 day", "Сутки");
            case "7d" -> t("1 week", "Неделя");
            default -> esc(ttl);
        };
    }

    // ---- texts ----

    String start() {
        return t("<b>mcp-sql</b>: your AI assistant's access to the index of your code.\n\n"
                        + "How it works:\n"
                        + "1. Press «Write key» and «Read key» and pick a lifetime for each.\n"
                        + "2. Upload the index (Indexer, the push command) with the write key.\n"
                        + "3. Give the AI assistant the read key and the server address.\n\n"
                        + "Every database is deleted from the server automatically some time after its last full "
                        + "upload (see «My data»); you can also delete it yourself at any moment.",
                "<b>mcp-sql</b>: доступ вашего ИИ-ассистента к индексу вашего кода.\n\n"
                        + "Как это работает:\n"
                        + "1. Нажмите «Ключ записи» и «Ключ чтения» и выберите срок для каждого.\n"
                        + "2. Загрузите индекс (Indexer, команда push) ключом записи.\n"
                        + "3. Дайте ИИ-ассистенту ключ чтения и адрес сервера.\n\n"
                        + "Каждая база автоматически удаляется с сервера через некоторое время после последней полной "
                        + "загрузки (см. «Мои данные»); удалить её можно и самому в любой момент.");
    }

    String help() {
        return t("<b>Help</b>\n\n"
                        + "The write key is only for you: it uploads databases and patches and deletes them. "
                        + "The read key is for the AI assistant: it can only read.\n"
                        + "A read key can be extended and stays the same; a write key is replaced by a new one.\n"
                        + "A new key of one kind revokes the previous key of that kind.\n"
                        + "Limits are shown in «My data».\n\n"
                        + "Commands: /readkey, /writekey, /extend, /me, /lang, /delete, /stats, /reset, /help.",
                "<b>Справка</b>\n\n"
                        + "Ключ записи только для вас: им загружают базы и патчи и удаляют базы. "
                        + "Ключ чтения отдайте ИИ-ассистенту: он умеет только читать.\n"
                        + "Ключ чтения можно продлить, он остаётся прежним; ключ записи заменяется новым.\n"
                        + "Новый ключ одного вида отзывает прежний ключ этого вида.\n"
                        + "Лимиты смотрите в «Мои данные».\n\n"
                        + "Команды: /readkey, /writekey, /extend, /me, /lang, /delete, /stats, /reset, /help.");
    }

    String chooseLanguage() {
        return "Choose a language / Выберите язык";
    }

    String languageSaved() {
        return t("Language: English.", "Язык: русский.");
    }

    String chooseTtl(boolean write) {
        return write
                ? t("For how long should the write key be valid?\nThe previous write key, if any, will be revoked.",
                "На какой срок выдать ключ записи?\nПрежний ключ записи, если он есть, будет отозван.")
                : t("For how long should the read key be valid?\nThe previous read key, if any, will be revoked.",
                "На какой срок выдать ключ чтения?\nПрежний ключ чтения, если он есть, будет отозван.");
    }

    String keyRead(ServiceClient.IssuedKey key, String publicUrl) {
        StringBuilder b = new StringBuilder();
        b.append(t("<b>Read key for ", "<b>Ключ чтения на ")).append(esc(key.ttl())).append("</b>")
                .append(t(", valid until ", ", действует до ")).append(time(key.expiresAt())).append(".\n\n");
        b.append(t("Give it to the AI assistant:\n<code>", "Отдайте ИИ-ассистенту:\n<code>"))
                .append(esc(key.key())).append("</code>\n\n");
        appendAddress(b, publicUrl);
        b.append(t("The key is shown once. Before it runs out you can extend it: the key stays the same. "
                        + "The previous read key is revoked.",
                "Ключ показан один раз. До окончания срока его можно продлить: ключ останется прежним. "
                        + "Прежний ключ чтения отозван."));
        return b.toString();
    }

    String keyWrite(ServiceClient.IssuedKey key, String publicUrl) {
        StringBuilder b = new StringBuilder();
        b.append(t("<b>Write key for ", "<b>Ключ записи на ")).append(esc(key.ttl())).append("</b>")
                .append(t(", valid until ", ", действует до ")).append(time(key.expiresAt())).append(".\n\n");
        b.append(t("Only for you (upload, patches, deleting databases):\n<code>",
                "Только для вас (загрузка, патчи, удаление баз):\n<code>")).append(esc(key.key())).append("</code>\n\n");
        appendAddress(b, publicUrl);
        b.append(t("The key is shown once. A write key cannot be extended: issue a new one when it runs out. "
                        + "Never publish it. The previous write key is revoked.",
                "Ключ показан один раз. Ключ записи не продлевается: когда срок выйдет, выдайте новый. "
                        + "Не публикуйте его. Прежний ключ записи отозван."));
        return b.toString();
    }

    private void appendAddress(StringBuilder b, String publicUrl) {
        if (publicUrl == null || publicUrl.isBlank()) {
            return;
        }
        String url = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
        b.append(t("Server address: <code>", "Адрес сервера: <code>")).append(esc(url)).append("</code>\n");
        b.append(t("MCP address of a database: <code>", "MCP-адрес базы: <code>")).append(esc(url))
                .append(t("/mcp/DATABASE_NAME</code> (the read key goes in the Authorization: Bearer header).\n\n",
                        "/mcp/ИМЯ_БАЗЫ</code> (ключ чтения передаётся заголовком Authorization: Bearer).\n\n"));
    }

    String extended(String expiresAt) {
        return t("The read key is extended, it stays the same. Valid until <b>", "Ключ чтения продлён, он остался прежним. Действует до <b>")
                + time(expiresAt) + "</b>.";
    }

    String noKeyToExtend() {
        return t("There is no live read key to extend. Press «Read key» to get a new one.",
                "Живого ключа чтения для продления нет. Нажмите «Ключ чтения», чтобы получить новый.");
    }

    String reminder(ServiceClient.Notice notice) {
        return t("⏰ Your read key (<b>", "⏰ Ваш ключ чтения (<b>") + esc(notice.ttl())
                + t("</b>) runs out at <b>", "</b>) закончится <b>") + time(notice.expiresAt())
                + t("</b>.\nExtend it now: the key stays the same.", "</b>.\nПродлите его сейчас: ключ останется прежним.");
    }

    String issueError(ServiceException e) {
        return switch (e.code()) {
            case "KEY_ISSUE_LIMIT" -> t("The limit of key issues for today is used up. If your keys are compromised, press "
                            + "«Delete everything and revoke keys»: revoking is always possible and gives the issues back.",
                    "Лимит выдач ключей на сегодня исчерпан. Если ключи скомпрометированы, нажмите «Удалить всё и "
                            + "отозвать ключи»: отзыв доступен всегда и возвращает выдачи.");
            case "CAPACITY" -> t("The server is full: the limit of simultaneous users is reached. Try again later.",
                    "Сервер сейчас заполнен: достигнут лимит одновременных пользователей. Попробуйте позже.");
            case "BANNED" -> t("Access for your account is closed.", "Доступ для вашего аккаунта закрыт.");
            case "NO_ACTIVE_KEY" -> noKeyToExtend();
            default -> e.status() == 0 || e.status() >= 500
                    ? unavailable()
                    : t("The request failed: ", "Не удалось выполнить: ") + esc(e.getMessage());
        };
    }

    String unavailable() {
        return t("The service is temporarily unavailable, please try again a bit later.",
                "Сервис временно недоступен, попробуйте чуть позже.");
    }

    String unknown() {
        return t("I did not understand. Pick an action with a button or send /help.",
                "Не понял. Выберите действие кнопкой или отправьте /help.");
    }

    String me(ServiceClient.Account a) {
        if (!a.registered()) {
            return t("There are no keys or databases on the server yet. Press «Read key» or «Write key».",
                    "Ключей и баз на сервере пока нет. Нажмите «Ключ чтения» или «Ключ записи».");
        }
        ServiceClient.Usage u = a.usage();
        ServiceClient.Limits l = a.limits();
        StringBuilder b = new StringBuilder();
        b.append(t("<b>Keys</b>\nRead: ", "<b>Ключи</b>\nЧтение: ")).append(keyLine(a.read())).append('\n');
        b.append(t("Write: ", "Запись: ")).append(keyLine(a.write())).append("\n\n");
        b.append(t("<b>Databases</b> (", "<b>Базы на сервере</b> (")).append(a.workspaces().size())
                .append(t(" of ", " из ")).append(l.maxWorkspaces()).append(t(", up to ", ", до "))
                .append(mb(l.maxDbBytes())).append(t(" each):\n", " каждая):\n"));
        if (a.workspaces().isEmpty()) {
            b.append(t("nothing uploaded yet\n", "пока ничего не загружено\n"));
        }
        for (ServiceClient.WorkspaceItem w : a.workspaces()) {
            String projects = w.projects().stream().map(Messages::esc).collect(Collectors.joining(", "));
            b.append("• <code>").append(esc(w.name())).append("</code>: ")
                    .append(projects.isEmpty() ? t("no projects", "без проектов") : projects)
                    .append(", ").append(mb(w.bytes())).append(", seq ").append(w.seq());
            if (w.deleteAt() != null && !w.deleteAt().isBlank()) {
                b.append(t(", deleted ", ", будет удалена ")).append(time(w.deleteAt()));
            }
            b.append('\n');
        }
        if (a.retentionHours() > 0) {
            b.append(t("Each database is deleted ", "Каждая база удаляется через ")).append(a.retentionHours())
                    .append(t(" h after its last full upload (patches do not extend it).",
                            " ч после последней полной загрузки (патчи срок не продлевают)."))
                    .append('\n');
        }
        b.append(t("\n<b>Today (UTC)</b>\n", "\n<b>Сегодня (UTC)</b>\n"));
        b.append(t("Database uploads: ", "Загрузки баз: ")).append(u.uploads()).append(t(" of ", " из "))
                .append(l.uploadsPerDay()).append('\n');
        b.append(t("Write volume: ", "Объём записи: ")).append(mb(u.writeBytes())).append(t(" of ", " из "))
                .append(mb(l.writeBytesPerDay())).append('\n');
        b.append(t("Patches: ", "Патчи: ")).append(u.patches())
                .append(t(" (at most one per ", " (не чаще раза в ")).append(l.patchIntervalSeconds())
                .append(t(" s)\n", " с)\n"));
        b.append(t("MCP requests: ", "Запросы MCP: ")).append(u.requests()).append(t(" of ", " из "))
                .append(l.requestsPerDay()).append('\n');
        b.append(t("Key issues: ", "Выдачи ключей: ")).append(u.keyIssues()).append(t(" of ", " из "))
                .append(l.keyIssuesPerDay());
        return b.toString();
    }

    private String keyLine(ServiceClient.KeyView key) {
        return key == null ? t("none", "нет")
                : esc(key.ttl()) + t(", valid until ", ", действует до ") + time(key.expiresAt());
    }

    String stats(ServiceClient.Stats s) {
        return t("<b>Server</b>\nRegistered: ", "<b>Сервер</b>\nЗарегистрировано: ") + s.registered()
                + t("\nWith live keys now: ", "\nСейчас с ключами: ") + s.activeUsers()
                + t("\nActive read keys: 5 hours — ", "\nАктивные ключи чтения: 5 часов — ") + s.pairs5h()
                + t(", 1 day — ", ", сутки — ") + s.pairs1d() + t(", 1 week — ", ", неделя — ") + s.pairs7d();
    }

    String confirmReset() {
        return t("<b>Delete everything?</b>\nThe keys will be revoked and all your databases on the server deleted. "
                        + "This cannot be undone.",
                "<b>Удалить всё?</b>\nКлючи будут отозваны, а все ваши базы на сервере удалены. Это нельзя отменить.");
    }

    String resetCancelled() {
        return t("Cancelled, nothing was deleted.", "Отменено, ничего не удалено.");
    }

    String resetDone(ServiceClient.ResetResult r) {
        return r.reset()
                ? t("Done: the keys are revoked and your databases on the server are deleted (files: ",
                "Готово: ключи отозваны, ваши базы на сервере удалены (файлов: ") + r.deletedFiles() + ")."
                : resetNothing();
    }

    String resetNothing() {
        return t("You have no keys or data on the server.", "У вас нет ключей и данных на сервере.");
    }

    String resetFailed() {
        return unavailable() + t(" The keys were not revoked, please try again later.",
                " Отзыв ключей не выполнен, повторите позже.");
    }

    String chooseWorkspace(boolean any) {
        return any ? t("Which database should be deleted?", "Какую базу удалить?")
                : t("You have no databases on the server.", "У вас нет баз на сервере.");
    }

    String confirmDelete(String name) {
        return t("<b>Delete the database</b> <code>", "<b>Удалить базу</b> <code>") + esc(name)
                + t("</code>? This cannot be undone.", "</code>? Это нельзя отменить.");
    }

    String deleted(String name) {
        return t("The database <code>", "База <code>") + esc(name) + t("</code> is deleted.", "</code> удалена.");
    }

    String workspaceMissing() {
        return t("That database no longer exists.", "Такой базы уже нет.");
    }
}
