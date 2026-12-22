package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.RemovedJars;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Mod files removed in the last {@link RemovedJars#DAYS} days, to put back or delete now. */
public class RemovedModsScreen extends Screen {

    private final Screen back;
    private volatile List<RemovedJars.Kept> found;
    private final Set<RemovedJars.Kept> chosen = new HashSet<>();
    private boolean busy;
    private Component status = Component.empty();
    private Rows rows;
    private Button backButton;
    private Button deleteButton;

    RemovedModsScreen(Screen back) {
        super(Component.translatable("worldpack.removed.title"));
        this.back = back;
    }

    @Override
    protected void init() {
        this.rows = new Rows(this.minecraft);
        addWidget(this.rows);
        int x = this.width / 2 - 154;
        int y = this.height - 28;
        this.backButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.removed.put_back"),
                b -> work(ticked(), RemovedJars::putBack, "worldpack.removed.back")).bounds(x, y, 74, 20).build());
        this.deleteButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.clean.delete"),
                b -> delete()).bounds(x + 78, y, 74, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.removed.folder"), b -> openFolder())
                .bounds(x + 156, y, 74, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(x + 234, y, 74, 20).build());
        if (this.found == null && !this.busy) work(List.of(), null, null);
        update();
    }

    private List<RemovedJars.Kept> ticked() {
        return this.found == null ? List.of() : this.found.stream().filter(this.chosen::contains).toList();
    }

    private static long total(List<RemovedJars.Kept> items) {
        return items.stream().mapToLong(RemovedJars.Kept::size).sum();
    }

    private void delete() {
        List<RemovedJars.Kept> items = ticked();
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            this.minecraft.setScreen(this);
            if (yes) work(items, RemovedJars::delete, "worldpack.clean.deleted");
        }, Component.translatable("worldpack.removed.delete_title", items.size()),
                Component.translatable("worldpack.removed.delete_body", CleanModsScreen.size(total(items))),
                Component.translatable("worldpack.clean.delete"), CommonComponents.GUI_CANCEL));
    }

    /** The folder of the first ticked file, else this instance's. */
    private void openFolder() {
        List<RemovedJars.Kept> items = ticked();
        Path folder = items.isEmpty() ? RemovedJars.folder(WorldPackMod.gameDir()) : items.get(0).copies().get(0).getParent();
        try {
            Files.createDirectories(folder);
            Util.getPlatform().openFile(folder.toFile());
        } catch (IOException e) {
            this.status = Component.literal(folder.toString()).withStyle(ChatFormatting.RED);
        }
    }

    /** Off the render thread: it reads the folders of every instance. */
    private void work(List<RemovedJars.Kept> items, Function<Collection<RemovedJars.Kept>, String> what, String done) {
        if (this.busy) return;
        this.busy = true;
        Thread worker = new Thread(() -> {
            String problem = what == null ? null : what.apply(items);
            List<RemovedJars.Kept> now = RemovedJars.list(WorldPackMod.gameDir());
            this.minecraft.execute(() -> {
                this.busy = false;
                this.found = now;
                this.chosen.clear();
                if (problem != null) this.status = Component.literal(problem).withStyle(ChatFormatting.RED);
                else if (done != null) {
                    this.status = Component.translatable(done, items.size(), CleanModsScreen.size(total(items)))
                            .withStyle(ChatFormatting.GREEN);
                }
                if (this.minecraft.screen == this) {
                    this.rows.fill();
                    update();
                }
            });
        }, "worldpack-removed-mods");
        worker.setDaemon(true);
        worker.start();
        update();
    }

    private void update() {
        this.backButton.active = !this.busy && !this.chosen.isEmpty();
        this.deleteButton.active = this.backButton.active;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        this.rows.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFF);
        g.drawCenteredString(this.font, Component.translatable("worldpack.removed.hint", RemovedJars.DAYS)
                .withStyle(ChatFormatting.GRAY), this.width / 2, 21, 0xFFFFFF);
        List<RemovedJars.Kept> all = this.found;
        if (all == null || all.isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable(all == null ? "worldpack.removed.looking"
                    : "worldpack.removed.empty"), this.width / 2, this.height / 2 - 10, 0xA0A0A0);
        }
        PackListScreen.line(g, !this.status.getString().isEmpty() ? this.status : all == null ? Component.empty()
                        : Component.translatable("worldpack.removed.total", this.chosen.size(), all.size(),
                                CleanModsScreen.size(total(all))),
                this.width / 2 - 154, this.height - 42, 308, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public void onClose() {
        if (!this.busy) this.minecraft.setScreen(this.back);
    }

    private class Rows extends ObjectSelectionList<Rows.Entry> {

        Rows(Minecraft mc) {
            super(mc, RemovedModsScreen.this.width, RemovedModsScreen.this.height, 38,
                    RemovedModsScreen.this.height - 48, 24);
            fill();
        }

        final void fill() {
            List<Entry> entries = new ArrayList<>();
            if (RemovedModsScreen.this.found != null) {
                for (RemovedJars.Kept kept : RemovedModsScreen.this.found) entries.add(new Entry(kept));
            }
            replaceEntries(entries);
        }

        @Override
        public int getRowWidth() {
            return Math.min(380, RemovedModsScreen.this.width - 40);
        }

        @Override
        protected int getScrollbarPosition() {
            return RemovedModsScreen.this.width / 2 + getRowWidth() / 2 + 6;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {
            private final RemovedJars.Kept kept;

            Entry(RemovedJars.Kept kept) {
                this.kept = kept;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = RemovedModsScreen.this.font;
                boolean on = RemovedModsScreen.this.chosen.contains(this.kept);
                g.drawString(font, Component.literal(on ? "[x]" : "[ ]")
                        .withStyle(on ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY), left + 2, top + 6, 0xFFFFFF, false);
                String size = CleanModsScreen.size(this.kept.size());
                int right = left + rowWidth - 8 - font.width(size);
                g.drawString(font, size, right, top + 6, 0xFFFF55, false);
                int width = right - left - 28;
                PackListScreen.line(g, Component.literal(this.kept.name()), left + 22, top + 1, width, 0xFFFFFF);
                long days = this.kept.daysLeft();
                PackListScreen.line(g, Component.translatable("worldpack.removed.left", days, this.kept.places()),
                        left + 22, top + 11, width, days <= 3 ? 0xFFAA00 : 0x808080);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                if (button != 0 || RemovedModsScreen.this.busy) return false;
                if (!RemovedModsScreen.this.chosen.remove(this.kept)) RemovedModsScreen.this.chosen.add(this.kept);
                RemovedModsScreen.this.status = Component.empty();
                update();
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.literal(this.kept.name());
            }
        }
    }
}
