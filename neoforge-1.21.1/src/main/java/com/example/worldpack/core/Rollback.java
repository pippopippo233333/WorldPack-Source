package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The mod set from before the last switch, put back when the switch turns out not to boot.
 *
 * <h2>The failure this exists for</h2>
 *
 * <p>WorldPack can build a pack that does not start. It has: a mod fetched at the wrong version
 * took down the game in {@code common_setup}, twice, and the only way out was renaming a jar from
 * outside Minecraft. That is the worst shape a fault in this mod can take. Everything WorldPack
 * offers is reached from inside the game, so a pack that stops the game starting takes the fix with
 * it — and on a dedicated server it takes the operator's only interface too, leaving a crash loop
 * and a file manager.
 *
 * <p>Nothing else here can cover it. A pack is checked for missing dependencies and for two jars
 * claiming one id, and both of those checks passed on the pack that crashed: the fault was inside a
 * jar, between two mods, in code no metadata describes. The only reliable evidence that a mod set
 * works is that it started.
 *
 * <h2>How a bad launch is told from a good one</h2>
 *
 * <p>Without asking the operating system anything, and without trying to detect a crash — by
 * counting instead:
 *
 * <ol>
 *   <li>A switch is ordered. The jars as they stand now are written down, with {@code attempts 0}.
 *       The game exits, the helper renames, the new set launches.</li>
 *   <li>That launch reaches WorldPack's startup and finds {@code attempts 0}. It is the first
 *       launch of the new set, so it becomes {@code attempts 1} and boots on.</li>
 *   <li>It gets to the main menu, or the server finishes starting. {@link #proved} deletes the
 *       file: this set works, and there is nothing to go back to.</li>
 * </ol>
 *
 * <p>If step 3 never happens, the next startup finds {@code attempts 1} — a launch that got as far
 * as loading WorldPack and never got up — and puts the old jars back.
 *
 * <p>Counting rather than detecting is what makes this dependable. A crash report, an exit code and
 * a shutdown hook are all things a hard enough failure skips; a number already on disk is not.
 *
 * <h2>What it costs</h2>
 *
 * <p>One more restart, and that is not avoidable. Forge scans {@code mods/} before any mod runs, so
 * by the time this can act the launch is already committed to the set that does not work. The jars
 * go back for the launch after. Two restarts to recover beats a file manager and a guess.
 */
public final class Rollback {

    /** Written when a switch is ordered, deleted when the switch is shown to work. */
    public static final String FILE = "rollback.txt";

    /**
     * What was true before the switch, or null when there is nothing to go back to.
     *
     * @param attempts how many launches have read this without one of them getting up
     * @param profile  the pack that was loaded before
     * @param level    {@code level-name} before, or blank on a client
     * @param jars     jar file name (always the enabled spelling) to whether it was on
     */
    public record Snapshot(int attempts, String profile, String level, Map<String, Boolean> jars) {
    }

    private Rollback() {
    }

    // ------------------------------------------------------------------ arming

    /**
     * Writes down the set that is running now, before a switch replaces it.
     *
     * <p>A whole snapshot rather than the inverse of the plan. The plan says what it intends to
     * change; the snapshot says what was true, which is the thing that has to come back and is
     * still right if the plan is only partly carried out.
     *
     * <p>Failure is silent and total. Not being able to write this costs the safety net, and
     * refusing the switch over it would be a worse trade than the one it is protecting against.
     */
    public static void arm(Path gameDir, String previousProfile, String previousLevel,
                           List<ModJar> jars) {
        List<String> lines = new ArrayList<>();
        lines.add("# WorldPack rollback - the mod set from before the last switch.");
        lines.add("# Deleted automatically once a launch of the new set gets up. If you are");
        lines.add("# reading this after a crash, the next start puts these back.");
        lines.add("attempts\t0");
        lines.add("profile\t" + previousProfile);
        if (previousLevel != null && !previousLevel.isBlank()) lines.add("level\t" + previousLevel);
        for (ModJar jar : jars) {
            lines.add((jar.enabled() ? "enable\t" : "disable\t") + jar.enabledFileName());
        }
        write(gameDir, lines);
    }

    /**
     * Forgets the snapshot, because this set demonstrably starts.
     *
     * <p>Called from the main menu on a client and from the server having finished starting. Those
     * are the two points where "it boots" stops being a hope.
     */
    public static void proved(Path gameDir) {
        Path file = file(gameDir);
        if (!Files.isRegularFile(file)) return;
        try {
            Files.delete(file);
            WorldPackMod.LOGGER.debug("This mod set started, so the rollback snapshot is gone.");
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not delete {}: {}", FILE, e.toString());
        }
    }

    // ------------------------------------------------------------------ firing

    /**
     * Reads the snapshot and moves it on a step, answering with what it said.
     *
     * <p>Called once, early, before anything else looks at {@code mods/}. Null means there is
     * nothing armed. A snapshot with {@code attempts} of 0 has been bumped to 1 and written back —
     * this is the launch it was armed for, and it may yet get up.
     */
    public static Snapshot readAndCount(Path gameDir) {
        Snapshot snapshot = read(gameDir);
        if (snapshot == null) return null;
        if (snapshot.attempts() == 0) bump(gameDir);
        return snapshot;
    }

    /**
     * Puts the snapshot's jars back, and answers with what could not be renamed.
     *
     * <p>Only the jars. Configs are left where they are on purpose: a pack's configs are copies of
     * files that are themselves rebuildable from {@code config/worldpack/base}, nothing in a config
     * file has ever been the reason a launch died in {@code common_setup}, and undoing two things
     * when one of them is the culprit makes the next report harder to read rather than easier.
     *
     * <p>The snapshot is deleted whatever happens. A rollback that half worked is still a rollback,
     * and retrying it on the next launch would fight whatever the player does in the meantime.
     */
    public static List<String> restore(Path gameDir, Snapshot snapshot) {
        List<String> failures = new ArrayList<>();
        Path mods = gameDir.resolve("mods");
        snapshot.jars().forEach((fileName, wanted) -> {
            Path on = mods.resolve(fileName);
            Path off = mods.resolve(fileName + PendingPlan.DISABLED_SUFFIX);
            Path from = wanted ? off : on;
            Path to = wanted ? on : off;
            try {
                // Already where it belongs, or gone from the folder entirely. A jar the player
                // deleted between the switch and now is not a failure to report at them.
                if (!Files.isRegularFile(from)) return;
                if (Files.exists(to)) {
                    failures.add(fileName + " (both names exist)");
                    return;
                }
                Files.move(from, to);
            } catch (IOException e) {
                failures.add(fileName + " (" + e.getClass().getSimpleName() + ")");
            }
        });

        try {
            Files.deleteIfExists(file(gameDir));
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not delete {}: {}", FILE, e.toString());
        }
        return failures;
    }

    /** Whether a snapshot means the launch before this one never got up. */
    public static boolean failedToStart(Snapshot snapshot) {
        return snapshot != null && snapshot.attempts() >= 1;
    }

    // ------------------------------------------------------------------ io

    private static Path file(Path gameDir) {
        return gameDir.resolve(PendingPlan.DIR).resolve(FILE);
    }

    private static Snapshot read(Path gameDir) {
        Path file = file(gameDir);
        if (!Files.isRegularFile(file)) return null;
        int attempts = 0;
        String profile = "";
        String level = "";
        Map<String, Boolean> jars = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.startsWith("#")) continue;
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                String key = line.substring(0, tab);
                String value = line.substring(tab + 1);
                switch (key) {
                    case "attempts" -> {
                        try {
                            attempts = Integer.parseInt(value.trim());
                        } catch (NumberFormatException ignored) {
                            // Treated as 0, so a mangled count costs one launch of patience
                            // rather than an unasked-for rollback.
                        }
                    }
                    case "profile" -> profile = value;
                    case "level" -> level = value;
                    case "enable" -> jars.put(value, true);
                    case "disable" -> jars.put(value, false);
                    default -> { }
                }
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not read {}: {}", FILE, e.toString());
            return null;
        }
        if (jars.isEmpty()) return null;
        return new Snapshot(attempts, profile, level, jars);
    }

    /** Rewrites the count in place, leaving every other line exactly as it was. */
    private static void bump(Path gameDir) {
        Path file = file(gameDir);
        try {
            List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).startsWith("attempts\t")) {
                    lines.set(i, "attempts\t1");
                    break;
                }
            }
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // The count not moving means this launch is treated as the first one again next time,
            // so the net effect is no rollback rather than a wrong one.
            WorldPackMod.LOGGER.debug("Could not update {}: {}", FILE, e.toString());
        }
    }

    private static void write(Path gameDir, List<String> lines) {
        Path file = file(gameDir);
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not write {}, so this switch has no safety net: {}",
                    FILE, e.toString());
        }
    }
}
