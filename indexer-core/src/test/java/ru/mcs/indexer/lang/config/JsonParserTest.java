package ru.mcs.indexer.lang.config;

import org.junit.jupiter.api.Test;
import ru.mcs.indexer.lang.FileContext;
import ru.mcs.indexer.lang.FileFacts;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class JsonParserTest {

    private static FileFacts index(String content) {
        FileFacts facts = new FileFacts();
        new ConfigLanguageIndexer().index(new FileContext("data.json", content, "RESOURCE"), facts);
        return facts;
    }

    private static List<String> entries(FileFacts facts) {
        return facts.configs().stream().map(c -> c.keyPath() + "|" + c.value() + "|" + c.line()).toList();
    }

    @Test
    void escapedSlashesAndUnicodeAreDecoded() {
        FileFacts facts = index("{\"u\":\"https:\\/\\/x.org\",\"n\":\"\\u041f\"}");
        assertThat(facts.errors()).isEmpty();
        assertThat(entries(facts)).containsExactly("u|https://x.org|1", "n|П|1");
    }

    @Test
    void commentsAndTrailingCommasAreAccepted() {
        FileFacts facts = index("// c\n{\n  /* x */ \"a\": 1,\n  \"b\": [1, 2,],\n}\n");
        assertThat(facts.errors()).isEmpty();
        assertThat(entries(facts)).containsExactly("a|1|3", "b[0]|1|4", "b[1]|2|4");
    }

    @Test
    void emptyContainersProduceNoRowsAndNullIsAValue() {
        FileFacts facts = index("{\"a\": {}, \"b\": [], \"c\": null, \"d\": \"\"}");
        assertThat(entries(facts)).containsExactly("c|null|1", "d||1");
    }

    @Test
    void nestedKeysUseTheLineOfTheKey() {
        FileFacts facts = index("{\n  \"a\": {\n    \"b\": true\n  }\n}\n");
        assertThat(entries(facts)).containsExactly("a.b|true|3");
    }

    @Test
    void topLevelArrayAndBomWork() {
        assertThat(entries(index("[{\"x\":1}]"))).containsExactly("[0].x|1|1");
        assertThat(entries(index("\uFEFF{\"a\":1}"))).containsExactly("a|1|1");
    }

    @Test
    void blankFileIsNotAnError() {
        FileFacts facts = index("  \n");
        assertThat(facts.errors()).isEmpty();
        assertThat(facts.configs()).isEmpty();
    }

    @Test
    void brokenJsonIsReportedNotThrown() {
        FileFacts facts = index("{\"a\": [1, 2");
        assertThat(facts.errors()).isNotEmpty();
        assertThat(facts.errors().get(0).stage()).isEqualTo("PARSE");
    }
}
