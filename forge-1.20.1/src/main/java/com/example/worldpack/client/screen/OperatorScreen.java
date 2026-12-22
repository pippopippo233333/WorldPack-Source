package com.example.worldpack.client.screen;

import com.example.worldpack.net.UiCodec;
import com.example.worldpack.net.WorldPackNet;
import com.example.worldpack.server.ui.UiModel.Colour;
import com.example.worldpack.server.ui.UiModel.Icon;
import com.example.worldpack.server.ui.UiModel.Kind;
import com.example.worldpack.server.ui.UiModel.Line;
import com.example.worldpack.server.ui.UiModel.Row;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.tooltip.TooltipComponent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The operator menu as a real screen, for a client running this same build of WorldPack.
 *
 * <h2>It draws what the server sent, and nothing else</h2>
 *
 * <p>This screen holds no idea of what a pack is. It is handed a {@code UiModel.Screen} — rows with
 * titles, colours and hover text — draws it, and sends back which row was clicked. Every decision
 * about what the rows <em>mean</em>, and every rule about what may be done to them, stays on the
 * server in {@code UiActions}, which re-checks all of it when the click arrives. Greying a row out
 * here is a courtesy to the person, not a control.
 *
 * <h2>Layout</h2>
 *
 * <ul>
 *   <li><b>Header</b>: the title, Back and Close at the top right, the filter box under the title
 *       and how many rows are showing.</li>
 *   <li><b>Rows</b>, two lines tall: a 32px picture - the mod's own logo out of the server's jar,
 *       a modpack's picture from Modrinth's CDN, or the same item the chest menu uses - then the
 *       title, and the first line of hover text under it. The mouse wheel scrolls them.</li>
 *   <li><b>Status bar</b>: what the server is busy with - a modpack download, with a progress bar
 *       - refreshed by the server while it changes. Absent when there is nothing to say.</li>
 *   <li><b>Footer</b>: the screen's other controls, wrapped into rows.</li>
 * </ul>
 *
 * <h2>Shared between the two game versions, nearly</h2>
 *
 * <p>Two methods are per tree: {@code mouseScrolled}, which gained a second axis in 1.21, and on
 * 1.20.1 the {@code tick()} that makes an edit box's cursor blink. Everything else uses what both
 * versions agree on. {@code renderBackground} changed shape between the two, so it is never
 * called: the screen paints its own panel and lets {@code super.render} draw the widgets.
 */
public class OperatorScreen extends net.minecraft.client.gui.screens.Screen {

    private static final int ROW_HEIGHT = 36;
    private static final int MARGIN = 20;
    private static final int LIST_TOP = 52;
    private static final int BUTTON_H = 20;
    private static final int BUTTON_GAP = 4;
    private static final int STATUS_H = 16;

    private static final int PANEL = 0xE0101014;
    private static final int HEADER_BG = 0x60000000;
    private static final int ROW_BG = 0x30FFFFFF;
    private static final int ROW_HOVER = 0x60FFFFFF;
    private static final int ROW_DEAD = 0x18FFFFFF;
    private static final int STATUS_BG = 0xC0202028;
    private static final int STATUS_BAR = 0xC0306030;

    /** The percentage at the end of an install's status line, for the bar under it. */
    private static final Pattern PERCENT = Pattern.compile("\\((\\d{1,3})%\\)");

    private Screen model;
    private String status;
    private int first;
    private String filter = "";

    /** Non-null while a row that asked for a name is waiting for one. */
    private Row asking;
    private EditBox nameBox;
    private EditBox filterBox;

    /**
     * Set while the next batch of a long list is on its way. Search results used to come in
     * pages with Previous and Next; now reaching the end of the list asks for the next page
     * and adds it on, so the list simply keeps going. The server still answers one page at a
     * time - this screen is what stitches them together.
     */
    private boolean loadingMore;
    private List<Row> earlier = List.of();

    private final List<Row> visible = new ArrayList<>();
    private int rowsPerPage = 1;
    private int listBottom;

    public OperatorScreen(Screen model) {
        super(Component.literal(model.title()));
        this.model = model;
        this.status = model.status();
    }

    /**
     * Replaces what is on screen with a newer answer from the server.
     *
     * <p>Every action gets a freshly built screen back, so this is the normal path rather than an
     * edge case. The same screen coming back - a mod switched on in a list of three hundred - keeps
     * its scroll position and its filter; a different screen starts at the top.
     */
    public void update(Screen next) {
        if (loadingMore) {
            // The "Asking Modrinth..." page the server answers with first: the list stays as it
            // is until the real answer arrives.
            if (isPlaceholder(next)) return;
            loadingMore = false;
            if (next.kind() == model.kind()) {
                List<Row> merged = new ArrayList<>(earlier);
                java.util.Set<String> seen = new java.util.HashSet<>();
                for (Row row : earlier) seen.add(row.key());
                for (Row row : next.rows()) {
                    if (row.key().isEmpty() ? !row.clickable() && !earlier.isEmpty() : !seen.add(row.key())) {
                        continue;
                    }
                    merged.add(row);
                }
                this.model = new Screen(next.kind(), next.context(), next.title(), merged,
                        next.controls(), next.status());
                this.status = next.status();
                rebuild();
                return;
            }
        }
        boolean same = next.kind() == model.kind() && next.context().equals(model.context());
        this.model = next;
        this.status = next.status();
        this.asking = null;
        if (!same) {
            this.first = 0;
            this.filter = "";
        }
        rebuild();
    }

    /** A page that only says the real one is coming. */
    private static boolean isPlaceholder(Screen screen) {
        if (screen.rows().isEmpty()) return false;
        for (Row row : screen.rows()) {
            if (row.clickable() || row.icon() != Icon.PENDING) return false;
        }
        return true;
    }

    /** The control that fetches the next page, when this screen has one. */
    private Row nextPage() {
        for (Row row : model.controls()) {
            if (com.example.worldpack.server.ui.UiBuilder.NEXT.equals(row.key())
                    && row.clickable()) {
                return row;
            }
        }
        return null;
    }

    /** Asks for the next page once the end of the list is in view. */
    private void loadMoreIfNeeded() {
        if (loadingMore || asking != null || !filter.isEmpty()) return;
        if (first + rowsPerPage < visible.size() - 1) return;
        Row next = nextPage();
        if (next == null) return;
        loadingMore = true;
        earlier = List.copyOf(model.rows());
        send(next, false, "");
    }

    /** A status push: only the line changes. */
    public void setStatus(String text) {
        boolean hadOne = !status.isEmpty();
        this.status = text == null ? "" : text;
        // The bar takes room from the list, so its arriving or leaving is a relayout.
        if (hadOne != !status.isEmpty()) rebuild();
    }

    @Override
    protected void init() {
        rebuild();
    }

    private void rebuild() {
        clearWidgets();

        List<Row> header = new ArrayList<>();
        List<Row> footer = new ArrayList<>();
        for (Row row : model.controls()) {
            if (!row.clickable()) continue;
            // Paging is the scrolling's job now; see loadingMore.
            if (com.example.worldpack.server.ui.UiBuilder.NEXT.equals(row.key())
                    || com.example.worldpack.server.ui.UiBuilder.PREV.equals(row.key())) {
                continue;
            }
            if (row.icon() == Icon.BACK || row.icon() == Icon.CLOSE) header.add(row);
            else footer.add(row);
        }

        int perRow = Math.max(1, Math.min(4, (this.width - MARGIN * 2 + BUTTON_GAP) / 124));
        int footerRows = (footer.size() + perRow - 1) / perRow;
        int footerTop = this.height - 6 - footerRows * (BUTTON_H + BUTTON_GAP);
        listBottom = footerTop - 4 - (status.isEmpty() ? 0 : STATUS_H + 4);
        rowsPerPage = Math.max(1, (listBottom - LIST_TOP) / ROW_HEIGHT);

        applyFilter();
        clampScroll();

        // Not while a row is asking for text. Two edit boxes on screen at once is two things
        // with a cursor in them, and the one the keyboard is meant for is the one being asked
        // about - so the filter is put away rather than left floating over the question.
        if (asking != null) {
            buildPrompt();
            return;
        }
        buildHeader(header);
        buildFooter(footer, perRow, footerTop);
    }

    private void buildHeader(List<Row> header) {
        int x = this.width - MARGIN;
        for (int i = header.size() - 1; i >= 0; i--) {
            Row target = header.get(i);
            String label = target.icon() == Icon.CLOSE ? "Close" : "< " + target.title();
            int w = Math.min(140, this.font.width(label) + 16);
            x -= w;
            addRenderableWidget(Button.builder(Component.literal(label), b -> click(target, false))
                    .bounds(x, 6, w, 18).build());
            x -= BUTTON_GAP;
        }

        filterBox = new EditBox(this.font, MARGIN, 30, 180, 16, Component.literal("Filter"));
        filterBox.setMaxLength(64);
        filterBox.setHint(Component.literal("Filter...").withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        filterBox.setValue(filter);
        filterBox.setResponder(text -> {
            filter = text;
            first = 0;
            applyFilter();
        });
        addRenderableWidget(filterBox);
    }

    private void buildFooter(List<Row> footer, int perRow, int top) {
        int available = this.width - MARGIN * 2;
        for (int start = 0; start < footer.size(); start += perRow) {
            int count = Math.min(perRow, footer.size() - start);
            int w = Math.min(150, (available - BUTTON_GAP * (count - 1)) / count);
            int total = w * count + BUTTON_GAP * (count - 1);
            int x = (this.width - total) / 2;
            int y = top + (start / perRow) * (BUTTON_H + BUTTON_GAP);
            for (int i = start; i < start + count; i++) {
                Row target = footer.get(i);
                addRenderableWidget(Button.builder(
                                Component.literal(target.title()).withStyle(style(target.titleColour())),
                                b -> click(target, false))
                        .bounds(x, y, w, BUTTON_H).build());
                x += w + BUTTON_GAP;
            }
        }
    }

    /**
     * The text field a row asked for, plus the two answers to it.
     *
     * <p>The chest has to borrow an anvil to ask for a name. Here it is an {@code EditBox}; the
     * model says only that a name is needed, so neither renderer had to be told about the other.
     */
    private void buildPrompt() {
        int w = 220;
        int x = (this.width - w) / 2;
        int y = this.height / 2 - 10;
        nameBox = new EditBox(this.font, x, y, w, 20, Component.literal(asking.prompt()));
        nameBox.setMaxLength(64);
        // setValue moves the cursor to the end itself, on both versions. moveCursorToEnd would be a
        // line that cannot be shared: no argument on 1.20.1, a boolean on 1.21.1.
        nameBox.setValue(asking.initial());
        addRenderableWidget(nameBox);
        setInitialFocus(nameBox);

        addRenderableWidget(Button.builder(Component.literal("OK"), b -> confirmPrompt())
                .bounds(x, y + 28, w / 2 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> {
            asking = null;
            rebuild();
        }).bounds(x + w / 2 + 2, y + 28, w / 2 - 2, 20).build());
    }

    private void confirmPrompt() {
        Row row = asking;
        String typed = nameBox == null ? "" : nameBox.getValue().trim();
        asking = null;
        if (typed.isEmpty()) {
            rebuild();
            return;
        }
        send(row, false, typed);
    }

    // ------------------------------------------------------------------- rows

    private void applyFilter() {
        visible.clear();
        String needle = filter.trim().toLowerCase(Locale.ROOT);
        for (Row row : model.rows()) {
            if (needle.isEmpty() || matches(row, needle)) visible.add(row);
        }
        clampScroll();
    }

    /** Title first, then the hover text — a mod is often findable only by its id, which is in there. */
    private static boolean matches(Row row, String needle) {
        if (row.title().toLowerCase(Locale.ROOT).contains(needle)) return true;
        for (Line line : row.lore()) {
            if (line.text().toLowerCase(Locale.ROOT).contains(needle)) return true;
        }
        return false;
    }

    private int maxFirst() {
        return Math.max(0, visible.size() - rowsPerPage);
    }

    private void clampScroll() {
        if (first > maxFirst()) first = maxFirst();
        if (first < 0) first = 0;
    }

    /** Scrolls by whole rows. Shared by the per-tree mouseScrolled and the keys. */
    protected boolean scrollBy(int rows) {
        if (asking != null || visible.size() <= rowsPerPage) return false;
        first += rows;
        clampScroll();
        return true;
    }

    private int rowAt(double mouseX, double mouseY) {
        if (mouseX < MARGIN || mouseX > rowRight()) return -1;
        if (mouseY < LIST_TOP || mouseY >= LIST_TOP + rowsPerPage * ROW_HEIGHT) return -1;
        int index = first + (int) ((mouseY - LIST_TOP) / ROW_HEIGHT);
        return index < visible.size() ? index : -1;
    }

    /** Leaves room for the scrollbar when there is one. */
    private int rowRight() {
        return this.width - MARGIN - (visible.size() > rowsPerPage ? 8 : 0);
    }

    // ----------------------------------------------------------------- events

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (asking == null && (button == 0 || button == 1)) {
            int index = rowAt(mouseX, mouseY);
            if (index >= 0) {
                click(visible.get(index), button == 1);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (asking != null) {
            // Enter confirms the name, which is what every text box in the game does.
            if (key == 257 || key == 335) {
                confirmPrompt();
                return true;
            }
            return super.keyPressed(key, scan, modifiers);
        }
        // Page Up / Page Down, Home / End.
        if (key == 266) return scrollBy(-rowsPerPage);
        if (key == 267) return scrollBy(rowsPerPage);
        if (key == 268 && !(filterBox != null && filterBox.isFocused())) return scrollBy(-visible.size());
        if (key == 269 && !(filterBox != null && filterBox.isFocused())) return scrollBy(visible.size());
        return super.keyPressed(key, scan, modifiers);
    }

    private void click(Row row, boolean secondary) {
        if (!row.clickable()) return;
        // A gesture the row does not offer is not the other gesture: a right click on a row that
        // only takes a left one is ignored, not sent as a secondary action it never advertised.
        if (secondary && !row.secondary()) return;
        if (!secondary && !row.primary()) return;
        // A right click is the row's other action, never "type something": a server setting that
        // asks for a value is unset with it.
        if (row.asksForText() && !secondary) {
            asking = row;
            rebuild();
            return;
        }
        // A Modrinth project opens its page first; the page's buttons come back through actOn.
        if (!secondary && row.hasDetails()) {
            this.minecraft.setScreen(ProjectDetailsScreen.forRow(this, row));
            return;
        }
        send(row, secondary, "");
    }

    /** A gesture chosen on a project's details page, sent as the row's own click would be. */
    void actOn(Row row, boolean secondary) {
        if (secondary ? !row.secondary() : !row.primary()) return;
        send(row, secondary, "");
    }

    private void send(Row row, boolean secondary, String text) {
        WorldPackNet.sendAction(new UiCodec.Action(model.kind(), model.context(), row.key(),
                secondary, text));
    }

    @Override
    public boolean isPauseScreen() {
        // A server menu must not pause anything, and on a multiplayer client it would not anyway.
        return false;
    }

    // ----------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, PANEL);
        graphics.fill(0, 0, this.width, LIST_TOP - 4, HEADER_BG);
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawString(this.font, Component.literal(model.title())
                .withStyle(net.minecraft.ChatFormatting.BOLD), MARGIN, 11, 0xFFFFFF55, false);

        if (asking != null) {
            graphics.drawString(this.font, Component.literal(asking.prompt()),
                    (this.width - this.font.width(asking.prompt())) / 2, this.height / 2 - 26,
                    0xFFFFFFFF, false);
            return;
        }

        loadMoreIfNeeded();
        drawCount(graphics);
        List<Component> tooltip = drawRows(graphics, mouseX, mouseY);
        drawScrollbar(graphics);
        drawStatus(graphics);

        // Last, so it is drawn over everything including the buttons.
        if (tooltip != null) {
            graphics.renderTooltip(this.font, tooltip, Optional.<TooltipComponent>empty(),
                    mouseX, mouseY);
        }
    }

    private void drawCount(GuiGraphics graphics) {
        if (visible.isEmpty()) return;
        int to = Math.min(visible.size(), first + rowsPerPage);
        String label = visible.size() <= rowsPerPage
                ? visible.size() + (visible.size() == 1 ? " entry" : " entries")
                : (first + 1) + "-" + to + " of " + visible.size();
        if (visible.size() != model.rows().size()) label += " (of " + model.rows().size() + ")";
        if (loadingMore) label += "  - loading more...";
        else if (nextPage() != null) label += "  - scroll for more";
        graphics.drawString(this.font, Component.literal(label), MARGIN + 188, 34, 0xFF909090,
                false);
    }

    private List<Component> drawRows(GuiGraphics graphics, int mouseX, int mouseY) {
        List<Component> tooltip = null;
        int right = rowRight();
        int to = Math.min(visible.size(), first + rowsPerPage);
        for (int i = first; i < to; i++) {
            Row row = visible.get(i);
            int y = LIST_TOP + (i - first) * ROW_HEIGHT;
            boolean hovered = mouseX >= MARGIN && mouseX <= right
                    && mouseY >= y && mouseY < y + ROW_HEIGHT;

            graphics.fill(MARGIN, y, right, y + ROW_HEIGHT - 2,
                    !row.clickable() ? ROW_DEAD : hovered ? ROW_HOVER : ROW_BG);

            drawPicture(graphics, row, MARGIN + 1, y + 1);

            int textX = MARGIN + 40;
            int textW = right - textX - 6;
            String title = this.font.plainSubstrByWidth(row.title(), textW);
            graphics.drawString(this.font, Component.literal(title)
                    .withStyle(style(row.titleColour())), textX, y + 6, 0xFFFFFFFF, false);

            // The first line of hover text under the title. It is almost always the one that
            // matters - the mod count, who owns the world - and reading a list should not require
            // hovering every item in it.
            if (!row.lore().isEmpty()) {
                Line line = row.lore().get(0);
                String text = this.font.plainSubstrByWidth(line.text(), textW);
                graphics.drawString(this.font, Component.literal(text)
                        .withStyle(style(line.colour())), textX, y + 19, 0xFFFFFFFF, false);
            }

            if (hovered && !row.lore().isEmpty()) tooltip = tooltipFor(row);
        }

        if (visible.isEmpty()) {
            String message = model.rows().isEmpty() ? "Nothing here." : "Nothing matches that.";
            graphics.drawString(this.font, Component.literal(message),
                    MARGIN + 6, LIST_TOP + 8, 0xFF808080, false);
        }
        return tooltip;
    }

    /**
     * A 32px picture: the row's own image when it has one and it has arrived, the chest menu's item
     * for that kind of row otherwise, so the column is never ragged.
     *
     * <p>Mod logos come out of the server's copy of the jar, asked for only for the rows on screen.
     * Modrinth pictures are fetched by this client from Modrinth's CDN and from nowhere else: the
     * prefix is checked here as well as on the server, because a server able to name any URL would
     * make every operator's client fetch from wherever it liked.
     */
    private void drawPicture(GuiGraphics graphics, Row row, int x, int y) {
        ResourceLocation image = null;
        if (row.hasLogo()) {
            image = row.logo().startsWith(com.example.worldpack.server.ui.UiBuilder.MODRINTH_CDN)
                    ? com.example.worldpack.client.RemoteIcon.get(row.logo())
                    : row.logo().contains("://") ? null
                    : com.example.worldpack.client.ServerLogos.get(row.logo());
        }
        if (image != null) {
            graphics.blit(image, x, y, 32, 32, 0.0F, 0.0F, 1, 1, 1, 1);
            return;
        }
        graphics.pose().pushPose();
        graphics.pose().translate((float) x, (float) y, 0.0F);
        graphics.pose().scale(2.0F, 2.0F, 1.0F);
        graphics.renderItem(new ItemStack(com.example.worldpack.server.menu.ChestUi.item(row.icon())),
                0, 0);
        graphics.pose().popPose();
    }

    private void drawScrollbar(GuiGraphics graphics) {
        if (visible.size() <= rowsPerPage) return;
        int x = this.width - MARGIN - 5;
        int top = LIST_TOP;
        int height = rowsPerPage * ROW_HEIGHT - 2;
        graphics.fill(x, top, x + 5, top + height, 0x40FFFFFF);
        int thumb = Math.max(12, height * rowsPerPage / visible.size());
        int pos = top + (height - thumb) * first / Math.max(1, maxFirst());
        graphics.fill(x, pos, x + 5, pos + thumb, 0xC0C0C0C0);
    }

    private void drawStatus(GuiGraphics graphics) {
        if (status.isEmpty()) return;
        int top = listBottom + 4;
        graphics.fill(MARGIN, top, this.width - MARGIN, top + STATUS_H, STATUS_BG);
        Matcher matcher = PERCENT.matcher(status);
        if (matcher.find()) {
            int percent = Math.min(100, Integer.parseInt(matcher.group(1)));
            int w = (this.width - MARGIN * 2) * percent / 100;
            graphics.fill(MARGIN, top, MARGIN + w, top + STATUS_H, STATUS_BAR);
        }
        String text = this.font.plainSubstrByWidth(status, this.width - MARGIN * 2 - 12);
        graphics.drawString(this.font, Component.literal(text), MARGIN + 6, top + 4, 0xFFFFFF55,
                false);
    }

    private List<Component> tooltipFor(Row row) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(row.title()).withStyle(style(row.titleColour())));
        for (Line line : row.lore()) {
            lines.add(Component.literal(line.text()).withStyle(style(line.colour())));
        }
        if (row.secondary()) {
            lines.add(Component.literal("Right click for the second action.")
                    .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        }
        return lines;
    }

    static net.minecraft.ChatFormatting style(Colour colour) {
        return switch (colour) {
            case WHITE -> net.minecraft.ChatFormatting.WHITE;
            case GRAY -> net.minecraft.ChatFormatting.GRAY;
            case DARK_GRAY -> net.minecraft.ChatFormatting.DARK_GRAY;
            case GREEN -> net.minecraft.ChatFormatting.GREEN;
            case YELLOW -> net.minecraft.ChatFormatting.YELLOW;
            case RED -> net.minecraft.ChatFormatting.RED;
            case GOLD -> net.minecraft.ChatFormatting.GOLD;
        };
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        // Per tree: 1.21 added the horizontal axis. Three rows a notch, like the game's own lists.
        if (delta != 0 && scrollBy(delta > 0 ? -3 : 3)) return true;
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    /**
     * Per tree: on 1.20.1 an EditBox does not tick itself - the screen has to, or the cursor never
     * blinks and the box looks dead. 1.21.1 ticks it internally.
     */
    @Override
    public void tick() {
        super.tick();
        if (filterBox != null) filterBox.tick();
        if (nameBox != null) nameBox.tick();
    }

    /**
     * Opens or refreshes the menu on this client.
     *
     * <p>Installed into {@code WorldPackNet} by the client entrypoint. It is the only place a client
     * class is named, and it is reached as a lambda rather than by a body a server ever runs.
     */
    public static void handle(Screen screen) {
        Minecraft minecraft = Minecraft.getInstance();
        if (screen != null && screen.kind() == Kind.STATUS) {
            // A status push never opens anything: it is for a menu already on screen.
            if (minecraft.screen instanceof OperatorScreen open) open.setStatus(screen.status());
            return;
        }
        if (screen == null) {
            // The server said the menu is finished - a switch started, or Close was clicked.
            // The logos go with it: they are this server's jars, and the next server's
            // create-1.2.3.jar is not necessarily the same file.
            com.example.worldpack.client.ServerLogos.forget();
            if (minecraft.screen instanceof OperatorScreen) minecraft.setScreen(null);
            return;
        }
        if (minecraft.screen instanceof OperatorScreen open) {
            open.update(screen);
        } else {
            minecraft.setScreen(new OperatorScreen(screen));
        }
    }
}
