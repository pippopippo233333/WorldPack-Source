package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Rebuilds the command line this game was started with, so the helper can start it again.
 *
 * <p>Minecraft cannot relaunch itself — the JVM that would do the relaunching is the one that has to
 * die first. But {@link com.example.worldpack.loader.PlanRunner} already outlives the game, so
 * once it has swapped the jars it is in a position to start the game back up. All it needs is the
 * command.
 *
 * <p>Recovering that command is the awkward part, and only one third of it is easy:
 * <ul>
 *   <li><b>JVM arguments</b> — {@code RuntimeMXBean.getInputArguments()}. Reliable, and it keeps
 *       arguments containing spaces intact.</li>
 *   <li><b>Main class</b> — the first token of {@code sun.java.command}. Class names never contain
 *       spaces, so this one token is safe to split off.</li>
 *   <li><b>Program arguments</b> — the hard one. On Windows {@code ProcessHandle.info().arguments()}
 *       and {@code commandLine()} are both empty (verified), and the rest of
 *       {@code sun.java.command} is a single flattened string, so an argument like
 *       {@code --gameDir D:\Instances\testing bob} cannot be re-split correctly. They have to come
 *       from ModLauncher, which still holds the original array.</li>
 * </ul>
 *
 * <p><b>On the reflection.</b> Reflecting into Minecraft classes is banned in this project because
 * SRG name strings are not remapped at build time. ModLauncher is a different
 * case: it is never obfuscated, so {@code argumentHandler} and {@code args} are their real names in
 * production exactly as in dev. The risk here is not naming but <b>module access</b> — those fields
 * live in a module that is not opened to us, so {@code setAccessible} may be refused. That is why
 * every failure path here returns "no command" and lets the caller fall back to asking the player
 * to relaunch, rather than throwing.
 *
 * <p><b>The command contains the session access token.</b> It is passed to the helper over a pipe
 * and never written to disk. Do not "simplify" this by putting it in the plan file.
 */
public final class RelaunchCommand {

    /**
     * What Forge's version manifest names as its main class, and what the relaunch starts.
     *
     * <p>Constant rather than read from the manifest: the manifest belongs to the launcher and is
     * not somewhere a running game can reliably find it, while this name is fixed for the Forge
     * versions this mod supports.
     */
    private static final String FORGE_ENTRY_POINT = "cpw.mods.bootstraplauncher.BootstrapLauncher";

    private RelaunchCommand() {
    }

    /** @return the full command, or an empty list when it could not be rebuilt. */
    public static List<String> build() {
        return build(0);
    }

    /**
     * The same, with the most memory the game may use changed.
     *
     * @param memoryMb the new {@code -Xmx} in MB, or 0 to keep the one this game started with. A
     *                 starting size larger than it is dropped too, or the JVM refuses to start.
     */
    public static List<String> build(int memoryMb) {
        String[] programArgs = programArguments();
        if (programArgs == null) {
            WorldPackMod.LOGGER.info("Could not recover the launch arguments, so no automatic "
                    + "relaunch. The switch still happens; you just start the game yourself.");
            return List.of();
        }

        String mainClass = mainClass();
        if (mainClass == null) return List.of();

        List<String> command = new ArrayList<>();
        command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());

        boolean launcherKnown = false;
        boolean loaderKnown = false;
        for (String jvmArg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (isAgent(jvmArg)) continue;
            if (jvmArg.startsWith("-D" + PackMemory.LAUNCHER_PROPERTY + "=")) launcherKnown = true;
            if (jvmArg.startsWith("-D" + PackLoader.LAUNCHER_PROPERTY + "=")) loaderKnown = true;
            if (memoryMb > 0 && jvmArg.startsWith("-Xmx")) continue;
            if (memoryMb > 0 && jvmArg.startsWith("-Xms") && megabytes(jvmArg.substring(4)) > memoryMb) continue;
            command.add(jvmArg);
        }
        if (memoryMb > 0) command.add("-Xmx" + memoryMb + "M");
        // The launcher's own size, carried from the first start through every restart after it,
        // so Auto and Launcher compare against it and not against what the last pack was given.
        if (!launcherKnown) command.add("-D" + PackMemory.LAUNCHER_PROPERTY + "=" + PackMemory.startedWithMb());
        // The same for the loader version: a restart onto another one must still know which the
        // launcher starts, because that is what Auto prefers and what the next launcher start runs.
        if (!loaderKnown && PackLoader.running() != null) {
            command.add("-D" + PackLoader.LAUNCHER_PROPERTY + "=" + PackLoader.running());
        }

        String classPath = System.getProperty("java.class.path");
        if (classPath != null && !classPath.isBlank() && !".".equals(classPath)) {
            command.add("-cp");
            command.add(classPath);
        }

        command.add(mainClass);
        command.addAll(withoutQuickPlay(programArgs));
        return command;
    }

    /** The launcher's "start straight into this" arguments, each with its value. */
    private static final List<String> QUICK_PLAY = List.of("--quickPlaySingleplayer",
            "--quickPlayMultiplayer", "--quickPlayRealms", "--quickPlayPath");

    /**
     * The program arguments, less any quick play.
     *
     * <h2>Why a relaunch never carries the launcher's quick play</h2>
     *
     * <p>Quick play opens its world the moment the game's loading ends, and a mod that hides the
     * loading screen (Remove Reloading Screen with {@code hideOverlays = "ALL"}) makes that moment
     * come before mods have finished loading - a world started then crashed on a library that was
     * not ready. And it names whatever the launcher was asked for, which after a switch need not be
     * the world the switch was for: a game started into world A, switched from the pack list to
     * play world B, would have come back into A, with B's mods.
     *
     * <p>WorldPack opens the world itself instead, from the plan's own world, once the title screen
     * appears - which is after loading, whatever hides the screen.
     */
    static List<String> withoutQuickPlay(String[] args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (QUICK_PLAY.contains(args[i])) {
                // Its value too, unless the next one is already another option.
                if (i + 1 < args.length && !args[i + 1].startsWith("--")) i++;
                continue;
            }
            out.add(args[i]);
        }
        return out;
    }

    /**
     * Whether this JVM argument loads an agent, all of which are dropped from the relaunch.
     *
     * <p>An agent belongs to the session the launcher set up, not to the game. A debugger port
     * cannot be bound twice, and carrying an agent into a relaunch the player did not ask to debug
     * is worse than dropping it.
     *
     * <p>{@code -javaagent} matters most, and cost a release to find. The Modrinth App injects
     * itself as one, from a jar it extracts into the system temp folder and <b>deletes when the game
     * exits</b> - which is precisely when the relaunch happens. Copying the argument through gave a
     * JVM that refused to start at all:
     *
     * <pre>Error opening zip file or JAR manifest missing : ...\Temp\.tmpRbxMHy\theseus.jar</pre>
     *
     * <p>Checking whether the file exists would not have helped: it is still there while the game is
     * running and the command is built. Nor is this worth narrowing to temp paths - any launcher
     * that cleans up after itself lands in the same place, and no agent is needed for the game to
     * run. The visible cost is that a launcher which tracks its game through an agent will not show
     * the relaunched one as running.
     */
    /** A JVM size such as {@code 4G}, {@code 4096m} or {@code 4294967296}, in MB; -1 if unreadable. */
    static long megabytes(String size) {
        if (size == null || size.isEmpty()) return -1;
        char unit = Character.toLowerCase(size.charAt(size.length() - 1));
        String digits = Character.isDigit(unit) ? size : size.substring(0, size.length() - 1);
        try {
            long n = Long.parseLong(digits);
            return switch (unit) {
                case 'k' -> n / 1024;
                case 'm' -> n;
                case 'g' -> n * 1024;
                case 't' -> n * 1024 * 1024;
                default -> n / (1024 * 1024);
            };
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * This computer's memory in MB, or 0 when it cannot be read. Through the platform MBean rather
     * than {@code com.sun.management}, which a mod's module is not guaranteed to be able to read.
     */
    public static long physicalMb() {
        for (String attribute : new String[]{"TotalMemorySize", "TotalPhysicalMemorySize"}) {
            try {
                Object value = ManagementFactory.getPlatformMBeanServer().getAttribute(
                        new javax.management.ObjectName("java.lang:type=OperatingSystem"), attribute);
                if (value instanceof Number n && n.longValue() > 0) return n.longValue() / (1024 * 1024);
            } catch (Exception | LinkageError ignored) {
                // The older name, or none at all: the caller offers sizes without a ceiling.
            }
        }
        return 0;
    }

    private static boolean isAgent(String jvmArg) {
        return jvmArg.startsWith("-agentlib:jdwp")
                || jvmArg.startsWith("-agentpath")
                || jvmArg.startsWith("-javaagent");
    }

    /**
     * The class the relaunch should start, which is not always the class that started us.
     *
     * <p>Forge declares its own entry point in the version manifest, and that is what the relaunch
     * wants. A launcher is free to put a wrapper in front of it, and the Modrinth App does exactly
     * that: it starts {@code com.modrinth.theseus.MinecraftLaunch} from a jar in the system temp
     * folder, which it deletes on exit. Taking the main class from {@code sun.java.command} therefore
     * recovered the wrapper, and relaunching it failed with
     * {@code ClassNotFoundException: com.modrinth.theseus.MinecraftLaunch} - the wrapper's own jar
     * having gone with the launcher that owned it.
     *
     * <p>So Forge's entry point is preferred whenever it can be resolved. It is not a guess: it
     * arrives on the module path with {@code --add-modules ALL-MODULE-PATH}, from the launcher's
     * permanent library folder, and those arguments are carried into the relaunch unchanged. The
     * program arguments are unaffected either way, because they come from ModLauncher and are
     * therefore already the ones a wrapper would have passed on.
     *
     * <p>Falls back to {@code sun.java.command} when the entry point cannot be resolved, so an
     * unusual setup is no worse off than before.
     */
    private static String mainClass() {
        if (canResolve(FORGE_ENTRY_POINT)) return FORGE_ENTRY_POINT;

        String raw = System.getProperty("sun.java.command");
        if (raw == null || raw.isBlank()) return null;
        // Class names never contain spaces, so this one token is safe to split off.
        int space = raw.indexOf(' ');
        return space < 0 ? raw : raw.substring(0, space);
    }

    /**
     * Whether the class exists where a fresh JVM would look for it.
     *
     * <p>The system loader specifically, not ours: the relaunched process will have the same
     * classpath and module path this one was given, and nothing of Forge's own layers.
     * {@code initialize=false} because this only asks a question - running a launcher's static
     * initialisers inside a game it already launched would be its own kind of mistake.
     */
    private static boolean canResolve(String className) {
        try {
            Class.forName(className, false, ClassLoader.getSystemClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * The program arguments this launch was started with, or null when they cannot be read.
     *
     * <p>For reading only - {@link QuickPlayCheck} asks which world a launcher sent the game into.
     * The array carries the session access token: nothing here may log or store it.
     */
    public static String[] launchArguments() {
        String[] args = programArguments();
        return args == null ? null : args.clone();
    }

    /**
     * The original program arguments, straight out of {@code ModLauncher}'s {@code ArgumentHandler}.
     *
     * @return the arguments, or {@code null} when they cannot be reached — never a partial list,
     *         because relaunching with half the arguments would produce a broken session rather
     *         than an honest failure.
     */
    private static String[] programArguments() {
        try {
            Class<?> launcher = Class.forName("cpw.mods.modlauncher.Launcher");
            Object instance = launcher.getField("INSTANCE").get(null);
            if (instance == null) return null;

            Field handlerField = launcher.getDeclaredField("argumentHandler");
            handlerField.setAccessible(true);
            Object handler = handlerField.get(instance);
            if (handler == null) return null;

            Field argsField = handler.getClass().getDeclaredField("args");
            argsField.setAccessible(true);
            Object args = argsField.get(handler);
            return args instanceof String[] array && array.length > 0 ? array : null;
        } catch (Throwable t) {
            // InaccessibleObjectException, NoSuchFieldException, a future ModLauncher rename - all
            // mean the same thing to the caller, and none of them is worth failing the switch over.
            WorldPackMod.LOGGER.debug("Launch arguments unavailable: {}", t.toString());
            return null;
        }
    }
}
