package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ServerProperties;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.WorldRecord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Which world belongs to which pack, on the side where that question has one answer.
 *
 * <h2>A server has one world at a time</h2>
 *
 * <p>A client picks a world from a list at runtime, so a pack there is a mod set and nothing more.
 * A dedicated server has no such list: it reads {@code level-name} out of {@code server.properties}
 * once, at startup, loads that folder, and serves it until it stops. "Change world" and "restart"
 * are the same sentence.
 *
 * <p>Which is convenient, because a pack switch is already a restart. So on a server a pack owns a
 * world, and switching pack switches world in the same breath — one restart, both changes.
 *
 * <h2>Why a world cannot simply be moved between packs</h2>
 *
 * <p>A world is built out of the mods it was made with. Its chunks hold their blocks, its entities
 * hold their data, and the mod that defined them is the only thing that can read them back. Load a
 * save under a pack missing one of those mods and the content does not come back when the mod does
 * — it is gone, because the server rewrote those chunks without it.
 *
 * <p>So the binding is deliberate in both directions. A pack with no world <b>refuses</b> to be
 * switched to rather than inheriting whatever is loaded, and pointing a pack at a world that
 * already belongs to another one has to be confirmed, with {@link WorldRecord#everLoadedMods} put
 * in front of the operator first.
 *
 * <h2>A pack owns many worlds and plays one of them</h2>
 *
 * <p>Ownership lives in the world's own record ({@link WorldRecord#profile}), so it travels with the
 * save; {@link LoadoutProfile#serverWorld} is only which of them boots on a switch. A pack can
 * therefore hold as many worlds as you like - a creative one, a fresh start, last season's - and
 * switching between them is a restart with no mod change at all.
 *
 * <h2>Deleting is the one operation here that cannot be undone</h2>
 *
 * <p>Everything else in this class writes a name into a file. {@link #deleteWorld} removes a
 * directory tree, and a world folder is the least replaceable thing on a Minecraft server. It is
 * therefore the most heavily guarded method in the mod:
 *
 * <ul>
 *   <li>the name is <b>validated</b>, and the resolved path's parent must be the server directory
 *       itself, so nothing outside it can be named however the name is spelled;</li>
 *   <li>a symlink is refused rather than followed, and the walk that deletes never follows one
 *       either - otherwise "delete this world" could mean "delete whatever it points at";</li>
 *   <li>the <b>live world is refused outright</b>, with no confirmation that overrides it. The
 *       server has it open and is still writing to it;</li>
 *   <li>it must be confirmed, and afterwards every pack pointing at that name is unpointed, so a
 *       delete cannot leave a pack aimed at a folder that is not there.</li>
 * </ul>
 *
 * <p>What it deliberately does <em>not</em> do is tidy up on its own. Nothing here deletes a world
 * as a side effect of anything - not an empty one, not an unclaimed one, and not as cleanup after a
 * pack is removed. A delete happens because somebody asked for that world, by name, twice.
 */
public final class ServerWorlds {

    /** Folders in the server root that are never worlds, whatever they contain. */
    private static final List<String> NEVER = List.of(
            "mods", "config", "libraries", "logs", "cache", "crash-reports", "defaultconfigs",
            "kubejs", "scripts", "versions", "backups", "plugins", "local", "packmenu");

    private ServerWorlds() {
    }

    /** The world this server is serving right now. */
    public static String live(Path gameDir) {
        return ServerProperties.levelName(gameDir);
    }

    /**
     * Whether a folder looks like a world.
     *
     * <p>{@code level.dat} is the real evidence. A folder holding only WorldPack's own record counts
     * too, because that is exactly what a world created here looks like until the server has booted
     * into it once and generated it.
     */
    public static boolean isWorldFolder(Path dir) {
        if (!Files.isDirectory(dir)) return false;
        return Files.isRegularFile(dir.resolve("level.dat"))
                || Files.isRegularFile(dir.resolve("level.dat_old"))
                || Files.isRegularFile(dir.resolve(Storage.WORLD_FILE));
    }

    /** Every world folder in the server root, sorted, with the live one included. */
    public static List<String> list(Path gameDir) {
        List<String> out = new ArrayList<>();
        try (var stream = Files.list(gameDir)) {
            for (Path p : stream.toList()) {
                String name = p.getFileName().toString();
                if (name.startsWith(".") || NEVER.contains(name)) continue;
                if (isWorldFolder(p)) out.add(name);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not list world folders in {}: {}", gameDir, e.toString());
        }
        // The live world may not exist yet on a server that has never finished booting. It is still
        // the answer to "which world is this", so it belongs in the list.
        String live = live(gameDir);
        if (!live.isBlank() && !out.contains(live)) out.add(live);
        out.sort(String::compareToIgnoreCase);
        return out;
    }

    /** The pack that claims a world folder, or an empty string when nothing does. */
    public static String ownerOf(Path gameDir, String level) {
        WorldRecord record = Storage.loadWorldRecord(gameDir, level);
        return record.profile == null ? "" : record.profile;
    }

    /** Mods this world has actually booted with, for the warning before it changes hands. */
    public static List<String> everLoaded(Path gameDir, String level) {
        return List.copyOf(Storage.loadWorldRecord(gameDir, level).everLoadedMods);
    }

    /**
     * Creates an empty world folder and gives it to a pack.
     *
     * <p>Empty is the point: a server generates a world into whatever folder {@code level-name}
     * names, so an empty directory is a request for a brand new world and nothing more needs to
     * happen here. Making the folder now rather than leaving {@code level-name} pointing at nothing
     * is also what lets the switch refuse a missing folder later, which is the guard that stops a
     * deleted world being silently replaced by an empty one.
     *
     * @return null on success, or a sentence saying why nothing happened
     */
    public static String createWorld(Path gameDir, LoadoutProfile pack, String name) {
        if (!ServerProperties.validWorldName(name)) {
            return "'" + name + "' cannot be a world folder name.";
        }
        Path dir = gameDir.resolve(name);
        if (Files.exists(dir)) {
            return "'" + name + "' already exists. Use 'use " + name + "' to point this pack at it.";
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            return "Could not create " + name + ": " + e;
        }
        return bind(gameDir, pack, name);
    }

    /**
     * Points a pack at a world folder that already exists.
     *
     * @param confirmed the operator has been shown who owns it and what it has loaded, and said yes
     * @return null on success, or a sentence to show; when it is a refusal nothing has changed
     */
    public static String use(Path gameDir, LoadoutProfile pack, String name, boolean confirmed) {
        if (!ServerProperties.validWorldName(name)) {
            return "'" + name + "' cannot be a world folder name.";
        }
        if (!Files.isDirectory(gameDir.resolve(name))) {
            return "There is no folder called '" + name + "' in the server directory.";
        }
        String owner = ownerOf(gameDir, name);
        if (!owner.isBlank() && !owner.equals(pack.name) && !confirmed) {
            return "'" + name + "' belongs to the pack '" + owner + "'. A world is built out of the "
                    + "mods it was made with, so moving it is not a rename - confirm it if you mean "
                    + "it.";
        }
        return bind(gameDir, pack, name);
    }

    /**
     * Writes the binding down in both directions.
     *
     * <p>The pack records the world so a switch knows what to boot; the world records the pack
     * inside its own folder, so the answer travels with the save when it is copied, zipped or moved
     * to another server.
     */
    private static String bind(Path gameDir, LoadoutProfile pack, String name) {
        pack.serverWorld = name;
        Storage.saveProfile(gameDir, pack);

        WorldRecord record = Storage.loadWorldRecord(gameDir, name);
        record.profile = pack.name;
        Storage.saveWorldRecord(gameDir, record);
        WorldPackMod.LOGGER.info("Pack '{}' now plays world '{}'", pack.name, name);
        return null;
    }

    /**
     * Gives a brand new pack the world that is running, when nothing else has claimed it.
     *
     * <p>The first pack on a server is a snapshot of what the server already is, and it would be
     * absurd for it to come out unable to be switched to. Every pack after that gets nothing, which
     * is correct: two packs sharing one world folder is the accident the whole binding exists to
     * prevent.
     *
     * @return the world it took, or an empty string when it took none
     */
    public static String adoptLiveWorld(Path gameDir, LoadoutProfile pack) {
        String live = live(gameDir);
        if (live.isBlank()) return "";
        String owner = ownerOf(gameDir, live);
        if (!owner.isBlank() && !owner.equals(pack.name)) return "";
        bind(gameDir, pack, live);
        return live;
    }

    /**
     * Whether this pack can be switched to, and if not, why.
     *
     * @return null when the switch may go ahead
     */
    public static String blockSwitch(Path gameDir, LoadoutProfile pack) {
        if (pack.serverWorld == null || pack.serverWorld.isBlank()) {
            return "'" + pack.name + "' has no world yet. A pack on a server owns its world, because "
                    + "a world only works with the mods it was made with. Give it one first: "
                    + "/worldpack world " + WorldPackCommands.typed(pack.name) + " new <name>";
        }
        if (!Files.isDirectory(gameDir.resolve(pack.serverWorld))) {
            return "'" + pack.name + "' plays world '" + pack.serverWorld + "', and that folder is "
                    + "gone. Switching now would generate an empty world in its place.";
        }
        return null;
    }

    /**
     * Every world this pack owns, the one it plays first.
     *
     * <p>Read out of the worlds rather than out of the pack: the record inside the save is the
     * binding that survives being copied to another server, and keeping a second list on the pack
     * would only be a second thing to get out of step with it.
     */
    public static List<String> worldsOf(Path gameDir, String packName) {
        List<String> out = new ArrayList<>();
        for (String world : list(gameDir)) {
            if (packName.equals(ownerOf(gameDir, world))) out.add(world);
        }
        return out;
    }

    /**
     * Whether this pack is <b>entirely</b> what the server is running: its mods and its world.
     *
     * <p>The distinction this makes is the whole point of it. {@code matchesDisk} answers "are these
     * the loaded mods", which is the right question for "which pack is loaded" and the wrong one for
     * "is there anything to switch". A pack whose world was just changed has exactly the right jars
     * and the wrong world, and a switch is precisely what fixes that - one restart, no renames, a
     * different {@code level-name}.
     *
     * <p>Refusing that switch on the strength of the jars alone left an operator who had just made a
     * new world with no way to boot into it, which is the bug this exists to prevent coming back.
     */
    public static boolean isLive(Path gameDir, LoadoutProfile pack, List<ModJar> jars) {
        if (!LoadoutApplier.matchesDisk(pack, jars)) return false;
        return pack.serverWorld != null && !pack.serverWorld.isBlank()
                && pack.serverWorld.equals(live(gameDir));
    }

    /** Whether this pack plays this world when it is switched to. */
    public static boolean isActive(LoadoutProfile pack, String world) {
        return pack.serverWorld != null && pack.serverWorld.equals(world);
    }

    /**
     * Deletes a world folder and everything in it. There is no undo.
     *
     * <p>See the class comment for why each guard is here. The short version: a name is not a path
     * until it has been checked, the live world is never deletable at all, and a delete that leaves
     * a pack pointing at nothing has only moved the problem.
     *
     * @param confirmed the operator has been shown what this is and said yes
     * @return null when the world is gone, or a sentence saying why it is not
     */
    public static String deleteWorld(Path gameDir, String name, boolean confirmed) {
        if (!ServerProperties.validWorldName(name)) {
            return "'" + name + "' cannot be a world folder name.";
        }

        Path dir = gameDir.resolve(name).normalize();
        // Belt and braces over validWorldName: whatever the name looked like, the thing being
        // deleted has to be a directory sitting directly in the server folder.
        if (!gameDir.normalize().equals(dir.getParent())) {
            return "'" + name + "' is not a folder in the server directory.";
        }
        if (com.example.worldpack.loader.Folders.isLink(dir)) {
            return "'" + name + "' is a link, not a world folder. Refusing to delete it, because "
                    + "what would actually go is whatever it points at.";
        }
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return "There is no folder called '" + name + "' in the server directory.";
        }
        // Windows opens "WORLD" and "world." as the folder "world", which can be the running one.
        String real;
        boolean running;
        try {
            real = dir.toRealPath(LinkOption.NOFOLLOW_LINKS).getFileName().toString();
            Path live = gameDir.resolve(live(gameDir));
            running = Files.exists(live) && Files.isSameFile(dir, live);
        } catch (IOException | RuntimeException e) {
            return "Could not check '" + name + "', so it was not deleted: " + e;
        }
        if (!real.equals(name)) {
            return "There is no folder called '" + name + "' in the server directory. Did you mean '" + real + "'?";
        }
        if (!isWorldFolder(dir)) {
            return "'" + name + "' does not look like a world, so WorldPack will not delete it.";
        }

        // No confirmation overrides this one. The server has the folder open and is still writing
        // to it; deleting it now is not a risk to weigh, it is simply broken.
        if (running || name.equals(live(gameDir))) {
            return "'" + name + "' is the world this server is running right now. Switch to another "
                    + "pack or world first, then delete it.";
        }

        if (!confirmed) {
            String owner = ownerOf(gameDir, name);
            return "Deleting '" + name + "' removes the folder and everything in it, permanently"
                    + (owner.isBlank() ? "" : " (it belongs to '" + owner + "')")
                    + ". Confirm it if you mean it.";
        }

        try {
            com.example.worldpack.loader.Folders.delete(dir);
        } catch (IOException e) {
            return "Could not delete '" + name + "' completely: " + e + ". Some of it may be left; "
                    + "the server may still hold files open on Windows.";
        }

        String cleared = unbindEverywhere(gameDir, name);
        WorldPackMod.LOGGER.warn("Deleted world folder '{}'{}", name,
                cleared.isBlank() ? "" : " (was played by " + cleared + ")");
        return null;
    }

    /**
     * Unpoints every pack that played a world, after it has gone.
     *
     * <p>Leaving the name behind would turn one deleted folder into a pack that cannot be switched
     * to and does not say why until somebody tries. The pack keeps whatever other worlds it owns;
     * the next one of those becomes what it plays, and a pack left with none says so honestly.
     *
     * @return a readable list of the packs that were changed, for the log
     */
    private static String unbindEverywhere(Path gameDir, String name) {
        List<String> changed = new ArrayList<>();
        for (LoadoutProfile pack : Storage.loadProfiles(gameDir)) {
            if (!name.equals(pack.serverWorld)) continue;
            List<String> left = worldsOf(gameDir, pack.name);
            left.remove(name);
            pack.serverWorld = left.isEmpty() ? "" : left.get(0);
            Storage.saveProfile(gameDir, pack);
            changed.add(pack.name);
        }
        return String.join(", ", changed);
    }
}
