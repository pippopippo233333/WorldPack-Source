package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.SharedMods;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The mods the player's other instances have and this one does not: tick some, and they join the
 * pack being edited without a download. See {@link SharedMods}.
 */
public class SharedModsScreen extends Screen {

    private final Screen back;
    private final ProfileEditScreen pack;
    private volatile List<ModJar> offers;
    private final Set<Path> chosen = new HashSet<>();
    private boolean busy;
    private String search = "";
    private Component status = Component.empty();
    private EditBox searchBox;
    private Rows rows;
    private Button addButton;

    SharedModsScreen(Screen back, ProfileEditScreen pack) {
        super(Component.translatable("worldpack.shared.title"));
        this.back = back;
        this.pack = pack;
    }

    @Override
    protected void init() {
        this.searchBox = new EditBox(this.font, this.width / 2 - 154, 34, 308, 20, this.searchBox,
                Component.translatable("worldpack.loadout.search"));
        this.searchBox.setValue(this.search);
        this.searchBox.setResponder(v -> {
            this.search = v;
            this.rows.fill();
        });
        addWidget(this.searchBox);
        this.rows = new Rows(this.minecraft);
        addWidget(this.rows);
        this.addButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.shared.add"), b -> add())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());
        if (this.offers == null && !this.busy) work(List.of());
        update();
    }

    private void add() {
        List<ModJar> jars = this.offers == null ? List.of()
                : this.offers.stream().filter(j -> this.chosen.contains(j.path())).toList();
        if (!this.busy && !jars.isEmpty()) work(jars);
    }

    /** Off the render thread: every jar offered is opened. */
    private void work(List<ModJar> adding) {
        this.busy = true;
        List<ModJar> known = this.offers;
        Path gameDir = WorldPackMod.gameDir();
        Thread worker = new Thread(() -> {
            SharedMods.Added added = adding.isEmpty() ? null : SharedMods.add(gameDir, adding, known);
            List<ModJar> found = SharedMods.offers(gameDir);
            this.minecraft.execute(() -> {
                this.busy = false;
                this.offers = found;
                this.chosen.clear();
                if (added != null) {
                    this.pack.modsArrived(added.ids());
                    if (added.problem() != null) {
                        this.status = Component.literal(added.problem()).withStyle(ChatFormatting.RED);
                    } else if (!added.missing().isEmpty()) {
                        this.status = Component.translatable("worldpack.shared.missing",
                                String.join(", ", added.missing())).withStyle(ChatFormatting.GOLD);
                    } else {
                        this.status = Component.translatable("worldpack.shared.added", adding.size())
                                .withStyle(ChatFormatting.GREEN);
                    }
                }
                if (this.minecraft.screen == this) {
                    this.rows.fill();
                    update();
                }
            });
        }, "worldpack-shared-mods");
        worker.setDaemon(true);
        worker.start();
        if (this.addButton != null) update();
    }

    private void update() {
        this.addButton.active = !this.busy && !this.chosen.isEmpty();
    }

    @Override
    public void tick() {
        this.searchBox.tick();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        this.rows.render(g, mouseX, mouseY, partial);
        this.searchBox.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFF);
        g.drawCenteredString(this.font, Component.translatable("worldpack.shared.hint")
                .withStyle(ChatFormatting.GRAY), this.width / 2, 21, 0xFFFFFF);
        List<ModJar> found = this.offers;
        if (found == null || found.isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable(found == null ? "worldpack.shared.looking"
                    : "worldpack.shared.empty"), this.width / 2, this.height / 2 - 10, 0xA0A0A0);
        }
        PackListScreen.line(g, this.status.getString().isEmpty()
                ? Component.translatable("worldpack.shared.ticked", this.chosen.size()) : this.status,
                this.width / 2 - 154, this.height - 42, 308, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partial);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.back);
    }

    private class Rows extends ObjectSelectionList<Rows.Entry> {

        Rows(Minecraft mc) {
            super(mc, SharedModsScreen.this.width, SharedModsScreen.this.height, 58,
                    SharedModsScreen.this.height - 48, 24);
            fill();
        }

        final void fill() {
            String wanted = SharedModsScreen.this.search.trim().toLowerCase(Locale.ROOT);
            List<Entry> entries = new ArrayList<>();
            if (SharedModsScreen.this.offers != null) {
                for (ModJar jar : SharedModsScreen.this.offers) {
                    if ((jar.label() + " " + jar.primaryId()).toLowerCase(Locale.ROOT).contains(wanted)) {
                        entries.add(new Entry(jar));
                    }
                }
            }
            replaceEntries(entries);
            setScrollAmount(0);
        }

        @Override
        public int getRowWidth() {
            return Math.min(380, SharedModsScreen.this.width - 40);
        }

        @Override
        protected int getScrollbarPosition() {
            return SharedModsScreen.this.width / 2 + getRowWidth() / 2 + 6;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {
            private final ModJar jar;

            Entry(ModJar jar) {
                this.jar = jar;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                boolean on = SharedModsScreen.this.chosen.contains(this.jar.path());
                g.drawString(SharedModsScreen.this.font, Component.literal(on ? "[x]" : "[ ]")
                        .withStyle(on ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY), left + 2, top + 6, 0xFFFFFF, false);
                PackListScreen.line(g, Component.literal(this.jar.label()), left + 22, top + 1, rowWidth - 30, 0xFFFFFF);
                PackListScreen.line(g, Component.literal(this.jar.primaryVersion()), left + 22, top + 11,
                        rowWidth - 30, 0x808080);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                if (button != 0 || SharedModsScreen.this.busy) return false;
                Path path = this.jar.path();
                if (!SharedModsScreen.this.chosen.remove(path)) SharedModsScreen.this.chosen.add(path);
                SharedModsScreen.this.status = Component.empty();
                update();
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.literal(this.jar.label());
            }
        }
    }
}
