package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.ConfigDocument;
import com.example.worldpack.core.TomlDocument;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Edits one of a pack's TOML or JSON configs, in game, without the mod being loaded.
 *
 * <p>There is no config spec to work from — the pack may not be the one running — so every control
 * here is built from the file: the value's shape decides the control, and the author's own comment
 * lines become the help text. That is why {@code #default: true} and
 * {@code #(takes effect after restart)} show up under a setting; the mod author wrote them and Forge
 * put them in the file.
 *
 * <p>Only booleans, numbers and strings are editable. Lists and anything unrecognised are shown
 * greyed out rather than guessed at: a setting the player cannot break beats an edit that silently
 * corrupts a config and sends the mod back to its defaults.
 */
public class ConfigEditScreen extends Screen {

    private final PackConfigsScreen parent;
    private final String packName;
    private final Path file;

    private ConfigDocument document;
    private SettingList list;
    private EditBox valueBox;
    private Button applyButton;
    private boolean dirty;
    private boolean unreadable;

    public ConfigEditScreen(PackConfigsScreen parent, String packName, String fileName, Path file) {
        super(Component.literal(fileName));
        this.parent = parent;
        this.packName = packName;
        this.file = file;
    }

    @Override
    protected void init() {
        if (this.document == null) {
            try {
                this.document = ConfigDocument.read(this.file);
            } catch (IOException e) {
                WorldPackMod.LOGGER.error("Could not read config {}", this.file, e);
                this.document = ConfigDocument.empty();
                this.unreadable = true;
            }
        }

        this.list = new SettingList(this.minecraft);
        addWidget(this.list);
        this.list.setEntries(this.document.entries());

        this.valueBox = new EditBox(this.font, this.width / 2 - 154, this.height - 76, 200, 20,
                this.valueBox, Component.translatable("worldpack.config.value"));
        this.valueBox.setMaxLength(512);
        addWidget(this.valueBox);

        this.applyButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.config.apply"), b -> applyValue())
                .bounds(this.width / 2 + 54, this.height - 76, 100, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.config.save"), b -> save())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        updateEditor();
    }

    /** Loads the selected setting into the value box, or hides it for one that cannot be edited. */
    private void updateEditor() {
        TomlDocument.Entry e = selected();
        // Longer than the box holds, and Set would write back only the part that fitted.
        boolean editable = e != null && e.editable() && e.kind() != TomlDocument.Kind.BOOLEAN
                && this.document.shown(e).length() <= 512;
        this.valueBox.setVisible(editable);
        this.applyButton.visible = editable;
        this.applyButton.active = editable;
        if (editable) this.valueBox.setValue(this.document.shown(e));
    }

    private TomlDocument.Entry selected() {
        SettingList.Entry row = this.list == null ? null : this.list.getSelected();
        return row == null ? null : row.entry;
    }

    /** A boolean needs no text box; clicking the row is the whole interaction. */
    private void toggleBoolean(SettingList.Entry row) {
        TomlDocument.Entry e = row.entry;
        change(e, String.valueOf(!e.asBoolean()));
    }

    private void applyValue() {
        TomlDocument.Entry e = selected();
        if (e == null || !e.editable()) return;

        String text = this.valueBox.getValue().trim();
        // Refusing is the point: a number key holding a word is how a mod silently falls back to
        // defaults with nothing said about it.
        if (!this.document.accepts(e, text)) return;
        change(e, text);
    }

    private void change(TomlDocument.Entry e, String text) {
        try {
            this.document.set(e, text);
        } catch (IOException ex) {
            WorldPackMod.LOGGER.error("Could not change {} in {}", e.qualifiedKey(), this.file, ex);
            return;
        }
        this.dirty = true;
        reindex();
    }

    /**
     * Shows the settings again, as they would now be written.
     *
     * <p>In memory only. Nothing reaches disk until Save, which is what makes Cancel mean something.
     */
    private void reindex() {
        int index = this.list.children().indexOf(this.list.getSelected());
        this.list.setEntries(this.document.entries());
        if (index >= 0 && index < this.list.children().size()) {
            this.list.setSelected(this.list.children().get(index));
        }
        updateEditor();
    }

    private void save() {
        try {
            // Never over a file that could not be read: that would save an empty one.
            if (this.dirty) this.document.write(this.file);
        } catch (IOException e) {
            // Staying on the screen keeps the edits alive, which beats returning to the list as
            // though they had been stored.
            WorldPackMod.LOGGER.error("Could not write config {}", this.file, e);
            return;
        }
        this.dirty = false;
        this.parent.reload();
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public void tick() {
        this.valueBox.tick();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFF);
        g.drawCenteredString(this.font, Component.translatable("worldpack.config.subtitle", this.packName)
                .withStyle(ChatFormatting.GRAY), this.width / 2, 20, 0xFFFFFF);

        if (this.valueBox.isVisible()) this.valueBox.render(g, mouseX, mouseY, partial);
        else {
            TomlDocument.Entry e = selected();
            Component note = e == null
                    ? Component.translatable(this.unreadable ? "worldpack.config.unreadable" : "worldpack.config.pick")
                    : e.kind() == TomlDocument.Kind.BOOLEAN
                    ? Component.translatable("worldpack.config.click_toggle")
                    : Component.translatable("worldpack.config.not_editable");
            g.drawCenteredString(this.font, note.copy().withStyle(ChatFormatting.GRAY),
                    this.width / 2, this.height - 70, 0xFFFFFF);
        }

        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.valueBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.valueBox.charTyped(c, mods) || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        if (!this.dirty) {
            this.minecraft.setScreen(this.parent);
            return;
        }
        // Edits live only in memory until Save, so leaving would drop them without a word.
        this.minecraft.setScreen(new ConfirmScreen(discard -> {
            if (discard) this.minecraft.setScreen(this.parent);
            else this.minecraft.setScreen(this);
        }, Component.translatable("worldpack.config.discard_title"),
                Component.translatable("worldpack.config.discard_body"),
                Component.translatable("worldpack.config.discard"), CommonComponents.GUI_CANCEL));
    }

    private class SettingList extends ObjectSelectionList<SettingList.Entry> {

        SettingList(Minecraft mc) {
            super(mc, ConfigEditScreen.this.width, ConfigEditScreen.this.height, 34,
                    ConfigEditScreen.this.height - 84, 32);
        }

        void setEntries(List<TomlDocument.Entry> entries) {
            clearEntries();
            List<TomlDocument.Entry> copy = new ArrayList<>(entries);
            for (TomlDocument.Entry e : copy) addEntry(new Entry(e));
        }

        @Override
        public void setSelected(Entry entry) {
            super.setSelected(entry);
            ConfigEditScreen.this.updateEditor();
        }

        @Override
        public int getRowWidth() {
            return 320;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            final TomlDocument.Entry entry;

            Entry(TomlDocument.Entry entry) {
                this.entry = entry;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = SettingList.this.minecraft.font;

                Component name = Component.literal(this.entry.key())
                        .withStyle(this.entry.editable() ? ChatFormatting.WHITE : ChatFormatting.GRAY);
                g.drawString(font, name, left + 4, top + 1, 0xFFFFFF, false);

                Component value = Component.literal(SettingList.this.minecraft.font.plainSubstrByWidth(
                                ConfigEditScreen.this.document.shown(this.entry), rowWidth / 2))
                        .withStyle(this.entry.editable() ? ChatFormatting.YELLOW : ChatFormatting.DARK_GRAY);
                g.drawString(font, value, left + rowWidth - 4 - font.width(value), top + 1, 0xFFFFFF, false);

                // The author's own words, trimmed to the row. Without a config spec this is the
                // only explanation of what the setting does.
                String help = this.entry.comment();
                if (!help.isEmpty()) {
                    g.drawString(font, font.plainSubstrByWidth(help, rowWidth - 8),
                            left + 4, top + 12, 0x808080, false);
                }
                if (!this.entry.section().isEmpty()) {
                    g.drawString(font, Component.literal(this.entry.section())
                                    .withStyle(ChatFormatting.DARK_AQUA),
                            left + 4, top + 22, 0xFFFFFF, false);
                }
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                SettingList.this.setSelected(this);
                if (this.entry.kind() == TomlDocument.Kind.BOOLEAN) {
                    ConfigEditScreen.this.toggleBoolean(this);
                }
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select",
                        this.entry.key() + " " + this.entry.display());
            }
        }
    }
}
