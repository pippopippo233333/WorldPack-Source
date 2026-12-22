package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How long each pack has been played, for the home page's recommendations.
 *
 * <h2>Two sources, and why neither is enough alone</h2>
 *
 * <p><b>Singleplayer</b> time is read from Minecraft's own statistics, which every world keeps in
 * {@code stats/<player>.json} as {@code minecraft:play_time} (ticks). That is free, exact, and
 * covers everything played before WorldPack measured anything. Worlds belong to packs through their
 * {@link WorldRecord}, so a pack's time is the sum over its worlds.
 *
 * <p><b>Servers</b> keep no statistics on the player's machine, so WorldPack measures that itself
 * ({@link HomeData#played}): the minutes between joining and leaving, credited to whichever pack
 * was loaded. Singleplayer sessions are deliberately <em>not</em> timed as well - they are already
 * in the world statistics, and adding them twice would make every singleplayer pack look twice as
 * loved as a server one.
 *
 * <p>When a pack was last played is the later of its last timed session and the newest
 * {@code level.dat} of its worlds - the game rewrites that file whenever the world is saved, which
 * makes its date a good stand-in for "last played" without reading NBT.
 */
public final class Playtime {

    /** One pack's total. */
    public record Total(String pack, long minutes, long lastDay, long firstSeen) {
    }

    private Playtime() {
    }

    /**
     * Every pack's time.
     *
     * @param savesDir the client's {@code saves/} folder
     * @return by pack name, lower-cased; packs never played are absent unless the player data
     *         knows them
     */
    public static Map<String, Total> all(Path gameDir, Path savesDir, HomeData.Player player) {
        Map<String, long[]> sums = new LinkedHashMap<>(); // minutes, lastDay
        Map<String, String> names = new LinkedHashMap<>();

        if (Files.isDirectory(savesDir)) {
            try (DirectoryStream<Path> worlds = Files.newDirectoryStream(savesDir)) {
                for (Path world : worlds) {
                    if (!Files.isDirectory(world)) continue;
                    String levelId = world.getFileName().toString();
                    WorldRecord record = Storage.loadWorldRecord(gameDir, levelId);
                    String pack = record == null ? "" : record.profile;
                    if (pack == null || pack.isBlank()) continue;
                    String key = pack.toLowerCase(java.util.Locale.ROOT);
                    names.putIfAbsent(key, pack);
                    long[] sum = sums.computeIfAbsent(key, k -> new long[2]);
                    sum[0] += worldMinutes(world);
                    sum[1] = Math.max(sum[1], lastSavedDay(world));
                }
            } catch (IOException e) {
                WorldPackMod.LOGGER.debug("Could not list saves for playtime: {}", e.toString());
            }
        }

        for (Map.Entry<String, HomeData.PackTime> e : player.packs.entrySet()) {
            String key = e.getKey().toLowerCase(java.util.Locale.ROOT);
            names.putIfAbsent(key, e.getKey());
            long[] sum = sums.computeIfAbsent(key, k -> new long[2]);
            sum[0] += e.getValue().serverMinutes;
            sum[1] = Math.max(sum[1], e.getValue().lastDay);
        }

        Map<String, Total> out = new LinkedHashMap<>();
        for (Map.Entry<String, long[]> e : sums.entrySet()) {
            HomeData.PackTime t = null;
            for (Map.Entry<String, HomeData.PackTime> p : player.packs.entrySet()) {
                if (p.getKey().equalsIgnoreCase(e.getKey())) t = p.getValue();
            }
            out.put(e.getKey(), new Total(names.get(e.getKey()), e.getValue()[0],
                    e.getValue()[1], t == null ? 0 : t.firstSeen));
        }
        return out;
    }

    /**
     * The minutes recorded in one world's statistics. The largest single file, because a world
     * played on a LAN keeps one per player and only one of them is the person at this machine.
     */
    static long worldMinutes(Path world) {
        Path stats = world.resolve("stats");
        if (!Files.isDirectory(stats)) return 0;
        long best = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(stats, "*.json")) {
            for (Path file : files) best = Math.max(best, ticks(file));
        } catch (IOException e) {
            return 0;
        }
        return best / 20 / 60;
    }

    private static long ticks(Path file) {
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(r);
            if (!root.isJsonObject()) return 0;
            JsonElement stats = root.getAsJsonObject().get("stats");
            if (stats == null || !stats.isJsonObject()) return 0;
            JsonElement custom = stats.getAsJsonObject().get("minecraft:custom");
            if (custom == null || !custom.isJsonObject()) return 0;
            JsonObject c = custom.getAsJsonObject();
            // Renamed in 1.17; a world first played before that may still carry the old key.
            for (String key : new String[]{"minecraft:play_time", "minecraft:play_one_minute"}) {
                JsonElement v = c.get(key);
                if (v != null && v.isJsonPrimitive()) return v.getAsLong();
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Unreadable stats file {}: {}", file, e.toString());
        }
        return 0;
    }

    private static long lastSavedDay(Path world) {
        try {
            Path level = world.resolve("level.dat");
            if (!Files.isRegularFile(level)) return 0;
            return Files.getLastModifiedTime(level).toInstant()
                    .atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay();
        } catch (IOException e) {
            return 0;
        }
    }
}
