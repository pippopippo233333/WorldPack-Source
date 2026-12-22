package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.RemovedJars;
import com.example.worldpack.core.UnusedJars;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Every mod file with its size and who needs it, the unneeded ones first: remove those in one go, or
 * tick any. A needed one is removed only after a warning that names the packs and mods it breaks.
 *
 * <p>Nothing starts ticked, and removing asks whether to delete or to keep for a while
 * ({@link RemovedModsScreen}). What counts as needed is
 * {@link UnusedJars}'s to say.
 */
public class CleanModsScreen extends Screen {

    private final Screen back;
    private UnusedJars.Scope scope = UnusedJars.Scope.HERE;
    private Button scopeButton;
    private volatile List<UnusedJars.Item> spares;
    private final Set<Path> chosen = new HashSet<>();
    private volatile boolean busy;
    private Component status = Component.empty();
    private Rows rows;
    private Button allButton;
    private Button moveButton;

    public CleanModsScreen(Screen back) {
        super(Component.translatable("worldpack.clean.title"));
        this.back = back;
    }

    @Override
    protected void init() {
        this.rows = new Rows(this.minecraft);
        addWidget(this.rows);
        this.allButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.clean.all"), b -> removeUnneeded())
                .bounds(this.width / 2 - 154, this.height - 28, 134, 20).build());
        this.moveButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.clean.go"), b -> removeTicked())
                .bounds(this.width / 2 - 16, this.height - 28, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(this.width / 2 + 88, this.height - 28, 66, 20).build());
        this.scopeButton = addRenderableWidget(Button.builder(scopeLabel(), b -> nextScope())
                .bounds(this.width / 2 - 154, 34, 204, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.removed.title"), b -> openRemoved())
                .bounds(this.width / 2 + 54, 34, 100, 20).build());
        if (this.spares == null && !this.busy) look(null, false);
        update();
    }

    private Component scopeLabel() {
        return Component.translatable("worldpack.clean.scope",
                Component.translatable("worldpack.clean.scope_" + this.scope.name().toLowerCase(Locale.ROOT)));
    }

    private void nextScope() {
        if (this.busy) return;
        UnusedJars.Scope[] all = UnusedJars.Scope.values();
        this.scope = all[(this.scope.ordinal() + 1) % all.length];
        this.scopeButton.setMessage(scopeLabel());
        this.status = Component.empty();
        this.spares = null;
        this.chosen.clear();
        this.rows.fill();
        look(null, false);
        update();
    }

    private void openRemoved() {
        if (this.busy) return;
        // Files may come back there, so this list is read again after it.
        this.spares = null;
        this.status = Component.empty();
        this.minecraft.setScreen(new RemovedModsScreen(this));
    }

    /** The instances these files are in, by name, each once. */
    private static String places(List<UnusedJars.Item> items) {
        return String.join(", ", items.stream().flatMap(i -> java.util.Arrays.stream(i.places().split(", "))).distinct().toList());
    }

    /** Off the render thread: every pack is worked out against every jar. */
    private void look(List<UnusedJars.Item> removeFirst, boolean keep) {
        this.busy = true;
        UnusedJars.Scope where = this.scope;
        Thread worker = new Thread(() -> {
            String problem = removeFirst == null ? null
                    : UnusedJars.remove(WorldPackMod.gameDir(), where, removeFirst, keep);
            List<UnusedJars.Item> found = UnusedJars.find(WorldPackMod.gameDir(), where);
            this.minecraft.execute(() -> {
                this.busy = false;
                this.spares = found;
                this.chosen.clear();
                if (problem != null) this.status = Component.literal(problem).withStyle(ChatFormatting.RED);
                else if (removeFirst != null) {
                    this.status = Component.translatable(keep ? "worldpack.clean.kept" : "worldpack.clean.deleted",
                            removeFirst.size(), size(total(removeFirst))).withStyle(ChatFormatting.GREEN);
                }
                if (this.minecraft.screen == this) {
                    this.rows.fill();
                    update();
                }
            });
        }, "worldpack-clean-mods");
        worker.setDaemon(true);
        worker.start();
    }

    private void remove(List<UnusedJars.Item> items, boolean keep) {
        if (this.busy || items.isEmpty()) return;
        this.status = Component.translatable("worldpack.clean.moving").withStyle(ChatFormatting.GRAY);
        look(items, keep);
        update();
    }

    private List<UnusedJars.Item> unneeded() {
        return this.spares == null ? List.of() : this.spares.stream().filter(i -> !i.needed()).toList();
    }

    private List<UnusedJars.Item> ticked() {
        return this.spares == null ? List.of()
                : this.spares.stream().filter(i -> this.chosen.contains(i.path())).toList();
    }

    private void removeUnneeded() {
        List<UnusedJars.Item> items = unneeded();
        ask(items, Component.translatable("worldpack.clean.all_title", items.size()),
                Component.translatable("worldpack.clean.all_body", size(total(items)), places(items)));
    }

    private void removeTicked() {
        List<UnusedJars.Item> items = ticked();
        List<UnusedJars.Item> needed = items.stream().filter(UnusedJars.Item::breaks).toList();
        if (needed.isEmpty()) {
            ask(items, Component.translatable("worldpack.clean.ticked_title", items.size()),
                    Component.translatable("worldpack.clean.all_body", size(total(items)), places(items)));
            return;
        }
        MutableComponent body = Component.empty();
        for (UnusedJars.Item item : needed.subList(0, Math.min(4, needed.size()))) {
            body.append(Component.literal(item.jar().label() + (item.here() ? "" : " (" + item.places() + ")"))
                    .withStyle(ChatFormatting.WHITE)).append(": ")
                    .append(needs(item)).append("\n");
        }
        if (needed.size() > 4) {
            body.append(Component.translatable("worldpack.clean.warn_more", needed.size() - 4)).append("\n");
        }
        body.append(Component.translatable("worldpack.clean.warn_body"));
        ask(items, Component.translatable("worldpack.clean.warn_title", needed.size())
                .withStyle(ChatFormatting.RED), body);
    }

    /** Three answers, where the game's own question has two. */
    private void ask(List<UnusedJars.Item> items, Component title, Component body) {
        this.minecraft.setScreen(new ConfirmScreen(yes -> this.minecraft.setScreen(this), title, body) {
            @Override
            protected void addButtons(int y) {
                int x = this.width / 2 - 154;
                addRenderableWidget(Button.builder(Component.translatable("worldpack.clean.delete"), b -> answer(false))
                        .bounds(x, y, 100, 20).build());
                addRenderableWidget(Button.builder(Component.translatable("worldpack.clean.keep", RemovedJars.DAYS),
                        b -> answer(true)).bounds(x + 104, y, 100, 20).build());
                addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> this.callback.accept(false))
                        .bounds(x + 208, y, 100, 20).build());
            }

            private void answer(boolean keep) {
                this.minecraft.setScreen(CleanModsScreen.this);
                CleanModsScreen.this.remove(items, keep);
            }
        });
    }

    /** Who needs a file, in words. */
    private static Component needs(UnusedJars.Item item) {
        if (item.running()) {
            return Component.translatable(item.here() ? "worldpack.clean.running" : "worldpack.clean.on_there");
        }
        if (!item.known()) return Component.translatable("worldpack.clean.unknown");
        if (!item.needed()) {
            return item.instead() == null ? Component.translatable("worldpack.clean.no_pack")
                    : Component.translatable("worldpack.clean.other_version", item.instead().primaryVersion());
        }
        Component packs = Component.translatable("worldpack.clean.packs", some(item.packs()));
        return item.mods().isEmpty() ? packs
                : Component.translatable("worldpack.clean.packs_mods", some(item.packs()), some(item.mods()));
    }

    private static String some(List<String> names) {
        return names.size() <= 3 ? String.join(", ", names)
                : String.join(", ", names.subList(0, 3)) + " +" + (names.size() - 3);
    }

    private void update() {
        this.scopeButton.active = !this.busy;
        this.allButton.active = !this.busy && !unneeded().isEmpty();
        this.moveButton.active = !this.busy && !this.chosen.isEmpty();
    }

    private static long total(Iterable<UnusedJars.Item> spares) {
        long bytes = 0;
        for (UnusedJars.Item s : spares) bytes += s.size();
        return bytes;
    }

    static String size(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        return mb >= 1000 ? String.format(Locale.ROOT, "%.1f GB", mb / 1024)
                : String.format(Locale.ROOT, mb >= 10 ? "%.0f MB" : "%.1f MB", mb);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        this.rows.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFF);
        Component hint = Component.translatable("worldpack.clean.hint").withStyle(ChatFormatting.GRAY);
        g.drawCenteredString(this.font, hint, this.width / 2, 21, 0xFFFFFF);
        List<UnusedJars.Item> found = this.spares;
        if (found == null || found.isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable(found == null ? "worldpack.clean.looking"
                    : "worldpack.clean.empty"), this.width / 2, this.height / 2 - 10, 0xA0A0A0);
        }
        Component line = !this.status.getString().isEmpty() ? this.status : found == null ? Component.empty()
                : Component.translatable("worldpack.clean.total", this.chosen.size(), size(total(ticked())),
                        unneeded().size(), size(total(unneeded())));
        g.drawCenteredString(this.font, line, this.width / 2, this.height - 42, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public void onClose() {
        if (this.busy && this.spares != null) return;
        this.minecraft.setScreen(this.back);
    }

    private class Rows extends ObjectSelectionList<Rows.Entry> {

        Rows(Minecraft mc) {
            super(mc, CleanModsScreen.this.width, CleanModsScreen.this.height, 58,
                    CleanModsScreen.this.height - 48, 24);
            fill();
        }

        final void fill() {
            List<Entry> entries = new ArrayList<>();
            if (CleanModsScreen.this.spares != null) {
                for (UnusedJars.Item s : CleanModsScreen.this.spares) entries.add(new Entry(s));
            }
            replaceEntries(entries);
        }

        @Override
        public int getRowWidth() {
            return Math.min(380, CleanModsScreen.this.width - 40);
        }

        @Override
        protected int getScrollbarPosition() {
            return CleanModsScreen.this.width / 2 + getRowWidth() / 2 + 6;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {
            private final UnusedJars.Item spare;

            Entry(UnusedJars.Item spare) {
                this.spare = spare;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = CleanModsScreen.this.font;
                boolean on = CleanModsScreen.this.chosen.contains(this.spare.path());
                g.drawString(font, Component.literal(on ? "[x]" : this.spare.running() ? " - " : "[ ]")
                        .withStyle(on ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY), left + 2, top + 6, 0xFFFFFF, false);
                String size = size(this.spare.size());
                int right = left + rowWidth - 8 - font.width(size);
                g.drawString(font, size, right, top + 6, 0xFFFF55, false);
                int width = right - left - 28;
                String version = this.spare.jar().primaryVersion();
                PackListScreen.line(g, Component.literal(this.spare.jar().label()
                        + (version == null || version.isBlank() ? "" : " " + version)), left + 22, top + 1, width, 0xFFFFFF);
                Component who = CleanModsScreen.this.scope == UnusedJars.Scope.HERE ? needs(this.spare)
                        : Component.literal(this.spare.places() + " - ").append(needs(this.spare));
                PackListScreen.line(g, who, left + 22, top + 11, width,
                        this.spare.needed() ? 0x808080 : 0x55FF55);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                if (button != 0 || CleanModsScreen.this.busy) return false;
                if (this.spare.running()) {
                    CleanModsScreen.this.status = Component.translatable(this.spare.here()
                                    ? "worldpack.clean.running_tip" : "worldpack.clean.on_there_tip")
                            .withStyle(ChatFormatting.GOLD);
                    return true;
                }
                Path path = this.spare.path();
                if (!CleanModsScreen.this.chosen.remove(path)) CleanModsScreen.this.chosen.add(path);
                CleanModsScreen.this.status = Component.empty();
                update();
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.literal(this.spare.jar().label());
            }
        }
    }
}
