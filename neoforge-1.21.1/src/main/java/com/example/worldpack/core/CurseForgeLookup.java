package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Turning a CurseForge modpack's numbers into something a person can act on, without an API key.
 *
 * <h2>The problem</h2>
 *
 * <p>A CurseForge manifest names its mods as {@code projectID} and {@code fileID} - two numbers and
 * nothing else. No name, no file name, no hash. Without an API key those numbers cannot be turned
 * into a download, which is why installing such a modpack ends with "and 47 more could not be
 * fetched" - a true statement that leaves somebody with no way forward.
 *
 * <h2>Two ways to read a number, because one of them is unreliable</h2>
 *
 * <p><b>The widget API</b> ({@code api.cfwidget.com}) is asked first. It is a long-standing public
 * service built for exactly this - a project id in, public project facts out, no key - and it
 * answers with the project's real title, its canonical address, and the file list. That last part
 * is what matters most: it gives the <em>actual jar name</em> behind a file id, which turns "do I
 * already have this?" from a guess about spelling into a question about a file on the disk.
 *
 * <p><b>CurseForge's own redirect</b> ({@code curseforge.com/projects/<id>}) is the fallback. It
 * gives the slug and nothing else, and it is measured rather than assumed: asked politely, with an
 * honest User-Agent, it is refused far more often than it answers, because the site sits behind bot
 * protection that does not care why the question is being asked. Good enough to catch what the
 * widget missed, not good enough to build on.
 *
 * <p>If both decline, the mod is still listed, with {@code /projects/<id>} beside it. That link
 * works in a browser whatever a script is told, so a refusal costs the name, not the way there.
 *
 * <h2>What crosses the wire</h2>
 *
 * <p>Public project numbers out of a modpack somebody chose to install, and nothing else. No key -
 * there is none to send here - no file, no account, no identifier belonging to the player. The
 * widget service sees a list of mod ids that are printed inside the modpack anybody can download.
 *
 * <h2>Why the Modrinth match is offered and never taken automatically</h2>
 *
 * <p>Nobody publishes a mapping from a CurseForge project to a Modrinth one. The evidence here is
 * that the slug exists on Modrinth <em>and</em> has a build for this loader and Minecraft version -
 * strong, and still not proof. A wrong match installs a different mod that looks right, which is a
 * worse outcome than a mod that is plainly missing, so a match is a row somebody confirms.
 *
 * <p>Only an exact slug is accepted. {@link Modrinth#resolveById} has a search fallback that is
 * right for "this server wants a mod called X" and wrong here: a fuzzy match found while resolving
 * a number nobody can read would be a guess on top of a guess.
 *
 * <p>Even an accepted match is a different build from the one the pack pinned. The version numbers
 * are shown for that reason - a pack balanced against one build is not the same pack against
 * another, and that is the player's call to make.
 *
 * <h2>Manners</h2>
 *
 * <p>One or two requests per mod, paced, and only ever on an explicit press - the same rule every
 * other network call in this mod follows.
 */
public final class CurseForgeLookup {

    private CurseForgeLookup() {
    }

    /** The same identification as everywhere else. See {@link Modrinth#USER_AGENT}. */
    private static final String USER_AGENT = Modrinth.USER_AGENT;

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    /** Between requests. A few hundred of these in a row should not look like a flood. */
    private static final long PACE_MILLIS = 120;

    /** A redirect chain longer than this is not a chain, it is a loop. */
    private static final int MAX_HOPS = 4;

    /** A project with more files than this is not something to walk looking for one id. */
    private static final int MAX_FILES = 4096;

    /** What a project id turned out to name. */
    public record Named(long projectId, long fileId, boolean required, String section, String slug,
                        String title, String fileName, String fileUrl) {

        /** True when something answered and there is a real project behind this. */
        public boolean known() {
            return !slug.isEmpty();
        }

        /** True when the exact jar the manifest asked for is known by name. */
        public boolean exact() {
            return !fileName.isEmpty();
        }

        /** The project's page, or the id link that redirects to it when the slug is unknown. */
        public String projectUrl() {
            return known()
                    ? "https://www.curseforge.com/minecraft/" + section + "/" + slug
                    : "https://www.curseforge.com/projects/" + projectId;
        }

        /**
         * The page for the exact build the modpack asked for.
         *
         * <p>The file id is the one number in the manifest worth keeping: it is the difference
         * between "go and find a version of this" and "here is the one the pack was built on".
         */
        public String link() {
            if (!fileUrl.isEmpty()) return fileUrl;
            return known() ? projectUrl() + "/files/" + fileId : projectUrl();
        }

        /** What to call this on a row. */
        public String label() {
            if (!title.isEmpty()) return title;
            if (known()) return prettify(slug);
            return "Project " + projectId;
        }

        static Named unknown(CurseForgeModpack.Listed listed) {
            return new Named(listed.projectId(), listed.fileId(), listed.required(),
                    "", "", "", "", "");
        }
    }

    /** What can be done about one of the modpack's mods. */
    public enum Status {
        /** The jar is in the folder already. Said, never assumed. */
        ALREADY_HERE,
        /** The same slug is on Modrinth with a build for this loader. Offered, never taken. */
        ON_MODRINTH,
        /** Nowhere but CurseForge. A link and a browser is the whole of what anyone can do. */
        LINK_ONLY
    }

    /**
     * One mod, and what is known about it.
     *
     * @param release the Modrinth build on offer, or null
     * @param have    the jar already in the folder that is this mod, or ""
     * @param certain whether {@code have} is the file the manifest named, rather than a jar whose
     *                mod id merely reads like this project's slug
     */
    public record Candidate(Named named, Status status, ModrinthBrowse.Release release, String have,
                            boolean certain) {

        public String title() {
            return named.label();
        }
    }

    /** How far along a survey is, for a screen that has to show something. */
    public interface Progress {
        void at(int done, int total, String what);
    }

    /**
     * Works out what can be done about every mod a manifest listed and could not fetch.
     *
     * <p>Blocking and slow by design - it is one or two web requests per mod. Never on a thread
     * anything is waiting on, and it stops the moment {@code keepGoing} says so, because a player
     * who closed the screen has already answered the question.
     */
    public static List<Candidate> survey(Path gameDir, List<CurseForgeModpack.Listed> listed,
                                         String loader, String minecraft,
                                         BooleanSupplier keepGoing, Progress progress) {
        Map<String, String> here = installedIds(gameDir);
        List<Candidate> out = new ArrayList<>();
        HttpClient http = client();

        int done = 0;
        for (CurseForgeModpack.Listed one : listed) {
            if (!keepGoing.getAsBoolean()) return out;

            Named named = resolve(http, one);
            if (progress != null) progress.at(done, listed.size(), named.label());
            done++;

            // The file the manifest actually named, when anything was willing to say what it is
            // called. This is the only answer here that is a fact rather than a resemblance.
            if (named.exact() && ModInstall.onDisk(gameDir, named.fileName())) {
                out.add(new Candidate(named, Status.ALREADY_HERE, null, named.fileName(), true));
                continue;
            }

            String looksLike = matching(named, here);
            if (!looksLike.isEmpty()) {
                out.add(new Candidate(named, Status.ALREADY_HERE, null, looksLike, false));
                continue;
            }

            ModrinthBrowse.Release release = named.known()
                    ? onModrinth(named.slug(), loader, minecraft)
                    : null;
            out.add(release != null
                    ? new Candidate(named, Status.ON_MODRINTH, release, "", false)
                    : new Candidate(named, Status.LINK_ONLY, null, "", false));
            pace();
        }
        if (progress != null) progress.at(done, listed.size(), "");
        return out;
    }

    // ------------------------------------------------------------- one project

    private static Named resolve(HttpClient http, CurseForgeModpack.Listed listed) {
        Named widget = fromWidget(http, listed);
        if (widget != null) return widget;

        String[] found = fromRedirect(http, listed.projectId());
        if (found != null) {
            return new Named(listed.projectId(), listed.fileId(), listed.required(),
                    found[0], found[1], "", "", "");
        }
        // Not an error worth reporting. The id link still opens the right page in a browser, so
        // what is lost is the name, not the way there.
        return Named.unknown(listed);
    }

    /**
     * The widget service, which answers with the project's own words and its file list.
     *
     * <p>The file list is walked for the id the manifest gave, both in {@code files} and in the
     * per-version lists, because an older build is often only in the latter.
     */
    private static Named fromWidget(HttpClient http, CurseForgeModpack.Listed listed) {
        JsonObject root = json(http, "https://api.cfwidget.com/" + listed.projectId());
        if (root == null) return null;

        String url = "";
        JsonElement urls = root.get("urls");
        if (urls != null && urls.isJsonObject()) {
            url = string(urls.getAsJsonObject(), "curseforge");
            if (url.isEmpty()) url = string(urls.getAsJsonObject(), "project");
        }
        String[] parts = url.isEmpty() ? null : path(url);
        if (parts == null || parts.length < 3 || !parts[0].equals("minecraft")) return null;

        JsonObject file = fileById(root, listed.fileId());
        return new Named(listed.projectId(), listed.fileId(), listed.required(),
                parts[1], parts[2], string(root, "title"),
                file == null ? "" : string(file, "name"),
                file == null ? "" : string(file, "url"));
    }

    private static JsonObject fileById(JsonObject root, long fileId) {
        JsonObject direct = matchIn(root.get("files"), fileId);
        if (direct != null) return direct;

        JsonElement versions = root.get("versions");
        if (versions != null && versions.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : versions.getAsJsonObject().entrySet()) {
                JsonObject found = matchIn(entry.getValue(), fileId);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static JsonObject matchIn(JsonElement maybeArray, long fileId) {
        if (maybeArray == null || !maybeArray.isJsonArray()) return null;
        JsonArray array = maybeArray.getAsJsonArray();
        if (array.size() > MAX_FILES) return null;
        for (JsonElement one : array) {
            if (!one.isJsonObject()) continue;
            JsonObject file = one.getAsJsonObject();
            JsonElement id = file.get("id");
            try {
                if (id != null && id.isJsonPrimitive() && id.getAsLong() == fileId) return file;
            } catch (RuntimeException ignored) {
                // A file id that is not a number is a file this cannot be looking for.
            }
        }
        return null;
    }

    /**
     * Follows {@code /projects/<id>} far enough to learn the slug.
     *
     * <p>Redirects are followed by hand rather than by the client so that the answer is the
     * {@code Location} header and the page itself is never fetched. There is nothing in the page
     * this needs, and asking for it would be taking more than the question required.
     */
    private static String[] fromRedirect(HttpClient http, long projectId) {
        String url = "https://www.curseforge.com/projects/" + projectId;
        for (int hop = 0; hop < MAX_HOPS; hop++) {
            String location = redirect(http, url);
            if (location == null) return null;
            if (location.startsWith("/")) location = "https://www.curseforge.com" + location;

            String[] parts = path(location);
            if (parts.length >= 3 && parts[0].equals("minecraft")) {
                return new String[]{parts[1], parts[2]};
            }
            url = location;
        }
        return null;
    }

    private static String redirect(HttpClient http, String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .header("User-Agent", USER_AGENT)
                    .timeout(TIMEOUT)
                    .build();
            HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 != 3) return null;
            Optional<String> location = response.headers().firstValue("location");
            return location.orElse(null);
        } catch (Exception e) {
            WorldPackMod.LOGGER.debug("CurseForge did not answer for {}: {}", url, e.toString());
            return null;
        }
    }

    private static JsonObject json(HttpClient http, String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .timeout(TIMEOUT)
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) return null;
            JsonElement parsed = JsonParser.parseString(response.body());
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Exception e) {
            WorldPackMod.LOGGER.debug("No answer from {}: {}", url, e.toString());
            return null;
        }
    }

    private static String[] path(String url) {
        try {
            String raw = URI.create(url).getPath();
            if (raw == null) return new String[0];
            while (raw.startsWith("/")) raw = raw.substring(1);
            return raw.split("/");
        } catch (RuntimeException e) {
            return new String[0];
        }
    }

    // ----------------------------------------------------------- the two sides

    /**
     * The same slug on Modrinth, with a build for this loader and Minecraft version.
     *
     * <p>Exact only. See the class note on why a search fallback does not belong here.
     */
    private static ModrinthBrowse.Release onModrinth(String slug, String loader,
                                                     String minecraft) {
        List<ModrinthBrowse.Release> all = ModrinthBrowse.versions(slug, loader, minecraft);
        if (all == null || all.isEmpty()) return null;
        for (ModrinthBrowse.Release one : all) {
            if (one.stable()) return one;
        }
        return all.get(0);
    }

    /** Every mod id in the folder, squashed, against the jar that provides it. */
    private static Map<String, String> installedIds(Path gameDir) {
        Map<String, String> out = new LinkedHashMap<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            for (String id : jar.modIds()) out.putIfAbsent(squash(id), jar.enabledFileName());
        }
        return out;
    }

    /**
     * The installed jar whose mod id is this slug with different punctuation, or "".
     *
     * <p>A resemblance and not a fact, which is why what it finds is reported and never acted on.
     * Equality after squashing, never a prefix: {@code sodium} and {@code sodium-extra} are two
     * mods, and every near miss worth rejecting has one as a prefix of the other.
     */
    private static String matching(Named named, Map<String, String> here) {
        return named.known() ? here.getOrDefault(squash(named.slug()), "") : "";
    }

    // ---------------------------------------------------------------- fetching

    /**
     * What fetching one match came to.
     *
     * @param fileName the jar now in {@code mods/} - the match itself, or an older build of it
     *                 when the newest needs a newer loader than this game runs. Null on failure
     * @param note     for a person, when an older build was taken; otherwise null
     * @param problem  what went wrong, or null when it worked
     */
    public record Got(String fileName, String note, String problem) {
    }

    /**
     * Downloads one accepted match into {@code mods/}, switched off - and only a build that runs on
     * this game's loader. The match was the newest build, and the newest is the one most likely to
     * have moved on to a newer loader; see {@code ModInstall.fetchFitting}.
     */
    public static Got install(Path gameDir, Candidate candidate) {
        if (candidate.status() != Status.ON_MODRINTH || candidate.release() == null) {
            return new Got(null, null, "There is nothing to download for " + candidate.title() + ".");
        }
        ModrinthBrowse.Release release = candidate.release();
        if (ModInstall.onDisk(gameDir, release.fileName())) {
            return new Got(release.fileName(), null, null);
        }

        // Parked under the disabled name on arrival, so there is never a moment where a jar
        // nothing has accounted for is sitting in the folder switched on. Same rule as everywhere.
        PackTransfer.Platform now = PackTransfer.Platform.current();
        ModInstall.Fetched got = ModInstall.fetchFitting(gameDir.resolve("mods"),
                candidate.named().slug(), release, false, null,
                now == null ? "" : now.loader(), now == null ? "" : now.minecraft(), now);
        return new Got(got.fileName(), got.note(), got.problem());
    }

    /**
     * Puts jars that have just arrived into the pack the modpack created.
     *
     * <p>Otherwise they would sit in {@code mods/} switched off and belong to nothing - the mod
     * would be on the disk and absent from the pack that asked for it, which looks exactly like
     * the download having failed.
     *
     * <p>Pinned, for the same reason a modpack pins everything else it installs: the pack named one
     * build, and "whichever is newest" is a different pack.
     *
     * @return how many mods joined the pack
     */
    public static int addToPack(Path gameDir, String packName, Collection<String> fileNames) {
        LoadoutProfile pack = null;
        for (LoadoutProfile one : Storage.loadProfiles(gameDir)) {
            if (one.name.equals(packName)) pack = one;
        }
        if (pack == null || pack.readOnly || fileNames.isEmpty()) return 0;

        Set<String> wanted = new LinkedHashSet<>();
        for (String name : fileNames) wanted.add(squash(name));

        int added = 0;
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (!wanted.contains(squash(jar.enabledFileName()))) continue;
            pack.enabledMods.addAll(jar.modIds());
            pack.pin(jar);
            added++;
        }
        if (added > 0) {
            Storage.saveProfile(gameDir, pack);
            NewJars.rememberPackIds(gameDir, pack);
        }
        return added;
    }

    // ----------------------------------------------------------------- odds and ends

    private static String prettify(String slug) {
        StringBuilder sb = new StringBuilder(slug.length());
        boolean start = true;
        for (char c : slug.toCharArray()) {
            if (c == '-' || c == '_') {
                sb.append(' ');
                start = true;
                continue;
            }
            sb.append(start ? Character.toUpperCase(c) : c);
            start = false;
        }
        return sb.toString();
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static String squash(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    private static void pace() {
        try {
            Thread.sleep(PACE_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder()
                .sslContext(Tls.context())
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(TIMEOUT)
                .build();
    }
}
