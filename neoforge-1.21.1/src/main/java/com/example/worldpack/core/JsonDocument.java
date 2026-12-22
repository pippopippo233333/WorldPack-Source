package com.example.worldpack.core;

import com.example.worldpack.core.TomlDocument.Entry;
import com.example.worldpack.core.TomlDocument.Kind;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A JSON or JSON5 config held as <b>text</b>, with where each value sits in it.
 *
 * <p>The same idea as {@link TomlDocument}: an edit replaces the characters of one value and leaves
 * every other one alone, so comments, order, indentation and trailing commas survive. Parsing with
 * Gson and writing it back would lose the comments, which are the only documentation there is while
 * the mod is not loaded, and would refuse most JSON5 to begin with.
 *
 * <p>Objects become sections. An array is one read-only setting: which element is which is not
 * something a one-line prompt can show. A file this cannot read from its first character to its last
 * is not offered at all, because a value found by guesswork is a value written to the wrong place.
 */
final class JsonDocument {

    /** Settings are small. Anything bigger is data, and would be scanned on every click. */
    private static final int MAX_CHARS = 1 << 20;
    private static final int MAX_DEPTH = 64;
    /** The menu sends a setting's whole name, and its packet has room for 256 characters. */
    private static final int MAX_NAME = 200;

    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

    private String text;
    private List<Entry> entries;
    /** Start and end of each entry's value; {@link Entry#line} is the index into this. */
    private List<int[]> spans;

    JsonDocument(String text) throws IOException {
        this.text = text;
        index();
    }

    List<Entry> entries() {
        return this.entries;
    }

    String text() {
        return this.text;
    }

    static boolean isNumber(String value) {
        return NUMBER.matcher(value).matches();
    }

    /** Replaces one value, and finds everything again: what follows it has moved. */
    void set(Entry entry, String raw) throws IOException {
        int[] span = this.spans.get(entry.line());
        String before = this.text;
        this.text = before.substring(0, span[0]) + raw + before.substring(span[1]);
        try {
            index();
        } catch (IOException e) {
            this.text = before;
            index();
            throw e;
        }
    }

    private void index() throws IOException {
        if (this.text.length() > MAX_CHARS) throw new IOException("too large to be a settings file");
        Reader reader = new Reader(this.text);
        reader.document();
        this.entries = reader.entries;
        this.spans = reader.spans;
    }

    // ------------------------------------------------------------------ strings

    /** A string as a person reads it, or null when it holds something a text box cannot. */
    static String unquote(String raw) {
        StringBuilder out = new StringBuilder();
        for (int i = 1; i < raw.length() - 1; i++) {
            char c = raw.charAt(i);
            if (c == '\\') {
                c = raw.charAt(++i);
                if (c == 'u') {
                    if (i + 4 >= raw.length()) return null;
                    try {
                        c = (char) Integer.parseInt(raw.substring(i + 1, i + 5), 16);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                    i += 4;
                } else if (Character.isLetterOrDigit(c) || c == '\n' || c == '\r') {
                    // \n, \t, \x41, a line continued on the next: none survives a one-line box.
                    return null;
                }
            }
            if (Character.isISOControl(c)) return null;
            out.append(c);
        }
        return out.toString();
    }

    /** The other way, in the quotes the file already uses. */
    static String quote(String value, char mark) {
        StringBuilder out = new StringBuilder().append(mark);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == mark || c == '\\') out.append('\\').append(c);
            else if (Character.isISOControl(c)) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        return out.append(mark).toString();
    }

    // ------------------------------------------------------------------ reading

    private static final class Reader {

        private final String s;
        private int at;
        private final List<Entry> entries = new ArrayList<>();
        private final List<int[]> spans = new ArrayList<>();
        private final Set<String> names = new HashSet<>();
        /** Comments since the last value, for the key that follows them. */
        private final StringBuilder comment = new StringBuilder();
        /** The entry just read, while still on its line: a comment there is about it. */
        private int sameLine = -1;

        private Reader(String s) {
            this.s = s;
        }

        private void document() throws IOException {
            if (this.s.startsWith("\uFEFF")) this.at = 1;
            space();
            if (peek() != '{') throw bad("the file is not a list of named settings");
            this.comment.setLength(0);
            object("", 0);
            space();
            if (this.at < this.s.length()) throw bad("something follows the last bracket");
        }

        private void object(String path, int depth) throws IOException {
            if (depth > MAX_DEPTH) throw bad("nested too deeply");
            this.at++;
            while (true) {
                space();
                if (peek() == '}') {
                    this.at++;
                    this.comment.setLength(0);
                    this.sameLine = -1;
                    return;
                }
                String key = key();
                String about = this.comment.toString();
                this.comment.setLength(0);
                space();
                if (peek() != ':') throw bad("expected ':'");
                this.at++;
                space();
                this.comment.setLength(0);
                value(path, key, about, depth);
                space();
                char next = peek();
                if (next == ',') this.at++;
                else if (next != '}') throw bad("expected ',' or '}'");
            }
        }

        private void value(String path, String key, String about, int depth) throws IOException {
            int start = this.at;
            char c = peek();
            if (c == '{') {
                object(path.isEmpty() ? key : path + "." + key, depth + 1);
                return;
            }
            Kind kind;
            if (c == '[') {
                skipArray(depth + 1);
                kind = Kind.LIST;
            } else if (c == '"' || c == '\'') {
                string();
                kind = unquote(this.s.substring(start, this.at)) == null ? Kind.OTHER : Kind.STRING;
            } else {
                String word = word();
                kind = word.equals("true") || word.equals("false") ? Kind.BOOLEAN
                        : isNumber(word) ? Kind.NUMBER : Kind.OTHER;
            }
            String raw = this.s.substring(start, this.at);
            // One line, whatever the file does: this is what a row shows.
            if (kind == Kind.LIST) raw = raw.substring(0, Math.min(raw.length(), 400)).replaceAll("\\s+", " ");
            Entry entry = new Entry(path, key, about.trim(), raw, this.spans.size(), kind);
            String name = entry.qualifiedKey();
            if (name.isEmpty() || name.length() > MAX_NAME) return;
            // Two settings with one name - the same key twice, or a dot inside one. A click names a
            // setting, so only the first can be told apart, and neither is worth guessing at.
            if (!this.names.add(name)) {
                for (int i = 0; i < this.entries.size(); i++) {
                    Entry other = this.entries.get(i);
                    if (other.qualifiedKey().equals(name)) this.entries.set(i, locked(other));
                }
                entry = locked(entry);
            }
            this.entries.add(entry);
            this.spans.add(new int[] {start, this.at});
            this.sameLine = this.entries.size() - 1;
        }

        private static Entry locked(Entry e) {
            return new Entry(e.section(), e.key(), e.comment(), e.value(), e.line(), Kind.OTHER);
        }

        private void skipArray(int depth) throws IOException {
            if (depth > MAX_DEPTH) throw bad("nested too deeply");
            this.at++;
            while (true) {
                space();
                char c = peek();
                if (c == ']') {
                    this.at++;
                    this.comment.setLength(0);
                    return;
                }
                skipValue(c, depth);
                space();
                if (peek() == ',') this.at++;
                else if (peek() != ']') throw bad("expected ',' or ']'");
            }
        }

        private void skipValue(char c, int depth) throws IOException {
            if (c == '[') skipArray(depth + 1);
            else if (c == '"' || c == '\'') string();
            else if (c != '{') word();
            else {
                if (depth > MAX_DEPTH) throw bad("nested too deeply");
                this.at++;
                while (true) {
                    space();
                    if (peek() == '}') {
                        this.at++;
                        return;
                    }
                    key();
                    space();
                    if (peek() != ':') throw bad("expected ':'");
                    this.at++;
                    space();
                    skipValue(peek(), depth + 1);
                    space();
                    if (peek() == ',') this.at++;
                    else if (peek() != '}') throw bad("expected ',' or '}'");
                }
            }
        }

        private String key() throws IOException {
            char c = peek();
            if (c != '"' && c != '\'') return word();
            int start = this.at;
            string();
            String raw = this.s.substring(start, this.at);
            String name = unquote(raw);
            return name == null ? raw : name;
        }

        private void string() throws IOException {
            char mark = this.s.charAt(this.at++);
            while (this.at < this.s.length()) {
                char c = this.s.charAt(this.at++);
                if (c == mark) return;
                if (c == '\\') this.at++;
                else if (c == '\n') break;
            }
            throw bad("a text is never closed");
        }

        /** A bare word: a number, true, null, or a JSON5 key without quotes. */
        private String word() throws IOException {
            int start = this.at;
            while (this.at < this.s.length()) {
                char c = this.s.charAt(this.at);
                if (!Character.isLetterOrDigit(c) && "+-._$".indexOf(c) < 0) break;
                this.at++;
            }
            if (this.at == start) throw bad("unexpected character");
            return this.s.substring(start, this.at);
        }

        /** Passes blanks and comments, keeping the comments for whoever they describe. */
        private void space() throws IOException {
            int newlines = 0;
            while (this.at < this.s.length()) {
                char c = this.s.charAt(this.at);
                if (c == '\n') {
                    this.sameLine = -1;
                    // A blank line cuts a comment off from what follows, as in TomlDocument.
                    if (++newlines > 1) this.comment.setLength(0);
                    this.at++;
                } else if (Character.isWhitespace(c)) {
                    this.at++;
                } else if (this.s.startsWith("//", this.at)) {
                    int end = this.s.indexOf('\n', this.at);
                    if (end < 0) end = this.s.length();
                    note(this.s.substring(this.at + 2, end));
                    this.at = end;
                    newlines = 0;
                } else if (this.s.startsWith("/*", this.at)) {
                    int end = this.s.indexOf("*/", this.at + 2);
                    if (end < 0) throw bad("a comment is never closed");
                    note(this.s.substring(this.at + 2, end).replaceAll("(?m)^\\s*\\*+", " "));
                    this.at = end + 2;
                    newlines = 0;
                } else {
                    return;
                }
            }
        }

        private void note(String words) {
            String plain = words.replaceAll("\\s+", " ").trim();
            if (plain.isEmpty()) return;
            if (this.sameLine >= 0) {
                Entry e = this.entries.get(this.sameLine);
                String all = e.comment().isEmpty() ? plain : e.comment() + " " + plain;
                this.entries.set(this.sameLine,
                        new Entry(e.section(), e.key(), all, e.value(), e.line(), e.kind()));
                return;
            }
            if (this.comment.length() > 0) this.comment.append(' ');
            this.comment.append(plain);
        }

        private char peek() throws IOException {
            if (this.at >= this.s.length()) throw bad("the file ends too early");
            return this.s.charAt(this.at);
        }

        private IOException bad(String why) {
            int line = 1;
            for (int i = 0; i < Math.min(this.at, this.s.length()); i++) if (this.s.charAt(i) == '\n') line++;
            return new IOException(why + " (line " + line + ")");
        }
    }
}
