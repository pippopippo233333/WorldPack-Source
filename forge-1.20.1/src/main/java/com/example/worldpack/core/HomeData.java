package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the modpack home page remembers about the player, and what it has learned about modpacks.
 *
 * <h2>Two files, and why</h2>
 *
 * <p>{@code home.json} is <b>about the player</b>: likes, hidden packs, what was opened, playtime on
 * servers. It is the file that decides what "for you" means, it is never sent anywhere, and nothing
 * here reads it except the scoring in {@link Recommender}. Deleting it resets the page to what a new
 * player sees, and that is a supported thing to do.
 *
 * <p>{@code home-cache.json} is <b>about modpacks</b>: which mods a modpack embeds, what a Modrinth
 * project id is called. Public facts fetched from Modrinth, kept so the page does not ask again, and
 * safe to delete at any time - the cost is a slower first open.
 *
 * <p>Kept apart so that a person sharing an instance folder can tell at a glance which file says
 * something about them.
 */
public final class HomeData {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** How long a modpack's mod list is trusted before it is asked for again. */
    private static final int CACHE_DAYS = 14;

    /** Ceiling on what the cache holds, so it cannot grow without bound over a year of browsing. */
    private static final int MAX_PACKS = 600;
    private static final int MAX_SLUGS = 20_000;

    // ------------------------------------------------------------------ about the player

    /** One pack's time, as WorldPack itself measured it. */
    public static final class PackTime {
        /** Minutes on servers. Singleplayer time is read from the worlds' own statistics. */
        public long serverMinutes;
        /** Epoch day of the last session in this pack, singleplayer or server. 0 = never seen. */
        public long lastDay;
        /** Epoch day the pack was first seen by the home page, for "installed but never played". */
        public long firstSeen;
    }

    /** A modpack the player reacted to, with the categories it had at the time. */
    public static final class Reaction {
        public String title = "";
        public List<String> categories = new ArrayList<>();
        public long day;
        public int count;
    }

    public static final class Player {
        public Map<String, Reaction> liked = new LinkedHashMap<>();
        public Map<String, Reaction> hidden = new LinkedHashMap<>();
        public Map<String, Reaction> opened = new LinkedHashMap<>();
        /** By pack name. */
        public Map<String, PackTime> packs = new LinkedHashMap<>();
    }

    // ------------------------------------------------------------------ about modpacks

    /** What one modpack version embeds. */
    public static final class PackMods {
        public String versionId = "";
        public List<String> projectIds = new ArrayList<>();
        public long day;
    }

    public static final class Cache {
        /** Modpack slug to what its newest version embeds. */
        public Map<String, PackMods> packMods = new LinkedHashMap<>();
        /** Modrinth project id to slug. Ids never change, so these never expire. */
        public Map<String, String> slugs = new LinkedHashMap<>();
        /** Modpack slug to its categories, for packs installed from Modrinth. */
        public Map<String, List<String>> categories = new LinkedHashMap<>();
    }

    private HomeData() {
    }

    public static long today() {
        return LocalDate.now().toEpochDay();
    }

    // ------------------------------------------------------------------ files

    public static Path playerFile(Path gameDir) {
        return Storage.configDir(gameDir).resolve("home.json");
    }

    public static Path cacheFile(Path gameDir) {
        return Storage.configDir(gameDir).resolve("home-cache.json");
    }

    public static synchronized Player player(Path gameDir) {
        Player p = read(playerFile(gameDir), Player.class);
        if (p == null) p = new Player();
        if (p.liked == null) p.liked = new LinkedHashMap<>();
        if (p.hidden == null) p.hidden = new LinkedHashMap<>();
        if (p.opened == null) p.opened = new LinkedHashMap<>();
        if (p.packs == null) p.packs = new LinkedHashMap<>();
        return p;
    }

    public static synchronized void save(Path gameDir, Player player) {
        write(playerFile(gameDir), player);
    }

    public static synchronized Cache cache(Path gameDir) {
        Cache c = read(cacheFile(gameDir), Cache.class);
        if (c == null) c = new Cache();
        if (c.packMods == null) c.packMods = new LinkedHashMap<>();
        if (c.slugs == null) c.slugs = new LinkedHashMap<>();
        if (c.categories == null) c.categories = new LinkedHashMap<>();
        return c;
    }

    public static synchronized void save(Path gameDir, Cache cache) {
        trim(cache.packMods, MAX_PACKS);
        trim(cache.slugs, MAX_SLUGS);
        trim(cache.categories, MAX_PACKS);
        write(cacheFile(gameDir), cache);
    }

    /** Whether a cached mod list is still fresh enough to use for this version. */
    public static boolean fresh(PackMods mods, String versionId) {
        if (mods == null) return false;
        if (versionId != null && !versionId.isEmpty() && !versionId.equals(mods.versionId)) {
            return false;
        }
        return today() - mods.day <= CACHE_DAYS;
    }

    // ------------------------------------------------------------------ reacting

    /** Like, hide or note an opening. A like and a hide cancel each other. */
    public static synchronized void react(Path gameDir, String kind, String slug, String title,
                                          List<String> categories) {
        Player p = player(gameDir);
        Map<String, Reaction> into = switch (kind) {
            case "like" -> p.liked;
            case "hide" -> p.hidden;
            default -> p.opened;
        };
        if ("like".equals(kind)) p.hidden.remove(slug);
        if ("hide".equals(kind)) p.liked.remove(slug);
        Reaction r = into.computeIfAbsent(slug, k -> new Reaction());
        r.title = title == null ? "" : title;
        r.categories = categories == null ? new ArrayList<>() : new ArrayList<>(categories);
        r.day = today();
        r.count++;
        trim(p.opened, 300);
        save(gameDir, p);
    }

    /** Takes a like or a hide back. */
    public static synchronized void unreact(Path gameDir, String kind, String slug) {
        Player p = player(gameDir);
        if ("like".equals(kind)) p.liked.remove(slug);
        if ("hide".equals(kind)) p.hidden.remove(slug);
        save(gameDir, p);
    }

    /** Adds a finished session to a pack: minutes on a server, and today as its last day. */
    public static synchronized void played(Path gameDir, String pack, long serverMinutes) {
        if (pack == null || pack.isBlank()) return;
        Player p = player(gameDir);
        PackTime t = p.packs.computeIfAbsent(pack, k -> new PackTime());
        t.serverMinutes += Math.max(0, serverMinutes);
        t.lastDay = today();
        if (t.firstSeen == 0) t.firstSeen = today();
        save(gameDir, p);
    }

    /** Notes every pack the page has not seen before, so "first seen" starts counting. */
    public static synchronized void noticePacks(Path gameDir, Set<String> names) {
        Player p = player(gameDir);
        boolean changed = false;
        for (String name : names) {
            PackTime t = p.packs.get(name);
            if (t == null) {
                t = new PackTime();
                p.packs.put(name, t);
            }
            if (t.firstSeen == 0) {
                t.firstSeen = today();
                changed = true;
            }
        }
        if (changed) save(gameDir, p);
    }

    // ------------------------------------------------------------------ plumbing

    private static <K, V> void trim(Map<K, V> map, int max) {
        if (map.size() <= max) return;
        Set<K> drop = new LinkedHashSet<>();
        int excess = map.size() - max;
        for (K key : map.keySet()) {
            if (excess-- <= 0) break;
            drop.add(key);
        }
        map.keySet().removeAll(drop);
    }

    private static <T> T read(Path file, Class<T> type) {
        if (!Files.isRegularFile(file)) return null;
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return GSON.fromJson(r, type);
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not read {} - starting it fresh: {}", file, e.toString());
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
            WorldPackMod.LOGGER.warn("Could not write {}: {}", file, e.toString());
        }
    }
}
