package com.example.worldpack.server.menu;

import com.example.worldpack.net.WorldPackNet;
import com.example.worldpack.server.ui.UiActions;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Shutting a WorldPack menu that its viewer is no longer allowed to have open.
 *
 * <h2>What was already right, and the hole in it</h2>
 *
 * <p>Nothing here guards an <em>action</em>. Both menus already do that, in the only place it
 * matters - the server, on arrival. {@code WorldPackMenu.clicked} runs its guard before it will run
 * a row's action and closes the chest when the guard says no; {@code UiActions.act} re-checks
 * permission before it reads a single field of the packet, and answers a refused click with a null
 * screen, which travels as "close the menu". A player who loses access mid-click loses the click.
 *
 * <p>Both of those fire on the <em>next</em> interaction. Somebody deopped while standing still with
 * the menu open keeps looking at it: pack names, mod lists, which world belongs to whom. They cannot
 * do anything with it, and they should not be reading it either. A permission that is only enforced
 * when somebody tries to use it is not enforced against somebody content to look.
 *
 * <p>So this sweeps, on the tick, over the only players who could be affected.
 *
 * <h2>Why a sweep and not an event</h2>
 *
 * <p>Access can be taken away three ways: {@code /deop}, an edit to {@code ops.json}, or WorldPack's
 * own {@code ServerSettings}. Only the last of those is something this mod could hook, and hooking
 * it would fix one third of the problem while looking like it fixed all of it. Asking the question
 * on a timer catches every way of losing access, including ways nobody has thought of yet.
 *
 * <p>The cost is the set it walks, which is not the player list: a player with no WorldPack menu
 * open is skipped on an {@code instanceof} or a hash lookup. On an ordinary server that set is empty
 * and this is a loop over nothing, once a second.
 */
public final class MenuGuard {

    private MenuGuard() {
    }

    /**
     * Ticks between sweeps.
     *
     * <p>A second. Fast enough that "close that menu" and the menu closing are the same moment to
     * anybody watching, and slow enough that {@code ServerSettings.load} - which reads a file - is
     * not something the server does twenty times a second for the whole of its life.
     */
    private static final int EVERY = 20;

    private static int ticks;

    /** Called once per server tick. Does nothing on nineteen out of twenty of them. */
    public static void tick(MinecraftServer server) {
        if (server == null) return;
        if (++ticks < EVERY) return;
        ticks = 0;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            boolean chest = player.containerMenu instanceof WorldPackMenu;
            boolean screen = WorldPackNet.hasMenuOpen(player);
            if (!chest && !screen) continue;
            if (UiActions.mayUse(player)) continue;

            // Both, deliberately. A player can be holding a chest menu while the client-side screen
            // is what they are really looking at - hasUi is a race with the greeting - and shutting
            // the one they are not using would leave the one they are.
            if (chest) player.closeContainer();
            if (screen) WorldPackNet.sendScreen(player, null);

            player.sendSystemMessage(Component.literal(
                    "You are no longer allowed to use WorldPack on this server."));
        }
    }
}
