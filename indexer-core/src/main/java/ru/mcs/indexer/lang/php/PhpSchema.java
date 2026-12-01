package ru.mcs.indexer.lang.php;

import ru.mcs.indexer.db.Schema;
import ru.mcs.indexer.lang.LanguageSchema;

import java.util.List;

/** The api_calls table: hooks, shortcodes, routes and other framework registrations found in PHP code. */
public final class PhpSchema implements LanguageSchema {

    @Override
    public List<String> ddl() {
        return List.of(
                """
                CREATE TABLE IF NOT EXISTS api_calls (
                  id INTEGER PRIMARY KEY,
                  file_id INTEGER NOT NULL REFERENCES files(id) ON DELETE CASCADE,
                  caller_member_id INTEGER REFERENCES members(id) ON DELETE CASCADE,
                  api TEXT NOT NULL,
                  role TEXT NOT NULL,
                  name TEXT NOT NULL,
                  is_dynamic INTEGER NOT NULL DEFAULT 0,
                  target TEXT,
                  target_owner TEXT,
                  priority INTEGER,
                  line INTEGER NOT NULL
                )""",
                "CREATE INDEX IF NOT EXISTS idx_api_name ON api_calls(name, api)",
                "CREATE INDEX IF NOT EXISTS idx_api_file ON api_calls(file_id)",
                "CREATE INDEX IF NOT EXISTS idx_api_caller ON api_calls(caller_member_id)");
    }

    @Override
    public List<String> wipeStatements() {
        return List.of("DELETE FROM api_calls WHERE file_id IN (" + Schema.PROJECT_FILES + ")");
    }

    @Override
    public List<String> statTables() {
        return List.of("api_calls");
    }

    @Override
    public String queriesDocFragment() {
        return """
                ## PHP hooks and framework API

                `api_calls(id, file_id, caller_member_id, api, role, name, is_dynamic, target, target_owner, priority, line)`
                lists calls of known framework functions in PHP code (bundled `php-api.csv`; add your own lines in a file
                named by the `INDEXER_PHP_API_FILE` environment variable). `api` is `wp.action`, `wp.filter`,
                `wp.shortcode`, `wp.rest`, ...; `role` is `REGISTER` (add_action, add_filter, ...), `TRIGGER`
                (do_action, apply_filters, ...) or `REMOVE`. A name built at run time has `is_dynamic = 1` and `{$var}`
                placeholders. `target` and `target_owner` describe the callback (`array($this, 'save')` gives `save` and
                the class; a closure gives `{closure}`); `priority` is 10 when omitted and NULL when not a number.

                Who handles a hook and who fires it:

                ```sql
                SELECT f.path, a.line, a.role, a.target_owner, a.target, a.priority
                FROM api_calls a JOIN files f ON f.id = a.file_id
                WHERE a.api = 'wp.action' AND a.name = 'save_post' ORDER BY a.role, f.path;
                ```
                """;
    }
}
