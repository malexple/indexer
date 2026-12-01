package ru.mcs.indexer.lang.php;

import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;
import org.treesitter.TSTreeCursor;
import org.treesitter.TreeSitterPhp;

import java.lang.ref.Reference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/** Throw-away experiment: tree-sitter-php over a directory tree. Modes: parse (parse only) or cursor (parse + walk). */
public final class PhpTreeSitterSpike {

    private static final boolean TRACE = Boolean.getBoolean("spike.trace");
    private static final Set<String> SKIPPED_DIRS = Set.of("vendor", "node_modules", ".git", ".index");

    private record Slow(String path, long millis) {
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).toAbsolutePath().normalize();
        int threads = Integer.parseInt(args[1]);
        String mode = args.length > 2 ? args[2] : "cursor";
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).filter(p -> accepted(root, p)).forEach(files::add);
        }
        System.out.println("os=" + System.getProperty("os.name") + " " + System.getProperty("os.arch")
                + ", java=" + System.getProperty("java.version") + ", files=" + files.size()
                + ", threads=" + threads + ", mode=" + mode);
        for (int pass = 1; pass <= 2; pass++) {
            run(root, files, threads, mode, pass);
        }
    }

    static boolean accepted(Path root, Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".php") && !name.endsWith(".phtml")) {
            return false;
        }
        for (Path part : root.relativize(file)) {
            if (SKIPPED_DIRS.contains(part.toString())) {
                return false;
            }
        }
        return true;
    }

    private static void run(Path root, List<Path> files, int threads, String mode, int pass) throws Exception {
        ThreadLocal<TSParser> parsers = ThreadLocal.withInitial(() -> {
            TSParser parser = new TSParser();
            parser.setLanguage(new TreeSitterPhp());
            return parser;
        });
        boolean walk = mode.equals("cursor");
        AtomicInteger rootHasError = new AtomicInteger();
        AtomicInteger withErrorNodes = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        AtomicLong nodes = new AtomicLong();
        AtomicLong bytesTotal = new AtomicLong();
        AtomicLong parseNanos = new AtomicLong();
        AtomicLong walkNanos = new AtomicLong();
        ConcurrentLinkedQueue<String> examples = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<Slow> slow = new ConcurrentLinkedQueue<>();
        long started = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (Path file : files) {
            futures.add(pool.submit(() -> {
                long t0 = System.nanoTime();
                try {
                    if (TRACE) {
                        System.out.println("parse " + root.relativize(file));
                        System.out.flush();
                    }
                    byte[] bytes = Files.readAllBytes(file);
                    bytesTotal.addAndGet(bytes.length);
                    String source = new String(bytes, StandardCharsets.UTF_8);
                    long p0 = System.nanoTime();
                    TSTree tree = parsers.get().parseString(null, source);
                    TSNode top = tree.getRootNode();
                    parseNanos.addAndGet(System.nanoTime() - p0);
                    if (top.hasError()) {
                        rootHasError.incrementAndGet();
                    }
                    if (walk) {
                        long w0 = System.nanoTime();
                        long count = 0;
                        int firstErrorRow = -1;
                        TSTreeCursor cursor = new TSTreeCursor(top);
                        boolean done = false;
                        while (!done) {
                            TSNode node = cursor.currentNode();
                            count++;
                            if (firstErrorRow < 0 && "ERROR".equals(node.getType())) {
                                firstErrorRow = node.getStartPoint().getRow() + 1;
                            }
                            if (cursor.gotoFirstChild()) {
                                continue;
                            }
                            while (!cursor.gotoNextSibling()) {
                                if (!cursor.gotoParent()) {
                                    done = true;
                                    break;
                                }
                            }
                        }
                        nodes.addAndGet(count);
                        walkNanos.addAndGet(System.nanoTime() - w0);
                        if (firstErrorRow >= 0) {
                            withErrorNodes.incrementAndGet();
                            if (examples.size() < 15) {
                                examples.add(root.relativize(file) + ":" + firstErrorRow);
                            }
                        }
                    }
                    Reference.reachabilityFence(tree);
                } catch (Exception | StackOverflowError e) {
                    failed.incrementAndGet();
                    examples.add("FAILED " + root.relativize(file) + " " + e);
                }
                slow.add(new Slow(root.relativize(file).toString(), (System.nanoTime() - t0) / 1_000_000));
            }));
        }
        for (Future<?> future : futures) {
            future.get();
        }
        pool.shutdown();
        pool.awaitTermination(1, TimeUnit.MINUTES);
        long elapsed = (System.nanoTime() - started) / 1_000_000;
        double megabytes = bytesTotal.get() / 1_048_576.0;
        System.out.printf("--- pass %d: %d ms wall, %.1f MB, parse %d ms (summed over threads), walk %d ms (summed)%n",
                pass, elapsed, megabytes, parseNanos.get() / 1_000_000, walkNanos.get() / 1_000_000);
        System.out.println("files=" + files.size() + ", rootHasError=" + rootHasError + ", withErrorNodes="
                + withErrorNodes + ", exceptions=" + failed + ", nodes=" + nodes);
        System.out.println("examples: " + examples);
        slow.stream().sorted(Comparator.comparingLong(Slow::millis).reversed()).limit(5)
                .forEach(s -> System.out.println("slow " + s.millis() + " ms " + s.path()));
    }
}
