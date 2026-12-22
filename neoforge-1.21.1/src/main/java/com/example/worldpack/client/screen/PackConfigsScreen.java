package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.PackConfigs;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * The config files one pack owns, and the way in to editing them.
 *
 * <p>Reachable from the pack list without loading the pack, which is the whole requirement: a pack
 * you are not running is exactly the one you most need to set up before switching to it. Nothing
 * here needs the mods to be loaded, because every file is read from disk and every piece of help
 * text comes out of the file itself.
 */
public class PackConfigsScreen extends Screen {

    private final Screen parent;
    private final LoadoutProfile pack;

    private FileList list;
    private Button editButton;
    private Button removeButton;

    public PackConfigsScreen(Screen parent, LoadoutProfile pack) {
        super(Component.translatable("worldpack.configs.title", pack.name));
        this.parent = parent;
        this.pack = pack;
    }

    @Override
    protected void init() {
        this.list = new FileList(this.minecraft);
        addWidget(this.list);
        reload();

        this.editButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.configs.edit"), b -> edit())
                .bounds(this.width / 2 - 154, this.height - 52, 100, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.configs.add"),
                        b -> this.minecraft.setScreen(new ConfigBrowserScreen(this, this.pack)))
                .bounds(this.width / 2 - 50, this.height - 52, 100, 20).build());

        this.removeButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.configs.remove"), b -> remove())
                .bounds(this.width / 2 + 54, this.height - 52, 100, 20).build());

        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());

        updateButtons();
    }

    /** Re-reads from disk; the browser and the editor both call this on the way back. */
    public void reload() {
        this.list.setFiles(PackConfigs.managed(WorldPackMod.gameDir(), this.pack.name));
        updateButtons();
    }

    private void updateButtons() {
        FileList.Entry selected = this.list == null ? null : this.list.getSelected();
        if (this.removeButton != null) this.removeButton.active = selected != null;
        if (this.editButton != null) {
            this.editButton.active = selected != null
                    && PackConfigs.editable(WorldPackMod.gameDir(), this.pack.name, selected.name);
        }
    }

    private void edit() {
        FileList.Entry e = this.list.getSelected();
        if (e == null) return;
        Path file = PackConfigs.packFile(WorldPackMod.gameDir(), this.pack.name, e.name);
        this.minecraft.setScreen(new ConfigEditScreen(this, this.pack.name, e.name, file));
    }

    private void remove() {
        FileList.Entry e = this.list.getSelected();
        if (e == null) return;
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) PackConfigs.release(WorldPackMod.gameDir(), this.pack.name, e.name);
            this.minecraft.setScreen(this);
            reload();
        }, Component.translatable("worldpack.configs.remove_title"),
                Component.translatable("worldpack.configs.remove_body", e.name),
                Component.translatable("worldpack.configs.remove"), CommonComponents.GUI_CANCEL));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);

        Component hint = this.list.children().isEmpty()
                ? Component.translatable("worldpack.configs.empty")
                : Component.translatable("worldpack.configs.hint");
        g.drawCenteredString(this.font, hint.copy().withStyle(ChatFormatting.GRAY),
                this.width / 2, this.height - 66, 0xFFFFFF);

    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private class FileList extends ObjectSelectionList<FileList.Entry> {

        FileList(Minecraft mc) {
            super(mc, PackConfigsScreen.this.width, PackConfigsScreen.this.height - 72 - 32, 32, 24);
        }

        void setFiles(List<String> names) {
            clearEntries();
            for (String n : names) addEntry(new Entry(n));
        }

        @Override
        public void setSelected(Entry entry) {
            super.setSelected(entry);
            PackConfigsScreen.this.updateButtons();
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            final String name;

            Entry(String name) {
                this.name = name;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                g.drawString(FileList.this.minecraft.font, this.name, left + 4, top + 2, 0xFFFFFF, false);
                // Saying which files cannot be edited here, and why, beats a greyed-out button with
                // no explanation.
                boolean canEdit = PackConfigs.editable(
                        WorldPackMod.gameDir(), PackConfigsScreen.this.pack.name, this.name);
                g.drawString(FileList.this.minecraft.font,
                        Component.translatable(canEdit
                                ? "worldpack.configs.editable"
                                : "worldpack.configs.whole_file").withStyle(ChatFormatting.DARK_GRAY),
                        left + 4, top + 12, 0xFFFFFF, false);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                FileList.this.setSelected(this);
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", this.name);
            }
        }
    }
}
