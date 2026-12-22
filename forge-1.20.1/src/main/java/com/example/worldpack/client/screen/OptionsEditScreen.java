package com.example.worldpack.client.screen;

import com.example.worldpack.client.OptionsBridge;
import com.example.worldpack.core.WorldOptionsSnapshot;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Edits a {@link WorldOptionsSnapshot} value by value.
 *
 * <p>Until this existed there was exactly one way to give a pack or a world video settings: set the
 * game up the way you wanted it and press <b>Capture current settings</b>. That is still the fastest
 * route and it is still here — but it is a copy, and a copy is a poor way to change one number. To
 * lower a pack's render distance by two you had to leave, open the video menu, change the live
 * settings, come back, capture, and then put your own settings back. Worse, capture is all or
 * nothing: it takes every field at once, so a pack that only ever wanted to pin the framerate limit
 * ended up owning ten other settings it had no opinion about.
 *
 * <p>So each field is separately editable and separately <b>ownable</b>. "Not set" is a real state
 * here, not the absence of one: it is the {@code null} that {@link OptionsBridge#apply} leaves
 * alone, and it is what stops a pack quietly taking charge of a setting the player never gave it.
 * That is the whole reason the fields are boxed, and this screen is the first thing that lets a
 * player see the distinction rather than only be subject to it.
 *
 * <p>Deliberately not a copy of Minecraft's video menu. The values here are edited while the pack
 * they belong to may not even be loaded, so there are no sliders bound to live options and no
 * previews — just the numbers, their ranges, and what each one means.
 */
public class OptionsEditScreen extends Screen {

    private enum Kind {
        INT, DECIMAL, BOOLEAN, CHOICE
    }

    /**
     * One editable setting: how to read it, how to write it, and what it will accept.
     *
     * @param min     lowest sensible value; typed input is clamped rather than refused, because a
     *                player who types 64 for render distance means "as far as it goes"
     * @param choices for {@link Kind#CHOICE}, the values in the order clicking cycles them
     */
    private record Field(String key, Kind kind, double min, double max, List<String> choices,
                         Function<WorldOptionsSnapshot, Object> get,
                         BiConsumer<WorldOptionsSnapshot, Object> set) {

        Component label() {
            return Component.translatable("worldpack.videoopt." + this.key);
        }
    }

    /**
     * The fields, in the order the video menu roughly presents them.
     *
     * <p>Ranges match vanilla's own {@code Options}: render distance stops at 32 because that is
     * where the slider stops, not because a bigger number would fail to save. Values outside a range
     * would be written happily and then clamped by the game on load, which looks like the setting
     * being ignored.
     */
    private static final List<Field> FIELDS = List.of(
            new Field("renderDistance", Kind.INT, 2, 32, List.of(),
                    s -> s.renderDistance, (s, v) -> s.renderDistance = (Integer) v),
            new Field("simulationDistance", Kind.INT, 5, 32, List.of(),
                    s -> s.simulationDistance, (s, v) -> s.simulationDistance = (Integer) v),
            new Field("fov", Kind.INT, 30, 110, List.of(),
                    s -> s.fov, (s, v) -> s.fov = (Integer) v),
            // 0 is "auto", which is why the range starts there rather than at 1.
            new Field("guiScale", Kind.INT, 0, 4, List.of(),
                    s -> s.guiScale, (s, v) -> s.guiScale = (Integer) v),
            // 260 is vanilla's "unlimited" position on the slider.
            new Field("framerateLimit", Kind.INT, 10, 260, List.of(),
                    s -> s.framerateLimit, (s, v) -> s.framerateLimit = (Integer) v),
            new Field("biomeBlendRadius", Kind.INT, 0, 7, List.of(),
                    s -> s.biomeBlendRadius, (s, v) -> s.biomeBlendRadius = (Integer) v),
            new Field("entityDistanceScaling", Kind.DECIMAL, 0.5, 5.0, List.of(),
                    s -> s.entityDistanceScaling, (s, v) -> s.entityDistanceScaling = (Double) v),
            new Field("gamma", Kind.DECIMAL, 0.0, 1.0, List.of(),
                    s -> s.gamma, (s, v) -> s.gamma = (Double) v),
            new Field("ambientOcclusion", Kind.BOOLEAN, 0, 0, List.of(),
                    s -> s.ambientOcclusion, (s, v) -> s.ambientOcclusion = (Boolean) v),
            new Field("graphicsMode", Kind.CHOICE, 0, 0, List.of("FAST", "FANCY", "FABULOUS"),
                    s -> s.graphicsMode, (s, v) -> s.graphicsMode = (String) v),
            new Field("cloudStatus", Kind.CHOICE, 0, 0, List.of("OFF", "FAST", "FANCY"),
                    s -> s.cloudStatus, (s, v) -> s.cloudStatus = (String) v));

    private final Screen parent;
    /** Handed {@code null} when nothing is set any more, which is what "does not manage" means. */
    private final Consumer<WorldOptionsSnapshot> onSave;
    /** Edited in place; the caller's copy is only replaced on Save, so Cancel really cancels. */
    private final WorldOptionsSnapshot working;

    private FieldList list;
    private EditBox valueBox;
    private Button applyButton;
    private Button clearButton;

    /**
     * @param current what the pack or world has now, or null when it manages nothing
     * @param onSave  called with the edited snapshot, or null when every field ended up unset
     */
    public OptionsEditScreen(Screen parent, Component title, WorldOptionsSnapshot current,
                             Consumer<WorldOptionsSnapshot> onSave) {
        super(title);
        this.parent = parent;
        this.onSave = onSave;
        this.working = current == null ? new WorldOptionsSnapshot() : current.copy();
    }

    @Override
    protected void init() {
        this.list = new FieldList(this.minecraft);
        addWidget(this.list);

        this.valueBox = new EditBox(this.font, this.width / 2 - 154, this.height - 76, 130, 20,
                this.valueBox, Component.translatable("worldpack.config.value"));
        this.valueBox.setMaxLength(16);
        addWidget(this.valueBox);

        this.applyButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.config.apply"), b -> applyTyped())
                .bounds(this.width / 2 - 20, this.height - 76, 60, 20).build());

        this.clearButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.videoopt.unset"), b -> unsetSelected())
                .bounds(this.width / 2 + 44, this.height - 76, 110, 20).build());

        // Capture is kept, not replaced. Setting eleven fields by hand to match what you are
        // already looking at would be a silly way to spend a minute.
        addRenderableWidget(Button.builder(Component.translatable("worldpack.settings.capture"),
                        b -> captureAll())
                .bounds(this.width / 2 - 154, this.height - 52, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.videoopt.clear_all"),
                        b -> clearAll())
                .bounds(this.width / 2 + 4, this.height - 52, 150, 20).build());

        addRenderableWidget(Button.builder(Component.translatable("worldpack.group.save"), b -> save())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        updateEditor();
    }

    private Field selected() {
        FieldList.Entry row = this.list == null ? null : this.list.getSelected();
        return row == null ? null : row.field;
    }

    /** Only a number needs a text box; a boolean or a choice is edited by clicking its row. */
    private void updateEditor() {
        // Guarded because the list is built before the widgets below it, and an ObjectSelectionList
        // is free to settle its selection while it is being constructed.
        if (this.valueBox == null || this.applyButton == null || this.clearButton == null) return;
        Field field = selected();
        boolean typed = field != null && (field.kind() == Kind.INT || field.kind() == Kind.DECIMAL);
        this.valueBox.setVisible(typed);
        this.applyButton.visible = typed;
        this.applyButton.active = typed;
        this.clearButton.active = field != null && field.get().apply(this.working) != null;
        if (typed) this.valueBox.setValue(display(field));
    }

    private String display(Field field) {
        Object value = field.get().apply(this.working);
        if (value == null) return "";
        if (field.kind() == Kind.DECIMAL) {
            return String.format(Locale.ROOT, "%.2f", (Double) value);
        }
        return String.valueOf(value);
    }

    private void applyTyped() {
        Field field = selected();
        if (field == null) return;
        String text = this.valueBox.getValue().trim().replace(',', '.');
        try {
            double parsed = Double.parseDouble(text);
            // Clamped, not refused. A player typing 64 into render distance is asking for the most
            // the game will give them, and an error message would be a pedantic way to say 32.
            double clamped = Math.max(field.min(), Math.min(field.max(), parsed));
            field.set().accept(this.working, field.kind() == Kind.INT
                    ? (Object) Integer.valueOf((int) Math.round(clamped))
                    : (Object) Double.valueOf(clamped));
        } catch (NumberFormatException e) {
            // Nothing typed, or nothing numeric. Leaving the value alone is the honest response;
            // writing a zero because a field was blank is how a pack ends up pinning fov to 0.
            return;
        }
        updateEditor();
    }

    /**
     * Clicking a row: cycles a boolean or a choice, and picks up an unset numeric field.
     *
     * <p>An unset number takes the live value rather than a minimum, because the thing a player
     * wants when they start managing a setting is almost always "what I have now, then adjust".
     */
    private void activate(Field field) {
        Object value = field.get().apply(this.working);
        switch (field.kind()) {
            case BOOLEAN -> field.set().accept(this.working,
                    value == null ? Boolean.TRUE : Boolean.valueOf(!((Boolean) value)));
            case CHOICE -> {
                List<String> choices = field.choices();
                int i = value == null ? -1 : choices.indexOf(String.valueOf(value));
                field.set().accept(this.working, choices.get((i + 1) % choices.size()));
            }
            default -> {
                if (value == null) {
                    WorldOptionsSnapshot live = OptionsBridge.capture(this.minecraft.options);
                    field.set().accept(this.working, field.get().apply(live));
                }
            }
        }
        updateEditor();
    }

    private void unsetSelected() {
        Field field = selected();
        if (field == null) return;
        field.set().accept(this.working, null);
        updateEditor();
    }

    private void captureAll() {
        WorldOptionsSnapshot live = OptionsBridge.capture(this.minecraft.options);
        for (Field field : FIELDS) field.set().accept(this.working, field.get().apply(live));
        updateEditor();
    }

    private void clearAll() {
        for (Field field : FIELDS) field.set().accept(this.working, null);
        updateEditor();
    }

    /** Nothing set at all is handed back as null: that is how "manages no settings" is stored. */
    private void save() {
        this.onSave.accept(this.working.isEmpty() ? null : this.working);
    }


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // 1.20.1 does not draw the background in Screen.render, so it is drawn here and super
        // goes last. On 1.21.1 it is the other way round.
        renderDirtBackground(g);
        this.list.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        this.valueBox.render(g, mouseX, mouseY, partial);

        Field field = selected();
        Component hint;
        if (field == null) {
            hint = Component.translatable("worldpack.videoopt.pick");
        } else if (field.kind() == Kind.BOOLEAN || field.kind() == Kind.CHOICE) {
            hint = Component.translatable("worldpack.videoopt.click_cycle");
        } else {
            hint = Component.translatable("worldpack.videoopt.range",
                    number(field, field.min()), number(field, field.max()));
        }
        g.drawCenteredString(this.font, hint.copy().withStyle(ChatFormatting.GRAY),
                this.width / 2, this.height - 90, 0xFFFFFF);
        super.render(g, mouseX, mouseY, partial);
    }

    private String number(Field field, double value) {
        return field.kind() == Kind.INT
                ? String.valueOf((int) value)
                : String.format(Locale.ROOT, "%.1f", value);
    }

    @Override
    public void tick() {
        this.valueBox.tick();
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.valueBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.valueBox.charTyped(c, mods) || super.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private class FieldList extends ObjectSelectionList<FieldList.Entry> {

        FieldList(Minecraft mc) {
            super(mc, OptionsEditScreen.this.width, OptionsEditScreen.this.height, 32,
                    OptionsEditScreen.this.height - 96, 22);
            for (Field field : FIELDS) addEntry(new Entry(field));
        }

        @Override
        public int getRowWidth() {
            return 300;
        }

        @Override
        public void setSelected(Entry entry) {
            super.setSelected(entry);
            OptionsEditScreen.this.updateEditor();
        }

        @Override
        protected int getScrollbarPosition() {
            return super.getScrollbarPosition() + 20;
        }

        class Entry extends ObjectSelectionList.Entry<Entry> {

            final Field field;

            Entry(Field field) {
                this.field = field;
            }

            @Override
            public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                               int mouseX, int mouseY, boolean hovered, float partial) {
                var font = FieldList.this.minecraft.font;
                Object value = this.field.get().apply(OptionsEditScreen.this.working);
                boolean set = value != null;

                g.drawString(font, this.field.label(), left + 4, top + 6,
                        set ? 0xFFFFFF : 0x808080, false);

                // A field nobody has set says so in as many words. "Not set" and "set to the same
                // thing the game happens to be using" look identical otherwise, and they behave
                // completely differently the moment the player changes their global settings.
                Component shown = set
                        ? Component.literal(OptionsEditScreen.this.display(this.field))
                                .withStyle(ChatFormatting.GREEN)
                        : Component.translatable("worldpack.videoopt.not_set")
                                .withStyle(ChatFormatting.DARK_GRAY);
                g.drawString(font, shown, left + rowWidth - 4 - font.width(shown), top + 6,
                        0xFFFFFF, false);
            }

            @Override
            public boolean mouseClicked(double mouseX, double mouseY, int button) {
                FieldList.this.setSelected(this);
                OptionsEditScreen.this.activate(this.field);
                return true;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", this.field.label());
            }
        }
    }
}
