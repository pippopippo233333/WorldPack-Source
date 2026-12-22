package com.example.worldpack.server.menu;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;

import java.util.function.Predicate;

/**
 * A chest that is a menu rather than a container.
 *
 * <h2>Why a chest, and not a screen of our own</h2>
 *
 * <p><b>The player has no WorldPack installed.</b> That is the whole constraint, and it rules out
 * every obvious approach: a custom {@code MenuType} would arrive at a vanilla client as an unknown
 * id, a custom screen needs client code to draw it, and a custom packet needs client code to read
 * it. Anything we invent, they cannot see.
 *
 * <p>What a vanilla client already knows how to draw is a chest. So the menu <em>is</em> a chest:
 * the client renders {@code GENERIC_9x3}..{@code GENERIC_9x6} exactly as it would a real one, and
 * every bit of WorldPack lives on this side of the wire — the items, their names, and what a click
 * on one means. The client believes it is looking at a box of items. It is looking at a UI.
 *
 * <p>This is also why the operator GUI could not have come before the commands. Everything here is
 * a second way to invoke logic that already exists and is already tested from a console.
 *
 * <h2>Nothing may be taken, moved, or inserted</h2>
 *
 * <p>The items are labels. They are not real, the container backing them is thrown away when the
 * menu closes, and a player who managed to pull one out would be holding an item that vanishes -
 * or worse, put one of their own <em>in</em> and lose it. So {@link #clicked} never calls
 * {@code super}, and {@link #quickMoveStack} always returns nothing.
 *
 * <p>Refusing a click is not enough on its own. The client has already predicted the result of the
 * click it sent and drawn it, so a server that silently declines leaves a ghost item on screen.
 * Every click therefore ends in {@link #sendAllDataToRemote()}, which is the server saying "here is
 * what is actually in the box" and costs one small packet per click.
 */
public class WorldPackMenu extends ChestMenu {

    /** Fills a freshly built menu. Runs on the server thread, with the viewer in hand. */
    @FunctionalInterface
    public interface Populator {
        void populate(WorldPackMenu menu, ServerPlayer viewer);
    }

    /**
     * What a slot does when clicked.
     *
     * <p>Takes the mouse button, because a chest has nine columns and no room for a second control
     * next to every row. Left and right click on the same item is the only way to offer two actions
     * per pack without halving how many fit on a page, and it is what players already expect from
     * every other server menu they have used.
     */
    @FunctionalInterface
    public interface Action {
        void run(ServerPlayer viewer, boolean rightClick);
    }

    private final SimpleContainer contents;

    /**
     * What each slot does when clicked, by slot index; null means "nothing, it is a label".
     *
     * <p>Indexed by slot rather than held on the item because the item is a lie the client is
     * shown. Anything the client could echo back to us cannot be trusted to decide what happens.
     */
    private final Action[] actions;

    /**
     * Re-checked before every click, never only when the menu was opened.
     *
     * <p>A menu can sit open for an hour. The player who opened it may have been de-opped, or the
     * access mode changed to {@code console_only}, at any point in it — and the open screen would
     * still be showing them buttons.
     */
    private Predicate<ServerPlayer> guard = viewer -> true;

    private WorldPackMenu(int containerId, Inventory playerInventory, int rows) {
        super(menuTypeFor(rows), containerId, playerInventory, new SimpleContainer(rows * 9), rows);
        this.contents = (SimpleContainer) getContainer();
        this.actions = new Action[rows * 9];
    }

    /**
     * Opens a menu for one player.
     *
     * <p>The populator runs inside the menu's construction rather than before it, because the menu
     * does not exist until the player's screen is being opened and the contents have to be there by
     * then. Re-calling this is also how navigation works: opening a second menu replaces the first,
     * which keeps pages stateless — every page is rebuilt from disk when it is shown, so a menu
     * left open across a settings change cannot show a stale answer.
     */
    public static void open(ServerPlayer player, Component title, int rows,
                            Predicate<ServerPlayer> guard, Populator populator) {
        if (rows < 1 || rows > 6) throw new IllegalArgumentException("rows must be 1..6: " + rows);
        player.openMenu(new SimpleMenuProvider((id, inventory, viewer) -> {
            WorldPackMenu menu = new WorldPackMenu(id, inventory, rows);
            menu.guard = guard;
            populator.populate(menu, (ServerPlayer) viewer);
            return menu;
        }, title));
    }

    /** A label: something to look at, with nothing behind it. */
    public void label(int slot, ItemStack icon) {
        button(slot, icon, null);
    }

    /** A label with an action. A null action makes it a label, so callers can disable one inline. */
    public void button(int slot, ItemStack icon, Action action) {
        if (slot < 0 || slot >= actions.length) return;
        contents.setItem(slot, icon);
        actions[slot] = action;
    }

    public int size() {
        return actions.length;
    }

    @Override
    public void clicked(int slotId, int button, ClickType clickType, Player player) {
        // Deliberately never calls super, for any click type. The interesting ones are not the
        // ordinary left click: QUICK_MOVE, SWAP, THROW and QUICK_CRAFT all move items too, and a
        // menu that handled the obvious click and forwarded the rest would be a menu that can be
        // emptied by shift-clicking it.
        if (!(player instanceof ServerPlayer viewer)) return;

        if (slotId >= 0 && slotId < actions.length) {
            Action action = actions[slotId];
            if (action != null) {
                if (guard.test(viewer)) {
                    // Only the plain right click counts as one. Every other click type - shift,
                    // middle, number keys, drop - falls through as an ordinary activation, so
                    // an unfamiliar click never does the less obvious of the two things.
                    action.run(viewer, button == 1 && clickType == ClickType.PICKUP);
                } else {
                    // Close rather than ignore. A screen full of buttons that silently do
                    // nothing is the worst of the three options; being told is the point.
                    viewer.closeContainer();
                    viewer.sendSystemMessage(Component.literal(
                            "You are no longer allowed to use WorldPack on this server."));
                }
            }
        }

        // Correct the client's prediction, on WHICHEVER menu it is now looking at.
        //
        // Not `this`. Most actions here open the next page, and opening a menu replaces the
        // player's current one - so a resync sent from this object carries a containerId the
        // client has already discarded, and it ignores the packet. That left the clicked item
        // stuck to the cursor: the server had never moved anything, and the client was never told.
        AbstractContainerMenu open = viewer.containerMenu;
        open.setCarried(ItemStack.EMPTY);
        open.sendAllDataToRemote();
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        // Shift-click. Vanilla's implementation moves a stack between the chest and the player's
        // inventory, in both directions - which here would mean handing out fake items, or eating
        // real ones. There is nothing to move.
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        // The container is ours and in memory; there is no block to walk away from.
        return true;
    }

    private static MenuType<ChestMenu> menuTypeFor(int rows) {
        return switch (rows) {
            case 1 -> MenuType.GENERIC_9x1;
            case 2 -> MenuType.GENERIC_9x2;
            case 3 -> MenuType.GENERIC_9x3;
            case 4 -> MenuType.GENERIC_9x4;
            case 5 -> MenuType.GENERIC_9x5;
            default -> MenuType.GENERIC_9x6;
        };
    }
}
