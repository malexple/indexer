package ru.mcs.indexer.lang.php;

import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSQuery;
import org.treesitter.TSQueryCapture;
import org.treesitter.TSQueryCursor;
import org.treesitter.TSQueryMatch;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterPhp;

import java.lang.ref.Reference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Stream;

/** Throw-away experiment: compile cost of tree-sitter queries and execution with one shared query. */
public final class PhpTreeSitterQuerySpike {

    private static final String[] FIELD_PATTERNS = {
            "(namespace_definition name: (namespace_name) @namespace)",
            "(class_declaration name: (name) @class)",
            "(interface_declaration name: (name) @interface)",
            "(trait_declaration name: (name) @trait)",
            "(enum_declaration name: (name) @enum)",
            "(method_declaration name: (name) @method)",
            "(function_definition name: (name) @function)",
            "(function_call_expression function: [(name) (qualified_name)] @call)",
            "(member_call_expression name: (name) @member_call)",
            "(scoped_call_expression name: (name) @static_call)",
            "(object_creation_expression [(name) (qualified_name)] @new)"
    };

    private static final String[] SIMPLE_PATTERNS = {
            "(namespace_definition) @namespace",
            "(class_declaration) @class",
            "(interface_declaration) @interface",
            "(trait_declaration) @trait",
            "(enum_declaration) @enum",
            "(method_declaration) @method",
            "(function_definition) @function",
            "(function_call_expression) @call",
            "(member_call_expression) @member_call",
            "(scoped_call_expression) @static_call",
            "(object_creation_expression) @new"
    };

    private static final Map<String, String> NAME_FIELD = Map.of(
            "namespace", "name", "class", "name", "interface", "name", "trait", "name", "enum", "name",
            "method", "name", "function", "name", "call", "function", "member_call", "name", "static_call", "name");

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        int threads = Integer.parseInt(args[1]);
        TreeSitterPhp language = new TreeSitterPhp();

        System.out.println("== compile time, single thread ==");
        for (String pattern : FIELD_PATTERNS) {
            timeCompile("field ", language, pattern);
        }
        for (String pattern : SIMPLE_PATTERNS) {
            timeCompile("simple", language, pattern);
        }
        long c0 = System.nanoTime();
        TSQuery shared = new TSQuery(language, String.join("\n", SIMPLE_PATTERNS));
        System.out.println("combined simple query: " + (System.nanoTime() - c0) / 1_000_000 + " ms");

        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).filter(p -> PhpTreeSitterSpike.accepted(root, p)).forEach(files::add);
        }
        System.out.println("files=" + files.size() + ", threads=" + threads);
        for (int pass = 1; pass <= 2; pass++) {
            run(files, threads, pass, shared);
        }
    }

    private static void timeCompile(String label, TreeSitterPhp language, String pattern) {
        long t0 = System.nanoTime();
        try {
            new TSQuery(language, pattern);
            System.out.println(label + " " + (System.nanoTime() - t0) / 1_000_000 + " ms  " + pattern);
        } catch (Exception e) {
            System.out.println(label + " FAILED " + pattern + " -> " + e);
        }
    }

    private static void run(List<Path> files, int threads, int pass, TSQuery shared) throws Exception {
        ThreadLocal<TSParser> parsers = ThreadLocal.withInitial(() -> {
            TSParser parser = new TSParser();
            parser.setLanguage(new TreeSitterPhp());
            return parser;
        });
        Map<String, LongAdder> counts = new ConcurrentHashMap<>();
        Map<String, List<String>> samples = new ConcurrentHashMap<>();
        AtomicLong parseNanos = new AtomicLong();
        AtomicLong queryNanos = new AtomicLong();
        List<String> errors = new CopyOnWriteArrayList<>();
        long started = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (Path file : files) {
            futures.add(pool.submit(() -> {
                try {
                    byte[] bytes = Files.readAllBytes(file);
                    long p0 = System.nanoTime();
                    TSTree tree = parsers.get().parseString(null, new String(bytes, StandardCharsets.UTF_8));
                    TSNode top = tree.getRootNode();
                    parseNanos.addAndGet(System.nanoTime() - p0);
                    long q0 = System.nanoTime();
                    TSQueryCursor cursor = new TSQueryCursor();
                    cursor.exec(shared, top);
                    TSQueryMatch match = new TSQueryMatch();
                    while (cursor.nextMatch(match)) {
                        for (TSQueryCapture capture : match.getCaptures()) {
                            String name = shared.getCaptureNameForId(capture.getIndex());
                            TSNode node = capture.getNode();
                            String field = NAME_FIELD.get(name);
                            TSNode target = field != null ? node.getChildByFieldName(field) : node.getNamedChild(0);
                            if (target == null || target.isNull()) {
                                continue;
                            }
                            int from = target.getStartByte();
                            int to = target.getEndByte();
                            String text = new String(bytes, from, to - from, StandardCharsets.UTF_8);
                            counts.computeIfAbsent(name, k -> new LongAdder()).increment();
                            List<String> list = samples.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>());
                            if (list.size() < 4) {
                                list.add(text);
                            }
                        }
                    }
                    queryNanos.addAndGet(System.nanoTime() - q0);
                    Reference.reachabilityFence(tree);
                } catch (Exception | StackOverflowError e) {
                    errors.add(file + " " + e);
                }
            }));
        }
        for (Future<?> future : futures) {
            future.get();
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        System.out.printf("--- pass %d: %d ms wall, parse %d ms, queries %d ms (summed over threads)%n",
                pass, elapsed, parseNanos.get() / 1_000_000, queryNanos.get() / 1_000_000);
        new TreeMap<>(counts).forEach((name, count) -> System.out.println(name + "=" + count + " e.g. " + samples.get(name)));
        System.out.println("errors=" + errors.size() + (errors.isEmpty() ? "" : " " + errors.subList(0, Math.min(3, errors.size()))));
    }
}
