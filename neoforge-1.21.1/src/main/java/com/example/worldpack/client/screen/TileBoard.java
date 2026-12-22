package com.example.worldpack.client.screen;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Big tiles in sections, as on the modpack home page: the shared part of every tile screen.
 *
 * <p>Two layouts. <b>Rows</b>: each section is one line of tiles that scrolls sideways on its own
 * (Shift and the wheel, a sideways wheel, or the arrows on its header) while the page scrolls up
 * and down; the pack and world lists use this, one row per group. <b>Grid</b>: tiles wrap onto as
 * many lines as they need; the search screens use this, to show as many results as fit.
 *
 * <p>The board draws the tiles, scrolls, selects, opens on a double click, and drags. What a tile
 * shows, what opening one does and what a drop means belong to the screen, through {@link Painter}
 * and {@link Listener}: the same split the operator menu has between its model and its renderers.
 *
 * <p>The screen forwards its mouse events here. The board is created once per screen object and
 * kept across {@code init()}, so scroll, selection and folded sections survive a trip to a child
 * screen and back, and a resize.
 *
 * <p>No platform differences: everything used is common to 1.20.1 and 1.21.1, and the screens
 * pass the wheel in as (sideways, up-down) whatever their own {@code mouseScrolled} looks like.
 */
public final class TileBoard<T> {

    /** One row, or one block of the grid, with a header. */
    public record Section<T>(String key, Component title, Component note, List<T> items,
                             boolean acceptsDrops, Component emptyText) {
    }

    /** What a tile shows. The board has already drawn its background and border. */
    public interface Painter<T> {
        void paint(GuiGraphics g, T item, int x, int y, int w, int h, boolean hovered);
    }

    /** What the screen does with the board's events. */
    public interface Listener<T> {
        default void selected(T item) {
        }

        void activated(T item);

        default boolean canDrag(T item) {
            return false;
        }

        /**
         * A tile was dropped.
         *
         * @param index where it goes in {@code to}'s list once it has been taken out of {@code from}
         */
        default void dropped(T item, Section<T> from, Section<T> to, int index) {
        }

        default Component tooltip(T item) {
            return null;
        }

        /**
         * A section's title was clicked. Return true to have handled it; false folds the section,
         * which is what a click on a title does by default.
         */
        default boolean headerClicked(Section<T> section) {
            return false;
        }

        /** A row has been scrolled to within a few tiles of its end: a chance to add more. */
        default void rowNearEnd(Section<T> section) {
        }
    }

    private static final int HEADER = 14;
    private static final int AFTER = 8;
    private static final int STEP = 24;
    private static final long DOUBLE_CLICK_MS = 250L;
    private static final int DRAG_START = 4;

    private final int tileW;
    private final int tileH;
    private final int gap;
    private final boolean grid;
    private final Function<T, String> keyOf;
    private final Painter<T> painter;
    private final Listener<T> listener;

    private int left;
    private int top;
    private int right;
    private int bottom;

    private List<Section<T>> sections = List.of();
    private final Set<String> collapsed = new HashSet<>();
    private final Map<String, Double> sideways = new HashMap<>();
    private double scroll;
    private String selectedKey;

    private T pressed;
    private Section<T> pressedFrom;
    private double pressX;
    private double pressY;
    private boolean dragging;
    private double mouseX;
    private double mouseY;
    private String lastClickedKey;
    private long lastClickAt;

    public TileBoard(int tileW, int tileH, int gap, boolean grid, Function<T, String> keyOf,
                     Painter<T> painter, Listener<T> listener) {
        this.tileW = tileW;
        this.tileH = tileH;
        this.gap = gap;
        this.grid = grid;
        this.keyOf = keyOf;
        this.painter = painter;
        this.listener = listener;
    }

    public void setBounds(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    public void setSections(List<Section<T>> sections) {
        this.sections = sections;
        clampAll();
    }

    public List<Section<T>> sections() {
        return this.sections;
    }

    /** The selected tile as it is in the current sections, or null. */
    public T selected() {
        if (this.selectedKey == null) return null;
        for (Section<T> s : this.sections) {
            for (T item : s.items()) if (this.selectedKey.equals(this.keyOf.apply(item))) return item;
        }
        return null;
    }

    public void select(T item) {
        this.selectedKey = item == null ? null : this.keyOf.apply(item);
    }

    public void scrollToTop() {
        this.scroll = 0;
    }

    public double scrollAmount() {
        return this.scroll;
    }

    public void setScrollAmount(double amount) {
        this.scroll = Math.max(0, Math.min(maxScroll(), amount));
    }

    /** Whether the bottom is nearly in view: for screens that fetch more as you scroll. */
    public boolean nearEnd() {
        return maxScroll() - this.scroll < this.tileH * 2;
    }

    public boolean isDragging() {
        return this.dragging;
    }

    // ------------------------------------------------------------------ layout

    private int contentLeft() {
        return this.left + 4;
    }

    private int contentWidth() {
        return Math.max(this.tileW, this.right - this.left - 14);
    }

    /** How far a nested group is moved in per level. */
    private static final int INDENT = 14;

    /**
     * How deep a section's group is: {@code server/no} is one level inside {@code server}.
     * Sections with no {@code /} in their key (ungrouped, search results) are at the top.
     */
    private static int depth(Section<?> s) {
        int d = 0;
        for (int i = 0; i < s.key().length(); i++) if (s.key().charAt(i) == '/') d++;
        return d;
    }

    private int contentLeft(Section<T> s) {
        return contentLeft() + depth(s) * INDENT;
    }

    private int contentWidth(Section<T> s) {
        return Math.max(this.tileW, contentWidth() - depth(s) * INDENT);
    }

    private int perLine(Section<T> s) {
        return Math.max(1, (contentWidth(s) + this.gap) / (this.tileW + this.gap));
    }

    private boolean folded(Section<T> s) {
        return this.collapsed.contains(s.key().toLowerCase(Locale.ROOT));
    }

    /**
     * Whether a group that contains this one is folded. A subgroup lives inside its parent, so
     * folding the parent folds everything in it - header and all, taking no room.
     */
    private boolean hidden(Section<T> s) {
        String k = s.key().toLowerCase(Locale.ROOT);
        for (int cut = k.lastIndexOf('/'); cut > 0; cut = k.lastIndexOf('/')) {
            k = k.substring(0, cut);
            if (this.collapsed.contains(k)) return true;
        }
        return false;
    }

    private int bodyHeight(Section<T> s) {
        if (folded(s)) return 0;
        // A group holding only subgroups: a header and nothing under it but them.
        if (s.items().isEmpty() && s.emptyText() == null) return 0;
        if (!this.grid || s.items().isEmpty()) return this.tileH;
        int lines = (s.items().size() + perLine(s) - 1) / perLine(s);
        return lines * this.tileH + (lines - 1) * this.gap;
    }

    /** A section with no title has no header: a search's one block of results needs none. */
    private int header(Section<T> s) {
        return s.title().getString().isEmpty() ? 0 : HEADER;
    }

    private int sectionHeight(Section<T> s) {
        if (hidden(s)) return 0;
        return header(s) + bodyHeight(s) + AFTER;
    }

    private int sectionY(int index) {
        int y = this.top - (int) this.scroll;
        for (int i = 0; i < index; i++) y += sectionHeight(this.sections.get(i));
        return y;
    }

    private int maxScroll() {
        int total = 0;
        for (Section<T> s : this.sections) total += sectionHeight(s);
        return Math.max(0, total - (this.bottom - this.top));
    }

    private int rowWidth(Section<T> s) {
        int n = s.items().size();
        return n == 0 ? 0 : n * this.tileW + (n - 1) * this.gap;
    }

    private int maxSideways(Section<T> s) {
        return this.grid ? 0 : Math.max(0, rowWidth(s) - contentWidth(s));
    }

    private double sideways(Section<T> s) {
        return this.sideways.getOrDefault(s.key(), 0.0);
    }

    private void setSideways(Section<T> s, double value) {
        this.sideways.put(s.key(), Math.max(0, Math.min(maxSideways(s), value)));
    }

    private void clampAll() {
        this.scroll = Math.max(0, Math.min(maxScroll(), this.scroll));
        for (Section<T> s : this.sections) setSideways(s, sideways(s));
    }

    private int tileX(Section<T> s, int index) {
        if (this.grid) return contentLeft(s) + (index % perLine(s)) * (this.tileW + this.gap);
        return contentLeft(s) + index * (this.tileW + this.gap) - (int) sideways(s);
    }

    private int tileY(Section<T> s, int sectionY, int index) {
        int body = sectionY + header(s);
        if (!this.grid) return body;
        return body + (index / perLine(s)) * (this.tileH + this.gap);
    }

    // ------------------------------------------------------------------ hit testing

    private static final int TILE = 0;
    private static final int HEAD = 1;
    private static final int LEFT_ARROW = 2;
    private static final int RIGHT_ARROW = 3;
    private static final int BODY = 4;

    private record Hit<T>(Section<T> section, int sectionY, T item, int part) {
    }

    private int arrowX(boolean leftArrow) {
        int r = contentLeft() + contentWidth();
        return leftArrow ? r - 22 : r - 10;
    }

    private Hit<T> hit(double mx, double my) {
        if (mx < this.left || mx >= this.right || my < this.top || my >= this.bottom) return null;
        for (int i = 0; i < this.sections.size(); i++) {
            Section<T> s = this.sections.get(i);
            if (hidden(s)) continue;
            int y = sectionY(i);
            if (my < y || my >= y + sectionHeight(s)) continue;
            if (my < y + header(s)) {
                if (maxSideways(s) > 0 && !folded(s)) {
                    if (mx >= arrowX(true) && mx < arrowX(true) + 10) return new Hit<>(s, y, null, LEFT_ARROW);
                    if (mx >= arrowX(false) && mx < arrowX(false) + 10) return new Hit<>(s, y, null, RIGHT_ARROW);
                }
                return new Hit<>(s, y, null, HEAD);
            }
            if (folded(s)) return new Hit<>(s, y, null, BODY);
            for (int t = 0; t < s.items().size(); t++) {
                int tx = tileX(s, t);
                int ty = tileY(s, y, t);
                if (mx >= tx && mx < tx + this.tileW && my >= ty && my < ty + this.tileH
                        && mx >= contentLeft(s) && mx < contentLeft(s) + contentWidth(s)) {
                    return new Hit<>(s, y, s.items().get(t), TILE);
                }
            }
            return new Hit<>(s, y, null, BODY);
        }
        return null;
    }

    /** Where a dragged tile would go in a section, counting the tile itself if it is there now. */
    private int insertAt(Section<T> s, int sectionY, double mx, double my) {
        int n = s.items().size();
        double step = this.tileW + this.gap;
        if (!this.grid) {
            double along = mx - contentLeft(s) + sideways(s) + step / 2;
            return (int) Math.max(0, Math.min(n, Math.floor(along / step)));
        }
        int line = (int) Math.max(0, Math.floor((my - sectionY - header(s)) / (this.tileH + this.gap)));
        int col = (int) Math.max(0, Math.min(perLine(s), Math.floor((mx - contentLeft(s) + step / 2) / step)));
        return Math.max(0, Math.min(n, line * perLine(s) + col));
    }

    // ------------------------------------------------------------------ mouse

    public boolean isOver(double mx, double my) {
        return mx >= this.left && mx < this.right && my >= this.top && my < this.bottom;
    }

    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return false;
        Hit<T> h = hit(mx, my);
        if (h == null) return false;
        switch (h.part()) {
            case HEAD -> {
                if (this.listener.headerClicked(h.section())) return true;
                String key = h.section().key().toLowerCase(Locale.ROOT);
                if (!this.collapsed.remove(key)) this.collapsed.add(key);
                clampAll();
            }
            case LEFT_ARROW -> setSideways(h.section(), sideways(h.section()) - pageStep());
            case RIGHT_ARROW -> setSideways(h.section(), sideways(h.section()) + pageStep());
            case TILE -> {
                this.pressed = h.item();
                this.pressedFrom = h.section();
                this.pressX = mx;
                this.pressY = my;
                this.dragging = false;
            }
            default -> {
            }
        }
        return true;
    }

    private double pageStep() {
        int visible = Math.max(1, contentWidth() / (this.tileW + this.gap));
        return Math.max(1, visible - 1) * (double) (this.tileW + this.gap);
    }

    public boolean mouseDragged(double mx, double my, int button) {
        this.mouseX = mx;
        this.mouseY = my;
        if (this.pressed == null || button != 0) return false;
        if (!this.dragging && Math.hypot(mx - this.pressX, my - this.pressY) > DRAG_START
                && this.listener.canDrag(this.pressed)) {
            this.dragging = true;
        }
        return true;
    }

    public boolean mouseReleased(double mx, double my, int button) {
        if (this.pressed == null || button != 0) return false;
        T item = this.pressed;
        Section<T> from = this.pressedFrom;
        boolean wasDragging = this.dragging;
        this.pressed = null;
        this.pressedFrom = null;
        this.dragging = false;

        if (wasDragging) {
            Hit<T> h = hit(mx, my);
            if (h != null && h.section().acceptsDrops()) {
                int index = insertAt(h.section(), h.sectionY(), mx, my);
                // The tile leaves its old place before it lands in the new one.
                if (h.section() == from) {
                    int old = indexOf(from, item);
                    if (old >= 0 && old < index) index--;
                }
                this.selectedKey = this.keyOf.apply(item);
                this.listener.dropped(item, from, h.section(), index);
            }
            return true;
        }

        Hit<T> h = hit(mx, my);
        if (h == null || h.item() == null || !this.keyOf.apply(h.item()).equals(this.keyOf.apply(item))) {
            return true;
        }
        String key = this.keyOf.apply(item);
        this.selectedKey = key;
        this.listener.selected(item);
        long now = Util.getMillis();
        if (key.equals(this.lastClickedKey) && now - this.lastClickAt < DOUBLE_CLICK_MS) {
            this.lastClickAt = 0;
            this.listener.activated(item);
        } else {
            this.lastClickedKey = key;
            this.lastClickAt = now;
        }
        return true;
    }

    private int indexOf(Section<T> s, T item) {
        String key = this.keyOf.apply(item);
        for (int i = 0; i < s.items().size(); i++) {
            if (key.equals(this.keyOf.apply(s.items().get(i)))) return i;
        }
        return -1;
    }

    /**
     * The wheel. Up and down scrolls the page; sideways, or Shift with the wheel, scrolls the row
     * under the mouse.
     */
    public boolean mouseScrolled(double mx, double my, double sidewaysAmount, double amount) {
        if (!isOver(mx, my)) return false;
        // Over a row's tiles the wheel moves that row, as a row of tiles is expected to; over a
        // title or a gap it moves the page.
        //
        // One turn of the wheel is a gesture, and a gesture keeps the thing it started on until the
        // wheel rests (WHEEL_REST_MS). Without that, scrolling the page carried a row under the
        // mouse and the rest of the turn moved the row instead; and a row that reached its end
        // mid-turn handed the rest to the page, which jumped. Only a fresh turn, started on a row
        // already at its end in that direction, goes to the page, so the page is never stuck
        // behind rows.
        long now = Util.getMillis();
        boolean continuing = now - this.wheelAt < WHEEL_REST_MS;
        this.wheelAt = now;
        double by = sidewaysAmount != 0 ? sidewaysAmount : amount;
        if (!this.grid) {
            Section<T> row = null;
            if (continuing) {
                if (this.wheelRow != null) row = sectionByKey(this.wheelRow);
            } else {
                Hit<T> h = hit(mx, my);
                if (h != null && h.part() != HEAD && !folded(h.section()) && maxSideways(h.section()) > 0) {
                    double before = sideways(h.section());
                    boolean atEnd = by > 0 ? before <= 0 : before >= maxSideways(h.section());
                    if (!atEnd || sidewaysAmount != 0 || Screen.hasShiftDown()) row = h.section();
                }
            }
            if (row != null || (continuing && this.wheelRow != null)) {
                this.wheelRow = row == null ? this.wheelRow : row.key();
                if (row != null) setSideways(row, sideways(row) - by * STEP * 2);
                return true;
            }
        }
        this.wheelRow = null;
        this.scroll = Math.max(0, Math.min(maxScroll(), this.scroll - amount * STEP));
        return true;
    }

    /** How long the wheel must rest before the next turn may pick a different target. */
    private static final long WHEEL_REST_MS = 350;
    /** When the wheel last moved, and the row it was moving (its key), or null for the page. */
    private long wheelAt;
    private String wheelRow;

    private Section<T> sectionByKey(String key) {
        for (Section<T> s : this.sections) if (s.key().equals(key)) return s;
        return null;
    }

    // ------------------------------------------------------------------ drawing

    public void render(GuiGraphics g, int mouseX, int mouseY) {
        Font font = Minecraft.getInstance().font;
        if (this.dragging) {
            this.mouseX = mouseX;
            this.mouseY = mouseY;
            edgeScroll();
        }
        clampAll();
        if (!this.grid) {
            for (Section<T> s : this.sections) {
                if (!folded(s) && sideways(s) >= maxSideways(s) - 3 * (this.tileW + this.gap)) {
                    this.listener.rowNearEnd(s);
                }
            }
        }
        Hit<T> hover = this.dragging ? null : hit(mouseX, mouseY);
        Hit<T> target = this.dragging ? hit(mouseX, mouseY) : null;

        g.enableScissor(this.left, this.top, this.right, this.bottom);
        for (int i = 0; i < this.sections.size(); i++) {
            Section<T> s = this.sections.get(i);
            int y = sectionY(i);
            int h = sectionHeight(s);
            if (hidden(s) || y + h < this.top || y > this.bottom) continue;
            if (depth(s) > 0) {
                // A guide down the left of a subgroup, under its parent's fold arrow.
                int gx = contentLeft(s) - INDENT + 3;
                g.fill(gx, y, gx + 1, y + h - AFTER, 0x40FFFFFF);
            }

            boolean shut = folded(s);
            if (header(s) == 0) {
                drawBody(g, font, s, y, h, hover, target, mouseX, mouseY);
                continue;
            }
            Component head = Component.literal(shut ? "> " : "v ").withStyle(ChatFormatting.DARK_GRAY)
                    .append(s.title().copy().withStyle(ChatFormatting.WHITE));
            g.drawString(font, head, contentLeft(s), y + 2, 0xFFFFFF);
            if (s.note() != null) {
                g.drawString(font, s.note().copy().withStyle(ChatFormatting.DARK_GRAY),
                        contentLeft(s) + font.width(head) + 8, y + 2, 0xFFFFFF);
            }
            if (!shut && maxSideways(s) > 0) {
                boolean atStart = sideways(s) <= 0;
                boolean atEnd = sideways(s) >= maxSideways(s);
                g.drawString(font, Component.literal("<").withStyle(atStart ? ChatFormatting.DARK_GRAY
                        : hoverPart(hover, s, LEFT_ARROW) ? ChatFormatting.YELLOW : ChatFormatting.GRAY),
                        arrowX(true) + 2, y + 2, 0xFFFFFF);
                g.drawString(font, Component.literal(">").withStyle(atEnd ? ChatFormatting.DARK_GRAY
                        : hoverPart(hover, s, RIGHT_ARROW) ? ChatFormatting.YELLOW : ChatFormatting.GRAY),
                        arrowX(false) + 2, y + 2, 0xFFFFFF);
            }
            if (shut) continue;

            drawBody(g, font, s, y, h, hover, target, mouseX, mouseY);
        }
        g.disableScissor();

        int max = maxScroll();
        if (max > 0) {
            int track = this.bottom - this.top;
            int bar = Math.max(16, track * track / (track + max));
            int barY = this.top + (int) ((track - bar) * (this.scroll / max));
            g.fill(this.right - 6, this.top, this.right - 2, this.bottom, 0x40000000);
            g.fill(this.right - 6, barY, this.right - 2, barY + bar, 0xFF808080);
        }

        if (this.dragging && this.pressed != null) {
            g.pose().pushPose();
            g.pose().translate(0, 0, 300);
            drawTile(g, this.pressed, mouseX - this.tileW / 2, mouseY - this.tileH / 2, true);
            g.pose().popPose();
        } else if (hover != null && hover.item() != null) {
            Component tip = this.listener.tooltip(hover.item());
            // Split, not drawn as one line: a tooltip's "\n" is only a line break once the text is
            // split, and drawn whole it shows as an LF glyph between the name and the description.
            if (tip != null) g.renderTooltip(font, font.split(tip, 260), mouseX, mouseY);
        }
    }

    /** A section's tiles, its empty text, and the drop marker while dragging. */
    private void drawBody(GuiGraphics g, Font font, Section<T> s, int y, int h, Hit<T> hover,
                          Hit<T> target, int mouseX, int mouseY) {
        if (s.items().isEmpty()) {
            Component empty = s.emptyText() == null ? Component.empty() : s.emptyText();
            g.drawString(font, empty.copy().withStyle(ChatFormatting.DARK_GRAY),
                    contentLeft(s) + 4, y + header(s) + this.tileH / 2 - 4, 0xFFFFFF);
        }
        g.enableScissor(contentLeft(s), Math.max(this.top, y), contentLeft(s) + contentWidth(s),
                Math.min(this.bottom, y + h));
        for (int t = 0; t < s.items().size(); t++) {
            int tx = tileX(s, t);
            int ty = tileY(s, y, t);
            if (tx + this.tileW < contentLeft(s) || tx > contentLeft(s) + contentWidth(s)) continue;
            if (ty + this.tileH < this.top || ty > this.bottom) continue;
            T item = s.items().get(t);
            if (this.dragging && this.keyOf.apply(item).equals(this.keyOf.apply(this.pressed))) {
                outline(g, tx, ty, 0xFF555555);
                continue;
            }
            boolean over = hover != null && hover.item() != null
                    && this.keyOf.apply(hover.item()).equals(this.keyOf.apply(item));
            drawTile(g, item, tx, ty, over);
        }
        if (target != null && target.section() == s && s.acceptsDrops()) {
            int at = insertAt(s, y, mouseX, mouseY);
            int bx = s.items().isEmpty() ? contentLeft(s) : at < s.items().size()
                    ? tileX(s, at) - this.gap / 2 - 1
                    : tileX(s, at - 1) + this.tileW + this.gap / 2 - 1;
            int by = s.items().isEmpty() ? y + header(s) : at < s.items().size()
                    ? tileY(s, y, at) : tileY(s, y, at - 1);
            g.fill(bx, by, bx + 2, by + this.tileH, 0xFFFFFF55);
        }
        g.disableScissor();
    }

    private boolean hoverPart(Hit<T> hover, Section<T> s, int part) {
        return hover != null && hover.section() == s && hover.part() == part;
    }

    /** While dragging, holding the tile near an edge scrolls that way. */
    private void edgeScroll() {
        if (this.mouseY < this.top + 16) this.scroll -= 6;
        else if (this.mouseY > this.bottom - 16) this.scroll += 6;
        if (this.grid) return;
        Hit<T> h = hit(this.mouseX, this.mouseY);
        if (h == null) return;
        if (this.mouseX < contentLeft(h.section()) + 16) setSideways(h.section(), sideways(h.section()) - 8);
        else if (this.mouseX > contentLeft(h.section()) + contentWidth(h.section()) - 16) {
            setSideways(h.section(), sideways(h.section()) + 8);
        }
    }

    private void drawTile(GuiGraphics g, T item, int x, int y, boolean over) {
        boolean chosen = this.selectedKey != null && this.selectedKey.equals(this.keyOf.apply(item));
        g.fill(x, y, x + this.tileW, y + this.tileH, chosen ? 0xFF34344A : over ? 0xFF3A3A3A : 0xFF262626);
        outline(g, x, y, chosen ? 0xFFFFFF55 : over ? 0xFFFFFFFF : 0xFF444444);
        this.painter.paint(g, item, x, y, this.tileW, this.tileH, over);
    }

    private void outline(GuiGraphics g, int x, int y, int colour) {
        g.fill(x, y, x + this.tileW, y + 1, colour);
        g.fill(x, y + this.tileH - 1, x + this.tileW, y + this.tileH, colour);
        g.fill(x, y, x + 1, y + this.tileH, colour);
        g.fill(x + this.tileW - 1, y, x + this.tileW, y + this.tileH, colour);
    }

    /**
     * A section's title from a group path: its own name only. {@code Modded/Magic} reads
     * {@code Magic}, drawn indented inside {@code Modded}; the board shows the nesting, so the
     * title does not have to spell the path out.
     */
    public static Component groupTitle(String path, Component ungrouped) {
        if (path == null || path.isEmpty()) return ungrouped;
        return Component.literal(path.substring(path.lastIndexOf('/') + 1));
    }

    /**
     * Groups in tree order, with every parent present: {@code server}, then everything inside it
     * ({@code server/no}, {@code server/no/deep}), then {@code server-x}. Plain alphabetical order
     * puts {@code server-x} between a group and its subgroups, since "-" sorts before "/". A parent
     * that only holds subgroups gets an empty list, so it still has a header to fold them under.
     */
    public static <V> Map<String, List<V>> asTree(Map<String, List<V>> groups) {
        java.util.TreeMap<String, List<V>> all = new java.util.TreeMap<>(TileBoard::treeCompare);
        groups.forEach((path, items) -> {
            all.merge(path, items, (a, b) -> {
                List<V> both = new ArrayList<>(a);
                both.addAll(b);
                return both;
            });
            for (int cut = path.lastIndexOf('/'); cut > 0; cut = path.lastIndexOf('/', cut - 1)) {
                all.putIfAbsent(path.substring(0, cut), new ArrayList<>());
            }
        });
        return new java.util.LinkedHashMap<>(all);
    }

    private static int treeCompare(String a, String b) {
        String[] x = a.split("/", -1);
        String[] y = b.split("/", -1);
        for (int i = 0; i < Math.min(x.length, y.length); i++) {
            int c = x[i].compareToIgnoreCase(y[i]);
            if (c != 0) return c;
        }
        return Integer.compare(x.length, y.length);
    }

    /** Lists, for building sections. */
    public static <T> List<T> listOf(List<T> items) {
        return new ArrayList<>(items);
    }
}
