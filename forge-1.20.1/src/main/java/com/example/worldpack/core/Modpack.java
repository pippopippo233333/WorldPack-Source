package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Installing a Modrinth modpack, as a pack rather than as an instance.
 *
 * <h2>What a .mrpack is</h2>
 *
 * <p>A zip holding {@code modrinth.index.json} - a list of files with their hashes, sizes and
 * download URLs - and an {@code overrides/} folder of loose files to drop into the instance. The
 * jars are not in the archive; the index says where to fetch each one. That is why a 40 MB modpack
 * download turns into 400 MB of mods, and why this cannot be a plain unzip.
 *
 * <h2>Why it becomes a pack and not an instance</h2>
 *
 * <p>Every launcher installs a modpack by making a new instance for it. This mod exists because
 * that is a bad trade: a second instance is a second copy of every shared library, a second set of
 * settings, and a second thing to keep updated. Here the modpack's jars land in the one
 * {@code mods/} folder alongside everything else and a WorldPack pack is written naming exactly the
 * mods it asked for - so switching to the modpack is a restart rather than a download, and the mods
 * it shares with everything else are shared rather than duplicated.
 *
 * <h2>Everything an archive says is a claim</h2>
 *
 * <p>A .mrpack is a file from the internet, so nothing in it is believed:
 *
 * <ul>
 *   <li>Every path is resolved and checked to land inside one of {@link #ROOTS}. A path with
 *       {@code ..} in it, an absolute path, or one naming a folder not on that list is refused and
 *       the whole install stops - {@code within} is the same check the {@code .worldpack} importer
 *       uses.</li>
 *   <li>Every download URL must be on Modrinth's own CDN. An index is a list of URLs somebody else
 *       wrote, and following an arbitrary one would make this a downloader for whatever an archive
 *       asked for.</li>
 *   <li>Every file is hashed after it arrives and thrown away if the hash is not the one the index
 *       promised - which is {@code Modrinth.download}'s job, and the reason it does it.</li>
 *   <li>Sizes are bounded as they stream, not trusted from the zip header, which is a number the
 *       archive's author chose.</li>
 * </ul>
 *
 * <h2>The one folder it must not be allowed to write</h2>
 *
 * <p>{@code config/worldpack/} is this mod's own state: the player's packs, the ledger of which
 * jars arrived from where, and the rollback snapshot that puts a broken switch back. A downloaded
 * archive that could write there could rewrite somebody's packs or disarm their rollback. So it
 * cannot, with exactly one exception - {@code config/worldpack/presets/}, which is the documented
 * way a modpack ships packs of its own, is read-only once installed, and is the whole reason a
 * modpack built on WorldPack can carry several packs inside it.
 */
public final class Modpack {

    private Modpack() {
    }

    /**
     * The instance folders a modpack may write into.
     *
     * <p>Everything a modpack legitimately ships lives in one of these. Deliberately absent:
     * {@code saves}, because a modpack has no business shipping somebody a world folder that
     * silently joins their world list, and {@code .} itself, because a file loose in the instance
     * root is a launcher's business and not a modpack's.
     *
     * <p>Checked against real packs rather than guessed at. Across five modpacks - 293 indexed
     * files - every indexed path was under {@code mods}, {@code resourcepacks} or
     * {@code shaderpacks}, so nothing an index asks for is refused. The overrides were where the
     * surprises were: {@code data} and {@code configureddefaults} are shipped by real packs and
     * were added here because of it, while {@code .mixin.out}, {@code cache},
     * {@code dynamic-data-pack-cache} and {@code dynamic-resource-pack-cache} turned up in one
     * pack and are build leavings its author zipped up by accident. Those stay refused, which is
     * not a limitation - it is the list doing its job. A refused override is skipped with a
     * warning rather than failing the install, so a pack carrying junk still installs without it.
     */
    private static final List<String> ROOTS = List.of(
            "mods", "config", "resourcepacks", "shaderpacks", "scripts", "kubejs",
            "defaultconfigs", "configureddefaults", "openloader", "paxi", "datapacks",
            "data", "packmenu", "patchouli_books");

    /** This mod's own state, which an archive may not touch. */
    private static final String OURS = "config/worldpack";

    /** The one thing under it that an archive may write: the packs the modpack ships. */
    private static final String PRESETS = "config/worldpack/presets";

    /** Enough for a large modpack's loose files. The jars are counted separately, as they stream. */
    private static final long MAX_OVERRIDE_BYTES = 512L * 1024L * 1024L;

    /** A modpack with more files than this is not a modpack. */
    private static final int MAX_FILES = 4096;

    /**
     * One file the index asks for.
     *
     * @param path where it goes, relative to the instance root
     */
    public record Wanted(String path, String sha1, String url, long size) {
    }

    /**
     * What the index said.
     *
     * @param needs its {@code dependencies} block: {@code minecraft} and the loader the pack was
     *              built for ({@code neoforge}, {@code forge}, {@code fabric-loader}...), to the
     *              version. Empty when it says nothing
     */
    public record Index(String name, String versionNumber, List<Wanted> files,
                        Map<String, String> needs) {
    }

    /** The loader ids a {@code dependencies} block can name. Anything else there is ignored. */
    private static final List<String> LOADERS =
            List.of("neoforge", "forge", "fabric-loader", "quilt-loader");

    /**
     * What happened.
     *
     * @param problem  null when it worked, otherwise what stopped it, phrased for a person
     * @param packName the pack that now names these mods
     * @param fetched  how many jars were downloaded
     * @param already  how many were already on this disk and were not fetched again
     * @param presets  packs the modpack shipped inside itself
     */
    /**
     * @param clientOnly jars this install switched off because they cannot run on a server. Always
     *                   empty on a client. See {@link #parkClientMods}
     */
    public record Result(String problem, String packName, int fetched, int already,
                         List<String> presets, List<String> clientOnly) {

        public boolean ok() {
            return problem == null;
        }

        static Result failed(String why) {
            return new Result(why, "", 0, 0, List.of(), List.of());
        }
    }

    // ------------------------------------------------------------------ reading

    /**
     * Reads the index out of a .mrpack without writing anything.
     *
     * <p>Separate from installing so a person can be shown what they are about to get - how many
     * mods, under what name - and so a malformed archive is refused before a byte has been written.
     */
    public static Index read(Path mrpack, Side side) {
        try (ZipFile zip = new ZipFile(mrpack.toFile())) {
            ZipEntry entry = zip.getEntry("modrinth.index.json");
            if (entry == null) {
                WorldPackMod.LOGGER.warn("{} has no modrinth.index.json", mrpack.getFileName());
                return null;
            }
            JsonObject root;
            try (InputStream in = zip.getInputStream(entry)) {
                JsonElement parsed = JsonParser.parseReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8));
                if (!parsed.isJsonObject()) return null;
                root = parsed.getAsJsonObject();
            }

            List<Wanted> files = new ArrayList<>();
            JsonElement raw = root.get("files");
            if (raw != null && raw.isJsonArray()) {
                JsonArray array = raw.getAsJsonArray();
                if (array.size() > MAX_FILES) {
                    WorldPackMod.LOGGER.warn("{} lists {} files, which is not a modpack",
                            mrpack.getFileName(), array.size());
                    return null;
                }
                for (JsonElement one : array) {
                    Wanted wanted = wanted(one, side);
                    if (wanted != null) files.add(wanted);
                }
            }
            Map<String, String> needs = new java.util.LinkedHashMap<>();
            JsonElement deps = root.get("dependencies");
            if (deps != null && deps.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : deps.getAsJsonObject().entrySet()) {
                    if (e.getValue().isJsonPrimitive()) {
                        needs.put(e.getKey(), e.getValue().getAsString().trim());
                    }
                }
            }
            return new Index(
                    or(Modrinth.string(root, "name"), stripExtension(mrpack)),
                    or(Modrinth.string(root, "versionId"), ""),
                    files, needs);
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not read {}: {}", mrpack.getFileName(), e.toString());
            return null;
        }
    }

    /**
     * Why this game cannot run the modpack, from what its index says it was built for, or null.
     *
     * <p>Asked before a single file is fetched. The pack that showed it was needed downloaded 113
     * files, switched, and then crashed on every launch: it was built on NeoForge 21.1.262 and the
     * game was on 21.1.249, and a launch that dies on the loader's version check never reaches
     * WorldPack, so nothing could undo it from inside the game. A launcher installs exactly the
     * loader version an index names, so that version is what the pack was made and tested on.
     *
     * <p>Two refusals, both certain: built for another loader altogether, or for a newer version
     * of this one. An older version passes - loaders keep working for the mods built before them -
     * and so does anything the index does not say, or this game will not say about itself.
     * {@code minecraft} is left to the browsers, which only offer this game's version already, and
     * to the per-mod check every switch makes ({@link DependencyChecker#platformProblem}).
     */
    static String cannotRunHere(Map<String, String> needs, PackTransfer.Platform now) {
        if (needs == null || needs.isEmpty() || now == null) return null;
        String ours = now.loader();
        String other = null;
        for (String loader : LOADERS) {
            if (!needs.containsKey(loader)) continue;
            if (loader.equals(ours)) {
                other = null;
                break;
            }
            if (other == null) other = loader;
        }
        if (other != null) {
            return "That modpack is made for " + DependencyChecker.platformName(other)
                    + ", and this game runs " + DependencyChecker.platformName(ours)
                    + ". Its mods cannot load here, so none of them were downloaded.";
        }
        String wanted = needs.get(ours);
        String have = now.loaderVersion();
        if (wanted == null || wanted.isBlank() || have == null || have.isBlank()) return null;
        if (DependencyChecker.satisfies("[" + wanted + ",)", have)) return null;
        String name = DependencyChecker.platformName(ours);
        return "That modpack is made for " + name + " " + wanted + " or newer, and this game runs "
                + name + " " + have + ". Mods built for a newer " + name + " refuse to load on an "
                + "older one, so the game would most likely crash on the next launch. None of its "
                + "mods were downloaded. Change the " + name + " version for this instance in your launcher "
                + "to " + wanted + " or newer, then install it again.";
    }

    /**
     * One entry, or null when it is not for this side or cannot be used.
     *
     * <p>{@code env} says whether a file is for the client, the server or both. A server that
     * installed the client-only half of a modpack would be downloading shaders it cannot use and,
     * worse, mods that crash a dedicated server on load.
     */
    private static Wanted wanted(JsonElement raw, Side side) {
        if (!raw.isJsonObject()) return null;
        JsonObject file = raw.getAsJsonObject();

        String path = Modrinth.string(file, "path");
        if (path == null || path.isBlank()) return null;

        JsonElement env = file.get("env");
        if (env != null && env.isJsonObject()) {
            String need = Modrinth.string(env.getAsJsonObject(),
                    side == Side.SERVER ? "server" : "client");
            if ("unsupported".equalsIgnoreCase(need)) return null;
        }

        JsonElement hashes = file.get("hashes");
        String sha1 = hashes != null && hashes.isJsonObject()
                ? Modrinth.string(hashes.getAsJsonObject(), "sha1") : null;

        JsonElement downloads = file.get("downloads");
        String url = null;
        if (downloads != null && downloads.isJsonArray()) {
            for (JsonElement candidate : downloads.getAsJsonArray()) {
                String maybe = candidate.isJsonPrimitive() ? candidate.getAsString() : null;
                // The first one on Modrinth's own CDN, not simply the first one. An index may
                // list several mirrors and this will only ever use theirs.
                if (maybe != null && Modrinth.isModrinthDownload(maybe)) {
                    url = maybe;
                    break;
                }
            }
        }
        if (url == null || sha1 == null) return null;

        long size = 0;
        JsonElement fileSize = file.get("fileSize");
        if (fileSize != null && fileSize.isJsonPrimitive()) {
            try {
                size = fileSize.getAsLong();
            } catch (RuntimeException ignored) {
                size = 0;
            }
        }
        return new Wanted(path, sha1.toLowerCase(Locale.ROOT), url, size);
    }

    // ------------------------------------------------------------------ writing

    /**
     * Downloads a modpack's files, unpacks its overrides, and writes a pack naming its mods.
     *
     * <p>Talks to the network for every file it does not already have, so it may not run on a
     * thread anything is waiting on.
     *
     * @param group the group the new pack goes in, so a modpack and everything it ships sit
     *              together in the list rather than scattered through it
     */
    public static Result install(Path gameDir, Path mrpack, String packName, String group,
                                 Side side) {
        return install(gameDir, mrpack, packName, group, side, (done, total) -> { });
    }

    /** How far an install has got, for anything that wants to show it. Called on its thread. */
    @FunctionalInterface
    public interface Progress {
        void at(int done, int total);

        /** Bytes of the file being fetched now, for a big one. Ignored unless overridden. */
        default void file(String name, long got, long size) {
        }
    }

    /** The same, reporting each file as it is checked or fetched. */
    public static Result install(Path gameDir, Path mrpack, String packName, String group,
                                 Side side, Progress progress) {
        Index index = read(mrpack, side);
        if (index == null) {
            return Result.failed("That file is not a Modrinth modpack, or it is damaged.");
        }
        if (index.files().isEmpty()) {
            return Result.failed("That modpack lists no files this side can use.");
        }
        String wrongGame = cannotRunHere(index.needs(), PackTransfer.Platform.current());
        if (wrongGame != null) return Result.failed(wrongGame);

        // Checked in full before anything is written. Refusing halfway through would leave an
        // instance holding part of a modpack it then refused to finish.
        for (Wanted wanted : index.files()) {
            if (target(gameDir, wanted.path()) == null) {
                return Result.failed("Refusing that modpack: it names a file outside the folders "
                        + "an install may write to (" + clip(wanted.path()) + ").");
            }
        }

        // The running set, before a byte is written. See LoadoutApplier.parkUnwanted.
        Set<String> enabledBefore = LoadoutApplier.enabledNames(gameDir);

        int[] counts = new int[2];
        String failure = fetchAll(gameDir, index, progress, counts);
        if (failure != null) return Result.failed(failure);
        int fetched = counts[0];
        int already = counts[1];

        Unpacked unpacked;
        try {
            unpacked = overrides(gameDir, mrpack, side);
        } catch (IOException e) {
            return Result.failed("Could not unpack the modpack's own files: " + e);
        }

        // Before the pack is written, so what cannot run here never gets named by it.
        List<String> clientOnly = side == Side.SERVER
                ? parkClientMods(gameDir, index, unpacked.mods()) : List.of();

        String name = packName == null || packName.isBlank() ? index.name() : packName;
        String written = writePack(gameDir, index, unpacked.mods(), clientOnly, name, group);
        applyGroup(gameDir, unpacked.presets(), group);
        // Installed, not switched to. See LoadoutApplier.parkUnwanted: what is running stays
        // running, and the new mods wait for somebody to ask for them.
        LoadoutApplier.parkUnwanted(gameDir, new ArrayList<>(installedJarNames(index,
                unpacked.mods())), enabledBefore);
        teach(gameDir, index);
        return new Result(null, written, fetched, already, unpacked.presets(), clientOnly);
    }

    /**
     * Fetches every file the index names that is not already here at the same hash.
     *
     * <p>Shared by an install and an update ({@code ModpackUpdate}), which differ in what they do
     * with the files afterwards and not at all in how they get them.
     *
     * @param counts filled in as {fetched, already}
     * @return null when every file is here, otherwise what stopped it
     */
    static String fetchAll(Path gameDir, Index index, Progress progress, int[] counts) {
        int fetched = 0;
        int already = 0;
        int total = index.files().size();
        for (Wanted wanted : index.files()) {
            progress.at(fetched + already, total);
            Path target = target(gameDir, wanted.path());
            if (target == null) continue;
            if (Files.isRegularFile(target)) {
                // Already here and already right. Compared by hash, because a file of the same
                // name at a different build is not the file the modpack asked for.
                String have = PackTransfer.sha1(target);
                if (have != null && have.equalsIgnoreCase(wanted.sha1())) {
                    already++;
                    continue;
                }
            }
            // Here, switched off, and the same build: that is "already here" too. Downloading it
            // again put x.jar beside x.jar.disabled - two copies of one mod, both named by the
            // pack, and a duplicate-mod crash the moment anything switched the old one back on.
            Path parked = target.resolveSibling(target.getFileName() + ".disabled");
            if (!Files.isRegularFile(target) && Files.isRegularFile(parked)) {
                String have = PackTransfer.sha1(parked);
                if (have != null && have.equalsIgnoreCase(wanted.sha1())) {
                    already++;
                    continue;
                }
            }
            try {
                Files.createDirectories(target.getParent());
            } catch (IOException e) {
                return "Could not make " + target.getParent() + ": " + e;
            }
            String name = target.getFileName().toString();
            String failure = Modrinth.download(new Modrinth.Hit(wanted.sha1(), "", "",
                    name, wanted.url(), wanted.size()), target,
                    (got, size) -> progress.file(name, got, size));
            if (failure != null) return failure;
            fetched++;
        }
        progress.at(total, total);
        counts[0] = fetched;
        counts[1] = already;
        return null;
    }

    /**
     * Switches off jars a modpack installed on a server that only work on a client.
     *
     * <h2>The index is not evidence</h2>
     *
     * <p>{@link #wanted} already drops anything the index marks {@code server: unsupported}, and
     * that is the mechanism working as designed. It is also worth exactly as much as the person who
     * filled it in. More Animals 2 marks all 309 of its files {@code client: required, server:
     * required} - <b>including Sodium, Iris and Reese's Sodium Options</b>, which are a renderer and
     * a shader loader and cannot run on a server at all.
     *
     * <p>What that costs is not a warning in a log. Sodium installs a ModLauncher service, so it
     * runs during {@code discoverServices}, before mod loading, before the agent's own work matters
     * and long before anything in this mod exists: it asks LWJGL for a version, a dedicated server
     * has no LWJGL, and the JVM exits with {@code NoClassDefFoundError: org/lwjgl/Version}. There is
     * no crash report, no mod list, and nothing WorldPack can say about it afterwards, because there
     * is no afterwards. A hosting panel restarts, it happens again, and the operator is left reading
     * a stack trace with no mod name they recognise in it.
     *
     * <p>So the jar's own manifest gets the last word over the index. {@link ClientSide} reads what
     * the mod declares about itself and catches Sodium by its dependency sides; anything it calls
     * suspect is renamed to {@code .disabled} rather than deleted, and left out of the pack. If it
     * was wrong, the jar is one click from coming back - which is the cheaper of the two mistakes by
     * a distance, the other being a server that cannot start and cannot explain why.
     *
     * @return the names switched off, in the order they were found
     */
    static List<String> parkClientMods(Path gameDir, Index index, List<String> extra) {
        Set<String> mine = installedJarNames(index, extra);
        List<String> parked = new ArrayList<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            String name = jar.enabledFileName();
            // Only what this install put there. A jar that was already here is somebody else's
            // decision, and an install is not the moment to start overruling those.
            if (!mine.contains(name.toLowerCase(Locale.ROOT))) continue;
            if (LoadoutApplier.isProtected(jar)) continue;
            ClientSide.Answer answer = ClientSide.of(jar);
            if (!answer.suspect()) continue;
            // One already switched off is reported all the same, so the caller leaves it out of the
            // pack. Skipping it, as this once did, put a client-only mod in the pack whenever its jar
            // was already here parked - and the next switch turned it on and the server crashed.
            if (jar.enabled() && !com.example.worldpack.loader.JarLedger.disable(gameDir, name)) {
                continue;
            }
            parked.add(name);
            WorldPackMod.LOGGER.warn("Switched off {} on this server, as client-only: {}.", name,
                    answer.because());
        }
        return parked;
    }

    /**
     * Tells {@link Carriers} which of these jars carries which mod, for every future join.
     *
     * <h2>The one moment both halves are in hand</h2>
     *
     * <p>Finding out that Easy Shulker Boxes contains {@code iteminteractions} needs the jar and
     * the project it came from at the same time. Nothing on the network will say it - Modrinth does
     * not index the contents of a jar - so it can only be noticed by something holding both, and an
     * install is the only thing that ever does: the index names the project in each download URL,
     * and the file it names is now on the disk.
     *
     * <p>So the install writes it down, outside the instance, once. A player who installs a pack
     * with Easy Shulker Boxes in it has permanently answered "where does {@code iteminteractions}
     * come from?" for every instance on that computer - including the join that has not happened
     * yet, on a server that does not publish its pack.
     *
     * <p>Costs one folder scan with the bundled ids read, which is the slow kind. Acceptable here
     * and nowhere else: an install has just written hundreds of files and fetched megabytes, and
     * this is the moment its knowledge is worth the most.
     */
    static void teach(Path gameDir, Index index) {
        try {
            Map<String, String> projects = new LinkedHashMap<>();
            for (Wanted file : index.files()) {
                String project = Carriers.projectInUrl(file.url());
                if (project == null) continue;
                String name = file.path().replace('\\', '/');
                int slash = name.lastIndexOf('/');
                if (slash >= 0) name = name.substring(slash + 1);
                projects.put(name.toLowerCase(Locale.ROOT), project);
            }
            if (projects.isEmpty()) return;
            Carriers.learnFrom(ModFolderScanner.scan(gameDir), projects);
        } catch (RuntimeException e) {
            // A convenience for later joins. Never worth failing an install that worked.
            WorldPackMod.LOGGER.debug("Could not learn what these jars carry: {}", e.toString());
        }
    }

    /** Every jar file name this modpack installs, from both halves, lowercased. */
    static Set<String> installedJarNames(Index index, List<String> extra) {
        Set<String> out = new LinkedHashSet<>();
        for (Wanted file : index.files()) {
            String path = file.path().replace('\\', '/');
            if (path.startsWith("mods/")) {
                out.add(path.substring("mods/".length()).toLowerCase(Locale.ROOT));
            }
        }
        for (String jar : extra) out.add(jar.toLowerCase(Locale.ROOT));
        return out;
    }

    /**
     * What came out of {@code overrides/}, as far as anything downstream cares.
     *
     * @param presets the WorldPack packs the modpack shipped
     * @param mods    jar file names that went into {@code mods/}. See {@link #writePack} - these
     *                are as much a part of the modpack as anything the index named, and leaving
     *                them out of the pack was the bug this record exists to have fixed.
     */
    record Unpacked(List<String> presets, List<String> mods) {
    }

    /**
     * Copies {@code overrides/} into the instance.
     */
    static Unpacked overrides(Path gameDir, Path mrpack, Side side)
            throws IOException {
        String mine = side == Side.SERVER ? "server-overrides/" : "client-overrides/";
        List<String> presets = new ArrayList<>();
        List<String> mods = new ArrayList<>();
        PackTransfer.Budget budget = new PackTransfer.Budget(MAX_OVERRIDE_BYTES);

        try (ZipFile zip = new ZipFile(mrpack.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;

                String name = entry.getName().replace('\\', '/');
                String relative;
                if (name.startsWith("overrides/")) relative = name.substring("overrides/".length());
                else if (name.startsWith(mine)) relative = name.substring(mine.length());
                else continue;

                Path target = target(gameDir, relative);
                if (target == null) {
                    // Skipped, not fatal. An override naming somewhere it may not write is
                    // usually a packmenu file for a folder this instance does not have, and
                    // refusing the whole modpack over one of those helps nobody.
                    WorldPackMod.LOGGER.warn("Skipping override outside the allowed folders: {}",
                            clip(relative));
                    continue;
                }
                Files.createDirectories(target.getParent());
                try (InputStream in = zip.getInputStream(entry)) {
                    if (!PackTransfer.copyBounded(in, target, budget)) {
                        throw new IOException("the modpack's own files are larger than "
                                + (MAX_OVERRIDE_BYTES / (1024 * 1024)) + " MB");
                    }
                }
                if (relative.startsWith(PRESETS + "/") && relative.endsWith(".json")) {
                    presets.add(target.getFileName().toString()
                            .replaceFirst("\\.json$", ""));
                }
                // A jar the index never mentioned, which is a completely ordinary thing for a
                // modpack to ship: anything not on Modrinth has to travel inside the archive.
                if (relative.startsWith("mods/")
                        && relative.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    mods.add(target.getFileName().toString());
                }
            }
        }
        return new Unpacked(presets, mods);
    }

    /**
     * Notes where an installed pack came from ({@link LoadoutProfile#source}), for the home page.
     * Does nothing when the pack cannot be found, which only means the note is lost.
     */
    public static void markSource(Path gameDir, String packName, String source) {
        markSource(gameDir, packName, source, "");
    }

    /**
     * The same, with the Modrinth version id of the build installed, so {@code ModpackUpdate} knows
     * exactly what it is updating from.
     */
    public static void markSource(Path gameDir, String packName, String source, String versionId) {
        if (packName == null || source == null) return;
        for (LoadoutProfile profile : Storage.loadProfiles(gameDir)) {
            if (profile.readOnly || !profile.name.equals(packName)) continue;
            profile.source = source;
            if (versionId != null && !versionId.isBlank()) profile.sourceVersion = versionId;
            Storage.saveProfile(gameDir, profile);
            return;
        }
    }

    /**
     * Writes a pack naming every mod the modpack installed, read off the jars themselves.
     *
     * <h2>The index is only half of a modpack</h2>
     *
     * <p>This used to build the pack from {@link Index#files()} alone, and that quietly left out
     * every jar the archive carried in {@code overrides/mods/} - which is where a modpack puts
     * anything not on Modrinth, and there is always some. More Animals 2 ships 295 mods in its
     * index and <b>38 more</b> in its overrides: all 333 were installed, the pack named 295 of
     * them, and switching to that pack therefore parked the other 38. From the outside that is
     * exactly "the modpack is missing a load of mods", and it was, because the list said so.
     *
     * <p>So both halves go in. They are pinned alike, for the same reason: the modpack was built
     * and tested against those exact builds, and letting "newest wins" pick a different one for a
     * jar that arrived inside the archive is no more defensible than for one that arrived from the
     * index.
     *
     * @param extra   jar file names that came out of {@code overrides/mods/}
     * @param without jars that were installed and then switched off, which the pack must not name -
     *                a pack that lists them would switch them straight back on. See
     *                {@link #parkClientMods}
     */
    private static String writePack(Path gameDir, Index index, List<String> extra,
                                    List<String> without, String name, String group) {
        Set<String> wanted = installedJarNames(index, extra);
        for (String jar : without) wanted.remove(jar.toLowerCase(Locale.ROOT));

        LoadoutProfile profile =
                new LoadoutProfile(PackTransfer.freeName(gameDir, name, "Modrinth"));
        profile.description = "From Modrinth" + (index.versionNumber().isEmpty() ? ""
                : " (" + index.versionNumber() + ")");
        profile.group = group;

        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (!wanted.contains(jar.enabledFileName().toLowerCase(Locale.ROOT))) continue;
            profile.enabledMods.addAll(jar.modIds());
            // Pinned to the exact build the modpack shipped. Without it "newest wins" would hand
            // the modpack a different version of a mod than it was built and tested against, which
            // is the single most common way an imported pack breaks.
            profile.pin(jar);
        }
        // Everything in it is the modpack's at this point. Recorded so an update can tell these
        // apart from mods the player adds later - see LoadoutProfile.modpackMods.
        profile.modpackMods.addAll(profile.enabledMods);

        Storage.saveProfile(gameDir, profile);
        NewJars.rememberPackIds(gameDir, profile);
        return profile.name;
    }

    /**
     * Puts the packs a modpack shipped into the same group as the modpack itself.
     *
     * <p>Only when they do not already say where they belong. A modpack author who has grouped
     * their own packs has said something deliberate, and overwriting it would be this mod deciding
     * it knows better than the person who built the pack.
     */
    private static void applyGroup(Path gameDir, List<String> presets, String group) {
        if (presets.isEmpty() || group == null || group.isBlank()) return;
        for (LoadoutProfile profile : Storage.loadProfiles(gameDir)) {
            if (!profile.readOnly || !presets.contains(profile.name)) continue;
            if (!profile.groupPath().isEmpty()) continue;
            profile.group = group;
            Storage.savePreset(gameDir, profile);
        }
    }

    // ------------------------------------------------------------------ paths

    /**
     * Where a path inside an archive is allowed to land, or null when it is not allowed to land
     * anywhere.
     *
     * <p>Shared with {@code CurseForgeModpack} through {@link #targetFor}, deliberately: the two
     * archive formats are entirely different and the question "may this file be written here" is
     * exactly the same one. Two copies of this rule would be two places to get it wrong.
     *
     * <p>The check is {@code PackTransfer.within}, which resolves and normalises before comparing,
     * so {@code ..} and absolute paths are caught by construction rather than by pattern.
     */
    static Path targetFor(Path gameDir, String relative) {
        return target(gameDir, relative);
    }

    private static Path target(Path gameDir, String relative) {
        if (relative == null || relative.isBlank()) return null;
        String path = relative.replace('\\', '/');
        while (path.startsWith("/")) path = path.substring(1);
        Path target = PackTransfer.within(gameDir, path);
        if (target == null) return null;

        // Where it really lands, not how it is written: "config/../options.txt" starts well too, and
        // Windows drops dots and spaces at the end of a name.
        path = gameDir.normalize().relativize(target).toString().replace('\\', '/').replaceAll("[. ]+(?=/|$)", "");
        String lower = path.toLowerCase(Locale.ROOT);
        // This mod's own state, with one door left open - see the class comment.
        if ((lower.equals(OURS) || lower.startsWith(OURS + "/"))
                && !lower.startsWith(PRESETS + "/")) {
            return null;
        }

        String root = path.contains("/") ? path.substring(0, path.indexOf('/')) : "";
        boolean allowed = false;
        for (String candidate : ROOTS) {
            if (candidate.equalsIgnoreCase(root)) allowed = true;
        }
        if (!allowed) return null;

        return target;
    }

    private static String clip(String text) {
        return text.length() <= 80 ? text : text.substring(0, 77) + "...";
    }

    private static String stripExtension(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String or(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    /** Where a downloaded modpack file is kept while it is being installed. */
    public static Path downloadDir(Path gameDir) {
        return Storage.configDir(gameDir).resolve("modpacks");
    }

    /** A safe file name for a modpack download. */
    public static Path downloadTarget(Path gameDir, String fileName) {
        return Paths.get(downloadDir(gameDir).toString(), Storage.sanitise(fileName));
    }
}
