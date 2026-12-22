package com.example.worldpack;

import com.example.worldpack.client.WorldPackClient;
import com.example.worldpack.net.NetChannel;
import com.example.worldpack.server.WorldPackServer;
import com.example.worldpack.agent.WorldPackAgent;
import com.example.worldpack.server.AgentInstaller;
import com.example.worldpack.core.LoadoutState;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.NewJars;
import com.example.worldpack.core.ServerSettings;
import com.example.worldpack.core.PackConfigs;
import com.example.worldpack.core.Rollback;
import com.example.worldpack.core.ServerProperties;
import com.example.worldpack.loader.PendingPlan;
import com.mojang.logging.LogUtils;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * WorldPack — every world remembers which mods, and which settings, it runs with.
 *
 * <p>The mod has two halves that never share a class:
 * <ul>
 *   <li>{@link com.example.worldpack.loader} runs in the early ModLauncher layer, before Forge
 *       scans the mods folder, and is the only place jars can actually be switched;</li>
 *   <li>everything else runs normally in the game and communicates with that half through files in
 *       {@code config/worldpack/}.</li>
 * </ul>
 *
 * <p>This class is the <em>common</em> entrypoint and runs on both sides, so it must not name a
 * client class - see {@link com.example.worldpack.client.WorldPackClient}, where that is spelled
 * out as a loading rule rather than a tidiness one. It manages nothing on a dedicated server yet;
 * the server side lives in its own classes.
 *
 * <p>A server has no client classes to load, which is why it is arranged this way.
 */
@Mod(WorldPackMod.MODID)
public class WorldPackMod {
    public static final String MODID = "worldpack";
    public static final Logger LOGGER = LogUtils.getLogger();

    /** Read once at startup: what the locator did on the way in. */
    private static LoadoutState state = new LoadoutState();

    /**
     * Jars that arrived in {@code mods/} without WorldPack and are still loaded this launch.
     *
     * <p>On a server with the agent installed this is always empty: the agent parked them before
     * the loader ever saw them. It is non-empty exactly in the two cases worth telling somebody
     * about - a client, which has no agent and cannot rename a jar it has already loaded, and a
     * server whose agent is missing.
     */
    private static List<ModJar> arrivals = List.of();

    /** @see #arrivals */
    public static List<ModJar> arrivals() {
        return arrivals;
    }

    /**
     * Forge injects the context when the constructor asks for it
     * ({@code FMLModContainer.constructMod} looks for exactly this signature, falling back to a
     * no-arg one). Taking it as a parameter avoids the deprecated {@code ModLoadingContext.get()}
     * and {@code FMLJavaModLoadingContext.get()} statics, which are marked for removal.
     */
    public WorldPackMod(FMLJavaModLoadingContext context) {
        // First, before anything connects: Windows' certificates for the whole game. See Tls.
        com.example.worldpack.core.Tls.installAsDefault();
        // The operator menu's channel, before either side branches - a channel only works where
        // both ends declare it, and this is the one place on this tree that both ends run through.
        // NetChannel names no client class, so a dedicated server can call it safely.
        //
        // The NeoForge tree does this from the two dist entrypoints instead. Not drift: there,
        // registration is an event on a ModContainer's bus, and this constructor is not given one.
        NetChannel.register();

        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            // bootServer first, and note it can throw: a plan applied too late means this JVM is
            // running the wrong mods, and registering commands on a server that is refusing to
            // start would be pointless at best.
            bootServer();
            DistExecutor.unsafeRunWhenOn(Dist.DEDICATED_SERVER, () -> WorldPackServer::init);
            return;
        }

        // The Supplier<Runnable> is the deferral, and the reason this is not a plain
        // `if (dist == CLIENT) WorldPackClient.init(context)`: naming a client-only class in the
        // body of a method a dedicated server executes is enough for the verifier to load it, and
        // the mod dies at boot. Inside a lambda the server never builds, it is never named.
        // NeoForge has no DistExecutor and uses a second @Mod class instead.
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> WorldPackClient.init(context));
    }

    /**
     * Startup that touches no client class: layout migration, reading what was applied on the way
     * in, and applying a plan that nothing else got to.
     *
     * <p>Shared by both sides, and it owns {@link #state}, which is why it lives here rather than in
     * {@code WorldPackClient}. The side-specific parts are the callers' problem, which is the whole
     * arrangement: {@code core} and {@code loader} never ask which side they are on.
     */
    public static void boot() {

        // Before anything reads or applies a plan: it renames what those files are called.
        PackConfigs.migrateLayout(gameDir());
        state = LoadoutState.read(gameDir());
        rollBackIfTheLastOneDidNotStart();
        applyPlanLateIfNeeded();
        // Jars replaced by an update that the helper process never got to remove. A jar loaded
        // again by now stays on the list for next time; a parked one goes. See Retired.
        int retired = com.example.worldpack.loader.Retired.sweep(gameDir());
        if (retired > 0) LOGGER.info("Removed {} jar(s) replaced by a newer build.", retired);
        if (!state.failures.isEmpty()) {
            LOGGER.error("Some jars could not be switched: {}", state.failures);
        }
        noticeNewJars();
        if (!state.relaunchError.isEmpty()) {
            // The switch itself worked; only starting the game again did not. Said plainly
            // because the player has just watched the game close and do nothing.
            LOGGER.warn("The last switch was applied, but the game could not start itself "
                    + "again. {}", state.relaunchError);
        }
    }

    /**
     * The dedicated server's startup, and the one place the agent's absence is noticed.
     *
     * <p>Ordered so the diagnosis survives the failure: the agent's status is logged <em>before</em>
     * the plan is applied, because the interesting case ends by refusing to start, and an operator
     * reading upward from a crash needs the reason above it rather than below.
     */
    /**
     * The agent jar's file name, fixed across releases so a start script keeps working.
     *
     * <p>Stated here so every message that tells an operator what to type says the same thing. It
     * differs per loader because the two jars are compiled for different Java versions and swapping
     * them stops the JVM before anything can explain why.
     */
    public static final String AGENT_JAR_NAME = "worldpack-agent-forge-1.20.1.jar";

    private static void bootServer() {
        com.example.worldpack.core.PackLoader.forServer(gameDir());
        com.example.worldpack.core.RemovedJars.expire(gameDir());
        com.example.worldpack.loader.ServerLoader.Note undone = com.example.worldpack.loader.ServerLoader.note(gameDir());
        if (undone != null) LOGGER.warn("The last version change was undone. {}", undone.text());
        // A compile-time constant, so this does not load the agent class - and it would be the
        // wrong question anyway. See WorldPackAgent.MARKER_PROPERTY for why this is not a check of
        // the JVM's command line: the flag being passed and the agent having run are different
        // facts, and they differ exactly when the agent jar is broken.
        boolean agentRan = System.getProperty(WorldPackAgent.MARKER_PROPERTY) != null;

        // Lay the agent jar down next to the server jar, every start.
        //
        // Safe to do unasked: the loader scans mods/, libraries/ and config/, never the game
        // directory itself, so this is a file nothing opens unless the launch command names it.
        //
        // It also keeps the agent in step with the mod, which is the price of giving that jar a
        // stable name carrying no version. Uploading it by hand was the step that went wrong twice
        // in testing, and it is the step a hosting panel's file manager makes most awkward.

        if (AgentInstaller.writeAgentJar(gameDir())) {
            LOGGER.info("Wrote {} next to the server jar.", AGENT_JAR_NAME);
        }

        // A unix_args.txt that is only a copy of the loader's own generated launch file is not
        // anybody's launch command - it is what a hosting panel's install script leaves behind.
        // Adding our line to it is the same one-line change the confirmation step describes, made
        // to a file whose exact contents were just read, so it is not worth asking about. Asking
        // meant the answer was "edit this file by hand", on the platform where that is hardest.
        if (AgentInstaller.adoptIfOnlyACopy(gameDir())) {
            LOGGER.info("This server already had a {}, and it was only a copy of the loader's own "
                    + "launch file, so WorldPack added the agent line to it. Restart once and pack "
                    + "switches take one restart instead of two. To undo: delete that file.",
                    AgentInstaller.ARGFILE);
        }

        // The launch file we wrote pins the loader's version into every library path, so a loader
        // update leaves it naming jars that are gone. Re-copy it while the server is up and able to.
        if (AgentInstaller.refreshIfStale(gameDir())) {
            LOGGER.warn("The loader's launch arguments changed, so WorldPack updated the {} it "
                    + "wrote to match. If a future update stops the server starting, delete that "
                    + "file - the server goes back to however it started before.",
                    AgentInstaller.ARGFILE);
        }

        if (agentRan) {
            LOGGER.info("WorldPack agent is active - pack switches take one restart.");
            warnIfAgentIsStale();
        } else {
            // Deliberately several lines and deliberately WARN. This is the difference between one
            // restart and two, it is invisible until the first switch, and by then the operator is
            // watching a server that came back with the wrong mods and no idea why.
            LOGGER.warn("WorldPack agent is NOT installed. Pack switches will still work, but each "
                    + "one will need TWO restarts instead of one.");
            LOGGER.warn("The jar is already there - only the startup command needs the flag:");
            LOGGER.warn("    -javaagent:" + AGENT_JAR_NAME);
            LOGGER.warn("Run /worldpack agent from the console and it will tell you exactly where "
                    + "to put that, for this server.");
        }

        boot();

        if (state.restartPending) {
            // The renames happened, but this JVM already scanned mods/ - so the disk holds the new
            // pack and the running server holds the old one.
            //
            // On the client that is a screen saying "restart once more". A server has nobody
            // watching, and carrying on would let players into a world with the wrong mods, which
            // is how a save loses the content of a mod that is no longer loaded. Refusing is the
            // safe direction, and it cannot loop: the plan was consumed before this point, so the
            // next start finds nothing to apply.
            LOGGER.error("The pack was switched on disk, but this server had already loaded the old "
                    + "mods. Starting now would run the wrong mod set. Stopping instead - start the "
                    + "server again and it will come up correctly.");
            throw new IllegalStateException("WorldPack: mods were switched after this server had "
                    + "already loaded them. Start the server again. (Installing the WorldPack agent "
                    + "makes this a single restart - see the warning above.)");
        }
    }

    /**
     * Notices jars that appeared in {@code mods/} on their own, then records what is on disk.
     *
     * <p>Two different things, and the order between them is the feature. {@link NewJars#remember}
     * is what makes a jar stop being new, so it has to run <em>after</em> anything that wanted to
     * react - run it first and nothing is ever new, which is a bug that looks exactly like the
     * feature working.
     *
     * <p>It runs on both sides and on every start, including the ones where it finds nothing, so
     * that the ledger tracks a pack switch and a mod update without anybody thinking about it.
     */
    private static void noticeNewJars() {
        Path gameDir = gameDir();
        boolean park = ServerSettings.load(gameDir).parkNewJars;
        List<ModJar> jars = ModFolderScanner.scan(gameDir);

        // Jars the agent tried to park, and stopped trying to park because the start after it
        // never came up. Said once, here, because the console line that went with it was printed
        // before the log existed and is long gone from a panel that only keeps the last boot.
        List<String> kept = NewJars.keptAfterFailure(gameDir);
        if (!kept.isEmpty()) {
            LOGGER.warn("{} jar(s) were disabled as unrecognised and the start after that never "
                    + "came up, so they have been put back and accepted: {}", kept.size(), kept);
            LOGGER.warn("They will not be disabled again. If they are not wanted here, remove them "
                    + "from mods/ - and if this server still will not start, the cause is "
                    + "something else.");
        }

        // What the agent already dealt with, before the loader had a chance to load it. Reported
        // here because the agent has no way to talk to anyone: it runs before the log exists.
        List<String> parked = NewJars.parked(gameDir);
        if (!parked.isEmpty()) {
            // A standing list, not a report about this start. JarLedger keeps the note until
            // somebody acts on it, and writes it only when something is actually parked - so
            // saying "disabled before this start" repeated one old event on every boot until
            // /worldpack adopt was run, which reads as WorldPack parking the same jar forever.
            // The agent prints its own line, on the console, when it parks something for real.
            LOGGER.warn("{} jar(s) in mods/ are disabled because WorldPack did not recognise them "
                    + "when they appeared: {}", parked.size(), parked);
            LOGGER.warn("This is a standing note, not something that happened just now - it "
                    + "repeats every start until it is dealt with. Nothing was deleted; they are "
                    + "renamed to .jar.disabled. Run '/worldpack adopt' to accept them, then "
                    + "restart.");
        }

        // Still enabled and still unaccounted for. On a server that means the agent is not
        // installed; on a client it is the normal case, because a jar the game has already opened
        // cannot be renamed while it is running.
        arrivals = park ? NewJars.unknown(gameDir, jars) : List.of();
        if (!arrivals.isEmpty()) {
            LOGGER.warn("{} jar(s) in mods/ are new to WorldPack and are loaded this launch: {}",
                    arrivals.size(),
                    arrivals.stream().map(ModJar::fileName).toList());
        }

        NewJars.remember(gameDir, park, jars);

        // What this pack comes to, for the agent to hold the next start to. Last, because it is a
        // statement about the folder as it now is, and everything above may have changed it.
        for (com.example.worldpack.core.LoadoutProfile profile
                : com.example.worldpack.core.Storage.loadProfiles(gameDir)) {
            if (!state.rolledBackTo.isEmpty() || !profile.name.equals(state.appliedProfile)) continue;
            com.example.worldpack.core.LoadoutApplier.recordWanted(gameDir, profile, jars);
            break;
        }
    }

    /**
     * Puts the previous mod set back when the launch before this one never got up.
     *
     * <p>First thing after the state is read and before anything else looks at {@code mods/}. The
     * whole test is a number in a file: a snapshot at {@code attempts 1} was armed by a switch,
     * read by the launch that switch produced, and never deleted — so that launch loaded WorldPack
     * and then died before reaching a main menu or a started server. See {@link Rollback} for why
     * counting beats trying to detect a crash.
     *
     * <p>This launch is not saved by it. Forge scanned {@code mods/} before any of this ran, so the
     * jars going back now take effect on the launch after — which is stated plainly rather than
     * hidden, because a player who has just seen two crashes needs to know the third start is the
     * one that works.
     */
    private static void rollBackIfTheLastOneDidNotStart() {
        Path gameDir = gameDir();
        Rollback.Snapshot snapshot = Rollback.readAndCount(gameDir);
        if (!Rollback.failedToStart(snapshot)) return;

        LOGGER.error("The last launch did not get as far as starting, so WorldPack is putting the "
                + "mods back to how they were before the switch to '{}'.", state.appliedProfile);

        List<String> failures = Rollback.restore(gameDir, snapshot);
        // Only where a server.properties exists. Rollback.arm records ServerProperties.levelName,
        // which answers "world" on a client too - and writing it there failed, which counted as
        // the rollback failing and blocked the rejoin that should have followed it.
        if (!snapshot.level().isBlank()
                && Files.isRegularFile(gameDir.resolve(ServerProperties.FILE))) {
            // Only meaningful on a dedicated server, and worth doing there: leaving level-name
            // pointing at the new pack's world while the old pack's mods come back is how a world
            // gets loaded by mods that did not make it.
            String problem = ServerProperties.write(gameDir, ServerProperties.LEVEL_NAME,
                    snapshot.level());
            if (problem != null) failures.add(ServerProperties.FILE + " (" + problem + ")");
        }

        // The agent holds mods/ to what was last written down for it, and that is the pack that has
        // just failed: left there, the next start would switch it on again.
        var wanted = com.example.worldpack.loader.WantedJars.read(gameDir);
        if (wanted != null) {
            com.example.worldpack.loader.WantedJars.write(gameDir, snapshot.profile(), snapshot.jars());
        }

        state.rolledBackTo = snapshot.profile();
        state.failures.addAll(failures);
        if (failures.isEmpty()) {
            LOGGER.error("Done. Start once more and you will be back on '{}'.",
                    snapshot.profile().isBlank() ? "the set you had before" : snapshot.profile());
        } else {
            LOGGER.error("Some of it could not be undone: {}", failures);
        }
    }

    /**
     * Applies a plan the helper process never got to.
     *
     * <p>Normally {@link PlanRunner} does the renames just after the game exits, and this finds
     * nothing to do. It fires when the helper could not be started or was killed.
     *
     * <h2>Two kinds of leftover plan, and only one of them costs a restart</h2>
     *
     * <p><b>A pack switch</b> is the loud case. Forge has already scanned {@code mods/} by now, so
     * the jars end up correct on disk while <em>this</em> launch is still running the old set.
     * {@link LoadoutState#restartPending} carries that fact to the UI so it asks for another
     * restart instead of opening a world with the wrong mods.
     *
     * <p><b>Housekeeping</b> is the quiet one, and used not to be. {@link LoadoutApplier#parkOnExit}
     * writes a plan with no pack name that only switches jars <em>off</em> - the tidy-up for jars
     * that turned up in {@code mods/} on their own. Its helper is spawned from a shutdown hook, a
     * moment when the JVM is going away and a launcher may take the whole process tree with it, so
     * it is the spawn most likely to be lost - and losing it used to produce "restart once more"
     * for a job that was already done by the time the message was printed. Applying it late is the
     * <em>normal</em> outcome for a park, not a failure: parking only ever promised that the jars
     * would be off from a later launch, and after this runs they are.
     *
     * <p>The distinction also keeps {@link LoadoutState#appliedProfile} honest. A park plan carries
     * an empty pack name, so recording it as the applied profile said "no pack is on" - which the
     * pack list believed, and which the rollback snapshot would then have been armed against.
     */
    private static void applyPlanLateIfNeeded() {
        Path gameDir = gameDir();
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan == null) return;
        if (plan.isEmpty()) {
            // A restart-only plan (LoadoutApplier.restartOnly, or a join fix with nothing to
            // rename) whose helper never ran. Nothing to apply, but the server or world it was
            // carrying is still wanted - and left on disk it would be carried into a later switch.
            if (!plan.server.isBlank()) state.pendingServer = plan.server;
            else if (!plan.world.isBlank()) state.pendingWorld = plan.world;
            PendingPlan.delete(gameDir, PendingPlan.PLAN_FILE);
            return;
        }

        // No pack, no configs, no world, and nothing being switched on: a tidy-up and not a switch.
        boolean housekeeping = plan.profile.isBlank()
                && plan.configs.isEmpty()
                && plan.level.isBlank()
                && !plan.actions.containsValue(Boolean.TRUE);

        if (housekeeping) {
            List<String> failures = plan.execute(gameDir);
            PendingPlan.delete(gameDir, PendingPlan.PLAN_FILE);
            state.failures.addAll(failures);
            if (failures.isEmpty()) {
                LOGGER.info("Tidied up {} jar(s) that arrived in mods/ on their own. They are off "
                        + "from the next launch; nothing else needs doing.", plan.actions.size());
            } else {
                LOGGER.error("Some jars could not be switched off: {}", failures);
            }
            return;
        }

        LOGGER.warn("A pending plan for profile '{}' was still on disk, so the helper process did "
                + "not run. Applying its {} rename(s) now.", plan.profile, plan.actions.size());

        List<String> failures = plan.execute(gameDir);
        PendingPlan.delete(gameDir, PendingPlan.PLAN_FILE);

        state.appliedProfile = plan.profile;
        state.failures.addAll(failures);
        // The world is deliberately NOT re-opened: this launch is running the mods the switch was
        // meant to replace.
        state.restartPending = failures.isEmpty();
        // Kept for the restart, not used now: the server or world this switch was for is still the
        // point of it, and the restart button carries it over (LoadoutApplier.restartOnly).
        state.restartServer = plan.server;
        state.restartWorld = plan.world;

        if (failures.isEmpty()) {
            LOGGER.warn("Renames done, but Forge already scanned mods/ this launch - restart once "
                    + "more for profile '{}' to take effect.", plan.profile);
        } else {
            LOGGER.error("Some jars could not be renamed: {}", failures);
        }
    }

    public static Path gameDir() {
        return FMLPaths.GAMEDIR.get();
    }

    public static LoadoutState state() {
        return state;
    }

    /**
     * Warns when the agent jar is from a different release than the mod.
     *
     * <p>The cost of the agent jar having a stable file name — which it needs, because that name is
     * typed into a start script the mod cannot edit — is that updating the mod does not update the
     * agent, and nothing about a stale one looks wrong. It keeps working, right up until the two
     * disagree about the plan file, at which point a switch quietly does nothing.
     *
     * <p>Only a warning. The versions differing is not proof of a problem, and refusing to start a
     * server over a mismatch that is usually harmless would be a worse bug than the one it guards.
     */
    /** What a dev run reports, where the mod loads from a classes directory with no manifest. */
    public static final String DEV_VERSION = "dev";

    /**
     * This build's version, for comparing against another copy of WorldPack.
     *
     * <p>Same idiom as the agent's own: read the manifest, fall back rather than throw. The fallback
     * matters more than it looks - in a dev run <b>both</b> ends report {@code dev} and therefore
     * match, which is what makes the rich client UI testable from a development client at all.
     */
    public static String version() {
        try {
            String v = WorldPackMod.class.getPackage().getImplementationVersion();
            return v == null || v.isBlank() ? DEV_VERSION : v;
        } catch (Throwable t) {
            return DEV_VERSION;
        }
    }

    private static void warnIfAgentIsStale() {
        String agentVersion = System.getProperty(WorldPackAgent.MARKER_PROPERTY);
        String modVersion = WorldPackMod.class.getPackage().getImplementationVersion();
        // Both are absent in a dev run, where the mod loads from a classes directory with no
        // manifest. Nothing to compare, and nothing worth saying about it.
        if (modVersion == null || agentVersion == null
                || WorldPackAgent.UNKNOWN_VERSION.equals(agentVersion)
                || modVersion.equals(agentVersion)) {
            return;
        }
        LOGGER.warn("The WorldPack agent jar is version {}, but this mod is {}. Replace {} next to "
                        + "the server jar with the one from this release - the file name does not "
                        + "change, so the start command needs no edit.",
                agentVersion, modVersion, AGENT_JAR_NAME);
    }
}
