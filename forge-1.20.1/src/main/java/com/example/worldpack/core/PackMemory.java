package com.example.worldpack.core;

/**
 * How much memory a pack's game gets when WorldPack restarts it, from {@link LoadoutProfile#memoryMb}.
 *
 * <p>Three kinds of value: {@link #AUTO} sizes it from how many mods the pack has, {@link #LAUNCHER}
 * keeps whatever the launcher started this game with, and anything above zero is a size the player
 * picked. Auto is 0 so that every pack saved before the setting existed, or never touched since,
 * gets it.
 *
 * <p>Whatever the value, the result is limited to {@link #safeMaxMb()} at the moment of the
 * restart, not only when the button was clicked: a pack set to 8 GB on one computer may be
 * restarted on a laptop with 8 GB in total, and asking for all of it makes the game fail to start
 * or crawl.
 */
public final class PackMemory {
    public static final int AUTO = 0;
    public static final int LAUNCHER = -1;

    /**
     * The system property a WorldPack restart adds, holding the memory the launcher gave the first
     * start. Without it a restart only knows what the game it replaces had, which after a pack set
     * to 8 GB is 8 GB, and every Auto pack after it would have stayed there.
     */
    public static final String LAUNCHER_PROPERTY = "worldpack.launcherMb";

    /** Below this many mods Auto leaves the launcher's setting alone. */
    private static final int AUTO_FROM_MODS = 50;

    private PackMemory() {
    }

    /**
     * What Auto asks for with this many mods, before the computer's limit; 0 when it leaves the
     * launcher's setting alone.
     */
    public static int autoMb(int mods) {
        if (mods < AUTO_FROM_MODS) return 0;
        if (mods < 200) return 4096;
        if (mods < 300) return 6144;
        return 8192;
    }

    /** Three quarters of this computer's memory, in MB; 0 when that cannot be read. */
    public static long safeMaxMb() {
        long physical = RelaunchCommand.physicalMb();
        return physical > 0 ? physical * 3 / 4 : 0;
    }

    /** The {@code -Xmx} this game was started with, in MB; the JVM's own limit when there was none. */
    public static long startedWithMb() {
        long mb = -1;
        for (String arg : java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (arg.startsWith("-Xmx")) mb = RelaunchCommand.megabytes(arg.substring(4));
        }
        return mb > 0 ? mb : Runtime.getRuntime().maxMemory() / (1024 * 1024);
    }

    /**
     * The memory the launcher gives the game, in MB: what Auto never goes below and what Launcher
     * goes back to. Read from {@link #LAUNCHER_PROPERTY} after a WorldPack restart, and from this
     * game's own start otherwise, since then the launcher started it.
     */
    public static long launcherMb() {
        String carried = System.getProperty(LAUNCHER_PROPERTY);
        if (carried != null) {
            try {
                long mb = Long.parseLong(carried.trim());
                if (mb > 0) return mb;
            } catch (NumberFormatException ignored) {
                // Not ours to trust; fall through to this game's own start.
            }
        }
        return startedWithMb();
    }

    /**
     * The {@code -Xmx} for a restart into this pack, in MB, or 0 to keep the launcher's.
     *
     * <p>Auto never goes below what the launcher gives: a launcher already set to more than Auto's
     * size keeps its own. Launcher goes back to the launcher's size, even when the game being
     * replaced was given another. A size the player picked is used as it is. What WorldPack picks,
     * Auto's size and the player's, is lowered to the computer's limit if it is over it.
     */
    public static int forRestart(LoadoutProfile pack) {
        return forRestart(pack.memoryMb, pack.enabledMods.size());
    }

    /** The same, for a setting not saved yet: what the settings screen shows while it is edited. */
    public static int forRestart(int setting, int mods) {
        long ceiling = safeMaxMb();
        long launcher = launcherMb();
        long wanted;
        // Only what WorldPack picks is limited. The launcher's size is the player's own choice in
        // the launcher, and it already starts the game with it.
        if (setting == AUTO) {
            long auto = autoMb(mods);
            if (ceiling > 0 && auto > ceiling) auto = ceiling;
            wanted = Math.max(auto, launcher);
        } else if (setting < 0) {
            wanted = launcher;
        } else {
            wanted = ceiling > 0 && setting > ceiling ? ceiling : setting;
        }
        // Below this the game does not get to the title screen; a ceiling that low means the
        // computer cannot run it with any setting, and the launcher's is the best guess left.
        return wanted >= 1024 ? (int) wanted : 0;
    }
}
