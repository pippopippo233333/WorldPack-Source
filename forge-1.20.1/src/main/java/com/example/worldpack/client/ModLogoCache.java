package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.ModJar;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The logo a mod ships inside its own jar, as declared by {@code logoFile} in its mods.toml.
 *
 * <p>Read straight out of the jar rather than from {@code ModList}, because the mod list only knows
 * about mods that <b>loaded</b> — and half the point of this screen is choosing among jars that are
 * currently switched off. A parked jar is still a zip, so the logo is readable either way.
 *
 * <p><b>Every logo is downscaled to {@value #SIZE} px before it reaches the GPU.</b> That is the
 * whole reason this is safe on a large pack: mod logos are routinely 512x512 and would be about a
 * megabyte of video memory each, so two hundred of them would cost more than the rest of the game.
 * At {@value #SIZE} px they are about 16 KB each and the row never needs more.
 */
public final class ModLogoCache {

    /** Logos are drawn at 20px or so; 64 keeps them crisp on a high GUI scale without waste. */
    private static final int SIZE = 64;

    private static final Map<String, ResourceLocation> LOADED = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();

    private ModLogoCache() {
    }

    /**
     * @return where to blit this jar's logo from, or {@code null} when it declares none or the image
     *         could not be read
     */
    public static ResourceLocation get(ModJar jar) {
        if (jar.logoFile() == null || jar.logoFile().isBlank()) return null;

        String key = jar.fileName();
        ResourceLocation known = LOADED.get(key);
        if (known != null) return known;
        if (FAILED.contains(key)) return null;

        ResourceLocation location = load(jar, key);
        if (location == null) {
            FAILED.add(key);
            return null;
        }
        LOADED.put(key, location);
        return location;
    }

    private static ResourceLocation load(ModJar jar, String key) {
        // The path on disk may end in .disabled; the zip does not care.
        try (ZipFile zip = new ZipFile(jar.path().toFile())) {
            String entryName = jar.logoFile().startsWith("/")
                    ? jar.logoFile().substring(1)
                    : jar.logoFile();
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null || entry.getSize() > 8L * 1024 * 1024) return null;

            NativeImage source;
            try (InputStream in = zip.getInputStream(entry)) {
                source = NativeImage.read(in);
            }

            try {
                return upload(source, key);
            } finally {
                // The downscaled copy is what gets uploaded, so the full-size original is ours to
                // close - and it is the big one.
                source.close();
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.debug("No usable logo in {}: {}", jar.fileName(), e.toString());
            return null;
        }
    }

    private static ResourceLocation upload(NativeImage source, String key) {
        NativeImage scaled = new NativeImage(source.format(), SIZE, SIZE, false);
        try {
            source.resizeSubRectTo(0, 0, source.getWidth(), source.getHeight(), scaled);
        } catch (Exception e) {
            // resizeSubRectTo refuses to mix formats. Rather than guess at a conversion, skip the
            // logo: a missing image is a cosmetic loss, a crash in a list render is not.
            scaled.close();
            WorldPackMod.LOGGER.debug("Could not scale logo for {}: {}", key, e.toString());
            return null;
        }

        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                WorldPackMod.MODID, "modlogo/" + sanitise(key));
        // DynamicTexture takes ownership of the scaled image from here.
        Minecraft.getInstance().getTextureManager().register(location, new DynamicTexture(scaled));
        return location;
    }

    private static String sanitise(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toLowerCase(Locale.ROOT).toCharArray()) {
            sb.append((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-'
                    ? c : '_');
        }
        return sb.toString();
    }
}
