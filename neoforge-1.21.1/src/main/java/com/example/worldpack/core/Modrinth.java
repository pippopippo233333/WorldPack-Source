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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Looks mods up on Modrinth by file hash, and fetches them from Modrinth.
 *
 * <h2>Why this exists, and why it is the security design rather than a convenience</h2>
 *
 * <p>The problem it solves: a player cannot join a server because they are missing mods, and would
 * like WorldPack to go and get them. The obvious implementation is for the server to send the jars.
 * That implementation is a remote code execution feature with a warning label on it — the operator of
 * any server you click on gets to put executable code in your {@code mods/} folder.
 *
 * <p>So the server sends a <b>manifest</b> — text: file names, mod ids, and a SHA-1 per mod — and
 * every actual byte comes from Modrinth. Three things follow from that, and they are the point:
 *
 * <ul>
 *   <li>a hostile server can name any file it likes, but it cannot <em>supply</em> one;</li>
 *   <li>what arrives is checked against the hash that was asked for, so a substituted file is
 *       discarded rather than installed;</li>
 *   <li>a mod that is <b>not on Modrinth cannot be installed this way at all</b>. Rather than being a
 *       gap, that is the safety property: it is exactly the set of files that could only have come
 *       from the server, and the player is told to obtain those themselves.</li>
 * </ul>
 *
 * <p>The "flag mods that are not on Modrinth" idea therefore is not a cosmetic warning bolted on at
 * the end. It falls out of the architecture, because being on Modrinth is <em>how</em> a file is
 * obtainable.
 *
 * <h2>Rules about talking to the network at all</h2>
 *
 * <ul>
 *   <li><b>Only ever on an explicit press.</b> Never at startup, never during play, never in the
 *       background, never speculatively. Modrinth's content rule 1.11 requires clear disclosure for
 *       uploading data to a server the user did not choose to connect to in-game, and keeping every
 *       request behind a button the player pushed is what keeps that disclosure narrow and true.</li>
 *   <li><b>Hashes out, files in.</b> No player name, no UUID, no instance details, no statistics,
 *       and nothing at all to this mod's author.</li>
 *   <li><b>Never on the render thread.</b> Every method here blocks on I/O. Callers run them on a
 *       worker and post the result back.</li>
 * </ul>
 */
public final class Modrinth {

    /** One request for a whole modpack, rather than one per mod. See {@link #resolve}. */
    private static final String BULK = "https://api.modrinth.com/v2/version_files";

    /**
     * Sent so Modrinth can see who is making the request, which their API documentation asks for.
     *
     * <p>Deliberately says what the software is and nothing about who is running it.
     */
    /** Public so every request this mod makes identifies itself the same way, icons included. */
    /**
     * Who is calling, in the shape Modrinth's guidelines ask for.
     *
     * <p>{@code project/version (contact)}. Every request this mod makes carries it - the bulk hash
     * lookup, the searches, the downloads and the icon fetch - because a platform that cannot tell
     * one caller from another has to treat unusual traffic as an attack, and the mod that gets
     * blocked is the anonymous one. It also means downloads are counted for the people who wrote
     * the mods being fetched, which is the half of this that is not about us.
     *
     * <p>The contact is the repository, not an email address. It identifies the project just as
     * well, and it does not put a personal address into a header sent to a third party on every
     * call.
     *
     * <p>The version comes from the jar manifest, so it is right without anybody remembering to
     * change it here, and falls back to a marker in a dev run where there is no manifest to read.
     */
    public static final String USER_AGENT = "WorldPack/" + WorldPackMod.version()
            + " (+https://github.com/pippopippo233333/WorldPack-Source)";

    /** A pack is hundreds of small requests' worth of data; a stall must not hang the screen. */
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    /**
     * Modrinth's own limit on a bulk lookup is generous, but not infinite, and a 600-mod pack is a
     * real thing. Chunked so a big pack is a handful of requests rather than one enormous one.
     */
    private static final int CHUNK = 200;

    /** No mod jar is this big. A response claiming otherwise is not a mod jar. */
    private static final long MAX_JAR_BYTES = 512L * 1024L * 1024L;

    private Modrinth() {
    }

    /**
     * What Modrinth knows about one file we asked about.
     *
     * @param requires the project ids this build cannot run without. Carried on the hit rather than
     *                 asked for later because the response it comes out of has already been
     *                 fetched - following a dependency afterwards would mean asking Modrinth a
     *                 second time for something it has already said.
     */
    public record Hit(String sha1, String projectId, String versionNumber, String fileName,
                      String url, long size, List<String> requires) {

        /** The same hit before dependencies were part of one, for callers that have none. */
        public Hit(String sha1, String projectId, String versionNumber, String fileName,
                   String url, long size) {
            this(sha1, projectId, versionNumber, fileName, url, size, List.of());
        }

        public String projectUrl() {
            return "https://modrinth.com/mod/" + projectId;
        }
    }


    /**
     * A mod the player has to go and find themselves, and everything known about it.
     *
     * <p>The download refuses to install anything Modrinth does not have, which leaves the player
     * needing to know <b>which</b> ones — by name, not as a count. Most of these are on CurseForge,
     * which is where a mod that is not on Modrinth usually lives.
     *
     * <p>WorldPack does not and will not query CurseForge for them. Their API requires a key issued
     * per application, and an open-source mod cannot ship one: the key would be in the jar for
     * anyone to lift, which is both a term of use nobody should agree to on a user's behalf and a
     * credential leak in the plainest sense. So this list is the honest end of the automation — it
     * names the mod as precisely as it can and leaves the searching to a person.
     *
     * @param fileName what the pack calls the jar, which is usually enough to search for
     * @param modIds   the ids it declares, for when the file name is unhelpful
     * @param sha1     the hash that was looked up, so the report can be checked
     */
    public record Elsewhere(String fileName, List<String> modIds, String sha1, String name) {

        public Elsewhere(String fileName, List<String> modIds, String sha1) {
            this(fileName, modIds, sha1, "");
        }

        /**
         * What to show a person who is about to go looking.
         *
         * <h2>A mod id is not a name</h2>
         *
         * <p>This is the one message in the mod that ends with the player doing the work by hand,
         * on a website this code cannot search, and it used to hand them {@code iteminteractions} -
         * a string chosen by an author for a config file, with the spaces taken out. Searching
         * CurseForge for that finds nothing, and there is nothing in the message to suggest what
         * else to try.
         *
         * <p>When a server runs WorldPack it says what each mod is <em>called</em> as well as what
         * it is called internally, so the name is usually right there. Shown first, with the id
         * after it in brackets, because the name is what a search box wants and the id is what
         * proves it is the right mod once they find it.
         */
        public String label() {
            String called = name == null ? "" : name.trim();
            String ids = modIds == null || modIds.isEmpty() ? "" : String.join(", ", modIds);
            if (!called.isEmpty() && !called.equalsIgnoreCase(ids)) {
                return ids.isEmpty() ? called : called + "  (" + ids + ")";
            }
            if (fileName != null && !fileName.isBlank()) return fileName;
            if (!ids.isEmpty()) return ids;
            return sha1;
        }

        /**
         * A search that is likely to find it, with the version noise taken out.
         *
         * <p>The name when there is one - it is what the mod is actually called, and it did not
         * have to be guessed at. Otherwise the old trick of cutting a file name at its first dash,
         * which is where the version usually starts.
         */
        public String searchTerm() {
            if (name != null && !name.isBlank()) return name.trim();
            String shown = label();
            int dash = shown.indexOf('-');
            String head = dash > 2 ? shown.substring(0, dash) : shown;
            return head.replace(".jar", "").replace('_', ' ').trim();
        }
    }

    /**
     * The answer to "which of these can be downloaded, and which cannot".
     *
     * @param found   hash to what Modrinth has, for everything it recognised
     * @param missing the hashes it did not recognise — the ones nobody can fetch for the player
     * @param failed  true when the lookup itself did not happen, which is not the same as "missing"
     */
    public record Lookup(Map<String, Hit> found, List<String> missing, boolean failed) {

        public boolean has(String sha1) {
            return found.containsKey(sha1.toLowerCase(Locale.ROOT));
        }

        /**
         * The unrecognised hashes, turned back into names a person can search for.
         *
         * <p>A hash is the right thing to ask Modrinth and the wrong thing to show a human, and the
         * gap between those two is exactly what made "3 mods could not be found" a useless message.
         *
         * @param names hash to the file name and ids the manifest gave it
         */
        public List<Elsewhere> elsewhere(Map<String, Elsewhere> names) {
            List<Elsewhere> out = new ArrayList<>();
            for (String sha1 : missing) {
                Elsewhere known = names.get(sha1.toLowerCase(Locale.ROOT));
                out.add(known != null ? known : new Elsewhere(null, List.of(), sha1));
            }
            return out;
        }
    }

    /** Package-private so {@link ModrinthBrowse} shares one client and one set of timeouts. */
    static HttpClient client() {
        return HttpClient.newBuilder()
                .sslContext(Tls.context())
                .connectTimeout(TIMEOUT)
                // NEVER: a redirect off api.modrinth.com is a redirect somewhere we did not choose
                // to talk to. Downloads follow their own rule below, where the host is checked.
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Asks Modrinth about a batch of file hashes.
     *
     * <p>Blocking, and never to be called from the render thread.
     *
     * @param sha1s lower-case SHA-1 hex, as {@code PackTransfer.Mod} stores them
     */
    public static Lookup resolve(List<String> sha1s) {
        Map<String, Hit> found = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        if (sha1s.isEmpty()) return new Lookup(found, missing, false);

        HttpClient http = client();
        for (int from = 0; from < sha1s.size(); from += CHUNK) {
            List<String> chunk = sha1s.subList(from, Math.min(sha1s.size(), from + CHUNK));
            if (!resolveChunk(http, chunk, found)) {
                // A failed lookup is reported as a failure, not as "these mods do not exist". The
                // difference matters: one means "try again later", the other means "give up on
                // these files forever", and showing the second when the first is true would send a
                // player hunting for mods that are perfectly available.
                return new Lookup(found, missing, true);
            }
        }
        for (String sha1 : sha1s) {
            if (!found.containsKey(sha1.toLowerCase(Locale.ROOT))) missing.add(sha1);
        }
        return new Lookup(found, missing, false);
    }

    private static boolean resolveChunk(HttpClient http, List<String> chunk, Map<String, Hit> into) {
        JsonObject body = new JsonObject();
        JsonArray hashes = new JsonArray();
        for (String sha1 : chunk) hashes.add(sha1.toLowerCase(Locale.ROOT));
        body.add("hashes", hashes);
        body.addProperty("algorithm", "sha1");

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(BULK))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .timeout(TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(),
                            StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                WorldPackMod.LOGGER.warn("Modrinth answered {} to a version lookup.",
                        response.statusCode());
                return false;
            }
            // The response is keyed by the hash we asked about, and a hash we did not ask about is
            // not something to act on - so the keys are matched against the request rather than
            // trusted. Everything below reads defensively for the same reason: this is somebody
            // else's JSON.
            JsonElement parsed = JsonParser.parseString(response.body());
            if (!parsed.isJsonObject()) return false;
            for (String sha1 : chunk) {
                String key = sha1.toLowerCase(Locale.ROOT);
                JsonElement entry = parsed.getAsJsonObject().get(key);
                if (entry == null || !entry.isJsonObject()) continue;
                Hit hit = readHit(key, entry.getAsJsonObject());
                if (hit != null) into.put(key, hit);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not reach Modrinth: {}", e.toString());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Picks the file in a version whose SHA-1 is the one we asked about. */
    private static Hit readHit(String sha1, JsonObject version) {
        JsonElement files = version.get("files");
        if (files == null || !files.isJsonArray()) return null;
        for (JsonElement raw : files.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject file = raw.getAsJsonObject();
            JsonElement hashes = file.get("hashes");
            if (hashes == null || !hashes.isJsonObject()) continue;
            JsonElement theirs = hashes.getAsJsonObject().get("sha1");
            if (theirs == null || !sha1.equalsIgnoreCase(theirs.getAsString())) continue;

            String url = string(file, "url");
            // A URL from a response still has to be a Modrinth one. Without this check, a
            // compromised or spoofed response could point a download anywhere at all.
            if (url == null || !isModrinthDownload(url)) return null;
            return new Hit(sha1, string(version, "project_id"), string(version, "version_number"),
                    string(file, "filename"), url,
                    file.has("size") ? file.get("size").getAsLong() : 0L,
                    ModrinthBrowse.requiredProjects(version));
        }
        return null;
    }

    static String string(JsonObject object, String key) {
        JsonElement e = object.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    /**
     * Whether a URL is somewhere this class is willing to download from.
     *
     * <p>Host-suffix matched against a dot, so {@code cdn.modrinth.com} passes and
     * {@code modrinth.com.evil.example} does not — the mistake this check exists to not make.
     */
    public static boolean isModrinthDownload(String url) {
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return false;
            String host = uri.getHost();
            if (host == null) return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("modrinth.com") || host.endsWith(".modrinth.com");
        } catch (RuntimeException e) {
            return false;
        }
    }


    // ------------------------------------------------------- resolving without a hash

    /**
     * Finds a mod on Modrinth from its <b>mod id</b>, when no hash is available.
     *
     * <h2>When this is used, and why it is second best</h2>
     *
     * <p>{@link #resolve} is the good path: a {@code .worldpack} manifest carries a SHA-1 per mod,
     * and a hash names one exact file. But a player rejected from a server never received a
     * manifest — the loader closed the connection during its own handshake, before WorldPack could
     * be told anything. All that survives is the list of mod ids the rejection named.
     *
     * <p>So this resolves by identity instead of by content. {@code wanted} narrows that back
     * down when there is something to narrow it with: the status ping a server answers carries a
     * version string per mod, and asking for that build rather than the newest one is the
     * difference between a pack that works and a pack that does not.
     *
     * <p>That matters more than "the server might turn you away again", which is how this was first
     * written. A mod's newest build can be a different major version with a different API, and the
     * mods that depend on it are still the versions the server has. The result is not a second
     * rejection; it is a {@code NoClassDefFoundError} during {@code common_setup} and an instance
     * that will not start - which is exactly what happened when this took the newest build of
     * {@code simplebedrockmodel} for a server whose {@code tacz} was built against the previous one.
     *
     * <p>A miss is not fatal. {@code wanted} is a preference and not a filter: when no build on
     * Modrinth carries that version string the newest is still taken, because it is better than
     * nothing and it is what this did before. The version a ping gives is a string a mod author
     * chose, and it does not have to be the string Modrinth chose for the same build.
     *
     * <h2>Slug first, search second, and that order is the whole trick</h2>
     *
     * <p>Measured against the live API:
     *
     * <ul>
     *   <li>A mod id is usually the project slug — {@code jei}, {@code create}, {@code embeddium},
     *       {@code journeymap}, {@code sodium} all answer 200. Some do not: {@code ftbquests} and
     *       {@code kotlinforforge} are 404, and those are what the search fallback is for.</li>
     *   <li><b>Search does not return archived, withheld or unlisted projects.</b> Searching for
     *       "magnesium" does not return the withheld Magnesium project at all. Asking for the slug
     *       directly <em>does</em>, and its files download normally — 200, real bytes.</li>
     * </ul>
     *
     * <p>Which is why the slug is tried first. Search-first would quietly consign every archived mod
     * to the "go and find this yourself" list while it was sitting there, perfectly downloadable,
     * the whole time. An archived project on Modrinth is a maintained-no-longer project, not a
     * removed one, and modpacks are full of them.
     *
     * @return what to download, or null when nothing on Modrinth matches
     */
    public static Hit resolveById(String modId, String loader, String minecraft) {
        return resolveById(modId, loader, minecraft, null);
    }

    /**
     * The same, preferring the build whose version string is {@code wanted}.
     *
     * @param wanted the version a server advertised for this mod, or null when nothing said
     */
    public static Hit resolveById(String modId, String loader, String minecraft, String wanted) {
        return resolveById(modId, loader, minecraft, wanted, null);
    }

    /**
     * The same, with the name the mod calls itself thrown in as a search.
     *
     * <h2>The ids that cannot be searched for at all</h2>
     *
     * <p>Everything below takes the id apart and asks about the pieces, which works when there are
     * pieces. {@code nochatreports} has none. It is <b>No Chat Reports</b> on Modrinth, slug
     * {@code no-chat-reports}, and the search index is over titles: the whole id returns three
     * unrelated projects, every prefix of it returns a family of similarly-named mods that are not
     * it, and no two-way split works either, because "chatreports" is not a word in the title. The
     * words are not recoverable from the id, and no amount of cleverness here changes that.
     *
     * <p>They do not have to be recovered. The server is running the mod and told us what it calls
     * it - see {@code WorldPackNet#modEntry} - so the name goes in as one more query, second, after
     * the id itself. Nothing else changes: the results are scored by
     * {@link #score(String, String, String)} exactly as before, so a name that finds the wrong
     * project finds a project whose file does not carry this mod id, and it is thrown away like any
     * other wrong answer.
     *
     * @param name what the mod calls itself, or null when nothing said
     */
    public static Hit resolveById(String modId, String loader, String minecraft, String wanted,
            String name) {
        HttpClient http = client();
        Hit direct = versionsFor(http, modId, loader, minecraft, wanted);
        if (direct != null) return direct;
        for (String slug : spelledWithHyphens(http, modId)) {
            Hit hit = versionsFor(http, slug, loader, minecraft, wanted);
            if (hit != null) return hit;
        }

        Set<String> tried = new LinkedHashSet<>();
        tried.add(modId.toLowerCase(Locale.ROOT));
        int looked = 0;
        Hit best = null;
        int bestScore = 0;
        budget:
        for (Map.Entry<String, List<String>> answered
                : searches(http, queries(modId, name), loader, minecraft)) {
            String query = answered.getKey();
            // Per query as well as overall. One broad query used to spend the entire budget: the id
            // mr_villager_guards asks about "villager" before it asks about "guards", the first
            // returns eight plausible strangers, and every one of them was opened - so the search
            // gave up two queries before the one whose very first hit is the right project. A
            // ladder whose rungs cannot all be reached is not a ladder.
            int here = 0;
            for (String slug : answered.getValue()) {
                if (!tried.add(slug.toLowerCase(Locale.ROOT))) continue;
                if (here++ >= MAX_PER_QUERY) break;
                if (looked++ >= MAX_CANDIDATES) break budget;

                Hit hit = versionsFor(http, slug, loader, minecraft, wanted);
                if (hit == null) continue;

                int score = score(modId, slug, hit.fileName());
                if (score == 0) {
                    WorldPackMod.LOGGER.debug("Modrinth search answered '{}' for mod id '{}', and "
                            + "its file '{}' does not carry that id. Ignoring it.",
                            slug, modId, hit.fileName());
                    continue;
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = hit;
                }
                // Nothing can beat a project that is named the mod id or ships a file that starts
                // with it, so the remaining queries are requests nobody needs to make.
                if (bestScore >= CERTAIN) return best;
            }
        }
        if (bestScore < CERTAIN) {
            Hit spelled = byInitials(http, modId, loader, minecraft, wanted);
            if (spelled != null) return spelled;
        }
        if (best != null && bestScore < CERTAIN) {
            WorldPackMod.LOGGER.info("Taking '{}' for mod id '{}' on weaker evidence than a name "
                    + "match: nothing better turned up.", best.fileName(), modId);
        }
        return best;
    }

    /**
     * The projects whose name is this mod id with one or two hyphens in it, most downloaded first.
     *
     * <p>{@code farmersdelight} is published as {@code farmers-delight}. The search answers that id
     * with an addon, {@code farmersdelight-notreepunching-pot}, and the addon was what got
     * downloaded. Nothing says where the hyphen goes, but Modrinth takes a list of names in one
     * request, so every spelling is asked for at once. Only the name differs in punctuation, which
     * is what {@link #sameName} already calls certain, so this comes before any searching.
     */
    private static List<String> spelledWithHyphens(HttpClient http, String modId) {
        String id = modId.toLowerCase(Locale.ROOT).replace('_', '-');
        if (!id.matches("[a-z0-9-]{4,40}")) return List.of();
        List<String> spellings = new ArrayList<>();
        if (!id.equals(modId.toLowerCase(Locale.ROOT))) spellings.add(id);
        for (int a = 1; a < id.length(); a++) {
            String once = id.substring(0, a) + "-" + id.substring(a);
            spellings.add(once);
            // Two hyphens is the square of the length, so only for ids where that stays one short
            // request.
            if (id.length() > TWO_HYPHENS) continue;
            for (int b = a + 2; b < once.length(); b++) {
                spellings.add(once.substring(0, b) + "-" + once.substring(b));
            }
        }
        spellings.removeIf(s -> s.contains("--"));

        JsonArray asked = new JsonArray();
        spellings.forEach(asked::add);
        JsonElement body = get(http, "https://api.modrinth.com/v2/projects?ids="
                + encode(asked.toString()));
        if (body == null || !body.isJsonArray()) return List.of();
        Map<String, Long> found = new LinkedHashMap<>();
        for (JsonElement raw : body.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject project = raw.getAsJsonObject();
            String slug = string(project, "slug");
            // The list also answers to project ids, which are not names.
            if (slug == null || !sameName(modId, slug)) continue;
            JsonElement downloads = project.get("downloads");
            found.put(slug, downloads == null || !downloads.isJsonPrimitive()
                    ? 0L : downloads.getAsLong());
        }
        List<String> out = new ArrayList<>(found.keySet());
        out.sort((x, y) -> Long.compare(found.get(y), found.get(x)));
        return out;
    }

    /** The longest id tried with two hyphens. Sixteen letters is 105 spellings, a 3 KB request. */
    private static final int TWO_HYPHENS = 16;

    /**
     * How good a match this project is for that mod id. Zero means it is not one.
     *
     * <h2>Why the first acceptable answer was the wrong thing to take</h2>
     *
     * <p>Searching Modrinth for {@code creeperoverhaul} returns exactly one project, and it is
     * <b>soulified-creeperoverhaul</b> - an addon, named after the mod it adds to. Its file is
     * {@code soulified-creeperoverhaul-1.0.jar}, which contains the mod id, so the loose half of
     * {@link #declares} accepted it and the search stopped. Creeper Overhaul itself is found by the
     * next query down, {@code creeper}, and was never reached. The client then downloaded the addon
     * and, following its dependencies, {@code soulified-1.0.jar} - a mod nobody had asked for, to
     * satisfy a mod nobody wanted.
     *
     * <p>An addon is always named after its host, so this is not a rare shape. The answer is not a
     * stricter rule - a stricter rule loses Oh The Biomes We've Gone, whose file is
     * {@code Oh-The-Biomes-Weve-Gone-NeoForge-2.6.0.jar} for mod id {@code biomeswevegone} and which
     * only the loose rule finds. The answer is to stop taking the first thing that clears the bar
     * and take the best thing that does.
     *
     * <p>The order, strongest first:
     *
     * <ol>
     *   <li><b>The project is named the mod id.</b> Nothing beats it.</li>
     *   <li><b>The file starts with the mod id.</b> A build named after what it provides.</li>
     *   <li><b>The mod id contains the project name.</b> {@code mr_villager_guards} and
     *       {@code villager-guards}: the id says what the project is, plus a prefix of its
     *       author's choosing.</li>
     *   <li><b>The file mentions the mod id somewhere.</b> True of the mod, and equally true of
     *       every addon to it, which is why it is last and why it never stops the search.</li>
     * </ol>
     */
    private static int score(String modId, String slug, String fileName) {
        if (sameName(modId, slug)) return CERTAIN;
        String id = squash(modId);
        String file = fileName == null ? "" : squash(fileName);
        // A longer alphabetic id is not this id: create_bbfe is not create_bb.
        if (!id.isEmpty() && file.startsWith(id)
                && (file.length() == id.length() || !Character.isLetter(file.charAt(id.length())))) {
            return CERTAIN;
        }
        if (named(modId, slug)) return 2;
        if (id.length() >= LOOSE_MATCH && file.contains(id)) return 1;
        return 0;
    }

    /** A score that cannot be improved on, so the search can stop the moment it sees one. */
    private static final int CERTAIN = 3;

    /**
     * How many projects are opened before giving up. Each one is an API call.
     *
     * <p>Small on purpose. This runs on an explicit press and a player is watching it; a search
     * that walks twenty projects to find nothing has spent twenty round trips proving what the
     * first three already suggested.
     */
    private static final int MAX_CANDIDATES = 12;

    /**
     * How many of one query's hits are worth opening.
     *
     * <p>Three, because search puts its best answer first and a query that has not produced the
     * right project in three is a query that was about the wrong word. Spending the rest of the
     * budget proving that costs the queries that come after it, which are the specific ones.
     */
    private static final int MAX_PER_QUERY = 3;

    /**
     * The shortest prefix worth searching for, and the most searches one lookup may make.
     *
     * <p>Four characters is where a prefix stops naming anything: "mowz" is still Mowzie's Mobs,
     * "mow" is a mowing mod and a lawnmower and whatever else. And the number of queries is capped
     * because this walks downwards through prefixes that mostly return nothing - a nine-letter id
     * would otherwise make six requests to find out that its project is named something else
     * entirely, which is a lot of waiting for a "not found".
     */
    private static final int MIN_PREFIX = 4;

    /** Where the short ladder starts. Longer than this and a prefix is a fragment, not a word. */
    private static final int LONG_PREFIX = 8;

    private static final int MAX_QUERIES = 14;

    /** Searches in flight at once. Small: a good first query usually ends the lookup by itself. */
    private static final int PARALLEL = 6;

    /** Answers taken for the one wide search that reads titles. Modrinth's own maximum. */
    private static final int WIDE_LIMIT = 100;

    /** Projects opened out of that wide search. A title that matched is nearly always the one. */
    private static final int WIDE_CANDIDATES = 3;

    /**
     * The searches worth making for one mod id, widest last.
     *
     * <p>Modrinth has no "find the project with this mod id" endpoint - search is over titles and
     * descriptions, so a mod whose project is named nothing like its id cannot be asked for
     * directly. {@code block_factorys_bosses} is on Modrinth as <b>Bosses'Rise</b>, slug
     * {@code bossesrise}: the id and the name share one word, and searching the id itself returns
     * literally nothing.
     *
     * <p>So the id is taken apart. First the whole thing, then its words, then the longest word on
     * its own - which is the query that finds Bosses'Rise, at position three of six. Widening a
     * search is only safe because of what happens to the results: see {@link #declares}.
     */
    private static List<String> queries(String modId, String name) {
        List<String> out = new ArrayList<>();
        String spaced = modId.replaceAll("[^A-Za-z0-9]+", " ").trim();
        if (!spaced.isEmpty()) out.add(spaced);

        // Second, when a server said one. It is the only query here that did not have to be guessed
        // at, and for an id with no word boundaries in it - nochatreports - it is the only one that
        // can work. Second rather than first so that a mod whose id is its slug still costs one
        // request, which is the common case.
        String named = name == null ? "" : name.replaceAll("[^A-Za-z0-9]+", " ").trim();
        if (named.length() >= 3 && !out.contains(named)) out.add(named);

        // Then the id read as the words somebody ran together to make it, which is the query shape
        // that was missing and the one that actually answers this. See ModIdWords: Modrinth searches
        // titles, a mod id is a title with the spaces taken out, so the id matches nothing while its
        // words match at once - pipeorgans is Create: Sound of Steam, and no prefix of it ever gets
        // there.
        //
        // This replaces splitting the id at every plausible position, which was measured and does
        // not work: it is exponential in the number of words, and because Modrinth requires every
        // term to match, a half-right split returns nothing at all - so there is no warmer answer to
        // steer the next guess by. Forty-eight blind queries a mod found three ids of eight. Reading
        // the words finds seven, at rank one or two, from the first query.
        for (String query : ModIdWords.queries(modId)) {
            if (out.size() >= MAX_QUERIES) break;
            if (!out.contains(query)) out.add(query);
        }

        // Every word, longest first, because there is no telling which one the project was named
        // after. block_factorys_bosses is found by "bosses" and not by "factorys", which instead
        // finds the same author's Biomes mod - opened, checked, and correctly thrown away.
        List<String> words = new ArrayList<>(List.of(spaced.split(" ")));
        words.sort((a, b) -> b.length() - a.length());
        for (String word : words) {
            // Only words, never fragments. Searching Modrinth for "the" or "mc" returns the front
            // page, and every result would then have to be opened just to be dismissed.
            if (word.length() >= 5 && !out.contains(word)) out.add(word);
        }

        // Then prefixes, longest first, for the ids that are several words run together.
        //
        // Splitting on punctuation cannot help with "mowziesmobs", which has none - and Modrinth's
        // search is over titles, where the mod is "Mowzie's Mobs". Searching the id finds nothing,
        // and so does every prefix down to "mowziesm"; "mowzies" finds it first try. There is no
        // way to know in advance where such a word ends, so the ones that are wrong are asked and
        // come back empty, which costs a request and nothing else.
        //
        // Longest first matters: a short prefix matches broadly, so asking those first would spend
        // the candidate budget opening plausible strangers before the specific query ever ran.
        //
        // But not one character at a time. Walking down from the full length spends every request
        // on prefixes that cannot be a word - "creeperoverhau", "creeperove", "creeperov" all
        // return the same wrong mod, and the budget runs out two letters before "creeper". The
        // boundary this is looking for is a word ending, and words in mod ids are short: after the
        // near-full-length attempt, the lengths worth asking about are eight down to four.
        String longest = words.isEmpty() ? "" : words.get(0);
        List<Integer> lengths = new ArrayList<>();
        lengths.add(longest.length() - 1);
        for (int n = LONG_PREFIX; n >= MIN_PREFIX; n--) lengths.add(n);
        for (int n : lengths) {
            if (n < MIN_PREFIX || n >= longest.length()) continue;
            String prefix = longest.substring(0, n);
            if (!out.contains(prefix)) out.add(prefix);
            if (out.size() >= MAX_QUERIES) break;
        }
        return out;
    }

    /**
     * Runs the searches, several at a time, and hands the answers back in the order they were asked.
     *
     * <h2>Why threads, when nothing here computes anything</h2>
     *
     * <p>Precisely because nothing here computes anything. A query is one HTTPS round trip to
     * Modrinth - a few hundred milliseconds during which this process sits with nothing to do - and
     * they were run one after another. A dozen of them is several seconds of a screen that looks
     * frozen to somebody who pressed a button, and the answers do not arrive any sooner for having
     * been asked in single file. The wait is the network, so the fix is to wait for them together.
     *
     * <p>The order of the answers is preserved, and that is not tidiness. The caller walks them
     * best query first and stops at the first project that certainly provides the mod, so keeping
     * the order is what guarantees that running them together changes <b>how long</b> the lookup
     * takes and never <b>which</b> project it picks.
     *
     * <p>In batches, and small ones. A good first query usually ends the lookup by itself, so firing
     * every query at once would spend somebody else's rate limit to save nothing. The pool is made
     * for the lookup and shut down after it: this happens on a button press a handful of times in a
     * session, and a permanent pool would be threads idling for hours.
     *
     * <p>A query that throws is a query that returned nothing, not a lookup that failed. The others
     * still ran, and one of them is usually the answer.
     */
    private static List<Map.Entry<String, List<String>>> searches(HttpClient http,
            List<String> queries, String loader, String minecraft) {
        List<Map.Entry<String, List<String>>> out = new ArrayList<>();
        if (queries.isEmpty()) return out;

        ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(PARALLEL, queries.size()), runnable -> {
                    Thread thread = new Thread(runnable, "worldpack-modrinth-search");
                    thread.setDaemon(true);
                    return thread;
                });
        try {
            for (int from = 0; from < queries.size(); from += PARALLEL) {
                List<String> batch =
                        queries.subList(from, Math.min(queries.size(), from + PARALLEL));
                List<Future<List<String>>> running = new ArrayList<>();
                for (String query : batch) {
                    running.add(pool.submit(() -> searchForSlugs(http, query, loader, minecraft)));
                }
                for (int i = 0; i < batch.size(); i++) {
                    List<String> slugs;
                    try {
                        slugs = running.get(i).get();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return out;
                    } catch (ExecutionException e) {
                        WorldPackMod.LOGGER.debug("A Modrinth search failed: {}", e.toString());
                        slugs = List.of();
                    }
                    out.add(Map.entry(batch.get(i), slugs));
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return out;
    }

    /**
     * Search up to 100 titles for an abbreviation when ordinary lookup has no certain match.
     * For example, create_bb spells Create: Blocks &amp; Bogies. Title initials only nominate a
     * candidate; a certain file/project score is still required, and the download path retains
     * its hash and jar metadata checks. Open at most three matching projects.
     */
    private static Hit byInitials(HttpClient http, String modId, String loader, String minecraft,
            String wanted) {
        String lead = ModIdWords.lead(modId);
        if (lead.isBlank()) return null;

        int opened = 0;
        for (Named candidate : searchTitled(http, lead, loader, minecraft)) {
            if (!ModIdWords.titleMatches(modId, candidate.title())) continue;
            if (opened++ >= WIDE_CANDIDATES) break;

            Hit hit = versionsFor(http, candidate.slug(), loader, minecraft, wanted);
            if (hit == null) continue;
            if (score(modId, candidate.slug(), hit.fileName()) < CERTAIN) {
                WorldPackMod.LOGGER.debug("'{}' spells the title '{}', but its file '{}' does not "
                        + "carry that id. Ignoring it.", modId, candidate.title(), hit.fileName());
                continue;
            }
            WorldPackMod.LOGGER.info("'{}' is short for '{}', found by searching '{}' and reading "
                    + "the titles.", modId, candidate.title(), lead);
            return hit;
        }
        return null;
    }

    /** A search answer, kept with the name its author gave it. */
    private record Named(String slug, String title) {
    }

    /**
     * One wide search, keeping the titles.
     *
     * <p>The ordinary search throws titles away and keeps slugs, because a slug is what the rest of
     * this asks about. {@link #byInitials} needs the name a person wrote, which is the only place an
     * abbreviation can be checked against.
     */
    private static List<Named> searchTitled(HttpClient http, String query, String loader,
            String minecraft) {
        String url = "https://api.modrinth.com/v2/search?index=relevance&limit=" + WIDE_LIMIT
                + "&query=" + encode(query)
                + "&facets=%5B%5B%22categories:" + encode(loader.toLowerCase(Locale.ROOT))
                + "%22%5D,%5B%22versions:" + encode(minecraft) + "%22%5D%5D";
        JsonElement body = get(http, url);
        if (body == null || !body.isJsonObject()) return List.of();
        JsonElement hits = body.getAsJsonObject().get("hits");
        if (hits == null || !hits.isJsonArray()) return List.of();

        List<Named> out = new ArrayList<>();
        for (JsonElement raw : hits.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            String slug = string(raw.getAsJsonObject(), "slug");
            String title = string(raw.getAsJsonObject(), "title");
            if (slug != null && !slug.isBlank() && title != null) out.add(new Named(slug, title));
        }
        return out;
    }

    /**
     * Whether a file Modrinth is offering is the jar for this mod id.
     *
     * <p><b>The proof that does not depend on names.</b> A slug is what a person called their
     * project; a file name is what their build produced, and by near-universal convention it starts
     * with the mod id. {@code bossesrise} ships {@code block_factorys_bosses-2.1.2-neo-1.21.1.jar},
     * which says plainly that this project is the one that provides
     * {@code block_factorys_bosses} - something no amount of comparing "bossesrise" to
     * "block_factorys_bosses" could ever establish.
     *
     * <p>This is what makes widening the search safe. The old rule refused anything whose slug was
     * not the id, which meant every mod named differently from its id was unreachable; the rule
     * before that trusted the first search hit, which installed {@code ftb-quests-precision-localizer}
     * when asked for {@code ftbquests}. Neither of those is a check on the artefact. This one is.
     *
     * <p>A prefix rather than a contains: {@code jei-1.21.1-neoforge.jar} must match {@code jei},
     * and {@code somethingjei-1.0.jar} must not.
     */
    static boolean declares(String modId, String fileName) {
        if (fileName == null || fileName.isBlank()) return false;
        String id = squash(modId);
        if (id.isEmpty()) return false;
        String file = squash(fileName);
        if (file.startsWith(id)) return true;
        // Anywhere in the name, but only for an id long enough that a coincidence is not credible.
        //
        // The prefix rule is right about builds named after their mod id, and Oh The Biomes We've
        // Gone is not one: mod id biomeswevegone, file Oh-The-Biomes-Weve-Gone-NeoForge-2.6.0.jar.
        // The id is in there, four characters in, and the prefix rule threw the project away - so a
        // server running it produced a client that was told the mod is not on Modrinth, when it is
        // the second search hit.
        //
        // Eight characters is where this stops being a guess. The failure the prefix rule was
        // written for is "jei" matching somethingjei; three-letter ids stay under the strict rule,
        // and a fourteen-character run of the exact id inside a file name is evidence.
        return id.length() >= LOOSE_MATCH && file.contains(id);
    }

    /** How long a mod id has to be before finding it anywhere in a file name means anything. */
    private static final int LOOSE_MATCH = 8;

    /**
     * What else has to come down for these to run, that this computer does not already have.
     *
     * <h2>The crash this exists to stop</h2>
     *
     * <p>A server asked a client for Creeper Overhaul. The fix resolved it, downloaded exactly that
     * one jar, built a pack naming it, and restarted into:
     *
     * <pre>Mod creeperoverhaul requires resourcefulconfig 3.0.0 or above
     * Currently, resourcefulconfig is not installed</pre>
     *
     * <p>Nothing in the fix was wrong about the mod it was asked for. The mistake was thinking that
     * a mod is a file. A server names the mods <em>it</em> runs, and it has no reason to name a
     * library that only exists because one of them needs it - so the list this screen works from is
     * a list of mods and not a list of jars, and downloading it literally installs a mod with a hole
     * underneath it.
     *
     * <p>{@code JoinPlan.addRequiredDependencies} already turns on a dependency <b>sitting in
     * {@code mods/} disabled</b>, and that covers the common case. It cannot cover this one: there
     * is nothing to turn on. The two halves belong together - enable what is here, fetch what is
     * not - and until this method existed only the first half had been written.
     *
     * <h2>What is on this computer wins over what is on Modrinth</h2>
     *
     * <p>A dependency is skipped when a jar here already declares it, even at another version and
     * even parked. The pack-building step will switch that jar on, and downloading a second copy of
     * a library that is already present is how an instance ends up with two versions of it in
     * {@code mods/} and the loader picking the wrong one - the {@code simplebedrockmodel} failure,
     * arrived at from the other direction.
     *
     * <p>Depth-first to a fixed point, because a dependency has dependencies, with the seen set
     * keyed on project id so a cycle ends and a diamond is fetched once.
     *
     * <h2>Already here is not the same as already on</h2>
     *
     * <p>A dependency found on disk is <b>named in the answer</b> rather than dropped from it, and
     * that distinction is the second half of this bug. Creeper Overhaul's jar declares geckolib and
     * resourcefulconfig and does not mention resourcefullib at all - but Modrinth's own dependency
     * list for that exact build names all three. The library was in {@code mods/}, disabled, so
     * nothing downloaded it and nothing switched it on either: the pack is built from what jars
     * declare, and no jar declared it. The client loaded Creeper Overhaul and died constructing it
     * on {@code ClassNotFoundException: com.teamresourceful.resourcefullib...}.
     *
     * <p>This is not a rare kind of mistake. A manifest is written by hand and a Modrinth
     * dependency list is filled in by the person publishing the file, and where they disagree the
     * publisher's list is the one that matched reality here. So both come back: what to fetch, and
     * what this computer already has and has to turn on.
     *
     * @param chosen     what is about to be downloaded, carrying its own {@link Hit#requires}
     * @param jars       everything in {@code mods/}, enabled and parked alike
     * @param unresolved filled in with the ones Modrinth has no build of for this loader and
     *                   version - which is a thing to tell the player, not a thing to guess about
     * @return what to download and what to switch on, in the order they were discovered
     */
    public record Needed(List<Hit> download, List<String> enable) {

        static final Needed NOTHING = new Needed(List.of(), List.of());
    }

    public static Needed alsoNeeded(Collection<Hit> chosen, List<ModJar> jars, String loader,
                                    String minecraft, List<String> unresolved) {
        Deque<String> queue = new ArrayDeque<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Hit hit : chosen) {
            if (hit.projectId() != null) seen.add(hit.projectId());
            queue.addAll(hit.requires());
        }
        if (queue.isEmpty()) return Needed.NOTHING;

        // Only the ids a jar declares itself. Bundled ids are not read here: opening every nested
        // jar in a large instance costs half a second, and the case it would catch - a dependency
        // carried inside another mod - is caught by the file-name check below anyway, because the
        // carrier's own jar is not what Modrinth would be handing us.
        Set<String> installed = new LinkedHashSet<>();
        Set<String> files = new LinkedHashSet<>();
        for (ModJar jar : jars) {
            for (String id : jar.modIds()) installed.add(id.toLowerCase(Locale.ROOT));
            files.add(jar.enabledFileName().toLowerCase(Locale.ROOT));
        }

        List<Hit> out = new ArrayList<>();
        List<String> enable = new ArrayList<>();
        while (!queue.isEmpty() && out.size() + enable.size() < MAX_EXTRA) {
            String projectId = queue.poll();
            if (projectId == null || projectId.isBlank() || !seen.add(projectId)) continue;

            ModrinthBrowse.Release dep = ModrinthBrowse.newestOf(projectId, loader, minecraft);
            if (dep == null) {
                // Named, and unobtainable here. Reported rather than skipped quietly: the mod that
                // needs it will not start, and the player is the only one who can do anything.
                unresolved.add(ModrinthBrowse.describe(List.of(projectId))
                        .getOrDefault(projectId, projectId));
                continue;
            }
            // Its own dependencies, whether or not the jar itself is wanted. A library already
            // here can still need something that is not.
            queue.addAll(dep.requires());

            // The id this project provides, as far as this computer can tell: the mod id of a
            // jar already here whose file name carries it. That is the id a pack has to name, and
            // it is not derivable from the project - "resourceful-lib" is not "resourcefullib".
            String here = null;
            for (String id : installed) {
                if (declares(id, dep.fileName())) here = id;
            }
            if (here != null) {
                WorldPackMod.LOGGER.info("{} is needed, and {} is already here providing it - it "
                        + "goes into the pack rather than being downloaded.", dep.fileName(), here);
                if (!enable.contains(here)) enable.add(here);
                continue;
            }
            if (files.contains(dep.fileName().toLowerCase(Locale.ROOT))) continue;
            out.add(new Hit(dep.sha1(), projectId, dep.number(), dep.fileName(), dep.url(),
                    dep.size(), dep.requires()));
        }
        return new Needed(out, enable);
    }

    /**
     * How many extra jars one press may pull in.
     *
     * <p>A cap rather than a limit anybody should hit: the deepest real chains are three or four,
     * and a number this size means a malformed or hostile dependency graph cannot turn one press
     * into an unbounded download.
     */
    private static final int MAX_EXTRA = 30;

    /**
     * Whether a project's own name is the recognisable part of this mod id.
     *
     * <p>The mirror of {@link #declares}, and it exists because evidence points both ways. That
     * method asks whether the mod id is in the file name, which catches a project named unlike its
     * id. This asks whether the <em>project</em> is inside the id, which catches the opposite: mod
     * id {@code mr_villager_guards}, project {@code villager-guards}, shipping
     * {@code villager-guards-v1.1.5.jar}. The file name carries the project's name and not the mod
     * id, so {@code declares} says no, correctly - and the id carries the project's name in full,
     * which is not a coincidence anybody needs to argue about.
     *
     * <p>Only for a project name long enough to mean something, by the same rule and for the same
     * reason as the loose half of {@code declares}: a three-letter slug inside a longer id is a
     * collision waiting to happen, and {@code jei} inside {@code somethingjeiextra} is exactly the
     * mistake this family of checks exists to avoid making.
     */
    private static boolean named(String modId, String slug) {
        String id = squash(modId);
        String project = squash(slug);
        return project.length() >= LOOSE_MATCH && id.contains(project);
    }

    /**
     * The build of one project that fits this loader and Minecraft version.
     *
     * <p>Two passes when a version was asked for, and the order is the whole of it: the first looks
     * only for that version, the second takes the newest, which is what happens anyway when nothing
     * was asked for. One pass with a "best so far" would need a rule for ranking two non-matches
     * against each other, and there is no information here to rank them with.
     */
    /**
     * Every build of one project, newest first, as jars that can be fetched.
     *
     * <h2>Why a list, when every other caller wants one</h2>
     *
     * <p>Because {@link com.example.worldpack.core.BuildHunt} is not choosing a version, it is
     * <b>identifying</b> one: the server named the channels its build registers, and the way to
     * find that build is to look inside candidates until one has them. That needs the candidates,
     * not this class's opinion about which is best.
     *
     * <p>Ordering is Modrinth's own, which is newest first, and it is the right order for this: a
     * server running the current build is the ordinary case, and the walk stops at the first match.
     *
     * @param limit how many to return; the caller pays a download for each one it looks at
     */
    public static List<Hit> buildsOf(String projectId, String loader, String minecraft, int limit) {
        if (projectId == null || projectId.isBlank() || limit <= 0) return List.of();
        String url = "https://api.modrinth.com/v2/project/" + encode(projectId)
                + "/version?loaders=%5B%22" + encode(loader.toLowerCase(Locale.ROOT))
                + "%22%5D&game_versions=%5B%22" + encode(minecraft) + "%22%5D";
        JsonElement body = get(client(), url);
        if (body == null || !body.isJsonArray()) return List.of();

        List<Hit> out = new ArrayList<>();
        for (JsonElement raw : body.getAsJsonArray()) {
            if (out.size() >= limit) break;
            if (!raw.isJsonObject()) continue;
            Hit hit = primaryFile(raw.getAsJsonObject());
            if (hit != null) out.add(hit);
        }
        return out;
    }

    private static Hit versionsFor(HttpClient http, String slug, String loader, String minecraft,
                                   String wanted) {
        String url = "https://api.modrinth.com/v2/project/" + encode(slug)
                + "/version?loaders=%5B%22" + encode(loader.toLowerCase(Locale.ROOT))
                + "%22%5D&game_versions=%5B%22" + encode(minecraft) + "%22%5D";
        JsonElement body = get(http, url);
        if (body == null || !body.isJsonArray()) return null;

        JsonArray versions = body.getAsJsonArray();
        if (wanted != null && !wanted.isBlank()) {
            for (JsonElement raw : versions) {
                if (!raw.isJsonObject()) continue;
                Hit hit = primaryFile(raw.getAsJsonObject());
                if (hit == null) continue;
                if (Versions.same(wanted, hit.versionNumber(), hit.fileName())) {
                    WorldPackMod.LOGGER.debug("Taking {} {} from Modrinth, which is the version the "
                            + "server said it was running.", slug, hit.versionNumber());
                    return hit;
                }
            }
            WorldPackMod.LOGGER.info("No build of {} on Modrinth calls itself '{}', so the newest "
                    + "one is being taken instead.", slug, wanted);
        }

        // Newest first, which is how Modrinth returns them; the first that has a usable primary
        // file wins. No cleverness about picking a "best" version, because there is no information
        // here to be clever with.
        for (JsonElement raw : versions) {
            if (!raw.isJsonObject()) continue;
            Hit hit = primaryFile(raw.getAsJsonObject());
            if (hit != null) return hit;
        }
        return null;
    }

    /** The jar a version is actually distributed as, with its own hash for the transfer check. */
    private static Hit primaryFile(JsonObject version) {
        JsonElement files = version.get("files");
        if (files == null || !files.isJsonArray()) return null;
        JsonObject chosen = null;
        for (JsonElement raw : files.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject file = raw.getAsJsonObject();
            String name = string(file, "filename");
            if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            boolean primary = file.has("primary") && file.get("primary").getAsBoolean();
            if (primary) {
                chosen = file;
                break;
            }
            if (chosen == null) chosen = file;
        }
        if (chosen == null) return null;

        JsonElement hashes = chosen.get("hashes");
        if (hashes == null || !hashes.isJsonObject()) return null;
        String sha1 = string(hashes.getAsJsonObject(), "sha1");
        String url = string(chosen, "url");
        if (sha1 == null || url == null || !isModrinthDownload(url)) return null;

        // The hash comes from Modrinth here, not from a manifest, so it is an integrity check on the
        // transfer rather than a check of anybody's claim. Worth being clear-eyed about: in the
        // hash-first path the manifest and Modrinth have to agree, and here there is only one
        // source. It still catches a truncated or corrupted download, which is what it is for.
        return new Hit(sha1.toLowerCase(Locale.ROOT), string(version, "project_id"),
                string(version, "version_number"), string(chosen, "filename"), url,
                chosen.has("size") ? chosen.get("size").getAsLong() : 0L,
                ModrinthBrowse.requiredProjects(version));
    }

    /**
     * The projects Modrinth offers for a query, best first.
     *
     * <p>Several rather than one, because the right answer is regularly not the first: searching
     * "bosses" puts Bosses'Rise third. Taking one hit and trusting it was the original bug here;
     * taking one hit and demanding its slug match the id was the overcorrection. Taking several and
     * checking each against {@link #declares} is the version that can be both wide and safe.
     *
     * <p>Filtered to this loader and this Minecraft version, so the candidates are at least things
     * that could run here.
     */
    private static List<String> searchForSlugs(HttpClient http, String query, String loader,
                                               String minecraft) {
        // index=relevance, spelled out rather than left to the default. It is already the
        // default, and this is the one thing in the query that must never quietly change: the
        // ladder in queries() assumes the best answer to a good query comes back first, and any
        // other ordering - downloads above all - turns the first three hits into a popularity
        // contest that the right project can easily lose. See labrinth's text_query, which ranks
        // name above slug above author above summary.
        String url = "https://api.modrinth.com/v2/search?index=relevance&limit=" + MAX_CANDIDATES
                + "&query=" + encode(query)
                + "&facets=%5B%5B%22categories:" + encode(loader.toLowerCase(Locale.ROOT))
                + "%22%5D,%5B%22versions:" + encode(minecraft) + "%22%5D%5D";
        JsonElement body = get(http, url);
        if (body == null || !body.isJsonObject()) return List.of();
        JsonElement hits = body.getAsJsonObject().get("hits");
        if (hits == null || !hits.isJsonArray()) return List.of();

        List<String> slugs = new ArrayList<>();
        for (JsonElement raw : hits.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            String slug = string(raw.getAsJsonObject(), "slug");
            if (slug != null && !slug.isBlank()) slugs.add(slug);
        }
        return slugs;
    }

    static JsonElement get(HttpClient http, String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", USER_AGENT)
                    .timeout(TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            // 429: too many requests this minute. Lookups run several at a time, and a refusal read
            // as "no such project" would send a mod to the not-found list for nothing. Wait for
            // the window Modrinth names (capped), twice at most.
            for (int retry = 0; retry < 2 && response.statusCode() == 429; retry++) {
                long wait = response.headers().firstValue("X-Ratelimit-Reset")
                        .map(s -> {
                            try {
                                return Long.parseLong(s.trim());
                            } catch (NumberFormatException e) {
                                return 2L;
                            }
                        }).orElse(2L);
                Thread.sleep(Math.max(1, Math.min(30, wait)) * 1000L);
                response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            }
            // 404 is an answer, not a failure: it means Modrinth has no project by that name, which
            // is exactly what the caller is trying to find out.
            if (response.statusCode() != 200) return null;
            return JsonParser.parseString(response.body());
        } catch (IOException | RuntimeException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * Whether a slug names the same mod as an id, once punctuation stops mattering.
     *
     * <p>Modrinth slugs are hyphenated where mod ids are run together, so {@code kotlinforforge} and
     * {@code kotlin-for-forge} are the same mod and must match. Everything else must not: measured
     * against the real API, this accepts {@code ftbquests}/{@code ftb-quests} and
     * {@code kotlinforforge}/{@code kotlin-for-forge} while rejecting
     * {@code ftbquests}/{@code ftb-quests-precision-localizer}, {@code create}/{@code create-fabric}
     * and {@code sodium}/{@code sodium-extra} - the last two being exactly the near-miss that would
     * install a plausible wrong mod.
     *
     * <p>Equality rather than a prefix or a contains, deliberately. Every one of those rejections is
     * a case where the wanted id is a strict prefix of the wrong slug.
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

    static String encode(String raw) {
        return java.net.URLEncoder.encode(raw, StandardCharsets.UTF_8);
    }

    /**
     * Downloads one file and checks it is the one that was asked for.
     *
     * <p>The hash check is not a nicety: it is what makes the whole design safe. Everything upstream
     * — the manifest, the lookup, the URL — can be wrong or hostile, and this is the step that
     * refuses to keep the result unless the bytes are the bytes the pack asked for.
     *
     * @param target where to put it; a partial or wrong download is deleted rather than left
     * @return null on success, or a sentence saying what went wrong
     */
    public static String download(Hit hit, Path target) {
        return download(hit, target, null);
    }

    /** How far one download has got, in bytes; {@code size} is 0 when the server did not say. */
    @FunctionalInterface
    public interface Bytes {
        void at(long got, long size);
    }

    /**
     * How long a download may go without a single byte before it is given up. {@link #TIMEOUT}
     * covers only the wait for the response to begin; without this, a connection that stopped
     * mid-file would leave an install waiting forever, which looks exactly like a frozen screen.
     */
    private static final long STALL_MILLIS = 90_000L;

    /** One daemon thread that watches every running download for a stall. */
    private static final java.util.concurrent.ScheduledExecutorService WATCHDOG =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "worldpack-download-watchdog");
                t.setDaemon(true);
                return t;
            });

    /**
     * The same, reporting bytes as they arrive.
     *
     * @param bytes told how far it has got, or null
     */
    public static String download(Hit hit, Path target, Bytes bytes) {
        if (!isModrinthDownload(hit.url())) return "That download is not on Modrinth.";
        if (hit.size() > MAX_JAR_BYTES) {
            return hit.fileName() + " claims to be " + (hit.size() / (1024 * 1024))
                    + " MB, which is not a mod jar.";
        }

        String problem = null;
        // A stalled read is parked on a queue inside the HTTP client, and parking answers an
        // interrupt - which the client turns into an IOException. So the watchdog interrupts this
        // thread when nothing has arrived for STALL_MILLIS, and the flag is cleared again below.
        Thread self = Thread.currentThread();
        java.util.concurrent.atomic.AtomicLong lastByte =
                new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        java.util.concurrent.atomic.AtomicBoolean stalled =
                new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.ScheduledFuture<?> watch = WATCHDOG.scheduleAtFixedRate(() -> {
            if (System.currentTimeMillis() - lastByte.get() > STALL_MILLIS
                    && stalled.compareAndSet(false, true)) {
                self.interrupt();
            }
        }, 5, 5, java.util.concurrent.TimeUnit.SECONDS);
        try {
            Files.createDirectories(target.getParent());
            if (SharedMods.take(hit.fileName(), hit.sha1(), target)) return null;
            HttpRequest request = HttpRequest.newBuilder(URI.create(hit.url()))
                    .header("User-Agent", USER_AGENT)
                    .timeout(TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<InputStream> response = client().send(request,
                    HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                return "Modrinth answered " + response.statusCode() + " for " + hit.fileName() + ".";
            }

            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            long size = response.headers().firstValueAsLong("Content-Length").orElse(hit.size());
            // Never over the old file: it can be a link that other instances share.
            Files.deleteIfExists(target);
            long written = 0;
            long told = 0;
            try (InputStream in = response.body();
                 OutputStream out = Files.newOutputStream(target)) {
                byte[] buffer = new byte[16384];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    written += read;
                    lastByte.set(System.currentTimeMillis());
                    if (bytes != null && written - told >= 256 * 1024) {
                        told = written;
                        bytes.at(written, size);
                    }
                    // Bounded as it streams. Content-Length is a claim, and this is the number that
                    // is actually true.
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
                    problem = hit.fileName() + " did not match the hash the pack asked for. "
                            + "It was not installed.";
                }
            }
        } catch (IOException | RuntimeException e) {
            problem = "Could not download " + hit.fileName() + ": " + e;
        } catch (InterruptedException e) {
            if (!stalled.get()) Thread.currentThread().interrupt();
            problem = "The download was interrupted.";
        } catch (java.security.NoSuchAlgorithmException e) {
            problem = "This Java has no SHA-1, so nothing could be verified.";
        } finally {
            watch.cancel(false);
        }
        if (stalled.get()) {
            // Ours, not the caller's: clear it so the next download on this thread is not cut off.
            Thread.interrupted();
            problem = hit.fileName() + " stopped arriving for " + (STALL_MILLIS / 1000)
                    + " seconds, so the download was given up. Try again.";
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

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                .append(Character.forDigit(b & 0xF, 16));
        return sb.toString();
    }
}
