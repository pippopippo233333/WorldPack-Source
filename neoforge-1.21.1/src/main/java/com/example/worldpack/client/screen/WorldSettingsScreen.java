package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.IconCache;
import com.example.worldpack.client.OptionsBridge;
import com.example.worldpack.core.Groups;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * A world's group, icon, and whether it keeps its own video settings.
 *
 * <p>Per-world options are captured from the live {@link net.minecraft.client.Options} rather than
 * rebuilt as a copy of Minecraft's video screen: tracking every option Mojang adds, and every option
 * a mod adds, is not a job worth signing up for. <b>Capture current settings</b> takes whatever the
 * player has set up at that moment, and inside the world they go on editing normally, with the
 * changes written back on the way out.
 *
 * <p>What capture cannot do is change one number, so the eleven settings a world actually stores are
 * also editable one at a time through {@link OptionsEditScreen}. Both routes write the same
 * snapshot; capture is the fast one and the editor is the precise one.
 *
 * <p>There is no summary of the values on this screen. There was one - a "render 12 sim 12 fov 70"
 * line - from back when the only control was an on/off toggle and the numbers were otherwise
 * invisible. The editor lists all eleven with their names, so the line said less than the button
 * that opens it, while being drawn on top of the icon button underneath it.
 */
public class WorldSettingsScreen extends Screen {

    private final WorldPackScreen parent;
    private final WorldRecord record;
    private final List<String> knownGroups;

    private EditBox groupBox;
    /** Chosen icon file name, held here until Save so Cancel really cancels. */
    private String icon;
    private Button optionsButton;

    private static final int BUTTON_H = 20;
    private static final int ICON_Y = 148;
    /** Beside the icon button, not under it: the rows below have nowhere left to go. */
    private static final int ICON_SIZE = 24;

    public WorldSettingsScreen(WorldPackScreen parent, WorldRecord record, String worldName,
                               List<String> knownGroups) {
        super(Component.translatable("worldpack.settings.title", worldName));
        this.parent = parent;
        this.record = record;
        this.knownGroups = new ArrayList<>(knownGroups);
    }

    @Override
    protected void init() {
        this.groupBox = new EditBox(this.font, this.width / 2 - 100, 60, 200, 20, this.groupBox,
                Component.translatable("worldpack.settings.group"));
        // Room for a path: a group may now be "Modded/Magic/Ars Nouveau", not one short word.
        this.groupBox.setMaxLength(96);
        this.groupBox.setValue(this.record.group == null ? "" : this.record.group);
        addWidget(this.groupBox);

        // Cycling through groups that already exist saves typing them exactly, which is what makes
        // a group actually stick rather than becoming "Magic" and "magic ".
        addRenderableWidget(Button.builder(Component.translatable("worldpack.settings.pick_group"),
                        b -> cycleGroup())
                .bounds(this.width / 2 + 104, 60, 60, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.group.pick_tip")))
                .build());

        this.optionsButton = addRenderableWidget(Button.builder(optionsLabel(), b -> editOptions())
                .bounds(this.width / 2 - 100, 100, 200, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.settings.capture"),
                        b -> capture())
                .bounds(this.width / 2 - 100, 124, 200, 20).build());

        if (this.icon == null) this.icon = this.record.icon == null ? "" : this.record.icon;
        addRenderableWidget(Button.builder(Component.translatable("worldpack.settings.icon"),
                        b -> this.minecraft.setScreen(new IconPickerScreen(this,
                                Component.translatable("worldpack.icon.title_world"),
                                this.icon, picked -> {
                            this.icon = picked;
                            this.minecraft.setScreen(this);
                        })))
                .bounds(this.width / 2 - 100, ICON_Y, 160, BUTTON_H).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.settings.save"), b -> save())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        setInitialFocus(this.groupBox);
    }

    /**
     * Steps through the groups this pack's worlds already use, parent folders included.
     *
     * <p>The parents come from {@link Groups#expand}: with only the paths actually typed there
     * would be no way to file a world directly in a folder that so far holds nothing but other
     * folders.
     */
    private void cycleGroup() {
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

    private Component optionsLabel() {
        boolean on = this.record.options != null;
        return Component.translatable("worldpack.settings.own_options",
                (on ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF).copy()
                        .withStyle(on ? ChatFormatting.GREEN : ChatFormatting.GRAY));
    }

    /**
     * Opens the per-setting editor.
     *
     * <p>This button used to be a plain on/off toggle, where "on" meant "capture everything I have
     * right now". That made the two states easy to describe and impossible to work with: there was
     * no way to say "this world pins the framerate limit and nothing else". The editor writes the
     * same field, so the label above it still reads on or off - it is just that off is now something
     * you arrive at by clearing the last setting rather than by pressing the button twice.
     *
     * <p>Written straight to {@link #record} rather than held aside, matching the rest of this
     * screen: capture has always changed the record immediately and only Save writes it to disk.
     */
    private void editOptions() {
        this.minecraft.setScreen(new OptionsEditScreen(this,
                Component.translatable("worldpack.videoopt.title_world"),
                this.record.options, edited -> {
            this.record.options = edited;
            this.optionsButton.setMessage(optionsLabel());
            this.minecraft.setScreen(this);
        }));
    }

    private void capture() {
        this.record.options = OptionsBridge.capture(this.minecraft.options);
        this.optionsButton.setMessage(optionsLabel());
    }

    private void save() {
        // Normalised rather than merely trimmed, so a stray slash or a space around one does not
        // create a second folder that looks the same as the first.
        this.record.group = Groups.normalise(this.groupBox.getValue());
        this.record.icon = this.icon == null ? "" : this.icon;
        Storage.saveWorldRecord(WorldPackMod.gameDir(), this.record);
        this.parent.refreshFromDisk();
        this.minecraft.setScreen(this.parent);
    }


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 16, 0xFFFFFF);
        Component groupLabel = Component.translatable("worldpack.settings.group");
        g.drawString(this.font, groupLabel, this.width / 2 - 100, 48, 0xA0A0A0, false);
        // Beside the label, because the row under the box is a button. Without this the nesting is
        // reachable and invisible - a field labelled "Group" gives nobody a reason to type a slash.
        g.drawString(this.font, Component.translatable("worldpack.group.nest_hint")
                        .withStyle(ChatFormatting.DARK_GRAY),
                this.width / 2 - 96 + this.font.width(groupLabel), 48, 0xFFFFFF, false);

        this.groupBox.render(g, mouseX, mouseY, partial);

        // The picture next to the control that changes it, and drawn whether or not there is
        // one, so an empty square says "no icon" without a line of text saying it.
        int iconX = this.width / 2 + 66;
        int iconY = ICON_Y - 2;
        g.fill(iconX - 1, iconY - 1, iconX + ICON_SIZE + 1, iconY + ICON_SIZE + 1, 0xFF000000);
        // No icon of its own shows the world's screenshot, exactly as its tile does.
        com.example.worldpack.client.Icons.drawWorld(g, this.icon, this.record.levelId, iconX, iconY, ICON_SIZE);

        // Anchored to the button row rather than to a fixed Y. The line it replaced was placed at
        // 156 to sit under a row at 148, which is to say on top of it - the two halves of this
        // screen were measured from opposite edges and only agreed at one screen height.
        g.drawCenteredString(this.font, Component.translatable("worldpack.settings.hint")
                .withStyle(ChatFormatting.DARK_GRAY), this.width / 2, this.height - 42, 0xFFFFFF);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.groupBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.groupBox.charTyped(c, mods) || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }
}
