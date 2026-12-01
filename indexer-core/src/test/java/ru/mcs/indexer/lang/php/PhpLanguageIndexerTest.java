package ru.mcs.indexer.lang.php;

import org.junit.jupiter.api.Test;
import ru.mcs.indexer.lang.FileContext;
import ru.mcs.indexer.lang.FileFacts;

import static org.assertj.core.api.Assertions.assertThat;

class PhpLanguageIndexerTest {

    private static FileFacts index(String source) {
        FileFacts facts = new FileFacts();
        new PhpLanguageIndexer().index(new FileContext("a.php", source, "SOURCE_MAIN"), facts);
        return facts;
    }

    @Test
    void validPhpParsesWithoutErrors() {
        assertThat(index("<?php\nnamespace App;\nclass A { public function f(int $x): int { return $x + 1; } }\n"
                + "function g() { return f(1); }\n").errors()).isEmpty();
    }

    @Test
    void htmlTemplatesWithEmbeddedPhpParse() {
        assertThat(index("<html><body><?php if ($a) { ?><b>x</b><?php } ?></body></html>\n").errors()).isEmpty();
    }

    @Test
    void modernSyntaxThatTheOldGrammarRejectedParses() {
        String source = "<?php\nuse Redis as NativeRedis;\nenum Suit: string { case A = 'a'; }\n"
                + "class A { private ?array $x = null; function f() { $f = static fn($v) => $v; "
                + "$o = new class extends A {}; return self::ITEMS['a']; } }\n";
        assertThat(index(source).errors()).isEmpty();
    }

    @Test
    void syntaxErrorsAreReportedNotThrown() {
        FileFacts facts = index("<?php class { ;\n");
        assertThat(facts.errors()).hasSize(1);
        assertThat(facts.errors().get(0).stage()).isEqualTo("PARSE");
        assertThat(facts.errors().get(0).message()).startsWith("php syntax error near line");
    }
}
