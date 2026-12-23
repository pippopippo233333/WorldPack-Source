package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.Icons;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.Groups;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.OtherGame;
import com.example.worldpack.core.PackConfigs;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.TileOrder;
import com.example.worldpack.core.Tutorial;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The screen Singleplayer now opens: a list of packs, with worlds one level inside.
 *
 * <p>This replaced a flat world list with a pack filter on it. The flat version made the pack feel
 * like a tag on a world, when the relationship is the other way round — a pack is a set of mods and
 * worlds live in it, and switching pack is the expensive operation that costs a relaunch. Putting
 * packs first makes that structure visible instead of implied.
 *
 * <p>Groups exist at both levels: packs are grouped here, worlds are grouped inside a pack. A group
 * may contain other groups without limit — see {@link Groups} — so this list is a tree of folder
 * rows with packs inside them, and the filter above it walks that tree rather than naming one flat
 * category.
 *
 * <p>Since 0.4.0TC-121 the packs are tiles, one row per group as on the modpack home page
 * ({@link TileBoard}). A tile is dragged to change its place, or into another row to change its
 * group; the order is kept in {@link TileOrder}, the group on the pack as before.
 */
public class PackListScreen extends Screen implements DiskBackedScreen {

    private final Screen parent;

    /** One tile: a pack, or with {@code pack == null} the worlds that belong to no pack. */
    record PackTile(LoadoutProfile pack, Elsewhere from) {
        PackTile(LoadoutProfile pack) {
            this(pack, null);
        }

        /** Whether the pack is in another instance. */
        boolean other() {
            return this.from != null;
        }

        String key() {
            // Two instances can have a pack of the same name.
            if (other()) return "o:" + this.from.place().folder() + ":" + this.pack.name.toLowerCase(Locale.ROOT);
            return this.pack == null ? "\u0000none" : "p:" + this.pack.name.toLowerCase(Locale.ROOT);
        }
    }

    /** Another instance, its packs, and how many worlds each has: see {@link OtherGame}. */
    record Elsewhere(OtherGame.Place place, List<LoadoutProfile> packs, Map<String, Integer> worlds) {
    }

    static final int TILE_W = 84;
    static final int ICON = 56;
    static final int TILE_H = ICON + 36;

    private EditBox searchBox;
    /** Made on the first init and kept, so scroll, selection and folded rows survive a return. */
    private TileBoard<PackTile> board;
    /** What the last drag did or refused, under the tiles. */
    private Component status = Component.empty();
    private Button openButton;
    private Button modsButton;
    private Button groupButton;
    private Button deleteButton;
    private Button duplicateButton;
    private Button reloadButton;

    private String search = "";
    /** Every group in use, parent folders included, for the settings screen's picker. */
    private List<String> groups = List.of();

    private List<LoadoutProfile> packs = new ArrayList<>();
    /**
     * Whether each pack is the one on disk, worked out once per refresh.
     *
     * <p>This used to be asked inside {@code render}, so every visible row re-answered it sixty
     * times a second. The answer needs the mods folder and the pack's stored files, and on a large
     * imported modpack - 1266 files - that made the screen crawl while the game itself was fine.
     * Nothing here changes without something calling {@link #refreshFromDisk}, so once is enough.
     */
    private final Map<String, Boolean> loadedCache = new HashMap<>();
    private List<ModJar> jars = List.of();
    /** How many worlds sit in each pack, keyed lowercase; used for the second line of a row. */
    private final Map<String, Integer> worldCounts = new HashMap<>();
    private int unassignedWorlds;
    /** Every other instance that has packs. */
    private List<Elsewhere> elsewhere = List.of();

    public PackListScreen(Screen parent) {
        super(Component.translatable("worldpack.packs.title"));
        this.parent = parent;
    }

    private TileBoard<PackTile> makeBoard() {
        return new TileBoard<>(TILE_W, TILE_H, 8, false, PackTile::key, this::paintTile,
                new TileBoard.Listener<>() {
                    @Override
                    public void selected(PackTile item) {
                        updateButtons();
                    }

                    @Override
                    public void activated(PackTile item) {
                        openPack();
                    }

                    @Override
                    public boolean canDrag(PackTile item) {
                        return item.pack() != null && !item.other() && PackListScreen.this.search.isBlank();
                    }

                    @Override
                    public void dropped(PackTile item, TileBoard.Section<PackTile> from,
                                        TileBoard.Section<PackTile> to, int index) {
                        drop(item, to, index);
                    }

                    @Override
                    public Component tooltip(PackTile item) {
                        if (item.pack() == null) {
                            return Component.translatable("worldpack.packs.unassigned_tag");
                        }
                        return item.pack().description == null || item.pack().description.isBlank()
                                ? null : Component.literal(item.pack().description);
                    }
                });
    }

    /** Off the render thread: Windows takes about a second to make a shortcut. */
    private void desktopIcon(Button button) {
        button.active = false;
        Thread worker = new Thread(() -> {
            String problem = com.example.worldpack.core.PackIcons.createLast(WorldPackMod.gameDir());
            this.minecraft.execute(() -> {
                button.active = problem != null;
                if (problem == null) com.example.worldpack.client.PackPictures.refresh();
                if (problem == null) button.setMessage(Component.translatable("worldpack.desktop.done"));
                else this.status = Component.translatable(problem);
            });
        }, "worldpack-desktop-icon");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    protected void init() {
        if (this.board == null) this.board = makeBoard();
        reloadData();

        this.searchBox = new EditBox(this.font, this.width / 2 - 100, 22, 200, 20, this.searchBox,
                Component.translatable("selectWorld.search"));
        this.searchBox.setValue(this.search);
        this.searchBox.setResponder(v -> {
            this.search = v;
            refreshList();
        });
        addWidget(this.searchBox);

        // Top right rather than the button grid below, which is already three rows of three with
        // nothing to spare - and which is all about the selected pack, where this is not.
        addRenderableWidget(Button.builder(Component.literal("?"),
                        b -> this.minecraft.setScreen(new TutorialScreen(this)))
                .bounds(this.width - 24, 4, 20, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.tutorial.button")))
                .build());

        // Top left, opposite the help button: resource packs and shaders belong to the instance,
        // not to the selected pack, so they stay out of the button grid below.
        addRenderableWidget(Button.builder(Component.translatable("worldpack.content.button"),
                        b -> this.minecraft.setScreen(new ContentBrowseScreen(this,
                                com.example.worldpack.core.PackContent.Kind.RESOURCE_PACK)))
                .bounds(4, 4, 110, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.content.button_tip")))
                .build());

        // Under it, about the instance's files too. Narrower when the search box would be in the way.
        addRenderableWidget(Button.builder(Component.translatable("worldpack.clean.button"),
                        b -> this.minecraft.setScreen(new CleanModsScreen(this)))
                .bounds(4, 26, Math.min(104, this.width / 2 - 108), 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.clean.button_tip")))
                .build());

        // Beside the help button for the same reason: it leaves this instance's packs altogether.
        OtherGame.Game other = OtherGame.other();
        if (other != null) {
            addRenderableWidget(Button.builder(Component.literal(
                                    com.example.worldpack.core.DependencyChecker.platformName(other.loader().id())),
                            b -> this.minecraft.setScreen(new OtherGameScreen(this, other)))
                    .bounds(this.width - 98, 4, 70, 20)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.translatable("worldpack.other_game.tip", other.label())))
                    .build());
        }

        // Across from Clean up mods: one icon for whatever pack was last, so not in the grid either.
        if (com.example.worldpack.core.PackIcons.supported()) {
            int w = Math.min(104, this.width / 2 - 108);
            addRenderableWidget(Button.builder(Component.translatable("worldpack.desktop.button"), this::desktopIcon)
                    .bounds(this.width - 4 - w, 26, w, 20)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.translatable("worldpack.desktop.last_tip")))
                    .build());
        }

        this.board.setBounds(8, 48, this.width - 8, this.height - 102);

        // Four across rather than three, to fit Reload without taking a row off the list. 74 wide
        // with a 4px gap fills exactly the same 308 the three 100s did.
        this.openButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.packs.open"), b -> openPack())
                .bounds(this.width / 2 - 154, this.height - 88, 74, 20).build());

        this.modsButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.button.loadout"), b -> editMods())
                .bounds(this.width / 2 - 76, this.height - 88, 74, 20).build());

        this.groupButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.packs.settings"), b -> editSettings())
                .bounds(this.width / 2 + 2, this.height - 88, 74, 20).build());

        this.reloadButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.packs.reload"), b -> reloadPack())
                .bounds(this.width / 2 + 80, this.height - 88, 74, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.packs.reload_tip")))
                .build());

        // Three rows of three. Export and Import are instance-level rather than about the selected
        // pack, so they sit on their own row instead of crowding the ones that act on a selection.
        addRenderableWidget(Button.builder(Component.translatable("worldpack.button.new_pack"), b -> newPack())
                .bounds(this.width / 2 - 154, this.height - 64, 100, 20).build());

        this.duplicateButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.packs.duplicate"), b -> duplicatePack())
                .bounds(this.width / 2 - 50, this.height - 64, 100, 20).build());

        this.deleteButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.packs.delete"), b -> deletePack())
                .bounds(this.width / 2 + 54, this.height - 64, 100, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.export.button"),
                        b -> this.minecraft.setScreen(new ExportScreen(this, this.packs, this.jars)))
                .bounds(this.width / 2 - 154, this.height - 40, 74, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.import.button"),
                        b -> this.minecraft.setScreen(new ImportScreen(this)))
                .bounds(this.width / 2 - 76, this.height - 40, 74, 20).build());

        // Getting a whole pack from somewhere else belongs beside export and import: the other two
        // are the local halves of the same idea. Four slots on the 74-wide grid the row above uses,
        // because a fourth button on a three-slot row lands on top of one that is already there -
        // and the one it landed on was Back, which is not a button anybody can afford to lose.
        addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.modpacks.button"),
                        b -> this.minecraft.setScreen(new ModpackHomeScreen(this)))
                .bounds(this.width / 2 + 2, this.height - 40, 74, 20).build());

        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 80, this.height - 40, 74, 20).build());

        refreshList();
        setInitialFocus(this.searchBox);

        // Shown once, ever. Almost nobody clicks a question mark unprompted, and this mod is one
        // whose whole point is invisible until somebody watches a pack switch happen.
        if (Tutorial.shouldOpen(WorldPackMod.gameDir())) {
            Tutorial.markSeen(WorldPackMod.gameDir());
            this.minecraft.setScreen(new TutorialScreen(this));
        }
    }

    // ---------------------------------------------------------------- data

    private void reloadData() {
        long started = System.nanoTime();
        Path gameDir = WorldPackMod.gameDir();
        this.jars = ModFolderScanner.scan(gameDir);
        this.packs = new ArrayList<>(Storage.loadProfiles(gameDir));

        List<Elsewhere> found = new ArrayList<>();
        for (OtherGame.Place place : OtherGame.everywhere(gameDir)) {
            List<LoadoutProfile> theirs = OtherGame.packs(place.folder());
            if (!theirs.isEmpty()) found.add(new Elsewhere(place, theirs, OtherGame.worlds(place.folder())));
        }
        this.elsewhere = found;

        this.loadedCache.clear();
        for (LoadoutProfile p : this.packs) {
            this.loadedCache.put(p.name.toLowerCase(Locale.ROOT),
                    LoadoutApplier.matchesDisk(p, this.jars));
        }

        this.worldCounts.clear();
        this.unassignedWorlds = 0;
        try {
            LevelStorageSource source = this.minecraft.getLevelSource();
            LevelStorageSource.LevelCandidates candidates = source.findLevelCandidates();
            if (!candidates.isEmpty()) {
                for (LevelSummary s : source.loadLevelSummaries(candidates).join()) {
                    WorldRecord r = Storage.loadWorldRecord(gameDir, s.getLevelId());
                    // A world naming a pack that is not there any more is cut loose here rather
                    // than merely displayed as such. Counting it against a pack with no row left it
                    // invisible: not in the unassigned bucket, and not under any pack either.
                    // Deleting a pack does this too, but a pack file can also vanish without us —
                    // hand-deleted, or lost to a launcher syncing the instance.
                    if (r.profile != null && !r.profile.isBlank() && !packExists(r.profile)) {
                        Storage.orphanWorld(gameDir, r);
                    }
                    if (r.profile == null || r.profile.isBlank()) {
                        this.unassignedWorlds++;
                    } else {
                        this.worldCounts.merge(r.profile.toLowerCase(Locale.ROOT), 1, Integer::sum);
                    }
                }
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not count worlds per pack", e);
        }

        TreeSet<String> paths = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (LoadoutProfile p : this.packs) {
            String path = p.groupPath();
            if (!path.isEmpty()) paths.add(path);
        }
        // Expanded so that every folder on the way to a group counts as a group in its own right;
        // otherwise a filter could never stop at "Modded" when the only pack is in "Modded/Magic".
        this.groups = Groups.expand(paths);

        // Said out loud when it is slow enough to be felt. This screen has been the source of two
        // separate performance problems, and both were found by measuring rather than guessing.
        long ms = (System.nanoTime() - started) / 1_000_000;
        if (ms > 100) {
            WorldPackMod.LOGGER.info("Rebuilding the pack list took {}ms ({} pack(s), {} jar(s))",
                    ms, this.packs.size(), this.jars.size());
        }
    }

    /** Re-read everything from disk; called by child screens after they change something. */
    @Override
    public void refreshFromDisk() {
        reloadData();
        refreshList();
    }

    /**
     * Lays the packs out: one row per group, Ungrouped first, each in the order they were dragged
     * into. A search shows one row of matches instead; a search asks for the packs that match,
     * not for the rows they happen to be filed in.
     */
    private void refreshList() {
        if (this.board == null) return;
        String q = this.search.toLowerCase(Locale.ROOT).trim();
        List<LoadoutProfile> ordered = TileOrder.sort(this.packs, TileOrder.packs(WorldPackMod.gameDir()),
                p -> p.name);
        List<TileBoard.Section<PackTile>> sections = new ArrayList<>();

        if (!q.isEmpty()) {
            List<PackTile> found = new ArrayList<>();
            for (LoadoutProfile p : ordered) if (matches(q, p)) found.add(new PackTile(p));
            for (Elsewhere e : this.elsewhere) {
                for (LoadoutProfile p : e.packs()) if (matches(q, p)) found.add(new PackTile(p, e));
            }
            sections.add(new TileBoard.Section<>("search", Component.translatable("worldpack.tiles.results"),
                    Component.translatable("worldpack.tiles.count_packs", found.size()), found, false,
                    Component.translatable("worldpack.tiles.no_match")));
            this.board.setSections(sections);
            updateButtons();
            return;
        }

        Map<String, List<PackTile>> byGroup = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<PackTile> ungrouped = new ArrayList<>();
        for (LoadoutProfile p : ordered) {
            String path = p.groupPath();
            if (path.isEmpty()) ungrouped.add(new PackTile(p));
            else byGroup.computeIfAbsent(path, k -> new ArrayList<>()).add(new PackTile(p));
        }
        // The worlds that belong to no pack, at the end of the first row, when there are any.
        boolean bucket = this.unassignedWorlds > 0;
        if (bucket) ungrouped.add(new PackTile(null));

        // Only when something is in it, or nothing is anywhere (it then says there are no packs).
        // A pack made or moved out of a group brings it back.
        if (!ungrouped.isEmpty() || byGroup.isEmpty()) {
            int count = bucket ? ungrouped.size() - 1 : ungrouped.size();
            sections.add(new TileBoard.Section<>("", Component.translatable("worldpack.tiles.ungrouped"),
                    Component.translatable("worldpack.tiles.count_packs", count), ungrouped, true,
                    Component.translatable(this.packs.isEmpty() ? "worldpack.tiles.no_packs"
                            : "worldpack.tiles.drop_here")));
        }
        for (Map.Entry<String, List<PackTile>> e : TileBoard.asTree(byGroup).entrySet()) {
            boolean onlySubgroups = e.getValue().isEmpty();
            sections.add(new TileBoard.Section<>(e.getKey(), TileBoard.groupTitle(e.getKey(), null),
                    onlySubgroups ? null : Component.translatable("worldpack.tiles.count_packs", e.getValue().size()),
                    e.getValue(), true, onlySubgroups ? null : Component.empty()));
        }
        // The other instances', last and a row each: opening one restarts into that instance, and they
        // are arranged there, so nothing is dragged in or out.
        for (Elsewhere e : this.elsewhere) {
            List<PackTile> theirs = new ArrayList<>();
            for (LoadoutProfile p : e.packs()) theirs.add(new PackTile(p, e));
            String name = e.place().name();
            String label = e.place().game().label();
            sections.add(new TileBoard.Section<>("\u0000" + e.place().folder(),
                    Component.literal(name.equalsIgnoreCase(label) ? name : name + " (" + label + ")"),
                    Component.translatable("worldpack.tiles.count_packs", theirs.size()), theirs, false,
                    Component.empty()));
        }
        this.board.setSections(sections);
        updateButtons();
    }

    /**
     * A pack dropped into a row: into another group, and to a new place.
     *
     * <p>The group goes on the pack, as when it is typed in Settings; a modpack's own pack is not
     * ours to edit, so it keeps its group, and only the order changes. The order of every pack is
     * written whole, from the rows as they now stand.
     */
    private void drop(PackTile item, TileBoard.Section<PackTile> to, int index) {
        LoadoutProfile pack = item.pack();
        if (pack == null) return;
        Path gameDir = WorldPackMod.gameDir();
        this.status = Component.empty();
        if (!pack.groupPath().equalsIgnoreCase(to.key())) {
            if (pack.readOnly) {
                this.status = Component.translatable("worldpack.tiles.preset_group", pack.name)
                        .withStyle(ChatFormatting.GOLD);
                return;
            }
            pack.group = to.key();
            Storage.saveProfile(gameDir, pack);
        }
        List<String> order = new ArrayList<>();
        for (TileBoard.Section<PackTile> s : this.board.sections()) {
            List<PackTile> items = new ArrayList<>(s.items());
            items.removeIf(t -> t.pack() == null || t.other() || t.key().equals(item.key()));
            if (s == to) items.add(Math.min(index, items.size()), item);
            for (PackTile t : items) order.add(t.pack().name);
        }
        TileOrder.setPacks(gameDir, order);
        refreshFromDisk();
    }

    /** One pack tile: its icon, its name, what it holds, and whether it is the one running. */
    private void paintTile(GuiGraphics g, PackTile item, int x, int y, int w, int h, boolean hovered) {
        LoadoutProfile pack = item.pack();
        int ix = x + (w - ICON) / 2;
        if (pack == null) {
            Icons.draw(g, "item:minecraft:map", ix, y + 3, ICON);
        } else {
            Icons.drawPack(g, pack.icon, ix, y + 3, ICON);
        }
        Component name = pack == null
                ? Component.translatable("worldpack.pack.none").withStyle(ChatFormatting.GRAY)
                // Aqua marks a pack shipped by the modpack, which cannot be edited in place.
                : Component.literal(pack.name).withStyle(pack.readOnly ? ChatFormatting.AQUA : ChatFormatting.WHITE);
        line(g, name, x + 3, y + ICON + 6, w - 6, 0xFFFFFF);
        line(g, item.other() ? otherContents(item) : contentsLine(pack), x + 3, y + ICON + 16, w - 6, 0x808080);
        line(g, item.other() ? otherTag(item) : statusTag(pack), x + 3, y + ICON + 26, w - 6, 0xFFFFFF);
    }

    private static Component otherContents(PackTile item) {
        return Component.translatable("worldpack.packs.line", item.pack().enabledMods.size(),
                item.from().worlds().getOrDefault(item.pack().name.toLowerCase(Locale.ROOT), 0));
    }

    /** Which game the pack is for, where this instance's packs say whether they are loaded. */
    private static Component otherTag(PackTile item) {
        return Component.literal(com.example.worldpack.core.DependencyChecker.platformName(
                item.from().place().game().loader().id())).withStyle(ChatFormatting.LIGHT_PURPLE);
    }

    /** One line of a tile, cut to its width. */
    static void line(GuiGraphics g, Component text, int x, int y, int width, int colour) {
        var font = net.minecraft.client.Minecraft.getInstance().font;
        List<net.minecraft.util.FormattedCharSequence> lines = font.split(text, width);
        if (!lines.isEmpty()) g.drawString(font, lines.get(0), x, y, colour, false);
    }

    private boolean matches(String q, LoadoutProfile p) {
        return p.name.toLowerCase(Locale.ROOT).contains(q)
                || p.groupOrDefault().toLowerCase(Locale.ROOT).contains(q)
                || p.description.toLowerCase(Locale.ROOT).contains(q)
                // Searching by a mod you want finds the packs that have it, which is how you look
                // for "the pack with Create in it" without remembering what you called it.
                || p.enabledMods.stream().anyMatch(m -> m.toLowerCase(Locale.ROOT).contains(q));
    }

    // ---------------------------------------------------------------- row text

    /** Second line of a row: what the pack holds. */
    public Component contentsLine(LoadoutProfile pack) {
        if (pack == null) {
            return Component.translatable("worldpack.packs.unassigned_line", this.unassignedWorlds);
        }
        int worlds = this.worldCounts.getOrDefault(pack.name.toLowerCase(Locale.ROOT), 0);
        return Component.translatable("worldpack.packs.line", pack.enabledMods.size(), worlds);
    }

    /**
     * Third line of a row: whether this pack is the one running.
     *
     * <p>Worth its own line because it is the only thing on the screen that costs time — opening a
     * world in the loaded pack is instant, and any other pack means a relaunch first.
     */
    public Component statusTag(LoadoutProfile pack) {
        if (pack == null) {
            return Component.translatable("worldpack.packs.unassigned_tag").withStyle(ChatFormatting.DARK_GRAY);
        }
        // Read, never computed: this runs for every row of every frame.
        return this.loadedCache.getOrDefault(pack.name.toLowerCase(Locale.ROOT), Boolean.TRUE)
                ? Component.translatable("worldpack.packs.loaded").withStyle(ChatFormatting.GREEN)
                : Component.translatable("worldpack.packs.needs_restart").withStyle(ChatFormatting.GOLD);
    }

    // ---------------------------------------------------------------- actions

    /** What a double-click on a row does; same as the Open button. */
    public void activateSelected() {
        openPack();
    }

    /** The selected tile, or null. */
    private PackTile selectedTile() {
        return this.board == null ? null : this.board.selected();
    }

    /** The selected pack of this game; null for another instance's and the worlds-without-a-pack tile. */
    private LoadoutProfile selectedPack() {
        PackTile t = selectedTile();
        return t == null || t.other() ? null : t.pack();
    }

    private void openPack() {
        PackTile t = selectedTile();
        if (t == null) return;
        if (t.other()) {
            this.minecraft.setScreen(new OtherGameScreen(this, t.from().place(), t.pack()));
            return;
        }
        this.minecraft.setScreen(new WorldPackScreen(this, t.pack()));
    }

    private void editMods() {
        LoadoutProfile pack = selectedPack();
        if (pack == null) return;
        this.minecraft.setScreen(new ProfileEditScreen(this, pack.name, this.jars, this.packs));
    }

    /**
     * Re-applies the selected pack and restarts the game.
     *
     * <p>For the case the rest of the mod has no answer to: the jars in {@code mods/} changed while
     * the game was running. Updating a mod, adding one by hand, or letting a launcher re-sync the
     * folder all leave this session running one set of jars while the disk holds another, and
     * WorldPack's usual "does this pack match the disk?" check cannot help — it compares the pack to
     * the disk, and both of those have moved on together. The old answer was to quit and start again
     * from the launcher.
     *
     * <p>So this deliberately does <b>not</b> ask whether a switch is needed. It writes the plan for
     * the pack as things now stand and hands it to the same helper a pack switch uses, which waits
     * for this process to die and starts the game again. An unchanged pack produces a plan with no
     * renames in it, and that is a perfectly good outcome: the helper still relaunches, which is the
     * other half of what the button is for.
     *
     * <p>Nothing about this can toggle mods without a restart. It is the restart, done from inside
     * the game rather than from the launcher.
     */
    private void reloadPack() {
        LoadoutProfile pack = selectedPack();
        if (pack == null) return;

        List<LoadoutApplier.Rename> renames = LoadoutApplier.plan(pack, this.jars);
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (!confirmed) {
                this.minecraft.setScreen(this);
                return;
            }
            Runnable[] go = new Runnable[1];
            go[0] = () -> {
                boolean scheduled = LoadoutApplier.scheduleAndQuit(WorldPackMod.gameDir(), pack, "",
                        this.jars, () -> this.minecraft.stop());
                // scheduleAndQuit only returns when it could not write the plan, in which case
                // nothing has happened and the game is still running.
                if (!scheduled) WorldPackScreen.showRefusal(this, go[0]);
            };
            go[0].run();
        }, Component.translatable("worldpack.packs.reload_title", pack.name),
                Component.translatable("worldpack.packs.reload_body", pack.name,
                        LoadoutApplier.describe(renames)),
                Component.translatable("worldpack.packs.reload_confirm"),
                CommonComponents.GUI_CANCEL));
    }

    private void editSettings() {
        LoadoutProfile pack = selectedPack();
        if (pack == null || pack.readOnly) return;
        this.minecraft.setScreen(new PackSettingsScreen(this, pack, this.groups));
    }

    private void newPack() {
        this.minecraft.setScreen(new NewPackScreen(this, this.jars, this.packs, pack -> {
            refreshFromDisk();
            this.minecraft.setScreen(this);
        }));
    }

    /**
     * Copies the selected pack, configs and all.
     *
     * <p>Allowed on a preset, which is the whole point: a preset cannot be edited, so duplicating it
     * is how a player takes a pack the author shipped and makes one of their own from it. That was
     * already possible through New pack -> "Start from: preset", but nothing about that button says
     * copy, and the only Copy in the mod was the one on the world list.
     */
    private void duplicatePack() {
        LoadoutProfile pack = selectedPack();
        if (pack == null) return;

        LoadoutProfile copy = pack.copyAs(nextName(pack.name));
        Storage.saveProfile(WorldPackMod.gameDir(), copy);
        // Configs are keyed by pack name, so they do not follow copyAs on their own.
        PackConfigs.copyPack(WorldPackMod.gameDir(), pack.name, copy.name);
        refreshFromDisk();
    }

    /** First free "<name> 2", "<name> 3", ... so duplicating twice never collides. */
    private String nextName(String source) {
        String base = source.replaceAll("\\s+\\d+$", "").trim();
        if (base.isEmpty()) base = "Pack";
        for (int n = 2; ; n++) {
            String candidate = base + " " + n;
            boolean taken = this.packs.stream().anyMatch(p -> Storage.sameName(p.name, candidate));
            if (!taken) return candidate;
        }
    }

    private boolean packExists(String name) {
        return this.packs.stream().anyMatch(p -> p.name.equalsIgnoreCase(name));
    }

    /**
     * Points every world that named {@code from} at {@code to}, for a pack that was renamed.
     *
     * <p>Worlds store the pack's name, so without this a rename would leave all of them orphaned.
     */
    public void repointWorlds(String from, String to) {
        Path gameDir = WorldPackMod.gameDir();
        forEachWorld(record -> {
            if (from.equalsIgnoreCase(record.profile)) {
                record.profile = to;
                Storage.saveWorldRecord(gameDir, record);
            }
        });
    }

    /** Walks every save's record. Reading them needs the client's level source, not just a path. */
    private void forEachWorld(java.util.function.Consumer<WorldRecord> action) {
        Path gameDir = WorldPackMod.gameDir();
        try {
            LevelStorageSource source = this.minecraft.getLevelSource();
            LevelStorageSource.LevelCandidates candidates = source.findLevelCandidates();
            if (candidates.isEmpty()) return;
            for (LevelSummary s : source.loadLevelSummaries(candidates).join()) {
                action.accept(Storage.loadWorldRecord(gameDir, s.getLevelId()));
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not read the world records", e);
        }
    }

    /** Cuts every world that named this pack loose, before the pack file goes. */
    private void orphanWorldsOf(String packName) {
        Path gameDir = WorldPackMod.gameDir();
        try {
            LevelStorageSource source = this.minecraft.getLevelSource();
            LevelStorageSource.LevelCandidates candidates = source.findLevelCandidates();
            if (candidates.isEmpty()) return;
            for (LevelSummary s : source.loadLevelSummaries(candidates).join()) {
                WorldRecord r = Storage.loadWorldRecord(gameDir, s.getLevelId());
                if (packName.equalsIgnoreCase(r.profile)) Storage.orphanWorld(gameDir, r);
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not release the worlds that used pack '{}'", packName, e);
        }
    }

    /**
     * Deletes the selected pack, or the selected preset.
     *
     * <p>Presets were exempt for a long time, on the grounds that they belong to the modpack author
     * rather than to the player. That reasoning holds for <em>editing</em> one — an edit would be
     * silently undone by the next modpack update — but not for deleting: importing three
     * {@code .worldpack} files leaves a list of presets nobody wants, and "you may not tidy up your
     * own instance" is not a defensible position. So it is allowed, and the confirmation says the
     * one thing that is genuinely different about a preset, which is that a modpack update can put
     * it back.
     *
     * <p>Either way, packs copied from the one being deleted are untouched: a duplicate is a
     * separate file with its own copy of the configs, so nothing about it points here.
     */
    private void deletePack() {
        LoadoutProfile pack = selectedPack();
        if (pack == null) return;

        int worlds = this.worldCounts.getOrDefault(pack.name.toLowerCase(Locale.ROOT), 0);
        // Deleting a pack never touches a world. Saying so matters: "delete pack" reads like it
        // might take the worlds with it, and that fear is exactly what stops people tidying up.
        Component body = pack.readOnly
                ? Component.translatable(worlds == 0
                        ? "worldpack.packs.delete_body_preset"
                        : "worldpack.packs.delete_body_preset_worlds", pack.name, worlds)
                : Component.translatable(worlds == 0
                        ? "worldpack.packs.delete_body"
                        : "worldpack.packs.delete_body_worlds", pack.name, worlds);

        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) {
                orphanWorldsOf(pack.name);
                if (pack.readOnly) Storage.deletePreset(WorldPackMod.gameDir(), pack);
                else Storage.deleteProfile(WorldPackMod.gameDir(), pack);
                refreshFromDisk();
            }
            this.minecraft.setScreen(this);
        }, Component.translatable(pack.readOnly
                ? "worldpack.packs.delete_title_preset"
                : "worldpack.packs.delete_title"), body,
                Component.translatable("worldpack.packs.delete"), CommonComponents.GUI_CANCEL));
    }

    public void updateButtons() {
        PackTile selected = selectedTile();
        boolean any = selected != null;
        boolean realPack = any && selected.pack() != null && !selected.other();
        boolean editable = realPack && !selected.pack().readOnly;

        if (this.openButton != null) this.openButton.active = any;
        if (this.modsButton != null) this.modsButton.active = realPack;
        // A pack shipped by the modpack is not ours to edit in place.
        if (this.groupButton != null) this.groupButton.active = editable;
        // Deleting a preset is allowed where editing it is not: an edit would be undone by the next
        // modpack update, where a deletion is the player clearing out their own instance.
        if (this.deleteButton != null) this.deleteButton.active = realPack;
        // Duplicating a preset is allowed for the same reason: the copy is the player's.
        if (this.duplicateButton != null) this.duplicateButton.active = realPack;
        // Reload works on a preset too - it applies a pack, and a preset is a pack you cannot edit.
        if (this.reloadButton != null) this.reloadButton.active = realPack;
    }

    // ---------------------------------------------------------------- plumbing


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        drawPage(g, mouseX, mouseY, partial);
    }

    /** Everything but the background and the buttons, shared by both trees' {@code render}. */
    private void drawPage(GuiGraphics g, int mouseX, int mouseY, float partial) {
        this.board.render(g, mouseX, mouseY);
        this.searchBox.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFF);
        if (!this.status.getString().isEmpty()) {
            g.drawCenteredString(this.font, this.status, this.width / 2, this.height - 100, 0xFFFFFF);
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        return this.board.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return this.board.mouseDragged(mx, my, button) || super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        return this.board.mouseReleased(mx, my, button) || super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        return this.board.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
                || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.searchBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.searchBox.charTyped(c, mods) || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent == null ? new TitleScreen() : this.parent);
    }
}
