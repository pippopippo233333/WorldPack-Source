package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Finds the build of a mod that a server is actually running, and fetches it.
 *
 * <h2>The problem this is the answer to</h2>
 *
 * <p>A server refuses a client whose Numismatics is not its Numismatics. Both sides have the mod;
 * the builds differ; the rejection names ids and never versions. Every tier above this one is
 * therefore useless - there is nothing to switch off, nothing missing to download, and the two
 * halves of the rejection undo each other on alternate restarts (see {@link JoinNotes}).
 *
 * <p>The answer that had been reached for was "install the server's modpack by hand". That is not
 * an answer. It is the exact task this mod exists to take off a player, handed back to them at the
 * one moment it is hardest - they cannot see the pack, they do not know which version of it, and
 * the reason they cannot join is precisely that they cannot tell which builds are wanted.
 *
 * <h2>How the version is worked out</h2>
 *
 * <p>From the channel names in the rejection, via {@link ChannelFingerprint}. The server said it
 * requires {@code numismatics:vendor_configuration} and a dozen more like it; a build either
 * registers those or it does not, and that is decidable by looking inside the jar.
 *
 * <p>So: take the jar that provides the mod here, ask Modrinth which project that file belongs to -
 * <b>by hash</b>, which cannot be wrong the way a name search can - and walk that project's builds
 * newest first, fetching each and looking inside it, until one matches. The one that matches is the
 * server's build, not a guess about it.
 *
 * <p>Identifying by hash also solves the case a name search cannot touch: {@code sable} is not a
 * project at all, it rides inside Create Aeronautics' bundle. Its local jar hashes to that bundle,
 * so the walk is over the bundle's builds, and the fingerprint finds the channel inside the nested
 * jar. The mod that is impossible to search for is found without ever searching for it.
 *
 * <h2>What it costs, and why that is acceptable</h2>
 *
 * <p>Downloads. Up to {@link #MAX_BUILDS} per mod, each thrown away if it does not match. That is
 * real bandwidth, so it happens only on an explicit press, it says what it is doing while it does
 * it, and it stops at the first match rather than gathering options. The alternative on offer was a
 * player downloading an entire modpack by hand, so a few megabytes of candidates is not the
 * expensive option here.
 *
 * <p>Nothing is enabled and nothing is deleted. A match arrives parked, exactly as every other
 * download in this mod does, and the pack switch that follows is what turns it on.
 */
public final class BuildHunt {

    /** Builds tried per mod before giving up. Ten years of releases is not what went wrong. */
    private static final int MAX_BUILDS = 12;

    /** Where candidates land while they are being looked at. Emptied as it goes. */
    private static final String SCRATCH = "hunt";

    private BuildHunt() {
    }

    /**
     * A build that turned out to be the one the server is running.
     *
     * @param modId    the mod the server disagreed about
     * @param replaced the jar here that has the wrong build of it, to be switched off
     * @param fileName the jar that arrived, parked, in {@code mods/}
     */
    public record Found(String modId, ModJar replaced, String fileName) {
    }

    /**
     * @param found     the builds that matched, in the order they were found
     * @param gaveUp    mod ids no build could be found for, with the reason
     */
    public record Result(List<Found> found, Map<String, String> gaveUp) {

        public boolean any() {
            return !found.isEmpty();
        }
    }

    /**
     * Hunts for the build of each mod that registers the channels the server asked for.
     *
     * @param wanted mod id to the channel paths the server required and this client does not have
     * @param jars   what is in {@code mods/} now, enabled and parked alike
     * @param say    told what is happening, for the screen to show; called off the render thread
     */
    public static Result hunt(Path gameDir, Map<String, Set<String>> wanted, List<ModJar> jars,
                              String loader, String minecraft, Consumer<String> say) {
        List<Found> found = new ArrayList<>();
        Map<String, String> gaveUp = new LinkedHashMap<>();
        Path scratch = Storage.configDir(gameDir).resolve(SCRATCH);

        try {
            for (Map.Entry<String, Set<String>> entry : wanted.entrySet()) {
                String modId = entry.getKey();
                Set<String> names = ChannelFingerprint.testable(entry.getValue());
                if (names.isEmpty()) {
                    // Every channel it named is one built at runtime. Said plainly rather than
                    // reported as "no build matched", which would blame the mod for our blindness.
                    gaveUp.put(modId, "the server did not name any channel that identifies a build");
                    continue;
                }
                ModJar here = providerOf(modId, jars);
                if (here == null) {
                    gaveUp.put(modId, "no jar here provides it, so there is nothing to match");
                    continue;
                }
                one(gameDir, scratch, modId, names, here, loader, minecraft, say, found, gaveUp);
            }
        } finally {
            wipe(scratch);
        }
        return new Result(found, gaveUp);
    }

    /** One mod: identify its project, then walk its builds until the channels match. */
    private static void one(Path gameDir, Path scratch, String modId, Set<String> names,
                            ModJar here, String loader, String minecraft, Consumer<String> say,
                            List<Found> found, Map<String, String> gaveUp) {
        say.accept("Looking up " + modId + "...");
        String project = projectOf(here, modId, loader, minecraft);
        if (project == null) {
            gaveUp.put(modId, "Modrinth does not know the jar you have (" + here.enabledFileName()
                    + ")");
            return;
        }

        List<Modrinth.Hit> builds = Modrinth.buildsOf(project, loader, minecraft, MAX_BUILDS);
        if (builds.isEmpty()) {
            gaveUp.put(modId, "Modrinth lists no build of it for this loader");
            return;
        }

        String have = PackTransfer.sha1(here.path());
        int tried = 0;
        for (Modrinth.Hit build : builds) {
            // The build already installed is the one that was refused. Skipping it is not an
            // optimisation - fetching it again and matching it would be the worst possible answer.
            if (have != null && have.equalsIgnoreCase(build.sha1())) continue;

            tried++;
            say.accept("Trying " + modId + " " + build.versionNumber() + " (" + tried + " of "
                    + Math.min(builds.size(), MAX_BUILDS) + ")");
            Path candidate = scratch.resolve(build.sha1() + ".jar");
            String problem = Modrinth.download(build, candidate);
            if (problem != null) {
                WorldPackMod.LOGGER.debug("Could not fetch a candidate build: {}", problem);
                continue;
            }
            boolean match = ChannelFingerprint.carries(candidate, names);
            if (!match) {
                delete(candidate);
                continue;
            }

            Path target = gameDir.resolve("mods").resolve(build.fileName()
                    + com.example.worldpack.loader.PendingPlan.DISABLED_SUFFIX);
            if (!move(candidate, target)) {
                gaveUp.put(modId, "the right build was found but could not be written to mods/");
                return;
            }
            WorldPackMod.LOGGER.info("{} {} registers the channels this server asked for, so that "
                    + "is the build it is running.", modId, build.versionNumber());
            found.add(new Found(modId, here, build.fileName()));
            return;
        }
        gaveUp.put(modId, "none of the " + tried + " newest builds registers those channels");
    }

    /**
     * Which Modrinth project the installed jar belongs to.
     *
     * <p>By hash first and by name second, in that order for a reason: the hash is an identity and
     * the name is a guess. A search for {@code sable} finds projects called Sable, none of which
     * are the Create Aeronautics bundle that actually carries it - and the hash of the file on disk
     * says "this is the bundle" without knowing anything about mods at all.
     */
    private static String projectOf(ModJar jar, String modId, String loader, String minecraft) {
        String sha1 = PackTransfer.sha1(jar.path());
        if (sha1 != null) {
            Modrinth.Lookup lookup = Modrinth.resolve(List.of(sha1));
            Modrinth.Hit known = lookup.found().get(sha1.toLowerCase(Locale.ROOT));
            if (known != null && !known.projectId().isBlank()) return known.projectId();
        }
        // The jar's own name for the mod is one more search, for ids that are no project's slug.
        String name = jar.mods().stream().filter(m -> m.modId().equalsIgnoreCase(modId))
                .map(ModEntry::displayName).filter(n -> n != null && !n.isBlank()).findFirst().orElse(null);
        Modrinth.Hit guessed = Modrinth.resolveById(modId, loader, minecraft, null, name);
        return guessed == null || guessed.projectId().isBlank() ? null : guessed.projectId();
    }

    /** The jar here that puts that mod into the game, whether it declares it or carries it. */
    private static ModJar providerOf(String modId, List<ModJar> jars) {
        for (ModJar jar : jars) {
            if (jar.modIds().stream().anyMatch(id -> id.equalsIgnoreCase(modId))) return jar;
        }
        for (ModJar jar : jars) {
            if (jar.provides(modId)) return jar;
        }
        return null;
    }

    private static boolean move(Path from, Path to) {
        try {
            Files.createDirectories(to.getParent());
            Files.move(from, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not put {} into mods/: {}", to.getFileName(),
                    e.toString());
            return false;
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not delete a candidate build: {}", e.toString());
        }
    }

    /** Leaves nothing behind, however the hunt ended. */
    private static void wipe(Path scratch) {
        if (!Files.isDirectory(scratch)) return;
        try (java.util.stream.Stream<Path> files = Files.list(scratch)) {
            files.forEach(BuildHunt::delete);
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not tidy {}: {}", scratch, e.toString());
        }
        delete(scratch);
    }
}
