package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.PackConfigs;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Storage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Names a new pack and picks what it starts from.
 *
 * <p>Three kinds of starting point, on one control because they answer the same question:
 * <ul>
 *   <li><b>The mods running now</b> — the default, and what most people mean.</li>
 *   <li><b>Nothing</b> — an empty pack, built up by hand. Deliberately available and deliberately
 *       warned about: switching to an empty pack parks every unprotected mod.</li>
 *   <li><b>A preset the modpack shipped</b> — the author's own Performance / Standard / High-end
 *       sets, read from {@code config/worldpack/presets/}. Presets are read-only, so choosing one
 *       here copies it into a pack of your own, which is the only way to get an editable version.</li>
 * </ul>
 *
 * <p>A modpack author ships presets simply by putting them in that folder; whichever they ship are
 * the ones offered, so they choose what appears without any extra manifest to keep in sync.
 */
public class NewPackScreen extends Screen {

    private final Screen parent;
    private final List<ModJar> jars;
    private final List<LoadoutProfile> existing;
    private final Consumer<LoadoutProfile> onCreated;

    /** Where a new pack's mods come from. */
    private final List<Source> sources = new ArrayList<>();
    private int sourceIndex;

    private EditBox nameBox;
    private Button createButton;
    private Button sourceButton;
    /** Once the player types a name, stop rewriting it when the source changes. */
    private boolean nameEdited;

    public NewPackScreen(Screen parent, List<ModJar> jars, List<LoadoutProfile> existing,
                         Consumer<LoadoutProfile> onCreated) {
        super(Component.translatable("worldpack.newpack.title"));
        this.parent = parent;
        this.jars = jars;
        this.existing = existing;
        this.onCreated = onCreated;
    }

    @Override
    protected void init() {
        if (this.sources.isEmpty()) buildSources();

        this.nameBox = new EditBox(this.font, this.width / 2 - 100, 70, 200, 20, this.nameBox,
                Component.translatable("worldpack.newpack.name"));
        this.nameBox.setMaxLength(48);
        if (this.nameBox.getValue().isEmpty()) this.nameBox.setValue(suggestName());
        this.nameBox.setResponder(v -> {
            this.nameEdited = true;
            updateCreateButton();
        });
        addWidget(this.nameBox);

        this.sourceButton = addRenderableWidget(Button.builder(sourceLabel(), b -> cycleSource())
                .bounds(this.width / 2 - 100, 100, 200, 20).build());

        this.createButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.newpack.create"), b -> create())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        setInitialFocus(this.nameBox);
        updateCreateButton();
    }

    private void buildSources() {
        // Only offer copying what is running when something actually is: with nothing enabled the
        // option would be indistinguishable from starting empty.
        int seedable = (int) this.jars.stream()
                .filter(ModJar::enabled)
                .filter(j -> !LoadoutApplier.isProtected(j))
                .count();
        if (seedable > 0) this.sources.add(new Source(Kind.CURRENT, null, seedable));

        this.sources.add(new Source(Kind.EMPTY, null, 0));

        for (LoadoutProfile p : this.existing) {
            if (p.readOnly) this.sources.add(new Source(Kind.PRESET, p, p.enabledMods.size()));
        }
    }

    private Source source() {
        return this.sources.get(this.sourceIndex);
    }

    private void cycleSource() {
        this.sourceIndex = (this.sourceIndex + 1) % this.sources.size();
        this.sourceButton.setMessage(sourceLabel());
        // Naming a pack after the preset it came from is almost always what is wanted, but never at
        // the cost of overwriting something the player typed.
        if (!this.nameEdited) {
            this.nameBox.setValue(suggestName());
            this.nameEdited = false;
        }
        updateCreateButton();
    }

    private Component sourceLabel() {
        Source s = source();
        return switch (s.kind()) {
            case CURRENT -> Component.translatable("worldpack.newpack.from_current", s.modCount());
            case EMPTY -> Component.translatable("worldpack.newpack.from_scratch");
            case PRESET -> Component.translatable("worldpack.newpack.from_preset", s.preset().name);
        };
    }

    /** A free name, based on the preset when one is chosen and on a generic base otherwise. */
    private String suggestName() {
        String base = source().kind() == Kind.PRESET ? source().preset().name : "Pack";
        for (int n = 1; ; n++) {
            String candidate = n == 1 ? base : base + " " + n;
            if (!taken(candidate)) return candidate;
        }
    }

    private boolean taken(String name) {
        return this.existing.stream().anyMatch(p -> p.name.equalsIgnoreCase(name.trim()));
    }

    private void updateCreateButton() {
        String name = this.nameBox.getValue().trim();
        this.createButton.active = !name.isEmpty() && !taken(name);
    }

    private void create() {
        String name = this.nameBox.getValue().trim();
        if (name.isEmpty() || taken(name)) return;

        Source s = source();
        LoadoutProfile pack = switch (s.kind()) {
            case CURRENT -> LoadoutProfile.fromCurrentlyLoaded(name, this.jars);
            // Nothing is added behind the player's back. Protected jars stay on regardless, so an
            // empty pack can never brick the instance.
            case EMPTY -> new LoadoutProfile(name);
            // copyAs drops readOnly, which is the point: this is how a shipped preset becomes a
            // pack the player owns and can edit.
            case PRESET -> s.preset().copyAs(name);
        };
        Storage.saveProfile(WorldPackMod.gameDir(), pack);
        // copyAs copies the pack's own fields; its configs live in a folder keyed by name, so they
        // have to be brought across separately or the new pack starts out owning none of them.
        if (s.kind() == Kind.PRESET) {
            PackConfigs.copyPack(WorldPackMod.gameDir(), s.preset().name, name);
        }
        this.onCreated.accept(pack);
    }


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 24, 0xFFFFFF);
        g.drawString(this.font, Component.translatable("worldpack.newpack.name"),
                this.width / 2 - 100, 58, 0xA0A0A0, false);
        this.nameBox.render(g, mouseX, mouseY, partial);

        String name = this.nameBox.getValue().trim();
        Component hint;
        if (name.isEmpty()) {
            hint = Component.translatable("worldpack.newpack.need_name").withStyle(ChatFormatting.GRAY);
        } else if (taken(name)) {
            hint = Component.translatable("worldpack.newpack.taken").withStyle(ChatFormatting.RED);
        } else {
            hint = switch (source().kind()) {
                case CURRENT -> Component.translatable("worldpack.newpack.seeded")
                        .withStyle(ChatFormatting.GRAY);
                case EMPTY -> Component.translatable("worldpack.newpack.empty_warning")
                        .withStyle(ChatFormatting.YELLOW);
                case PRESET -> presetHint();
            };
        }
        g.drawCenteredString(this.font, hint, this.width / 2, 128, 0xFFFFFF);

    }

    /** A preset's own description if the author wrote one, otherwise what copying it means. */
    private Component presetHint() {
        LoadoutProfile preset = source().preset();
        if (preset.description != null && !preset.description.isBlank()) {
            return Component.literal(preset.description).withStyle(ChatFormatting.GRAY);
        }
        return Component.translatable("worldpack.newpack.preset_hint", preset.enabledMods.size())
                .withStyle(ChatFormatting.GRAY);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.nameBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.nameBox.charTyped(c, mods) || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private enum Kind { CURRENT, EMPTY, PRESET }

    /**
     * @param preset   the preset to copy, for {@link Kind#PRESET} only
     * @param modCount how many mods this source would put in the pack, for the label
     */
    private record Source(Kind kind, LoadoutProfile preset, int modCount) {
    }
}
