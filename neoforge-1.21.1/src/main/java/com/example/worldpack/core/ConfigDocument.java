package com.example.worldpack.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/**
 * A config file whose settings can be changed one at a time, whichever format it is in.
 *
 * <p>Wraps the two rather than being an interface they implement: {@link TomlDocument} also ships in
 * the server's agent jar, class by named class, and has to stay whole without this one.
 */
public final class ConfigDocument {

    private final TomlDocument toml;
    private final JsonDocument json;

    private ConfigDocument(TomlDocument toml, JsonDocument json) {
        this.toml = toml;
        this.json = json;
    }

    /** Whether a file of this name can have its settings changed in game. */
    public static boolean supports(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".toml") || isJson(lower);
    }

    private static boolean isJson(String lower) {
        return lower.endsWith(".json") || lower.endsWith(".json5") || lower.endsWith(".jsonc");
    }

    public static ConfigDocument read(Path file) throws IOException {
        if (isJson(file.getFileName().toString().toLowerCase(Locale.ROOT))) {
            return new ConfigDocument(null, new JsonDocument(Files.readString(file, StandardCharsets.UTF_8)));
        }
        return new ConfigDocument(TomlDocument.read(file), null);
    }

    /** For a file that could not be read: the screen still opens, showing nothing. */
    public static ConfigDocument empty() {
        return new ConfigDocument(TomlDocument.empty(), null);
    }

    public List<TomlDocument.Entry> entries() {
        return this.json != null ? this.json.entries() : this.toml.entries();
    }

    /** The value as a person reads and types it, without quotes or escapes. */
    public String shown(TomlDocument.Entry entry) {
        if (this.json != null && entry.kind() == TomlDocument.Kind.STRING) {
            return JsonDocument.unquote(entry.value());
        }
        return entry.display();
    }

    /** Whether what was typed can go into this setting. A word in a number field breaks the file. */
    public boolean accepts(TomlDocument.Entry entry, String typed) {
        if (entry.kind() != TomlDocument.Kind.NUMBER) return true;
        if (this.json != null) return JsonDocument.isNumber(typed);
        try {
            Double.parseDouble(typed);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Changes one setting to what was typed. The entries are read again, so ask for them anew. */
    public void set(TomlDocument.Entry entry, String typed) throws IOException {
        if (this.json != null) {
            this.json.set(entry, entry.kind() == TomlDocument.Kind.STRING
                    ? JsonDocument.quote(typed, entry.value().charAt(0)) : typed);
        } else {
            this.toml.set(entry, entry.toRaw(typed));
            this.toml.reindex();
        }
    }

    /** Through a temp file and a move, so a crash half way leaves the old settings. */
    public void write(Path file) throws IOException {
        if (this.json == null) {
            this.toml.write(file);
            return;
        }
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, this.json.text(), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
