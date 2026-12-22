package com.example.worldpack.agent;

import com.example.worldpack.loader.JarLedger;
import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.loader.ServerLoader;
import com.example.worldpack.loader.WantedJars;

import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Applies a pending plan on a server, before the loader has looked at {@code mods/}.
 *
 * <p>This is the server's answer to a question the client answers with a second process. On the
 * client, {@code PlanRunner} waits for the game's PID to die and then renames jars, because nothing
 * else is trying to start the game again. A server is different in the one way that matters: it
 * runs under a supervisor — {@code start.sh}, systemd, Docker, a hosting panel — which is *also*
 * trying to start it. A detached helper there would:
 *
 * <ul>
 *   <li>detach the server from that supervisor, so the panel reads "offline" and the console loses
 *       stdin, taking every command an operator has with it;</li>
 *   <li>collide with a restart-on-exit wrapper, giving two servers on one port;</li>
 *   <li><b>race</b> that wrapper, which may bring the server back up while the renames are still
 *       running. A half-applied rename set is the worst outcome this mod has.</li>
 * </ul>
 *
 * <p>A {@code premain} agent removes the race rather than narrowing it. It runs before
 * BootstrapLauncher, so before {@code mods/} is scanned or a single jar is held open, and it does so
 * <em>in the JVM that is about to use the result</em>. There is no second process to lose track of
 * and nothing to synchronise with.
 *
 * <p>Installed with a JVM flag, which on a Forge or NeoForge server is a line in
 * {@code user_jvm_args.txt} rather than anything a hosting panel has to expose:
 *
 * <pre>-javaagent:worldpack-agent.jar</pre>
 *
 * <p>An optional argument overrides the game directory, for a launcher that starts the server from
 * somewhere else: {@code -javaagent:worldpack-agent.jar=/srv/minecraft}.
 *
 * <h2>Rules this class lives by</h2>
 *
 * <ul>
 *   <li><b>It must never throw.</b> An exception out of {@code premain} aborts the JVM before
 *       anything can report why, so an operator would see a server that will not start and no
 *       reason anywhere. Every path here is wrapped, and a failure degrades to "the switch did not
 *       happen", which the mod then detects and explains from inside the game.</li>
 *   <li><b>No logging framework.</b> SLF4J, Log4j and the whole classpath do not exist yet;
 *       touching them here would either fail or, worse, initialise logging early and wrongly.
 *       {@link System#out} is all there is.</li>
 *   <li><b>No Minecraft and no loader classes</b>, the same rule
 *       {@link com.example.worldpack.loader} lives by, and for a stricter reason: this runs before
 *       even the loader exists.</li>
 * </ul>
 */
public final class WorldPackAgent {

    /**
     * Set so the mod can tell, from inside the same JVM, that the agent is installed.
     *
     * <p>Reading the JVM's own command line would be the obvious check and is the wrong one: it is
     * not always readable, it is easy to spoof with a similarly-named flag, and it says the flag was
     * <em>passed</em> rather than that the agent actually <em>ran</em>. Those differ exactly when it
     * matters — a broken or unreadable agent jar.
     *
     * <p>The value is this jar's version, or {@value #UNKNOWN_VERSION} when the manifest could not
     * be read. The mod compares it against its own, because the agent jar's name carries no version
     * — that is what makes it safe to name in a start script, and also what makes it easy to leave
     * a year-old one sitting next to a freshly updated mod.
     */
    public static final String MARKER_PROPERTY = "worldpack.agent";

    /** The marker value meaning "the agent ran, but it could not tell you which one". */
    public static final String UNKNOWN_VERSION = "1";

    private static final String PREFIX = "[WorldPack agent] ";

    private WorldPackAgent() {
    }

    /**
     * The JVM entry point, named by {@code Premain-Class} in the agent jar's manifest.
     *
     * @param agentArgs the text after {@code =} in the flag, or null; a game directory if given
     * @param inst      unused. This agent transforms nothing — it only moves files. The parameter
     *                  exists because it is the signature the JVM looks for first
     */
    public static void premain(String agentArgs, Instrumentation inst) {
        // Set before any work, and never in a finally: the property means "the agent ran", which
        // stays true even if the plan failed, and that is what the mod needs to know to tell a
        // missing agent apart from a failed switch.
        System.setProperty(MARKER_PROPERTY, version());

        try {
            run(agentArgs);
        } catch (Throwable t) {
            // Deliberately Throwable. A NoClassDefFoundError from a mangled agent jar is far more
            // likely here than an ordinary exception, and letting either escape kills the server
            // with no explanation attached to it.
            System.out.println(PREFIX + "failed, so no jars were switched: " + t);
        }
    }


    /**
     * This jar's version from its manifest, or {@link #UNKNOWN_VERSION}.
     *
     * <p>Read rather than compiled in, so that a jar built by hand or repacked cannot claim a
     * version it is not. Wrapped in a catch for the same reason everything here is: the mod's whole
     * startup story depends on this class not throwing, and an unknown version is a far better
     * outcome than a dead server.
     */
    private static String version() {
        try {
            String v = WorldPackAgent.class.getPackage().getImplementationVersion();
            return v == null || v.isBlank() ? UNKNOWN_VERSION : v;
        } catch (Throwable t) {
            return UNKNOWN_VERSION;
        }
    }

    /** Same signature the JVM falls back to, so a stripped manifest still works. */
    public static void premain(String agentArgs) {
        premain(agentArgs, null);
    }

    private static void run(String agentArgs) {
        Path gameDir = gameDir(agentArgs);

        // Before the plan: a start on the wrong loader version must not switch any mods, and one
        // that failed twice puts the old ones back instead. See ServerLoader.
        try {
            if (ServerLoader.beforeStart(gameDir, line -> System.out.println(PREFIX + line))) {
                System.out.println(PREFIX + "stopping this start, because it is on the version that did not work. "
                        + "Start the server again.");
                System.out.flush();
                // Not System.exit: nothing has started that would want to be told.
                Runtime.getRuntime().halt(1);
            }
        } catch (java.io.IOException | RuntimeException e) {
            System.out.println(PREFIX + "could not check the loader version: " + e);
        }

        // What the plan turned on, carried into the next step. After the plan and never before:
        // the plan's whole job is to rename jars, so asking "what is enabled and unaccounted for"
        // beforehand would be asking about a directory that is one rename away from being wrong -
        // and asking afterwards without this would call the plan's own work an intrusion.
        java.util.Set<String> justEnabled = applyPlan(gameDir);
        if (justEnabled.isEmpty()) justEnabled = holdToPack(gameDir);
        holdProperties(gameDir);
        parkNewJars(gameDir, justEnabled);
    }

    /**
     * Puts the pack's own server.properties settings back. Every start, not only after a switch:
     * the running server rewrites that file as it stops, so an operator changing the live pack's
     * difficulty can only have it land here, before the server reads the file again.
     */
    private static void holdProperties(Path gameDir) {
        WantedJars.Wanted wanted = WantedJars.read(gameDir);
        if (wanted == null || wanted.properties().isEmpty()) return;
        java.util.Map<String, String> before = new java.util.LinkedHashMap<>();
        for (String key : wanted.properties().keySet()) {
            before.put(key, com.example.worldpack.core.ServerProperties.read(gameDir, key, null));
        }
        List<String> failed = com.example.worldpack.core.ServerProperties.applyAll(gameDir, wanted.properties());
        wanted.properties().forEach((key, value) -> {
            if (!value.trim().equals(before.get(key)) && failed.stream().noneMatch(f -> f.startsWith(key + " "))) {
                System.out.println(PREFIX + "pack '" + wanted.profile() + "' sets " + key + "=" + value.trim());
            }
        });
        for (String f : failed) System.out.println(PREFIX + "could not set " + f);
    }

    /**
     * Puts {@code mods/} back to the pack this server is on.
     *
     * <h2>The question this answers</h2>
     *
     * <p>"The server has a pack - why is it not running that pack?" A pack switch is a one-shot
     * plan, so the answer used to be: because the plan was applied when it was written and nothing
     * has been the pack's business since. A jar dropped in by hand loads. A modpack install adds
     * three hundred and every one of them loads. Nothing was ever wrong, and nothing was ever the
     * pack either.
     *
     * <p>It also has to happen <em>here</em> rather than in the mod, and that is not a preference.
     * A mod requiring a newer loader, or a mod requiring one that is not installed, fails in FML's
     * pre-loading phase - before any mod is constructed. No mod runs, so no mod can fix it, and the
     * next start is identical. The operator is left with a server that will not boot and a pack
     * that would have booted it, and nothing to bring the two together. This is the last moment
     * anything can.
     *
     * <p>Skipped entirely when a plan was applied: a plan is a switch that has just been decided,
     * the standing set was written before it, and the newer instruction wins. The mod rewrites the
     * set at the end of that same start.
     *
     * @return the jars this turned on, so the new-jar pass does not call its own work an intrusion
     */
    private static java.util.Set<String> holdToPack(Path gameDir) {
        WantedJars.Change change = WantedJars.enforce(gameDir);
        if (!change.any()) return java.util.Set.of();

        System.out.println(PREFIX + "putting mods/ back to pack '" + change.profile() + "': "
                + change.enabled().size() + " on, " + change.disabled().size() + " off.");
        for (String name : change.enabled()) {
            System.out.println(PREFIX + "  + " + name);
        }
        for (String name : change.disabled()) {
            System.out.println(PREFIX + "  - " + name);
        }
        System.out.println(PREFIX + "nothing was deleted - what is off is renamed to .jar.disabled. "
                + "Switch packs in game to change this.");
        return change.touched();
    }

    /**
     * Disables jars that appeared in {@code mods/} without WorldPack being involved.
     *
     * <p>The case is an operator stopping the server, dropping a jar in, and starting it again.
     * Nothing WorldPack does is part of that, so nothing used to notice - and a client-only jar
     * dropped in that way is a crash at boot naming a mod nobody meant to install on a server.
     *
     * <p>This premain is the only code that runs before the loader scans the folder, so it is the
     * only place the question can still be answered by renaming rather than by crashing.
     */
    private static void parkNewJars(Path gameDir, java.util.Set<String> justEnabled) {
        // Before parking anything: did the last start, which parked something, ever come up? If it
        // did not, that is undone first and nothing is parked this time. See
        // JarLedger#unparkIfLastStartNeverCameUp - this is the only moment a server that will not
        // boot can be handed back to its operator, because it is the only code that runs first.
        List<String> restored = JarLedger.unparkIfLastStartNeverCameUp(gameDir);
        if (!restored.isEmpty()) {
            System.out.println(PREFIX + "the last start disabled " + restored.size()
                    + " jar(s) and then did not come up, so they have been put back:");
            for (String name : restored) {
                System.out.println(PREFIX + "  " + name);
            }
            System.out.println(PREFIX + "they are now accepted and will not be disabled again. "
                    + "If the server still will not boot, the cause is not WorldPack.");
            return;
        }

        List<String> parked = JarLedger.parkNewJars(gameDir, justEnabled);
        if (parked.isEmpty()) return;

        System.out.println(PREFIX + "found " + parked.size()
                + " jar(s) that were added outside WorldPack, and disabled them for this start:");
        for (String name : parked) {
            System.out.println(PREFIX + "  " + name);
        }
        System.out.println(PREFIX + "nothing was deleted - they are renamed to .jar.disabled. "
                + "Run /worldpack adopt in game to accept them, then restart.");
    }

    private static java.util.Set<String> applyPlan(Path gameDir) {
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan == null || plan.isEmpty()) {
            // Silent. This is every normal boot, and a line here would be noise in the log of a
            // server that restarts nightly.
            return java.util.Set.of();
        }

        System.out.println(PREFIX + "applying pack '" + plan.profile + "' ("
                + plan.actions.size() + " jar change(s)) before the loader starts.");

        List<String> failures = plan.execute(gameDir);
        plan.writeApplied(gameDir, failures);

        // Consumed either way, exactly as PlanRunner does it. Leaving a plan that cannot be applied
        // would retry the same impossible move on every boot forever; the failures go into
        // applied.txt instead, where the mod reads them and can say so.
        PendingPlan.delete(gameDir, PendingPlan.PLAN_FILE);

        if (failures.isEmpty()) {
            System.out.println(PREFIX + "done. This server is starting with pack '"
                    + plan.profile + "'.");
        } else {
            System.out.println(PREFIX + "some jars could not be switched: " + failures);
            System.out.println(PREFIX + "the server is starting anyway - check the pack in game.");
        }

        java.util.Set<String> enabled = new java.util.LinkedHashSet<>();
        plan.actions.forEach((jar, on) -> {
            if (on) enabled.add(jar.toLowerCase(java.util.Locale.ROOT));
        });
        return enabled;
    }

    /**
     * The server directory: the agent argument if one was given, otherwise the working directory.
     *
     * <p>{@code user.dir} is right for every normal server, where the java command is run from the
     * server folder. The override exists for the launcher that does not, and is checked rather than
     * trusted — a typo in a JVM flag would otherwise mean renaming jars in a directory nobody
     * intended.
     */
    private static Path gameDir(String agentArgs) {
        if (agentArgs != null && !agentArgs.isBlank()) {
            Path given = Paths.get(agentArgs.trim());
            if (Files.isDirectory(given)) return given;
            System.out.println(PREFIX + "ignoring '" + agentArgs.trim()
                    + "': not a directory. Using the working directory instead.");
        }
        return Paths.get(System.getProperty("user.dir", "."));
    }
}
