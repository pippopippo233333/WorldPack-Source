package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.CoreConfig;
import com.example.worldpack.core.Rollback;
import com.example.worldpack.core.ServerSettings;
import com.example.worldpack.net.NetChannel;
import com.example.worldpack.net.WorldPackNet;
import com.example.worldpack.server.menu.MenuGuard;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Everything WorldPack does that only a dedicated server does.
 *
 * <p>The mirror image of {@code client.WorldPackClient}, and it exists for the same reason: the side
 * is decided by a class boundary rather than by a branch, so neither half can be dragged onto the
 * other by the verifier. Nothing here is client-only, so it is less dangerous than its twin — but
 * keeping the shape symmetrical is what stops the next person adding a server import to the common
 * entrypoint because "it is harmless".
 *
 * <p>On NeoForge the boundary is the annotation: a mod may have several {@code @Mod} entrypoints,
 * and one restricted to {@link Dist#DEDICATED_SERVER} is not constructed on a client. Forge 1.20.1
 * has no {@code dist()} on {@code @Mod} and reaches this through {@code DistExecutor} instead.
 *
 * <p>Commands are registered <b>only here</b>, so they do not appear in singleplayer. On a client
 * the whole feature set is the GUI, and a second, worse way to do the same thing — one that cannot
 * show a mod list or a dependency warning — would be a trap rather than a convenience.
 */
@Mod(value = WorldPackMod.MODID, dist = Dist.DEDICATED_SERVER)
public class WorldPackServer {

    // A separate listener object rather than `this`. Registering `this` from a constructor publishes
    // a half-built object to the event bus - javac calls it out as [this-escape] - and the fix is
    // free here, since the listener holds no state of its own.
    public WorldPackServer(ModContainer container) {
        // Core must be told what it may not park, before any command can reach it. autoRelaunch
        // is always false here: restarting is the supervisor's job, and doing it ourselves would
        // take the server out from under whatever is watching it.
        CoreConfig.install(() -> ServerSettings.load(WorldPackMod.gameDir()).protectedMods,
                java.util.List::of, () -> false);
        // A server has no saves/ folder: its one world sits in the server root under the name
        // server.properties gives it. Told, never guessed - core is not allowed to know which side
        // it is running on.
        CoreConfig.installWorldFolder((gameDir, levelId) -> gameDir.resolve(levelId));

        // The operator-menu channel. Registered on both sides - a channel exists only if both ends
        // declare it - and marked optional there, so a client without WorldPack still joins.
        container.getEventBus().addListener(NetChannel::register);
        container.getEventBus().addListener(NetChannel::onConfiguring);

        NeoForge.EVENT_BUS.register(new Events());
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
         * whether or not anything had gone wrong, with the log blaming a launch that never failed.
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
        public void onServerTick(ServerTickEvent.Post event) {
            MenuGuard.tick(event.getServer());
            com.example.worldpack.server.ui.ServerTasks.tick(event.getServer());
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
