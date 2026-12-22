package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.PackCatalog;
import com.example.worldpack.core.PackIcons;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Keeps the WorldPack window's list of packs up to date, with the pictures only the game can draw. */
public final class PackPictures {
    private static final int PIXELS = 128;
    private static final java.util.concurrent.atomic.AtomicBoolean BUSY = new java.util.concurrent.atomic.AtomicBoolean();

    private PackPictures() {
    }

    /** Off the render thread except for the drawing. Does nothing until the desktop icon exists. */
    public static void refresh() {
        if (!PackIcons.hasLast() || !BUSY.compareAndSet(false, true)) return;
        Path gameDir = WorldPackMod.gameDir();
        Thread worker = new Thread(() -> {
            try {
                List<String> missing = PackCatalog.write(gameDir, Icons.PACK_DEFAULT);
                if (!missing.isEmpty()) Minecraft.getInstance().execute(() -> missing.forEach(PackPictures::draw));
            } finally {
                BUSY.set(false);
            }
        }, "worldpack-pack-list");
        worker.setDaemon(true);
        worker.start();
    }

    /** An item of a mod that is not loaded is not drawn; the window shows WorldPack's picture then. */
    private static void draw(String icon) {
        Path file = PackCatalog.picture(icon);
        boolean[] drawn = new boolean[1];
        try (NativeImage image = ItemSnapshot.render(PIXELS, g -> drawn[0] = Icons.draw(g, icon, 0, 0, 16))) {
            if (!drawn[0]) return;
            Files.createDirectories(file.getParent());
            image.writeToFile(file);
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not save the picture of {}: {}", icon, e.toString());
        }
    }
}
