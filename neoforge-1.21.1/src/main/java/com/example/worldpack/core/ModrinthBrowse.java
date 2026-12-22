package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Searching Modrinth, as opposed to {@link Modrinth}, which resolves a mod id somebody already has.
 *
 * <h2>Why the loader and the version are not settings</h2>
 *
 * <p>Everything here is filtered by the running loader and Minecraft version at the API, in the
 * facets, rather than by discarding rows afterwards. A Fabric mod does not appear and get greyed
 * out; it never comes back at all. That is the difference between a browser somebody can trust and
 * one that has to be read carefully, and it is why those two facets are not exposed as filters -
 * there is no answer to "show me mods for a loader I am not running" that ends well.
 *
 * <p>The facet is necessary and not sufficient, which is the part worth being careful about. A
 * project listed for 1.21.1 can have its only 1.21.1 build be for another loader, because the
 * project's facets are the union over all its files. So a download is only ever offered from
 * {@link #versions}, which asks for the files themselves - and a project with none for this pair
 * says so instead of offering a jar that will not load.
 *
 * <h2>Nothing here touches the network by itself</h2>
 *
 * <p>Every method blocks on a socket and every one of them is called from a worker thread by
 * somebody who pressed something. No caching, no prefetch, no speculative page two.
 */
public final class ModrinthBrowse {

    private static final String API = "https://api.modrinth.com/v2";

    /** How many results a page holds. Ten fits a chat window and a chest row-set alike. */
    public static final int PER_PAGE = 20;

    /**
     * The categories Modrinth offers for mods, fixed here rather than fetched.
     *
     * <p>Fetched would mean a network call to draw a menu, and this list changes about once a year.
     * It is checked against {@code /v2/tag/category} rather than invented.
     *
     * <p><b>Loaders are deliberately absent</b>, and that is the one trap in this API worth naming:
     * Modrinth stores loaders and categories in the <em>same</em> {@code categories} field. Offering
     * "fabric" here would let somebody set a category that contradicts the loader lock, and the two
     * would silently AND to nothing. The nineteen below are what {@code /v2/tag/category} returns
     * for {@code project_type: mod}, and none of them is a loader.
     */
    public static final List<String> CATEGORIES = List.of(
            "adventure", "cursed", "decoration", "economy", "equipment", "food", "game-mechanics",
            "library", "magic", "management", "minigame", "mobs", "optimization", "social",
            "storage", "technology", "transportation", "utility", "worldgen");

    /**
     * How results are ordered. A parameter rather than a facet, so it cannot conflict with a filter.
     */
    public enum Sort {
        RELEVANCE("relevance", "best match"),
        DOWNLOADS("downloads", "most downloaded"),
        FOLLOWS("follows", "most followed"),
        NEWEST("newest", "newest projects"),
        UPDATED("updated", "recently updated");

        private final String index;
        private final String label;

        Sort(String index, String label) {
            this.index = index;
            this.label = label;
        }

        public String index() {
            return index;
        }

        public String label() {
            return label;
        }

        public static Sort of(String raw) {
            for (Sort s : values()) {
                if (s.index.equalsIgnoreCase(raw) || s.name().equalsIgnoreCase(raw)) return s;
            }
            return RELEVANCE;
        }
    }

    /**
     * One search, in full.
     *
     * @param text           what to search for; blank browses everything this loader can run
     * @param loader         the running loader, locked
     * @param minecraft      the running Minecraft version, locked
     * @param category       one of {@link #CATEGORIES}, or blank
     * @param openSourceOnly restrict to projects with an OSI licence
     * @param sort           the order
     * @param page           zero-based
     */
    public record Query(String text, String loader, String minecraft, String category,
                        boolean openSourceOnly, Sort sort, int page) {

        public Query withPage(int newPage) {
            return new Query(text, loader, minecraft, category, openSourceOnly, sort,
                    Math.max(0, newPage));
        }
    }

    /**
     * One row of results.
     *
     * @param disclosures what the author has declared about the mod - telemetry, advertisements,
     *                    paid features. Carried on every search hit already, so showing it costs
     *                    nothing. It cannot be filtered <em>out</em>: Modrinth accepts
     *                    {@code disclosure_types:telemetry} as a facet but rejects its negation,
     *                    which is the direction anybody would actually want. So it is shown rather
     *                    than acted on, and the reader decides.
     */
    public record Project(String slug, String title, String author, String description,
                          long downloads, List<String> categories, String license,
                          List<String> disclosures, String iconUrl, String created,
                          String updated, String latestVersion) {

        public String url() {
            return "https://modrinth.com/mod/" + slug;
        }
    }

    /** One page of results, and enough to say where in the whole it sits. */
    public record Results(List<Project> projects, int page, int total) {

        public int pages() {
            return Math.max(1, (total + PER_PAGE - 1) / PER_PAGE);
        }

        public boolean hasNext() {
            return (page + 1) * PER_PAGE < total;
        }
    }

    /**
     * One downloadable build.
     *
     * @param requires the project ids this build cannot run without, in Modrinth's own terms.
     *                 Resolved to names by {@link #describe} only when somebody is about to be
     *                 shown them, because it is another request.
     * @param projectId the project this is a build of, so a build can be traded for an older one
     *                  of the same project - see {@code ModInstall.apply}. Blank when not given
     */
    public record Release(String versionId, String name, String number, String type,
                          String fileName, String sha1, String url, long size,
                          List<String> requires, String projectId) {

        /** Whether this is a release rather than a beta or an alpha. */
        public boolean stable() {
            return "release".equalsIgnoreCase(type);
        }
    }

    private ModrinthBrowse() {
    }

    // ------------------------------------------------------------------ search

    /** @return the page, or null when Modrinth could not be reached or answered nonsense */
    public static Results search(Query query) {
        return search(query, MOD);
    }

    /** What {@code project_type} to ask for. Modrinth's own spelling, sent as a facet. */
    public static final String MOD = "mod";
    public static final String MODPACK = "modpack";

    /**
     * The same search, for modpacks rather than mods.
     *
     * <p>One method with a type rather than two searches, because everything here except that one
     * facet is identical - the same paging, the same relevance ordering, the same loader and
     * version filter. A second copy would be a second place to fix the next thing found wrong with
     * the first.
     *
     * <p>The loader facet still applies and still should: a Fabric modpack is not installable here,
     * and offering one would be offering a download that ends in a pack that cannot start.
     */
    public static Results search(Query query, String projectType) {
        StringBuilder facets = new StringBuilder("[");
        facets.append("[\"categories:").append(query.loader().toLowerCase(Locale.ROOT))
                .append("\"]");
        facets.append(",[\"versions:").append(query.minecraft()).append("\"]");
        facets.append(",[\"project_type:").append(projectType).append("\"]");
        if (query.category() != null && !query.category().isBlank()) {
            // A separate group, so it ANDs with the loader rather than ORing into the same field.
            facets.append(",[\"categories:").append(query.category().toLowerCase(Locale.ROOT))
                    .append("\"]");
        }
        // A server is not offered mods whose authors say they do nothing there. Not for modpacks:
        // installing one here leaves its client mods out. "unknown" is an author who did not say.
        if (PackLoader.onServer() && MOD.equals(projectType)) {
            facets.append(",[\"server_side:required\",\"server_side:optional\",\"server_side:unknown\"]");
        }
        if (query.openSourceOnly()) facets.append(",[\"open_source:true\"]");
        facets.append("]");

        String url = API + "/search?limit=" + PER_PAGE
                + "&offset=" + (query.page() * PER_PAGE)
                + "&index=" + Modrinth.encode(query.sort().index())
                + "&query=" + Modrinth.encode(query.text() == null ? "" : query.text())
                + "&facets=" + Modrinth.encode(facets.toString());

        HttpClient http = Modrinth.client();
        JsonElement body = Modrinth.get(http, url);
        if (body == null || !body.isJsonObject()) return null;
        JsonObject object = body.getAsJsonObject();

        JsonElement hits = object.get("hits");
        if (hits == null || !hits.isJsonArray()) return null;

        List<Project> projects = new ArrayList<>();
        for (JsonElement raw : hits.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject hit = raw.getAsJsonObject();
            String slug = Modrinth.string(hit, "slug");
            if (slug == null || slug.isBlank()) continue;
            projects.add(new Project(slug,
                    or(Modrinth.string(hit, "title"), slug),
                    or(Modrinth.string(hit, "author"), "unknown"),
                    or(Modrinth.string(hit, "description"), ""),
                    number(hit, "downloads"),
                    // Loaders live in this field too, so they are taken back out - a row saying
                    // "neoforge, magic" spends half its width on the thing that is true of
                    // every row on the screen.
                    without(strings(hit, "display_categories"), LOADERS),
                    or(Modrinth.string(hit, "license"), ""),
                    strings(hit, "disclosure_types"),
                    // Carried on the search hit already, so knowing about it costs no request.
                    // Whether anything is fetched from it is a decision for whoever draws the row;
                    // a server never does, because a chest can only show an item.
                    or(Modrinth.string(hit, "icon_url"), ""),
                    // Dates and the newest version id, for the home page: what is new, what was
                    // updated, and which build's mod list to compare. All on the hit already.
                    or(Modrinth.string(hit, "date_created"), ""),
                    or(Modrinth.string(hit, "date_modified"), ""),
                    or(Modrinth.string(hit, "latest_version"), "")));
        }
        return new Results(projects, query.page(), (int) number(object, "total_hits"));
    }

    /** Loader names, which Modrinth keeps in the same field as the real categories. */
    static final Set<String> LOADERS = Set.of("fabric", "forge", "neoforge", "quilt",
            "liteloader", "modloader", "rift", "risugami's-modloader", "bukkit", "paper", "purpur",
            "spigot", "sponge", "folia", "velocity", "waterfall", "bungeecord");

    // ------------------------------------------------------------------ versions

    /**
     * The builds of one project that will actually run here, newest first.
     *
     * <p>This is where the refusal happens. The search facets say a project has <em>something</em>
     * for this loader and <em>something</em> for this version; only this says it has one file that
     * is both. An empty list means the project cannot be installed here, whatever its page implies.
     *
     * @return newest first, or an empty list - never null, because "no builds" and "could not ask"
     *         lead to the same sentence for the person reading it
     */
    public static List<Release> versions(String slug, String loader, String minecraft) {
        String url = API + "/project/" + Modrinth.encode(slug)
                + "/version?loaders=%5B%22" + Modrinth.encode(loader.toLowerCase(Locale.ROOT))
                + "%22%5D&game_versions=%5B%22" + Modrinth.encode(minecraft) + "%22%5D";

        JsonElement body = Modrinth.get(Modrinth.client(), url);
        if (body == null || !body.isJsonArray()) return List.of();

        List<Release> out = new ArrayList<>();
        for (JsonElement raw : body.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject version = raw.getAsJsonObject();
            JsonObject file = primaryFile(version);
            if (file == null) continue;

            JsonObject hashes = file.getAsJsonObject("hashes");
            out.add(new Release(
                    or(Modrinth.string(version, "id"), ""),
                    or(Modrinth.string(version, "name"), ""),
                    or(Modrinth.string(version, "version_number"), "?"),
                    or(Modrinth.string(version, "version_type"), "release"),
                    or(Modrinth.string(file, "filename"), ""),
                    hashes == null ? null : Modrinth.string(hashes, "sha1"),
                    or(Modrinth.string(file, "url"), ""),
                    number(file, "size"),
                    requiredProjects(version),
                    or(Modrinth.string(version, "project_id"), "")));
        }
        return out;
    }

    /**
     * What a project's page says about it, for a details view.
     *
     * @param body          the full description, as plain text (see {@link #plainText})
     * @param gameVersions  every Minecraft version it has a build for, oldest first
     */
    public record Details(String body, List<String> categories, List<String> loaders,
                          List<String> gameVersions, String license, long followers,
                          long downloads, String updated, String clientSide, String serverSide,
                          String source) {
    }

    /** A project's page, or null when Modrinth will not say. Blocks on the network. */
    public static Details details(String slug) {
        JsonElement body = Modrinth.get(Modrinth.client(), API + "/project/" + Modrinth.encode(slug));
        if (body == null || !body.isJsonObject()) return null;
        JsonObject project = body.getAsJsonObject();
        String license = "";
        JsonElement rawLicense = project.get("license");
        if (rawLicense != null && rawLicense.isJsonObject()) {
            license = or(Modrinth.string(rawLicense.getAsJsonObject(), "name"),
                    or(Modrinth.string(rawLicense.getAsJsonObject(), "id"), ""));
        }
        String text = or(Modrinth.string(project, "body"), "");
        if (text.isBlank()) text = or(Modrinth.string(project, "description"), "");
        return new Details(plainText(text),
                strings(project, "categories"),
                strings(project, "loaders"),
                strings(project, "game_versions"),
                license.startsWith("LicenseRef-")
                        ? license.substring("LicenseRef-".length()).replace('-', ' ') : license,
                number(project, "followers"),
                number(project, "downloads"),
                or(Modrinth.string(project, "updated"), ""),
                or(Modrinth.string(project, "client_side"), ""),
                or(Modrinth.string(project, "server_side"), ""),
                or(Modrinth.string(project, "source_url"), ""));
    }

    /**
     * Markdown and the HTML Modrinth pages are written in, reduced to text a game font can show.
     * Pictures go, links keep their words, headings and emphasis lose their marks.
     */
    public static String plainText(String markdown) {
        String s = markdown.replace("\r\n", "\n");
        s = s.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", "");
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|h[1-6]|li|tr)>", "\n");
        s = s.replaceAll("(?i)<li[^>]*>", "- ");
        s = s.replaceAll("(?s)<[^>]+>", "");
        s = s.replaceAll("!\\[[^\\]]*]\\([^)]*\\)", "");
        s = s.replaceAll("\\[([^\\]]*)]\\([^)]*\\)", "$1");
        s = s.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        s = s.replaceAll("(?m)^\\s*[-*+]\\s+", "- ");
        s = s.replaceAll("(?m)^\\s*>\\s?", "");
        s = s.replaceAll("(?m)^\\s*(-{3,}|\\*{3,}|_{3,})\\s*$", "");
        s = s.replace("**", "").replace("__", "").replace("`", "");
        s = s.replaceAll("(?<![*\\w])\\*(?!\\s)([^*\n]+?)\\*(?![*\\w])", "$1");
        // Emphasis that spans lines leaves its marks at the ends of them.
        s = s.replaceAll("(?m)^\\*(?=\\S)", "").replaceAll("(?m)(?<=\\S)\\*\\s*$", "");
        // Emoji: the game font has none, and each one would be a box.
        s = s.replaceAll("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{FE0F}\\x{200D}]", "");
        s = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
        s = s.replaceAll("[ \t]+\n", "\n").replaceAll("\n{3,}", "\n\n");
        return s.strip();
    }

    /** One build by its version id, for following a dependency to the exact file it names. */
    public static Release version(String versionId) {
        JsonElement body = Modrinth.get(Modrinth.client(), API + "/version/"
                + Modrinth.encode(versionId));
        if (body == null || !body.isJsonObject()) return null;
        JsonObject version = body.getAsJsonObject();
        JsonObject file = primaryFile(version);
        if (file == null) return null;
        JsonObject hashes = file.getAsJsonObject("hashes");
        return new Release(versionId,
                or(Modrinth.string(version, "name"), ""),
                or(Modrinth.string(version, "version_number"), "?"),
                or(Modrinth.string(version, "version_type"), "release"),
                or(Modrinth.string(file, "filename"), ""),
                hashes == null ? null : Modrinth.string(hashes, "sha1"),
                or(Modrinth.string(file, "url"), ""),
                number(file, "size"),
                requiredProjects(version),
                or(Modrinth.string(version, "project_id"), ""));
    }

    /**
     * Project ids to human names, in one request rather than one each.
     *
     * @return what could be resolved; an id that could not stays out, and the caller shows the id
     */
    public static Map<String, String> describe(List<String> projectIds) {
        Map<String, String> out = new LinkedHashMap<>();
        if (projectIds.isEmpty()) return out;

        StringBuilder ids = new StringBuilder("[");
        for (int i = 0; i < projectIds.size(); i++) {
            if (i > 0) ids.append(',');
            ids.append('"').append(projectIds.get(i)).append('"');
        }
        ids.append(']');

        JsonElement body = Modrinth.get(Modrinth.client(),
                API + "/projects?ids=" + Modrinth.encode(ids.toString()));
        if (body == null || !body.isJsonArray()) return out;
        for (JsonElement raw : body.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject project = raw.getAsJsonObject();
            String id = Modrinth.string(project, "id");
            String title = Modrinth.string(project, "title");
            if (id != null && title != null) out.put(id, title);
        }
        return out;
    }

    /**
     * The newest build of a project that runs here, for a dependency that named no version.
     *
     * @return null when the project has nothing for this loader and version, which is a thing worth
     *         saying out loud rather than a thing to substitute a guess for
     */
    public static Release newestOf(String projectId, String loader, String minecraft) {
        List<Release> all = versions(projectId, loader, minecraft);
        return all.isEmpty() ? null : all.get(0);
    }

    // ------------------------------------------------------------------ plumbing

    static List<String> requiredProjects(JsonObject version) {
        Set<String> out = new LinkedHashSet<>();
        JsonElement raw = version.get("dependencies");
        if (raw == null || !raw.isJsonArray()) return List.of();
        for (JsonElement entry : raw.getAsJsonArray()) {
            if (!entry.isJsonObject()) continue;
            JsonObject dep = entry.getAsJsonObject();
            // Only required. An optional dependency is a note about what works better together,
            // and installing one because it was mentioned is a browser making decisions.
            if (!"required".equalsIgnoreCase(Modrinth.string(dep, "dependency_type"))) continue;
            String project = Modrinth.string(dep, "project_id");
            if (project != null && !project.isBlank()) out.add(project);
        }
        return new ArrayList<>(out);
    }

    private static JsonObject primaryFile(JsonObject version) {
        JsonElement files = version.get("files");
        if (files == null || !files.isJsonArray()) return null;
        JsonArray array = files.getAsJsonArray();
        for (JsonElement raw : array) {
            if (!raw.isJsonObject()) continue;
            JsonElement primary = raw.getAsJsonObject().get("primary");
            if (primary != null && primary.isJsonPrimitive() && primary.getAsBoolean()) {
                return raw.getAsJsonObject();
            }
        }
        // No file marked primary. Modrinth's own clients take the first, and a version with files
        // but none flagged is a quirk of an old upload rather than an error.
        return array.isEmpty() || !array.get(0).isJsonObject() ? null : array.get(0).getAsJsonObject();
    }

    static List<String> strings(JsonObject object, String key) {
        JsonElement raw = object.get(key);
        if (raw == null || !raw.isJsonArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonElement entry : raw.getAsJsonArray()) {
            if (entry.isJsonPrimitive()) out.add(entry.getAsString());
        }
        return out;
    }

    static List<String> without(List<String> values, Set<String> unwanted) {
        List<String> out = new ArrayList<>();
        for (String value : values) {
            if (!unwanted.contains(value.toLowerCase(Locale.ROOT))) out.add(value);
        }
        return out;
    }

    static long number(JsonObject object, String key) {
        try {
            JsonElement raw = object.get(key);
            return raw != null && raw.isJsonPrimitive() ? raw.getAsLong() : 0L;
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.debug("Modrinth sent a {} that is not a number", key);
            return 0L;
        }
    }

    static String or(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
