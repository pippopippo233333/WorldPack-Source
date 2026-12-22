package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Another build of a mod, for a mod whose own build refuses this loader version.
 *
 * <p>A mod's manifest can say which loader versions it runs on ("NeoForge [21.0.0-beta,21.1.227)"),
 * and the game refuses to start outside that range. WorldPack cannot change the loader version, so
 * the honest fix inside the mod is the one {@link ModpackFit} already makes for whole modpacks: look
 * at the project's other builds for this game and use one whose range includes this loader.
 *
 * <p>Modrinth does not record loader version ranges, only "neoforge" and "1.21.1", so the range has
 * to be read out of each candidate jar. Builds already in {@code mods/} are read from disk; others
 * are downloaded, hash-checked, into {@code config/worldpack/fit-check/}, read and deleted. At most
 * {@link #MAX_TRIES} downloads per mod, newest first.
 *
 * <p>Blocks on the network: workers only.
 */
public final class BuildFit {

    public static final int MAX_TRIES = 8;

    /**
     * What was found for one jar.
     *
     * @param release   the build that runs here, or null
     * @param projectId its Modrinth project, or null when the jar is not from Modrinth
     * @param problem   why nothing was found, when {@code release} is null
     */
    public record Fit(ModJar jar, String projectId, ModrinthBrowse.Release release, String problem) {
        public boolean found() {
            return this.release != null;
        }
    }

    private BuildFit() {
    }

    /** The jars this pack loads that refuse this loader version. */
    public static List<ModJar> refusing(LoadoutProfile pack, List<ModJar> jars, Side side,
                                        PackTransfer.Platform now) {
        List<ModJar> out = new ArrayList<>();
        for (ModJar jar : LoadoutApplier.resolve(pack, jars)) {
            if (!DependencyChecker.platformIssues(jar.mods(), side, now).isEmpty()) out.add(jar);
        }
        return out;
    }

    /** The newest build of this jar's project that runs on {@code now}. */
    public static Fit find(Path gameDir, ModJar jar, List<ModJar> onDisk, Side side,
                           PackTransfer.Platform now) {
        List<ModUpdate.Known> known = ModUpdate.identify(gameDir, List.of(jar));
        if (known.isEmpty() || known.get(0).projectId() == null) {
            return new Fit(jar, null, null, jar.label() + " is not a Modrinth download, so there "
                    + "are no other builds to look at.");
        }
        String projectId = known.get(0).projectId();
        String mine = known.get(0).sha1();
        List<ModrinthBrowse.Release> releases = ModrinthBrowse.versions(projectId, now.loader(), now.minecraft());

        Path dir = gameDir.resolve("config").resolve("worldpack").resolve("fit-check");
        int downloads = 0;
        int looked = 0;
        for (ModrinthBrowse.Release release : releases) {
            if (release.sha1() != null && release.sha1().equalsIgnoreCase(mine)) continue;
            looked++;
            ModJar candidate = onDisk(release, onDisk);
            Path temp = null;
            if (candidate == null) {
                if (downloads == MAX_TRIES) break;
                downloads++;
                temp = dir.resolve(release.fileName());
                try {
                    Files.createDirectories(dir);
                } catch (IOException e) {
                    return new Fit(jar, projectId, null, "Could not write to disk: " + e);
                }
                String failure = Modrinth.download(new Modrinth.Hit(release.sha1(), projectId,
                        release.number(), release.fileName(), release.url(), release.size()), temp);
                if (failure != null) {
                    delete(temp);
                    continue;
                }
                candidate = ModFolderScanner.readOne(temp);
            }
            boolean fits = candidate != null && !candidate.mods().isEmpty()
                    && DependencyChecker.platformIssues(candidate.mods(), side, now).isEmpty();
            if (temp != null) delete(temp);
            if (fits) return new Fit(jar, projectId, release, null);
            WorldPackMod.LOGGER.info("{} {} does not run on {} {} either", jar.label(),
                    release.number(), now.loader(), now.loaderVersion());
        }
        String name = DependencyChecker.platformName(now.loader());
        return new Fit(jar, projectId, null, looked == 0
                ? "Modrinth has no other build of " + jar.label() + " for this game."
                : "None of the " + looked + " other build(s) of " + jar.label() + " on Modrinth runs on "
                        + name + " " + now.loaderVersion() + ".");
    }

    /** A build that is already in {@code mods/}, enabled or parked, read from there. */
    private static ModJar onDisk(ModrinthBrowse.Release release, List<ModJar> jars) {
        String name = release.fileName().toLowerCase(Locale.ROOT);
        for (ModJar jar : jars) {
            if (jar.enabledFileName().toLowerCase(Locale.ROOT).equals(name)) return jar;
        }
        return null;
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // A leftover in fit-check is harmless and overwritten next time.
        }
    }
}
