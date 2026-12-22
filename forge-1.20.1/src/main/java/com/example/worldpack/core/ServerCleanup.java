package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@link UnusedJars} on a dedicated server: files are deleted for good, or kept a while in
 * {@link RemovedJars}. Only files somebody has been shown ({@link #show}) can go, and each is checked again first.
 */
public final class ServerCleanup {

    /** @param problem null when every file was removed */
    public record Result(int done, long bytes, String problem) {
        public String said(boolean keep) {
            return keep ? "Removed " + this.done + " file(s), " + readable(this.bytes) + ". They can come back for "
                    + RemovedJars.DAYS + " days."
                    : "Deleted " + this.done + " file(s), " + readable(this.bytes) + " freed.";
        }
    }

    /** The names last shown. A jar that became unneeded since then was in nobody's warning. */
    private static volatile Set<String> shown = Set.of();

    private ServerCleanup() {
    }

    /** The jars no pack needs, biggest first. Reads every pack against every jar. */
    public static List<UnusedJars.Item> unneeded(Path gameDir) {
        return UnusedJars.own(gameDir).stream().filter(i -> !i.needed()).toList();
    }

    /** The same, for a list or a warning a person is about to read. */
    public static List<UnusedJars.Item> show(Path gameDir) {
        List<UnusedJars.Item> spare = unneeded(gameDir);
        shown = spare.stream().map(i -> i.jar().fileName()).collect(Collectors.toUnmodifiableSet());
        return spare;
    }

    public static boolean wasShown() {
        return !shown.isEmpty();
    }

    /** Removes one shown file, or every shown one for null: for good, or to be put back. */
    public static Result remove(Path gameDir, String name, boolean keep) {
        // A switch that is waiting has its renames written down already, by file name.
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan != null && !plan.isEmpty()) return new Result(0, 0, "A pack switch is waiting for a restart. Clean up after it.");
        Set<String> allowed = shown;
        int done = 0;
        long bytes = 0;
        String problem = null;
        for (UnusedJars.Item item : unneeded(gameDir)) {
            String file = item.jar().fileName();
            if (!allowed.contains(file) || name != null && !name.equals(file)) continue;
            try {
                if (keep) RemovedJars.keep(item.path());
                else Files.delete(item.path());
                done++;
                bytes += item.size();
                WorldPackMod.LOGGER.info("{} {}, which no pack needs", keep ? "Set aside" : "Deleted", file);
            } catch (IOException e) {
                problem = file + ": " + e.getMessage();
            }
        }
        if (name == null) shown = Set.of();
        return new Result(done, bytes, problem);
    }

    public static long size(List<UnusedJars.Item> items) {
        return items.stream().mapToLong(UnusedJars.Item::size).sum();
    }

    /** "1.4 GB" or "12.0 MB". */
    public static String readable(long bytes) {
        double mb = bytes / 1048576.0;
        return mb >= 1024 ? String.format(java.util.Locale.ROOT, "%.1f GB", mb / 1024)
                : String.format(java.util.Locale.ROOT, "%.1f MB", mb);
    }
}
