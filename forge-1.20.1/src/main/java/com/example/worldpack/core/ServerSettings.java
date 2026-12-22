package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Who may drive WorldPack on a server, and how a switch treats the players on it.
 *
 * <p><b>Why this is a file of our own and not a {@code ModConfigSpec}.</b> Every one of these has to
 * be changeable from inside the game — that was the requirement from the start — and a
 * {@code ModConfigSpec} is built to be read at startup and edited on disk, not rewritten by a
 * command while the server runs. Fighting it would mean poking at NightConfig's internals and hoping
 * the reload lands. A small JSON file written the same way every other WorldPack file is written is
 * simply the honest shape for something the mod itself edits.
 *
 * <p>It also keeps a server-only concern out of {@code WPConfig}, which is a {@code CLIENT} spec a
 * dedicated server never loads at all.
 */
public final class ServerSettings {

    public static final String FILE = "server-settings.json";

    /** Who is allowed to reach WorldPack from inside the game. The console is never restricted. */
    public enum Access {
        /**
         * No in-game access at all. The safest setting and the only one where a stolen operator
         * account cannot change which mods the server runs.
         */
        CONSOLE_ONLY,
        /** Anyone with the vanilla permission level — the same bar as {@code /stop} or {@code /op}. */
        OPERATORS,
        /**
         * Only the names in {@link #allowlist}, <em>even if they are operators</em>. For a server
         * with several admins where pack switching is one person's job.
         */
        ALLOWLIST;

        public static Access parse(String text, Access fallback) {
            if (text == null) return fallback;
            for (Access a : values()) {
                if (a.name().equalsIgnoreCase(text.trim().replace('-', '_'))) return a;
            }
            return fallback;
        }

        /** Lower case with spaces, for messages: {@code console_only} reads like a stack trace. */
        public String label() {
            return name().toLowerCase(Locale.ROOT).replace('_', ' ');
        }
    }

    public Access access = Access.OPERATORS;

    /** Player names, only consulted when {@link #access} is {@link Access#ALLOWLIST}. */
    public List<String> allowlist = new ArrayList<>();

    /**
     * Mod ids this server must never park, whatever a pack says.
     *
     * <p>The server's answer to the client's {@code protectedMods} config. A server needs it more
     * than a client does: the jar keeping it reachable at all - a permissions mod, a proxy bridge,
     * an anti-cheat - is exactly the one a pack built on a client would not have listed.
     */
    public List<String> protectedMods = new ArrayList<>();

    /**
     * Seconds between announcing a switch and kicking everyone.
     *
     * <p>Not cosmetic. The world is saved either way, so nothing is lost at zero — but a player
     * mid-fight or deep in a cave who is dropped without warning has still lost something the log
     * will not show.
     */
    public int switchCountdownSeconds = 30;

    /**
     * Whether {@code /worldpack switch} stops the server itself once the plan is written.
     *
     * <p>On for the ordinary case, where a panel or {@code start.sh} brings the server straight back
     * with the new pack. Turn it off on a bare server with nothing watching it, where stopping means
     * staying stopped until somebody presses Start.
     */
    public boolean stopServerOnSwitch = true;

    /**
     * How long to wait for a switch-initiated shutdown to finish before ending the process.
     *
     * <p>A pack switch is a restart, and every part of it depends on the process actually ending. A
     * shutdown that wedges - inside {@code ServerLevel.close()}, or because some mod left a
     * non-daemon thread running - does not make the switch slow, it strands the machine: the panel
     * still reads "running", nothing restarts it, and the operator has to kill it by hand.
     *
     * <p>So after this many seconds WorldPack logs every thread still alive and halts. Generous by
     * default, because a slow save on a big world is normal and looks identical right up until it
     * is not. Only ever armed when WorldPack stopped the server itself; an ordinary {@code /stop} is
     * never touched.
     *
     * <p>{@code 0} turns it off, and then a wedged shutdown stays wedged.
     */
    public int forceExitAfterSeconds = 180;

    /**
     * The least time between this server starting and a switch stopping it again.
     *
     * <p>Panels treat a process that exits on its own as a crash - correctly, since they did not ask
     * for it - and every one of them has crash-loop protection. Pterodactyl aborts the automatic
     * restart when the previous exit was under 60 seconds ago:
     *
     * <pre>
     * [Pterodactyl Daemon]: ---------- Detected server process in a crashed state! ----------
     * [Pterodactyl Daemon]: Exit code: 0
     * [Pterodactyl Daemon]: Aborting automatic restart, last crash occurred less than 60 seconds ago
     * </pre>
     *
     * <p>So two switches close together do not give you two restarts. They give you one restart and
     * then a server that stays <b>offline</b> until somebody presses Start - which is a far worse
     * outcome than waiting, and it arrives looking like a crash rather than like a rule.
     *
     * <p>90 by default, comfortably over the 60 that trips it, with room for a slow boot. Measured
     * from JVM start rather than from the last switch, because that is the earliest moment this
     * process can know about and it makes the guard hold across restarts without storing anything.
     *
     * <p>{@code 0} turns it off. Do that only on a supervisor with no crash-loop protection at all -
     * a bare {@code start.sh} loop, say.
     */
    public int switchCooldownSeconds = 90;

    /**
     * Whether a jar that appears in {@code mods/} on its own is disabled before it can load.
     *
     * <p>The case is an operator stopping the server, dropping a jar in and starting it again.
     * WorldPack is not part of that, so nothing used to notice - and it is exactly how a client-only
     * jar reaches a dedicated server, where it is a crash at boot naming a mod nobody chose to
     * install there.
     *
     * <p>On by default because the failure it prevents is a server that will not start, and the
     * inconvenience it causes is one {@code /worldpack adopt} and one restart. Nothing is deleted
     * either way: the jar is renamed to {@code .jar.disabled}, the same reversible thing a pack
     * switch does.
     *
     * <p>Turn it off for a server whose mods are managed entirely by something else - a panel's
     * installer, a git checkout, an image build - where every start legitimately brings new jars and
     * the notice would be noise.
     *
     * <p>Read by the agent, not by this class: the premain has no JSON parser, so the value is
     * written into {@code known-jars.txt} for it. Which means a change here takes effect at the
     * <em>start after next</em> - the running server has to write the ledger before the next
     * premain can read it.
     */
    public boolean parkNewJars = true;

    // ------------------------------------------------------------------ storage

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static Path file(Path gameDir) {
        return Storage.configDir(gameDir).resolve(FILE);
    }

    /**
     * Reads the settings, falling back to defaults for anything missing or unreadable.
     *
     * <p>Never returns null and never throws. A broken settings file must not stop a server from
     * starting — the worst it should cost is a line in the log and the default access rule, which is
     * the restrictive one anyway.
     */
    public static ServerSettings load(Path gameDir) {
        Path f = file(gameDir);
        if (!Files.isRegularFile(f)) return new ServerSettings();
        try (BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            ServerSettings s = GSON.fromJson(r, ServerSettings.class);
            if (s == null) return new ServerSettings();
            // Gson writes whatever was in the file straight onto the fields, including nulls for
            // keys somebody deleted by hand. Repair rather than reject: a settings file is easy to
            // half-edit and the mod should not care.
            if (s.access == null) s.access = Access.OPERATORS;
            if (s.allowlist == null) s.allowlist = new ArrayList<>();
            if (s.protectedMods == null) s.protectedMods = new ArrayList<>();
            if (s.switchCountdownSeconds < 0) s.switchCountdownSeconds = 0;
            return s;
        } catch (IOException | JsonSyntaxException e) {
            WorldPackMod.LOGGER.error("Could not read {} - using defaults. ({})", f, e.toString());
            return new ServerSettings();
        }
    }

    /**
     * Writes through a temp file and an atomic move, like every other WorldPack file.
     *
     * <p>This one decides who may change which mods the server runs, so a half-written copy is not
     * a cosmetic problem. A truncated file that failed to parse would fall back to defaults —
     * {@code OPERATORS} — silently widening access on a server that had deliberately narrowed it.
     *
     * @return false when nothing was written, so a command can say so instead of claiming success
     */
    public boolean save(Path gameDir) {
        Path f = file(gameDir);
        Path tmp = f.resolveSibling(FILE + ".tmp");
        try {
            Files.createDirectories(f.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(this, w);
            }
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not save {}", f, e);
            return false;
        }
    }

    // ------------------------------------------------------------------- access

    /**
     * Whether a player may use WorldPack in game.
     *
     * <p>Takes the operator answer as a parameter rather than working it out, because deciding it
     * needs a {@code CommandSourceStack} and this class is in {@code core}, which owns no Minecraft
     * types beyond the few common ones.
     *
     * @param name     the player's name, as the allowlist stores it
     * @param isOp     whether the server already considers them an operator
     */
    public boolean mayUse(String name, boolean isOp) {
        return switch (access) {
            case CONSOLE_ONLY -> false;
            case OPERATORS -> isOp;
            // Deliberately not "op OR listed". The point of this mode is that being an operator is
            // not enough, which is the only thing it offers over OPERATORS.
            case ALLOWLIST -> allowlist.stream().anyMatch(n -> n.equalsIgnoreCase(name));
        };
    }

    /** @return true when the name was not already there */
    public boolean allow(String name) {
        if (allowlist.stream().anyMatch(n -> n.equalsIgnoreCase(name))) return false;
        allowlist.add(name);
        return true;
    }

    /** @return true when a name was actually removed */
    public boolean deny(String name) {
        return allowlist.removeIf(n -> n.equalsIgnoreCase(name));
    }
}
