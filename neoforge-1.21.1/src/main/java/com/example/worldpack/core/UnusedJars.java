package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which packs and mods need each jar in {@code mods/}, and removing jars: for good, or for a while ({@link RemovedJars}).
 *
 * <p>WorldPack never deletes a jar by itself: an update leaves the old build switched off, and a
 * deleted pack leaves its mods. That is right for each of those moments and adds up to gigabytes
 * over months, so the player is shown what is left over and decides.
 *
 * <p>"No pack" is asked the way a switch asks it, through {@link LoadoutApplier#resolve}: which of
 * two builds a pack gets, what its mods require and what is always on are all in there already, and
 * a second opinion here would one day disagree with it.
 */
public final class UnusedJars {

    /**
     * One jar and who needs it.
     *
     * @param folder  the instance it is in, or the first of them
     * @param here    whether that is the running one
     * @param packs   the packs that switch it on, by name, those of other instances too
     * @param mods    the mods of those packs that require it, by name
     * @param instead the build of the same mod that packs use, when this one is not it, or null
     * @param known   false when nothing can be said: a library that declares no mod, or no packs at all
     * @param breaks  whether removing these copies takes it from a pack; false when only packs of
     *                instances outside the scope use it, which keep theirs
     * @param copies  the file under each of the instances looked at
     */
    public record Item(Path folder, boolean here, ModJar jar, long size, List<String> packs, List<String> mods, ModJar instead,
                       boolean known, boolean breaks, List<ModJar> copies) {
        public Path path() {
            return this.jar.path();
        }

        /** Switched on: open in the running game, or about to be loaded by the other instance. */
        public boolean running() {
            return this.copies.stream().anyMatch(ModJar::enabled);
        }

        public boolean needed() {
            return running() || !this.known || !this.packs.isEmpty();
        }

        /** The instances it is in, by name. */
        public String places() {
            return String.join(", ", this.copies.stream()
                    .map(c -> OtherGame.name(SharedMods.is(c.path().getParent()) ? c.path().getParent()
                            : c.path().getParent().getParent())).distinct().toList());
        }
    }

    private UnusedJars() {
    }

    /** Which instances to look through. */
    public enum Scope { HERE, NEOFORGE, FORGE, ALL }

    /**
     * The instances a scope covers. Another one only when it has packs: without any, its jars are
     * turned on and off by hand, and off does not mean unneeded.
     */
    public static List<Path> folders(Path gameDir, Scope scope) {
        if (scope == Scope.HERE) return List.of(gameDir);
        List<Path> out = new ArrayList<>();
        String wanted = scope == Scope.ALL ? null : scope.name().toLowerCase(Locale.ROOT);
        LoaderVersions.Loader mine = PackLoader.loader();
        if (wanted == null || mine != null && mine.id().equals(wanted)) out.add(gameDir);
        for (OtherGame.Place place : OtherGame.everywhere(gameDir)) {
            if (wanted != null && !place.game().loader().id().equals(wanted)) continue;
            if (!Storage.loadProfiles(place.folder()).isEmpty()) out.add(place.folder());
        }
        return out;
    }

    /**
     * Every jar of the instances a scope covers, one row for each file. A file that a pack of any
     * instance uses is needed, also when that instance is outside the scope: it is one file under
     * several names ({@link SharedMods}), and removing one name of it would free nothing.
     */
    public static List<Item> find(Path gameDir, Scope scope) {
        Map<OtherGame.Game, Set<Path>> covered = new LinkedHashMap<>();
        for (Path folder : folders(gameDir, scope)) {
            covered.computeIfAbsent(OtherGame.game(folder), k -> new java.util.LinkedHashSet<>()).add(folder);
        }
        List<Path> withPacks = folders(gameDir, Scope.ALL);
        List<Item> out = new ArrayList<>();
        covered.forEach((game, mine) -> {
            Map<String, List<Item>> files = new LinkedHashMap<>();
            Map<Path, List<ModJar>> jars = new LinkedHashMap<>();
            for (Path folder : withPacks) {
                if (!OtherGame.game(folder).equals(game)) continue;
                List<Item> own = look(gameDir, folder);
                jars.put(folder, own.stream().map(Item::jar).toList());
                for (Item i : own) {
                    files.computeIfAbsent(i.jar().fileName() + "|" + i.size(), k -> new ArrayList<>()).add(i);
                }
            }
            for (List<Item> same : files.values()) {
                List<Item> ours = same.stream().filter(i -> mine.contains(i.folder())).toList();
                if (!ours.isEmpty()) out.add(ours.size() == same.size() && same.size() == 1 ? same.get(0) : join(ours, same));
            }
            for (Path file : SharedMods.inNone(game, everyInstance(gameDir, game))) out.add(alone(gameDir, file, jars));
        });
        out.sort(ORDER);
        return out;
    }

    private static List<Path> everyInstance(Path gameDir, OtherGame.Game game) {
        List<Path> out = new ArrayList<>();
        if (OtherGame.game(gameDir).equals(game)) out.add(gameDir);
        for (OtherGame.Place place : OtherGame.everywhere(gameDir)) if (place.game().equals(game)) out.add(place.folder());
        return out;
    }

    private static Item join(List<Item> ours, List<Item> same) {
        Item first = ours.stream().filter(i -> i.jar().enabled()).findFirst().orElse(ours.get(0));
        Set<String> packs = new java.util.LinkedHashSet<>();
        Set<String> mods = new TreeSet<>();
        for (Item i : same) {
            for (String pack : i.packs()) packs.add(pack + " (" + OtherGame.name(i.folder()) + ")");
            mods.addAll(i.mods());
        }
        return new Item(first.folder(), first.here(), first.jar(), first.size(), List.copyOf(packs), List.copyOf(mods),
                first.instead(), same.stream().allMatch(Item::known), ours.stream().anyMatch(Item::needed),
                ours.stream().map(Item::jar).toList());
    }

    /** A file only the shared folder still has: needed when a pack asks for that mod and has none. */
    private static Item alone(Path gameDir, Path file, Map<Path, List<ModJar>> instances) {
        ModJar jar = ModFolderScanner.readOff(file);
        List<String> packs = new ArrayList<>();
        instances.forEach((folder, own) -> {
            if (own.stream().anyMatch(o -> o.identityIds().stream().anyMatch(jar.identityIds()::contains))) return;
            ModAliases.in(folder, () -> {
                for (LoadoutProfile pack : Storage.loadProfiles(folder)) {
                    if (pack.wants(jar)) packs.add(pack.name + " (" + OtherGame.name(folder) + ")");
                }
                return null;
            });
        });
        return new Item(file.getParent(), false, jar, size(file), packs, List.of(), null,
                !instances.isEmpty() && jar.readable() && !jar.mods().isEmpty(), !packs.isEmpty(), List.of(jar));
    }

    private static final Comparator<Item> ORDER =
            Comparator.comparing(Item::needed).thenComparing(Comparator.comparingLong(Item::size).reversed());

    private static List<Item> look(Path gameDir, Path folder) {
        return folder.equals(gameDir) ? find(folder, true) : ModAliases.in(folder, () -> find(folder, false));
    }

    /**
     * Every jar of one instance: the ones nothing needs first, then the others, each biggest first. Reads every
     * pack against every jar: not for each frame.
     */
    private static List<Item> find(Path gameDir, boolean here) {
        List<ModJar> jars = here ? ModFolderScanner.scan(gameDir) : ModFolderScanner.scanElsewhere(gameDir);
        List<LoadoutProfile> all = Storage.loadProfiles(gameDir);
        Map<Path, Set<String>> packs = new HashMap<>();
        Map<Path, Set<String>> mods = new HashMap<>();
        Map<Path, ModJar> used = new LinkedHashMap<>();
        for (LoadoutProfile pack : all) {
            Set<ModJar> on = LoadoutApplier.resolve(pack, jars);
            Map<String, ModJar> byId = new HashMap<>();
            for (ModJar jar : on) {
                packs.computeIfAbsent(jar.path(), k -> new TreeSet<>()).add(pack.name);
                used.put(jar.path(), jar);
                for (String id : jar.modIds()) byId.putIfAbsent(id.toLowerCase(Locale.ROOT), jar);
            }
            for (ModJar jar : on) {
                for (ModEntry mod : jar.mods()) {
                    for (ModDependency dep : mod.dependencies()) {
                        if (!dep.mandatory() || dep.modId() == null) continue;
                        ModJar provider = byId.get(dep.modId().toLowerCase(Locale.ROOT));
                        if (provider == null || provider == jar) continue;
                        mods.computeIfAbsent(provider.path(), k -> new TreeSet<>()).add(jar.label());
                    }
                }
            }
            // Fixed to this very file, even if something else keeps it off just now.
            if (pack.jarFor == null) continue;
            for (ModJar jar : jars) {
                if (pack.jarFor.values().stream().anyMatch(jar.enabledFileName()::equalsIgnoreCase)) {
                    packs.computeIfAbsent(jar.path(), k -> new TreeSet<>()).add(pack.name);
                }
            }
        }
        List<Item> out = new ArrayList<>();
        for (ModJar jar : jars) {
            ModJar instead = null;
            if (!packs.containsKey(jar.path())) {
                for (ModJar other : used.values()) {
                    if (other.identityIds().stream().anyMatch(jar.identityIds()::contains)) instead = other;
                }
            }
            out.add(new Item(gameDir, here, jar, size(jar.path()), List.copyOf(packs.getOrDefault(jar.path(), Set.of())),
                    List.copyOf(mods.getOrDefault(jar.path(), Set.of())), instead,
                    !all.isEmpty() && jar.readable() && !jar.mods().isEmpty(), packs.containsKey(jar.path()), List.of(jar)));
        }
        out.sort(ORDER);
        return out;
    }

    /** The jars of this folder alone, with no look at other instances: a server has none. */
    static List<Item> own(Path gameDir) {
        return find(gameDir, true);
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    /**
     * Removes jars, for good or into {@link RemovedJars}. Each is checked again first: one that was
     * unneeded when it was shown and is needed now stays, and so does one the game has open.
     *
     * @return null when all were removed, otherwise what went wrong
     */
    public static String remove(Path gameDir, Scope scope, Collection<Item> chosen, boolean keep) {
        Map<Path, Item> now = new HashMap<>();
        for (Item item : find(gameDir, scope)) now.put(item.path(), item);
        Map<OtherGame.Game, Set<Path>> before = shared(gameDir);
        int all = 0;
        int done = 0;
        String problem = null;
        for (Item item : chosen) {
            Item current = now.get(item.path());
            if (current == null || current.running() || !item.needed() && current.needed()) continue;
            for (ModJar copy : current.copies()) {
                all++;
                try {
                    if (keep) RemovedJars.keep(copy.path());
                    else Files.delete(copy.path());
                    done++;
                } catch (IOException e) {
                    problem = copy.fileName() + ": " + e.getMessage();
                }
            }
        }
        if (all == 0) return "Nothing was removed: these files are in use now.";
        // The shared folder's name for a file goes with the last instance that had it, or its space
        // would never come back. Only for these: others there were already in no instance. Kept or
        // not, because what is kept is the same file.
        for (Map.Entry<OtherGame.Game, Set<Path>> game : shared(gameDir).entrySet()) {
            for (Path file : game.getValue()) {
                if (before.getOrDefault(game.getKey(), Set.of()).contains(file)) continue;
                try {
                    Files.delete(file);
                } catch (IOException e) {
                    if (problem == null) problem = file.getFileName() + ": " + e.getMessage();
                }
            }
        }
        WorldPackMod.LOGGER.info("{} {} of {} mod file(s)", keep ? "Set aside" : "Deleted", done, all);
        return problem == null ? null : (all - done) + " of " + all + " files could not be removed: " + problem;
    }

    private static Map<OtherGame.Game, Set<Path>> shared(Path gameDir) {
        Map<OtherGame.Game, Set<Path>> out = new HashMap<>();
        for (OtherGame.Game game : List.of(OtherGame.FORGE, OtherGame.NEOFORGE)) {
            out.put(game, Set.copyOf(SharedMods.inNone(game, everyInstance(gameDir, game))));
        }
        return out;
    }
}
