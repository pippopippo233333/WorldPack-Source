package com.example.worldpack.client.screen;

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
 * Types or picks a group name.
 *
 * <p>Groups exist at both levels — packs are grouped in the pack list, worlds are grouped inside a
 * pack — so this screen is deliberately ignorant of what it is naming. It takes the current value,
 * the names already in use and a callback.
 *
 * <p>Free text with a <b>Pick</b> button rather than a fixed list: a group has to be creatable by
 * typing a new name, or the first one could never exist, while cycling the existing names is what
 * stops "Magic" and "magic" becoming two groups by typo.
 */
public class GroupEditScreen extends Screen {

    private final Screen parent;
    private final List<String> known;
    private final Consumer<String> onSave;
    private final String initial;

    private EditBox box;

    public GroupEditScreen(Screen parent, Component title, String current, List<String> known,
                           Consumer<String> onSave) {
        super(title);
        this.parent = parent;
        this.initial = current == null ? "" : current;
        this.known = new ArrayList<>(known);
        this.onSave = onSave;
    }

    @Override
    protected void init() {
        this.box = new EditBox(this.font, this.width / 2 - 100, 70, 160, 20, this.box,
                Component.translatable("worldpack.group.name"));
        this.box.setMaxLength(48);
        if (this.box.getValue().isEmpty()) this.box.setValue(this.initial);
        addWidget(this.box);

        addRenderableWidget(Button.builder(Component.translatable("worldpack.group.pick"), b -> pick())
                .bounds(this.width / 2 + 64, 70, 36, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.group.save"), b -> save())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        setInitialFocus(this.box);
    }

    /** Steps through the groups already in use, so an existing one never has to be retyped. */
    private void pick() {
        if (this.known.isEmpty()) return;
        int i = this.known.indexOf(this.box.getValue().trim());
        this.box.setValue(this.known.get((i + 1) % this.known.size()));
    }

    private void save() {
        this.onSave.accept(this.box.getValue().trim());
    }


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 24, 0xFFFFFF);
        g.drawString(this.font, Component.translatable("worldpack.group.name"),
                this.width / 2 - 100, 58, 0xA0A0A0, false);
        this.box.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, Component.translatable("worldpack.group.hint"),
                this.width / 2, 100, 0x808080);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.box.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.box.charTyped(c, mods) || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }
}
