package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * A CurseForge modpack zip, installed as a pack.
 *
 * <h2>How it differs from a .mrpack, and why that matters so much here</h2>
 *
 * <p>A Modrinth modpack's index carries a download URL and a hash for every file, so installing one
 * needs nothing but the archive. A CurseForge manifest carries neither. It lists a
 * {@code projectID} and a {@code fileID} - two numbers - and turning a pair of numbers into a file
 * requires the CurseForge API, which requires a key.
 *
 * <p>So this splits cleanly in two, and says which half it is doing rather than failing vaguely:
 *
 * <ul>
 *   <li><b>The overrides always work.</b> Configs, scripts, resource packs and any jars the author
 *       bundled directly are in the archive and are installed from it, key or no key.</li>
 *   <li><b>The listed mods need a key.</b> With one, each is looked up by its two numbers and
 *       downloaded like anything else. Without one, they are counted and named as clearly as the
 *       manifest allows, and the pack is still written - so what arrives is a real pack with a
 *       known, stated gap rather than a silent half-install.</li>
 * </ul>
 *
 * <p>That is a worse experience than Modrinth offers and it is not something this mod can fix.
 * CurseForge chose to make bulk downloads key-only, and the alternative - taking the files by
 * scraping the website - would break whenever they touched the page and would be helping itself to
 * files by a route the site did not offer.
 *
 * <h2>Everything an archive says is still a claim</h2>
 *
 * <p>Identical rules to {@link Modpack}: paths are resolved and checked with
 * {@code PackTransfer.within}, {@code config/worldpack/} is refused apart from
 * {@code presets/}, downloads must be on CurseForge's own hosts, every file is hashed on arrival,
 * and overrides are bounded as they stream.
 */
public final class CurseForgeModpack {

    private CurseForgeModpack() {
    }

    private static final long MAX_OVERRIDE_BYTES = 512L * 1024L * 1024L;
    private static final int MAX_FILES = 4096;

    /** One line of the manifest: two numbers, which is all CurseForge gives. */
    public record Listed(long projectId, long fileId, boolean required) {
    }

    /**
     * @param needs the loader it was built for, in the same shape as a Modrinth index's
     *              {@code dependencies} ({@code neoforge -> 21.1.262}), so both kinds of modpack are
     *              judged by {@link Modpack#cannotRunHere}. Empty when it says nothing
     */
    public record Manifest(String name, String version, String overridesDir, List<Listed> files,
                           java.util.Map<String, String> needs) {
    }

    /**
     * @param problem    null when the pack was written, even if some mods could not be fetched
     * @param packName   the pack now naming what did arrive
     * @param fetched    mods downloaded from CurseForge
     * @param unresolved mods the manifest listed that could not be fetched - almost always
     *                   "there is no API key", occasionally "the author forbade it"
     */
    public record Result(String problem, String packName, int fetched, int unresolved,
                         boolean hadKey, List<Listed> missing) {

        public boolean ok() {
            return problem == null;
        }

        static Result failed(String why) {
            return new Result(why, "", 0, 0, false, List.of());
        }
    }

    /** Whether this zip looks like a CurseForge modpack at all. */
    public static boolean looksLikeOne(Path zipFile) {
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            return zip.getEntry("manifest.json") != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * {@code minecraft.modLoaders} as loader id to version. CurseForge writes one id with the
     * version on the end ({@code neoforge-21.1.262}, {@code fabric-0.16.9}); the primary one wins
     * when several are listed.
     */
    private static java.util.Map<String, String> needs(JsonObject root) {
        java.util.Map<String, String> needs = new java.util.LinkedHashMap<>();
        JsonElement mc = root.get("minecraft");
        if (mc == null || !mc.isJsonObject()) return needs;
        JsonElement loaders = mc.getAsJsonObject().get("modLoaders");
        if (loaders == null || !loaders.isJsonArray()) return needs;
        for (JsonElement one : loaders.getAsJsonArray()) {
            if (!one.isJsonObject()) continue;
            String id = Modrinth.string(one.getAsJsonObject(), "id");
            if (id == null) continue;
            int dash = id.indexOf('-');
            if (dash <= 0 || dash == id.length() - 1) continue;
            String loader = switch (id.substring(0, dash).toLowerCase(java.util.Locale.ROOT)) {
                case "neoforge" -> "neoforge";
                case "forge" -> "forge";
                case "fabric" -> "fabric-loader";
                case "quilt" -> "quilt-loader";
                default -> null;
            };
            if (loader == null) continue;
            JsonElement primary = one.getAsJsonObject().get("primary");
            boolean isPrimary = primary != null && primary.isJsonPrimitive()
                    && primary.getAsBoolean();
            if (isPrimary) needs.clear();
            needs.putIfAbsent(loader, id.substring(dash + 1).trim());
            if (isPrimary) break;
        }
        return needs;
    }

    public static Manifest read(Path zipFile) {
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            ZipEntry entry = zip.getEntry("manifest.json");
            if (entry == null) return null;

            JsonObject root;
            try (InputStream in = zip.getInputStream(entry)) {
                JsonElement parsed = JsonParser.parseReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) return null;
                root = parsed.getAsJsonObject();
            }

            List<Listed> files = new ArrayList<>();
            JsonElement raw = root.get("files");
            if (raw != null && raw.isJsonArray()) {
                if (raw.getAsJsonArray().size() > MAX_FILES) return null;
                for (JsonElement one : raw.getAsJsonArray()) {
                    if (!one.isJsonObject()) continue;
                    JsonObject file = one.getAsJsonObject();
                    long project = number(file, "projectID");
                    long id = number(file, "fileID");
                    if (project <= 0 || id <= 0) continue;
                    JsonElement required = file.get("required");
                    files.add(new Listed(project, id,
                            required == null || !required.isJsonPrimitive()
                                    || required.getAsBoolean()));
                }
            }

            String overrides = Modrinth.string(root, "overrides");
            return new Manifest(
                    or(Modrinth.string(root, "name"), stripExtension(zipFile)),
                    or(Modrinth.string(root, "version"), ""),
                    or(overrides, "overrides"),
                    files, needs(root));
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not read {}: {}", zipFile.getFileName(), e.toString());
            return null;
        }
    }

    /**
     * Installs what can be installed and reports honestly on the rest.
     *
     * <p>Talks to the network when there is a key, so it may not run on a thread anything is
     * waiting on.
     *
     * @param apiKey the player's own CurseForge key, or blank. Never a server's: this runs on a
     *               client, for that client's own packs
     */
    public static Result install(Path gameDir, Path zipFile, String group, String apiKey) {
        Manifest manifest = read(zipFile);
        if (manifest == null) {
            return Result.failed("That file is not a CurseForge modpack, or it is damaged.");
        }
        String wrongGame = Modpack.cannotRunHere(manifest.needs(), PackTransfer.Platform.current());
        if (wrongGame != null) return Result.failed(wrongGame);

        // The running set, before a byte is written. See LoadoutApplier.parkUnwanted.
        Set<String> enabledBefore = LoadoutApplier.enabledNames(gameDir);

        Set<String> arrived = new LinkedHashSet<>();
        try {
            arrived.addAll(overrides(gameDir, zipFile, manifest.overridesDir()));
        } catch (IOException e) {
            return Result.failed("Could not unpack the modpack's own files: " + e);
        }

        int fetched = 0;
        // Kept rather than counted. A number tells somebody how much is missing; the entries
        // themselves are what lets anything be done about it. See CurseForgeLookup.
        List<Listed> missing = new ArrayList<>();
        boolean hadKey = CurseForge.configured(apiKey);
        Path mods = gameDir.resolve("mods");

        for (Listed listed : manifest.files()) {
            if (!hadKey) {
                missing.add(listed);
                continue;
            }
            CurseForge.Hit hit = CurseForge.fileById(listed.projectId(), listed.fileId(), apiKey);
            if (hit == null) {
                missing.add(listed);
                continue;
            }
            if (ModInstall.onDisk(gameDir, hit.fileName())) {
                arrived.add(hit.fileName());
                continue;
            }
            // Parked on arrival, under the disabled name, so there is never a moment where an
            // unaccounted-for jar is sitting in mods/ switched on. Same rule as ModInstall.
            Path target = mods.resolve(hit.fileName() + ".disabled");
            String failure = CurseForge.download(hit, target);
            if (failure != null) {
                WorldPackMod.LOGGER.warn("Could not fetch {} from CurseForge: {}",
                        hit.fileName(), failure);
                missing.add(listed);
                continue;
            }
            arrived.add(hit.fileName());
            fetched++;
        }

        NewJars.rememberInstalled(gameDir, new ArrayList<>(arrived));

        LoadoutProfile profile = new LoadoutProfile(
                PackTransfer.freeName(gameDir, manifest.name(), "CurseForge"));
        profile.description = "From CurseForge"
                + (manifest.version().isEmpty() ? "" : " (" + manifest.version() + ")");
        profile.group = group == null ? "" : group;

        Set<String> wanted = new LinkedHashSet<>();
        for (String name : arrived) wanted.add(name.toLowerCase(Locale.ROOT));
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (!wanted.contains(jar.enabledFileName().toLowerCase(Locale.ROOT))) continue;
            profile.enabledMods.addAll(jar.modIds());
            // The exact build the modpack named, for the same reason Modpack pins.
            profile.pin(jar);
        }

        Storage.saveProfile(gameDir, profile);
        NewJars.rememberPackIds(gameDir, profile);
        LoadoutApplier.parkUnwanted(gameDir, new ArrayList<>(arrived), enabledBefore);
        return new Result(null, profile.name, fetched, missing.size(), hadKey,
                List.copyOf(missing));
    }

    /** Copies the archive's own files in. Same rules, same checks, as a .mrpack's overrides. */
    private static List<String> overrides(Path gameDir, Path zipFile, String overridesDir)
            throws IOException {
        String prefix = overridesDir.endsWith("/") ? overridesDir : overridesDir + "/";
        List<String> jars = new ArrayList<>();
        PackTransfer.Budget budget = new PackTransfer.Budget(MAX_OVERRIDE_BYTES);

        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;

                String name = entry.getName().replace('\\', '/');
                if (!name.startsWith(prefix)) continue;
                String relative = name.substring(prefix.length());

                Path target = Modpack.targetFor(gameDir, relative);
                if (target == null) {
                    WorldPackMod.LOGGER.warn("Skipping override outside the allowed folders: {}",
                            relative);
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (InputStream in = zip.getInputStream(entry)) {
                    if (!PackTransfer.copyBounded(in, target, budget)) {
                        throw new IOException("the modpack's own files are larger than "
                                + (MAX_OVERRIDE_BYTES / (1024 * 1024)) + " MB");
                    }
                }
                if (relative.toLowerCase(Locale.ROOT).startsWith("mods/")
                        && relative.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    jars.add(target.getFileName().toString());
                }
            }
        }
        return jars;
    }

    private static long number(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive()) return 0;
        try {
            return value.getAsLong();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String stripExtension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String or(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}
