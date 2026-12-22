package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Whether the player has been shown what this mod does.
 *
 * <p>A marker file rather than a config entry. "Have you seen the tutorial" is state, not a setting:
 * it belongs beside the mod's other records in {@code config/worldpack/} and not in a options screen
 * where it would sit among things a player is meant to choose between.
 *
 * <p>Deleting the file is a supported way to see the tutorial again, which is why it is a file whose
 * name says what it is.
 */
public final class Tutorial {

    private static final String MARKER = "tutorial-seen.txt";

    private Tutorial() {
    }

    private static Path marker(Path gameDir) {
        return Storage.configDir(gameDir).resolve(MARKER);
    }

    /**
     * @return true exactly once in an instance's life — on the first open of the pack list.
     */
    public static boolean shouldOpen(Path gameDir) {
        return !Files.isRegularFile(marker(gameDir));
    }

    /**
     * <p>Written <em>before</em> the tutorial opens rather than after it is dismissed. A player who
     * alt-F4s out of it has still seen it, and one who crashes should not meet it again every launch.
     */
    public static void markSeen(Path gameDir) {
        Path file = marker(gameDir);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "Delete this file to see the WorldPack tutorial again.\n");
        } catch (IOException e) {
            // Worst case it opens once more next launch. Not worth troubling the player over.
            WorldPackMod.LOGGER.debug("Could not write the tutorial marker: {}", e.toString());
        }
    }
}
