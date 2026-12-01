package ru.mcs.mcpsql;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.mcs.indexer.IndexerApp;
import ru.mcs.indexer.IndexerOptions;
import ru.mcs.indexer.files.GitRunner;
import ru.mcs.indexer.util.Log;
import ru.mcs.mcpsql.config.ServiceProperties;
import ru.mcs.mcpsql.query.IndexQueries;
import ru.mcs.mcpsql.workspace.WorkspaceService;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiCallsQueriesTest {

    @TempDir
    Path tmp;

    private void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private IndexQueries upload() throws Exception {
        Path root = tmp.resolve("plugin");
        write(root, "src/plugin.php", "<?php\nclass Boot {\n    public function __construct() {\n"
                + "        add_action( 'init', array( $this, 'setup' ), 20 );\n    }\n"
                + "    public function setup() { do_action( 'plugin_ready' ); }\n}\n"
                + "add_filter( 'the_content', 'wrap_content' );\n");
        write(root, "tests/HookTest.php", "<?php\nclass HookTest {\n    function t() { add_action( 'init', 'test_cb' ); }\n}\n");
        Path db = tmp.resolve("client/index.db");
        IndexerOptions options = new IndexerOptions(root, db, Set.of("php"), IndexerOptions.DEFAULT_EXTENSIONS,
                List.of(), 500, false, false, false, false, false, "plugin", null);
        PrintStream sink = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        IndexerApp.run(options, new Log(false, sink, sink), GitRunner.disabled());

        ServiceProperties properties = new ServiceProperties(tmp.resolve("data"), "r", "w", 8000, 3, 200, 50);
        WorkspaceService workspaces = new WorkspaceService(properties);
        try (InputStream in = Files.newInputStream(db)) {
            workspaces.putDatabase("ws", in);
        }
        return new IndexQueries(workspaces, properties);
    }

    @Test
    void handlersAndTriggersAreListedMainCodeFirst() throws Exception {
        IndexQueries queries = upload();

        String init = queries.apiCalls("init", null, null, null, null, null);
        assertThat(init).contains("REGISTER: 1 in main code, 1 in tests", "Boot::setup", "Boot::__construct", "test_cb");
        assertThat(init.indexOf("src/plugin.php")).isLessThan(init.indexOf("tests/HookTest.php"));

        assertThat(queries.apiCalls("plugin_ready", null, "trigger", null, null, null))
                .contains("TRIGGER: 1 in main code, 0 in tests", "Boot::setup");
        assertThat(queries.apiCalls("init", null, null, "main", null, null)).doesNotContain("tests/HookTest.php");
        assertThat(queries.apiCalls("init", null, null, "tests", null, null)).doesNotContain("src/plugin.php");
    }

    @Test
    void wildcardsAndTheApiFilterNarrowTheAnswer() throws Exception {
        IndexQueries queries = upload();

        assertThat(queries.apiCalls("the_*", null, null, null, null, null)).contains("the_content", "wrap_content");
        String filters = queries.apiCalls("*", "filter", null, null, null, null);
        assertThat(filters).contains("the_content").doesNotContain("plugin_ready");
        assertThat(queries.apiCalls("nothing_here", null, null, null, null, null)).contains("no api calls match");
    }

    @Test
    void badArgumentsAreRefused() throws Exception {
        IndexQueries queries = upload();

        assertThatThrownBy(() -> queries.apiCalls("init", null, null, "bogus", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> queries.apiCalls("init", null, "nope", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
