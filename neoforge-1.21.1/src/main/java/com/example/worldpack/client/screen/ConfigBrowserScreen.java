package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.PackConfigs;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.util.List;
import java.util.Locale;

/**
 * Picks a file out of {@code config/} for a pack to own.
 *
 * <p>Adoption is opt-in, so this is where it happens. Taking a file copies the version currently in
 * {@code config/} — what you already have set up is the sane starting point, and it means adopting a
 * config never changes behaviour by itself.
 */
public class ConfigBrowserScreen extends Screen {

    private final PackConfigsScreen parent;
    private final LoadoutProfile pack;

    private EditBox searchBox;
    private FileList list;
    private Button addButton;
    private String search = "";

    public ConfigBrowserScreen(PackConfigsScreen parent, LoadoutProfile pack) {
        super(Component.translatable("worldpack.configs.add_title", pack.name));
        this.parent = parent;
        this.pack = pack;
    }

    @Override
    protected void init() {
        this.searchBox = new EditBox(this.font, this.width / 2 - 100, 24, 200, 20, this.searchBox,
                Component.translatable("selectWorld.search"));
        this.searchBox.setValue(this.search);
        this.searchBox.setResponder(v -> {
            this.search = v;
            refresh();
        });
        addWidget(this.searchBox);

        this.list = new FileList(this.minecraft);
        addWidget(this.list);
        refresh();

        this.addButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.configs.take"), b -> take())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        updateButtons();
    }

    private void refresh() {
        List<String> all = PackConfigs.candidates(WorldPackMod.gameDir(), this.pack.name);
        String q = this.search.toLowerCase(Locale.ROOT).trim();
        this.list.setFiles(q.isEmpty()
                ? all
                : all.stream().filter(n -> n.toLowerCase(Locale.ROOT).contains(q)).toList());
        updateButtons();
    }

    private void updateButtons() {
        if (this.addButton != null) {
            this.addButton.active = this.list != null && this.list.getSelected() != null;
        }
    }

    private void take() {
        FileList.Entry e = this.list.getSelected();
        if (e == null) return;
        PackConfigs.adopt(WorldPackMod.gameDir(), this.pack.name, e.name);
        this.parent.reload();
        refresh();
    }


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        this.list.render(g, mouseX, mouseY, partial);
        this.searchBox.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);
        g.drawCenteredString(this.font, Component.translatable("worldpack.configs.add_hint")
                .withStyle(ChatFormatting.GRAY), this.width / 2, this.height - 42, 0xFFFFFF);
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
        this.parent.reload();
        this.minecraft.setScreen(this.parent);
    }

    private class FileList extends ObjectSelectionList<FileList.Entry> {

        FileList(Minecraft mc) {
            super(mc, ConfigBrowserScreen.this.width, ConfigBrowserScreen.this.height - 48 - 50, 50, 24);
        }

        void setFiles(List<String> names) {
            clearEntries();
            for (String n : names) addEntry(new Entry(n));
        }

        @Override
        public void setSelected(Entry entry) {
            super.setSelected(entry);
            ConfigBrowserScreen.this.updateButtons();
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            final String name;
            private final boolean directory;

            Entry(String name) {
                this.name = name;
                this.directory = Files.isDirectory(
                        PackConfigs.liveFile(WorldPackMod.gameDir(), name));
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                g.drawString(FileList.this.minecraft.font, this.name, left + 4, top + 2, 0xFFFFFF, false);
                String key = this.directory ? "worldpack.configs.kind_folder"
                        : com.example.worldpack.core.ConfigDocument.supports(this.name)
                        ? "worldpack.configs.kind_toml"
                        : "worldpack.configs.kind_other";
                g.drawString(FileList.this.minecraft.font,
                        Component.translatable(key).withStyle(ChatFormatting.DARK_GRAY),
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
