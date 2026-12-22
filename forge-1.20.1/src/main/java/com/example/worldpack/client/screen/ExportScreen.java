package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.client.PlayerIdentity;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Writes this instance's packs, its worlds, and the jars they need, into one file.
 *
 * <p>The name typed here is not decoration. It becomes the <b>group</b> every pack lands in on the
 * other side, which is what keeps two modpacks' "Performance" packs apart in one list. So it should
 * name the modpack this came from, not the export.
 *
 * <p>"The mods currently switched on" is offered as though it were a pack, because that is the only
 * thing an instance which has never used WorldPack has to export — and moving such an instance in is
 * the main reason this feature exists. That pack owns no config files, so it also carries the whole
 * of {@code config/}: a modpack is its settings as much as its jars, and sending only the jars gives
 * the other instance the same mods running at their factory defaults.
 *
 * <p><b>Worlds are ticked one at a time and start off.</b> Everything else in the file is measured
 * in mods; a save is measured in gigabytes, and one abandoned superflat can weigh more than the
 * modpack around it. So each is listed with what it weighs and the running total is shown before
 * the button is pressed, rather than discovered when the export takes ten minutes.
 */
public class ExportScreen extends Screen {

    private final PackListScreen parent;
    private final List<LoadoutProfile> packs;
    private final List<ModJar> jars;
    /** Every save in the instance, sized once in {@link #init}: walking them is not free. */
    private List<PackTransfer.WorldSource> worlds = List.of();
    private final java.util.Map<String, Long> worldSizes = new java.util.HashMap<>();

    private EditBox nameBox;
    private ItemList list;
    private Button exportButton;
    private Button configButton;
    /** Only ever consulted for a pack that owns nothing; a real pack sends what it has adopted. */
    private boolean includeInstanceConfig = true;
    private Component status;

    /**
     * The file the last export wrote, or null.
     *
     * <p>Kept beside {@link #status} rather than parsed back out of it: the status is a translated
     * sentence and the path is a path, and recovering one from the other would break the moment
     * somebody translated the string.
     */
    private java.nio.file.Path written;

    /** Where the status line was drawn last frame, so a click can be tested against it. */
    private int noteLeft;
    private int noteRight;
    private int noteTop;

    public ExportScreen(PackListScreen parent, List<LoadoutProfile> packs, List<ModJar> jars) {
        super(Component.translatable("worldpack.export.title"));
        this.parent = parent;
        this.packs = packs;
        this.jars = jars;
    }

    @Override
    protected void init() {
        if (this.worlds.isEmpty() && this.worldSizes.isEmpty()) loadWorlds();

        this.nameBox = new EditBox(this.font, this.width / 2 - 100, 42, 200, 20, this.nameBox,
                Component.translatable("worldpack.export.name"));
        this.nameBox.setMaxLength(48);
        this.nameBox.setResponder(v -> updateButtons());
        addWidget(this.nameBox);

        this.list = new ItemList(this.minecraft);
        addWidget(this.list);

        this.configButton = addRenderableWidget(Button.builder(configLabel(), b -> {
                    this.includeInstanceConfig = !this.includeInstanceConfig;
                    this.configButton.setMessage(configLabel());
                })
                .bounds(this.width / 2 - 100, this.height - 70, 200, 20).build());

        this.exportButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.export.go"), b -> doExport())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        setInitialFocus(this.nameBox);
        updateButtons();
    }

    /**
     * Reads every save once, with its record and its size on disk.
     *
     * <p>Sizing walks each save folder in full, which on a big world is thousands of region files,
     * so it happens here rather than in {@code render} — the same mistake the pack list already
     * made once and paid three seconds a frame for.
     */
    private void loadWorlds() {
        Path gameDir = WorldPackMod.gameDir();
        List<PackTransfer.WorldSource> found = new ArrayList<>();
        try {
            LevelStorageSource source = this.minecraft.getLevelSource();
            LevelStorageSource.LevelCandidates candidates = source.findLevelCandidates();
            if (!candidates.isEmpty()) {
                for (LevelSummary summary : source.loadLevelSummaries(candidates).join()) {
                    String levelId = summary.getLevelId();
                    Path dir = source.getBaseDir().resolve(levelId);
                    WorldRecord record = Storage.loadWorldRecord(gameDir, levelId);
                    found.add(new PackTransfer.WorldSource(
                            levelId, summary.getLevelName(), dir, record));
                    this.worldSizes.put(levelId, PackTransfer.sizeOf(dir));
                }
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not list the worlds for export", e);
        }
        this.worlds = found;
    }

    private void updateButtons() {
        if (this.exportButton == null) return;
        this.exportButton.active = !this.nameBox.getValue().trim().isEmpty()
                && this.list != null
                && this.list.children().stream().anyMatch(e -> e.chosen);
    }

    private void doExport() {
        String name = this.nameBox.getValue().trim();
        List<LoadoutProfile> chosenPacks = new ArrayList<>();
        List<PackTransfer.WorldSource> chosenWorlds = new ArrayList<>();
        for (ItemList.Entry e : this.list.children()) {
            if (!e.chosen) continue;
            if (e.world != null) chosenWorlds.add(e.world);
            else chosenPacks.add(e.pack != null ? e.pack : currentModSet(name));
        }
        if (chosenPacks.isEmpty() && chosenWorlds.isEmpty()) return;

        Path written = PackTransfer.export(WorldPackMod.gameDir(), name, chosenPacks, chosenWorlds,
                this.jars, this.includeInstanceConfig, PlayerIdentity.local());
        this.written = written;
        this.status = written == null
                ? Component.translatable("worldpack.export.failed").withStyle(ChatFormatting.RED)
                : Component.translatable("worldpack.export.done", written.getFileName().toString())
                        .withStyle(ChatFormatting.GREEN);
    }

    private Component configLabel() {
        return Component.translatable(this.includeInstanceConfig
                ? "worldpack.export.config_on"
                : "worldpack.export.config_off");
    }

    /** Everything loadable right now, as a pack, for an instance that has never had one. */
    private LoadoutProfile currentModSet(String name) {
        LoadoutProfile p = new LoadoutProfile(name);
        p.enabledMods = new LinkedHashSet<>();
        for (ModJar jar : this.jars) {
            if (jar.enabled()) p.enabledMods.addAll(jar.modIds());
        }
        return p;
    }

    /** What the ticked worlds add up to, in megabytes; the jars are not counted. */
    private long chosenWorldMegabytes() {
        long bytes = 0;
        if (this.list == null) return 0;
        for (ItemList.Entry e : this.list.children()) {
            if (e.chosen && e.world != null) {
                bytes += this.worldSizes.getOrDefault(e.world.levelId(), 0L);
            }
        }
        return bytes / (1024 * 1024);
    }


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // 1.20.1 does not draw the background in Screen.render, so it is drawn here and super
        // goes last. On 1.21.1 it is the other way round.
        renderDirtBackground(g);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 14, 0xFFFFFF);
        g.drawString(this.font, Component.translatable("worldpack.export.name"),
                this.width / 2 - 100, 30, 0xA0A0A0, false);
        this.nameBox.render(g, mouseX, mouseY, partial);

        Component note;
        if (this.status != null) {
            note = this.status;
        } else {
            long megabytes = chosenWorldMegabytes();
            // The worlds line replaces the general hint only while worlds are ticked, because that
            // is the only time the number is the thing worth reading.
            note = megabytes > 0
                    ? Component.translatable("worldpack.export.worlds_size", megabytes)
                            .withStyle(ChatFormatting.GOLD)
                    : Component.translatable("worldpack.export.hint").withStyle(ChatFormatting.GRAY);
        }
        // Measured where it is drawn, so the clickable area and the visible text cannot drift
        // apart when the sentence changes length or the window is resized.
        int noteWidth = this.font.width(note);
        this.noteLeft = this.width / 2 - noteWidth / 2;
        this.noteRight = this.noteLeft + noteWidth;
        this.noteTop = this.height - 42;

        // Underlined only while the pointer is on it, which is how a line of text says it is a
        // link without having to be a different colour from the message it is carrying.
        if (canOpenFolder() && overNote(mouseX, mouseY)) {
            note = note.copy().withStyle(ChatFormatting.UNDERLINE);
        }
        g.drawCenteredString(this.font, note, this.width / 2, this.noteTop, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public void tick() {
        this.nameBox.tick();
    }

    /**
     * Opens the folder the export landed in, when the line naming it is clicked.
     *
     * <p>{@code Util.getPlatform().openFile} is the game's own opener - the one vanilla uses for
     * "Open Resource Pack Folder" - so Windows, macOS and Linux are all handled by code that
     * already works on them, and an OS it does not recognise logs a line instead of throwing. That
     * is the whole reason not to shell out to {@code explorer.exe} here.
     *
     * <p>The folder, not the file. A {@code .worldpack} has an extension nothing is registered to
     * open, so asking the desktop to open the file itself gets a "how do you want to open this"
     * dialog on Windows and nothing at all elsewhere. Opening the directory shows the file in the
     * file manager, which is what was actually wanted.
     */
    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && canOpenFolder() && overNote((int) mouseX, (int) mouseY)) {
            java.nio.file.Path folder = this.written.getParent();
            if (folder != null) {
                this.minecraft.getSoundManager().play(
                        net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                                net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
                Util.getPlatform().openFile(folder.toFile());
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean canOpenFolder() {
        return this.written != null && this.written.getParent() != null;
    }

    private boolean overNote(int mouseX, int mouseY) {
        return mouseX >= this.noteLeft && mouseX <= this.noteRight
                && mouseY >= this.noteTop && mouseY <= this.noteTop + 9;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.nameBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.nameBox.charTyped(c, mods) || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private class ItemList extends ObjectSelectionList<ItemList.Entry> {

        ItemList(Minecraft mc) {
            super(mc, ExportScreen.this.width, ExportScreen.this.height, 70,
                    ExportScreen.this.height - 74, 24);
            // The current mod set first: for an instance with no packs it is the only row, and for
            // one with packs it is still the thing most exports want.
            addEntry(new Entry(null, null, true));
            for (LoadoutProfile p : ExportScreen.this.packs) addEntry(new Entry(p, null, true));
            // Worlds last and unticked. They are the expensive half of the file, and a default that
            // silently multiplies an export's size by twenty is not a default.
            for (PackTransfer.WorldSource w : ExportScreen.this.worlds) {
                addEntry(new Entry(null, w, false));
            }
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            /** Null means "the mods currently switched on" rather than a saved pack. */
            final LoadoutProfile pack;
            /** Set only on a world row; a row is one or the other, never both. */
            final PackTransfer.WorldSource world;
            boolean chosen;

            Entry(LoadoutProfile pack, PackTransfer.WorldSource world, boolean chosen) {
                this.pack = pack;
                this.world = world;
                this.chosen = chosen;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = ItemList.this.minecraft.font;
                String tick = this.chosen ? "[x] " : "[ ] ";
                Component label;
                if (this.world != null) {
                    label = Component.literal(this.world.displayName());
                } else if (this.pack == null) {
                    label = Component.translatable("worldpack.export.current",
                            (int) ExportScreen.this.jars.stream().filter(ModJar::enabled).count());
                } else {
                    label = Component.literal(this.pack.name);
                }
                g.drawString(font, Component.literal(tick).append(label), left + 4, top + 2,
                        this.chosen ? 0xFFFFFF : 0x808080, false);

                Component kind = null;
                if (this.world != null) {
                    long megabytes = ExportScreen.this.worldSizes
                            .getOrDefault(this.world.levelId(), 0L) / (1024 * 1024);
                    kind = Component.translatable("worldpack.export.kind_world", megabytes)
                            .withStyle(this.chosen ? ChatFormatting.GOLD : ChatFormatting.DARK_GRAY);
                } else if (this.pack != null) {
                    kind = Component.translatable(this.pack.readOnly
                                    ? "worldpack.export.kind_preset"
                                    : "worldpack.export.kind_pack")
                            .withStyle(ChatFormatting.DARK_GRAY);
                }
                if (kind != null) {
                    g.drawString(font, kind, left + rowWidth - 4 - font.width(kind), top + 2,
                            0xFFFFFF, false);
                }
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                ItemList.this.setSelected(this);
                this.chosen = !this.chosen;
                ExportScreen.this.updateButtons();
                return true;
            }

            @Override
            public Component getNarration() {
                String what = this.world != null ? this.world.displayName()
                        : this.pack == null ? "current mods" : this.pack.name;
                return Component.translatable("narrator.select", what);
            }
        }
    }
}
