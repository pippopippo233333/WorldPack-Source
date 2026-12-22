package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.CrashReader;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.LoadoutState;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModInstall;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Modrinth;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Storage;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What the last crash report says, shown once on the title screen after a crash.
 *
 * <p>A crash report is thousands of lines a player has to read from the top to find the one that
 * matters, and most never do: they reinstall, or give up on the pack. {@link CrashReader} finds
 * that line; this screen says it plainly and, where WorldPack can act on it, offers the fix:
 *
 * <ul>
 *   <li><b>Missing mods</b> - installed from Modrinth into the pack that crashed, then a restart.</li>
 *   <li><b>A mod the loader named</b>, or failing that the one at the top of the crash - turned off
 *       in that pack, with everything that requires it, then a restart. Always confirmed first,
 *       because a suspect from a stack trace is a guess.</li>
 * </ul>
 *
 * <p>Neither is offered when this launch is not running the pack that crashed: after
 * {@code Rollback} has put back the previous mods, or when a restart is still owed. Editing the
 * loaded pack then would "fix" the wrong one.
 */
public class CrashScreen extends Screen {

    private static final int MAX_MISSING = 6;
    private static final int MAX_SUSPECTS = 3;

    private final Screen parent;
    private final Path gameDir;
    private volatile CrashReader.Report report;

    private volatile List<ModJar> jars = List.of();
    /** The pack that crashed, when it is the one loaded now and can be edited. */
    private volatile LoadoutProfile pack;
    /**
     * The jars to offer turning off: every loaded jar that carries the suspect, since a library
     * often ships inside several mods (Xaero Lib in both of Xaero's maps) and one copy left on is
     * the same crash again. Then what requires them.
     */
    private volatile List<ModJar> targets = List.of();
    private volatile List<ModJar> dependents = List.of();
    /** Mod ids to fetch from Modrinth. */
    private volatile List<String> toInstall = List.of();
    private volatile boolean surveyed;

    private volatile boolean busy;
    private volatile Component status = Component.empty();
    private final DownloadProgress progress = new DownloadProgress();

    private Button fixButton;
    private boolean started;

    public CrashScreen(Screen parent, Path gameDir, CrashReader.Report report) {
        super(Component.translatable("worldpack.crash.title"));
        this.parent = parent;
        this.gameDir = gameDir;
        this.report = report;
    }

    @Override
    protected void init() {
        int y = this.height - 28;
        int w = 100;
        int x = this.width / 2 - (w * 3 + 8) / 2;
        addRenderableWidget(Button.builder(Component.translatable("worldpack.crash.open"),
                b -> Util.getPlatform().openFile(this.report.file().toFile())).bounds(x, y, w, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.crash.copy"), b -> {
            this.minecraft.keyboardHandler.setClipboard(summary());
            this.status = Component.translatable("worldpack.crash.copied").withStyle(ChatFormatting.GREEN);
        }).bounds(x + w + 4, y, w, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(x + 2 * (w + 4), y, w, 20).build());

        this.fixButton = addRenderableWidget(Button.builder(Component.empty(), b -> fix())
                .bounds(this.width / 2 - 150, y - 24, 300, 20).build());
        updateFix();

        if (!this.started) {
            this.started = true;
            Thread worker = new Thread(this::survey, "worldpack-crash-survey");
            worker.setDaemon(true);
            worker.start();
        }
    }

    /** Off the render thread: the jar scan, which pack this is, and what a fix would be. */
    private void survey() {
        try {
            List<ModJar> all = ModFolderScanner.scan(this.gameDir);
            CrashReader.Report named = CrashReader.withIds(this.report, all);
            LoadoutState state = WorldPackMod.state();
            LoadoutProfile crashed = null;
            if (state.rolledBackTo.isBlank() && !state.restartPending) {
                for (LoadoutProfile p : Storage.loadProfiles(this.gameDir)) {
                    if (!p.readOnly && LoadoutApplier.matchesDisk(p, all)) {
                        crashed = p;
                        break;
                    }
                }
            }

            List<ModJar> suspects = List.of();
            List<ModJar> with = List.of();
            Set<String> fetch = new LinkedHashSet<>();
            if (crashed != null) {
                Set<ModJar> loaded = LoadoutApplier.resolve(crashed, all);
                for (CrashReader.Missing m : named.missing()) {
                    if (PLATFORM.contains(m.needs())) continue;
                    fetch.add(m.needs());
                }
                if (fetch.isEmpty()) {
                    for (CrashReader.Suspect s : named.suspects()) {
                        List<ModJar> carriers = loaded.stream().filter(j -> j.provides(s.modId())).toList();
                        if (carriers.isEmpty() || carriers.stream().anyMatch(LoadoutApplier::isProtected)) continue;
                        suspects = carriers;
                        Set<ModJar> needed = new LinkedHashSet<>();
                        for (ModJar jar : carriers) needed.addAll(CrashReader.needing(jar, loaded));
                        carriers.forEach(needed::remove);
                        with = List.copyOf(needed);
                        break;
                    }
                }
            }
            this.jars = all;
            this.report = named;
            this.pack = crashed;
            this.targets = suspects;
            this.dependents = with;
            this.toInstall = List.copyOf(fetch);
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not work out a fix for {}: {}", this.report.file(), e.toString());
        }
        this.surveyed = true;
        this.minecraft.execute(this::updateFix);
    }

    private static final Set<String> PLATFORM = Set.of("minecraft", "forge", "neoforge", "java");

    private void updateFix() {
        if (this.fixButton == null) return;
        Component label = null;
        if (this.surveyed && !this.busy && this.pack != null) {
            if (!this.toInstall.isEmpty()) {
                label = Component.translatable("worldpack.crash.install", String.join(", ", this.toInstall));
            } else if (!this.targets.isEmpty()) {
                label = Component.translatable("worldpack.crash.turn_off", names(this.targets));
            }
        }
        this.fixButton.visible = label != null;
        if (label != null) this.fixButton.setMessage(label);
    }

    private void fix() {
        if (this.busy || this.pack == null) return;
        if (!this.toInstall.isEmpty()) install();
        else if (!this.targets.isEmpty()) confirmTurnOff();
    }

    // ------------------------------------------------------------------ install

    private void install() {
        this.busy = true;
        updateFix();
        LoadoutProfile into = this.pack;
        List<String> ids = this.toInstall;
        PackTransfer.Platform now = PackTransfer.Platform.current();
        Thread worker = new Thread(() -> {
            List<String> failed = new ArrayList<>();
            int added = 0;
            ModInstall.WATCH.set(this.progress);
            try {
                for (int i = 0; i < ids.size(); i++) {
                    String id = ids.get(i);
                    this.progress.item(id, i + 1, ids.size());
                    ModInstall.Result result = null;
                    // A mod id is usually its Modrinth slug; underscores are the usual difference.
                    Set<String> slugs = new LinkedHashSet<>(List.of(id, id.replace('_', '-')));
                    for (String slug : slugs) {
                        ModInstall.Plan plan = ModInstall.plan(this.gameDir, slug, null, now.loader(), now.minecraft());
                        if (!plan.ok()) continue;
                        result = ModInstall.apply(this.gameDir, into, slug, plan);
                        if (result.ok()) break;
                    }
                    if (result == null || !result.ok()) {
                        // Not its slug (ftbquests, kotlinforforge, nochatreports): the same search the
                        // join screen uses, which only accepts a project whose file carries this id.
                        Modrinth.Hit hit = Modrinth.resolveById(id, now.loader(), now.minecraft());
                        if (hit != null && !hit.projectId().isBlank() && !slugs.contains(hit.projectId())) {
                            ModInstall.Plan plan = ModInstall.plan(this.gameDir, hit.projectId(), null,
                                    now.loader(), now.minecraft());
                            if (plan.ok()) result = ModInstall.apply(this.gameDir, into, hit.projectId(), plan);
                        }
                    }
                    if (result != null && result.ok()) added++;
                    else failed.add(id);
                }
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.warn("Installing missing mods after a crash failed: {}", e.toString());
                failed.add(e.getMessage() == null ? e.toString() : e.getMessage());
            } finally {
                ModInstall.WATCH.remove();
                this.progress.finish();
            }
            int count = added;
            this.minecraft.execute(() -> {
                this.busy = false;
                if (failed.isEmpty()) {
                    restart(into.name);
                    return;
                }
                this.status = Component.translatable(count > 0 ? "worldpack.crash.some_failed"
                                : "worldpack.crash.none_found", String.join(", ", failed))
                        .withStyle(ChatFormatting.RED);
                this.toInstall = List.copyOf(failed);
                updateFix();
            });
        }, "worldpack-crash-install");
        worker.setDaemon(true);
        worker.start();
    }

    // ------------------------------------------------------------------ turn off

    private void confirmTurnOff() {
        List<ModJar> off = this.targets;
        List<ModJar> also = this.dependents;
        Component body = also.isEmpty()
                ? Component.translatable("worldpack.crash.turn_off_body", names(off), this.pack.name)
                : Component.translatable("worldpack.crash.turn_off_body_also", names(off), this.pack.name,
                        names(also));
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            if (!yes) {
                this.minecraft.setScreen(this);
                return;
            }
            LoadoutProfile p = this.pack;
            for (ModJar jar : off) p.set(jar, false);
            for (ModJar other : also) p.set(other, false);
            Storage.saveProfile(this.gameDir, p);
            restart(p.name);
        }, Component.translatable("worldpack.crash.turn_off_title", names(off)), body));
    }

    private static String names(List<ModJar> jars) {
        return jars.stream().map(ModJar::label).distinct().collect(Collectors.joining(", "));
    }

    /** Applies the edited pack: a WorldPack restart into the same pack, now without the fault. */
    private void restart(String packName) {
        LoadoutProfile fresh = null;
        for (LoadoutProfile p : Storage.loadProfiles(this.gameDir)) {
            if (p.name.equals(packName)) fresh = p;
        }
        if (fresh == null) {
            this.minecraft.setScreen(this);
            return;
        }
        boolean scheduled = LoadoutApplier.scheduleAndQuit(this.gameDir, fresh, "",
                ModFolderScanner.scan(this.gameDir), () -> this.minecraft.stop());
        if (!scheduled) WorldPackScreen.showRefusal(this, () -> restart(packName));
    }

    // ------------------------------------------------------------------ text

    /** The report as lines to draw: what happened, what is missing, who is involved. */
    private List<Component> lines() {
        CrashReader.Report r = this.report;
        List<Component> out = new ArrayList<>();
        out.add(Component.literal(r.time() + "  " + r.description()).withStyle(ChatFormatting.GRAY));
        if (!r.exception().isBlank()) out.add(Component.literal(r.exception()).withStyle(ChatFormatting.WHITE));
        if (!r.missing().isEmpty()) {
            out.add(Component.empty());
            out.add(Component.translatable("worldpack.crash.missing").withStyle(ChatFormatting.GOLD));
            int n = 0;
            for (CrashReader.Missing m : r.missing()) {
                if (n++ == MAX_MISSING) {
                    out.add(Component.translatable("worldpack.crash.more", r.missing().size() - MAX_MISSING)
                            .withStyle(ChatFormatting.GRAY));
                    break;
                }
                out.add(Component.literal("  ").append(Component.translatable(m.installed() == null
                                ? "worldpack.crash.needs_absent" : "worldpack.crash.needs_wrong",
                        label(m.mod()), m.needs(), m.range(), m.installed() == null ? "" : m.installed()))
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
        int n = 0;
        for (CrashReader.Suspect s : r.suspects()) {
            if (n++ == MAX_SUSPECTS) break;
            out.add(Component.empty());
            out.add(Component.translatable(s.certainty() == CrashReader.Certainty.NAMED
                    ? "worldpack.crash.named" : "worldpack.crash.in_trace", label(s.modId()))
                    .withStyle(s.certainty() == CrashReader.Certainty.NAMED ? ChatFormatting.GOLD : ChatFormatting.YELLOW));
            out.add(Component.literal("  " + s.why()).withStyle(ChatFormatting.GRAY));
        }
        if (!r.understood()) {
            out.add(Component.empty());
            out.add(Component.translatable("worldpack.crash.no_mod").withStyle(ChatFormatting.GRAY));
        }
        if (this.surveyed && this.pack == null && r.understood()) {
            out.add(Component.empty());
            out.add(Component.translatable("worldpack.crash.no_fix").withStyle(ChatFormatting.GRAY));
        }
        return out;
    }

    /** A mod's name where one of the jars says it, its id otherwise. */
    private String label(String modId) {
        String id = modId.toLowerCase(Locale.ROOT);
        for (ModJar jar : this.jars) {
            var entry = jar.entryFor(id);
            if (entry.isPresent()) return entry.get().label() + " (" + id + ")";
        }
        return modId;
    }

    /** The same as plain text, for pasting into a bug report or a chat. */
    private String summary() {
        StringBuilder b = new StringBuilder();
        for (Component line : lines()) b.append(line.getString()).append('\n');
        b.append(this.report.file().toAbsolutePath()).append('\n');
        return b.toString();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderDirtBackground(g);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFF6060);
        int textWidth = Math.min(this.width - 40, 440);
        int x = (this.width - textWidth) / 2;
        int top = 32;
        int bottom = this.height - 64;
        // Laid out first, so the panel behind the text fits it: over the blurred world the text
        // alone is hard to read.
        List<FormattedCharSequence> rows = new ArrayList<>();
        List<Integer> at = new ArrayList<>();
        int y = top;
        for (Component line : lines()) {
            if (line.getString().isEmpty()) {
                // A blank line between sections is half a line of space.
                y += 5;
                continue;
            }
            for (FormattedCharSequence part : this.font.split(line, textWidth)) {
                if (y > bottom - 9) break;
                rows.add(part);
                at.add(y);
                y += 10;
            }
        }
        g.fill(x - 6, top - 6, x + textWidth + 6, Math.min(y, bottom) + 4, 0xA0000000);
        for (int i = 0; i < rows.size(); i++) g.drawString(this.font, rows.get(i), x, at.get(i), 0xFFFFFF);
        if (this.busy && this.progress.active()) {
            g.drawCenteredString(this.font, this.progress.line(), this.width / 2, this.height - 62, 0xAAAAAA);
            this.progress.drawBar(g, this.width / 2 - 100, this.height - 50, 200);
        } else {
            g.drawCenteredString(this.font, this.status, this.width / 2, this.height - 62, 0xFFFFFF);
        }
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        if (this.busy) return;
        this.minecraft.setScreen(this.parent);
    }
}
