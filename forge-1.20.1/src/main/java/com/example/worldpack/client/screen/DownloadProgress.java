package com.example.worldpack.client.screen;

import com.example.worldpack.core.ModInstall;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * What a running install or update is doing, for a screen to draw while it waits.
 *
 * <p>Written by the worker thread through {@link ModInstall#WATCH}, read by the render thread every
 * frame, so every field is volatile and nothing here is ever more than a number or a name. A screen
 * that used to say "Updating 12 mods..." until the last one finished now says which one, which file
 * and how far it has got.
 */
final class DownloadProgress implements ModInstall.Watcher {

    private volatile String label = "";
    private volatile int index;
    private volatile int total;
    private volatile String file = "";
    private volatile long got;
    private volatile long size;
    private volatile boolean active;

    /** Starting one item of a batch: the mod's name, and where it sits in the batch. */
    void item(String label, int index, int total) {
        this.label = label == null ? "" : label;
        this.index = index;
        this.total = total;
        this.file = "";
        this.got = 0;
        this.size = 0;
        this.active = true;
    }

    void finish() {
        this.active = false;
    }

    boolean active() {
        return this.active;
    }

    @Override
    public void file(String name) {
        this.file = name == null ? "" : name;
        this.got = 0;
        this.size = 0;
    }

    @Override
    public void at(long got, long size) {
        this.got = got;
        this.size = size;
    }

    /** "3 of 12: Sodium - sodium-0.6.jar, 1.2 / 3.4 MB", as much of it as is known. */
    Component line() {
        StringBuilder text = new StringBuilder();
        if (this.total > 1) text.append(this.index).append(" of ").append(this.total).append(": ");
        text.append(this.label);
        if (!this.file.isEmpty()) {
            text.append(" - ").append(this.file);
            if (this.got > 0) {
                text.append(", ").append(mb(this.got));
                if (this.size > 0) text.append(" / ").append(mb(this.size));
                text.append(" MB");
            }
        }
        return Component.literal(text.toString()).withStyle(ChatFormatting.GRAY);
    }

    /** A bar for the whole batch, the current file counting as the part of it that has arrived. */
    void drawBar(GuiGraphics g, int x, int y, int width) {
        int total = Math.max(1, this.total);
        double file = this.size > 0 ? Math.min(1.0, (double) this.got / this.size) : 0;
        double done = Math.max(0, Math.min(1.0, (this.index - 1 + file) / total));
        g.fill(x, y, x + width, y + 3, 0xFF303030);
        g.fill(x, y, x + (int) Math.round(width * done), y + 3, 0xFF55C855);
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0));
    }
}
