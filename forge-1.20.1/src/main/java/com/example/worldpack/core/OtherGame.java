package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The other loader's Minecraft, started from this one: NeoForge 1.21.1 from Forge 1.20.1, and the
 * way back.
 *
 * <p>{@link LoaderLaunch} moves a running game to another version of the same loader by editing the
 * launcher's command. That cannot work here: the Minecraft, its libraries, its assets and the Java
 * all differ. So the command is built whole, the way a launcher does, from Mojang's version file and
 * the loader's, and only who is playing and how much memory they gave comes from the running game.
 *
 * <p><b>Each game keeps its own folder.</b> The other one lives in {@code worldpack-games/} inside
 * the instance the launcher knows, with its own mods, configs and worlds. A 1.20.1 jar in a 1.21.1
 * mods folder stops the game, and a 1.20.1 world opened in 1.21.1 is converted for good.
 *
 * <p><b>Instances find each other.</b> Every instance writes how it was started into a folder they
 * all share ({@link #register}), so the most recently played one of the other loader is the other
 * game without being asked for, its packs show in this game's list with those of every other
 * instance of either loader ({@link #everywhere}), and each starts exactly as its
 * launcher starts it. The player can pick another ({@link #choose}); the separate folder is for
 * whoever has none.
 *
 * <p><b>The way back</b> is the launcher's own command, kept in {@link #HOME_FILE}. The session
 * token in it is replaced by a placeholder before it is written: it is filled in again from the
 * running game, and never touches the disk.
 */
public final class OtherGame {

    /** In the other game's {@code config/worldpack}: where it was started from, and how. */
    static final String HOME_FILE = "home-game.txt";
    /** In this game's {@code config/worldpack}: the other game's folder, one line. */
    static final String PEER_FILE = "other-game.txt";
    private static final String TOKEN = "${auth_access_token}";
    private static final String FOLDER = "worldpack-games";

    /** A loader and the Minecraft this mod runs on with it. */
    public record Game(LoaderVersions.Loader loader, String minecraft) {
        public String label() {
            return DependencyChecker.platformName(this.loader.id()) + " " + this.minecraft;
        }
    }

    static final Game FORGE = new Game(LoaderVersions.FORGE, "1.20.1");
    static final Game NEOFORGE = new Game(LoaderVersions.NEOFORGE, "1.21.1");

    /** An instance other than this one, and the game it runs. */
    public record Place(Path folder, Game game) {
        public String name() {
            return OtherGame.name(this.folder);
        }
    }

    /** Either a command to start once this game has closed, or why there is none. */
    public record Ready(List<String> command, String problem, Path folder, LoadoutProfile pack, List<ModJar> jars) {
        static Ready failed(String why) {
            return new Ready(List.of(), why, null, null, List.of());
        }
    }

    private OtherGame() {
    }

    /** The game the button leads to, or null when this one cannot say what it is. */
    public static Game other() {
        LoaderVersions.Loader now = PackLoader.loader();
        if (now == null) return null;
        return now.equals(LoaderVersions.FORGE) ? NEOFORGE : FORGE;
    }

    /** The game an instance runs, by the WorldPack in it. */
    static Game game(Path gameDir) {
        return hasButton(gameDir, FORGE) ? FORGE : NEOFORGE;
    }

    /** Whether the other game can start as it did last time, with nothing to download. */
    public static boolean known(Path gameDir, Path folder) {
        try {
            return !homeCommand(gameDir, folder, List.of()).isEmpty();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** The other game's folder: the one chosen or come from, else a separate one of its own. */
    public static Path peer(Path gameDir) {
        Path named = null;
        try {
            Path file = PendingPlan.dir(gameDir).resolve(PEER_FILE);
            if (Files.isRegularFile(file)) named = Path.of(Files.readString(file, StandardCharsets.UTF_8).trim());
            else if (Files.isRegularFile(homeFile(gameDir))) {
                // Where this one was opened from, unless that runs the same loader.
                Path home = homeOf(homeFile(gameDir));
                if (home != null && hasButton(home, other())) named = home;
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not read which folder the other game is in: {}", e.toString());
        }
        if (named != null && Files.isDirectory(named)) return named;
        List<Path> found = instances(gameDir, other());
        return found.isEmpty() ? folder(gameDir, other()) : found.get(0);
    }

    /**
     * Writes this instance into the shared list, with the launcher's command to start it. Only from
     * a start by the launcher, whose command is the one worth keeping; the token is taken out.
     */
    public static void register(Path gameDir) {
        LoaderInstall.tidy();
        InstanceLock.hold(lockFile(gameDir));
        Thread expiry = new Thread(() -> RemovedJars.expire(gameDir), "worldpack-removed-mods");
        expiry.setDaemon(true);
        expiry.start();
        shareMods(gameDir);
        if (PackLoader.launcherStarted()) PackIcons.register(gameDir);
        if (other() == null || separate(gameDir) || !PackLoader.launcherStarted()) return;
        List<String> now = RelaunchCommand.build();
        if (now.isEmpty()) return;
        try {
            write(registryFile(gameDir), gameDir, now);
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not add this instance to the shared list: {}", e.getClass().getName());
        }
    }

    /** On its own thread: the first time links every jar, which a start should not wait for. */
    private static void shareMods(Path gameDir) {
        if (!hasButton(gameDir, FORGE) && !hasButton(gameDir, NEOFORGE)) return;
        Thread worker = new Thread(() -> SharedMods.share(gameDir, game(gameDir)), "worldpack-share-mods");
        worker.setDaemon(true);
        worker.start();
    }

    private static Path registry() {
        return LoaderInstall.root().resolveSibling("instances");
    }

    static String id(Path gameDir) {
        String path = gameDir.toAbsolutePath().normalize().toString();
        return java.util.UUID.nameUUIDFromBytes(path.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static Path registryFile(Path gameDir) {
        return registry().resolve(id(gameDir) + ".txt");
    }

    static Path lockFile(Path gameDir) {
        return registry().resolve(id(gameDir) + ".lock");
    }

    /** One loader's instances that have this button, last started first, without the separate ones. */
    static List<Path> instances(Path gameDir, Game game) {
        return everywhere(gameDir).stream().filter(p -> p.game().equals(game) && !separate(p.folder()))
                .map(Place::folder).toList();
    }

    /** Every other instance with this button, of both loaders, last started first. */
    public static List<Place> everywhere(Path gameDir) {
        Path here = gameDir.toAbsolutePath().normalize();
        java.util.LinkedHashSet<Path> all = new java.util.LinkedHashSet<>();
        if (Files.isDirectory(registry())) {
            try (var files = Files.list(registry())) {
                for (Path file : files.toList()) {
                    if (!file.toString().endsWith(".txt")) continue;
                    Path folder = homeOf(file);
                    if (folder != null) all.add(folder.toAbsolutePath().normalize());
                }
            } catch (IOException | RuntimeException e) {
                WorldPackMod.LOGGER.warn("Could not read the shared list of instances: {}", e.toString());
            }
        }
        // Beside this one too, for those not started since WorldPack began keeping the list.
        all.addAll(Neighbours.instances(gameDir));
        for (Path folder : CurseForgeFolder.instances()) all.add(folder.toAbsolutePath().normalize());
        all.remove(here);
        List<Place> out = new ArrayList<>();
        for (Path folder : all) {
            for (Game game : List.of(FORGE, NEOFORGE)) if (hasButton(folder, game)) out.add(new Place(folder, game));
        }
        Map<Path, Long> started = new java.util.HashMap<>();
        for (Place p : out) started.put(p.folder(), p.folder().resolve("logs/latest.log").toFile().lastModified());
        out.sort(java.util.Comparator.comparing((Place p) -> started.get(p.folder())).reversed());
        return out;
    }

    /** Makes a folder the other game. Nothing in that folder changes until the player goes there. */
    public static void choose(Path gameDir, Path folder) throws IOException {
        Path file = PendingPlan.dir(gameDir).resolve(PEER_FILE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, folder.toAbsolutePath().toString(), StandardCharsets.UTF_8);
    }

    /**
     * What the other game can be: the one in use first, the launcher's instances of that loader,
     * and the separate folder. An instance counts when its own WorldPack has this button, because
     * without it there is no way back.
     */
    public static List<Path> choices(Path gameDir) {
        Game game = other();
        Path peer = peer(gameDir);
        java.util.LinkedHashSet<Path> out = new java.util.LinkedHashSet<>();
        out.add(peer);
        out.addAll(instances(gameDir, game));
        if (!separate(gameDir)) out.add(folder(gameDir, game));
        return List.copyOf(out);
    }

    /** Whether a folder is one of ours rather than a launcher's instance. */
    public static boolean separate(Path folder) {
        Path parent = folder.toAbsolutePath().getParent();
        return parent != null && parent.endsWith(FOLDER);
    }

    /** A folder's name as the launcher shows it. */
    public static String name(Path folder) {
        Path here = folder.toAbsolutePath().normalize();
        if (SharedMods.is(here)) return "shared folder";
        if (separate(here)) return name(here.getParent().getParent()) + " / " + here.getFileName();
        if (here.endsWith(".minecraft") && here.getParent() != null) here = here.getParent();
        return String.valueOf(here.getFileName());
    }

    /** Which WorldPack jars have this class, by path, size and time: the pack list asks every time. */
    private static final Map<String, Boolean> WITH_BUTTON = new java.util.concurrent.ConcurrentHashMap<>();

    private static boolean hasButton(Path instance, Game game) {
        String start = jarStart(game);
        Path mods = instance.resolve("mods");
        if (!Files.isDirectory(mods)) return false;
        try (var files = Files.list(mods)) {
            for (Path jar : files.toList()) {
                String name = jar.getFileName().toString();
                if (!name.startsWith(start) || !name.endsWith(".jar")) continue;
                String key = jar + "|" + Files.size(jar) + "|" + Files.getLastModifiedTime(jar).toMillis();
                Boolean has = WITH_BUTTON.get(key);
                if (has == null) {
                    try (var zip = new java.util.zip.ZipFile(jar.toFile())) {
                        has = zip.getEntry(OtherGame.class.getName().replace('.', '/') + ".class") != null;
                    }
                    WITH_BUTTON.put(key, has);
                }
                if (has) return true;
            }
        } catch (IOException e) {
            // Not one that can be used, then.
        }
        return false;
    }

    private static String jarStart(Game game) {
        return "worldpack-" + game.loader().id() + "-" + game.minecraft() + "-";
    }

    /** An instance's packs, in the order they have there. */
    public static List<LoadoutProfile> packs(Path peer) {
        return TileOrder.sort(Storage.loadProfiles(peer), TileOrder.packs(peer), p -> p.name);
    }

    /** How many of an instance's worlds are in each pack, by lower-case name. */
    public static Map<String, Integer> worlds(Path peer) {
        Map<String, Integer> out = new java.util.HashMap<>();
        try (var saves = Files.list(peer.resolve("saves"))) {
            for (Path save : saves.toList()) {
                if (!Files.isRegularFile(save.resolve("level.dat"))) continue;
                String pack = Storage.loadWorldRecord(peer, save.getFileName().toString()).profile;
                if (pack != null && !pack.isBlank()) out.merge(pack.toLowerCase(Locale.ROOT), 1, Integer::sum);
            }
        } catch (IOException | RuntimeException e) {
            // No worlds yet.
        }
        return out;
    }

    static Path folder(Path gameDir, Game game) {
        return gameDir.resolve(FOLDER).resolve(game.loader().id() + "-" + game.minecraft());
    }

    private static Path homeFile(Path gameDir) {
        return PendingPlan.dir(gameDir).resolve(HOME_FILE);
    }

    /**
     * Gets everything the switch needs and builds its command. Minutes the first time: workers only.
     *
     * @param place where to go
     * @param pack  that instance's pack to open, or null for the mods it has on now
     */
    public static Ready prepare(Path gameDir, Place place, LoadoutProfile pack, LoaderInstall.Progress progress) {
        List<String> now = RelaunchCommand.build();
        if (now.isEmpty()) return Ready.failed("WorldPack could not read how this game was started.");
        if (InstanceLock.held(lockFile(place.folder()))) {
            return Ready.failed("'" + place.name() + "' is open already. Close that game first.");
        }
        try {
            return prepare(gameDir, place.folder(), place.game(), pack, now, progress);
        } catch (IOException | RuntimeException e) {
            // The type only for the log: a message could quote part of the command.
            WorldPackMod.LOGGER.warn("Could not prepare the other game: {}", e.getClass().getName());
            return Ready.failed(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    static Ready prepare(Path gameDir, Path target, Game game, LoadoutProfile pack, List<String> now,
                         LoaderInstall.Progress progress) throws IOException {
        List<String> command = homeCommand(gameDir, target, now);
        Ready ready = command.isEmpty() ? there(gameDir, target, game, now, progress)
                : new Ready(command, null, target, null, List.of());
        if (ready.problem() != null) return ready;
        command = ready.command();
        // Built from nothing for an instance its launcher never started with WorldPack in it: kept, so
        // the next time goes straight there. That launcher's own start replaces it.
        if (!separate(target) && !Files.isRegularFile(registryFile(target))) write(registryFile(target), target, command);

        String running = option(command, "--fml." + (game == FORGE ? "forgeVersion" : "neoForgeVersion"));
        String launcher = running;
        for (String arg : command) {
            String property = "-D" + PackLoader.LAUNCHER_PROPERTY + "=";
            if (arg.startsWith(property)) launcher = arg.substring(property.length());
        }
        if (pack == null && running != null && !running.equals(launcher)) {
            // It was left in a pack on another loader version, and the guard has turned off that
            // pack's mods for the launcher's next start. Opened as a pack, they come back on.
            var wanted = com.example.worldpack.loader.WantedJars.read(target);
            for (LoadoutProfile p : Storage.loadProfiles(target)) {
                if (wanted != null && p.name.equalsIgnoreCase(wanted.profile())) pack = p;
            }
        }
        List<ModJar> jars = List.of();
        if (pack != null) {
            progress.step("Reading the mods of " + pack.name);
            jars = ModFolderScanner.scanElsewhere(target);
            LoadoutProfile opened = pack;
            List<ModJar> theirs = jars;
            PackLoader.Choice choice = PackLoader.choose(pack, ModAliases.in(target,
                            () -> PackLoader.who(opened, theirs, Side.CLIENT, game.loader().id())),
                    LoaderVersions.list(game.loader(), game.minecraft()), game.loader(), game.minecraft(), running, launcher);
            if (choice.problem() != null) return Ready.failed(choice.problem());
            if (choice.version() == null) {
                return Ready.failed("'" + pack.name + "' needs another " + game.label()
                        + " version, and its server could not be reached.");
            }
            if (!choice.version().equals(running)) {
                String failure = LoaderInstall.install(game.loader(), choice.version(), game.minecraft(),
                        Path.of(command.get(0)), progress);
                if (failure != null) return Ready.failed(failure);
                command = LoaderLaunch.retarget(command,
                        LoaderInstall.versionFile(game.loader(), choice.version(), game.minecraft()));
                if (command == null) return Ready.failed("The installed " + game.label() + " could not be read.");
            }
            command = withMemory(command, PackMemory.forRestart(pack));
        }
        return new Ready(command, null, target, pack, jars);
    }

    private static List<String> withMemory(List<String> command, int megabytes) {
        if (megabytes <= 0) return command;
        List<String> out = new ArrayList<>(command);
        out.removeIf(a -> a.startsWith("-Xmx") || a.startsWith("-Xms"));
        out.add(1, "-Xmx" + megabytes + "M");
        return out;
    }

    /**
     * Leaves the other game a plan for its pack, tells it where this one is, and starts the helper.
     *
     * @return false when nothing will start, and the caller must not quit
     */
    public static boolean start(Path gameDir, Ready ready) {
        try {
            leaveNotes(gameDir, ready, RelaunchCommand.build());
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not write to the other game's folder: {}", e.getClass().getName());
            return false;
        }
        if (LoadoutApplier.startAfterExit(gameDir, ready.command())) return true;
        if (ready.pack() != null) PendingPlan.delete(ready.folder(), PendingPlan.PLAN_FILE);
        return false;
    }

    static void leaveNotes(Path gameDir, Ready ready, List<String> now) throws IOException {
        Path target = ready.folder();
        rememberHome(gameDir, target, now);
        if (!Files.isRegularFile(registryFile(gameDir))) write(registryFile(gameDir), gameDir, now);
        // Only the other loader's: this is what the button named after that loader opens.
        Game here = game(gameDir);
        if (!hasButton(target, here)) {
            choose(target, gameDir);
            choose(gameDir, target);
        }
        LoadoutProfile pack = ready.pack();
        if (pack == null) return;
        PendingPlan plan = PendingPlan.create(pack.name, "");
        for (LoadoutApplier.Rename r : ModAliases.in(target, () -> LoadoutApplier.plan(pack, ready.jars()))) {
            plan.actions.put(r.jar().fileName(), r.enable());
        }
        PackConfigs.planFor(target, pack.name, plan);
        // As every switch does, so a pack that cannot start there is undone there.
        var before = com.example.worldpack.loader.WantedJars.read(target);
        Rollback.arm(target, before == null ? "" : before.profile(), null, ready.jars());
        plan.write(target);
        ModAliases.in(target, () -> {
            LoadoutApplier.recordWanted(target, pack, ready.jars());
            return null;
        });
        WorldPackMod.LOGGER.info("The other game opens '{}': {} jar(s) to rename", pack.name, plan.actions.size());
    }

    // ------------------------------------------------------------------ there

    private static Ready there(Path gameDir, Path target, Game game, List<String> now,
                               LoaderInstall.Progress progress) throws IOException {
        Path root = LoaderInstall.root();
        MojangFiles mojang = new MojangFiles(root, progress);

        progress.step("Finding " + game.label());
        Path vanilla = mojang.version(game.minecraft());
        String loader = lastRun(target, game);
        if (loader == null) loader = loaderVersion(game);
        if (loader == null) return Ready.failed("Could not reach the " + game.label() + " server to see which versions exist.");

        Path java = mojang.java(vanilla);
        String assets = option(now, "--assetsDir");
        String libraries = System.getProperty("libraryDirectory");
        mojang.game(vanilla, libraries == null ? null : Path.of(libraries), assets == null ? null : Path.of(assets));
        String failure = LoaderInstall.install(game.loader(), loader, game.minecraft(), java, progress);
        if (failure != null) return Ready.failed(failure);

        progress.step("Preparing its folder");
        failure = ownJar(target.resolve("mods"), game);
        if (failure != null) return Ready.failed(failure);
        copyOptions(gameDir, target);
        List<String> command = command(now, java, vanilla,
                LoaderInstall.versionFile(game.loader(), loader, game.minecraft()), root, target, loader);
        if (command == null) return Ready.failed("The installed " + game.label() + " could not be read.");
        return new Ready(command, null, target, null, List.of());
    }

    /**
     * The loader version an instance last ran on, from the arguments the loader writes at the top of
     * its log. Its mods were working on that one; the newest may refuse them.
     */
    static String lastRun(Path folder, Game game) {
        var wanted = java.util.regex.Pattern.compile("--fml\\.(?:neoForge|forge)Version, ([0-9][0-9.]*)");
        try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                Files.newInputStream(folder.resolve("logs/latest.log")), StandardCharsets.UTF_8))) {
            for (int i = 0; i < 40; i++) {
                String line = reader.readLine();
                if (line == null) return null;
                var found = wanted.matcher(line);
                if (!found.find()) continue;
                return line.contains("--fml.mcVersion, " + game.minecraft() + ",")
                        || line.contains("--fml.mcVersion, " + game.minecraft() + "]") ? found.group(1) : null;
            }
        } catch (IOException e) {
            // Never run: the newest, then.
        }
        return null;
    }

    /** The newest version already installed, else the newest there is; null when offline. */
    private static String loaderVersion(Game game) {
        List<String> all = LoaderVersions.list(game.loader(), game.minecraft());
        for (int i = all.size() - 1; i >= 0; i--) {
            if (LoaderInstall.installed(game.loader(), all.get(i), game.minecraft())) return all.get(i);
        }
        return LoaderVersions.newestAccepting(all, List.of());
    }

    /** WorldPack itself, for the other loader: without it there is no way back but the launcher. */
    private static String ownJar(Path mods, Game game) throws IOException {
        Files.createDirectories(mods);
        String start = jarStart(game);
        try (var files = Files.list(mods)) {
            if (files.anyMatch(f -> f.getFileName().toString().startsWith(start)
                    && f.getFileName().toString().endsWith(".jar"))) return null;
        }
        // This version and no other: an older one has no button back.
        for (Modrinth.Hit hit : Modrinth.buildsOf(WorldPackMod.MODID, game.loader().id(), game.minecraft(), 20)) {
            if (hit.fileName().equals(start + WorldPackMod.version() + ".jar")) {
                return Modrinth.download(hit, mods.resolve(hit.fileName()));
            }
        }
        return "WorldPack " + WorldPackMod.version() + " for " + game.label() + " is not on Modrinth.";
    }

    /** Settings that mean the same in both versions, so a first start is not a stranger's game. */
    private static final List<String> SAME_OPTIONS = List.of("lang:", "guiScale:", "fov:", "gamma:", "fullscreen:",
            "mouseSensitivity:", "invertYMouse:", "renderDistance:", "maxFps:", "enableVsync:", "narrator:",
            "onboardAccessibility:", "skipMultiplayerWarning:", "tutorialStep:", "soundCategory_", "key_key.");

    private static void copyOptions(Path from, Path to) throws IOException {
        Path source = from.resolve("options.txt");
        Path target = to.resolve("options.txt");
        if (Files.exists(target) || !Files.isRegularFile(source)) return;
        List<String> kept = new ArrayList<>();
        for (String line : Files.readAllLines(source, StandardCharsets.UTF_8)) {
            if (SAME_OPTIONS.stream().anyMatch(line::startsWith)) kept.add(line);
        }
        Files.write(target, kept, StandardCharsets.UTF_8);
    }

    /**
     * What the player gave this game that the other needs as well. The key store and proxy settings
     * are not optional: behind an antivirus that checks HTTPS, a game without them cannot log in.
     */
    private static final List<String> CARRIED = List.of("-Xmx", "-Xms",
            "-D" + PackMemory.LAUNCHER_PROPERTY + "=", "-Djavax.net.ssl.", "-Dhttp.proxy", "-Dhttps.proxy",
            "-Dhttp.nonProxyHosts", "-DsocksProxy", "-Djava.net.useSystemProxies");

    /** The whole command, or null when a version file cannot be read. */
    static List<String> command(List<String> now, Path java, Path vanillaFile, Path loaderFile, Path root,
                                Path target, String loaderVersion) throws IOException {
        String id = loaderFile.getFileName().toString().replaceFirst("\\.json$", "");
        Path natives = root.resolve("natives").resolve(id);
        Files.createDirectories(natives);

        Map<String, String> values = new LinkedHashMap<>();
        values.put("${version_name}", id);
        values.put("${game_directory}", target.toAbsolutePath().toString());
        values.put("${assets_root}", root.resolve("assets").toString());
        values.put("${assets_index_name}", assetIndex(vanillaFile));
        values.put("${natives_directory}", natives.toString());
        values.put("${launcher_name}", "WorldPack");
        values.put("${launcher_version}", WorldPackMod.version());
        for (String[] who : new String[][]{{"${auth_player_name}", "--username"}, {"${auth_uuid}", "--uuid"},
                {TOKEN, "--accessToken"}, {"${clientid}", "--clientId"}, {"${auth_xuid}", "--xuid"},
                {"${user_type}", "--userType"}, {"${version_type}", "--versionType"}}) {
            String value = option(now, who[1]);
            values.put(who[0], value == null ? "" : value);
        }
        LoaderLaunch.Target vanilla = LoaderLaunch.read(vanillaFile, values);
        LoaderLaunch.Target loader = LoaderLaunch.read(loaderFile, values);
        if (vanilla == null || loader == null) return null;

        // The loader's own copy wins where both name a library: two versions of one do not start.
        Map<String, Path> libraries = new LinkedHashMap<>(loader.libraries());
        vanilla.libraries().forEach(libraries::putIfAbsent);
        List<String> classPath = new ArrayList<>();
        for (Path p : libraries.values()) classPath.add(p.toString());
        // Under the loader version's name, which is how the loader knows to leave it out.
        Path game = loaderFile.resolveSibling(id + ".jar");
        Path jar = vanillaFile.resolveSibling(vanillaFile.getFileName().toString().replaceFirst("\\.json$", ".jar"));
        sameFile(jar, game);
        classPath.add(game.toString());

        List<String> out = new ArrayList<>();
        out.add(java.toString());
        for (String arg : now) {
            if (CARRIED.stream().anyMatch(arg::startsWith)) out.add(arg);
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac")) {
            out.add("-XstartOnFirstThread");
        }
        // Its own version counts as the launcher's there: nothing else will ever start it.
        out.add("-D" + PackLoader.LAUNCHER_PROPERTY + "=" + loaderVersion);
        for (String arg : vanilla.jvm()) {
            if (!arg.equals("-cp") && !arg.equals("${classpath}")) out.add(arg);
        }
        LoaderLaunch.mergeJvm(out, loader.jvm());
        out.add("-cp");
        out.add(String.join(File.pathSeparator, classPath));
        out.add(loader.mainClass());
        out.addAll(withoutEmpty(vanilla.game()));
        out.addAll(loader.game());
        return out;
    }

    /** Gives a file a second name without storing it twice, where the disk can do that. */
    private static void sameFile(Path file, Path name) throws IOException {
        boolean there = Files.isRegularFile(name) && Files.size(name) == Files.size(file);
        if (there && Files.isSameFile(name, file)) return;
        Path link = name.resolveSibling(name.getFileName() + ".link");
        try {
            Files.deleteIfExists(link);
            Files.createLink(link, file);
            Files.move(link, name, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | UnsupportedOperationException e) {
            // A disk without links, or a game running from the copy, which is then fine as it is.
            Files.deleteIfExists(link);
            if (!there) Files.copy(file, name, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Drops an option whose value this launcher never gave: an empty argument is not "none". */
    private static List<String> withoutEmpty(List<String> args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) {
            if (args.get(i).startsWith("--") && i + 1 < args.size() && args.get(i + 1).isEmpty()) {
                i++;
                continue;
            }
            out.add(args.get(i));
        }
        return out;
    }

    private static String assetIndex(Path vanillaFile) throws IOException {
        return com.google.gson.JsonParser.parseString(Files.readString(vanillaFile, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("assetIndex").get("id").getAsString();
    }

    // ------------------------------------------------------------------ and back

    static void rememberHome(Path gameDir, Path target, List<String> now) throws IOException {
        write(homeFile(target), gameDir, now);
    }

    /** A game's folder and the command that started it, without the token. */
    private static void write(Path file, Path gameDir, List<String> now) throws IOException {
        String token = option(now, "--accessToken");
        StringBuilder out = new StringBuilder("dir\t").append(gameDir.toAbsolutePath()).append('\n');
        for (String arg : now) {
            // Wherever it appears, not only after --accessToken: a launcher may pass it twice.
            String safe = token == null || token.length() < 8 ? arg : arg.replace(token, TOKEN);
            out.append("arg\t").append(safe).append('\n');
        }
        Files.createDirectories(file.getParent());
        Files.writeString(file, out.toString(), StandardCharsets.UTF_8);
    }

    private static Path homeOf(Path file) throws IOException {
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.startsWith("dir\t")) return Path.of(line.substring(4));
        }
        return null;
    }

    /**
     * How the other game was started last time, with who is playing taken from this one. Empty when
     * it never was, when the folder kept is not the one asked for, or when the launcher has since
     * removed something it needs: then the command is built from the start.
     */
    static List<String> homeCommand(Path gameDir, Path target, List<String> now) throws IOException {
        List<String> last = commandIn(homeFile(gameDir), target, now);
        return last.isEmpty() ? commandIn(registryFile(target), target, now) : last;
    }

    private static List<String> commandIn(Path file, Path target, List<String> now) throws IOException {
        if (!Files.isRegularFile(file)) return List.of();
        Path home = homeOf(file);
        if (home == null || !Files.isDirectory(home) || !home.toAbsolutePath().equals(target.toAbsolutePath())) {
            return List.of();
        }
        String token = option(now, "--accessToken");
        List<String> command = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.startsWith("arg\t")) command.add(line.substring(4).replace(TOKEN, token == null ? "" : token));
        }
        int cp = command.indexOf("-cp");
        if (cp < 1 || cp + 1 >= command.size() || !there(command.get(0))) return List.of();
        for (String entry : command.get(cp + 1).split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank() && !Files.exists(Path.of(entry))) return List.of();
        }
        // The player may have changed account since: a new token with an old name does not log in.
        for (String who : List.of("--username", "--uuid", "--xuid", "--clientId", "--userType")) {
            int at = command.lastIndexOf(who);
            String value = option(now, who);
            if (at >= 0 && at + 1 < command.size() && value != null) command.set(at + 1, value);
        }
        return command;
    }

    private static boolean there(String java) {
        return Files.isRegularFile(Path.of(java)) || Files.isRegularFile(Path.of(java + ".exe"));
    }

    static String option(List<String> args, String name) {
        int at = args.lastIndexOf(name);
        return at >= 0 && at + 1 < args.size() ? args.get(at + 1) : null;
    }
}
