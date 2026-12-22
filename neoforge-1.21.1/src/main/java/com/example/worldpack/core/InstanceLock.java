package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Says whether an instance is open right now, to the other instances.
 *
 * <p>Switching into an instance renames its jars and starts it. Done to one that is already open,
 * the renames fail and two games write the same worlds. The lock is the system's own, so a game
 * that crashed does not leave it behind.
 */
final class InstanceLock {

    /** Held until the process ends; never closed on purpose. */
    private static FileLock mine;

    private InstanceLock() {
    }

    static synchronized void hold(Path file) {
        if (mine != null) return;
        try {
            Files.createDirectories(file.getParent());
            mine = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE).tryLock();
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not mark this instance as open: {}", e.toString());
        }
    }

    static boolean held(Path file) {
        if (!Files.isRegularFile(file)) return false;
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            return lock == null;
        } catch (OverlappingFileLockException e) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
