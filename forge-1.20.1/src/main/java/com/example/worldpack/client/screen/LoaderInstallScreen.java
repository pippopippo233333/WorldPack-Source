package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.LoaderInstall;
import com.example.worldpack.core.LoaderVersions;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.PackLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/**
 * Installs the NeoForge/Forge version a pack runs on, then carries on with the switch that needed
 * it.
 *
 * <p>Opened from {@link WorldPackScreen#showRefusal} when the only thing between a pack and a
 * restart is a loader version not installed yet ({@code LoadoutApplier.lastNeedsLoader}). Asks
 * first - it is a download of about 120 MB - and says why: which version, and that the launcher's
 * is refused. With Auto and no version list on disk yet, the worker fetches the list and picks the
 * newest version every mod accepts, the same rule {@link PackLoader} applies.
 */
public class LoaderInstallScreen extends Screen {

    private final Screen back;
    private final PackLoader.Choice choice;
    private final String why;
    private final Runnable retry;
    private final LoadoutProfile pack;

    private volatile boolean busy;
    private volatile Component status = Component.empty();
    private Button installButton;

    public LoaderInstallScreen(Screen back, PackLoader.Choice choice, String why, LoadoutProfile pack,
                               Runnable retry) {
        super(Component.translatable("worldpack.loader.title",
                DependencyChecker.platformName(PackLoader.loader().id())));
        this.back = back;
        this.choice = choice;
        this.why = why;
        this.retry = retry;
        this.pack = pack;
    }

    @Override
    protected void init() {
        this.installButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.loader.install"), b -> install())
                .bounds(this.width / 2 - 154, this.height / 2 + 50, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height / 2 + 50, 150, 20).build());
        this.installButton.active = !this.busy;
    }

    private void install() {
        if (this.busy) return;
        this.busy = true;
        this.installButton.active = false;
        LoaderVersions.Loader loader = PackLoader.loader();
        String minecraft = PackLoader.minecraft();
        Thread worker = new Thread(() -> {
            String version = this.choice.version();
            String failure = null;
            PackLoader.Blocker blocker = null;
            if (version == null) {
                this.status = Component.translatable("worldpack.loader.finding").withStyle(ChatFormatting.GRAY);
                List<String> available = PackLoader.refreshVersions();
                version = LoaderVersions.newestAccepting(available, this.choice.ranges());
                if (version == null) {
                    failure = available.isEmpty() ? Component.translatable("worldpack.loader.no_list").getString()
                            : PackLoader.explain(this.choice.who(), available);
                    if (this.pack != null && !available.isEmpty()) {
                        blocker = PackLoader.blocker(this.pack, ModFolderScanner.scan(WorldPackMod.gameDir()), available);
                    }
                }
            }
            if (failure == null) {
                failure = LoaderInstall.install(loader, version, minecraft,
                        step -> this.status = Component.literal(step).withStyle(ChatFormatting.GRAY));
            }
            String problem = failure;
            PackLoader.Blocker found = blocker;
            this.minecraft.execute(() -> {
                this.busy = false;
                if (found != null) {
                    // One mod holds the rest back: turning it off is the fix on offer, not an install.
                    WorldPackScreen.offerTurnOff(this.back, this.pack, found, this.retry);
                    return;
                }
                if (problem != null) {
                    WorldPackMod.LOGGER.warn("Loader install failed: {}", problem);
                    this.status = Component.literal(problem).withStyle(ChatFormatting.RED);
                    if (this.installButton != null) this.installButton.active = true;
                    return;
                }
                if (this.retry != null) this.retry.run();
                else this.minecraft.setScreen(this.back);
            });
        }, "worldpack-loader-install");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderDirtBackground(g);
        g.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 70, 0xFFFFFF);
        int y = this.height / 2 - 50;
        int width = Math.min(this.width - 40, 360);
        for (Component line : List.of(Component.literal(this.why).withStyle(ChatFormatting.WHITE),
                Component.empty(), Component.translatable("worldpack.loader.body").withStyle(ChatFormatting.GRAY))) {
            for (FormattedCharSequence part : this.font.split(line, width)) {
                g.drawCenteredString(this.font, part, this.width / 2, y, 0xFFFFFF);
                y += 10;
            }
            if (line.getString().isEmpty()) y += 4;
        }
        // A failure can be a long sentence naming mods: wrapped, and growing upwards from the buttons.
        List<FormattedCharSequence> status = this.font.split(this.status, width);
        int sy = this.height / 2 + 44 - status.size() * 10;
        for (FormattedCharSequence part : status) {
            g.drawCenteredString(this.font, part, this.width / 2, sy, 0xFFFFFF);
            sy += 10;
        }
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        if (this.busy) return;
        this.minecraft.setScreen(this.back);
    }
}
