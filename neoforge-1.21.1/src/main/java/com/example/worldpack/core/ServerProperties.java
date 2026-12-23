package com.example.worldpack.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * Reads and edits {@code server.properties} one key at a time, leaving the rest of the file alone.
 *
 * <h2>Why not {@link java.util.Properties}</h2>
 *
 * <p>Because loading and storing that way rewrites the whole file: comments gone, order shuffled,
 * and a fresh timestamp header on top. That file is <b>the server owner's</b>, often hand-edited and
 * commented, and a mod that quietly reformats it every time it changes one value has done something
 * far more annoying than the change was worth. So this reads lines, replaces the one line it needs,
 * and writes the rest back byte for byte.
 *
 * <h2>No Minecraft in here</h2>
 *
 * <p>Deliberately plain Java, like {@code TomlDocument} and for the same reason: the switch that
 * needs to rewrite {@code level-name} runs in the <b>agent</b>, in a JVM where the game has not been
 * loaded yet and never will be if the switch fails. Not even a logger - {@code WorldPackMod.LOGGER}
 * would drag the whole mod onto that classpath - so a failure comes back as a returned sentence and
 * the caller decides who hears about it.
 *
 * <h2>What may never be written from here</h2>
 *
 * <p>{@link #FORBIDDEN} is a hard stop, not a policy the caller can talk its way past. A pack that
 * could set {@code online-mode=false} is a pack that turns off authentication for everyone on the
 * server; one that could set {@code server-port} moves the server out from under its own firewall
 * rules and its players. Neither is a setting a <em>modpack</em> has any business owning, and the
 * check lives here — at the only place that writes — rather than in each caller that might forget.
 */
public final class ServerProperties {

    public static final String FILE = "server.properties";

    /** The key that decides which world folder a server loads. */
    public static final String LEVEL_NAME = "level-name";

    /**
     * Settings WorldPack will not write, whoever asks.
     *
     * <p>Security- and identity-shaped: authentication, where the server listens, and who may
     * administer it. A pack is a set of mods, and none of these are that.
     */
    public static final List<String> FORBIDDEN = List.of(
            "online-mode", "server-port", "server-ip", "query.port", "rcon.port", "rcon.password",
            "enable-rcon", "enable-query", "op-permission-level", "function-permission-level",
            "white-list", "enforce-whitelist", "level-seed");

    /**
     * The settings a pack may own, and nothing else: how the game plays, not how the server is
     * reached or secured ({@link #FORBIDDEN}). A pack that does not set one leaves it as it is.
     */
    public static final List<String> PACK_KEYS = List.of(
            "difficulty", "gamemode", "view-distance", "simulation-distance", "pvp", "hardcore",
            "max-players", "motd");

    private static final List<String> DIFFICULTIES = List.of("peaceful", "easy", "normal", "hard");
    private static final List<String> GAMEMODES = List.of("survival", "creative", "adventure", "spectator");

    private ServerProperties() {
    }

    /**
     * Whether a pack may set this key to this value.
     *
     * @return null when it may, otherwise a sentence saying what would be accepted
     */
    public static String check(String key, String value) {
        if (!PACK_KEYS.contains(key)) {
            return "A pack can set only " + String.join(", ", PACK_KEYS) + ".";
        }
        String v = value == null ? "" : value.trim();
        if (v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) return "That value cannot contain a line break.";
        return switch (key) {
            case "difficulty" -> DIFFICULTIES.contains(v) ? null : "difficulty is one of " + String.join(", ", DIFFICULTIES) + ".";
            case "gamemode" -> GAMEMODES.contains(v) ? null : "gamemode is one of " + String.join(", ", GAMEMODES) + ".";
            case "view-distance", "simulation-distance" -> number(v, 3, 32) ? null : key + " is a number from 3 to 32.";
            case "max-players" -> number(v, 1, 10000) ? null : "max-players is a number from 1 to 10000.";
            case "pvp", "hardcore" -> v.equals("true") || v.equals("false") ? null : key + " is true or false.";
            case "motd" -> v.length() <= 256 ? null : "motd is at most 256 characters.";
            default -> null;
        };
    }

    private static boolean number(String v, int min, int max) {
        try {
            int n = Integer.parseInt(v);
            return n >= min && n <= max;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** The values a key cycles through in a menu, or empty for one typed in (motd, max-players). */
    public static List<String> choices(String key) {
        return switch (key) {
            case "difficulty" -> DIFFICULTIES;
            case "gamemode" -> GAMEMODES;
            case "pvp", "hardcore" -> List.of("true", "false");
            case "view-distance", "simulation-distance" -> List.of("4", "6", "8", "10", "12", "16", "20", "24", "32");
            default -> List.of();
        };
    }

    /**
     * Writes a pack's settings, each one only if it differs, skipping anything a pack may not set.
     * Nothing at all when there is no server.properties - a client, or a server never started.
     *
     * @return what could not be written, as "key (why)"
     */
    public static List<String> applyAll(Path gameDir, java.util.Map<String, String> values) {
        List<String> failures = new java.util.ArrayList<>();
        if (values == null || values.isEmpty() || !Files.isRegularFile(file(gameDir))) return failures;
        for (java.util.Map.Entry<String, String> e : values.entrySet()) {
            String problem = check(e.getKey(), e.getValue());
            if (problem == null && e.getValue().trim().equals(read(gameDir, e.getKey(), null))) continue;
            if (problem == null) problem = write(gameDir, e.getKey(), e.getValue().trim());
            if (problem != null) failures.add(e.getKey() + " (" + problem + ")");
        }
        return failures;
    }

    public static Path file(Path gameDir) {
        return gameDir.resolve(FILE);
    }

    /** @return the value, or {@code fallback} when the key is absent or the file unreadable */
    public static String read(Path gameDir, String key, String fallback) {
        Path f = file(gameDir);
        if (!Files.isRegularFile(f)) return fallback;
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                // '#' and '!' both start a comment in a properties file.
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
                int eq = trimmed.indexOf('=');
                if (eq < 0) continue;
                if (trimmed.substring(0, eq).trim().equals(key)) {
                    return trimmed.substring(eq + 1).trim();
                }
            }
        } catch (IOException e) {
            // Silent on purpose: there is no logger on this classpath, and every caller of read()
            // has a sensible fallback. The write path is where a failure has to be reported, and it
            // returns one.
        }
        return fallback;
    }

    /** The world folder this server loads, relative to the game directory. */
    public static String levelName(Path gameDir) {
        String name = read(gameDir, LEVEL_NAME, "world");
        return name.isBlank() ? "world" : name;
    }

    /**
     * Replaces one key, keeping every other line exactly as it was.
     *
     * @return null on success, or a sentence saying why nothing was written
     */
    public static String write(Path gameDir, String key, String value) {
        if (FORBIDDEN.contains(key)) {
            return "WorldPack will not change '" + key + "'. It decides how the server is reached "
                    + "or secured, which is not something a modpack owns.";
        }
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return "That value cannot contain a line break.";
        }
        Path f = file(gameDir);
        if (!Files.isRegularFile(f)) {
            return FILE + " does not exist yet. Start the server once so it writes one.";
        }
        try {
            List<String> lines = new java.util.ArrayList<>(
                    Files.readAllLines(f, StandardCharsets.UTF_8));
            boolean replaced = false;
            for (int i = 0; i < lines.size(); i++) {
                String trimmed = lines.get(i).trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) continue;
                int eq = trimmed.indexOf('=');
                if (eq < 0 || !trimmed.substring(0, eq).trim().equals(key)) continue;
                lines.set(i, key + "=" + value);
                replaced = true;
                break;
            }
            if (!replaced) lines.add(key + "=" + value);

            // Temp file plus atomic move, like every other WorldPack write. A half-written
            // server.properties is a server that will not start, and this one is edited while the
            // server is on its way down - the least convenient moment to truncate it.
            Path tmp = f.resolveSibling(FILE + ".worldpack-tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            return null;
        } catch (IOException e) {
            return "Could not write " + FILE + ": " + e;
        }
    }

    /**
     * Whether a string is usable as a world folder name.
     *
     * <p>Validated rather than sanitised. Silently correcting somebody's world name would point the
     * server at a folder they did not ask for — and if that folder does not exist, the server
     * cheerfully generates a brand new empty world instead of saying anything.
     */
    public static boolean validWorldName(String name) {
        if (name == null || name.isBlank()) return false;
        if (name.equals(".") || name.equals("..")) return false;
        try {
            Path.of(name);
        } catch (java.nio.file.InvalidPathException e) {
            // Windows has more rules than the ones below, such as no space at the end.
            return false;
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0
                || name.indexOf('=') >= 0) {
            return false;
        }
        // Every control character, not just the newline that used to be listed here.
        //
        // The one that matters is the carriage return, and only because of where this name ends up:
        // a world name becomes level-name in server.properties, and java.util.Properties treats CR,
        // LF and CRLF alike as line terminators. So "world\rsomething" would be two lines, and the
        // second would set a property nobody typed - to the empty string, which for a boolean like
        // online-mode parses as false. On Linux that name is a perfectly creatable directory.
        //
        // ServerProperties.write already refuses both, so this was never reachable; it is caught
        // here as well because a name is checked once and used in several places, and the refusal
        // belongs where the name is accepted rather than three steps later where it is confusing.
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) return false;
        }
        return true;
    }
}
