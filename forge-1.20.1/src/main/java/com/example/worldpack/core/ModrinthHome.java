package com.example.worldpack.core;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What the modpack home page asks Modrinth, and nothing more.
 *
 * <h2>Every request here is the same for everyone</h2>
 *
 * <p>The page's promise is that the player's taste never leaves the machine. So the questions are
 * generic - "newest NeoForge 1.21.1 modpacks", "what does this modpack embed", "what is project
 * {@code AANobbMI} called" - and the answers are ranked locally by {@link Recommender}. In
 * particular nothing here sends the player's mod list, their jars' hashes, or which packs they
 * like: the overlap between a candidate and an installed pack is worked out on this side, from the
 * candidate's public mod list and the pack's own mod ids.
 *
 * <p>Everything blocks on the network and is called from a worker thread. Public facts are cached in
 * {@link HomeData.Cache}, so a second open of the page asks only about what changed.
 */
public final class ModrinthHome {

    private static final String API = "https://api.modrinth.com/v2";

    /** Ids per request. Modrinth takes long id lists, but a URL has limits somewhere. */
    private static final int VERSION_BATCH = 50;
    private static final int PROJECT_BATCH = 150;

    /** The categories Modrinth uses for modpacks, from {@code /v2/tag/category}. */
    public static final List<String> CATEGORIES = List.of("adventure", "technology", "magic",
            "quests", "combat", "challenging", "kitchen-sink", "lightweight", "optimization",
            "multiplayer");

    private ModrinthHome() {
    }

    /** One row's worth of modpacks: twenty, by an order and optionally a category. */
    public static ModrinthBrowse.Results row(String loader, String minecraft,
                                             ModrinthBrowse.Sort sort, String category) {
        return ModrinthBrowse.search(new ModrinthBrowse.Query("", loader, minecraft,
                category == null ? "" : category, false, sort, 0), ModrinthBrowse.MODPACK);
    }

    /**
     * Makes sure the cache knows what each project's newest version embeds, and what each of those
     * mods is called. Asks only about what is missing or stale.
     */
    public static void fillMods(Path gameDir, Collection<ModrinthBrowse.Project> projects) {
        HomeData.Cache cache = HomeData.cache(gameDir);
        boolean changed = false;

        List<String> versionIds = new ArrayList<>();
        List<String> slugsForVersion = new ArrayList<>();
        for (ModrinthBrowse.Project p : projects) {
            if (p.latestVersion() == null || p.latestVersion().isEmpty()) continue;
            if (HomeData.fresh(cache.packMods.get(p.slug()), p.latestVersion())) continue;
            versionIds.add(p.latestVersion());
            slugsForVersion.add(p.slug());
        }

        for (int from = 0; from < versionIds.size(); from += VERSION_BATCH) {
            List<String> ids = versionIds.subList(from, Math.min(versionIds.size(),
                    from + VERSION_BATCH));
            JsonElement body = Modrinth.get(Modrinth.client(),
                    API + "/versions?ids=" + Modrinth.encode(jsonArray(ids)));
            if (body == null || !body.isJsonArray()) continue;
            for (JsonElement raw : body.getAsJsonArray()) {
                if (!raw.isJsonObject()) continue;
                JsonObject version = raw.getAsJsonObject();
                String id = Modrinth.string(version, "id");
                int at = versionIds.indexOf(id);
                if (at < 0) continue;
                HomeData.PackMods mods = new HomeData.PackMods();
                mods.versionId = id;
                mods.projectIds = embedded(version);
                mods.day = HomeData.today();
                cache.packMods.put(slugsForVersion.get(at), mods);
                changed = true;
            }
        }

        Set<String> unknown = new LinkedHashSet<>();
        for (ModrinthBrowse.Project p : projects) {
            HomeData.PackMods mods = cache.packMods.get(p.slug());
            if (mods == null) continue;
            for (String id : mods.projectIds) if (!cache.slugs.containsKey(id)) unknown.add(id);
        }
        List<String> missing = new ArrayList<>(unknown);
        for (int from = 0; from < missing.size(); from += PROJECT_BATCH) {
            List<String> ids = missing.subList(from, Math.min(missing.size(), from + PROJECT_BATCH));
            for (JsonObject project : projects(ids)) {
                String id = Modrinth.string(project, "id");
                String slug = Modrinth.string(project, "slug");
                if (id != null && slug != null) {
                    cache.slugs.put(id, slug);
                    changed = true;
                }
            }
        }

        if (changed) HomeData.save(gameDir, cache);
    }

    /**
     * The categories of modpacks the player installed from Modrinth, by slug. Asked once per
     * pack, then cached - a modpack's categories hardly ever change.
     */
    public static void fillCategories(Path gameDir, Collection<String> slugs) {
        HomeData.Cache cache = HomeData.cache(gameDir);
        List<String> missing = new ArrayList<>();
        for (String slug : slugs) {
            if (slug != null && !slug.isEmpty() && !cache.categories.containsKey(slug)) {
                missing.add(slug);
            }
        }
        if (missing.isEmpty()) return;
        boolean changed = false;
        for (int from = 0; from < missing.size(); from += PROJECT_BATCH) {
            List<String> ids = missing.subList(from, Math.min(missing.size(), from + PROJECT_BATCH));
            for (JsonObject project : projects(ids)) {
                String slug = Modrinth.string(project, "slug");
                if (slug == null) continue;
                cache.categories.put(slug, ModrinthBrowse.without(
                        ModrinthBrowse.strings(project, "categories"), ModrinthBrowse.LOADERS));
                changed = true;
            }
        }
        if (changed) HomeData.save(gameDir, cache);
    }

    /** A candidate's mods, as {@link Recommender#key keys}, from the cache. Empty if unknown. */
    public static Set<String> modKeys(HomeData.Cache cache, ModrinthBrowse.Project project) {
        HomeData.PackMods mods = cache.packMods.get(project.slug());
        if (mods == null) return Set.of();
        List<String> slugs = new ArrayList<>();
        for (String id : mods.projectIds) {
            String slug = cache.slugs.get(id);
            if (slug != null) slugs.add(slug);
        }
        return Recommender.keys(slugs);
    }

    // ------------------------------------------------------------------ plumbing

    private static List<JsonObject> projects(List<String> idsOrSlugs) {
        List<JsonObject> out = new ArrayList<>();
        JsonElement body = Modrinth.get(Modrinth.client(),
                API + "/projects?ids=" + Modrinth.encode(jsonArray(idsOrSlugs)));
        if (body == null || !body.isJsonArray()) return out;
        for (JsonElement raw : body.getAsJsonArray()) {
            if (raw.isJsonObject()) out.add(raw.getAsJsonObject());
        }
        return out;
    }

    /** The project ids a modpack version embeds - Modrinth's list of the mods inside it. */
    private static List<String> embedded(JsonObject version) {
        List<String> out = new ArrayList<>();
        JsonElement deps = version.get("dependencies");
        if (deps == null || !deps.isJsonArray()) return out;
        for (JsonElement raw : deps.getAsJsonArray()) {
            if (!raw.isJsonObject()) continue;
            JsonObject dep = raw.getAsJsonObject();
            String project = Modrinth.string(dep, "project_id");
            if (project != null && !project.isBlank() && !out.contains(project)) out.add(project);
        }
        return out;
    }

    private static String jsonArray(List<String> values) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) out.append(',');
            out.append('"').append(values.get(i).replace("\"", "")).append('"');
        }
        return out.append(']').toString();
    }
}
