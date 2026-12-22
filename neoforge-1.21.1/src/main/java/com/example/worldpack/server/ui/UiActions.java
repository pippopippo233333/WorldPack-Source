package com.example.worldpack.server.ui;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModInstall;
import com.example.worldpack.core.ModpackFit;
import com.example.worldpack.core.ModpackUpdate;
import com.example.worldpack.core.Modpack;
import com.example.worldpack.core.ModUpdate;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.ServerSettings;
import com.example.worldpack.core.Side;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.ConfigDocument;
import com.example.worldpack.core.TomlDocument;
import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.core.PackConfigs;
import com.example.worldpack.server.PackSwitcher;
import com.example.worldpack.server.menu.Menus;
import com.example.worldpack.server.ServerWorlds;
import com.example.worldpack.server.ui.UiModel.Kind;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;
import java.io.IOException;
import java.util.List;
import java.util.ArrayList;

/**
 * Everything a click in the operator menu can do, in one place, for both UIs.
 *
 * <h2>The renderer is never trusted</h2>
 *
 * <p>This matters more here than it did when there was only a chest. A chest click is a vanilla
 * packet the server itself framed, so the worst a client could send was a slot number. A client with
 * WorldPack sends <b>our</b> payload, which means it can name any pack, any jar and any verb it
 * likes, in any order, on any screen — including ones it was never shown.
 *
 * <p>So nothing on the screen is evidence of anything:
 *
 * <ul>
 *   <li><b>Permission is checked here</b>, on every action, not only when the menu was opened. An
 *       operator's access can be revoked while their menu is still on screen.</li>
 *   <li><b>Every rule is re-applied.</b> A protected jar cannot be switched off and a preset cannot
 *       be edited because <em>this</em> checks, not because the row was drawn as unclickable. Those
 *       greyed-out rows are a courtesy to the human, not a control.</li>
 *   <li><b>Everything is re-read from disk</b> before it is acted on. The pack that was clicked may
 *       have been deleted from the console in the meantime.</li>
 * </ul>
 *
 * <p>The reward for putting it here rather than in each renderer is that there is exactly one answer
 * to "may this player do this", and it is the same answer the commands get.
 */
public final class UiActions {

    private UiActions() {
    }

    /**
     * The one rule about who may use any of this.
     *
     * <p>Shared with {@code WorldPackCommands} through {@link ServerSettings#mayUse} rather than
     * reimplemented. A menu that decided for itself who counts as an operator would be a second
     * answer to a question that must only ever have one.
     */
    public static boolean mayUse(ServerPlayer player) {
        return ServerSettings.load(WorldPackMod.gameDir())
                .mayUse(player.getGameProfile().getName(), player.hasPermissions(2));
    }

    /**
     * Carries out one click and says what to show next.
     *
     * @param secondary the right click, or whatever the renderer offers as the second action
     * @param text      what was typed, when the row asked for a name; empty otherwise
     * @return the screen to show next, or {@code null} to close the menu
     */
    public static Screen act(ServerPlayer viewer, Kind kind, String context, String key,
                             boolean secondary, String text) {
        if (!mayUse(viewer)) {
            // Not an error the client caused, necessarily - access can be taken away while a menu
            // is open. Either way the answer is the same and it is decided here.
            say(viewer, "You are not allowed to use WorldPack on this server.", ChatFormatting.RED);
            return null;
        }
        Path gameDir = WorldPackMod.gameDir();
        return switch (kind) {
            case PACKS -> packs(viewer, gameDir, context, key, secondary, text);
            case MODS -> mods(viewer, gameDir, context, key, secondary, text);
            case WORLDS -> worlds(viewer, gameDir, context, key, secondary, text);
            case CONFIRM_SWITCH -> confirmSwitch(viewer, gameDir, context, key);
            case CONFIRM_DELETE -> confirmDelete(viewer, gameDir, context, key);
            case CONFIRM_DELETE_WORLD -> confirmDeleteWorld(viewer, gameDir, context, key);
            case CONFIGS -> configs(viewer, gameDir, context, key, secondary);
            case BROWSE -> browse(viewer, gameDir, context, key, secondary, text);
            case CONFIRM_INSTALL -> confirmInstall(viewer, gameDir, context, key);
            case BROWSE_VERSIONS -> browseVersions(viewer, gameDir, context, key);
            case UPDATES -> updates(viewer, gameDir, context, key, secondary);
            case MOD_VERSIONS -> modVersions(viewer, gameDir, context, key);
            case MODPACKS -> modpacks(viewer, gameDir, context, key, secondary, text);
            case MODPACK_VERSIONS -> modpackVersions(viewer, gameDir, context, key);
            case CONFIG_EDIT -> configEdit(viewer, gameDir, context, key, text);
            case PROPERTIES -> properties(viewer, gameDir, context, key, secondary, text);
            case CLEANUP -> UiBuilder.BACK.equals(key) ? UiBuilder.packs(gameDir)
                    : key.isEmpty() ? UiBuilder.cleanup(gameDir)
                    : UiBuilder.REMOVED.equals(key) ? UiBuilder.removed(gameDir)
                    : UiBuilder.confirmCleanup(gameDir, UiBuilder.ALL.equals(key) ? "" : key);
            case REMOVED -> removed(viewer, gameDir, key);
            case CONFIRM_CLEANUP -> confirmCleanup(viewer, gameDir, context, key);
            // Never a screen anybody clicked on; a client that says so gets the home screen.
            case STATUS -> home(gameDir);
        };
    }

    /** The screen a menu opens on. */
    public static Screen home(Path gameDir) {
        return UiBuilder.packs(gameDir);
    }

    // ------------------------------------------------------------------- packs

    private static Screen packs(ServerPlayer viewer, Path gameDir, String context, String key,
                                boolean secondary, String text) {
        // Opening a group, or going back up out of one. Handled before anything else, because the
        // key of a group row is not the name of a pack and find() would answer null for it.
        if (key.startsWith(UiBuilder.GROUP_PREFIX)) {
            return UiBuilder.packs(gameDir, key.substring(UiBuilder.GROUP_PREFIX.length()));
        }
        switch (key) {
            case UiBuilder.CLOSE -> {
                return null;
            }
            case UiBuilder.STATUS -> {
                return UiBuilder.packs(gameDir, context);
            }
            case UiBuilder.PENDING -> {
                String pending = PackSwitcher.cancelPending(gameDir);
                say(viewer, "Cancelled the pending switch"
                        + (pending == null ? "." : " to " + pending + "."),
                        ChatFormatting.GREEN);
                return UiBuilder.packs(gameDir);
            }
            case UiBuilder.MODPACKS -> {
                String open = UiBuilder.browseContext(0, "", "", "");
                searchModpacks(viewer, open);
                return UiBuilder.searching(open, "Asking Modrinth...");
            }
            case UiBuilder.CLEANUP -> {
                return UiBuilder.cleanup(gameDir);
            }
            case UiBuilder.NEW -> {
                return createPack(viewer, gameDir, text);
            }
            default -> {
            }
        }

        LoadoutProfile pack = UiBuilder.find(gameDir, key);
        if (pack == null) return gone(viewer, gameDir);
        if (secondary) return UiBuilder.mods(gameDir, pack.name);

        // A pack with no world, or one that is already live, has no switch to offer. The row was
        // drawn that way too, but the row is not what decides it.
        String blocked = ServerWorlds.blockSwitch(gameDir, pack);
        if (blocked != null) {
            say(viewer, blocked, ChatFormatting.RED);
            return UiBuilder.worlds(gameDir, pack.name);
        }
        // Mods and world both, so a pack whose world was just changed can still be switched to -
        // that switch is the only thing that boots into the new world.
        if (ServerWorlds.isLive(gameDir, pack, ModFolderScanner.scan(gameDir))) {
            say(viewer, "'" + pack.name + "' is already what the server is running, on world '"
                    + pack.serverWorld + "'.", ChatFormatting.YELLOW);
            return UiBuilder.packs(gameDir);
        }
        return UiBuilder.confirmSwitch(gameDir, pack.name, viewer.server.getPlayerCount());
    }

    /**
     * Makes a pack out of whatever is in {@code mods/} right now.
     *
     * <p>The same checks {@code /worldpack create} makes, in the same order. Two entry points to one
     * behaviour; never two behaviours.
     */
    private static Screen createPack(ServerPlayer viewer, Path gameDir, String name) {
        String clean = Storage.sanitise(name);
        if (clean.isEmpty()) {
            say(viewer, "That name cannot be used for a file.", ChatFormatting.RED);
            return UiBuilder.packs(gameDir);
        }
        if (Storage.nameInUse(gameDir, clean)) {
            say(viewer, "A pack called '" + clean + "' already exists.", ChatFormatting.RED);
            return UiBuilder.packs(gameDir);
        }
        LoadoutProfile pack = LoadoutProfile.fromCurrentlyLoaded(clean,
                ModFolderScanner.scan(gameDir));
        Storage.saveProfile(gameDir, pack);
        say(viewer, "Created '" + clean + "' from the " + pack.enabledMods.size()
                + " mod(s) this server is running.", ChatFormatting.GREEN);

        // A pack with no world cannot be switched to, so what happened about the world is said in
        // the same breath as "it exists". Finding it out later, from a refusal, is worse.
        String took = ServerWorlds.adoptLiveWorld(gameDir, pack);
        say(viewer, took.isEmpty() ? "It has no world yet - give it one before switching to it."
                : "It plays the world '" + took + "'.", ChatFormatting.GRAY);

        // Straight into its mod list: the reason to make a pack is almost always to change it.
        return UiBuilder.mods(gameDir, clean);
    }

    // -------------------------------------------------------------------- mods

    private static Screen mods(ServerPlayer viewer, Path gameDir, String context, String key,
                               boolean secondary, String text) {
        LoadoutProfile pack = UiBuilder.find(gameDir, context);
        if (pack == null) return gone(viewer, gameDir);

        switch (key) {
            case UiBuilder.BACK -> {
                // To the group this pack is in rather than to the top level, so that going into a
                // pack and straight back out again leaves the list where it was found.
                return UiBuilder.packs(gameDir, pack.groupPath());
            }
            case UiBuilder.STATUS -> {
                return UiBuilder.mods(gameDir, pack.name);
            }
            case UiBuilder.WORLD -> {
                return UiBuilder.worlds(gameDir, pack.name);
            }
            case UiBuilder.COPY -> {
                return copyPack(viewer, gameDir, pack, text);
            }
            case UiBuilder.RENAME -> {
                return renamePack(viewer, gameDir, pack, text);
            }
            case UiBuilder.DELETE -> {
                // No preset() guard, matching confirmDelete. The guard was left here when it was
                // taken off the confirmation, which meant the row was drawn for a preset, said
                // "Delete this preset", and answered "copy it to edit" - a button that refuses the
                // thing it offers is worse than no button.
                return UiBuilder.confirmDelete(gameDir, pack.name);
            }
            case UiBuilder.CONFIGS -> {
                return UiBuilder.configs(gameDir, worldDir(viewer), pack.name);
            }
            case UiBuilder.PROPERTIES -> {
                return UiBuilder.properties(gameDir, pack.name);
            }
            case UiBuilder.UPDATES -> {
                if (preset(viewer, pack)) return UiBuilder.mods(gameDir, pack.name);
                survey(viewer, pack.name);
                return UiBuilder.searching(UiBuilder.updateContext("", pack.name),
                        "Asking Modrinth...");
            }
            case UiBuilder.GET_MODS -> {
                if (preset(viewer, pack)) return UiBuilder.mods(gameDir, pack.name);
                String open = UiBuilder.browseContext(0, "", "", pack.name);
                search(viewer, open);
                return UiBuilder.searching(open, "Asking Modrinth...");
            }
            case UiBuilder.DESCRIBE -> {
                if (preset(viewer, pack)) return UiBuilder.mods(gameDir, pack.name);
                // "none" clears it, the same word that clears a group. Free text needs some word
                // for nothing, and one word for both is one thing to learn.
                String clean = "none".equalsIgnoreCase(text.trim()) ? "" : text.trim();
                pack.description = clean.length() > 120 ? clean.substring(0, 120) : clean;
                Storage.saveProfile(gameDir, pack);
                say(viewer, pack.description.isEmpty()
                                ? "Description cleared for '" + pack.name + "'."
                                : "'" + pack.name + "': " + pack.description,
                        ChatFormatting.GREEN);
                return UiBuilder.mods(gameDir, pack.name);
            }
            case UiBuilder.GROUP -> {
                if (preset(viewer, pack)) return UiBuilder.mods(gameDir, pack.name);
                pack.group = "none".equalsIgnoreCase(text.trim()) ? "" : text.trim();
                Storage.saveProfile(gameDir, pack);
                say(viewer, pack.group.isEmpty()
                                ? "'" + pack.name + "' is no longer in a group."
                                : "'" + pack.name + "' is in " + pack.groupPath() + ".",
                        ChatFormatting.GREEN);
                return UiBuilder.mods(gameDir, pack.name);
            }
            default -> {
            }
        }

        if (preset(viewer, pack)) return UiBuilder.mods(gameDir, pack.name);

        ModJar jar = ModFolderScanner.scan(gameDir).stream()
                .filter(j -> j.fileName().equals(key)).findFirst().orElse(null);
        if (jar == null) {
            say(viewer, "That jar is no longer in mods/.", ChatFormatting.RED);
            return UiBuilder.mods(gameDir, pack.name);
        }
        // The guard that stops somebody parking a library nothing "claims" and losing, say, Kotlin
        // support with no idea why. Checked here and not only when the row was drawn.
        if (LoadoutApplier.isProtected(jar)) {
            say(viewer, "'" + jar.label() + "' is always on and cannot be turned off.",
                    ChatFormatting.RED);
            return UiBuilder.mods(gameDir, pack.name);
        }

        // Right click pins, left click toggles. Two decisions about one jar and one row to
        // make them on; the rarer one gets the rarer button, and the row says so.
        if (secondary) {
            if (jar.modIds().isEmpty()) {
                say(viewer, "'" + jar.fileName() + "' declares no mod id, so there is nothing for "
                        + "a pack to pin it for.", ChatFormatting.RED);
                return UiBuilder.mods(gameDir, pack.name);
            }
            boolean pinning = !pack.pinned(jar);
            if (pinning) pack.pin(jar);
            else pack.unpin(jar);
            Storage.saveProfile(gameDir, pack);
            say(viewer, pinning
                            ? "'" + pack.name + "' now uses " + jar.enabledFileName() + " for "
                                    + String.join(", ", jar.modIds()) + "."
                            : "'" + pack.name + "' is back to the newest installed jar for "
                                    + String.join(", ", jar.modIds()) + ".",
                    ChatFormatting.GREEN);
            return UiBuilder.mods(gameDir, pack.name);
        }

        pack.set(jar, !pack.wants(jar));
        Storage.saveProfile(gameDir, pack);
        return UiBuilder.mods(gameDir, pack.name);
    }

    /** Removes one shown file, or all of them. What is unneeded is worked out again first. */
    private static Screen confirmCleanup(ServerPlayer viewer, Path gameDir, String file, String key) {
        boolean keep = UiBuilder.KEEP.equals(key);
        if (keep || UiBuilder.CONFIRM.equals(key)) {
            com.example.worldpack.core.ServerCleanup.Result result =
                    com.example.worldpack.core.ServerCleanup.remove(gameDir, file.isEmpty() ? null : file, keep);
            if (result.problem() != null) say(viewer, result.problem(), ChatFormatting.RED);
            say(viewer, result.said(keep), ChatFormatting.GREEN);
        }
        return UiBuilder.cleanup(gameDir);
    }

    private static Screen removed(ServerPlayer viewer, Path gameDir, String key) {
        if (UiBuilder.BACK.equals(key)) return UiBuilder.cleanup(gameDir);
        List<com.example.worldpack.core.RemovedJars.Kept> chosen = com.example.worldpack.core.RemovedJars.list(gameDir)
                .stream().filter(k -> k.name().equals(key)).toList();
        if (!chosen.isEmpty()) {
            String problem = com.example.worldpack.core.RemovedJars.putBack(chosen);
            say(viewer, problem == null ? "Put back " + key + ", switched off." : problem,
                    problem == null ? ChatFormatting.GREEN : ChatFormatting.RED);
        }
        return UiBuilder.removed(gameDir);
    }

    /** One click on a server setting: the next value, a typed one, or (right click) not set. */
    private static Screen properties(ServerPlayer viewer, Path gameDir, String packName, String key,
                                     boolean secondary, String text) {
        LoadoutProfile pack = UiBuilder.find(gameDir, packName);
        if (pack == null) return gone(viewer, gameDir);
        if (UiBuilder.BACK.equals(key)) return UiBuilder.mods(gameDir, pack.name);
        if (UiBuilder.STATUS.equals(key)) return UiBuilder.properties(gameDir, pack.name);
        if (UiBuilder.LOADER.equals(key)) {
            if (text != null && !text.isBlank()) {
                String problem = com.example.worldpack.core.ServerLoaders.set(gameDir, pack, text);
                if (problem != null) say(viewer, problem, ChatFormatting.RED);
            }
            return UiBuilder.properties(gameDir, pack.name);
        }
        // Only a key from the list: nothing off the wire becomes a key in server.properties.
        if (!com.example.worldpack.core.ServerProperties.PACK_KEYS.contains(key)) {
            return UiBuilder.properties(gameDir, pack.name);
        }
        String current = pack.serverProperties == null ? null : pack.serverProperties.get(key);
        String value;
        if (secondary) value = null;
        else if (com.example.worldpack.core.ServerProperties.choices(key).isEmpty()) {
            if (text == null || text.isBlank()) return UiBuilder.properties(gameDir, pack.name);
            value = text.trim();
        } else value = com.example.worldpack.core.PackProperties.next(key, current);
        String problem = com.example.worldpack.core.PackProperties.set(gameDir, pack, key, value);
        if (problem != null) say(viewer, problem, ChatFormatting.RED);
        return UiBuilder.properties(gameDir, pack.name);
    }

    /**
     * Takes a config file into a pack, or hands it back.
     *
     * <p>One key for both, decided by which list the file is in right now, because the row the
     * player clicked already said which of the two it was going to do.
     */
    private static Screen configs(ServerPlayer viewer, Path gameDir, String packName, String key,
                                  boolean secondary) {
        Path worldDir = worldDir(viewer);
        LoadoutProfile pack = UiBuilder.find(gameDir, packName);
        if (pack == null) return UiBuilder.packs(gameDir);
        if (UiBuilder.BACK.equals(key)) return UiBuilder.mods(gameDir, pack.name);

        // The world's own settings first, and before the preset check: they belong to the save, so
        // a read-only pack has nothing to say about them.
        if (key.startsWith(UiBuilder.WORLD_PREFIX)) {
            Screen inside = UiBuilder.configEdit(gameDir, worldDir,
                    UiBuilder.updateContext(key, pack.name));
            if (inside != null) return inside;
            say(viewer, "This world no longer has that file.", ChatFormatting.RED);
            return UiBuilder.configs(gameDir, worldDir, pack.name);
        }
        if (preset(viewer, pack)) return UiBuilder.configs(gameDir, worldDir, pack.name);

        // Right click on a file this pack owns: look inside it instead of handing it back. Left
        // click keeps meaning what it always meant, so nobody loses ownership by exploring.
        if (secondary && PackConfigs.managed(gameDir, pack.name).contains(key)) {
            Screen inside = UiBuilder.configEdit(gameDir, worldDir,
                    UiBuilder.updateContext(key, pack.name));
            if (inside != null) return inside;
        }

        if (PackConfigs.managed(gameDir, pack.name).contains(key)) {
            PackConfigs.release(gameDir, pack.name, key);
            say(viewer, "'" + pack.name + "' no longer owns " + key
                    + ". The original comes back on the next switch.", ChatFormatting.GREEN);
            return UiBuilder.configs(gameDir, worldDir, pack.name);
        }

        if (!PackConfigs.adoptable(gameDir, pack.name, key)) {
            say(viewer, "'" + key + "' is no longer there to give to a pack.", ChatFormatting.RED);
            return UiBuilder.configs(gameDir, worldDir, pack.name);
        }
        if (!PackConfigs.adopt(gameDir, pack.name, key)) {
            say(viewer, "Could not copy '" + key + "'. The server log says why.",
                    ChatFormatting.RED);
            return UiBuilder.configs(gameDir, worldDir, pack.name);
        }
        say(viewer, "'" + pack.name + "' now owns " + key
                + ". Its copy is what a switch to this pack puts in place.", ChatFormatting.GREEN);
        // Right click on a shared file: taken and opened in one go.
        if (secondary) {
            Screen inside = UiBuilder.configEdit(gameDir, worldDir,
                    UiBuilder.updateContext(key, pack.name));
            if (inside != null) return inside;
        }
        return UiBuilder.configs(gameDir, worldDir, pack.name);
    }

    private static Screen copyPack(ServerPlayer viewer, Path gameDir, LoadoutProfile pack,
                                   String name) {
        String clean = Storage.sanitise(name);
        if (clean.isEmpty() || Storage.nameInUse(gameDir, clean)) {
            say(viewer, clean.isEmpty() ? "That name cannot be used for a file."
                    : "A pack called '" + clean + "' already exists.", ChatFormatting.RED);
            return UiBuilder.mods(gameDir, pack.name);
        }
        // copyAs clears readOnly, which is what makes this the way to edit a preset. It also does
        // not copy the world: a copy is a new pack, and two packs on one world folder is the
        // accident that binding exists to prevent.
        Storage.saveProfile(gameDir, pack.copyAs(clean));
        say(viewer, "Copied '" + pack.name + "' to '" + clean + "'. It has no world yet.",
                ChatFormatting.GREEN);
        return UiBuilder.mods(gameDir, clean);
    }

    private static Screen renamePack(ServerPlayer viewer, Path gameDir, LoadoutProfile pack,
                                     String name) {
        if (preset(viewer, pack)) return UiBuilder.mods(gameDir, pack.name);
        String clean = Storage.sanitise(name);
        if (clean.isEmpty() || Storage.nameInUse(gameDir, clean)) {
            say(viewer, clean.isEmpty() ? "That name cannot be used for a file."
                    : "A pack called '" + clean + "' already exists.", ChatFormatting.RED);
            return UiBuilder.mods(gameDir, pack.name);
        }
        if (!Storage.renamePack(gameDir, pack, clean)) {
            say(viewer, "Could not rename '" + pack.name + "'.", ChatFormatting.RED);
            return UiBuilder.mods(gameDir, pack.name);
        }
        say(viewer, "Renamed to '" + clean + "'.", ChatFormatting.GREEN);
        return UiBuilder.mods(gameDir, clean);
    }

    // ------------------------------------------------------------------ worlds

    private static Screen worlds(ServerPlayer viewer, Path gameDir, String context, String key,
                                 boolean secondary, String text) {
        LoadoutProfile pack = UiBuilder.find(gameDir, context);
        if (pack == null) return gone(viewer, gameDir);

        switch (key) {
            case UiBuilder.BACK -> {
                return UiBuilder.mods(gameDir, pack.name);
            }
            case UiBuilder.STATUS -> {
                return UiBuilder.worlds(gameDir, pack.name);
            }
            case UiBuilder.NEW -> {
                if (preset(viewer, pack)) return UiBuilder.worlds(gameDir, pack.name);
                String problem = ServerWorlds.createWorld(gameDir, pack, text.trim());
                say(viewer, problem == null
                        ? "'" + pack.name + "' now plays a new world called '" + text.trim()
                          + "'. It is generated on the next switch."
                        : problem, problem == null ? ChatFormatting.GREEN : ChatFormatting.RED);
                return UiBuilder.worlds(gameDir, pack.name);
            }
            default -> {
            }
        }

        if (preset(viewer, pack)) return UiBuilder.worlds(gameDir, pack.name);

        String owner = ServerWorlds.ownerOf(gameDir, key);
        boolean taken = !owner.isBlank() && !owner.equals(pack.name);

        // Right click on a world that is not somebody else's is the delete gesture. It opens a
        // confirmation rather than doing anything - and ServerWorlds refuses the live world even if
        // this screen somehow offered it, which is the check that actually matters.
        if (secondary && !taken) {
            Screen confirm = UiBuilder.confirmDeleteWorld(gameDir, pack.name, key);
            return confirm == null ? gone(viewer, gameDir) : confirm;
        }

        if (taken && !secondary) {
            // The warning, then the same click again as the confirming gesture. Not a security
            // boundary - an operator can always send the confirming form - but the point of it is
            // that a person reads what a world has loaded before deciding, and that is worth having
            // even though nothing enforces it.
            say(viewer, "'" + key + "' belongs to the pack '" + owner + "'. A world is built out of "
                    + "the mods it was made with - confirm to take it anyway.", ChatFormatting.YELLOW);
            return UiBuilder.worlds(gameDir, pack.name);
        }

        String problem = ServerWorlds.use(gameDir, pack, key, true);
        if (problem != null) {
            say(viewer, problem, ChatFormatting.RED);
            return UiBuilder.worlds(gameDir, pack.name);
        }
        say(viewer, "'" + pack.name + "' now plays '" + key + "'.", ChatFormatting.GREEN);
        // "On the next switch" is advice nobody can follow when this pack is the loaded one, which
        // is the usual case - an operator makes a world for the pack they are already playing. Name
        // the gesture that boots into it, the same way /worldpack world ... use names the command.
        if (LoadoutApplier.matchesDisk(pack, ModFolderScanner.scan(gameDir))) {
            say(viewer, "This pack is loaded now - go back and click it to restart into '"
                    + key + "'.", ChatFormatting.YELLOW);
        } else {
            say(viewer, "It loads on the next switch to this pack.", ChatFormatting.GRAY);
        }
        return UiBuilder.worlds(gameDir, pack.name);
    }

    // ---------------------------------------------------------------- confirms

    private static Screen confirmSwitch(ServerPlayer viewer, Path gameDir, String context,
                                        String key) {
        if (!UiBuilder.CONFIRM.equals(key)) return UiBuilder.packs(gameDir);

        LoadoutProfile pack = UiBuilder.find(gameDir, context);
        if (pack == null) return gone(viewer, gameDir);

        String blocked = ServerWorlds.blockSwitch(gameDir, pack);
        if (blocked != null) {
            say(viewer, blocked, ChatFormatting.RED);
            return UiBuilder.worlds(gameDir, pack.name);
        }

        // Straight into the call the command uses. The countdown, the save, the kick and the halt
        // live in PackSwitcher and this must never grow a second copy of any of them.
        PackSwitcher.begin(viewer.server, gameDir, pack, ServerSettings.load(gameDir),
                viewer::sendSystemMessage);
        return null;
    }

    /**
     * Deleting a world, for real this time.
     *
     * <p>The key is the world's name - see {@code UiBuilder.confirmDeleteWorld} for why it travels
     * there. It is a claim from a client either way, so it goes to {@code ServerWorlds.deleteWorld}
     * which validates the name, refuses anything that is not a world folder directly inside the
     * server directory, and refuses the live world outright.
     */
    private static Screen confirmDeleteWorld(ServerPlayer viewer, Path gameDir, String context,
                                             String key) {
        LoadoutProfile pack = UiBuilder.find(gameDir, context);
        if (pack == null) return gone(viewer, gameDir);
        if (UiBuilder.CANCEL.equals(key)) return UiBuilder.worlds(gameDir, pack.name);
        if (preset(viewer, pack)) return UiBuilder.worlds(gameDir, pack.name);

        String problem = ServerWorlds.deleteWorld(gameDir, key, true);
        say(viewer, problem == null ? "Deleted the world '" + key + "'." : problem,
                problem == null ? ChatFormatting.GREEN : ChatFormatting.RED);
        return UiBuilder.worlds(gameDir, pack.name);
    }

    private static Screen confirmDelete(ServerPlayer viewer, Path gameDir, String context,
                                        String key) {
        LoadoutProfile pack = UiBuilder.find(gameDir, context);
        if (pack == null) return gone(viewer, gameDir);
        if (!UiBuilder.CONFIRM.equals(key)) return UiBuilder.mods(gameDir, pack.name);

        // No preset() guard here, and that is the point of this method rather than an oversight:
        // deleting a preset is allowed where editing one is not. Storage keeps the two apart
        // because deleteProfile refuses a read-only pack outright, so the dispatch has to happen
        // somewhere and this is the only place that knows the player asked for it.
        if (pack.readOnly) Storage.deletePreset(gameDir, pack);
        else Storage.deleteProfile(gameDir, pack);
        say(viewer, "Deleted '" + pack.name + "'."
                        + (pack.readOnly ? " A modpack update can put it back." : "")
                        + " No jars changed and no world was touched.",
                ChatFormatting.GREEN);
        return UiBuilder.packs(gameDir);
    }

    // -------------------------------------------------------------------- bits

    /**
     * The folder this server's world lives in, or null when there is not one yet.
     *
     * <p>Asked of the running server rather than guessed from {@code server.properties}: the level
     * name is not the only thing that decides it, and a wrong guess here would be a path pointing
     * at somebody else's folder.
     */
    private static Path worldDir(ServerPlayer viewer) {
        MinecraftServer server = viewer.getServer();
        return server == null ? null
                : server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
    }

    private static boolean preset(ServerPlayer viewer, LoadoutProfile pack) {
        if (!pack.readOnly) return false;
        say(viewer, "'" + pack.name + "' is a preset and belongs to the modpack. Copy it to edit.",
                ChatFormatting.RED);
        return true;
    }

    private static Screen gone(ServerPlayer viewer, Path gameDir) {
        say(viewer, "That pack is gone - it was removed while the menu was open.",
                ChatFormatting.RED);
        return UiBuilder.packs(gameDir);
    }

    private static void say(ServerPlayer viewer, String message, ChatFormatting colour) {
        // Literal, never translatable: this reaches a vanilla client too, which has no WorldPack
        // language file and would be shown the raw key.
        viewer.sendSystemMessage(Component.literal(message).withStyle(colour));
    }

    // ------------------------------------------------------------------ Modrinth

    /**
     * A click on the browse screen.
     *
     * <h2>Why this returns a screen nobody asked for</h2>
     *
     * <p>Every other action here answers with the screen that follows it, because every other
     * answer is on the disk. A search is not: it is a request to a service that owes nobody a fast
     * reply, and running it here would stop the server - not this player's screen, the server, for
     * everybody, for as long as Modrinth takes. So the click is answered immediately with a "asking
     * Modrinth" screen, the request runs on a worker, and the result is pushed to whichever renderer
     * this player has when it arrives.
     *
     * <p>That is the reason {@link Menus} exists. By the time the answer lands, there is no click
     * left to carry the choice between a chest and a real screen, so it has to be decidable from
     * the player.
     */
    private static Screen browse(ServerPlayer viewer, Path gameDir, String context, String key,
                                 boolean secondary, String text) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];
        String pack = parts[4];

        if (UiBuilder.BACK.equals(key)) return UiBuilder.mods(gameDir, pack);

        if (UiBuilder.SEARCH.equals(key)) {
            query = text == null ? "" : text.trim();
            page = 0;
        } else if (UiBuilder.PREV.equals(key)) {
            page = Math.max(0, page - 1);
        } else if (UiBuilder.NEXT.equals(key)) {
            page = page + 1;
        } else if (!key.isEmpty()) {
            // A row key on this screen is a Modrinth slug. Left click takes the newest build,
            // right click asks which one - both are another request, so both get the same
            // treatment as the search that produced the row.
            if (secondary) return listVersions(viewer, gameDir, page, query, key, pack);
            return plan(viewer, gameDir, page, query, key, pack);
        }

        String next = UiBuilder.browseContext(page, query, "", pack);
        search(viewer, next);
        return UiBuilder.searching(next, "Asking Modrinth...");
    }

    /** A click on the "this would download these jars" screen. */
    private static Screen confirmInstall(ServerPlayer viewer, Path gameDir, String context,
                                         String key) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];
        String slug = parts[2];
        String version = parts[3];
        String pack = parts[4];

        if (!UiBuilder.CONFIRM.equals(key)) {
            String back = UiBuilder.browseContext(page, query, "", pack);
            search(viewer, back);
            return UiBuilder.searching(back, "Asking Modrinth...");
        }

        LoadoutProfile profile = UiBuilder.find(gameDir, pack);
        if (profile == null) return gone(viewer, gameDir);
        if (preset(viewer, profile)) return UiBuilder.mods(gameDir, pack);

        install(viewer, gameDir, context, slug, version, pack);
        return UiBuilder.searching(context, "Downloading...");
    }

    /** A click on the list of one project's builds: a version number, or Back. */
    private static Screen browseVersions(ServerPlayer viewer, Path gameDir, String context,
                                         String key) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];
        String slug = parts[2];
        String pack = parts[4];

        if (UiBuilder.BACK.equals(key) || key.isEmpty()) {
            String back = UiBuilder.browseContext(page, query, "", pack);
            search(viewer, back);
            return UiBuilder.searching(back, "Asking Modrinth...");
        }
        return plan(viewer, gameDir, page, query, slug, pack, key);
    }




    // ------------------------------------------------------------- config edit

    /**
     * One setting changed, in the pack's own copy of the file.
     *
     * <p>Re-read from disk on every click rather than held between them: a menu is a series of
     * unrelated packets, another operator may be editing the same pack, and a document cached
     * across clicks would write back whatever the file looked like when the screen was opened.
     */
    private static Screen configEdit(ServerPlayer viewer, Path gameDir, String context, String key,
                                     String text) {
        String[] parts = UiBuilder.updateParts(context);
        String file = parts[0];
        String packName = parts[1];
        Path worldDir = worldDir(viewer);
        boolean world = file.startsWith(UiBuilder.WORLD_PREFIX);

        LoadoutProfile pack = UiBuilder.find(gameDir, packName);
        if (pack == null) return gone(viewer, gameDir);
        if (UiBuilder.BACK.equals(key) || key.isEmpty()) {
            return UiBuilder.configs(gameDir, worldDir, pack.name);
        }
        if (!world && preset(viewer, pack)) return UiBuilder.configEdit(gameDir, worldDir, context);

        Path copy = UiBuilder.configCopy(gameDir, worldDir, pack.name, file);
        if (copy == null) return UiBuilder.configs(gameDir, worldDir, pack.name);
        ConfigDocument doc;
        try {
            doc = ConfigDocument.read(copy);
        } catch (IOException e) {
            say(viewer, "Could not read " + file + ": " + e, ChatFormatting.RED);
            return UiBuilder.configs(gameDir, worldDir, pack.name);
        }

        TomlDocument.Entry entry = null;
        for (TomlDocument.Entry candidate : doc.entries()) {
            if (entry == null && candidate.qualifiedKey().equals(key)) entry = candidate;
        }
        if (entry == null || !entry.editable()) {
            // The file changed underneath, or a client named a key that is not in it. Neither is
            // worth an error: redrawing shows what is actually in the file now.
            return UiBuilder.configEdit(gameDir, worldDir, context);
        }

        String value = entry.kind() == TomlDocument.Kind.BOOLEAN
                ? Boolean.toString(!entry.asBoolean())
                : text.trim();
        if (entry.kind() != TomlDocument.Kind.BOOLEAN && value.isEmpty()) {
            return UiBuilder.configEdit(gameDir, worldDir, context);
        }
        if (!doc.accepts(entry, value)) {
            // Refused rather than written. A number field holding a word is a config the mod
            // cannot parse, and it fails at the next start with nothing pointing back here.
            say(viewer, "'" + value + "' is not a number, so " + entry.key()
                    + " has been left alone.", ChatFormatting.RED);
            return UiBuilder.configEdit(gameDir, worldDir, context);
        }

        try {
            doc.set(entry, value);
            doc.write(copy);
        } catch (IOException e) {
            say(viewer, "Could not write " + file + ": " + e, ChatFormatting.RED);
            return UiBuilder.configEdit(gameDir, worldDir, context);
        }
        say(viewer, world
                        ? entry.key() + " is now " + value + " for this world. It takes effect the "
                                + "next time the world loads."
                        : entry.key() + " is now " + value + " in '" + pack.name
                                + "'. It takes effect the next time that pack is switched to.",
                ChatFormatting.GREEN);
        return UiBuilder.configEdit(gameDir, worldDir, context);
    }

    // ---------------------------------------------------------------- modpacks

    private static Screen modpacks(ServerPlayer viewer, Path gameDir, String context, String key,
                                   boolean secondary, String text) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];

        if (UiBuilder.BACK.equals(key)) {
            return UiBuilder.packs(gameDir, "");
        }
        if (UiBuilder.SEARCH.equals(key)) {
            String open = UiBuilder.browseContext(0, text.trim(), "", "");
            searchModpacks(viewer, open);
            return UiBuilder.searching(open, "Asking Modrinth...");
        }
        if (UiBuilder.PREV.equals(key) || UiBuilder.NEXT.equals(key)) {
            int next = Math.max(0, page + (UiBuilder.NEXT.equals(key) ? 1 : -1));
            String open = UiBuilder.browseContext(next, query, "", "");
            searchModpacks(viewer, open);
            return UiBuilder.searching(open, "Asking Modrinth...");
        }
        if (key.isEmpty()) {
            String open = UiBuilder.browseContext(page, query, "", "");
            searchModpacks(viewer, open);
            return UiBuilder.searching(open, "Asking Modrinth...");
        }

        // A row. Left takes the newest build, right lists them all.
        String open = UiBuilder.browseContext(page, query, key, "");
        if (secondary) {
            listModpackBuilds(viewer, open, key);
            return UiBuilder.searching(open, "Asking Modrinth...");
        }
        if (!installModpack(viewer, gameDir, open, key, null)) return alreadyInstalling(open);
        return UiBuilder.installing(open, key);
    }

    private static Screen modpackVersions(ServerPlayer viewer, Path gameDir, String context,
                                          String key) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];
        String slug = parts[2];

        if (UiBuilder.BACK.equals(key) || key.isEmpty()) {
            String open = UiBuilder.browseContext(page, query, "", "");
            searchModpacks(viewer, open);
            return UiBuilder.searching(open, "Asking Modrinth...");
        }
        if (!installModpack(viewer, gameDir, context, slug, key)) return alreadyInstalling(context);
        return UiBuilder.installing(context, slug + " " + key);
    }

    // ------------------------------------------------------ off the server thread

    private static void searchModpacks(ServerPlayer viewer, String context) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        later(viewer, "worldpack-menu-modpacks", () -> {
            ModrinthBrowse.Results results = ModrinthBrowse.search(new ModrinthBrowse.Query(
                            query, loader, minecraft, "", false,
                            ModrinthBrowse.Sort.RELEVANCE, page),
                    ModrinthBrowse.MODPACK);
            return results == null
                    ? UiBuilder.modpacks(context, null, "Modrinth could not be reached.")
                    : UiBuilder.modpacks(context, results, null);
        });
    }

    private static void listModpackBuilds(ServerPlayer viewer, String context, String slug) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        later(viewer, "worldpack-menu-modpack-builds", () -> {
            List<ModrinthBrowse.Release> all =
                    ModrinthBrowse.versions(slug, loader, minecraft);
            return UiBuilder.modpackVersions(context, slug, all);
        });
    }

    /**
     * Downloads a modpack and turns it into a pack on this server.
     *
     * <p>The server keeps running throughout. Its jars arrive switched off, exactly as a single
     * mod install does, and become live only when somebody switches to the pack - which is the
     * whole reason installing a modpack here does not mean building a second server.
     *
     * @param versionNumber the build to take, or null for the newest
     */
    private static Screen alreadyInstalling(String context) {
        return UiBuilder.modpacks(context, null, "Already installing '" + ServerTasks.installing()
                + "'. One at a time; its progress is at the bottom of the menu.");
    }

    /** @return false when another install is running, and nothing was started */
    private static boolean installModpack(ServerPlayer viewer, Path gameDir, String context,
                                       String slug, String versionNumber) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        // One at a time. Two installs of one modpack race each other into the same folder, and
        // two different ones each park the other's arrivals; neither is worth allowing for the
        // sake of a double click.
        if (!ServerTasks.startInstall(slug)) return false;

        later(viewer, "worldpack-menu-modpack-install", () -> {
            try {
                return installModpackNow(viewer, gameDir, context, slug, versionNumber, loader,
                        minecraft);
            } finally {
                ServerTasks.finishInstall();
            }
        });
        return true;
    }

    private static Screen installModpackNow(ServerPlayer viewer, Path gameDir, String context,
                                            String slug, String versionNumber, String loader,
                                            String minecraft) {
        {
            ServerTasks.stage("asking Modrinth");
            List<ModrinthBrowse.Release> all = ModrinthBrowse.versions(slug, loader, minecraft);
            ModrinthBrowse.Release picked = null;
            if (versionNumber != null && !versionNumber.isBlank()) {
                for (ModrinthBrowse.Release one : all) {
                    if (one.number().equalsIgnoreCase(versionNumber)) picked = one;
                }
                if (picked == null) {
                    return UiBuilder.modpacks(context, null,
                            "Modrinth has no build " + versionNumber + " of that for this server.");
                }
            } else if (all.isEmpty()) {
                return UiBuilder.modpacks(context, null,
                        "Modrinth has no build of that for this server.");
            }

            // The newest build this server's loader can run, which is not always the newest
            // build. See ModpackFit.
            ServerTasks.stage("downloading the modpack file");
            ModpackFit.Fit fit = ModpackFit.fetch(gameDir, slug, all, picked, Side.SERVER,
                    PackTransfer.Platform.current(), (release, got, size) -> { });
            if (!fit.ok()) return UiBuilder.modpacks(context, null, fit.problem());
            ModrinthBrowse.Release wanted = fit.release();
            java.nio.file.Path target = fit.archive();

            // Installed already, from this very build: a second copy is a second pack naming the
            // same jars, which is never what a second click meant.
            String build = "From Modrinth (" + wanted.number() + ")";
            for (LoadoutProfile existing : Storage.loadProfiles(gameDir)) {
                if (slug.equals(existing.group) && build.equals(existing.description)) {
                    say(viewer, "'" + existing.name + "' is already installed from that build. "
                            + "Delete it first to install it again.", ChatFormatting.YELLOW);
                    return UiBuilder.packs(gameDir, existing.name);
                }
            }

            Modpack.Result result = Modpack.install(gameDir, target, null, slug, Side.SERVER,
                    ServerTasks::progress);
            if (!result.ok()) return UiBuilder.modpacks(context, null, result.problem());
            Modpack.markSource(gameDir, result.packName(), "modrinth:" + slug, wanted.versionId());

            say(viewer, "Installed '" + result.packName() + "' - " + result.fetched()
                            + " downloaded, " + result.already() + " already here. Switch to it "
                            + "when you are ready; nothing has changed yet.",
                    ChatFormatting.GREEN);
            if (fit.note() != null) say(viewer, fit.note(), ChatFormatting.YELLOW);
            if (!result.clientOnly().isEmpty()) {
                say(viewer, result.clientOnly().size() + " of them are client-only mods and are "
                                + "switched off: " + String.join(", ", result.clientOnly())
                                + ". They would stop this server starting, whatever the modpack "
                                + "says about them.",
                        ChatFormatting.YELLOW);
            }
            return UiBuilder.packs(gameDir, slug);
        }
    }

    // ----------------------------------------------------------------- updates

    /**
     * The updates screen.
     *
     * <p>Left click takes the newest build of one mod, right click lists every build of it, and
     * the two controls re-ask Modrinth or take every newest build at once. All of them talk to the
     * network, so all of them go through {@link #later} and answer with a "working on it" screen.
     */
    private static Screen updates(ServerPlayer viewer, Path gameDir, String context, String key,
                                  boolean secondary) {
        String pack = UiBuilder.updateParts(context)[1];

        if (UiBuilder.BACK.equals(key)) {
            return UiBuilder.mods(gameDir, pack);
        }
        if (UiBuilder.RECHECK.equals(key) || key.isEmpty()) {
            survey(viewer, pack);
            return UiBuilder.searching(UiBuilder.updateContext("", pack), "Asking Modrinth...");
        }
        if (UiBuilder.ALL.equals(key)) {
            updateAll(viewer, gameDir, pack);
            return UiBuilder.searching(UiBuilder.updateContext("", pack), "Updating...");
        }
        if (UiBuilder.MODPACK_UPDATE.equals(key) || UiBuilder.MODPACK_ANYWAY.equals(key)) {
            LoadoutProfile profile = UiBuilder.find(gameDir, pack);
            if (profile == null) return gone(viewer, gameDir);
            if (preset(viewer, profile)) return UiBuilder.mods(gameDir, pack);
            if (!updateModpack(viewer, gameDir, pack, UiBuilder.MODPACK_ANYWAY.equals(key))) {
                return refused(pack, "Already installing '" + ServerTasks.installing()
                        + "'. One at a time; its progress is at the bottom of the menu.");
            }
            return UiBuilder.searching(UiBuilder.updateContext("", pack),
                    "Updating the modpack...");
        }

        if (secondary) {
            listBuilds(viewer, gameDir, key, pack);
            return UiBuilder.searching(UiBuilder.updateContext(key, pack), "Asking Modrinth...");
        }
        updateOne(viewer, gameDir, key, pack);
        return UiBuilder.searching(UiBuilder.updateContext(key, pack), "Updating...");
    }

    /** The build list for one installed mod. The key is a version number. */
    private static Screen modVersions(ServerPlayer viewer, Path gameDir, String context,
                                      String key) {
        String[] parts = UiBuilder.updateParts(context);
        String file = parts[0];
        String pack = parts[1];

        if (UiBuilder.BACK.equals(key) || key.isEmpty()) {
            survey(viewer, pack);
            return UiBuilder.searching(UiBuilder.updateContext("", pack), "Asking Modrinth...");
        }
        switchBuild(viewer, gameDir, file, pack, key);
        return UiBuilder.searching(UiBuilder.updateContext(file, pack), "Switching...");
    }

    // ------------------------------------------------------ off the server thread

    private static void survey(ServerPlayer viewer, String pack) {
        Path gameDir = WorldPackMod.gameDir();
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();
        String context = UiBuilder.updateContext("", pack);

        later(viewer, "worldpack-menu-updates", () -> {
            LoadoutProfile profile = UiBuilder.find(gameDir, pack);
            List<ModUpdate.Available> found = ModUpdate.survey(gameDir,
                    ModFolderScanner.scan(gameDir), loader, minecraft, profile);
            ModpackUpdate.Check modpack = profile != null && !profile.readOnly
                    && ModpackUpdate.slugOf(profile) != null
                    ? ModpackUpdate.check(profile, loader, minecraft) : null;
            return UiBuilder.updates(context, found, null, modpack, null);
        });
    }

    /**
     * Updates a pack to a newer build of its modpack, off the server thread.
     *
     * <p>{@link com.example.worldpack.server.ModpackUpdates} does the work, the same as for
     * {@code /worldpack modpack update}; this only turns its answer into a screen. Holds the
     * install lock throughout, since it downloads into the same {@code mods/} an install does.
     *
     * @param anyway the operator has seen which worlds would lose content and pressed on
     * @return false when another install is running, and nothing was started
     */
    private static boolean updateModpack(ServerPlayer viewer, Path gameDir, String pack,
                                         boolean anyway) {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        if (!ServerTasks.startInstall("update of " + pack)) return false;

        later(viewer, "worldpack-menu-modpack-update", () -> {
            try {
                String context = UiBuilder.updateContext("", pack);
                com.example.worldpack.server.ModpackUpdates.Outcome outcome =
                        com.example.worldpack.server.ModpackUpdates.run(gameDir, pack, anyway, now);
                if (outcome.problem() != null && outcome.check() == null) {
                    return refused(pack, outcome.problem());
                }
                if (outcome.check() != null) {
                    return UiBuilder.updates(context, List.of(), null, outcome.check(), null);
                }
                if (outcome.risky() != null) {
                    return UiBuilder.updates(context, List.of(), null, null, outcome.risky());
                }
                List<List<String>> report = outcome.report(pack);
                for (String line : report.get(0)) say(viewer, line, ChatFormatting.GREEN);
                for (String line : report.get(1)) say(viewer, line, ChatFormatting.YELLOW);
                return UiBuilder.mods(gameDir, pack);
            } finally {
                ServerTasks.finishInstall();
            }
        });
        return true;
    }

    private static void listBuilds(ServerPlayer viewer, Path gameDir, String file, String pack) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();
        String context = UiBuilder.updateContext(file, pack);

        later(viewer, "worldpack-menu-builds", () -> {
            ModUpdate.Known known = known(gameDir, file);
            if (known == null) {
                return UiBuilder.updates(UiBuilder.updateContext("", pack), List.of(),
                        "Modrinth does not recognise " + file + ".");
            }
            List<ModrinthBrowse.Release> all = ModUpdate.versionsOf(known, loader, minecraft);
            return UiBuilder.modVersions(context, known.jar().label(), known.sha1(), all);
        });
    }

    private static void updateOne(ServerPlayer viewer, Path gameDir, String file, String pack) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        later(viewer, "worldpack-menu-update", () -> {
            ModUpdate.Known known = known(gameDir, file);
            if (known == null) return refused(pack, "Modrinth does not recognise " + file + ".");

            ModrinthBrowse.Release newest =
                    ModrinthBrowse.newestOf(known.projectId(), loader, minecraft);
            if (newest == null) {
                return refused(pack, "Modrinth has no build of that for this version.");
            }
            LoadoutProfile profile = UiBuilder.find(gameDir, pack);
            // newest = true, so the pin is dropped rather than set: a pack pinned to whatever was
            // newest today would refuse every update after this one.
            ModInstall.Result result = ModUpdate.switchTo(gameDir, profile, known.jar(),
                    known.projectId(), newest, loader, minecraft, true);
            if (!result.ok()) return refused(pack, result.problem());
            for (String note : result.notes()) say(viewer, note, ChatFormatting.YELLOW);

            return UiBuilder.updates(UiBuilder.updateContext("", pack),
                    ModUpdate.survey(gameDir, ModFolderScanner.scan(gameDir), loader, minecraft,
                            UiBuilder.find(gameDir, pack)),
                    null);
        });
    }

    private static void switchBuild(ServerPlayer viewer, Path gameDir, String file, String pack,
                                    String versionNumber) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        later(viewer, "worldpack-menu-switch-build", () -> {
            ModUpdate.Known known = known(gameDir, file);
            if (known == null) return refused(pack, "Modrinth does not recognise " + file + ".");

            ModrinthBrowse.Release wanted = null;
            for (ModrinthBrowse.Release release
                    : ModUpdate.versionsOf(known, loader, minecraft)) {
                if (release.number().equalsIgnoreCase(versionNumber)) wanted = release;
            }
            if (wanted == null) return refused(pack, "That build is no longer listed.");

            LoadoutProfile profile = UiBuilder.find(gameDir, pack);
            // newest = false: a named build is a decision, and without a pin the newest-version
            // default would quietly undo it at the next switch.
            ModInstall.Result result = ModUpdate.switchTo(gameDir, profile, known.jar(),
                    known.projectId(), wanted, loader, minecraft, false);
            if (!result.ok()) return refused(pack, result.problem());
            for (String note : result.notes()) say(viewer, note, ChatFormatting.YELLOW);

            return UiBuilder.updates(UiBuilder.updateContext("", pack),
                    ModUpdate.survey(gameDir, ModFolderScanner.scan(gameDir), loader, minecraft,
                            UiBuilder.find(gameDir, pack)),
                    null);
        });
    }

    /**
     * Takes the newest build of everything that has one.
     *
     * <p>One survey, then one switch per stale mod, and it keeps going after a failure rather than
     * stopping at the first: "update all" that stops halfway leaves a mod set nobody chose, and the
     * report at the end says which ones did not take.
     */
    private static void updateAll(ServerPlayer viewer, Path gameDir, String pack) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        later(viewer, "worldpack-menu-update-all", () -> {
            List<String> failed = new ArrayList<>();
            for (ModUpdate.Available one : ModUpdate.updates(gameDir,
                    ModFolderScanner.scan(gameDir), loader, minecraft,
                    UiBuilder.find(gameDir, pack))) {
                LoadoutProfile profile = UiBuilder.find(gameDir, pack);
                if (profile == null) break;
                ModInstall.Result result = ModUpdate.switchTo(gameDir, profile,
                        one.have().jar(), one.have().projectId(), one.newest(),
                        loader, minecraft, true);
                if (!result.ok()) failed.add(one.label());
                for (String note : result.notes()) say(viewer, note, ChatFormatting.YELLOW);
            }
            return UiBuilder.updates(UiBuilder.updateContext("", pack),
                    ModUpdate.survey(gameDir, ModFolderScanner.scan(gameDir), loader, minecraft,
                            UiBuilder.find(gameDir, pack)),
                    failed.isEmpty() ? null
                            : "Could not update: " + String.join(", ", failed));
        });
    }

    /** The jar named by a row, identified on Modrinth. Null when it is not one Modrinth knows. */
    private static ModUpdate.Known known(Path gameDir, String file) {
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (!jar.enabledFileName().equalsIgnoreCase(file)) continue;
            List<ModUpdate.Known> found = ModUpdate.identify(gameDir, List.of(jar));
            return found.isEmpty() ? null : found.get(0);
        }
        return null;
    }

    private static Screen refused(String pack, String why) {
        return UiBuilder.updates(UiBuilder.updateContext("", pack), List.of(), why);
    }

    // ------------------------------------------------------------------ off the server thread

    private static void search(ServerPlayer viewer, String context) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        later(viewer, "worldpack-menu-search", () -> {
            // Best match, not most downloaded. Modrinth ranks a name four times as heavily as
            // a summary; sorting by downloads throws that away and re-orders by popularity, which
            // is how searching "craftable" answered with a large Aether addon.
            ModrinthBrowse.Results results = ModrinthBrowse.search(new ModrinthBrowse.Query(
                    query, loader, minecraft, "", false,
                    ModrinthBrowse.Sort.RELEVANCE, page));
            return UiBuilder.browse(context, results,
                    results == null ? "Could not reach Modrinth. Nothing has changed." : null);
        });
    }

    /** Lists the builds of one project. */
    private static Screen listVersions(ServerPlayer viewer, Path gameDir, int page, String query,
                                       String slug, String pack) {
        String context = UiBuilder.browseContext(page, query, slug, pack);
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();
        later(viewer, "worldpack-menu-versions", () -> UiBuilder.versionList(gameDir, context,
                ModrinthBrowse.versions(slug, loader, minecraft)));
        return UiBuilder.searching(context, "Asking Modrinth for versions...");
    }

    private static Screen plan(ServerPlayer viewer, Path gameDir, int page, String query,
                               String slug, String pack) {
        return plan(viewer, gameDir, page, query, slug, pack, null);
    }

    private static Screen plan(ServerPlayer viewer, Path gameDir, int page, String query,
                               String slug, String pack, String version) {
        String context = UiBuilder.browseContext(page, query, slug, pack);
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        later(viewer, "worldpack-menu-plan", () -> {
            // The named build, or the newest stable one when nothing was named.
            ModInstall.Plan built = ModInstall.plan(gameDir, slug, version, loader, minecraft);
            if (built.problem() != null) {
                return UiBuilder.browse(UiBuilder.browseContext(page, query, "", pack), null,
                        built.problem());
            }
            if (!built.unresolved().isEmpty()) {
                // Refused, not offered. Half a dependency chain is a pack that cannot start, and
                // this server would find that out at the next switch.
                return UiBuilder.browse(UiBuilder.browseContext(page, query, "", pack), null,
                        "Needs " + String.join(", ", built.unresolved())
                                + ", which has no build for " + loader + " " + minecraft + ".");
            }
            return UiBuilder.confirmInstall(gameDir,
                    UiBuilder.browseContext(page, query, slug, version, pack),
                    slug + (version == null ? "" : " " + version), built);
        });
        return UiBuilder.searching(context,
                "Asking Modrinth about " + slug + (version == null ? "" : " " + version) + "...");
    }

    private static void install(ServerPlayer viewer, Path gameDir, String context, String slug,
                                String version, String pack) {
        String[] parts = UiBuilder.browseParts(context);
        int page = Integer.parseInt(parts[0]);
        String query = parts[1];
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();
        String back = UiBuilder.browseContext(page, query, "", pack);

        later(viewer, "worldpack-menu-install", () -> {
            // Planned again rather than carried across the wire. What arrived from the client is
            // a slug, a version number and a pack name - names, not files. The list of what to
            // fetch is worked out here, twice, so that no URL anything downloads came off a packet.
            ModInstall.Plan built = ModInstall.plan(gameDir, slug,
                    version.isEmpty() ? null : version, loader, minecraft);
            LoadoutProfile profile = UiBuilder.find(gameDir, pack);
            if (profile == null) return UiBuilder.browse(back, null, "That pack is gone.");

            ModInstall.Result result = ModInstall.apply(gameDir, profile, slug, built);
            if (!result.ok()) return UiBuilder.browse(back, null, result.problem());
            for (String note : result.notes()) say(viewer, note, ChatFormatting.YELLOW);

            say(viewer, result.added().isEmpty()
                    ? "'" + pack + "' already listed " + String.join(", ", result.already())
                            + ", so the pack is unchanged."
                    : "Added " + String.join(", ", result.added()) + " to '" + pack
                            + "'. Switch to it to load them.",
                    result.added().isEmpty() ? ChatFormatting.YELLOW : ChatFormatting.GREEN);
            return UiBuilder.mods(gameDir, pack);
        });
    }

    /**
     * Runs something slow, then draws whatever it produced.
     *
     * <p>Three guards on the way back, and each is a different way for the world to have moved on:
     * the player may have logged out, they may have lost access while the request was in flight -
     * the same check {@code MenuGuard} makes on the tick, asked again here because a download is a
     * worse thing to finish for somebody who has just been deopped than a menu is to leave open -
     * and the screen itself may be null, which is a close.
     *
     * <p>Daemon threads, so a server shutting down is not held open by a request to Modrinth.
     */
    private static void later(ServerPlayer viewer, String name,
                              java.util.function.Supplier<Screen> work) {
        MinecraftServer server = viewer.server;
        java.util.UUID who = viewer.getUUID();
        Thread thread = new Thread(() -> {
            Screen next;
            try {
                next = work.get();
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.warn("Menu request failed: {}", e.toString());
                next = null;
            }
            Screen drawn = next;
            server.execute(() -> {
                ServerPlayer still = server.getPlayerList().getPlayer(who);
                if (still == null || !mayUse(still)) return;
                Menus.show(still, drawn);
            });
        }, name);
        thread.setDaemon(true);
        thread.start();
    }
}
