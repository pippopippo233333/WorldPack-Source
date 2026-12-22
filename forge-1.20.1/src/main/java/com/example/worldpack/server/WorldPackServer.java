package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.CoreConfig;
import com.example.worldpack.core.Rollback;
import com.example.worldpack.core.ServerSettings;
import com.example.worldpack.net.WorldPackNet;
import com.example.worldpack.server.menu.MenuGuard;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.server.ServerLifecycleHooks;

/**
 * Everything WorldPack does that only a dedicated server does.
 *
 * <p>The mirror image of {@code client.WorldPackClient}, and it exists for the same reason: the side
 * is decided by a class boundary rather than by a branch, so neither half can be dragged onto the
 * other by the verifier. Nothing here is client-only, so it is less dangerous than its twin — but
 * keeping the shape symmetrical is what stops the next person adding a server import to the common
 * entrypoint because "it is harmless".
 *
 * <p>On Forge the boundary is the call site: {@code @Mod} has no {@code dist()} here, so
 * {@code WorldPackMod} reaches this through {@code DistExecutor.unsafeRunWhenOn}. NeoForge 1.21.1
 * has no {@code DistExecutor} and uses a second {@code @Mod(dist = Dist.DEDICATED_SERVER)} class
 * instead — one of the documented platform differences.
 *
 * <p>Commands are registered <b>only here</b>, so they do not appear in singleplayer. On a client
 * the whole feature set is the GUI, and a second, worse way to do the same thing — one that cannot
 * show a mod list or a dependency warning — would be a trap rather than a convenience.
 */
public final class WorldPackServer {

    private WorldPackServer() {
    }

    /** Called only through {@code DistExecutor.unsafeRunWhenOn(Dist.DEDICATED_SERVER, ...)}. */
    public static void init() {
        // Core must be told what it may not park, before any command can reach it. autoRelaunch
        // is always false here: restarting is the supervisor's job, and doing it ourselves would
        // take the server out from under whatever is watching it.
        CoreConfig.install(() -> ServerSettings.load(WorldPackMod.gameDir()).protectedMods,
                java.util.List::of, () -> false);
        // A server has no saves/ folder: its one world sits in the server root under the name
        // server.properties gives it. Told, never guessed - core is not allowed to know which side
        // it is running on.
        CoreConfig.installWorldFolder((gameDir, levelId) -> gameDir.resolve(levelId));
        MinecraftForge.EVENT_BUS.register(new WorldPackServer.Events());
    }

    public static final class Events {
        /**
         * The server is up, so the mod set it came up with is a mod set that works.
         *
         * <p>{@code Rollback} arms a snapshot before every switch and counts it at the next start;
         * something has to say "that start succeeded" or the snapshot is restored forever after.
         * On the client that sentence is the title screen. A server had nobody to say it at all -
         * {@code Rollback.proved} was called from {@code client.ClientEvents} and nowhere else - so
         * a snapshot armed by a switch was counted once and never cleared, and the start after that
         * put the old jars back. Every pack switch on a server undid itself two starts later,
         * whether or not anything had gone wrong, and the log blamed a launch that never failed.
         *
         * <p>This event is the server's title screen: the world is loaded, commands are registered
         * and the port is open. Anything that would have stopped the switch has already stopped it.
         */
        @SubscribeEvent
        public void onServerStarted(ServerStartedEvent event) {
            Rollback.proved(WorldPackMod.gameDir());
            com.example.worldpack.loader.ServerLoader.proved(WorldPackMod.gameDir());
            GracefulClose.install(event.getServer());
        }

        /**
         * Fires on every {@code /reload} as well as at startup, so this must stay cheap and must not
         * accumulate state — it re-registers the same tree onto a fresh dispatcher each time.
         */
        @SubscribeEvent
        public void onRegisterCommands(RegisterCommandsEvent event) {
            WorldPackCommands.register(event.getDispatcher());
        }

        /**
         * Shuts a WorldPack menu whose viewer has just stopped being allowed one.
         *
         * <p>The work, and the argument for doing it on a timer rather than on an event, is in
         * {@link MenuGuard}. This is the twenty-line-a-second half of it: the sweep itself runs on
         * one tick in twenty and walks only the players who have a menu open, which on almost every
         * tick of almost every server is none of them.
         */
        @SubscribeEvent
        public void onServerTick(TickEvent.ServerTickEvent event) {
            // END only. The phase pair fires twice a tick and this needs to happen once; the end of
            // one is also the point at which anything a command did this tick has already happened.
            if (event.phase != TickEvent.Phase.END) return;
            MenuGuard.tick(ServerLifecycleHooks.getCurrentServer());
            com.example.worldpack.server.ui.ServerTasks.tick(ServerLifecycleHooks.getCurrentServer());
        }

        /**
         * Forgets which WorldPack a player was running.
         *
         * <p>Small, and worth doing: the table is keyed by UUID and a long-lived server would
         * otherwise accumulate a row for every player who ever joined.
         */
        @SubscribeEvent
        public void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
            WorldPackNet.forget(event.getEntity().getUUID());
            // A half-finished transfer is a file handle's worth of state per player. Dropped with
            // the connection, so a server nobody is downloading from is holding nothing.
            PackShareServer.forget(event.getEntity().getUUID());
        }
    }
}
