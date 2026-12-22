package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.OtherGame;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Asks before restarting into the other loader's game, and shows the download the first time.
 * What happens is {@link OtherGame}'s; this only draws it.
 */
public class OtherGameScreen extends Screen {

    private final Screen back;
    /** The instance the pack is in, or null for the one the folder button names. */
    private final OtherGame.Place place;
    private final OtherGame.Game game;
    /** That instance's pack to open, or null to go there as it is. */
    private final LoadoutProfile pack;
    private boolean known;
    private List<Path> choices = List.of();
    private Button folderButton;

    private volatile boolean busy;
    private volatile Component status = Component.empty();
    private Button goButton;

    /** To the other loader. */
    public OtherGameScreen(Screen back, OtherGame.Game game) {
        this(back, game, null, null);
    }

    /** Into one pack of another instance, of either loader. */
    public OtherGameScreen(Screen back, OtherGame.Place place, LoadoutProfile pack) {
        this(back, place.game(), place, pack);
    }

    private OtherGameScreen(Screen back, OtherGame.Game game, OtherGame.Place place, LoadoutProfile pack) {
        super(pack == null ? Component.translatable("worldpack.other_game.title", game.label())
                : Component.translatable("worldpack.other_game.title_pack", pack.name));
        this.place = place;
        this.pack = pack;
        this.back = back;
        this.game = game;
    }

    @Override
    protected void init() {
        this.goButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.other_game.go"), b -> go())
                .bounds(this.width / 2 - 154, this.height / 2 + 50, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height / 2 + 50, 150, 20).build());
        this.goButton.active = !this.busy;
        this.known = OtherGame.known(WorldPackMod.gameDir(), target().folder());
        // Not when opening a pack: the pack is in one of these folders already.
        if (this.pack == null) {
            if (this.choices.isEmpty()) this.choices = OtherGame.choices(WorldPackMod.gameDir());
            this.folderButton = addRenderableWidget(Button.builder(folderLabel(), b -> nextFolder())
                    .bounds(this.width / 2 - 154, this.height / 2 + 74, 308, 20)
                    .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                            Component.translatable("worldpack.other_game.folder_tip")))
                    .build());
            this.folderButton.active = !this.busy && this.choices.size() > 1;
        }
    }

    private OtherGame.Place target() {
        return this.place != null ? this.place
                : new OtherGame.Place(OtherGame.peer(WorldPackMod.gameDir()), this.game);
    }

    private Component folderLabel() {
        Path folder = OtherGame.peer(WorldPackMod.gameDir());
        return OtherGame.separate(folder) ? Component.translatable("worldpack.other_game.folder_separate")
                : Component.translatable("worldpack.other_game.folder", OtherGame.name(folder));
    }

    private void nextFolder() {
        int at = this.choices.indexOf(OtherGame.peer(WorldPackMod.gameDir()));
        try {
            OtherGame.choose(WorldPackMod.gameDir(), this.choices.get((at + 1) % this.choices.size()));
        } catch (IOException e) {
            this.status = Component.literal(e.toString()).withStyle(ChatFormatting.RED);
        }
        this.known = OtherGame.known(WorldPackMod.gameDir(), target().folder());
        this.folderButton.setMessage(folderLabel());
    }

    private void go() {
        if (this.busy) return;
        this.busy = true;
        this.goButton.active = false;
        if (this.folderButton != null) this.folderButton.active = false;
        Thread worker = new Thread(() -> {
            OtherGame.Ready ready = OtherGame.prepare(WorldPackMod.gameDir(), target(), this.pack,
                    step -> this.status = Component.literal(step).withStyle(ChatFormatting.GRAY));
            this.minecraft.execute(() -> {
                this.busy = false;
                String problem = ready.problem();
                if (problem == null && !OtherGame.start(WorldPackMod.gameDir(), ready)) {
                    problem = Component.translatable("worldpack.other_game.no_helper").getString();
                }
                if (problem != null) {
                    this.status = Component.literal(problem).withStyle(ChatFormatting.RED);
                    if (this.goButton != null) this.goButton.active = true;
                    if (this.folderButton != null) this.folderButton.active = this.choices.size() > 1;
                    return;
                }
                this.minecraft.stop();
            });
        }, "worldpack-other-game");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderDirtBackground(g);
        g.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 70, 0xFFFFFF);
        int width = Math.min(this.width - 40, 360);
        int y = this.height / 2 - 50;
        Component body = this.place == null ? Component.translatable(this.known
                ? "worldpack.other_game.body_back" : "worldpack.other_game.body", this.game.label())
                : Component.translatable(this.known ? "worldpack.other_game.body_place"
                        : "worldpack.other_game.body_place_first", this.game.label(), this.place.name());
        for (FormattedCharSequence part : this.font.split(body.copy().withStyle(ChatFormatting.GRAY), width)) {
            g.drawCenteredString(this.font, part, this.width / 2, y, 0xFFFFFF);
            y += 10;
        }
        var lines = this.font.split(this.status, width);
        int sy = this.height / 2 + 44 - lines.size() * 10;
        for (FormattedCharSequence part : lines) {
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
