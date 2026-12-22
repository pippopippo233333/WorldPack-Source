package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;

/**
 * A named set of mods, stored in {@code config/worldpack/profiles/&lt;name&gt;.json}.
 *
 * <p>Membership is recorded as <b>mod ids, not jar file names</b>, so updating a mod's jar from
 * {@code create-0.5.1.jar} to {@code create-0.5.2.jar} does not silently drop it out of every
 * profile. A jar is enabled when any mod id it provides is in {@link #enabledMods}.
 *
 * <p>A profile marked {@link #readOnly} came from the pack's {@code presets/} folder. Modpack
 * authors ship those by hand; the game never writes to them.
 */
public class LoadoutProfile {
    public String name = "";
    public String description = "";
    /**
     * Free-text category for the pack list, mirroring {@link WorldRecord#group} one level up.
     * Packs are grouped in the pack list; worlds are grouped inside a pack.
     *
     * <p>A {@code /} nests: {@code "Modded/Magic/Ars"} is a group inside a group inside a group.
     * See {@link Groups} - and note that nesting sorts the list and does nothing else, in
     * particular that a child group inherits nothing from its parent.
     */
    public String group = "";
    /**
     * File name in {@code config/worldpack/icons/}, or blank for no icon. A name and not a path, so
     * it survives the instance being moved, zipped or shared.
     */
    public String icon = "";
    /**
     * Video settings this pack asks for, or {@code null} when it does not manage them.
     *
     * <p>Lets a modpack author ship a Performance pack that actually lowers render distance, rather
     * than one that only removes mods. A world's own snapshot still wins, because it is the more
     * specific setting and the player set it deliberately.
     */
    public WorldOptionsSnapshot options = null;
    public Set<String> enabledMods = new LinkedHashSet<>();
    /**
     * Which jar to use for a mod id that more than one jar provides. Normally empty.
     *
     * <p>Packs deliberately store ids rather than file names, so that updating a jar does not drop
     * it out of every pack. That breaks down only when two jars in the same folder declare the same
     * id — two versions of one mod, which is exactly what importing another modpack produces — and
     * an id alone can no longer say which one is meant. This names the file for those cases and
     * those cases only; leave it empty and the newest version wins.
     */
    public Map<String, String> jarFor = new LinkedHashMap<>();
    /**
     * On a server, the world folder this pack owns. Blank on a client, and on a pack with no world.
     *
     * <p>A server serves one world, named by {@code level-name} in {@code server.properties}, so a
     * pack and a world are bound together on that side in a way they never are on a client: a world
     * is built by the mods it was made with, and handing it to a pack with a different mod set is
     * how a save ends up full of missing blocks. Switching packs therefore switches worlds, and a
     * pack that has not been given one <b>refuses to be switched to</b> rather than quietly
     * inheriting whatever world happens to be loaded.
     *
     * <p>Deliberately not copied by {@link #copyAs}: a copy is a new pack, and two packs pointing at
     * one world folder is the exact accident this field exists to prevent.
     */
    public String serverWorld = "";
    /**
     * Where the pack came from, when WorldPack installed it from a modpack: {@code modrinth:<slug>}.
     * Blank for a pack somebody built by hand.
     *
     * <p>Read by the modpack home page, so a pack's playtime can count toward the categories of the
     * modpack it came from, and so an installed modpack is not recommended back to its owner. A
     * label only - nothing about which mods load depends on it.
     */
    public String source = "";
    /**
     * The Modrinth version id of the modpack build this pack was installed or last updated from.
     * Blank for a hand-built pack, and for one installed before modpack updates existed - those
     * fall back to the version number in {@link #description}. See {@code ModpackUpdate}.
     */
    public String sourceVersion = "";
    /**
     * The mod ids the modpack itself brought, as opposed to ones the player added afterwards.
     *
     * <p>An update replaces exactly this set and leaves the rest of {@link #enabledMods} alone: a
     * mod the player added stays, and a modpack mod the player switched off stays off. Empty for a
     * pack installed before this existed, which an update treats as "all of it was the modpack's".
     */
    public Set<String> modpackMods = new LinkedHashSet<>();
    /**
     * Starter jar ids ({@code jar:essential}) this pack has made a choice about. One it has not stays
     * on: such jars were always-on libraries until 0.4.0TC-144, and a pack written before then must
     * not lose one just because it never listed an id that did not exist. See
     * {@link ModFolderScanner#isStarterId}.
     */
    public Set<String> decided = new LinkedHashSet<>();
    /**
     * Most memory the game may use, in MB, when WorldPack restarts it into this pack. 0 is Auto,
     * sized from the mod count, and -1 keeps the launcher's own setting: see {@link PackMemory}.
     *
     * <p>Only WorldPack's restarts can apply it. The JVM's limit is fixed when it starts, and a
     * game started from a launcher gets the launcher's. Per pack because that is where the need
     * differs: a 300-mod pack wants twice what a vanilla-plus one does.
     */
    public int memoryMb = 0;
    /**
     * The NeoForge/Forge version a WorldPack restart starts this pack on: "" is Auto, "launcher" the
     * launcher's, anything else that version. See {@link PackLoader}.
     */
    public String loaderVersion = PackLoader.AUTO;
    /**
     * A server pack's own server.properties settings, key to value; a key that is absent is not
     * managed and stays as the server has it. Only {@link ServerProperties#PACK_KEYS}. Applied
     * before the server starts, on a switch and at every start after.
     */
    public java.util.Map<String, String> serverProperties = new java.util.LinkedHashMap<>();
    public transient boolean readOnly = false;

    public LoadoutProfile() {
    }

    public LoadoutProfile(String name) {
        this.name = name;
    }

    public static LoadoutProfile fromCurrentlyLoaded(String name, List<ModJar> jars) {
        LoadoutProfile p = new LoadoutProfile(name);
        for (ModJar jar : jars) {
            if (jar.enabled()) p.enabledMods.addAll(jar.modIds());
        }
        return p;
    }

    public String groupOrDefault() {
        String path = groupPath();
        return path.isEmpty() ? "Ungrouped" : path;
    }

    /**
     * The group as a path, tidied up: {@code "Modded/Magic"}, or empty for Ungrouped.
     *
     * <p>Read rather than {@link #group} wherever the value is compared or laid out, so that a
     * hand-edited file with stray spaces or a trailing slash sorts into the same folder as one
     * typed in the settings screen. The stored field is left exactly as written.
     */
    public String groupPath() {
        return Groups.normalise(this.group);
    }

    public LoadoutProfile copyAs(String newName) {
        LoadoutProfile p = new LoadoutProfile(newName);
        p.description = description;
        p.group = group;
        p.icon = icon;
        p.options = options == null ? null : options.copy();
        p.enabledMods = new LinkedHashSet<>(enabledMods);
        p.jarFor = new LinkedHashMap<>(jarFor);
        p.source = source;
        p.sourceVersion = sourceVersion;
        p.modpackMods = new LinkedHashSet<>(modpackMods);
        p.decided = new LinkedHashSet<>(decided);
        p.memoryMb = memoryMb;
        p.loaderVersion = loaderVersion;
        p.serverProperties = serverProperties == null ? new java.util.LinkedHashMap<>()
                : new java.util.LinkedHashMap<>(serverProperties);
        // serverWorld is not copied on purpose - see the field. The copy starts with no world and
        // has to be given one before it can be switched to.
        return p;
    }

    /**
     * Aliases are consulted so a mod that renamed its id is still recognised as the one this pack
     * asked for; without that, an update would leave it switched off and reported as missing.
     */
    /** Whether this pack has explicitly pinned {@code jar} for one of the ids it provides. */
    public boolean pinned(ModJar jar) {
        if (jarFor == null || jarFor.isEmpty()) return false;
        String file = jar.enabledFileName();
        return jar.modIds().stream()
                .anyMatch(id -> file.equalsIgnoreCase(jarFor.get(id)));
    }

    public boolean wants(ModJar jar) {
        return wants(jar, canonicalEnabled(WorldPackMod.gameDir()));
    }

    /**
     * The same question, with the pack's side of it worked out in advance.
     *
     * <p>Asking it the obvious way compared every id the pack wants with every id the jar declares,
     * which for a 400-mod pack against a 519-jar folder is around two hundred thousand comparisons -
     * each of them, through the alias table, two filesystem calls. Rebuilding the pack list took
     * three seconds. Canonicalising the pack's ids once turns each jar into a couple of set lookups.
     *
     * @param canonicalWanted from {@link #canonicalEnabled}, built once per pass over the jars
     */
    public boolean wants(ModJar jar, java.util.Set<String> canonicalWanted) {
        java.nio.file.Path gameDir = WorldPackMod.gameDir();
        for (String id : jar.modIds()) {
            if (canonicalWanted.contains(ModAliases.canonical(gameDir, id))) return true;
            // A starter jar nobody has decided about stays on, as it always did.
            if (ModFolderScanner.isStarterId(id) && (decided == null || !decided.contains(id))) return true;
        }
        return false;
    }

    /** This pack's wanted ids, each reduced to the one standing for its alias group. */
    public java.util.Set<String> canonicalEnabled(java.nio.file.Path gameDir) {
        java.util.Set<String> out = new java.util.HashSet<>(enabledMods.size() * 2);
        for (String wanted : enabledMods) out.add(ModAliases.canonical(gameDir, wanted));
        return out;
    }

    public void set(ModJar jar, boolean enabled) {
        if (decided == null) decided = new LinkedHashSet<>();
        for (String id : jar.modIds()) if (ModFolderScanner.isStarterId(id)) decided.add(id);
        if (enabled) {
            enabledMods.addAll(jar.modIds());
        } else {
            jar.modIds().forEach(enabledMods::remove);
        }
    }

    /**
     * Says this pack wants <em>this</em> jar for every mod id it provides.
     *
     * <p>The counterpart to {@link #pinned}, and the reason {@link #jarFor} exists at all. Without
     * it a pack that names {@code embeddium} gets whichever installed jar has the highest version,
     * which is the right default and the wrong answer whenever the newer one is the one that breaks
     * something else in the pack.
     *
     * <p>Pinned by <b>file name</b> rather than by version, because the file is what actually gets
     * renamed. A pin whose file has since been deleted is simply not honoured - {@link #pinned}
     * matches nothing - and the newest-version default quietly takes over again, which is the
     * behaviour that does not need explaining to somebody who tidied their mods folder.
     */
    public void pin(ModJar jar) {
        for (String id : jar.modIds()) jarFor.put(id, jar.enabledFileName());
    }

    /** Drops any pin on the ids this jar provides, back to newest-version-wins. */
    public void unpin(ModJar jar) {
        for (String id : jar.modIds()) jarFor.remove(id);
    }
}
