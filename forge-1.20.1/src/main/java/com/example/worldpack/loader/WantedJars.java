package com.example.worldpack.loader;

import java.io.BufferedWriter;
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
 * The mod set a server is supposed to come up with, and the one moment it can be made true.
 *
 * <h2>Why a pack was not enough</h2>
 *
 * <p>A pack switch writes a {@link PendingPlan}: a list of renames, applied once, consumed. That is
 * right for a switch and it is not a statement about anything afterwards. So a server drifts. A jar
 * dropped into {@code mods/} by hand loads; a modpack installer adds three hundred; a jar the agent
 * put back stays back - and none of it is what the pack says. The operator's question is always the
 * same one, and it is a fair one: <b>the server has a pack, why is it not running that pack?</b>
 *
 * <p>Because nothing was ever asked to keep it that way. The plan had been applied months ago and
 * had done its job perfectly.
 *
 * <h2>Why it has to be here and not in the mod</h2>
 *
 * <p>The mod cannot rename a jar the loader is holding open, and by the time the mod runs the
 * loader has already decided what it is loading. Worse, the failures that matter most happen
 * <em>before</em> mods are constructed at all: a mod requiring a newer loader, or requiring a mod
 * that is not installed, fails in FML's pre-loading phase. There is no crash report a mod can read,
 * no command anybody can run, and no next launch that is any different - the server simply will not
 * start, and the pack that would have fixed it needs a server that starts.
 *
 * <p>The agent is the only code that runs before the loader looks at the folder. So the mod writes
 * down what it wants and the agent makes it so, which is the same division of labour as
 * {@link JarLedger}: everything clever on one side, string comparison and renames on the other.
 *
 * <h2>What it is not</h2>
 *
 * <p>It is not a second pack format and it holds no opinions. It is the output of
 * {@code LoadoutApplier.resolve} for the applied pack, flattened to file names, and it is rewritten
 * every time that answer could have changed. A jar it does not name is a jar it does not touch -
 * that is deliberate, and it is what keeps this from fighting {@link JarLedger}, which is the half
 * that decides about jars nobody has seen before.
 */
public final class WantedJars {

    /** {@code config/worldpack/wanted-jars.txt}. */
    public static final String FILE = "wanted-jars.txt";

    private static final String FORMAT = "1";
    private static final String DISABLED = ".disabled";

    /** What the mod last said the applied pack comes to. */
    public record Wanted(String profile, Map<String, Boolean> jars, Map<String, String> properties) {

        public boolean isEmpty() {
            return jars.isEmpty();
        }
    }

    private WantedJars() {
    }

    private static Path file(Path gameDir) {
        return PendingPlan.dir(gameDir).resolve(FILE);
    }

    /**
     * Records the mod set of the applied pack.
     *
     * @param profile the pack's name, for the log line the agent prints
     * @param jars    enabled file name to whether it should be on
     */
    public static void write(Path gameDir, String profile, Map<String, Boolean> jars) {
        write(gameDir, profile, jars, Map.of());
    }

    /**
     * The same, with the pack's server.properties settings, which the agent puts back at every
     * start: the running server rewrites that file on its way down, so the start is the one moment
     * an edit to the live pack's settings can land.
     */
    public static void write(Path gameDir, String profile, Map<String, Boolean> jars, Map<String, String> properties) {
        Path path = file(gameDir);
        Path temp = path.resolveSibling(FILE + ".tmp");
        try {
            Files.createDirectories(path.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                w.write(FORMAT);
                w.newLine();
                w.write("profile\t" + (profile == null ? "" : profile));
                w.newLine();
                for (Map.Entry<String, Boolean> jar : jars.entrySet()) {
                    w.write((jar.getValue() ? "+\t" : "-\t") + jar.getKey());
                    w.newLine();
                }
                if (properties != null) {
                    for (Map.Entry<String, String> p : properties.entrySet()) {
                        w.write("property\t" + p.getKey() + "=" + p.getValue());
                        w.newLine();
                    }
                }
            }
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // The server keeps whatever mod set it has. That is the old behaviour rather than a new
            // failure, and it is not worth failing a pack switch over.
        }
    }

    /** @return what was written, or null when there is nothing - which means "leave it alone". */
    public static Wanted read(Path gameDir) {
        Path path = file(gameDir);
        if (!Files.isRegularFile(path)) return null;
        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !FORMAT.equals(lines.get(0).trim())) return null;

            String profile = "";
            Map<String, Boolean> jars = new LinkedHashMap<>();
            Map<String, String> properties = new LinkedHashMap<>();
            for (int i = 1; i < lines.size(); i++) {
                String line = lines.get(i);
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                String value = line.substring(tab + 1).trim();
                switch (line.substring(0, tab)) {
                    case "profile" -> profile = value;
                    // Nothing off this list is resolved anywhere but mods/, and a name carrying a
                    // separator is not a file name this mod wrote.
                    case "+", "-" -> {
                        if (value.isEmpty() || value.contains("/") || value.contains("\\")
                                || value.contains("..")) {
                            continue;
                        }
                        jars.put(value, line.charAt(0) == '+');
                    }
                    case "property" -> {
                        int eq = value.indexOf('=');
                        if (eq > 0) properties.put(value.substring(0, eq), value.substring(eq + 1));
                    }
                    default -> {
                        // A key from a newer WorldPack. Ignored, never fatal.
                    }
                }
            }
            return new Wanted(profile, jars, properties);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Renames {@code mods/} until it matches, and says what it had to change.
     *
     * <p>Only jars the file names, and only in the direction it names them. A jar that is already
     * right costs one {@code isRegularFile} and nothing else, which is the ordinary case on every
     * boot after the first.
     *
     * <p>Both spellings are looked at rather than assumed, because a rename that half happened - a
     * crash between two moves, an operator with a file manager - leaves a jar in the state this is
     * about to correct, and the correction has to be the same either way.
     *
     * @return the file names it turned on, and the ones it turned off
     */
    public static Change enforce(Path gameDir) {
        Wanted wanted = read(gameDir);
        if (wanted == null || wanted.isEmpty()) return Change.NOTHING;

        Path mods = gameDir.resolve("mods");
        if (!Files.isDirectory(mods)) return Change.NOTHING;

        List<String> enabled = new ArrayList<>();
        List<String> disabled = new ArrayList<>();
        for (Map.Entry<String, Boolean> entry : wanted.jars().entrySet()) {
            String name = entry.getKey();
            Path on = mods.resolve(name);
            Path off = mods.resolve(name + DISABLED);
            if (entry.getValue()) {
                if (Files.isRegularFile(on) || !Files.isRegularFile(off)) continue;
                if (move(off, on)) enabled.add(name);
            } else {
                if (!Files.isRegularFile(on)) continue;
                if (move(on, off)) disabled.add(name);
            }
        }
        return new Change(wanted.profile(), enabled, disabled);
    }

    private static boolean move(Path from, Path to) {
        try {
            Files.move(from, to);
            return true;
        } catch (IOException e) {
            System.out.println("[WorldPack agent] could not rename '" + from.getFileName()
                    + "': " + e);
            return false;
        }
    }

    /** What {@link #enforce} had to do. */
    public record Change(String profile, List<String> enabled, List<String> disabled) {

        static final Change NOTHING = new Change("", List.of(), List.of());

        public boolean any() {
            return !enabled.isEmpty() || !disabled.isEmpty();
        }

        /** The jars it turned on and off, in the enabled spelling, lowercased. */
        public java.util.Set<String> touched() {
            java.util.Set<String> out = new java.util.LinkedHashSet<>();
            for (String name : enabled) out.add(name.toLowerCase(Locale.ROOT));
            for (String name : disabled) out.add(name.toLowerCase(Locale.ROOT));
            return out;
        }
    }
}
