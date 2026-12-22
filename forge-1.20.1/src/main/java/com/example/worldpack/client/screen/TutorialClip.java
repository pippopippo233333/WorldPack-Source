package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.Mth;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A screen recording, played back inside a GUI.
 *
 * <p>Minecraft has no animated image format — the texture pipeline reads PNG and nothing else — so a
 * clip arrives as a <b>grid of frames on one PNG</b> and this blits a single cell at a time. The
 * sheets are built from the source recordings by {@code tools/mksheets.py}, which also writes the
 * {@code .txt} beside each one describing the grid.
 *
 * <p>Frames that are identical to the one before are not stored twice; their time is folded into the
 * frame that stays, as a <b>hold count</b>. A UI recording is still for most of its length, and this
 * is the difference between a 6.8MB tutorial and one several times that. Playback therefore walks a
 * table of durations rather than assuming a fixed frame rate.
 *
 * <p>Everything here fails soft. A missing or malformed sheet leaves {@link #ok()} false and the
 * screen draws its text without a picture — a tutorial is the last thing that should be able to
 * throw on somebody's first launch.
 */
public final class TutorialClip {

    private static final String PATH = "textures/gui/tutorial/";
    private static final Map<String, TutorialClip> CACHE = new HashMap<>();

    private final List<ResourceLocation> sheets = new ArrayList<>();
    private int frameWidth;
    private int frameHeight;
    private int cols;
    private int perSheet;
    private int frames;
    /** Cumulative end time of each frame, so the current one is a binary walk rather than a loop. */
    private int[] endsMs;
    private int totalMs;
    private boolean ok;

    private TutorialClip(String name) {
        try {
            load(name);
            this.ok = this.frames > 0 && !this.sheets.isEmpty();
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not load the tutorial clip '{}': {}", name, e.toString());
            this.ok = false;
        }
    }

    /** Loaded once per session; the screen is opened repeatedly and the sheets do not change. */
    public static TutorialClip of(String name) {
        return CACHE.computeIfAbsent(name, TutorialClip::new);
    }

    private void load(String name) throws Exception {
        ResourceLocation metaLoc = ResourceLocation.fromNamespaceAndPath(WorldPackMod.MODID, PATH + name + ".txt");
        Resource meta = Minecraft.getInstance().getResourceManager().getResourceOrThrow(metaLoc);

        Map<String, String> values = new HashMap<>();
        try (BufferedReader r = meta.openAsReader()) {
            for (String line = r.readLine(); line != null; line = r.readLine()) {
                if (line.isBlank() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq > 0) values.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }

        this.frameWidth = intOf(values, "width");
        this.frameHeight = intOf(values, "height");
        this.cols = intOf(values, "cols");
        this.perSheet = intOf(values, "perSheet");
        this.frames = intOf(values, "frames");
        int slotMs = intOf(values, "slotMs");
        int sheetCount = intOf(values, "sheets");

        for (int i = 0; i < sheetCount; i++) {
            this.sheets.add(ResourceLocation.fromNamespaceAndPath(WorldPackMod.MODID, PATH + name + i + ".png"));
        }

        String[] holds = values.getOrDefault("holds", "").split(",");
        this.endsMs = new int[this.frames];
        int running = 0;
        for (int i = 0; i < this.frames; i++) {
            int hold = i < holds.length ? Integer.parseInt(holds[i].trim()) : 1;
            running += Math.max(1, hold) * slotMs;
            this.endsMs[i] = running;
        }
        this.totalMs = Math.max(1, running);
    }

    private static int intOf(Map<String, String> values, String key) {
        return Integer.parseInt(values.getOrDefault(key, "0"));
    }

    public boolean ok() {
        return this.ok;
    }

    public float aspect() {
        return this.frameHeight == 0 ? 0.5625f : (float) this.frameHeight / this.frameWidth;
    }

    /**
     * Draws the frame this clip is showing at {@code elapsedMs} into its own loop.
     *
     * <p>Driven by wall-clock time rather than a tick counter so playback runs at the speed it was
     * recorded at whatever the frame rate, and does not crawl on a machine that is busy loading.
     */
    public void render(GuiGraphics g, int x, int y, int width, int height, long elapsedMs) {
        if (!this.ok) return;
        int at = (int) (elapsedMs % this.totalMs);

        int frame = 0;
        while (frame < this.frames - 1 && this.endsMs[frame] <= at) frame++;

        int sheet = Mth.clamp(frame / this.perSheet, 0, this.sheets.size() - 1);
        int local = frame - sheet * this.perSheet;
        int u = (local % this.cols) * this.frameWidth;
        int v = (local / this.cols) * this.frameHeight;

        // The sheet's own dimensions, which blit needs to turn pixels into texture coordinates. Its
        // height is the rows this sheet actually holds, and the last sheet is usually a short one.
        int rows = (int) Math.ceil(Math.min(this.perSheet, this.frames - sheet * this.perSheet)
                / (double) this.cols);
        g.blit(this.sheets.get(sheet), x, y, width, height, u, v,
                this.frameWidth, this.frameHeight, this.cols * this.frameWidth, rows * this.frameHeight);
    }
}
