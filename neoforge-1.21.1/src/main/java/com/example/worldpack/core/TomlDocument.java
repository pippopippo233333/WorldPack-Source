package com.example.worldpack.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A config file held as <b>lines</b>, with the editable settings indexed into it.
 *
 * <p>Editing works by replacing the value on one line and leaving every other byte alone. The
 * obvious alternative — parse with NightConfig, change a value, write it back out — reformats the
 * whole file and discards the author's comments, and those comments are the only documentation this
 * mod has. A pack that is not loaded has no config spec to read, so
 * {@code #Should the world map tiles be updated while playing?} <em>is</em> the help text, and
 * {@code #default: true} is the only way to know what the default was.
 *
 * <p>Values are classified by how they look rather than by any schema, for the same reason. Lists
 * and anything unrecognised are left read-only instead of being guessed at: showing a setting the
 * player cannot break is better than offering an edit that corrupts the file.
 */
public final class TomlDocument {

    private final List<String> lines;
    private List<Entry> entries;

    private TomlDocument(List<String> lines, List<Entry> entries) {
        this.lines = lines;
        this.entries = entries;
    }

    /**
     * Rebuilds the index from the lines currently held, without touching disk.
     *
     * <p>Needed after an edit so the shown values match what would be written, while edits stay in
     * memory until the player actually saves.
     */
    public void reindex() {
        this.entries = index(this.lines);
    }

    /** An empty document, for a file that could not be read: the screen still opens, showing nothing. */
    public static TomlDocument empty() {
        return new TomlDocument(new ArrayList<>(), List.of());
    }

    public List<Entry> entries() {
        return this.entries;
    }

    /**
     * Reads a config file.
     *
     * <p>Throws rather than logging: this class is on the helper JVM's classpath, which has no
     * Forge and therefore no logger, and every caller that has one reports a better error anyway.
     */
    public static TomlDocument read(Path file) throws IOException {
        List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        return new TomlDocument(lines, index(lines));
    }

    private static List<Entry> index(List<String> lines) {
        List<Entry> entries = new ArrayList<>();
        List<String> pendingComment = new ArrayList<>();
        String section = "";

        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            String trimmed = raw.trim();

            if (trimmed.startsWith("#")) {
                pendingComment.add(trimmed.substring(1).trim());
                continue;
            }
            if (trimmed.isEmpty()) {
                pendingComment.clear();
                continue;
            }
            if (trimmed.startsWith("[")) {
                section = trimmed.replaceAll("^\\[+", "").replaceAll("]+$", "");
                pendingComment.clear();
                continue;
            }

            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                pendingComment.clear();
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            if (!key.isEmpty()) {
                entries.add(new Entry(section, key, String.join(" ", pendingComment), value, i, kindOf(value)));
            }
            pendingComment.clear();
        }
        return entries;
    }

    private static Kind kindOf(String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.equals("true") || v.equals("false")) return Kind.BOOLEAN;
        if (v.startsWith("[")) return Kind.LIST;
        if (v.startsWith("\"") || v.startsWith("'")) return Kind.STRING;
        try {
            Double.parseDouble(v);
            return Kind.NUMBER;
        } catch (NumberFormatException ignored) {
            return Kind.OTHER;
        }
    }

    /** Replaces one setting's value, keeping the line's original indentation. */
    public void set(Entry entry, String newRawValue) {
        String original = this.lines.get(entry.line());
        String indent = original.substring(0, original.length() - original.stripLeading().length());
        this.lines.set(entry.line(), indent + entry.key() + " = " + newRawValue);
    }

    /**
     * Writes through a temp file and an atomic move, like everything else that decides what loads
     * next launch: a half-written config sends the mod back to its defaults, usually in silence.
     */
    public void write(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, this.lines, StandardCharsets.UTF_8);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    // ------------------------------------------------------------ value-level merging

    /**
     * Every setting this file defines, as {@code section.key -> raw value}.
     *
     * <p>Qualified by section because plenty of configs repeat a key name under two headings, and
     * an override that hit the wrong one would be worse than no override at all.
     */
    public Map<String, String> values() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Entry e : this.entries) out.put(e.qualifiedKey(), e.value().trim());
        return out;
    }

    /**
     * The settings {@code doc} states differently from {@code base} - what a pack actually changed.
     *
     * <p>This is what lets a pack survive a mod update. A pack stores a whole copy of the file, but
     * only the handful of lines it altered are its intent; replaying just those onto whatever the
     * mod ships today leaves new settings at their new defaults instead of silently reverting them
     * to a snapshot taken months ago.
     */
    public static Map<String, String> difference(TomlDocument doc, TomlDocument base) {
        Map<String, String> baseValues = base == null ? Map.of() : base.values();
        Map<String, String> out = new LinkedHashMap<>();
        doc.values().forEach((key, value) -> {
            if (!value.equals(baseValues.get(key))) out.put(key, value);
        });
        return out;
    }

    /**
     * Sets each named setting, leaving every other line untouched.
     *
     * @return the names this file does not define, which is how a setting dropped by a mod update
     *         gets reported rather than quietly ignored
     */
    public List<String> applyAll(Map<String, String> values) {
        Map<String, Entry> byKey = new LinkedHashMap<>();
        for (Entry e : this.entries) byKey.put(e.qualifiedKey(), e);

        List<String> unknown = new ArrayList<>();
        values.forEach((key, value) -> {
            Entry target = byKey.get(key);
            if (target == null) {
                unknown.add(key);
                return;
            }
            // set() replaces a line in place, so no index shifts and no reindex is needed here.
            if (!target.value().trim().equals(value)) set(target, value);
        });
        return unknown;
    }

    public enum Kind { BOOLEAN, NUMBER, STRING, LIST, OTHER }

    /**
     * @param comment the author's own text from the lines above, which is all the documentation
     *                available when the mod is not loaded
     * @param line    index into the file, so an edit touches nothing else
     */
    public record Entry(String section, String key, String comment, String value, int line, Kind kind) {

        public boolean editable() {
            return kind == Kind.BOOLEAN || kind == Kind.NUMBER || kind == Kind.STRING;
        }

        /** The value without TOML's quotes, for showing and editing as plain text. */
        public String display() {
            String v = value.trim();
            if (v.length() >= 2 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'"))) {
                return v.substring(1, v.length() - 1);
            }
            return v;
        }

        /** Puts the quotes back, so a string stays a string when written out. */
        public String toRaw(String edited) {
            if (kind != Kind.STRING) return edited;
            // A 'literal' stays one: in double quotes its backslashes would start meaning something.
            if (value.trim().startsWith("'") && !edited.contains("'")) return "'" + edited + "'";
            // display() leaves escapes as they are, so a quote already escaped is not done twice.
            return "\"" + edited.replaceAll("(?<!\\\\)\"", "\\\\\"") + "\"";
        }

        /** Section-qualified name, stable across a rewrite of the file. */
        public String qualifiedKey() {
            return section.isEmpty() ? key : section + "." + key;
        }

        public boolean asBoolean() {
            return Boolean.parseBoolean(value.trim());
        }
    }
}
