package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.Groups;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.PackIcons;
import com.example.worldpack.core.PackMemory;
import com.example.worldpack.core.PackLoader;
import com.example.worldpack.core.LoaderVersions;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.WorldOptionsSnapshot;
import com.example.worldpack.core.Storage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * A pack's name, description, group, icon and settings.
 *
 * <p>Everything about a pack that is not its mods: name, description, group, icon, config files, and
 * the video settings it asks for. The last of those is what lets a modpack author ship a Performance
 * pack that actually lowers render distance instead of only removing mods.
 *
 * <p>Every field of a pack's JSON that a player could reasonably want to change is reachable from
 * here, which was not true for a long time: description could only be set by opening the pack's file
 * in a text editor, and the video settings could only be replaced wholesale by capturing the live
 * ones. Editing the file by hand is a fine way to lose a pack to a misplaced comma, and it is not
 * available at all to somebody playing a modpack they did not build.
 */
public class PackSettingsScreen extends Screen {

    private final PackListScreen parent;
    private final LoadoutProfile pack;
    private final List<String> knownGroups;

    private EditBox nameBox;
    private EditBox descriptionBox;
    private EditBox groupBox;
    /** Shown when a rename cannot go through, instead of silently keeping the old name. */
    private Component renameError;
    private String icon;

    /**
     * The lower half is measured up from the button row rather than down from the title.
     *
     * <p>It used to be laid out at fixed Y values picked for a 240-unit screen while Save and
     * Cancel were anchored to {@code height - 28}. Those two schemes only agree at one height, and
     * anywhere else the rows slide through each other - the video hint landing on the buttons is
     * what that looks like. Anchoring both halves to the same edge is the fix.
     */
    private static final int BUTTON_H = 20;
    private static final int ROW_GAP = 4;
    /** Where the top half ends: the icon row, preview included. */
    private static final int TOP_END = 154;

    // The fixed rows of the top half. Named rather than repeated as literals across init and
    // render, because a label and its box are two calls in two methods and they drifted apart once.
    private static final int NAME_Y = 38;
    private static final int DESCRIPTION_Y = 72;
    private static final int GROUP_Y = 106;
    private static final int ICON_Y = 130;
    /** Size of the icon preview, which now sits beside its button rather than under it. */
    private static final int ICON_SIZE = 24;
    /** Held until Save, so Cancel really cancels. */
    private WorldOptionsSnapshot options;
    private boolean optionsLoaded;
    private int memoryMb;
    private Button memoryButton;
    private Button loaderButton;
    private String loaderVersion = PackLoader.AUTO;
    private Button videoButton;
    private Button desktopButton;

    public PackSettingsScreen(PackListScreen parent, LoadoutProfile pack, List<String> knownGroups) {
        super(Component.translatable("worldpack.packsettings.title", pack.name));
        this.parent = parent;
        this.pack = pack;
        this.knownGroups = knownGroups;
        this.icon = pack.icon == null ? "" : pack.icon;
    }

    @Override
    protected void init() {
        this.nameBox = new EditBox(this.font, this.width / 2 - 100, NAME_Y, 200, 20, this.nameBox,
                Component.translatable("worldpack.packsettings.name"));
        this.nameBox.setMaxLength(48);
        if (this.nameBox.getValue().isEmpty()) this.nameBox.setValue(this.pack.name);
        addWidget(this.nameBox);

        // Longer than a name because it is a sentence, and it is searched: the pack list matches on
        // description, so "the one with the create contraptions" finds it.
        this.descriptionBox = new EditBox(this.font, this.width / 2 - 100, DESCRIPTION_Y, 200, 20,
                this.descriptionBox, Component.translatable("worldpack.packsettings.description"));
        this.descriptionBox.setMaxLength(256);
        if (this.descriptionBox.getValue().isEmpty()) {
            this.descriptionBox.setValue(this.pack.description == null ? "" : this.pack.description);
        }
        addWidget(this.descriptionBox);

        // Wider than a plain name allows: a group is now a path, and "Modded/Magic/Ars Nouveau"
        // does not fit in the 48 characters one segment used to need.
        this.groupBox = new EditBox(this.font, this.width / 2 - 100, GROUP_Y, 160, 20, this.groupBox,
                Component.translatable("worldpack.group.name"));
        this.groupBox.setMaxLength(96);
        if (this.groupBox.getValue().isEmpty()) this.groupBox.setValue(this.pack.group == null ? "" : this.pack.group);
        addWidget(this.groupBox);

        addRenderableWidget(Button.builder(Component.translatable("worldpack.group.pick"), b -> pickGroup())
                .bounds(this.width / 2 + 64, GROUP_Y, 36, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.group.pick_tip")))
                .build());

        // Narrowed to leave room for the preview alongside it. Seeing the picture next to the
        // control that changes it is better than seeing it underneath, and it buys back the height
        // the rows below need on a short screen.
        boolean icons = PackIcons.supported();
        addRenderableWidget(Button.builder(Component.translatable("worldpack.packsettings.icon"),
                        b -> this.minecraft.setScreen(new IconPickerScreen(this,
                                Component.translatable("worldpack.icon.title_pack", this.pack.name),
                                this.icon, picked -> {
                            this.icon = picked;
                            this.minecraft.setScreen(this);
                        })))
                .bounds(this.width / 2 - 100, ICON_Y, icons ? 78 : 160, BUTTON_H).build());
        if (icons) {
            this.desktopButton = addRenderableWidget(Button.builder(
                            Component.translatable("worldpack.desktop.button"), b -> desktopIcon())
                    .bounds(this.width / 2 - 18, ICON_Y, 78, BUTTON_H)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.translatable("worldpack.desktop.tip")))
                    .build());
        }

        // Two rows of two when there is height for them; on a short screen one row of four, as
        // wide as Save and Cancel, rather than rows sliding into each other.
        boolean oneRow = compact();
        int left = this.width / 2 + (oneRow ? -154 : -100);
        addRenderableWidget(Button.builder(Component.translatable("worldpack.packsettings.configs"),
                        b -> this.minecraft.setScreen(new PackConfigsScreen(this, this.pack)))
                .bounds(oneRow ? left : this.width / 2 - 154, lowerRowY(), oneRow ? 56 : 100, BUTTON_H).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.packsettings.promote"),
                        b -> promote())
                .bounds(oneRow ? left + 58 : this.width / 2 - 52, lowerRowY(), oneRow ? 60 : 100, BUTTON_H).build());

        if (!this.optionsLoaded) {
            this.options = this.pack.options == null ? null : this.pack.options.copy();
            this.memoryMb = this.pack.memoryMb;
            this.loaderVersion = this.pack.loaderVersion == null ? PackLoader.AUTO : this.pack.loaderVersion;
            this.optionsLoaded = true;
        }
        // Which NeoForge/Forge version a restart starts this pack on. A cycle rather than a list:
        // Auto, the launcher's, then whatever is installed - a version nobody installed is reached
        // through Auto, which installs it on the first switch.
        this.loaderButton = addRenderableWidget(Button.builder(loaderLabel(), b -> cycleLoader())
                .bounds(oneRow ? left + 254 : this.width / 2 + 50, lowerRowY(), oneRow ? 54 : 104, BUTTON_H)
                .tooltip(loaderTooltip())
                .build());
        // What the video button does is its tooltip, not a line of text under it: that line was
        // wider than a small window and took the height the rows needed.
        this.videoButton = addRenderableWidget(Button.builder(videoLabel(), b -> editVideo())
                .bounds(oneRow ? left + 120 : this.width / 2 - 100, videoY(), oneRow ? 74 : 128, BUTTON_H)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.translatable(
                        this.options == null ? "worldpack.packsettings.video_hint_off"
                                : "worldpack.packsettings.video_hint_on")))
                .build());
        this.memoryButton = addRenderableWidget(Button.builder(memoryLabel(), b -> cycleMemory())
                .bounds(oneRow ? left + 196 : this.width / 2 + 30, videoY(), oneRow ? 56 : 70, BUTTON_H)
                .tooltip(memoryTooltip())
                .build());

        // A third button only for a pack installed from a Modrinth modpack: there is no room for
        // another row on a short screen, and every other pack would carry a button that does
        // nothing. It leaves this screen unsaved - see ModpackUpdateScreen on why it does not
        // come back here.
        if (ModpackUpdateScreen.applies(this.pack)) {
            addRenderableWidget(Button.builder(Component.translatable("worldpack.group.save"),
                            b -> save())
                    .bounds(this.width / 2 - 154, this.height - 28, 100, 20).build());
            addRenderableWidget(Button.builder(
                            Component.translatable("worldpack.mpupdate.button"),
                            b -> this.minecraft.setScreen(
                                    new ModpackUpdateScreen(this.parent, this.pack)))
                    .bounds(this.width / 2 - 50, this.height - 28, 100, 20)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.translatable("worldpack.mpupdate.button_tip")))
                    .build());
            addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                    .bounds(this.width / 2 + 54, this.height - 28, 100, 20).build());
        } else {
            addRenderableWidget(Button.builder(Component.translatable("worldpack.group.save"),
                            b -> save())
                    .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
            addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                    .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());
        }

        setInitialFocus(this.nameBox);
    }

    /** Off the render thread: Windows takes about a second to make a shortcut. */
    private void desktopIcon() {
        this.desktopButton.active = false;
        this.renameError = null;
        Thread worker = new Thread(() -> {
            String problem = PackIcons.create(WorldPackMod.gameDir(), this.pack);
            this.minecraft.execute(() -> {
                this.desktopButton.active = problem != null;
                if (problem == null) this.desktopButton.setMessage(Component.translatable("worldpack.desktop.done"));
                else this.renameError = Component.translatable(problem);
            });
        }, "worldpack-desktop-icon");
        worker.setDaemon(true);
        worker.start();
    }

    /** Where Save and Cancel sit, and the edge everything above them is measured from. */
    private int buttonRowY() {
        return this.height - 28;
    }

    /** The Video / RAM row, just above Save and Cancel. */
    private int videoY() {
        return buttonRowY() - ROW_GAP - 2 - BUTTON_H;
    }

    /**
     * Whether the screen is too short for Configs / Make preset as a row of their own above Video /
     * RAM. Then all four share one row, as wide as the Save and Cancel row below it.
     */
    private boolean compact() {
        return videoY() - ROW_GAP - BUTTON_H < TOP_END + ROW_GAP;
    }

    /** The Configs / Make preset row: the Video row itself on a short screen. */
    private int lowerRowY() {
        return compact() ? videoY() : videoY() - ROW_GAP - BUTTON_H;
    }

    /**
     * Opens the settings the pack asks for, field by field.
     *
     * <p>This button used to be the whole feature: one click captured every live video setting, a
     * second click threw them all away. That is a fine way to seed a pack and a hopeless way to
     * change one number, so it now leads to {@link OptionsEditScreen} - which still offers capture,
     * as one button among several rather than as the only thing on offer.
     *
     * <p>Held in {@link #options} until Save, exactly as before, so Cancel on this screen still
     * discards whatever was done in there.
     */
    private void editVideo() {
        this.minecraft.setScreen(new OptionsEditScreen(this,
                Component.translatable("worldpack.videoopt.title_pack", this.pack.name),
                this.options, edited -> {
            this.options = edited;
            this.videoButton.setMessage(videoLabel());
            this.minecraft.setScreen(this);
        }));
    }

    /** The sizes offered after Auto and Launcher, in MB, up to the computer's limit. */
    private static final int[] MEMORY_STEPS = {2048, 3072, 4096, 6144, 8192, 10240, 12288, 16384, 20480, 24576, 32768};

    /** Auto, then Launcher, then the sizes this computer can give, then back to Auto. */
    private void cycleMemory() {
        long ceiling = PackMemory.safeMaxMb();
        if (ceiling <= 0) ceiling = Long.MAX_VALUE;
        int next = PackMemory.AUTO;
        if (this.memoryMb == PackMemory.AUTO) {
            next = PackMemory.LAUNCHER;
        } else {
            int from = this.memoryMb == PackMemory.LAUNCHER ? 0 : this.memoryMb;
            for (int step : MEMORY_STEPS) {
                if (step > from && step <= ceiling) {
                    next = step;
                    break;
                }
            }
        }
        this.memoryMb = next;
        this.memoryButton.setMessage(memoryLabel());
        this.memoryButton.setTooltip(memoryTooltip());
    }

    /** What a restart into this pack would get, as the button shows it. */
    private Component memoryLabel() {
        if (this.memoryMb == PackMemory.AUTO) {
            int mb = PackMemory.forRestart(PackMemory.AUTO, this.pack.enabledMods.size());
            return Component.translatable("worldpack.packsettings.memory_auto_size",
                    gigabytes(mb > 0 ? mb : PackMemory.launcherMb()));
        }
        return Component.translatable("worldpack.packsettings.memory", this.memoryMb < 0
                ? Component.translatable("worldpack.packsettings.memory_launcher")
                : Component.literal(gigabytes(this.memoryMb)));
    }

    private net.minecraft.client.gui.components.Tooltip memoryTooltip() {
        long ceiling = PackMemory.safeMaxMb();
        Component limit = ceiling > 0 ? Component.literal(gigabytes(ceiling))
                : Component.translatable("worldpack.packsettings.memory_unknown");
        String key = this.memoryMb == PackMemory.AUTO ? "worldpack.packsettings.memory_tip_auto"
                : this.memoryMb < 0 ? "worldpack.packsettings.memory_tip_launcher"
                : "worldpack.packsettings.memory_tip_fixed";
        return net.minecraft.client.gui.components.Tooltip.create(Component.translatable(key,
                this.pack.enabledMods.size(), limit, gigabytes(PackMemory.launcherMb())));
    }

    private void cycleLoader() {
        List<String> order = new java.util.ArrayList<>(List.of(PackLoader.AUTO, PackLoader.LAUNCHER));
        String launcher = PackLoader.launcher();
        for (String v : PackLoader.installedVersions()) if (!v.equals(launcher)) order.add(v);
        // A version set by hand and uninstalled since stays reachable until it is cycled past.
        if (!order.contains(this.loaderVersion)) order.add(this.loaderVersion);
        this.loaderVersion = order.get((order.indexOf(this.loaderVersion) + 1) % order.size());
        this.loaderButton.setMessage(loaderLabel());
        this.loaderButton.setTooltip(loaderTooltip());
    }

    private Component loaderLabel() {
        Component value = PackLoader.AUTO.equals(this.loaderVersion)
                ? Component.translatable("worldpack.packsettings.loader_auto")
                : PackLoader.LAUNCHER.equals(this.loaderVersion)
                ? Component.translatable("worldpack.packsettings.loader_launcher")
                : Component.literal(this.loaderVersion);
        if (compact()) return value;
        return Component.translatable("worldpack.packsettings.loader", loaderName(), value);
    }

    private net.minecraft.client.gui.components.Tooltip loaderTooltip() {
        String key = PackLoader.AUTO.equals(this.loaderVersion) ? "worldpack.packsettings.loader_tip_auto"
                : PackLoader.LAUNCHER.equals(this.loaderVersion) ? "worldpack.packsettings.loader_tip_launcher"
                : "worldpack.packsettings.loader_tip_fixed";
        return net.minecraft.client.gui.components.Tooltip.create(Component.translatable(key,
                loaderName(), String.valueOf(PackLoader.launcher()), this.loaderVersion));
    }

    private static String loaderName() {
        LoaderVersions.Loader loader = PackLoader.loader();
        return loader == null ? "Loader" : DependencyChecker.platformName(loader.id());
    }

    /** 6144 reads 6 GB, 3584 reads 3.5 GB. */
    private static String gigabytes(long mb) {
        return mb % 1024 == 0 ? (mb / 1024) + " GB"
                : String.format(java.util.Locale.ROOT, "%.1f GB", mb / 1024.0);
    }

    private Component videoLabel() {
        if (this.options == null) return Component.translatable("worldpack.packsettings.video_off");
        // Render and simulation distance are named because they are the two most often looked for.
        // Either may now be unset on its own, which the old all-or-nothing capture could not
        // produce and which a bare toString would print as "null".
        if (compact()) return Component.translatable("worldpack.packsettings.video_set");
        return Component.translatable("worldpack.packsettings.video_on",
                describe(this.options.renderDistance), describe(this.options.simulationDistance));
    }

    /** A managed value, or a dash for one the pack leaves to the player. */
    private static String describe(Object value) {
        return value == null ? "-" : String.valueOf(value);
    }

    /**
     * Turns this pack into a preset the modpack ships.
     *
     * <p>Here rather than on the pack list because it is a property of one pack, and because the
     * list has no room left. Presets are how an author hands players a starting point, so an author
     * needed a way to make one that was not "edit the JSON by hand".
     */
    private void promote() {
        if (!applyEdits()) return;
        Path gameDir = WorldPackMod.gameDir();
        boolean overwrites = Storage.presetExists(gameDir, this.pack.name);

        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (!confirmed) {
                this.minecraft.setScreen(this);
                return;
            }
            Storage.promoteToPreset(gameDir, this.pack);
            this.parent.refreshFromDisk();
            this.minecraft.setScreen(this.parent);
        }, Component.translatable("worldpack.packsettings.promote_title", this.pack.name),
                Component.translatable(overwrites
                        ? "worldpack.packsettings.promote_body_overwrite"
                        : "worldpack.packsettings.promote_body", this.pack.name),
                Component.translatable("worldpack.packsettings.promote_confirm"),
                CommonComponents.GUI_CANCEL));
    }

    /**
     * Steps through the groups already in use, parent folders included.
     *
     * <p>{@link Groups#expand} is what puts {@code Modded} in the cycle when the only group anybody
     * has typed is {@code Modded/Magic/Ars} - without it there would be no way to put a pack in a
     * folder that so far holds nothing but other folders.
     */
    private void pickGroup() {
        List<String> paths = Groups.expand(this.knownGroups);
        if (paths.isEmpty()) return;
        String current = Groups.normalise(this.groupBox.getValue());
        int i = -1;
        for (int n = 0; n < paths.size(); n++) {
            if (paths.get(n).equalsIgnoreCase(current)) {
                i = n;
                break;
            }
        }
        this.groupBox.setValue(paths.get((i + 1) % paths.size()));
    }

    private void save() {
        if (applyEdits()) {
            this.parent.refreshFromDisk();
            this.minecraft.setScreen(this.parent);
        }
    }

    /**
     * Writes the pack, renaming it first if the name changed.
     *
     * <p>Rename before save, because the name decides which file gets written. It is also the key
     * for the pack's configs, its worlds and any queued switch, so it is a real operation rather
     * than a field assignment — {@link Storage#renamePack} moves the rest.
     *
     * @return false when the screen should stay open, i.e. the new name cannot be used
     */
    private boolean applyEdits() {
        Path gameDir = WorldPackMod.gameDir();
        // Normalised on the way in, so "Modded / Magic " and "Modded/Magic" are one folder in the
        // list rather than two that look identical.
        this.pack.group = Groups.normalise(this.groupBox.getValue());
        this.pack.description = this.descriptionBox.getValue().trim();
        this.pack.icon = this.icon;
        this.pack.memoryMb = this.memoryMb;
        this.pack.loaderVersion = this.loaderVersion;
        this.pack.options = this.options;

        String wanted = this.nameBox.getValue().trim();
        String previous = this.pack.name;
        if (!wanted.equalsIgnoreCase(previous)) {
            if (wanted.isEmpty()) {
                this.renameError = Component.translatable("worldpack.packsettings.rename_empty");
                return false;
            }
            if (Storage.nameInUse(gameDir, wanted, previous)) {
                this.renameError = Component.translatable("worldpack.packsettings.rename_taken", wanted);
                return false;
            }
            if (!Storage.renamePack(gameDir, this.pack, wanted)) {
                this.renameError = Component.translatable("worldpack.packsettings.rename_failed");
                return false;
            }
            // Worlds store the pack's name, and only the client can enumerate saves.
            this.parent.repointWorlds(previous, this.pack.name);
        }
        this.renameError = null;
        Storage.saveProfile(gameDir, this.pack);
        return true;
    }


    @Override
    public void tick() {
        this.nameBox.tick();
        this.descriptionBox.tick();
        this.groupBox.tick();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        g.drawString(this.font, Component.translatable("worldpack.packsettings.name"),
                this.width / 2 - 100, NAME_Y - 12, 0xA0A0A0, false);
        this.nameBox.render(g, mouseX, mouseY, partial);
        g.drawString(this.font, Component.translatable("worldpack.packsettings.description"),
                this.width / 2 - 100, DESCRIPTION_Y - 12, 0xA0A0A0, false);
        this.descriptionBox.render(g, mouseX, mouseY, partial);
        Component groupLabel = Component.translatable("worldpack.group.name");
        g.drawString(this.font, groupLabel, this.width / 2 - 100, GROUP_Y - 12, 0xA0A0A0, false);
        // Beside the label, because the row under the box is a button. Without this the nesting is
        // reachable and invisible - a field labelled "Group" gives nobody a reason to type a slash.
        g.drawString(this.font, Component.translatable("worldpack.group.nest_hint")
                        .withStyle(ChatFormatting.DARK_GRAY),
                this.width / 2 - 96 + this.font.width(groupLabel), GROUP_Y - 12, 0xFFFFFF, false);
        this.groupBox.render(g, mouseX, mouseY, partial);
        if (this.renameError != null) {
            g.drawCenteredString(this.font, this.renameError.copy().withStyle(ChatFormatting.RED),
                    this.width / 2, NAME_Y + 22, 0xFFFFFF);
        }

        // Show the icon rather than only its file name: the whole point of choosing one is what
        // it looks like in the list. The slot is drawn whether or not there is one in it, so an
        // empty square says "no icon" without needing a line of text to say it.
        int iconX = this.width / 2 + 66;
        int iconY = ICON_Y - 2;
        g.fill(iconX - 1, iconY - 1, iconX + ICON_SIZE + 1, iconY + ICON_SIZE + 1, 0xFF000000);
        g.fill(iconX, iconY, iconX + ICON_SIZE, iconY + ICON_SIZE, 0xFF202020);
        // No icon of its own shows the grass block, exactly as the pack's tile does.
        com.example.worldpack.client.Icons.drawPack(g, this.icon, iconX, iconY, ICON_SIZE);

        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods)
                || this.nameBox.keyPressed(key, scan, mods)
                || this.descriptionBox.keyPressed(key, scan, mods)
                || this.groupBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.nameBox.charTyped(c, mods)
                || this.descriptionBox.charTyped(c, mods)
                || this.groupBox.charTyped(c, mods)
                || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }
}
