package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * One folder with every mod file of every instance, for each loader: {@code WorldPack/mods/}.
 *
 * <p>A file here and the same file in an instance are hard links: two names for one file, which takes
 * its space once. The folder belongs to no instance, so removing one in the launcher takes nothing
 * from the others, and an instance started without WorldPack still has real files in its folder.
 *
 * <p><b>Nothing may write into a linked file.</b> It would change in every instance. Whatever
 * replaces a jar deletes the name first and writes a new file, as the downloads do.
 *
 * <p>Links need one drive. An instance on another one keeps its own files, shares none, and gets
 * copies of what it takes from here.
 */
public final class SharedMods {

    private static final String LINKING = ".link";

    private SharedMods() {
    }

    static Path root() {
        return LoaderInstall.root().resolveSibling("mods");
    }

    static Path dir(OtherGame.Game game) {
        return root().resolve(game.loader().id() + "-" + game.minecraft());
    }

    /** Whether this is the shared folder itself, where an instance's would be. */
    public static boolean is(Path folder) {
        return root().equals(folder.getParent());
    }

    /**
     * Adds an instance's mod files, and swaps its own copy of a file already here for a link. A file
     * that is switched on is left as it is: the game has it open. So is one with the name of another
     * file here; it is simply not shared.
     */
    static void share(Path gameDir, OtherGame.Game game) {
        Path dir = dir(game);
        int added = 0;
        int joined = 0;
        try (Stream<Path> all = Files.list(gameDir.resolve("mods"))) {
            Files.createDirectories(dir);
            for (Path file : all.toList()) {
                String name = shareable(file);
                if (name == null) continue;
                Path shared = dir.resolve(name);
                if (!Files.exists(shared)) {
                    try {
                        Files.createLink(shared, file);
                    } catch (IOException | UnsupportedOperationException e) {
                        WorldPackMod.LOGGER.info("This instance's mods stay its own, the disk cannot link them: {}",
                                e.toString());
                        break;
                    }
                    added++;
                } else if (off(file) && !Files.isSameFile(file, shared) && Files.size(file) == Files.size(shared)
                        && Files.mismatch(file, shared) == -1 && link(shared, file)) {
                    joined++;
                }
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not share this instance's mods: {}", e.toString());
        }
        if (added + joined > 0) {
            WorldPackMod.LOGGER.info("Shared mods folder: {} file(s) added, {} second copies joined", added, joined);
        }
    }

    private static boolean off(Path file) {
        return file.toString().toLowerCase(Locale.ROOT).endsWith(PendingPlan.DISABLED_SUFFIX);
    }

    /** The jar's own name, without the ending that turns it off; null for anything not shared. */
    private static String shareable(Path file) {
        String name = canonical(file);
        String lower = name.toLowerCase(Locale.ROOT);
        // Never WorldPack: each instance has its own version, and two in one game is a crash.
        return lower.endsWith(".jar") && !lower.startsWith("worldpack") && Files.isRegularFile(file) ? name : null;
    }

    static String canonical(Path file) {
        String name = file.getFileName().toString();
        return off(file) ? name.substring(0, name.length() - PendingPlan.DISABLED_SUFFIX.length()) : name;
    }

    /** Puts a link to a shared file at {@code target}, whole or not at all. A copy on another drive. */
    private static boolean link(Path shared, Path target) {
        Path fresh = target.resolveSibling(target.getFileName() + LINKING);
        try {
            Files.createDirectories(target.getParent());
            Files.deleteIfExists(fresh);
            try {
                Files.createLink(fresh, shared);
            } catch (IOException | UnsupportedOperationException e) {
                if (Files.exists(target)) return false;
                Files.copy(shared, fresh);
            }
            Files.move(fresh, target, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            try {
                Files.deleteIfExists(fresh);
            } catch (IOException ignored) {
                // Its ending keeps every loader from reading it.
            }
            return false;
        }
    }

    /**
     * Fills in a download from here when this very file is: same name, same hash.
     *
     * @return false when it has to be downloaded
     */
    static boolean take(String fileName, String sha1, Path target) {
        if (sha1 == null || sha1.isBlank() || fileName == null) return false;
        for (OtherGame.Game game : List.of(OtherGame.FORGE, OtherGame.NEOFORGE)) {
            Path dir = dir(game);
            Path shared = dir.resolve(fileName).normalize();
            if (!dir.equals(shared.getParent()) || !Files.isRegularFile(shared)) continue;
            if (!sha1.equalsIgnoreCase(sha1(shared)) || !link(shared, target)) continue;
            WorldPackMod.LOGGER.info("{} was in the shared mods folder, nothing to download", fileName);
            return true;
        }
        return false;
    }

    private static String sha1(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            return "";
        }
    }

    private static List<Path> files(OtherGame.Game game) {
        if (!Files.isDirectory(dir(game))) return List.of();
        try (Stream<Path> all = Files.list(dir(game))) {
            return all.filter(f -> shareable(f) != null && !off(f)).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static boolean has(Path gameDir, String name) {
        Path mods = gameDir.resolve("mods");
        return Files.exists(mods.resolve(name)) || Files.exists(mods.resolve(name + PendingPlan.DISABLED_SUFFIX));
    }

    /** The files here that none of these instances has. */
    static List<Path> inNone(OtherGame.Game game, Collection<Path> instances) {
        return files(game).stream().filter(f -> instances.stream()
                .noneMatch(i -> has(i, f.getFileName().toString()))).toList();
    }

    // ------------------------------------------------------------------ adding to a pack

    /**
     * The mods here that an instance does not have in any version, the newest file of each, by name.
     * Another version of one it has is left out: every pack there takes the newest it finds, so
     * adding it here would change packs nobody was editing. Reads the jars: workers only.
     */
    public static List<ModJar> offers(Path gameDir) {
        OtherGame.Game game = OtherGame.game(gameDir);
        List<ModJar> own = ModFolderScanner.scanElsewhere(gameDir);
        Set<String> have = new HashSet<>();
        for (ModJar jar : own) have.addAll(jar.identityIds());
        List<ModJar> read = new ArrayList<>(files(game).stream().filter(f -> !has(gameDir, f.getFileName().toString()))
                .toList().parallelStream().map(ModFolderScanner::readOff).toList());
        read.sort(LoadoutApplier.preference(new LoadoutProfile()));
        List<ModJar> out = new ArrayList<>();
        for (ModJar jar : read) {
            if (!jar.readable() || jar.mods().isEmpty()) continue;
            if (jar.identityIds().stream().anyMatch(have::contains)) continue;
            have.addAll(jar.identityIds());
            out.add(jar);
        }
        out.sort(java.util.Comparator.comparing(j -> j.label().toLowerCase(Locale.ROOT)));
        return out;
    }

    /**
     * What was added.
     *
     * @param ids     the mod ids now in the instance's folder, for the pack
     * @param missing ids those mods need that are neither in the instance nor here
     */
    public record Added(Set<String> ids, Set<String> missing, String problem) {
    }

    /** Links chosen mods into an instance, switched off, with the mods here that they need. */
    public static Added add(Path gameDir, List<ModJar> chosen, List<ModJar> offers) {
        List<ModJar> own = ModFolderScanner.scanElsewhere(gameDir);
        Map<Path, ModJar> all = new LinkedHashMap<>();
        for (ModJar jar : chosen) all.put(jar.path(), jar);
        Set<String> ids = new LinkedHashSet<>();
        Set<String> missing = new LinkedHashSet<>();
        List<ModJar> open = new ArrayList<>(all.values());
        while (!open.isEmpty()) {
            ModJar jar = open.remove(0);
            for (ModEntry mod : jar.mods()) {
                for (ModDependency dep : mod.dependencies()) {
                    if (!dep.mandatory() || dep.modId() == null || DependencyChecker.partOfTheGame(dep.modId())) continue;
                    String id = dep.modId();
                    ModJar mine = own.stream().filter(j -> j.provides(id)).findFirst().orElse(null);
                    if (mine != null) {
                        // Here already, but this pack may not have it on.
                        ids.addAll(mine.modIds());
                        continue;
                    }
                    if (all.values().stream().anyMatch(j -> j.provides(id))) continue;
                    ModJar found = offers.stream().filter(j -> j.provides(id)).findFirst().orElse(null);
                    if (found == null) missing.add(id);
                    else if (all.putIfAbsent(found.path(), found) == null) open.add(found);
                }
            }
        }
        List<String> names = new ArrayList<>();
        String problem = null;
        for (ModJar jar : all.values()) {
            Path target = gameDir.resolve("mods").resolve(jar.fileName() + PendingPlan.DISABLED_SUFFIX);
            if (!link(jar.path(), target)) {
                problem = "Could not add " + jar.label() + ".";
                continue;
            }
            names.add(jar.fileName());
            ids.addAll(jar.modIds());
        }
        // Put there on purpose, so the next start does not greet them as strangers.
        NewJars.rememberInstalled(gameDir, names);
        return new Added(ids, missing, problem);
    }
}
