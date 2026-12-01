package ru.mcs.indexer.lang.php;

import org.junit.jupiter.api.Test;
import ru.mcs.indexer.lang.FileContext;
import ru.mcs.indexer.lang.FileFacts;
import ru.mcs.indexer.lang.FileFacts.CallRow;
import ru.mcs.indexer.lang.FileFacts.MemberRow;
import ru.mcs.indexer.lang.FileFacts.RelationRow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class PhpFactsExtractorTest {

    private static final String SOURCE = "<?php\n"
            + "namespace App\\Models;\n\n"
            + "use Vendor\\Base as Parent_;\n"
            + "use Vendor\\Contracts\\Jsonable;\n\n"
            + "/**\n * A user. Second sentence.\n */\n"
            + "final class User extends Parent_ implements Jsonable {\n"
            + "    use Greets;\n"
            + "    public const ROLE = 'admin';\n"
            + "    private ?array $tags = null;\n"
            + "    /** Returns the name. */\n"
            + "    public function name(string $prefix = ''): string {\n"
            + "        helper($prefix);\n"
            + "        $this->save();\n"
            + "        return self::format(parent::name());\n"
            + "    }\n"
            + "    protected static function format($x) { return new Formatter($x); }\n"
            + "}\n\n"
            + "function helper($x) { return strtoupper($x); }\n";

    private static FileFacts index(String source) {
        FileFacts facts = new FileFacts();
        new PhpLanguageIndexer().index(new FileContext("a.php", source, "SOURCE_MAIN"), facts);
        return facts;
    }

    private static MemberRow member(FileFacts facts, String name) {
        return facts.members().stream().filter(m -> m.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void typeWithRelationsAndImports() {
        FileFacts facts = index(SOURCE);
        assertThat(facts.errors()).isEmpty();
        assertThat(facts.types()).hasSize(1);
        FileFacts.TypeRow type = facts.types().get(0);
        assertThat(type.fqn()).isEqualTo("App\\Models\\User");
        assertThat(type.simpleName()).isEqualTo("User");
        assertThat(type.packageName()).isEqualTo("App\\Models");
        assertThat(type.kind()).isEqualTo("CLASS");
        assertThat(type.modifiers()).isEqualTo("final");
        assertThat(type.docSummary()).isEqualTo("A user.");
        assertThat(facts.relations())
                .extracting(RelationRow::relation, RelationRow::targetFqn, RelationRow::resolved)
                .containsExactlyInAnyOrder(
                        tuple("EXTENDS", "Vendor\\Base", true),
                        tuple("IMPLEMENTS", "Vendor\\Contracts\\Jsonable", true),
                        tuple("USES_TRAIT", "App\\Models\\Greets", false));
        assertThat(facts.imports()).extracting(FileFacts.ImportRow::name)
                .containsExactly("Vendor\\Base", "Vendor\\Contracts\\Jsonable");
    }

    @Test
    void membersAndFunctions() {
        FileFacts facts = index(SOURCE);
        assertThat(member(facts, "ROLE").kind()).isEqualTo("CONSTANT");
        MemberRow tags = member(facts, "$tags");
        assertThat(tags.kind()).isEqualTo("FIELD");
        assertThat(tags.modifiers()).isEqualTo("private");
        assertThat(tags.signature()).isEqualTo("$tags:?array");
        MemberRow name = member(facts, "name");
        assertThat(name.kind()).isEqualTo("METHOD");
        assertThat(name.modifiers()).isEqualTo("public");
        assertThat(name.signature()).isEqualTo("name(string $prefix = ''):string");
        assertThat(name.docSummary()).isEqualTo("Returns the name.");
        assertThat(member(facts, "format").modifiers()).isEqualTo("protected static");
        MemberRow helper = member(facts, "helper");
        assertThat(helper.kind()).isEqualTo("FUNCTION");
        assertThat(helper.typeLocal()).isEqualTo(-1);
        assertThat(helper.fqn()).isEqualTo("App\\Models\\helper");
    }

    @Test
    void callsKnowTheirCallerAndOwner() {
        FileFacts facts = index(SOURCE);
        assertThat(facts.calls())
                .extracting(CallRow::callKind, CallRow::calleeName, CallRow::calleeOwnerFqn, CallRow::resolved)
                .contains(
                        tuple("METHOD", "save", "App\\Models\\User", true),
                        tuple("STATIC", "format", "App\\Models\\User", true),
                        tuple("STATIC", "name", "Vendor\\Base", true),
                        tuple("NEW", "Formatter", "App\\Models\\Formatter", false),
                        tuple("FUNCTION", "helper", null, false),
                        tuple("FUNCTION", "strtoupper", null, false));
        CallRow helperCall = facts.calls().stream().filter(c -> c.calleeName().equals("helper")).findFirst().orElseThrow();
        assertThat(facts.members().get(helperCall.callerLocal()).name()).isEqualTo("name");
        CallRow upper = facts.calls().stream().filter(c -> c.calleeName().equals("strtoupper")).findFirst().orElseThrow();
        assertThat(facts.members().get(upper.callerLocal()).name()).isEqualTo("helper");
    }

    @Test
    void functionsInsideConditionalsAreFound() {
        FileFacts facts = index("<?php\nif ( ! function_exists( 'x' ) ) {\n\tfunction x() { return 1; }\n}\n");
        assertThat(facts.errors()).isEmpty();
        MemberRow x = member(facts, "x");
        assertThat(x.kind()).isEqualTo("FUNCTION");
        assertThat(x.fqn()).isEqualTo("x");
        assertThat(facts.calls()).extracting(CallRow::calleeName).contains("function_exists");
    }

    @Test
    void offsetsStayCorrectAfterNonAsciiText() {
        FileFacts facts = index("<?php\n// \u043f\u0440\u0438\u0432\u0435\u0442 \u043c\u0438\u0440 \u00e9\u00e8\n"
                + "class Z { function f() { return strlen('x'); } }\n");
        assertThat(facts.types()).extracting(FileFacts.TypeRow::simpleName).containsExactly("Z");
        assertThat(facts.members()).extracting(MemberRow::name).containsExactly("f");
        assertThat(facts.calls()).extracting(CallRow::calleeName).containsExactly("strlen");
    }
}
