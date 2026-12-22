package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.PackLoader;
import com.example.worldpack.core.Rollback;
import com.example.worldpack.core.ServerLoaders;
import com.example.worldpack.core.Storage;
import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.loader.ServerLoader;
import com.example.worldpack.loader.WantedJars;
import com.example.worldpack.server.ui.ServerTasks;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.ServerSettings;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.lang.management.ManagementFactory;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Switching a server's pack, with the players on it treated as people rather than as an obstacle.
 *
 * <p>The sequence is announce, count down, write the plan, save, kick, stop — and the order of the
 * last four is the whole point:
 *
 * <ul>
 *   <li><b>The plan is written before anyone is kicked</b>, so that a plan which cannot be written
 *       aborts a switch that has not yet cost anybody anything. Kicking first and then discovering
 *       the disk is full would drop every player for nothing.</li>
 *   <li><b>The world is saved before the stop</b>, and the save is allowed to finish. Losing chunks
 *       is far worse than any inconvenience a countdown causes.</li>
 *   <li><b>The server is halted, never {@code System.exit}.</b> Halting runs the ordinary shutdown —
 *       worlds flushed and closed, player data written. Exiting skips all of it.</li>
 * </ul>
 *
 * <p>Nothing here renames a jar. The plan goes to disk and the {@code -javaagent} applies it in the
 * next JVM, before the loader has opened anything; without the agent the mod applies it late and
 * asks for one more restart. Either way the renames happen when no process holds those files, which
 * is the rule the whole mod is built on.
 *
 * <h2>Messages are literal, not translatable</h2>
 *
 * <p>Every message a server sends a player is {@link Component#literal}. A vanilla client has no
 * WorldPack language file, so {@code Component.translatable("worldpack.…")} would arrive as the raw
 * key — and the players who most need to understand a countdown are exactly the ones with nothing
 * installed. The client half still uses translation keys; this half cannot.
 */
public final class PackSwitcher {

    /**
     * One switch at a time. Two overlapping countdowns would write two plans, and the second would
     * silently replace the first — so players would be told about one pack and get the other.
     */
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private PackSwitcher() {
    }

    public static boolean inProgress() {
        return RUNNING.get();
    }

    /**
     * Begins a switch, returning as soon as the countdown is scheduled.
     *
     * @param feedback where to tell the operator what happened; the console, usually
     * @return false when the switch could not be started, and nothing has happened
     */
    public static boolean begin(MinecraftServer server, Path gameDir, LoadoutProfile pack,
                                ServerSettings settings, Consumer<Component> feedback) {
        return begin(server, gameDir, pack, settings, feedback, false);
    }

    /** @param installed whether this is the second try, after installing the pack's loader version */
    private static boolean begin(MinecraftServer server, Path gameDir, LoadoutProfile pack,
                                 ServerSettings settings, Consumer<Component> feedback, boolean installed) {
        if (!RUNNING.compareAndSet(false, true)) {
            feedback.accept(Component.literal("A pack switch is already running.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }

        // Checked before anybody is warned, let alone kicked. A pack with no world of its own would
        // otherwise inherit whatever world is loaded and be played with the wrong mod set - see
        // ServerWorlds.
        String blocked = ServerWorlds.blockSwitch(gameDir, pack);
        if (blocked != null) {
            feedback.accept(Component.literal(blocked).withStyle(ChatFormatting.RED));
            RUNNING.set(false);
            return false;
        }

        // Another loader version is installed first, while everybody plays on. Only then is the
        // switch announced, so nobody is warned about one that turns out not to be possible.
        PackLoader.Choice loader = PackLoader.choose(pack, ModFolderScanner.scan(gameDir));
        String refused = ServerLoaders.refuses(gameDir, pack, loader);
        if (refused == null && !loader.ready() && installed) {
            refused = "The version '" + pack.name + "' runs on was installed and cannot be used.";
        }
        if (refused != null || !loader.ready()) {
            RUNNING.set(false);
            if (refused != null) {
                feedback.accept(Component.literal(refused).withStyle(ChatFormatting.RED));
                return false;
            }
            return installFirst(server, gameDir, pack, settings, feedback);
        }

        int seconds = Math.max(0, settings.switchCountdownSeconds);
        // No players means nobody to warn, and a countdown would only delay the operator.
        if (server.getPlayerList().getPlayers().isEmpty()) seconds = 0;

        // ... except for this, which is not about warning anybody. A panel sees a process that
        // exits on its own as a crash, and every panel has crash-loop protection: switch twice in
        // quick succession and the second stop is not followed by a restart at all. The server
        // simply stays offline. So the stop is held back until the process has been up long enough
        // that the panel will treat the exit as an isolated one.
        //
        // The empty-server case above is exactly the one that hits it, since it removes the only
        // delay there was - and an empty server is also when an operator is most likely to be
        // trying packs back to back.
        int cooldown = Math.max(0, settings.switchCooldownSeconds);
        long upSeconds = ManagementFactory.getRuntimeMXBean().getUptime() / 1000L;
        int held = (int) Math.max(0L, cooldown - upSeconds);
        if (held > seconds) {
            // Said to the operator, not broadcast: players do not need to know about the panel, and
            // "why is this taking 78 seconds" is a question only the console will ask.
            feedback.accept(Component.literal("Holding the switch for " + held + "s: this server "
                    + "has only been up " + upSeconds + "s, and a panel that sees two exits close "
                    + "together refuses to restart the second one - Pterodactyl aborts an automatic "
                    + "restart when the last exit was under 60s ago. /worldpack cancel to stop "
                    + "waiting.").withStyle(ChatFormatting.YELLOW));
            seconds = held;
        }

        announce(server, Component.literal("Switching modpack to '" + pack.name + "'"
                + (seconds > 0 ? " in " + seconds + " seconds." : ".")
                + " The server will restart into the world '" + pack.serverWorld + "'.")
                .withStyle(ChatFormatting.YELLOW));

        final int total = seconds;
        Thread t = new Thread(() -> countdown(server, gameDir, pack, settings, total, feedback),
                "worldpack-switch");
        // Daemon: if the server dies for its own reasons mid-countdown, this must not be the thread
        // that keeps the JVM alive.
        t.setDaemon(true);
        t.start();
        return true;
    }

    /** Finds and installs the version the pack runs on, then begins again. */
    private static boolean installFirst(MinecraftServer server, Path gameDir, LoadoutProfile pack,
                                        ServerSettings settings, Consumer<Component> feedback) {
        String name = ServerLoaders.name();
        if (!ServerTasks.startInstall(name)) {
            feedback.accept(Component.literal("Something else is being installed: '" + ServerTasks.installing()
                    + "'. Switch again when it is done.").withStyle(ChatFormatting.RED));
            return false;
        }
        feedback.accept(Component.literal("'" + pack.name + "' runs on another " + name + " version. Installing "
                + "it takes about a minute; the switch starts by itself after that.").withStyle(ChatFormatting.YELLOW));
        Thread worker = new Thread(() -> {
            String problem;
            try {
                PackLoader.Choice choice = PackLoader.choose(pack, ModFolderScanner.scan(gameDir));
                if (choice.version() == null) {
                    ServerTasks.stage("finding a version its mods accept");
                    PackLoader.refreshVersions();
                    choice = PackLoader.choose(pack, ModFolderScanner.scan(gameDir));
                }
                problem = choice.problem() != null ? choice.problem()
                        : choice.version() == null ? "The list of " + name + " versions could not be downloaded."
                        : ServerLoaders.install(gameDir, choice.version(), ServerTasks::stage);
            } catch (RuntimeException e) {
                problem = "Could not install it: " + e;
            } finally {
                ServerTasks.finishInstall();
            }
            String failed = problem;
            server.execute(() -> {
                if (failed == null) {
                    begin(server, gameDir, pack, settings, feedback, true);
                } else {
                    WorldPackMod.LOGGER.warn("Not switching to '{}': {}", pack.name, failed);
                    feedback.accept(Component.literal(failed + " Nothing has changed.").withStyle(ChatFormatting.RED));
                }
            });
        }, "worldpack-loader-install");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    /**
     * Takes back a switch that waits for the next start: the plan, the loader version, and what the
     * agent was told to hold mods/ to - which on its own would still have made the switch.
     *
     * @return the pack it was for, or null when nothing was waiting
     */
    public static String cancelPending(Path gameDir) {
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan == null || plan.isEmpty()) return null;
        PendingPlan.delete(gameDir, PendingPlan.PLAN_FILE);
        Rollback.proved(gameDir);
        ServerLoader.cancel(gameDir);
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        WantedJars.Wanted wanted = WantedJars.read(gameDir);
        if (wanted != null && wanted.profile().equals(plan.profile)) {
            LoadoutProfile now = null;
            for (LoadoutProfile p : Storage.loadProfiles(gameDir)) {
                if (now == null && LoadoutApplier.matchesDisk(p, jars)) now = p;
            }
            if (now != null) LoadoutApplier.recordWanted(gameDir, now, jars);
            else PendingPlan.delete(gameDir, WantedJars.FILE);
        }
        return plan.profile;
    }

    private static void countdown(MinecraftServer server, Path gameDir, LoadoutProfile pack,
                                  ServerSettings settings, int seconds, Consumer<Component> feedback) {
        try {
            for (int left = seconds; left > 0; left--) {
                if (!server.isRunning()) {
                    // Something else stopped the server first. Leaving the plan unwritten is
                    // correct: the operator asked for a switch on a server that is now going down
                    // for another reason, and applying it silently at the next boot would be a
                    // change nobody is expecting to see.
                    WorldPackMod.LOGGER.warn("The server stopped during a pack switch, so '{}' was "
                            + "not scheduled.", pack.name);
                    return;
                }
                if (left == seconds || left <= 5 || left % 10 == 0) {
                    announce(server, Component.literal("Modpack switch to '" + pack.name + "' in "
                            + left + "s.").withStyle(ChatFormatting.YELLOW));
                }
                Thread.sleep(1000L);
            }
            // Back onto the server thread for everything that touches the world or the player list.
            server.execute(() -> finish(server, gameDir, pack, settings, feedback));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            RUNNING.set(false);
        }
    }

    private static void finish(MinecraftServer server, Path gameDir, LoadoutProfile pack,
                               ServerSettings settings, Consumer<Component> feedback) {
        try {
            List<ModJar> jars = ModFolderScanner.scan(gameDir);

            // spawnHelper=false: a server's switch is applied by the agent in the next JVM. A
            // detached helper would take the server out from under its supervisor and can race a
            // restart-on-exit wrapper - see LoadoutApplier.schedule.
            boolean scheduled = LoadoutApplier.schedule(gameDir, pack, "", pack.serverWorld, jars,
                    false, () -> {
                    });

            if (!scheduled) {
                // Nothing has been done to anyone yet, which is exactly why the plan is written
                // before the kick.
                String why = LoadoutApplier.lastRefusal;
                if (why != null) {
                    announce(server, Component.literal("Modpack switch cancelled - '" + pack.name
                            + "' cannot start on this server. Nothing has changed.")
                            .withStyle(ChatFormatting.RED));
                    feedback.accept(Component.literal(why).withStyle(ChatFormatting.RED));
                    return;
                }
                announce(server, Component.literal("Modpack switch cancelled - the plan could not "
                        + "be saved. Nothing has changed.").withStyle(ChatFormatting.RED));
                feedback.accept(Component.literal("Could not write the plan; nothing changed.")
                        .withStyle(ChatFormatting.RED));
                return;
            }

            // Kicked with a reason, before the stop, so players are told which pack and why
            // rather than reading "Server closed". Disconnecting saves each player's data on the
            // way out, and the shutdown below saves them all again anyway.
            Component bye = Component.literal("Server is switching to modpack '" + pack.name
                    + "'. Reconnect in a moment - you will need the matching mods.");
            for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers())) {
                p.connection.disconnect(bye);
            }

            if (settings.stopServerOnSwitch) {
                WorldPackMod.LOGGER.info("Pack '{}' scheduled; stopping the server so it comes back "
                        + "with it.", pack.name);
                // halt, not System.exit: this runs the ordinary shutdown, so worlds are flushed and
                // closed properly. false = do not block this thread waiting for it.
                //
                // And NOT saveEverything() first, which is what this used to do. That call happens
                // on the server thread, inside a tick, and on a large world it takes longer than
                // the watchdog's 60 seconds - at which point the watchdog declares the server
                // crashed and calls System.exit, with a Runtime.halt(1) ten seconds behind it. So
                // the "make sure the world is saved" step was the step that killed the save. It
                // happened on the first real switch on a live server.
                //
                // halt() sets running=false, and ServerWatchdog's loop is `while
                // (server.isRunning())`, so the shutdown that follows is not watched at all - which
                // is why a vanilla server may take minutes to stop without being killed. The
                // shutdown is also a strictly better save than the one removed: stopServer() saves
                // the player list, drains outstanding chunk work in a loop, calls saveAllChunks
                // with flush, and then close()s every level.
                //
                // Armed before halt() rather than after, because the thing it guards against can
                // wedge the server thread inside the shutdown itself - in which case there is no
                // "after" to arm it from. Daemon, so a clean exit kills it silently.
                ExitWatchdog.arm(settings.forceExitAfterSeconds);
                server.halt(false);
            } else {
                feedback.accept(Component.literal("Pack '" + pack.name + "' is scheduled. Restart "
                        + "the server to apply it.").withStyle(ChatFormatting.GREEN));
            }
        } finally {
            RUNNING.set(false);
        }
    }

    private static void announce(MinecraftServer server, Component message) {
        server.getPlayerList().broadcastSystemMessage(message, false);
        WorldPackMod.LOGGER.info(message.getString());
    }
}
