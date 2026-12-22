package com.example.worldpack.loader;

import com.example.worldpack.core.ServerProperties;
import com.example.worldpack.core.TomlDocument;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The hand-off between the running game and the process that carries out the switch.
 *
 * <p>Enabling and disabling a mod means renaming its jar between {@code x.jar} and
 * {@code x.jar.disabled}, and that cannot be done while the game is running: Forge holds
 * the jar open for the life of the JVM, so on Windows the rename fails outright. So the
 * game only ever <em>writes a plan</em>, and {@link PlanRunner} executes it once the game
 * has exited, when nothing holds the jars open any more.
 *
 * <p>This class is deliberately plain Java — no Minecraft, no Forge, no Gson. {@link PlanRunner}
 * runs it on a bare classpath after the game is gone, hence the line-based text format
 * instead of JSON.
 *
 * <p>Format ({@code config/worldpack/pending-plan.txt}), one record per line,
 * key and value separated by a tab:
 * <pre>
 * profile&#9;Performance
 * world&#9;New World
 * level&#9;pack2-world
 * disable&#9;create-1.20.1-0.5.1.jar
 * enable&#9;embeddium-0.3.18.jar
 * config&#9;embeddium-mixins.properties
 * unconfig&#9;recruits-client.toml
 * </pre>
 *
 * <p>Config files ride along with the jar renames for the same reason the renames exist at all:
 * everything in {@code config/} is read during startup — {@code -client.toml} and
 * {@code -common.toml} at mod loading, {@code *-mixins.properties} earlier still, at mixin weaving —
 * so a config can only change while the game is not running. Doing it here means a pack switch
 * costs exactly one relaunch whether it changes mods, configs or both.
 */
public final class PendingPlan {
    public static final String DIR = "config/worldpack";
    public static final String PLAN_FILE = "pending-plan.txt";
    /**
     * Which pack's files are on disk now, and what that pack's copies looked like when they went
     * there. See {@link #recordApplied}.
     */
    public static final String APPLIED_CONFIGS_FILE = "applied-configs.txt";
    /** Written by the locator once a plan has been carried out; read by the mod at startup. */
    public static final String APPLIED_FILE = "applied.txt";
    public static final String DISABLED_SUFFIX = ".disabled";

    /** Where the untouched originals live, so {@code config/} is always rebuildable. */
    public static final String BASE_DIR = DIR + "/base";
    /** A pack's own copies: {@code config/worldpack/packconfigs/<pack>/}. */
    public static final String PACK_CONFIG_DIR = DIR + "/packconfigs";

    /** Jar file name (with {@code .jar}) -> should it be enabled. */
    public final Map<String, Boolean> actions = new LinkedHashMap<>();
    /**
     * Config file name -> take the pack's copy ({@code true}) or put the original back
     * ({@code false}). Names are relative to the instance folder and include their root.
     */
    public final Map<String, Boolean> configs = new LinkedHashMap<>();
    public String profile = "";
    public String world = "";
    /**
     * The world folder a <b>server</b> should boot into: written straight into
     * {@code server.properties} as {@code level-name}. Blank on a client, which has no such file and
     * uses {@link #world} to decide what to open instead.
     *
     * <p>It rides in the plan rather than being written when the switch is ordered because of who
     * writes that file last. A dedicated server saves {@code server.properties} on the way down, so
     * anything the running game wrote there is liable to be overwritten by its own shutdown. The
     * plan is carried out by the agent in the <em>next</em> JVM, after the old server is gone and
     * before the new one has read anything - the one moment when the file is nobody else's.
     */
    public String level = "";
    /**
     * A server to reconnect to once the game is back, or empty.
     *
     * <p>The multiplayer twin of {@link #world}. A fix for a server ends the same way a pack switch
     * does - jars renamed, game restarted - and it used to end with the player back at the main
     * menu having to find the server again, which is the one step in the whole sequence that the
     * mod knew the answer to and did not act on.
     *
     * <p>An address and nothing else: no credential, no mod list, no instruction. Travelling in the
     * plan is what makes it survive, since the plan is the only thing that crosses the restart.
     */
    public String server = "";
    /**
     * The pack's own server.properties settings, written with {@code level-name} before the server
     * reads the file. Empty on a client. See {@link ServerProperties#PACK_KEYS}.
     */
    public final Map<String, String> properties = new LinkedHashMap<>();

    public boolean isEmpty() {
        return actions.isEmpty() && configs.isEmpty() && level.isBlank() && properties.isEmpty();
    }

    // ---------------------------------------------------------------- io

    public static Path dir(Path gameDir) {
        return gameDir.resolve(DIR);
    }

    public void write(Path gameDir) throws IOException {
        Path d = dir(gameDir);
        Files.createDirectories(d);
        List<String> lines = new ArrayList<>();
        lines.add("# WorldPack pending plan - applied automatically on the next launch.");
        lines.add("profile\t" + profile);
        lines.add("world\t" + world);
        if (!level.isBlank()) lines.add("level\t" + level);
        if (!server.isBlank()) lines.add("server\t" + server);
        properties.forEach((k, v) -> lines.add("property\t" + k + "=" + v));
        actions.forEach((jar, enable) -> lines.add((enable ? "enable\t" : "disable\t") + jar));
        // Configs travel with the plan or not at all: the helper reads this file back in a
        // fresh JVM, so anything left out of it simply never happens.
        configs.forEach((name, take) -> lines.add((take ? "config\t" : "unconfig\t") + name));
        Files.write(d.resolve(PLAN_FILE), lines, StandardCharsets.UTF_8);
    }

    /** @return the plan, or {@code null} when there is nothing pending. */
    public static PendingPlan read(Path gameDir) {
        Path f = dir(gameDir).resolve(PLAN_FILE);
        if (!Files.isRegularFile(f)) return null;
        PendingPlan plan = new PendingPlan();
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                String key = line.substring(0, tab);
                String value = line.substring(tab + 1);
                switch (key) {
                    case "profile" -> plan.profile = value;
                    case "world" -> plan.world = value;
                    case "level" -> plan.level = value;
                    case "server" -> plan.server = value;
                    case "property" -> {
                        int eq = value.indexOf('=');
                        if (eq > 0) plan.properties.put(value.substring(0, eq), value.substring(eq + 1));
                    }
                    case "enable" -> plan.actions.put(value, Boolean.TRUE);
                    case "disable" -> plan.actions.put(value, Boolean.FALSE);
                    case "config" -> plan.configs.put(value, Boolean.TRUE);
                    case "unconfig" -> plan.configs.put(value, Boolean.FALSE);
                    default -> { /* forward compatible: ignore unknown keys */ }
                }
            }
        } catch (IOException e) {
            return null;
        }
        return plan;
    }

    public static void delete(Path gameDir, String fileName) {
        try {
            Files.deleteIfExists(dir(gameDir).resolve(fileName));
        } catch (IOException ignored) {
        }
    }

    /**
     * Carries out every rename in this plan.
     *
     * @return the file names that could NOT be renamed, so the caller can report them
     *         instead of silently booting the wrong set of mods.
     */
    public List<String> execute(Path gameDir) {
        List<String> failures = new ArrayList<>();
        failures.addAll(executeRenames(gameDir));
        failures.addAll(executeConfigs(gameDir));
        failures.addAll(executeLevel(gameDir));
        failures.addAll(ServerProperties.applyAll(gameDir, properties));
        return failures;
    }

    /**
     * Points a server at this pack's world, if the plan named one.
     *
     * <p>A server serves exactly one world, chosen by {@code level-name} before startup, so on that
     * side "switch to this pack" and "load that pack's world" are the same restart. Nothing is
     * created here: if the folder is missing the server would silently generate a brand new empty
     * world under that name, which looks exactly like the old one having been deleted. Saying so and
     * leaving the file alone is the only honest option.
     */
    private List<String> executeLevel(Path gameDir) {
        if (level.isBlank()) return List.of();
        if (!Files.isRegularFile(gameDir.resolve(ServerProperties.FILE))) {
            // No server.properties means this is not a dedicated server, so there is nothing to
            // point anywhere. Not a failure - a client plan simply never sets this.
            return List.of();
        }
        if (!Files.isDirectory(gameDir.resolve(level))) {
            return List.of("world '" + level + "' (the folder is gone; level-name left alone so the "
                    + "server does not generate an empty world over it)");
        }
        String problem = ServerProperties.write(gameDir, ServerProperties.LEVEL_NAME, level);
        return problem == null ? List.of() : List.of("level-name (" + problem + ")");
    }

    private List<String> executeRenames(Path gameDir) {
        Path modsDir = gameDir.resolve("mods");
        List<String> failures = new ArrayList<>();
        for (Map.Entry<String, Boolean> e : actions.entrySet()) {
            String jar = e.getKey();
            boolean enable = e.getValue();
            Path on = modsDir.resolve(jar);
            Path off = modsDir.resolve(jar + DISABLED_SUFFIX);
            Path from = enable ? off : on;
            Path to = enable ? on : off;
            if (Files.isRegularFile(to) && !Files.isRegularFile(from)) continue; // already in the wanted state
            if (!Files.isRegularFile(from)) {
                failures.add(jar + " (file is gone)");
                continue;
            }
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                failures.add(jar + " (" + ex.getClass().getSimpleName() + ")");
            }
        }
        return failures;
    }

    /**
     * Swaps config files in, keeping a pristine original of everything it touches.
     *
     * <p>A managed folder is treated as <b>derived</b>: the first time a file is managed its original
     * is copied to {@code config/worldpack/base/}, and switching away restores from there. Without
     * that copy, adopting a file into a pack would destroy the global version with no way back.
     *
     * <p>Whole files are copied, never merged. The folder holds {@code .toml}, {@code .json},
     * {@code .properties}, {@code .txt} and plain directories; understanding all of those formats is
     * a losing game, while copying bytes works for every one of them.
     */
    private List<String> executeConfigs(Path gameDir) {
        List<String> failures = new ArrayList<>();
        Path baseDir = gameDir.resolve(BASE_DIR);
        Path packDir = gameDir.resolve(PACK_CONFIG_DIR).resolve(sanitise(profile));

        for (Map.Entry<String, Boolean> e : configs.entrySet()) {
            String name = e.getKey();
            // Names carry their root - config/, scripts/, kubejs/ - so they resolve from the
            // instance folder rather than from any one of them.
            Path live = gameDir.resolve(name);
            Path base = baseDir.resolve(name);
            Path packCopy = packDir.resolve(name);
            try {
                // Preserve the original exactly once, before it is first overwritten.
                if (Files.exists(live) && !Files.exists(base)) {
                    Files.createDirectories(base.getParent());
                    copy(live, base);
                }
                if (!e.getValue() && !Files.exists(base)) {
                    // Handing a file back when there is no original to hand back to means it was
                    // never global: some pack introduced it. Leaving it in place was the bug that
                    // let one pack's scripts, datapacks and menu go on working under every other
                    // pack. It is preserved above before being taken away, so a pack that does want
                    // it can still get it back.
                    removeQuietly(live, failures, name);
                    continue;
                }
                Path from = e.getValue() ? packCopy : base;
                if (!Files.exists(from)) {
                    // A pack copy that has gone missing is worth saying; the other direction is
                    // handled above.
                    if (e.getValue()) failures.add(name + " (pack copy is missing)");
                    continue;
                }
                if (isToml(name) && Files.isRegularFile(live) && Files.isRegularFile(base)) {
                    failures.addAll(merge(name, live, base, e.getValue() ? packCopy : null));
                } else {
                    Files.createDirectories(live.getParent());
                    copy(from, live);
                }
            } catch (IOException ex) {
                failures.add(name + " (" + ex.getClass().getSimpleName() + ")");
            }
        }
        recordApplied(gameDir, packDir);
        return failures;
    }

    /**
     * Writes down whose files these are, so nothing has to work it out by comparison later.
     *
     * <p>Comparing the live files against a pack's copies cannot answer the question. Mods rewrite
     * their own configs at startup: they reorder keys to match the spec, drop comments, and overrule
     * a value they consider invalid. On a real modpack that is not a rare edge - out of 1266 files
     * from one pack, four differed the moment the game finished loading, none of them because
     * anything was wrong. A comparison therefore reports "needs a restart" for ever, on a pack that
     * is already loaded, and restarting cannot fix it because the next launch rewrites them again.
     *
     * <p>So the fact is recorded when it is known rather than reconstructed when it is needed. The
     * fingerprint alongside the name covers the other half: if the pack's own copies change
     * afterwards - edited in game, or a file adopted or released - the record no longer describes
     * the disk, and a restart genuinely is owed.
     */
    private void recordApplied(Path gameDir, Path packDir) {
        try {
            Path file = dir(gameDir).resolve(APPLIED_CONFIGS_FILE);
            Files.createDirectories(file.getParent());
            Files.writeString(file, profile + System.lineSeparator() + fingerprint(packDir),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            // Only costs an unnecessary "needs a restart"; not worth failing a switch over.
        }
    }

    /**
     * A cheap summary of a pack's stored files: how many, how large, and how recently touched.
     *
     * <p>File attributes only, never contents. This runs whenever the pack list is rebuilt, and
     * reading a thousand config files to answer a question about a caption is what made that screen
     * unusable in the first place.
     */
    public static String fingerprint(Path packDir) {
        if (!Files.isDirectory(packDir)) return "0/0/0";
        long count = 0;
        long bytes = 0;
        long newest = 0;
        try (java.util.stream.Stream<Path> stream = Files.walk(packDir)) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                count++;
                bytes += Files.size(file);
                newest = Math.max(newest, Files.getLastModifiedTime(file).toMillis());
            }
        } catch (IOException e) {
            return "unreadable";
        }
        return count + "/" + bytes + "/" + newest;
    }

    /** Deletes a file, or a folder and its contents, reporting rather than throwing. */
    private static void removeQuietly(Path target, List<String> failures, String name) {
        try {
            if (Files.isDirectory(target)) {
                try (java.util.stream.Stream<Path> stream = Files.walk(target)) {
                    for (Path p : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            } else {
                Files.deleteIfExists(target);
            }
        } catch (IOException e) {
            failures.add(name + " (could not be removed)");
        }
    }

    public static boolean isToml(String name) {
        return name.toLowerCase(java.util.Locale.ROOT).endsWith(".toml");
    }

    /**
     * Rewrites the live config in place, value by value, instead of overwriting it wholesale.
     *
     * <p>Two steps, and both matter. Every setting is first put back to what {@code base} says,
     * which clears whatever the <em>previous</em> pack had set — without that, a pack switch would
     * inherit stray values from the pack before it. Then, if this pack owns the file, only the
     * settings it actually changed relative to base are applied on top.
     *
     * <p>The point of doing it this way is mod updates. A whole-file copy freezes the config as it
     * looked the day it was adopted, so an update that adds a setting has it silently reverted to
     * the old file's idea of the world. Replaying values instead leaves anything the pack never
     * mentioned exactly as the new version shipped it.
     */
    private static List<String> merge(String name, Path live, Path base, Path packCopy)
            throws IOException {
        TomlDocument liveDoc = TomlDocument.read(live);
        TomlDocument baseDoc = TomlDocument.read(base);

        Map<String, String> overrides = packCopy != null && Files.isRegularFile(packCopy)
                ? TomlDocument.difference(TomlDocument.read(packCopy), baseDoc)
                : Map.of();

        Map<String, String> target = new LinkedHashMap<>(baseDoc.values());
        target.putAll(overrides);

        List<String> gone = liveDoc.applyAll(target);
        liveDoc.write(live);

        // Only settings the pack deliberately pinned are worth reporting. A setting that merely
        // existed when the file was first copied and has since been dropped is the mod evolving,
        // not a choice going unhonoured, and naming it on every switch would be noise for ever.
        gone.retainAll(overrides.keySet());
        return gone.isEmpty()
                ? List.of()
                : List.of(name + " (this pack sets " + String.join(", ", gone)
                          + ", which the mod no longer has)");
    }

    /** Copies a file, or a directory whole. */
    private static void copy(Path from, Path to) throws IOException {
        if (Files.isDirectory(from)) {
            try (var stream = Files.walk(from)) {
                for (Path p : stream.toList()) {
                    Path target = to.resolve(from.relativize(p).toString());
                    if (Files.isDirectory(p)) {
                        Files.createDirectories(target);
                    } else {
                        Files.createDirectories(target.getParent());
                        Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } else {
            Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Pack names become folder names. Duplicated from {@code Storage} on purpose: this half of the
     * mod runs in a JVM where nothing else of ours exists.
     */
    public static String sanitise(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (char c : name.toCharArray()) {
            sb.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == ' ' ? c : '_');
        }
        String out = sb.toString().trim();
        return out.isEmpty() ? "pack" : out;
    }

    /** Records what actually got loaded, for the mod to read once the game is up. */
    public void writeApplied(Path gameDir, List<String> failures) {
        try {
            Path d = dir(gameDir);
            Files.createDirectories(d);
            List<String> lines = new ArrayList<>();
            lines.add("profile\t" + profile);
            lines.add("world\t" + world);
            if (!server.isBlank()) lines.add("server\t" + server);
            for (String f : failures) lines.add("failed\t" + f);
            Files.write(d.resolve(APPLIED_FILE), lines, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    private PendingPlan() {
    }

    public static PendingPlan create(String profile, String world) {
        PendingPlan p = new PendingPlan();
        p.profile = profile;
        p.world = world;
        return p;
    }

    /** The server form: the pack, and the world folder to boot into. */
    public static PendingPlan create(String profile, String world, String level) {
        PendingPlan p = create(profile, world);
        p.level = level == null ? "" : level;
        return p;
    }
}
