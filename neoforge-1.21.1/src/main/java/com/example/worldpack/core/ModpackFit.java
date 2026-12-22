package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Picks the build of a modpack this game can actually run, and fetches its archive.
 *
 * <h2>Why a modpack is fitted to the loader and not the other way round</h2>
 *
 * <p>A modpack names the loader version it was built on, and its mods refuse an older one: The
 * Broken Script Immersed 2.0.5 was built on NeoForge 21.1.265, the game ran 21.1.249, and every
 * launch crashed. The obvious fix, a newer loader, is out of WorldPack's reach. The launcher picks
 * the loader when it starts the game, before any mod runs, and both launchers looked at keep that
 * choice where nothing else should write it: the Modrinth App in its live SQLite database, the
 * CurseForge app in two copies of an instance file that embed CurseForge's own version recipe.
 * Telling a player to go and change it is the answer this mod exists to avoid.
 *
 * <p>Modpacks are released often, though, and the build from a few weeks ago usually ran on the
 * loader the player has now. So the newest build is tried first and, when it asks for a newer
 * loader, older ones in turn until one fits - checked from each archive's own
 * {@code dependencies} block, because Modrinth's version list does not carry the loader version.
 * The archive is the small part of a modpack (the index and its config overrides); the mods are
 * only fetched for the build that fits.
 *
 * <p>Bounded at {@link #MAX_TRIES} archives, so a pack that has moved far past this loader costs a
 * few downloads and a clear answer, not its whole history.
 */
public final class ModpackFit {

    /** Builds tried before giving up. */
    public static final int MAX_TRIES = 6;

    /**
     * What was found.
     *
     * @param release the build that fits, or null when none did
     * @param archive its archive, downloaded and hash-checked, or null
     * @param note    for a person, when an older build was taken: which, and why. Null when the
     *                first choice fitted
     * @param problem for a person, when nothing could be installed; null otherwise
     */
    public record Fit(ModrinthBrowse.Release release, Path archive, String note, String problem) {
        public boolean ok() {
            return problem == null;
        }

        static Fit failed(String why) {
            return new Fit(null, null, null, why);
        }
    }

    /** Progress of the archive being fetched, for a status line. */
    @FunctionalInterface
    public interface Status {
        void fetching(ModrinthBrowse.Release release, long got, long size);
    }

    private ModpackFit() {
    }

    /**
     * The build to install, starting from the one that would have been chosen anyway.
     *
     * <p>Blocks on the network: call it from a worker.
     *
     * @param all    every build for this loader and Minecraft, newest first, as
     *               {@link ModrinthBrowse#versions} gives them
     * @param chosen the build the person picked, or null for the usual choice: the newest stable
     *               one, or the newest of anything when there has never been a stable one
     * @param now    this game, or null when it would not say - then the first choice is taken as
     *               it is, which is what happened before any of this existed
     */
    public static Fit fetch(Path gameDir, String slug, List<ModrinthBrowse.Release> all,
                            ModrinthBrowse.Release chosen, Side side, PackTransfer.Platform now,
                            Status status) {
        List<ModrinthBrowse.Release> candidates = candidates(all, chosen);
        if (candidates.isEmpty()) return Fit.failed("Modrinth has no build of that for this game.");
        return fetchFrom(gameDir, slug, candidates, side, now, status);
    }

    /**
     * The same over a list already worked out, first choice first - for an update, which may only
     * look at builds newer than the one installed. See {@code ModpackUpdate}.
     */
    static Fit fetchFrom(Path gameDir, String slug, List<ModrinthBrowse.Release> candidates,
                         Side side, PackTransfer.Platform now, Status status) {
        if (candidates.isEmpty()) return Fit.failed("Modrinth has no build of that for this game.");

        String firstRefusal = null;
        String firstWanted = null;
        int tried = 0;
        for (ModrinthBrowse.Release release : candidates) {
            if (tried == MAX_TRIES) break;
            tried++;

            Path target = Modpack.downloadTarget(gameDir, release.fileName());
            try {
                Files.createDirectories(target.getParent());
            } catch (IOException e) {
                return Fit.failed("Could not write to disk: " + e);
            }
            String failure = Modrinth.download(new Modrinth.Hit(release.sha1(), slug,
                    release.number(), release.fileName(), release.url(), release.size()), target,
                    (got, size) -> status.fetching(release, got, size));
            if (failure != null) return Fit.failed(failure);

            Modpack.Index index = Modpack.read(target, side);
            if (index == null) {
                // Not this build's loader version talking: a damaged archive. Stop rather than
                // walk back through history past something that is broken in its own way.
                return new Fit(release, target, null, null);
            }
            String refusal = Modpack.cannotRunHere(index.needs(), now);
            if (refusal == null) {
                String note = null;
                if (release != candidates.get(0) && now != null) {
                    String name = DependencyChecker.platformName(now.loader());
                    note = "Installed " + release.number() + ", the newest build that runs on "
                            + name + " " + now.loaderVersion() + ". " + candidates.get(0).number()
                            + " needs " + name + " " + firstWanted + " or newer.";
                }
                return new Fit(release, target, note, null);
            }
            if (firstRefusal == null) {
                firstRefusal = refusal;
                firstWanted = index.needs().getOrDefault(now == null ? "" : now.loader(), "?");
            }
            WorldPackMod.LOGGER.info("Modpack {} build {} does not run here, trying an older one: {}",
                    slug, release.number(), refusal);
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
                // A stray archive in the download folder is harmless.
            }
        }
        if (tried <= 1) return Fit.failed(firstRefusal);
        return Fit.failed(firstRefusal + " The " + (tried - 1) + " build(s) before it need a "
                + "newer one too.");
    }

    /**
     * The builds to try, in order: the first choice, then everything older than it. When the first
     * choice is a stable build, only stable ones follow - a fallback should not quietly turn a
     * release into an alpha.
     */
    static List<ModrinthBrowse.Release> candidates(List<ModrinthBrowse.Release> all,
                                                   ModrinthBrowse.Release chosen) {
        int start = -1;
        if (chosen != null) {
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).versionId().equals(chosen.versionId())) {
                    start = i;
                    break;
                }
            }
            if (start < 0) return List.of(chosen);
        } else {
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).stable()) {
                    start = i;
                    break;
                }
            }
            if (start < 0 && !all.isEmpty()) start = 0;
        }
        if (start < 0) return List.of();

        List<ModrinthBrowse.Release> out = new ArrayList<>();
        boolean stableOnly = all.get(start).stable();
        for (int i = start; i < all.size(); i++) {
            ModrinthBrowse.Release one = all.get(i);
            if (i == start || !stableOnly || one.stable()) out.add(one);
        }
        return out;
    }
}
