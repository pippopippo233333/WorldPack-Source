package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Which download a mod that has no download of its own comes inside.
 *
 * <h2>The mods nothing can find</h2>
 *
 * <p>A server asks for {@code iteminteractions}. There is no Modrinth project for it, no CurseForge
 * project for it, and no search that will ever produce one - not because the search is weak but
 * because the mod is not published anywhere on its own. It ships inside Easy Shulker Boxes, at
 * {@code META-INF/jars/iteminteractions-neoforge-21.1.4.jar}, and that is the only way to get it.
 *
 * <p>Which was, until this class, the end of the line: WorldPack said "you will have to find these
 * yourself" and named an id that a person could search for all afternoon without success. The mod
 * exists to stop people installing mods by hand, so a screen that ends in "go and find it" is the
 * failure case, not the design.
 *
 * <p>Three of these were checked by hand against the actual jars, and all three are the same shape:
 *
 * <ul>
 *   <li>Easy Shulker Boxes carries {@code iteminteractions};</li>
 *   <li>Create Slice &amp; Dice carries {@code atmosphere} and {@code sablecompanion};</li>
 *   <li>Create Aeronautics ships as a bundle declaring only {@code aeronautics_bundled} and
 *       carrying {@code aeronautics}, {@code offroad} and {@code simulated} - three mods the server
 *       named, none of which is a project.</li>
 * </ul>
 *
 * <h2>Why the answer has to be learned rather than searched</h2>
 *
 * <p>Nothing indexes this. Modrinth knows what a project is called and what it depends on; it does
 * not know what is inside its jars, so no query against it can go from a passenger to its carrier.
 * The only thing that knows is the jar, and the only way to read a jar is to have it.
 *
 * <p>So the knowledge is collected wherever WorldPack already has both halves at once - a modpack
 * install has the jars on disk <em>and</em> the Modrinth project each one came from - and it is
 * kept <b>outside the instance</b>, beside the credentials file, for the same reason: a fact about
 * how mods are published is a fact about this computer, not about one world. A player who installs
 * a pack containing Easy Shulker Boxes in one instance has taught every other instance where
 * {@code iteminteractions} lives, permanently, without being asked and without a network call.
 *
 * <p>A small built-in table seeds it, so a fresh install is not helpless on the first join. Neither
 * source is trusted blindly: whatever this names is downloaded and then <b>checked for the id it
 * was fetched for</b>, exactly as every other download on the join path is - see
 * {@code JoinFixScreen.wrongMod}. A wrong entry costs one wasted download and is then deleted, and
 * cannot install something nobody asked for.
 */
public final class Carriers {

    /**
     * The ones worth shipping, each verified against the published jar.
     *
     * <p>Deliberately tiny. This is a seed, not a database: the file below is where the real
     * knowledge accumulates, and a long hardcoded list would go stale in a way a learned one does
     * not. What is here are bundles a server is likely to ask for before the player has installed
     * anything that would have taught it.
     */
    private static final Map<String, String> KNOWN = Map.of(
            "iteminteractions", "easy-shulker-boxes",
            "atmosphere", "slice-and-dice",
            "sablecompanion", "slice-and-dice",
            "aeronautics", "create-aeronautics",
            "offroad", "create-aeronautics",
            "simulated", "create-aeronautics");

    private static final String FILE = "carriers.txt";

    /** Entries kept. Generous: a line is two short strings and this is one file per computer. */
    private static final int MAX = 4000;

    private Carriers() {
    }

    /** Beside {@link Credentials#file()}, and outside every instance for the same reason. */
    public static Path file() {
        return Credentials.file().resolveSibling(FILE);
    }

    /**
     * Projects whose jar is known to carry that mod, best first.
     *
     * <p>Learned entries come before the built-in ones. They were observed on this computer, in a
     * pack that actually worked, which is better evidence than a table written months ago.
     */
    public static List<String> projectsFor(String modId) {
        if (modId == null || modId.isBlank()) return List.of();
        String id = modId.toLowerCase(Locale.ROOT);
        Set<String> out = new LinkedHashSet<>();
        String learned = read().get(id);
        if (learned != null && !learned.isBlank()) out.add(learned);
        String known = KNOWN.get(id);
        if (known != null) out.add(known);
        return new ArrayList<>(out);
    }

    /** Whether anything at all is known about that id, for a screen deciding what to offer. */
    public static boolean knows(String modId) {
        return !projectsFor(modId).isEmpty();
    }

    /**
     * Records that this project's jar carries these mods.
     *
     * <p>Called where both halves are already in hand - a modpack install knows the file and the
     * project it came from - so this costs no network call and no extra jar reading beyond the
     * bundled ids the caller has already asked for.
     *
     * @param project the Modrinth project id or slug the jar was downloaded from
     * @param carried mod ids found inside it that it does not declare itself
     */
    public static void learn(String project, List<String> carried) {
        if (project == null || project.isBlank() || carried.isEmpty()) return;
        Map<String, String> known = read();
        boolean changed = false;
        for (String modId : carried) {
            if (modId == null || modId.isBlank()) continue;
            String id = modId.toLowerCase(Locale.ROOT);
            // Not overwritten. The first jar seen carrying a mod is as good an answer as the
            // fifth, and rewriting the file on every scan would be a lot of writing to say the
            // same thing.
            if (known.containsKey(id)) continue;
            known.put(id, project);
            changed = true;
        }
        if (changed) write(known);
    }

    /**
     * The same, worked out from jars on disk that came from a known project.
     *
     * @param projects file name to the project it was downloaded from
     */
    public static void learnFrom(List<ModJar> jars, Map<String, String> projects) {
        for (ModJar jar : jars) {
            String project = projects.get(jar.enabledFileName().toLowerCase(Locale.ROOT));
            if (project == null) continue;
            List<String> declared = jar.modIds();
            List<String> carried = new ArrayList<>();
            for (ModEntry inside : jar.bundled()) {
                if (!declared.contains(inside.modId())) carried.add(inside.modId());
            }
            learn(project, carried);
        }
    }

    /**
     * The project a Modrinth download URL belongs to.
     *
     * <p>A modpack index gives a URL per file and never a project id, but the URL contains one:
     * {@code https://cdn.modrinth.com/data/<project>/versions/<version>/<file>}. Reading it back
     * out is what lets an install teach this class without a single extra request.
     *
     * @return the project, or null when the URL is not one of Modrinth's
     */
    public static String projectInUrl(String url) {
        if (url == null) return null;
        String marker = "cdn.modrinth.com/data/";
        int at = url.indexOf(marker);
        if (at < 0) return null;
        int from = at + marker.length();
        int slash = url.indexOf('/', from);
        if (slash <= from) return null;
        String project = url.substring(from, slash);
        return project.isEmpty() || project.contains("..") ? null : project;
    }

    // ------------------------------------------------------------------ the file

    private static Map<String, String> read() {
        Map<String, String> out = new LinkedHashMap<>();
        Path path = file();
        if (!Files.isRegularFile(path)) return out;
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                String id = line.substring(0, tab).trim().toLowerCase(Locale.ROOT);
                String project = line.substring(tab + 1).trim();
                // A project id is a slug or a base62 id. Anything with a separator in it is not
                // one, and is not going into a URL from here.
                if (id.isEmpty() || project.isEmpty()) continue;
                if (project.contains("/") || project.contains("\\") || project.contains("..")) {
                    continue;
                }
                out.put(id, project);
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not read {}: {}", FILE, e.toString());
        }
        return out;
    }

    private static void write(Map<String, String> known) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, String> entry : known.entrySet()) {
            if (lines.size() >= MAX) break;
            lines.add(entry.getKey() + "\t" + entry.getValue());
        }
        Path path = file();
        try {
            Files.createDirectories(path.getParent());
            Files.write(path, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // Losing this costs one lookup that has to be guessed at again later. It is never
            // worth failing an install over.
            WorldPackMod.LOGGER.debug("Could not write {}: {}", FILE, e.toString());
        }
    }
}
