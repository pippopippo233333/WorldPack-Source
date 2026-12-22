package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Installs another NeoForge or Forge version, so a pack can run on the one its mods accept.
 *
 * <p>With the loader's own installer, run headless ({@code --installClient <dir>}), into one folder
 * shared by every instance on this computer ({@link #root}): a version is about 120 MB, the same
 * for every instance, and has no business inside an instance folder people zip up and share. The
 * folder is laid out like a launcher's ({@code versions/}, {@code libraries/}), because that is what
 * the installer writes; {@link LoaderLaunch} reads it back.
 *
 * <p>The installer is checked against the SHA-1 its Maven server publishes beside it before it
 * runs. It runs in its own process with this game's Java, and on Windows trusts the system's
 * certificates as well - the same reason {@link Tls} exists: an antivirus web shield re-signs
 * HTTPS, and Java's own list does not know its root, so the installer's own downloads fail.
 *
 * <p>Blocks for up to a few minutes: workers only.
 */
public final class LoaderInstall {

    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private static final long INSTALL_MINUTES = 10;

    /** What a screen shows while an install runs. */
    public interface Progress {
        void step(String what);
    }

    private LoaderInstall() {
    }

    /**
     * The shared folder: {@code %APPDATA%\WorldPack\loaders} on Windows, {@code ~/.worldpack/loaders}
     * elsewhere. {@code -Dworldpack.loaderRoot} moves it, for testing outside a real install.
     */
    public static Path root() {
        String override = System.getProperty("worldpack.loaderRoot");
        if (override != null && !override.isBlank()) return Path.of(override);
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) return Path.of(appData, "WorldPack", "loaders");
        return Path.of(System.getProperty("user.home"), ".worldpack", "loaders");
    }

    /** The installed version's file, whether or not it exists yet. */
    public static Path versionFile(LoaderVersions.Loader loader, String version, String minecraft) {
        String id = loader.installedId(loader.mavenVersion(version, minecraft));
        return root().resolve("versions").resolve(id).resolve(id + ".json");
    }

    public static boolean installed(LoaderVersions.Loader loader, String version, String minecraft) {
        return Files.isRegularFile(versionFile(loader, version, minecraft));
    }

    /**
     * Installs the version unless it already is.
     *
     * @return null on success, otherwise why it failed, in words for the player
     */
    public static String install(LoaderVersions.Loader loader, String version, String minecraft,
                                 Progress progress) {
        return install(loader, version, minecraft, Path.of(System.getProperty("java.home"), "bin", "java"), progress);
    }

    /** The same, run by another Java: a newer Minecraft's installer does not start on an older one. */
    static String install(LoaderVersions.Loader loader, String version, String minecraft, Path java,
                          Progress progress) {
        if (installed(loader, version, minecraft)) return null;
        String name = DependencyChecker.platformName(loader.id()) + " " + version;
        Path root = root();
        String maven = loader.mavenVersion(version, minecraft);
        String url = loader.installerUrl(maven);
        Path installers = root.resolve("installers");
        Path installer = installers.resolve(loader.artifact() + "-" + maven + "-installer.jar");
        try {
            Files.createDirectories(installers);
            // The installer refuses a folder that does not look like a launcher's.
            Path profiles = root.resolve("launcher_profiles.json");
            if (!Files.exists(profiles)) Files.writeString(profiles, "{\"profiles\":{}}", StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "Could not write to " + root + ": " + e.getMessage();
        }

        progress.step("Downloading the " + name + " installer");
        String failure = download(url, installer);
        if (failure != null) return "Could not download the " + name + " installer: " + failure;

        progress.step("Installing " + name + " (about a minute)");
        Path log = root.resolve("logs").resolve(loader.id() + "-" + maven + ".log");
        try {
            Files.createDirectories(log.getParent());
            List<String> command = new ArrayList<>();
            command.add(java.toString());
            if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
                command.add("-Djavax.net.ssl.trustStoreType=Windows-ROOT");
            }
            command.add("-jar");
            command.add(installer.toString());
            // The older spelling: Forge's installer knows only this one, NeoForge's both.
            command.add("--installClient");
            command.add(root.toString());
            Process process = new ProcessBuilder(command).directory(installers.toFile())
                    .redirectErrorStream(true).redirectOutput(log.toFile()).start();
            if (!process.waitFor(INSTALL_MINUTES, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                return "Installing " + name + " took longer than " + INSTALL_MINUTES + " minutes and was stopped. "
                        + "Details: " + log;
            }
            if (process.exitValue() != 0 || !installed(loader, version, minecraft)) {
                return "The " + name + " installer failed. Details: " + log;
            }
            Files.deleteIfExists(log);
        } catch (IOException e) {
            return "Could not run the " + name + " installer: " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Installing " + name + " was interrupted.";
        } finally {
            // Downloaded again if it is ever needed: seven megabytes a version for a file run once.
            discard(installer);
            discard(installer.resolveSibling(installer.getFileName() + ".log"));
        }
        WorldPackMod.LOGGER.info("Installed {} into {}", name, root);
        return null;
    }

    /** Downloads to a temporary name, checks the published SHA-1, then moves into place. */
    /**
     * Deletes installers left by versions of this mod that kept them. Not a recent one, which
     * another instance may be running right now.
     */
    static void tidy() {
        Path installers = root().resolve("installers");
        if (!Files.isDirectory(installers)) return;
        long old = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1);
        try (var files = Files.list(installers)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if ((name.endsWith("-installer.jar") || name.endsWith("-installer.jar.log"))
                        && Files.getLastModifiedTime(file).toMillis() < old) discard(file);
            }
        } catch (IOException e) {
            // Only space: looked at again next start.
        }
    }

    private static void discard(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // Still open somewhere: tidy() gets it later.
        }
    }

    static String download(String url, Path target) {
        HttpClient http = HttpClient.newBuilder().sslContext(Tls.context()).connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            HttpResponse<String> sha = http.send(get(url + ".sha1"),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (sha.statusCode() != 200) return "no checksum published (HTTP " + sha.statusCode() + ")";
            String expected = sha.body().trim().split("\\s+")[0].toLowerCase(Locale.ROOT);

            HttpResponse<InputStream> response = http.send(get(url), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) return "HTTP " + response.statusCode();
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            try (InputStream in = response.body();
                 var out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                }
            }
            String actual = HexFormat.of().formatHex(digest.digest());
            if (!actual.equals(expected)) {
                Files.deleteIfExists(part);
                return "the file did not match its published checksum";
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return null;
        } catch (IOException | java.security.NoSuchAlgorithmException | RuntimeException e) {
            try {
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                // Overwritten next time.
            }
            return e.getMessage() == null ? e.toString() : e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    private static HttpRequest get(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", Modrinth.USER_AGENT)
                .timeout(TIMEOUT).GET().build();
    }
}
