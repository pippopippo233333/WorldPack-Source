package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import net.neoforged.fml.loading.FMLLoader;

/**
 * Moving packs, and the mods they need, between instances.
 *
 * <p>The case this exists for is not "share one pack" but <b>merge two modpacks into one
 * instance</b>. That is something a normal instance cannot do at all: two modpacks routinely want
 * different versions of the same mod, and only one copy of a jar can be live. Here they coexist,
 * because every jar not wanted by the current pack is sitting there as {@code .jar.disabled}.
 *
 * <p>So the file carries the jars. An id-only export would import a pack referencing eighty mods
 * the target instance has never had, which is a list of homework rather than a pack.
 *
 * <p>Imported packs land as <b>presets</b>, grouped under the name given at export time. The group
 * is the namespace: two modpacks both shipping a "Performance" is normal, and the group is what
 * keeps them apart in the list. Where the names genuinely collide — worlds reference a pack by name,
 * so two packs cannot actually share one — the incoming one becomes "Performance (Vault Hunters)".
 */
public final class PackTransfer {

    /** Which loader this build of WorldPack is for; the one half of a stamp that is not looked up. */
    private static final String LOADER_ID = "neoforge";

    /**
     * Bumped only for a change old readers could not survive; unknown higher versions are refused.
     *
     * <p>2 added worlds. It is a breaking bump rather than an additive one because an older reader
     * would import such a file, report success, and quietly leave every world behind - and the
     * worlds are the half of the file the player waited ten minutes for. Refusing it and saying so
     * is the only honest answer. Files at version 1 still import here exactly as before.
     */
    public static final int FORMAT_VERSION = 2;
    public static final String EXTENSION = ".worldpack";

    private static final String MANIFEST = "manifest.json";
    private static final String MODS_DIR = "mods/";
    private static final String EXTRAS_DIR = "extras/";
    private static final String WORLDS_DIR = "worlds/";

    /**
     * Never copied into or out of a save.
     *
     * <p>{@code session.lock} belongs to whoever has the world open; handing a copy one is how a
     * save arrives that Minecraft refuses to open. {@link WorldCopier} skips it for the same reason,
     * and for the same reason this is not the place to be clever about it.
     */
    private static final String SESSION_LOCK = "session.lock";

    /**
     * Folders that travel as plain files rather than as something a pack owns.
     *
     * <p>Resource packs and shader packs are not restart-scoped, several can sit side by side
     * without conflicting, and they are large. Swapping them on every switch would be expensive and
     * pointless, so they are copied in once, like the jars, and whichever one is selected stays the
     * player's business.
     */
    private static final List<String> EXTRA_ROOTS = List.of("resourcepacks", "shaderpacks");
    private static final String CONFIGS_DIR = "configs/";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private PackTransfer() {
    }

    public static Path exportsDir(Path gameDir) {
        return Storage.configDir(gameDir).resolve("exports");
    }

    // ---------------------------------------------------------------- the file's shape

    public static class Manifest {
        public int formatVersion = FORMAT_VERSION;
        /** What the player called this export; becomes the group every imported pack lands in. */
        public String exportName = "";
        public List<Mod> mods = new ArrayList<>();
        public List<Pack> packs = new ArrayList<>();
        /** Files copied in as they are: resource packs and shader packs. */
        public List<String> extras = new ArrayList<>();
        /**
         * Saves travelling with the file, empty for an export of packs alone.
         *
         * <p>Absent on every version 1 file, which is a normal state and not a fault: worlds are
         * what version 2 added.
         */
        public List<World> worlds = new ArrayList<>();
        /**
         * Who built this file, or {@code null} for anything exported before 0.2.12.
         *
         * <p>Absent is a normal state, not a corrupt one, and is reported as "unknown" rather than
         * treated as a fault.
         */
        public Author author;
        /**
         * The loader and game version this was exported on, or {@code null} for anything exported
         * before 0.3.2.
         *
         * <p>Unlike {@link #author}, this one is checkable and worth checking: a jar built for one
         * loader does not load on the other, and a jar built for one game version usually does not
         * either. Absent means "cannot tell", which is reported as such rather than assumed to
         * match.
         */
        public Platform platform;
    }

    /**
     * What was running when a file was exported.
     *
     * <p>Recorded because a {@code .worldpack} is mostly a bag of mod jars, and a mod jar is built
     * for one loader and one game version. Importing a Forge 1.20.1 export into NeoForge 1.21.1
     * copies in jars the game will refuse to load — which shows up as a broken instance rather than
     * as an obviously wrong import, so it is worth saying beforehand.
     *
     * <p>This is a warning, not a gate. Some packs are mostly configs and worlds, some mods are
     * built for both loaders, and the player knows things this check does not.
     *
     * @param loader        {@code "neoforge"} or {@code "forge"}
     * @param loaderVersion the loader's own version, for display only
     * @param minecraft     the game version, which is the half that usually decides compatibility
     */
    public record Platform(String loader, String loaderVersion, String minecraft) {

        /**
         * What a file that does not say was almost certainly built on.
         *
         * <p>Not a guess so much as a deduction: only WorldPack older than 0.3.2 wrote an unstamped
         * export, and no build older than 0.3.2 ever ran anywhere but Forge 1.20.1. So an unstamped
         * file gets judged like any other rather than waved through as unknowable — which matters,
         * because on a NeoForge game it is the mismatched case, not the harmless one.
         *
         * <p>The loader version is left blank: the deduction covers which loader and which game
         * version, and neither of those needs it.
         */
        public static final Platform LEGACY = new Platform("forge", "", "1.20.1");

        /** What a file was built on, falling back to the deduction above when it does not say. */
        public static Platform assumed(Platform stamped) {
            return stamped == null ? LEGACY : stamped;
        }

        /** What this game is, or null when the loader would not say. */
        public static Platform current() {
            try {
                var v = FMLLoader.versionInfo();
                return new Platform(LOADER_ID, v.neoForgeVersion(), v.mcVersion());
            } catch (Throwable t) {
                // Never worth failing an export over: an unstamped file is a supported state.
                return null;
            }
        }

        /**
         * Whether jars from this platform stand a chance of loading on that one.
         *
         * <p>Loader and game version only. The loader's own build number is deliberately ignored:
         * mods declare a range, and refusing 21.1.240 against 21.1.248 would warn on almost every
         * export while catching nothing.
         */
        public boolean compatibleWith(Platform other) {
            if (other == null) return true;
            return eq(loader, other.loader) && eq(minecraft, other.minecraft);
        }

        private static boolean eq(String a, String b) {
            return a != null && a.equalsIgnoreCase(b);
        }

        /** Something like "NeoForge 21.1.248, Minecraft 1.21.1", for a line the player reads. */
        public String label() {
            String name = "forge".equalsIgnoreCase(loader) ? "Forge"
                    : "neoforge".equalsIgnoreCase(loader) ? "NeoForge"
                    : loader == null || loader.isBlank() ? "?" : loader;
            StringBuilder sb = new StringBuilder(name);
            if (loaderVersion != null && !loaderVersion.isBlank()) sb.append(' ').append(loaderVersion);
            if (minecraft != null && !minecraft.isBlank()) sb.append(", Minecraft ").append(minecraft);
            return sb.toString();
        }
    }

    /**
     * The player an export says built it.
     *
     * <p><b>This is a label, not a signature.</b> Nothing here is verified and nothing here can be:
     * the manifest is a plain JSON file inside a zip, and anyone able to hand you the file is able
     * to write any name they like into it — including yours. It is worth carrying because the
     * ordinary case is not an attack but a muddle: two instances, a folder of exports, and no way
     * to tell which of them came from somewhere else. For that it is exactly enough.
     *
     * <p>What it must never become is a permission check. No code may skip a safety step because
     * the name matched, and the import path treats a matching name and a forged one identically —
     * the only difference is what the player is told before they decide.
     *
     * <p>The profile name and id, deliberately: they are the player's public Minecraft identity,
     * the one every server they join already sees. Nothing else about the account goes near a file
     * that exists to be shared.
     *
     * @param name    the Minecraft profile name at export time
     * @param uuid    the profile id, so a name change does not make a player a stranger to their own
     *                exports; blank when the game could not supply one
     * @param online  what the launcher claimed the session was. Recorded, never believed — see
     *                {@link #offlineName()} for the half of this that can actually be checked.
     */
    public record Author(String name, String uuid, boolean online) {

        /** What an offline session derives its id from, and what every offline-mode server does. */
        private static final String OFFLINE_PREFIX = "OfflinePlayer:";

        /**
         * Whether this id was derived from this name, which only an offline session's is.
         *
         * <p>An offline profile id is not issued by anyone: it is
         * {@code UUID.nameUUIDFromBytes("OfflinePlayer:" + name)}, computed locally, which is why a
         * cracked launcher can be "Notch" by typing it. Recomputing it here proves the case
         * outright — no trust in the file's own claim required.
         *
         * <p><b>This only ever proves offline, never online.</b> A launcher is free to report a
         * random id alongside any name it likes, and that is indistinguishable from a real Mojang
         * profile to anything that cannot ask Mojang. So a false answer here means "not shown to be
         * offline", which is not the same as "verified", and nothing in this class pretends
         * otherwise.
         */
        public boolean offlineName() {
            if (uuid == null || uuid.isBlank() || name == null || name.isBlank()) return false;
            try {
                UUID declared = UUID.fromString(uuid);
                UUID derived = UUID.nameUUIDFromBytes(
                        (OFFLINE_PREFIX + name).getBytes(StandardCharsets.UTF_8));
                // Version 3 is the name-based kind. Mojang issues version 4, so this catches an
                // offline id whose name has since been edited in the manifest by hand.
                return declared.equals(derived) || declared.version() == 3;
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        /** True only when nothing suggests otherwise; still not a verification. See above. */
        public boolean looksOnline() {
            return online && !offlineName();
        }

        /**
         * Whether this is the same player as {@code other}, by id where there is one.
         *
         * <p>Worth being clear about what this is for: telling your own exports from someone
         * else's in a folder of them. Between two offline accounts it compares names in an
         * expensive-looking way and proves nothing, which is exactly why the import screen says
         * "offline" out loud rather than letting a matched name speak for itself.
         */
        public boolean sameAs(Author other) {
            if (other == null) return false;
            if (uuid != null && !uuid.isBlank() && other.uuid != null && !other.uuid.isBlank()) {
                return uuid.equalsIgnoreCase(other.uuid);
            }
            return name != null && name.equalsIgnoreCase(other.name);
        }

        public String label() {
            return name == null || name.isBlank() ? "" : name;
        }
    }

    /**
     * What a {@code .worldpack} says about itself: its author and the platform it was built on.
     *
     * <p>Reads the manifest and nothing else, so it is cheap enough to call while listing a folder
     * of exports — the jars inside are never touched.
     */
    public static Stamp stampOf(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            Manifest manifest = readManifest(zip);
            if (manifest == null) return Stamp.EMPTY;
            return new Stamp(manifest.author, manifest.platform);
        } catch (IOException e) {
            return Stamp.EMPTY;
        }
    }

    /**
     * The whole manifest of a {@code .worldpack}, without touching a jar inside it.
     *
     * <p>Separate from {@link #stampOf} because a caller that wants the mod list wants all of it,
     * and opening the zip twice to get two halves of one small document would be silly.
     *
     * @return the manifest, or null when the file is unreadable or is not one of ours
     */
    public static Manifest manifestOf(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            return readManifest(zip);
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * The two things a listing can learn about a file without opening a single jar: who it says
     * built it, and what it was built on. Either may be null on an older export.
     *
     * <p>One record rather than two lookups so that listing a folder opens each zip once.
     */
    public record Stamp(Author author, Platform platform) {
        public static final Stamp EMPTY = new Stamp(null, null);
    }

    /**
     * @param sha1 how a jar the target already has is recognised, whatever it happens to be called
     *             there — the same mod is often renamed by a launcher
     */
    public record Mod(String fileName, String sha1, List<String> modIds) {
    }

    public static class Pack {
        public String name = "";
        public String description = "";
        public String icon = "";
        public Set<String> enabledMods = new LinkedHashSet<>();
        /** {@link LoadoutProfile#decided}: absent from older files, which reads as "decided nothing". */
        public Set<String> decided = new LinkedHashSet<>();
        public WorldOptionsSnapshot options;
        /**
         * Config file -> the settings this pack changed, as {@code section.key -> raw value}.
         *
         * <p>Overrides rather than whole files, because the target instance may well have a
         * different version of the mod. Replaying "populationCapMax = 60" onto whatever they have
         * works; dropping in a config file from someone else's install does not.
         */
        public Map<String, Map<String, String>> configOverrides = new LinkedHashMap<>();
        /**
         * Config files carried whole, as a fallback.
         *
         * <p>Needed because imported mods arrive switched off, so their config files do not exist in
         * the target yet and there is nothing for the overrides to be applied to. Whichever is
         * usable at import time wins.
         */
        public List<String> wholeConfigs = new ArrayList<>();
    }

    /**
     * One save travelling inside the file, folder and all.
     *
     * <p>Unlike a pack, a world cannot be described and rebuilt on the other side - it <i>is</i> its
     * region files. So this is a header for real bytes: the fields say what the world was, and
     * {@link #files} lists what to unpack out of {@code worlds/&lt;levelId&gt;/}.
     *
     * <p>What is not here is as deliberate as what is. There is no icon, for the same reason a pack
     * carries none: icons are per-instance file names and one from elsewhere would not resolve.
     * There is no {@code lastProfile} either - that field records a pack that was deleted <i>in the
     * instance the world lived in</i>, and carrying that story to a new instance would show the
     * player a warning about something that never happened to them.
     */
    public static class World {
        /** Save folder name where it was exported from; the import takes it if it is free. */
        public String levelId = "";
        /** Only for the listing on the way in - the real name lives in {@code level.dat}. */
        public String displayName = "";
        /** Name of the pack it belonged to, as that pack was called at export time. */
        public String pack = "";
        public String group = "";
        public WorldOptionsSnapshot options;
        /**
         * Every mod id the world has booted with, carried because it is the one thing that cannot
         * be worked out again later.
         *
         * <p>It is what backs the strongest warning in the mod - "this world has saved content from
         * a mod you are switching off" - and it is built up one login at a time. Dropping it would
         * hand the importing instance a world whose history looks empty, and a world with no
         * history is a world nothing will warn about.
         */
        public Set<String> everLoadedMods = new LinkedHashSet<>();
        /** Paths inside the save, relative to its folder, using {@code /}. */
        public List<String> files = new ArrayList<>();
        /** Uncompressed total, so the export screen can say what it is about to write. */
        public long bytes;
    }

    /**
     * A save the player has ticked for export.
     *
     * @param directory the save folder itself, which the client resolves; core never guesses at it
     */
    public record WorldSource(String levelId, String displayName, Path directory, WorldRecord record) {
    }

    /**
     * What a save folder weighs, for the line the export screen shows before anything is written.
     *
     * <p>Worth showing because this is the one thing in the mod that can produce a forty-gigabyte
     * file, and the moment to find that out is before the ten minutes, not after.
     */
    public static long sizeOf(Path directory) {
        if (!Files.isDirectory(directory)) return 0L;
        try (var stream = Files.walk(directory)) {
            long total = 0L;
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                try {
                    total += Files.size(file);
                } catch (IOException ignored) {
                    // A file that vanished mid-walk is not worth failing a size estimate over.
                }
            }
            return total;
        } catch (IOException e) {
            return 0L;
        }
    }

    // ---------------------------------------------------------------- export

    /**
     * @param packs   what to include; a synthetic pack may be passed for "the mods currently on",
     *                which is how an instance that has never used WorldPack exports at all
     * @param worlds  saves to carry whole, chosen one by one because they are the expensive part
     * @param author  who to record as having built it, or null to record nobody
     * @return the file written, or null on failure
     */
    public static Path export(Path gameDir, String exportName, List<LoadoutProfile> packs,
                              List<WorldSource> worlds, List<ModJar> jars,
                              boolean includeInstanceConfig, Author author) {
        Manifest manifest = new Manifest();
        manifest.exportName = exportName.trim();
        manifest.author = author;
        manifest.platform = Platform.current();

        Set<String> wantedIds = new LinkedHashSet<>();
        for (LoadoutProfile p : packs) wantedIds.addAll(p.enabledMods);

        List<ModJar> needed = jars.stream()
                // Never ourselves. A pack lists every mod it runs, and this mod is one of them, so
                // an export quietly carried a copy of WorldPack into the importing instance - which
                // already had one, of a different version. Two jars declaring `worldpack` is a
                // duplicate Forge refuses to start with, and the importer has no reason to want the
                // exporter's build in any case. The importing instance's own copy is the right one
                // by definition: it is the one doing the importing.
                .filter(j -> !j.modIds().contains(WorldPackMod.MODID))
                .filter(j -> j.modIds().stream().anyMatch(wantedIds::contains)
                        // A jar with no mods.toml is a library or a language provider. It declares
                        // no id, so no pack can name it, and leaving it behind is how the import
                        // arrives missing Kotlin support with nothing to explain why. This is the
                        // same rule LoadoutApplier uses to refuse to park them.
                        || j.mods().isEmpty())
                .toList();

        Path out = exportsDir(gameDir).resolve(Storage.sanitise(exportName) + EXTENSION);
        try {
            Files.createDirectories(out.getParent());
            Path tmp = out.resolveSibling(out.getFileName() + ".tmp");

            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(tmp))) {
                for (ModJar jar : needed) {
                    // Stored under its enabled name: whether a mod was parked in the instance it
                    // came from says nothing about how the importer wants it.
                    String name = enabledName(jar.fileName());
                    manifest.mods.add(new Mod(name, sha1(jar.path()), jar.modIds()));
                    writeFile(zip, MODS_DIR + name, jar.path());
                }
                for (LoadoutProfile p : packs) {
                    manifest.packs.add(describe(gameDir, p, zip, includeInstanceConfig));
                }
                if (includeInstanceConfig) manifest.extras.addAll(writeExtras(gameDir, zip));
                for (WorldSource world : worlds) manifest.worlds.add(writeWorld(zip, world));
                write(zip, MANIFEST, GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
            }

            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            WorldPackMod.LOGGER.info("Exported {} pack(s), {} world(s) and {} mod(s) to {}",
                    packs.size(), worlds.size(), needed.size(), out);
            return out;
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not export to {}", out, e);
            return null;
        }
    }

    /**
     * Records one pack, copying its config files into the zip as it goes.
     *
     * <p>A pack normally contributes the files it has adopted. A pack that has adopted nothing may
     * still be worth sending configs for: exporting an instance that never used WorldPack produces
     * exactly that — a pack standing for "the mods currently switched on", owning nothing — and a
     * modpack is its settings as much as its jars. Sending only the jars hands the other instance
     * the same mods running at their factory defaults, which is not the modpack.
     */
    private static Pack describe(Path gameDir, LoadoutProfile profile, ZipOutputStream zip,
                                 boolean includeInstanceConfig) throws IOException {
        Pack pack = new Pack();
        pack.name = profile.name;
        pack.description = profile.description == null ? "" : profile.description;
        pack.icon = profile.icon == null ? "" : profile.icon;
        pack.enabledMods = new LinkedHashSet<>(profile.enabledMods);
        pack.decided = profile.decided == null ? new LinkedHashSet<>() : new LinkedHashSet<>(profile.decided);
        pack.options = profile.options;

        List<String> owned = PackConfigs.managed(gameDir, profile.name);
        boolean wholeInstance = owned.isEmpty() && includeInstanceConfig;
        List<String> files = wholeInstance ? PackConfigs.candidates(gameDir, profile.name) : owned;

        for (String relative : files) {
            // An owned file is taken from the pack's own copy; an unowned one straight from
            // config/, which for a whole-instance export is the only version there is.
            Path copy = wholeInstance
                    ? PackConfigs.liveFile(gameDir, relative)
                    : PackConfigs.packFile(gameDir, profile.name, relative);
            if (!Files.isRegularFile(copy)) continue;

            Path base = PackConfigs.baseFile(gameDir, relative);
            if (relative.toLowerCase(Locale.ROOT).endsWith(".toml") && Files.isRegularFile(base)) {
                try {
                    Map<String, String> diff = TomlDocument.difference(
                            TomlDocument.read(copy), TomlDocument.read(base));
                    if (!diff.isEmpty()) pack.configOverrides.put(relative, diff);
                } catch (IOException e) {
                    WorldPackMod.LOGGER.warn("Could not read config '{}' of pack '{}'; "
                            + "sending the whole file instead", relative, profile.name, e);
                }
            }
            pack.wholeConfigs.add(relative);
            writeFile(zip, CONFIGS_DIR + Storage.sanitise(profile.name) + "/" + relative, copy);
        }
        return pack;
    }

    /**
     * Copies one save into the archive and describes it.
     *
     * <p>The whole folder goes, not a curated subset. A save is region files, player data,
     * datapacks, advancements and whatever a mod has decided to keep in there, and a list of
     * "the parts that matter" would be a list of the mods somebody happened to test with.
     *
     * <p>{@code worldpack.json} travels too, even though the import writes a fresh one over it.
     * Keeping the copy honest is worth more than saving one small file: the archive then holds the
     * save exactly as it sat on disk, which is what makes a {@code .worldpack} usable as a backup.
     */
    private static World writeWorld(ZipOutputStream zip, WorldSource source) throws IOException {
        World world = new World();
        world.levelId = source.levelId();
        world.displayName = source.displayName();
        WorldRecord record = source.record();
        if (record != null) {
            world.pack = record.profile == null ? "" : record.profile;
            world.group = record.group == null ? "" : record.group;
            world.options = record.options;
            if (record.everLoadedMods != null) world.everLoadedMods.addAll(record.everLoadedMods);
        }

        Path dir = source.directory();
        try (var stream = Files.walk(dir)) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                if (file.getFileName().toString().equalsIgnoreCase(SESSION_LOCK)) continue;
                String relative = dir.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                writeFile(zip, WORLDS_DIR + world.levelId + "/" + relative, file);
                world.files.add(relative);
                try {
                    world.bytes += Files.size(file);
                } catch (IOException ignored) {
                    // Only ever used for a size shown to the player.
                }
            }
        }
        return world;
    }

    // ---------------------------------------------------------------- import

    /**
     * @param addedMods      jars copied in, all left switched off
     * @param skippedMods    jars the instance already had, matched by content
     * @param importedPacks  the names the packs ended up with, which may not be the names they had
     * @param renamedPacks   those that had to be renamed to avoid colliding with something here
     * @param importedWorlds display names of the saves unpacked into {@code saves/}
     * @param failedWorlds   saves that could not be unpacked, and were removed again
     */
    public record Result(List<String> addedMods, List<String> skippedMods,
                         List<String> importedPacks, List<String> renamedPacks,
                         List<String> importedWorlds, List<String> failedWorlds, String error) {

        public boolean failed() {
            return error != null;
        }
    }

    /**
     * The most an import may write to disk, however small the file claiming to hold it is.
     *
     * <p>A zip's declared sizes are written by whoever built it, and the compression ratio has no
     * upper bound: a few hundred kilobytes of zeroes expands to gigabytes. Nothing else here would
     * stop that, because every extraction is a streaming copy that simply writes what it is given
     * until the stream ends.
     *
     * <p>An import is an operator action on a file they placed themselves, so this is not the sharp
     * end of the threat model - but "the server filled its disk and died" is a bad outcome to have
     * no ceiling on, and 32 GB is far above any real modpack with worlds in it.
     */
    private static final long MAX_TOTAL_BYTES = 32L * 1024L * 1024L * 1024L;

    /** Counts what an import has written, so {@link #MAX_TOTAL_BYTES} can actually be enforced. */
    static final class Budget {
        private final long ceiling;
        private long spent;

        Budget() {
            this(MAX_TOTAL_BYTES);
        }

        /**
         * A ceiling of its own, for a caller writing something smaller than a whole export.
         *
         * <p>A modpack's loose files are a few hundred megabytes at the outside, and giving them
         * the 32 GB an instance export is allowed would be handing an archive from the internet a
         * budget sized for a deliberate local operation.
         */
        Budget(long ceiling) {
            this.ceiling = ceiling;
        }

        /** @return false once the ceiling is reached, and the caller stops writing */
        boolean afford(long bytes) {
            spent += bytes;
            return spent <= ceiling;
        }
    }

    /**
     * Copies one entry out, refusing to write more than the budget allows.
     *
     * <p>Bounded as it streams rather than trusting {@link ZipEntry#getSize()}, which is a number in
     * the archive's own header and therefore says whatever its author wanted it to say.
     *
     * <p>Written beside the target and moved over it once whole. Half a jar would count as "already
     * here" at the next import and never be mended, and a jar that is there can be shared with other
     * instances, where writing into it would change it for all of them.
     *
     * @return false when the budget ran out; the target is then as it was
     */
    static boolean copyBounded(InputStream in, Path target, Budget budget)
            throws IOException {
        boolean withinBudget = true;
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            try (OutputStream out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[8192];
                int read;
                while (withinBudget && (read = in.read(buffer)) > 0) {
                    if (budget.afford(read)) out.write(buffer, 0, read);
                    else withinBudget = false;
                }
            }
            if (withinBudget) {
                try {
                    Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    // Windows will not replace a jar the game has open. The same jar needs no replacing.
                    if (!Files.isRegularFile(target) || Files.mismatch(part, target) != -1) throw e;
                }
            }
        } finally {
            Files.deleteIfExists(part);
        }
        if (!withinBudget) {
            WorldPackMod.LOGGER.error("Refusing the rest of this import: it expands to more than it may.");
        }
        return withinBudget;
    }

    public static Result importFrom(Path gameDir, Path file) {
        return importFrom(gameDir, file, new Budget());
    }

    static Result importFrom(Path gameDir, Path file, Budget budget) {
        List<String> added = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<String> imported = new ArrayList<>();
        List<String> renamed = new ArrayList<>();
        List<String> worlds = new ArrayList<>();
        List<String> failedWorlds = new ArrayList<>();

        try (ZipFile zip = new ZipFile(file.toFile())) {
            Manifest manifest = readManifest(zip);
            if (manifest == null) return fail("worldpack.import.error_unreadable");
            if (manifest.formatVersion > FORMAT_VERSION) return fail("worldpack.import.error_newer");
            // Before anything is written, not as it goes: a file rejected halfway through would
            // leave the instance holding part of an import that has already proved hostile.
            if (escapes(manifest)) {
                WorldPackMod.LOGGER.error("Refusing {}: it names a file outside the folders an "
                        + "import may write to.", file.getFileName());
                return fail("worldpack.import.error_unsafe");
            }

        Set<String> here = localHashes(gameDir);
            Path modsDir = gameDir.resolve("mods");
            Files.createDirectories(modsDir);

            for (Mod mod : manifest.mods) {
                // Exports built before this was fixed carry a copy of WorldPack itself, and
                // installing it would give this instance a second one at a different version. The
                // export side no longer includes it; this is for the files already out there.
                if (mod.modIds() != null && mod.modIds().contains(WorldPackMod.MODID)) continue;
                if (mod.sha1() != null && here.contains(mod.sha1())) {
                    skipped.add(mod.fileName());
                    continue;
                }
                ZipEntry entry = zip.getEntry(MODS_DIR + mod.fileName());
                if (entry == null) continue;
                // Everything arrives parked. An import must never change what the game loads next
                // launch: the player chose to bring a modpack in, not to start playing it.
                Path target = within(modsDir, mod.fileName() + PendingPlan.DISABLED_SUFFIX);
                if (target == null) continue;  // already refused above; belt and braces
                if (Files.exists(target) || Files.exists(modsDir.resolve(mod.fileName()))) {
                    skipped.add(mod.fileName());
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    if (!copyBounded(in, target, budget)) return fail("worldpack.import.error_huge");
                }
                added.add(mod.fileName());
            }

            // Built as the packs land, because a pack renamed on the way in takes its worlds
            // with it: a world stores its pack by name, and the name it stored is the old one.
            Map<String, String> packNames = new LinkedHashMap<>();
            for (Pack pack : manifest.packs) {
                String name = freeName(gameDir, pack.name, manifest.exportName);
                if (!name.equals(pack.name)) renamed.add(name);
                installPack(gameDir, zip, manifest, pack, name, budget);
                packNames.put(pack.name.toLowerCase(Locale.ROOT), name);
                imported.add(name);
            }

            installExtras(gameDir, zip, manifest, budget);

            if (manifest.worlds != null) {
                for (World world : manifest.worlds) {
                    String name = installWorld(gameDir, zip, world, packNames, budget);
                    if (name == null) failedWorlds.add(world.displayName);
                    else worlds.add(name);
                }
            }

            WorldPackMod.LOGGER.info("Imported {} pack(s), {} world(s) and {} mod(s) from {}",
                    imported.size(), worlds.size(), added.size(), file.getFileName());
            return new Result(added, skipped, imported, renamed, worlds, failedWorlds, null);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not import {}", file, e);
            return fail("worldpack.import.error_unreadable");
        }
    }

    private static Result fail(String key) {
        return new Result(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), key);
    }

    /**
     * Copies the instance's resource packs and shader packs in.
     *
     * <p>Only for a whole-instance export, on the same reasoning as its config: a pack that has said
     * what it owns has already answered this question, while an instance being moved wholesale means
     * everything. They are listed in the manifest so an import knows what it is unpacking without
     * walking the archive.
     */
    private static List<String> writeExtras(Path gameDir, ZipOutputStream zip) throws IOException {
        List<String> names = new ArrayList<>();
        for (String root : EXTRA_ROOTS) {
            Path dir = gameDir.resolve(root);
            if (!Files.isDirectory(dir)) continue;
            try (var stream = Files.walk(dir)) {
                for (Path file : stream.filter(Files::isRegularFile).toList()) {
                    String relative = root + "/"
                            + dir.relativize(file).toString().replace(java.io.File.separatorChar, '/');
                    writeFile(zip, EXTRAS_DIR + relative, file);
                    names.add(relative);
                }
            }
        }
        return names;
    }

    /**
     * Unpacks the resource packs and shader packs, never over one already here.
     *
     * <p>Skipping what exists rather than replacing it: a resource pack of the same name is far more
     * likely to be the one the player already had than something the import needs to win.
     */
    private static void installExtras(Path gameDir, ZipFile zip, Manifest manifest,
                                      Budget budget) {
        for (String relative : manifest.extras) {
            Path target = withinExtras(gameDir, relative);
            if (target == null || Files.exists(target)) continue;
            ZipEntry entry = zip.getEntry(EXTRAS_DIR + relative);
            if (entry == null) continue;
            try (InputStream in = zip.getInputStream(entry)) {
                Files.createDirectories(target.getParent());
                if (!copyBounded(in, target, budget)) return;
            } catch (IOException e) {
                WorldPackMod.LOGGER.warn("Could not unpack '{}': {}", relative, e.toString());
            }
        }
    }

    /** An extra must sit inside one of the folders extras are allowed to use, and nowhere else. */
    private static Path withinExtras(Path gameDir, String relative) {
        for (String root : EXTRA_ROOTS) {
            if (!relative.startsWith(root + "/")) continue;
            return within(gameDir.resolve(root), relative.substring(root.length() + 1));
        }
        return null;
    }

    /**
     * Unpacks one save into {@code saves/} and gives it a record pointing at its pack.
     *
     * <p>The folder keeps the name it had unless something here already holds it, in which case it
     * gets a free one. The name the player sees is unaffected either way: that lives in
     * {@code level.dat}, not in the folder name, so a renamed folder still shows up in the world
     * list under the name it was exported with. This is why no NBT is touched here at all.
     *
     * <p>A save that fails halfway is <b>removed</b> rather than left. A partial save folder is not
     * a partial world, it is a world that crashes the game on open or silently loses the chunks
     * that did not arrive, and it appears in the list looking perfectly normal.
     *
     * @return the world's display name once it is in, or null when nothing was left behind
     */
    private static String installWorld(Path gameDir, ZipFile zip, World world,
                                       Map<String, String> packNames, Budget budget) {
        Path saves = gameDir.resolve("saves");
        String levelId = freeLevelId(saves, world.levelId);
        Path dir = saves.resolve(levelId);
        try {
            Files.createDirectories(dir);
            for (String relative : world.files) {
                if (relative.equalsIgnoreCase(SESSION_LOCK)) continue;
                Path target = within(dir, relative);
                if (target == null) continue;  // already refused before a byte was written
                ZipEntry entry = zip.getEntry(WORLDS_DIR + world.levelId + "/" + relative);
                if (entry == null) continue;
                Files.createDirectories(target.getParent());
                try (InputStream in = zip.getInputStream(entry)) {
                    if (!copyBounded(in, target, budget)) {
                        deleteTree(dir);
                        return null;
                    }
                }
            }

            WorldRecord record = new WorldRecord(levelId);
            // The pack under the name it ended up with here, or none at all. Pointing a world at a
            // pack that was not in the file would leave it permanently warning about a missing one,
            // where being unassigned is a state the mod already knows how to offer a fix for.
            String pack = world.pack == null ? "" : packNames.getOrDefault(
                    world.pack.toLowerCase(Locale.ROOT), "");
            record.profile = pack;
            record.group = world.group == null ? "" : world.group;
            record.options = world.options;
            if (world.everLoadedMods != null) record.everLoadedMods.addAll(world.everLoadedMods);
            Storage.saveWorldRecord(gameDir, record);

            return world.displayName == null || world.displayName.isBlank()
                    ? levelId : world.displayName;
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not unpack world '{}'; removing what arrived",
                    world.levelId, e);
            deleteTree(dir);
            return null;
        }
    }

    /** A save folder name nothing here is using. */
    private static String freeLevelId(Path saves, String wanted) {
        String base = Storage.sanitise(wanted);
        if (!Files.exists(saves.resolve(base))) return base;
        for (int n = 2; ; n++) {
            String candidate = base + "-" + n;
            if (!Files.exists(saves.resolve(candidate))) return candidate;
        }
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) return;
        try {
            com.example.worldpack.loader.Folders.delete(dir);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not clean up the half-unpacked world at {}", dir, e);
        }
    }

    // ---------------------------------------------------------------- where an import may write

    /**
     * Whether this manifest names anything outside the folders an import is allowed to touch.
     *
     * <p>Every path in a {@code .worldpack} comes from whoever built it, and a zip is free to say
     * its jar is called {@code ../../../evil.jar}. Resolving that against {@code mods/} walks out of
     * the instance entirely - the classic archive-extraction hole - and would let an import drop a
     * file anywhere the player can write, a startup folder included. The file names are checked
     * against the manifest before a single byte is written.
     *
     * <p>This does not make an imported jar safe to run; nothing can. It makes the <em>import</em>
     * put files only where an import is supposed to put them, so the decision to enable a mod stays
     * the player's.
     */
    private static boolean escapes(Manifest manifest) {
        Path mods = Paths.get("mods");
        for (Mod mod : manifest.mods) {
            // A jar belongs directly in mods/, so any path separator at all is already wrong.
            if (mod.fileName() == null || mod.fileName().isBlank()) return true;
            if (mod.fileName().indexOf('/') >= 0 || mod.fileName().indexOf('\\') >= 0) return true;
            if (within(mods, mod.fileName()) == null) return true;
        }
        for (String relative : manifest.extras) {
            if (withinExtras(Paths.get("instance"), relative) == null) return true;
        }
        for (Pack pack : manifest.packs) {
            Path configs = Paths.get("configs");
            for (String relative : pack.wholeConfigs) {
                if (within(configs, relative) == null) return true;
            }
            for (String relative : pack.configOverrides.keySet()) {
                if (within(configs, relative) == null) return true;
            }
        }
        // A world is the widest hole in the file, because unlike a jar it legitimately carries a
        // whole tree of arbitrarily named files, so every one of them is checked here rather than
        // trusted to the copy loop.
        if (manifest.worlds != null) {
            Path saves = Paths.get("saves");
            for (World world : manifest.worlds) {
                if (world.levelId == null || world.levelId.isBlank()) return true;
                if (world.levelId.indexOf('/') >= 0 || world.levelId.indexOf('\\') >= 0) return true;
                Path dir = within(saves, world.levelId);
                if (dir == null) return true;
                if (world.files == null) continue;
                for (String relative : world.files) {
                    if (within(dir, relative) == null) return true;
                }
            }
        }
        return false;
    }

    /**
     * The resolved path, or {@code null} when it would land outside {@code dir}.
     *
     * <p>Normalised before comparing, so {@code a/../../b} is judged by where it ends up rather than
     * by how it is spelt. An absolute path fails the same test, because resolving one discards the
     * directory altogether.
     */
    static Path within(Path dir, String relative) {
        if (relative == null || relative.isBlank()) return null;
        try {
            Path base = dir.normalize();
            Path target = base.resolve(relative).normalize();
            return target.startsWith(base) && !target.equals(base) ? target : null;
        } catch (Exception e) {
            // An invalid path on this platform - a Windows reserved character, say - is not a path
            // we are willing to guess at.
            return null;
        }
    }

    /** Writes the pack as a preset, grouped under the export's name, with its configs beside it. */
    private static void installPack(Path gameDir, ZipFile zip, Manifest manifest, Pack pack,
                                    String name, Budget budget) throws IOException {
        LoadoutProfile profile = new LoadoutProfile(name);
        profile.description = pack.description;
        profile.group = manifest.exportName;
        // Icons are per-instance files and a name from elsewhere would not resolve; a built-in
        // icon (a block, an item, a mob face) names no file and travels as it is.
        profile.icon = IconStore.isBuiltIn(pack.icon) ? pack.icon : "";
        profile.enabledMods = new LinkedHashSet<>(pack.enabledMods);
        profile.decided = pack.decided == null ? new LinkedHashSet<>() : new LinkedHashSet<>(pack.decided);
        profile.options = pack.options;

        // Pin the exact jars this export travelled with. Without it an imported pack would share
        // every mod id with the packs already here, and "newest wins" would quietly hand it a
        // different version of a mod than the modpack it came from was built against.
        for (Mod mod : manifest.mods) {
            for (String id : mod.modIds()) {
                if (pack.enabledMods.contains(id)) profile.jarFor.put(id, mod.fileName());
            }
        }
        Storage.savePreset(gameDir, profile);

        for (String relative : pack.wholeConfigs) {
            Path target = within(PackConfigs.packDir(gameDir, name), relative);
            if (target == null) continue;  // already refused above; belt and braces
            Files.createDirectories(target.getParent());

            Map<String, String> overrides = pack.configOverrides.get(relative);
            Path local = PackConfigs.liveFile(gameDir, relative);
            if (overrides != null && Files.isRegularFile(local)) {
                // Preferred: replay the settings onto this instance's own copy, so the version of
                // the mod installed here decides everything the exporter did not deliberately set.
                TomlDocument doc = TomlDocument.read(local);
                doc.applyAll(overrides);
                doc.write(target);
                continue;
            }
            ZipEntry entry = zip.getEntry(
                    CONFIGS_DIR + Storage.sanitise(pack.name) + "/" + relative);
            if (entry == null) continue;
            try (InputStream in = zip.getInputStream(entry)) {
                if (!copyBounded(in, target, budget)) return;
            }
        }
    }

    /**
     * The name the pack can actually have here.
     *
     * <p>Left alone unless something already holds it. Prefixing every import would be noise, since
     * the group heading already says where it came from.
     */
    static String freeName(Path gameDir, String wanted, String exportName) {
        if (!Storage.nameInUse(gameDir, wanted)) return wanted;
        String qualified = wanted + " (" + exportName + ")";
        if (!Storage.nameInUse(gameDir, qualified)) return qualified;
        for (int n = 2; ; n++) {
            String candidate = qualified + " " + n;
            if (!Storage.nameInUse(gameDir, candidate)) return candidate;
        }
    }

    // ---------------------------------------------------------------- plumbing

    /** Whether everything an import reads is there: the file can be damaged, or made by anyone. */
    private static boolean complete(Manifest manifest) {
        if (manifest.mods == null || manifest.packs == null || manifest.extras == null) return false;
        for (Mod mod : manifest.mods) if (mod == null || mod.modIds() == null) return false;
        for (Pack pack : manifest.packs) {
            if (pack == null || pack.name == null || pack.name.isBlank() || pack.enabledMods == null
                    || pack.wholeConfigs == null || pack.configOverrides == null) {
                return false;
            }
        }
        if (manifest.worlds == null) return true;
        for (World world : manifest.worlds) if (world == null || world.files == null) return false;
        return true;
    }

    private static Manifest readManifest(ZipFile zip) {
        ZipEntry entry = zip.getEntry(MANIFEST);
        if (entry == null) return null;
        try (BufferedReader r = new BufferedReader(
                new java.io.InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8))) {
            Manifest manifest = GSON.fromJson(r, Manifest.class);
            return manifest != null && complete(manifest) ? manifest : null;
        } catch (IOException | com.google.gson.JsonParseException e) {
            return null;
        }
    }

    /** Content hashes of every jar already here, so the same mod is not copied in twice. */
    private static Set<String> localHashes(Path gameDir) {
        Set<String> out = new LinkedHashSet<>();
        Path mods = gameDir.resolve("mods");
        if (!Files.isDirectory(mods)) return out;
        try (var stream = Files.list(mods)) {
            for (Path p : stream.toList()) {
                if (!Files.isRegularFile(p)) continue;
                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!n.endsWith(".jar") && !n.endsWith(".jar" + PendingPlan.DISABLED_SUFFIX)) continue;
                String hash = sha1(p);
                if (hash != null) out.add(hash);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not read the mods folder while importing", e);
        }
        return out;
    }

    private static String enabledName(String fileName) {
        return fileName.endsWith(PendingPlan.DISABLED_SUFFIX)
                ? fileName.substring(0, fileName.length() - PendingPlan.DISABLED_SUFFIX.length())
                : fileName;
    }

    /**
     * A file's SHA-1, which is the identity Modrinth indexes by.
     *
     * <p>Public because {@link JoinPlan} asks the same question of jars already on disk, so a
     * download can skip what the player has. Same hash, same meaning, one implementation.
     */
    public static String sha1(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(Files.readAllBytes(file));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                    .append(Character.forDigit(b & 0xF, 16));
            return sb.toString();
        } catch (IOException | NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static void write(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        OutputStream out = zip;
        out.write(bytes);
        zip.closeEntry();
    }

    /**
     * Copies a file into the archive without holding it in memory.
     *
     * <p>Used for everything whose size is not known to be small. A large modpack is the normal case
     * rather than the edge one - jars run to hundreds of megabytes together, and a single folder
     * resource pack can be larger than all of them - and reading each file whole would make the
     * export fail on exactly the packs most worth exporting.
     */
    private static void writeFile(ZipOutputStream zip, String name, Path file) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        Files.copy(file, zip);
        zip.closeEntry();
    }
}
