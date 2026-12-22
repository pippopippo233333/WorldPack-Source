package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.CurseForgeLookup;
import com.example.worldpack.core.CurseForgeModpack;
import com.example.worldpack.core.NewJars;
import com.example.worldpack.core.PackTransfer;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The mods a CurseForge modpack listed and could not fetch, turned into something to do.
 *
 * <h2>Why this screen exists</h2>
 *
 * <p>A CurseForge manifest names its mods as two numbers. Without an API key they cannot be
 * downloaded, and the install ends by saying so - which is true, and useless. "47 mods could not be
 * fetched" is not a problem anybody can act on.
 *
 * <p>{@link CurseForgeLookup} turns those numbers into names, links and, where the same slug is
 * published on Modrinth, a download. So the list stops being a count and becomes three piles:
 * already here, one press away, and go and get it yourself - with the link pointing at the exact
 * build the pack asked for rather than at the project's front page.
 *
 * <h2>What it will not do</h2>
 *
 * <p>Nothing is installed without being asked for. A slug that exists on both sites is strong
 * evidence and not proof, and installing the wrong mod because its name matched is worse than
 * leaving a row for somebody to read. "Already here" is shown for the same reason and never acted
 * on: quietly skipping a mod because the name looked familiar is how a pack ends up broken in a way
 * nobody can see.
 */
public class MissingModsScreen extends Screen {

    private final Screen parent;
    private final String packName;
    private final List<CurseForgeModpack.Listed> listed;
    private final Path gameDir;

    private ResultList list;
    private Button getButton;
    private Button openButton;

    private List<CurseForgeLookup.Candidate> found;
    private Component status = Component.empty();
    private boolean busy;

    /** Cleared when the screen closes, so a survey in flight stops instead of finishing alone. */
    private volatile boolean alive = true;

    public MissingModsScreen(Screen parent, String packName,
                             List<CurseForgeModpack.Listed> listed) {
        super(Component.translatable("worldpack.missing.title", packName));
        this.parent = parent;
        this.packName = packName;
        this.listed = List.copyOf(listed);
        this.gameDir = WorldPackMod.gameDir();
    }

    @Override
    protected void init() {
        this.list = new ResultList(Minecraft.getInstance(), this.width, this.height, 44,
                this.height - 64, 32);
        addWidget(this.list);

        this.getButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.missing.get"), b -> getFromModrinth())
                .bounds(this.width / 2 - 154, this.height - 52, 150, 20).build());
        this.openButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.missing.open"), b -> openSelected())
                .bounds(this.width / 2 + 4, this.height - 52, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());

        if (this.found != null) this.list.setFound(this.found);
        else if (!this.busy) survey();
    }

    /**
     * Looks every project id up, off the render thread.
     *
     * <p>Slow on purpose - it is a web request per mod, paced so that a three hundred mod pack does
     * not arrive at CurseForge looking like a flood.
     */
    private void survey() {
        this.busy = true;
        this.status = Component.translatable("worldpack.missing.looking", 0, this.listed.size())
                .withStyle(ChatFormatting.GRAY);

        Thread thread = new Thread(() -> {
            List<CurseForgeLookup.Candidate> all = CurseForgeLookup.survey(this.gameDir,
                    this.listed, PackTransfer.Platform.current().loader(),
                    PackTransfer.Platform.current().minecraft(),
                    () -> this.alive,
                    (done, total, what) -> this.minecraft.execute(() -> this.status =
                            Component.translatable("worldpack.missing.looking", done, total)
                                    .withStyle(ChatFormatting.GRAY)));

            this.minecraft.execute(() -> {
                this.busy = false;
                this.found = all;
                if (this.list != null) this.list.setFound(all);
                this.status = summary(all);
            });
        }, "worldpack-missing");
        thread.setDaemon(true);
        thread.start();
    }

    private Component summary(List<CurseForgeLookup.Candidate> all) {
        int have = 0;
        int offered = 0;
        for (CurseForgeLookup.Candidate one : all) {
            if (one.status() == CurseForgeLookup.Status.ALREADY_HERE) have++;
            if (one.status() == CurseForgeLookup.Status.ON_MODRINTH) offered++;
        }
        return Component.translatable("worldpack.missing.summary", offered, have,
                all.size() - offered - have).withStyle(ChatFormatting.GRAY);
    }

    /** Downloads every confirmed Modrinth match and puts it in the pack. */
    private void getFromModrinth() {
        if (this.busy || this.found == null) return;
        List<CurseForgeLookup.Candidate> wanted = new ArrayList<>();
        for (CurseForgeLookup.Candidate one : this.found) {
            if (one.status() == CurseForgeLookup.Status.ON_MODRINTH) wanted.add(one);
        }
        if (wanted.isEmpty()) return;

        this.busy = true;
        this.status = Component.translatable("worldpack.missing.getting", 0, wanted.size())
                .withStyle(ChatFormatting.GRAY);

        Thread thread = new Thread(() -> {
            List<String> arrived = new ArrayList<>();
            int failed = 0;
            for (CurseForgeLookup.Candidate one : wanted) {
                if (!this.alive) return;
                CurseForgeLookup.Got got = CurseForgeLookup.install(this.gameDir, one);
                if (got.problem() != null) {
                    WorldPackMod.LOGGER.warn("Could not fetch {}: {}", one.title(), got.problem());
                    failed++;
                } else {
                    // The file that arrived, which is an older build when the newest needed a
                    // newer loader than this game runs.
                    arrived.add(got.fileName());
                    if (got.note() != null) WorldPackMod.LOGGER.info("{}", got.note());
                }
                int done = arrived.size() + failed;
                this.minecraft.execute(() -> this.status = Component.translatable(
                                "worldpack.missing.getting", done, wanted.size())
                        .withStyle(ChatFormatting.GRAY));
            }

            NewJars.rememberInstalled(this.gameDir, arrived);
            int added = CurseForgeLookup.addToPack(this.gameDir, this.packName, arrived);
            int broke = failed;

            this.minecraft.execute(() -> {
                this.busy = false;
                this.status = Component.translatable("worldpack.missing.got", added, broke)
                        .withStyle(broke > 0 ? ChatFormatting.YELLOW : ChatFormatting.GREEN);
                // Surveyed again rather than patched in place: the mods that just arrived are on
                // the disk now, so the rows that said "one press away" should say "already here".
                survey();
            });
        }, "worldpack-missing-get");
        thread.setDaemon(true);
        thread.start();
    }

    /** Opens the page for the exact build the pack asked for. */
    private void openSelected() {
        ResultList.Entry entry = this.list == null ? null : this.list.getSelected();
        if (entry == null) return;
        Util.getPlatform().openUri(java.net.URI.create(entry.candidate.named().fileUrl()));
    }

    private void updateButtons() {
        boolean offered = false;
        if (this.found != null) {
            for (CurseForgeLookup.Candidate one : this.found) {
                if (one.status() == CurseForgeLookup.Status.ON_MODRINTH) offered = true;
            }
        }
        this.getButton.active = !this.busy && offered;
        this.openButton.active = this.list != null && this.list.getSelected() != null;
    }

    @Override
    public void onClose() {
        this.alive = false;
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        g.drawCenteredString(this.font, Component.translatable("worldpack.missing.hint")
                .withStyle(ChatFormatting.DARK_GRAY), this.width / 2, 26, 0xFFFFFF);
        g.drawCenteredString(this.font, this.status, this.width / 2, this.height - 70, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partial);
        updateButtons();
    }

    // --------------------------------------------------------------- the list

    /** One row per mod the manifest listed and the install could not fetch. */
    private class ResultList extends ObjectSelectionList<ResultList.Entry> {

        ResultList(Minecraft mc, int width, int height, int top, int bottom, int itemHeight) {
            super(mc, width, height, top, bottom, itemHeight);
        }

        void setFound(List<CurseForgeLookup.Candidate> all) {
            clearEntries();
            setSelected(null);
            for (CurseForgeLookup.Candidate one : all) addEntry(new Entry(one));
            setScrollAmount(0);
        }

        @Override
        public int getRowWidth() {
            return super.getRowWidth() + 90;
        }

        @Override
        protected int getScrollbarPosition() {
            return this.width / 2 + 160;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            private final CurseForgeLookup.Candidate candidate;

            Entry(CurseForgeLookup.Candidate candidate) {
                this.candidate = candidate;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth,
                               int rowHeight, int mouseX, int mouseY, boolean hovered,
                               float partial) {
                var font = MissingModsScreen.this.font;

                // Right-aligned first, then the name clipped to whatever is left, so a long mod
                // name and its label cannot end up drawn on top of each other.
                Component flag = flag();
                int flagWidth = font.width(flag);
                g.drawString(font, flag, left + rowWidth - flagWidth - 6, top + 2, 0xFFFFFF);

                int room = Math.max(0, rowWidth - 8 - flagWidth - 6);
                g.drawString(font, Component.literal(
                                font.plainSubstrByWidth(this.candidate.title(), room)),
                        left + 2, top + 2, 0xFFFFFF);

                g.drawString(font, Component.literal(font.plainSubstrByWidth(detail(),
                                        rowWidth - 8))
                        .withStyle(ChatFormatting.DARK_GRAY), left + 2, top + 14, 0xFFFFFF);
            }

            private Component flag() {
                return switch (this.candidate.status()) {
                    case ALREADY_HERE -> Component.translatable("worldpack.missing.have")
                            .withStyle(ChatFormatting.GRAY);
                    case ON_MODRINTH -> Component.translatable("worldpack.missing.modrinth")
                            .withStyle(ChatFormatting.GREEN);
                    case LINK_ONLY -> Component.translatable("worldpack.missing.link")
                            .withStyle(ChatFormatting.GOLD);
                };
            }

            /**
             * The second line, which is where the honesty lives.
             *
             * <p>A Modrinth match is a <em>different build</em> from the one the manifest pinned,
             * and saying which build is on offer is the difference between an informed press and a
             * surprise.
             */
            private String detail() {
                return switch (this.candidate.status()) {
                    // Certain means the manifest's own file name was found on the disk. Otherwise
                    // it is a jar whose mod id reads like this project's name, which is worth
                    // saying and not worth trusting.
                    case ALREADY_HERE -> this.candidate.certain()
                            ? this.candidate.have()
                            : this.candidate.have() + "  (looks like it - worth checking)";
                    case ON_MODRINTH -> "Modrinth " + this.candidate.release().number()
                            + "  (the pack asked for file " + this.candidate.named().fileId() + ")";
                    case LINK_ONLY -> this.candidate.named().fileUrl();
                };
            }

            @Override
            public Component getNarration() {
                return Component.literal(this.candidate.title());
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                ResultList.this.setSelected(this);
                return true;
            }
        }
    }
}
