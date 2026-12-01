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

class PhpQueriesTest {

    @TempDir
    Path tmp;

    private void write(Path root, String rel, String content) throws IOException {
        Path file = root.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private IndexQueries upload() throws Exception {
        Path root = tmp.resolve("site");
        write(root, "src/Query.php", "<?php\nclass Query {\n    public function run() {}\n}\n");
        write(root, "src/funcs.php", "<?php\nfunction get_things() {\n    $q = new Query();\n    return $q->run();\n}\n");
        write(root, "src/Page.php", "<?php\nclass Page {\n    public function show() {\n        $q = new Query();\n"
                + "        $q->run();\n    }\n}\n");
        write(root, "tests/QueryTest.php", "<?php\nclass QueryTest {\n    public function testRun() {\n"
                + "        $q = new Query();\n        $q->run();\n    }\n}\n");
        Path db = tmp.resolve("client/index.db");
        IndexerOptions options = new IndexerOptions(root, db, Set.of("php"), IndexerOptions.DEFAULT_EXTENSIONS,
                List.of(), 500, false, false, false, false, false, "site", null);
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
    void callersSplitMainCodeFromTests() throws Exception {
        IndexQueries queries = upload();

        String all = queries.callers("Query", null, null, null, null);
        assertThat(all).contains("calls: 2 in main code, 1 in tests");
        assertThat(all.indexOf("src/funcs.php")).isLessThan(all.indexOf("tests/QueryTest.php"));

        String main = queries.callers("Query", null, "main", null, null);
        assertThat(main).contains("src/funcs.php", "src/Page.php").doesNotContain("tests/QueryTest.php");

        String tests = queries.callers("Query", null, "tests", null, null);
        assertThat(tests).contains("tests/QueryTest.php").doesNotContain("src/funcs.php");

        assertThatThrownBy(() -> queries.callers("Query", null, "bogus", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void contextShowsFunctionUsersAndSummarisesTests() throws Exception {
        IndexQueries queries = upload();

        String context = queries.context("Query", null, null);
        assertThat(context).contains("used by: Page", "used by (functions, templates): src/funcs.php",
                "get_things x1", "Page x1", "in tests: 1 calls in 1 files");
        assertThat(context).doesNotContain("QueryTest");
    }
}
