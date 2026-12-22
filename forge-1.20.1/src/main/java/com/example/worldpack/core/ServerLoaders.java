package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.agent.WorldPackAgent;
import com.example.worldpack.loader.ServerLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The loader version a pack runs on, on a dedicated server: installing one, and what stands in the
 * way of starting it. How the start itself is changed is {@link ServerLoader}.
 */
public final class ServerLoaders {

    /** What the console and the menu call {@link PackLoader#LAUNCHER} here. */
    public static final String HOST = "host";
    private static final Pattern VERSION = Pattern.compile("[0-9][0-9A-Za-z.+-]{0,40}");
    private static final long INSTALL_MINUTES = 10;

    private ServerLoaders() {
    }

    /** Why no pack can run on another version here, or null. */
    public static String cannotChange(Path gameDir) {
        if (System.getProperty(WorldPackAgent.MARKER_PROPERTY) == null) {
            return "the startup agent is not installed, and only it can undo a version that does not start. /worldpack agent";
        }
        return ServerLoader.cannotChange(gameDir);
    }

    /** Why this server cannot run the pack at all, or null. A version still to be installed is no reason. */
    public static String refuses(Path gameDir, LoadoutProfile pack, PackLoader.Choice choice) {
        if (choice.problem() != null) return choice.problem();
        String running = PackLoader.running();
        if (choice.version() != null && choice.version().equals(running)) return null;
        String cannot = cannotChange(gameDir);
        if (cannot == null) return null;
        String name = name();
        return "'" + pack.name + "' needs " + (choice.version() == null ? "another " + name + " version"
                : name + " " + choice.version()) + ". This server runs " + running + " and cannot change it: " + cannot;
    }

    /** "NeoForge" or "Forge". */
    public static String name() {
        LoaderVersions.Loader loader = PackLoader.loader();
        return loader == null ? "loader" : DependencyChecker.platformName(loader.id());
    }

    /** A pack's setting in words. */
    public static String setting(LoadoutProfile pack) {
        String mode = pack.loaderVersion == null ? PackLoader.AUTO : pack.loaderVersion.trim();
        return PackLoader.AUTO.equals(mode) ? "auto" : PackLoader.LAUNCHER.equals(mode) ? HOST : mode;
    }

    /** Sets it from typed text. @return null when it was saved, otherwise why not */
    public static String set(Path gameDir, LoadoutProfile pack, String typed) {
        if (pack.readOnly) return "'" + pack.name + "' is a preset. Copy it to edit.";
        String value = typed == null ? "" : typed.trim();
        if ("auto".equalsIgnoreCase(value)) value = PackLoader.AUTO;
        else if (HOST.equalsIgnoreCase(value)) value = PackLoader.LAUNCHER;
        else if (!VERSION.matcher(value).matches()) return "Type auto, host, or a version such as " + PackLoader.running() + ".";
        else {
            List<String> known = PackLoader.cachedVersions();
            if (!known.isEmpty() && !known.contains(value)) {
                return "There is no " + name() + " " + value + " for Minecraft " + PackLoader.minecraft() + ".";
            }
        }
        pack.loaderVersion = value;
        Storage.saveProfile(gameDir, pack);
        return null;
    }

    /**
     * Installs a version beside the one the server uses. Blocks for up to a few minutes: workers only.
     *
     * <p>In a folder of its own first, then only the files that are new are moved over. The installer
     * writes a start script as well, and the one in the server folder belongs to the host. It starts
     * from a copy of the libraries already here, or it would download the whole game again.
     *
     * @return null on success, otherwise why it failed
     */
    public static String install(Path gameDir, String version, LoaderInstall.Progress progress) {
        if (ServerLoader.installed(gameDir, version)) return null;
        LoaderVersions.Loader loader = PackLoader.loader();
        String name = name() + " " + version;
        String maven = loader.mavenVersion(version, PackLoader.minecraft());
        Path dir = ServerLoader.dir(gameDir).toAbsolutePath();
        Path stage = dir.resolve("installing");
        Path installer = dir.resolve(loader.artifact() + "-" + maven + "-installer.jar");
        Path log = dir.resolve("install.log");
        try {
            delete(stage);
            Files.createDirectories(stage);
            progress.step("downloading the installer");
            String failure = LoaderInstall.download(loader.installerUrl(maven), installer);
            if (failure != null) return "Could not download the " + name + " installer: " + failure;

            progress.step("installing, about a minute");
            merge(gameDir.resolve("libraries"), stage.resolve("libraries"), false);
            List<String> command = new java.util.ArrayList<>(List.of(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx512m"));
            if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
                command.add("-Djavax.net.ssl.trustStoreType=Windows-ROOT");
            }
            command.addAll(List.of("-jar", installer.toString(), "--installServer", stage.toString()));
            ProcessBuilder builder = new ProcessBuilder(command).directory(dir.toFile())
                    .redirectErrorStream(true).redirectOutput(log.toFile());
            ServerLoader.withoutJavaOptions(builder);
            Process process = builder.start();
            if (!process.waitFor(INSTALL_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                return "Installing " + name + " took longer than " + INSTALL_MINUTES + " minutes and was stopped. Details: " + log;
            }
            if (process.exitValue() != 0) return "The " + name + " installer failed. Details: " + log;
            merge(stage.resolve("libraries"), gameDir.resolve("libraries"), true);
            if (!ServerLoader.installed(gameDir, version)) return "The " + name + " installer left something out. Details: " + log;
            Files.deleteIfExists(log);
            WorldPackMod.LOGGER.info("Installed {} beside {}", name, PackLoader.running());
            return null;
        } catch (IOException | RuntimeException e) {
            return "Could not install " + name + ": " + e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Installing " + name + " was interrupted.";
        } finally {
            try {
                delete(stage);
                Files.deleteIfExists(installer);
                Files.deleteIfExists(installer.resolveSibling(installer.getFileName() + ".log"));
            } catch (IOException e) {
                // Only space, and cleared before the next install.
            }
        }
    }

    /** Files the other folder does not have yet; one that is there is never replaced. */
    private static void merge(Path from, Path to, boolean move) throws IOException {
        if (!Files.isDirectory(from)) return;
        try (var files = Files.walk(from)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                if (Files.exists(target)) continue;
                Files.createDirectories(target.getParent());
                if (move) Files.move(file, target);
                else Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
    }

    private static void delete(Path folder) throws IOException {
        if (!Files.isDirectory(folder)) return;
        Files.walkFileTree(folder, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException problem) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
