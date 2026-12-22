package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.RemoteIcon;
import com.example.worldpack.core.HomeData;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.ModrinthHome;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Playtime;
import com.example.worldpack.core.Recommender;
import com.example.worldpack.core.Storage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The modpack home page: rows of big tiles, the first of them chosen for this player.
 *
 * <h2>Where "for you" comes from</h2>
 *
 * <p>From this machine only: the playtime of each installed pack ({@link Playtime}), the mods those
 * packs hold, and the likes, hides and openings kept in {@code home.json}. {@link Recommender} turns
 * that into a ranking. What is asked of Modrinth ({@link ModrinthHome}) is the same for every player
 * on this loader and version - newest, updated, popular, per category, and what a candidate modpack
 * embeds - so nothing about the player's taste is ever sent.
 *
 * <h2>Drawing only</h2>
 *
 * <p>The rows are worked out on a worker thread and handed over whole; this class lays them out,
 * scrolls them, and turns clicks into the existing pieces - {@link ProjectDetailsScreen} for a tile,
 * {@link ModpackBrowseScreen} for a search or a whole row, {@link ModpackInstaller} for an install.
 *
 * <p>Platform differences, the only lines that may differ between the two trees: the order of
 * {@code super.render}, the {@code EditBox} tick, and {@code mouseScrolled}'s signature.
 */
public class ModpackHomeScreen extends Screen {

    private static final int TILE = 64;
    private static final int TILE_W = 76;
    private static final int GAP = 8;
    private static final int TILE_H = TILE + 26;
    private static final int ROW_H = 14 + TILE_H + 10;
    private static final int TOP = 52;

    /** How long the rows are reused when the page is opened again in the same session. */
    private static final long REUSE_MS = 10 * 60 * 1000L;

    /** One tile. */
    record Tile(ModrinthBrowse.Project project, String meta, String why) {
    }

    /** One row, and where its "More" goes - or null when it has nowhere to go. */
    record Row(String title, String subtitle, List<Tile> tiles, ModrinthBrowse.Sort sort,
               String category) {
    }

    /** What the last open of the page built, so going back and forth costs nothing. */
    private static List<Row> lastRows;
    private static long lastBuilt;

    private final Screen parent;
    private final Path gameDir;
    private final String loader;
    private final String mcVersion;

    private EditBox searchBox;
    private String query = "";
    private List<Row> rows = new ArrayList<>();
    private double scroll;
    private boolean busy;
    private Component status = Component.empty();
    private int asked;

    /** Liked and hidden this session, so a click shows at once without re-reading the file. */
    private final Set<String> liked = new HashSet<>();

    public ModpackHomeScreen(Screen parent) {
        super(Component.translatable("worldpack.home.title"));
        this.parent = parent;
        this.gameDir = WorldPackMod.gameDir();
        this.loader = PackTransfer.Platform.current().loader();
        this.mcVersion = PackTransfer.Platform.current().minecraft();
    }

    /** Forgets the rows, so the next open builds them again: after an install or a session. */
    public static void stale() {
        lastRows = null;
    }

    @Override
    protected void init() {
        this.searchBox = new EditBox(this.font, this.width / 2 - 154, 24, 170, 20, this.searchBox,
                Component.translatable("worldpack.modpacks.search"));
        this.searchBox.setValue(this.query);
        this.searchBox.setResponder(v -> this.query = v);
        addWidget(this.searchBox);

        addRenderableWidget(Button.builder(Component.translatable("worldpack.modpacks.go"),
                        b -> search())
                .bounds(this.width / 2 + 20, 24, 64, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.home.refresh"),
                        b -> {
                            stale();
                            build();
                        })
                .bounds(this.width / 2 + 88, 24, 66, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.home.browse_all"),
                        b -> this.minecraft.setScreen(new ModpackBrowseScreen(this)))
                .bounds(this.width / 2 - 154, this.height - 24, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.elsewhere.button"),
                        b -> this.minecraft.setScreen(new GetElsewhereScreen(this, this.query,
                                GetElsewhereScreen.Target.MODPACK)))
                .bounds(this.width / 2 - 50, this.height - 24, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.back"), b -> onClose())
                .bounds(this.width / 2 + 54, this.height - 24, 100, 20).build());

        if (lastRows != null && System.currentTimeMillis() - lastBuilt < REUSE_MS) {
            this.rows = lastRows;
        } else if (!this.busy && this.rows.isEmpty()) {
            build();
        }
        HomeData.Player player = HomeData.player(this.gameDir);
        this.liked.clear();
        this.liked.addAll(player.liked.keySet());
    }

    // ------------------------------------------------------------------ building

    private void build() {
        if (this.busy) return;
        this.busy = true;
        this.status = Component.translatable("worldpack.home.loading").withStyle(ChatFormatting.GRAY);
        int ticket = ++this.asked;
        Thread worker = new Thread(() -> {
            try {
                List<Row> built = rows(ticket);
                this.minecraft.execute(() -> {
                    if (ticket != this.asked) return;
                    this.busy = false;
                    if (built == null) {
                        this.status = Component.translatable("worldpack.modpacks.unreachable")
                                .withStyle(ChatFormatting.RED);
                        return;
                    }
                    this.rows = built;
                    lastRows = built;
                    lastBuilt = System.currentTimeMillis();
                    this.status = Component.empty();
                });
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.warn("The modpack home page could not be built: {}", e.toString());
                this.minecraft.execute(() -> {
                    this.busy = false;
                    this.status = Component.translatable("worldpack.modpacks.failed")
                            .withStyle(ChatFormatting.RED);
                });
            }
        }, "worldpack-modpack-home");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Everything on the page, worked out on the worker thread. Shows the plain rows as soon as they
     * arrive and adds the personal ones once the mod lists are in.
     *
     * @return null when Modrinth could not be reached at all
     */
    private List<Row> rows(int ticket) {
        long today = HomeData.today();
        HomeData.Player player = HomeData.player(this.gameDir);
        List<LoadoutProfile> packs = Storage.loadProfiles(this.gameDir);
        Set<String> names = new HashSet<>();
        for (LoadoutProfile p : packs) names.add(p.name);
        HomeData.noticePacks(this.gameDir, names);
        player = HomeData.player(this.gameDir);

        Map<String, String> sources = new LinkedHashMap<>();
        for (LoadoutProfile p : packs) {
            if (p.source != null && p.source.startsWith("modrinth:")) {
                sources.put(p.name, p.source.substring("modrinth:".length()));
            }
        }
        ModrinthHome.fillCategories(this.gameDir, sources.values());
        HomeData.Cache cache = HomeData.cache(this.gameDir);

        Map<String, Playtime.Total> time = Playtime.all(this.gameDir,
                this.gameDir.resolve("saves"), player);
        List<Recommender.Installed> installed = new ArrayList<>();
        for (LoadoutProfile p : packs) {
            Playtime.Total t = time.get(p.name.toLowerCase(Locale.ROOT));
            String slug = sources.getOrDefault(p.name, "");
            installed.add(new Recommender.Installed(p.name, Recommender.keys(p.enabledMods),
                    slug.isEmpty() ? List.of() : cache.categories.getOrDefault(slug, List.of()),
                    slug, t == null ? 0 : t.minutes(), t == null ? 0 : t.lastDay(),
                    t == null ? 0 : t.firstSeen()));
        }
        Set<String> installedSlugs = new HashSet<>(sources.values());
        Recommender.Taste taste = Recommender.taste(installed, player, today);

        // The generic questions, the same for everyone on this loader and version.
        ModrinthBrowse.Results newest = ModrinthHome.row(this.loader, this.mcVersion,
                ModrinthBrowse.Sort.NEWEST, "");
        if (newest == null) return null;
        ModrinthBrowse.Results updated = ModrinthHome.row(this.loader, this.mcVersion,
                ModrinthBrowse.Sort.UPDATED, "");
        ModrinthBrowse.Results popular = ModrinthHome.row(this.loader, this.mcVersion,
                ModrinthBrowse.Sort.DOWNLOADS, "");
        List<String> categories = taste.favourites(2);
        if (categories.isEmpty()) categories = List.of("adventure", "technology", "magic");
        Map<String, ModrinthBrowse.Results> byCategory = new LinkedHashMap<>();
        for (String c : categories) {
            ModrinthBrowse.Results r = ModrinthHome.row(this.loader, this.mcVersion,
                    ModrinthBrowse.Sort.FOLLOWS, c);
            if (r != null) byCategory.put(c, r);
        }

        // The plain rows first, so the page fills in seconds even when the mod lists below take
        // longer - the first open asks Modrinth about a hundred modpacks' contents.
        List<Row> early = plainRows(newest, updated, popular, byCategory, player, Map.of(), today);
        this.minecraft.execute(() -> {
            if (ticket != this.asked) return;
            this.rows = early;
            this.status = Component.translatable("worldpack.home.personal")
                    .withStyle(ChatFormatting.GRAY);
        });

        Map<String, ModrinthBrowse.Project> pool = new LinkedHashMap<>();
        for (ModrinthBrowse.Results r : List.of(newest, updated == null ? newest : updated,
                popular == null ? newest : popular)) {
            for (ModrinthBrowse.Project p : r.projects()) pool.putIfAbsent(p.slug(), p);
        }
        for (ModrinthBrowse.Results r : byCategory.values()) {
            for (ModrinthBrowse.Project p : r.projects()) pool.putIfAbsent(p.slug(), p);
        }

        // What each candidate embeds - public facts, cached - so overlap can be measured here.
        ModrinthHome.fillMods(this.gameDir, pool.values());
        cache = HomeData.cache(this.gameDir);
        List<Recommender.Candidate> candidates = new ArrayList<>();
        for (ModrinthBrowse.Project p : pool.values()) {
            candidates.add(new Recommender.Candidate(p, ModrinthHome.modKeys(cache, p)));
        }
        List<Recommender.Scored> ranked = Recommender.rank(candidates, installed, player, today);
        Map<String, Recommender.Scored> scoreOf = new HashMap<>();
        for (Recommender.Scored s : ranked) scoreOf.put(s.candidate().project().slug(), s);

        List<Row> out = new ArrayList<>();
        boolean history = !taste.isEmpty() || !player.liked.isEmpty()
                || Recommender.mostPlayed(installed, today) != null;
        if (history) {
            List<Tile> tiles = new ArrayList<>();
            for (Recommender.Scored s : ranked) {
                if (tiles.size() >= 12) break;
                tiles.add(new Tile(s.candidate().project(), categoriesOf(s.candidate().project()),
                        s.why()));
            }
            if (!tiles.isEmpty()) {
                out.add(new Row("Recommended for you", "from your playtime and likes", tiles,
                        null, null));
            }
        }

        Recommender.Installed most = Recommender.mostPlayed(installed, today);
        if (most != null) {
            List<Tile> tiles = new ArrayList<>();
            for (Recommender.Scored s : Recommender.like(most, candidates, player, installedSlugs)) {
                if (tiles.size() >= 12) break;
                tiles.add(new Tile(s.candidate().project(), s.shared() + " mods in common",
                        s.why()));
            }
            if (tiles.size() >= 3) {
                out.add(new Row("Because you played " + most.name() + " ("
                        + Math.max(1, most.minutes() / 60) + " h)", "shares the most mods",
                        tiles, null, null));
            }
        }

        out.addAll(plainRows(newest, updated, popular, byCategory, player, scoreOf, today));
        return out;
    }

    /** The rows that are the same for everybody apart from hidden packs and the reasons shown. */
    private static List<Row> plainRows(ModrinthBrowse.Results newest,
                                       ModrinthBrowse.Results updated,
                                       ModrinthBrowse.Results popular,
                                       Map<String, ModrinthBrowse.Results> byCategory,
                                       HomeData.Player player,
                                       Map<String, Recommender.Scored> scoreOf, long today) {
        List<Row> out = new ArrayList<>();
        boolean allNew = true;
        List<Tile> fresh = new ArrayList<>();
        for (ModrinthBrowse.Project p : newest.projects()) {
            if (player.hidden.containsKey(p.slug())) continue;
            long created = Recommender.day(p.created());
            if (created > 0 && today - created > 7) allNew = false;
            fresh.add(new Tile(p, "released " + Recommender.ago(today - created), why(scoreOf, p)));
        }
        out.add(new Row(allNew ? "New this week" : "Newest", "newest modpacks first", fresh,
                ModrinthBrowse.Sort.NEWEST, ""));

        if (updated != null) out.add(plain("Recently updated", "freshly updated", updated,
                player, scoreOf, today, ModrinthBrowse.Sort.UPDATED, ""));
        if (popular != null) out.add(plain("Popular right now", "most downloaded", popular,
                player, scoreOf, today, ModrinthBrowse.Sort.DOWNLOADS, ""));
        for (Map.Entry<String, ModrinthBrowse.Results> e : byCategory.entrySet()) {
            out.add(plain(Recommender.title(e.getKey()), "most followed", e.getValue(), player,
                    scoreOf, today, ModrinthBrowse.Sort.FOLLOWS, e.getKey()));
        }
        return out;
    }

    private static Row plain(String title, String subtitle, ModrinthBrowse.Results results,
                             HomeData.Player player, Map<String, Recommender.Scored> scoreOf,
                             long today, ModrinthBrowse.Sort sort, String category) {
        List<Tile> tiles = new ArrayList<>();
        for (ModrinthBrowse.Project p : results.projects()) {
            if (player.hidden.containsKey(p.slug())) continue;
            String meta = sort == ModrinthBrowse.Sort.UPDATED
                    ? "updated " + Recommender.ago(today - Recommender.day(p.updated()))
                    : Recommender.shortNumber(p.downloads()) + " downloads";
            tiles.add(new Tile(p, meta, why(scoreOf, p)));
        }
        return new Row(title, subtitle, tiles, sort, category);
    }

    private static String why(Map<String, Recommender.Scored> scoreOf, ModrinthBrowse.Project p) {
        Recommender.Scored s = scoreOf.get(p.slug());
        return s == null ? "" : s.why();
    }

    private static String categoriesOf(ModrinthBrowse.Project p) {
        List<String> names = new ArrayList<>();
        for (String c : p.categories()) {
            if (names.size() >= 2) break;
            names.add(Recommender.title(c));
        }
        return String.join(", ", names);
    }

    // ------------------------------------------------------------------ acting

    private void search() {
        this.minecraft.setScreen(new ModpackBrowseScreen(this, this.query,
                ModrinthBrowse.Sort.RELEVANCE, ""));
    }

    private void open(Tile tile) {
        ModrinthBrowse.Project p = tile.project();
        HomeData.react(this.gameDir, "open", p.slug(), p.title(), p.categories());
        this.minecraft.setScreen(ProjectDetailsScreen.forProject(this, p, true,
                "Install newest build", () -> install(p),
                () -> this.minecraft.setScreen(ModpackBrowseScreen.versionsOf(this, p)),
                tile.why()));
    }

    private void toggleLike(ModrinthBrowse.Project p) {
        if (this.liked.remove(p.slug())) {
            HomeData.unreact(this.gameDir, "like", p.slug());
        } else {
            this.liked.add(p.slug());
            HomeData.react(this.gameDir, "like", p.slug(), p.title(), p.categories());
        }
        // The rows stay as they are; the like counts from the next Refresh, so a tile does not
        // jump away from under the mouse that just clicked it.
    }

    private void hide(ModrinthBrowse.Project p) {
        HomeData.react(this.gameDir, "hide", p.slug(), p.title(), p.categories());
        this.liked.remove(p.slug());
        List<Row> kept = new ArrayList<>();
        for (Row row : this.rows) {
            List<Tile> tiles = new ArrayList<>();
            for (Tile t : row.tiles()) if (!t.project().slug().equals(p.slug())) tiles.add(t);
            kept.add(new Row(row.title(), row.subtitle(), tiles, row.sort(), row.category()));
        }
        this.rows = kept;
        lastRows = kept;
        this.status = Component.translatable("worldpack.home.hidden", p.title())
                .withStyle(ChatFormatting.GRAY);
    }

    private void install(ModrinthBrowse.Project project) {
        if (this.busy) return;
        this.busy = true;
        this.status = Component.translatable("worldpack.modpacks.working", project.title())
                .withStyle(ChatFormatting.GRAY);
        Thread worker = new Thread(() -> {
            Component message;
            try {
                message = ModpackInstaller.install(this.gameDir, this.loader, this.mcVersion,
                        project, null, line -> this.minecraft.execute(() -> {
                            if (this.busy) this.status = line;
                        })).message();
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.warn("Modpack install failed: {}", e.toString());
                message = Component.translatable("worldpack.modpacks.failed")
                        .withStyle(ChatFormatting.RED);
            }
            Component done = message;
            this.minecraft.execute(() -> {
                this.busy = false;
                this.status = done;
                // An installed modpack is no longer something to recommend.
                stale();
                if (this.parent instanceof PackListScreen packs) packs.refreshFromDisk();
            });
        }, "worldpack-modpack-install");
        worker.setDaemon(true);
        worker.start();
    }

    // ------------------------------------------------------------------ layout

    private int bottom() {
        return this.height - 40;
    }

    private int perRow() {
        return Math.max(1, Math.min(10, (this.width - 40 + GAP) / (TILE_W + GAP)));
    }

    private int left() {
        int n = perRow();
        return (this.width - (n * TILE_W + (n - 1) * GAP)) / 2;
    }

    private int maxScroll() {
        return Math.max(0, this.rows.size() * ROW_H - (bottom() - TOP));
    }

    /** Shared by the per-tree {@code mouseScrolled}. */
    boolean scrollBy(double amount) {
        this.scroll = Math.max(0, Math.min(maxScroll(), this.scroll - amount * 24));
        return true;
    }

    /** What is under the mouse: a tile, and which part of it. */
    private record Hit(Row row, Tile tile, int part) {
        static final int OPEN = 0;
        static final int LIKE = 1;
        static final int HIDE = 2;
        static final int MORE = 3;
    }

    private Hit hit(double mx, double my) {
        if (my < TOP || my >= bottom()) return null;
        int n = perRow();
        int x0 = left();
        for (int r = 0; r < this.rows.size(); r++) {
            Row row = this.rows.get(r);
            int y = TOP + r * ROW_H - (int) this.scroll;
            if (row.sort() != null) {
                int moreX = x0 + n * TILE_W + (n - 1) * GAP - this.font.width("More >");
                if (my >= y && my < y + 10 && mx >= moreX && mx < moreX + this.font.width("More >")) {
                    return new Hit(row, null, Hit.MORE);
                }
            }
            int ty = y + 14;
            if (my < ty || my >= ty + TILE_H) continue;
            for (int i = 0; i < Math.min(n, row.tiles().size()); i++) {
                int tx = x0 + i * (TILE_W + GAP);
                if (mx < tx || mx >= tx + TILE_W) continue;
                Tile tile = row.tiles().get(i);
                int ix = tx + (TILE_W - TILE) / 2;
                if (my >= ty + 2 && my < ty + 13) {
                    if (mx >= ix + TILE - 11 && mx < ix + TILE) return new Hit(row, tile, Hit.HIDE);
                    if (mx >= ix + TILE - 23 && mx < ix + TILE - 12) {
                        return new Hit(row, tile, Hit.LIKE);
                    }
                }
                return new Hit(row, tile, Hit.OPEN);
            }
        }
        return null;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        Hit h = hit(mx, my);
        if (h == null || button != 0) return false;
        switch (h.part()) {
            case Hit.LIKE -> toggleLike(h.tile().project());
            case Hit.HIDE -> hide(h.tile().project());
            case Hit.MORE -> this.minecraft.setScreen(new ModpackBrowseScreen(this, "",
                    h.row().sort(), h.row().category()));
            default -> open(h.tile());
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if ((key == 257 || key == 335) && this.searchBox.isFocused()) {
            search();
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    // ------------------------------------------------------------------ drawing

    /** Draws the page; called from the per-tree {@code render} after or before the background. */
    void drawPage(GuiGraphics g, int mouseX, int mouseY, float partial) {
        this.searchBox.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, Component.translatable("worldpack.home.heading",
                        this.title, "neoforge".equalsIgnoreCase(this.loader) ? "NeoForge"
                                : "Forge", this.mcVersion),
                this.width / 2, 8, 0xFFFFFF);

        // Rows can shrink under the scroll - a hidden pack, a resize, a rebuild.
        this.scroll = Math.min(this.scroll, maxScroll());
        Hit hover = hit(mouseX, mouseY);
        int n = perRow();
        int x0 = left();
        int rowWidth = n * TILE_W + (n - 1) * GAP;
        g.enableScissor(0, TOP, this.width, bottom());
        for (int r = 0; r < this.rows.size(); r++) {
            Row row = this.rows.get(r);
            int y = TOP + r * ROW_H - (int) this.scroll;
            if (y + ROW_H < TOP || y > bottom()) continue;
            g.drawString(this.font, Component.literal(row.title()).withStyle(ChatFormatting.WHITE),
                    x0, y, 0xFFFFFF);
            g.drawString(this.font, Component.literal(row.subtitle())
                            .withStyle(ChatFormatting.DARK_GRAY),
                    x0 + this.font.width(row.title()) + 8, y, 0xFFFFFF);
            if (row.sort() != null) {
                boolean on = hover != null && hover.row() == row && hover.part() == Hit.MORE;
                g.drawString(this.font, Component.literal("More >").withStyle(on
                                ? ChatFormatting.YELLOW : ChatFormatting.GRAY),
                        x0 + rowWidth - this.font.width("More >"), y, 0xFFFFFF);
            }
            int ty = y + 14;
            if (row.tiles().isEmpty()) {
                g.drawString(this.font, Component.translatable("worldpack.home.empty_row")
                        .withStyle(ChatFormatting.DARK_GRAY), x0, ty + 4, 0xFFFFFF);
            }
            for (int i = 0; i < Math.min(n, row.tiles().size()); i++) {
                Tile tile = row.tiles().get(i);
                boolean over = hover != null && hover.tile() == tile;
                drawTile(g, tile, x0 + i * (TILE_W + GAP), ty, over, over ? hover.part() : -1);
            }
        }
        g.disableScissor();

        if (this.rows.isEmpty() && this.busy) {
            g.drawCenteredString(this.font, this.status, this.width / 2, TOP + 40, 0xFFFFFF);
        } else {
            g.drawCenteredString(this.font, this.status, this.width / 2, this.height - 36, 0xFFFFFF);
        }

        if (hover != null && hover.tile() != null) {
            Component tip = switch (hover.part()) {
                case Hit.LIKE -> Component.translatable(this.liked.contains(
                        hover.tile().project().slug()) ? "worldpack.home.unlike"
                        : "worldpack.home.like");
                case Hit.HIDE -> Component.translatable("worldpack.home.hide");
                default -> hover.tile().why().isEmpty() ? null
                        : Component.literal(hover.tile().why());
            };
            if (tip != null) g.renderTooltip(this.font, tip, mouseX, mouseY);
        }
    }

    private void drawTile(GuiGraphics g, Tile tile, int x, int y, boolean over, int part) {
        ModrinthBrowse.Project p = tile.project();
        g.fill(x, y, x + TILE_W, y + TILE_H, over ? 0xFF3A3A3A : 0xFF262626);
        int border = over ? 0xFFFFFFFF : 0xFF444444;
        g.fill(x, y, x + TILE_W, y + 1, border);
        g.fill(x, y + TILE_H - 1, x + TILE_W, y + TILE_H, border);
        g.fill(x, y, x + 1, y + TILE_H, border);
        g.fill(x + TILE_W - 1, y, x + TILE_W, y + TILE_H, border);

        int ix = x + (TILE_W - TILE) / 2;
        int iy = y + 2;
        ResourceLocation icon = RemoteIcon.get(p.iconUrl());
        if (icon != null) {
            g.blit(icon, ix, iy, TILE, TILE, 0.0F, 0.0F, 1, 1, 1, 1);
        } else {
            g.fill(ix, iy, ix + TILE, iy + TILE, colour(p.slug()));
            String letter = p.title().isEmpty() ? "?" : p.title().substring(0, 1)
                    .toUpperCase(Locale.ROOT);
            g.drawCenteredString(this.font, letter, ix + TILE / 2, iy + TILE / 2 - 4, 0xFFFFFF);
        }

        boolean isLiked = this.liked.contains(p.slug());
        if (over || isLiked) {
            int lx = ix + TILE - 23;
            g.fill(lx, iy, lx + 11, iy + 11, part == Hit.LIKE ? 0xE0505050 : 0xC0000000);
            g.drawCenteredString(this.font, Component.literal("\u2764").withStyle(isLiked
                    ? ChatFormatting.RED : ChatFormatting.GRAY), lx + 6, iy + 2, 0xFFFFFF);
        }
        if (over) {
            int hx = ix + TILE - 11;
            g.fill(hx, iy, hx + 11, iy + 11, part == Hit.HIDE ? 0xE0505050 : 0xC0000000);
            g.drawCenteredString(this.font, Component.literal("\u2716")
                    .withStyle(ChatFormatting.GRAY), hx + 6, iy + 2, 0xFFFFFF);
        }

        g.drawString(this.font, this.font.plainSubstrByWidth(p.title(), TILE_W - 4),
                x + 2, y + TILE + 4, 0xFFFFFF);
        g.drawString(this.font, Component.literal(this.font.plainSubstrByWidth(tile.meta(),
                        TILE_W - 4)).withStyle(ChatFormatting.GRAY),
                x + 2, y + TILE + 14, 0xFFFFFF);
    }

    /** A steady colour per project, for the square shown until its icon arrives. */
    private static int colour(String slug) {
        int h = slug.hashCode();
        int r = 60 + ((h >> 16) & 0x5F);
        int gr = 60 + ((h >> 8) & 0x5F);
        int b = 60 + (h & 0x5F);
        return 0xFF000000 | (r << 16) | (gr << 8) | b;
    }

    @Override
    public void tick() {
        this.searchBox.tick();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        drawPage(g, mouseX, mouseY, partial);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        return scrollBy(delta) || super.mouseScrolled(mouseX, mouseY, delta);
    }
}
