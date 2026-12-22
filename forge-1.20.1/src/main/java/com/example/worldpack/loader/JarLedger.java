package com.example.worldpack.loader;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Which jars WorldPack has already seen, so a jar that appears on its own can be caught.
 *
 * <h2>The hole this closes</h2>
 *
 * <p>Stop a server, drop a jar into {@code mods/}, start it again. Nothing WorldPack does is
 * involved: there is no pending plan, so the agent has nothing to apply, and the loader simply loads
 * whatever is enabled. If that jar is client-only the server dies at boot, and the crash names a mod
 * nobody deliberately installed on a server.
 *
 * <p>The only moment that can be fixed is <b>before the loader scans {@code mods/}</b>, which on a
 * server means the agent and nothing else. So the agent needs to answer "is this jar new?" — and it
 * has to answer it on a bare classpath, with no Gson, no NightConfig and no Minecraft.
 *
 * <h2>Which is why the mod does the thinking and this file does the remembering</h2>
 *
 * <p>The mod has the real scanner and the real profile reader, so <b>it</b> writes the ledger: every
 * jar it has seen, and every mod id either present on disk or named by a pack. The agent only has to
 * list a directory and compare strings, which is exactly the amount of cleverness that belongs in a
 * premain.
 *
 * <h2>The three rules that keep this from being a disaster</h2>
 *
 * <ul>
 *   <li><b>No ledger means do nothing.</b> The first ever start has no file, and every jar present
 *       is therefore "new". Parking them would disable the entire modpack on the first launch after
 *       installing WorldPack. So a missing ledger parks nothing and the mod writes the baseline.</li>
 *   <li><b>A jar with no {@code mods.toml} is never parked.</b> Those are libraries and language
 *       providers — they declare no ids, so an id-based rule would park every one of them, and
 *       losing the Kotlin language provider is how a modpack stops booting for reasons nobody can
 *       trace.</li>
 *   <li><b>A known mod id keeps a new file name.</b> Updating {@code create-0.5.1.jar} to
 *       {@code create-0.5.2.jar} is a new file name and the same mod; parking it would mean WorldPack
 *       breaks every mod update. The ids are what carry identity here, exactly as they do in a
 *       pack.</li>
 * </ul>
 */
public final class JarLedger {

    public static final String FILE = "known-jars.txt";
    /** What the agent parked last start, for the mod to report once it is running. */
    public static final String PARKED_FILE = "parked-new.txt";
    /**
     * The same list, deleted by the mod once it has booted. Its presence at the next start means
     * the last start parked jars and then never got as far as running WorldPack.
     */
    private static final String PENDING_FILE = "parked-unproven.txt";
    /**
     * Jars this class parked once, watched the server fail to come up, and has given up on.
     *
     * <p>Written by the agent and read by the mod, which is the only half that can say so to
     * anybody. See {@link #unparkIfLastStartNeverCameUp}.
     */
    public static final String KEPT_FILE = "kept-after-failure.txt";

    private static final String FORMAT = "1";
    private static final String DISABLED = ".disabled";

    /** Read out of the ledger so the agent can honour the setting without reading JSON. */
    public record Ledger(boolean park, Set<String> fileNames, Set<String> modIds) {

        public boolean knows(String fileName) {
            return fileNames.contains(fileName.toLowerCase(Locale.ROOT));
        }
    }

    private JarLedger() {
    }

    private static Path file(Path gameDir, String name) {
        return gameDir.resolve("config").resolve("worldpack").resolve(name);
    }

    // ------------------------------------------------------------------- read

    /** @return the ledger, or null when there is none — which means "do nothing". */
    public static Ledger read(Path gameDir) {
        Path path = file(gameDir, FILE);
        if (!Files.isRegularFile(path)) return null;
        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !FORMAT.equals(lines.get(0).trim())) return null;

            boolean park = true;
            Set<String> names = new LinkedHashSet<>();
            Set<String> ids = new LinkedHashSet<>();
            for (int i = 1; i < lines.size(); i++) {
                String line = lines.get(i);
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                String value = line.substring(tab + 1).trim();
                switch (line.substring(0, tab)) {
                    case "park" -> park = "1".equals(value);
                    case "J" -> names.add(value.toLowerCase(Locale.ROOT));
                    case "I" -> ids.add(value.toLowerCase(Locale.ROOT));
                    default -> {
                        // Forward compatible: a key written by a newer WorldPack is ignored, never
                        // fatal. The agent must never fail over a file it half-understands.
                    }
                }
            }
            return new Ledger(park, names, ids);
        } catch (Exception e) {
            // Unreadable is treated exactly like absent: park nothing.
            return null;
        }
    }

    // ------------------------------------------------------------------ write

    /**
     * Records what is known now. Called by the mod, which has the real scanner.
     *
     * @param park whether the operator wants new jars parked at all
     */
    public static void write(Path gameDir, boolean park, List<String> fileNames,
                             List<String> modIds) {
        Path path = file(gameDir, FILE);
        Path temp = path.resolveSibling(FILE + ".tmp");
        try {
            Files.createDirectories(path.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                w.write(FORMAT);
                w.newLine();
                w.write("park\t" + (park ? "1" : "0"));
                w.newLine();
                for (String name : new TreeSet<>(fileNames)) {
                    w.write("J\t" + name);
                    w.newLine();
                }
                for (String id : new TreeSet<>(modIds)) {
                    w.write("I\t" + id);
                    w.newLine();
                }
            }
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // A ledger that cannot be written means new jars are not caught next start. That is the
            // old behaviour, not a new failure, so it is not worth stopping anything over.
        }
    }

    /**
     * Adds mod ids to the ledger without waiting for the next start.
     *
     * <p>The ledger is otherwise written once per start, at the end of {@code boot}, which leaves a
     * window the length of a session: enable a mod in a pack now and the agent will not know about
     * it until after the restart in which it would have parked it.
     *
     * <p>That window is where {@code "it keeps disabling it"} lives. A jar dropped into
     * {@code mods/} during a session and then named by a pack is, by every rule this class states,
     * a jar WorldPack knows about - it is only the file on disk that has not caught up. So the file
     * is caught up at the moment the pack is saved rather than a restart later.
     *
     * <p>Ids only, never file names. "This pack wants geckolib" survives the mod being updated to a
     * new file name; "this pack wants geckolib-4.7.1.jar" does not, and writing the name here would
     * quietly turn a pack into a claim about a version.
     *
     * <p>No ledger means no ledger. A missing one already parks nothing, and inventing one here
     * would make the very first save after installing WorldPack the moment the whole modpack starts
     * looking like an intruder.
     */
    public static void rememberIds(Path gameDir, java.util.Collection<String> ids) {
        Ledger ledger = read(gameDir);
        if (ledger == null) return;
        Set<String> merged = new LinkedHashSet<>(ledger.modIds());
        boolean changed = false;
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                changed |= merged.add(id.toLowerCase(Locale.ROOT));
            }
        }
        if (!changed) return;
        write(gameDir, ledger.park(), new ArrayList<>(ledger.fileNames()), new ArrayList<>(merged));
    }

    // ------------------------------------------------------------------- park

    /**
     * Disables every enabled jar in {@code mods/} that WorldPack has never seen.
     *
     * <p>Runs in the agent, before the loader scans anything, so a jar parked here is a jar that was
     * never loaded rather than one that has to be unloaded — which is impossible.
     *
     * @return the file names it disabled, in the order it found them; empty when it did nothing
     */
    /**
     * Writes down jars WorldPack installed itself, so nothing later calls them intruders.
     *
     * <h2>Why ids were not enough</h2>
     *
     * <p>An install already recorded the mod <em>ids</em> it added to a pack, and the park rules
     * check ids before file names, so in the ordinary case that covered it. It stops covering it the
     * moment the ids cannot be read: a jar whose manifest this loader parses differently, a file
     * that arrived a second ago, a mod that declares nothing of its own. Then the ids are empty, the
     * file name is unknown, and the next start treats a jar the operator deliberately installed
     * through WorldPack as something that appeared behind its back - which is the one accusation
     * this feature must never make about its own downloads.
     *
     * <p>So the name goes in as well. It costs one line in a file and it is the only fact about a
     * download that cannot fail to be true.
     */
    public static void rememberFiles(Path gameDir, java.util.Collection<String> fileNames) {
        Ledger ledger = read(gameDir);
        if (ledger == null) return;
        Set<String> merged = new LinkedHashSet<>(ledger.fileNames());
        boolean changed = false;
        for (String name : fileNames) {
            if (name != null && !name.isBlank()) changed |= merged.add(name);
        }
        if (!changed) return;
        write(gameDir, ledger.park(), new ArrayList<>(merged), new ArrayList<>(ledger.modIds()));
    }

    public static List<String> parkNewJars(Path gameDir) {
        return parkNewJars(gameDir, java.util.Set.of());
    }

    /**
     * The same, told which jars WorldPack has just switched on itself.
     *
     * <p>Those are exempt, and the reason is the definition of the rule rather than a special case:
     * this parks jars that appeared <em>without WorldPack being involved</em>, and a jar a pending
     * plan just enabled is the opposite of that.
     *
     * <p>Without the exemption a pack edited during a session cannot enable a mod that is new to
     * this server. The ledger is written at startup, so a jar added to a pack afterwards is not in
     * it; the plan enables the jar, this method runs immediately after and does not recognise it,
     * and it goes straight back to {@code .disabled}. Every restart repeats it, which is what
     * "it keeps disabling it" looks like from the outside.
     *
     * @param justEnabled jar file names the plan enabled, in the enabled spelling
     */
    public static List<String> parkNewJars(Path gameDir, java.util.Set<String> justEnabled) {
        Ledger ledger = read(gameDir);
        // No ledger at all: the first start after installing WorldPack. Everything looks new,
        // and parking everything would disable the whole modpack. See the class comment.
        if (ledger == null || !ledger.park()) return List.of();

        Path mods = gameDir.resolve("mods");
        if (!Files.isDirectory(mods)) return List.of();

        List<String> parked = new ArrayList<>();
        // Jars this pass decided to leave alone for a reason that will still be true next start.
        // See below: the decision goes into the ledger, so it is made once rather than every boot.
        List<String> spared = new ArrayList<>();
        List<Path> jars;
        try (var stream = Files.list(mods)) {
            jars = stream.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)
                    .endsWith(".jar")).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }

        // Read once, before anything is renamed, so every jar is judged against the same folder -
        // and over the disabled jars as well as the enabled ones. A mod that is off today is a mod
        // a pack switch may turn on tomorrow, and its dependency is not an intruder in the meantime.
        // Reading them all is also what stops one restore from cascading: put a mod set back, and
        // the mod that needed this jar may be the one that just went to .disabled.
        Set<String> needed = new LinkedHashSet<>();
        try (var stream = Files.list(mods)) {
            for (Path jar : stream.toList()) {
                String n = jar.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!n.endsWith(".jar") && !n.endsWith(".jar" + DISABLED)) continue;
                Manifest m = manifestIn(jar);
                if (m != null) needed.addAll(m.requires());
            }
        } catch (IOException e) {
            // Then nothing is known to be needed, and the checks below stand on their own.
        }

        for (Path jar : jars) {
            String name = jar.getFileName().toString();
            if (ledger.knows(name)) continue;
            if (justEnabled.contains(name.toLowerCase(Locale.ROOT))) continue;

            Manifest manifest = manifestIn(jar);
            // No mods.toml at all: a library or a language provider. Never parked - see the class
            // comment; this is the rule that stops WorldPack from quietly removing Kotlin support.
            if (manifest == null) continue;
            Set<String> ids = manifest.own();
            // A new file for a mod id we already knew is an update, not an arrival.
            boolean known = false;
            for (String id : ids) {
                if (ledger.modIds().contains(id)) {
                    known = true;
                    break;
                }
            }
            if (known) continue;
            // Something else in this folder cannot start without it. Whatever this jar is, parking
            // it does not leave the server as it was - it leaves it unable to boot, naming a mod
            // the operator never touched. That is a worse outcome than loading one unknown jar, and
            // it is the one an operator cannot undo, because the fix needs a server that starts.
            boolean dependedOn = false;
            for (String id : ids) {
                if (needed.contains(id)) {
                    dependedOn = true;
                    break;
                }
            }
            if (dependedOn) {
                System.out.println("[WorldPack agent] leaving '" + name + "' enabled: another mod "
                        + "in mods/ requires it.");
                spared.add(name);
                continue;
            }

            try {
                Files.move(jar, jar.resolveSibling(name + DISABLED));
                parked.add(name);
            } catch (IOException e) {
                // Could not rename it, so it is about to load. Saying so is all that is left.
                System.out.println("[WorldPack agent] could not disable the new jar '" + name
                        + "': " + e);
            }
        }

        if (!parked.isEmpty()) recordParked(gameDir, parked);
        // A jar spared because something requires it is a jar this class has decided about. Left
        // out of the ledger it stayed unknown, so the whole judgement ran again at every start and
        // printed the same line again at every start - four of them, boot after boot, in the log of
        // a server that was restarting for an entirely different reason and could not be read over
        // the top of them. Deciding once and writing it down is both quieter and more honest: the
        // answer would not have changed, and pretending to re-derive it was theatre.
        adopt(gameDir, spared);
        return parked;
    }

    /**
     * What a jar's manifest says: the ids it provides, and the ids it cannot run without.
     *
     * <p>Two separate sets, and keeping them apart is the whole point of this record. Both are
     * written as {@code modId} - one under {@code [[mods]]}, one under {@code [[dependencies.x]]} -
     * so a scan that only looks for the key cannot tell "I am geckolib" from "I need geckolib".
     */
    private record Manifest(Set<String> own, Set<String> requires) {
    }

    /**
     * Reads a jar's manifest, or {@code null} when it has none at all.
     *
     * <p>A line scan rather than a TOML parse, and deliberately so: this runs in the premain where
     * NightConfig does not exist, and the questions are only "which ids are in here" and "which
     * does it require". A quoted value after {@code modId} is unambiguous enough that a parser
     * would buy nothing - but the section it sits in is not, so this one tracks that.
     *
     * <p>{@code null} and "empty" mean different things here and the caller depends on it: no
     * manifest is a library and is never touched, while a manifest declaring no ids is malformed
     * and is treated as new.
     *
     * <p>A dependency counts as required unless it says otherwise - {@code mandatory = false} on
     * Forge, {@code type = "optional"} on NeoForge. The default leans towards not parking, because
     * the two mistakes do not cost the same: exempting a jar that needed no exemption leaves one
     * extra mod loaded, and parking one that was needed stops the server booting.
     */
    private static Manifest manifestIn(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry("META-INF/neoforge.mods.toml");
            if (entry == null) entry = zip.getEntry("META-INF/mods.toml");
            if (entry == null) return null;

            Set<String> own = new LinkedHashSet<>();
            Set<String> requires = new LinkedHashSet<>();
            try (InputStream in = zip.getInputStream(entry)) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                boolean inDependency = false;
                String pending = null;
                boolean optional = false;
                for (String raw : text.split("\n")) {
                    String line = raw.trim();
                    if (line.startsWith("#")) continue;
                    if (line.startsWith("[")) {
                        // A new table closes the one before it, so whatever that block owed is
                        // settled here rather than at the end of the file.
                        if (pending != null && !optional) requires.add(pending);
                        pending = null;
                        optional = false;
                        inDependency = line.startsWith("[[dependencies.")
                                || line.startsWith("[dependencies.");
                        continue;
                    }
                    int eq = line.indexOf('=');
                    if (eq < 0) continue;
                    String key = line.substring(0, eq).trim();
                    String value = quoted(line.substring(eq + 1));
                    if (key.equals("modId")) {
                        if (value == null) continue;
                        if (inDependency) pending = value;
                        else own.add(value);
                    } else if (inDependency && key.equals("mandatory")) {
                        optional = line.substring(eq + 1).trim().startsWith("false");
                    } else if (inDependency && key.equals("type")) {
                        optional = value != null && !value.equals("required");
                    }
                }
                if (pending != null && !optional) requires.add(pending);
            }
            return new Manifest(own, requires);
        } catch (Exception e) {
            // Unreadable: treat it as a library rather than as new. A corrupt jar is a problem for
            // the loader to report, and parking it would hide that.
            return null;
        }
    }

    /** The contents of the first quoted string to the right of an {@code =}, lowercased. */
    private static String quoted(String value) {
        String v = value.trim();
        int first = v.indexOf('"');
        int last = v.lastIndexOf('"');
        if (first < 0) {
            first = v.indexOf('\'');
            last = v.lastIndexOf('\'');
        }
        if (first < 0 || last <= first) return null;
        return v.substring(first + 1, last).trim().toLowerCase(Locale.ROOT);
    }

    /** Leaves a note for the mod, which is the half that can talk to an operator. */
    private static void recordParked(Path gameDir, List<String> parked) {
        try {
            Path path = file(gameDir, PARKED_FILE);
            Files.createDirectories(path.getParent());
            Files.write(path, parked, StandardCharsets.UTF_8);
            // The same list under a second name, which the mod deletes the moment it boots. That
            // deletion is the only proof available that parking these did not stop the server.
            Files.write(file(gameDir, PENDING_FILE), parked, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // The rename already happened and the log already said so; the note is a nicety.
        }
    }

    /**
     * Puts back what the last start parked, when that start never came up.
     *
     * <p><b>Why this has to exist.</b> Parking is the only thing the agent does that can stop a
     * server booting, and it is the one thing whose every remedy - {@code /worldpack adopt}, the
     * warning in the log, the ledger learning the jar - needs a server that boots. Park a jar that
     * some other mod requires and those two facts close on each other: the loader dies on a missing
     * dependency, WorldPack never runs, the ledger never learns anything, and the next start parks
     * it again. From the outside that is a server which will not start and a mod which keeps
     * disabling the same file, with a console offering advice that cannot be taken.
     *
     * <p>So the proof is inverted rather than assumed. The agent writes down what it parked; the
     * mod deletes that note as soon as it is running. Finding the note still there means the last
     * start did not get that far, and the jars go back exactly as they were.
     *
     * <p>The same trick as {@code Rollback} and for the same reason: a start that failed cannot
     * report anything, so the only reliable signal is a start that succeeded and did not report.
     *
     * <p>This does not ask <em>why</em> the start failed, and it should not. If it failed for an
     * unrelated reason the cost is one extra mod loaded and a line in the log. If it failed because
     * of the parking, this is the only thing standing between the operator and deleting mods by
     * hand to get their server back.
     *
     * <h2>And it only counts as undone if it stays undone</h2>
     *
     * <p>Putting the jars back is half the job. The other half is <b>never parking them again</b>,
     * and leaving that out turned this method into the loop it was written to break:
     *
     * <ol>
     *   <li>park 32 jars, server does not come up;</li>
     *   <li>put them back, say so, park nothing this start - and the server still does not come up,
     *       because the reason was never the parking;</li>
     *   <li>next start, the note is gone, the ledger still does not know those jars, so they are
     *       new again and all 32 are parked again.</li>
     * </ol>
     *
     * <p>Steps 1 and 3 are the same step, so the server alternates between two mod sets forever,
     * with the console printing "they have been put back" and "found 32 jar(s)" on alternate boots
     * and offering advice - {@code /worldpack adopt} - that needs the very thing that will not
     * happen. Worse, an operator watching that cannot tell which of the two is their real problem.
     *
     * <p>So the jars are adopted into the ledger here. Not as a guess about them: as a plain record
     * of what was tried. Parking these was tried once, it was followed by a server that did not
     * start, and this mod does not get to keep trying it. They become jars WorldPack knows about,
     * which is exactly what {@code /worldpack adopt} would have made them - and adopting is the
     * decision an operator can undo at leisure, whereas a boot loop is not.
     *
     * @return the file names put back, empty when there was nothing to undo
     */
    public static List<String> unparkIfLastStartNeverCameUp(Path gameDir) {
        Path note = file(gameDir, PENDING_FILE);
        if (!Files.isRegularFile(note)) return List.of();

        List<String> parked = new ArrayList<>();
        List<String> restored = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(note, StandardCharsets.UTF_8)) {
                String name = line.trim();
                if (name.isEmpty()) continue;
                parked.add(name);
                Path off = gameDir.resolve("mods").resolve(name + DISABLED);
                // Gone, or already back on: either way there is nothing here to undo, and an
                // operator who fixed it by hand has the last word.
                if (!Files.isRegularFile(off)) continue;
                try {
                    Files.move(off, off.resolveSibling(name));
                    restored.add(name);
                } catch (IOException e) {
                    System.out.println("[WorldPack agent] could not put '" + name + "' back: " + e);
                }
            }
        } catch (IOException e) {
            return List.of();
        }
        // Everything the note named, not only what moved: a jar an operator re-enabled by hand is
        // just as certain not to be parked again, and it is the one they would notice fastest.
        keep(gameDir, parked);
        // Deleted whether or not anything moved. A note that cannot be acted on is a note that
        // would be acted on again every start, which is the loop this method exists to break.
        try {
            Files.deleteIfExists(note);
        } catch (IOException e) {
            // Then it repeats once more and the renames are no-ops. Harmless.
        }
        return restored;
    }

    /**
     * Adopts jars the agent has given up on parking, and leaves the mod a note saying so.
     *
     * <p>Into the ledger, because that is the one file both halves agree on and the only thing that
     * makes {@link #parkNewJars} and {@link com.example.worldpack.core.NewJars#unknown} stop calling
     * a jar new. File names rather than mod ids: the ids may be exactly what could not be read.
     *
     * <p>A missing ledger is left missing. Nothing is parked without one, so there is nothing here
     * to prevent, and writing one from the premain would invent a baseline out of whatever the
     * folder happened to hold.
     */
    private static void keep(Path gameDir, List<String> fileNames) {
        if (fileNames.isEmpty()) return;
        adopt(gameDir, fileNames);
        try {
            Path path = file(gameDir, KEPT_FILE);
            Files.createDirectories(path.getParent());
            Set<String> all = new LinkedHashSet<>(readKept(gameDir));
            all.addAll(fileNames);
            Files.write(path, all, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // The adoption is done and the console said what happened; the note is how the mod
            // repeats it in the log, and losing it costs an explanation rather than a behaviour.
        }
    }

    /**
     * Writes jar names into the ledger, so nothing here calls them new again.
     *
     * <p>Names rather than mod ids, in both callers, for the same reason: the ids may be exactly
     * what could not be read, and a name is the one fact about a file that cannot be wrong.
     *
     * <p>A missing ledger is left missing. Nothing is parked without one, so there is nothing here
     * to prevent, and writing one from the premain would invent a baseline out of whatever the
     * folder happened to hold.
     */
    private static void adopt(Path gameDir, List<String> fileNames) {
        if (fileNames.isEmpty()) return;
        Ledger ledger = read(gameDir);
        if (ledger == null) return;
        Set<String> names = new LinkedHashSet<>(ledger.fileNames());
        boolean changed = false;
        for (String name : fileNames) changed |= names.add(name.toLowerCase(Locale.ROOT));
        if (!changed) return;
        write(gameDir, ledger.park(), new ArrayList<>(names), new ArrayList<>(ledger.modIds()));
    }

    /** Jars kept because parking them was followed by a start that never came up. */
    public static List<String> readKept(Path gameDir) {
        Path path = file(gameDir, KEPT_FILE);
        if (!Files.isRegularFile(path)) return List.of();
        try {
            List<String> out = new ArrayList<>();
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) out.add(line.trim());
            }
            return out;
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Read once, said once. The ledger keeps the decision; this note only carried the news. */
    public static void clearKept(Path gameDir) {
        try {
            Files.deleteIfExists(file(gameDir, KEPT_FILE));
        } catch (IOException e) {
            // Then it is reported twice, which is a great deal better than not at all.
        }
    }

    /**
     * Called by the mod once it is running: the last start got here, so its parking was not fatal.
     *
     * @see #unparkIfLastStartNeverCameUp
     */
    public static void provedStart(Path gameDir) {
        try {
            Files.deleteIfExists(file(gameDir, PENDING_FILE));
        } catch (IOException e) {
            // The worst case is one unnecessary un-park at the next start.
        }
    }

    /**
     * The agent's note, if there is one. Deliberately <b>not</b> consumed by reading.
     *
     * <p>The note is the only record of which jars were parked - the ledger cannot say, because by
     * then it lists them like everything else. An operator who restarts twice before dealing with
     * it would otherwise lose the list entirely, so it survives until {@link #clearParked} is called
     * by someone acting on it.
     */
    public static List<String> readParked(Path gameDir) {
        Path path = file(gameDir, PARKED_FILE);
        if (!Files.isRegularFile(path)) return List.of();
        try {
            List<String> cleaned = new ArrayList<>();
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) cleaned.add(line.trim());
            }
            return cleaned;
        } catch (IOException e) {
            return List.of();
        }
    }

    public static void clearParked(Path gameDir) {
        try {
            Files.deleteIfExists(file(gameDir, PARKED_FILE));
        } catch (IOException e) {
            // Nothing to do about it, and nothing breaks: the worst case is a notice repeating.
        }
    }

    /** Turns a parked jar back on. Takes effect at the next start, like every other rename. */
    public static boolean enable(Path gameDir, String fileName) {
        Path off = gameDir.resolve("mods").resolve(fileName + DISABLED);
        if (!Files.isRegularFile(off)) return false;
        try {
            Files.move(off, off.resolveSibling(fileName));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Turns a jar off, for the client - which has no agent and must do it on the way out. */
    public static boolean disable(Path gameDir, String fileName) {
        Path on = gameDir.resolve("mods").resolve(fileName);
        if (!Files.isRegularFile(on)) return false;
        try {
            Files.move(on, on.resolveSibling(fileName + DISABLED));
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
