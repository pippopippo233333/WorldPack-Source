package com.example.worldpack.server;

import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModpackUpdate;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Side;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.WorldRecord;
import com.example.worldpack.server.ui.ServerTasks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A server pack updated to a newer build of its modpack: the one sequence the operator menu and
 * {@code /worldpack modpack update} both run.
 *
 * <p>One place, so the menu and the console cannot come to different answers about the same pack.
 * Each caller only turns the {@link Outcome} into its own kind of output - a screen, or lines in a
 * console. Every rule is {@link ModpackUpdate}'s; this adds the server's side of it: where its
 * worlds are, the install lock's progress line, and the update waiting on a second "yes".
 *
 * <p>Blocking. Callers run it off the server thread, holding {@link ServerTasks#startInstall}.
 */
public final class ModpackUpdates {

    private ModpackUpdates() {
    }

    /**
     * Downloaded updates waiting on a confirmation, by pack name.
     *
     * <p>Kept so the confirmation applies exactly what the operator was warned about, rather than
     * asking Modrinth again and possibly getting a build that drops different mods. Replaced by the
     * pack's next update, forgotten once applied.
     */
    private static final Map<String, ModpackUpdate.Prepared> WAITING = new ConcurrentHashMap<>();

    /**
     * How it went.
     *
     * @param problem  why nothing was applied, for a person; null otherwise
     * @param check    what Modrinth said, when that is the whole answer (up to date, or no build)
     * @param risky    downloaded, not applied: it drops mods these worlds have loaded, so it waits
     *                 for a confirmation
     * @param prepared what was applied, when {@code applied} is set
     * @param applied  set when the pack was rewritten
     */
    public record Outcome(String problem, ModpackUpdate.Check check, ModpackUpdate.Prepared risky,
                          ModpackUpdate.Prepared prepared, ModpackUpdate.Applied applied) {

        static Outcome failed(String why) {
            return new Outcome(why, null, null, null, null);
        }

        /** What a person is told once it worked, in order; the second list is the warnings. */
        public List<List<String>> report(String pack) {
            List<String> info = new ArrayList<>();
            List<String> warn = new ArrayList<>();
            if (applied == null || prepared == null) return List.of(info, warn);
            info.add("Updated '" + pack + "' to " + prepared.release().number() + " - "
                    + prepared.fetched() + " downloaded, " + prepared.already()
                    + " already here. Switch to it to use it; nothing running has changed.");
            if (prepared.note() != null) warn.add(prepared.note());
            if (!applied.added().isEmpty()) info.add("Added: " + String.join(", ", applied.added()));
            if (!applied.removed().isEmpty()) {
                info.add("Removed: " + String.join(", ", applied.removed()));
            }
            if (!applied.clientOnly().isEmpty()) {
                warn.add(applied.clientOnly().size() + " client-only mod(s) switched off: "
                        + String.join(", ", applied.clientOnly()) + ".");
            }
            return List.of(info, warn);
        }
    }

    /**
     * Checks, downloads and - unless it would cost a world saved content and {@code anyway} is
     * false - applies.
     *
     * @param anyway the operator has seen which worlds would lose content and is going ahead
     */
    public static Outcome run(Path gameDir, String packName, boolean anyway,
                              PackTransfer.Platform now) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return Outcome.failed("There is no pack called '" + packName + "'.");
        if (pack.readOnly) {
            return Outcome.failed("'" + packName + "' is a preset; copy it to change it.");
        }
        if (ModpackUpdate.slugOf(pack) == null) {
            return Outcome.failed("'" + packName + "' was not installed from a Modrinth modpack, "
                    + "so there is nothing to update it from.");
        }

        ModpackUpdate.Prepared ready = anyway ? WAITING.remove(packName) : null;
        if (ready == null || ready.archive() == null || !Files.isRegularFile(ready.archive())) {
            WAITING.remove(packName);
            ServerTasks.stage("asking Modrinth");
            ModpackUpdate.Check check = ModpackUpdate.check(pack, now.loader(), now.minecraft());
            if (!check.ok() || check.upToDate()) {
                return new Outcome(check.ok() ? null : check.problem(), check, null, null, null);
            }
            ServerTasks.stage("downloading the modpack file");
            ready = ModpackUpdate.prepare(gameDir, pack, check, Side.SERVER, now,
                    worldsOf(gameDir, packName), (release, got, size) -> { },
                    ServerTasks::progress);
            if (!ready.ok()) return Outcome.failed(ready.problem());
            if (!ready.atRisk().isEmpty() && !anyway) {
                WAITING.put(packName, ready);
                return new Outcome(null, null, ready, null, null);
            }
        }

        ServerTasks.stage("unpacking the new build");
        ModpackUpdate.Applied applied = ModpackUpdate.apply(gameDir, pack, ready, Side.SERVER);
        if (!applied.ok()) return Outcome.failed(applied.problem());
        return new Outcome(null, null, null, ready, applied);
    }

    /** The pack's worlds on this server, by folder name, with their records. */
    private static Map<String, WorldRecord> worldsOf(Path gameDir, String packName) {
        Map<String, WorldRecord> worlds = new LinkedHashMap<>();
        for (String world : ServerWorlds.worldsOf(gameDir, packName)) {
            worlds.put(world, Storage.loadWorldRecord(gameDir, world));
        }
        return worlds;
    }

    private static LoadoutProfile find(Path gameDir, String name) {
        for (LoadoutProfile profile : Storage.loadProfiles(gameDir)) {
            if (profile.name.equals(name)) return profile;
        }
        return null;
    }
}
