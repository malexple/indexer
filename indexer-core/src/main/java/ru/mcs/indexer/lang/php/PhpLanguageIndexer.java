package ru.mcs.indexer.lang.php;

import org.treesitter.TSNode;
import org.treesitter.TSParser;
import org.treesitter.TSTree;
import org.treesitter.TreeSitterPhp;
import ru.mcs.indexer.lang.FileContext;
import ru.mcs.indexer.lang.FileFacts;
import ru.mcs.indexer.lang.LanguageIndexer;

import java.lang.ref.Reference;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Parses PHP (and PHP templates with HTML) with tree-sitter and extracts types, members, functions and calls.
 * Thread-safe: every worker thread owns its parser. The native tree must stay reachable while its nodes are used,
 * hence the reachability fence.
 */
public final class PhpLanguageIndexer implements LanguageIndexer {

    private static final ThreadLocal<TSParser> PARSERS = ThreadLocal.withInitial(() -> {
        TSParser parser = new TSParser();
        parser.setLanguage(new TreeSitterPhp());
        return parser;
    });

    @Override
    public String language() {
        return "php";
    }

    @Override
    public Set<String> extensions() {
        return Set.of("php", "phtml");
    }

    @Override
    public void index(FileContext ctx, FileFacts out) {
        TSTree tree = PARSERS.get().parseString(null, ctx.content());
        try {
            TSNode root = tree.getRootNode();
            if (root.hasError()) {
                out.addError("PARSE", "php syntax error near line " + firstErrorLine(root));
            }
            PhpFactsExtractor.extract(root, ctx.content().getBytes(StandardCharsets.UTF_8), out);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            out.addError("PARSE", "php extraction failed: " + e);
        } finally {
            Reference.reachabilityFence(tree);
        }
    }

    /** Descends into the first child that contains an error; only used on the rare error path. */
    private static int firstErrorLine(TSNode root) {
        TSNode node = root;
        while (!"ERROR".equals(node.getType())) {
            TSNode next = null;
            for (int i = 0, n = node.getChildCount(); i < n; i++) {
                TSNode child = node.getChild(i);
                if (child.hasError()) {
                    next = child;
                    break;
                }
            }
            if (next == null) {
                break;
            }
            node = next;
        }
        return node.getStartPoint().getRow() + 1;
    }
}
