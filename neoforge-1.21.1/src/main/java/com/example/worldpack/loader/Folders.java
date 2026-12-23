package com.example.worldpack.loader;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/** Deleting a whole folder, in the one way that is safe. */
public final class Folders {
    private Folders() {
    }

    /**
     * Deletes a folder and what is in it. A link inside is removed, never what it points at:
     * {@code Files.walk} goes into a Windows junction, which Java does not call a symbolic link, so
     * deleting that way empties a folder on another disk.
     *
     * <p>Goes on past a file it cannot delete, and throws the first such problem at the end.
     */
    public static void delete(Path folder) throws IOException {
        if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) return;
        IOException[] first = new IOException[1];
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            private FileVisitResult remove(Path path, FileVisitResult next) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    if (first[0] == null) first[0] = e;
                }
                return next;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                return attributes.isOther() ? remove(dir, FileVisitResult.SKIP_SUBTREE) : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                return remove(file, FileVisitResult.CONTINUE);
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException problem) {
                return remove(file, FileVisitResult.CONTINUE);
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException problem) {
                return remove(dir, FileVisitResult.CONTINUE);
            }
        });
        if (first[0] != null) throw first[0];
    }

    /** Whether this is a link of any kind to a folder elsewhere. */
    public static boolean isLink(Path folder) {
        try {
            BasicFileAttributes it = Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return it.isSymbolicLink() || it.isDirectory() && it.isOther();
        } catch (IOException e) {
            return false;
        }
    }
}
