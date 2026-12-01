package ru.mcs.indexer.lang.php;

import org.treesitter.TSNode;
import org.treesitter.TSQuery;
import org.treesitter.TSQueryCapture;
import org.treesitter.TSQueryCursor;
import org.treesitter.TSQueryMatch;
import org.treesitter.TreeSitterPhp;
import ru.mcs.indexer.lang.FileFacts;
import ru.mcs.indexer.lang.FileFacts.CallRow;
import ru.mcs.indexer.lang.FileFacts.ImportRow;
import ru.mcs.indexer.lang.FileFacts.MemberRow;
import ru.mcs.indexer.lang.FileFacts.RelationRow;
import ru.mcs.indexer.lang.FileFacts.TypeRow;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a tree-sitter PHP tree into FileFacts. One shared query finds the declarations and calls; class bodies are
 * read through their children. One instance per file; not thread-safe, the shared query is.
 */
final class PhpFactsExtractor {

    private static final String PATTERN = String.join("\n",
            "(namespace_definition) @namespace",
            "(namespace_use_declaration) @use",
            "(class_declaration) @class",
            "(interface_declaration) @interface",
            "(trait_declaration) @trait",
            "(enum_declaration) @enum",
            "(function_definition) @function",
            "(function_call_expression) @call",
            "(member_call_expression) @member_call",
            "(nullsafe_member_call_expression) @member_call",
            "(scoped_call_expression) @static_call",
            "(object_creation_expression) @new");

    private static final Pattern USE_CLAUSE = Pattern.compile(
            "^\\s*(?:function\\s+|const\\s+)?\\\\?([^\\s]+?)(?:\\s+as\\s+([^\\s]+))?\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final class Holder {
        static final TSQuery QUERY = new TSQuery(new TreeSitterPhp(), PATTERN);
    }

    private record Hit(int start, TSNode node) {
    }

    private record Ref(String fqn, boolean resolved) {
    }

    private record TypeScope(int local, String fqn, int start, int end, String parentFqn, boolean parentResolved) {
    }

    private record MemberScope(int local, int start, int end) {
    }

    private record NamespaceScope(int start, int end, String name, boolean braced) {
    }

    private final byte[] bytes;
    private final FileFacts facts;
    private final Map<String, String> classImports = new HashMap<>();
    private final Map<String, String> functionImports = new HashMap<>();
    private final List<NamespaceScope> namespaces = new ArrayList<>();
    private final List<TypeScope> typeScopes = new ArrayList<>();
    private final List<MemberScope> memberScopes = new ArrayList<>();

    private PhpFactsExtractor(byte[] bytes, FileFacts facts) {
        this.bytes = bytes;
        this.facts = facts;
    }

    static void extract(TSNode root, byte[] bytes, FileFacts facts) {
        new PhpFactsExtractor(bytes, facts).run(root);
    }

    private void run(TSNode root) {
        Map<String, List<Hit>> hits = collect(root);
        for (Hit hit : hits.getOrDefault("namespace", List.of())) {
            readNamespace(hit.node());
        }
        for (Hit hit : hits.getOrDefault("use", List.of())) {
            readUse(hit.node());
        }
        for (String kind : List.of("class", "interface", "trait", "enum")) {
            for (Hit hit : hits.getOrDefault(kind, List.of())) {
                readType(kind.toUpperCase(Locale.ROOT), hit.node());
            }
        }
        for (Hit hit : hits.getOrDefault("function", List.of())) {
            readFunction(hit.node());
        }
        for (Hit hit : hits.getOrDefault("call", List.of())) {
            readFunctionCall(hit.node());
        }
        for (Hit hit : hits.getOrDefault("member_call", List.of())) {
            readMemberCall(hit.node());
        }
        for (Hit hit : hits.getOrDefault("static_call", List.of())) {
            readStaticCall(hit.node());
        }
        for (Hit hit : hits.getOrDefault("new", List.of())) {
            readNew(hit.node());
        }
    }

    private Map<String, List<Hit>> collect(TSNode root) {
        TSQuery query = Holder.QUERY;
        Map<String, List<Hit>> hits = new HashMap<>();
        TSQueryCursor cursor = new TSQueryCursor();
        cursor.exec(query, root);
        TSQueryMatch match = new TSQueryMatch();
        while (cursor.nextMatch(match)) {
            for (TSQueryCapture capture : match.getCaptures()) {
                TSNode node = capture.getNode();
                hits.computeIfAbsent(query.getCaptureNameForId(capture.getIndex()), k -> new ArrayList<>())
                        .add(new Hit(node.getStartByte(), node));
            }
        }
        for (List<Hit> list : hits.values()) {
            list.sort(Comparator.comparingInt(Hit::start));
        }
        return hits;
    }

    // ---- namespaces and imports ----

    private void readNamespace(TSNode node) {
        TSNode name = field(node, "name");
        namespaces.add(new NamespaceScope(node.getStartByte(), node.getEndByte(),
                name == null ? "" : text(name), field(node, "body") != null));
    }

    private String namespaceAt(int pos) {
        String result = "";
        for (NamespaceScope scope : namespaces) {
            if (scope.start() > pos) {
                break;
            }
            if (!scope.braced() || pos <= scope.end()) {
                result = scope.name();
            }
        }
        return result;
    }

    private void readUse(TSNode declaration) {
        boolean function = false;
        boolean constant = false;
        String prefix = "";
        for (int i = 0, n = declaration.getChildCount(); i < n; i++) {
            TSNode child = declaration.getChild(i);
            String type = child.getType();
            if (type.equals("function")) {
                function = true;
            } else if (type.equals("const")) {
                constant = true;
            } else if (type.equals("namespace_name")) {
                prefix = text(child).replaceFirst("^\\\\", "") + "\\";
            } else if (type.equals("namespace_use_clause")) {
                addUseClause(child, "", function, constant);
            } else if (type.startsWith("namespace_use_group")) {
                for (int j = 0, m = child.getChildCount(); j < m; j++) {
                    TSNode clause = child.getChild(j);
                    if (clause.getType().contains("clause")) {
                        addUseClause(clause, prefix, function, constant);
                    }
                }
            }
        }
    }

    private void addUseClause(TSNode clause, String prefix, boolean function, boolean constant) {
        Matcher matcher = USE_CLAUSE.matcher(text(clause));
        if (!matcher.matches()) {
            return;
        }
        String fqn = prefix + matcher.group(1);
        String alias = matcher.group(2) != null ? matcher.group(2) : lastSegment(fqn);
        String key = alias.toLowerCase(Locale.ROOT);
        if (function) {
            functionImports.put(key, fqn);
        } else if (!constant) {
            classImports.put(key, fqn);
        }
        facts.addImport(new ImportRow(fqn, function || constant, false, line(clause)));
    }

    private Ref resolveClass(String name, int pos) {
        if (name.startsWith("\\")) {
            return new Ref(name.substring(1), true);
        }
        int sep = name.indexOf('\\');
        String first = sep < 0 ? name : name.substring(0, sep);
        String imported = classImports.get(first.toLowerCase(Locale.ROOT));
        if (imported != null) {
            return new Ref(sep < 0 ? imported : imported + name.substring(sep), true);
        }
        String namespace = namespaceAt(pos);
        return namespace.isEmpty() ? new Ref(name, true) : new Ref(namespace + "\\" + name, false);
    }

    private Ref resolveFunction(String name, int pos) {
        if (name.startsWith("\\")) {
            return new Ref(name.substring(1), true);
        }
        int sep = name.indexOf('\\');
        if (sep < 0) {
            String imported = functionImports.get(name.toLowerCase(Locale.ROOT));
            if (imported != null) {
                return new Ref(imported, true);
            }
            return new Ref(name, namespaceAt(pos).isEmpty());
        }
        return resolveClass(name, pos);
    }

    // ---- types and members ----

    private void readType(String kind, TSNode node) {
        TSNode nameNode = field(node, "name");
        if (nameNode == null) {
            return;
        }
        String name = text(nameNode);
        int start = node.getStartByte();
        String namespace = namespaceAt(start);
        String fqn = namespace.isEmpty() ? name : namespace + "\\" + name;
        List<String> modifiers = new ArrayList<>();
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            String type = node.getChild(i).getType();
            if (type.equals("abstract_modifier") || type.equals("final_modifier") || type.equals("readonly_modifier")) {
                modifiers.add(text(node.getChild(i)).toLowerCase(Locale.ROOT));
            }
        }
        int local = facts.addType(new TypeRow(-1, fqn, name, namespace, kind, String.join(" ", modifiers), true,
                line(node), endLine(node), docBefore(start)));
        String parentFqn = null;
        boolean parentResolved = false;
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            TSNode child = node.getChild(i);
            String relation = switch (child.getType()) {
                case "base_clause" -> "EXTENDS";
                case "class_interface_clause" -> "IMPLEMENTS";
                default -> null;
            };
            if (relation == null) {
                continue;
            }
            for (int j = 0, m = child.getChildCount(); j < m; j++) {
                TSNode target = child.getChild(j);
                if (isName(target)) {
                    String written = text(target);
                    Ref ref = resolveClass(written, start);
                    facts.addRelation(new RelationRow(local, relation, written, ref.fqn(), ref.resolved()));
                    facts.addDep(local, ref.fqn(), relation, ref.resolved());
                    if (relation.equals("EXTENDS") && parentFqn == null) {
                        parentFqn = ref.fqn();
                        parentResolved = ref.resolved();
                    }
                }
            }
        }
        typeScopes.add(new TypeScope(local, fqn, start, node.getEndByte(), parentFqn, parentResolved));
        readBody(local, field(node, "body"), start);
    }

    private void readBody(int typeLocal, TSNode body, int typeStart) {
        if (body == null) {
            return;
        }
        for (int i = 0, n = body.getChildCount(); i < n; i++) {
            TSNode member = body.getChild(i);
            switch (member.getType()) {
                case "method_declaration" -> readMethod(typeLocal, member);
                case "property_declaration" -> readProperty(typeLocal, member);
                case "const_declaration" -> readConstant(typeLocal, member);
                case "enum_case" -> readCase(typeLocal, member);
                case "use_declaration" -> readTraitUse(typeLocal, member, typeStart);
                default -> {
                }
            }
        }
    }

    private void readMethod(int typeLocal, TSNode node) {
        TSNode nameNode = field(node, "name");
        if (nameNode == null) {
            return;
        }
        String name = text(nameNode);
        String returnType = typeText(field(node, "return_type"));
        String signature = name + compactParameters(field(node, "parameters")) + (returnType == null ? "" : ":" + returnType);
        int local = facts.addMember(new MemberRow(typeLocal, "METHOD", name, signature, returnType, modifiers(node),
                line(node), endLine(node), docBefore(node.getStartByte())));
        memberScopes.add(new MemberScope(local, node.getStartByte(), node.getEndByte()));
    }

    private void readProperty(int typeLocal, TSNode node) {
        String type = typeText(field(node, "type"));
        String modifiers = modifiers(node);
        String doc = docBefore(node.getStartByte());
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            TSNode element = node.getChild(i);
            if (!element.getType().equals("property_element")) {
                continue;
            }
            for (int j = 0, m = element.getChildCount(); j < m; j++) {
                TSNode variable = element.getChild(j);
                if (variable.getType().equals("variable_name")) {
                    String name = text(variable);
                    facts.addMember(new MemberRow(typeLocal, "FIELD", name, name + (type == null ? "" : ":" + type),
                            type, modifiers, line(element), endLine(element), doc));
                    break;
                }
            }
        }
    }

    private void readConstant(int typeLocal, TSNode node) {
        String modifiers = modifiers(node);
        String doc = docBefore(node.getStartByte());
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            TSNode element = node.getChild(i);
            if (!element.getType().equals("const_element")) {
                continue;
            }
            for (int j = 0, m = element.getChildCount(); j < m; j++) {
                if (element.getChild(j).getType().equals("name")) {
                    String name = text(element.getChild(j));
                    facts.addMember(new MemberRow(typeLocal, "CONSTANT", name, name, null, modifiers,
                            line(element), endLine(element), doc));
                    break;
                }
            }
        }
    }

    private void readCase(int typeLocal, TSNode node) {
        TSNode name = field(node, "name");
        if (name != null) {
            String text = text(name);
            facts.addMember(new MemberRow(typeLocal, "ENUM_CASE", text, text, null, "", line(node), endLine(node),
                    docBefore(node.getStartByte())));
        }
    }

    private void readTraitUse(int typeLocal, TSNode node, int pos) {
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            TSNode target = node.getChild(i);
            if (isName(target)) {
                String written = text(target);
                Ref ref = resolveClass(written, pos);
                facts.addRelation(new RelationRow(typeLocal, "USES_TRAIT", written, ref.fqn(), ref.resolved()));
                facts.addDep(typeLocal, ref.fqn(), "TRAIT", ref.resolved());
            }
        }
    }

    private void readFunction(TSNode node) {
        TSNode nameNode = field(node, "name");
        if (nameNode == null) {
            return;
        }
        String name = text(nameNode);
        String namespace = namespaceAt(node.getStartByte());
        String returnType = typeText(field(node, "return_type"));
        String signature = name + compactParameters(field(node, "parameters")) + (returnType == null ? "" : ":" + returnType);
        int local = facts.addMember(new MemberRow(-1, "FUNCTION", name, signature, returnType, "", line(node), endLine(node),
                docBefore(node.getStartByte()), namespace.isEmpty() ? name : namespace + "\\" + name));
        memberScopes.add(new MemberScope(local, node.getStartByte(), node.getEndByte()));
    }

    // ---- calls ----

    private void readFunctionCall(TSNode node) {
        TSNode function = field(node, "function");
        if (function == null || !isName(function)) {
            return;
        }
        String written = text(function);
        Ref ref = resolveFunction(written, node.getStartByte());
        addCall(node, "FUNCTION", lastSegment(written), null, ref.resolved(), ref.fqn());
        readApiCall(node, lastSegment(written));
    }

    // ---- framework API calls (hooks, shortcodes, routes) ----

    private record Literal(String value, boolean dynamic) {
    }

    private void readApiCall(TSNode call, String functionName) {
        PhpApiCatalog.Entry entry = PhpApiCatalog.defaults().find(functionName);
        if (entry == null) {
            return;
        }
        List<TSNode> args = arguments(call);
        StringBuilder name = new StringBuilder();
        boolean dynamic = false;
        boolean joined = entry.nameArgs().length > 1;
        for (int index : entry.nameArgs()) {
            if (index >= args.size()) {
                return;
            }
            Literal part = literal(args.get(index));
            dynamic |= part.dynamic();
            String value = joined ? part.value().replaceAll("^/+|/+$", "") : part.value();
            if (name.length() > 0 && !value.isEmpty()) {
                name.append('/');
            }
            name.append(value);
        }
        if (name.length() == 0) {
            return;
        }
        String targetName = null;
        String targetOwner = null;
        if (entry.targetArg() >= 0 && entry.targetArg() < args.size()) {
            String[] target = target(args.get(entry.targetArg()), call.getStartByte());
            targetOwner = target[0];
            targetName = target[1];
        }
        Integer priority = null;
        if (entry.priorityArg() >= 0) {
            priority = entry.priorityArg() < args.size() ? integer(args.get(entry.priorityArg())) : Integer.valueOf(10);
        }
        facts.addApiCall(new FileFacts.ApiCallRow(callerAt(call.getStartByte()), entry.api(), entry.role(),
                name.toString(), dynamic, targetName, targetOwner, priority, line(call)));
    }

    private List<TSNode> arguments(TSNode call) {
        List<TSNode> result = new ArrayList<>();
        TSNode list = field(call, "arguments");
        if (list == null) {
            return result;
        }
        for (int i = 0, n = list.getNamedChildCount(); i < n; i++) {
            TSNode child = list.getNamedChild(i);
            if (child.getType().equals("comment")) {
                continue;
            }
            if (child.getType().equals("argument")) {
                int count = child.getNamedChildCount();
                if (count == 0) {
                    continue;
                }
                child = child.getNamedChild(count - 1);
            }
            result.add(child);
        }
        return result;
    }

    private Literal literal(TSNode node) {
        String raw = text(node);
        String type = node.getType();
        if (type.contains("string") && raw.length() >= 2 && (raw.charAt(0) == '\'' || raw.charAt(0) == '"')
                && raw.charAt(raw.length() - 1) == raw.charAt(0)) {
            String inner = raw.substring(1, raw.length() - 1);
            if (raw.charAt(0) == '\'') {
                return new Literal(inner.replace("\\'", "'").replace("\\\\", "\\"), false);
            }
            return new Literal(inner, inner.indexOf('$') >= 0);
        }
        if (type.equals("binary_expression")) {
            String joined = concatenation(node);
            if (joined != null) {
                return new Literal(joined, true);
            }
        }
        return new Literal(raw.strip(), true);
    }

    private String concatenation(TSNode node) {
        TSNode operator = field(node, "operator");
        TSNode left = field(node, "left");
        TSNode right = field(node, "right");
        if (operator == null || left == null || right == null || !text(operator).equals(".")) {
            return null;
        }
        return concatPart(left) + concatPart(right);
    }

    private String concatPart(TSNode node) {
        if (node.getType().equals("binary_expression")) {
            String nested = concatenation(node);
            if (nested != null) {
                return nested;
            }
        }
        Literal literal = literal(node);
        return node.getType().contains("string") || !literal.dynamic() ? literal.value() : "{" + literal.value() + "}";
    }

    private Integer integer(TSNode node) {
        try {
            return Integer.valueOf(text(node).strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Returns {owner, name} of a callback argument. */
    private String[] target(TSNode node, int pos) {
        String type = node.getType();
        if (type.contains("anonymous_function") || type.equals("arrow_function")) {
            return new String[]{null, "{closure}"};
        }
        if (type.equals("array_creation_expression")) {
            List<TSNode> items = new ArrayList<>();
            for (int i = 0, n = node.getNamedChildCount(); i < n; i++) {
                TSNode element = node.getNamedChild(i);
                if (element.getType().equals("array_element_initializer") && element.getNamedChildCount() > 0) {
                    items.add(element.getNamedChild(element.getNamedChildCount() - 1));
                }
            }
            if (items.size() == 2) {
                return new String[]{callbackOwner(items.get(0), pos), literal(items.get(1)).value()};
            }
        }
        Literal literal = literal(node);
        if (!literal.dynamic()) {
            int sep = literal.value().indexOf("::");
            if (sep > 0) {
                return new String[]{absolute(literal.value().substring(0, sep)), literal.value().substring(sep + 2)};
            }
        }
        String value = literal.value();
        return new String[]{null, value.length() > 120 ? value.substring(0, 120) : value};
    }

    private String callbackOwner(TSNode node, int pos) {
        String raw = text(node).strip();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.equals("$this") || lower.equals("self::class") || lower.equals("static::class")) {
            TypeScope type = enclosingType(pos);
            return type == null ? null : type.fqn();
        }
        if (lower.endsWith("::class")) {
            return resolveClass(raw.substring(0, raw.length() - 7), pos).fqn();
        }
        Literal literal = literal(node);
        return !literal.dynamic() && !literal.value().isEmpty() ? absolute(literal.value()) : null;
    }

    private static String absolute(String name) {
        return name.startsWith("\\") ? name.substring(1) : name;
    }

    private int callerAt(int pos) {
        int caller = -1;
        int best = Integer.MAX_VALUE;
        for (MemberScope scope : memberScopes) {
            if (scope.start() <= pos && pos <= scope.end() && scope.end() - scope.start() < best) {
                best = scope.end() - scope.start();
                caller = scope.local();
            }
        }
        return caller;
    }

    private void readMemberCall(TSNode node) {
        TSNode name = field(node, "name");
        if (name == null || !name.getType().equals("name")) {
            return;
        }
        String owner = null;
        boolean resolved = false;
        TSNode object = field(node, "object");
        if (object != null && text(object).equals("$this")) {
            TypeScope type = enclosingType(node.getStartByte());
            if (type != null) {
                owner = type.fqn();
                resolved = true;
            }
        }
        addCall(node, "METHOD", text(name), owner, resolved, null);
    }

    private void readStaticCall(TSNode node) {
        TSNode name = field(node, "name");
        if (name == null || !name.getType().equals("name")) {
            return;
        }
        int pos = node.getStartByte();
        TSNode scope = field(node, "scope");
        String owner = null;
        boolean resolved = false;
        if (scope != null) {
            String written = text(scope);
            String lower = written.toLowerCase(Locale.ROOT);
            if (lower.equals("self") || lower.equals("static") || lower.equals("parent")) {
                TypeScope type = enclosingType(pos);
                if (type != null) {
                    owner = lower.equals("parent") ? type.parentFqn() : type.fqn();
                    resolved = owner != null && (!lower.equals("parent") || type.parentResolved());
                }
            } else if (isName(scope)) {
                Ref ref = resolveClass(written, pos);
                owner = ref.fqn();
                resolved = ref.resolved();
            }
        }
        addCall(node, "STATIC", text(name), owner, resolved, null);
        addTypeDep(pos, owner, "STATIC", resolved);
    }

    private void readNew(TSNode node) {
        TSNode target = null;
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            if (isName(node.getChild(i))) {
                target = node.getChild(i);
                break;
            }
        }
        if (target == null) {
            return;
        }
        String written = text(target);
        Ref ref = resolveClass(written, node.getStartByte());
        addCall(node, "NEW", lastSegment(written), ref.fqn(), ref.resolved(), null);
        addTypeDep(node.getStartByte(), ref.fqn(), "NEW", ref.resolved());
    }

    private void addCall(TSNode node, String kind, String name, String owner, boolean resolved, String calleeFqn) {
        int caller = -1;
        int best = Integer.MAX_VALUE;
        int pos = node.getStartByte();
        for (MemberScope scope : memberScopes) {
            if (scope.start() <= pos && pos <= scope.end() && scope.end() - scope.start() < best) {
                best = scope.end() - scope.start();
                caller = scope.local();
            }
        }
        facts.addCall(new CallRow(caller, kind, name, owner, null, resolved, line(node), calleeFqn));
    }

    private void addTypeDep(int pos, String target, String kind, boolean resolved) {
        if (target == null) {
            return;
        }
        TypeScope type = enclosingType(pos);
        if (type == null || !type.fqn().equals(target)) {
            facts.addDep(type == null ? -1 : type.local(), target, kind, resolved);
        }
    }

    private TypeScope enclosingType(int pos) {
        TypeScope result = null;
        for (TypeScope scope : typeScopes) {
            if (scope.start() <= pos && pos <= scope.end()
                    && (result == null || scope.end() - scope.start() < result.end() - result.start())) {
                result = scope;
            }
        }
        return result;
    }

    // ---- text helpers ----

    private static TSNode field(TSNode node, String name) {
        TSNode child = node.getChildByFieldName(name);
        return child == null || child.isNull() ? null : child;
    }

    private static boolean isName(TSNode node) {
        String type = node.getType();
        return type.equals("name") || type.equals("qualified_name");
    }

    private String text(TSNode node) {
        return new String(bytes, node.getStartByte(), node.getEndByte() - node.getStartByte(), StandardCharsets.UTF_8);
    }

    private static int line(TSNode node) {
        return node.getStartPoint().getRow() + 1;
    }

    private static int endLine(TSNode node) {
        return node.getEndPoint().getRow() + 1;
    }

    private static String lastSegment(String name) {
        return name.substring(name.lastIndexOf('\\') + 1);
    }

    private String modifiers(TSNode node) {
        List<String> result = new ArrayList<>();
        boolean visibility = false;
        for (int i = 0, n = node.getChildCount(); i < n; i++) {
            String type = node.getChild(i).getType();
            switch (type) {
                case "visibility_modifier" -> {
                    visibility = true;
                    result.add(text(node.getChild(i)).toLowerCase(Locale.ROOT));
                }
                case "var_modifier" -> {
                    visibility = true;
                    result.add("public");
                }
                case "static_modifier", "abstract_modifier", "final_modifier", "readonly_modifier" ->
                        result.add(text(node.getChild(i)).toLowerCase(Locale.ROOT));
                default -> {
                }
            }
        }
        if (!visibility) {
            result.add(0, "public");
        }
        return String.join(" ", result);
    }

    private String compactParameters(TSNode parameters) {
        if (parameters == null) {
            return "()";
        }
        String compact = text(parameters).replaceAll("\\s+", " ").replace("( ", "(").replace(" )", ")");
        return compact.length() > 300 ? compact.substring(0, 300) : compact;
    }

    private String typeText(TSNode type) {
        if (type == null) {
            return null;
        }
        String text = text(type).replaceAll("\\s+", " ").trim();
        if (text.startsWith(":")) {
            text = text.substring(1).trim();
        }
        return text.isEmpty() ? null : text;
    }

    /** First sentence of the docblock that ends right before the declaration, or null. */
    private String docBefore(int start) {
        int p = start - 1;
        while (p >= 0 && (bytes[p] == ' ' || bytes[p] == '\t' || bytes[p] == '\n' || bytes[p] == '\r')) {
            p--;
        }
        if (p < 4 || bytes[p] != '/' || bytes[p - 1] != '*') {
            return null;
        }
        for (int i = p - 2; i >= 0; i--) {
            if (bytes[i] == '/' && bytes[i + 1] == '*') {
                if (bytes[i + 2] != '*') {
                    return null;
                }
                return summary(new String(bytes, i, p + 1 - i, StandardCharsets.UTF_8));
            }
        }
        return null;
    }

    static String summary(String comment) {
        String body = comment;
        if (body.startsWith("/**")) {
            body = body.substring(3);
        }
        if (body.endsWith("*/")) {
            body = body.substring(0, body.length() - 2);
        }
        StringBuilder out = new StringBuilder();
        for (String raw : body.split("\n")) {
            String line = raw.strip();
            while (line.startsWith("*")) {
                line = line.substring(1).strip();
            }
            if (line.startsWith("@") || (line.isEmpty() && out.length() > 0)) {
                break;
            }
            if (!line.isEmpty()) {
                if (out.length() > 0) {
                    out.append(' ');
                }
                out.append(line);
            }
        }
        String result = out.toString().strip();
        int sentence = result.indexOf(". ");
        if (sentence >= 0) {
            result = result.substring(0, sentence + 1);
        }
        if (result.length() > 240) {
            result = result.substring(0, 240);
        }
        return result.isEmpty() ? null : result;
    }
}
