package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;

/**
 * Finds mods on CurseForge, using a key the player supplied themselves.
 *
 * <h2>Why there is no key in this jar, and never will be</h2>
 *
 * <p>CurseForge's API requires a key issued per application. Shipping one would put it in every copy
 * of the mod, where {@code strings worldpack.jar} finds it in a second - and it would sit in this
 * repository's history for good. Beyond being a credential leak in the plainest sense, the key
 * holder is the party bound by CurseForge's terms and the party whose rate limit is being spent, so
 * a shipped key means every user's traffic is attributed to, and revocable against, the author.
 *
 * <p>There were only two honest options: run a proxy, or let each player bring their own key. This
 * is the second. {@code curseforgeApiKey} in the client config is blank by default, every method
 * here refuses to do anything without it, and a player who never sets one is in exactly the position
 * they were in before this class existed - told which mods to go and fetch by hand.
 *
 * <p>The key is sent to {@code api.curseforge.com} and nowhere else, in the {@code x-api-key}
 * header, over https. It is never logged, never written to a pack, never included in an export, and
 * never sent to this mod's author.
 *
 * <h2>Second best to Modrinth, on purpose</h2>
 *
 * <p>{@link Modrinth} is tried first and this is the fallback, for a reason that is about safety
 * rather than preference: Modrinth answers by <b>file hash</b>, which names one exact file, and
 * CurseForge's equivalent uses a bespoke fingerprint this class does not compute. So lookups here
 * are by <b>identity</b> - a slug that means the same thing as the mod id - which finds <em>a</em>
 * build of the right mod rather than <em>the</em> build a server is running. Same caveat as
 * {@link Modrinth#resolveById}, and the screen says so.
 *
 * <h2>Two ways an author can say no, and both are honoured</h2>
 *
 * <p>A project can opt out of third-party downloads. CurseForge expresses that twice - as
 * {@code allowModDistribution: false} on the project, and as a {@code null} {@code downloadUrl} on
 * the file - and this refuses on either. That is the author's decision about their own work, and
 * routing around it because the bytes are reachable another way would be both a term of use
 * violation and simply wrong.
 *
 * <h2>Rules about talking to the network at all</h2>
 *
 * <p>The same ones {@link Modrinth} follows: only on an explicit press, never on the render thread,
 * nothing about the player on the wire, and nothing kept that does not match the hash asked for.
 */
public final class CurseForge {

    private static final String API = "https://api.curseforge.com/v1";

    /** Minecraft. CurseForge's own id for the game, not something we get to choose. */
    private static final int GAME_ID = 432;

    /** The "Mods" class, so a resource pack or a world with the same slug cannot be the answer. */
    private static final int MODS_CLASS = 6;

    /** The same identification as everywhere else. See {@link Modrinth#USER_AGENT}. */
    private static final String USER_AGENT = Modrinth.USER_AGENT;
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    /** No mod jar is this big. A response claiming otherwise is not a mod jar. */
    private static final long MAX_JAR_BYTES = 512L * 1024L * 1024L;

    /** CurseForge's hash algorithm ids. 1 is SHA-1; 2 is MD5, which is not good enough here. */
    private static final int SHA1 = 1;

    private CurseForge() {
    }

    /**
     * One file CurseForge is willing to hand over, and the hash to check it against.
     *
     * <p>Shaped like {@link Modrinth.Hit} so the download screen does not care which one answered.
     */
    public record Hit(String sha1, String slug, String fileName, String url, long size) {

        public String projectUrl() {
            return "https://www.curseforge.com/minecraft/mc-mods/" + slug;
        }
    }

    /** Whether a key has been set. Everything else here returns null without one. */
    public static boolean configured(String apiKey) {
        return apiKey != null && !apiKey.isBlank();
    }

    /**
     * Finds a build of {@code modId} for this loader and Minecraft version, or null.
     *
     * <p>Blocking, and never to be called from the render thread.
     *
     * @param apiKey the player's own key, from the client config. Blank means "do nothing".
     */
    public static Hit resolveById(String modId, String loader, String minecraft, String apiKey) {
        return resolveById(modId, loader, minecraft, apiKey, null);
    }

    /**
     * The same, preferring the build whose version string is {@code wanted}.
     *
     * <p>See {@link Modrinth#resolveById(String, String, String, String)} for why the newest build
     * is the wrong answer whenever there is a better one: a mod's next major version can be a
     * different API, and the mods on the server that use it are still the versions the server has.
     *
     * @param wanted the version a server advertised for this mod, or null when nothing said
     */
    public static Hit resolveById(String modId, String loader, String minecraft, String apiKey,
                                  String wanted) {
        if (!configured(apiKey) || modId == null || modId.isBlank()) return null;

        HttpClient http = client();
        JsonObject project = findProject(http, modId, apiKey);
        if (project == null) return null;

        // The author's own answer about third-party downloads, asked before anything is fetched.
        JsonElement allowed = project.get("allowModDistribution");
        if (allowed != null && allowed.isJsonPrimitive() && !allowed.getAsBoolean()) {
            WorldPackMod.LOGGER.info("{} has opted out of third-party downloads on CurseForge.",
                    modId);
            return null;
        }

        JsonElement id = project.get("id");
        String slug = string(project, "slug");
        if (id == null || !id.isJsonPrimitive() || slug == null) return null;

        return newestFile(http, id.getAsLong(), slug, loader, minecraft, apiKey, wanted);
    }

    // ------------------------------------------------------------------ the project

    /**
     * The project whose slug means the same thing as this mod id.
     *
     * <p>Searched by slug rather than by free text, and then checked again on the way out with
     * {@link #sameName}. CurseForge's search is as happy to return a near miss as Modrinth's, and
     * installing a plausible wrong mod is worse than installing nothing - so a result that does not
     * equal the id, once punctuation stops mattering, is discarded.
     */
    private static JsonObject findProject(HttpClient http, String modId, String apiKey) {
        String url = API + "/mods/search?gameId=" + GAME_ID + "&classId=" + MODS_CLASS
                + "&slug=" + encode(modId);
        JsonObject body = get(http, url, apiKey);
        if (body == null) return null;

        JsonElement data = body.get("data");
        if (data == null || !data.isJsonArray()) return null;
        for (JsonElement raw : data.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject project = raw.getAsJsonObject();
            String slug = string(project, "slug");
            if (slug != null && sameName(modId, slug)) return project;
        }
        return null;
    }

    // ------------------------------------------------------------------ the file

    /**
     * The newest file of that project for this loader and Minecraft version.
     *
     * <p>CurseForge returns files newest first, so the first one that matches on both counts is the
     * answer. Both filters are applied here rather than trusted to the query: {@code modLoaderType}
     * is advisory on some projects, and a jar for the wrong loader that installs cleanly and then
     * fails to load is a worse outcome than not finding one.
     */
    private static Hit newestFile(HttpClient http, long projectId, String slug, String loader,
                                  String minecraft, String apiKey, String wanted) {
        String url = API + "/mods/" + projectId + "/files?pageSize=50&gameVersion="
                + encode(minecraft);
        JsonObject body = get(http, url, apiKey);
        if (body == null) return null;

        JsonElement data = body.get("data");
        if (data == null || !data.isJsonArray()) return null;
        JsonArray files = data.getAsJsonArray();

        // That version first, the newest second. Same shape as the Modrinth side and for the same
        // reason: a build that is not the one asked for still beats no build, so the preference
        // must not be allowed to turn into a filter.
        if (wanted != null && !wanted.isBlank()) {
            Hit named = pick(files, slug, loader, minecraft, wanted);
            if (named != null) return named;
            WorldPackMod.LOGGER.info("No file of {} on CurseForge calls itself '{}', so the newest "
                    + "one is being taken instead.", slug, wanted);
        }
        return pick(files, slug, loader, minecraft, null);
    }

    /**
     * One exact file, by the numbers a modpack manifest names it with.
     *
     * <p>A CurseForge modpack does not list mods by name or by hash; it lists a {@code projectID}
     * and a {@code fileID} and nothing else, so this is the only lookup that can turn a manifest
     * into something downloadable. It needs a key like everything else here, which is why a
     * modpack from CurseForge cannot be installed without one - see {@code CurseForgeModpack}.
     *
     * @return null when there is no key, the file is gone, or its author has told CurseForge not
     *         to serve it to anybody but their own launcher
     */
    public static Hit fileById(long projectId, long fileId, String apiKey) {
        if (!configured(apiKey)) return null;
        HttpClient http = client();

        JsonObject body = get(http, API + "/mods/" + projectId + "/files/" + fileId, apiKey);
        if (body == null) return null;
        JsonElement data = body.get("data");
        if (data == null || !data.isJsonObject()) return null;
        JsonObject file = data.getAsJsonObject();

        // The author's "no". Honoured here exactly as it is in pick().
        String download = string(file, "downloadUrl");
        if (download == null || download.isBlank() || !isCurseForgeDownload(download)) {
            WorldPackMod.LOGGER.info("CurseForge will not serve file {} of project {} to anything "
                    + "but its own launcher.", fileId, projectId);
            return null;
        }
        String sha1 = sha1Of(file);
        if (sha1 == null) return null;

        long size = file.has("fileLength") ? file.get("fileLength").getAsLong() : 0L;
        return new Hit(sha1, Long.toString(projectId), string(file, "fileName"), download, size);
    }

    /**
     * One pass over the file list, taking the first usable file.
     *
     * <p>With {@code wanted} set, only a file whose name or display name is that version. CurseForge
     * has no version-number field of its own worth the name - the display name is whatever the
     * author typed - so both are offered to {@link Versions#same} and either may answer.
     */
    private static Hit pick(JsonArray files, String slug, String loader, String minecraft,
                            String wanted) {
        for (JsonElement raw : files) {
            if (!raw.isJsonObject()) continue;
            JsonObject file = raw.getAsJsonObject();

            if (!mentions(file, minecraft) || !mentions(file, loader)) continue;
            if (wanted != null && !Versions.same(wanted, string(file, "displayName"),
                    string(file, "fileName"))) {
                continue;
            }

            // The second way an author says no. A null downloadUrl on a file means CurseForge will
            // not serve it to anything but their own client, and that is the end of it.
            String download = string(file, "downloadUrl");
            if (download == null || download.isBlank() || !isCurseForgeDownload(download)) continue;

            String sha1 = sha1Of(file);
            // No hash, no install. Everything else in this class can be wrong or hostile; the hash
            // check is the step that makes the result safe, and there is no version of this that
            // writes unverified bytes into mods/.
            if (sha1 == null) continue;

            long size = file.has("fileLength") ? file.get("fileLength").getAsLong() : 0L;
            return new Hit(sha1, slug, string(file, "fileName"), download, size);
        }
        return null;
    }

    /** Whether the file's {@code gameVersions} list contains this exact string, ignoring case. */
    private static boolean mentions(JsonObject file, String wanted) {
        JsonElement versions = file.get("gameVersions");
        if (versions == null || !versions.isJsonArray()) return false;
        for (JsonElement raw : versions.getAsJsonArray()) {
            if (raw.isJsonPrimitive() && raw.getAsString().equalsIgnoreCase(wanted)) return true;
        }
        return false;
    }

    private static String sha1Of(JsonObject file) {
        JsonElement hashes = file.get("hashes");
        if (hashes == null || !hashes.isJsonArray()) return null;
        for (JsonElement raw : hashes.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject hash = raw.getAsJsonObject();
            JsonElement algo = hash.get("algo");
            if (algo == null || !algo.isJsonPrimitive() || algo.getAsInt() != SHA1) continue;
            String value = string(hash, "value");
            if (value != null && !value.isBlank()) return value.toLowerCase(Locale.ROOT);
        }
        return null;
    }

    // ------------------------------------------------------------------ the download

    /**
     * Downloads one file and checks it is the one that was asked for.
     *
     * <p>Byte for byte the same contract as {@link Modrinth#download}: bounded as it streams, hashed
     * as it goes, and deleted rather than kept if the bytes are not the bytes that were promised.
     *
     * @return null on success, or a sentence saying what went wrong
     */
    public static String download(Hit hit, Path target) {
        if (!isCurseForgeDownload(hit.url())) return "That download is not on CurseForge.";
        if (hit.size() > MAX_JAR_BYTES) {
            return hit.fileName() + " claims to be " + (hit.size() / (1024 * 1024))
                    + " MB, which is not a mod jar.";
        }

        String problem = null;
        try {
            Files.createDirectories(target.getParent());
            if (SharedMods.take(hit.fileName(), hit.sha1(), target)) return null;
            // No key on the CDN request. The key authenticates a person to the API; the file host
            // does not need it, and sending a credential to a host that has no use for it is how
            // credentials end up in somebody's access log.
            HttpRequest request = HttpRequest.newBuilder(URI.create(hit.url()))
                    .header("User-Agent", USER_AGENT)
                    .timeout(TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<InputStream> response = client().send(request,
                    HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                return "CurseForge answered " + response.statusCode() + " for "
                        + hit.fileName() + ".";
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            // Never over the old file: it can be a link that other instances share.
            Files.deleteIfExists(target);
            long written = 0;
            try (InputStream in = response.body();
                 OutputStream out = Files.newOutputStream(target)) {
                byte[] buffer = new byte[16384];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    written += read;
                    if (written > MAX_JAR_BYTES) {
                        problem = hit.fileName() + " was larger than a mod jar can be.";
                        break;
                    }
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }

            if (problem == null) {
                String got = hex(digest.digest());
                if (!got.equalsIgnoreCase(hit.sha1())) {
                    problem = hit.fileName() + " did not match the hash CurseForge published. "
                            + "It was not installed.";
                }
            }
        } catch (IOException | RuntimeException e) {
            problem = "Could not download " + hit.fileName() + ": " + e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            problem = "The download was interrupted.";
        } catch (java.security.NoSuchAlgorithmException e) {
            problem = "This Java has no SHA-1, so nothing could be verified.";
        }

        if (problem != null) {
            // Outside the streams' scope, so the handle is closed before the delete - on Windows
            // removing an open file simply fails and the bad jar would survive.
            try {
                Files.deleteIfExists(target);
            } catch (IOException ignored) {
                WorldPackMod.LOGGER.error("A rejected download could not be deleted: {}", target);
            }
        }
        return problem;
    }

    /**
     * Whether a URL is somewhere this class is willing to download from.
     *
     * <p>Host-suffix matched against a dot, so {@code mediafilez.forgecdn.net} passes and
     * {@code forgecdn.net.evil.example} does not.
     */
    public static boolean isCurseForgeDownload(String url) {
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("forgecdn.net") || host.endsWith(".forgecdn.net")
                    || host.equals("curseforge.com") || host.endsWith(".curseforge.com");
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ plumbing

    private static HttpClient client() {
        return HttpClient.newBuilder()
                .sslContext(Tls.context())
                .connectTimeout(TIMEOUT)
                // NEVER: a redirect off api.curseforge.com would carry the player's key with it.
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** A GET against the API, with the key. Returns the parsed object, or null on any problem. */
    private static JsonObject get(HttpClient http, String url, String apiKey) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .header("x-api-key", apiKey)
                    .timeout(TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                // Said plainly, because the fix is a config edit and nothing else here can hint at
                // it. The key itself is not logged, then or ever.
                WorldPackMod.LOGGER.warn("CurseForge refused the API key in worldpack-client.toml "
                        + "({}). Check curseforgeApiKey.", response.statusCode());
                return null;
            }
            if (response.statusCode() != 200) {
                WorldPackMod.LOGGER.warn("CurseForge answered {}.", response.statusCode());
                return null;
            }
            JsonElement parsed = JsonParser.parseString(response.body());
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (IOException | RuntimeException e) {
            // The message can contain the URL but never a header, so the key cannot reach the log
            // through here.
            WorldPackMod.LOGGER.warn("Could not reach CurseForge: {}", e.toString());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * Whether a slug names the same mod as an id, once punctuation stops mattering.
     *
     * <p>The same rule {@link Modrinth} uses, and for the same reason: equality rather than a prefix
     * or a contains, because every near miss worth rejecting - {@code sodium}/{@code sodium-extra},
     * {@code create}/{@code create-fabric} - has the wanted id as a strict prefix of the wrong slug.
     */
    private static boolean sameName(String modId, String slug) {
        return squash(modId).equals(squash(slug));
    }

    private static String squash(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private static String string(JsonObject object, String key) {
        JsonElement e = object.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static String encode(String raw) {
        return java.net.URLEncoder.encode(raw, StandardCharsets.UTF_8);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                .append(Character.forDigit(b & 0xF, 16));
        return sb.toString();
    }
}
