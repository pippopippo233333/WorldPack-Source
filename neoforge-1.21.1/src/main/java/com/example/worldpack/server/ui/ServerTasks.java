package com.example.worldpack.server.ui;

import com.example.worldpack.net.WorldPackNet;
import com.example.worldpack.server.PackSwitcher;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;

/**
 * What this server is busy with, as one line every open menu can show.
 *
 * <h2>Why it exists</h2>
 *
 * <p>Installing a modpack takes minutes, and the menu used to say "working on it" once and then
 * nothing until the end. An operator who looked away, or opened another screen, had no way to tell
 * whether it was still going - and the obvious thing to do then is click Install again, which
 * started a second download of the same three hundred jars into the same folder. Now the line is
 * on every screen, refreshed while it changes, and a second install is refused while one runs.
 *
 * <p>Plain state behind one lock. Written by the install's own thread, read by the server thread.
 */
public final class ServerTasks {

    private static final Object LOCK = new Object();

    private static String installing = "";
    private static String stage = "";
    private static int done;
    private static int total;

    /** Server-thread only. */
    private static String lastSent = "";
    private static int ticks;

    private ServerTasks() {
    }

    /** Claims the one install slot. False when an install is already running. */
    public static boolean startInstall(String what) {
        synchronized (LOCK) {
            if (!installing.isEmpty()) return false;
            installing = what == null || what.isBlank() ? "a modpack" : what;
            stage = "starting";
            done = 0;
            total = 0;
            return true;
        }
    }

    /** A step with no count, such as fetching the modpack file itself. */
    public static void stage(String what) {
        synchronized (LOCK) {
            stage = what;
            done = 0;
            total = 0;
        }
    }

    public static void progress(int nowDone, int ofTotal) {
        synchronized (LOCK) {
            stage = "";
            done = nowDone;
            total = ofTotal;
        }
    }

    public static void finishInstall() {
        synchronized (LOCK) {
            installing = "";
            stage = "";
            done = 0;
            total = 0;
        }
    }

    /** The install running now, or empty. */
    public static String installing() {
        synchronized (LOCK) {
            return installing;
        }
    }

    /** Everything worth saying, or empty when the server is idle. */
    public static String status() {
        List<String> parts = new ArrayList<>();
        synchronized (LOCK) {
            if (!installing.isEmpty()) {
                if (total > 0) {
                    parts.add("Installing '" + installing + "': " + done + " / " + total
                            + " files (" + (done * 100 / total) + "%)");
                } else {
                    parts.add("Installing '" + installing + "': " + stage);
                }
            }
        }
        if (PackSwitcher.inProgress()) {
            parts.add("A pack switch is under way; the server will restart.");
        }
        return String.join("   |   ", parts);
    }

    /**
     * Pushes the line to every open menu when it has changed. Twice a second at most, and only
     * to players holding the real screen: the chest has nowhere to put it.
     */
    public static void tick(MinecraftServer server) {
        if (server == null || ++ticks < 10) return;
        ticks = 0;
        String now = status();
        if (now.equals(lastSent)) return;
        lastSent = now;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (WorldPackNet.hasUi(player) && WorldPackNet.hasMenuOpen(player)) {
                WorldPackNet.sendScreen(player, UiModel.Screen.status(now));
            }
        }
    }
}
