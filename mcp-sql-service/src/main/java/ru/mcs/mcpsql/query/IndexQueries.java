package ru.mcs.mcpsql.query;

import org.springframework.stereotype.Service;
import ru.mcs.mcpsql.config.ServiceProperties;
import ru.mcs.mcpsql.workspace.WorkspaceService;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** All read-only questions the MCP tools can ask of an index; every method returns a compact text answer. */
@Service
public class IndexQueries {

    private static final int MAX_LINES = 400;
    private static final int LIST_LIMIT = 15;

    private static final String SCHEMA_NOTES = """
            notes: types, members, calls, type_deps reach their project through files.project_id; members.type_id is NULL \
            for namespace-level functions and constants (their qualified name is in members.fqn); line numbers refer to \
            files.content with \\n endings; code_fts text must be wrapped in double quotes; resolved=0 means a best-effort \
            name; PHP namespaces are separated by a backslash; api_calls lists PHP framework hooks, shortcodes and routes (see the api_calls tool).""";

    private static final Pattern JDK_PREFIX = Pattern.compile("\\bjava\\.(?:lang|util|io|sql|time|nio\\.file)\\.(?=[A-Z])");

    private record TypeRow(long id, String project, String kind, String modifiers, String path, int from, int to,
                           String doc, String simpleName, String pkg) {
    }

    @FunctionalInterface
    private interface Work {
        void run(String workspace, Connection c, Budget b) throws SQLException;
    }

    private final WorkspaceService workspaces;
    private final ServiceProperties properties;

    public IndexQueries(WorkspaceService workspaces, ServiceProperties properties) {
        this.workspaces = workspaces;
        this.properties = properties;
    }

    private String run(String workspace, Work work) {
        String resolved = workspaces.resolve(workspace);
        Budget budget = new Budget(properties.maxResponseChars());
        try (Connection c = workspaces.openReadOnly(resolved)) {
            work.run(resolved, c, budget);
        } catch (SQLException e) {
            throw new IllegalStateException("query failed: " + e.getMessage(), e);
        }
        return budget.finish();
    }

    public String indexInfo(String workspace, boolean includeSchema) {
        return run(workspace, (ws, c, b) -> {
            Map<String, String> global = meta(c, "");
            b.line("workspace: " + workspaces.displayName(ws) + " | db_id: " + global.get("db_id") + " | seq: " + global.get("seq")
                    + " | schema: " + global.get("schema_version"));
            b.line("project\tcommit\tbranch\tdirty\tindexed_at\tfiles\ttypes\tmembers\terrors\tsource\tresolve");
            List<String> slugs = new ArrayList<>();
            Jdbc.query(c, "SELECT slug FROM projects ORDER BY slug", rs -> slugs.add(rs.getString(1)));
            for (String slug : slugs) {
                Map<String, String> m = meta(c, slug);
                b.line(String.join("\t", slug, nz(m.get("git_commit_short")), nz(m.get("git_branch")),
                        nz(m.get("git_dirty")), nz(m.get("indexed_at")), nz(m.get("file_count")),
                        nz(m.get("type_count")), nz(m.get("member_count")), nz(m.get("error_count")),
                        nz(m.get("source_included")), nz(m.get("symbol_resolution"))));
            }
            for (String slug : slugs) {
                String notes = meta(c, slug).get("notes");
                if (notes != null && !notes.isBlank()) {
                    b.line("notes[" + slug + "]: " + notes);
                }
            }
            if (includeSchema) {
                b.line(schemaHint(c));
            }
        });
    }

    public String findType(String name, String project, String workspace) {
        return run(workspace, (ws, c, b) -> {
            String bare = name.strip();
            if (bare.startsWith("\\")) {
                bare = bare.substring(1);
            }
            String dotSuffix = "%." + escapeLike(bare);
            String slashSuffix = "%\\\\" + escapeLike(bare);
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT f.project_id AS project, t.fqn, t.kind, f.path, t.line_from AS from_line, t.line_to AS to_line "
                            + "FROM types t JOIN files f ON f.id = t.file_id "
                            + "WHERE (t.simple_name = ? OR t.fqn = ? OR t.fqn LIKE ? ESCAPE '\\' OR t.fqn LIKE ? ESCAPE '\\') "
                            + "AND (? IS NULL OR f.project_id = ?) "
                            + "UNION ALL "
                            + "SELECT f.project_id, m.fqn, m.kind, f.path, m.line_from, m.line_to "
                            + "FROM members m JOIN files f ON f.id = m.file_id "
                            + "WHERE m.type_id IS NULL AND m.fqn IS NOT NULL "
                            + "AND (m.name = ? OR m.fqn = ? OR m.fqn LIKE ? ESCAPE '\\') "
                            + "AND (? IS NULL OR f.project_id = ?) "
                            + "ORDER BY 1, 2 LIMIT 30")) {
                Jdbc.bind(ps, new Object[]{bare, bare, dotSuffix, slashSuffix, project, project,
                        bare, bare, slashSuffix, project, project});
                try (ResultSet rs = ps.executeQuery()) {
                    int rows = Jdbc.table(rs, b, 30);
                    if (rows == 0) {
                        b.line("no type or function matches '" + name + "'; try a shorter name or search");
                    }
                }
            }
        });
    }

    public String context(String fqn, String project, String workspace) {
        return run(workspace, (ws, c, b) -> {
            List<TypeRow> types = findExact(c, fqn, project);
            if (types.isEmpty()) {
                b.line("no type with fqn '" + fqn + "'; use find_type first");
                return;
            }
            if (types.size() > 1) {
                b.line("the fqn exists in several projects, pass 'project': "
                        + types.stream().map(TypeRow::project).toList());
                return;
            }
            TypeRow t = types.get(0);
            String pkg = t.pkg() != null ? t.pkg() : packageOf(fqn);
            b.line("type: " + fqn + " [" + t.kind() + "] " + t.project() + " " + t.path() + ":" + t.from() + "-" + t.to()
                    + (t.modifiers().isEmpty() ? "" : " " + t.modifiers()));
            if (t.doc() != null && !t.doc().isBlank()) {
                b.line("doc: " + Jdbc.cell(t.doc()));
            }
            inline(b, "supertypes:", c, "SELECT relation, COALESCE(target_fqn, target_name) FROM type_relations "
                            + "WHERE type_id = ? ORDER BY relation, 2",
                    rs -> rs.getString(1) + " " + shorten(rs.getString(2), pkg), t.id());
            inline(b, "subtypes:", c, "SELECT t2.fqn, r.relation FROM type_relations r JOIN types t2 ON t2.id = r.type_id "
                    + "WHERE r.target_fqn = ? OR (r.target_fqn IS NULL AND r.target_name = ?) ORDER BY t2.fqn LIMIT "
                    + LIST_LIMIT, rs -> shorten(rs.getString(1), pkg) + " (" + rs.getString(2) + ")", fqn, t.simpleName());

            List<String> memberLines = new ArrayList<>();
            List<String> privateFields = new ArrayList<>();
            Jdbc.query(c, "SELECT kind, modifiers, signature, line_from, line_to FROM members "
                    + "WHERE type_id = ? ORDER BY line_from", rs -> {
                String kind = rs.getString(1);
                String modifiers = rs.getString(2);
                String signature = rs.getString(3);
                if (kind.equals("FIELD") && modifiers.contains("private")) {
                    int colon = signature.indexOf(':');
                    privateFields.add(colon > 0 ? signature.substring(0, colon) : signature);
                } else {
                    memberLines.add(kind + " " + modifiers + " " + shorten(signature, pkg) + " "
                            + rs.getInt(4) + "-" + rs.getInt(5));
                }
                return true;
            }, t.id());
            if (!memberLines.isEmpty()) {
                b.line("members (kind modifiers signature lines):");
                for (String line : memberLines) {
                    if (!b.line(line)) {
                        return;
                    }
                }
            }
            if (!privateFields.isEmpty()) {
                b.line("private fields: " + String.join(", ", privateFields));
            }

            inline(b, "depends on (non-JDK):", c, "SELECT DISTINCT to_fqn FROM type_deps WHERE from_type_id = ? "
                            + "AND to_fqn NOT LIKE 'java.%' AND to_fqn NOT LIKE 'javax.%' AND to_fqn <> ? ORDER BY to_fqn",
                    rs -> shorten(rs.getString(1), pkg), t.id(), fqn);
            inline(b, "used by:", c, "SELECT DISTINCT t2.fqn FROM type_deps d JOIN types t2 ON t2.id = d.from_type_id "
                            + "JOIN files f ON f.id = t2.file_id WHERE d.to_fqn = ? AND t2.id <> ? "
                            + "AND f.kind <> 'SOURCE_TEST' ORDER BY t2.fqn LIMIT " + LIST_LIMIT,
                    rs -> shorten(rs.getString(1), pkg), fqn, t.id());
            inline(b, "used by (functions, templates):", c, "SELECT DISTINCT f.path FROM type_deps d "
                            + "JOIN files f ON f.id = d.file_id WHERE d.to_fqn = ? AND d.from_type_id IS NULL "
                            + "AND f.kind <> 'SOURCE_TEST' ORDER BY f.path LIMIT " + LIST_LIMIT,
                    rs -> rs.getString(1), fqn);
            inline(b, "resolved callers (class xN):", c, "SELECT COALESCE(ct.fqn, cm.fqn, f.path), COUNT(*) FROM calls cl "
                    + "JOIN files f ON f.id = cl.file_id LEFT JOIN members cm ON cm.id = cl.caller_member_id "
                    + "LEFT JOIN types ct ON ct.id = cm.type_id WHERE cl.callee_owner_fqn = ? "
                    + "AND COALESCE(ct.fqn, '') <> ? AND f.kind <> 'SOURCE_TEST' "
                    + "GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT " + LIST_LIMIT,
                    rs -> shorten(rs.getString(1), pkg) + " x" + rs.getInt(2), fqn, fqn);
            testUsage(b, c, fqn);
        });
    }

    public String readSource(String fqn, String member, String project, String workspace) {
        return run(workspace, (ws, c, b) -> {
            boolean wholeType = member == null || member.isBlank();
            String sql = wholeType
                    ? "SELECT f.project_id, f.path, f.content, t.line_from, t.line_to, t.fqn FROM types t "
                    + "JOIN files f ON f.id = t.file_id WHERE t.fqn = ? AND (? IS NULL OR f.project_id = ?) "
                    + "ORDER BY f.project_id LIMIT 3"
                    : "SELECT f.project_id, f.path, f.content, m.line_from, m.line_to, m.signature FROM members m "
                    + "JOIN types t ON t.id = m.type_id JOIN files f ON f.id = m.file_id "
                    + "WHERE t.fqn = ? AND m.signature LIKE ? ESCAPE '\\' AND (? IS NULL OR f.project_id = ?) "
                    + "ORDER BY f.project_id, m.line_from LIMIT 4";
            Object[] params = wholeType
                    ? new Object[]{fqn, project, project}
                    : new Object[]{fqn, escapeLike(member.strip()) + "%", project, project};
            int[] found = {0};
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                Jdbc.bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        found[0]++;
                        printSource(b, rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5),
                                rs.getString(6));
                    }
                }
            }
            if (found[0] == 0 && wholeType) {
                String function = fqn.startsWith("\\") ? fqn.substring(1) : fqn;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT f.project_id, f.path, f.content, m.line_from, m.line_to, m.signature FROM members m "
                                + "JOIN files f ON f.id = m.file_id WHERE m.type_id IS NULL AND m.kind = 'FUNCTION' "
                                + "AND (m.fqn = ? OR m.name = ?) AND (? IS NULL OR f.project_id = ?) "
                                + "ORDER BY f.project_id, f.path LIMIT 3")) {
                    Jdbc.bind(ps, new Object[]{function, function, project, project});
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            found[0]++;
                            printSource(b, rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                                    rs.getInt(5), rs.getString(6));
                        }
                    }
                }
            }
            if (found[0] == 0) {
                b.line("nothing found for " + fqn + (wholeType ? "" : " member '" + member + "'")
                        + "; check names with find_type / context");
            }
        });
    }

    public String readLines(String path, int from, int to, String project, String workspace) {
        return run(workspace, (ws, c, b) -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT f.project_id, f.path, f.content FROM files f "
                    + "WHERE f.path = ? AND (? IS NULL OR f.project_id = ?) ORDER BY f.project_id LIMIT 3")) {
                Jdbc.bind(ps, new Object[]{path, project, project});
                int found = 0;
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        found++;
                        printSource(b, rs.getString(1), rs.getString(2), rs.getString(3), from, to, null);
                    }
                }
                if (found == 0) {
                    b.line("no file with path '" + path + "'; paths are relative to the project root");
                }
            }
        });
    }

    public String search(String text, String project, int limit, String workspace) {
        return run(workspace, (ws, c, b) -> {
            int max = Math.max(1, Math.min(limit, 50));
            String quoted = "\"" + text.replace("\"", "\"\"") + "\"";
            try (PreparedStatement ps = c.prepareStatement("SELECT f.project_id AS project, f.path, "
                    + "snippet(code_fts, 1, '[', ']', '…', 12) AS snippet FROM code_fts JOIN files f ON f.id = code_fts.rowid "
                    + "WHERE code_fts MATCH ? AND (? IS NULL OR f.project_id = ?) ORDER BY f.project_id, f.path LIMIT ?")) {
                Jdbc.bind(ps, new Object[]{quoted, project, project, max});
                try (ResultSet rs = ps.executeQuery()) {
                    if (Jdbc.table(rs, b, max) == 0) {
                        b.line("no matches (full-text search covers indexed text files; source may be absent in --no-source indexes)");
                    }
                }
            }
        });
    }

    public String callers(String name, String ownerFqn, String project, String workspace) {
        return callers(name, ownerFqn, null, project, workspace);
    }

    public String callers(String name, String ownerFqn, String scope, String project, String workspace) {
        String mode = scope == null || scope.isBlank() ? "all" : scope.strip().toLowerCase(Locale.ROOT);
        if (!mode.equals("all") && !mode.equals("main") && !mode.equals("tests")) {
            throw new IllegalArgumentException("scope must be main, tests or all");
        }
        return run(workspace, (ws, c, b) -> {
            String bare = name.strip();
            if (bare.startsWith("\\")) {
                bare = bare.substring(1);
            }
            int slash = bare.lastIndexOf('\\');
            String simple = bare.substring(slash + 1);
            String qualified = slash >= 0 ? bare : null;
            String owner = blankToNull(ownerFqn);
            String where = "cl.callee_name = ? AND (? IS NULL OR cl.callee_fqn = ?) "
                    + "AND (? IS NULL OR cl.callee_owner_fqn = ?) AND (? IS NULL OR f.project_id = ?)";
            Object[] params = {simple, qualified, qualified, owner, owner, project, project};
            long[] total = new long[2];
            Jdbc.query(c, "SELECT COALESCE(SUM(f.kind <> 'SOURCE_TEST'), 0), COALESCE(SUM(f.kind = 'SOURCE_TEST'), 0) "
                    + "FROM calls cl JOIN files f ON f.id = cl.file_id WHERE " + where, rs -> {
                total[0] = rs.getLong(1);
                total[1] = rs.getLong(2);
                return true;
            }, params);
            if (total[0] + total[1] == 0) {
                b.line("no calls named '" + name + "'");
                return;
            }
            b.line("calls: " + total[0] + " in main code, " + total[1] + " in tests (scope=" + mode
                    + ", main code first, at most 100 rows)");
            String filter = mode.equals("main") ? " AND f.kind <> 'SOURCE_TEST'"
                    : mode.equals("tests") ? " AND f.kind = 'SOURCE_TEST'" : "";
            try (PreparedStatement ps = c.prepareStatement("SELECT f.project_id AS project, f.path, cl.line, "
                    + "COALESCE(ct.fqn, '') AS caller_type, COALESCE(cm.signature, '') AS caller_member, cl.resolved "
                    + "FROM calls cl JOIN files f ON f.id = cl.file_id "
                    + "LEFT JOIN members cm ON cm.id = cl.caller_member_id LEFT JOIN types ct ON ct.id = cm.type_id "
                    + "WHERE " + where + filter
                    + " ORDER BY (f.kind = 'SOURCE_TEST'), f.project_id, f.path, cl.line LIMIT 100")) {
                Jdbc.bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    if (Jdbc.table(rs, b, 100) == 0) {
                        b.line("no calls in scope '" + mode + "'");
                    }
                }
            }
        });
    }

    public String apiCalls(String name, String api, String role, String scope, String project, String workspace) {
        String mode = scope == null || scope.isBlank() ? "all" : scope.strip().toLowerCase(Locale.ROOT);
        if (!mode.equals("all") && !mode.equals("main") && !mode.equals("tests")) {
            throw new IllegalArgumentException("scope must be main, tests or all");
        }
        String roleFilter = blankToNull(role) == null ? null : role.strip().toUpperCase(Locale.ROOT);
        if (roleFilter != null && !Set.of("REGISTER", "TRIGGER", "REMOVE").contains(roleFilter)) {
            throw new IllegalArgumentException("role must be REGISTER, TRIGGER or REMOVE");
        }
        String apiArg = blankToNull(api) == null ? null : api.strip().toLowerCase(Locale.ROOT);
        String apiFilter = apiArg == null || apiArg.indexOf('.') >= 0 ? apiArg : "wp." + apiArg;
        String raw = name.strip();
        boolean wildcard = raw.indexOf('*') >= 0;
        String nameCondition = wildcard ? "a.name LIKE ? ESCAPE '\\'" : "a.name = ?";
        String nameParam = wildcard ? escapeLike(raw).replace("*", "%") : raw;
        return run(workspace, (ws, c, b) -> {
            long[] present = {0};
            Jdbc.query(c, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'api_calls'", rs -> {
                present[0] = rs.getLong(1);
                return true;
            });
            if (present[0] == 0) {
                b.line("this index has no api_calls table (older schema); index again with the current CLI");
                return;
            }
            String where = "(" + nameCondition + ") AND (? IS NULL OR a.api = ?) AND (? IS NULL OR a.role = ?) "
                    + "AND (? IS NULL OR f.project_id = ?)";
            Object[] params = {nameParam, apiFilter, apiFilter, roleFilter, roleFilter, project, project};
            List<String> totals = new ArrayList<>();
            Jdbc.query(c, "SELECT a.role, COALESCE(SUM(f.kind <> 'SOURCE_TEST'), 0), COALESCE(SUM(f.kind = 'SOURCE_TEST'), 0) "
                    + "FROM api_calls a JOIN files f ON f.id = a.file_id WHERE " + where + " GROUP BY a.role ORDER BY a.role", rs -> {
                totals.add(rs.getString(1) + ": " + rs.getLong(2) + " in main code, " + rs.getLong(3) + " in tests");
                return true;
            }, params);
            if (totals.isEmpty()) {
                b.line("no api calls match '" + name + "'");
                return;
            }
            b.line("api_calls: " + String.join("; ", totals) + " (scope=" + mode + ", main code first, at most 100 rows)");
            String filter = mode.equals("main") ? " AND f.kind <> 'SOURCE_TEST'"
                    : mode.equals("tests") ? " AND f.kind = 'SOURCE_TEST'" : "";
            try (PreparedStatement ps = c.prepareStatement("SELECT f.project_id AS project, a.api, a.role, a.name, "
                    + "COALESCE(a.target_owner || '::', '') || COALESCE(a.target, '') AS handler, a.priority, f.path, a.line, "
                    + "COALESCE(ct.fqn || '::', '') || COALESCE(cm.name, '') AS caller "
                    + "FROM api_calls a JOIN files f ON f.id = a.file_id "
                    + "LEFT JOIN members cm ON cm.id = a.caller_member_id LEFT JOIN types ct ON ct.id = cm.type_id "
                    + "WHERE " + where + filter
                    + " ORDER BY (f.kind = 'SOURCE_TEST'), a.name, a.role, f.project_id, f.path, a.line LIMIT 100")) {
                Jdbc.bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    if (Jdbc.table(rs, b, 100) == 0) {
                        b.line("no api calls in scope '" + mode + "'");
                    }
                }
            }
        });
    }

    public String sql(String query, String workspace) {
        String checked = SqlGuard.check(query);
        return run(workspace, (ws, c, b) -> {
            int maxRows = properties.sqlMaxRows();
            try (PreparedStatement ps = c.prepareStatement(checked)) {
                ps.setQueryTimeout(properties.sqlTimeoutSeconds());
                ps.setMaxRows(maxRows + 1);
                try (ResultSet rs = ps.executeQuery()) {
                    int rows = Jdbc.table(rs, b, maxRows);
                    b.line("(" + rows + " rows)");
                }
            }
        });
    }

    private interface Formatter {
        String format(ResultSet rs) throws SQLException;
    }

    private static void inline(Budget b, String title, Connection c, String sql, Formatter formatter, Object... params)
            throws SQLException {
        List<String> items = new ArrayList<>();
        Jdbc.query(c, sql, rs -> items.add(formatter.format(rs)), params);
        if (!items.isEmpty()) {
            b.line(title + " " + String.join(", ", items));
        }
    }

    private static void testUsage(Budget b, Connection c, String fqn) throws SQLException {
        long[] n = new long[2];
        Jdbc.query(c, "SELECT COUNT(*), COUNT(DISTINCT cl.file_id) FROM calls cl JOIN files f ON f.id = cl.file_id "
                + "WHERE cl.callee_owner_fqn = ? AND f.kind = 'SOURCE_TEST'", rs -> {
            n[0] = rs.getLong(1);
            n[1] = rs.getLong(2);
            return true;
        }, fqn);
        if (n[0] > 0) {
            b.line("in tests: " + n[0] + " calls in " + n[1] + " files (callers with scope=tests lists them)");
        }
    }

    private static String schemaHint(Connection c) throws SQLException {
        List<String> tables = new ArrayList<>();
        Jdbc.query(c, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\' "
                + "AND name NOT LIKE 'code\\_fts\\_%' ESCAPE '\\' ORDER BY rowid", rs -> tables.add(rs.getString(1)));
        StringBuilder out = new StringBuilder("tables:");
        for (String table : tables) {
            List<String> columns = new ArrayList<>();
            Jdbc.query(c, "SELECT name FROM pragma_table_info('" + table + "')", rs -> columns.add(rs.getString(1)));
            out.append(' ').append(table).append('(').append(String.join(",", columns)).append(')');
        }
        return out + "\n" + SCHEMA_NOTES;
    }

    private static String packageOf(String fqn) {
        StringBuilder pkg = new StringBuilder();
        for (String part : fqn.split("\\.")) {
            if (part.isEmpty() || !Character.isLowerCase(part.charAt(0))) {
                break;
            }
            if (pkg.length() > 0) {
                pkg.append('.');
            }
            pkg.append(part);
        }
        return pkg.toString();
    }

    /** Drops java.lang/util/io/sql/time/nio.file prefixes and the type's own package from class names. */
    private static String shorten(String text, String pkg) {
        String result = JDK_PREFIX.matcher(text).replaceAll("");
        if (!pkg.isEmpty()) {
            result = result.replaceAll("\\b" + Pattern.quote(pkg) + "[.\\\\](?=[A-Z])", "");
        }
        return result;
    }

    private static void section(Budget b, String title, Connection c, String sql, Formatter formatter, Object... params)
            throws SQLException {
        List<String> lines = new ArrayList<>();
        Jdbc.query(c, sql, rs -> lines.add(formatter.format(rs)), params);
        if (lines.isEmpty()) {
            return;
        }
        b.line(title);
        for (String line : lines) {
            if (!b.line(line)) {
                return;
            }
        }
    }

    private static List<TypeRow> findExact(Connection c, String fqn, String project) throws SQLException {
        List<TypeRow> rows = new ArrayList<>();
        Jdbc.query(c, "SELECT t.id, f.project_id, t.kind, t.modifiers, f.path, t.line_from, t.line_to, t.doc_summary, "
                + "t.simple_name, t.package FROM types t JOIN files f ON f.id = t.file_id WHERE t.fqn = ? "
                + "AND (? IS NULL OR f.project_id = ?) ORDER BY f.project_id", rs -> rows.add(new TypeRow(rs.getLong(1),
                rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getInt(6), rs.getInt(7),
                rs.getString(8), rs.getString(9), rs.getString(10))), fqn, project, project);
        return rows;
    }

    private static void printSource(Budget b, String project, String path, String content, int from, int to,
                                    String label) {
        String header = "// " + project + " " + path + ":" + Math.max(from, 1) + "-" + to + (label == null ? "" : " " + label);
        if (content == null) {
            b.line(header);
            b.line("// source text is not stored in this index (built with --no-source)");
            return;
        }
        String[] lines = content.split("\n", -1);
        int start = Math.max(from, 1);
        int end = Math.min(Math.min(to, lines.length), start + MAX_LINES - 1);
        if (!b.line(header + (end < to ? " (shown to line " + end + ")" : ""))) {
            return;
        }
        for (int i = start; i <= end; i++) {
            if (!b.line(lines[i - 1])) {
                return;
            }
        }
    }

    private static Map<String, String> meta(Connection c, String scope) throws SQLException {
        Map<String, String> map = new LinkedHashMap<>();
        Jdbc.query(c, "SELECT key, value FROM meta WHERE scope = ?", rs -> {
            map.put(rs.getString(1), rs.getString(2));
            return true;
        }, scope);
        return map;
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}