package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModpackUpdate;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Side;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Updating a pack installed from a Modrinth modpack to a newer build of it.
 *
 * <p>Draws and waits only; every decision is {@link ModpackUpdate}'s. The flow is check, then -
 * on a press - download, then, only if the new build drops mods one of this pack's worlds has
 * loaded, a second press that names them. Nothing the pack loads changes before the last step.
 *
 * <p>Goes back to the pack list rather than to whatever opened it: the settings screen holds its
 * own copy of the pack and would save it over the updated one.
 */
public class ModpackUpdateScreen extends Screen {

    private enum Stage { CHECKING, READY, WORKING, CONFIRM, DONE }

    private final PackListScreen parent;
    private final LoadoutProfile pack;
    private final Path gameDir = WorldPackMod.gameDir();

    private volatile Stage stage = Stage.CHECKING;
    private volatile Component status = Component.translatable("worldpack.mpupdate.checking")
            .withStyle(ChatFormatting.GRAY);
    private volatile List<Component> details = List.of();
    private volatile ModpackUpdate.Check check;
    private volatile ModpackUpdate.Prepared prepared;
    private volatile boolean restartOffered;
    /** Bumped when the screen is left, so a worker that finishes later draws nothing. */
    private volatile int ticket;

    private Button goButton;
    private Button restartButton;

    public ModpackUpdateScreen(PackListScreen parent, LoadoutProfile pack) {
        super(Component.translatable("worldpack.mpupdate.title", pack.name));
        this.parent = parent;
        this.pack = pack;
    }

    @Override
    protected void init() {
        this.goButton = addRenderableWidget(Button.builder(Component.empty(), b -> go())
                .bounds(this.width / 2 - 154, this.height - 28, 100, 20).build());
        this.restartButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.mpupdate.restart"), b -> restart())
                .bounds(this.width / 2 - 50, this.height - 28, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 54, this.height - 28, 100, 20).build());
        updateButtons();
        if (this.check == null && this.stage == Stage.CHECKING) startCheck();
    }

    // ---------------------------------------------------------------- stages

    private void startCheck() {
        int mine = this.ticket;
        PackTransfer.Platform now = PackTransfer.Platform.current();
        String loader = now == null ? "" : now.loader();
        String minecraft = now == null ? "" : now.minecraft();
        run("worldpack-mpupdate-check", () -> {
            ModpackUpdate.Check found = ModpackUpdate.check(this.pack, loader, minecraft);
            onMain(mine, () -> {
                this.check = found;
                this.stage = Stage.READY;
                if (!found.ok()) {
                    this.status = Component.literal(found.problem()).withStyle(ChatFormatting.RED);
                } else if (found.upToDate()) {
                    this.status = Component.translatable("worldpack.mpupdate.up_to_date",
                            installed(found)).withStyle(ChatFormatting.GREEN);
                } else {
                    this.status = Component.translatable("worldpack.mpupdate.available",
                            installed(found), found.newer().get(0).number())
                            .withStyle(ChatFormatting.YELLOW);
                    this.details = List.of(Component.translatable("worldpack.mpupdate.explain")
                            .withStyle(ChatFormatting.GRAY));
                }
                updateButtons();
            });
        });
    }

    private static Component installed(ModpackUpdate.Check check) {
        return check.current() == null
                ? Component.translatable("worldpack.mpupdate.unknown_build")
                : Component.literal(check.current().number());
    }

    private void go() {
        if (this.stage == Stage.READY && this.check != null && this.check.ok()
                && !this.check.upToDate()) {
            download();
        } else if (this.stage == Stage.CONFIRM && this.prepared != null) {
            applyNow();
        }
    }

    private void download() {
        int mine = this.ticket;
        this.stage = Stage.WORKING;
        this.details = List.of();
        this.status = Component.translatable("worldpack.mpupdate.downloading_file")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        ModpackUpdate.Check found = this.check;
        PackTransfer.Platform now = PackTransfer.Platform.current();
        run("worldpack-mpupdate-download", () -> {
            Map<String, WorldRecord> worlds = worldsOfPack();
            ModpackUpdate.Prepared ready = ModpackUpdate.prepare(this.gameDir, this.pack, found,
                    Side.CLIENT, now, worlds,
                    (release, got, size) -> this.status = Component.translatable(
                                    "worldpack.mpupdate.downloading_build", release.number())
                            .withStyle(ChatFormatting.GRAY),
                    ModpackInstaller.counter(line -> this.status = line,
                            "worldpack.modpacks.progress", this.pack.name));
            onMain(mine, () -> {
                this.prepared = ready;
                if (!ready.ok()) {
                    this.stage = Stage.READY;
                    this.status = Component.literal(ready.problem()).withStyle(ChatFormatting.RED);
                    updateButtons();
                    return;
                }
                if (!ready.atRisk().isEmpty()) {
                    this.stage = Stage.CONFIRM;
                    this.status = Component.translatable("worldpack.mpupdate.at_risk",
                            ready.release().number()).withStyle(ChatFormatting.GOLD);
                    List<Component> lines = new ArrayList<>();
                    ready.atRisk().forEach((world, ids) -> lines.add(Component.literal(
                            "  " + world + ": " + String.join(", ", ids))
                            .withStyle(ChatFormatting.YELLOW)));
                    lines.add(Component.translatable("worldpack.mpupdate.at_risk_hint")
                            .withStyle(ChatFormatting.GRAY));
                    this.details = lines;
                    updateButtons();
                    return;
                }
                applyNow();
            });
        });
    }

    private void applyNow() {
        ModpackUpdate.Prepared ready = this.prepared;
        if (ready == null) return;
        int mine = this.ticket;
        this.stage = Stage.WORKING;
        this.status = Component.translatable("worldpack.mpupdate.applying")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();
        // On a worker: unpacking a modpack's config overrides can be hundreds of files.
        run("worldpack-mpupdate-apply", () -> {
            ModpackUpdate.Applied applied = ModpackUpdate.apply(this.gameDir, this.pack, ready,
                    Side.CLIENT);
            onMain(mine, () -> showApplied(ready, applied));
        });
    }

    private void showApplied(ModpackUpdate.Prepared ready, ModpackUpdate.Applied applied) {
        this.stage = Stage.DONE;
        if (!applied.ok()) {
            this.status = Component.literal(applied.problem()).withStyle(ChatFormatting.RED);
            this.details = List.of();
            updateButtons();
            return;
        }
        this.status = Component.translatable("worldpack.mpupdate.done", ready.release().number(),
                ready.fetched(), ready.already()).withStyle(ChatFormatting.GREEN);
        List<Component> lines = new ArrayList<>();
        if (ready.note() != null) {
            lines.add(Component.literal(ready.note()).withStyle(ChatFormatting.YELLOW));
        }
        if (!applied.added().isEmpty()) {
            lines.add(Component.translatable("worldpack.mpupdate.added",
                    String.join(", ", applied.added())).withStyle(ChatFormatting.GRAY));
        }
        if (!applied.removed().isEmpty()) {
            lines.add(Component.translatable("worldpack.mpupdate.removed",
                    String.join(", ", applied.removed())).withStyle(ChatFormatting.GRAY));
        }
        // The pack that is running now has just changed on disk under the running game: it takes
        // a restart to load, the same restart the pack list's Reload does.
        this.restartOffered = this.pack.name.equals(WorldPackMod.state().appliedProfile);
        lines.add(Component.translatable(this.restartOffered ? "worldpack.mpupdate.next_restart"
                : "worldpack.mpupdate.next_switch").withStyle(ChatFormatting.GRAY));
        this.details = lines;
        updateButtons();
    }

    private void restart() {
        if (!this.restartOffered) return;
        LoadoutProfile fresh = null;
        for (LoadoutProfile p : Storage.loadProfiles(this.gameDir)) {
            if (p.name.equals(this.pack.name)) fresh = p;
        }
        if (fresh == null) return;
        boolean scheduled = LoadoutApplier.scheduleAndQuit(this.gameDir, fresh, "",
                ModFolderScanner.scan(this.gameDir), () -> this.minecraft.stop());
        if (!scheduled) WorldPackScreen.showRefusal(this, this::restart);
    }

    /** This pack's worlds, by the name a player knows them by. */
    private Map<String, WorldRecord> worldsOfPack() {
        Map<String, WorldRecord> out = new LinkedHashMap<>();
        try {
            LevelStorageSource source = this.minecraft.getLevelSource();
            LevelStorageSource.LevelCandidates candidates = source.findLevelCandidates();
            if (candidates.isEmpty()) return out;
            for (LevelSummary s : source.loadLevelSummaries(candidates).join()) {
                WorldRecord r = Storage.loadWorldRecord(this.gameDir, s.getLevelId());
                if (this.pack.name.equalsIgnoreCase(r.profile)) out.put(s.getLevelName(), r);
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not read this pack's worlds: {}", e.toString());
        }
        return out;
    }

    private void updateButtons() {
        if (this.goButton == null) return;
        Stage now = this.stage;
        boolean canUpdate = now == Stage.READY && this.check != null && this.check.ok()
                && !this.check.upToDate();
        this.goButton.setMessage(Component.translatable(now == Stage.CONFIRM
                ? "worldpack.mpupdate.anyway" : "worldpack.mpupdate.update"));
        this.goButton.active = canUpdate || now == Stage.CONFIRM;
        this.goButton.visible = now != Stage.DONE;
        this.restartButton.visible = now == Stage.DONE && this.restartOffered;
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        int width = Math.min(360, this.width - 40);
        int x = this.width / 2 - width / 2;
        int y = 40;
        y = paragraph(g, this.status, x, y, width) + 8;
        for (Component line : this.details) {
            if (y > this.height - 44) break;
            y = paragraph(g, line, x, y, width) + 2;
        }
    }

    private int paragraph(GuiGraphics g, Component text, int x, int y, int width) {
        for (FormattedCharSequence line : this.font.split(text, width)) {
            g.drawString(this.font, line, x, y, 0xFFFFFF);
            y += 10;
        }
        return y;
    }

    @Override
    public void onClose() {
        this.ticket++;
        this.parent.refreshFromDisk();
        this.minecraft.setScreen(this.parent);
    }

    // -------------------------------------------------------------- threading

    private void onMain(int mine, Runnable then) {
        this.minecraft.execute(() -> {
            if (mine != this.ticket) return;
            then.run();
        });
    }

    private static void run(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
    }

    /** Used by the settings screen to decide whether to offer this at all. */
    static boolean applies(LoadoutProfile pack) {
        return pack != null && !pack.readOnly && ModpackUpdate.slugOf(pack) != null;
    }
}
