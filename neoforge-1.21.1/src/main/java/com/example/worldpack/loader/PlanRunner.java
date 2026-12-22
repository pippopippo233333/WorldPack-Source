package com.example.worldpack.loader;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A tiny second JVM that outlives the game just long enough to swap the jars over, and then start
 * the game again.
 *
 * <p>This exists because of a hard constraint discovered the painful way. Renaming a jar Forge has
 * loaded fails while the game runs, and the obvious fix — an {@code IModLocator} service that runs
 * before Forge scans {@code mods/} — <b>cannot be shipped in the same jar as the mod</b>:
 * ModLauncher puts a promoted service jar into the SERVICE module layer, FML builds the GAME layer
 * as its descendant, and Java forbids a child layer redefining a parent's module. The result was a
 * {@code LayerInstantiationException} with no crash report and a log that simply stopped.
 *
 *
 * <p>So instead: the game writes a {@link PendingPlan}, launches this class as a detached process,
 * and quits. This waits for the game's PID to disappear — at which point every jar handle is gone —
 * carries out the renames, and starts the game back up.
 *
 * <p><b>The relaunch command arrives on stdin, one argument per line, and is never written to
 * disk.</b> It contains the session access token, which would let anyone who read it join servers
 * as the player until it expires. On a command line that exposure is transient; in a file inside a
 * folder people zip and share, it is not. Keep it on the pipe.
 *
 * <p>Plain Java by design: no Minecraft, no Forge, no Gson. It runs on a bare {@code -cp} of our own
 * jar, long after the game is gone.
 */
public final class PlanRunner {

    /** Give up waiting after this long rather than linger forever if the game hangs on exit. */
    private static final long WAIT_MINUTES = 5;

    /**
     * How long to watch a relaunched game before giving up on seeing it fail.
     *
     * <p>Long enough for the JVM to reject a bad command line, a missing class or a launcher that
     * kills processes it no longer owns, and short enough that a headless helper hanging around is
     * of no consequence. Nothing waits on this process.
     */
    private static final long WATCH_SECONDS = 20;

    /** Written only when the relaunch did not take, and deleted by the game once it is reported. */
    public static final String RELAUNCH_FAILED_FILE = "relaunch-failed.txt";

    private PlanRunner() {
    }

    /**
     * @param args {@code <gameDir> <pidOfTheGame> [--relaunch | --guard]}; with {@code --relaunch},
     *             the command to run afterwards is read from stdin, one argument per line; with
     *             {@code --guard}, see {@link LoaderGuard}.
     */
    public static void main(String[] args) {
        if (args.length < 2) return;

        Path gameDir = Paths.get(args[0]);
        long pid;
        try {
            pid = Long.parseLong(args[1]);
        } catch (NumberFormatException e) {
            return;
        }

        if (args.length > 2 && "--guard".equals(args[2])) {
            // Not a switch: a game on another loader version, guarded until it closes. No time
            // limit, unlike a switch - a session lasts as long as the player plays.
            try {
                ProcessHandle.of(pid).ifPresent(handle -> handle.onExit().join());
            } catch (Exception ignored) {
            }
            LoaderGuard.afterExit(gameDir);
            return;
        }

        // Read the command before waiting: the parent writes it and closes the stream immediately,
        // and leaving a pipe unread risks blocking the game's own shutdown on a full buffer.
        List<String> relaunch = args.length > 2 && "--relaunch".equals(args[2])
                ? readCommandFromStdin()
                : List.of();

        awaitExit(pid);

        apply(gameDir);

        // The moment nothing holds a jar open, which is the only moment a jar that was running can
        // actually be deleted. Done after the plan so that a jar the plan has just parked is tried
        // under the name it now has.
        Retired.sweep(gameDir);

        if (!relaunch.isEmpty()) {
            // The other loader's game has a folder of its own, and a plan of its own when it is to
            // open with a certain pack.
            Path started = folderOf(relaunch, gameDir);
            if (!started.equals(gameDir)) apply(started);
            String problem = start(relaunch, gameDir);
            if (!problem.isEmpty()) recordRelaunchFailure(gameDir, problem);
        }
    }

    private static void apply(Path gameDir) {
        PendingPlan plan = PendingPlan.read(gameDir);
        if (plan == null) return;
        List<String> failures = plan.execute(gameDir);
        plan.writeApplied(gameDir, failures);
        // Consumed either way: leaving it would make the game apply it again at next startup
        // and report a second restart as needed when it is not.
        PendingPlan.delete(gameDir, PendingPlan.PLAN_FILE);
    }

    /**
     * Leaves a note for the next launch when the game did not come back.
     *
     * <p>Without this a failed relaunch is perfectly silent: the switch itself succeeded, the plan
     * is gone, and the player is looking at a closed game with no idea whether anything happened.
     * The note says only what went wrong, never the command - see the class comment.
     */
    private static void recordRelaunchFailure(Path gameDir, String problem) {
        try {
            Path dir = PendingPlan.dir(gameDir);
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(RELAUNCH_FAILED_FILE), problem, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            // A diagnostic that cannot be written is not worth failing over; the jars are correct.
        }
    }

    private static List<String> readCommandFromStdin() {
        List<String> command = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isEmpty()) command.add(line);
            }
        } catch (IOException ignored) {
            return List.of();
        }
        return command;
    }

    /**
     * Starts the game again, and waits long enough to tell whether it survived.
     *
     * <p>Three outcomes have to be told apart, because they have nothing in common but the symptom.
     * The command may fail to start at all; it may start and die immediately, which is what a bad
     * argument list or a launcher that kills processes it no longer owns looks like; or the game may
     * run, whether it is still running when we stop watching or was closed again before then.
     * Reporting them identically - as this did, by discarding everything - makes the difference
     * impossible to find from the outside.
     *
     * @return a description of what went wrong, or an empty string when the game is running
     */
    private static String start(List<String> command, Path gameDir) {
        Process process;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(folderOf(command, gameDir).toFile());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectErrorStream(false);
            process = pb.start();
        } catch (Exception e) {
            return "The relaunch command could not be started: " + e;
        }

        // Drained on a thread whatever happens: a full pipe would block the game we just started.
        StringBuilder stderr = new StringBuilder();
        Thread drain = new Thread(() -> copyBounded(process.getErrorStream(), stderr));
        drain.setDaemon(true);
        drain.start();

        try {
            if (!process.waitFor(WATCH_SECONDS, TimeUnit.SECONDS)) return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }

        // An orderly shutdown means the game started; the player simply closed it again quickly,
        // which is exactly what someone testing a switch does. Staying alive is the wrong test on
        // its own - it called a working relaunch a failure the first time somebody quit inside the
        // window. A JVM that could not start says so with a non-zero code: both real failures found
        // this way, a deleted agent jar and a missing main class, exited with 1.
        if (process.exitValue() == 0) return "";

        try {
            drain.join(TimeUnit.SECONDS.toMillis(2));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String tail = redactToken(stderr.toString(), command).trim();
        return "The game was started but exited straight away, with code " + process.exitValue()
                + (tail.isEmpty() ? " and nothing on its error stream." : ". It said:" + NL + tail);
    }

    /**
     * The folder the started game runs in: its own {@code --gameDir}, which is not this one when the
     * switch is to the other loader's game. Logs and crash reports are written relative to it.
     */
    private static Path folderOf(List<String> command, Path gameDir) {
        int at = command.lastIndexOf("--gameDir");
        if (at < 0 || at + 1 >= command.size()) return gameDir;
        try {
            Path named = Paths.get(command.get(at + 1));
            return named.isAbsolute() && Files.isDirectory(named) ? named : gameDir;
        } catch (RuntimeException e) {
            return gameDir;
        }
    }

    private static final String NL = System.lineSeparator();

    /** At most this much of the failed process's error stream is kept. */
    private static final int STDERR_LIMIT = 4000;

    private static void copyBounded(InputStream in, StringBuilder into) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (into.length() >= STDERR_LIMIT) continue;  // keep draining, stop keeping
                into.append(line).append(NL);
            }
        } catch (IOException ignored) {
            // The process died mid-write. Whatever was captured is still worth reporting.
        }
    }

    /**
     * Removes the session token from anything about to be written down.
     *
     * <p>A JVM that rejects its own command line can echo parts of it back. The token is known
     * exactly - it is an argument of the command - so this replaces that value rather than guessing
     * at what a secret looks like.
     */
    private static String redactToken(String text, List<String> command) {
        String out = text;
        for (int i = 0; i < command.size() - 1; i++) {
            if (!"--accessToken".equals(command.get(i))) continue;
            String token = command.get(i + 1);
            if (token.length() >= 8) out = out.replace(token, "<redacted>");
        }
        return out;
    }

    private static void awaitExit(long pid) {
        try {
            ProcessHandle.of(pid).ifPresent(handle -> {
                try {
                    handle.onExit().get(WAIT_MINUTES, TimeUnit.MINUTES);
                } catch (Exception ignored) {
                    // Timed out or interrupted. Falling through to the renames is still the right
                    // call: the worst case is a rename that fails and is reported, not corruption.
                }
            });
        } catch (Exception ignored) {
        }
    }
}
