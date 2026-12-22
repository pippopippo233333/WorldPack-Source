package com.example.worldpack.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/**
 * Resource packs and shader packs from Modrinth: what to search for, and where a download goes.
 *
 * <p>Neither is a mod. Both are read while the game runs - resource packs by Minecraft, shader packs
 * by Iris (NeoForge) or Oculus (Forge) - so nothing here needs a restart, a plan or a rename, and
 * the folders are shared by every pack in the instance rather than belonging to one.
 *
 * <p>Modrinth keeps them apart from mods by {@code project_type}, and gives each its own "loader":
 * {@code minecraft} for every resource pack, {@code iris} for a shader pack Iris can run. Oculus is
 * Iris ported to Forge and reads the same packs, so {@code iris} is right on both trees. OptiFine-only
 * packs are left out on purpose: nothing in a NeoForge or Forge instance with WorldPack can load
 * OptiFine's format alone.
 */
public final class PackContent {

    /** One kind of content: how Modrinth spells it, what loader it searches by, where it lands. */
    public enum Kind {
        RESOURCE_PACK("resourcepack", "minecraft", "resourcepacks", List.of(
                "16x", "32x", "64x", "128x", "vanilla-like", "realistic", "simplistic", "themed",
                "tweaks", "utility", "gui", "fonts", "audio", "blocks", "items", "entities",
                "models", "equipment", "combat", "decoration", "environment", "modded", "locale",
                "core-shaders")),
        SHADER("shader", "iris", "shaderpacks", List.of(
                "potato", "low", "medium", "high", "vanilla-like", "semi-realistic", "realistic",
                "fantasy", "cartoon", "atmosphere", "shadows", "reflections", "colored-lighting",
                "foliage", "bloom", "pbr", "path-tracing", "screenshot"));

        private final String projectType;
        private final String loader;
        private final String folder;
        private final List<String> categories;

        Kind(String projectType, String loader, String folder, List<String> categories) {
            this.projectType = projectType;
            this.loader = loader;
            this.folder = folder;
            this.categories = categories;
        }

        /** Modrinth's {@code project_type}. */
        public String projectType() {
            return this.projectType;
        }

        /** What Modrinth files this kind's builds under as their loader. */
        public String loader() {
            return this.loader;
        }

        /** The folder in the game directory this kind is read from. */
        public Path folder(Path gameDir) {
            return gameDir.resolve(this.folder);
        }

        /** The categories offered as rows and as a filter, in the order shown. */
        public List<String> categories() {
            return this.categories;
        }
    }

    /** The outcome of one download: the file name on success, or what went wrong. */
    public record Result(String fileName, String problem) {
        public boolean ok() {
            return this.problem == null;
        }
    }

    private PackContent() {
    }

    /**
     * The release's file name, if it is safe to put in the folder as it is: one plain name, a zip.
     * Null otherwise. The name arrives from the network, and one with a slash in it would land
     * wherever it pointed.
     */
    public static String safeName(ModrinthBrowse.Release release) {
        String name = release.fileName();
        if (name == null || name.isBlank() || name.startsWith(".")) return null;
        if (name.contains("/") || name.contains("\\") || name.contains(":") || name.contains("..")) return null;
        return name.toLowerCase(Locale.ROOT).endsWith(".zip") ? name : null;
    }

    /** Whether this build is already in its folder. */
    public static boolean installed(Path gameDir, Kind kind, ModrinthBrowse.Release release) {
        String name = safeName(release);
        return name != null && Files.isRegularFile(kind.folder(gameDir).resolve(name));
    }

    /**
     * Downloads one build into its folder.
     *
     * <p>Into a {@code .part} file first and moved into place only once the hash has matched: the
     * game lists these folders while it runs, and a half-written zip there is a broken pack in the
     * menu rather than a missing one.
     */
    public static Result install(Path gameDir, Kind kind, String slug, ModrinthBrowse.Release release) {
        String name = safeName(release);
        if (name == null) {
            return new Result(null, "Modrinth's file for this is not a plain .zip name, so it was not downloaded.");
        }
        if (release.sha1() == null || release.sha1().isBlank()) {
            return new Result(null, "Modrinth gave no hash for " + name + ", so it could not be checked and was not downloaded.");
        }
        Path folder = kind.folder(gameDir);
        Path target = folder.resolve(name);
        if (Files.isRegularFile(target)) return new Result(name, null);
        Path part = folder.resolve(name + ".part");
        try {
            Files.createDirectories(folder);
            String problem = Modrinth.download(new Modrinth.Hit(release.sha1(), slug, release.number(),
                    name, release.url(), release.size()), part);
            if (problem != null) {
                Files.deleteIfExists(part);
                return new Result(null, problem);
            }
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return new Result(name, null);
        } catch (IOException e) {
            try {
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                // Left behind is a .part file, which nothing reads as a pack.
            }
            return new Result(null, "Could not save " + name + ": " + e.getMessage());
        }
    }
}
