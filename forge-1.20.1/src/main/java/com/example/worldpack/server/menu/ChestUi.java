package com.example.worldpack.server.menu;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.server.ui.UiActions;
import com.example.worldpack.server.ui.UiModel.Colour;
import com.example.worldpack.server.ui.UiModel.Icon;
import com.example.worldpack.server.ui.UiModel.Line;
import com.example.worldpack.server.ui.UiModel.Row;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;

import java.util.ArrayList;
import java.util.List;

/**
 * The operator menu drawn as a chest, for a client with nothing installed.
 *
 * <h2>This file decides how things look, and nothing else</h2>
 *
 * <p>Every question about <em>what</em> the menu contains, what a click does, and who is allowed to
 * do it is answered in {@code server.ui} — {@code UiBuilder} builds the screen, {@code UiActions}
 * carries out the click. This turns that description into items in slots, and hands clicks back.
 *
 * <p>That split is what lets a client with WorldPack get a real screen without the two menus
 * drifting apart. There is one model, one set of rules, and two renderers; a change to what the menu
 * <em>does</em> cannot land in one UI and miss the other, because neither UI decides.
 *
 * <h2>Why a chest at all</h2>
 *
 * <p>A {@code Screen} is client code, a custom {@code MenuType} is an id a vanilla client has never
 * heard of, and a custom packet needs a mod at the other end. A <b>chest</b> is the one rich
 * interface every client already knows how to draw — including a Bedrock client through a proxy.
 * The items in it are labels, not items: see {@link WorldPackMenu}, which never lets go of one.
 *
 * <h2>Paging is this renderer's problem</h2>
 *
 * <p>The model hands over every row, because a real screen scrolls and has no pages. A chest has 45
 * usable slots, so this cuts them up. Nothing about a page is remembered anywhere: a click re-runs
 * the action, gets a freshly built screen back, and draws it from the top.
 */
public final class ChestUi {

    private static final int PER_PAGE = 45;
    private static final int SLOT_PREV = 45;
    private static final int SLOT_NEXT = 53;
    /** Where controls go, in the order the model lists them. Skips the two page arrows. */
    private static final int[] CONTROL_SLOTS = {46, 47, 48, 49, 50, 51, 52};

    /** A confirmation is a three-row chest: the detail in the middle, yes and no either side. */
    private static final int CONFIRM_DETAIL = 13;
    private static final int CONFIRM_YES = 11;
    private static final int CONFIRM_NO = 15;

    private ChestUi() {
    }

    public static void open(ServerPlayer player) {
        show(player, UiActions.home(WorldPackMod.gameDir()));
    }

    /** Draws a screen, or closes the menu when there is none — which is how an action says "done". */
    public static void show(ServerPlayer player, Screen screen) {
        if (screen == null) {
            player.closeContainer();
            return;
        }
        draw(player, screen, 0);
    }

    private static void draw(ServerPlayer player, Screen screen, int page) {
        boolean confirm = screen.kind().name().startsWith("CONFIRM");
        List<Row> rows = screen.rows();

        int pages = Math.max(1, (rows.size() + PER_PAGE - 1) / PER_PAGE);
        int current = Math.max(0, Math.min(page, pages - 1));
        int from = current * PER_PAGE;
        int to = Math.min(rows.size(), from + PER_PAGE);

        Component title = Component.literal(screen.title()
                + (!confirm && pages > 1 ? "  (" + (current + 1) + "/" + pages + ")" : ""));

        WorldPackMenu.open(player, title, confirm ? 3 : 6, UiActions::mayUse, (menu, viewer) -> {
            if (confirm) {
                if (!rows.isEmpty()) menu.label(CONFIRM_DETAIL, icon(rows.get(0)));
                List<Row> controls = screen.controls();
                for (int i = 0; i < controls.size() && i < 2; i++) {
                    place(menu, i == 0 ? CONFIRM_YES : CONFIRM_NO, screen, controls.get(i));
                }
                return;
            }

            for (int i = from; i < to; i++) {
                place(menu, i - from, screen, rows.get(i));
            }

            if (current > 0) {
                int target = current - 1;
                menu.button(SLOT_PREV, MenuIcons.icon(Items.ARROW,
                                Component.literal("Previous page").withStyle(ChatFormatting.WHITE)),
                        (who, right) -> draw(who, screen, target));
            }
            if (current < pages - 1) {
                int target = current + 1;
                menu.button(SLOT_NEXT, MenuIcons.icon(Items.ARROW,
                                Component.literal("Next page").withStyle(ChatFormatting.WHITE)),
                        (who, right) -> draw(who, screen, target));
            }

            List<Row> controls = screen.controls();
            int fit = Math.min(controls.size(), CONTROL_SLOTS.length);
            for (int i = 0; i < fit; i++) {
                // With more than fit, the last slot is still the last control: the way back.
                place(menu, CONTROL_SLOTS[i], screen, controls.get(i == fit - 1 ? controls.size() - 1 : i));
            }
        });
    }

    /**
     * One row into one slot.
     *
     * <p>A row that cannot be clicked is still drawn. "You cannot turn this off" is useful; "this mod
     * does not appear to exist" is not.
     */
    private static void place(WorldPackMenu menu, int slot, Screen screen, Row row) {
        if (!row.clickable()) {
            menu.label(slot, icon(row));
            return;
        }
        menu.button(slot, icon(row), (who, rightClick) -> {
            if (row.asksForText() && !rightClick) {
                // A chest has nowhere to type, so naming happens in an anvil - the one vanilla
                // container with a text field. The model only says a name is needed; which
                // contraption asks for it is this renderer's business.
                NameMenu.open(who, Component.literal(row.prompt()), item(row.icon()), row.initial(),
                        List.of(Component.literal("Type a name, then click the result.")),
                        (namer, typed) -> show(namer, UiActions.act(namer, screen.kind(),
                                screen.context(), row.key(), rightClick, typed)));
                return;
            }
            show(who, UiActions.act(who, screen.kind(), screen.context(), row.key(),
                    rightClick, ""));
        });
    }

    // -------------------------------------------------------------------- look

    private static ItemStack icon(Row row) {
        List<Component> lore = new ArrayList<>();
        for (Line line : row.lore()) {
            lore.add(Component.literal(line.text()).withStyle(colour(line.colour())));
        }
        return MenuIcons.icon(item(row.icon()),
                Component.literal(row.title()).withStyle(colour(row.titleColour())), lore);
    }

    /**
     * What each kind of row looks like as an item.
     *
     * <p>Chosen so the grid is readable without hovering anything: an ender chest is the live pack, a
     * barrier is one that would not work, bedrock is a mod nothing may ever park.
     */
    public static ItemLike item(Icon icon) {
        return switch (icon) {
            case PACK -> Items.CHEST;
            case PACK_LIVE -> Items.ENDER_CHEST;
            case PACK_BLOCKED -> Items.BARRIER;
            case MOD_ON -> Items.LIME_DYE;
            case MOD_OFF -> Items.GRAY_DYE;
            case MOD_LOCKED -> Items.BEDROCK;
            case WORLD_MINE, WORLD -> Items.GRASS_BLOCK;
            case WORLD_FREE -> Items.MAP;
            case WORLD_TAKEN -> Items.FILLED_MAP;
            case NEW, COPY -> Items.WRITABLE_BOOK;
            case RENAME -> Items.NAME_TAG;
            case DELETE -> Items.TNT;
            case BACK -> Items.OAK_DOOR;
            case CLOSE -> Items.BARRIER;
            case PENDING -> Items.CLOCK;
            case CONFIRM -> Items.LIME_WOOL;
            case CANCEL -> Items.RED_WOOL;
            case CONFIG_ON -> Items.WRITTEN_BOOK;
            case CONFIG_OFF -> Items.BOOK;
            case SETTINGS -> Items.COMPARATOR;
            case PIN -> Items.LEAD;
            case MOD_NEW -> Items.ENDER_PEARL;
            case SEARCH -> Items.SPYGLASS;
            // An update is a thing arriving, and this is the one item everybody reads that way.
            case UPDATE -> Items.EXPERIENCE_BOTTLE;
            // A whole box of mods rather than one, which is what a modpack is.
            case MODPACK -> Items.BUNDLE;
            case INFO, NONE, PAGE -> Items.PAPER;
        };
    }

    private static ChatFormatting colour(Colour colour) {
        return switch (colour) {
            case WHITE -> ChatFormatting.WHITE;
            case GRAY -> ChatFormatting.GRAY;
            case DARK_GRAY -> ChatFormatting.DARK_GRAY;
            case GREEN -> ChatFormatting.GREEN;
            case YELLOW -> ChatFormatting.YELLOW;
            case RED -> ChatFormatting.RED;
            case GOLD -> ChatFormatting.GOLD;
        };
    }
}
