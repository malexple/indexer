package ru.mcs.indexer.lang;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Registry of all language schema contributions and the pure functions that merge them into the core lists. */
public final class LanguageSchemas {

    /** Every known contribution; languages add themselves here. */
    public static final List<LanguageSchema> ALL = List.of(new ru.mcs.indexer.lang.php.PhpSchema());

    private static final String FILES_DELETE = "DELETE FROM files WHERE project_id = ?";

    private LanguageSchemas() {
    }

    /** Contributed DDL goes before the last base statement (the schema_version insert). */
    public static List<String> composeDdl(List<String> base, List<LanguageSchema> all) {
        List<String> extra = collect(all, LanguageSchema::ddl);
        if (extra.isEmpty()) {
            return base;
        }
        List<String> result = new ArrayList<>(base.subList(0, base.size() - 1));
        result.addAll(extra);
        result.add(base.get(base.size() - 1));
        return List.copyOf(result);
    }

    /** Contributed deletes go right before the files rows are deleted, while the project's file ids still exist. */
    public static List<String> composeWipe(List<String> base, List<LanguageSchema> all) {
        List<String> extra = collect(all, LanguageSchema::wipeStatements);
        if (extra.isEmpty()) {
            return base;
        }
        int index = base.indexOf(FILES_DELETE);
        if (index < 0) {
            throw new IllegalStateException("base wipe list has no '" + FILES_DELETE + "' statement");
        }
        List<String> result = new ArrayList<>(base.subList(0, index));
        result.addAll(extra);
        result.addAll(base.subList(index, base.size()));
        return List.copyOf(result);
    }

    public static List<String> composeStatTables(List<String> base, List<LanguageSchema> all) {
        List<String> result = new ArrayList<>(base);
        for (String table : collect(all, LanguageSchema::statTables)) {
            if (!result.contains(table)) {
                result.add(table);
            }
        }
        return List.copyOf(result);
    }

    public static String queriesFragments(List<LanguageSchema> all) {
        StringBuilder out = new StringBuilder();
        for (LanguageSchema schema : all) {
            String fragment = schema.queriesDocFragment();
            if (fragment != null && !fragment.isBlank()) {
                out.append(fragment);
                if (!fragment.endsWith("\n")) {
                    out.append('\n');
                }
            }
        }
        return out.toString();
    }

    public static String queriesFragments() {
        return queriesFragments(ALL);
    }

    private static List<String> collect(List<LanguageSchema> all, Function<LanguageSchema, List<String>> part) {
        List<String> result = new ArrayList<>();
        for (LanguageSchema schema : all) {
            result.addAll(part.apply(schema));
        }
        return result;
    }
}
