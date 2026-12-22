package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The icon library: {@code config/worldpack/icons/}.
 *
 * <p>Images are copied in rather than referenced where they sit on disk. A record stores a file
 * name, never an absolute path, so an icon survives the instance being moved, copied to another
 * machine, or zipped up and shared — all of which are normal for a modpack and all of which would
 * break a path pointing at somebody's Desktop.
 *
 * <p>There is no native file dialog anywhere in this mod. Minecraft ships none, and the AWT and
 * TinyFileDialogs routes can deadlock against the render thread or hang while fullscreen. Files
 * arrive by being dropped on the game window or copied into the folder by hand.
 */
public final class IconStore {

    /**
     * Refused above this size. A texture is uploaded to the GPU whole, so this is a real memory
     * limit and not paranoia — the images that hit it are almost always a wallpaper picked by
     * mistake.
     */
    public static final long MAX_BYTES = 4L * 1024 * 1024;
    /** Refused above this on either axis, for the same reason. */
    public static final int MAX_PIXELS = 1024;

    private IconStore() {
    }

    public static Path dir(Path gameDir) {
        return gameDir.resolve("config").resolve("worldpack").resolve("icons");
    }

    /** Every usable icon in the library, sorted, or empty when the folder does not exist yet. */
    public static List<String> list(Path gameDir) {
        Path dir = dir(gameDir);
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(dir)) return names;
        try (var stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    // PNG only: it is what NativeImage reads, and offering a jpg that silently
                    // fails to load is worse than not listing it.
                    .filter(n -> n.toLowerCase(Locale.ROOT).endsWith(".png"))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .forEach(names::add);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not read the icon folder", e);
        }
        return names;
    }

    public static Path resolve(Path gameDir, String fileName) {
        return dir(gameDir).resolve(fileName);
    }

    /**
     * Copies an image into the library.
     *
     * @return the name it was stored under, or {@code null} when it was refused
     */
    public static String importImage(Path gameDir, Path source) {
        try {
            if (!Files.isRegularFile(source)) return null;
            String name = source.getFileName().toString();
            if (!name.toLowerCase(Locale.ROOT).endsWith(".png")) {
                WorldPackMod.LOGGER.info("Ignoring '{}': icons must be PNG", name);
                return null;
            }
            if (Files.size(source) > MAX_BYTES) {
                WorldPackMod.LOGGER.info("Ignoring '{}': larger than {} bytes", name, MAX_BYTES);
                return null;
            }

            Path dir = dir(gameDir);
            Files.createDirectories(dir);
            String target = freeName(dir, Storage.sanitise(stripExtension(name)));
            Files.copy(source, dir.resolve(target), StandardCopyOption.COPY_ATTRIBUTES);
            WorldPackMod.LOGGER.info("Added icon '{}'", target);
            return target;
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not add icon from {}", source, e);
            return null;
        }
    }

    public static void delete(Path gameDir, String fileName) {
        try {
            Files.deleteIfExists(resolve(gameDir, fileName));
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not delete icon '{}'", fileName, e);
        }
    }

    /**
     * A free file name in the library for an image written from inside the game, such as a mod's
     * texture copied so it still shows once that mod is switched off. The folder is created.
     */
    public static Path reserve(Path gameDir, String base) throws IOException {
        Path dir = dir(gameDir);
        Files.createDirectories(dir);
        return dir.resolve(freeName(dir, Storage.sanitise(base)));
    }

    /**
     * Whether an icon names something built into the game rather than a file in the library:
     * {@code item:<id>} for a block or item, {@code face:<mob>} for a mob's face. These need no
     * file, so they survive being exported and imported where a file name would not.
     */
    public static boolean isBuiltIn(String icon) {
        return icon != null && (icon.startsWith("item:") || icon.startsWith("face:"));
    }

    /** Never overwrites an existing icon: another pack or world may already be pointing at it. */
    private static String freeName(Path dir, String base) {
        if (base.isBlank()) base = "icon";
        for (int n = 1; ; n++) {
            String candidate = (n == 1 ? base : base + "-" + n) + ".png";
            if (!Files.exists(dir.resolve(candidate))) return candidate;
        }
    }

    private static String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name : name.substring(0, dot);
    }
}
