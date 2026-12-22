package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PackWindow;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The list of packs the WorldPack window shows, saved by the game because the window starts without
 * one: see {@link PackWindow} for the format's other half.
 *
 * <p>Every instance is written from any of them, so one that has not been started since the window
 * exists is in it too. Without its launcher link it is listed, and cannot be started from there.
 */
public final class PackCatalog {

    private PackCatalog() {
    }

    private static Path dir() {
        return PackIcons.home().resolve(PackWindow.PACKS);
    }

    /** Where the game saves an icon that is not a file: an item, a mob's face, or the default. */
    public static Path picture(String icon) {
        return PackIcons.home().resolve("pictures")
                .resolve(UUID.nameUUIDFromBytes(icon.getBytes(StandardCharsets.UTF_8)) + ".png");
    }

    /**
     * Saves every instance's packs.
     *
     * @param blank what an icon left empty stands for
     * @return the icons in use that only the game can draw and has not saved yet
     */
    public static List<String> write(Path gameDir, String blank) {
        java.util.Set<String> missing = new java.util.LinkedHashSet<>();
        Map<String, List<String>> files = new LinkedHashMap<>();
        for (OtherGame.Place place : places(gameDir)) {
            try {
                files.put(OtherGame.id(place.folder()) + ".txt", lines(place, blank, missing));
            } catch (IOException | RuntimeException e) {
                WorldPackMod.LOGGER.warn("Could not list the packs of {}: {}", place.name(), e.toString());
            }
        }
        try {
            Files.createDirectories(dir());
            for (var file : files.entrySet()) {
                Path target = dir().resolve(file.getKey());
                if (Files.isRegularFile(target)
                        && Files.readAllLines(target, StandardCharsets.UTF_8).equals(file.getValue())) continue;
                Path part = target.resolveSibling(target.getFileName() + ".part");
                Files.write(part, file.getValue(), StandardCharsets.UTF_8);
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not save the pack list for the WorldPack window: {}", e.toString());
        }
        return List.copyOf(missing);
    }

    /** This instance and the others, without the separate games: no launcher starts those. */
    private static List<OtherGame.Place> places(Path gameDir) {
        List<OtherGame.Place> all = new ArrayList<>();
        all.add(new OtherGame.Place(gameDir.toAbsolutePath().normalize(), OtherGame.game(gameDir)));
        all.addAll(OtherGame.everywhere(gameDir));
        all.removeIf(p -> OtherGame.separate(p.folder()) || SharedMods.is(p.folder()));
        return all;
    }

    private static List<String> lines(OtherGame.Place place, String blank, java.util.Set<String> missing)
            throws IOException {
        Path folder = place.folder();
        String url = PackIcons.knownLink(folder);
        List<String> out = new ArrayList<>();
        out.add("name\t" + clean(place.name()));
        out.add("game\t" + place.game().label());
        out.add("folder\t" + folder);
        out.add("lock\t" + OtherGame.lockFile(folder));
        if (url != null) out.add("url\t" + url);
        Map<String, Integer> worlds = OtherGame.worlds(folder);
        List<LoadoutProfile> packs = OtherGame.packs(folder);
        if (packs.isEmpty()) {
            // No packs made there yet: one entry without a name, which opens it as it is.
            LoadoutProfile asItIs = new LoadoutProfile();
            for (ModJar jar : ModFolderScanner.scanElsewhere(folder)) {
                if (jar.enabled()) jar.mods().forEach(m -> asItIs.enabledMods.add(m.modId()));
            }
            packs = List.of(asItIs);
        }
        for (LoadoutProfile pack : packs) {
            // The name has to come back exactly as it is, so one that cannot be a field is left out.
            if (!clean(pack.name).equals(pack.name)) continue;
            out.add(String.join("\t", "pack", pack.name, clean(pack.groupPath()),
                    Integer.toString(pack.enabledMods.size()),
                    Integer.toString(worlds.getOrDefault(pack.name.toLowerCase(Locale.ROOT), 0)),
                    picture(folder, pack.icon, blank, missing), clean(pack.description)));
        }
        return out;
    }

    private static String picture(Path folder, String icon, String blank, java.util.Set<String> missing) {
        if (icon != null && !icon.isBlank() && !IconStore.isBuiltIn(icon)) {
            Path file = IconStore.resolve(folder, icon);
            if (Files.isRegularFile(file)) return clean(file.toString());
        }
        String drawn = icon != null && IconStore.isBuiltIn(icon) ? icon : blank;
        Path file = picture(drawn);
        if (!Files.isRegularFile(file)) missing.add(drawn);
        return file.toString();
    }

    private static String clean(String text) {
        return text == null ? "" : text.replaceAll("\\p{Cntrl}+", " ").trim();
    }
}
