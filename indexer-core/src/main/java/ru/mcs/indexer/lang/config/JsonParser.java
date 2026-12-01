package ru.mcs.indexer.lang.config;

/**
 * JSON and JSONC (comments, trailing commas, a leading BOM) flattened to the same key paths as YamlParser,
 * with line numbers. Hand-written so that JSON no longer depends on what YAML accepts (escaped slashes,
 * comments) and the core keeps its small dependency set. Lenient on purpose: this is an index, not a validator.
 */
final class JsonParser {

    private static final int MAX_EMIT_DEPTH = 64;
    private static final int MAX_NESTING = 1000;

    private final String text;
    private final int length;
    private final ConfigLanguageIndexer.Sink sink;
    private int pos;
    private int line = 1;

    private JsonParser(String text, ConfigLanguageIndexer.Sink sink) {
        this.text = text;
        this.length = text.length();
        this.sink = sink;
    }

    static void parse(String content, ConfigLanguageIndexer.Sink sink) {
        new JsonParser(content, sink).run();
    }

    private void run() {
        if (length > 0 && text.charAt(0) == '\uFEFF') {
            pos = 1;
        }
        skipBlank();
        if (pos >= length) {
            return;
        }
        value("", line, true, 0);
        skipBlank();
        if (pos < length) {
            throw error("unexpected content after the top-level value");
        }
    }

    private void value(String path, int entryLine, boolean emit, int depth) {
        if (depth > MAX_NESTING) {
            throw error("nesting is too deep");
        }
        boolean live = emit && depth <= MAX_EMIT_DEPTH && !sink.full();
        char c = text.charAt(pos);
        if (c == '{') {
            object(path, live, depth);
        } else if (c == '[') {
            array(path, live, depth);
        } else {
            String scalar = c == '"' ? string() : bare();
            if (live && !path.isEmpty()) {
                sink.add(path, scalar, entryLine);
            }
        }
    }

    private void object(String path, boolean live, int depth) {
        pos++;
        while (true) {
            skipBlank();
            if (pos >= length) {
                throw error("unterminated object");
            }
            char c = text.charAt(pos);
            if (c == '}') {
                pos++;
                return;
            }
            if (c == ',') {
                pos++;
                continue;
            }
            int keyLine = line;
            String key = c == '"' ? string() : bare();
            skipBlank();
            if (pos >= length || text.charAt(pos) != ':') {
                throw error("expected ':' after a key");
            }
            pos++;
            skipBlank();
            if (pos >= length) {
                throw error("unterminated object");
            }
            String child = live ? (path.isEmpty() ? key : path + "." + key) : "";
            value(child, keyLine, live, depth + 1);
        }
    }

    private void array(String path, boolean live, int depth) {
        pos++;
        int index = 0;
        while (true) {
            skipBlank();
            if (pos >= length) {
                throw error("unterminated array");
            }
            char c = text.charAt(pos);
            if (c == ']') {
                pos++;
                return;
            }
            if (c == ',') {
                pos++;
                continue;
            }
            String child = live ? path + "[" + index + "]" : "";
            value(child, line, live, depth + 1);
            index++;
        }
    }

    private String string() {
        pos++;
        StringBuilder out = new StringBuilder();
        while (pos < length) {
            char c = text.charAt(pos++);
            if (c == '"') {
                return out.toString();
            }
            if (c == '\n') {
                line++;
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (pos >= length) {
                break;
            }
            char e = text.charAt(pos++);
            switch (e) {
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> pos = unicode(out, pos);
                case '\n' -> line++;
                default -> out.append(e);
            }
        }
        throw error("unterminated string");
    }

    private int unicode(StringBuilder out, int from) {
        if (from + 4 <= length) {
            try {
                out.append((char) Integer.parseInt(text.substring(from, from + 4), 16));
                return from + 4;
            } catch (NumberFormatException e) {
                // keep the text as written
            }
        }
        out.append('u');
        return from;
    }

    private String bare() {
        int start = pos;
        while (pos < length) {
            char c = text.charAt(pos);
            if (Character.isWhitespace(c) || c == ',' || c == ']' || c == '}' || c == ':') {
                break;
            }
            pos++;
        }
        if (pos == start) {
            throw error("unexpected character '" + text.charAt(pos) + "'");
        }
        return text.substring(start, pos);
    }

    private void skipBlank() {
        while (pos < length) {
            char c = text.charAt(pos);
            if (c == '\n') {
                line++;
                pos++;
            } else if (Character.isWhitespace(c)) {
                pos++;
            } else if (c == '/' && pos + 1 < length && text.charAt(pos + 1) == '/') {
                while (pos < length && text.charAt(pos) != '\n') {
                    pos++;
                }
            } else if (c == '/' && pos + 1 < length && text.charAt(pos + 1) == '*') {
                int end = text.indexOf("*/", pos + 2);
                if (end < 0) {
                    throw error("unterminated comment");
                }
                for (int i = pos; i < end; i++) {
                    if (text.charAt(i) == '\n') {
                        line++;
                    }
                }
                pos = end + 2;
            } else {
                return;
            }
        }
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException("json: " + message + " at line " + line);
    }
}
