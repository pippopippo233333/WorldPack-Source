package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Mod ids that mean the same mod.
 *
 * <p>Packs store mod ids rather than jar file names, which is what lets a pack survive an ordinary
 * version bump: {@code village_recruits-107.jar} becoming {@code -108.jar} changes nothing a pack
 * cares about. The one update that does break a pack is a mod <em>renaming its id</em> — the pack
 * asks for an id nothing declares any more, so the mod stays switched off and the player is told a
 * jar is missing that is sitting right there under a new name.
 *
 * <p>There is no way to detect that from the jars themselves. A renamed mod and a removed mod
 * followed by a new one are byte-for-byte the same situation, so this has to be written down by
 * someone who knows. Hence a table: a few built in, and
 * {@code config/worldpack/aliases.txt} for the rest, which a modpack author ships alongside their
 * presets.
 *
 * <p>File format, one group of equivalent ids per line:
 * <pre>
 * # a rename this mod went through itself
 * worldpack worldloadout
 * oldmodid, newmodid
 * </pre>
 */
public final class ModAliases {

    public static final String FILE = "aliases.txt";

    /**
     * Renames known without being told. Only ones we can vouch for: a wrong entry here silently
     * enables the wrong jar, which is worse than the problem it solves.
     */
    private static final List<List<String>> BUILT_IN = List.of(
            List.of("worldpack", "worldloadout"));

    /** id -> the id chosen to represent its group. Rebuilt when the file changes. */
    private static Map<String, String> canonical = Map.of();
    private static long loadedStamp = -1;
    private static Path loadedFrom;
    /** When the file was last stat-ed, so that asking often does not mean stat-ing often. */
    private static long lastCheckedAt;

    /**
     * How long the table is trusted without asking the filesystem whether it has changed.
     *
     * <p>The timestamp check was itself the expensive part. Two syscalls per call sounds free until
     * you count the calls: resolving one pack against a 519-jar folder asked this hundreds of
     * thousands of times, and rebuilding the pack list took three seconds. The file is edited by
     * hand, perhaps once in the life of a modpack, so noticing a second late costs nothing.
     */
    private static final long RECHECK_MS = 2000;

    private ModAliases() {
    }

    private static final ThreadLocal<Path> ELSEWHERE = new ThreadLocal<>();

    /**
     * Runs something about another instance's packs with that instance's aliases. Which jar a pack
     * means is asked deep inside code that knows only the running game; answered with the wrong
     * table, a renamed mod would look as if no pack wanted it.
     */
    static <T> T in(Path folder, java.util.function.Supplier<T> work) {
        Path before = ELSEWHERE.get();
        ELSEWHERE.set(folder);
        try {
            return work.get();
        } finally {
            if (before == null) ELSEWHERE.remove();
            else ELSEWHERE.set(before);
        }
    }

    public static Path file(Path gameDir) {
        return gameDir.resolve(PendingPlan.DIR).resolve(FILE);
    }

    /**
     * Whether two ids name the same mod.
     *
     * <p>Case-insensitive, because that is how every other id comparison here already works.
     */
    public static boolean same(Path gameDir, String a, String b) {
        return canonical(gameDir, a).equals(canonical(gameDir, b));
    }

    /** The id standing for {@code id}'s group, or {@code id} itself when it has no aliases. */
    public static String canonical(Path gameDir, String id) {
        String key = id.toLowerCase(Locale.ROOT);
        Path elsewhere = ELSEWHERE.get();
        return load(elsewhere == null ? gameDir : elsewhere).getOrDefault(key, key);
    }

    /**
     * Reloads only when the file's timestamp moves.
     *
     * <p>This is asked far more often than "once per jar": every id a pack wants is compared with
     * every id a jar declares. Re-reading the file each time was never on the cards, but even
     * stat-ing it each time turned out to dominate the whole screen, so the answer is now held for
     * {@link #RECHECK_MS} between checks.
     */
    private static synchronized Map<String, String> load(Path gameDir) {
        Path f = file(gameDir);
        long now = System.currentTimeMillis();
        if (loadedStamp >= 0 && f.equals(loadedFrom) && now - lastCheckedAt < RECHECK_MS) {
            return canonical;
        }
        lastCheckedAt = now;

        long stamp = 0;
        try {
            if (Files.isRegularFile(f)) stamp = Files.getLastModifiedTime(f).toMillis();
        } catch (IOException ignored) {
            // Unreadable is treated as absent: the built-ins still apply.
        }
        if (stamp == loadedStamp && f.equals(loadedFrom)) return canonical;

        Map<String, String> built = new HashMap<>();
        for (List<String> group : BUILT_IN) add(built, group);
        for (List<String> group : readGroups(f)) add(built, group);

        canonical = Map.copyOf(built);
        loadedStamp = stamp;
        loadedFrom = f;
        return canonical;
    }

    private static void add(Map<String, String> into, List<String> group) {
        if (group.size() < 2) return;
        String representative = group.get(0).toLowerCase(Locale.ROOT);
        for (String id : group) into.put(id.toLowerCase(Locale.ROOT), representative);
    }

    private static List<List<String>> readGroups(Path f) {
        List<List<String>> groups = new ArrayList<>();
        if (!Files.isRegularFile(f)) return groups;
        try {
            for (String raw : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                List<String> ids = new ArrayList<>();
                for (String part : line.split("[,\s]+")) {
                    if (!part.isBlank()) ids.add(part.trim());
                }
                if (ids.size() >= 2) groups.add(ids);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not read mod aliases from {}", f, e);
        }
        return groups;
    }
}
