package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.PlayerIdentity;
import com.example.worldpack.client.ServerCheck;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Storage;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Brings another instance's packs, and their jars, in here.
 *
 * <p>Everything arrives <b>switched off</b>. An import must not change what the game loads on the
 * next launch: bringing a modpack in and deciding to play it are two separate choices, and doing
 * both at once would silently swap the mod set out from under whatever is running.
 *
 * <p>Files are taken from {@code config/worldpack/exports/}, and dropping one onto the window copies
 * it there. Dragging is the whole interaction on the way in, exactly as with icons — a native file
 * dialog can deadlock the render thread, and in fullscreen it can hang the game outright.
 */
public class ImportScreen extends Screen {

    private final PackListScreen parent;

    private FileList list;
    private Button importButton;
    private Button deleteButton;
    private List<Component> report = List.of();

    public ImportScreen(PackListScreen parent) {
        super(Component.translatable("worldpack.import.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.list = new FileList(this.minecraft);
        addWidget(this.list);

        this.importButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.import.go"), b -> doImport())
                .bounds(this.width / 2 - 154, this.height - 28, 100, 20).build());
        // Next to Import rather than tucked away, because the files you most want to delete are the
        // ones you have just decided not to import.
        this.deleteButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.import.delete"), b -> confirmDelete())
                .bounds(this.width / 2 - 50, this.height - 28, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 54, this.height - 28, 100, 20).build());

        updateButtons();
    }

    private void updateButtons() {
        boolean selected = this.list != null && this.list.getSelected() != null;
        if (this.importButton != null) this.importButton.active = selected;
        if (this.deleteButton != null) this.deleteButton.active = selected;
    }

    /**
     * Deletes the selected file, after asking.
     *
     * <p>Separate from the tidy-up offered after an import, and worded differently on purpose. That
     * one is housekeeping — the contents are safely unpacked and the copy is redundant. This one is
     * the only copy going away, which is why it says so and why it is never the default answer.
     *
     * <p>Reachable without importing because the two files a player most wants rid of are the one
     * built for another loader, which cannot be imported at all, and the one they have decided not
     * to trust — where "import it first" is the exact opposite of what they want.
     */
    private void confirmDelete() {
        FileList.Entry selected = this.list.getSelected();
        if (selected == null) return;

        long megabytes = 0;
        try {
            megabytes = Files.size(selected.file) / (1024 * 1024);
        } catch (IOException ignored) {
            // Shown as 0 MB. Not knowing the size is no reason to refuse to delete it.
        }
        this.minecraft.setScreen(new ConfirmScreen(
                yes -> {
                    if (yes) deleteFile(selected.file);
                    // Rebuilt by hand: Screen.init runs once, so returning to an already-built
                    // screen would leave the deleted file still listed.
                    this.minecraft.setScreen(this);
                    rebuildWidgets();
                },
                Component.translatable("worldpack.import.delete_title")
                        .withStyle(ChatFormatting.RED),
                Component.translatable("worldpack.import.delete_body",
                        selected.file.getFileName().toString(), megabytes),
                Component.translatable("worldpack.import.delete_go"),
                CommonComponents.GUI_CANCEL));
    }

    /**
     * Always asks before importing, and says what the file claims about itself.
     *
     * <p>The question comes <b>before</b> anything is written. A caution shown after the jars are
     * already in {@code mods/} is not a caution, it is a receipt.
     *
     * <p><b>A matching name does not skip this.</b> It briefly did, and that was the one genuinely
     * dangerous thing this screen could do: a player's name and profile id are public — any name
     * lookup site hands them over — so "made by you" is the easiest field in the file to forge, and
     * forging it would have bought silence. The author is allowed to change what the player is
     * <em>told</em>. It is not allowed to change what the player is <em>asked</em>.
     */
    private void doImport() {
        FileList.Entry selected = this.list.getSelected();
        if (selected == null) return;

        PackTransfer.Author mine = PlayerIdentity.local();
        PackTransfer.Author theirs = selected.stamp.author();
        this.minecraft.setScreen(new ConfirmScreen(
                yes -> {
                    // runImport puts up its own next screen, so it is not followed by one here;
                    // doing both would replace the cleanup question the moment it appeared.
                    if (yes) runImport(selected);
                    else this.minecraft.setScreen(this);
                },
                Component.translatable(theirs != null && theirs.sameAs(mine) && !theirs.offlineName()
                                ? "worldpack.import.warn_title_mine"
                                : "worldpack.import.warn_title")
                        .withStyle(ChatFormatting.GOLD),
                warningBody(theirs, mine, selected.stamp.platform()),
                Component.translatable("worldpack.import.warn_go"),
                CommonComponents.GUI_CANCEL));
    }

    /**
     * What the player is told before an import they did not originate.
     *
     * <p>Four situations, and they are not equally reassuring, so they do not get one message: a
     * name matching this player's own account, a name from an account that at least had to be
     * logged into, a name from an offline session that anyone can type, and no name at all. Every
     * one of them ends on the same line, because none of them is evidence about what is in the
     * jars — the differences above it are context, not proof.
     */
    private Component warningBody(PackTransfer.Author theirs, PackTransfer.Author mine,
                                  PackTransfer.Platform built) {
        Component who;
        if (theirs == null || theirs.label().isEmpty()) {
            who = Component.translatable("worldpack.import.warn_unknown");
        } else if (theirs.offlineName()) {
            // Reached whether or not the name matches ours. An offline id is derived from the name,
            // so a match here means somebody typed our name — saying "this is yours" would be the
            // single most misleading thing this screen could do.
            who = Component.translatable("worldpack.import.warn_offline", theirs.label());
        } else if (theirs.sameAs(mine)) {
            who = Component.translatable("worldpack.import.warn_mine", theirs.label());
        } else {
            who = Component.translatable("worldpack.import.warn_by", theirs.label());
        }
        MutableComponent body = Component.empty();

        PackTransfer.Platform mineNow = PackTransfer.Platform.current();
        if (built == null) {
            // Unstamped means "exported before 0.3.2", and nothing older than 0.3.2 ran anywhere
            // but Forge 1.20.1 - so this is judged, not excused. Grey on a game that matches that
            // deduction, red on one that does not, exactly as a stamped file would be.
            boolean fits = PackTransfer.Platform.LEGACY.compatibleWith(mineNow);
            body.append(Component.translatable(fits
                                    ? "worldpack.import.warn_platform_unknown"
                                    : "worldpack.import.warn_platform_unknown_wrong",
                            mineNow == null ? "?" : mineNow.label())
                    .withStyle(fits ? ChatFormatting.GRAY : ChatFormatting.RED)).append(Component.literal("\n\n"));
        } else if (!built.compatibleWith(mineNow)) {
            body.append(Component.translatable("worldpack.import.warn_platform",
                            built.label(), mineNow == null ? "?" : mineNow.label())
                    .withStyle(ChatFormatting.RED)).append(Component.literal("\n\n"));
        }

        return body
                .append(who)
                .append(Component.literal("\n\n"))
                .append(Component.translatable("worldpack.import.warn_malware"));
    }

    /** Runs the import and always leaves a screen up: the cleanup question, or this one back. */
    private void runImport(FileList.Entry selected) {
        PackTransfer.Result result = PackTransfer.importFrom(WorldPackMod.gameDir(), selected.file);
        List<Component> lines = new ArrayList<>();
        if (result.failed()) {
            lines.add(Component.translatable(result.error()).withStyle(ChatFormatting.RED));
        } else {
            lines.add(Component.translatable("worldpack.import.packs", result.importedPacks().size())
                    .withStyle(ChatFormatting.GREEN));
            lines.add(Component.translatable("worldpack.import.mods_added", result.addedMods().size()));
            if (!result.skippedMods().isEmpty()) {
                lines.add(Component.translatable("worldpack.import.mods_skipped",
                        result.skippedMods().size()).withStyle(ChatFormatting.GRAY));
            }
            for (String renamed : result.renamedPacks()) {
                lines.add(Component.translatable("worldpack.import.renamed", renamed)
                        .withStyle(ChatFormatting.GOLD));
            }
            if (!result.importedWorlds().isEmpty()) {
                lines.add(Component.translatable("worldpack.import.worlds",
                        result.importedWorlds().size()).withStyle(ChatFormatting.GREEN));
            }
            // Named rather than counted: a world that did not arrive is the one thing in an import
            // that cannot be retried by pressing the button again, so the player needs to know
            // which one to go back for.
            for (String failed : result.failedWorlds()) {
                lines.add(Component.translatable("worldpack.import.world_failed", failed)
                        .withStyle(ChatFormatting.RED));
            }
            int kept = keepClientMods(result.importedPacks());
            if (kept > 0) {
                lines.add(Component.translatable("worldpack.import.kept_client", kept)
                        .withStyle(ChatFormatting.GREEN));
            }
            lines.add(Component.translatable("worldpack.import.all_off").withStyle(ChatFormatting.GRAY));
            this.parent.refreshFromDisk();
            this.report = lines;
            offerToDelete(selected);
            return;
        }
        this.report = lines;
        this.minecraft.setScreen(this);
    }

    /**
     * Adds this instance's client-side mods to every pack that just arrived.
     *
     * <p>A pack from a server lists the server's mods, which is right and is also not a pack anybody
     * wants to play: it has no shaders, no minimap and none of the client-side things that were
     * never the server's business. Switching to it as it stands means putting all of those back by
     * hand, every time.
     *
     * <p>Done here rather than in {@link PackTransfer#importFrom} deliberately. The same import runs
     * on a dedicated server, where adding client mods to a pack is not a convenience but a crash at
     * boot. This is the client's screen, so this is where a client's opinion belongs.
     *
     * <p>Only mods that are <b>installed and enabled right now</b>, and only ones
     * {@link ServerCheck#keepable} vouches for. A pack cannot enable a jar that is not there, and
     * adding a mod that wants the server to have it too is how a pack built to join a server becomes
     * a pack that crashes on connecting to it.
     *
     * @return how many mods were added across all of them
     */
    private int keepClientMods(List<String> packNames) {
        if (packNames.isEmpty()) return 0;
        Path gameDir = WorldPackMod.gameDir();

        // What is on and could stay on. Intersected rather than taken from either side alone: the
        // loader knows which mods do not mind, and only the disk knows which are actually here.
        java.util.Set<String> vouched = new java.util.HashSet<>(ServerCheck.keepable());
        java.util.Set<String> keeping = new java.util.LinkedHashSet<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (!jar.enabled()) continue;
            for (String id : jar.modIds()) {
                if (vouched.contains(id)) keeping.add(id);
            }
        }
        if (keeping.isEmpty()) return 0;

        int added = 0;
        for (LoadoutProfile pack : Storage.loadProfiles(gameDir)) {
            if (!packNames.contains(pack.name)) continue;
            int before = pack.enabledMods.size();
            pack.enabledMods.addAll(keeping);
            if (pack.enabledMods.size() == before) continue;
            added += pack.enabledMods.size() - before;
            // An imported pack is a preset, and saveProfile leaves those alone.
            if (pack.readOnly) Storage.savePreset(gameDir, pack);
            else Storage.saveProfile(gameDir, pack);
        }
        return added;
    }

    /**
     * Offers to remove the file now that its contents are unpacked into the instance.
     *
     * <p>An export is a bag of jars, and jars are already compressed archives, so the file is very
     * nearly the size of what it contains — a 1.1GB pack unpacks to 1.27GB, and keeping both costs
     * 2.4GB for one modpack. Nothing is reclaimed by importing; it is only ever added.
     *
     * <p>Asked here because this is the moment the copy becomes redundant, and because a player who
     * has just watched a gigabyte land is the one person guaranteed to be thinking about disk space.
     * Not done automatically: the file may be the only copy of a pack that no longer exists in the
     * instance it came from, and that is not a judgement this screen is in a position to make.
     */
    private void offerToDelete(FileList.Entry selected) {
        long bytes;
        try {
            bytes = Files.size(selected.file);
        } catch (IOException e) {
            // Cannot size it, so cannot say what deleting it would save. Leave the file alone, but
            // still put the screen back: this method owes its caller one.
            this.minecraft.setScreen(this);
            return;
        }
        long megabytes = bytes / (1024 * 1024);
        this.minecraft.setScreen(new ConfirmScreen(
                yes -> {
                    if (yes) deleteFile(selected.file);
                    // Back to this screen rather than a new one, so the import report stays on
                    // show — then rebuilt by hand, because Screen.init runs once and returning to
                    // an already-initialised screen would leave the pre-import file list up.
                    this.minecraft.setScreen(this);
                    rebuildWidgets();
                },
                Component.translatable("worldpack.import.cleanup_title"),
                Component.translatable("worldpack.import.cleanup_body",
                        selected.file.getFileName().toString(), megabytes),
                Component.translatable("worldpack.import.cleanup_go"),
                Component.translatable("worldpack.import.cleanup_keep")));
    }

    private void deleteFile(Path file) {
        try {
            Files.delete(file);
            WorldPackMod.LOGGER.info("Deleted {}", file.getFileName());
        } catch (IOException e) {
            // Nothing else depends on this having worked - after an import the contents are already
            // unpacked, and on an outright delete the file simply stays. A log line, nothing louder.
            WorldPackMod.LOGGER.warn("Could not delete {}: {}", file.getFileName(), e.toString());
        }
    }

    /**
     * Copies a dropped file into the exports folder, then shows it.
     *
     * <p>Copied rather than read where it lies: the file is usually sitting in the other instance,
     * and importing it should not depend on that folder still being there tomorrow.
     */
    @Override
    public void onFilesDrop(List<Path> files) {
        Path dir = PackTransfer.exportsDir(WorldPackMod.gameDir());
        for (Path f : files) {
            if (!f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(PackTransfer.EXTENSION)) {
                continue;
            }
            try {
                Files.createDirectories(dir);
                Files.copy(f, dir.resolve(f.getFileName().toString()),
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                WorldPackMod.LOGGER.error("Could not take in the dropped file {}", f, e);
            }
        }
        this.minecraft.setScreen(new ImportScreen(this.parent));
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 14, 0xFFFFFF);

        if (this.list.children().isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable("worldpack.import.empty")
                    .withStyle(ChatFormatting.GRAY), this.width / 2, this.height / 2 - 8, 0xFFFFFF);
            g.drawCenteredString(this.font, Component.translatable("worldpack.import.drop_hint")
                    .withStyle(ChatFormatting.DARK_GRAY), this.width / 2, this.height / 2 + 6, 0xFFFFFF);
        }

        int y = this.height - 44 - (this.report.size() - 1) * 10;
        for (Component line : this.report) {
            g.drawCenteredString(this.font, line, this.width / 2, y, 0xFFFFFF);
            y += 10;
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private class FileList extends ObjectSelectionList<FileList.Entry> {

        FileList(Minecraft mc) {
            super(mc, ImportScreen.this.width, ImportScreen.this.height - 60 - 34, 34, 24);
            Path dir = PackTransfer.exportsDir(WorldPackMod.gameDir());
            if (!Files.isDirectory(dir)) return;
            try (var stream = Files.list(dir)) {
                stream.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)
                                .endsWith(PackTransfer.EXTENSION))
                        .sorted()
                        .forEach(p -> addEntry(new Entry(p)));
            } catch (IOException e) {
                WorldPackMod.LOGGER.error("Could not list the exports folder", e);
            }
        }

        @Override
        public void setSelected(Entry entry) {
            super.setSelected(entry);
            ImportScreen.this.updateButtons();
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            final Path file;
            /** What the file says about itself; either half is null for an older export. */
            final PackTransfer.Stamp stamp;
            private final String size;
            private final boolean wrongPlatform;

            Entry(Path file) {
                this.file = file;
                // Read here rather than at import time so the row can say whose it is before the
                // player commits to anything. Only the manifest is opened, never the jars.
                this.stamp = PackTransfer.stampOf(file);
                // Worked out once rather than per frame: the row draws with it every tick.
                this.wrongPlatform = !PackTransfer.Platform.assumed(this.stamp.platform())
                        .compatibleWith(PackTransfer.Platform.current());
                long bytes = 0;
                try {
                    bytes = Files.size(file);
                } catch (IOException ignored) {
                    // Shown as 0 MB; not worth failing a listing over.
                }
                this.size = (bytes / (1024 * 1024)) + " MB";
            }

            /** "Made by X", with what little can honestly be said about how much X is worth. */
            Component madeBy() {
                if (this.stamp.author() == null || this.stamp.author().label().isEmpty()) {
                    return Component.translatable("worldpack.import.made_by_unknown")
                            .withStyle(ChatFormatting.DARK_GRAY);
                }
                if (this.stamp.author().offlineName()) {
                    return Component.translatable("worldpack.import.made_by_offline",
                            this.stamp.author().label()).withStyle(ChatFormatting.GRAY);
                }
                return Component.translatable("worldpack.import.made_by", this.stamp.author().label())
                        .withStyle(ChatFormatting.GRAY);
            }

            /** Whether the jars in here were built for something other than what is running. */
            boolean wrongPlatform() {
                return this.wrongPlatform;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = FileList.this.minecraft.font;
                // A file built for another loader or game version is named in red, so the row
                // itself carries the one fact here that can actually be checked.
                g.drawString(font, Component.literal(this.file.getFileName().toString())
                                .withStyle(wrongPlatform() ? ChatFormatting.RED : ChatFormatting.WHITE),
                        left + 4, top + 1, 0xFFFFFF, false);
                g.drawString(font, madeBy(), left + 4, top + 12, 0xFFFFFF, false);
                g.drawString(font, Component.literal(this.size).withStyle(ChatFormatting.DARK_GRAY),
                        left + rowWidth - 4 - font.width(this.size), top + 1, 0xFFFFFF, false);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                FileList.this.setSelected(this);
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", this.file.getFileName().toString());
            }
        }
    }
}
