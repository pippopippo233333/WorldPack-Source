package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Jars taken out of {@code mods/} that can still come back for {@link #DAYS} days. They wait in
 * {@code config/worldpack/removed-mods/<date>/} of the instance they came from, so where a file goes
 * back to and when its time is up can both be read off its path. For good, a start deletes them.
 */
public final class RemovedJars {

    public static final int DAYS = 30;
    private static final String FOLDER = "removed-mods";

    /** One file, under each of the instances it was removed from. */
    public record Kept(String name, long size, LocalDate since, List<Path> copies) {
        public long daysLeft() {
            return Math.max(0, ChronoUnit.DAYS.between(LocalDate.now(), this.since.plusDays(DAYS)));
        }

        /** "12 days left", for a server, which cannot use translations. */
        public String left() {
            return daysLeft() == 1 ? "1 day left" : daysLeft() + " days left";
        }

        public String places() {
            return String.join(", ", this.copies.stream().map(c -> OtherGame.name(owner(c))).distinct().toList());
        }
    }

    private RemovedJars() {
    }

    /** Where an instance, or the shared mods folder of a game, keeps them. */
    public static Path folder(Path owner) {
        return SharedMods.is(owner) ? owner.resolve(FOLDER)
                : owner.resolve("config").resolve("worldpack").resolve(FOLDER);
    }

    /** The instance a kept file came from, or the shared folder. */
    private static Path owner(Path kept) {
        Path above = kept.getParent().getParent().getParent();
        return SharedMods.is(above) ? above : above.getParent().getParent();
    }

    /** Moves one jar out of its mods folder. */
    static void keep(Path jar) throws IOException {
        Path mods = jar.getParent();
        Path target = folder(SharedMods.is(mods) ? mods : mods.getParent())
                .resolve(LocalDate.now().toString()).resolve(SharedMods.canonical(jar));
        Files.createDirectories(target.getParent());
        if (Files.exists(target)) {
            if (Files.mismatch(jar, target) != -1) throw new IOException("another file of that name was removed today");
            // Not replaced in one move: on two names of one file, that does nothing on Linux.
            Files.delete(target);
        }
        Files.move(jar, target);
    }

    /** What can still come back, from every instance on this computer, the newest first. */
    public static List<Kept> list(Path gameDir) {
        Map<String, List<Path>> same = new LinkedHashMap<>();
        for (Path owner : owners(gameDir)) {
            for (Path day : days(owner)) {
                for (Path file : files(day)) {
                    same.computeIfAbsent(day.getFileName() + "|" + file.getFileName() + "|" + size(file),
                            k -> new ArrayList<>()).add(file);
                }
            }
        }
        return same.values().stream().map(copies -> {
            Path first = copies.get(0);
            return new Kept(first.getFileName().toString(), size(first), date(first.getParent()), List.copyOf(copies));
        }).sorted(Comparator.comparing(Kept::since).reversed().thenComparing(k -> k.name().toLowerCase(java.util.Locale.ROOT))).toList();
    }

    /**
     * Puts files back where they came from, switched off: the packs decide what is on.
     *
     * @return null when all are back, otherwise what went wrong
     */
    public static String putBack(Collection<Kept> chosen) {
        String problem = null;
        for (Kept kept : chosen) {
            for (Path file : kept.copies()) {
                Path owner = owner(file);
                boolean shared = SharedMods.is(owner);
                Path mods = shared ? owner : owner.resolve("mods");
                Path off = mods.resolve(kept.name() + PendingPlan.DISABLED_SUFFIX);
                if (Files.exists(mods.resolve(kept.name())) || Files.exists(off)) {
                    problem = kept.name() + " is in the mods folder already.";
                    continue;
                }
                try {
                    Files.createDirectories(mods);
                    Files.move(file, shared ? mods.resolve(kept.name()) : off);
                    // Put there on purpose, so the next start does not greet it as a stranger.
                    if (!shared) NewJars.rememberInstalled(owner, List.of(kept.name()));
                } catch (IOException e) {
                    problem = kept.name() + ": " + e.getMessage();
                }
                removeIfEmpty(file.getParent());
            }
        }
        return problem;
    }

    /** Deletes kept files now, for good. */
    public static String delete(Collection<Kept> chosen) {
        String problem = null;
        for (Kept kept : chosen) {
            for (Path file : kept.copies()) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException e) {
                    problem = kept.name() + ": " + e.getMessage();
                }
                removeIfEmpty(file.getParent());
            }
        }
        return problem;
    }

    /** Deletes what has been here for {@link #DAYS} days. Only jars in a folder named after a date. */
    public static void expire(Path gameDir) {
        try {
            List<Kept> over = list(gameDir).stream().filter(k -> k.daysLeft() == 0).toList();
            if (over.isEmpty()) return;
            String problem = delete(over);
            WorldPackMod.LOGGER.info("Deleted {} mod file(s) that were removed {} days ago{}", over.size(), DAYS,
                    problem == null ? "" : ", but not " + problem);
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not look through the removed mods: {}", e.toString());
        }
    }

    private static Set<Path> owners(Path gameDir) {
        Set<Path> out = new LinkedHashSet<>();
        out.add(gameDir);
        // A server shares nothing with whatever else is on its machine.
        if (PackLoader.onServer()) return out;
        for (OtherGame.Place place : OtherGame.everywhere(gameDir)) out.add(place.folder());
        for (OtherGame.Game game : List.of(OtherGame.FORGE, OtherGame.NEOFORGE)) out.add(SharedMods.dir(game));
        return out;
    }

    private static List<Path> days(Path owner) {
        try (Stream<Path> all = Files.list(folder(owner))) {
            return all.filter(d -> Files.isDirectory(d) && date(d) != null).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static List<Path> files(Path day) {
        try (Stream<Path> all = Files.list(day)) {
            return all.filter(f -> f.toString().endsWith(".jar") && Files.isRegularFile(f)).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static LocalDate date(Path day) {
        try {
            return LocalDate.parse(day.getFileName().toString());
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static void removeIfEmpty(Path day) {
        try {
            Files.deleteIfExists(day);
        } catch (IOException ignored) {
            // Something is still in it.
        }
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }
}
