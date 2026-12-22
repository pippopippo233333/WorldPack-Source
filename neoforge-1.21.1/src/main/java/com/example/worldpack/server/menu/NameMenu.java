package com.example.worldpack.server.menu;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

/**
 * A text field, on a client that has no WorldPack.
 *
 * <h2>Why an anvil</h2>
 *
 * <p>{@link WorldPackMenu} explains why the menu is a chest: a vanilla client can only draw
 * containers it already knows. That leaves one hole — a chest has nowhere to type, so naming a pack
 * had to be a command while everything else could be a click.
 *
 * <p>The anvil is the way out, because it is the one vanilla container with a **text field** in it.
 * The client renders its own rename box, and every keystroke arrives as the vanilla
 * {@code ServerboundRenameItemPacket} — a packet every client already sends. {@link #setItemName}
 * is where that lands, so WorldPack reads the typed name without a mod, a packet or a screen of its
 * own.
 *
 * <h2>Nothing real is in here</h2>
 *
 * <p>The item in the anvil is a label, exactly like every item in the chest menu, and three vanilla
 * behaviours have to be switched off or it stops being one:
 *
 * <ul>
 *   <li><b>The cost.</b> Vanilla charges levels and refuses the rename when the player cannot
 *       pay. A menu that works for one operator and not another, depending on their XP, would
 *       be absurd. Overriding {@code createResult} is enough — it is the only thing that ever
 *       writes the cost, and the field itself is private in both versions anyway.</li>
 *   <li><b>Consuming the input.</b> {@code onTake} normally destroys what was renamed. Here
 *       taking the output <em>is</em> the confirm button, and it must leave no trace.</li>
 *   <li><b>Giving the items back on close.</b> {@code ItemCombinerMenu.removed} hands the input
 *       slots to the player, which would quietly mint an item every time somebody opened this and
 *       changed their mind. The containers are emptied first, so there is nothing to hand over.</li>
 * </ul>
 */
public class NameMenu extends AnvilMenu {

    /** What to do with the typed name. Runs on the server thread, after the menu is closed. */
    @FunctionalInterface
    public interface Confirm {
        void accept(ServerPlayer viewer, String name);
    }

    private final ItemLike icon;
    private final List<Component> hint;
    private final Confirm onConfirm;
    private String typed;

    private NameMenu(int containerId, Inventory playerInventory, ContainerLevelAccess access,
                     ItemLike icon, String initial, List<Component> hint, Confirm onConfirm) {
        super(containerId, playerInventory, access);
        this.icon = icon;
        this.hint = hint;
        this.onConfirm = onConfirm;
        this.typed = initial;

        // The left slot must hold something or the client leaves the text field disabled - it only
        // enables the box once there is an item to rename.
        this.inputSlots.setItem(0, MenuIcons.icon(icon,
                Component.literal(initial.isEmpty() ? "Type a name" : initial), hint));
        refreshResult();
    }

    /**
     * Opens the anvil and calls back with whatever was typed.
     *
     * @param initial   pre-filled text, so renaming starts from the current name
     * @param onConfirm run when the player takes the output; the menu is already closed by then
     */
    public static void open(ServerPlayer player, Component title, ItemLike icon, String initial,
                            List<Component> hint, Confirm onConfirm) {
        ContainerLevelAccess access = ContainerLevelAccess.create(player.level(),
                player.blockPosition());
        player.openMenu(new SimpleMenuProvider((id, inventory, viewer) ->
                new NameMenu(id, inventory, access, icon, initial, hint, onConfirm), title));
    }

    /** Every keystroke in the client's rename box arrives here. */
    @Override
    public boolean setItemName(String name) {
        this.typed = name == null ? "" : name;
        refreshResult();
        return true;
    }

    private void refreshResult() {
        boolean ready = !typed.isBlank();
        ItemStack result = MenuIcons.icon(ready ? icon : Items.BARRIER,
                Component.literal(ready ? typed : "Type a name first"),
                ready ? List.of(Component.literal("Click to confirm.")) : hint);
        this.resultSlots.setItem(0, result);
        // No cost is set, and that is the whole of making it free: AnvilMenu.cost is a
        // DataSlot that starts at zero and is only ever written by the createResult() this
        // class replaces. The field is private in both versions, so leaving it alone is also
        // the only option available - a happier accident than it sounds.
        broadcastChanges();
    }

    @Override
    public void createResult() {
        // Vanilla would rebuild the result from the input item and work out a level cost. There is
        // no crafting here - the result is a button - so this replaces it entirely rather than
        // calling super, which would overwrite the label and reinstate the cost.
        refreshResult();
    }

    /**
     * The result slot in an {@code ItemCombinerMenu}: two inputs, then the output.
     *
     * <p>Clicking it is the confirm button, and it is the <b>only</b> click this menu acts on.
     */
    private static final int RESULT_SLOT = 2;

    @Override
    public void clicked(int slotId, int button, ClickType clickType, Player player) {
        // Never calls super, exactly like WorldPackMenu, and for a reason learned the hard way:
        // the first version let vanilla handle the click on the result slot, which moved the item
        // onto the cursor before onTake ran - and a cursor item is handed to the player when the
        // screen closes. It minted a real named book every time somebody made a pack.
        //
        // Refusing every click also means the input slots cannot be filled with a player's own
        // items, so there is nothing here that could ever be lost.
        if (!(player instanceof ServerPlayer viewer)) return;

        if (slotId == RESULT_SLOT && !typed.isBlank()) {
            String name = typed.trim();
            inputSlots.clearContent();
            resultSlots.clearContent();
            setCarried(ItemStack.EMPTY);
            viewer.closeContainer();
            onConfirm.accept(viewer, name);
            return;
        }

        AbstractContainerMenu open = viewer.containerMenu;
        open.setCarried(ItemStack.EMPTY);
        open.sendAllDataToRemote();
    }

    @Override
    protected boolean mayPickup(Player player, boolean hasStack) {
        // Nothing is ever picked up - clicked() above intercepts every click. Abstract in
        // ItemCombinerMenu, so it has to exist; false is the honest answer.
        return false;
    }

    @Override
    protected void onTake(Player player, ItemStack stack) {
        // Unreachable: taking an item is what clicked() refuses to let happen. Abstract in
        // ItemCombinerMenu, so it has to exist.
    }

    @Override
    public void removed(Player player) {
        // Emptied before super, which hands the carried stack and the input slots to the player.
        // Without this, opening the anvil and changing your mind would leave you holding the label.
        inputSlots.clearContent();
        resultSlots.clearContent();
        setCarried(ItemStack.EMPTY);
        super.removed(player);
    }

    @Override
    protected boolean isValidBlock(BlockState state) {
        // There is no anvil block. Vanilla checks the player is still standing at one; this menu
        // was opened by a command from wherever they happened to be.
        return true;
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }
}
