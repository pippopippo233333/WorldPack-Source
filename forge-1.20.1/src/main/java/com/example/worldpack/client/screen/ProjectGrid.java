package com.example.worldpack.client.screen;

import com.example.worldpack.client.RemoteIcon;
import com.example.worldpack.core.ModInstall;
import com.example.worldpack.core.ModrinthBrowse;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * Modrinth search results as a grid of tiles, as many at once as the screen holds, like the
 * modpack home page; a project's builds as a grid of wider tiles. Shared by the mod search and the
 * modpack search, which used to keep a copy each of the same one-row-per-result list.
 *
 * <p>Three ways to show, as three boards, because they are different shapes:
 * <ul>
 *   <li><b>Rows</b>, before anything is searched for: labelled rows of tiles that scroll sideways,
 *       as on the modpack home page (Popular, Recently updated, one per category). A row's title
 *       opens the whole of that row as results.
 *   <li><b>Results</b>: a search's matches as a grid, as many at once as fit.
 *   <li><b>Builds</b>: one project's versions, as wider tiles.
 * </ul>
 * The screen forwards its mouse events, and decides what opening a project, opening a row and
 * installing a build do.
 */
final class ProjectGrid {

    /**
     * A project in the results or in a row, or one build in a project's version list. The row is
     * part of the key, since one project can be in several rows at once.
     */
    record Entry(ModrinthBrowse.Project project, ModrinthBrowse.Release release, String row) {
        String key() {
            return this.project != null ? this.row + "/p:" + this.project.slug() : "r:" + this.release.fileName();
        }
    }

    /** One labelled row: the search that fills it, with nothing typed. */
    record Row(String key, Component title, ModrinthBrowse.Sort sort, String category) {
    }

    /** Rows are filled four searches at a time, not twenty at once. */
    private static final ExecutorService ROW_FETCH = Executors.newFixedThreadPool(4, r -> {
        Thread thread = new Thread(r, "worldpack-browse-row");
        thread.setDaemon(true);
        return thread;
    });

    private static final int PROJECT_W = 100;
    private static final int PROJECT_H = 86;

    /** Where "you already have this build" is checked, or null where it means nothing (modpacks). */
    private final Path gameDir;
    private final Runnable changed;
    private final TileBoard<Entry> projects;
    private final TileBoard<Entry> builds;
    private final TileBoard<Entry> rows;
    private final List<Entry> shown = new ArrayList<>();
    private boolean listingBuilds;
    private boolean showingRows;

    private List<Row> rowSpecs = List.of();
    /** Each row's projects once they have arrived, kept so coming back to the rows asks nothing. */
    private final Map<String, List<ModrinthBrowse.Project>> rowItems = new HashMap<>();
    private final Set<String> rowFailed = new HashSet<>();
    private final Set<String> rowAsked = new HashSet<>();
    /** The last page each row has, and whether Modrinth has more after it. */
    private final Map<String, Integer> rowPage = new HashMap<>();
    private final Set<String> rowMore = new HashSet<>();
    private BiFunction<Row, Integer, ModrinthBrowse.Results> rowFetch;
    /** How far a row goes, in pages: about two hundred tiles, past which a search is the better tool. */
    private static final int ROW_PAGES = 10;

    /**
     * @param open    a project was clicked: open its page
     * @param install a build was double-clicked
     * @param changed the selection changed, so the screen's buttons may need updating
     */
    ProjectGrid(Path gameDir, Consumer<ModrinthBrowse.Project> open, Consumer<Row> openRow,
                Runnable install, Runnable changed) {
        this.gameDir = gameDir;
        this.changed = changed;
        this.projects = new TileBoard<>(PROJECT_W, PROJECT_H, 6, true, Entry::key,
                this::paintProject, new TileBoard.Listener<>() {
                    @Override
                    public void selected(Entry item) {
                        changed.run();
                        if (item.project() != null) open.accept(item.project());
                    }

                    @Override
                    public void activated(Entry item) {
                    }

                    @Override
                    public Component tooltip(Entry item) {
                        return projectTip(item.project());
                    }
                });
        this.rows = new TileBoard<>(PROJECT_W, PROJECT_H, 6, false, Entry::key,
                this::paintProject, new TileBoard.Listener<>() {
                    @Override
                    public void selected(Entry item) {
                        changed.run();
                        open.accept(item.project());
                    }

                    @Override
                    public void activated(Entry item) {
                    }

                    @Override
                    public Component tooltip(Entry item) {
                        return projectTip(item.project());
                    }

                    @Override
                    public void rowNearEnd(TileBoard.Section<Entry> section) {
                        moreFor(section.key());
                    }

                    @Override
                    public boolean headerClicked(TileBoard.Section<Entry> section) {
                        for (Row r : ProjectGrid.this.rowSpecs) {
                            if (r.key().equals(section.key())) openRow.accept(r);
                        }
                        return true;
                    }
                });
        this.builds = new TileBoard<>(156, 38, 6, true, Entry::key, this::paintBuild,
                new TileBoard.Listener<>() {
                    @Override
                    public void selected(Entry item) {
                        changed.run();
                    }

                    @Override
                    public void activated(Entry item) {
                        install.run();
                    }
                });
    }

    private TileBoard<Entry> board() {
        return this.showingRows ? this.rows : this.listingBuilds ? this.builds : this.projects;
    }

    void setBounds(int left, int top, int right, int bottom) {
        this.projects.setBounds(left, top, right, bottom);
        this.builds.setBounds(left, top, right, bottom);
        this.rows.setBounds(left, top, right, bottom);
    }

    // ------------------------------------------------------------------ rows

    boolean showingRows() {
        return this.showingRows;
    }

    /**
     * Shows the labelled rows, and asks Modrinth for those not already here.
     *
     * @param fetch one row's search, run off the render thread; null when Modrinth was not reached
     */
    void showRows(List<Row> specs, BiFunction<Row, Integer, ModrinthBrowse.Results> fetch) {
        this.showingRows = true;
        this.listingBuilds = false;
        this.rowSpecs = specs;
        this.rowFetch = fetch;
        this.rowFailed.clear();
        for (Row r : specs) {
            if (this.rowItems.containsKey(r.key())) continue;
            fetchRow(r, 0);
        }
        buildRows();
    }

    /** One page of one row, off the render thread, added to what the row already has. */
    private void fetchRow(Row r, int page) {
        if (!this.rowAsked.add(r.key())) return;
        BiFunction<Row, Integer, ModrinthBrowse.Results> fetch = this.rowFetch;
        ROW_FETCH.execute(() -> {
            ModrinthBrowse.Results found = fetch.apply(r, page);
            Minecraft.getInstance().execute(() -> {
                this.rowAsked.remove(r.key());
                if (found == null) {
                    if (page == 0) this.rowFailed.add(r.key());
                } else {
                    List<ModrinthBrowse.Project> all = new ArrayList<>(
                            page == 0 ? List.of() : this.rowItems.getOrDefault(r.key(), List.of()));
                    // A project can move between pages while they are being read; once is enough.
                    Set<String> have = new HashSet<>();
                    for (ModrinthBrowse.Project p : all) have.add(p.slug());
                    for (ModrinthBrowse.Project p : found.projects()) if (have.add(p.slug())) all.add(p);
                    this.rowItems.put(r.key(), all);
                    this.rowPage.put(r.key(), page);
                    if (found.hasNext() && page + 1 < ROW_PAGES) this.rowMore.add(r.key());
                    else this.rowMore.remove(r.key());
                }
                if (this.showingRows) buildRows();
            });
        });
    }

    /** A row scrolled near its end: its next page, if Modrinth has one and it is not on its way. */
    private void moreFor(String key) {
        if (!this.showingRows || this.rowFetch == null || !this.rowMore.contains(key)) return;
        for (Row r : this.rowSpecs) {
            if (r.key().equals(key)) fetchRow(r, this.rowPage.getOrDefault(key, 0) + 1);
        }
    }

    private void buildRows() {
        List<TileBoard.Section<Entry>> sections = new ArrayList<>();
        for (Row r : this.rowSpecs) {
            List<Entry> items = new ArrayList<>();
            for (ModrinthBrowse.Project p : this.rowItems.getOrDefault(r.key(), List.of())) {
                items.add(new Entry(p, null, r.key()));
            }
            Component empty = Component.translatable(this.rowFailed.contains(r.key())
                    ? "worldpack.browse.row_failed"
                    : this.rowItems.containsKey(r.key()) ? "worldpack.tiles.no_match" : "worldpack.browse.row_loading");
            sections.add(new TileBoard.Section<>(r.key(), r.title(),
                    Component.translatable("worldpack.browse.see_all"), items, false, empty));
        }
        this.rows.setSections(sections);
    }

    private void show() {
        board().setSections(List.of(new TileBoard.Section<>("results", Component.empty(), null,
                new ArrayList<>(this.shown), false, Component.empty())));
    }

    void setProjects(List<ModrinthBrowse.Project> found) {
        this.showingRows = false;
        this.listingBuilds = false;
        this.shown.clear();
        for (ModrinthBrowse.Project p : found) this.shown.add(new Entry(p, null, ""));
        this.projects.select(null);
        this.projects.scrollToTop();
        show();
    }

    void addProjects(List<ModrinthBrowse.Project> found) {
        for (ModrinthBrowse.Project p : found) this.shown.add(new Entry(p, null, ""));
        show();
    }

    void setVersions(List<ModrinthBrowse.Release> all) {
        this.showingRows = false;
        this.listingBuilds = true;
        this.shown.clear();
        for (ModrinthBrowse.Release r : all) this.shown.add(new Entry(null, r, ""));
        this.builds.select(null);
        this.builds.scrollToTop();
        show();
    }

    /** Selects the tile for this project, if it is in the results or the rows. */
    void select(ModrinthBrowse.Project project) {
        if (this.showingRows) {
            for (TileBoard.Section<Entry> s : this.rows.sections()) {
                for (Entry e : s.items()) {
                    if (e.project().slug().equals(project.slug())) {
                        this.rows.select(e);
                        return;
                    }
                }
            }
            return;
        }
        for (Entry e : this.shown) {
            if (e.project() != null && e.project().slug().equals(project.slug())) {
                this.projects.select(e);
                return;
            }
        }
    }

    Entry getSelected() {
        return board().selected();
    }

    double getScrollAmount() {
        return board().scrollAmount();
    }

    void setScrollAmount(double amount) {
        board().setScrollAmount(amount);
    }

    /** Whether the last tiles are in view, so the next batch is wanted. */
    boolean nearEnd() {
        return !this.showingRows && !this.listingBuilds && this.projects.nearEnd();
    }

    void render(GuiGraphics g, int mouseX, int mouseY) {
        board().render(g, mouseX, mouseY);
    }

    boolean mouseClicked(double mx, double my, int button) {
        return board().mouseClicked(mx, my, button);
    }

    boolean mouseDragged(double mx, double my, int button) {
        return board().mouseDragged(mx, my, button);
    }

    boolean mouseReleased(double mx, double my, int button) {
        return board().mouseReleased(mx, my, button);
    }

    boolean mouseScrolled(double mx, double my, double sideways, double amount) {
        return board().mouseScrolled(mx, my, sideways, amount);
    }

    private static Component projectTip(ModrinthBrowse.Project project) {
        String blurb = project.description() == null ? "" : project.description();
        var tip = Component.literal(project.title()).withStyle(ChatFormatting.WHITE);
        if (!blurb.isBlank()) tip.append(Component.literal("\n" + blurb).withStyle(ChatFormatting.GRAY));
        // Declared telemetry, advertisements or paid features. Shown, never filtered on - Modrinth
        // will not accept the negation as a facet, so the reader decides.
        if (!project.disclosures().isEmpty()) {
            tip.append(Component.literal("\n" + String.join(", ", project.disclosures()))
                    .withStyle(ChatFormatting.GOLD));
        }
        return tip;
    }

    /**
     * One project: its icon, how many run it, its name, who made it. The description is in the
     * tooltip and on its page; a tile has room for what tells results apart at a glance.
     */
    private void paintProject(GuiGraphics g, Entry e, int x, int y, int w, int h, boolean hovered) {
        Font font = Minecraft.getInstance().font;
        ModrinthBrowse.Project p = e.project();
        // Asked for while drawing and never before: results nobody scrolls to cost nothing.
        ResourceLocation icon = RemoteIcon.get(p.iconUrl());
        if (icon != null) {
            g.blit(icon, x + 4, y + 4, 32, 32, 0.0F, 0.0F, 1, 1, 1, 1);
        } else {
            g.fill(x + 4, y + 4, x + 36, y + 36, 0xFF3A3A3A);
            String letter = p.title().isEmpty() ? "?" : p.title().substring(0, 1).toUpperCase(Locale.ROOT);
            g.drawCenteredString(font, letter, x + 20, y + 16, 0xFFAAAAAA);
        }
        g.drawString(font, Component.literal(downloads(p.downloads())).withStyle(ChatFormatting.GRAY),
                x + 40, y + 6, 0xFFFFFF, false);
        if (!p.disclosures().isEmpty()) {
            g.drawString(font, Component.literal("!").withStyle(ChatFormatting.GOLD),
                    x + w - 8, y + 6, 0xFFFFFF, false);
        }
        List<FormattedCharSequence> title =
                font.split(Component.literal(p.title()).withStyle(ChatFormatting.WHITE), w - 8);
        for (int i = 0; i < Math.min(2, title.size()); i++) {
            g.drawString(font, title.get(i), x + 4, y + 40 + i * 10, 0xFFFFFF, false);
        }
        PackListScreen.line(g, Component.literal(p.author()).withStyle(ChatFormatting.DARK_GRAY),
                x + 4, y + h - 13, w - 8, 0xFFFFFF);
    }

    /** One build: its name, its file, and, for a mod, whether that file is already on this disk. */
    private void paintBuild(GuiGraphics g, Entry e, int x, int y, int w, int h, boolean hovered) {
        Font font = Minecraft.getInstance().font;
        ModrinthBrowse.Release r = e.release();
        boolean have = this.gameDir != null && ModInstall.onDisk(this.gameDir, r.fileName());
        Component kind = Component.literal(r.stable() ? "release" : r.type())
                .withStyle(r.stable() ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
        int kindWidth = font.width(kind);
        g.drawString(font, kind, x + w - kindWidth - 4, y + 4, 0xFFFFFF, false);
        PackListScreen.line(g, Component.literal(r.name())
                        .withStyle(have ? ChatFormatting.DARK_GRAY : ChatFormatting.WHITE),
                x + 4, y + 4, w - 12 - kindWidth, 0xFFFFFF);
        PackListScreen.line(g, Component.literal(r.fileName()).withStyle(ChatFormatting.DARK_GRAY),
                x + 4, y + 15, w - 8, 0xFFFFFF);
        if (have) {
            PackListScreen.line(g, Component.translatable("worldpack.browse.have")
                    .withStyle(ChatFormatting.DARK_GRAY), x + 4, y + 26, w - 8, 0xFFFFFF);
        }
    }

    /** 12,635,693 is not a number anybody reads. 12.6M is. */
    static String downloads(long n) {
        if (n >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format(Locale.ROOT, "%.1fk", n / 1_000.0);
        return Long.toString(n);
    }
}
