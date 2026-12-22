package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.LoaderGuard;
import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.loader.PlanRunner;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Turns "play this world with that profile" into a plan for the next launch.
 *
 * <p>Nothing is renamed here. Forge holds every loaded jar open for the life of the JVM, so a
 * rename attempted now fails on Windows and, worse, may half-succeed. The plan is written to disk
 * and {@link com.example.worldpack.loader.PlanRunner} — a separate short-lived JVM that waits
 * for this one to exit — carries it out when nothing holds the jars open any more.
 */
public final class LoadoutApplier {

    /** Never parked, whatever a profile says. Disabling any of these bricks the instance. */
    private static final Set<String> ALWAYS_ON =
            Set.of("minecraft", "neoforge", "forge", WorldPackMod.MODID);

    private LoadoutApplier() {
    }

    public static boolean isProtected(ModJar jar) {
        return isProtected(jar, CoreConfig.protectedMods());
    }

    /** As above, for a caller looping over every jar and holding the list already. */
    public static boolean isProtected(ModJar jar, List<? extends String> extra) {
        if (jar.modIds().stream().anyMatch(ALWAYS_ON::contains)) return true;
        return jar.modIds().stream().anyMatch(id -> extra.stream().anyMatch(x -> x.equalsIgnoreCase(id)))
                // A jar with no mods.toml is a library or a language provider. Parking one because
                // no profile "claims" it is how you lose Kotlin support and never work out why.
                //
                // Unless it is a mod in a wrapper. Sinytra Connector ships as a jar with no mods.toml
                // whose real mod is inside META-INF/jarjar/, and treating that as a library switched
                // Connector on in every pack - so a pack holding CIT Resewn, which declares it
                // incompatible, could never be used. A wrapper is a library only when it says so in
                // its manifest, as Kotlin For Forge does, or carries no mod at all.
                || (jar.mods().isEmpty()
                        && (jar.bundled().isEmpty() || ModFolderScanner.declaresLibrary(jar)));
    }

    /**
     * Whether disk already matches the profile, i.e. whether a relaunch is needed.
     *
     * <p>Covers configs as well as jars. A pack whose mods are already loaded but whose config files
     * are not the ones in {@code config/} still needs a restart, and reporting it as "loaded now"
     * would mean playing with settings the pack does not use.
     */
    public static boolean matchesDisk(LoadoutProfile profile, List<ModJar> jars) {
        return plan(profile, jars).isEmpty() && PackConfigs.matchesDisk(gameDir(), profile.name)
                && onItsLoader(profile, jars);
    }

    /**
     * Whether the game is running the loader version this pack runs on. The same mods on disk under
     * a different NeoForge/Forge version is not this pack loaded: opening one of its worlds now would
     * skip the restart that puts it on its version. Unknown counts as yes.
     */
    private static boolean onItsLoader(LoadoutProfile profile, List<ModJar> jars) {
        String mode = profile.loaderVersion == null ? PackLoader.AUTO : profile.loaderVersion;
        String running = PackLoader.running();
        // The common case, answered without reading any jar: Auto and nobody restarted elsewhere.
        if (PackLoader.AUTO.equals(mode) && running != null && running.equals(PackLoader.launcher())
                && PackLoader.ranges(profile, jars, PackLoader.side()).stream()
                        .allMatch(r -> DependencyChecker.satisfies(r, running))) {
            return true;
        }
        PackLoader.Choice choice = PackLoader.choose(profile, jars);
        return choice.version() == null || choice.version().equals(running);
    }

    private static Path gameDir() {
        return WorldPackMod.gameDir();
    }

    /**
     * Writes down the mod set this pack comes to, for the agent to hold a server to.
     *
     * <p>Called wherever that answer could have changed: at the end of startup for the pack that is
     * applied, and at a switch for the pack being switched to - the second one mattering most,
     * because a switch is followed by a restart in which the mod may never run again.
     *
     * <p>Every jar on disk goes in, with its answer, rather than only the ones being renamed. A
     * plan is about a change and this is about a state: "these are on, these are off" is what has to
     * still be true three restarts later, whatever anybody has dropped in the folder since.
     *
     * @see com.example.worldpack.loader.WantedJars
     */
    public static void recordWanted(Path gameDir, LoadoutProfile profile, List<ModJar> jars) {
        if (profile == null) return;
        Set<ModJar> on = resolve(profile, jars);
        Map<String, Boolean> wanted = new LinkedHashMap<>();
        for (ModJar jar : jars) wanted.put(jar.enabledFileName(), on.contains(jar));
        com.example.worldpack.loader.WantedJars.write(gameDir, profile.name, wanted,
                profile.serverProperties == null ? Map.of() : profile.serverProperties);
    }

    /**
     * Switches off jars that have just arrived and that the running pack does not want.
     *
     * <h2>Why an install must not leave anything on</h2>
     *
     * <p>A modpack install writes three hundred jars and a pack naming them. The pack is not
     * applied - deliberately, because installing is not switching and nobody asked to switch. But
     * the jars were arriving <b>enabled</b>, so the next restart handed the loader all three hundred
     * <em>on top of</em> the pack that was running.
     *
     * <p>On a client that is a bad launch. On a server it is fatal in a way nothing can recover
     * from: among three hundred mods there is always one that cannot load here - a renderer, a jar
     * built against a newer loader, a mod whose mixin does not apply - and every one of those kills
     * the JVM during loading, <b>before any mod is constructed</b>. WorldPack never runs, so it
     * cannot undo it, cannot report it, and cannot be commanded to fix it. The operator is left with
     * a dead server, and the thing that killed it was this mod's own install.
     *
     * <p>So an install leaves the running mod set exactly as it found it. A jar the applied pack
     * does not name arrives {@code .jar.disabled}, and switching to the new pack is what turns it
     * on - which is the one moment somebody has actually asked for those mods, and the moment
     * {@code Rollback} is armed to undo if they do not work.
     *
     * <p>Safe to rename here, unlike everywhere else in this class: these files were downloaded
     * seconds ago and no loader has them open. That is the whole reason this can be immediate while
     * a pack switch needs {@code PlanRunner} or the agent.
     *
     * @param arrived jar file names this install just wrote, in the enabled spelling
     * @return the ones it switched off
     */
    public static List<String> parkUnwanted(Path gameDir, List<String> arrived) {
        return parkUnwanted(gameDir, arrived, null);
    }

    /**
     * The same, told which jars were switched on before the install started.
     *
     * <p>{@code appliedProfile} is only known on the launch right after a switch - on every other
     * launch it is empty, and the old fallback ("no applied pack, nothing has claimed this
     * instance") then left every arrival switched on. That was nearly every install: the next
     * restart loaded the running pack plus the whole modpack on top of it, which on a server is a
     * JVM that dies before WorldPack can say anything. The set that was enabled before the install
     * is the running set by definition, so it is what is kept. Only an instance that had no mods of
     * its own switched on keeps the arrivals on - there is nothing for them to collide with.
     *
     * @param enabledBefore enabled jar names, lowercased, taken before anything was written; null
     *                      when the caller has none, which keeps the old behaviour
     */
    public static List<String> parkUnwanted(Path gameDir, List<String> arrived,
                                            Set<String> enabledBefore) {
        if (arrived.isEmpty()) return List.of();

        LoadoutProfile applied = null;
        String name = WorldPackMod.state().appliedProfile;
        if (name != null && !name.isBlank()) {
            for (LoadoutProfile profile : Storage.loadProfiles(gameDir)) {
                if (profile.name.equals(name)) {
                    applied = profile;
                    break;
                }
            }
        }

        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        // No applied pack means nothing has claimed this instance, and turning the arrivals off
        // would leave a first-time user with a modpack installed and nothing running.
        Set<ModJar> on;
        if (applied != null) {
            on = resolve(applied, jars);
        } else if (enabledBefore != null && hadModsOfItsOwn(jars, enabledBefore)) {
            on = new HashSet<>();
            for (ModJar jar : jars) {
                if (enabledBefore.contains(jar.enabledFileName().toLowerCase(Locale.ROOT))) {
                    on.add(jar);
                }
            }
        } else {
            on = Set.copyOf(jars);
        }

        Set<String> mine = new HashSet<>();
        for (String jar : arrived) mine.add(jar.toLowerCase(Locale.ROOT));

        List<String> parked = new ArrayList<>();
        for (ModJar jar : jars) {
            if (!jar.enabled()) continue;
            if (!mine.contains(jar.enabledFileName().toLowerCase(Locale.ROOT))) continue;
            if (on.contains(jar)) continue;
            if (com.example.worldpack.loader.JarLedger.disable(gameDir, jar.enabledFileName())) {
                parked.add(jar.enabledFileName());
            }
        }
        if (!parked.isEmpty()) {
            WorldPackMod.LOGGER.info("{} of the installed jar(s) are not in the pack this instance "
                    + "is running, so they are switched off until you switch to the new pack.",
                    parked.size());
            // And the standing set says so too, or the agent would put them back at the next start.
            if (applied != null) recordWanted(gameDir, applied, ModFolderScanner.scan(gameDir));
        }
        return parked;
    }

    /** Whether anything but protected jars was switched on before an install. */
    private static boolean hadModsOfItsOwn(List<ModJar> jars, Set<String> enabledBefore) {
        for (ModJar jar : jars) {
            if (jar.mods().isEmpty() || isProtected(jar)) continue;
            if (enabledBefore.contains(jar.enabledFileName().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** Enabled jar names, lowercased - the running set, taken before an install writes anything. */
    public static Set<String> enabledNames(Path gameDir) {
        Set<String> out = new HashSet<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (jar.enabled()) out.add(jar.enabledFileName().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** The renames needed to go from what is on disk to what the profile asks for. */
    public static List<Rename> plan(LoadoutProfile profile, List<ModJar> jars) {
        Set<ModJar> on = resolve(profile, jars);
        List<Rename> renames = new ArrayList<>();
        for (ModJar jar : jars) {
            boolean wanted = on.contains(jar);
            if (wanted != jar.enabled()) renames.add(new Rename(jar, wanted));
        }
        return renames;
    }

    /**
     * The jars this pack should actually run — <b>at most one per mod id</b>.
     *
     * <p>A pack names mod ids, and normally one jar provides each. Importing another modpack breaks
     * that: two jars then declare {@code embeddium}, the pack wants that id, and simply enabling
     * every jar that provides it hands Forge two copies of the same mod, which it refuses to start
     * with. Being able to hold both versions is the point of this mod — but only one at a time, and
     * something has to choose.
     *
     * <p>The choice is: a jar the pack pinned, else the newest version, else the name. Pinning is
     * how an imported pack keeps the exact jar it arrived with while another pack goes on using the
     * newer one.
     *
     * <p>Protected jars go through the same funnel. Two copies of the same library would otherwise
     * be waved through by the very rule that exists to keep libraries loaded.
     */
    public static Set<ModJar> resolve(LoadoutProfile profile, List<ModJar> jars) {
        // Worked out once for the whole pass rather than per jar: this is the hot path behind every
        // rebuild of the pack list.
        Set<String> wanted = profile.canonicalEnabled(gameDir());
        List<? extends String> protectedIds = CoreConfig.protectedMods();

        List<ModJar> candidates = new ArrayList<>();
        for (ModJar jar : jars) {
            if (isProtected(jar, protectedIds) || profile.wants(jar, wanted)) candidates.add(jar);
        }
        candidates.sort(preference(profile));

        Set<String> claimed = new HashSet<>();
        Set<ModJar> on = new LinkedHashSet<>();
        for (ModJar jar : candidates) {
            // By identity, not by declaration: a wrapper jar such as Kotlin For Forge declares no id
            // of its own and would otherwise be unable to collide with anything, which is how two
            // versions of it ended up both switched on and both labelled "always on".
            List<String> ids = jar.identityIds();
            if (ids.stream().anyMatch(claimed::contains)) continue;
            on.add(jar);
            claimed.addAll(ids);
        }
        keepRequired(profile, jars, on, claimed);
        // A Fabric mod has no mods.toml either, so it was kept on as a library in every pack, and
        // the loader greeted each start with a warning about it. It is one only where Connector is.
        if (on.stream().anyMatch(ModFolderScanner::fabricOnly) && on.stream().noneMatch(LoadoutApplier::runsFabric)) {
            on.removeIf(ModFolderScanner::fabricOnly);
        }
        return on;
    }

    /** Sinytra Connector, by its id for either Minecraft version. */
    private static boolean runsFabric(ModJar jar) {
        return jar.provides("connector") || jar.provides("connectormod");
    }

    /**
     * Adds whatever the chosen jars cannot start without, even when the pack never names it.
     *
     * <h2>A list of mods is not a mod set</h2>
     *
     * <p>Everything above answers "which jars does this pack name?". The loader asks a different
     * question - "can these jars run together?" - and the gap between the two is a server that does
     * not boot. A pack listing Nether Chested and not {@code limitlesscontainers}, or Illager
     * Invasion and not {@code extensibleenums}, is asking for a mod set the loader will refuse, and
     * refusing happens before anything in this mod is running to explain it.
     *
     * <p>The gap is not hypothetical and it is not the operator's fault. A Modrinth modpack ships
     * part of itself in {@code overrides/mods/}, and a pack written from the index alone left those
     * out - 38 of them in More Animals 2, several of them libraries the indexed mods require. The
     * result was a pack that installed cleanly, disabled its own dependencies the moment it was
     * applied, and left a server alternating between two mod sets with no way in to fix it. The
     * install side of that is fixed; this is the side that means a pack cannot do it <em>at
     * all</em>, whoever wrote the list and however it got out of date.
     *
     * <h2>What it will and will not turn on</h2>
     *
     * <ul>
     *   <li><b>Required only.</b> {@code optional} and {@code discouraged} are hints and are
     *       ignored; a pack that leaves out something optional is a pack, not a mistake.</li>
     *   <li><b>{@code side = "BOTH"} only</b>, which is the default and nearly all of them. A
     *       one-sided requirement is deliberately not followed here, because {@code core} is not
     *       told which side it is on - see {@link Side} - and guessing would mean a client-only jar
     *       switched on by a server, which is the crash this whole feature exists to prevent.</li>
     *   <li><b>Nothing that is already claimed</b>, so this can never produce the two-copies-of-one-
     *       mod state the loop above exists to prevent. The one-jar-per-id rule still wins.</li>
     *   <li><b>Only jars that are here.</b> A missing dependency stays missing and stays a job for
     *       {@link DependencyChecker}, which can say so to somebody. This turns jars on; it does not
     *       download them.</li>
     * </ul>
     *
     * <p>Transitive, because a dependency has dependencies. The queue is the closure and it
     * terminates on {@code claimed}: every jar enters {@code on} at most once.
     */
    private static void keepRequired(LoadoutProfile profile, List<ModJar> jars, Set<ModJar> on,
                                     Set<String> claimed) {
        Set<String> have = new HashSet<>();
        for (String id : claimed) have.add(id.toLowerCase(Locale.ROOT));

        // Built on the first requirement that is not already met, which on a settled pack is never.
        Map<String, ModJar> providers = null;
        Deque<ModJar> queue = new ArrayDeque<>(on);
        while (!queue.isEmpty()) {
            for (ModEntry mod : queue.poll().mods()) {
                for (ModDependency dep : mod.dependencies()) {
                    if (!dep.mandatory()) continue;
                    if (!"BOTH".equalsIgnoreCase(dep.side())) continue;
                    String id = dep.modId() == null ? "" : dep.modId().toLowerCase(Locale.ROOT);
                    if (id.isEmpty() || have.contains(id) || ALWAYS_ON.contains(id)) continue;

                    if (providers == null) providers = providers(profile, jars);
                    ModJar provider = providers.get(id);
                    if (provider == null) continue;
                    List<String> ids = provider.identityIds();
                    if (ids.stream().anyMatch(x -> have.contains(x.toLowerCase(Locale.ROOT)))) {
                        continue;
                    }
                    on.add(provider);
                    claimed.addAll(ids);
                    for (String x : ids) have.add(x.toLowerCase(Locale.ROOT));
                    queue.add(provider);
                }
            }
        }
    }

    /**
     * Which jar would be used for each mod id, if one were needed.
     *
     * <p>Sorted by the same {@link #preference} as everything else, so the jar a requirement pulls
     * in is the jar the pack would have chosen had it named the mod itself - pinned first, then
     * newest. Declared ids only: opening every jar's nested jars to answer a question that is
     * usually not asked is the 114ms-to-626ms scan {@link ModJar#bundled()} exists to avoid, and a
     * dependency met by a bundled copy is met by a jar that is already on or not at all.
     */
    private static Map<String, ModJar> providers(LoadoutProfile profile, List<ModJar> jars) {
        List<ModJar> sorted = new ArrayList<>(jars);
        sorted.sort(preference(profile));
        Map<String, ModJar> out = new LinkedHashMap<>();
        for (ModJar jar : sorted) {
            for (String id : jar.identityIds()) {
                out.putIfAbsent(id.toLowerCase(Locale.ROOT), jar);
            }
        }
        return out;
    }

    /** Pinned first, then newest version, then file name so the result never depends on disk order. */
    public static Comparator<ModJar> preference(LoadoutProfile profile) {
        return Comparator.comparingInt((ModJar j) -> profile.pinned(j) ? 0 : 1)
                .thenComparing(Comparator.comparing(
                        (ModJar j) -> new DefaultArtifactVersion(j.primaryVersion())).reversed())
                .thenComparing(ModJar::fileName, String.CASE_INSENSITIVE_ORDER);
    }

    /**
     * Mod ids more than one installed jar provides, with the jar this pack would use first.
     *
     * <p>Surfaced so a player can see which version a pack settles on rather than discovering it
     * from a crash report or, worse, from a world quietly loading against the wrong one.
     */
    public static Map<String, List<ModJar>> ambiguous(LoadoutProfile profile, List<ModJar> jars) {
        Map<String, List<ModJar>> byId = new LinkedHashMap<>();
        for (ModJar jar : jars) {
            if (!(isProtected(jar) || profile.wants(jar))) continue;
            for (String id : jar.identityIds()) byId.computeIfAbsent(id, k -> new ArrayList<>()).add(jar);
        }
        Map<String, List<ModJar>> out = new LinkedHashMap<>();
        byId.forEach((id, list) -> {
            if (list.size() < 2) return;
            List<ModJar> sorted = new ArrayList<>(list);
            sorted.sort(preference(profile));
            out.put(id, sorted);
        });
        return out;
    }

    /**
     * Ids this pack would run twice over: once as a jar of its own, once inside another jar.
     *
     * <p>Forge loads a mod out of {@code META-INF/jarjar/} as a real mod, and prefers a loose jar
     * in {@code mods/} over a carried copy of the same id. So having both is not an error the
     * loader reports - it is a silent substitution, and it is exactly how this mod crashed an
     * instance: a loose {@code simplebedrockmodel} 2.0.0 shadowed the 2.2.2 that TaCZ carries, and
     * TaCZ died in {@code common_setup} against an API the older one had removed.
     *
     * <p>Nothing else can see it. {@link #ambiguous} compares jars against each other by
     * {@link ModJar#identityIds()}, which leaves carried ids out on purpose - a library embedded in
     * a dozen unrelated jars would otherwise make all twelve collide. {@link DependencyChecker}
     * reads {@code mods.toml}, and TaCZ does not declare this dependency at all. Only the pairing
     * of the two lists finds it.
     *
     * <p>Reported rather than prevented, because both jars being present is legal and usually
     * harmless: the loose one is often a deliberate newer copy. What is not acceptable is it
     * happening invisibly.
     *
     * @return carried mod id to {@code {the jar carrying it, the loose jar that wins}}
     */
    public static Map<String, List<ModJar>> shadowed(LoadoutProfile profile, List<ModJar> jars) {
        Set<ModJar> on = resolve(profile, jars);

        Map<String, ModJar> loose = new LinkedHashMap<>();
        for (ModJar jar : on) {
            for (String id : jar.modIds()) loose.putIfAbsent(id.toLowerCase(Locale.ROOT), jar);
        }
        if (loose.isEmpty()) return Map.of();

        Map<String, List<ModJar>> out = new LinkedHashMap<>();
        for (ModJar jar : on) {
            // Only asked of jars that are actually going to load, and only once the loose list is
            // known to be non-empty: bundled() opens every nested jar, and on a large instance
            // that is the difference between a 114ms scan and a 626ms one.
            for (ModEntry inside : jar.bundled()) {
                if (inside.modId() == null) continue;
                String id = inside.modId().toLowerCase(Locale.ROOT);
                ModJar winner = loose.get(id);
                if (winner == null || winner == jar) continue;
                out.put(id, List.of(jar, winner));
            }
        }
        return out;
    }

    /**
     * Writes the plan, hands it to a helper process that will outlive us, and quits.
     *
     * <p>The helper is what makes this a single relaunch. If it cannot be started, the plan is
     * still on disk and {@code WorldPackMod} applies it at the next startup instead — correct,
     * but a launch later, so the player pays two restarts. Either way nothing is lost.
     *
     * @param worldToOpen a level id to jump straight into next launch, or empty for none
     * @return false when the plan could not be written, in which case nothing has happened and the
     *         caller must not quit
     */
    public static boolean scheduleAndQuit(Path gameDir, LoadoutProfile profile, String worldToOpen,
                                          List<ModJar> jars, Runnable quit) {
        return schedule(gameDir, profile, worldToOpen, jars, true, quit);
    }

    /**
     * The same thing, with a say in whether the helper process is started.
     *
     * <p>A server must pass {@code false}. Its switch is applied by the {@code -javaagent} in the
     * next JVM, and a detached helper there would fight the thing that restarts the server: it
     * would take the server out from under its supervisor, and it can <em>race</em> a
     * restart-on-exit wrapper that brings the server back up while the renames are still running.
     * The client has no such race, because nothing else is trying to start the game.
     *
     * @param spawnHelper false to write the plan and leave applying it to something else
     * @param after       what to do once the plan is safely on disk - quit, or stop the server
     */
    public static boolean schedule(Path gameDir, LoadoutProfile profile, String worldToOpen,
                                   List<ModJar> jars, boolean spawnHelper, Runnable after) {
        return schedule(gameDir, profile, worldToOpen, "", jars, spawnHelper, after);
    }

    /**
     * The server form, which also decides which world comes back up.
     *
     * <p>A dedicated server serves one world, named by {@code level-name} before startup, so on that
     * side a pack switch and a world switch are the same restart. The name travels in the plan
     * rather than being written here because the server rewrites {@code server.properties} as it
     * shuts down - see {@code PendingPlan.level}.
     *
     * @param level the world folder to boot into, or empty to leave {@code level-name} alone
     */
    public static boolean schedule(Path gameDir, LoadoutProfile profile, String worldToOpen,
                                   String level, List<ModJar> jars, boolean spawnHelper,
                                   Runnable after) {
        return schedule(gameDir, profile, worldToOpen, level, "", jars, spawnHelper, after);
    }

    /**
     * Switches to a pack and comes back to a server afterwards.
     *
     * <p>For the join fix, which is the one caller that knows where the player was trying to get to.
     * Everything about the switch is unchanged - the same plan, the same helper, the same single
     * relaunch; the address is a note the plan carries so that the next launch can finish the
     * errand instead of stopping at the main menu.
     *
     * @param serverToRejoin the address to reconnect to when the game is back, or empty for none
     */
    public static boolean scheduleAndRejoin(Path gameDir, LoadoutProfile profile,
                                            String serverToRejoin, List<ModJar> jars,
                                            Runnable quit) {
        // Cleared first: a caller reads these after a false, and an old reason is a wrong one.
        lastRefusal = null;
        lastNeedsLoader = null;
        // A fix for a rejected join that changes nothing is not a fix: the game restarts into the
        // same mods, rejoins, is refused with the same screen, and the player can press the same
        // button forever. That loop happened (0 jars to rename, restart, identical rejection), so
        // it is refused here, the one place every join tier passes through.
        if (restartChangesNothing(gameDir, profile, jars)) {
            WorldPackMod.LOGGER.warn("Not restarting for '{}': the mods it asks for are exactly "
                    + "the ones already running, so the server would refuse the same way again.",
                    profile.name);
            return false;
        }
        return schedule(gameDir, profile, "", "", serverToRejoin, jars, true, quit);
    }

    /**
     * Whether restarting into this pack would load exactly what is running now.
     *
     * <p>Two halves, and both have to hold. The disk must already match the pack (no renames, no
     * config changes), <b>and</b> the running game must already be running that disk - which it is
     * not after a late-applied plan, a download parked into {@code mods/}, or a jar switched by
     * hand. Only then is a restart a no-op. Any doubt answers false, so a restart that might help
     * is never withheld.
     */
    public static boolean restartChangesNothing(Path gameDir, LoadoutProfile profile,
                                                List<ModJar> jars) {
        try {
            if (WorldPackMod.state().restartPending) return false;
            if (!plan(profile, jars).isEmpty()) return false;
            if (!PackConfigs.matchesDisk(gameDir, profile.name)) return false;
            Set<String> loaded = new HashSet<>();
            for (IModFileInfo info : ModList.get().getModFiles()) {
                Path p = info.getFile().getFilePath();
                if (p != null && p.getFileName() != null) {
                    loaded.add(p.getFileName().toString().toLowerCase(Locale.ROOT));
                }
            }
            if (loaded.isEmpty()) return false;
            for (ModJar jar : jars) {
                if (jar.mods().isEmpty()) continue;
                boolean running = loaded.contains(jar.enabledFileName().toLowerCase(Locale.ROOT));
                if (jar.enabled() != running) return false;
            }
            return true;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * Restarts the game through the helper, renaming nothing, and carries a server or world over.
     *
     * <p>For the launch that already has the right jars on disk but is still running the old ones
     * ({@link LoadoutState#restartPending}). That screen used to call {@code Minecraft.stop()},
     * which closes the game and starts nothing - so "restart once more" meant finding the launcher
     * and pressing Play, and the server the fix was for was forgotten on the way.
     *
     * @return false when the plan could not be written; the game is then still running
     */
    public static boolean restartOnly(Path gameDir, String profileName, String serverToRejoin,
                                      String worldToOpen, Runnable quit) {
        PendingPlan plan = PendingPlan.create(profileName == null ? "" : profileName,
                worldToOpen == null ? "" : worldToOpen);
        plan.server = serverToRejoin == null ? "" : serverToRejoin;
        try {
            plan.write(gameDir);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not write the restart plan - not quitting", e);
            return false;
        }
        boolean helper = spawnHelper(gameDir, true);
        WorldPackMod.LOGGER.info("Restarting to finish the switch to '{}'; helper {}", profileName,
                helper ? "started" : "COULD NOT START - start the game again by hand");
        quit.run();
        return true;
    }

    /**
     * Why the last {@code schedule} refused, phrased for a person, or null when it did not refuse
     * for a reason worth showing. Read by the screens right after a false return.
     */
    public static volatile String lastRefusal;

    /**
     * Set with {@link #lastRefusal} when the only thing in the way is a loader version not installed
     * yet: a screen can install it and try again. Null otherwise.
     */
    public static volatile PackLoader.Choice lastNeedsLoader;

    /** The pack the last refused switch was for, so a refusal screen can offer to fix that pack. */
    public static volatile LoadoutProfile lastRefusedPack;

    public static boolean schedule(Path gameDir, LoadoutProfile profile, String worldToOpen,
                                   String level, String serverToRejoin, List<ModJar> jars,
                                   boolean spawnHelper, Runnable after) {
        // The last line of defence against a pack that cannot start on this game at all. A launch
        // that dies on the loader's own version check never reaches WorldPack, so Rollback cannot
        // bring the old set back: refusing here is the only point where this is still free.
        // spawnHelper is false exactly on a server - see the overload above.
        String cannotStart;
        String serverVersion = null;
        lastNeedsLoader = null;
        lastRefusedPack = profile;
        if (spawnHelper) {
            // A client can restart onto another loader version, so the question is whether any
            // version runs this pack and whether it is installed - not whether the running one does.
            PackLoader.Choice loader = PackLoader.choose(profile, jars);
            cannotStart = loader.problem();
            if (cannotStart == null && loader.version() != null && !loader.version().equals(PackLoader.running())
                    && !CoreConfig.autoRelaunch()) {
                // Only a WorldPack restart can start another version; started from the launcher
                // these mods would stop the game before WorldPack could say why.
                cannotStart = "'" + profile.name + "' runs on " + DependencyChecker.platformName(
                        PackTransfer.Platform.current().loader()) + " " + loader.version()
                        + ", which only a WorldPack restart can start. Turn automatic relaunch on in "
                        + "WorldPack's settings.";
            }
            if (cannotStart == null && !loader.ready()) {
                lastNeedsLoader = loader;
                cannotStart = loader.version() == null
                        ? "'" + profile.name + "' needs another " + DependencyChecker.platformName(
                                PackTransfer.Platform.current().loader()) + " version, installed first."
                        : "'" + profile.name + "' runs on " + DependencyChecker.platformName(
                                PackTransfer.Platform.current().loader()) + " " + loader.version()
                                + ", which has to be installed first.";
            }
        } else if (PackLoader.onServer()) {
            PackLoader.Choice loader = PackLoader.choose(profile, jars);
            cannotStart = ServerLoaders.refuses(gameDir, profile, loader);
            if (cannotStart == null && !loader.ready()) {
                // PackSwitcher installs it before it warns anybody, so this is a race, not a path.
                cannotStart = "'" + profile.name + "' runs on another " + ServerLoaders.name()
                        + " version, which has to be installed first. Switch again.";
            }
            if (cannotStart == null) serverVersion = loader.version();
        } else {
            cannotStart = DependencyChecker.platformProblem(profile, jars, Side.SERVER);
        }
        lastRefusal = cannotStart;
        if (cannotStart != null) {
            WorldPackMod.LOGGER.warn("Not switching to '{}': {}", profile.name, cannotStart);
            return false;
        }

        // Before any of the rest is written down: this is the step that can still say no.
        if (serverVersion != null) {
            com.example.worldpack.loader.ServerLoader.cancel(gameDir);
            if (!serverVersion.equals(PackLoader.running())) {
                String problem = com.example.worldpack.loader.ServerLoader.arm(gameDir, serverVersion, profile.name);
                if (problem != null) {
                    lastRefusal = problem;
                    WorldPackMod.LOGGER.warn("Not switching to '{}': {}", profile.name, problem);
                    return false;
                }
                WorldPackMod.LOGGER.info("The next start uses {} {} instead of {}", ServerLoaders.name(),
                        serverVersion, PackLoader.running());
            }
        }

        PendingPlan plan = PendingPlan.create(profile.name, worldToOpen == null ? "" : worldToOpen,
                level);
        plan.server = serverToRejoin == null ? "" : serverToRejoin;
        // A server's settings travel with its switch, written before the server reads the file.
        if (!spawnHelper && profile.serverProperties != null) plan.properties.putAll(profile.serverProperties);
        // Said here, and only here, because this is the last moment anybody knows a rejoin was
        // wanted. An empty address means the next launch reaches the title screen and stops, with
        // nothing anywhere saying why - which is exactly how the rejoin stayed broken through every
        // client-side mod mismatch: the address comes from the play connection, a mismatch is
        // decided before there is one, and "" travelled all the way to the title screen unremarked.
        // See JoinFix.noticeConnecting for where the address is taken now.
        if (plan.server.isBlank() && (worldToOpen == null || worldToOpen.isBlank())) {
            WorldPackMod.LOGGER.info("This switch has no server to rejoin, so the next launch will "
                    + "stop at the main menu.");
        }
        for (Rename r : plan(profile, jars)) plan.actions.put(r.jar().fileName(), r.enable());
        // Configs ride along: they are read at startup too, so this is the one moment they can
        // change, and doing it here keeps a switch at exactly one relaunch.
        PackConfigs.planFor(gameDir, profile.name, plan);

        // The set that is running now, written down before anything replaces it. Every switch goes
        // through here, so this is the one place that has to remember. See Rollback: the pack that
        // comes out of this may not start, and by the time anything can tell, the game is committed
        // to it.
        Rollback.arm(gameDir, WorldPackMod.state().appliedProfile,
                ServerProperties.levelName(gameDir), jars);

        try {
            plan.write(gameDir);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not write the pending plan - not quitting", e);
            if (serverVersion != null) com.example.worldpack.loader.ServerLoader.cancel(gameDir);
            return false;
        }

        // After the plan is safely down, because it says the same thing in a different tense: the
        // plan is the switch, this is what the switch leaves behind for every start after it.
        recordWanted(gameDir, profile, jars);

        if (spawnHelper) {
            boolean helper = spawnHelper(gameDir, true, profile);
            WorldPackMod.LOGGER.info("Scheduled profile '{}' ({} jar(s) to rename); helper {}; quitting",
                    profile.name, plan.actions.size(), helper ? "started" : "COULD NOT START - will apply at next startup");
        } else {
            WorldPackMod.LOGGER.info("Scheduled profile '{}' ({} jar(s) to rename); it will be "
                    + "applied on the next start.", profile.name, plan.actions.size());
        }
        after.run();
        return true;
    }

    /**
     * Starts {@link PlanRunner} in its own JVM, told to wait for this process to exit first.
     *
     * <p>It has to be a separate process because the renames are impossible from inside the running
     * game — Forge holds every loaded jar open — and impossible from an early-startup hook too,
     * since a jar declaring one of those hooks cannot also be a mod.
     */
    /**
     * The memory the pack being switched to asks for, read from the plan just written, so every
     * path that restarts - a switch, a restart into the same pack, a join - gets it the same way.
     */
    private static int memoryFor(Path gameDir) {
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan == null || plan.profile == null || plan.profile.isBlank()) return 0;
        for (LoadoutProfile p : Storage.loadProfiles(gameDir)) {
            if (p.name.equalsIgnoreCase(plan.profile)) {
                int mb = PackMemory.forRestart(p);
                if (mb > 0) {
                    WorldPackMod.LOGGER.info("Restarting with {} MB for '{}' (setting {}, {} mods, limit {} MB)",
                            mb, p.name, p.memoryMb, p.enabledMods.size(), PackMemory.safeMaxMb());
                }
                return mb;
            }
        }
        return 0;
    }

    /**
     * The loader version the pack being switched to runs on.
     *
     * @param profile the pack when the caller has it, which it must for one that was never saved (a
     *                join's one-off pack is not in the list to be found by name); null looks it up
     */
    private static String loaderFor(Path gameDir, LoadoutProfile profile) {
        if (profile != null) {
            PackLoader.Choice choice = PackLoader.choose(profile, ModFolderScanner.scan(gameDir));
            return choice.ready() ? choice.version() : null;
        }
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan == null || plan.profile == null || plan.profile.isBlank()) return null;
        for (LoadoutProfile p : Storage.loadProfiles(gameDir)) {
            if (p.name.equalsIgnoreCase(plan.profile)) {
                PackLoader.Choice choice = PackLoader.choose(p, ModFolderScanner.scan(gameDir));
                return choice.ready() ? choice.version() : null;
            }
        }
        return null;
    }

    /**
     * Starts another game once this one has closed: the other loader's, or the way back. No plan and
     * no renames. The switch marker is not written either, so a loader-version guard still tidies
     * this folder for the launcher's next start.
     *
     * @return false when the helper could not be started, and the caller must not quit
     */
    public static boolean startAfterExit(Path gameDir, List<String> command) {
        if (command.isEmpty()) return false;
        try {
            return startHelper(gameDir, command);
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not start the helper: {}", e.toString());
            return false;
        }
    }

    private static boolean spawnHelper(Path gameDir, boolean allowRelaunch) {
        return spawnHelper(gameDir, allowRelaunch, null);
    }

    private static boolean spawnHelper(Path gameDir, boolean allowRelaunch, LoadoutProfile profile) {
        try {
            List<String> relaunch = allowRelaunch && CoreConfig.autoRelaunch()
                    ? RelaunchCommand.build(memoryFor(gameDir)) : List.of();
            String loader = loaderFor(gameDir, profile);
            if (!relaunch.isEmpty() && loader != null) {
                List<String> moved = PackLoader.commandFor(relaunch, loader);
                if (moved == null) {
                    WorldPackMod.LOGGER.warn("Could not build the command for loader version {}; no automatic "
                            + "relaunch", loader);
                    relaunch = List.of();
                } else {
                    relaunch = moved;
                }
            }

            if (allowRelaunch) {
                // A switch or restart owns this exit: a loader-version guard, if one runs, leaves it
                // alone. Not for parkOnExit's tidy-up, which is no switch. See LoaderGuard.
                Path marker = PendingPlan.dir(gameDir).resolve(LoaderGuard.SWITCHING_FILE);
                Files.createDirectories(marker.getParent());
                Files.writeString(marker, "switch\n", StandardCharsets.UTF_8);
            }
            return startHelper(gameDir, relaunch);
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not start the switch helper: {}", e.toString());
            return false;
        }
    }

    /** The helper process itself, handed {@code relaunch} to run once this game is gone. */
    private static boolean startHelper(Path gameDir, List<String> relaunch) throws IOException {
        Path self = selfJar();
        if (self == null) {
            WorldPackMod.LOGGER.warn("Could not locate our own jar, so no helper was started");
            return false;
        }
        List<String> helperCommand = new ArrayList<>(List.of(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", self.toString(),
                PlanRunner.class.getName(),
                gameDir.toAbsolutePath().toString(),
                Long.toString(ProcessHandle.current().pid())));
        if (!relaunch.isEmpty()) helperCommand.add("--relaunch");

        ProcessBuilder pb = new ProcessBuilder(helperCommand);
        pb.directory(gameDir.toFile());
        // Detach output: inheriting our streams would tie the helper to a console that is about
        // to disappear. stdin stays a pipe because that is how the relaunch command is handed
        // over -- it carries the session access token and must never reach disk.
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process helper = pb.start();

        if (relaunch.isEmpty()) {
            helper.getOutputStream().close();
        } else {
            try (Writer out = new OutputStreamWriter(helper.getOutputStream(), StandardCharsets.UTF_8)) {
                for (String arg : relaunch) {
                    out.write(arg);
                    out.write('\n');
                }
            }
            WorldPackMod.LOGGER.info("Automatic relaunch armed ({} argument(s))", relaunch.size());
        }
        return true;
    }

    /**
     * Arranges for jars to be disabled once this process is gone.
     *
     * <p>For the client, and only the client. A server parks a new jar in the premain, before the
     * loader has opened it; the client has no such moment - by the time any mod code runs the jar is
     * already loaded, and on Windows it cannot even be renamed, because the loader is holding it
     * open. So the honest maximum is one session of exposure and correct behaviour from the next
     * launch, which for a client is a cosmetic problem rather than the crash it would be on a
     * server.
     *
     * <p>The plan is written <b>inside</b> the hook rather than now, so a crash leaves nothing
     * behind. A leftover park plan would be applied at the next startup after the scan, which turns
     * a tidy-up into a demand for another restart; not writing it until we are actually on the way
     * out means the worst case is simply noticing the same jars again next launch.
     *
     * <p>No relaunch is armed: the player closed the game on purpose, and starting it again for
     * housekeeping would be the rudest possible reading of that.
     */
    /**
     * Starts the loader-version guard for this session: see {@link LoaderGuard}. The game has
     * already written what it should park. False when no process could be started.
     */
    public static boolean startGuard(Path gameDir) {
        try {
            Path self = selfJar();
            if (self == null) return false;
            ProcessBuilder pb = new ProcessBuilder(
                    Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", self.toString(), PlanRunner.class.getName(),
                    gameDir.toAbsolutePath().toString(), Long.toString(ProcessHandle.current().pid()),
                    "--guard");
            pb.directory(gameDir.toFile());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            pb.start().getOutputStream().close();
            return true;
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not start the loader-version guard: {}", e.toString());
            return false;
        }
    }

    public static void parkOnExit(Path gameDir, List<String> fileNames) {
        if (fileNames.isEmpty()) return;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // Something else already wants a rename this exit - a pack switch - and it wins. Its
            // plan says which pack the player asked for; ours is only tidying.
            PendingPlan existing = PendingPlan.read(gameDir);
            if (existing != null && !existing.isEmpty()) return;

            PendingPlan plan = PendingPlan.create("", "");
            for (String name : fileNames) plan.actions.put(name, false);
            try {
                plan.write(gameDir);
            } catch (IOException e) {
                return;
            }
            spawnHelper(gameDir, false);
        }, "worldpack-park-new-jars"));
    }

    /**
     * Our own jar, asked of Forge rather than of the classloader. {@code CodeSource} reports a
     * {@code union:} URL here, which is not a usable path.
     */
    private static Path selfJar() {
        try {
            IModFileInfo info = ModList.get().getModFileById(WorldPackMod.MODID);
            if (info == null) return null;
            Path p = info.getFile().getFilePath();
            // In a dev run this is a classes directory rather than a jar. That still works as a
            // -cp entry, so the helper path is testable in dev too.
            return Files.exists(p) ? p : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Applies a profile that needs no renames — used when the player only wants to record which
     * profile a world belongs to, with nothing to switch.
     */
    public static String describe(List<Rename> renames) {
        long on = renames.stream().filter(Rename::enable).count();
        return String.format(Locale.ROOT, "%d to enable, %d to disable", on, renames.size() - on);
    }

    public record Rename(ModJar jar, boolean enable) {
    }
}
