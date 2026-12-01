package ru.mcs.indexer;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @param project  name of the project inside the database; null means "derive from the root directory name"
 * @param patchDir directory for patch-FROM-TO.sql.gz written after the run; null means "do not write a patch"
 */
public record IndexerOptions(
        Path root,
        Path out,
        Set<String> languages,
        Set<String> extensions,
        List<String> excludes,
        int maxFileKb,
        boolean incremental,
        boolean noSource,
        boolean noResolve,
        boolean stats,
        boolean verbose,
        String project,
        Path patchDir) {

    public static final Set<String> DEFAULT_EXTENSIONS = Set.of(
            "java", "gradle", "kts", "properties", "yml", "yaml", "json",
            "toml", "css", "md", "sql", "xml", "txt",
            "php", "phtml");

    public static final Set<String> KNOWN_LANGUAGES = Set.of("java", "javascript", "zig", "kotlin", "php");

    public static final Set<String> IMPLEMENTED_LANGUAGES = Set.of("java", "php");

    public static final Map<String, Set<String>> LANGUAGE_EXTENSIONS = Map.of(
            "java", Set.of("java"),
            "javascript", Set.of("js", "mjs", "cjs"),
            "zig", Set.of("zig"),
            "kotlin", Set.of("kt"),
            "php", Set.of("php", "phtml"));

    public IndexerOptions(Path root, Path out, Set<String> languages, Set<String> extensions,
                          List<String> excludes, int maxFileKb, boolean incremental, boolean noSource,
                          boolean noResolve, boolean stats, boolean verbose) {
        this(root, out, languages, extensions, excludes, maxFileKb, incremental, noSource, noResolve, stats,
                verbose, null, null);
    }

    public IndexerOptions(Path root, Path out, Set<String> languages, Set<String> extensions,
                          List<String> excludes, int maxFileKb, boolean incremental, boolean noSource,
                          boolean noResolve, boolean stats, boolean verbose, String project) {
        this(root, out, languages, extensions, excludes, maxFileKb, incremental, noSource, noResolve, stats,
                verbose, project, null);
    }
}