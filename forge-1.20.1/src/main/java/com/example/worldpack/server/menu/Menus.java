package com.example.worldpack.server.menu;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.net.WorldPackNet;
import com.example.worldpack.server.ui.UiActions;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.server.level.ServerPlayer;

/**
 * The one place that knows which of the two renderers a player has.
 *
 * <h2>Why this had to stop being inline</h2>
 *
 * <p>There are two ways to draw a {@link Screen}: as a chest full of items, or as a real screen on a
 * client that has this mod. Choosing between them was two lines inside {@code WorldPackCommands},
 * and that was enough while opening the menu was the only moment anybody chose - a click on a row
 * is answered by returning the next screen, and whatever drew the last one draws the next.
 *
 * <p>The Modrinth browser broke that. Its answer does not exist when the click is handled: it is a
 * network request, and the screen that follows arrives on a worker thread some hundreds of
 * milliseconds later, with nothing left of the click to carry the choice. So the choice has to be
 * makeable from a player alone, from any thread's callback, and it has to be the same choice the
 * click would have made - which means one copy of it, here.
 */
public final class Menus {

    private Menus() {
    }

    /** Opens WorldPack's home screen for a player, in whichever way that player can see it. */
    public static void open(ServerPlayer player) {
        String why = WorldPackNet.whyChest(player);
        if (why != null) player.sendSystemMessage(net.minecraft.network.chat.Component.literal(why)
                .withStyle(net.minecraft.ChatFormatting.YELLOW));
        show(player, UiActions.home(WorldPackMod.gameDir()));
    }

    /**
     * Draws a screen, or closes the menu when there is none.
     *
     * <p>Null means "done" to both renderers, and it is the same null: {@code UiActions} answers a
     * refused or finished action with one, and each side reads it as a close rather than as an
     * empty screen to draw.
     */
    public static void show(ServerPlayer player, Screen screen) {
        if (WorldPackNet.hasUi(player)) {
            WorldPackNet.sendScreen(player, screen == null ? null
                    : screen.withStatus(com.example.worldpack.server.ui.ServerTasks.status()));
        } else {
            ChestUi.show(player, screen);
        }
    }
}
