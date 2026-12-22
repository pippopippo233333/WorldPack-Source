package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;

/**
 * Duplicates a save folder.
 *
 * <p>This is a <b>copy</b>, not vanilla's Re-Create: the result is the same world with the same
 * terrain, buildings and inventories, under a new name. Re-Create makes an empty world from the same
 * seed and settings, which is a different thing and not what "copy this world" means to anybody.
 *
 * <p>The copy runs while the game is in the menus and the source is not open, and it blocks rather
 * than running in the background. Blocking is the safer choice here: a background copy leaves the
 * player free to delete or open the world being read, and neither ends well.
 */
public final class WorldCopier {

    private WorldCopier() {
    }

    /**
     * @param displayName the name the copy should show in the list
     * @return the new level id, or {@code null} when the copy failed and nothing was left behind
     */
    public static String copy(LevelStorageSource source, String levelId, String displayName) {
        Path savesDir = source.getBaseDir();
        Path from = savesDir.resolve(levelId);
        if (!Files.isDirectory(from)) {
            WorldPackMod.LOGGER.error("Cannot copy '{}' - no such save", levelId);
            return null;
        }

        String newId = freeLevelId(source, levelId);
        Path to = savesDir.resolve(newId);

        try {
            copyTree(from, to);
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not copy '{}' to '{}'", levelId, newId, e);
            // A partial save folder would show up in the world list as a broken world, so the
            // half-written copy is removed rather than left for the player to puzzle over.
            deleteQuietly(to);
            return null;
        }

        // The folder name and the displayed name are separate things; without this the copy would
        // sit in the list under the original's name and be impossible to tell apart.
        try (LevelStorageSource.LevelStorageAccess access = source.createAccess(newId)) {
            access.renameLevel(displayName);
        } catch (Exception e) {
            // The copy itself is intact and playable, so this is a cosmetic failure, not a reason
            // to throw the whole thing away.
            WorldPackMod.LOGGER.warn("Copied '{}' but could not rename it to '{}'", newId, displayName, e);
        }

        WorldPackMod.LOGGER.info("Copied world '{}' to '{}'", levelId, newId);
        return newId;
    }

    /**
     * A folder name nothing is using. Checked against the level list rather than only the
     * filesystem, because a name free on disk can still collide with a world being created.
     */
    private static String freeLevelId(LevelStorageSource source, String levelId) {
        String base = Storage.sanitise(levelId);
        for (int n = 2; ; n++) {
            String candidate = base + "-copy" + (n == 2 ? "" : String.valueOf(n));
            if (!source.levelExists(candidate) && !Files.exists(source.getBaseDir().resolve(candidate))) {
                return candidate;
            }
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                // session.lock belongs to whoever has the world open. Copying it hands the new save
                // a stale lock and Minecraft may then refuse to open it.
                if (name.equals("session.lock")) return FileVisitResult.CONTINUE;
                Files.copy(file, to.resolve(from.relativize(file).toString()),
                        StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteQuietly(Path dir) {
        if (!Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not clean up the failed copy at {}", dir, e);
        }
    }
}
