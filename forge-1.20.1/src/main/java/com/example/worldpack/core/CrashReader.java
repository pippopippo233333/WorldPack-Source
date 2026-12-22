package com.example.worldpack.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads a crash report and says, in plain terms, which mod it points at and what would fix it.
 *
 * <p>Plain Java on purpose: it reads text and names mod ids, nothing more, so it can be tested
 * against real reports outside the game and a server could use it too. Four kinds of evidence,
 * strongest first:
 *
 * <ol>
 *   <li><b>Mod loading issues.</b> The loader's own section per failed mod - NeoForge's
 *       {@code -- Mod loading issue for: x --}, Forge's {@code -- MOD x --} - with a failure message
 *       such as "Mod x requires create 6.0.10 or above / Currently, create is not installed". That
 *       is a definite answer: a missing or wrong dependency, by name and version.</li>
 *   <li><b>An event phase that threw.</b> "Name (id) encountered an error during the common_setup
 *       event phase": the loader saying which mod it was running when it failed.</li>
 *   <li><b>Mixin failures.</b> "... from mod x failed": the mod whose mixin did not apply.</li>
 *   <li><b>The stack trace.</b> The first frame that belongs to a mod rather than to Minecraft, the
 *       loader or Java - by NeoForge's {@code TRANSFORMER/modid@version/} prefix, or by the jar name
 *       both loaders print after each frame. The weakest, so it is called a suspect, never the
 *       cause: the mod at the top of a trace is often only the one that noticed.</li>
 * </ol>
 */
public final class CrashReader {

    /** What a report says, as much of it as could be read. */
    public record Report(Path file, String time, String description, String exception,
                         List<Missing> missing, List<Suspect> suspects) {

        /** Whether anything specific was found, beyond the description. */
        public boolean understood() {
            return !this.missing.isEmpty() || !this.suspects.isEmpty();
        }
    }

    /**
     * A dependency the loader refused to start without.
     *
     * @param mod       the mod that needs it
     * @param needs     the mod id it needs
     * @param range     the versions it accepts, as the loader wrote them
     * @param installed the version present, or null when it is not installed at all
     */
    public record Missing(String mod, String needs, String range, String installed) {
    }

    /** How sure the reader is that a mod is involved. */
    public enum Certainty {
        /** The loader said so: an event phase or a mixin of this mod failed. */
        NAMED,
        /** It is where the stack trace first leaves Minecraft and the loader. */
        IN_TRACE
    }

    /** A mod the report points at, and why. */
    public record Suspect(String modId, String jar, Certainty certainty, String why) {
    }

    private static final Pattern NEO_ISSUE = Pattern.compile("^-- Mod loading issue for: (\\S+) --");
    private static final Pattern FORGE_ISSUE = Pattern.compile("^-- MOD (\\S+) --");
    private static final Pattern REQUIRES = Pattern.compile(
            "Mod (\\S+) requires (\\S+) (.+?)\\s*$");
    private static final Pattern CURRENTLY = Pattern.compile(
            "Currently, (\\S+) is (not installed|\\S+)");
    private static final Pattern PHASE = Pattern.compile(
            "\\((\\S+?)\\) (?:encountered an error during|has failed to load correctly)");
    private static final Pattern MIXIN = Pattern.compile("from mod (\\S+?)\\]? failed");
    private static final Pattern MODULE_FRAME = Pattern.compile(
            "^\\s*at TRANSFORMER/([a-z0-9_.\\-]+)@([^/]*)/");
    private static final Pattern JAR_FRAME = Pattern.compile("~\\[([^\\[\\]%!]+?\\.jar)(?:%23\\d+)?!?");

    /** Mod ids and jars that are the game and its loader, never a suspect. */
    private static final Set<String> PLATFORM_IDS = Set.of("minecraft", "neoforge", "forge", "fml",
            "java", "javafml", "lowcodefml", "mixin", "mixinextras");
    private static final List<String> PLATFORM_JARS = List.of("client-", "server-", "forge-", "neoforge-",
            "fmlcore", "fmlloader", "javafmllanguage", "lowcodelanguage", "mclanguage", "bus-",
            "eventbus", "modlauncher", "bootstraplauncher", "securejarhandler", "theseus", "mixin",
            "1.20.1-", "1.21.1-", "datafixerupper", "brigadier", "authlib", "netty", "guava",
            "jopt", "log4j", "slf4j", "loader-", "core-", "accesstransformers", "coremods");

    private CrashReader() {
    }

    /** The newest crash report in the instance, or null when there is none. */
    public static Path newest(Path gameDir) {
        Path dir = gameDir.resolve("crash-reports");
        if (!Files.isDirectory(dir)) return null;
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().startsWith("crash-")
                            && p.getFileName().toString().endsWith(".txt"))
                    .max((a, b) -> Long.compare(modified(a), modified(b)))
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /** Where the time of the last report already shown is kept. */
    public static final String SEEN_FILE = "crash-seen.txt";

    /** How old a report can be and still be shown when nothing has been shown before. */
    private static final long FIRST_RUN_WINDOW_MS = 24L * 60 * 60 * 1000;

    /**
     * The newest crash report this player has not been shown yet, or null.
     *
     * <p>Shown once: {@link #markSeen} records its time. With no record at all (the first launch
     * with this feature, or a fresh instance) only a report from the last day counts, so installing
     * WorldPack does not greet anybody with a crash from last spring.
     */
    public static Path unseen(Path gameDir) {
        Path newest = newest(gameDir);
        if (newest == null) return null;
        long time = modified(newest);
        Path seen = gameDir.resolve("config").resolve("worldpack").resolve(SEEN_FILE);
        try {
            if (Files.isRegularFile(seen)) {
                long last = Long.parseLong(Files.readString(seen, StandardCharsets.UTF_8).trim());
                return time > last ? newest : null;
            }
        } catch (IOException | NumberFormatException e) {
            // An unreadable record is treated as none.
        }
        return System.currentTimeMillis() - time < FIRST_RUN_WINDOW_MS ? newest : null;
    }

    /** A log the loader rotated away at startup: {@code 2026-12-21-3.log.gz}. */
    private static final Pattern ARCHIVED_LOG = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}-\\d+\\.log\\.gz$");
    /** The level and thread a log line starts with, both loaders' layouts. */
    private static final Pattern LOG_PREFIX = Pattern.compile("^\\[[^\\]]*\\] \\[[^\\]]*\\](?: \\[[^\\]]*\\])?: ");

    /**
     * The last run's log, when that run crashed while starting and left no crash report, or null.
     *
     * <p>Some crashes happen before Minecraft can write a report: a mixin that fails while the
     * loader is still transforming classes, a mod throwing in the launcher's own thread. The only
     * trace is the log, which the next start rotates into {@code logs/<date>-<n>.log.gz}. That run
     * counts as crashed when it never stopped normally ("Stopping!"), said nothing about a crash
     * report, and its last lines are a stack trace. A game closed from the task manager ends on an
     * ordinary line and is not mistaken for one.
     */
    public static Path crashedLog(Path gameDir) {
        Path dir = gameDir.resolve("logs");
        if (!Files.isDirectory(dir)) return null;
        Path newest;
        try (Stream<Path> files = Files.list(dir)) {
            newest = files.filter(p -> ARCHIVED_LOG.matcher(p.getFileName().toString()).matches())
                    .max((a, b) -> Long.compare(modified(a), modified(b))).orElse(null);
        } catch (IOException e) {
            return null;
        }
        if (newest == null) return null;
        List<String> lines = readLog(newest);
        return lines != null && endedInCrash(lines) ? newest : null;
    }

    /** {@link #crashedLog}, unless it has already been shown. */
    public static Path unseenLog(Path gameDir) {
        Path log = crashedLog(gameDir);
        if (log == null) return null;
        Path seen = gameDir.resolve("config").resolve("worldpack").resolve(SEEN_FILE);
        try {
            if (Files.isRegularFile(seen)) {
                long last = Long.parseLong(Files.readString(seen, StandardCharsets.UTF_8).trim());
                return modified(log) > last ? log : null;
            }
        } catch (IOException | NumberFormatException e) {
            // As above: no record.
        }
        return System.currentTimeMillis() - modified(log) < FIRST_RUN_WINDOW_MS ? log : null;
    }

    /** The last lines of an archived log; null when it cannot be read. */
    private static List<String> readLog(Path file) {
        java.util.ArrayDeque<String> tail = new java.util.ArrayDeque<>();
        boolean stopped = false;
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.util.zip.GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.contains("Stopping!") || line.contains("Crash report saved to")) stopped = true;
                tail.add(line);
                if (tail.size() > 3000) tail.poll();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        // A normal stop or a crash with its own report: nothing for the log to add.
        return stopped ? List.of() : new ArrayList<>(tail);
    }

    static boolean endedInCrash(List<String> lines) {
        int frames = 0;
        int checked = 0;
        for (int i = lines.size() - 1; i >= 0 && checked < 12; i--) {
            String t = lines.get(i).trim();
            if (t.isEmpty()) continue;
            checked++;
            if (t.startsWith("at ") || t.startsWith("... ") || t.startsWith("Caused by:")) {
                frames++;
            } else if (checked == 1) {
                return false;
            }
        }
        return frames >= 3;
    }

    /** Reads a crashed run's log as a report: its last exception, and the same mod checks. */
    public static Report readCrashedLog(Path file) {
        List<String> lines = readLog(file);
        if (lines == null || !endedInCrash(lines)) return null;
        // The final trace: walk back over frames to the exception line above them.
        int start = lines.size() - 1;
        while (start > 0) {
            String t = lines.get(start).trim();
            boolean frame = t.isEmpty() || t.startsWith("at ") || t.startsWith("... ")
                    || t.startsWith("Caused by:");
            if (!frame) break;
            start--;
        }
        String exception = LOG_PREFIX.matcher(lines.get(start)).replaceFirst("").trim();
        String time = "";
        // log4j prints the exception under the message that logged it, so the stamp may be above.
        for (int i = start; i >= Math.max(0, start - 3) && time.isEmpty(); i--) {
            Matcher stamp = Pattern.compile("^\\[([^\\]]*)\\]").matcher(lines.get(i));
            if (stamp.find()) time = stamp.group(1);
        }
        List<String> synthetic = new ArrayList<>();
        synthetic.add("Description: The game closed while starting and left no crash report");
        synthetic.add(exception);
        synthetic.addAll(lines.subList(start + 1, lines.size()));
        synthetic.add("");
        // The rest of the log, for the loader naming a mod or a mixin that failed.
        synthetic.addAll(lines.subList(Math.max(0, start - 400), start + 1));
        Report r = read(file, synthetic);
        return new Report(unpacked(file, lines), time, r.description(), exception, r.missing(), r.suspects());
    }

    /**
     * The log's last lines as a plain text file beside the crash reports, so "Open the report"
     * opens something readable rather than an archive. The name does not start with "crash-", so
     * {@link #newest} never takes it for a report of its own. Falls back to the archive.
     */
    private static Path unpacked(Path log, List<String> lines) {
        String name = log.getFileName().toString().replace(".log.gz", "");
        Path out = log.getParent().getParent().resolve("crash-reports").resolve("startup-" + name + ".txt");
        try {
            Files.createDirectories(out.getParent());
            Files.write(out, lines, StandardCharsets.UTF_8);
            return out;
        } catch (IOException e) {
            return log;
        }
    }

    /** Records that this report has been shown, so it is not shown again. */
    public static void markSeen(Path gameDir, Path report) {
        Path seen = gameDir.resolve("config").resolve("worldpack").resolve(SEEN_FILE);
        try {
            Files.createDirectories(seen.getParent());
            Files.writeString(seen, Long.toString(modified(report)), StandardCharsets.UTF_8);
        } catch (IOException e) {
            // Worst case it is shown once more next launch.
        }
    }

    /**
     * The mods a fix would have to turn off along with this one: every other jar the pack loads
     * that requires one of its ids. Turning off a library and leaving what needs it on would trade
     * one crash for another.
     */
    public static List<ModJar> needing(ModJar target, java.util.Collection<ModJar> loaded) {
        Set<String> ids = new java.util.HashSet<>(target.modIds());
        List<ModJar> out = new ArrayList<>();
        java.util.ArrayDeque<ModJar> todo = new java.util.ArrayDeque<>(List.of(target));
        Set<ModJar> seen = new java.util.HashSet<>(todo);
        while (!todo.isEmpty()) {
            todo.poll();
            for (ModJar jar : loaded) {
                if (seen.contains(jar)) continue;
                boolean needs = jar.mods().stream().anyMatch(m -> m.dependencies().stream().anyMatch(
                        d -> d.kind() == ModDependency.Kind.REQUIRED && ids.contains(d.modId())));
                if (!needs) continue;
                seen.add(jar);
                out.add(jar);
                ids.addAll(jar.modIds());
                todo.add(jar);
            }
        }
        return out;
    }

    public static long modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Reads one report; null when it cannot be read at all. */
    public static Report read(Path file) {
        List<String> lines;
        try {
            // A report can be tens of thousands of lines of system details; the answer is near the top.
            try (Stream<String> all = Files.lines(file, StandardCharsets.UTF_8)) {
                lines = all.limit(4000).toList();
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            return null;
        }
        return read(file, lines);
    }

    static Report read(Path file, List<String> lines) {
        String time = "";
        String description = "";
        String exception = "";
        List<Missing> missing = new ArrayList<>();
        Map<String, Suspect> suspects = new LinkedHashMap<>();

        String issueMod = null;
        String need = null;
        String range = null;
        boolean inTrace = false;
        boolean traceDone = false;

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String trimmed = line.trim();

            if (time.isEmpty() && trimmed.startsWith("Time: ")) time = trimmed.substring(6);
            if (description.isEmpty() && trimmed.startsWith("Description: ")) {
                description = trimmed.substring(13);
                // The exception is the next non-blank line.
                for (int j = i + 1; j < lines.size() && j < i + 4; j++) {
                    if (!lines.get(j).isBlank()) {
                        exception = lines.get(j).trim();
                        inTrace = true;
                        i = j;
                        break;
                    }
                }
                continue;
            }

            // 1. The loader's own sections, one per failed mod.
            Matcher issue = NEO_ISSUE.matcher(trimmed);
            boolean opened = issue.find();
            if (!opened) {
                issue = FORGE_ISSUE.matcher(trimmed);
                opened = issue.find();
            }
            if (opened) {
                issueMod = issue.group(1);
                need = null;
                range = null;
                inTrace = false;
                traceDone = true;
                continue;
            }
            if (issueMod != null) {
                Matcher req = REQUIRES.matcher(trimmed);
                if (req.find()) {
                    need = req.group(2);
                    range = req.group(3);
                    // Forge puts "Currently, x is ..." on the same line or the next; read both.
                    Matcher cur = CURRENTLY.matcher(trimmed);
                    if (cur.find()) {
                        addMissing(missing, issueMod, need, range, cur.group(2));
                        need = null;
                    }
                    continue;
                }
                Matcher cur = CURRENTLY.matcher(trimmed);
                if (cur.find() && need != null) {
                    addMissing(missing, issueMod, need, range, cur.group(2));
                    need = null;
                    continue;
                }
                if (trimmed.startsWith("Failure message:") && !PLATFORM_IDS.contains(issueMod)) {
                    // Not a dependency: the mod itself failed, and the loader says so by name.
                    suspects.putIfAbsent(issueMod.toLowerCase(Locale.ROOT), new Suspect(
                            issueMod.toLowerCase(Locale.ROOT), null, Certainty.NAMED,
                            trimmed.substring("Failure message:".length()).trim()));
                }
                if (trimmed.startsWith("-- ")) issueMod = null;
            }

            // 2 and 3: the loader naming a mod, anywhere in the report.
            Matcher phase = PHASE.matcher(line);
            if (phase.find()) {
                String id = phase.group(1).toLowerCase(Locale.ROOT);
                if (!PLATFORM_IDS.contains(id)) {
                    suspects.putIfAbsent(id, new Suspect(id, null, Certainty.NAMED,
                            line.replaceAll("§.", "").trim()));
                }
            }
            Matcher mixin = MIXIN.matcher(line);
            if (mixin.find()) {
                String id = mixin.group(1).toLowerCase(Locale.ROOT);
                if (!PLATFORM_IDS.contains(id)) {
                    suspects.putIfAbsent(id, new Suspect(id, null, Certainty.NAMED,
                            "A mixin from " + id + " failed to apply."));
                }
            }

            // 4. The first mod frame of the main stack trace.
            if (inTrace && !traceDone) {
                if (trimmed.isEmpty() || trimmed.startsWith("A detailed walkthrough")) {
                    traceDone = true;
                    continue;
                }
                Suspect frame = frame(line);
                if (frame != null) {
                    suspects.putIfAbsent(frame.modId(), frame);
                    traceDone = true;
                }
            }
        }

        // The trace suspect is weaker than one the loader named: list those first.
        List<Suspect> ordered = new ArrayList<>();
        suspects.values().stream().filter(s -> s.certainty() == Certainty.NAMED).forEach(ordered::add);
        suspects.values().stream().filter(s -> s.certainty() != Certainty.NAMED).forEach(ordered::add);
        return new Report(file, time, description, exception, List.copyOf(missing), List.copyOf(ordered));
    }

    /**
     * The same report with jar names turned into the mod ids those jars declare, and a suspect the
     * loader already named dropped from the trace list. Forge 1.20.1 prints no module name in a
     * stack frame, only the jar, so this is how a Forge trace gets a mod id at all.
     */
    public static Report withIds(Report report, List<ModJar> jars) {
        Map<String, String> byFile = new java.util.HashMap<>();
        for (ModJar jar : jars) {
            if (!jar.modIds().isEmpty()) byFile.put(jar.enabledFileName().toLowerCase(Locale.ROOT), jar.modIds().get(0));
        }
        Map<String, Suspect> out = new LinkedHashMap<>();
        for (Suspect s : report.suspects()) {
            String id = s.modId();
            if (s.jar() != null && id.equalsIgnoreCase(s.jar())) {
                String known = byFile.get(s.jar().toLowerCase(Locale.ROOT));
                if (known != null) id = known.toLowerCase(Locale.ROOT);
            }
            out.putIfAbsent(id, new Suspect(id, s.jar(), s.certainty(), s.why()));
        }
        return new Report(report.file(), report.time(), report.description(), report.exception(),
                report.missing(), List.copyOf(out.values()));
    }

    private static void addMissing(List<Missing> out, String mod, String need, String range, String current) {
        String installed = "not installed".equals(current) ? null : current;
        Missing m = new Missing(mod, need, range.replaceAll("[,.]+$", "").trim(), installed);
        // The loaders repeat a section once per problem and sometimes twice over; once is enough.
        if (!out.contains(m)) out.add(m);
    }

    /** A stack frame's mod, by NeoForge's module prefix or by its jar; null for the platform. */
    static Suspect frame(String line) {
        if (!line.trim().startsWith("at ")) return null;
        Matcher module = MODULE_FRAME.matcher(line);
        String id = null;
        if (module.find()) {
            id = module.group(1).toLowerCase(Locale.ROOT);
            if (PLATFORM_IDS.contains(id)) return null;
        }
        Matcher jar = JAR_FRAME.matcher(line);
        String jarName = jar.find() ? jar.group(1) : null;
        if (jarName != null && platformJar(jarName)) jarName = id == null ? null : jarName;
        if (id == null && jarName == null) return null;
        String method = line.trim().substring(3);
        int cut = method.indexOf(" ~[");
        if (cut > 0) method = method.substring(0, cut);
        int slash = method.lastIndexOf('/');
        if (slash >= 0) method = method.substring(slash + 1);
        return new Suspect(id != null ? id : jarName, jarName, Certainty.IN_TRACE,
                "The crash happened in " + method + ".");
    }

    private static boolean platformJar(String jar) {
        String name = jar.toLowerCase(Locale.ROOT);
        for (String p : PLATFORM_JARS) if (name.startsWith(p)) return true;
        return false;
    }
}
