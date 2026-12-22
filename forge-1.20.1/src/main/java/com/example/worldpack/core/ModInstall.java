package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Installing a mod from Modrinth, with everything it cannot run without.
 *
 * <h2>Why this is not in the command that used to hold it</h2>
 *
 * <p>All of this lived inside {@code BrowseCommands.doInstall}, wrapped around chat components and a
 * {@code CommandSourceStack}, because a chat command was the only way to ask for it. There are three
 * ways now - the command, the chest menu an operator opens in game, and the loadout editor on a
 * client - and the two new ones can reach neither a {@code CommandSourceStack} nor chat.
 *
 * <p>A second copy was never an option. The interesting part is not the downloading; it is the dozen
 * small refusals around it - a preset pack must not be written to, a jar arrives disabled or not at
 * all, ids are read back off the disk rather than assumed, the ledger is told before the pack is.
 * Every one of those is a bug somebody already found, and a fork of this logic is a promise to find
 * them all again on the other side.
 *
 * <p>So the decisions live here and say nothing. {@link Plan} is the question - what would be
 * downloaded, what is already here, what could not be found - and callers phrase it: gold chat
 * lines, a chest row, a screen. {@link Result} is the same arrangement for the answer.
 *
 * <h2>Two steps, on purpose</h2>
 *
 * <p>{@link #plan} asks Modrinth and touches no files. {@link #apply} writes. They are separate
 * because the preview a person confirms has to be the same answer the action gives - listing a jar
 * as "would download" and then finding it already present makes the preview a small lie, and a
 * preview that does not match what happens is worse than showing none at all.
 *
 * <p>Both talk to the network, so neither may run on a thread anything is waiting on. That is the
 * caller's problem, and it is said here because all three callers have to solve it differently.
 */
public final class ModInstall {

    private ModInstall() {
    }

    /** As far as a dependency walk will go. A pack is not a package manager. */
    private static final int MAX_CHAIN = 30;

    /**
     * What installing one mod would come to.
     *
     * @param chain      the mod asked for, first, then everything it needs, in the order found
     * @param unresolved names of required projects with no build for this loader and version -
     *                   non-empty means installing would produce a mod that cannot start
     * @param problem    why there is nothing to do, or null when the plan is good
     */
    /**
     * @param pinned    the first build was named, so it is installed exactly or not at all - see
     *                  {@link #pick}. Dependencies are never pinned
     * @param stopAt    for an update: the file being updated from. Trading the asked-for build for
     *                  an older one stops before reaching it, because "update" to the same or an
     *                  older version is not an update. Null for none
     * @param loader    and {@code minecraft}: the filter the chain was found with, kept so that
     *                  {@link #apply} can look for an older build under the same one
     */
    public record Plan(List<ModrinthBrowse.Release> chain, List<String> enable,
                       List<String> unresolved, String problem, boolean pinned, String stopAt,
                       String loader, String minecraft) {

        /**
         * The same plan, allowed to trade the asked-for build for an older one that runs on this
         * loader, but never for {@code stopAtFile} or anything older than it. For an update to "the
         * newest build", which is a request for something newer rather than for one exact file.
         */
        public Plan allowingOlder(String stopAtFile) {
            return new Plan(chain, enable, unresolved, problem, false, stopAtFile, loader,
                    minecraft);
        }

        /** Whether this plan can be applied at all. */
        public boolean ok() {
            return problem == null && unresolved.isEmpty() && !chain.isEmpty();
        }

        /** What was asked for, as opposed to what it dragged along. */
        public ModrinthBrowse.Release wanted() {
            return chain.isEmpty() ? null : chain.get(0);
        }

        /** How many of these are not on this disk yet, which is the number worth showing. */
        public int fetching(Path gameDir) {
            int n = 0;
            for (ModrinthBrowse.Release release : chain) {
                if (!onDisk(gameDir, release.fileName())) n++;
            }
            return n;
        }

        static Plan refused(String why) {
            return new Plan(List.of(), List.of(), List.of(), why, false, null, "", "");
        }
    }

    /**
     * What installing one mod came to.
     *
     * @param problem null when it worked; otherwise what stopped it, already phrased for a person
     * @param files   the jars now in {@code mods/}, including ones that were already there
     * @param added   mod ids this pack did not have before
     * @param already mod ids the pack was listing before this ran
     */
    /**
     * @param notes   for a person: builds that were swapped for an older one because the newest
     *                needs a newer loader than this game runs. Empty when nothing was swapped
     */
    public record Result(String problem, List<String> files, Set<String> added,
                         Set<String> already, List<String> notes) {

        public Result(String problem, List<String> files, Set<String> added, Set<String> already) {
            this(problem, files, added, already, List.of());
        }

        public boolean ok() {
            return problem == null;
        }

        static Result failed(String why) {
            return new Result(why, List.of(), Set.of(), Set.of());
        }
    }

    // ------------------------------------------------------------------ planning

    /**
     * Works out what installing a build of one project would involve. Talks to Modrinth; writes
     * nothing.
     *
     * @param versionNumber the build to install, or null/blank for the newest one Modrinth offers
     *                      for this loader and version - which is what every caller but the command
     *                      wants, because picking a version is a question most people should never
     *                      be asked
     */
    public static Plan plan(Path gameDir, String slug, String versionNumber,
                            String loader, String minecraft) {
        List<ModrinthBrowse.Release> releases = ModrinthBrowse.versions(slug, loader, minecraft);
        if (releases.isEmpty()) {
            return Plan.refused("Modrinth has no build of '" + slug + "' for "
                    + loader + " " + minecraft + ".");
        }

        ModrinthBrowse.Release wanted = pick(releases, versionNumber);
        if (wanted == null) {
            return Plan.refused("'" + slug + "' has no build called '" + versionNumber
                    + "' for " + loader + " " + minecraft + ".");
        }

        // What this computer already has, by mod id and by file name. Read once for the whole
        // walk: rescanning per dependency would open every jar in the folder half a dozen times.
        Set<String> installed = new LinkedHashSet<>();
        Set<String> files = new LinkedHashSet<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            for (String id : jar.modIds()) installed.add(id.toLowerCase(Locale.ROOT));
            files.add(jar.enabledFileName().toLowerCase(Locale.ROOT));
        }

        List<ModrinthBrowse.Release> chain = new ArrayList<>();
        chain.add(wanted);
        List<String> unresolved = new ArrayList<>();
        List<String> enable = new ArrayList<>();
        gather(wanted, loader, minecraft, chain, enable, unresolved,
                new LinkedHashSet<>(List.of(slug)), installed, files);
        return new Plan(chain, enable, unresolved, null,
                versionNumber != null && !versionNumber.isBlank(), null, loader, minecraft);
    }

    /**
     * The build to install.
     *
     * <p>A named version is matched exactly and nothing is substituted for it: somebody who names a
     * build wants that build, and quietly handing them a neighbouring one is how a pin becomes a
     * suggestion. With no name, the newest stable release wins, and a beta only when there is no
     * release at all - a project whose only build for this version is a beta is a project where the
     * beta is the answer, and refusing it would mean refusing Iris on the whole of 1.21.1.
     */
    private static ModrinthBrowse.Release pick(List<ModrinthBrowse.Release> releases,
                                               String versionNumber) {
        if (versionNumber != null && !versionNumber.isBlank()) {
            for (ModrinthBrowse.Release release : releases) {
                if (release.number().equalsIgnoreCase(versionNumber)) return release;
            }
            return null;
        }
        for (ModrinthBrowse.Release release : releases) {
            if (release.stable()) return release;
        }
        return releases.get(0);
    }

    /**
     * Walks the required dependencies, depth first, to a fixed point.
     *
     * <p>Bounded by {@code seen} rather than by trust: two mods that require each other is legal on
     * Modrinth as it is in a manifest, and a walk over that pair that believes the data is a walk
     * that never ends.
     *
     * <h2>A dependency already here is not a dependency to download</h2>
     *
     * <p>This used to compare file names and nothing else, which made a library "missing" whenever
     * Modrinth had built it since - which is nearly always, because the version is in the name.
     * Somebody with {@code resourcefullib-neoforge-1.21-3.0.12.jar} already in their mods folder
     * was handed 3.0.13 as a required download and ended up with two jars declaring one mod id:
     * exactly the ambiguity {@code LoadoutApplier.ambiguous} exists to warn about, manufactured by
     * the tool that is supposed to prevent it.
     *
     * <p>So what is asked of a dependency is "does anything here already provide this", by mod id,
     * using the same file-name test {@code Modrinth.alsoNeeded} arrived at. A project id cannot be
     * turned into a mod id - "resourceful-lib" is not "resourcefullib" - but the file Modrinth
     * would send carries the mod id, and a jar already here declares one. When they meet, the id
     * goes to {@code enable} instead: the pack still has to switch it on, it just has nothing to
     * fetch.
     *
     * <p>Its own dependencies are walked either way. A library already present can perfectly well
     * need something that is not.
     */
    private static void gather(ModrinthBrowse.Release from, String loader, String minecraft,
                               List<ModrinthBrowse.Release> into, List<String> enable,
                               List<String> unresolved, Set<String> seen,
                               Set<String> installed, Set<String> files) {
        if (into.size() + enable.size() > MAX_CHAIN) return;
        Map<String, String> names = ModrinthBrowse.describe(from.requires());
        for (String projectId : from.requires()) {
            if (!seen.add(projectId)) continue;
            ModrinthBrowse.Release dep = ModrinthBrowse.newestOf(projectId, loader, minecraft);
            if (dep == null) {
                unresolved.add(names.getOrDefault(projectId, projectId));
                continue;
            }
            boolean already = false;
            for (ModrinthBrowse.Release have : into) {
                if (have.fileName().equalsIgnoreCase(dep.fileName())) already = true;
            }
            if (already) continue;

            String here = null;
            for (String id : installed) {
                if (Modrinth.declares(id, dep.fileName())) here = id;
            }
            if (here != null) {
                if (!enable.contains(here)) enable.add(here);
                gather(dep, loader, minecraft, into, enable, unresolved, seen, installed, files);
                continue;
            }
            // That exact build, already on the disk under its own name. Nothing to fetch, and no id
            // to work out here - whatever it declares is read back off the folder after installing.
            if (files.contains(dep.fileName().toLowerCase(Locale.ROOT))) continue;

            into.add(dep);
            gather(dep, loader, minecraft, into, enable, unresolved, seen, installed, files);
        }
    }

    // ------------------------------------------------------------------ fitting the loader

    /** Builds of one project tried before giving up on finding one that runs on this loader. */
    static final int MAX_TRIES = 6;

    /** What one download came to: the file now in {@code mods/}, or why there is none. */
    record Fetched(String fileName, String note, String problem) {
    }

    /**
     * Downloads a build and keeps it only if it runs on this game's loader; otherwise trades it for
     * the newest older build of the same project that does.
     *
     * <h2>Why after the download</h2>
     *
     * <p>Modrinth's version list says which loader a build is for, never which version of it. The
     * version is in the jar's own manifest, so the jar has to be here before anyone can tell - and a
     * mod built for NeoForge 21.1.265 installed on 21.1.249 is a launch that dies on the loader's
     * check, before WorldPack runs and so before {@link Rollback} can undo it. The switch guard
     * would refuse that pack afterwards; refusing is honest, but a build that works is better.
     *
     * <p>A named build is never traded: it is that build or a refusal saying why. Neither is
     * anything at or below {@code stopAt}, the file an update starts from.
     *
     * <p>The jar is written under its disabled name, as every download here is - parked on arrival,
     * so there is no moment when a jar is on disk, enabled, and unaccounted for.
     */
    static Fetched fetchFitting(Path mods, String project, ModrinthBrowse.Release release,
                                        boolean pinned, String stopAt, String loader,
                                        String minecraft, PackTransfer.Platform now) {
        String failure = download(mods, project, release);
        if (failure != null) return new Fetched(null, null, failure);
        String needs = DependencyChecker.jarNeeds(mods.resolve(release.fileName() + ".disabled"),
                now);
        if (needs == null) return new Fetched(release.fileName(), null, null);

        String name = DependencyChecker.platformName(now == null ? "" : now.loader());
        String have = now == null ? "?" : now.loaderVersion();
        discard(mods, release);
        String tooNew = release.fileName() + " needs " + name + " " + needs + ", and this game "
                + "runs " + name + " " + have + ".";
        if (pinned) {
            return new Fetched(null, null, tooNew + " Not installed: it would stop the game "
                    + "starting. Pick an older build, or change the " + name + " version for this "
                    + "instance in your launcher.");
        }

        List<ModrinthBrowse.Release> all = project == null || project.isBlank()
                ? List.of() : ModrinthBrowse.versions(project, loader, minecraft);
        int at = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).versionId().equals(release.versionId())) at = i;
        }
        int tried = 1;
        if (at >= 0) {
            for (int i = at + 1; i < all.size() && tried < MAX_TRIES; i++) {
                ModrinthBrowse.Release older = all.get(i);
                if (release.stable() && !older.stable()) continue;
                if (stopAt != null && older.fileName().equalsIgnoreCase(stopAt)) {
                    return new Fetched(null, null, tooNew + " No newer build than the one you "
                            + "have runs on " + name + " " + have + ", so nothing was changed.");
                }
                // Already here under either name: judged as it is, never downloaded over - a second
                // copy beside the first is two jars declaring one mod id.
                if (onDisk(mods.getParent(), older.fileName())) {
                    Path here = Files.isRegularFile(mods.resolve(older.fileName()))
                            ? mods.resolve(older.fileName())
                            : mods.resolve(older.fileName() + ".disabled");
                    if (DependencyChecker.jarNeeds(here, now) == null) {
                        return new Fetched(older.fileName(), "Using " + older.fileName()
                                + ", already here, instead of " + release.fileName()
                                + ": that one needs " + name + " " + needs + ", and this game runs "
                                + have + ".", null);
                    }
                    continue;
                }
                tried++;
                failure = download(mods, project, older);
                if (failure != null) return new Fetched(null, null, failure);
                if (DependencyChecker.jarNeeds(mods.resolve(older.fileName() + ".disabled"),
                        now) == null) {
                    return new Fetched(older.fileName(), "Installed " + older.fileName()
                            + " instead of " + release.fileName() + ": that one needs " + name
                            + " " + needs + ", and this game runs " + have + ".", null);
                }
                discard(mods, older);
            }
        }
        return new Fetched(null, null, tooNew + " Not installed, and none of the "
                + (tried - 1) + " older build(s) tried runs on it either. Change the " + name
                + " version for this instance in your launcher to get it.");
    }

    /** Told what an install on this thread is downloading, for a screen to show while it waits. */
    public interface Watcher {
        void file(String name);

        void at(long got, long size);
    }

    /**
     * The watcher for installs on the current thread, or none. A thread-local rather than one more
     * parameter through {@code apply}, {@code fetchFitting} and every caller of them: only screens
     * set it, on their own worker threads, and a server or a caller that never heard of it is
     * unaffected.
     */
    public static final ThreadLocal<Watcher> WATCH = new ThreadLocal<>();

    private static String download(Path mods, String project, ModrinthBrowse.Release release) {
        Watcher watcher = WATCH.get();
        if (watcher != null) watcher.file(release.fileName());
        return Modrinth.download(new Modrinth.Hit(release.sha1(), project == null ? "" : project,
                release.number(), release.fileName(), release.url(), release.size()),
                mods.resolve(release.fileName() + ".disabled"), watcher == null ? null : watcher::at);
    }

    /** A build that turned out not to fit. Never enabled, so never loaded, so safe to remove. */
    private static void discard(Path mods, ModrinthBrowse.Release release) {
        try {
            Files.deleteIfExists(mods.resolve(release.fileName() + ".disabled"));
        } catch (java.io.IOException e) {
            WorldPackMod.LOGGER.warn("Could not remove {}: {}", release.fileName(), e.toString());
        }
    }

    // ------------------------------------------------------------------ doing it

    /**
     * Downloads the plan and adds what arrived to a pack.
     *
     * <p>Refuses a plan with unresolved dependencies rather than installing most of it. Half a
     * dependency chain is a mod set that cannot start, and on a client that is a crash before
     * WorldPack gets a turn to undo anything - see {@code Rollback}.
     *
     * @param pack the loadout to add the new ids to, or null to download the jars and leave every
     *             pack alone - which is what a client wants when it is fixing a join rather than
     *             editing a loadout
     */
    public static Result apply(Path gameDir, LoadoutProfile pack, String slug, Plan plan) {
        return apply(gameDir, pack, slug, plan, PackTransfer.Platform.current());
    }

    /** The same against a stated game, which is what makes the loader fit checkable outside one. */
    static Result apply(Path gameDir, LoadoutProfile pack, String slug, Plan plan,
                        PackTransfer.Platform now) {
        if (plan == null || !plan.ok()) {
            String why = plan == null ? "There is nothing to install."
                    : plan.problem() != null ? plan.problem()
                    : "Not installing: " + String.join(", ", plan.unresolved())
                            + " has no build for this loader and version.";
            return Result.failed(why);
        }
        if (pack != null && pack.readOnly) {
            return Result.failed("'" + pack.name + "' is a preset and belongs to the modpack. "
                    + "Copy it first.");
        }

        Path mods = gameDir.resolve("mods");
        List<String> files = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < plan.chain().size(); i++) {
            ModrinthBrowse.Release release = plan.chain().get(i);
            if (onDisk(gameDir, release.fileName())) {
                files.add(release.fileName());
                continue;
            }
            boolean first = i == 0;
            Fetched got = fetchFitting(mods, first ? slug : release.projectId(), release,
                    first && plan.pinned(), first ? plan.stopAt() : null, plan.loader(),
                    plan.minecraft(), now);
            if (got.problem() != null) return Result.failed(got.problem());
            if (got.note() != null) notes.add(got.note());
            files.add(got.fileName());
        }

        // Written down before anything else, and by name. Whatever happens to the ids below, these
        // are jars WorldPack put in that folder on purpose, and the next start must not greet them
        // as arrivals from outside. See JarLedger.rememberFiles.
        NewJars.rememberInstalled(gameDir, files);

        // Read back off disk rather than trusted: a pack names mod ids, and the only place the ids
        // of a jar that arrived a second ago are written down is the jar.
        Set<String> ids = idsOf(gameDir, files);
        if (ids.isEmpty()) {
            // The jars are there and nothing can be said about them. Reported as the problem it is:
            // the alternative was "the pack is unchanged", which is true, sounds routine, and hides
            // a download sitting in mods/ that no pack will ever turn on.
            return Result.failed("Downloaded " + String.join(", ", files) + ", but WorldPack could "
                    + "not read a mod id out of " + (files.size() == 1 ? "it" : "them")
                    + ", so nothing has been added to a pack. The file(s) are in mods/, disabled.");
        }
        // With no pack to compare against, everything that arrived is new. Reported as added
        // rather than as already-there, because the caller that passes null - a screen editing a
        // working copy, a join being fixed - is asking "what did I just get".
        // The libraries nothing had to download still have to be switched on, or the mod that
        // needed them starts without them. gather() put their ids here precisely because a pack is
        // the only thing that can act on them.
        ids.addAll(plan.enable());

        if (pack == null) return new Result(null, files, ids, Set.of(), notes);

        // Which of them the pack did not already have. Worked out before the set is changed, or
        // there is nothing left to compare against - and reporting every id as "added" was telling
        // an operator their pack had changed in ways it had not.
        Set<String> had = new LinkedHashSet<>();
        for (String have : pack.enabledMods) had.add(have.toLowerCase(Locale.ROOT));
        Set<String> added = new LinkedHashSet<>();
        Set<String> already = new LinkedHashSet<>();
        for (String id : ids) {
            if (had.contains(id.toLowerCase(Locale.ROOT))) already.add(id);
            else added.add(id);
        }

        pack.enabledMods.addAll(ids);
        Storage.saveProfile(gameDir, pack);
        // And the ledger, so the agent does not park at the next start what was just deliberately
        // installed. saveProfile does this too; said here because it is the whole point.
        NewJars.rememberPackIds(gameDir, pack);
        return new Result(null, files, added, already, notes);
    }

    // ------------------------------------------------------------------ the disk

    /**
     * Whether this game already has that jar, enabled or parked.
     *
     * <p>By file name, which is what Modrinth gives and what the disk has. A different build of the
     * same mod is a different file name and is not this - saying "already here" about a version
     * nobody asked for would be the more confident kind of wrong.
     */
    public static boolean onDisk(Path gameDir, String fileName) {
        Path mods = gameDir.resolve("mods");
        return Files.isRegularFile(mods.resolve(fileName))
                || Files.isRegularFile(mods.resolve(fileName + ".disabled"));
    }

    private static Set<String> idsOf(Path gameDir, List<String> fileNames) {
        Set<String> out = new LinkedHashSet<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (fileNames.contains(jar.fileName())) out.addAll(jar.modIds());
        }
        return out;
    }
}
