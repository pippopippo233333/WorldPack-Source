package com.example.worldpack.loader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Jars that have been replaced and are to be removed, and the two moments that can remove them.
 *
 * <h2>Why a queue and not just a delete</h2>
 *
 * <p>Because a jar the loader has open cannot be deleted while the game runs — the same constraint
 * that {@link PlanRunner} exists for. Updating a mod that is currently loaded is the ordinary case,
 * not the exception: the server is running the build being replaced. On Linux the delete happens to
 * work anyway, since unlinking an open file is allowed there; on Windows it fails outright. Code
 * that only tried the direct delete would therefore work on one machine, silently do nothing on
 * another, and leave nobody any way to tell which had happened.
 *
 * <p>So a retirement is attempted immediately and, if the file will not go, written down. Two
 * later moments try again:
 *
 * <ul>
 *   <li><b>{@link PlanRunner}</b>, in its own JVM after the game has exited, when nothing holds any
 *       jar open. This is the one that always works, and it runs after every pack switch — which is
 *       what an update leads to anyway.</li>
 *   <li><b>Startup</b>, which catches a queue left behind when no switch followed. A jar that is
 *       loaded again by then simply stays on the list for next time; one that has since been parked
 *       goes.</li>
 * </ul>
 *
 * <p>Plain Java and no Minecraft, deliberately: {@link PlanRunner} runs on a bare classpath of our
 * own jar with nothing else on it, and anything it calls has to live within that.
 */
public final class Retired {

    /** {@code config/worldpack/retired.txt}, one file name per line. */
    public static final String FILE = "retired.txt";

    private Retired() {
    }

    /**
     * Removes a jar that something newer has replaced, now or at the next opportunity.
     *
     * @param fileName the enabled name, with {@code .jar} and without {@code .disabled}
     * @return true when the file is already gone
     */
    public static boolean retire(Path gameDir, String fileName) {
        if (fileName == null || fileName.isBlank()) return true;
        if (removeNow(gameDir, fileName)) return true;
        queue(gameDir, fileName);
        return false;
    }

    /**
     * Deletes both spellings of one jar.
     *
     * <p>Both, because a jar's name depends on whether a pack has it switched on, and a retirement
     * ordered while it was enabled can be carried out after it has been parked. Looking for only
     * the name that was written down would leave the file behind and the queue full of it.
     *
     * @return true when neither spelling is on the disk any more
     */
    private static boolean removeNow(Path gameDir, String fileName) {
        Path mods = gameDir.resolve("mods");
        boolean gone = true;
        for (String name : new String[] {fileName, fileName + PendingPlan.DISABLED_SUFFIX}) {
            Path file = mods.resolve(name);
            try {
                Files.deleteIfExists(file);
            } catch (IOException | RuntimeException e) {
                // Held open by this JVM, almost always. Not a failure worth reporting to anybody:
                // it is the expected answer on Windows for the jar that is running.
                gone = false;
            }
        }
        return gone;
    }

    private static void queue(Path gameDir, String fileName) {
        Set<String> names = new LinkedHashSet<>(read(gameDir));
        if (!names.add(fileName)) return;
        write(gameDir, names);
    }

    /** What is still waiting to go. Never null, and an unreadable file reads as empty. */
    public static List<String> read(Path gameDir) {
        Path file = PendingPlan.dir(gameDir).resolve(FILE);
        if (!Files.isRegularFile(file)) return List.of();
        try {
            List<String> out = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String name = line.trim();
                // Nothing off this list is ever resolved anywhere but mods/, and a name with a
                // separator in it is not a file name this mod wrote.
                if (name.isEmpty() || name.startsWith("#")) continue;
                if (name.contains("/") || name.contains("\\") || name.contains("..")) continue;
                out.add(name);
            }
            return out;
        } catch (IOException e) {
            return List.of();
        }
    }

    /**
     * Tries the whole queue and keeps whatever would not go.
     *
     * @return how many jars were removed
     */
    public static int sweep(Path gameDir) {
        List<String> waiting = read(gameDir);
        if (waiting.isEmpty()) return 0;

        Set<String> left = new LinkedHashSet<>();
        int removed = 0;
        for (String name : waiting) {
            if (removeNow(gameDir, name)) removed++;
            else left.add(name);
        }
        if (left.isEmpty()) {
            try {
                Files.deleteIfExists(PendingPlan.dir(gameDir).resolve(FILE));
            } catch (IOException ignored) {
                // An empty list that could not be deleted is an empty list that gets read again.
            }
        } else {
            write(gameDir, left);
        }
        return removed;
    }

    private static void write(Path gameDir, Set<String> names) {
        try {
            Path dir = PendingPlan.dir(gameDir);
            Files.createDirectories(dir);
            List<String> lines = new ArrayList<>();
            lines.add("# Jars replaced by a newer build, removed when nothing holds them open.");
            lines.addAll(names);
            Files.write(dir.resolve(FILE), lines, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // The jar stays. That is the safe direction: a file that should have gone is clutter,
            // and a queue that cannot be written is not worth failing an update over.
        }
    }
}
