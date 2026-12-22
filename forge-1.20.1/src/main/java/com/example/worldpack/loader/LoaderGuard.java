package com.example.worldpack.loader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the launcher able to start the game after a pack ran on another loader version.
 *
 * <p>A WorldPack restart can start a pack on a NeoForge/Forge version the launcher does not use.
 * The launcher, next time, starts its own version with whatever is in {@code mods/} - and a mod
 * that refuses that version stops the game in the loader's own check, before WorldPack runs and can
 * do anything about it. So while a pack runs on another version, a guard process waits for the game
 * to close; then, unless a WorldPack switch is already on its way ({@link #SWITCHING_FILE}), it parks
 * exactly the jars that refuse the launcher's version and leaves {@link #RESUME_FILE}. The next
 * launcher start reads that and restarts into the pack on its version, the parked jars back on: one
 * extra restart, and the launcher never sees a mod it cannot load.
 *
 * <p>The game writes {@link #GUARD_FILE} at startup with the pack and the jars; this side only
 * renames what it is told to, and never anything outside {@code mods/}. Plain Java, like everything
 * in this package: it runs on a bare class path with no Minecraft, no loader and no Gson.
 */
public final class LoaderGuard {

    /** Game to guard: {@code pack <name>}, then {@code park <jar file name>} per line. */
    public static final String GUARD_FILE = "loader-guard.txt";
    /** Guard to next launcher start: {@code pack <name>}, then {@code parked <jar>} per line. */
    public static final String RESUME_FILE = "loader-resume.txt";
    /** Written before every WorldPack helper starts: that helper owns this exit, not the guard. */
    public static final String SWITCHING_FILE = "switching.txt";

    private LoaderGuard() {
    }

    /** Runs in the guard process, once the game has exited. */
    static void afterExit(Path gameDir) {
        Path dir = PendingPlan.dir(gameDir);
        Path guard = dir.resolve(GUARD_FILE);
        try {
            if (Files.deleteIfExists(dir.resolve(SWITCHING_FILE))) {
                // A switch or restart is applying its own plan and starting the next game, which
                // arms its own guard if it is still on another version.
                Files.deleteIfExists(guard);
                return;
            }
            if (!Files.isRegularFile(guard)) return;
            String pack = "";
            List<String> park = new ArrayList<>();
            for (String line : Files.readAllLines(guard, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                String key = line.substring(0, tab);
                String value = line.substring(tab + 1).trim();
                if (key.equals("pack")) pack = value;
                else if (key.equals("park") && safeName(value)) park.add(value);
            }
            Files.deleteIfExists(guard);
            if (park.isEmpty()) return;

            Path mods = gameDir.resolve("mods");
            List<String> parked = new ArrayList<>();
            for (String jar : park) {
                Path from = mods.resolve(jar);
                if (!Files.isRegularFile(from)) continue;
                try {
                    Files.move(from, mods.resolve(jar + PendingPlan.DISABLED_SUFFIX),
                            StandardCopyOption.REPLACE_EXISTING);
                    parked.add(jar);
                } catch (IOException e) {
                    // Left on: the launcher start will refuse it, which is what would have happened
                    // without the guard. Nothing worse.
                }
            }
            if (parked.isEmpty()) return;
            StringBuilder out = new StringBuilder("pack\t").append(pack).append('\n');
            for (String jar : parked) out.append("parked\t").append(jar).append('\n');
            Path tmp = dir.resolve(RESUME_FILE + ".tmp");
            Files.writeString(tmp, out.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, dir.resolve(RESUME_FILE), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            // A guard that cannot act leaves things as they would have been without it.
        }
    }

    /** A bare jar file name: no folder, nothing that climbs out of {@code mods/}. */
    static boolean safeName(String name) {
        return !name.isEmpty() && name.endsWith(".jar") && !name.contains("/") && !name.contains("\\")
                && !name.contains("..");
    }
}
