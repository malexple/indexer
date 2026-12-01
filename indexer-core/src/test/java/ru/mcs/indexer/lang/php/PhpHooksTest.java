package ru.mcs.indexer.lang.php;

import org.junit.jupiter.api.Test;
import ru.mcs.indexer.lang.FileContext;
import ru.mcs.indexer.lang.FileFacts;
import ru.mcs.indexer.lang.FileFacts.ApiCallRow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class PhpHooksTest {

    private static final String SOURCE = "<?php\n"
            + "namespace Plugin;\n\n"
            + "class Boot {\n"
            + "    public function __construct() {\n"
            + "        add_action( 'init', array( $this, 'setup' ), 20 );\n"
            + "        add_filter( \"the_content\", [ self::class, 'wrap' ] );\n"
            + "        add_action( 'wp_ajax_' . $kind, 'handle_ajax' );\n"
            + "        add_action( \"save_post_{$type}\", function () {} );\n"
            + "    }\n"
            + "    public function setup() { do_action( 'plugin_ready', $this ); }\n"
            + "}\n\n"
            + "function register() {\n"
            + "    add_shortcode( 'gallery', 'gallery_sc' );\n"
            + "    remove_action( 'init', 'old_cb' );\n"
            + "    $t = apply_filters( 'the_title', $t );\n"
            + "    register_rest_route( 'wp/v2', '/things', [] );\n"
            + "}\n";

    private static FileFacts index(String source) {
        FileFacts facts = new FileFacts();
        new PhpLanguageIndexer().index(new FileContext("plugin.php", source, "SOURCE_MAIN"), facts);
        return facts;
    }

    @Test
    void hooksShortcodesAndRoutesAreRecorded() {
        FileFacts facts = index(SOURCE);

        assertThat(facts.errors()).isEmpty();
        assertThat(facts.apiCalls())
                .extracting(ApiCallRow::api, ApiCallRow::role, ApiCallRow::name, ApiCallRow::dynamic,
                        ApiCallRow::target, ApiCallRow::targetOwner, ApiCallRow::priority)
                .containsExactlyInAnyOrder(
                        tuple("wp.action", "REGISTER", "init", false, "setup", "Plugin\\Boot", 20),
                        tuple("wp.filter", "REGISTER", "the_content", false, "wrap", "Plugin\\Boot", 10),
                        tuple("wp.action", "REGISTER", "wp_ajax_{$kind}", true, "handle_ajax", null, 10),
                        tuple("wp.action", "REGISTER", "save_post_{$type}", true, "{closure}", null, 10),
                        tuple("wp.action", "TRIGGER", "plugin_ready", false, null, null, null),
                        tuple("wp.shortcode", "REGISTER", "gallery", false, "gallery_sc", null, null),
                        tuple("wp.action", "REMOVE", "init", false, "old_cb", null, 10),
                        tuple("wp.filter", "TRIGGER", "the_title", false, null, null, null),
                        tuple("wp.rest", "REGISTER", "wp/v2/things", false, null, null, null));
    }

    @Test
    void theCallingMemberIsRecorded() {
        FileFacts facts = index(SOURCE);

        ApiCallRow trigger = facts.apiCalls().stream().filter(a -> a.name().equals("plugin_ready")).findFirst().orElseThrow();
        ApiCallRow shortcode = facts.apiCalls().stream().filter(a -> a.name().equals("gallery")).findFirst().orElseThrow();

        assertThat(facts.members().get(trigger.callerLocal()).name()).isEqualTo("setup");
        assertThat(facts.members().get(shortcode.callerLocal()).name()).isEqualTo("register");
        assertThat(trigger.line()).isEqualTo(11);
    }

    @Test
    void ordinaryCallsAreNotApiCalls() {
        assertThat(index("<?php\nfunction f() { strlen('x'); add_something('a'); }\n").apiCalls()).isEmpty();
    }
}
