package com.example.worldpack.client.screen;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

/**
 * What WorldPack is, in six pages, three of them moving.
 *
 * <p>This mod is unusually hard to explain in a screenshot and unusually easy to show: "each world
 * has its own mods" reads like "instances", which everybody already has, and the difference only
 * lands once somebody watches a pack switch happen. So the pages that can be a recording are one,
 * and the pages that are a fact — that jars are renamed rather than deleted, that a world remembers
 * what it was built with — are text.
 *
 * <p>Opens by itself once, on the first launch that ever reaches the pack list, and never again.
 * Nobody clicks a question mark unprompted, and a tutorial nobody sees is not a tutorial.
 */
public class TutorialScreen extends Screen {

    /** Native size of a recording, and the shape everything else is laid out around. */
    private static final int CLIP_WIDTH = 426;

    /** Where the page's content starts, just under the title. */
    private static final int CONTENT_TOP = 28;
    /**
     * How much of the bottom belongs to the furniture: the button row at {@code height - 28} and
     * the page counter at {@code height - 40}. Content stops above both.
     */
    private static final int CONTENT_BOTTOM = 44;
    private static final int LINE_HEIGHT = 10;
    private static final int CLIP_GAP = 8;
    private static final int MIN_CLIP_HEIGHT = 40;

    private record Page(String key, String clip) {
    }

    private static final List<Page> PAGES = List.of(
            new Page("what", null),
            new Page("switch", "hero"),
            new Page("saved", null),
            new Page("export", "export"),
            new Page("import", "import"),
            new Page("safety", null));

    private final Screen parent;
    private int page;
    /** When the current page's clip started, so each one plays from its beginning. */
    private long shownAt = System.currentTimeMillis();

    private Button prev;
    private Button next;

    public TutorialScreen(Screen parent) {
        super(Component.translatable("worldpack.tutorial.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.prev = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.tutorial.prev"), b -> turn(-1))
                .bounds(this.width / 2 - 154, this.height - 28, 100, 20).build());

        this.next = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.tutorial.next"), b -> turn(1))
                .bounds(this.width / 2 - 50, this.height - 28, 100, 20).build());

        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(this.width / 2 + 54, this.height - 28, 100, 20).build());

        updateButtons();
    }

    private void turn(int by) {
        this.page = Mth.clamp(this.page + by, 0, PAGES.size() - 1);
        // Restarted rather than continued: a clip is an explanation of the page it sits on, and
        // arriving halfway through one explains nothing.
        this.shownAt = System.currentTimeMillis();
        updateButtons();
    }

    private void updateButtons() {
        this.prev.active = this.page > 0;
        this.next.active = this.page < PAGES.size() - 1;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        Page current = PAGES.get(this.page);

        g.drawCenteredString(this.font, Component.translatable(
                "worldpack.tutorial." + current.key() + ".title"), this.width / 2, 12, 0xFFFFFF);

        // The text is measured before anything is drawn, because it is the part that must not be
        // sacrificed: a page whose words are cut off explains nothing, while the same page with a
        // smaller recording still does. So the text takes what it needs and the clip takes the
        // rest - the reverse of asking the clip how much it would like.
        List<FormattedCharSequence> lines = wrapped(current.key());
        int bottom = this.height - CONTENT_BOTTOM;

        int y = CONTENT_TOP;
        TutorialClip clip = current.clip() == null ? null : TutorialClip.of(current.clip());
        if (clip != null && clip.ok()) {
            int room = bottom - CONTENT_TOP - lines.size() * LINE_HEIGHT - CLIP_GAP;
            // Below this a recording of a GUI is a smear rather than an explanation, so the page
            // drops it and keeps the words. Only reachable on a very short window or a large GUI
            // scale, which is exactly when the words are all that will fit.
            if (room >= MIN_CLIP_HEIGHT) {
                // Scaled to fit rather than drawn at native size: the GUI is 480 units wide at
                // scale 4 and 960 at scale 2, so a fixed 426 either fills the screen or floats.
                int w = Math.min(CLIP_WIDTH, this.width - 60);
                int h = Math.round(w * clip.aspect());
                if (h > room) {
                    h = room;
                    w = Math.round(h / clip.aspect());
                }
                int x = (this.width - w) / 2;
                // A border, because the recordings are of this same GUI and without one the frame
                // blends into the screen around it and reads as a rendering fault.
                g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF000000);
                clip.render(g, x, y, w, h, System.currentTimeMillis() - this.shownAt);
                y += h + CLIP_GAP;
            }
        }

        for (FormattedCharSequence line : lines) {
            g.drawCenteredString(this.font, line, this.width / 2, y, 0xC0C0C0);
            y += LINE_HEIGHT;
        }

        g.drawCenteredString(this.font, Component.literal((this.page + 1) + " / " + PAGES.size())
                .withStyle(ChatFormatting.DARK_GRAY), this.width / 2, this.height - 40, 0xFFFFFF);
    }

    /**
     * The page's body, as however many numbered lines the language file defines for it.
     *
     * <p>Numbered keys rather than one string with newlines in it: a translator working in a longer
     * language needs to be able to move where the breaks fall, and a single blob would wrap wherever
     * the font happened to run out.
     */
    private List<FormattedCharSequence> wrapped(String key) {
        List<FormattedCharSequence> out = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            String line = "worldpack.tutorial." + key + ".line" + i;
            Component text = Component.translatable(line);
            // An undefined key renders as the key itself, which is how a missing line would end up
            // on screen as "worldpack.tutorial.what.line5".
            if (text.getString().equals(line)) break;
            out.addAll(this.font.split(text, Math.min(this.width - 40, 400)));
        }
        return out;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        // 262 and 263 are the arrow keys; paging with them is what anyone tries first.
        if (key == 262) {
            turn(1);
            return true;
        }
        if (key == 263) {
            turn(-1);
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }
}
