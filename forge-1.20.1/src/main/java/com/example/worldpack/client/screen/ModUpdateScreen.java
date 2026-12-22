package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModInstall;
import com.example.worldpack.core.ModUpdate;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.PackTransfer;
import net.minecraft.ChatFormatting;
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
 * Newer builds of the mods already here, and every other build of each.
 *
 * <h2>One screen, because it is one decision</h2>
 *
 * <p>"Update this mod" and "use a different build of this mod" are the same question - which build
 * should this pack run - asked from two directions. So this lists every mod Modrinth recognises,
 * not only the stale ones: a left-hand button takes the newest build, and the version list behind
 * each row is how somebody goes back to the one that worked before.
 *
 * <h2>Why nothing is deleted</h2>
 *
 * <p>Updating used to mean downloading the new jar and then deleting the old one by hand. The
 * deleting is not needed and never was: {@code LoadoutApplier.resolve} picks one jar per mod id,
 * so once the new build is here and the pack points at it, the old one is switched off by the
 * machinery that already runs on every switch. It stays on disk, which is the point of this mod -
 * another pack may be pinned to it, and going back to it later is a click rather than a download.
 *
 * <h2>The working copy</h2>
 *
 * <p>Everything here changes {@link #pack}, which is the editor's <b>unsaved</b> copy, and does not
 * write it. The jars are downloaded for real - that is a disk fact either way - but which build the
 * pack uses is only settled when the player saves the loadout. Writing here instead would be
 * silently undone the moment they pressed Save on the screen underneath.
 */
public class ModUpdateScreen extends Screen {

    private final ProfileEditScreen parent;
    private final LoadoutProfile pack;
    private final Path gameDir;
    private final String loader;
    private final String mcVersion;

    private ResultList list;
    private Button actButton;
    private Button versionsButton;
    private Button allButton;

    private List<ModUpdate.Available> found;
    private ModUpdate.Available versionsOf;
    private List<ModrinthBrowse.Release> versions;

    private Component status = Component.empty();
    private boolean busy;
    /** Which mod, file and bytes a running update is on, drawn in place of the status. */
    private final DownloadProgress progress = new DownloadProgress();

    /**
     * Drops answers from a question nobody is asking any more.
     *
     * <p>Every lookup here is a background thread that finishes whenever it finishes. Without a
     * ticket, paging into a version list and straight back out again ends with the version list's
     * answer painting itself over the survey that replaced it.
     */
    private int asked;

    public ModUpdateScreen(ProfileEditScreen parent, LoadoutProfile pack) {
        super(Component.translatable("worldpack.updates.title"));
        this.parent = parent;
        this.pack = pack;
        this.gameDir = WorldPackMod.gameDir();
        this.loader = PackTransfer.Platform.current().loader();
        this.mcVersion = PackTransfer.Platform.current().minecraft();
    }

    @Override
    protected void init() {
        this.list = new ResultList(this.minecraft, this.width, this.height, 32, this.height - 60,
                36);
        addWidget(this.list);

        this.allButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.updates.all"), b -> updateAll())
                .bounds(this.width / 2 - 154, this.height - 52, 100, 20).build());
        this.versionsButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.updates.versions"), b -> showVersions())
                .bounds(this.width / 2 - 50, this.height - 52, 100, 20).build());
        this.actButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.updates.update"), b -> act())
                .bounds(this.width / 2 + 54, this.height - 52, 100, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("gui.back"), b -> onClose())
                .bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());

        if (this.versionsOf != null && this.versions != null) this.list.setVersions(this.versions);
        else if (this.found != null) this.list.setFound(this.found);
        else if (!this.busy) check();

        updateButtons();
    }

    // ------------------------------------------------------------------ asking

    /** Asks Modrinth what it knows about every jar here. Slow on a large instance, and said so. */
    private void check() {
        this.busy = true;
        this.status = Component.translatable("worldpack.updates.checking")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-updates-check", () -> {
            List<ModUpdate.Available> all = ModUpdate.survey(this.gameDir,
                    ModFolderScanner.scan(this.gameDir), this.loader, this.mcVersion, this.pack);
            onMain(ticket, () -> {
                this.busy = false;
                this.found = all;
                this.versionsOf = null;
                this.versions = null;
                this.list.setFound(all);
                this.status = all.isEmpty()
                        ? Component.translatable("worldpack.updates.none")
                                .withStyle(ChatFormatting.GRAY)
                        : Component.empty();
                updateButtons();
            });
        });
    }

    private void showVersions() {
        ResultList.Entry selected = this.list.getSelected();
        if (this.busy || selected == null || selected.mod == null) return;
        ModUpdate.Available mod = selected.mod;

        this.busy = true;
        this.status = Component.translatable("worldpack.updates.asking")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-updates-versions", () -> {
            List<ModrinthBrowse.Release> all =
                    ModUpdate.versionsOf(mod.have(), this.loader, this.mcVersion);
            onMain(ticket, () -> {
                this.busy = false;
                if (all.isEmpty()) {
                    this.status = Component.translatable("worldpack.updates.no_versions")
                            .withStyle(ChatFormatting.YELLOW);
                } else {
                    this.versionsOf = mod;
                    this.versions = all;
                    this.list.setVersions(all);
                    this.status = Component.empty();
                }
                updateButtons();
            });
        });
    }

    // ------------------------------------------------------------------ doing it

    /** Update to newest in the list, or use the selected build in the version list. */
    private void act() {
        ResultList.Entry selected = this.list.getSelected();
        if (this.busy || selected == null) return;

        ModUpdate.Available mod = selected.mod != null ? selected.mod : this.versionsOf;
        if (mod == null) return;
        // In the version list the selection is the build; in the survey it is the mod, and the
        // build is whichever Modrinth has newest.
        ModrinthBrowse.Release target =
                selected.release != null ? selected.release : mod.newest();
        boolean newest = selected.release == null;
        if (!newest && target.sha1() != null
                && target.sha1().equalsIgnoreCase(mod.have().sha1())) {
            return;
        }
        if (newest && !mod.outdated()) return;

        switchTo(mod, target, newest);
    }

    private void switchTo(ModUpdate.Available mod, ModrinthBrowse.Release target, boolean newest) {
        this.busy = true;
        this.status = Component.translatable("worldpack.updates.working", mod.label())
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-updates-switch", () -> {
            this.progress.item(mod.label(), 1, 1);
            ModInstall.WATCH.set(this.progress);
            // save = false: this is the editor's unsaved copy, and the screen underneath will
            // write it. See ModUpdate.switchTo.
            ModInstall.Result result;
            try {
                result = ModUpdate.switchTo(this.gameDir, this.pack,
                        mod.have().jar(), mod.have().projectId(), target,
                        this.loader, this.mcVersion, newest, false);
            } finally {
                ModInstall.WATCH.remove();
                this.progress.finish();
            }
            List<ModUpdate.Available> after = result.ok()
                    ? ModUpdate.survey(this.gameDir, ModFolderScanner.scan(this.gameDir),
                            this.loader, this.mcVersion, this.pack)
                    : null;
            onMain(ticket, () -> {
                this.busy = false;
                if (!result.ok()) {
                    this.status = Component.literal(result.problem())
                            .withStyle(ChatFormatting.RED);
                } else {
                    this.found = after;
                    this.versionsOf = null;
                    this.versions = null;
                    this.list.setFound(after);
                    this.status = ModBrowseScreen.withNotes(
                            Component.translatable("worldpack.updates.done", mod.label())
                                    .withStyle(ChatFormatting.GREEN), result.notes());
                    this.parent.modsChanged();
                }
                updateButtons();
            });
        });
    }

    /**
     * Takes the newest build of everything that has one.
     *
     * <p>Carries on past a failure rather than stopping at it: a half-applied "update all" is a mod
     * set nobody chose, and the ones that did not take are named at the end.
     */
    private void updateAll() {
        if (this.busy || this.found == null) return;
        List<ModUpdate.Available> stale = new ArrayList<>();
        for (ModUpdate.Available one : this.found) {
            if (one.outdated()) stale.add(one);
        }
        if (stale.isEmpty()) return;

        this.busy = true;
        this.status = Component.translatable("worldpack.updates.working_all", stale.size())
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-updates-all", () -> {
            List<String> failed = new ArrayList<>();
            List<String> notes = new ArrayList<>();
            ModInstall.WATCH.set(this.progress);
            try {
                int n = 0;
                for (ModUpdate.Available one : stale) {
                    this.progress.item(one.label(), ++n, stale.size());
                    ModInstall.Result result = ModUpdate.switchTo(this.gameDir, this.pack,
                            one.have().jar(), one.have().projectId(), one.newest(),
                            this.loader, this.mcVersion, true, false);
                    if (!result.ok()) failed.add(one.label());
                    notes.addAll(result.notes());
                }
            } finally {
                ModInstall.WATCH.remove();
                this.progress.finish();
            }
            List<ModUpdate.Available> after = ModUpdate.survey(this.gameDir,
                    ModFolderScanner.scan(this.gameDir), this.loader, this.mcVersion, this.pack);
            onMain(ticket, () -> {
                this.busy = false;
                this.found = after;
                this.versionsOf = null;
                this.versions = null;
                this.list.setFound(after);
                this.status = ModBrowseScreen.withNotes(failed.isEmpty()
                        ? Component.translatable("worldpack.updates.done_all",
                                        stale.size() - failed.size())
                                .withStyle(ChatFormatting.GREEN)
                        : Component.translatable("worldpack.updates.some_failed",
                                        String.join(", ", failed))
                                .withStyle(ChatFormatting.YELLOW), notes);
                this.parent.modsChanged();
                updateButtons();
            });
        });
    }

    // ------------------------------------------------------------------ plumbing

    private void run(String name, Runnable work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.warn("{} failed: {}", name, e.toString());
                this.minecraft.execute(() -> {
                    this.busy = false;
                    this.status = Component.translatable("worldpack.updates.failed")
                            .withStyle(ChatFormatting.RED);
                    updateButtons();
                });
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
    }

    /** Runs on the main thread, and only if this is still the answer being waited for. */
    private void onMain(int ticket, Runnable work) {
        this.minecraft.execute(() -> {
            if (ticket != this.asked) return;
            work.run();
        });
    }

    private void updateButtons() {
        boolean listing = this.versionsOf != null;
        ResultList.Entry selected = this.list == null ? null : this.list.getSelected();

        boolean canAct;
        if (this.busy || selected == null) {
            canAct = false;
        } else if (listing) {
            canAct = selected.release != null && (selected.release.sha1() == null
                    || !selected.release.sha1().equalsIgnoreCase(this.versionsOf.have().sha1()));
        } else {
            canAct = selected.mod != null && selected.mod.outdated();
        }
        this.actButton.active = canAct;
        this.actButton.setMessage(Component.translatable(
                listing ? "worldpack.updates.use" : "worldpack.updates.update"));

        this.versionsButton.active = !this.busy && !listing && selected != null
                && selected.mod != null;

        int stale = 0;
        if (this.found != null) {
            for (ModUpdate.Available one : this.found) {
                if (one.outdated()) stale++;
            }
        }
        this.allButton.active = !this.busy && !listing && stale > 0;
    }

    @Override
    public void onClose() {
        // One step at a time: out of a version list to the survey that led to it, and only then
        // off the screen. Escape used to leave both, taking the survey with it.
        if (this.versionsOf != null) {
            this.versionsOf = null;
            this.versions = null;
            if (this.found != null) this.list.setFound(this.found);
            this.status = Component.empty();
            updateButtons();
            return;
        }
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.versionsOf == null ? this.title
                        : Component.translatable("worldpack.updates.versions_of",
                                this.versionsOf.label()),
                this.width / 2, 12, 0xFFFFFF);
        if (this.busy && this.progress.active()) {
            g.drawCenteredString(this.font, this.progress.line(), this.width / 2, this.height - 70, 0xFFFFFF);
            this.progress.drawBar(g, this.width / 2 - 100, this.height - 59, 200);
        } else {
            g.drawCenteredString(this.font, this.status, this.width / 2, this.height - 70, 0xFFFFFF);
        }
        super.render(g, mouseX, mouseY, partial);
        updateButtons();
    }

    // --------------------------------------------------------------- the list

    /** One row per mod, or per build once a mod has been opened. */
    private class ResultList extends ObjectSelectionList<ResultList.Entry> {

        ResultList(Minecraft mc, int width, int height, int top, int bottom, int itemHeight) {
            super(mc, width, height, top, bottom, itemHeight);
        }

        void setFound(List<ModUpdate.Available> all) {
            clearEntries();
            setSelected(null);
            for (ModUpdate.Available one : all) addEntry(new Entry(one, null));
            setScrollAmount(0);
        }

        void setVersions(List<ModrinthBrowse.Release> all) {
            clearEntries();
            setSelected(null);
            for (ModrinthBrowse.Release release : all) addEntry(new Entry(null, release));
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

            private final ModUpdate.Available mod;
            private final ModrinthBrowse.Release release;

            Entry(ModUpdate.Available mod, ModrinthBrowse.Release release) {
                this.mod = mod;
                this.release = release;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth,
                               int rowHeight, int mouseX, int mouseY, boolean hovered,
                               float partial) {
                var font = ModUpdateScreen.this.font;
                if (this.release != null) {
                    renderRelease(g, font, top, left, rowWidth);
                    return;
                }

                boolean stale = this.mod.outdated();
                g.drawString(font, Component.literal(this.mod.label())
                                .withStyle(stale ? ChatFormatting.GREEN : ChatFormatting.GRAY),
                        left + 2, top + 2, 0xFFFFFF);

                // Right-aligned first, then the version line clipped to what is left, so a long
                // mod name and a long version cannot end up drawn on top of each other.
                Component flag = Component.translatable(stale
                                ? "worldpack.updates.available" : "worldpack.updates.current")
                        .withStyle(stale ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY);
                int flagWidth = font.width(flag);
                g.drawString(font, flag, left + rowWidth - flagWidth - 6, top + 2, 0xFFFFFF);

                String line = stale
                        ? this.mod.have().versionNumber() + "  ->  " + this.mod.newest().number()
                        : this.mod.have().versionNumber();
                g.drawString(font, Component.literal(font.plainSubstrByWidth(line,
                                        Math.max(0, rowWidth - 8 - flagWidth - 6)))
                                .withStyle(ChatFormatting.DARK_GRAY),
                        left + 2, top + 14, 0xFFFFFF);

                g.drawString(font, Component.literal(font.plainSubstrByWidth(
                                        this.mod.have().jar().enabledFileName(), rowWidth - 8))
                                .withStyle(ChatFormatting.DARK_GRAY),
                        left + 2, top + 25, 0xFFFFFF);
            }

            private void renderRelease(GuiGraphics g, net.minecraft.client.gui.Font font, int top,
                                       int left, int rowWidth) {
                boolean inUse = this.release.sha1() != null
                        && ModUpdateScreen.this.versionsOf != null
                        && this.release.sha1().equalsIgnoreCase(
                                ModUpdateScreen.this.versionsOf.have().sha1());

                Component kind = Component.literal(inUse ? "in use"
                                : this.release.stable() ? "release" : this.release.type())
                        .withStyle(inUse ? ChatFormatting.GOLD
                                : this.release.stable() ? ChatFormatting.GREEN
                                        : ChatFormatting.YELLOW);
                int kindWidth = font.width(kind);
                g.drawString(font, kind, left + rowWidth - kindWidth - 6, top + 2, 0xFFFFFF);

                g.drawString(font, Component.literal(font.plainSubstrByWidth(this.release.name(),
                                        Math.max(0, rowWidth - 8 - kindWidth - 6)))
                                .withStyle(inUse ? ChatFormatting.GOLD : ChatFormatting.WHITE),
                        left + 2, top + 2, 0xFFFFFF);

                g.drawString(font, Component.literal(font.plainSubstrByWidth(
                                        this.release.fileName(), rowWidth - 8))
                                .withStyle(ChatFormatting.DARK_GRAY),
                        left + 2, top + 14, 0xFFFFFF);

                if (ModInstall.onDisk(ModUpdateScreen.this.gameDir, this.release.fileName())) {
                    g.drawString(font, Component.translatable("worldpack.updates.on_disk")
                                    .withStyle(ChatFormatting.DARK_GRAY),
                            left + 2, top + 25, 0xFFFFFF);
                }
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                ResultList.this.setSelected(this);
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select",
                        this.mod != null ? this.mod.label() : this.release.name());
            }
        }
    }
}
