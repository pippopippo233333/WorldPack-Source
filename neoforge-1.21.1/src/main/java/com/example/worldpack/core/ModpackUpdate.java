package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Updates a pack that was installed from a Modrinth modpack to a newer build of it, in place.
 *
 * <h2>In place, because the worlds are in the pack</h2>
 *
 * <p>Installing the new build beside the old one was the only way before this, and it left the
 * player with two packs and their worlds in the old one. So an update rewrites the existing pack:
 * same name, same worlds, same settings, a new mod list.
 *
 * <h2>Three stages, and nothing visible changes until the last</h2>
 *
 * <ol>
 *   <li>{@link #check} asks Modrinth which builds are newer than the installed one. No download.</li>
 *   <li>{@link #prepare} picks the newest of those that runs on this loader ({@link ModpackFit}),
 *       downloads its archive and its changed jars - every one parked on arrival, so the running
 *       set is untouched - and works out what the update would take away from the pack's worlds.
 *       A player can stop here and has lost nothing but disk space.</li>
 *   <li>{@link #apply} unpacks the archive's config overrides and rewrites the pack.</li>
 * </ol>
 *
 * <h2>The player's own changes survive</h2>
 *
 * <p>{@link LoadoutProfile#modpackMods} is what the modpack brought. An update replaces exactly that
 * set: a mod the player added afterwards stays, and a modpack mod the player switched off stays off
 * if the new build still ships it. A pack installed before that field existed has an empty one, and
 * then everything in it is taken to be the modpack's - the only reading available, and the one that
 * matches a pack nobody has edited.
 *
 * <p>Config overrides are the exception: the new build's files replace the old ones, as a launcher's
 * own modpack update does. A modpack's configs are part of what was tested, and a config written for
 * the old build's mods may not suit the new ones.
 *
 * <h2>A world must not lose saved content quietly</h2>
 *
 * <p>A modpack update that drops a mod leaves every block and item of it missing from the worlds
 * that used it - the same harm {@link DependencyChecker} blocks a pack edit over. {@link #prepare}
 * reports which of the pack's worlds have loaded a mod the new build no longer has, so the screen
 * can ask before {@link #apply} commits to it.
 */
public final class ModpackUpdate {

    private ModpackUpdate() {
    }

    // ------------------------------------------------------------------ check

    /**
     * What Modrinth says about a pack's modpack.
     *
     * @param problem  why nothing can be said, for a person; null otherwise
     * @param slug     the modpack's Modrinth slug
     * @param current  the build installed, or null when it cannot be identified
     * @param newer    builds newer than {@code current}, newest first. Empty means up to date
     */
    public record Check(String problem, String slug, ModrinthBrowse.Release current,
                        List<ModrinthBrowse.Release> newer) {
        public boolean ok() {
            return problem == null;
        }

        public boolean upToDate() {
            return ok() && newer.isEmpty();
        }

        static Check failed(String why) {
            return new Check(why, "", null, List.of());
        }
    }

    /** The Modrinth slug a pack was installed from, or null when it was not installed from one. */
    public static String slugOf(LoadoutProfile pack) {
        if (pack == null || pack.source == null) return null;
        String source = pack.source.trim();
        if (!source.startsWith("modrinth:") || source.length() <= "modrinth:".length()) return null;
        return source.substring("modrinth:".length());
    }

    /**
     * Which builds are newer than the installed one. Blocks on the network: call from a worker.
     *
     * <p>The installed build is found by the version id recorded at install, or, for a pack
     * installed before that was recorded, by the version number in its description ("From Modrinth
     * (2.0.4)"). When neither identifies it, every build counts as newer - an update then simply
     * reinstalls the newest build that runs here, which is still the right outcome.
     *
     * <p>Only builds of the same stability or better follow a stable one, as in {@link ModpackFit}:
     * an update should not quietly turn a release into an alpha.
     */
    public static Check check(LoadoutProfile pack, String loader, String minecraft) {
        String slug = slugOf(pack);
        if (slug == null) {
            return Check.failed("'" + (pack == null ? "?" : pack.name) + "' was not installed from a "
                    + "Modrinth modpack, so there is nothing to update it from.");
        }
        List<ModrinthBrowse.Release> all = ModrinthBrowse.versions(slug, loader, minecraft);
        if (all.isEmpty()) {
            return Check.failed("Modrinth has no build of this modpack for " + loader + " "
                    + minecraft + ", or could not be reached.");
        }

        int at = -1;
        for (int i = 0; i < all.size(); i++) {
            ModrinthBrowse.Release one = all.get(i);
            if (!pack.sourceVersion.isBlank() && one.versionId().equals(pack.sourceVersion)) at = i;
        }
        if (at < 0) {
            String number = installedNumber(pack);
            for (int i = 0; i < all.size() && number != null; i++) {
                if (all.get(i).number().equalsIgnoreCase(number)) {
                    at = i;
                    break;
                }
            }
        }

        ModrinthBrowse.Release current = at < 0 ? null : all.get(at);
        boolean stableOnly = current == null || current.stable();
        if (current == null) {
            // No way to tell what is installed: offer the usual first choice. If there has never
            // been a stable build, anything goes, as on a fresh install.
            stableOnly = all.stream().anyMatch(ModrinthBrowse.Release::stable);
        }
        List<ModrinthBrowse.Release> newer = new ArrayList<>();
        int end = at < 0 ? all.size() : at;
        for (int i = 0; i < end; i++) {
            if (stableOnly && !all.get(i).stable()) continue;
            newer.add(all.get(i));
        }
        return new Check(null, slug, current, newer);
    }

    /** "2.0.4" out of "From Modrinth (2.0.4)", or null. */
    static String installedNumber(LoadoutProfile pack) {
        String d = pack.description == null ? "" : pack.description.trim();
        int open = d.lastIndexOf('(');
        if (!d.startsWith("From Modrinth") || open < 0 || !d.endsWith(")")) return null;
        String number = d.substring(open + 1, d.length() - 1).trim();
        return number.isEmpty() ? null : number;
    }

    // ------------------------------------------------------------------ prepare

    /**
     * An update downloaded and waiting to be applied.
     *
     * @param problem   why there is nothing to apply, for a person; null otherwise
     * @param release   the build that will be installed
     * @param archive   its archive, downloaded and hash-checked
     * @param index     what the archive's index says
     * @param note      for a person, when an older build than the newest was taken; otherwise null
     * @param fetched   jars downloaded, and {@code already} jars that were here at the same hash
     * @param removed   mod ids the modpack had and the new build does not
     * @param atRisk    world display name to the removed mod ids that world has loaded. Non-empty
     *                  means applying would leave saved content missing in those worlds
     */
    public record Prepared(String problem, ModrinthBrowse.Release release, Path archive,
                           Modpack.Index index, String note, int fetched, int already,
                           Set<String> removed, Map<String, Set<String>> atRisk) {
        public boolean ok() {
            return problem == null;
        }

        static Prepared failed(String why) {
            return new Prepared(why, null, null, null, null, 0, 0, Set.of(), Map.of());
        }
    }

    /**
     * Downloads the newest build newer than the installed one that runs here, and its jars.
     *
     * <p>Every jar is parked as it arrives, and anything the running game was not already using is
     * switched off again afterwards ({@link LoadoutApplier#parkUnwanted}), so this changes nothing a
     * launch would load. Blocks on the network: call from a worker.
     *
     * @param worlds the pack's worlds, by display name, with their records - for the saved-content
     *               check. The caller knows where worlds live on its side; this class does not
     */
    public static Prepared prepare(Path gameDir, LoadoutProfile pack, Check check, Side side,
                                   PackTransfer.Platform now, Map<String, WorldRecord> worlds,
                                   ModpackFit.Status status, Modpack.Progress progress) {
        if (check == null || !check.ok()) {
            return Prepared.failed(check == null ? "Nothing was checked." : check.problem());
        }
        if (check.upToDate()) return Prepared.failed("This modpack is already up to date.");

        ModpackFit.Fit fit = ModpackFit.fetchFrom(gameDir, check.slug(), check.newer(), side, now,
                status);
        if (!fit.ok()) {
            return Prepared.failed("No newer build of this modpack runs on this game. "
                    + fit.problem());
        }
        Modpack.Index index = Modpack.read(fit.archive(), side);
        if (index == null || index.files().isEmpty()) {
            return Prepared.failed("The new build's modpack file is damaged, or lists nothing this "
                    + "side can use.");
        }

        Set<String> enabledBefore = LoadoutApplier.enabledNames(gameDir);
        int[] counts = new int[2];
        String failure = Modpack.fetchAll(gameDir, index, progress, counts);
        // Whatever arrived, success or not: switched off unless the game was already running it.
        LoadoutApplier.parkUnwanted(gameDir,
                new ArrayList<>(Modpack.installedJarNames(index, List.of())), enabledBefore);
        if (failure != null) return Prepared.failed(failure);

        Set<String> newIds = idsOf(gameDir, Modpack.installedJarNames(index, List.of()));
        // Jars the archive carries in overrides/mods are not unpacked until apply, so their ids are
        // only known when the same file is already here. One that is not counts as nothing removed
        // rather than as a removal: a false "you will lose content" would be worse than none.
        newIds.addAll(idsOf(gameDir, overrideJarNames(fit.archive())));

        Set<String> removed = new LinkedHashSet<>(modpackIdsOf(pack));
        removed.removeAll(newIds);
        removed.removeIf(id -> id.equals(WorldPackMod.MODID));

        Map<String, Set<String>> atRisk = new LinkedHashMap<>();
        if (!removed.isEmpty() && worlds != null) {
            worlds.forEach((name, record) -> {
                if (record == null || record.everLoadedMods == null) return;
                Set<String> lost = new LinkedHashSet<>();
                for (String id : removed) {
                    if (record.everLoadedMods.contains(id)) lost.add(id);
                }
                if (!lost.isEmpty()) atRisk.put(name, lost);
            });
        }
        return new Prepared(null, fit.release(), fit.archive(), index, fit.note(), counts[0],
                counts[1], removed, atRisk);
    }

    // ------------------------------------------------------------------ apply

    /**
     * What applying came to.
     *
     * @param problem  null when it worked, otherwise what stopped it, for a person
     * @param added    mod ids the pack did not have before
     * @param removed  mod ids it no longer has
     */
    public record Applied(String problem, Set<String> added, Set<String> removed,
                          List<String> clientOnly) {
        public boolean ok() {
            return problem == null;
        }
    }

    /**
     * Unpacks the new build's overrides and rewrites the pack to name its mods.
     *
     * <p>Nothing is renamed here and nothing loads differently until the pack is next switched to -
     * the same "installed, not switched to" rule every install in this mod keeps.
     */
    public static Applied apply(Path gameDir, LoadoutProfile pack, Prepared prepared, Side side) {
        if (prepared == null || !prepared.ok()) {
            return new Applied(prepared == null ? "Nothing to apply." : prepared.problem(),
                    Set.of(), Set.of(), List.of());
        }
        if (pack.readOnly) {
            return new Applied("'" + pack.name + "' is a preset and cannot be rewritten.", Set.of(),
                    Set.of(), List.of());
        }

        Set<String> enabledBefore = LoadoutApplier.enabledNames(gameDir);
        Modpack.Unpacked unpacked;
        try {
            unpacked = Modpack.overrides(gameDir, prepared.archive(), side);
        } catch (IOException e) {
            return new Applied("Could not unpack the new build's own files: " + e, Set.of(),
                    Set.of(), List.of());
        }
        List<String> clientOnly = side == Side.SERVER
                ? Modpack.parkClientMods(gameDir, prepared.index(), unpacked.mods()) : List.of();
        Set<String> jarNames = Modpack.installedJarNames(prepared.index(), unpacked.mods());
        for (String parked : clientOnly) jarNames.remove(parked.toLowerCase(Locale.ROOT));
        LoadoutApplier.parkUnwanted(gameDir, new ArrayList<>(jarNames), enabledBefore);

        Set<String> oldModpack = modpackIdsOf(pack);
        Set<String> userAdded = new LinkedHashSet<>(pack.enabledMods);
        userAdded.removeAll(oldModpack);
        Set<String> userRemoved = new LinkedHashSet<>(oldModpack);
        userRemoved.removeAll(pack.enabledMods);

        // The old modpack's pins go; the new build's jars are pinned, exactly as an install pins
        // them - the modpack was tested against those builds. A pin the player made for a mod they
        // added is not the modpack's and is left alone.
        for (String id : oldModpack) {
            if (!userAdded.contains(id)) pack.jarFor.remove(id);
        }
        Set<String> newModpack = new LinkedHashSet<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (!jarNames.contains(jar.enabledFileName().toLowerCase(Locale.ROOT))) continue;
            newModpack.addAll(jar.modIds());
            boolean wantedOff = !jar.modIds().isEmpty() && userRemoved.containsAll(jar.modIds());
            if (!wantedOff) pack.pin(jar);
        }

        Set<String> before = new LinkedHashSet<>(pack.enabledMods);
        Set<String> after = new LinkedHashSet<>(newModpack);
        after.removeAll(userRemoved);
        after.addAll(userAdded);
        pack.enabledMods = after;
        pack.modpackMods = newModpack;
        pack.sourceVersion = prepared.release().versionId();
        pack.description = "From Modrinth" + (prepared.index().versionNumber().isEmpty() ? ""
                : " (" + prepared.index().versionNumber() + ")");

        Storage.saveProfile(gameDir, pack);
        NewJars.rememberPackIds(gameDir, pack);
        Modpack.teach(gameDir, prepared.index());
        try {
            Files.deleteIfExists(prepared.archive());
        } catch (IOException ignored) {
            // A stray archive in the download folder is harmless.
        }

        Set<String> added = new LinkedHashSet<>(after);
        added.removeAll(before);
        Set<String> removed = new LinkedHashSet<>(before);
        removed.removeAll(after);
        WorldPackMod.LOGGER.info("Updated '{}' to {}: {} mod(s) added, {} removed", pack.name,
                prepared.release().number(), added.size(), removed.size());
        return new Applied(null, added, removed, clientOnly);
    }

    // ------------------------------------------------------------------ plumbing

    /** What the modpack brought, or everything in the pack for one installed before that was kept. */
    static Set<String> modpackIdsOf(LoadoutProfile pack) {
        return pack.modpackMods == null || pack.modpackMods.isEmpty()
                ? new LinkedHashSet<>(pack.enabledMods)
                : new LinkedHashSet<>(pack.modpackMods);
    }

    /** Mod ids of the jars here with these file names, under either name. */
    private static Set<String> idsOf(Path gameDir, Set<String> lowerFileNames) {
        Set<String> out = new LinkedHashSet<>();
        if (lowerFileNames.isEmpty()) return out;
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (lowerFileNames.contains(jar.enabledFileName().toLowerCase(Locale.ROOT))) {
                out.addAll(jar.modIds());
            }
        }
        return out;
    }

    /** The jar names under {@code overrides/mods/} in an archive, lower case, without unpacking. */
    private static Set<String> overrideJarNames(Path archive) {
        Set<String> out = new LinkedHashSet<>();
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(archive.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName().replace('\\', '/');
                String lower = name.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".jar")) continue;
                for (String root : List.of("overrides/mods/", "client-overrides/mods/",
                        "server-overrides/mods/")) {
                    if (lower.startsWith(root) && lower.indexOf('/', root.length()) < 0) {
                        out.add(lower.substring(root.length()));
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not list {}: {}", archive.getFileName(), e.toString());
        }
        return out;
    }
}
