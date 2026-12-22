package com.example.worldpack.core;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Reads the mods folder — both the loaded {@code *.jar} files and the parked
 * {@code *.jar.disabled} ones — and parses each one's {@code mods.toml}.
 *
 * <p>Parsing uses NightConfig, the same library FML itself uses for {@code mods.toml}
 * ({@code ModFileParser}). Using a different parser would risk disagreeing with Forge about what a
 * mod declares, and a dependency warning that disagrees with reality is worse than none.
 *
 * <p>A jar we cannot read is reported with {@code readable=false} rather than dropped: an
 * unreadable jar is exactly the kind of thing a player needs told about.
 */
public final class ModFolderScanner {

    /** What Forge replaces with the jar manifest version. */
    private static final String VERSION_PLACEHOLDER = "${file.jarVersion}";

    /**
     * What was read from each jar last time, keyed by name, size and modification time.
     *
     * <p>A scan is not cheap any more. Reading only {@code mods.toml} took 114ms across a 519-jar
     * instance; also reading the manifest and opening the 81 nested JarJar jars took 626ms, and that
     * ran every time the pack list was rebuilt. Nothing in a jar changes without the file changing,
     * so the key is enough - a rebuilt or replaced jar has a different size or timestamp and is
     * read again, and a jar renamed to {@code .disabled} keeps its entry because the key is the
     * enabled name.
     */
    private static final Map<String, ModJar> CACHE = new HashMap<>();

    /**
     * The same answers as {@link #CACHE}, as the last session left them on disk.
     *
     * <p>The memory cache only helps from the second scan onwards. The first press of Singleplayer
     * still read all 519 jars, and that was most of the 416ms a rebuild took. Loaded once per
     * session, lazily, so a game that never opens the pack list never touches the file.
     */
    private static volatile Map<String, ModScanCache.Entry> disk;

    /** Set when a jar had to be read for real, so an unchanged folder never rewrites the file. */
    private static volatile boolean diskStale;

    /** Whether a background read of the jars inside jars is running, so only one ever is. */
    private static final java.util.concurrent.atomic.AtomicBoolean WARMING =
            new java.util.concurrent.atomic.AtomicBoolean();

    private ModFolderScanner() {
    }

    /** @return every jar in {@code mods/}, enabled and disabled alike, sorted by display name. */
    public static List<ModJar> scan(Path gameDir) {
        Path modsDir = gameDir.resolve("mods");
        List<ModJar> out = new ArrayList<>();
        if (!Files.isDirectory(modsDir)) return out;

        if (disk == null) disk = ModScanCache.load(gameDir);

        try (Stream<Path> files = Files.list(modsDir)) {
            for (Path p : files.toList()) {
                if (!Files.isRegularFile(p)) continue;
                String name = p.getFileName().toString();
                String lower = name.toLowerCase(Locale.ROOT);

                boolean enabled;
                String canonical;
                if (lower.endsWith(".jar")) {
                    enabled = true;
                    canonical = name;
                } else if (lower.endsWith(".jar" + PendingPlan.DISABLED_SUFFIX)) {
                    enabled = false;
                    canonical = name.substring(0, name.length() - PendingPlan.DISABLED_SUFFIX.length());
                } else {
                    continue;
                }

                out.add(cached(p, canonical, enabled));
            }
            // Anything not seen this time round has gone from the folder; there is no sense holding
            // its contents in memory for a jar that is not there.
            CACHE.keySet().retainAll(out.stream().map(ModFolderScanner::key).collect(
                    java.util.stream.Collectors.toSet()));
            persist(gameDir, out);
            warmBundled(gameDir, out);
        } catch (Exception e) {
            WorldPackMod.LOGGER.error("Could not list the mods folder at {}", modsDir, e);
        }

        out.sort(Comparator.comparing(j -> j.label().toLowerCase(Locale.ROOT)));
        return out;
    }

    /**
     * Another game's mods folder: see {@link OtherGame}. Reads what that game's own scan saved and
     * leaves this game's caches alone, which {@link #scan} would replace with the other folder's.
     */
    static List<ModJar> scanElsewhere(Path gameDir) {
        List<Path> files;
        try (Stream<Path> all = Files.list(gameDir.resolve("mods"))) {
            files = all.filter(p -> {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                return name.endsWith(".jar") || name.endsWith(".jar" + PendingPlan.DISABLED_SUFFIX);
            }).filter(Files::isRegularFile).toList();
        } catch (IOException e) {
            return new ArrayList<>();
        }
        Map<String, ModScanCache.Entry> known = ModScanCache.load(gameDir);
        List<ModJar> out = new ArrayList<>(files.parallelStream().map(p -> {
            String name = p.getFileName().toString();
            boolean enabled = !name.toLowerCase(Locale.ROOT).endsWith(PendingPlan.DISABLED_SUFFIX);
            String canonical = enabled ? name : name.substring(0, name.length() - PendingPlan.DISABLED_SUFFIX.length());
            ModScanCache.Entry stored = null;
            try {
                stored = known.get(canonical + "|" + Files.size(p) + "|" + Files.getLastModifiedTime(p).toMillis());
            } catch (IOException ignored) {
                // Read below, like a jar never seen.
            }
            if (stored == null) return read(p, canonical, enabled);
            return new ModJar(p, canonical, enabled, stored.mods(), stored.readable(), stored.logoFile(),
                    stored.clientSideOnly(), stored.bundled() != null ? new Bundled(p, stored.bundled()) : lazyBundled(p));
        }).toList());
        out.sort(Comparator.comparing(j -> j.label().toLowerCase(Locale.ROOT)));
        return out;
    }

    /**
     * The jar's contents, read only if this exact file has not been read already.
     *
     * <p>The enabled flag is not part of the key and is applied afterwards: parking a jar renames it
     * but changes nothing inside it, and re-reading a 40MB jar because it was switched off would
     * make every switch slower for no information.
     */
    private static ModJar cached(Path path, String canonicalName, boolean enabled) {
        String key;
        try {
            key = canonicalName + "|" + Files.size(path) + "|"
                    + Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return read(path, canonicalName, enabled);
        }
        ModJar known = CACHE.get(key);
        if (known != null) {
            return known.enabled() == enabled && known.path().equals(path)
                    ? known
                    : new ModJar(path, known.fileName(), enabled, known.mods(), known.readable(),
                            known.logoFile(), known.clientSideOnly(),
                            // A new promise for the new path. The old one reads the old path, and a
                            // jar parked since then is no longer there: it read nothing, remembered
                            // that, and every library inside a freshly parked wrapper - Kotlin For
                            // Forge, Connector - was "not in your mods folder" until a restart.
                            known.path().equals(path) ? known.bundledSource() : lazyBundled(path));
        }
        ModScanCache.Entry stored = disk == null ? null : disk.get(key);
        if (stored != null) {
            // Read by the last session and unchanged since, the jars inside it too when an earlier
            // session got as far as reading those.
            ModJar restored = new ModJar(path, canonicalName, enabled, stored.mods(),
                    stored.readable(), stored.logoFile(), stored.clientSideOnly(),
                    stored.bundled() != null ? new Bundled(path, stored.bundled()) : lazyBundled(path));
            CACHE.put(key, restored);
            return restored;
        }

        ModJar fresh = read(path, canonicalName, enabled);
        CACHE.put(key, fresh);
        diskStale = true;
        return fresh;
    }

    /**
     * Writes the folder back out, but only when something in it actually had to be read.
     *
     * <p>The common case is a folder nobody has touched since the last launch, and rewriting an
     * identical file on every visit to the pack list would spend on disk exactly what the cache
     * exists to save. The whole list is written rather than the new entries appended, so a jar
     * deleted from the folder leaves the file at the same time.
     */
    private static synchronized void persist(Path gameDir, List<ModJar> jars) {
        if (!diskStale) return;
        java.util.LinkedHashMap<String, ModScanCache.Entry> entries = new java.util.LinkedHashMap<>();
        for (ModJar jar : jars) {
            entries.put(key(jar),
                    new ModScanCache.Entry(jar.readable(), jar.logoFile(), jar.clientSideOnly(),
                            jar.mods(), jar.bundledSource() instanceof Bundled b ? b.peek() : null));
        }
        ModScanCache.save(gameDir, entries);
        // Filled before it is published: the background read calls this too, and a scan on the
        // render thread may be reading the map at the same moment.
        Map<String, ModScanCache.Entry> written = new HashMap<>(entries);
        disk = written;
        diskStale = false;
    }

    /** The cache key for a jar already read, so a scan can forget the ones that have gone. */
    private static String key(ModJar jar) {
        try {
            return jar.enabledFileName() + "|" + Files.size(jar.path()) + "|"
                    + Files.getLastModifiedTime(jar.path()).toMillis();
        } catch (IOException e) {
            return jar.enabledFileName();
        }
    }

    /**
     * Where a mod declares itself, newest name first.
     *
     * <p>NeoForge renamed the file to {@code neoforge.mods.toml}; the old name is still tried
     * because a mods folder collects Forge jars by accident, and one listed as a library — which is
     * what an unrecognised jar looks like — is a jar the player can never switch off.
     */
    private static final String[] MANIFESTS = {"META-INF/neoforge.mods.toml", "META-INF/mods.toml"};

    /**
     * Reads one jar, wherever it is and whatever it is called.
     *
     * <p>For code holding a file it has just written and wanting to know what is in it - see
     * {@code JoinFixScreen}, which downloads a jar for a mod id and then has to check that the mod
     * id is actually in there.
     *
     * @return null when the file cannot be read as a jar at all
     */
    public static ModJar readOne(Path path) {
        String name = path.getFileName().toString();
        boolean enabled = !name.endsWith(com.example.worldpack.loader.PendingPlan.DISABLED_SUFFIX);
        String canonical = enabled ? name
                : name.substring(0, name.length()
                        - com.example.worldpack.loader.PendingPlan.DISABLED_SUFFIX.length());
        return read(path, canonical, enabled);
    }

    /** A jar of the shared folder, which has no name for on and off: always off. */
    static ModJar readOff(Path path) {
        return read(path, path.getFileName().toString(), false);
    }

    /** Where a jar says it plugs into the loader's start, before any mod exists. */
    private static final String STARTUP_SERVICE = "META-INF/services/cpw.mods.modlauncher.api.ITransformationService";
    /** The prefix of the id a starter jar gets: no real mod id has a colon in it. */
    public static final String STARTER_PREFIX = "jar:";
    private static final java.util.regex.Pattern STEM =
            java.util.regex.Pattern.compile("^(.+?)[-_ +]+v?\\d.*$");

    /**
     * A jar that starts a mod rather than being one: no mods.toml, only a hook into the loader's
     * start. Essential is the case this is for - its jar in {@code mods/} is a loader that fetches
     * the real mod while the game starts, and it calls itself a library in its manifest.
     *
     * <p>Such a jar used to count as a library and stay on in every pack. Given an id made from its
     * file name ({@code jar:essential}), a pack can turn it off; nothing can require it by that id,
     * so turning it off breaks no dependency WorldPack can see. A pack that has not decided about it
     * keeps it on - see {@link LoadoutProfile#decided} - which is how every pack behaved before.
     *
     * @return null for every other jar
     */
    private static ModEntry starter(ZipFile zip, String canonicalName) {
        if (zip.getEntry(STARTUP_SERVICE) == null) return null;
        // A jar carrying mods inside it is a wrapper, and its identity is what it carries: Sinytra
        // Connector hooks the start too, but packs already name it by the id inside, "connector".
        if (zip.stream().anyMatch(e -> e.getName().startsWith("META-INF/jarjar/") && e.getName().endsWith(".jar"))) {
            return null;
        }
        String base = canonicalName.endsWith(".jar") ? canonicalName.substring(0, canonicalName.length() - 4)
                : canonicalName;
        java.util.regex.Matcher m = STEM.matcher(base);
        String name = (m.matches() ? m.group(1) : base).replace('_', ' ').trim();
        if (name.isEmpty()) return null;
        String version = "";
        try {
            version = manifestVersion(zip);
        } catch (Exception ignored) {
        }
        if ((version == null || version.isBlank()) && m.matches()) {
            // "Essential_1-5-0-1_neoforge_1-21-1": the version is the run up to the next separator.
            version = base.substring(m.group(1).length()).replaceAll("^[-_ +v]+", "").split("[_ +]")[0]
                    .replace('-', '.');
        }
        return new ModEntry(STARTER_PREFIX + name.toLowerCase(java.util.Locale.ROOT).replace(' ', '-'), name,
                version == null ? "" : version, List.of());
    }

    /** Whether an id is a starter jar's, made up by {@link #starter} rather than declared. */
    public static boolean isStarterId(String id) {
        return id != null && id.startsWith(STARTER_PREFIX);
    }

    private static ModJar read(Path path, String canonicalName, boolean enabled) {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            ZipEntry entry = null;
            for (String name : MANIFESTS) {
                entry = zip.getEntry(name);
                if (entry != null) break;
            }
            if (entry == null) {
                // A jar with no manifest of its own is usually a library, a resource pack or junk -
                // but it can also be a container, and then the mods are the jars inside it.
                //
                // Kotlin For Forge is exactly that. kotlinforforge-5.12.0-all.jar has no mods.toml
                // at all, only "FMLModType: LIBRARY" and ten jars in META-INF/jarjar/, one of which
                // is where the mod id kotlinforforge actually lives. Reading only the top level
                // said the file declares nothing, so provides("kotlinforforge") was false - and
                // that answer was believed by everything downstream. Fzzy Config was reported as
                // needing a mod that was sitting in the folder, and the download of the correct
                // file was deleted on arrival for not being itself.
                //
                // So the nested jars are read here too. It costs nothing until something asks: the
                // supplier is lazy, and for a resource pack or a stray library the answer is the
                // empty list it always was.
                ModEntry starter = starter(zip, canonicalName);
                if (starter != null) {
                    return new ModJar(path, canonicalName, enabled, List.of(starter), true, "", false,
                            lazyBundled(path));
                }
                return new ModJar(path, canonicalName, enabled, List.of(), true, "", false,
                        lazyBundled(path));
            }
            String jarVersion = manifestVersion(zip);
            try (InputStream in = zip.getInputStream(entry);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                Config config = new TomlParser().parse(reader);
                return new ModJar(path, canonicalName, enabled, parseMods(config, jarVersion), true,
                        logoFile(config), clientSideOnly(config), lazyBundled(path));
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not read {}: {}", canonicalName, e.toString());
            return new ModJar(path, canonicalName, enabled, List.of(), false, "", false,
                    List::of);
        }
    }

    /**
     * The version Forge substitutes for the {@code ${file.jarVersion}} placeholder.
     *
     * <p>That placeholder is the documented way to keep a version in one place, and plenty of large
     * mods use it, Curios among them. Forge resolves it from the jar manifest's
     * {@code Implementation-Version}; reading mods.toml as plain text does not, so the literal
     * placeholder text reached the version checker and every range test against it failed. The
     * result was a blocking error on a dependency that was in fact perfectly satisfied.
     *
     * @return the manifest version, or blank when the jar has no manifest to read it from
     */
    private static String manifestVersion(ZipFile zip) {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null) return "";
        try (InputStream in = zip.getInputStream(entry)) {
            String value = new Manifest(in).getMainAttributes().getValue("Implementation-Version");
            return value == null ? "" : value;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * The mods this jar carries inside {@code META-INF/jarjar/}.
     *
     * <p>Forge's JarJar loads these as first-class mods, so as far as the game is concerned they are
     * installed. Effortless Building ships Flywheel and Ponder that way, and reading only the
     * top-level mods.toml reported both as absent while the game was running them perfectly.
     *
     * <p>Read from the entry stream rather than unpacked to a temp file: a scan runs every time the
     * mod list opens, and a nested jar is only read as far as its own metadata.
     *
     * <p>A nested jar that cannot be read is skipped quietly. It can only contribute an extra id,
     * and the worst case is the warning that would have been shown anyway.
     */
    /**
     * A promise to read the jar's nested mods, kept at most once.
     *
     * <p>The jar is reopened at that point rather than the open one being held: a scan opens every
     * jar in the folder and holding 519 of them open to answer a question nobody may ask is the
     * wrong trade. Memoised, because the dependency checks ask repeatedly.
     */
    /**
     * Whether a jar's manifest calls it a library or a language provider ({@code FMLModType}).
     *
     * <p>Asked only of jars that declare no mods of their own, which is a handful in any folder, and
     * remembered by name, size and time - the same identity the scan uses - so a rename to
     * {@code .disabled} does not mean reading it again. Unreadable counts as yes: the old rule
     * treated every such jar as a library, and when in doubt that is still the safe answer.
     */
    public static boolean declaresLibrary(ModJar jar) {
        Path path = jar.path();
        String key;
        try {
            key = jar.enabledFileName() + "|" + Files.size(path) + "|"
                    + Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return true;
        }
        return LIBRARY.computeIfAbsent(key, k -> {
            try (ZipFile zip = new ZipFile(path.toFile())) {
                ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
                if (entry == null) return false;
                try (InputStream in = zip.getInputStream(entry)) {
                    String type = new java.util.jar.Manifest(in).getMainAttributes()
                            .getValue("FMLModType");
                    return type != null && (type.equalsIgnoreCase("LIBRARY")
                            || type.equalsIgnoreCase("LANGPROVIDER")
                            || type.equalsIgnoreCase("GAMELIBRARY"));
                }
            } catch (Exception e) {
                return true;
            }
        });
    }

    /**
     * Whether a jar is a mod for Fabric and nothing else. This loader skips it with a warning screen,
     * unless Sinytra Connector is there to run it. Remembered as {@link #declaresLibrary} is.
     */
    public static boolean fabricOnly(ModJar jar) {
        if (!jar.mods().isEmpty() || !jar.readable()) return false;
        try {
            Path path = jar.path();
            return FABRIC.computeIfAbsent(jar.enabledFileName() + "|" + Files.size(path) + "|"
                    + Files.getLastModifiedTime(path).toMillis(), k -> {
                try (ZipFile zip = new ZipFile(path.toFile())) {
                    return zip.getEntry("fabric.mod.json") != null && !declaresLibrary(jar)
                            && zip.stream().noneMatch(e -> e.getName().startsWith("META-INF/services/net.neoforged.")
                                    || e.getName().startsWith("META-INF/services/net.minecraftforge.")
                                    || e.getName().startsWith("META-INF/services/cpw.mods."));
                } catch (IOException e) {
                    return false;
                }
            });
        } catch (IOException e) {
            return false;
        }
    }

    private static final Map<String, Boolean> FABRIC = new java.util.concurrent.ConcurrentHashMap<>();

    private static final Map<String, Boolean> LIBRARY =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static Supplier<List<ModEntry>> lazyBundled(Path path) {
        return new Bundled(path, null);
    }

    /**
     * The mods inside one jar, read on first use and then kept - in memory, and through
     * {@link #persist} on disk, so the next session does not open the jar again.
     *
     * <p>This was memory only, and it was the freeze on opening a big pack's mod list: the
     * dependency check asks every enabled jar for what it carries, and the first ask in a session
     * opened every nested jar - 2.1 seconds on a 211-jar folder, against 18 ms once read.
     */
    static final class Bundled implements Supplier<List<ModEntry>> {
        private final Path path;
        private List<ModEntry> value;

        Bundled(Path path, List<ModEntry> known) {
            this.path = path;
            this.value = known;
        }

        @Override
        public synchronized List<ModEntry> get() {
            if (this.value == null) {
                try (ZipFile zip = new ZipFile(this.path.toFile())) {
                    this.value = bundledMods(zip);
                } catch (Exception e) {
                    WorldPackMod.LOGGER.debug("Could not read the jars inside {}: {}",
                            this.path.getFileName(), e.toString());
                    this.value = List.of();
                }
                diskStale = true;
            }
            return this.value;
        }

        /** What is known without opening the jar: the list, or null when it has not been read. */
        synchronized List<ModEntry> peek() {
            return this.value;
        }
    }

    /**
     * Reads, off the render thread, the jars inside every jar not read yet, then saves them.
     *
     * <p>Started by a scan, so by the time somebody opens a pack's mod list - the screen that needs
     * all of them at once - the answers are usually already there. A jar asked for while this runs
     * just waits for the same read, never a second one.
     */
    private static void warmBundled(Path gameDir, List<ModJar> jars) {
        List<ModJar> unread = new ArrayList<>();
        for (ModJar jar : jars) {
            if (jar.bundledSource() instanceof Bundled b && b.peek() == null) unread.add(jar);
        }
        if (unread.isEmpty() || !WARMING.compareAndSet(false, true)) return;
        List<ModJar> all = List.copyOf(jars);
        Thread worker = new Thread(() -> {
            try {
                for (ModJar jar : unread) jar.bundled();
                persist(gameDir, all);
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.debug("Reading the jars inside jars stopped: {}", e.toString());
            } finally {
                WARMING.set(false);
            }
        }, "worldpack-bundled-scan");
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    private static List<ModEntry> bundledMods(ZipFile zip) {
        java.util.Set<String> paths = new java.util.LinkedHashSet<>(declaredJars(zip));

        // Then the folder itself, which is where JarJar puts them by default and where most jars
        // have them. Enumerated rather than collected: most jars carry nothing here, and building
        // a list of every entry in every jar to find that out is work for its own sake.
        java.util.Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory() || !name.startsWith("META-INF/jarjar/")
                    || !name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                continue;
            }
            paths.add(name);
        }

        List<ModEntry> out = new ArrayList<>();
        for (String name : paths) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null || entry.isDirectory()) continue;
            try (InputStream in = zip.getInputStream(entry)) {
                out.addAll(readNested(in, 1));
            } catch (Exception e) {
                WorldPackMod.LOGGER.debug("Could not read the bundled jar {}: {}", name, e.toString());
            }
        }
        return out;
    }

    /**
     * The nested jars a jar's own JarJar metadata points at, wherever it puts them.
     *
     * <h2>Why the folder is not enough</h2>
     *
     * <p>{@code META-INF/jarjar/metadata.json} carries a {@code path} for every jar it ships, and
     * that path does not have to be inside {@code META-INF/jarjar/}. Fuzs's mods put theirs in
     * {@code META-INF/jars/} instead, and every one of them is a real mod the loader runs:
     * {@code diagonalblocks} inside Diagonal Walls, {@code extensibleenums} inside Illager
     * Invasion, {@code limitlesscontainers} inside Nether Chested.
     *
     * <p>Looking only in the default folder therefore reported all three as absent while the game
     * was running them, and the dependency check on a pack containing those mods said, wrongly and
     * in red, that the pack could not be used. A modpack that installed perfectly looked broken.
     *
     * <p>Read with a pattern rather than a JSON parser. The file is generated by a build plugin and
     * has one shape; what is wanted from it is a list of paths; and a scan opens every jar in the
     * folder, so the cheapest correct thing wins. Anything that does not look like a path inside
     * the jar is dropped rather than trusted - a nested jar is content from somebody else's build.
     */
    private static List<String> declaredJars(ZipFile zip) {
        ZipEntry metadata = zip.getEntry("META-INF/jarjar/metadata.json");
        if (metadata == null) return List.of();

        String json;
        try (InputStream in = zip.getInputStream(metadata)) {
            json = new String(readAll(in), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return List.of();
        }

        List<String> out = new ArrayList<>();
        java.util.regex.Matcher matcher = JARJAR_PATH.matcher(json);
        while (matcher.find()) {
            String path = matcher.group(1).replace('\\', '/');
            if (path.isEmpty() || path.startsWith("/") || path.contains("..")) continue;
            if (!path.toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            out.add(path);
        }
        return out;
    }

    private static final java.util.regex.Pattern JARJAR_PATH =
            java.util.regex.Pattern.compile("\"path\"\\s*:\\s*\"([^\"]{1,512})\"");

    /**
     * How deep nested jars are followed. Lamb Dynamic Lights is the case that needs two: its jar
     * carries a NeoForge jar, which carries SpruceUI, Yumi and its own API. Read one level deep,
     * all of those looked absent and its own dependencies on them read as missing, in red.
     */
    private static final int NESTED_DEPTH = 3;

    /** The most a nested jar is buffered to look inside it. A library jar is a few MB at most. */
    private static final int NESTED_BYTES = 32 * 1024 * 1024;

    private static List<ModEntry> readNested(InputStream jarStream, int depth) throws Exception {
        // Both files are wanted and either may come first, so both are captured in one pass: a
        // nested jar arrives as a stream and cannot be seeked. Jars nested inside it are buffered
        // in the same pass, for the same reason, and read once the pass is over.
        byte[] modsToml = null;
        String version = "";
        List<byte[]> deeper = new ArrayList<>();
        long buffered = 0;
        try (ZipInputStream nested = new ZipInputStream(jarStream)) {
            for (ZipEntry e = nested.getNextEntry(); e != null; e = nested.getNextEntry()) {
                String name = e.getName();
                if (depth < NESTED_DEPTH && !e.isDirectory()
                        && (name.startsWith("META-INF/jarjar/") || name.startsWith("META-INF/jars/"))
                        && name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    byte[] bytes = readAll(nested);
                    buffered += bytes.length;
                    if (buffered <= NESTED_BYTES) deeper.add(bytes);
                    continue;
                }
                if (MANIFESTS[0].equals(e.getName())) {
                    modsToml = readAll(nested);
                } else if (MANIFESTS[1].equals(e.getName()) && modsToml == null) {
                    // Only if the new name has not already been seen: a jar carrying both is
                    // declaring the same mod twice, and the NeoForge one is the truth here.
                    modsToml = readAll(nested);
                } else if ("META-INF/MANIFEST.MF".equals(e.getName())) {
                    String v = new Manifest(new ByteArrayInputStream(readAll(nested)))
                            .getMainAttributes().getValue("Implementation-Version");
                    if (v != null) version = v;
                }
            }
        }
        List<ModEntry> out = new ArrayList<>();
        if (modsToml != null) {
            try (InputStreamReader reader = new InputStreamReader(
                    new ByteArrayInputStream(modsToml), StandardCharsets.UTF_8)) {
                out.addAll(parseMods(new TomlParser().parse(reader), version));
            }
        }
        for (byte[] bytes : deeper) {
            try {
                out.addAll(readNested(new ByteArrayInputStream(bytes), depth + 1));
            } catch (Exception e) {
                WorldPackMod.LOGGER.debug("Could not read a jar nested {} deep: {}", depth + 1, e.toString());
            }
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        in.transferTo(out);
        return out.toByteArray();
    }

    /**
     * The mod's logo, as Forge reads it.
     *
     * <p>{@code logoFile} is normally a top-level key, but some mods put it on their first
     * {@code [[mods]]} entry instead and Forge honours both, so both are checked here — reading it
     * from only one place is how a mod that plainly has a logo ends up showing none.
     */
    /**
     * The file-level {@code clientSideOnly} flag, which Forge 1.20.1 reads in {@code ModFileInfo}.
     *
     * <p>Top level, beside {@code modLoader} - <b>not</b> inside {@code [[mods]]}. It describes the
     * whole jar, which is right, because the jar is what gets parked.
     *
     * <p>NeoForge has no such key; on that tree this is simply never present and
     * {@link ClientSide} falls back to what the dependencies declare. Reading it anyway costs
     * nothing and keeps this file identical between the two trees.
     */
    private static boolean clientSideOnly(Config config) {
        Object raw = config.get("clientSideOnly");
        if (raw instanceof Boolean b) return b;
        // Some authors write it quoted. Forge's own reader would ignore that, but reading it
        // costs nothing and the intent is not ambiguous.
        return raw != null && "true".equalsIgnoreCase(raw.toString().trim());
    }

    private static String logoFile(Config config) {
        String top = str(config.get("logoFile"), "");
        if (!top.isBlank()) return top;

        Object rawMods = config.get("mods");
        if (rawMods instanceof List<?> modList && !modList.isEmpty()
                && modList.get(0) instanceof UnmodifiableConfig first) {
            return str(first.get("logoFile"), "");
        }
        return "";
    }

    private static List<ModEntry> parseMods(Config config, String jarVersion) {
        List<ModEntry> mods = new ArrayList<>();
        Object rawMods = config.get("mods");
        if (!(rawMods instanceof List<?> modList)) return mods;

        // Dependencies live in a sibling table keyed by mod id, not inside the [[mods]] entry.
        // Looked up one id at a time rather than through the deprecated valueMap(): get takes the
        // id as a single-element path, so a key is never split on a dot the way get(String) would.
        Object rawDeps = config.get("dependencies");
        UnmodifiableConfig deps = rawDeps instanceof UnmodifiableConfig c ? c : null;

        for (Object rawMod : modList) {
            if (!(rawMod instanceof UnmodifiableConfig mod)) continue;
            String modId = str(mod.get("modId"), null);
            if (modId == null || modId.isBlank()) continue;
            mods.add(new ModEntry(
                    modId,
                    str(mod.get("displayName"), modId),
                    resolveVersion(str(mod.get("version"), "?"), jarVersion),
                    parseDependencies(dependenciesOf(deps, modId))));
        }
        return mods;
    }

    /**
     * The dependency table belonging to a mod id, whatever case its author wrote the key in.
     *
     * <p>Lootr declares {@code modId="lootr"} and then {@code [[dependencies.Lootr]]}. Looked up
     * exactly, that table is not found, and the mod appears to require nothing whatsoever - so a
     * Forge 1.20.1 Lootr was copied into a NeoForge 1.21.1 instance by {@link Neighbours}, whose
     * whole job is to refuse jars that require the other loader. It refused nothing, because as far
     * as this parser was concerned Lootr required no loader at all.
     *
     * <p>Silently, which is the worst part: a missing dependency table does not look like an error,
     * it looks like a mod with no dependencies. Every check downstream was reasoning from a manifest
     * that had been quietly emptied.
     *
     * <p>The exact key first, because that is what almost every mod writes and it costs one lookup.
     * The scan only happens for the handful that do not.
     */
    private static Object dependenciesOf(UnmodifiableConfig deps, String modId) {
        if (deps == null) return null;
        Object exact = deps.get(List.of(modId));
        if (exact != null) return exact;
        for (UnmodifiableConfig.Entry entry : deps.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(modId)) return entry.getRawValue();
        }
        return null;
    }

    /** Substitutes the one placeholder Forge supports here, leaving anything else alone. */
    private static String resolveVersion(String declared, String jarVersion) {
        if (!VERSION_PLACEHOLDER.equals(declared)) return declared;
        // Blank would be read as version "0" and fail every range just as loudly. "?" is what a mod
        // declaring no version at all already gets, and the checker treats a version it cannot parse
        // as nothing to report rather than as a failure.
        return jarVersion.isBlank() ? "?" : jarVersion;
    }

    private static List<ModDependency> parseDependencies(Object raw) {
        List<ModDependency> deps = new ArrayList<>();
        if (!(raw instanceof List<?> list)) return deps;
        for (Object o : list) {
            if (!(o instanceof UnmodifiableConfig dep)) continue;
            String id = str(dep.get("modId"), null);
            if (id == null || id.isBlank()) continue;
            deps.add(new ModDependency(
                    id,
                    // type is NeoForge's, mandatory is Forge 1.20.1's; whichever is there wins.
                    ModDependency.Kind.of(dep.get("type"), dep.get("mandatory")),
                    str(dep.get("versionRange"), ""),
                    str(dep.get("side"), "BOTH")));
        }
        return deps;
    }

    private static String str(Object value, String fallback) {
        return value instanceof String s ? s : fallback;
    }
}
