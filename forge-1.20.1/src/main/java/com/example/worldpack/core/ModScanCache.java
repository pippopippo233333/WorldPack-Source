package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the last session read out of {@code mods/}, kept on disk so a cold start does not read it
 * all again.
 *
 * <p>The in-memory cache in {@link ModFolderScanner} turned a 114ms scan into a 4ms one, but only
 * from the second open onwards — the first press of Singleplayer in a session still paid the full
 * cost, which on a 519-jar instance was most of the 416ms a rebuild took. A jar's metadata cannot
 * change without the file changing, so there is no reason that answer should not outlive the JVM.
 *
 * <p>Keyed exactly as the memory cache is: enabled file name, size and modification time. A jar
 * that has been updated, rebuilt or replaced has a different key and is read again; one that has
 * merely been parked keeps its entry, because the key uses the enabled name.
 *
 * <h2>Why a hand-written text format rather than JSON</h2>
 *
 * <p>This file is written on every scan that saw a new jar and read before the first screen appears,
 * so it is on the path this whole class exists to make fast. It is also the sort of file a player
 * will be asked to delete when something looks wrong, and a tab-separated list they can read is
 * kinder than a single-line JSON blob. Nothing here is worth a reflective object mapper.
 *
 * <p>The file is a cache and is treated as one: anything unparseable is dropped without complaint
 * and the jar is simply read again. It must never be able to break a launch.
 */
final class ModScanCache {

    /** Bumped when the format changes, so an old file is discarded rather than misread. */
    // Bumped to 2 when a dependency stopped being a boolean and became a kind. An old file
    // would decode its "1"/"0" as an unrecognised kind, so it is discarded and rescanned
    // rather than half-read - which is the whole reason the version is here.
    // Bumped to 3 when clientSideOnly joined the J line. A version-2 file has three fields there
    // instead of four, and a missing flag would read as "not client-only" - a wrong answer rather
    // than an absent one, which is exactly the case this version number exists to prevent.
    // Bumped to 4 when the jars inside a jar joined it, as a "B" line after that jar's own mods.
    private static final String FORMAT = "6";

    private static final String FILE = "mod-scan-cache.txt";

    /**
     * One jar as it was last read.
     *
     * @param bundled the mods inside it, or null when no session has read those yet
     */
    record Entry(boolean readable, String logoFile, boolean clientSideOnly, List<ModEntry> mods,
                 List<ModEntry> bundled) {
    }

    private ModScanCache() {
    }

    static Path file(Path gameDir) {
        return gameDir.resolve("config").resolve("worldpack").resolve(FILE);
    }

    static Map<String, Entry> load(Path gameDir) {
        Path path = file(gameDir);
        if (!Files.isRegularFile(path)) return new HashMap<>();

        Map<String, Entry> out = new HashMap<>();
        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !FORMAT.equals(lines.get(0).trim())) return out;

            String key = null;
            boolean readable = true;
            String logoFile = "";
            boolean clientSideOnly = false;
            List<ModEntry> mods = new ArrayList<>();
            List<ModEntry> own = null;
            List<ModDependency> deps = new ArrayList<>();
            String modId = null;
            String displayName = null;
            String version = null;

            for (int i = 1; i <= lines.size(); i++) {
                // One past the end closes whatever the last line opened, so the final jar is not
                // dropped by the loop simply ending.
                String[] f = i < lines.size() ? lines.get(i).split("\t", -1) : new String[] {"J"};
                if (f.length == 0) continue;

                switch (f[0]) {
                    case "J" -> {
                        if (modId != null) {
                            mods.add(new ModEntry(modId, displayName, version, List.copyOf(deps)));
                        }
                        if (key != null) {
                            // After a B line, "mods" is the bundled list and "own" the jar's own.
                            out.put(key, own == null
                                    ? new Entry(readable, logoFile, clientSideOnly, List.copyOf(mods), null)
                                    : new Entry(readable, logoFile, clientSideOnly, own, List.copyOf(mods)));
                        }
                        modId = null;
                        deps = new ArrayList<>();
                        mods = new ArrayList<>();
                        own = null;
                        key = null;
                        if (f.length < 4) continue;
                        key = unescape(f[1]);
                        readable = "1".equals(f[2]);
                        logoFile = unescape(f[3]);
                        clientSideOnly = f.length > 4 && "1".equals(f[4]);
                    }
                    case "M" -> {
                        if (key == null || f.length < 4) continue;
                        if (modId != null) {
                            mods.add(new ModEntry(modId, displayName, version, List.copyOf(deps)));
                            deps = new ArrayList<>();
                        }
                        modId = unescape(f[1]);
                        displayName = unescape(f[2]);
                        version = unescape(f[3]);
                    }
                    case "B" -> {
                        if (key == null || own != null) continue;
                        if (modId != null) {
                            mods.add(new ModEntry(modId, displayName, version, List.copyOf(deps)));
                            deps = new ArrayList<>();
                            modId = null;
                        }
                        own = List.copyOf(mods);
                        mods = new ArrayList<>();
                    }
                    case "D" -> {
                        if (modId == null || f.length < 5) continue;
                        deps.add(new ModDependency(unescape(f[1]), kind(f[2]),
                                unescape(f[3]), unescape(f[4])));
                    }
                    default -> {
                        // An unknown line from a newer version of this mod. Ignored, not fatal.
                    }
                }
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.debug("Could not read the mod scan cache: {}", e.toString());
            return new HashMap<>();
        }
        return out;
    }

    /** A kind name as written by the line above, or REQUIRED for anything unreadable. */
    private static ModDependency.Kind kind(String name) {
        try {
            return ModDependency.Kind.valueOf(name);
        } catch (IllegalArgumentException e) {
            return ModDependency.Kind.REQUIRED;
        }
    }

    /**
     * Replaces the file with exactly what this scan saw.
     *
     * <p>Written whole rather than appended to, so jars removed from the folder leave the file the
     * moment they leave the disk. Through a temp file and a move, like everything else this mod
     * writes: a half-written cache read at the next launch would be a launch spent reporting mods
     * that are not there.
     */
    static void save(Path gameDir, LinkedHashMap<String, Entry> entries) {
        Path path = file(gameDir);
        Path temp = path.resolveSibling(FILE + ".tmp");
        try {
            Files.createDirectories(path.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                w.write(FORMAT);
                w.newLine();
                for (Map.Entry<String, Entry> e : entries.entrySet()) {
                    Entry v = e.getValue();
                    w.write("J\t" + escape(e.getKey()) + "\t" + (v.readable() ? "1" : "0")
                            + "\t" + escape(v.logoFile())
                            + "\t" + (v.clientSideOnly() ? "1" : "0"));
                    w.newLine();
                    writeMods(w, v.mods());
                    if (v.bundled() != null) {
                        w.write("B");
                        w.newLine();
                        writeMods(w, v.bundled());
                    }
                }
            }
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // A cache that cannot be written costs a slower screen and nothing else.
            WorldPackMod.LOGGER.debug("Could not write the mod scan cache: {}", e.toString());
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // Nothing useful to do about a leftover temp file; the next save overwrites it.
            }
        }
    }

    private static void writeMods(BufferedWriter w, List<ModEntry> mods) throws IOException {
        for (ModEntry m : mods) {
            w.write("M\t" + escape(m.modId()) + "\t" + escape(m.displayName())
                    + "\t" + escape(m.version()));
            w.newLine();
            for (ModDependency d : m.dependencies()) {
                w.write("D\t" + escape(d.modId()) + "\t" + d.kind().name()
                        + "\t" + escape(d.versionRange()) + "\t" + escape(d.side()));
                w.newLine();
            }
        }
    }

    // Display names are written by mod authors and a tab in one would silently shift every field
    // after it, so the separator and the line break are both escaped rather than trusted.
    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "");
    }

    private static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                out.append(c);
                continue;
            }
            char next = s.charAt(++i);
            out.append(switch (next) {
                case 't' -> '\t';
                case 'n' -> '\n';
                default -> next;
            });
        }
        return out.toString();
    }
}
