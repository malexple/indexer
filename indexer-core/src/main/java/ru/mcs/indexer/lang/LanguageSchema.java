package ru.mcs.indexer.lang;

import java.util.List;

/**
 * What a language adds to the database schema. Contributions are static: they apply to every database
 * regardless of --lang, so that all databases of one schema_version have the same set of tables.
 */
public interface LanguageSchema {

    /** CREATE TABLE / CREATE INDEX IF NOT EXISTS statements; may reference files(id). */
    default List<String> ddl() {
        return List.of();
    }

    /**
     * DELETE statements run by Db.wipeProject with foreign_keys = OFF, before the files rows are removed.
     * Each takes exactly one parameter, the project slug (see Schema.PROJECT_FILES).
     */
    default List<String> wipeStatements() {
        return List.of();
    }

    /** Tables counted by --stats. */
    default List<String> statTables() {
        return List.of();
    }

    /** Markdown appended to the QUERIES.md copy written next to the database. */
    default String queriesDocFragment() {
        return "";
    }
}
