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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * The order packs and worlds were dragged into: {@code config/worldpack/order.json}.
 *
 * <p>Only the order. Which group something is in stays on the pack or world itself, where it has
 * always been, so this file can be lost without losing anything but the arrangement: whatever it
 * does not name sorts after whatever it does, in the order it came.
 *
 * <p>Names are kept lowercase, as everywhere else that compares pack names. A world is named by its
 * folder, and a world's list is kept under its pack's name ({@code ""} for worlds in no pack).
 */
public final class TileOrder {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final class Data {
        List<String> packs = new ArrayList<>();
        Map<String, List<String>> worlds = new HashMap<>();
    }

    private TileOrder() {
    }

    /** {@code items}, those named in {@code order} first and in that order, the rest after as they came. */
    public static <T> List<T> sort(List<T> items, List<String> order, Function<T, String> name) {
        Map<String, Integer> rank = new HashMap<>();
        for (int i = 0; i < order.size(); i++) rank.putIfAbsent(order.get(i), i);
        List<T> out = new ArrayList<>(items);
        // List.sort is stable, so the unnamed keep their own order behind the named ones.
        out.sort((a, b) -> Integer.compare(
                rank.getOrDefault(key(name.apply(a)), Integer.MAX_VALUE),
                rank.getOrDefault(key(name.apply(b)), Integer.MAX_VALUE)));
        return out;
    }

    public static List<String> packs(Path gameDir) {
        return read(gameDir).packs;
    }

    public static void setPacks(Path gameDir, List<String> names) {
        Data data = read(gameDir);
        data.packs = lower(names);
        write(gameDir, data);
    }

    public static List<String> worlds(Path gameDir, String pack) {
        return read(gameDir).worlds.getOrDefault(key(pack), List.of());
    }

    public static void setWorlds(Path gameDir, String pack, List<String> levelIds) {
        Data data = read(gameDir);
        data.worlds.put(key(pack), lower(levelIds));
        write(gameDir, data);
    }

    private static String key(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    private static List<String> lower(List<String> names) {
        List<String> out = new ArrayList<>();
        for (String n : names) out.add(key(n));
        return out;
    }

    private static Path file(Path gameDir) {
        return Storage.configDir(gameDir).resolve("order.json");
    }

    private static Data read(Path gameDir) {
        Path file = file(gameDir);
        if (!Files.isRegularFile(file)) return new Data();
        try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Data data = GSON.fromJson(r, Data.class);
            if (data == null) return new Data();
            if (data.packs == null) data.packs = new ArrayList<>();
            if (data.worlds == null) data.worlds = new HashMap<>();
            return data;
        } catch (IOException | JsonSyntaxException e) {
            WorldPackMod.LOGGER.warn("Could not read {}, using the default order: {}", file, e.toString());
            return new Data();
        }
    }

    private static void write(Path gameDir, Data data) {
        Path file = file(gameDir);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(data, w);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not write {}", file, e);
        }
    }
}
