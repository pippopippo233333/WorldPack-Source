package com.example.worldpack.client.screen;

import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * What a world without a pack has been played with.
 *
 * <p>Reached by opening a world in the "belongs to no pack" bucket. A world gets here two ways: it
 * was never put in a pack, or the pack it was in was deleted. The second is the one worth
 * explaining, because from the player's side a pack disappearing and a world losing its mods look
 * the same, and only one of those actually happened.
 *
 * <p>The list is {@link WorldRecord#everLoadedMods} — every mod this save has genuinely booted
 * with, not a guess from a pack file. That is what makes it trustworthy after the pack is gone: it
 * was recorded by the world itself, at the time, and it survives anything done to the pack list.
 */
public class OrphanWorldScreen extends Screen {

    private final WorldPackScreen parent;
    private final WorldRecord record;
    private final String worldName;
    private final List<ModJar> jars;
    private final List<LoadoutProfile> packs;

    private ModList list;

    public OrphanWorldScreen(WorldPackScreen parent, WorldRecord record, String worldName,
                             List<ModJar> jars, List<LoadoutProfile> packs) {
        super(Component.literal(worldName));
        this.parent = parent;
        this.record = record;
        this.worldName = worldName;
        this.jars = jars;
        this.packs = packs;
    }

    @Override
    protected void init() {
        this.list = new ModList(this.minecraft);
        addWidget(this.list);

        addRenderableWidget(Button.builder(Component.translatable("worldpack.orphan.assign"),
                        b -> this.minecraft.setScreen(new AssignPackScreen(
                                this, this.record, this.worldName, this.jars, this.packs)))
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());
    }

    /** Called after an assignment so the screen behind is not left showing stale rows. */
    public void assigned() {
        this.parent.refreshFromDisk();
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);

        boolean deleted = this.record.lastProfile != null && !this.record.lastProfile.isBlank();
        Component why = deleted
                ? Component.translatable("worldpack.orphan.was_in", this.record.lastProfile)
                        .withStyle(ChatFormatting.RED)
                : Component.translatable("worldpack.orphan.never_assigned")
                        .withStyle(ChatFormatting.GRAY);
        g.drawCenteredString(this.font, why, this.width / 2, 24, 0xFFFFFF);

        if (this.list.children().isEmpty()) {
            // "No record at all" and "ran with nothing but vanilla" are different answers, and a
            // pack that switches everything off makes the second one perfectly normal. Saying
            // "no record" there would suggest something had been lost.
            Component note = this.record.everLoadedMods.isEmpty()
                    ? Component.translatable("worldpack.orphan.no_mods")
                    : Component.translatable("worldpack.orphan.vanilla_only");
            g.drawCenteredString(this.font, note.copy().withStyle(ChatFormatting.DARK_GRAY),
                    this.width / 2, this.height / 2, 0xFFFFFF);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    /** Read-only: this is a record of what happened, not a set of switches. */
    private class ModList extends ObjectSelectionList<ModList.Entry> {

        ModList(Minecraft mc) {
            super(mc, OrphanWorldScreen.this.width, OrphanWorldScreen.this.height - 40 - 40, 40, 22);
            for (DependencyChecker.MissingMod mod : DependencyChecker.everLoadedList(
                    OrphanWorldScreen.this.record, OrphanWorldScreen.this.jars)) {
                addEntry(new Entry(mod));
            }
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            private final DependencyChecker.MissingMod mod;

            Entry(DependencyChecker.MissingMod mod) {
                this.mod = mod;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = ModList.this.minecraft.font;
                g.drawString(font, this.mod.label(), left + 4, top + 2, 0xFFFFFF, false);
                // "You still have this jar" and "this mod is gone" are different problems: one is a
                // click away, the other a download away.
                Component state = this.mod.installed()
                        ? Component.translatable("worldpack.orphan.installed").withStyle(ChatFormatting.DARK_GRAY)
                        : Component.translatable("worldpack.orphan.absent").withStyle(ChatFormatting.RED);
                g.drawString(font, state, left + rowWidth - 4 - font.width(state), top + 2, 0xFFFFFF, false);
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", this.mod.label());
            }
        }
    }
}
