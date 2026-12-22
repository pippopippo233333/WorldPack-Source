package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Puts a world into an existing pack, saying first what that would change.
 *
 * <p>The two directions are not equally serious and are not presented as though they were. A mod
 * the world has actually booted with may have blocks, items or entities saved in it, so a pack that
 * turns it off can break saved content permanently — that list comes first, in red. A mod the pack
 * adds has never touched this save and is at worst a surprise.
 *
 * <p>It warns and then allows. Refusing outright would be defensible right up until someone has a
 * good reason — retiring a mod deliberately, or recovering a world whose mod no longer exists — and
 * then there would be no way through at all.
 */
public class AssignPackScreen extends Screen {

    private final OrphanWorldScreen parent;
    private final WorldRecord record;
    private final String worldName;
    private final List<ModJar> jars;
    private final List<LoadoutProfile> packs;

    private PackList list;
    private Button chooseButton;

    public AssignPackScreen(OrphanWorldScreen parent, WorldRecord record, String worldName,
                            List<ModJar> jars, List<LoadoutProfile> packs) {
        super(Component.translatable("worldpack.assign.title", worldName));
        this.parent = parent;
        this.record = record;
        this.worldName = worldName;
        this.jars = jars;
        this.packs = packs;
    }

    @Override
    protected void init() {
        this.list = new PackList(this.minecraft);
        addWidget(this.list);

        this.chooseButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.assign.choose"), b -> choose())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        updateButtons();
    }

    private void updateButtons() {
        if (this.chooseButton != null) {
            this.chooseButton.active = this.list != null && this.list.getSelected() != null;
        }
    }

    private void choose() {
        PackList.Entry selected = this.list.getSelected();
        if (selected == null) return;
        LoadoutProfile pack = selected.pack;

        DependencyChecker.PackDiff diff = DependencyChecker.compare(this.record, pack, this.jars);
        if (diff.isEmpty()) {
            assign(pack);
            return;
        }
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) assign(pack);
            else this.minecraft.setScreen(this);
        }, Component.translatable("worldpack.assign.confirm_title", this.worldName, pack.name),
                body(diff),
                Component.translatable("worldpack.assign.confirm"), CommonComponents.GUI_CANCEL));
    }

    /** The dangerous half first, and named individually: a count alone is not enough to decide on. */
    private Component body(DependencyChecker.PackDiff diff) {
        StringBuilder sb = new StringBuilder();
        if (!diff.dropped().isEmpty()) {
            sb.append(Component.translatable("worldpack.assign.drops", diff.dropped().size()).getString());
            for (DependencyChecker.MissingMod m : diff.dropped()) {
                sb.append(System.lineSeparator()).append("  ").append(m.label());
            }
            sb.append(System.lineSeparator())
                    .append(Component.translatable("worldpack.assign.drops_why").getString());
        }
        if (!diff.added().isEmpty()) {
            if (!sb.isEmpty()) sb.append(System.lineSeparator()).append(System.lineSeparator());
            sb.append(Component.translatable("worldpack.assign.adds", diff.added().size()).getString());
            for (String label : diff.added()) {
                sb.append(System.lineSeparator()).append("  ").append(label);
            }
        }
        return Component.literal(sb.toString());
    }

    private void assign(LoadoutProfile pack) {
        this.record.profile = pack.name;
        // The world has a pack again, so the note about the one it lost has served its purpose.
        this.record.lastProfile = "";
        Storage.saveWorldRecord(WorldPackMod.gameDir(), this.record);
        this.parent.assigned();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 16, 0xFFFFFF);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private class PackList extends ObjectSelectionList<PackList.Entry> {

        PackList(Minecraft mc) {
            super(mc, AssignPackScreen.this.width, AssignPackScreen.this.height - 40 - 36, 36, 24);
            for (LoadoutProfile p : AssignPackScreen.this.packs) addEntry(new Entry(p));
        }

        @Override
        public void setSelected(Entry entry) {
            super.setSelected(entry);
            AssignPackScreen.this.updateButtons();
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            final LoadoutProfile pack;
            /** Worked out once: the row is redrawn every frame and this reads the mods folder. */
            private final DependencyChecker.PackDiff diff;

            Entry(LoadoutProfile pack) {
                this.pack = pack;
                this.diff = DependencyChecker.compare(
                        AssignPackScreen.this.record, pack, AssignPackScreen.this.jars);
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = PackList.this.minecraft.font;
                g.drawString(font, this.pack.name, left + 4, top + 2, 0xFFFFFF, false);

                // How badly this pack fits, before the player commits to reading a whole warning.
                Component fit = this.diff.dropped().isEmpty()
                        ? Component.translatable("worldpack.assign.keeps_all")
                                .withStyle(ChatFormatting.GREEN)
                        : Component.translatable("worldpack.assign.drops_count", this.diff.dropped().size())
                                .withStyle(ChatFormatting.RED);
                g.drawString(font, fit, left + rowWidth - 4 - font.width(fit), top + 2, 0xFFFFFF, false);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                PackList.this.setSelected(this);
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", this.pack.name);
            }
        }
    }
}
