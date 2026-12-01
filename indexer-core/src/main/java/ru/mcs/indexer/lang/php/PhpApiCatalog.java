package ru.mcs.indexer.lang.php;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Known framework functions (WordPress hooks and the like): bundled php-api.csv plus an optional extra file. */
final class PhpApiCatalog {

    record Entry(String function, String api, String role, int[] nameArgs, int targetArg, int priorityArg) {
    }

    static final String EXTRA_FILE_ENV = "INDEXER_PHP_API_FILE";
    private static final String RESOURCE = "/php-api.csv";
    private static final Set<String> ROLES = Set.of("REGISTER", "TRIGGER", "REMOVE");

    private static final class Holder {
        static final PhpApiCatalog INSTANCE = load();
    }

    private final Map<String, Entry> entries;

    private PhpApiCatalog(Map<String, Entry> entries) {
        this.entries = entries;
    }

    static PhpApiCatalog defaults() {
        return Holder.INSTANCE;
    }

    Entry find(String functionName) {
        return entries.get(functionName.toLowerCase(Locale.ROOT));
    }

    static Map<String, Entry> parse(Iterable<String> lines, boolean strict) {
        Map<String, Entry> result = new HashMap<>();
        for (String line : lines) {
            String text = line.strip();
            if (text.isEmpty() || text.startsWith("#")) {
                continue;
            }
            try {
                String[] f = text.split(",", -1);
                if (f.length != 6) {
                    throw new IllegalArgumentException("expected 6 fields");
                }
                String function = f[0].strip().toLowerCase(Locale.ROOT);
                String api = f[1].strip();
                String role = f[2].strip().toUpperCase(Locale.ROOT);
                if (function.isEmpty() || api.isEmpty()) {
                    throw new IllegalArgumentException("empty function or api");
                }
                if (!ROLES.contains(role)) {
                    throw new IllegalArgumentException("unknown role " + f[2].strip());
                }
                String[] names = f[3].strip().split("\\+");
                int[] nameArgs = new int[names.length];
                for (int i = 0; i < names.length; i++) {
                    nameArgs[i] = Integer.parseInt(names[i].strip());
                    if (nameArgs[i] < 0) {
                        throw new IllegalArgumentException("negative name argument");
                    }
                }
                result.put(function, new Entry(function, api, role, nameArgs,
                        Integer.parseInt(f[4].strip()), Integer.parseInt(f[5].strip())));
            } catch (IllegalArgumentException e) {
                if (strict) {
                    throw new IllegalArgumentException("php-api line '" + text + "': " + e.getMessage(), e);
                }
                System.err.println("indexer: php api: skipped '" + text + "': " + e.getMessage());
            }
        }
        return result;
    }

    private static PhpApiCatalog load() {
        Map<String, Entry> entries = new HashMap<>();
        try (InputStream in = PhpApiCatalog.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + RESOURCE);
            }
            entries.putAll(parse(new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList(), true));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String extra = System.getenv(EXTRA_FILE_ENV);
        if (extra != null && !extra.isBlank()) {
            try {
                entries.putAll(parse(Files.readAllLines(Path.of(extra.strip()), StandardCharsets.UTF_8), false));
            } catch (IOException | RuntimeException e) {
                System.err.println("indexer: cannot read " + EXTRA_FILE_ENV + " (" + extra + "): " + e.getMessage());
            }
        }
        return new PhpApiCatalog(Map.copyOf(entries));
    }
}
