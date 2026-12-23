package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.stream.Stream;

/**
 * The other Minecraft instances on this computer, as a place to get a mod from.
 *
 * <h2>The mod that "is not on Modrinth" and is sitting on the disk</h2>
 *
 * <p>A server asked for {@code pipeorgans}. Nothing on Modrinth is called that, no search finds it,
 * and the screen said "not on Modrinth - you will have to find these yourself". Every word of that
 * was wrong. The mod is on Modrinth, published as <b>Create: Sound of Steam</b>, and no amount of
 * searching for {@code pipeorgans} will ever produce that name. {@code create_bb} is published as
 * <b>Create: Blocks &amp; Bogies</b>. A mod id is not a project name and nothing maps between them.
 *
 * <p>Meanwhile the player had the jar. It was in the instance next door - the server's own modpack,
 * downloaded to look at - which is the ordinary situation for somebody trying to join a modded
 * server, and the one case where the answer needs no network, no search, no guessing and no
 * agreement from anybody: <b>copy the file</b>.
 *
 * <p>It is also the most accurate answer available. A download picks the newest build of a project;
 * the instance next door has the build that pack actually runs, which is the build the server is
 * running, which is the thing every other part of this problem is trying to work out.
 *
 * <h2>Where it looks, and where it does not</h2>
 *
 * <p>Sibling folders of this instance, and nothing else. A launcher keeps its instances beside each
 * other - {@code .../profiles/<name>} for the Modrinth app, {@code .../instances/<name>/.minecraft}
 * for the MultiMC family - so the parent of the game directory is the launcher's own list of
 * instances and needs no configuration to find. Nothing outside it is read, nothing is searched for
 * on the wider disk, and no folder is opened that does not have a {@code mods} directory in it.
 *
 * <p>Read-only, always. Files are copied, never moved, and the instance they came from is not
 * written to in any way - somebody who fixes a join must not find that they have broken the pack
 * they took the jar from.
 *
 * <p>And only jars for this game. The instances beside this one are, by definition, other games -
 * see {@link #fits}, and the NeoForge 1.21.1 instance that borrowed a Forge 1.20.1 mod because the
 * id matched.
 */
public final class Neighbours {

    /** Instances looked at. A launcher list is short; a hundred would be somebody else's problem. */
    private static final int MAX_INSTANCES = 40;

    /** Mod ids that are a loader rather than a mod. Requiring one is a jar naming its game. */
    private static final Set<String> LOADERS =
            Set.of("forge", "neoforge", "fabricloader", "fabric", "quilt_loader", "quilt");

    private Neighbours() {
    }

    /**
     * The instance folders beside this one.
     *
     * <p>{@code .minecraft} is stepped over on the way up, because in the MultiMC shape the game
     * directory is inside the instance rather than being it, and the siblings are one level further
     * out. The check for a {@code mods} folder is what keeps the rest of the launcher's furniture -
     * caches, java installs, a downloads folder - out of the list.
     */
    public static List<Path> instances(Path gameDir) {
        if (gameDir == null) return List.of();
        Path here = gameDir.toAbsolutePath().normalize();
        Path parent = here.getParent();
        if (parent != null && ".minecraft".equalsIgnoreCase(String.valueOf(here.getFileName()))) {
            here = parent;
            parent = parent.getParent();
        }
        if (parent == null) return List.of();

        List<Path> out = new ArrayList<>();
        try (Stream<Path> children = Files.list(parent)) {
            for (Path child : children.toList()) {
                if (out.size() >= MAX_INSTANCES) break;
                if (!Files.isDirectory(child)) continue;
                if (child.equals(here)) continue;
                if (Files.isDirectory(child.resolve("mods"))) {
                    out.add(child);
                } else if (Files.isDirectory(child.resolve(".minecraft").resolve("mods"))) {
                    out.add(child.resolve(".minecraft"));
                }
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not list the instances beside this one: {}",
                    e.toString());
        }
        return out;
    }

    /**
     * Looks for a jar providing each of those mods, in the instances beside this one.
     *
     * <p>Stops as soon as every id is answered, and reads each jar once. Bundled mods count: a jar
     * that carries the id puts it into the game exactly as one that declares it does, which is the
     * whole of {@link ModJar#provides}.
     *
     * @param modIds    what is wanted, lower case or not
     * @param loader    {@code "neoforge"} or {@code "forge"}, the one running now
     * @param minecraft the Minecraft version running now
     * @param satisfies whether a version falls inside a Maven range - see
     *                  {@code DependencyChecker.satisfies}
     * @param versions  mod id to the version a server said it runs, lower case ids. A jar declaring
     *                  one of those mods at another version is passed over: a Farmer's Delight 1.2.9
     *                  copied for a server on 1.3.4 left the player exactly as short of it as before,
     *                  and stopped the right one being downloaded. Empty accepts any version.
     * @return mod id to the jar file that provides it, for the ids that were found
     */
    public static Map<String, Path> find(Path gameDir, Collection<String> modIds, String loader,
            String minecraft, BiPredicate<String, String> satisfies, Map<String, String> versions) {
        Set<String> wanted = new LinkedHashSet<>();
        for (String id : modIds) {
            if (id != null && !id.isBlank()) wanted.add(id.toLowerCase(Locale.ROOT));
        }
        Map<String, Path> found = new LinkedHashMap<>();
        if (wanted.isEmpty()) return found;

        List<Path> places = new ArrayList<>();
        for (Path instance : instances(gameDir)) places.add(instance.resolve("mods"));
        // Last: what is only in the shared folder is an old build as often as not.
        Path shared = SharedMods.dir(OtherGame.game(gameDir));
        if (Files.isDirectory(shared)) places.add(shared);
        for (Path mods : places) {
            if (wanted.isEmpty()) break;
            List<Path> candidates = new ArrayList<>();
            try (Stream<Path> files = Files.list(mods)) {
                for (Path file : files.toList()) {
                    if (!Files.isRegularFile(file)) continue;
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!name.endsWith(".jar") && !name.endsWith(".jar.disabled")) continue;
                    // Never this mod. A second copy of WorldPack in the folder is a mod loading
                    // twice, which is a crash, and it is never what anybody was short of.
                    if (name.startsWith("worldpack")) continue;
                    candidates.add(file);
                }
            } catch (IOException | RuntimeException e) {
                WorldPackMod.LOGGER.debug("Could not read the mods in {}: {}", mods,
                        e.toString());
                continue;
            }

            // Opened several at a time. An instance next door is a whole modpack - three hundred
            // jars is normal - and each one is a zip to open, find a manifest in and parse. One at a
            // time that is a real wait on a screen somebody is watching, and unlike the Modrinth
            // searches it is not even mostly waiting: it is disk and decompression, which is exactly
            // what more than one core is for.
            //
            // The list keeps its order, so which jar answers an id does not depend on which thread
            // finished first. That matters: two jars in one folder can both provide an id, and the
            // one picked has to be the same every time somebody presses the button.
            List<ModJar> read = candidates.parallelStream()
                    .map(ModFolderScanner::readOne)
                    .toList();
            for (int i = 0; i < read.size() && !wanted.isEmpty(); i++) {
                ModJar jar = read.get(i);
                if (jar == null) continue;
                if (!fits(jar, loader, minecraft, satisfies)) continue;
                for (String id : new ArrayList<>(wanted)) {
                    if (!jar.provides(id)) continue;
                    if (JoinPlan.isOtherBuild(jar, id, versions.get(id))) continue;
                    found.put(id, candidates.get(i));
                    wanted.remove(id);
                }
            }
        }
        return found;
    }

    /**
     * Whether a jar from another instance is for the game this one is running.
     *
     * <h2>The bug this exists because of</h2>
     *
     * <p>A NeoForge 1.21.1 instance was short of {@code moonlight}, found it in the Forge 1.20.1
     * instance next door, copied it in, and produced a game that would not start: <i>Vista needs
     * moonlight [1.21-3.3.1,), but you have 1.20-2.16.14</i>. The mod id matched perfectly. Nothing
     * else did. A launcher's instances are its list of <b>different</b> games, and the one thing
     * they have in common is a folder called {@code mods}, so a search by mod id alone was always
     * going to walk into this - it had simply not been asked for a mod that two instances both had.
     *
     * <p>Worse than useless, because a jar for the wrong game is not a mod that fails to help: it is
     * a new blocking error, in place of the plain missing mod that WorldPack knew how to download.
     *
     * <h2>What is checked</h2>
     *
     * <p>What the jar itself says, out of the manifest already read. A mod that requires
     * {@code minecraft} in a range this version is outside of is for another game; a mod that
     * requires the <b>other</b> loader is for another game. Both are refusals the loader would make
     * anyway, made here instead, before the file is in the folder.
     *
     * <p>A jar that says neither is taken. Some perfectly good mods declare nothing at all, an
     * unreadable manifest is not evidence of a mismatch, and the alternative to a borrowed jar is a
     * download that may not exist - so silence is not treated as a refusal. The wrong ones are still
     * caught afterwards by the dependency check, which is where every other bad jar is caught.
     */
    private static boolean fits(ModJar jar, String loader, String minecraft,
            BiPredicate<String, String> satisfies) {
        String running = loader == null ? "" : loader.toLowerCase(Locale.ROOT);
        for (ModEntry mod : jar.mods()) {
            for (ModDependency dep : mod.dependencies()) {
                if (dep.kind() != ModDependency.Kind.REQUIRED) continue;
                String on = dep.modId() == null ? "" : dep.modId().toLowerCase(Locale.ROOT);
                if (on.equals("minecraft")) {
                    // The loader for 1.21.1 also starts mods that ask for 1.21 only.
                    if (!satisfies.test(dep.versionRange(), minecraft) && !("1.21.1".equals(minecraft)
                            && satisfies.test(dep.versionRange(), "1.21"))) return false;
                } else if (LOADERS.contains(on) && !on.equals(running)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Copies a jar in, switched off.
     *
     * <p>Parked on arrival like every other mod that appears because of a join - see
     * {@code LoadoutApplier.parkUnwanted}. Copying an enabled jar into a running instance's folder
     * would change what the next launch loads without anybody switching to anything.
     *
     * @return the file that was written, or null when it could not be
     */
    public static Path copyIn(Path gameDir, Path source) {
        String name = source.getFileName().toString();
        if (name.toLowerCase(Locale.ROOT).endsWith(PendingPlan.DISABLED_SUFFIX)) {
            name = name.substring(0, name.length() - PendingPlan.DISABLED_SUFFIX.length());
        }
        Path target = gameDir.resolve("mods").resolve(name + PendingPlan.DISABLED_SUFFIX);
        try {
            Files.createDirectories(target.getParent());
            // Already here in one spelling or the other: nothing to do, and overwriting a file the
            // player may have chosen is not this method's business.
            if (Files.exists(target) || Files.exists(target.resolveSibling(name))) return target;
            Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES);
            WorldPackMod.LOGGER.info("Copied {} from {}", name, source.getParent().getParent());
            return target;
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not copy {}: {}", name, e.toString());
            return null;
        }
    }
}
