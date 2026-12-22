package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.ClientEvents;
import com.example.worldpack.client.Icons;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.Groups;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.TileOrder;
import com.example.worldpack.core.WorldCopier;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;

/**
 * The Singleplayer screen, replaced.
 *
 * <p>Shows the worlds of <b>one pack</b>, reached from {@link PackListScreen}. Adds a <b>group</b>
 * filter for sorting worlds within the pack, a per-world <b>Mods</b> button and a per-world
 * <b>Settings</b> button. Search is kept from vanilla and widened to match a world's group too.
 *
 * <p>Worlds that need vanilla's own careful handling — backups, format conversion, symlink warnings
 * — are handed back to {@link SelectWorldScreen} rather than half-reimplemented here. Getting a
 * backup prompt wrong loses somebody's world, and that is not a trade worth making for a tidier
 * button layout.
 *
 * <p>Since 0.4.0TC-121 the worlds are tiles in rows, one per group, like the pack list: dragged to
 * reorder, or into another row to change group. Each tile shows the world's own screenshot unless
 * it was given an icon.
 */
public class WorldPackScreen extends Screen implements DiskBackedScreen {

    /** Line prefix for each entry in the missing-mods warning. */
    private static final String BULLET = "\n  - ";

    private static final DateFormat DATE_FORMAT = new SimpleDateFormat();
    private static final int TILE_W = 84;
    private static final int ICON = 56;
    private static final int TILE_H = ICON + 36;

    private final Screen parent;
    private EditBox searchBox;
    /** Made on the first init and kept, like the pack list's. */
    private TileBoard<LevelSummary> board;
    private Component status = Component.empty();
    private Button playButton;
    private Button loadoutButton;
    private Button settingsButton;
    private Button deleteButton;
    private Button copyButton;

    /**
     * The pack whose worlds these are, or {@code null} for the bucket of worlds with no pack.
     *
     * <p>Fixed for the life of the screen: it is chosen in the pack list, which is what makes the
     * pack feel like a place you are inside rather than a filter you happen to have set.
     */
    private final LoadoutProfile pack;

    private String search = "";
    /** Every world group in use, parent folders included, for the settings screen's picker. */
    private List<String> groups = List.of();

    private List<LevelSummary> summaries = new ArrayList<>();
    private final Map<String, WorldRecord> records = new LinkedHashMap<>();
    private List<ModJar> jars = List.of();
    private List<LoadoutProfile> profiles = List.of();

    public WorldPackScreen(Screen parent, LoadoutProfile pack) {
        super(pack == null
                ? Component.translatable("worldpack.pack.none")
                : Component.literal(pack.name));
        this.parent = parent;
        this.pack = pack;
    }

    private static String keyOf(LevelSummary s) {
        return "w:" + s.getLevelId();
    }

    private TileBoard<LevelSummary> makeBoard() {
        return new TileBoard<>(TILE_W, TILE_H, 8, false, WorldPackScreen::keyOf, this::paintTile,
                new TileBoard.Listener<>() {
                    @Override
                    public void selected(LevelSummary item) {
                        updateButtons();
                    }

                    @Override
                    public void activated(LevelSummary item) {
                        activateSelected();
                    }

                    @Override
                    public boolean canDrag(LevelSummary item) {
                        return WorldPackScreen.this.search.isBlank();
                    }

                    @Override
                    public void dropped(LevelSummary item, TileBoard.Section<LevelSummary> from,
                                        TileBoard.Section<LevelSummary> to, int index) {
                        drop(item, to, index);
                    }

                    @Override
                    public Component tooltip(LevelSummary item) {
                        return item.getInfo();
                    }
                });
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

        this.board.setBounds(8, 48, this.width - 8, this.height - 90);

        this.playButton = addRenderableWidget(Button.builder(Component.translatable("selectWorld.select"),
                        b -> withSelected(this::play))
                .bounds(this.width / 2 - 154, this.height - 84, 100, 20).build());

        // In the "belongs to no pack" bucket this button becomes the way into a pack, because
        // there is no pack here to edit and putting the world somewhere is the only thing anyone
        // came to this screen to do. Double-clicking a row does the same, but a route with no
        // button is a route nobody finds.
        boolean orphans = this.pack == null;
        this.loadoutButton = addRenderableWidget(Button.builder(
                        Component.translatable(orphans ? "worldpack.orphan.button" : "worldpack.button.loadout"),
                        b -> {
                            if (orphans) withSelected(this::openOrphan);
                            else openMods();
                        })
                .bounds(this.width / 2 - 50, this.height - 84, 100, 20).build());

        this.settingsButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.button.settings"),
                        b -> withSelected(this::openSettings))
                .bounds(this.width / 2 + 54, this.height - 84, 100, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("selectWorld.create"),
                        b -> createWorld())
                .bounds(this.width / 2 - 154, this.height - 60, 100, 20).build());

        this.deleteButton = addRenderableWidget(Button.builder(Component.translatable("selectWorld.delete"),
                        b -> withSelected(this::delete))
                .bounds(this.width / 2 - 50, this.height - 60, 100, 20).build());

        this.copyButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.button.copy"), b -> withSelected(this::copyWorld))
                .bounds(this.width / 2 + 54, this.height - 60, 100, 20).build());

        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 - 100, this.height - 30, 200, 20).build());

        refreshList();
        setInitialFocus(this.searchBox);
    }

    // ---------------------------------------------------------------- data

    private void reloadData() {
        Path gameDir = WorldPackMod.gameDir();
        this.jars = ModFolderScanner.scan(gameDir);
        this.profiles = Storage.loadProfiles(gameDir);

        this.summaries = new ArrayList<>();
        try {
            LevelStorageSource source = this.minecraft.getLevelSource();
            LevelStorageSource.LevelCandidates candidates = source.findLevelCandidates();
            if (!candidates.isEmpty()) {
                this.summaries = source.loadLevelSummaries(candidates).join();
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not read the world list", e);
        }

        this.records.clear();
        TreeSet<String> found = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (LevelSummary s : this.summaries) {
            WorldRecord r = Storage.loadWorldRecord(gameDir, s.getLevelId());
            this.records.put(s.getLevelId(), r);
            String path = r.groupPath();
            if (!path.isEmpty()) found.add(path);
        }
        // Parent folders included, so the filter can stop at one that holds only other folders.
        this.groups = Groups.expand(found);
    }

    /** The key this pack's world order is kept under: its name, or empty for worlds in no pack. */
    private String orderKey() {
        return this.pack == null ? "" : this.pack.name;
    }

    /** One row per group, Ungrouped first, as the pack list does; one row of matches while searching. */
    private void refreshList() {
        if (this.board == null) return;
        String q = this.search.toLowerCase(Locale.ROOT).trim();
        List<LevelSummary> mine = new ArrayList<>();
        for (LevelSummary s : this.summaries) {
            WorldRecord r = this.records.get(s.getLevelId());
            if (r != null && inThisPack(r)) mine.add(s);
        }
        List<LevelSummary> ordered = TileOrder.sort(mine,
                TileOrder.worlds(WorldPackMod.gameDir(), orderKey()), LevelSummary::getLevelId);
        List<TileBoard.Section<LevelSummary>> sections = new ArrayList<>();

        if (!q.isEmpty()) {
            List<LevelSummary> found = new ArrayList<>();
            for (LevelSummary s : ordered) if (matches(q, s, this.records.get(s.getLevelId()))) found.add(s);
            sections.add(new TileBoard.Section<>("search", Component.translatable("worldpack.tiles.results"),
                    Component.translatable("worldpack.tiles.count_worlds", found.size()), found, false,
                    Component.translatable("worldpack.tiles.no_match")));
            this.board.setSections(sections);
            updateButtons();
            return;
        }

        Map<String, List<LevelSummary>> byGroup = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<LevelSummary> ungrouped = new ArrayList<>();
        for (LevelSummary s : ordered) {
            String path = this.records.get(s.getLevelId()).groupPath();
            if (path.isEmpty()) ungrouped.add(s);
            else byGroup.computeIfAbsent(path, k -> new ArrayList<>()).add(s);
        }
        // Only when something is in it, or nothing is anywhere (it then says there are no worlds).
        if (!ungrouped.isEmpty() || byGroup.isEmpty()) {
            sections.add(new TileBoard.Section<>("", Component.translatable("worldpack.tiles.ungrouped"),
                    Component.translatable("worldpack.tiles.count_worlds", ungrouped.size()), ungrouped, true,
                    Component.translatable(mine.isEmpty() ? "worldpack.tiles.no_worlds" : "worldpack.tiles.drop_here")));
        }
        for (Map.Entry<String, List<LevelSummary>> e : TileBoard.asTree(byGroup).entrySet()) {
            boolean onlySubgroups = e.getValue().isEmpty();
            sections.add(new TileBoard.Section<>(e.getKey(), TileBoard.groupTitle(e.getKey(), null),
                    onlySubgroups ? null : Component.translatable("worldpack.tiles.count_worlds", e.getValue().size()),
                    e.getValue(), true, onlySubgroups ? null : Component.empty()));
        }
        this.board.setSections(sections);
        updateButtons();
    }

    /** A world dropped into a row: its group goes on its record, its place into the order. */
    private void drop(LevelSummary item, TileBoard.Section<LevelSummary> to, int index) {
        Path gameDir = WorldPackMod.gameDir();
        WorldRecord record = this.records.get(item.getLevelId());
        if (record == null) return;
        if (!record.groupPath().equalsIgnoreCase(to.key())) {
            record.group = to.key();
            Storage.saveWorldRecord(gameDir, record);
        }
        List<String> order = new ArrayList<>();
        for (TileBoard.Section<LevelSummary> s : this.board.sections()) {
            List<LevelSummary> items = new ArrayList<>(s.items());
            items.removeIf(w -> w.getLevelId().equals(item.getLevelId()));
            if (s == to) items.add(Math.min(index, items.size()), item);
            for (LevelSummary w : items) order.add(w.getLevelId());
        }
        TileOrder.setWorlds(gameDir, orderKey(), order);
        refreshFromDisk();
    }

    /** One world tile: its icon or screenshot, its name, when it was last played, and its pack. */
    private void paintTile(GuiGraphics g, LevelSummary summary, int x, int y, int w, int h, boolean hovered) {
        WorldRecord record = this.records.get(summary.getLevelId());
        Icons.drawWorld(g, record == null ? "" : record.icon, summary.getLevelId(), x + (w - ICON) / 2, y + 3, ICON);
        if (summary.isDisabled()) g.fill(x + (w - ICON) / 2, y + 3, x + (w + ICON) / 2, y + 3 + ICON, 0xA0000000);
        String name = summary.getLevelName() == null || summary.getLevelName().isEmpty()
                ? summary.getLevelId() : summary.getLevelName();
        PackListScreen.line(g, Component.literal(name), x + 3, y + ICON + 6, w - 6, 0xFFFFFF);
        long lastPlayed = summary.getLastPlayed();
        PackListScreen.line(g, Component.literal(lastPlayed == -1L ? summary.getLevelId()
                : DATE_FORMAT.format(new Date(lastPlayed))), x + 3, y + ICON + 16, w - 6, 0x808080);
        if (record != null) PackListScreen.line(g, profileTag(record), x + 3, y + ICON + 26, w - 6, 0xFFFFFF);
    }

    private boolean matches(String q, LevelSummary s, WorldRecord r) {
        return s.getLevelName().toLowerCase(Locale.ROOT).contains(q)
                || s.getLevelId().toLowerCase(Locale.ROOT).contains(q)
                || r.groupOrDefault().toLowerCase(Locale.ROOT).contains(q)
                || (r.profile != null && r.profile.toLowerCase(Locale.ROOT).contains(q));
    }

    /** Whether a world belongs to the pack this screen is showing. */
    private boolean inThisPack(WorldRecord record) {
        boolean unassigned = record.profile == null || record.profile.isBlank();
        return this.pack == null ? unassigned : (!unassigned && this.pack.name.equalsIgnoreCase(record.profile));
    }

    /**
     * Creates a world in this pack.
     *
     * <p>If the pack is not the one actually loaded, the world would be built with the wrong mods
     * and then warn about it every time it was opened, so the switch is offered first. There is no
     * world to re-open afterwards — the player makes it once the right mods are up.
     */
    private void createWorld() {
        if (this.pack != null && !LoadoutApplier.matchesDisk(this.pack, this.jars)) {
            this.minecraft.setScreen(new ConfirmScreen(
                    confirmed -> {
                        if (confirmed) {
                            Runnable[] go = new Runnable[1];
                            go[0] = () -> {
                                if (!LoadoutApplier.scheduleAndQuit(WorldPackMod.gameDir(), this.pack,
                                        "", this.jars, () -> this.minecraft.stop())) {
                                    showRefusal(this, go[0]);
                                }
                            };
                            go[0].run();
                        } else {
                            this.minecraft.setScreen(this);
                        }
                    },
                    Component.translatable("worldpack.create.switch_title", this.pack.name),
                    Component.translatable("worldpack.create.switch_body", this.pack.name),
                    Component.translatable("worldpack.switch.confirm"),
                    CommonComponents.GUI_CANCEL));
            return;
        }

        // The world does not exist yet and creating it drops straight into the game, so the pack is
        // handed to the login handler to stamp onto whichever world turns up next.
        ClientEvents.setPackForNextNewWorld(this.pack == null ? "" : this.pack.name);
        CreateWorldScreen.openFresh(this.minecraft, this);
    }

    /** The pack being viewed. */
    private LoadoutProfile activePack() {
        return this.pack;
    }

    /**
     * What a double-click on a row does; same as the Play button, including every check it makes —
     * the pack switch prompt and the missing-mods warning both still stand in the way.
     */
    public void activateSelected() {
        // In the "belongs to no pack" bucket, opening a world shows what it has been played with
        // rather than playing it. That bucket is where a world goes when its pack is deleted, and
        // the first question then is what the world actually needs, not how fast it can be started.
        withSelected(this.pack == null ? this::openOrphan : this::play);
    }

    private void openOrphan(LevelSummary summary, WorldRecord record) {
        this.minecraft.setScreen(new OrphanWorldScreen(
                this, record, summary.getLevelName(), this.jars, this.profiles));
    }

    private LevelSummary selectedSummary() {
        return this.board == null ? null : this.board.selected();
    }

    private void withSelected(BiConsumer<LevelSummary, WorldRecord> action) {
        LevelSummary s = selectedSummary();
        if (s == null) return;
        WorldRecord r = this.records.get(s.getLevelId());
        if (r != null) action.accept(s, r);
    }

    /**
     * Opens the world, or offers the relaunch that is the only way to change which mods run.
     */
    private void play(LevelSummary summary, WorldRecord record) {
        // Mirrors vanilla's WorldSelectionList.Entry.joinWorld. The backup and experimental
        // prompts are no longer checked here because WorldOpenFlows.openWorld runs them itself on
        // 1.21.1 - on 1.20.1 they were the caller's job, which is why this used to hand the player
        // to the vanilla world list rather than risk reproducing them wrongly.
        if (summary.isDisabled() || !summary.primaryActionActive()) return;

        if (summary instanceof LevelSummary.SymlinkLevelSummary) {
            this.minecraft.setScreen(new SelectWorldScreen(new TitleScreen()));
            return;
        }

        // The jars on disk were already switched, but this launch is still running the old set.
        // Opening anything now would run it with the wrong mods, so the only offer is a restart.
        if (WorldPackMod.state().restartPending) {
            this.minecraft.setScreen(new ConfirmScreen(
                    confirmed -> {
                        // Through the helper, so the game actually comes back - stop() alone
                        // closes it and leaves the player to find the launcher.
                        if (confirmed) {
                            com.example.worldpack.core.LoadoutState st = WorldPackMod.state();
                            if (!LoadoutApplier.restartOnly(WorldPackMod.gameDir(),
                                    st.appliedProfile, st.restartServer,
                                    st.restartWorld.isBlank() ? summary.getLevelId()
                                            : st.restartWorld,
                                    () -> this.minecraft.stop())) {
                                this.minecraft.setScreen(this);
                            }
                        } else {
                            this.minecraft.setScreen(this);
                        }
                    },
                    Component.translatable("worldpack.restart.title"),
                    Component.translatable("worldpack.restart.body",
                            WorldPackMod.state().appliedProfile),
                    Component.translatable("worldpack.restart.confirm"),
                    CommonComponents.GUI_CANCEL));
            return;
        }

        LoadoutProfile profile = profileFor(record);
        if (profile == null || LoadoutApplier.matchesDisk(profile, this.jars)) {
            openChecked(summary, record);
            return;
        }

        List<LoadoutApplier.Rename> renames = LoadoutApplier.plan(profile, this.jars);
        this.minecraft.setScreen(new ConfirmScreen(
                confirmed -> {
                    if (!confirmed) {
                        this.minecraft.setScreen(this);
                        return;
                    }
                    Runnable[] go = new Runnable[1];
                    go[0] = () -> {
                        boolean scheduled = LoadoutApplier.scheduleAndQuit(WorldPackMod.gameDir(), profile,
                                summary.getLevelId(), this.jars, () -> this.minecraft.stop());
                        if (!scheduled) showRefusal(this, go[0]);
                    };
                    go[0].run();
                },
                Component.translatable("worldpack.switch.title", profile.name),
                switchBody(summary, profile, renames),
                Component.translatable("worldpack.switch.confirm"),
                CommonComponents.GUI_CANCEL));
    }

    /**
     * After a switch was refused: says why when there is a reason to give, otherwise just goes back.
     *
     * <p>The reason that matters is {@link LoadoutApplier#lastRefusal} - a pack that needs a newer
     * loader than this game runs. Going back with no word, as a refused switch used to, would look
     * like the button did nothing.
     */
    static void showRefusal(Screen back) {
        showRefusal(back, null);
    }

    /**
     * The same, able to carry on: when the only obstacle is a loader version not installed yet,
     * {@link LoaderInstallScreen} installs it and then runs {@code retry} - the same switch again.
     */
    static void showRefusal(Screen back, Runnable retry) {
        Minecraft mc = Minecraft.getInstance();
        String why = LoadoutApplier.lastRefusal;
        com.example.worldpack.core.PackLoader.Choice needs = LoadoutApplier.lastNeedsLoader;
        LoadoutProfile refused = LoadoutApplier.lastRefusedPack;
        if (why != null && needs != null) {
            mc.setScreen(new LoaderInstallScreen(back, needs, why, refused, retry));
            return;
        }
        if (why != null && refused != null) {
            com.example.worldpack.core.PackLoader.Blocker blocker = com.example.worldpack.core.PackLoader.blocker(
                    refused, com.example.worldpack.core.ModFolderScanner.scan(WorldPackMod.gameDir()),
                    com.example.worldpack.core.PackLoader.cachedVersions());
            if (blocker != null) {
                offerTurnOff(back, refused, blocker, retry);
                return;
            }
        }
        if (why == null) {
            mc.setScreen(back);
            return;
        }
        mc.setScreen(new AlertScreen(() -> mc.setScreen(back),
                Component.translatable("worldpack.switch.refused_title"),
                Component.literal(why)));
    }

    /**
     * One mod holds a pack on old loader versions that the rest of it refuses: offers to turn it off,
     * with whatever requires it, and then carries on with the switch.
     *
     * <p>The pack is changed in place, on the very object the switch was asked for, so {@code retry}
     * - which holds that object - switches to the pack without it.
     */
    static void offerTurnOff(Screen back, LoadoutProfile pack, com.example.worldpack.core.PackLoader.Blocker blocker,
                             Runnable retry) {
        Minecraft mc = Minecraft.getInstance();
        String off = blocker.off().stream().map(ModJar::label).distinct().collect(java.util.stream.Collectors.joining(", "));
        String also = blocker.also().stream().map(ModJar::label).distinct().collect(java.util.stream.Collectors.joining(", "));
        Component body = Component.literal(blocker.why() + "\n\n").append(also.isEmpty()
                ? Component.translatable("worldpack.loader.turn_off_body", off, pack.name)
                : Component.translatable("worldpack.loader.turn_off_body_also", off, pack.name, also));
        mc.setScreen(new ConfirmScreen(yes -> {
            if (!yes) {
                mc.setScreen(back);
                return;
            }
            for (ModJar jar : blocker.off()) pack.set(jar, false);
            for (ModJar jar : blocker.also()) pack.set(jar, false);
            Storage.saveProfile(WorldPackMod.gameDir(), pack);
            WorldPackMod.LOGGER.info("Turned off {} in '{}' so the rest of it has a loader version{}", off,
                    pack.name, also.isEmpty() ? "" : " (and " + also + ", which require it)");
            if (retry != null) retry.run();
            else mc.setScreen(back);
        }, Component.translatable("worldpack.loader.turn_off_title", off), body,
                Component.translatable("worldpack.loader.turn_off"), CommonComponents.GUI_CANCEL));
    }

    private Component switchBody(LevelSummary summary, LoadoutProfile profile,
                                 List<LoadoutApplier.Rename> renames) {
        return Component.translatable("worldpack.switch.body",
                summary.getLevelName(), profile.name, LoadoutApplier.describe(renames));
    }

    /**
     * Opens the world, but not before checking what is actually running against what this world has
     * been played with.
     *
     * <p>Every other check in the mod compares a profile to the jars on disk. This one asks the
     * runtime, because those can agree while the game is still running something else entirely —
     * the launcher may have toggled mods between sessions, a jar may have failed to load, or the
     * world may have no pack assigned at all. Opening a world without its mods is how saved content
     * gets quietly destroyed, so this is the last gate before that happens.
     */
    private void openChecked(LevelSummary summary, WorldRecord record) {
        List<DependencyChecker.MissingMod> missing = DependencyChecker.missingFromRuntime(record, this.jars);
        if (missing.isEmpty()) {
            this.minecraft.createWorldOpenFlows()
                    .openWorld(summary.getLevelId(), () -> this.minecraft.setScreen(this));
            return;
        }

        this.minecraft.setScreen(new ConfirmScreen(
                confirmed -> {
                    if (confirmed) {
                        this.minecraft.createWorldOpenFlows()
                                .openWorld(summary.getLevelId(), () -> this.minecraft.setScreen(this));
                    } else {
                        this.minecraft.setScreen(this);
                    }
                },
                Component.translatable("worldpack.missing.title").withStyle(ChatFormatting.RED),
                Component.translatable("worldpack.missing.body",
                        summary.getLevelName(), describeMissing(missing)),
                Component.translatable("worldpack.missing.play_anyway"),
                CommonComponents.GUI_CANCEL));
    }

    /**
     * Names the missing mods, and says which of the two problems each one is: still installed and
     * merely switched off, or gone from the mods folder entirely. One is a click, the other is a
     * download, and telling a player to "enable" something they no longer have wastes their time.
     */
    private String describeMissing(List<DependencyChecker.MissingMod> missing) {
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(6, missing.size());
        for (int i = 0; i < shown; i++) {
            DependencyChecker.MissingMod m = missing.get(i);
            sb.append(BULLET).append(m.label());
            sb.append(m.installed()
                    ? Component.translatable("worldpack.missing.installed").getString()
                    : Component.translatable("worldpack.missing.absent").getString());
        }
        if (missing.size() > shown) {
            sb.append(BULLET).append(
                    Component.translatable("worldpack.issue.more", missing.size() - shown).getString());
        }
        return sb.toString();
    }

    private LoadoutProfile profileFor(WorldRecord record) {
        if (record.profile == null || record.profile.isBlank()) return null;
        return this.profiles.stream()
                .filter(p -> p.name.equalsIgnoreCase(record.profile))
                .findFirst().orElse(null);
    }

    /**
     * Opens the mod editor for the selected world's pack, or — when no world is selected — for the
     * pack being viewed.
     *
     * <p>That second route is what makes a brand new pack usable at all. Editing used to be reachable
     * only through a world, so a pack with no worlds yet, which is exactly what "New pack" produces,
     * could not be edited.
     */
    private void openMods() {
        LevelSummary selected = selectedSummary();
        if (selected != null) {
            WorldRecord record = this.records.get(selected.getLevelId());
            if (record != null) {
                this.minecraft.setScreen(new ProfileEditScreen(
                        this, record, selected.getLevelName(), this.jars, this.profiles));
                return;
            }
        }
        LoadoutProfile pack = activePack();
        if (pack != null) {
            this.minecraft.setScreen(new ProfileEditScreen(this, pack.name, this.jars, this.profiles));
        }
    }

    private void openSettings(LevelSummary summary, WorldRecord record) {
        this.minecraft.setScreen(new WorldSettingsScreen(this, record, summary.getLevelName(), this.groups));
    }

    /**
     * Deletes a world, following vanilla's own sequence step for step.
     *
     * <p>An earlier version bounced the player to {@link SelectWorldScreen} to do this, on the
     * grounds that deletion is destructive and best left to code that is already correct. In
     * practice that just looked like a broken button. The sequence is small enough to reproduce
     * exactly, so it is reproduced exactly: confirm, show a progress screen, {@code createAccess}
     * then {@code deleteLevel}, toast on failure, reload the list.
     */
    private void delete(LevelSummary summary, WorldRecord record) {
        this.minecraft.setScreen(new ConfirmScreen(
                confirmed -> {
                    if (confirmed) {
                        this.minecraft.setScreen(new ProgressScreen(true));
                        doDelete(summary);
                    }
                    refreshFromDisk();
                    this.minecraft.setScreen(this);
                },
                Component.translatable("selectWorld.deleteQuestion"),
                Component.translatable("selectWorld.deleteWarning", summary.getLevelName()),
                Component.translatable("selectWorld.deleteButton"),
                CommonComponents.GUI_CANCEL));
    }

    /**
     * Duplicates a world, keeping its pack, group, icon and settings.
     *
     * <p>Blocking, behind a {@link ProgressScreen}, exactly like deletion. A background copy would
     * leave the player free to delete or open the world being read from, and a copy of a world
     * someone is halfway through changing is a corrupt one.
     */
    private void copyWorld(LevelSummary summary, WorldRecord record) {
        this.minecraft.setScreen(new ConfirmScreen(
                confirmed -> {
                    if (!confirmed) {
                        this.minecraft.setScreen(this);
                        return;
                    }
                    this.minecraft.setScreen(new ProgressScreen(true));
                    String newId = WorldCopier.copy(this.minecraft.getLevelSource(),
                            summary.getLevelId(), summary.getLevelName() + " (copy)");
                    if (newId == null) {
                        SystemToast.onWorldAccessFailure(this.minecraft, summary.getLevelId());
                    }
                    refreshFromDisk();
                    this.minecraft.setScreen(this);
                },
                Component.translatable("worldpack.copy.title"),
                Component.translatable("worldpack.copy.body", summary.getLevelName()),
                Component.translatable("worldpack.copy.confirm"),
                CommonComponents.GUI_CANCEL));
    }

    private void doDelete(LevelSummary summary) {
        String levelId = summary.getLevelId();
        // The world's WorldPack record lives inside the save folder, so deleting the level takes
        // the record with it. Nothing extra to clean up.
        try (LevelStorageSource.LevelStorageAccess access = this.minecraft.getLevelSource().createAccess(levelId)) {
            access.deleteLevel();
        } catch (Exception e) {
            SystemToast.onWorldDeleteFailure(this.minecraft, levelId);
            WorldPackMod.LOGGER.error("Failed to delete world {}", levelId, e);
        }
    }

    // -------------------------------------------------------------- render

    public void updateButtons() {
        LevelSummary s = selectedSummary();
        if (this.playButton == null) return;
        boolean any = s != null;
        this.playButton.active = any && !s.isDisabled();
        // Editing needs either a world to take a pack from, or a pack being viewed on its own.
        // As "Put in pack" it needs a world; as "Mods" it can also edit the pack being viewed.
        this.loadoutButton.active = this.pack == null ? any : (any || activePack() != null);
        this.settingsButton.active = any;
        this.deleteButton.active = any;
        if (this.copyButton != null) this.copyButton.active = any;
    }

    public WorldRecord recordFor(String levelId) {
        return this.records.get(levelId);
    }

    /**
     * The profile shown on a world's row. Green means it is already loaded and the world opens
     * straight away; gold means opening it costs a relaunch.
     */
    public Component profileTag(WorldRecord record) {
        if (record.profile == null || record.profile.isBlank()) {
            // A world that lost its pack says so, and says which one. Without that the row is
            // indistinguishable from one never put in a pack, and the player is left guessing
            // whether they did something or something happened to them.
            return record.lastProfile == null || record.lastProfile.isBlank()
                    ? Component.translatable("worldpack.world.no_profile").withStyle(ChatFormatting.DARK_GRAY)
                    : Component.translatable("worldpack.world.pack_deleted", record.lastProfile)
                            .withStyle(ChatFormatting.RED);
        }
        LoadoutProfile p = profileFor(record);
        if (p == null) {
            return Component.translatable("worldpack.world.profile_missing", record.profile)
                    .withStyle(ChatFormatting.RED);
        }
        boolean loaded = LoadoutApplier.matchesDisk(p, this.jars);
        return Component.literal(p.name).withStyle(loaded ? ChatFormatting.GREEN : ChatFormatting.GOLD);
    }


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
            g.drawCenteredString(this.font, this.status, this.width / 2, this.height - 88, 0xFFFFFF);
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
        return this.searchBox.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent != null ? this.parent : new TitleScreen());
    }

    /** Called by the child screens once they have changed something on disk. */
    @Override
    public void refreshFromDisk() {
        reloadData();
        refreshList();
    }
}
