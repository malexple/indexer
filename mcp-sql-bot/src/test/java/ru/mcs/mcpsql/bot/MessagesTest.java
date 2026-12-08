package ru.mcs.mcpsql.bot;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MessagesTest {

    private static ServiceClient.Account account() {
        return new ServiceClient.Account(true, new ServiceClient.KeyView("7d", "2026-12-15T10:00:00Z"), null, 24,
                List.of(new ServiceClient.WorkspaceItem("indexer", 2, List.of("indexer"), 5 * 1048576L,
                        "2026-12-09T10:00:00Z")),
                new ServiceClient.Usage(1, 2, 3 * 1048576L, 40, 1),
                new ServiceClient.Limits(10, 300 * 1048576L, 30, 5000, 5, 3, 20 * 1048576L));
    }

    @Test
    void englishIsTheDefaultAndRussianIsChosenByCode() {
        assertThat(Messages.of(null).russian()).isFalse();
        assertThat(Messages.of("").russian()).isFalse();
        assertThat(Messages.of("de").russian()).isFalse();
        assertThat(Messages.of("ru").russian()).isTrue();
        assertThat(Messages.of("RU").russian()).isTrue();
    }

    @Test
    void textsComeFromOutsideAreEscapedAndBadTimesSurvive() {
        assertThat(Messages.esc("<b>&")).isEqualTo("&lt;b&gt;&amp;");
        assertThat(Messages.time("not a time")).isEqualTo("not a time");
        assertThat(Messages.time("2026-12-15T10:00:00Z")).isEqualTo("2026-12-15 10:00 UTC");
        assertThat(Messages.of("en").issueError(new ServiceException(400, "", "<i>x</i>")))
                .contains("&lt;i&gt;x&lt;/i&gt;").doesNotContain("<i>");
    }

    @Test
    void keyMessagesCarryTheKeyTheAddressAndTheRightAdvice() {
        ServiceClient.IssuedKey read = new ServiceClient.IssuedKey("mcp_r_A", "7d", "2026-12-15T10:00:00Z");
        ServiceClient.IssuedKey write = new ServiceClient.IssuedKey("mcp_w_B", "5h", "2026-12-08T20:00:00Z");

        String en = Messages.of("en").keyRead(read, "https://x.org/");
        String ru = Messages.of("ru").keyWrite(write, "https://x.org");

        assertThat(en).contains("<code>mcp_r_A</code>", "https://x.org/mcp/DATABASE_NAME", "extend it");
        assertThat(ru).contains("<code>mcp_w_B</code>", "https://x.org/mcp/ИМЯ_БАЗЫ", "не продлевается");
    }

    @Test
    void myDataInBothLanguages() {
        String en = Messages.of("en").me(account());
        String ru = Messages.of("ru").me(account());

        assertThat(en).contains("Read: 7d, valid until 2026-12-15 10:00 UTC", "Write: none", "5.0 MB",
                "deleted 2026-12-09 10:00 UTC", "24 h", "MCP requests: 40 of 5000");
        assertThat(ru).contains("Чтение: 7d, действует до 2026-12-15 10:00 UTC", "Запись: нет", "5.0 МБ",
                "будет удалена 2026-12-09 10:00 UTC", "24 ч", "Запросы MCP: 40 из 5000");
    }

    @Test
    void everyLabelExistsInBothLanguages() {
        for (String lang : List.of("en", "ru")) {
            Messages m = Messages.of(lang);
            assertThat(List.of(m.btnReadKey(), m.btnWriteKey(), m.btnExtend(), m.btnExtendNow(), m.btnMe(),
                    m.btnLanguage(), m.btnDeleteWorkspace(), m.btnStats(), m.btnHelp(), m.btnReset(), m.btnBack(),
                    m.btnCancel(), m.btnYesReset(), m.btnYesDelete(), m.ttlLabel("5h"), m.ttlLabel("1d"),
                    m.ttlLabel("7d"))).allSatisfy(label -> assertThat(label).isNotBlank());
        }
        assertThat(Messages.of("en").btnMe()).isNotEqualTo(Messages.of("ru").btnMe());
    }
}