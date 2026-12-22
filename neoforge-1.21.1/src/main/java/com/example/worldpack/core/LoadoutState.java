package com.example.worldpack.core;

import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.loader.PlanRunner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * What happened to the mod set on the way into this launch, read once at startup.
 *
 * <p>There are three possible histories, and telling them apart is what keeps the mod honest about
 * whether the jars on disk match the mods actually running:
 *
 * <ol>
 *   <li><b>Nothing pending.</b> The normal case.</li>
 *   <li><b>{@code applied.txt} present.</b> The helper process did the renames after the last quit,
 *       so this launch loaded exactly what was asked for. A world may be waiting to be opened.</li>
 *   <li><b>{@code pending-plan.txt} still present.</b> The helper never ran — it could not be
 *       spawned, or was killed. The mod applies the plan itself now, but Forge has already scanned
 *       {@code mods/}, so <b>the jars on disk are ahead of what is loaded</b> and one more restart
 *       is needed. {@link #restartPending} exists so the UI never pretends otherwise.</li>
 * </ol>
 */
public final class LoadoutState {
    /** The profile switched to on the way into this launch, or empty. */
    public String appliedProfile = "";
    /**
     * The pack that was put back because the last launch did not start, or empty.
     *
     * <p>Non-empty means two things at once and the UI has to say both: the jars on disk are the
     * old ones again, and <b>this</b> launch is still running the set that failed, because Forge
     * scanned before WorldPack could act. One more restart lands on the pack named here.
     */
    public String rolledBackTo = "";
    /** A world to open automatically once the main menu appears. Consumed on first use. */
    public String pendingWorld = "";
    /**
     * A server to reconnect to once the main menu appears. Consumed on first use.
     *
     * <p>Never set at the same time as {@link #pendingWorld}: a fix is for a save or for a server,
     * and the plan that produced it named exactly one of them.
     */
    public String pendingServer = "";
    /** Renames that did not work. Non-empty means the loaded mods are NOT what was asked for. */
    public final List<String> failures = new ArrayList<>();
    /**
     * True when the jars on disk have been changed but this launch is still running the old set.
     * Playing a world now would run it with the wrong mods, so the UI must ask for a restart.
     */
    public boolean restartPending;
    /** The server the late-applied switch was for, carried by the restart. Empty when none. */
    public String restartServer = "";
    /** The world the late-applied switch was for, carried by the restart. Empty when none. */
    public String restartWorld = "";
    /**
     * Why the game did not start itself again, or empty when it did.
     *
     * <p>A failed relaunch is otherwise completely silent - the switch worked, the plan is gone, and
     * the player is left looking at a closed game. Written by the helper, which is the only thing
     * still running at the point where it can be observed.
     */
    public String relaunchError = "";

    public static LoadoutState read(Path gameDir) {
        LoadoutState state = new LoadoutState();

        Path applied = PendingPlan.dir(gameDir).resolve(PendingPlan.APPLIED_FILE);
        if (Files.isRegularFile(applied)) {
            try {
                for (String line : Files.readAllLines(applied, StandardCharsets.UTF_8)) {
                    int tab = line.indexOf('\t');
                    if (tab < 0) continue;
                    String key = line.substring(0, tab);
                    String value = line.substring(tab + 1);
                    switch (key) {
                        case "profile" -> state.appliedProfile = value;
                        case "world" -> state.pendingWorld = value;
                        case "server" -> state.pendingServer = value;
                        case "failed" -> state.failures.add(value);
                        default -> { }
                    }
                }
            } catch (IOException ignored) {
            }
            // Consumed: this is a one-shot hand-off, and leaving it would re-open the same world
            // on every launch from now on.
            PendingPlan.delete(gameDir, PendingPlan.APPLIED_FILE);
        }

        Path relaunchFailed = PendingPlan.dir(gameDir).resolve(PlanRunner.RELAUNCH_FAILED_FILE);
        if (Files.isRegularFile(relaunchFailed)) {
            try {
                state.relaunchError = Files.readString(relaunchFailed, StandardCharsets.UTF_8).trim();
            } catch (IOException ignored) {
            }
            // One-shot as well: it describes the last switch, not this launch.
            PendingPlan.delete(gameDir, PlanRunner.RELAUNCH_FAILED_FILE);
        }
        return state;
    }

    public String takePendingWorld() {
        String w = pendingWorld;
        pendingWorld = "";
        return w;
    }

    /** The server the last fix was for, once. Consumed so a launch cannot rejoin twice. */
    public String takePendingServer() {
        String s = pendingServer;
        pendingServer = "";
        return s;
    }
}
