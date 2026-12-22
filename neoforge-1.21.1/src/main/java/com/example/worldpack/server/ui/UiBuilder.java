package com.example.worldpack.server.ui;

import com.example.worldpack.agent.WorldPackAgent;
import com.example.worldpack.core.PackLoader;
import com.example.worldpack.core.RemovedJars;
import com.example.worldpack.core.ServerCleanup;
import com.example.worldpack.core.ServerLoaders;
import com.example.worldpack.core.UnusedJars;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.Issue;
import com.example.worldpack.core.Groups;
import com.example.worldpack.core.ClientSide;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModInstall;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.ModUpdate;
import com.example.worldpack.core.ModpackUpdate;
import com.example.worldpack.core.ServerSettings;
import com.example.worldpack.core.Side;
import com.example.worldpack.core.ServerProperties;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.ConfigDocument;
import com.example.worldpack.core.TomlDocument;
import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.server.ServerWorlds;
import com.example.worldpack.server.ui.UiModel.Colour;
import com.example.worldpack.server.ui.UiModel.Icon;
import com.example.worldpack.server.ui.UiModel.Kind;
import com.example.worldpack.core.PackConfigs;
import com.example.worldpack.server.ui.UiModel.Line;
import com.example.worldpack.server.ui.UiModel.Row;
import com.example.worldpack.server.ui.UiModel.Screen;

import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.Locale;
import java.util.Map;

/**
 * Reads the disk and describes what the operator menu should say.
 *
 * <h2>Every screen is built from scratch</h2>
 *
 * <p>Nothing is cached, and nothing is carried over from the screen that led here except a pack
 * name. Opening a screen re-reads the profiles, re-scans {@code mods/} and re-loads the settings,
 * because the alternative is a menu offering to switch to a pack somebody deleted from the console a
 * minute ago.
 *
 * <p>That is also why {@link UiActions} re-reads everything again when a click arrives rather than
 * trusting what was on screen. A screen is a photograph, and the click comes later.
 */
public final class UiBuilder {

    /** Control keys. Sent back verbatim with a click, so they are the protocol. */
    public static final String NEW = "new";
    public static final String COPY = "copy";
    public static final String RENAME = "rename";
    public static final String DELETE = "delete";
    public static final String BACK = "back";

    /**
     * The browse screen's own controls.
     *
     * <p>Prefixed, because on that screen a row's key is a Modrinth slug and a slug is lowercase
     * letters, digits and hyphens. Without the prefix, a project called "next" would be a page
     * button, which is the kind of collision that shows up once and is never reproducible.
     */
    public static final String SEARCH = "!search";
    public static final String PREV = "!prev";
    public static final String NEXT = "!next";

    /** The row on a pack's mod list that opens Modrinth. */
    public static final String GET_MODS = "!getmods";
    /** Look for newer builds of what is already installed. */
    public static final String UPDATES = "!updates";
    /** Modrinth's modpacks, from the pack list. */
    public static final String MODPACKS = "!modpacks";
    /** Ask Modrinth again, on a screen that is already showing an answer. */
    public static final String RECHECK = "!recheck";
    /** Take the newest build of everything that has one. */
    public static final String ALL = "!all";
    /** On the updates screen: update the pack to the newest build of its modpack. */
    public static final String MODPACK_UPDATE = "!mpupdate";
    /** The same, after being told which worlds would lose saved content. */
    public static final String MODPACK_ANYWAY = "!mpanyway";
    public static final String CLOSE = "close";
    public static final String STATUS = "status";
    public static final String PENDING = "pending";
    public static final String WORLD = "world";
    public static final String CONFIRM = "confirm";
    /** Opens the list of config files a pack owns. */
    public static final String CONFIGS = "configs";
    /** The mods screen's way into the pack's server.properties settings. */
    public static final String PROPERTIES = "!props";
    /** On that screen: the loader version the pack runs on. */
    public static final String LOADER = "!loader";
    /** From the pack list to the jars no pack needs, and what can be done with them. */
    public static final String CLEANUP = "!cleanup";
    public static final String REMOVED = "!removed";
    public static final String KEEP = "!keep";
    /** The pack's one-line description, typed. */
    public static final String DESCRIBE = "describe";
    /** The folder a pack sits in, typed. Blank or "none" takes it out. */
    public static final String GROUP = "group";

    /**
     * Marks a row that opens a group rather than a pack.
     *
     * <p>Prefixed, because the rest of a pack row's key is the pack's name and a group called the
     * same as a pack would otherwise be indistinguishable from it. "!" is already how every key
     * that is not a name is spelled here.
     */
    public static final String GROUP_PREFIX = "!g:";
    public static final String CANCEL = "cancel";

    private UiBuilder() {
    }

    static LoadoutProfile find(Path gameDir, String name) {
        return Storage.loadProfiles(gameDir).stream()
                .filter(p -> p.name.equals(name)).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------- packs

    /** The pack list at the top level. */
    public static Screen packs(Path gameDir) {
        return packs(gameDir, "");
    }

    /**
     * The packs in one group, and the groups inside it.
     *
     * <h2>Why it drills in rather than showing headings</h2>
     *
     * <p>The client's pack list draws every group as a heading with its packs indented underneath,
     * which works because it scrolls. A chest has 45 slots and does not, so the same arrangement on
     * a server with a nested modpack would put the third group past the end of the window with no
     * way to reach it. Going in and out of a folder costs one click and always fits.
     *
     * <p>The group being looked at is the screen's context, so a click already carries it and
     * nothing has to be remembered between packets.
     *
     * @param group the group path being shown, or empty for the top level
     */
    public static Screen packs(Path gameDir, String group) {
        String here = Groups.normalise(group);
        List<LoadoutProfile> packs = Storage.loadProfiles(gameDir);
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        ServerSettings settings = ServerSettings.load(gameDir);
        PendingPlan pending = PendingPlan.read(gameDir);

        UiModel.Builder b = new UiModel.Builder(Kind.PACKS, here,
                here.isEmpty() ? "WorldPack" : "WorldPack - " + here);

        // The groups one level down, with how many packs are somewhere inside each. Counted over
        // the whole subtree rather than only its direct children, because "3 packs" on a folder
        // that holds two more folders and no packs of its own would be a lie by omission.
        Map<String, Integer> children = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        List<LoadoutProfile> mine = new ArrayList<>();
        for (LoadoutProfile pack : packs) {
            String path = pack.groupPath();
            if (path.equalsIgnoreCase(here)) {
                mine.add(pack);
                continue;
            }
            if (!Groups.isUnder(path, here)) continue;
            String below = Groups.relative(path, here);
            if (below == null || below.isEmpty()) continue;
            String first = Groups.segments(below).get(0);
            String child = here.isEmpty() ? first : here + Groups.SEPARATOR + first;
            children.merge(child, 1, Integer::sum);
        }

        for (Map.Entry<String, Integer> child : children.entrySet()) {
            int count = child.getValue();
            b.row(Row.of(GROUP_PREFIX + child.getKey(), Icon.PACK, Groups.leaf(child.getKey()),
                    Colour.YELLOW,
                    List.of(Line.of(count + (count == 1 ? " pack inside" : " packs inside"),
                                    Colour.GRAY),
                            Line.of("Click to open it.", Colour.YELLOW)),
                    true, false));
        }

        for (LoadoutProfile pack : mine) {
            boolean live = LoadoutApplier.matchesDisk(pack, jars);
            List<Issue> issues = DependencyChecker.check(pack, jars, null, Side.SERVER);
            boolean blocked = DependencyChecker.hasBlocking(issues);
            b.row(packRow(pack, live, blocked, issues));
        }

        if (packs.isEmpty()) {
            b.row(Row.label("", Icon.PACK_BLOCKED, "No packs yet", Colour.RED, List.of(
                    Line.of("Make one from what this server runs now.", Colour.GRAY),
                    Line.of("/worldpack create <name>", Colour.YELLOW))));
        } else if (mine.isEmpty() && children.isEmpty()) {
            b.row(Row.label("", Icon.INFO, "Nothing in this group", Colour.GRAY, List.of(
                    Line.of("Every pack that was in it has been moved or renamed.",
                            Colour.GRAY))));
        }

        if (!here.isEmpty()) {
            String up = Groups.parent(here);
            b.control(Row.of(GROUP_PREFIX + up, Icon.BACK,
                    up.isEmpty() ? "All packs" : "Up to " + Groups.leaf(up), Colour.WHITE,
                    List.of(Line.of(up.isEmpty() ? "Back to the top level."
                            : "Back to " + up + ".", Colour.GRAY)),
                    true, false));
        }

        if (pending != null && !pending.isEmpty()) {
            b.control(Row.of(PENDING, Icon.PENDING, "Switch pending: " + pending.profile,
                    Colour.YELLOW, List.of(
                            Line.of("Applied when the server restarts.", Colour.GRAY),
                            Line.of("Click to cancel it.", Colour.GRAY)),
                    true, false));
        }

        b.control(Row.of(MODPACKS, Icon.MODPACK, "Get a modpack", Colour.GREEN, List.of(
                        Line.of("Install a Modrinth modpack as a pack here,", Colour.GRAY),
                        Line.of("rather than as a whole second server.", Colour.GRAY),
                        Line.of("Its mods arrive switched off.", Colour.DARK_GRAY)),
                true, false));

        b.control(Row.of(NEW, Icon.NEW, "New pack", Colour.GREEN, List.of(
                        Line.of("From what this server is running now.", Colour.GRAY),
                        Line.of("You will be asked for a name.", Colour.GRAY)),
                true, false).asking("Name the new pack", ""));

        b.control(Row.of(CLEANUP, Icon.DELETE, "Clean up mods", Colour.WHITE, List.of(
                        Line.of("Mod files that no pack needs.", Colour.GRAY),
                        Line.of("Shows them first, and asks before deleting.", Colour.DARK_GRAY)),
                true, false));

        b.control(status(settings, packs.size()));
        b.control(Row.of(CLOSE, Icon.CLOSE, "Close", Colour.RED, List.of(), true, false));
        return b.build();
    }

    private static Row packRow(LoadoutProfile pack, boolean live, boolean blocked,
                               List<Issue> issues) {
        List<Line> lore = new ArrayList<>();
        if (!pack.description.isEmpty()) lore.add(Line.of(pack.description, Colour.GRAY));
        if (!pack.groupPath().isEmpty()) {
            lore.add(Line.of("In " + pack.groupPath(), Colour.DARK_GRAY));
        }
        lore.add(Line.of(pack.enabledMods.size() + " mod(s)", Colour.GRAY));

        // On a server a pack owns a world, and a pack without one cannot be switched to. That is the
        // first thing worth knowing about a pack in this list, so it is on the row.
        boolean noWorld = pack.serverWorld == null || pack.serverWorld.isBlank();
        lore.add(Line.of(noWorld ? "No world yet" : "World: " + pack.serverWorld,
                noWorld ? Colour.RED : Colour.GRAY));

        List<String> notes = issues.stream().filter(i -> i.severity() == Issue.Severity.INFO).map(Issue::message).toList();
        for (String note : notes) lore.add(Line.of(note, Colour.GRAY));

        boolean canSwitch = !live && !blocked;
        if (live) {
            lore.add(Line.of("This is what the server is running.", Colour.GREEN));
        } else if (blocked) {
            // Named, not counted. "3 problems" sends the reader to the console anyway.
            lore.add(Line.of("Cannot be used:", Colour.RED));
            for (Issue i : issues) {
                if (i.severity() != Issue.Severity.BLOCKING) continue;
                lore.add(Line.of("  " + i.message(), Colour.RED));
            }
        } else {
            if (issues.size() > notes.size()) {
                lore.add(Line.of(issues.size() - notes.size() + " warning(s) - /worldpack info "
                        + com.mojang.brigadier.arguments.StringArgumentType.escapeIfRequired(pack.name),
                        Colour.YELLOW));
            }
            lore.add(Line.of(noWorld
                            ? "Give it a world before switching: open it."
                            : "Switch to this pack.",
                    Colour.YELLOW));
        }
        lore.add(Line.of("Open it to edit its mods.", Colour.YELLOW));

        return Row.of(pack.name,
                blocked ? Icon.PACK_BLOCKED : live ? Icon.PACK_LIVE : Icon.PACK,
                pack.name,
                live ? Colour.GREEN : blocked ? Colour.RED : Colour.WHITE,
                lore,
                // Switching is the primary action, editing the secondary one - except on a pack that
                // cannot be switched to, where the edit is the only thing left and becomes primary.
                // A pack you cannot switch to is precisely the pack you most need to open and fix.
                canSwitch, true);
    }

    private static Row status(ServerSettings settings, int packCount) {
        boolean agent = System.getProperty(WorldPackAgent.MARKER_PROPERTY) != null;
        return Row.label(STATUS, Icon.INFO, "WorldPack", Colour.GOLD, List.of(
                Line.of(packCount + " pack(s)", Colour.GRAY),
                Line.of(agent ? "Agent installed - a switch takes one restart"
                        : "No agent - a switch takes two restarts",
                        agent ? Colour.GREEN : Colour.YELLOW),
                Line.of("In-game access: " + settings.access.label(), Colour.GRAY),
                Line.of("Countdown: " + settings.switchCountdownSeconds + "s", Colour.GRAY),
                Line.of("Everything here is also /worldpack", Colour.DARK_GRAY)));
    }

    // -------------------------------------------------------------------- mods

    /** @return null when the pack is gone, which a caller must report rather than ignore. */
    public static Screen mods(Path gameDir, String packName) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;

        // Sorted by name so a mod does not move between visits. A list whose items reshuffle every
        // time it is opened is one you have to re-read from scratch each time.
        List<ModJar> jars = new ArrayList<>(ModFolderScanner.scan(gameDir));
        jars.sort((a, b) -> a.label().compareToIgnoreCase(b.label()));
        List<Issue> issues = DependencyChecker.check(pack, jars, null, Side.SERVER);

        // Both worked out once for the whole page rather than per row. shadowed() opens every
        // nested jar of everything the pack turns on, and doing that inside the loop would open
        // them again for each row drawn.
        Map<String, List<ModJar>> ambiguous = LoadoutApplier.ambiguous(pack, jars);
        Map<String, List<ModJar>> shadowed = LoadoutApplier.shadowed(pack, jars);

        UiModel.Builder b = new UiModel.Builder(Kind.MODS, pack.name,
                pack.name + (pack.readOnly ? " (preset)" : ""));

        for (ModJar jar : jars) {
            boolean on = pack.wants(jar);
            // isProtected, NOT LoadoutProfile.pinned. They read alike and mean opposite kinds of
            // thing: pinned() is version pinning - "this pack wants THAT jar file for this id" -
            // while isProtected is "nothing may ever park this". Getting them the wrong way round
            // put WorldPack itself on the list of mods you could switch off.
            boolean locked = LoadoutApplier.isProtected(jar);
            b.row(modRow(jar, on, locked, pack.readOnly, pack.pinned(jar), ambiguous, shadowed));
        }

        if (!pack.readOnly) {
            b.control(Row.of(UPDATES, Icon.UPDATE, "Updates and versions", Colour.GREEN,
                    ModpackUpdate.slugOf(pack) == null
                            ? List.of(Line.of("Newer builds of what is already here,", Colour.GRAY),
                                    Line.of("and every other build of each.", Colour.GRAY),
                                    Line.of("Nothing is ever deleted.", Colour.DARK_GRAY))
                            : List.of(Line.of("Newer builds of the modpack this pack", Colour.GRAY),
                                    Line.of("came from, and of each mod in it.", Colour.GRAY),
                                    Line.of("Nothing is ever deleted.", Colour.DARK_GRAY)),
                    true, false));
            b.control(Row.of(GET_MODS, Icon.MOD_NEW, "Get mods from Modrinth", Colour.GREEN,
                    List.of(Line.of("Search Modrinth and add one to this pack.", Colour.GRAY),
                            Line.of("Jars arrive disabled and this server keeps running.",
                                    Colour.DARK_GRAY)),
                    true, false));
        }

        b.control(worldControl(pack));

        b.control(Row.of(COPY, Icon.COPY,
                pack.readOnly ? "Copy it to edit" : "Copy this pack", Colour.GREEN,
                List.of(Line.of(pack.readOnly
                        ? "Presets belong to the modpack and cannot be changed."
                        : "Same mods, new name, edit it freely.", Colour.GRAY)),
                true, false).asking("Name the copy", pack.name + " copy"));

        if (!pack.readOnly) {
            b.control(Row.of(RENAME, Icon.RENAME, "Rename", Colour.WHITE,
                    List.of(Line.of("The pack's name. Its mods and world are untouched.",
                            Colour.GRAY)),
                    true, false).asking("New name for " + pack.name, pack.name));
        }

        // Offered for a preset too, where renaming and editing are not. The difference is real: an
        // edit to a preset would be silently undone by the next modpack update, where deleting one
        // is somebody clearing out their own server. Three imported .worldpack files leave a list
        // of presets nobody wants, and "you may not tidy up" is not a position worth defending.
        // The client's pack list came to the same conclusion; this is the server catching up.
        b.control(Row.of(DELETE, Icon.DELETE,
                pack.readOnly ? "Delete this preset" : "Delete this pack", Colour.RED,
                pack.readOnly
                        ? List.of(Line.of("Asks first. It cannot be undone.", Colour.YELLOW),
                                Line.of("A modpack update can put it back.", Colour.GRAY),
                                Line.of("No jars change, and no world is touched.",
                                        Colour.DARK_GRAY))
                        : List.of(Line.of("Asks first. It cannot be undone.", Colour.YELLOW),
                                Line.of("No jars change, and no world is touched.",
                                        Colour.DARK_GRAY)),
                true, false));

        b.control(Row.of(CONFIGS, Icon.CONFIG_ON, "Config files", Colour.WHITE, List.of(
                        Line.of(PackConfigs.managed(gameDir, pack.name).size()
                                + " owned by this pack", Colour.GRAY),
                        Line.of("A pack's own copies go into config/ when you switch to it.",
                                Colour.DARK_GRAY)),
                true, false));

        int managed = pack.serverProperties == null ? 0 : pack.serverProperties.size();
        b.control(Row.of(PROPERTIES, Icon.SETTINGS, "Server settings", Colour.WHITE, List.of(
                        Line.of(managed == 0 ? "None set" : managed + " set by this pack",
                                managed == 0 ? Colour.DARK_GRAY : Colour.GRAY),
                        Line.of("Difficulty, gamemode, distances, pvp, motd.", Colour.DARK_GRAY)),
                true, false));

        if (!pack.readOnly) {
            b.control(Row.of(DESCRIBE, Icon.SETTINGS, "Description", Colour.WHITE, List.of(
                            Line.of(pack.description.isEmpty() ? "None set" : pack.description,
                                    pack.description.isEmpty() ? Colour.DARK_GRAY : Colour.GRAY),
                            Line.of("Type 'none' to clear it.", Colour.DARK_GRAY)),
                    true, false).asking("Description for " + pack.name, pack.description));

            b.control(Row.of(GROUP, Icon.SETTINGS, "Group", Colour.WHITE, List.of(
                            Line.of(pack.groupPath().isEmpty() ? "Not in a group"
                                    : pack.groupPath(),
                                    pack.groupPath().isEmpty() ? Colour.DARK_GRAY : Colour.GRAY),
                            Line.of("A folder to sort packs into. 'none' takes it out.",
                                    Colour.DARK_GRAY)),
                    true, false).asking("Group for " + pack.name, pack.group));
        }

        b.control(summary(pack, issues));
        b.control(Row.of(BACK, Icon.BACK, "Back to packs", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /**
     * The config files one pack owns, with everything it could own underneath.
     *
     * <p>The last thing a server operator had no way to reach. Configs have been swapped by every
     * pack switch since they existed - {@code LoadoutApplier} plans them beside the jar renames -
     * and the only interface to that was three screens on a client.
     *
     * <p>Owned files first and candidates after, rather than one alphabetical list with a marker.
     * The question being asked is "what does this pack change", and the answer to it should not
     * need reading past forty files that it does not.
     */

    /**
     * Marks a row as one of the world's own settings rather than one of the pack's.
     *
     * <p>A prefix rather than a second context field, because the two kinds of file are shown on
     * one screen and a click has to say which list it came from.
     */
    public static final String WORLD_PREFIX = "!w:";

    /**
     * The config files that belong to the save rather than to any pack.
     *
     * <p>Forge calls these SERVER configs and keeps them in {@code serverconfig/} inside the world
     * folder, which makes them the one part of a mod's configuration that is genuinely per world
     * without WorldPack doing anything. They are listed straight from disk and never adopted: a
     * pack owning a file that travels with the save would mean two owners for one file.
     *
     * <p>Listing them is also what makes editing them safe. A name arriving from a client is only
     * ever looked up in this list, so nothing off the wire is resolved against the disk.
     */
    public static List<String> worldConfigs(Path worldDir) {
        List<String> out = new ArrayList<>();
        if (worldDir == null) return out;
        Path folder = worldDir.resolve("serverconfig");
        if (!Files.isDirectory(folder)) return out;
        try (java.util.stream.Stream<Path> files = Files.list(folder)) {
            files.filter(Files::isRegularFile)
                    .map(file -> file.getFileName().toString())
                    .filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".toml"))
                    .forEach(out::add);
        } catch (IOException e) {
            return out;
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** The file behind a world row, or null when the name is not one this world actually has. */
    public static Path worldConfigFile(Path worldDir, String name) {
        if (worldDir == null || !name.startsWith(WORLD_PREFIX)) return null;
        String plain = name.substring(WORLD_PREFIX.length());
        // The allowlist is the check. Nothing here resolves a name a client chose.
        return worldConfigs(worldDir).contains(plain)
                ? worldDir.resolve("serverconfig").resolve(plain)
                : null;
    }

    /** Said on a file whose settings the menu cannot show, before anybody clicks it. */
    private static final String NOT_HERE = "Its settings can only be changed in a text editor.";

    /**
     * The copy a {@link Kind#CONFIG_EDIT} screen edits, or null when there is none to edit.
     *
     * <p>The name comes back from the client, so it is looked up among the files the pack owns and
     * never resolved: {@code ../../ops.json} is a perfectly good name for a JSON file.
     */
    public static Path configCopy(Path gameDir, Path worldDir, String packName, String file) {
        if (file.startsWith(WORLD_PREFIX)) return worldConfigFile(worldDir, file);
        return ConfigDocument.supports(file) && PackConfigs.managed(gameDir, packName).contains(file)
                ? PackConfigs.packFile(gameDir, packName, file) : null;
    }

    public static Screen configs(Path gameDir, Path worldDir, String packName) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;

        List<String> owned = PackConfigs.managed(gameDir, pack.name);
        List<String> could = new ArrayList<>(PackConfigs.candidates(gameDir, pack.name));
        could.removeAll(owned);
        could.sort(String.CASE_INSENSITIVE_ORDER);

        UiModel.Builder b = new UiModel.Builder(Kind.CONFIGS, pack.name,
                pack.name + " - config files");

        for (String file : owned) {
            boolean inside = ConfigDocument.supports(file);
            b.row(Row.of(file, Icon.CONFIG_ON, file, Colour.GREEN, List.of(
                            Line.of("This pack owns it.", Colour.GREEN),
                            Line.of("Switching to this pack puts its copy into config/.",
                                    Colour.GRAY),
                            Line.of(pack.readOnly ? "This is a preset. Copy it to edit."
                                    : "Click to hand it back.",
                                    pack.readOnly ? Colour.GOLD : Colour.YELLOW),
                            Line.of(inside ? "Right click to change its settings."
                                            : NOT_HERE,
                                    inside ? Colour.YELLOW : Colour.DARK_GRAY)),
                    !pack.readOnly, inside));
        }

        for (String file : could) {
            boolean inside = ConfigDocument.supports(file);
            List<Line> lore = new ArrayList<>();
            lore.add(Line.of("Shared - whatever is in config/ at the time.", Colour.GRAY));
            if (pack.readOnly) {
                lore.add(Line.of("This is a preset. Copy it to edit.", Colour.GOLD));
            } else {
                lore.add(Line.of("Click to give it to this pack.", Colour.YELLOW));
                lore.add(inside
                        ? Line.of("Right click to do that and change its settings.", Colour.YELLOW)
                        : Line.of(NOT_HERE, Colour.DARK_GRAY));
                lore.add(Line.of("The file is copied as it stands now.", Colour.DARK_GRAY));
            }
            b.row(Row.of(file, Icon.CONFIG_OFF, file, Colour.GRAY, lore,
                    !pack.readOnly, !pack.readOnly && inside));
        }


        for (String file : worldConfigs(worldDir)) {
            b.row(Row.of(WORLD_PREFIX + file, Icon.WORLD, file, Colour.WHITE, List.of(
                            Line.of("Belongs to this world, not to any pack.", Colour.WHITE),
                            Line.of("Every pack sees the same file while this", Colour.GRAY),
                            Line.of("world is loaded, so it is never swapped.", Colour.GRAY),
                            Line.of("Click to change its settings.", Colour.YELLOW)),
                    true, false));
        }

        if (owned.isEmpty() && could.isEmpty() && worldConfigs(worldDir).isEmpty()) {
            b.row(Row.label("none", Icon.NONE, "Nothing in config/ can be owned", Colour.GRAY,
                    List.of(Line.of("Either config/ is empty or every file is spoken for.",
                            Colour.DARK_GRAY))));
        }

        b.control(Row.of(BACK, Icon.BACK, "Back to mods", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    private static Row modRow(ModJar jar, boolean on, boolean locked, boolean readOnly,
                              boolean pinned, Map<String, List<ModJar>> ambiguous,
                              Map<String, List<ModJar>> shadowed) {
        List<Line> lore = new ArrayList<>();
        for (var mod : jar.mods()) {
            lore.add(Line.of(mod.modId() + (mod.version() == null || mod.version().isBlank()
                    ? "" : "  " + mod.version()), Colour.DARK_GRAY));
        }
        // "Not in this pack" is a lie about a jar that cannot be turned off, and it is the exact
        // lie that sends somebody looking for a bug that is not there. Kotlin For Forge ships no
        // mods.toml of its own - it is a container whose real mods live in META-INF/jarjar/ - so
        // WorldPack protects it and every pack loads it, whether or not the pack lists it. Saying
        // that plainly is the difference between "this pack is missing Kotlin" and "nothing to do
        // here".
        if (locked) {
            lore.add(Line.of("On in every pack, this one included", Colour.GOLD));
        } else {
            lore.add(Line.of(on ? "In this pack" : "Not in this pack",
                    on ? Colour.GREEN : Colour.GRAY));
        }

        // The two things that decide which jar actually loads, said on the row that is affected by
        // them rather than in a summary nobody reads. See LoadoutApplier.shadowed for why the
        // second one cannot be found any other way.
        for (String id : jar.modIds()) {
            List<ModJar> both = ambiguous.get(id.toLowerCase(Locale.ROOT));
            if (both != null) {
                boolean wins = both.get(0).enabledFileName().equals(jar.enabledFileName());
                lore.add(Line.of(wins
                        ? "Two jars provide '" + id + "'. This one wins."
                        : "Two jars provide '" + id + "'. " + both.get(0).fileName() + " wins.",
                        wins ? Colour.YELLOW : Colour.RED));
            }
            List<ModJar> pair = shadowed.get(id.toLowerCase(Locale.ROOT));
            if (pair != null && pair.get(1).enabledFileName().equals(jar.enabledFileName())) {
                lore.add(Line.of("Replaces the '" + id + "' carried inside "
                        + pair.get(0).fileName() + ".", Colour.YELLOW));
            }
        }
        for (var inside : shadowed.entrySet()) {
            if (inside.getValue().get(0).enabledFileName().equals(jar.enabledFileName())) {
                lore.add(Line.of("Carries '" + inside.getKey() + "' inside it, and "
                        + inside.getValue().get(1).fileName() + " overrules it.", Colour.YELLOW));
            }
        }

        if (pinned) {
            lore.add(Line.of("Pinned: this pack uses this file whatever else is installed.",
                    Colour.GOLD));
        }

        // Said here rather than only in /worldpack clientmods, because this is the screen where
        // somebody is deciding what goes in a pack. Known and suspected are worded differently on
        // purpose - one is the mod's own declaration, the other is read off its dependencies.
        ClientSide.Answer side = ClientSide.of(jar);
        if (side.certain()) {
            lore.add(Line.of("Client-only: it says so itself.", Colour.RED));
        } else if (side.suspect()) {
            lore.add(Line.of("Probably client-only - " + side.because() + ".", Colour.YELLOW));
        }

        if (locked) {
            lore.add(Line.of("Always on - cannot be turned off.", Colour.GOLD));
        } else if (readOnly) {
            lore.add(Line.of("This is a preset. Copy it to edit.", Colour.GOLD));
        } else {
            lore.add(Line.of(on ? "Click to remove it from this pack."
                    : "Click to add it to this pack.", Colour.YELLOW));
            // Pinning on the right button, because it is the rarer half of the same decision and
            // there is nowhere else on a chest row to put it. A jar declaring no id has nothing to
            // be pinned for, so it is not offered one.
            if (!jar.modIds().isEmpty()) {
                lore.add(Line.of(pinned ? "Right click to stop pinning it."
                        : "Right click to pin this exact file.", Colour.YELLOW));
            }
            // Said on the row rather than only in a summary somewhere: the natural expectation after
            // clicking something in a game is that something happened to the game.
            lore.add(Line.of("Takes effect on the next switch.", Colour.DARK_GRAY));
        }

        // A preset belongs to the modpack author, and a protected jar is not a choice. Both are
        // shown rather than hidden: "you cannot turn this off" is useful, "this mod does not appear
        // to exist" is not.
        // Secondary is pinning, and it is offered on exactly the rows whose lore says so - a row
        // advertising a gesture it will then refuse is worse than one that never mentioned it.
        boolean editable = !locked && !readOnly;
        // withLogo names the jar, not a picture. A chest ignores it and keeps the item icon; a
        // real screen asks the server for the logo inside that jar when it draws the row. The
        // enabled name, so that parking a mod does not change what its picture is called.
        return Row.of(jar.fileName(), locked ? Icon.MOD_LOCKED : on ? Icon.MOD_ON : Icon.MOD_OFF,
                jar.label(), locked ? Colour.GOLD : on ? Colour.GREEN : Colour.GRAY,
                lore, editable, editable && !jar.modIds().isEmpty())
                .withLogo(jar.enabledFileName());
    }

    private static Row worldControl(LoadoutProfile pack) {
        boolean none = pack.serverWorld == null || pack.serverWorld.isBlank();
        return Row.of(WORLD, none ? Icon.PACK_BLOCKED : Icon.WORLD,
                none ? "No world yet" : "World: " + pack.serverWorld,
                none ? Colour.RED : Colour.GREEN,
                List.of(Line.of(none ? "This pack cannot be switched to until it has one."
                                : "Switching to this pack loads this world.",
                                none ? Colour.YELLOW : Colour.GRAY),
                        Line.of("Click to choose.", Colour.YELLOW)),
                true, false);
    }

    private static Row summary(LoadoutProfile pack, List<Issue> issues) {
        List<Line> lore = new ArrayList<>();
        lore.add(Line.of(pack.enabledMods.size() + " mod(s) in this pack", Colour.GRAY));
        if (issues.isEmpty()) {
            lore.add(Line.of("No dependency problems.", Colour.GREEN));
        } else {
            for (Issue i : issues) {
                lore.add(Line.of(i.severity() + ": " + i.message(),
                        i.severity() == Issue.Severity.BLOCKING ? Colour.RED : Colour.YELLOW));
            }
        }
        lore.add(Line.of("Nothing changes until you switch to this pack.", Colour.DARK_GRAY));
        return Row.label(STATUS, Icon.INFO, pack.name, Colour.GOLD, lore);
    }

    // ------------------------------------------------------------------ worlds

    /** @return null when the pack is gone. */
    public static Screen worlds(Path gameDir, String packName) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;

        List<String> worlds = ServerWorlds.list(gameDir);
        String live = ServerWorlds.live(gameDir);

        UiModel.Builder b = new UiModel.Builder(Kind.WORLDS, pack.name, pack.name + " - world");

        // This pack's own worlds first, then everything else. A pack can own several - ownership
        // lives in each save's record and serverWorld is only which one boots - so the list has to
        // answer "what does this pack have" before "what else is lying around".
        List<String> mine = ServerWorlds.worldsOf(gameDir, pack.name);
        if (!mine.isEmpty()) {
            b.row(Row.label("", Icon.INFO, "Worlds of " + pack.name, Colour.GOLD, List.of(
                    Line.of("It plays the one marked in green.", Colour.GRAY),
                    Line.of("Click another to play that instead, next restart.", Colour.GRAY))));
            for (String world : mine) {
                b.row(worldRow(gameDir, world, pack, world.equals(live)));
            }
        }

        List<String> others = new ArrayList<>(worlds);
        others.removeAll(mine);
        if (!others.isEmpty()) {
            b.row(Row.label("", Icon.INFO, "Other worlds on this server", Colour.GRAY, List.of(
                    Line.of("Claim one for this pack, or leave it where it is.", Colour.GRAY))));
            for (String world : others) {
                b.row(worldRow(gameDir, world, pack, world.equals(live)));
            }
        }

        if (worlds.isEmpty()) {
            b.row(Row.label("", Icon.PACK_BLOCKED, "No worlds found", Colour.RED,
                    List.of(Line.of("Nothing in the server folder looks like a world.",
                            Colour.GRAY))));
        }

        if (!pack.readOnly) {
            b.control(Row.of(NEW, Icon.NEW, "New world", Colour.GREEN, List.of(
                            Line.of("Makes an empty folder and gives it to this pack.", Colour.GRAY),
                            Line.of("The server generates it on the next switch.", Colour.DARK_GRAY)),
                    true, false).asking("Name the world",
                    Storage.sanitise(pack.name).toLowerCase(java.util.Locale.ROOT)));
        }

        b.control(worldInfo(pack, live));
        b.control(Row.of(BACK, Icon.BACK, "Back to mods", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    private static Row worldRow(Path gameDir, String world, LoadoutProfile pack, boolean live) {
        String owner = ServerWorlds.ownerOf(gameDir, world);
        // "ours" is ownership, "active" is the one that boots. A pack can own several worlds and
        // plays exactly one of them, and conflating the two is what made this a one-world feature.
        boolean ours = owner.equals(pack.name);
        boolean active = ServerWorlds.isActive(pack, world);
        boolean taken = !owner.isBlank() && !ours;

        List<Line> lore = new ArrayList<>();
        if (live) lore.add(Line.of("Loaded right now.", Colour.GREEN));
        lore.add(Line.of(owner.isBlank() ? "No pack claims it" : "Belongs to " + owner,
                owner.isBlank() ? Colour.GRAY : Colour.WHITE));

        // The mods this save has actually booted with. The single most useful thing to know before
        // moving a world, and the reason the record is kept at all: a mod in this list that the new
        // pack leaves out has content in those chunks that will not come back.
        List<String> ever = ServerWorlds.everLoaded(gameDir, world);
        if (!ever.isEmpty()) {
            lore.add(Line.of("Has loaded " + ever.size() + " mod(s):", Colour.DARK_GRAY));
            for (int i = 0; i < Math.min(6, ever.size()); i++) {
                lore.add(Line.of("  " + ever.get(i), Colour.DARK_GRAY));
            }
            if (ever.size() > 6) {
                lore.add(Line.of("  and " + (ever.size() - 6) + " more", Colour.DARK_GRAY));
            }
        }

        if (pack.readOnly) {
            lore.add(Line.of("This is a preset. Copy it to edit.", Colour.GOLD));
        } else if (active) {
            lore.add(Line.of("This pack plays this world.", Colour.GREEN));
        } else if (taken) {
            lore.add(Line.of("Confirm to take it from " + owner + ".", Colour.YELLOW));
            lore.add(Line.of("A world only works with the mods it was made with.", Colour.RED));
        } else if (ours) {
            lore.add(Line.of("Click to play this one instead.", Colour.YELLOW));
        } else {
            lore.add(Line.of("Click to give it to this pack.", Colour.YELLOW));
        }

        // The secondary gesture means one thing or the other, never both, which is what keeps a
        // right click from being ambiguous: a world belonging to somebody else is claimed with it,
        // and any other world is deleted with it - through a confirmation, and never the live one.
        boolean canDelete = !pack.readOnly && !taken && !live;
        if (canDelete) {
            lore.add(Line.of("Right click to delete it, permanently.", Colour.RED));
        } else if (live && !pack.readOnly) {
            lore.add(Line.of("Cannot be deleted while the server is running it.", Colour.DARK_GRAY));
        }

        return Row.of(world, active ? Icon.WORLD_MINE : owner.isBlank() ? Icon.WORLD_FREE
                : Icon.WORLD_TAKEN,
                world, active ? Colour.GREEN : owner.isBlank() ? Colour.WHITE : Colour.GOLD,
                lore,
                // Left click plays it (or claims it). Right click takes it from another pack, or
                // deletes one that is ours to delete.
                !pack.readOnly && !taken, !pack.readOnly && (taken || canDelete));
    }

    private static Row worldInfo(LoadoutProfile pack, String live) {
        boolean none = pack.serverWorld == null || pack.serverWorld.isBlank();
        List<Line> lore = new ArrayList<>();
        lore.add(Line.of(none ? "No world yet" : "Plays '" + pack.serverWorld + "'",
                none ? Colour.RED : Colour.GREEN));
        if (none) lore.add(Line.of("A pack with no world cannot be switched to.", Colour.YELLOW));
        lore.add(Line.of("The server is on '" + live + "' now.", Colour.GRAY));
        lore.add(Line.of("Switching packs switches world, in one restart.", Colour.DARK_GRAY));
        return Row.label(STATUS, Icon.INFO, pack.name, Colour.GOLD, lore);
    }

    /**
     * A pack's server.properties settings, one row per key a pack may own.
     *
     * <p>Left click steps through the values and back to "not set"; a value that is typed (motd,
     * max-players) asks for it instead. Right click stops managing the key. Not set means the pack
     * leaves the file as it is, the same idea as a world's video options.
     */
    public static Screen properties(Path gameDir, String packName) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;
        boolean live = com.example.worldpack.core.PackProperties.isLive(gameDir, pack);
        UiModel.Builder b = new UiModel.Builder(Kind.PROPERTIES, pack.name, pack.name + " - server settings");
        b.row(loaderRow(gameDir, pack));
        for (String key : ServerProperties.PACK_KEYS) {
            String mine = pack.serverProperties == null ? null : pack.serverProperties.get(key);
            String now = ServerProperties.read(gameDir, key, "absent");
            List<Line> lore = new ArrayList<>();
            lore.add(mine == null ? Line.of("Not set: left as the server has it", Colour.DARK_GRAY)
                    : Line.of("This pack sets " + mine, Colour.GREEN));
            lore.add(Line.of("server.properties has " + now, Colour.GRAY));
            if (!pack.readOnly) {
                List<String> choices = ServerProperties.choices(key);
                lore.add(Line.of(choices.isEmpty() ? "Click to type a value." : "Click for the next value.",
                        Colour.YELLOW));
                if (mine != null) lore.add(Line.of("Right click: stop setting it.", Colour.YELLOW));
            } else {
                lore.add(Line.of("This is a preset. Copy it to edit.", Colour.GOLD));
            }
            Row row = Row.of(key, mine == null ? Icon.CONFIG_OFF : Icon.CONFIG_ON,
                    key + (mine == null ? "" : ": " + mine), mine == null ? Colour.WHITE : Colour.GREEN,
                    lore, !pack.readOnly, !pack.readOnly && mine != null);
            if (!pack.readOnly && ServerProperties.choices(key).isEmpty()) {
                row = row.asking(key + " for " + pack.name, mine == null ? (now.equals("absent") ? "" : now) : mine);
            }
            b.row(row);
        }
        b.control(Row.label(STATUS, Icon.INFO, "When it applies", Colour.GOLD, List.of(
                Line.of(live ? "This pack is live: at the next server start." : "When you switch to this pack.",
                        Colour.GRAY),
                Line.of("Written before the server reads the file.", Colour.DARK_GRAY),
                Line.of("Ports, online-mode, rcon and the whitelist are never touched.", Colour.DARK_GRAY))));
        b.control(Row.of(BACK, Icon.BACK, "Back to mods", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /** The loader version a pack runs on, typed: auto, host, or a version. */
    private static Row loaderRow(Path gameDir, LoadoutProfile pack) {
        PackLoader.Choice choice = PackLoader.choose(pack, ModFolderScanner.scan(gameDir));
        String set = ServerLoaders.setting(pack);
        String refused = ServerLoaders.refuses(gameDir, pack, choice);
        List<Line> lore = new ArrayList<>();
        if (refused != null) {
            for (String line : wrap(refused, 60, 5)) lore.add(Line.of(line, Colour.RED));
        } else {
            lore.add(Line.of(choice.version() == null ? "Finds a version its mods accept on the first switch."
                    : "Runs on " + choice.version() + (choice.installed() ? "" : ", installed on the first switch"), Colour.GRAY));
        }
        lore.add(Line.of("This server runs " + PackLoader.running() + "; its host starts " + PackLoader.launcher() + ".",
                Colour.DARK_GRAY));
        lore.add(pack.readOnly ? Line.of("This is a preset. Copy it to edit.", Colour.GOLD)
                : Line.of("Click to type auto, host or a version.", Colour.YELLOW));
        Row row = Row.of(LOADER, refused == null ? Icon.UPDATE : Icon.PACK_BLOCKED, ServerLoaders.name() + " version: " + set,
                refused == null ? Colour.WHITE : Colour.RED, lore, !pack.readOnly, false);
        return pack.readOnly ? row : row.asking("auto, host or a version", set);
    }

    /** The jars no pack needs, biggest first. */
    public static Screen cleanup(Path gameDir) {
        UiModel.Builder b = new UiModel.Builder(Kind.CLEANUP, "", "Clean up mods");
        List<UnusedJars.Item> spare = ServerCleanup.show(gameDir);
        for (UnusedJars.Item item : spare) {
            List<Line> lore = new ArrayList<>();
            lore.add(Line.of(ServerCleanup.readable(item.size()) + ". No pack needs it.", Colour.GRAY));
            if (item.instead() != null) {
                lore.add(Line.of("Packs use " + item.instead().enabledFileName(), Colour.DARK_GRAY));
            }
            lore.add(Line.of("Click to remove it. Asks first.", Colour.YELLOW));
            b.row(Row.of(item.jar().fileName(), Icon.MOD_OFF, item.jar().label(), Colour.WHITE, lore, true, false)
                    .withLogo(item.jar().fileName()));
        }
        if (spare.isEmpty()) {
            b.row(Row.label("", Icon.INFO, "Every mod here is needed by a pack", Colour.GREEN, List.of()));
        } else {
            b.control(Row.of(ALL, Icon.DELETE, "Remove all " + spare.size(), Colour.RED, List.of(
                            Line.of(ServerCleanup.readable(ServerCleanup.size(spare)), Colour.GRAY),
                            Line.of("Asks first.", Colour.YELLOW)),
                    true, false));
        }
        int kept = RemovedJars.list(gameDir).size();
        if (kept > 0) {
            b.control(Row.of(REMOVED, Icon.MOD_OFF, "Removed mods (" + kept + ")", Colour.WHITE, List.of(
                    Line.of("They can still come back.", Colour.GRAY)), true, false));
        }
        b.control(Row.of(BACK, Icon.BACK, "Back to packs", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /** Jars that were removed and kept: a click puts one back. */
    public static Screen removed(Path gameDir) {
        UiModel.Builder b = new UiModel.Builder(Kind.REMOVED, "", "Removed mods");
        List<RemovedJars.Kept> kept = RemovedJars.list(gameDir);
        for (RemovedJars.Kept k : kept) {
            b.row(Row.of(k.name(), Icon.MOD_OFF, k.name(), Colour.WHITE, List.of(
                    Line.of(ServerCleanup.readable(k.size()) + ". " + k.left() + ".", Colour.GRAY),
                    Line.of("Click to put it back, switched off.", Colour.YELLOW)), true, false));
        }
        if (kept.isEmpty()) b.row(Row.label("", Icon.INFO, "Nothing to put back", Colour.GRAY, List.of()));
        b.control(Row.of(BACK, Icon.BACK, "Back to clean up", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /** @param file one file name, or empty for every one the list showed */
    public static Screen confirmCleanup(Path gameDir, String file) {
        List<UnusedJars.Item> chosen = ServerCleanup.unneeded(gameDir).stream()
                .filter(i -> file.isEmpty() || i.jar().fileName().equals(file)).toList();
        if (chosen.isEmpty()) return cleanup(gameDir);
        String what = chosen.size() == 1 ? chosen.get(0).jar().label() : chosen.size() + " mods";
        UiModel.Builder b = new UiModel.Builder(Kind.CONFIRM_CLEANUP, file, "Remove " + what + "?");
        b.row(Row.label("", Icon.MOD_OFF, what, Colour.GOLD, List.of(
                Line.of(ServerCleanup.readable(ServerCleanup.size(chosen)), Colour.GRAY),
                Line.of("No pack needs " + (chosen.size() == 1 ? "it." : "them."), Colour.GRAY))));
        b.control(Row.of(CONFIRM, Icon.DELETE, "Delete now", Colour.RED, List.of(
                Line.of("Frees the space. This cannot be undone.", Colour.RED),
                Line.of("A mod you added by hand may be hard to find again.", Colour.YELLOW)), true, false));
        b.control(Row.of(KEEP, Icon.MOD_OFF, "Keep for " + RemovedJars.DAYS + " days", Colour.YELLOW, List.of(
                Line.of("Out of mods/, and you can put it back.", Colour.GRAY),
                Line.of("Deleted by itself after that.", Colour.GRAY)), true, false));
        b.control(Row.of(CANCEL, Icon.CANCEL, "Cancel", Colour.GREEN, List.of(), true, false));
        return b.build();
    }

    // ----------------------------------------------------------------- confirms

    /**
     * The page between clicking a pack and the server going down.
     *
     * <p>A misclick must not cost every player their session, which is the whole reason this screen
     * exists rather than the click switching straight away.
     */
    public static Screen confirmSwitch(Path gameDir, String packName, int playersOnline) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;
        int seconds = playersOnline > 0
                ? ServerSettings.load(gameDir).switchCountdownSeconds : 0;

        UiModel.Builder b = new UiModel.Builder(Kind.CONFIRM_SWITCH, pack.name,
                "Switch to " + pack.name + "?");
        b.row(Row.label(pack.name, Icon.PACK, pack.name, Colour.GOLD, List.of(
                Line.of(pack.enabledMods.size() + " mod(s)", Colour.GRAY),
                Line.of("World: " + pack.serverWorld, Colour.GRAY),
                versionLine(pack, ModFolderScanner.scan(gameDir)),
                Line.of("The server saves, kicks everyone, and stops.", Colour.GRAY),
                Line.of(seconds > 0 ? "Players get " + seconds + " seconds of warning."
                        : "Nobody else is online, so it happens now.", Colour.GRAY),
                Line.of("It comes back running this pack.", Colour.GRAY))));
        b.control(Row.of(CONFIRM, Icon.CONFIRM, "Switch now", Colour.GREEN, List.of(),
                true, false));
        b.control(Row.of(CANCEL, Icon.CANCEL, "Cancel", Colour.RED, List.of(), true, false));
        return b.build();
    }

    private static Line versionLine(LoadoutProfile pack, List<ModJar> jars) {
        PackLoader.Choice choice = PackLoader.choose(pack, jars);
        String name = ServerLoaders.name();
        if (choice.version() == null) return Line.of(name + ": finds and installs another version first.", Colour.YELLOW);
        return Line.of(name + " " + choice.version() + (choice.installed() ? "" : ", installed first (about a minute)"),
                choice.installed() ? Colour.GRAY : Colour.YELLOW);
    }

    /**
     * Confirming the deletion of a world.
     *
     * <p>The world's name is carried as the <b>key of the confirm row</b>, not in {@code context} -
     * a screen has one context string and it is spent on the pack, which is where cancelling has to
     * return to. It reads oddly and is worth the oddity: no delimiter to encode, nothing to parse,
     * and {@code UiActions} re-validates the name against the disk before it means anything.
     *
     * <p>What the screen shows is chosen for the decision being made. "world3" tells an operator
     * nothing; the mods it has actually booted with tell them whether this is the creative world
     * they finished with or the one the server has been running all season.
     */
    public static Screen confirmDeleteWorld(Path gameDir, String packName, String world) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;

        List<Line> lore = new ArrayList<>();
        lore.add(Line.of("The folder and everything in it goes.", Colour.RED));
        lore.add(Line.of("This cannot be undone.", Colour.RED));
        if (ServerWorlds.isActive(pack, world)) {
            lore.add(Line.of("It is the world '" + pack.name + "' plays.", Colour.YELLOW));
        }
        List<String> ever = ServerWorlds.everLoaded(gameDir, world);
        if (ever.isEmpty()) {
            lore.add(Line.of("It has never been booted.", Colour.GRAY));
        } else {
            lore.add(Line.of("It has booted with " + ever.size() + " mod(s):", Colour.GRAY));
            for (int i = 0; i < Math.min(6, ever.size()); i++) {
                lore.add(Line.of("  " + ever.get(i), Colour.DARK_GRAY));
            }
            if (ever.size() > 6) {
                lore.add(Line.of("  and " + (ever.size() - 6) + " more", Colour.DARK_GRAY));
            }
        }

        UiModel.Builder b = new UiModel.Builder(Kind.CONFIRM_DELETE_WORLD, pack.name,
                "Delete world " + world + "?");
        b.row(Row.label(world, Icon.WORLD, world, Colour.GOLD, lore));
        b.control(Row.of(world, Icon.DELETE, "Delete it forever", Colour.RED, List.of(),
                true, false));
        b.control(Row.of(CANCEL, Icon.CANCEL, "Keep it", Colour.GREEN, List.of(), true, false));
        return b.build();
    }

    /**
     * Deleting a pack is confirmed for the same reason the command asks twice: it destroys a curated
     * list that may have taken a while to build, and unlike a switch there is no restart in the way
     * to make anybody notice what they just did.
     */
    public static Screen confirmDelete(Path gameDir, String packName) {
        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;

        UiModel.Builder b = new UiModel.Builder(Kind.CONFIRM_DELETE, pack.name,
                "Delete " + pack.name + "?");
        List<Line> lore = new ArrayList<>();
        lore.add(Line.of(pack.enabledMods.size() + " mod(s)", Colour.GRAY));
        lore.add(Line.of("This cannot be undone.", Colour.RED));
        // Said only where it is true, because it is the one thing genuinely different about
        // deleting a preset rather than a pack.
        if (pack.readOnly) {
            lore.add(Line.of("It is a preset, so a modpack update can put it back.", Colour.GOLD));
        }
        lore.add(Line.of("No jars are renamed and no world is deleted.", Colour.GRAY));
        lore.add(Line.of("The world it played stays where it is.", Colour.DARK_GRAY));
        b.row(Row.label(pack.name, Icon.PACK, pack.name, Colour.GOLD, lore));
        b.control(Row.of(CONFIRM, Icon.DELETE, "Delete it", Colour.RED, List.of(), true, false));
        b.control(Row.of(CANCEL, Icon.CANCEL, "Keep it", Colour.GREEN, List.of(), true, false));
        return b.build();
    }

    // ------------------------------------------------------------------ Modrinth

    /**
     * What a page of search results looks like.
     *
     * @param results the page, or null when Modrinth could not be reached
     * @param problem a sentence to show instead of rows, or null
     */
    public static Screen browse(String context, ModrinthBrowse.Results results, String problem) {
        String[] parts = browseParts(context);
        String query = parts[1];
        String pack = parts[4];

        UiModel.Builder b = new UiModel.Builder(Kind.BROWSE, context,
                clip(query.isEmpty() ? "Get mods for " + pack
                        : "\"" + query + "\" for " + pack, 200));

        if (problem != null) {
            b.row(Row.label("", Icon.INFO, clip(problem, 200), Colour.RED, List.of()));
        } else if (results == null || results.projects().isEmpty()) {
            b.row(Row.label("", Icon.INFO,
                    "Nothing here for this loader and Minecraft version.", Colour.YELLOW,
                    List.of(Line.of("Try fewer words, or a different one.", Colour.GRAY),
                            Line.of("Mods that only work in a player's own game", Colour.DARK_GRAY),
                            Line.of("are not shown.", Colour.DARK_GRAY))));
        } else {
            for (ModrinthBrowse.Project project : results.projects()) {
                List<Line> lore = new ArrayList<>();
                if (project.description() != null && !project.description().isBlank()) {
                    lore.add(Line.of(clip(project.description(), 400), Colour.GRAY));
                }
                lore.add(Line.of("by " + project.author() + "  -  "
                        + downloads(project.downloads()) + " downloads", Colour.DARK_GRAY));
                // Declared telemetry, advertisements or paid features. Shown and never filtered
                // on: Modrinth will take the facet but not its negation, so the only honest thing
                // to do with it is put it where somebody can read it before they click.
                if (!project.disclosures().isEmpty()) {
                    lore.add(Line.of("Declares: " + String.join(", ", project.disclosures()),
                            Colour.GOLD));
                }
                lore.add(Line.of("Click for the newest build.", Colour.GREEN));
                lore.add(Line.of("Right-click to choose a version.", Colour.DARK_GRAY));
                b.row(Row.of(clip(project.slug(), 200), Icon.MOD_NEW,
                        clip(project.title(), 200), Colour.WHITE, lore, true, true)
                        .withLogo(picture(project.iconUrl()))
                        .withDetails(clip(project.slug(), 200)));
            }
        }

        b.control(Row.of(SEARCH, Icon.SEARCH, "Search Modrinth", Colour.WHITE,
                        List.of(Line.of("Type what you are looking for.", Colour.GRAY),
                                Line.of("Blank lists the popular ones.", Colour.DARK_GRAY)),
                        true, false)
                .asking("Search Modrinth", query));

        if (results != null && results.page() > 0) {
            b.control(Row.of(PREV, Icon.PAGE, "Previous page", Colour.WHITE,
                    List.of(Line.of("Page " + (results.page() + 1) + " of " + results.pages(),
                            Colour.DARK_GRAY)), true, false));
        }
        if (results != null && results.hasNext()) {
            b.control(Row.of(NEXT, Icon.PAGE, "Next page", Colour.WHITE,
                    List.of(Line.of("Page " + (results.page() + 1) + " of " + results.pages(),
                            Colour.DARK_GRAY)), true, false));
        }
        b.control(Row.of(BACK, Icon.BACK, "Back to " + pack, Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /**
     * Every build of one project that fits this loader and Minecraft version.
     *
     * <h2>Why a version list exists at all</h2>
     *
     * <p>Because "newest" is a guess, and it is wrong in the two cases people actually hit: a mod
     * whose latest release broke something they depend on, and a pack being matched to a server
     * that is running a particular build. Neither is common, which is why this is behind a
     * right-click rather than in the way of the ordinary install.
     *
     * <p>Each build says whether that exact file is already here, and this is the one screen where
     * that is worth saying. On the search list it was noise - knowing you have "some version of
     * this" helps nobody who cannot then choose a different one. Against a named build it is the
     * whole answer.
     */
    public static Screen versionList(Path gameDir, String context, List<ModrinthBrowse.Release> all) {
        String[] parts = browseParts(context);
        String slug = parts[2];
        String pack = parts[4];

        UiModel.Builder b = new UiModel.Builder(Kind.BROWSE_VERSIONS, context,
                clip("Versions of " + slug, 200));

        if (all == null || all.isEmpty()) {
            b.row(Row.label("", Icon.INFO, "No build of this fits this loader and version.",
                    Colour.YELLOW, List.of()));
        } else {
            int shown = 0;
            for (ModrinthBrowse.Release release : all) {
                if (shown++ >= 45) break;
                boolean have = ModInstall.onDisk(gameDir, release.fileName());
                List<Line> lore = new ArrayList<>();
                lore.add(Line.of(clip(release.fileName(), 400),
                        have ? Colour.DARK_GRAY : Colour.WHITE));
                lore.add(Line.of(release.stable() ? "release" : release.type(),
                        release.stable() ? Colour.GREEN : Colour.YELLOW));
                if (have) lore.add(Line.of("This exact build is already here.", Colour.DARK_GRAY));
                if (!release.requires().isEmpty()) {
                    lore.add(Line.of("Needs " + release.requires().size() + " other project(s).",
                            Colour.GRAY));
                }
                b.row(Row.of(clip(release.number(), 200), have ? Icon.MOD_ON : Icon.MOD_NEW,
                        clip(release.name(), 200), have ? Colour.DARK_GRAY : Colour.WHITE,
                        lore, true, false));
            }
        }

        b.control(Row.of(BACK, Icon.BACK, "Back to the search", Colour.WHITE, List.of(),
                true, false));
        return b.build();
    }

    /**
     * The screen shown while Modrinth is being asked something.
     *
     * <p>Every other screen in this menu is built from the disk and is therefore instant. These two
     * are not, and a menu that simply does not respond for a second and a half is a menu somebody
     * clicks again. So the wait is a screen of its own, and it keeps a way out: a network call that
     * never comes back must not be a menu nobody can leave.
     */
    public static Screen searching(String context, String what) {
        String pack = browseParts(context)[4];
        UiModel.Builder b = new UiModel.Builder(Kind.BROWSE, context, clip(what, 200));
        b.row(Row.label("", Icon.PENDING, what, Colour.GRAY,
                List.of(Line.of("This screen will change by itself.", Colour.DARK_GRAY))));
        b.control(Row.of(BACK, Icon.BACK, "Back to " + pack, Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /**
     * What installing one mod would put on this disk, named jar by jar.
     *
     * <p>Named rather than counted. "Installs 7 files" is a number; the list is the only form in
     * which somebody can notice that a mod they wanted brings a library they have views about.
     */
    public static Screen confirmInstall(Path gameDir, String context, String title,
                                        ModInstall.Plan plan) {
        String[] parts = browseParts(context);
        String pack = parts[4];

        int fetching = plan.fetching(gameDir);
        List<Line> lore = new ArrayList<>();
        for (ModrinthBrowse.Release release : plan.chain()) {
            boolean have = ModInstall.onDisk(gameDir, release.fileName());
            lore.add(Line.of(clip((have ? "have: " : "get:  ") + release.fileName(), 400),
                    have ? Colour.DARK_GRAY : Colour.WHITE));
        }
        if (plan.chain().size() > 1) {
            lore.add(Line.of("The first is what you asked for; the rest are what it needs.",
                    Colour.GRAY));
        }
        lore.add(Line.of("They arrive disabled, in pack " + pack + ".", Colour.GRAY));
        lore.add(Line.of("Nothing changes until you switch to it.", Colour.DARK_GRAY));

        UiModel.Builder b = new UiModel.Builder(Kind.CONFIRM_INSTALL, context,
                clip("Install " + title + "?", 200));
        b.row(Row.label("", Icon.MOD_NEW, fetching == 0
                        ? "Everything this needs is already here"
                        : "This downloads " + fetching + " jar(s)",
                fetching == 0 ? Colour.GREEN : Colour.GOLD, lore));
        b.control(Row.of(CONFIRM, Icon.CONFIRM,
                fetching == 0 ? "Add to " + pack : "Download and add to " + pack,
                Colour.GREEN, List.of(), true, false));
        b.control(Row.of(CANCEL, Icon.CANCEL, "Cancel", Colour.RED, List.of(), true, false));
        return b.build();
    }

    /**
     * A browse screen's whole memory, in one string.
     *
     * <p>Page, the words searched for, the project a confirmation is about, and the pack being
     * added to - in that order, and the pack last so that it can hold anything at all. The other
     * three cannot contain a tab: a page is a number, a slug is letters and hyphens, and the search
     * text comes from an anvil, which has no tab key.
     */
    public static String browseContext(int page, String query, String slug, String pack) {
        return browseContext(page, query, slug, "", pack);
    }

    /** The same, naming a particular build rather than whichever is newest. */
    public static String browseContext(int page, String query, String slug, String version,
                                       String pack) {
        // Clipped per field, not at the end. UiCodec writes a context as a 256-character string and
        // throws above that - on the server thread, while sending a packet - so a long enough
        // search for a long enough pack name was a way to make the server log a stack trace and the
        // menu stop working. Trimming the joined string instead would cut the pack name off the end
        // and leave a context that parses into the wrong pack, which is the worse failure.
        return Math.max(0, page) + "\t" + clip(query, 60)
                + "\t" + clip(slug, 80) + "\t" + clip(version, 40)
                + "\t" + clip(pack, 80);
    }

    /**
     * Cuts a string down to something the wire will take.
     *
     * <p>Everything on a browse screen came from Modrinth or from a search box, and neither is this
     * mod's to trust for length. A project title is short by convention, not by any rule this end
     * can rely on.
     */
    private static String clip(String raw, int max) {
        if (raw == null) return "";
        return raw.length() <= max ? raw : raw.substring(0, Math.max(0, max - 1)) + "\u2026";
    }

    /**
     * @return page, query, slug, version, pack - always five, whatever arrived
     *
     * <p>The pack stays last so that it alone may contain anything: the split is bounded, so
     * everything after the fourth tab is the pack name, tabs and all. The other four cannot hold
     * one - a page is a number, a slug and a version number are Modrinth's own restricted
     * alphabets, and the search text comes from an anvil, which has no tab key.
     */
    public static String[] browseParts(String context) {
        String[] parts = (context == null ? "" : context).split("\t", 5);
        String[] out = {"0", "", "", "", ""};
        System.arraycopy(parts, 0, out, 0, Math.min(parts.length, 5));
        // A number this end could not parse means a client sent something that was never on a
        // screen. Page zero is the answer, not a stack trace.
        try {
            out[0] = Integer.toString(Math.max(0, Integer.parseInt(out[0].trim())));
        } catch (NumberFormatException e) {
            out[0] = "0";
        }
        return out;
    }

    /** 12,635,693 is not a number anybody reads. 12.6M is. */
    public static String downloads(long n) {
        if (n >= 1_000_000) return String.format("%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format("%.1fk", n / 1_000.0);
        return Long.toString(n);
    }

    // ------------------------------------------------------------------ updates

    /**
     * What is installed, what the newest build of it is, and the two ways to act on that.
     *
     * <p>Every recognised mod is listed, not only the out-of-date ones. A list of just the stale
     * ones can offer an update and nothing else; this one can also offer "show me the other builds
     * of this", which is how somebody goes back to the version that worked. Both are the same
     * decision - which build should this pack use - so both are one screen.
     *
     * <p>Mods Modrinth does not recognise are simply absent. A jar built from source or taken from
     * CurseForge is an ordinary thing to have, and the only honest thing to say about it here is
     * nothing.
     */
    public static Screen updates(String context, List<ModUpdate.Available> found, String problem) {
        return updates(context, found, problem, null, null);
    }

    /**
     * The same, with the modpack the pack came from on top.
     *
     * <p>Here rather than as a control of its own on the pack screen: that screen already has more
     * controls than a chest's bottom row holds, and "a newer build of the modpack" is the same
     * question this screen asks of each mod, one level up.
     *
     * @param modpack what Modrinth says about the pack's modpack; null for a pack not installed
     *                from one, or when it was not asked
     * @param risky   a downloaded update that would leave worlds missing saved content, waiting on
     *                "Update anyway"; null otherwise
     */
    public static Screen updates(String context, List<ModUpdate.Available> found, String problem,
                                 ModpackUpdate.Check modpack, ModpackUpdate.Prepared risky) {
        String pack = updateParts(context)[1];
        UiModel.Builder b = new UiModel.Builder(Kind.UPDATES, context, "Updates for " + pack);

        boolean offerModpack = false;
        if (risky != null && risky.ok()) {
            List<Line> lore = new ArrayList<>();
            lore.add(Line.of(clip(risky.release().number() + " no longer has mods these worlds "
                    + "used:", 60), Colour.GRAY));
            risky.atRisk().forEach((world, ids) -> lore.add(Line.of(
                    clip(world + ": " + String.join(", ", ids), 60), Colour.YELLOW)));
            lore.add(Line.of("Their blocks and items would go missing there.", Colour.GRAY));
            lore.add(Line.of("Nothing has changed yet; the new files are parked.",
                    Colour.DARK_GRAY));
            b.row(Row.label("", Icon.PACK_BLOCKED, "The modpack update drops mods",
                    Colour.GOLD, lore));
        } else if (modpack != null && !modpack.ok()) {
            b.row(Row.label("", Icon.MODPACK, "Modpack", Colour.RED,
                    List.of(Line.of(clip(modpack.problem(), 60), Colour.GRAY))));
        } else if (modpack != null && modpack.upToDate()) {
            b.row(Row.label("", Icon.MODPACK, "Modpack is up to date", Colour.GREEN,
                    List.of(Line.of("Installed: " + clip(installed(modpack), 40), Colour.GRAY))));
        } else if (modpack != null) {
            offerModpack = true;
            b.row(Row.label("", Icon.MODPACK, "Modpack update: "
                            + clip(modpack.newer().get(0).number(), 40), Colour.YELLOW,
                    List.of(Line.of("Installed: " + clip(installed(modpack), 40), Colour.GRAY),
                            Line.of(modpack.newer().size() + " newer build(s).", Colour.GRAY))));
        }

        if (problem != null) {
            b.row(Row.label("", Icon.PACK_BLOCKED, "Could not ask Modrinth", Colour.RED,
                    List.of(Line.of(clip(problem, 60), Colour.GRAY))));
        }

        int stale = 0;
        for (ModUpdate.Available one : found) {
            if (one.outdated()) stale++;
            b.row(updateRow(pack, one));
        }

        if (found.isEmpty() && problem == null) {
            b.row(Row.label("", Icon.INFO, "Nothing to report", Colour.GRAY, List.of(
                    Line.of("Modrinth recognised none of the jars here,", Colour.GRAY),
                    Line.of("or none of them has a build for this version.", Colour.GRAY))));
        }

        if (risky != null && risky.ok()) {
            b.control(Row.of(MODPACK_ANYWAY, Icon.UPDATE, "Update the modpack anyway",
                    Colour.GOLD, List.of(Line.of("The worlds above lose what those mods added.",
                                    Colour.YELLOW),
                            Line.of("Takes effect on the next switch.", Colour.DARK_GRAY)),
                    true, false));
        } else if (offerModpack) {
            b.control(Row.of(MODPACK_UPDATE, Icon.MODPACK, "Update the modpack to "
                            + clip(modpack.newer().get(0).number(), 40), Colour.GREEN, List.of(
                            Line.of("Or the newest build this server's loader runs.",
                                    Colour.GRAY),
                            Line.of("Mods you added stay; ones you switched off stay off.",
                                    Colour.GRAY),
                            Line.of("Its config files replace the old ones.", Colour.GRAY),
                            Line.of("Only changed files download. Asks first if a world",
                                    Colour.DARK_GRAY),
                            Line.of("would lose content. Takes effect on the next switch.",
                                    Colour.DARK_GRAY)),
                    true, false));
        }
        if (stale > 0) {
            b.control(Row.of(ALL, Icon.UPDATE, "Update all " + stale, Colour.GREEN, List.of(
                            Line.of("Takes the newest build of every mod above", Colour.GRAY),
                            Line.of("that has one, and removes what they replace.",
                                    Colour.GRAY),
                            Line.of("Takes effect on the next switch.", Colour.DARK_GRAY)),
                    true, false));
        }
        b.control(Row.of(RECHECK, Icon.SEARCH, "Check again", Colour.WHITE,
                List.of(Line.of("Ask Modrinth once more.", Colour.GRAY)), true, false));
        b.control(Row.of(BACK, Icon.BACK, "Back", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    private static String installed(ModpackUpdate.Check check) {
        return check.current() == null ? "an unrecognised build" : check.current().number();
    }

    private static Row updateRow(String pack, ModUpdate.Available one) {
        List<Line> lore = new ArrayList<>();
        lore.add(Line.of("Installed: " + clip(one.have().versionNumber(), 40), Colour.GRAY));
        if (one.outdated()) {
            lore.add(Line.of("Newest:    " + clip(one.newest().number(), 40), Colour.GREEN));
            lore.add(Line.of("Click to take the newest build.", Colour.YELLOW));
        } else {
            lore.add(Line.of("This is the newest build.", Colour.DARK_GRAY));
        }
        lore.add(Line.of("Right click for every build of it.", Colour.YELLOW));
        lore.add(Line.of("The build it replaces is removed.", Colour.DARK_GRAY));
        lore.add(Line.of("Takes effect on the next switch.", Colour.DARK_GRAY));

        return Row.of(one.have().jar().enabledFileName(),
                        one.outdated() ? Icon.UPDATE : Icon.MOD_ON,
                        one.label(), one.outdated() ? Colour.GREEN : Colour.GRAY,
                        lore, one.outdated(), true)
                .withLogo(one.have().jar().enabledFileName());
    }

    /**
     * Every build of one installed mod, with the one in use marked.
     *
     * <p>Newest first, as Modrinth returns them. The build currently installed is not clickable -
     * switching to what is already there is a no-op dressed up as an action, and a row that does
     * nothing is worse than a row that says why.
     */
    public static Screen modVersions(String context, String title, String haveSha1,
                                     List<ModrinthBrowse.Release> all) {
        UiModel.Builder b = new UiModel.Builder(Kind.MOD_VERSIONS, context, "Builds of " + title);

        for (ModrinthBrowse.Release release : all) {
            boolean inUse = release.sha1() != null && release.sha1().equalsIgnoreCase(haveSha1);
            List<Line> lore = new ArrayList<>();
            lore.add(Line.of(clip(release.fileName(), 60), Colour.DARK_GRAY));
            lore.add(Line.of(release.stable() ? "release" : release.type(),
                    release.stable() ? Colour.GREEN : Colour.YELLOW));
            if (inUse) {
                lore.add(Line.of("This is the one in use.", Colour.GOLD));
            } else {
                lore.add(Line.of("Click to use this build instead.", Colour.YELLOW));
                // Said here because it is the difference between this and an install: choosing a
                // named build pins it, or the newest-wins default would undo the choice.
                lore.add(Line.of("It will be pinned, so it stays chosen.", Colour.DARK_GRAY));
                lore.add(Line.of("Takes effect on the next switch.", Colour.DARK_GRAY));
            }

            b.row(Row.of(release.number(), inUse ? Icon.PIN : Icon.MOD_OFF,
                    clip(release.name(), 40), inUse ? Colour.GOLD : Colour.WHITE,
                    lore, !inUse, false));
        }

        if (all.isEmpty()) {
            b.row(Row.label("", Icon.PACK_BLOCKED, "No builds", Colour.RED, List.of(
                    Line.of("Modrinth has none for this loader and version.", Colour.GRAY))));
        }

        b.control(Row.of(BACK, Icon.BACK, "Back", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /**
     * The context for both screens: which jar is being acted on, and which pack for.
     *
     * <p>Pack last, and split with a limit, so that it alone may contain a tab. Same arrangement as
     * {@link #browseContext} and for the same reason.
     */
    public static String updateContext(String file, String pack) {
        return file + "\t" + pack;
    }

    /** @return {the jar file, the pack name} */
    public static String[] updateParts(String context) {
        String[] parts = context.split("\t", 2);
        return new String[]{parts.length > 0 ? parts[0] : "",
                parts.length > 1 ? parts[1] : ""};
    }

    // ---------------------------------------------------------------- modpacks

    /**
     * Modrinth's modpacks.
     *
     * <p>Reuses {@link #browseContext} rather than inventing a second encoding: the fields a
     * modpack search needs - which page, what was typed, which project - are exactly the fields a
     * mod search needs, and the pack field is simply unused here because a modpack becomes a pack
     * rather than joining one.
     */
    public static Screen modpacks(String context, ModrinthBrowse.Results results, String problem) {
        String[] parts = browseParts(context);
        String query = parts[1];

        UiModel.Builder b = new UiModel.Builder(Kind.MODPACKS, context, "Modpacks");

        if (problem != null) {
            // The problem is the title, not hover text: it is the one thing on this screen, and a
            // fixed "Could not ask Modrinth" over it was wrong for every problem but that one.
            b.row(Row.label("", Icon.PACK_BLOCKED, clip(problem, 120), Colour.RED, List.of()));
        }

        if (results != null) {
            for (ModrinthBrowse.Project project : results.projects()) {
                b.row(modpackRow(project));
            }
            if (results.projects().isEmpty() && problem == null) {
                b.row(Row.label("", Icon.INFO, "Nothing matched", Colour.GRAY, List.of(
                        Line.of("No modpack for this loader and Minecraft version.",
                                Colour.GRAY))));
            }
        }

        b.control(Row.of(SEARCH, Icon.SEARCH, query.isEmpty() ? "Search" : "Search: " + query,
                        Colour.WHITE,
                        List.of(Line.of("Type what to look for.", Colour.GRAY)),
                        true, false)
                .asking("Search Modrinth's modpacks", query));

        if (results != null && results.page() > 0) {
            b.control(Row.of(PREV, Icon.PAGE, "Previous page", Colour.WHITE, List.of(), true,
                    false));
        }
        if (results != null && results.hasNext()) {
            b.control(Row.of(NEXT, Icon.PAGE, "Next page", Colour.WHITE, List.of(), true, false));
        }
        b.control(Row.of(BACK, Icon.BACK, "Back", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    private static Row modpackRow(ModrinthBrowse.Project project) {
        List<Line> lore = new ArrayList<>();
        lore.add(Line.of("by " + project.author() + "  -  " + downloads(project.downloads()),
                Colour.DARK_GRAY));
        if (!project.description().isBlank()) {
            lore.add(Line.of(clip(project.description(), 60), Colour.GRAY));
        }
        if (!project.disclosures().isEmpty()) {
            lore.add(Line.of(String.join(", ", project.disclosures()), Colour.GOLD));
        }
        lore.add(Line.of("Click to install its newest build.", Colour.YELLOW));
        lore.add(Line.of("Right click to pick a build.", Colour.YELLOW));
        lore.add(Line.of("Its mods arrive switched off, in a pack.", Colour.DARK_GRAY));
        lore.add(Line.of("This server keeps running.", Colour.DARK_GRAY));

        return Row.of(project.slug(), Icon.MODPACK, clip(project.title(), 40), Colour.WHITE,
                lore, true, true).withLogo(picture(project.iconUrl()))
                .withDetails(clip(project.slug(), 200));
    }

    /**
     * A project's picture, for the real screen to fetch from Modrinth itself.
     *
     * <p>Only Modrinth's own CDN, and the client checks the same prefix before fetching: a server
     * that could name any URL here could make every operator's client fetch from wherever it
     * liked, which is an address leak dressed up as an icon.
     */
    public static String picture(String url) {
        return url != null && url.startsWith(MODRINTH_CDN) ? clip(url, 250) : "";
    }

    /** Where every Modrinth project picture lives. */
    public static final String MODRINTH_CDN = "https://cdn.modrinth.com/";

    /**
     * What an operator sees after clicking Install.
     *
     * <p>Not a "this screen will change by itself" page to wait on: the install carries on with
     * nobody watching, and its progress is on the status line of every screen, so this one says
     * so and lets them go.
     */
    public static Screen installing(String context, String what) {
        UiModel.Builder b = new UiModel.Builder(Kind.MODPACKS, context, "Installing " + clip(what, 60));
        b.row(Row.label("", Icon.PENDING, "Installing " + clip(what, 60), Colour.YELLOW, List.of(
                Line.of("Progress is shown at the bottom of the menu.", Colour.GRAY),
                Line.of("You can close this or go elsewhere; it carries on.", Colour.GRAY),
                Line.of("Its mods arrive switched off, in a new pack.", Colour.DARK_GRAY))));
        b.control(Row.of(BACK, Icon.BACK, "Back", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /** The builds of one modpack. */
    public static Screen modpackVersions(String context, String title,
                                         List<ModrinthBrowse.Release> all) {
        UiModel.Builder b = new UiModel.Builder(Kind.MODPACK_VERSIONS, context,
                "Builds of " + title);

        for (ModrinthBrowse.Release release : all) {
            b.row(Row.of(release.number(), Icon.MODPACK, clip(release.name(), 40), Colour.WHITE,
                    List.of(Line.of(clip(release.fileName(), 60), Colour.DARK_GRAY),
                            Line.of(release.stable() ? "release" : release.type(),
                                    release.stable() ? Colour.GREEN : Colour.YELLOW),
                            Line.of("Click to install this build.", Colour.YELLOW)),
                    true, false));
        }
        if (all.isEmpty()) {
            b.row(Row.label("", Icon.PACK_BLOCKED, "No builds", Colour.RED, List.of(
                    Line.of("Modrinth has none for this loader and version.", Colour.GRAY))));
        }
        b.control(Row.of(BACK, Icon.BACK, "Back", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    // ------------------------------------------------------------- config edit

    /**
     * The settings inside one config file a pack owns.
     *
     * <h2>Why a chest can do this at all</h2>
     *
     * <p>Nothing here needs a text area or a scrollbar. A setting is a name, a current value and a
     * way to change it, and the menu already has all three: a row with lore, and the prompt
     * mechanism that renaming a pack uses. A boolean is simpler still - it has two states, so the
     * click toggles it and no typing happens at all.
     *
     * <p>Lists and anything else that is not a plain scalar are shown and not offered. Editing a
     * TOML array through a one-line prompt is how somebody turns a working config into a file the
     * mod refuses to parse, and a value nobody can break is worth more here than a value everybody
     * can reach.
     *
     * <p>The pack's <b>own copy</b> is edited, not the live file. That copy is what a switch puts
     * into place, so it is the one that decides what the mod sees; editing the live file instead
     * would be overwritten by the next switch and look like the edit had been thrown away.
     */
    public static Screen configEdit(Path gameDir, Path worldDir, String context) {
        String[] parts = updateParts(context);
        String file = parts[0];
        String packName = parts[1];

        LoadoutProfile pack = find(gameDir, packName);
        if (pack == null) return null;

        boolean world = file.startsWith(WORLD_PREFIX);
        UiModel.Builder b = new UiModel.Builder(Kind.CONFIG_EDIT, context,
                clip(world ? file.substring(WORLD_PREFIX.length()) : file, 40));

        Path copy = configCopy(gameDir, worldDir, pack.name, file);
        ConfigDocument doc = null;
        String problem = "The pack does not own this file any more.";
        if (copy != null && Files.isRegularFile(copy)) {
            try {
                doc = ConfigDocument.read(copy);
            } catch (IOException e) {
                problem = e instanceof java.nio.charset.CharacterCodingException
                        ? "It is not saved as plain text (UTF-8)." : "Could not read it: " + e.getMessage();
            }
        }

        if (doc == null) {
            b.row(Row.label("", Icon.PACK_BLOCKED, "Cannot be edited here", Colour.YELLOW,
                    List.of(Line.of(clip(problem, 60), Colour.GRAY),
                            Line.of(NOT_HERE, Colour.GRAY))));
        } else {
            int shown = 0;
            for (TomlDocument.Entry entry : doc.entries()) {
                if (shown++ >= 512) break;
                // A preset pack locks its own files and nothing else. The world's settings belong
                // to the save, so a preset has no say over them.
                b.row(settingRow(doc, entry, !world && pack.readOnly, world));
            }
            if (shown == 0) {
                b.row(Row.label("", Icon.INFO, "No settings in this file", Colour.GRAY,
                        List.of(Line.of("It may be all sections and comments.", Colour.GRAY))));
            }
        }

        b.control(Row.of(BACK, Icon.BACK, "Back to files", Colour.WHITE, List.of(), true, false));
        return b.build();
    }

    /** Breaks a comment on word boundaries, because lore does no wrapping of its own. */
    private static List<String> wrap(String text, int width, int maxLines) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) return out;
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split("\\s+")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > width) {
                out.add(line.toString());
                line.setLength(0);
                if (out.size() >= maxLines) return out;
            }
            if (line.length() > 0) line.append(' ');
            line.append(clip(word, width));
        }
        if (line.length() > 0 && out.size() < maxLines) out.add(line.toString());
        return out;
    }

    private static Row settingRow(ConfigDocument doc, TomlDocument.Entry entry, boolean readOnly,
                                  boolean world) {
        String now = doc.shown(entry);
        // A prompt carries 256 characters. A longer value would come back cut short.
        boolean editable = entry.editable() && now.length() <= 256;
        List<Line> lore = new ArrayList<>();
        if (!entry.section().isEmpty()) {
            lore.add(Line.of("[" + entry.section() + "]", Colour.DARK_GRAY));
        }
        // The author's own comment is the only documentation there is with the mod not loaded.
        for (String line : wrap(entry.comment(), 56, 4)) {
            lore.add(Line.of(line, Colour.GRAY));
        }
        lore.add(Line.of("Now: " + clip(now, 50), Colour.WHITE));

        boolean bool = entry.kind() == TomlDocument.Kind.BOOLEAN;
        if (readOnly) {
            lore.add(Line.of("This is a preset. Copy it to edit.", Colour.GOLD));
        } else if (bool) {
            lore.add(Line.of("Click to turn it " + (entry.asBoolean() ? "off." : "on."),
                    Colour.YELLOW));
        } else if (editable) {
            lore.add(Line.of("Click to type a new value.", Colour.YELLOW));
        } else {
            lore.add(Line.of("Too complicated to change safely from here.", Colour.DARK_GRAY));
            lore.add(Line.of("Edit the file itself for this one.", Colour.DARK_GRAY));
        }
        if (!readOnly && editable) {
            lore.add(Line.of(world ? "Takes effect when this world next loads."
                    : "Takes effect on the next switch.", Colour.DARK_GRAY));
        }

        boolean clickable = !readOnly && editable;
        Row row = Row.of(entry.qualifiedKey(),
                bool ? (entry.asBoolean() ? Icon.CONFIG_ON : Icon.CONFIG_OFF) : Icon.SETTINGS,
                clip(entry.key(), 40),
                bool ? (entry.asBoolean() ? Colour.GREEN : Colour.GRAY) : Colour.WHITE,
                lore, clickable, false);
        // A boolean has two states and therefore nothing to type. Only the others ask.
        return clickable && !bool
                ? row.asking(clip(entry.key(), 40), now)
                : row;
    }
}
