package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;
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
import java.util.stream.Stream;

/**
 * All of WorldPack's on-disk state: profiles, presets and per-world records.
 *
 * <p>Layout:
 * <pre>
 * config/worldpack/profiles/&lt;name&gt;.json   profiles the player edits
 * config/worldpack/presets/&lt;name&gt;.json    read-only profiles shipped by a modpack
 * saves/&lt;levelId&gt;/worldpack.json         one world's record, travels with the save
 * </pre>
 *
 * <p>Writes go through a temporary file and an atomic move. A half-written profile is worse than a
 * missing one, because it is the file that decides which mods load next launch.
 */
public final class Storage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final String WORLD_FILE = "worldpack.json";

    private Storage() {
    }

    public static Path configDir(Path gameDir) {
        return gameDir.resolve("config").resolve("worldpack");
    }

    public static Path profilesDir(Path gameDir) {
        return configDir(gameDir).resolve("profiles");
    }

    /**
     * Read-only profiles a modpack ships with the pack. Present from v0.1 so pack authors can
     * author presets by hand now; the picker GUI arrives in v0.2.
     */
    public static Path presetsDir(Path gameDir) {
        return configDir(gameDir).resolve("presets");
    }

    // ------------------------------------------------------------- profiles

    public static List<LoadoutProfile> loadProfiles(Path gameDir) {
        List<LoadoutProfile> out = new ArrayList<>();
        readProfilesFrom(profilesDir(gameDir), false, out);
        readProfilesFrom(presetsDir(gameDir), true, out);
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    private static void readProfilesFrom(Path dir, boolean readOnly, List<LoadoutProfile> out) {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.toList()) {
                if (!p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json")) continue;
                LoadoutProfile profile = read(p, LoadoutProfile.class);
                if (profile == null) continue;
                if (profile.name == null || profile.name.isBlank()) {
                    String f = p.getFileName().toString();
                    profile.name = f.substring(0, f.length() - ".json".length());
                }
                profile.readOnly = readOnly;
                // A preset and a profile may share a name; the editable one wins.
                if (readOnly && out.stream().anyMatch(x -> x.name.equalsIgnoreCase(profile.name))) continue;
                out.add(profile);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not list {}", dir, e);
        }
    }

    public static void saveProfile(Path gameDir, LoadoutProfile profile) {
        if (profile.readOnly) return; // presets belong to the pack, not to us
        write(profilesDir(gameDir).resolve(sanitise(profile.name) + ".json"), profile);
        // A mod this pack now names is a mod WorldPack knows about, from this moment and not from
        // the end of the next start. See NewJars#rememberPackIds for what goes wrong otherwise.
        NewJars.rememberPackIds(gameDir, profile);
    }

    /**
     * Writes a pack straight into {@code presets/}.
     *
     * <p>Separate from {@link #saveProfile}, which refuses read-only packs on purpose. This is the
     * deliberate route: promoting a pack the author built, and importing one from another instance.
     */
    public static void savePreset(Path gameDir, LoadoutProfile profile) {
        write(presetsDir(gameDir).resolve(sanitise(profile.name) + ".json"), profile);
        NewJars.rememberPackIds(gameDir, profile);
    }

    public static boolean presetExists(Path gameDir, String name) {
        return Files.isRegularFile(presetsDir(gameDir).resolve(sanitise(name) + ".json"));
    }

    /**
     * Turns a pack the author has been editing into a preset the modpack ships.
     *
     * <p>A move, not a copy. A preset and a profile of the same name would both load, so the pack
     * list would show it twice and its own name would count as taken when someone tried to build
     * from it. One pack, one file.
     *
     * <p>The adopted configs are deliberately <b>not</b> touched: they live in a folder keyed by the
     * pack's name, and the name does not change, so they carry over by staying exactly where they
     * are. This is also why the profile's file is removed directly here rather than through
     * {@link #deleteProfile}, which would take the configs with it.
     *
     * <p>Worlds are unaffected for the same reason — they reference a pack by name.
     */
    public static boolean promoteToPreset(Path gameDir, LoadoutProfile profile) {
        if (profile.readOnly) return false;
        try {
            Path preset = presetsDir(gameDir).resolve(sanitise(profile.name) + ".json");
            write(preset, profile);
            // write() reports failure by logging rather than throwing, so the preset is confirmed
            // to exist before the only other copy of this pack is removed.
            if (!Files.isRegularFile(preset)) {
                WorldPackMod.LOGGER.error("Preset '{}' was not written; the pack is left alone",
                        profile.name);
                return false;
            }
            Files.deleteIfExists(profilesDir(gameDir).resolve(sanitise(profile.name) + ".json"));
            WorldPackMod.LOGGER.info("Pack '{}' is now a preset", profile.name);
            return true;
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not promote pack '{}' to a preset", profile.name, e);
            return false;
        }
    }

    /**
     * Renames a pack, moving everything that is keyed by its name along with it.
     *
     * <p>The name is not a label, it is the key. The pack's own file, the folder holding the configs
     * it adopted, every world that plays with it, and any switch already queued all find the pack by
     * name and would find nothing after a naive rename. That is why there was no rename button for
     * so long, and why this method exists rather than a setter.
     *
     * <p>Worlds are <b>not</b> handled here — enumerating saves needs the client's level source —
     * so callers must repoint them. {@code lastProfile} is deliberately left alone: it records a
     * pack that was <em>deleted</em>, and a different pack later taking that name does not make it
     * the same pack.
     *
     * @return whether the rename happened; false when the name is unusable or already taken
     */
    public static boolean renamePack(Path gameDir, LoadoutProfile profile, String newName) {
        if (profile.readOnly) return false;
        String trimmed = newName == null ? "" : newName.trim();
        if (trimmed.isEmpty() || trimmed.equalsIgnoreCase(profile.name)) return false;
        if (sanitise(trimmed).isEmpty()) return false;
        if (nameInUse(gameDir, trimmed, profile.name)) return false;

        String oldName = profile.name;
        Path oldFile = profilesDir(gameDir).resolve(sanitise(oldName) + ".json");
        try {
            profile.name = trimmed;
            write(profilesDir(gameDir).resolve(sanitise(trimmed) + ".json"), profile);
            if (!Files.isRegularFile(profilesDir(gameDir).resolve(sanitise(trimmed) + ".json"))) {
                profile.name = oldName;
                return false;
            }
            // Only now is the old one safe to drop; write() logs failures instead of throwing.
            if (!sanitise(oldName).equalsIgnoreCase(sanitise(trimmed))) Files.deleteIfExists(oldFile);
            PackConfigs.renamePack(gameDir, oldName, trimmed);
            repointPendingPlan(gameDir, oldName, trimmed);
            WorldPackMod.LOGGER.info("Pack '{}' renamed to '{}'", oldName, trimmed);
            return true;
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not rename pack '{}' to '{}'", oldName, trimmed, e);
            return false;
        }
    }

    /** Taken by a pack or a preset: both load into one list, so either would collide. */
    public static boolean nameInUse(Path gameDir, String name) {
        return nameInUse(gameDir, name, null);
    }

    /** The same for a pack that is being renamed, whose own name and file do not count. */
    public static boolean nameInUse(Path gameDir, String name, String own) {
        return loadProfiles(gameDir).stream()
                .anyMatch(p -> !p.name.equalsIgnoreCase(own) && sameName(p.name, name));
    }

    /**
     * Whether two packs cannot both exist. Files are named without special letters, so "Caff&egrave;" and
     * "Caff&eacute;" would be one file, and saving the second would replace the first.
     */
    public static boolean sameName(String one, String other) {
        return one.equalsIgnoreCase(other.trim()) || sanitise(one).equalsIgnoreCase(sanitise(other));
    }

    /**
     * Points a queued switch at the new name.
     *
     * <p>A plan names the pack it is switching to, and the helper uses that name to find the config
     * folder. Renaming with a plan already written would otherwise leave the switch looking for a
     * pack that no longer exists, and the configs would quietly not be applied.
     */
    private static void repointPendingPlan(Path gameDir, String oldName, String newName) {
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan == null || !oldName.equalsIgnoreCase(plan.profile)) return;
        plan.profile = newName;
        try {
            plan.write(gameDir);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not repoint the queued switch to '{}'", newName, e);
        }
    }

    /**
     * Removes a preset the modpack shipped.
     *
     * <p>Separate from {@link #deleteProfile}, which refuses read-only packs on purpose - the same
     * split as {@link #saveProfile} and {@link #savePreset}. A preset is the author's, so deleting
     * one is never something the mod does on its own; this is only ever reached from a player
     * pressing Delete on a preset's row and confirming it.
     *
     * <p><b>Packs copied from it are untouched, and that is not an accident of implementation.</b>
     * Duplicating a preset writes a whole second file in {@code profiles/} and
     * {@link PackConfigs#copyPack} takes a real copy of the configs, so a copy shares nothing with
     * its original but a family resemblance. Deleting the preset therefore cannot reach them,
     * which is what makes "copy the preset, then tidy the preset away" a safe thing to do.
     *
     * <p>The one thing it cannot promise is that the file stays gone: a preset is shipped by the
     * modpack, so an update that reinstalls {@code presets/} will bring it back. That is the
     * modpack's business rather than a bug here, but it is why the confirmation says so.
     */
    public static void deletePreset(Path gameDir, LoadoutProfile preset) {
        if (!preset.readOnly) return;
        try {
            Files.deleteIfExists(presetsDir(gameDir).resolve(sanitise(preset.name) + ".json"));
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not delete preset {}", preset.name, e);
        }
        // Same reasoning as deleteProfile: the configs are keyed by the pack's name and a switch
        // consults every pack folder on disk, so leaving them behind would let a deleted preset
        // carry on voting about the packs still in use.
        PackConfigs.releaseAll(gameDir, preset.name);
        WorldPackMod.LOGGER.info("Preset '{}' deleted", preset.name);
    }

    public static void deleteProfile(Path gameDir, LoadoutProfile profile) {
        if (profile.readOnly) return;
        try {
            Files.deleteIfExists(profilesDir(gameDir).resolve(sanitise(profile.name) + ".json"));
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not delete profile {}", profile.name, e);
        }
        // A pack is more than its JSON: the configs it adopted live in their own folder, keyed by
        // the pack's name. Left behind, they are not just clutter — a switch consults every pack
        // folder on disk, so a deleted pack would keep influencing the ones still in use.
        PackConfigs.releaseAll(gameDir, profile.name);
    }

    // ---------------------------------------------------------- world records

    public static WorldRecord loadWorldRecord(Path gameDir, String levelId) {
        Path f = CoreConfig.worldFolder(gameDir, levelId).resolve(WORLD_FILE);
        WorldRecord record = read(f, WorldRecord.class);
        if (record == null) record = new WorldRecord(levelId);
        if (record.levelId == null || record.levelId.isBlank()) record.levelId = levelId;
        if (record.everLoadedMods == null) record.everLoadedMods = new java.util.LinkedHashSet<>();
        return record;
    }

    /**
     * Cuts a world loose from a pack that no longer exists, remembering which one it was.
     *
     * <p>The world is left genuinely unassigned rather than pointing at a dead name. That is the
     * whole point: if it kept the name, creating a new pack that happened to reuse it would quietly
     * adopt worlds nobody assigned to it, and the player would find a world playing with a mod set
     * they never chose for it.
     *
     * @return whether anything changed, so callers can avoid pointless writes
     */
    public static boolean orphanWorld(Path gameDir, WorldRecord record) {
        if (record.profile == null || record.profile.isBlank()) return false;
        record.lastProfile = record.profile;
        record.profile = "";
        saveWorldRecord(gameDir, record);
        WorldPackMod.LOGGER.info("World '{}' left without a pack; it was in '{}'",
                record.levelId, record.lastProfile);
        return true;
    }

    public static void saveWorldRecord(Path gameDir, WorldRecord record) {
        Path saveDir = CoreConfig.worldFolder(gameDir, record.levelId);
        if (!Files.isDirectory(saveDir)) {
            // The world was deleted or renamed under us. Dropping the write is correct: recreating
            // the folder would leave an orphan directory that shows up as a broken world.
            WorldPackMod.LOGGER.warn("Not saving the record for '{}' - its save folder is gone", record.levelId);
            return;
        }
        write(saveDir.resolve(WORLD_FILE), record);
    }

    // ------------------------------------------------------------- json i/o

    private static <T> T read(Path file, Class<T> type) {
        if (!Files.isRegularFile(file)) return null;
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return GSON.fromJson(r, type);
        } catch (IOException | JsonSyntaxException e) {
            WorldPackMod.LOGGER.error("Could not read {} - ignoring it: {}", file, e.toString());
            return null;
        }
    }

    private static void write(Path file, Object value) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(value, w);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not write {}", file, e);
        }
    }

    /** Profile names are player-typed and become file names, so strip anything a path could use. */
    public static String sanitise(String name) {
        String s = name.replaceAll("[^a-zA-Z0-9-_ ]", "_").trim();
        return s.isEmpty() ? "profile" : s;
    }
}
