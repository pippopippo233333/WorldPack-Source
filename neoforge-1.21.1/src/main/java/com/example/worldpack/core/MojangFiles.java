package com.example.worldpack.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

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
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A whole Minecraft version, from Mojang's own servers: the game, its libraries, its assets and the
 * Java it runs on. What a launcher does before it can start one, for {@link OtherGame}.
 *
 * <p>Into the folder {@link LoaderInstall} already shares between instances. Every file is checked
 * against the SHA-1 Mojang's version file gives for it. Files the launcher already has are linked
 * rather than downloaded, so a player with both versions installed waits seconds instead of minutes
 * and spends no disk on it.
 *
 * <p>Blocks on the network: workers only.
 */
final class MojangFiles {

    private static final String VERSIONS = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    private static final String JAVA = "https://launchermeta.mojang.com/v1/products/java-runtime/"
            + "2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
    private static final String ASSETS = "https://resources.download.minecraft.net/";
    private static final Duration TIMEOUT = Duration.ofSeconds(60);
    private static final int AT_ONCE = 12;
    private static final AtomicInteger PARTS = new AtomicInteger();

    private final HttpClient http = HttpClient.newBuilder().sslContext(Tls.context())
            .connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private final Path root;
    private final LoaderInstall.Progress progress;

    MojangFiles(Path root, LoaderInstall.Progress progress) {
        this.root = root;
        this.progress = progress;
    }

    /** One file to have. {@code have} is a copy the launcher may already keep, or null. */
    private record Wanted(String url, String sha1, long size, Path target, Path have, boolean executable) {
    }

    /** The version's own file, downloaded if it is not here yet. */
    Path version(String minecraft) throws IOException {
        Path file = this.root.resolve("versions").resolve(minecraft).resolve(minecraft + ".json");
        if (Files.isRegularFile(file)) return file;
        for (JsonElement raw : json(text(VERSIONS)).getAsJsonArray("versions")) {
            JsonObject v = raw.getAsJsonObject();
            if (!minecraft.equals(v.get("id").getAsString())) continue;
            one(new Wanted(v.get("url").getAsString(), v.get("sha1").getAsString(), -1, file, null, false));
            return file;
        }
        throw new IOException("Mojang lists no Minecraft " + minecraft);
    }

    /**
     * The game jar, its libraries and its assets.
     *
     * @param libraries the launcher's library folder, or null
     * @param assets    the launcher's assets folder, or null
     */
    void game(Path versionFile, Path libraries, Path assets) throws IOException {
        JsonObject version = json(Files.readString(versionFile, StandardCharsets.UTF_8));
        String id = version.get("id").getAsString();
        List<Wanted> files = new ArrayList<>();
        JsonObject client = version.getAsJsonObject("downloads").getAsJsonObject("client");
        files.add(wanted(client, versionFile.resolveSibling(id + ".jar"), null));
        for (JsonElement raw : version.getAsJsonArray("libraries")) {
            JsonObject lib = raw.getAsJsonObject();
            if (!LoaderLaunch.allowed(lib.getAsJsonArray("rules")) || !lib.has("downloads")) continue;
            JsonObject artifact = lib.getAsJsonObject("downloads").getAsJsonObject("artifact");
            if (artifact == null) continue;
            String path = artifact.get("path").getAsString();
            files.add(wanted(artifact, inside(this.root.resolve("libraries"), path),
                    libraries == null ? null : inside(libraries, path)));
        }
        all("Minecraft " + id, files);

        JsonObject index = version.getAsJsonObject("assetIndex");
        Path indexFile = this.root.resolve("assets/indexes").resolve(index.get("id").getAsString() + ".json");
        one(wanted(index, indexFile, null));
        List<Wanted> objects = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Map.Entry<String, JsonElement> e : json(Files.readString(indexFile, StandardCharsets.UTF_8))
                .getAsJsonObject("objects").entrySet()) {
            JsonObject object = e.getValue().getAsJsonObject();
            String hash = object.get("hash").getAsString();
            if (!hash.matches("[0-9a-f]{40}") || !seen.add(hash)) continue;
            String path = hash.substring(0, 2) + "/" + hash;
            objects.add(new Wanted(ASSETS + path, hash, object.get("size").getAsLong(),
                    this.root.resolve("assets/objects").resolve(path),
                    assets == null ? null : assets.resolve("objects").resolve(path), false));
        }
        all("Sounds and languages", objects);
    }

    /**
     * A Java of the major version this Minecraft asks for: this game's own, one the launcher keeps
     * beside it, or Mojang's.
     */
    Path java(Path versionFile) throws IOException {
        JsonObject wants = json(Files.readString(versionFile, StandardCharsets.UTF_8)).getAsJsonObject("javaVersion");
        int major = wants.get("majorVersion").getAsInt();
        Path mine = Path.of(System.getProperty("java.home"));
        if (Runtime.version().feature() == major) return mine.resolve("bin/java");
        if (mine.getParent() != null) {
            try (var beside = Files.list(mine.getParent())) {
                for (Path home : beside.toList()) {
                    if (majorOf(home) == major && executable(home) != null) return executable(home);
                }
            } catch (IOException ignored) {
                // Not a folder of Javas: Mojang's, then.
            }
        }

        String component = wants.get("component").getAsString();
        Path home = this.root.resolve("java").resolve(component);
        JsonObject platform = json(text(JAVA)).getAsJsonObject(platform());
        if (platform == null || !platform.has(component) || platform.getAsJsonArray(component).isEmpty()) {
            throw new IOException("Mojang has no Java " + major + " for this computer");
        }
        JsonObject manifest = platform.getAsJsonArray(component).get(0).getAsJsonObject().getAsJsonObject("manifest");
        Path manifestFile = this.root.resolve("java").resolve(component + ".json");
        one(wanted(manifest, manifestFile, null));
        List<Wanted> files = new ArrayList<>();
        Path java = null;
        for (Map.Entry<String, JsonElement> e : json(Files.readString(manifestFile, StandardCharsets.UTF_8))
                .getAsJsonObject("files").entrySet()) {
            JsonObject entry = e.getValue().getAsJsonObject();
            if (!"file".equals(entry.get("type").getAsString())) continue;
            Path target = inside(home, e.getKey());
            boolean runs = entry.has("executable") && entry.get("executable").getAsBoolean();
            JsonObject raw = entry.getAsJsonObject("downloads").getAsJsonObject("raw");
            files.add(new Wanted(raw.get("url").getAsString(), raw.get("sha1").getAsString(),
                    raw.get("size").getAsLong(), target, null, runs));
            if (e.getKey().endsWith("bin/java") || e.getKey().endsWith("bin/java.exe")) java = target;
        }
        if (java == null) throw new IOException("Mojang's Java " + major + " has no java in it");
        all("Java " + major, files);
        return java;
    }

    private static Path executable(Path home) {
        for (String name : new String[]{"bin/java.exe", "bin/java", "Contents/Home/bin/java"}) {
            if (Files.isRegularFile(home.resolve(name))) return home.resolve(name);
        }
        return null;
    }

    private static int majorOf(Path home) {
        try {
            for (String line : Files.readAllLines(home.resolve("release"), StandardCharsets.UTF_8)) {
                if (line.startsWith("JAVA_VERSION=")) {
                    return Integer.parseInt(line.replaceAll("[^0-9.]", "").split("\\.")[0]);
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Not a Java, or one that does not say.
        }
        return -1;
    }

    private static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean arm = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT).contains("aarch64");
        if (os.contains("win")) return arm ? "windows-arm64" : "windows-x64";
        if (os.contains("mac")) return arm ? "mac-os-arm64" : "mac-os";
        return "linux";
    }

    // ------------------------------------------------------------------ files

    /** A path from a downloaded list, refused when it would leave its folder. */
    private static Path inside(Path folder, String path) throws IOException {
        Path base = folder.toAbsolutePath().normalize();
        Path target = base.resolve(path).normalize();
        if (!target.startsWith(base)) throw new IOException("A file list names a path outside its folder");
        return target;
    }

    private static Wanted wanted(JsonObject download, Path target, Path have) {
        return new Wanted(download.get("url").getAsString(), download.get("sha1").getAsString(),
                download.get("size").getAsLong(), target, have, false);
    }

    private void all(String what, List<Wanted> files) throws IOException {
        List<Wanted> missing = new ArrayList<>();
        for (Wanted w : files) if (!here(w)) missing.add(w);
        if (missing.isEmpty()) return;
        long bytes = missing.stream().mapToLong(w -> Math.max(0, w.size())).sum();
        Files.createDirectories(this.root);
        if (Files.getFileStore(this.root).getUsableSpace() < bytes + (512L << 20)) {
            throw new IOException("There is not enough free space for " + what);
        }
        AtomicInteger done = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(AT_ONCE, r -> {
            Thread t = new Thread(r, "worldpack-minecraft-download");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<?>> running = new ArrayList<>();
            for (Wanted w : missing) {
                running.add(pool.submit(() -> {
                    one(w);
                    this.progress.step(what + ": " + done.incrementAndGet() + " of " + missing.size() + " files");
                    return null;
                }));
            }
            for (Future<?> f : running) f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(String.valueOf(e.getCause()));
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean here(Wanted w) {
        try {
            return Files.isRegularFile(w.target()) && (w.size() < 0 || Files.size(w.target()) == w.size());
        } catch (IOException e) {
            return false;
        }
    }

    /** Gets one file, trying a few times: thousands of small ones rarely all arrive the first time. */
    private void one(Wanted w) throws IOException {
        if (here(w)) return;
        Files.createDirectories(w.target().getParent());
        if (w.have() != null && Files.isRegularFile(w.have()) && w.sha1().equals(sha1(w.have()))) {
            Files.deleteIfExists(w.target());
            try {
                Files.createLink(w.target(), w.have());
            } catch (IOException | UnsupportedOperationException e) {
                Files.copy(w.have(), w.target(), StandardCopyOption.REPLACE_EXISTING);   // another drive
            }
            return;
        }
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            Path part = w.target().resolveSibling(w.target().getFileName() + "." + PARTS.incrementAndGet() + ".part");
            try {
                HttpResponse<InputStream> response = send(w.url(), HttpResponse.BodyHandlers.ofInputStream());
                try (InputStream in = response.body()) {
                    if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
                    Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
                }
                if (!w.sha1().equals(sha1(part))) throw new IOException("it did not match its checksum");
                if (w.executable()) part.toFile().setExecutable(true, false);
                Files.move(part, w.target(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (IOException e) {
                last = e;
                Files.deleteIfExists(part);
                if (Thread.currentThread().isInterrupted()) break;
            }
        }
        throw new IOException("Could not download " + w.target().getFileName() + ": "
                + (last == null ? "stopped" : last.getMessage()));
    }

    private static String sha1(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    private String text(String url) throws IOException {
        HttpResponse<String> response = send(url, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IOException("Mojang's server answered " + response.statusCode());
        return response.body();
    }

    private <T> HttpResponse<T> send(String url, HttpResponse.BodyHandler<T> body) throws IOException {
        try {
            return this.http.send(HttpRequest.newBuilder(URI.create(url)).header("User-Agent", Modrinth.USER_AGENT)
                    .timeout(TIMEOUT).GET().build(), body);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    private static JsonObject json(String text) throws IOException {
        try {
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Mojang's server sent something unreadable");
        }
    }
}
