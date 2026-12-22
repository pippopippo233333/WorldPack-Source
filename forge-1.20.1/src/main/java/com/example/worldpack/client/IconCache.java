package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.IconStore;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Loads icon images once and keeps them.
 *
 * <p>The reason this class exists rather than loading per row: a GPU texture is not garbage
 * collected. Uploading one per row per frame — or even per screen open — leaks video memory until
 * the game dies, which is exactly why world icons were left out of v0.1. Textures are therefore
 * keyed by <b>file name</b>, uploaded at most once, and simply kept for the session; a handful of
 * small images is a rounding error next to a resource pack.
 *
 * <p>Failures are cached too. Without that, an unreadable file is re-read and re-parsed every single
 * frame the row is visible.
 */
public final class IconCache {

    private static final Map<String, ResourceLocation> LOADED = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();

    private IconCache() {
    }

    /**
     * @param fileName a name in the icon library, or null/blank for no icon
     * @return where to blit from, or {@code null} when there is no icon or it could not be read
     */
    public static ResourceLocation get(String fileName) {
        if (fileName == null || fileName.isBlank()) return null;
        ResourceLocation known = LOADED.get(fileName);
        if (known != null) return known;
        if (FAILED.contains(fileName)) return null;

        ResourceLocation location = load(fileName, IconStore.resolve(WorldPackMod.gameDir(), fileName));
        if (location == null) {
            FAILED.add(fileName);
            return null;
        }
        LOADED.put(fileName, location);
        return location;
    }

    /**
     * An image outside the library, such as the screenshot a save keeps as its {@code icon.png}.
     *
     * @param key names the image for the cache; put anything in it that should make a changed file
     *            load again, such as its modification time
     */
    public static ResourceLocation getFile(String key, Path file) {
        String cacheKey = "file:" + key;
        ResourceLocation known = LOADED.get(cacheKey);
        if (known != null) return known;
        if (FAILED.contains(cacheKey)) return null;
        ResourceLocation location = load(cacheKey, file);
        if (location == null) {
            FAILED.add(cacheKey);
            return null;
        }
        LOADED.put(cacheKey, location);
        return location;
    }

    private static ResourceLocation load(String fileName, Path file) {
        try {
            if (!Files.isRegularFile(file)) return null;
            if (Files.size(file) > IconStore.MAX_BYTES) {
                WorldPackMod.LOGGER.warn("Icon '{}' is too large to load", fileName);
                return null;
            }

            NativeImage image;
            try (InputStream in = Files.newInputStream(file)) {
                image = NativeImage.read(in);
            }

            if (image.getWidth() > IconStore.MAX_PIXELS || image.getHeight() > IconStore.MAX_PIXELS) {
                WorldPackMod.LOGGER.warn("Icon '{}' is {}x{}, larger than {} - ignoring",
                        fileName, image.getWidth(), image.getHeight(), IconStore.MAX_PIXELS);
                // Close it by hand: nothing has taken ownership yet, so it would otherwise leak
                // native memory rather than GPU memory.
                image.close();
                return null;
            }

            // fromNamespaceAndPath, not the constructor: Forge backported the 1.20.6 deprecation
            // of ResourceLocation(String, String) into this version, so the constructor warns.
            ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                    WorldPackMod.MODID, "icon/" + key(fileName));
            // DynamicTexture takes ownership of the image and TextureManager takes ownership of the
            // texture, so nothing here needs closing afterwards.
            Minecraft.getInstance().getTextureManager().register(location, new DynamicTexture(image));
            return location;
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not read icon '{}': {}", fileName, e.toString());
            return null;
        }
    }

    /** A ResourceLocation path accepts only these characters, and a file name may hold anything. */
    private static String key(String fileName) {
        StringBuilder sb = new StringBuilder(fileName.length());
        for (char c : fileName.toLowerCase(Locale.ROOT).toCharArray()) {
            sb.append((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-'
                    ? c : '_');
        }
        return sb.toString();
    }

    /**
     * Forgets one icon, so a replaced file is picked up.
     *
     * <p>The texture itself is deliberately left registered rather than released: releasing one that
     * a row is mid-render with is a crash, and re-registering the same location later replaces it
     * properly anyway.
     */
    public static void forget(String fileName) {
        LOADED.remove(fileName);
        FAILED.remove(fileName);
    }
}
