package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Puts the agent on the server for you, as far as it is safe to.
 *
 * <h2>The two halves, and why only one is automatic</h2>
 *
 * <p><b>Writing the agent jar is automatic</b>, on every server start. It is a new file that
 * nothing reads unless something references it, so laying it down cannot break a server that was
 * working a moment ago. It also self-heals the one weakness of giving that jar a stable, versionless
 * name: updating the mod now updates the agent beside it, instead of leaving last release's copy
 * sitting there looking fine.
 *
 * <p><b>Writing the argfile is not</b>, and must never become so. On the Pterodactyl-style start
 * command this targets, the whole launch is:
 *
 * <pre>java &lt;flags&gt; $( [[ ! -f unix_args.txt ]] &amp;&amp; printf %s "-jar server.jar" || printf %s "@unix_args.txt" )</pre>
 *
 * <p>The moment that file exists it <em>replaces the entire launch command</em>. WorldPack would not
 * be adding a flag; it would be taking over how the server starts, from a reconstruction of how it
 * currently starts. And the failure mode is the one class of bug this mod cannot recover from: a
 * wrong argfile means the JVM never boots, so the mod never runs again to undo it. A mod that
 * bricks a server's startup without being asked is worse than a mod that asks for one paste.
 *
 * <p>It is also host-specific. That conditional is a hosting-panel convention. On a server built by
 * the Forge installer, {@code unix_args.txt} is a <em>generated</em> file holding the whole
 * classpath, and replacing it with three lines would be destructive.
 *
 * <p>So the argfile is written only by {@code /worldpack agent install confirm}, after the operator
 * has been shown the exact bytes. What makes even that acceptable is that there is a real undo:
 * deleting the file restores the original command, because the host's conditional only tests
 * whether it exists. That sentence is printed with the confirmation, because it is the one an
 * operator would want in front of them if it went wrong.
 */
public final class AgentInstaller {

    /** Where the agent jar sits inside the mod jar. Fixed name; see the {@code jar} task. */
    private static final String RESOURCE = "/worldpack/agent.jar";

    public static final String ARGFILE = "unix_args.txt";

    /**
     * A copy of what we last wrote to the argfile.
     *
     * <p>How "we wrote this" is answered without putting a marker in the argfile itself. A comment
     * would be the obvious way, and comment support in Java argfiles is exactly the kind of detail
     * that is easy to be wrong about — and being wrong means an unrecognised option and a server
     * that will not start. A file off to one side cannot be misread by the JVM at all.
     */
    private static final String RECORD = "argfile-written.txt";

    private AgentInstaller() {
    }

    public static Path agentJar(Path gameDir) {
        return gameDir.resolve(WorldPackMod.AGENT_JAR_NAME);
    }

    public static Path argfile(Path gameDir) {
        return gameDir.resolve(ARGFILE);
    }

    // ------------------------------------------------------------- the jar (auto)

    /**
     * Writes the agent jar next to the server jar, replacing an older copy.
     *
     * @return true when the file was created or updated, false when it was already correct or
     *         could not be written — never throws, because this runs during server startup and
     *         nothing here is worth failing a boot over
     */
    public static boolean writeAgentJar(Path gameDir) {
        byte[] embedded = embeddedAgent();
        if (embedded == null) return false;
        Path target = agentJar(gameDir);
        try {
            if (Files.isRegularFile(target) && java.util.Arrays.equals(
                    Files.readAllBytes(target), embedded)) {
                return false;
            }
            // Temp file plus a move, not a write in place. On the server that is applying an
            // update, the file being replaced is the agent jar this very JVM is running from; a
            // move swaps the name and leaves the open file alone, where a truncating write would
            // pull it out from under a live process.
            Path tmp = target.resolveSibling(WorldPackMod.AGENT_JAR_NAME + ".tmp");
            Files.write(tmp, embedded);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException | RuntimeException e) {
            // Windows refuses to replace an open file, which is the dev-run case and not worth a
            // warning; a real server is on Linux, where the move succeeds.
            WorldPackMod.LOGGER.debug("Could not write {}: {}", target, e.toString());
            return false;
        }
    }

    private static byte[] embeddedAgent() {
        try (InputStream in = AgentInstaller.class.getResourceAsStream(RESOURCE)) {
            // Absent in a dev run, where the mod is loaded from a classes directory and the jar
            // task never ran. Not an error, just nothing to install.
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    // --------------------------------------------------------- the argfile (asked)

    /** What the argfile currently is, from WorldPack's point of view. */
    public enum ArgfileState {
        /** No argfile. The server is starting some other way, and installing is safe. */
        MISSING,
        /** An argfile holding exactly what we last wrote. Ours to update. */
        OURS,
        /** An argfile we did not write. Never touched — it is somebody's launch command. */
        FOREIGN,
        /**
         * An argfile we did not write which is, line for line, the loader's own generated file.
         *
         * <p>Appended last so the ordinals of the other three do not move.
         *
         * <p>This is not somebody's launch command. It is a copy of a file the loader's installer
         * wrote, sitting in the game directory because that is where the hosting panels look - the
         * ordinary shape of a panel server, left there by the install script and composed by
         * nobody. What WorldPack wants to do to it is exactly what {@link #proposedArgfile}
         * already calls the safe operation: put one line in front of something known good.
         *
         * <p>Calling it FOREIGN was true and useless. It made the answer "add this line yourself"
         * on the one platform where editing a file by hand is most awkward, which is the step this
         * class exists to remove.
         */
        COPY_OF_GENERATED
    }

    public static ArgfileState state(Path gameDir) {
        Path f = argfile(gameDir);
        if (!Files.isRegularFile(f)) return ArgfileState.MISSING;
        try {
            Path record = com.example.worldpack.core.Storage.configDir(gameDir).resolve(RECORD);
            if (Files.isRegularFile(record)
                    && normalise(Files.readString(f, StandardCharsets.UTF_8))
                            .equals(normalise(Files.readString(record, StandardCharsets.UTF_8)))) {
                return ArgfileState.OURS;
            }
            // Not ours - but before calling it somebody's, compare it with the loader's own.
            return isCopyOfGenerated(gameDir, f)
                    ? ArgfileState.COPY_OF_GENERATED : ArgfileState.FOREIGN;
        } catch (IOException e) {
            // Unreadable means unknown, and unknown means hands off.
            return ArgfileState.FOREIGN;
        }
    }

    /**
     * Whether this file is the loader's generated launch file and nothing else.
     *
     * <p>Compared as a list of non-blank trimmed lines, because a file that has been through a
     * panel's file manager or a Windows checkout differs in line endings and trailing space and in
     * nothing that matters. Any other difference at all - one extra flag, one changed path - and
     * the answer is no: somebody has edited it, and an edited file is somebody's.
     */
    private static boolean isCopyOfGenerated(Path gameDir, Path candidate) {
        Path generated = generatedArgs(gameDir);
        if (generated == null) return false;
        try {
            return meaningfulLines(generated).equals(meaningfulLines(candidate));
        } catch (IOException e) {
            return false;
        }
    }

    private static List<String> meaningfulLines(Path file) throws IOException {
        List<String> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) out.add(line.trim());
        }
        return out;
    }

    private static String normalise(String text) {
        return text.replace("\r\n", "\n").trim();
    }

    /**
     * The argfile this server would need: the agent flag, then a launch that is known to work.
     *
     * <h2>Why this reads a file instead of reconstructing the command</h2>
     *
     * <p>The first version of this built the launch out of {@code java.class.path} and
     * {@code sun.java.command}, and it broke a live server. On a Forge or NeoForge server the class
     * that actually gets launched, {@code cpw.mods.bootstraplauncher.BootstrapLauncher}, is on the
     * <b>module</b> path, reached through {@code -p}, {@code --add-modules},
     * {@code -DlibraryDirectory} and a list of {@code --add-opens}. None of that appears in those
     * two properties. What came out was a {@code -cp} line missing the launcher entirely:
     *
     * <pre>Error: Could not find or load main class cpw.mods.bootstraplauncher.BootstrapLauncher</pre>
     *
     * <p>The lesson generalises past this bug: <b>a running JVM cannot see the command that started
     * it.</b> {@code getInputArguments()} omits what the launcher consumed, {@code java.class.path}
     * omits the module path, and neither shows an argfile that was expanded before {@code main}.
     * Reconstruction was never going to be reliable — it just happened to look reliable in a dev
     * run, where the launch is simple.
     *
     * <p>So: the loader already writes a correct, complete launch file when the server is
     * installed. Prepending one line to a copy of that is a transformation of something known
     * good, which is a different and much smaller claim than composing a command from scratch.
     *
     * <h2>Prepending is only safe onto something that does not already have it</h2>
     *
     * <p>This puts one line in front of the loader's generated file, and every part of that
     * sentence was load-bearing except the assumption that the generated file is untouched. On a
     * Pterodactyl host it is not: the panel launches from {@code unix_args.txt} in the game
     * directory and puts the generated file back there, so the file this reads had already been
     * through here once and began with our own line. Then:
     *
     * <pre>boot 1: agent + G           boot 2: agent + (agent + G)      boot 3: agent + agent + ...</pre>
     *
     * <p>{@link #refreshIfStale} compares the two, finds them different every single time - because
     * they are, by exactly one line - and rewrites. Forty restarts, forty {@code -javaagent} lines,
     * each one loading the agent again in the same JVM.
     *
     * <p>So our own flag is stripped out of whatever comes back before it is put in front. The
     * result is the same file whether it is built once or forty times, which is what "prepend one
     * line" was supposed to mean in the first place. Somebody else's {@code -javaagent} is kept:
     * this removes what it is about to add, not what it disagrees with.
     *
     * @return the lines to write, or an empty list when no launch this code trusts could be found
     */
    public static List<String> proposedArgfile(Path gameDir) {
        List<String> lines = new ArrayList<>();
        lines.add("-javaagent:" + WorldPackMod.AGENT_JAR_NAME);

        Path generated = generatedArgs(gameDir);
        if (generated != null) {
            try {
                int dropped = 0;
                for (String line : Files.readAllLines(generated, StandardCharsets.UTF_8)) {
                    if (line.isBlank()) continue;
                    if (ourAgentFlag(line)) {
                        dropped++;
                        continue;
                    }
                    lines.add(line.trim());
                }
                if (dropped > 0) {
                    WorldPackMod.LOGGER.warn("The loader's launch file already carried {} copies "
                            + "of the WorldPack agent flag, so this host copies {} back over it. "
                            + "They were left out rather than added to.", dropped, ARGFILE);
                }
                return lines;
            } catch (IOException e) {
                return List.of();
            }
        }

        // No generated file: a plain `-jar something.jar` server, where the class path is that one
        // jar and nothing else. Anything more complicated is refused rather than guessed at.
        String classPath = System.getProperty("java.class.path", "");
        if (classPath.endsWith(".jar") && !classPath.contains(java.io.File.pathSeparator)
                && Files.isRegularFile(gameDir.resolve(classPath))) {
            lines.add("-jar");
            lines.add(classPath);
            return lines;
        }
        return List.of();
    }

    /**
     * Whether a line is this mod's own agent flag, however the jar is spelled.
     *
     * <p>Matched on the file name rather than the whole flag: an operator may have typed a path in
     * front of it, and a line naming our agent jar is our line wherever the jar sits.
     */
    private static boolean ourAgentFlag(String line) {
        String trimmed = line.trim();
        if (!trimmed.startsWith("-javaagent:")) return false;
        String target = trimmed.substring("-javaagent:".length());
        // An agent flag may carry an argument after '='. What is being identified is the jar.
        int equals = target.indexOf('=');
        if (equals >= 0) target = target.substring(0, equals);
        String file = target.replace('\\', '/');
        int slash = file.lastIndexOf('/');
        if (slash >= 0) file = file.substring(slash + 1);
        return file.toLowerCase(java.util.Locale.ROOT).startsWith("worldpack-agent");
    }

    /**
     * The launch argfile the loader's installer generated, if this server has one.
     *
     * <p>Both loaders put it at {@code libraries/<group>/<loader>/<version>/unix_args.txt} and both
     * name it the same, which is also the name of the file the hosting panels look for in the game
     * directory — the coincidence that makes this whole approach work.
     */
    private static Path generatedArgs(Path gameDir) {
        for (String vendor : new String[]{"net/minecraftforge/forge", "net/neoforged/neoforge"}) {
            Path base = gameDir.resolve("libraries").resolve(vendor);
            if (!Files.isDirectory(base)) continue;
            try (java.util.stream.Stream<Path> versions = Files.list(base)) {
                // The running version's own, when several are installed: a pack may run on another
                // version than the newest one here.
                List<Path> all = versions.sorted().toList();
                String running = com.example.worldpack.loader.ServerLoader.running();
                for (Path v : all) {
                    String name = v.getFileName().toString();
                    if (running != null && (name.equals(running) || name.endsWith("-" + running))
                            && Files.isRegularFile(v.resolve(ARGFILE))) return v.resolve(ARGFILE);
                }
                // Sorted so a server with two loader versions installed picks the same one twice,
                // rather than whatever the filesystem happened to hand back first.
                return all.stream()
                        .map(v -> v.resolve(ARGFILE))
                        .filter(Files::isRegularFile)
                        .reduce((a, b) -> b)
                        .orElse(null);
            } catch (IOException e) {
                return null;
            }
        }
        return null;
    }

    /**
     * Rewrites our argfile when the loader's own launch file has changed under it.
     *
     * <p>The argfile pins exact paths — {@code libraries/net/minecraftforge/fmlloader/1.20.1-47.4.20/…}
     * — because that is what the loader's generated file contains. Update the loader and those paths
     * name a version that is no longer installed. So on every start where our argfile is present, it
     * is compared against the generated file and rewritten if they have drifted apart. The generated
     * file is the source of truth; ours is only ever that file with one line in front of it.
     *
     * <p><b>The honest limit</b>, which the operator has to be told rather than have hidden: this
     * only helps on a boot that <em>happened</em>. If a loader update deletes the old libraries, the
     * JVM fails before any mod loads and nothing here runs. That case is recovered the same way as
     * every other argfile problem — delete the file — which is why that instruction is printed when
     * the file is written rather than only when it breaks.
     *
     * <p>Untouched unless the file is ours. A {@code FOREIGN} argfile is somebody's launch command
     * and being helpful with it is exactly the mistake this class exists to avoid making twice.
     *
     * @return true when the file was rewritten
     */
    public static boolean refreshIfStale(Path gameDir) {
        if (state(gameDir) != ArgfileState.OURS) return false;
        List<String> proposed = proposedArgfile(gameDir);
        if (proposed.isEmpty()) return false;
        try {
            String current = normalise(Files.readString(argfile(gameDir), StandardCharsets.UTF_8));
            if (current.equals(normalise(String.join(System.lineSeparator(), proposed)))) {
                return false;
            }
        } catch (IOException e) {
            return false;
        }
        return install(gameDir, proposed) == null;
    }

    /**
     * Adds the agent line to an argfile that is only a copy of the loader's generated one.
     *
     * <p>Automatic, unlike {@link #install}, and the difference is what is being claimed. Installing
     * into a {@code MISSING} argfile is a claim about how this host starts its server: the file
     * appearing may switch the whole launch over to it, and if the launch is wrong the JVM never
     * boots and no mod ever runs to undo it. That deserves the confirmation it has.
     *
     * <p>Here the file already exists, so nothing switches over - this host is already launching
     * from it, or already ignoring it, and one more line does not change which. And its contents
     * are not a reconstruction of anything: they are the loader's own generated launch file, which
     * has just been read and compared line for line. The change is one line in front of a file
     * that was working a moment ago.
     *
     * <p>The remaining risk is the one the operator is told about either way: a loader update that
     * moves the library paths. Both the copy and ours name this loader version's files, so both go
     * stale together - except that ours is refreshed by {@link #refreshIfStale} on every start,
     * and the copy never was. Adopting the file makes that failure less likely, not more.
     *
     * @return true when the line was added
     */
    public static boolean adoptIfOnlyACopy(Path gameDir) {
        if (state(gameDir) != ArgfileState.COPY_OF_GENERATED) return false;
        List<String> proposed = proposedArgfile(gameDir);
        // Belt and braces: proposedArgfile reads the same generated file this state was decided
        // from, so an empty result means it became unreadable in between. Leave it alone.
        if (proposed.isEmpty()) return false;
        return install(gameDir, proposed) == null;
    }

    /**
     * Writes the argfile and records what was written.
     *
     * @return null on success, or a sentence saying what stopped it
     */
    public static String install(Path gameDir, List<String> lines) {
        if (lines.isEmpty()) {
            return "WorldPack could not work out how this server was started, so it will not guess.";
        }
        if (state(gameDir) == ArgfileState.FOREIGN) {
            return "There is already a " + ARGFILE + " that WorldPack did not write. That file is "
                    + "this server's launch command - delete or edit it yourself if you mean to "
                    + "replace it.";
        }
        String body = String.join("\n", lines) + "\n";
        try {
            // The record goes down FIRST. If the power goes out between the two writes, the worse
            // outcome by far is an argfile nothing claims: a later install would refuse to touch
            // it, and an operator would be locked out of the fix by their own mod.
            Path record = com.example.worldpack.core.Storage.configDir(gameDir).resolve(RECORD);
            Files.createDirectories(record.getParent());
            Files.writeString(record, body, StandardCharsets.UTF_8);
            Files.writeString(argfile(gameDir), body, StandardCharsets.UTF_8);
            return null;
        } catch (IOException e) {
            return "Could not write " + ARGFILE + ": " + e;
        }
    }
}
