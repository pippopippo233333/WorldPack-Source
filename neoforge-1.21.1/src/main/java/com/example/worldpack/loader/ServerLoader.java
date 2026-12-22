package com.example.worldpack.loader;

import com.example.worldpack.core.ServerProperties;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Starts a server on another NeoForge or Forge version, by swapping one file.
 *
 * <p>A server's start command never changes and is not WorldPack's to change. What it names is: the
 * loader's installer writes {@code libraries/.../<version>/unix_args.txt}, which holds the whole
 * launch of that version, and the start command only says {@code @that/file}. So a pack on another
 * version needs that one file to hold the other version's launch - copied word for word from the
 * file the other version's own installer wrote, never put together here.
 *
 * <p>A wrong launch file is the one mistake a mod cannot undo, because nothing of it ever runs
 * again. So, before the file is replaced ({@link #arm}): every library it names must exist, and Java
 * itself must accept it ({@code --dry-run}, which does everything but start). And after: the agent
 * runs before the loader, on whichever version is starting, and counts. A server that did not come
 * up on the new version, or that its host started on its own version anyway, gets the old launch
 * file, mods and world back ({@link #beforeStart}).
 *
 * <p>Plain Java: this is in the agent jar.
 */
public final class ServerLoader {

    /** {@code config/worldpack/server-loader/}. */
    public static final String DIR = "server-loader";

    private static final String STATE = "state.txt";
    /** The launch file as the host had it, for going back to the host's version. */
    private static final String HOST = "host.txt";
    /** The launch file from before the switch under way. */
    private static final String BEFORE = "before.txt";
    private static final String WANTED_BEFORE = "wanted-before.txt";
    private static final String TRY = "try.txt";
    private static final String NOTE = "note.txt";
    /** What {@code AgentInstaller} last wrote to a launch file of its own; kept equal to it. */
    private static final String RECORD = "argfile-written.txt";
    /** {@code Rollback}'s snapshot. That class needs the game, so its file is read here directly. */
    private static final String ROLLBACK = "rollback.txt";

    private static final Pattern VERSION = Pattern.compile("--fml\\.(?:neoForgeVersion|forgeVersion)[\\s=]+(\\S+)");
    private static final Pattern LIBRARY = Pattern.compile("libraries/[^\\s:;,\"]+\\.jar");
    private static final long DRY_RUN_SECONDS = 30;
    private static final int SETTLED = -1;

    /**
     * @param target   the launch file that is swapped
     * @param host     the version the host's own launch file starts
     * @param now      the version it holds
     * @param before   the version it held before the switch under way
     * @param attempts starts of {@code now} so far that have not come up, or {@link #SETTLED}
     * @param pack     the pack the switch is for
     */
    public record State(Path target, String host, String now, String before, int attempts, String pack) {
        public boolean pending() {
            return this.attempts != SETTLED;
        }
    }

    /** What went wrong the last time, for the mod to say. {@code fixed}: the host decides the version. */
    public record Note(boolean fixed, String text) {
    }

    private ServerLoader() {
    }

    public static Path dir(Path gameDir) {
        return PendingPlan.dir(gameDir).resolve(DIR);
    }

    /** The version this JVM was started with, or null when its command does not say. */
    public static String running() {
        return versionIn(System.getProperty("sun.java.command", ""));
    }

    private static String versionIn(String text) {
        Matcher m = VERSION.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    /** The version the host starts, whatever a pack runs on: {@code running} when nothing was swapped. */
    public static String host(Path gameDir, String running) {
        State state = read(gameDir);
        return state == null ? running : state.host();
    }

    // ------------------------------------------------------------------ the launch file

    private static boolean windows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    /** The name the loader's installer gives its launch file on this system. */
    public static String argsName() {
        return windows() ? "win_args.txt" : "unix_args.txt";
    }

    /** The launch file the installer wrote for a version, found by the version it holds. */
    private static Path generated(Path gameDir, String version) {
        for (String vendor : new String[]{"net/neoforged/neoforge", "net/minecraftforge/forge"}) {
            Path base = gameDir.resolve("libraries").resolve(vendor);
            if (!Files.isDirectory(base)) continue;
            try (var folders = Files.list(base)) {
                for (Path folder : folders.toList()) {
                    String name = folder.getFileName().toString();
                    if (!name.equals(version) && !name.endsWith("-" + version)) continue;
                    Path file = folder.resolve(argsName());
                    if (Files.isRegularFile(file)) return file;
                }
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    /** The launch of a version as its installer wrote it, or null when that version is not here. */
    public static List<String> launch(Path gameDir, String version) {
        try {
            State state = read(gameDir);
            Path host = dir(gameDir).resolve(HOST);
            Path file = state != null && version.equals(state.host()) && Files.isRegularFile(host)
                    ? host : generated(gameDir, version);
            if (file == null) return null;
            List<String> lines = own(Files.readAllLines(file, StandardCharsets.UTF_8));
            return version.equals(versionIn(String.join("\n", lines))) ? lines : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** Whether a version is here with every library its launch names. */
    public static boolean installed(Path gameDir, String version) {
        List<String> lines = launch(gameDir, version);
        return lines != null && missing(gameDir, lines) == null;
    }

    private static String missing(Path gameDir, List<String> lines) {
        for (String line : lines) {
            Matcher m = LIBRARY.matcher(line.replace('\\', '/'));
            while (m.find()) if (!Files.isRegularFile(gameDir.resolve(m.group()))) return m.group();
        }
        return null;
    }

    /** Without blank lines and agent flags: what the loader itself wrote. */
    private static List<String> own(List<String> lines) {
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (!line.isBlank() && !line.trim().startsWith("-javaagent:")) out.add(line.trim());
        }
        return out;
    }

    /**
     * The launch file this server was started from, or null.
     *
     * <p>On Linux the process still knows its real command, {@code @files} and all. Windows does not
     * give it out, so there it is the one last swapped, or the one of the running version; a wrong
     * guess shows at the next start, as the host's version starting anyway.
     */
    private static Path target(Path gameDir, String running) {
        List<Path> candidates = new ArrayList<>();
        Path cmdline = Path.of("/proc/self/cmdline");
        if (Files.isReadable(cmdline)) {
            try {
                for (String arg : new String(Files.readAllBytes(cmdline), StandardCharsets.UTF_8).split("\0")) {
                    if (arg.startsWith("@") && arg.length() > 1) candidates.add(gameDir.resolve(arg.substring(1)));
                }
            } catch (IOException | RuntimeException e) {
                return null;
            }
        } else {
            State state = read(gameDir);
            if (state != null) candidates.add(state.target());
            Path own = generated(gameDir, running);
            if (own != null) candidates.add(own);
        }
        for (Path file : candidates) {
            try {
                if (!Files.isRegularFile(file)) continue;
                if (running.equals(versionIn(Files.readString(file, StandardCharsets.UTF_8)))) return file.toRealPath();
            } catch (IOException | RuntimeException e) {
                // Not one of ours to read, so not the one.
            }
        }
        return null;
    }

    /** Why this server cannot be started on another version, or null when it can. */
    public static String cannotChange(Path gameDir) {
        String running = running();
        if (running == null) {
            return "this server is started by a jar that picks the version itself, not from the loader's "
                    + argsName() + ".";
        }
        Note note = note(gameDir);
        if (note != null && note.fixed()) {
            return "its host starts its own version every time. If that has changed: /worldpack loader retry";
        }
        State state = read(gameDir);
        if (state != null && state.pending()) return null;
        Path target = target(gameDir, running);
        if (target == null) return "the file it was started from could not be found.";
        try {
            if (!target.startsWith(gameDir.toRealPath())) return "it is started from a file outside its folder, " + target + ".";
            if (!Files.isWritable(target) || !Files.isWritable(target.getParent())) return target + " cannot be written.";
            List<String> known = launch(gameDir, running);
            if (known != null && !known.equals(own(Files.readAllLines(target, StandardCharsets.UTF_8)))) {
                return "its launch file " + gameDir.toRealPath().relativize(target) + " has been changed by hand.";
            }
        } catch (IOException e) {
            return target + " could not be read.";
        }
        return null;
    }

    // ------------------------------------------------------------------ switching

    /**
     * Makes the next start use {@code version}. Nothing is changed unless everything is in order.
     *
     * @return null when it is done, otherwise why not
     */
    public static String arm(Path gameDir, String version, String pack) {
        cancel(gameDir);
        String running = running();
        String cannot = cannotChange(gameDir);
        if (cannot != null) return "This server's version cannot be changed: " + cannot;
        Path target = target(gameDir, running);
        List<String> launch = launch(gameDir, version);
        if (launch == null) return "Version " + version + " is not installed.";
        String missing = missing(gameDir, launch);
        if (missing != null) return "Version " + version + " is not complete: " + missing + " is missing.";
        Path dir = dir(gameDir);
        try {
            Files.createDirectories(dir);
            Path attempt = dir.resolve(TRY);
            Files.write(attempt, launch, StandardCharsets.UTF_8);
            String refused = dryRun(gameDir, attempt);
            Files.deleteIfExists(attempt);
            if (refused != null) return "Java does not accept the launch of version " + version + ": " + refused;

            State old = read(gameDir);
            String host = old == null ? running : old.host();
            Files.copy(target, dir.resolve(BEFORE), StandardCopyOption.REPLACE_EXISTING);
            if (old == null) Files.copy(target, dir.resolve(HOST), StandardCopyOption.REPLACE_EXISTING);
            Path wanted = PendingPlan.dir(gameDir).resolve(WantedJars.FILE);
            if (Files.isRegularFile(wanted)) Files.copy(wanted, dir.resolve(WANTED_BEFORE), StandardCopyOption.REPLACE_EXISTING);
            else Files.deleteIfExists(dir.resolve(WANTED_BEFORE));
            Files.deleteIfExists(dir.resolve(NOTE));

            // Our own flag, where it sits in this file, stays: without it nothing could undo this.
            List<String> body = new ArrayList<>();
            for (String line : Files.readAllLines(target, StandardCharsets.UTF_8)) {
                if (line.trim().startsWith("-javaagent:")) body.add(line.trim());
            }
            body.addAll(launch);
            write(gameDir, new State(target, host, version, running, 0, pack));
            replace(gameDir, target, String.join("\n", body) + "\n");
            return null;
        } catch (IOException | RuntimeException e) {
            cancel(gameDir);
            return "The launch file could not be replaced: " + e;
        }
    }

    /** Whether Java starts with this launch file, up to but not including the server itself. */
    private static String dryRun(Path gameDir, Path file) throws IOException {
        Path log = file.resolveSibling("try.log");
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx128m", "--dry-run", "@" + file.toAbsolutePath());
        withoutJavaOptions(builder);
        Process process = builder.directory(gameDir.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            if (!process.waitFor(DRY_RUN_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "no answer within " + DRY_RUN_SECONDS + " seconds";
            }
            if (process.exitValue() == 0) return null;
            String said = Files.readString(log, StandardCharsets.UTF_8).trim();
            return said.isEmpty() ? "exit code " + process.exitValue() : said.lines().findFirst().orElse("");
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            return "interrupted";
        } finally {
            Files.deleteIfExists(log);
        }
    }

    /** Some hosts add the agent through these, and it must not run inside a helper process. */
    public static void withoutJavaOptions(ProcessBuilder builder) {
        for (String name : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) {
            builder.environment().remove(name);
        }
    }

    /** Takes back an {@link #arm} no start has used yet. */
    public static void cancel(Path gameDir) {
        State state = read(gameDir);
        if (state == null || !state.pending()) return;
        try {
            restoreLaunch(gameDir, state);
            restoreWanted(gameDir, null);
            settle(gameDir, state, state.before());
        } catch (IOException e) {
            System.out.println("[WorldPack] could not take back the version change: " + e);
        }
    }

    /** The server is up: this version works with these mods. */
    public static void proved(Path gameDir) {
        State state = read(gameDir);
        // Only when it is this very start that was waited for: one already armed for the next start
        // has not proved anything.
        if (state == null || !state.pending() || state.attempts() < 1 || !state.now().equals(running())) return;
        settle(gameDir, state, state.now());
    }

    private static void settle(Path gameDir, State state, String now) {
        Path dir = dir(gameDir);
        try {
            Files.deleteIfExists(dir.resolve(BEFORE));
            Files.deleteIfExists(dir.resolve(WANTED_BEFORE));
            if (now.equals(state.host())) {
                Files.deleteIfExists(dir.resolve(STATE));
                Files.deleteIfExists(dir.resolve(HOST));
            } else {
                write(gameDir, new State(state.target(), state.host(), now, now, SETTLED, state.pack()));
            }
        } catch (IOException e) {
            System.out.println("[WorldPack] could not record the loader version: " + e);
        }
    }

    // ------------------------------------------------------------------ the agent's half

    /**
     * Called by the agent before anything else, on every start.
     *
     * @param say prints a line on the console
     * @return true when this start must stop: it is on a version that has just been given up
     */
    public static boolean beforeStart(Path gameDir, java.util.function.Consumer<String> say) throws IOException {
        State state = read(gameDir);
        if (state == null) return false;
        String running = running();
        boolean right = state.now().equals(running);
        if (!state.pending()) {
            if (right) return false;
            say.accept("this server now starts on version " + running + " instead of " + state.now()
                    + ", so its launch file was changed from outside. Leaving it as it is.");
            Files.deleteIfExists(dir(gameDir).resolve(STATE));
            Files.deleteIfExists(dir(gameDir).resolve(HOST));
            return false;
        }
        if (right && state.attempts() == 0) {
            write(gameDir, new State(state.target(), state.host(), state.now(), state.before(), 1, state.pack()));
            say.accept("starting on version " + state.now() + " for pack '" + state.pack() + "' (before: "
                    + state.before() + ").");
            return false;
        }

        String why = right
                ? "The server did not come up on version " + state.now() + " with pack '" + state.pack()
                        + "', so it is back on version " + state.before() + " with the pack from before."
                : "Pack '" + state.pack() + "' needs version " + state.now() + ", but this server's host started "
                        + "version " + running + " anyway. It is back on the pack from before.";
        say.accept(why);
        // The host may have put its own file back, which is then the one to keep.
        if (right || state.now().equals(versionIn(Files.readString(state.target(), StandardCharsets.UTF_8)))) {
            restoreLaunch(gameDir, state);
        }
        PendingPlan.delete(gameDir, PendingPlan.PLAN_FILE);
        restoreWanted(gameDir, restoreJars(gameDir, say));
        settle(gameDir, state, state.before());
        Files.writeString(dir(gameDir).resolve(NOTE), (right ? "failed" : "fixed") + "\n" + why + "\n", StandardCharsets.UTF_8);
        return !state.before().equals(running);
    }

    private static void restoreLaunch(Path gameDir, State state) throws IOException {
        Path before = dir(gameDir).resolve(BEFORE);
        if (Files.isRegularFile(before)) replace(gameDir, state.target(), Files.readString(before, StandardCharsets.UTF_8));
    }

    /** What the agent holds mods/ to, as it was: the copy, or else the jars of the snapshot. */
    private static void restoreWanted(Path gameDir, Map<String, Boolean> jars) throws IOException {
        Path copy = dir(gameDir).resolve(WANTED_BEFORE);
        Path wanted = PendingPlan.dir(gameDir).resolve(WantedJars.FILE);
        if (Files.isRegularFile(copy)) Files.copy(copy, wanted, StandardCopyOption.REPLACE_EXISTING);
        else if (jars == null || jars.isEmpty()) Files.deleteIfExists(wanted);
        else WantedJars.write(gameDir, "", jars);
    }

    /** Puts back the mods and the world of the snapshot every switch takes. */
    private static Map<String, Boolean> restoreJars(Path gameDir, java.util.function.Consumer<String> say) throws IOException {
        Map<String, Boolean> jars = new LinkedHashMap<>();
        Path file = PendingPlan.dir(gameDir).resolve(ROLLBACK);
        if (!Files.isRegularFile(file)) return jars;
        String level = "";
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab < 0) continue;
            String value = line.substring(tab + 1);
            switch (line.substring(0, tab)) {
                case "level" -> level = value;
                case "enable", "disable" -> {
                    if (!value.contains("/") && !value.contains("\\")) jars.put(value, line.startsWith("enable"));
                }
                default -> { }
            }
        }
        Path mods = gameDir.resolve("mods");
        for (Map.Entry<String, Boolean> jar : jars.entrySet()) {
            Path on = mods.resolve(jar.getKey());
            Path off = mods.resolve(jar.getKey() + PendingPlan.DISABLED_SUFFIX);
            Path from = jar.getValue() ? off : on;
            Path to = jar.getValue() ? on : off;
            if (!Files.isRegularFile(from) || Files.exists(to)) continue;
            try {
                Files.move(from, to);
            } catch (IOException e) {
                say.accept("could not rename " + from.getFileName() + ": " + e);
            }
        }
        if (!level.isBlank() && Files.isDirectory(gameDir.resolve(level))
                && Files.isRegularFile(gameDir.resolve(ServerProperties.FILE))) {
            ServerProperties.write(gameDir, ServerProperties.LEVEL_NAME, level);
        }
        Files.deleteIfExists(file);
        return jars;
    }

    // ------------------------------------------------------------------ files

    /** In one move, so there is never half a launch file. */
    private static void replace(Path gameDir, Path target, String body) throws IOException {
        Path record = PendingPlan.dir(gameDir).resolve(RECORD);
        boolean ours = Files.isRegularFile(record) && Files.isRegularFile(target)
                && plain(Files.readString(record, StandardCharsets.UTF_8)).equals(plain(Files.readString(target, StandardCharsets.UTF_8)));
        Path temp = target.resolveSibling(target.getFileName() + ".worldpack");
        Files.writeString(temp, body, StandardCharsets.UTF_8);
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        if (ours) Files.writeString(record, body, StandardCharsets.UTF_8);
    }

    private static String plain(String text) {
        return text.replace("\r\n", "\n").trim();
    }

    public static State read(Path gameDir) {
        Path file = dir(gameDir).resolve(STATE);
        if (!Files.isRegularFile(file)) return null;
        Map<String, String> values = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab > 0) values.put(line.substring(0, tab), line.substring(tab + 1));
            }
            for (String key : List.of("target", "host", "now", "before", "attempts")) if (!values.containsKey(key)) return null;
            return new State(gameDir.resolve(values.get("target")), values.get("host"), values.get("now"),
                    values.get("before"), Integer.parseInt(values.get("attempts").trim()), values.getOrDefault("pack", ""));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void write(Path gameDir, State state) throws IOException {
        Path file = dir(gameDir).resolve(STATE);
        Path temp = file.resolveSibling(STATE + ".tmp");
        // Relative, so a server folder that is moved or copied never points at the old one.
        Path real = gameDir.toRealPath();
        Path target = state.target().toRealPath();
        String name = (target.startsWith(real) ? real.relativize(target) : target).toString().replace(File.separatorChar, '/');
        Files.write(temp, List.of("target\t" + name, "host\t" + state.host(), "now\t" + state.now(),
                "before\t" + state.before(), "attempts\t" + state.attempts(), "pack\t" + state.pack()), StandardCharsets.UTF_8);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /** What the agent had to undo, until the next version change. */
    public static Note note(Path gameDir) {
        Path file = dir(gameDir).resolve(NOTE);
        if (!Files.isRegularFile(file)) return null;
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            return lines.size() < 2 ? null : new Note("fixed".equals(lines.get(0)), lines.get(1));
        } catch (IOException e) {
            return null;
        }
    }

    public static boolean forgetNote(Path gameDir) {
        try {
            return Files.deleteIfExists(dir(gameDir).resolve(NOTE));
        } catch (IOException e) {
            return false;
        }
    }
}
