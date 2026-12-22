package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.Retired;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Moving a mod that is already here onto a different build of itself.
 *
 * <h2>Update and change-version are one operation</h2>
 *
 * <p>They read as two features and they are not. "Update" is "make this mod be the newest build";
 * "change version" is "make this mod be that build". The only difference is which release the
 * caller points at, and treating them as one thing is what stops them drifting apart - a downgrade
 * that forgets the pin the update path never needed is precisely the bug two implementations would
 * have.
 *
 * <h2>What happens to the jar that was replaced</h2>
 *
 * <p>It is removed - but not by this class, and not necessarily now. See {@link Retired}: the file
 * is deleted if it can be, and written down for the next moment it can be if it cannot, because the
 * jar being replaced is usually the one the game is running and a loaded jar cannot be deleted on
 * Windows at all.
 *
 * <p><b>Unless another pack pinned it.</b> A pin names one exact file and is the only thing on this
 * machine that can, so a pin is the only way one pack can be broken by another pack's update - and
 * it is checked before anything is removed. Packs that merely list the mod are unaffected: they ask
 * for a mod id, and {@link LoadoutApplier#resolve} answers with the newest build providing it,
 * which after an update is the new file.
 *
 * <p>Nothing is renamed here either way. {@link LoadoutApplier#resolve} already picks a single jar
 * per mod id and disables the rest, so once the new file is on disk and the pack points at it, the
 * switching over is done by machinery that already runs on every apply. Renaming here would fight
 * that machinery, and could not work anyway - the loader is holding the jar open, which is the
 * whole reason {@code PlanRunner} exists.
 *
 * <h2>The pin, which is not optional</h2>
 *
 * <p>{@code LoadoutApplier.preference} is pinned-first, then <em>newest version wins</em>. That
 * default is right, and it means a downgrade with no pin is undone by the next apply: the pack asks
 * for the mod id, both builds provide it, and the one just moved away from is the higher version.
 * The old build would come straight back and look like the switch had silently failed.
 *
 * <p>So {@link #switchTo} pins when it is asked for a particular build and unpins when it is asked
 * for the newest one. Unpinning matters as much as pinning: a pack left pinned to what was newest
 * today would refuse every future update, and the person who pressed "update" did not ask to stop
 * receiving them.
 *
 * <h2>Identifying a jar by its hash</h2>
 *
 * <p>Which project a jar belongs to is asked of Modrinth by SHA-1, through the bulk lookup
 * {@link Modrinth#resolve}, rather than guessed from the file name. A name is a guess -
 * {@code resourcefullib-neoforge-1.21-3.0.12.jar} does not contain the project slug
 * {@code resourceful-lib} - and a wrong guess here offers somebody an update that replaces their
 * mod with a different one. A hash either matches a build Modrinth has or it does not.
 *
 * <p>Everything here talks to the network, so none of it may run on a thread anything is waiting
 * on. Same rule as {@link ModInstall}, for the same reason, and it is the caller's problem.
 */
public final class ModUpdate {

    private ModUpdate() {
    }

    /**
     * An installed jar that Modrinth recognises.
     *
     * @param versionNumber the build this jar actually is, according to Modrinth rather than
     *                      according to its file name
     */
    public record Known(ModJar jar, String sha1, String projectId, String versionNumber) {
    }

    /**
     * A recognised jar whose project has a build this is not.
     *
     * @param newest the newest build Modrinth offers for this loader and Minecraft version
     */
    public record Available(Known have, ModrinthBrowse.Release newest) {

        /** What to call the mod in a list of these. */
        public String label() {
            return have.jar().label();
        }

        /**
         * Whether {@link #newest} is a different build from the one installed.
         *
         * <p>By hash, not by version number, so a project that rebuilt the same version under the
         * same name does not read as an update. False means this mod is on the newest build there
         * is - which is not the same as "nothing to do here", because changing to an older build
         * on purpose is the other half of what this screen is for.
         */
        public boolean outdated() {
            return newest.sha1() == null || !newest.sha1().equalsIgnoreCase(have.sha1());
        }
    }

    // ------------------------------------------------------------------ finding out

    /**
     * Which of these jars Modrinth knows, by hash.
     *
     * <p>One bulk request for the whole folder rather than one per jar - {@link Modrinth#resolve}
     * chunks it - because a 300-mod instance would otherwise be 300 round trips and a rate limit.
     *
     * <p>Jars it does not recognise are simply left out. That is not a failure to report: a jar
     * built from source, taken from CurseForge, or older than Modrinth's index is a perfectly
     * ordinary thing to have, and the only honest thing to say about it is nothing.
     */
    public static List<Known> identify(Path gameDir, List<ModJar> jars) {
        Map<String, ModJar> byHash = new LinkedHashMap<>();
        List<String> hashes = new ArrayList<>();
        for (ModJar jar : jars) {
            String sha1 = PackTransfer.sha1(jar.path());
            if (sha1 == null) continue;
            String key = sha1.toLowerCase(Locale.ROOT);
            // First jar wins. Two identical files under different names is a duplicate, not two
            // mods, and offering the same update twice would be the visible symptom.
            if (byHash.putIfAbsent(key, jar) == null) hashes.add(key);
        }
        if (hashes.isEmpty()) return List.of();

        Modrinth.Lookup lookup = Modrinth.resolve(hashes);
        List<Known> out = new ArrayList<>();
        for (Map.Entry<String, Modrinth.Hit> entry : lookup.found().entrySet()) {
            ModJar jar = byHash.get(entry.getKey());
            if (jar == null) continue;
            Modrinth.Hit hit = entry.getValue();
            out.add(new Known(jar, entry.getKey(), hit.projectId(), hit.versionNumber()));
        }
        return out;
    }

    /**
     * Everything here with a newer build available.
     *
     * <p>"Newer" is decided by Modrinth's own ordering, not by parsing the version strings.
     * {@link ModrinthBrowse#versions} returns newest first, so the question asked is "is the build
     * at the top of the list the one I have" - which needs no opinion about whether
     * {@code 3.0.12-beta.2} precedes {@code 3.0.12}. Version strings are not a format; they are a
     * habit, and every attempt to compare them across projects finds a project that disagrees.
     *
     * <p>Compared by hash rather than by version number, so a project that rebuilt the same version
     * under the same name does not read as an update.
     *
     * <p>One request per recognised project, and they are not batched because Modrinth has no
     * endpoint that would batch them. That makes this a slow call on a large instance, and the only
     * reason it is acceptable is that it happens when somebody presses a button and never otherwise.
     */
    public static List<Available> updates(Path gameDir, List<ModJar> jars,
                                          String loader, String minecraft) {
        return updates(gameDir, jars, loader, minecraft, null);
    }

    /** As above, judged against what one pack would actually load. */
    public static List<Available> updates(Path gameDir, List<ModJar> jars,
                                          String loader, String minecraft, LoadoutProfile pack) {
        List<Available> out = new ArrayList<>();
        for (Available found : survey(gameDir, jars, loader, minecraft, pack)) {
            if (found.outdated()) out.add(found);
        }
        return out;
    }

    /**
     * Every recognised mod here and the newest build of it, whether or not that is the one
     * installed.
     *
     * <p>The wider question, and the one a screen wants. A list of only the out-of-date mods can
     * offer an update and nothing else; a list of all of them can also offer "show me the other
     * builds of this", which is how somebody goes back to the version that worked. Those two are
     * the same screen precisely because they are the same decision seen from two directions.
     */
    public static List<Available> survey(Path gameDir, List<ModJar> jars,
                                         String loader, String minecraft) {
        return survey(gameDir, jars, loader, minecraft, null);
    }

    /**
     * The same, judged against what one pack would actually load.
     *
     * <h2>One row per mod, not one per jar</h2>
     *
     * <p>This used to ask its question of each jar on its own, and that made the whole screen
     * useless the moment it was used: an update <b>keeps the old jar</b> - deliberately, since
     * another pack may be pinned to it and nothing here deletes anything - so after updating
     * twenty-one mods the folder held twenty-one old jars, each of them still not the newest build
     * of itself, and the screen still said twenty-one updates. Pressing "update all" again changed
     * nothing and reported the same number, forever.
     *
     * <p>The question was wrong, not the answer. "Is this file the newest build?" is about a file;
     * what anybody wants to know is "will this pack run the newest build?", which is about a mod.
     * So the recognised jars are grouped by project, Modrinth is asked once per project rather than
     * once per jar - which also makes this faster on an instance holding several builds of things -
     * and the row stands for whichever jar would actually load:
     *
     * <ol>
     *   <li><b>A jar this pack has pinned</b>, if it pinned one. A pin is an explicit decision to
     *       use that build, so it is what will load and it is what the row must describe - which
     *       means a pack pinned to an old build still gets offered the update, correctly.</li>
     *   <li><b>Otherwise the newest build, if it is here.</b> {@code LoadoutApplier.resolve}
     *       prefers the highest version among the jars providing an id, so once the new file is on
     *       disk that is the one that loads - and the row goes quiet, which is the entire point of
     *       this change.</li>
     *   <li><b>Otherwise a jar that is switched on</b>, and failing that the first one, so a mod
     *       with no build here still gets exactly one row.</li>
     * </ol>
     *
     * @param pack the pack being edited, or null to judge by what is on the disk alone
     */
    public static List<Available> survey(Path gameDir, List<ModJar> jars,
                                         String loader, String minecraft, LoadoutProfile pack) {
        Map<String, List<Known>> byProject = new LinkedHashMap<>();
        for (Known known : identify(gameDir, jars)) {
            byProject.computeIfAbsent(known.projectId(), k -> new ArrayList<>()).add(known);
        }

        List<Available> out = new ArrayList<>();
        for (Map.Entry<String, List<Known>> project : byProject.entrySet()) {
            ModrinthBrowse.Release newest =
                    ModrinthBrowse.newestOf(project.getKey(), loader, minecraft);
            // No build for this loader and version is not an update and not a problem. It is very
            // often just a library that is fine as it is.
            if (newest == null) continue;
            out.add(new Available(represents(project.getValue(), newest, pack), newest));
        }
        return out;
    }

    /** Which of several builds on this disk the row is about. See {@link #survey}. */
    private static Known represents(List<Known> builds, ModrinthBrowse.Release newest,
                                    LoadoutProfile pack) {
        if (pack != null) {
            for (Known build : builds) {
                if (pack.pinned(build.jar())) return build;
            }
        }
        if (newest.sha1() != null) {
            for (Known build : builds) {
                if (newest.sha1().equalsIgnoreCase(build.sha1())) return build;
            }
        }
        for (Known build : builds) {
            if (build.jar().enabled()) return build;
        }
        return builds.get(0);
    }

    /** Every build of the project this jar belongs to, newest first. */
    public static List<ModrinthBrowse.Release> versionsOf(Known known, String loader,
                                                          String minecraft) {
        return ModrinthBrowse.versions(known.projectId(), loader, minecraft);
    }

    // ------------------------------------------------------------------ doing it

    /**
     * Moves a pack from the build it is using onto another one.
     *
     * <p>Downloads {@code target} if it is not already here, walks its dependencies, adds it to the
     * pack, and sets or drops the pin so the pack actually resolves to it. If the build is already
     * on this disk - which is the normal case for going back to one used before, and the reason
     * this mod keeps them - <b>nothing is downloaded at all</b>: the switch is a pin and a save.
     *
     * @param current the jar being moved away from, so its pin can be dropped. May be null when
     *                nothing is installed yet, in which case this is an ordinary install
     * @param loader  and {@code minecraft} - the same filter that found {@code target}.
     *                {@link ModInstall#plan} re-asks Modrinth for the project's builds, and a
     *                different filter there would resolve the version number to a different file
     * @param newest  true when {@code target} was chosen as "the newest build" rather than by name.
     *                Decides pin against unpin, and it has to be told rather than worked out: a
     *                build that is newest today is an explicit choice tomorrow
     */
    public static ModInstall.Result switchTo(Path gameDir, LoadoutProfile pack, ModJar current,
                                             String slug, ModrinthBrowse.Release target,
                                             String loader, String minecraft, boolean newest) {
        return switchTo(gameDir, pack, current, slug, target, loader, minecraft, newest, true);
    }

    /**
     * The same, told whether to write the pack out.
     *
     * <p>A server writes immediately: the pack it is editing is the one on disk, and there is no
     * other copy of it anywhere. A client screen must not, because it is editing a <b>working
     * copy</b> that the player has not saved yet - writing here and letting them press Save
     * afterwards would save the copy over the top of what was just written, and the pin would
     * vanish with no sign that anything had gone wrong.
     *
     * @param save false to change {@code pack} in memory and leave the file alone, which makes the
     *             caller responsible for saving it
     */
    public static ModInstall.Result switchTo(Path gameDir, LoadoutProfile pack, ModJar current,
                                             String slug, ModrinthBrowse.Release target,
                                             String loader, String minecraft, boolean newest,
                                             boolean save) {
        if (target == null) return ModInstall.Result.failed("There is no such build.");
        if (pack == null) {
            return ModInstall.Result.failed("A version switch has to be made in a pack, because "
                    + "the pack is the thing that remembers which build to use.");
        }
        if (pack.readOnly) {
            return ModInstall.Result.failed("'" + pack.name + "' is a preset and belongs to the "
                    + "modpack. Copy it first.");
        }

        // The install is the same install as any other, and deliberately so: the dependencies of an
        // older build are not the dependencies of the newest one, and a downgrade that skipped the
        // walk would leave a mod running against libraries it was never built for.
        ModInstall.Plan plan =
                ModInstall.plan(gameDir, slug, target.number(), loader, minecraft);
        // "The newest build" is a request for something newer, not for one file: when the newest
        // needs a newer loader than this game runs, an older build that still beats the one
        // installed will do. A build picked by name stays exactly that build.
        if (newest) plan = plan.allowingOlder(current == null ? null : current.enabledFileName());
        // With save off the jars are still downloaded and the ledger still told - those are disk
        // facts either way - but the pack is left to the caller. ModInstall.apply writes whatever
        // pack it is handed, so it is handed none.
        ModInstall.Result result = ModInstall.apply(gameDir, save ? pack : null, slug, plan);
        if (!result.ok()) return result;
        if (!save) pack.enabledMods.addAll(result.added());

        // Read back off the disk rather than assumed, exactly as ModInstall does, because the pin
        // is by file name and the file is the only place that name is certain.
        // The first file is the build asked for - or the older one it was traded for, which is the
        // one the pin has to name.
        String arrived = result.files().isEmpty() ? target.fileName() : result.files().get(0);
        ModJar installed = null;
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (jar.enabledFileName().equalsIgnoreCase(arrived)) installed = jar;
        }
        if (installed == null) {
            return ModInstall.Result.failed("Installed " + arrived + ", but it is not in "
                    + "the mods folder afterwards, so the pack has not been pointed at it.");
        }

        // The old pin first. Dropping it after setting the new one would undo the new one whenever
        // both jars provide the same id - which is every time, since that is what makes this a
        // version switch rather than an install.
        if (current != null) pack.unpin(current);
        if (newest) pack.unpin(installed);
        else pack.pin(installed);

        if (save) {
            Storage.saveProfile(gameDir, pack);
            NewJars.rememberPackIds(gameDir, pack);
        }

        retire(gameDir, pack, current, installed);
        return result;
    }

    /**
     * Takes the replaced jar away, once there is a newer one in its place.
     *
     * <h2>Ordered here, carried out later</h2>
     *
     * <p>Only ever after the new build is on the disk and the pack has been pointed at it, so a
     * failure anywhere above leaves both files exactly where they were. And only through
     * {@link Retired}, because the file being replaced is normally the one this JVM is running:
     * deleting it outright works on Linux and fails on Windows, which would make "the old jar is
     * gone" true on one machine and quietly false on another.
     *
     * <h2>The one thing that stops it</h2>
     *
     * <p>Another pack pinning that exact file. A pin is a decision about a build - "this pack uses
     * this file whatever else is installed" - and it is the only thing here that names a file rather
     * than a mod id, so it is the only way updating one pack could break another. Packs that simply
     * list the mod resolve to whatever build is newest and are better off for the change.
     *
     * <p>Worth knowing: a {@code Rollback} snapshot taken before all this names jars too, and a
     * rollback cannot put back a build that has been deleted. It can still switch the pack back;
     * what it cannot do is undo the download.
     */
    private static void retire(Path gameDir, LoadoutProfile pack, ModJar current,
                               ModJar installed) {
        if (current == null) return;
        String old = current.enabledFileName();
        // Switching to the build already installed is not a replacement, and removing the file
        // just pointed at would be the worst possible reading of "delete the old one".
        if (old.equalsIgnoreCase(installed.enabledFileName())) return;

        for (LoadoutProfile other : Storage.loadProfiles(gameDir)) {
            if (other.name.equals(pack.name)) continue;
            if (other.pinned(current)) {
                WorldPackMod.LOGGER.info("Keeping {}: pack '{}' is pinned to that exact build.",
                        old, other.name);
                return;
            }
        }

        if (Retired.retire(gameDir, old)) {
            WorldPackMod.LOGGER.info("Removed {}, replaced by {}.", old,
                    installed.enabledFileName());
        } else {
            WorldPackMod.LOGGER.info("{} is in use, so it goes when the game next closes.", old);
        }
    }
}
