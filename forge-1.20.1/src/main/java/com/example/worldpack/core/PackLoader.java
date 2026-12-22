package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;

/**
 * Which NeoForge or Forge version a pack runs on.
 *
 * <p>A pack's mods can each limit the loader version ("NeoForge [21.0.0-beta,21.1.227)"), and the
 * launcher starts one fixed version for the whole instance. A pack whose mods refuse it used to be
 * a dead end. Now a WorldPack restart can start another installed version instead
 * ({@link LoaderInstall}, {@link LoaderLaunch}), and this decides which:
 *
 * <ul>
 *   <li><b>Auto</b> ({@link #AUTO}, the default): the launcher's version whenever every mod accepts
 *       it - no download, no change - otherwise the newest version all of them accept.</li>
 *   <li><b>Launcher</b> ({@link #LAUNCHER}): always the launcher's.</li>
 *   <li><b>A version</b>: that one.</li>
 * </ul>
 *
 * <p>"The launcher's version" is the one the game was first started with, carried through every
 * WorldPack restart as {@code -Dworldpack.launcherLoader} the way {@link PackMemory} carries the
 * launcher's memory: after a restart onto another version, the running one is no longer it.
 *
 * <p>On a dedicated server ({@link #forServer}) the same three choices apply, with the host in the
 * launcher's place: its version is the one the host starts, and {@link ServerLoaders} installs and
 * starts another. Where a host does not allow that, a pack needing it is refused as before.
 */
public final class PackLoader {

    public static final String AUTO = "";
    public static final String LAUNCHER = "launcher";
    public static final String LAUNCHER_PROPERTY = "worldpack.launcherLoader";

    /**
     * What a pack would run on.
     *
     * @param version   the loader version, or null when it cannot be told without the network
     *                  ({@code needsList}) or when nothing fits ({@code problem})
     * @param installed whether it can be started now: it is the running one, or it is installed
     * @param who       every limit the pack's mods put on the loader version, and the mods asking it
     * @param problem   why the pack cannot start on any version, in words for the player
     * @param needsList true when Auto needs the loader's version list, which is not on disk yet
     */
    public record Choice(String version, boolean installed, Map<String, List<String>> who, String problem,
                         boolean needsList) {

        /** Every range, without who asked for it. */
        public List<String> ranges() {
            return List.copyOf(this.who.keySet());
        }

        /** Whether this pack can be switched to right now, with no download first. */
        public boolean ready() {
            return this.problem == null && this.version != null && this.installed;
        }
    }

    /** The server's folder, or null on a client. */
    private static volatile Path server;

    private PackLoader() {
    }

    /** Called once by a dedicated server, before any pack is looked at. */
    public static void forServer(Path gameDir) {
        server = gameDir;
    }

    public static boolean onServer() {
        return server != null;
    }

    static Side side() {
        return onServer() ? Side.SERVER : Side.CLIENT;
    }

    /** The version the game is running now. */
    public static String running() {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        return now == null ? null : now.loaderVersion();
    }

    /** The version the launcher (or a server's host) starts, whatever WorldPack restarted into since. */
    public static String launcher() {
        Path host = server;
        if (host != null) return com.example.worldpack.loader.ServerLoader.host(host, running());
        String carried = System.getProperty(LAUNCHER_PROPERTY);
        return carried != null && !carried.isBlank() ? carried : running();
    }

    public static LoaderVersions.Loader loader() {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        return now == null ? null : LoaderVersions.byId(now.loader());
    }

    /** Every version limit the mods this pack loads put on the loader. */
    public static List<String> ranges(LoadoutProfile profile, List<ModJar> jars, Side side) {
        return List.copyOf(who(profile, jars, side).keySet());
    }

    /** The same, each range with the names of the mods that ask for it. */
    public static Map<String, List<String>> who(LoadoutProfile profile, List<ModJar> jars, Side side) {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        return now == null ? new LinkedHashMap<>() : who(profile, jars, side, now.loader());
    }

    /** The same for a named loader, for a pack of the other one: see {@link OtherGame}. */
    static Map<String, List<String>> who(LoadoutProfile profile, List<ModJar> jars, Side side, String loaderId) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (ModJar jar : LoadoutApplier.resolve(profile, jars)) {
            if (!jar.readable()) continue;
            List<ModEntry> mods = new ArrayList<>(jar.mods());
            mods.addAll(jar.bundled());
            for (ModEntry mod : mods) {
                for (ModDependency dep : mod.dependencies()) {
                    if (dep.kind() != ModDependency.Kind.REQUIRED || !dep.appliesTo(side)) continue;
                    if (!dep.modId().equals(loaderId)) continue;
                    if (dep.versionRange() == null || dep.versionRange().isBlank()) continue;
                    String name = mod.displayName() == null || mod.displayName().isBlank() ? mod.modId() : mod.displayName();
                    List<String> names = out.computeIfAbsent(dep.versionRange(), r -> new ArrayList<>());
                    if (!names.contains(name)) names.add(name);
                }
            }
        }
        return out;
    }

    /**
     * Why no version runs every mod, in words: the mod that wants the oldest versions, and the mods
     * that need ones it refuses. Ranges alone say nothing to a player; two names say what to decide.
     */
    public static String explain(Map<String, List<String>> who, List<String> available) {
        return explain(who, available, loader());
    }

    private static String explain(Map<String, List<String>> who, List<String> available, LoaderVersions.Loader loader) {
        String name = loader == null ? "loader" : DependencyChecker.platformName(loader.id());
        if (available.isEmpty()) {
            return "No " + name + " version is accepted by every mod: they ask for "
                    + String.join(" and ", readable(List.copyOf(who.keySet()))) + ".";
        }
        String holder = holder(who, available);
        if (holder != null) {
            List<String> against = against(who, holder, available);
            List<String> shown = against.subList(0, Math.min(5, against.size()));
            return String.join(", ", who.get(holder)) + " needs " + name + " "
                    + DependencyChecker.readableRange(holder) + ", and " + against.size()
                    + (against.size() == 1 ? " other mod needs" : " other mods need")
                    + " versions it refuses: " + String.join(", ", shown)
                    + (against.size() > shown.size() ? " and " + (against.size() - shown.size()) + " more" : "")
                    + ". No " + name + " version runs both: turn off one side in the pack's mods.";
        }
        return "No " + name + " version is accepted by every mod: they ask for "
                + String.join(" and ", readable(List.copyOf(who.keySet()))) + ".";
    }

    /**
     * The range holding the pack back: the one with the lowest ceiling, when some other mod needs a
     * version it refuses. Null when the conflict is not of that shape.
     */
    static String holder(Map<String, List<String>> who, List<String> available) {
        if (available.isEmpty()) return null;
        String newest = available.get(available.size() - 1);
        // The range with the lowest ceiling: the mod that holds the pack back.
        String holder = null;
        int holderTop = Integer.MAX_VALUE;
        for (String range : who.keySet()) {
            if (DependencyChecker.satisfies(range, newest)) continue;
            int top = -1;
            for (int i = 0; i < available.size(); i++) if (DependencyChecker.satisfies(range, available.get(i))) top = i;
            if (top < holderTop) {
                holderTop = top;
                holder = range;
            }
        }
        if (holder == null || against(who, holder, available).isEmpty()) return null;
        return holder;
    }

    /** The mods whose range shares no version with {@code holder}'s. */
    private static List<String> against(Map<String, List<String>> who, String holder, List<String> available) {
        List<String> against = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : who.entrySet()) {
            boolean together = false;
            for (String v : available) {
                if (DependencyChecker.satisfies(holder, v) && DependencyChecker.satisfies(e.getKey(), v)) {
                    together = true;
                    break;
                }
            }
            if (!together) for (String mod : e.getValue()) if (!against.contains(mod)) against.add(mod);
        }
        return against;
    }

    /**
     * What to turn off so the rest of a pack has a version again: the jars declaring the range that
     * holds it back, and the jars that require them.
     *
     * @param off  the jars asking for the old version
     * @param also what requires them, which cannot load without them
     * @param why  the sentence {@link #explain} gives
     */
    public record Blocker(List<ModJar> off, List<ModJar> also, String why) {
    }

    /** The blocker in this pack, or null when no single side can be turned off for it. */
    public static Blocker blocker(LoadoutProfile profile, List<ModJar> jars, List<String> available) {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        if (now == null || profile.readOnly) return null;
        Map<String, List<String>> who = who(profile, jars, Side.CLIENT);
        String holder = holder(who, available);
        if (holder == null) return null;
        java.util.Set<ModJar> loaded = LoadoutApplier.resolve(profile, jars);
        List<ModJar> off = new ArrayList<>();
        for (ModJar jar : loaded) {
            if (!jar.readable() || LoadoutApplier.isProtected(jar)) continue;
            List<ModEntry> mods = new ArrayList<>(jar.mods());
            mods.addAll(jar.bundled());
            boolean asks = false;
            for (ModEntry mod : mods) {
                for (ModDependency dep : mod.dependencies()) {
                    if (dep.kind() == ModDependency.Kind.REQUIRED && dep.modId().equals(now.loader())
                            && holder.equals(dep.versionRange())) {
                        asks = true;
                    }
                }
            }
            if (asks) off.add(jar);
        }
        if (off.isEmpty()) return null;
        java.util.Set<ModJar> also = new java.util.LinkedHashSet<>();
        for (ModJar jar : off) also.addAll(CrashReader.needing(jar, loaded));
        off.forEach(also::remove);
        return new Blocker(List.copyOf(off), List.copyOf(also), explain(who, available));
    }

    /** What the pack would run on, from what is on disk: never touches the network. */
    public static Choice choose(LoadoutProfile profile, List<ModJar> jars) {
        return choose(profile, who(profile, jars, side()), cachedVersions());
    }

    /** The same, given the version list - which is what lets a screen's worker fetch it first. */
    public static Choice choose(LoadoutProfile profile, Map<String, List<String>> who, List<String> available) {
        return choose(profile, who, available, loader(), minecraft(), running(), launcher());
    }

    /** The same for any game: the loader, its Minecraft, and the versions it is started with. */
    static Choice choose(LoadoutProfile profile, Map<String, List<String>> who, List<String> available,
                         LoaderVersions.Loader loader, String minecraft, String running, String launcher) {
        List<String> ranges = List.copyOf(who.keySet());
        if (loader == null || running == null) return new Choice(running, true, who, null, false);
        String mode = profile.loaderVersion == null ? AUTO : profile.loaderVersion.trim();

        String version;
        if (LAUNCHER.equals(mode)) version = launcher;
        else if (!mode.isEmpty()) version = mode;
        else if (accepts(ranges, launcher)) version = launcher;
        else {
            if (available.isEmpty()) return new Choice(null, false, who, null, true);
            version = LoaderVersions.newestAccepting(available, ranges);
            if (version == null) return new Choice(null, false, who, explain(who, available, loader), false);
        }
        if (!accepts(ranges, version)) {
            return new Choice(version, false, who, "'" + profile.name + "' is set to run on "
                    + DependencyChecker.platformName(loader.id()) + " " + version + ", and its mods ask for "
                    + String.join(" and ", readable(ranges)) + ". Set it to Auto in the pack's settings.", false);
        }
        return new Choice(version, version.equals(running) || isInstalled(loader, version, minecraft),
                who, null, false);
    }

    private static boolean isInstalled(LoaderVersions.Loader loader, String version, String minecraft) {
        Path host = server;
        return host != null ? com.example.worldpack.loader.ServerLoader.installed(host, version)
                : LoaderInstall.installed(loader, version, minecraft);
    }

    private static boolean accepts(List<String> ranges, String version) {
        for (String range : ranges) if (!DependencyChecker.satisfies(range, version)) return false;
        return true;
    }

    private static List<String> readable(List<String> ranges) {
        return ranges.stream().map(DependencyChecker::readableRange).toList();
    }

    public static String minecraft() {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        return now == null ? "" : now.minecraft();
    }

    /**
     * The restart command onto {@code version}, or the command unchanged when that is the version
     * running now. Null when the version's install cannot be read.
     */
    public static List<String> commandFor(List<String> command, String version) {
        if (command.isEmpty() || version == null || version.equals(running())) return command;
        LoaderVersions.Loader loader = loader();
        if (loader == null) return command;
        List<String> out = LoaderLaunch.retarget(command, LoaderInstall.versionFile(loader, version, minecraft()));
        if (out != null) {
            WorldPackMod.LOGGER.info("Restarting on {} {} instead of {}",
                    DependencyChecker.platformName(loader.id()), version, running());
        }
        return out;
    }

    /** Every version of this loader installed in the shared folder, oldest first. */
    public static List<String> installedVersions() {
        LoaderVersions.Loader loader = loader();
        if (loader == null) return List.of();
        String mc = minecraft();
        // The folder name is the installed id; the part after its fixed prefix is the version.
        String sample = loader.installedId(loader.mavenVersion("0", mc));
        String prefix = sample.substring(0, sample.length() - 1);
        List<String> out = new ArrayList<>();
        try (var dirs = Files.list(LoaderInstall.root().resolve("versions"))) {
            dirs.map(d -> d.getFileName().toString())
                    .filter(n -> n.startsWith(prefix))
                    .map(n -> n.substring(prefix.length()))
                    .filter(v -> LoaderInstall.installed(loader, v, mc))
                    .forEach(out::add);
        } catch (IOException e) {
            return List.of();
        }
        out.sort((x, y) -> DependencyChecker.satisfies("[" + y + ",)", x) ? (x.equals(y) ? 0 : 1) : -1);
        return out;
    }

    // ------------------------------------------------------------------ the launcher start

    /** Whether this game was started by the launcher rather than by a WorldPack restart. */
    public static boolean launcherStarted() {
        String carried = System.getProperty(LAUNCHER_PROPERTY);
        return carried == null || carried.isBlank();
    }

    /** The jars switched on now whose mods refuse the launcher's loader version. */
    public static List<String> refusingLauncher(List<ModJar> jars) {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        String launcher = launcher();
        List<String> out = new ArrayList<>();
        if (now == null || launcher == null) return out;
        for (ModJar jar : jars) {
            if (!jar.enabled() || !jar.readable()) continue;
            List<ModEntry> mods = new ArrayList<>(jar.mods());
            mods.addAll(jar.bundled());
            boolean refuses = false;
            for (ModEntry mod : mods) {
                for (ModDependency dep : mod.dependencies()) {
                    if (dep.kind() != ModDependency.Kind.REQUIRED || !dep.appliesTo(Side.CLIENT)) continue;
                    if (dep.modId().equals(now.loader()) && !DependencyChecker.satisfies(dep.versionRange(), launcher)) {
                        refuses = true;
                    }
                }
            }
            if (refuses) out.add(jar.fileName());
        }
        return out;
    }

    /**
     * On a version that is not the launcher's: writes what the guard parks when the game closes and
     * starts it. See {@link com.example.worldpack.loader.LoaderGuard}.
     */
    public static void armGuard(Path gameDir) {
        Path dir = com.example.worldpack.loader.PendingPlan.dir(gameDir);
        try {
            // Whatever switch wrote this has finished: it started this game.
            Files.deleteIfExists(dir.resolve(com.example.worldpack.loader.LoaderGuard.SWITCHING_FILE));
            String running = running();
            if (running == null || running.equals(launcher())) {
                Files.deleteIfExists(dir.resolve(com.example.worldpack.loader.LoaderGuard.GUARD_FILE));
                return;
            }
            List<String> park = refusingLauncher(ModFolderScanner.scan(gameDir));
            if (park.isEmpty()) return;
            var wanted = com.example.worldpack.loader.WantedJars.read(gameDir);
            String pack = wanted == null ? "" : wanted.profile();
            StringBuilder out = new StringBuilder("pack\t").append(pack).append('\n');
            for (String jar : park) out.append("park\t").append(jar).append('\n');
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(com.example.worldpack.loader.LoaderGuard.GUARD_FILE), out.toString(),
                    StandardCharsets.UTF_8);
            boolean started = LoadoutApplier.startGuard(gameDir);
            WorldPackMod.LOGGER.info("Running {} instead of the launcher's {}: {} jar(s) that refuse it {} "
                    + "when the game closes", running, launcher(), park.size(),
                    started ? "will be turned off" : "could NOT be guarded and stay on");
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not arm the loader-version guard: {}", e.toString());
        }
    }

    /**
     * The pack the guard turned mods off for, read and consumed: a launcher start then restarts
     * into it. Null when there is none, or when this game was not started by the launcher.
     */
    public static String takeResume(Path gameDir) {
        if (!launcherStarted()) return null;
        Path file = com.example.worldpack.loader.PendingPlan.dir(gameDir)
                .resolve(com.example.worldpack.loader.LoaderGuard.RESUME_FILE);
        try {
            if (!Files.isRegularFile(file)) return null;
            String pack = null;
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.startsWith("pack\t")) pack = line.substring(5).trim();
            }
            // Consumed first, so a restart that fails is never retried on every start.
            Files.delete(file);
            return pack == null || pack.isEmpty() ? null : pack;
        } catch (IOException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the version list

    private static Path listFile() {
        LoaderVersions.Loader loader = loader();
        Path host = server;
        Path folder = host != null ? com.example.worldpack.loader.ServerLoader.dir(host) : LoaderInstall.root();
        return folder.resolve((loader == null ? "loader" : loader.id()) + "-" + minecraft() + ".txt");
    }

    /** The loader's version list as last fetched, or empty. */
    public static List<String> cachedVersions() {
        try {
            Path file = listFile();
            if (!Files.isRegularFile(file)) return List.of();
            return Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(s -> !s.isBlank()).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Fetches the version list and keeps it on disk. Blocks on the network. */
    public static List<String> refreshVersions() {
        LoaderVersions.Loader loader = loader();
        if (loader == null) return List.of();
        List<String> list = LoaderVersions.list(loader, minecraft());
        if (list.isEmpty()) return cachedVersions();
        try {
            Files.createDirectories(listFile().getParent());
            Files.write(listFile(), list, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // Fetched again next time.
        }
        return list;
    }
}
