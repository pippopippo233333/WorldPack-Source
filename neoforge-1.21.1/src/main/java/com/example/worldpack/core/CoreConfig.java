package com.example.worldpack.core;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The handful of settings {@code core} needs, supplied by whichever side is running.
 *
 * <p>This exists because of a bug that {@link Side} was supposed to prevent and did not.
 * {@code core} read {@code WPConfig} directly in four places — a {@code ModConfig.Type.CLIENT} spec.
 * A dedicated server never loads a CLIENT config, so the first server command that reached
 * {@code LoadoutApplier.isProtected} died with <em>"Cannot get config value before config is
 * loaded"</em>: not at startup where anyone would find it, but at the moment an operator tried to
 * use the mod.
 *
 * <p>{@link Side} fixed the branches that <em>asked</em> which side they were on. It could not fix
 * this, because the code was not asking — it was quietly assuming, which is the harder half of the
 * same rule:
 *
 * <blockquote>{@code core} and {@code loader} never ask which side they are on, <b>and never reach
 * for anything that exists on only one of them.</b></blockquote>
 *
 * <p>The values are suppliers rather than copies so a config edit still takes effect immediately, as
 * it did when {@code core} read the spec itself. The defaults are the <b>safe</b> answers rather
 * than the client's: nothing extra protected, no extra pack roots, no relaunch. A side that forgets
 * to install its values gets a mod that does less than it should, not one that renames jars it
 * should not have touched.
 *
 * <h2>A supplier that is installed can still not be ready</h2>
 *
 * <p>Installing the supplier was only half of it. The client's suppliers read a
 * {@code ModConfigSpec}, and on NeoForge a mod is <b>constructed before its config is loaded</b> -
 * so {@code boot()}, which runs in that constructor, asks a question the loader cannot answer yet
 * and gets {@code "Cannot get config value before config is loaded"} thrown back. The exact same
 * sentence this class was written to stop, arriving from the other direction: not a side that
 * installed nothing, but a side that installed something not ready to be asked.
 *
 * <p>So every accessor answers with its default rather than propagating. "Not loaded yet" and "not
 * configured" are the same fact about the world, and both mean the safe answer - the values here
 * are read live, so the next call after the config loads gets the real one.
 *
 * <p>What made this a release blocker rather than an edge case: {@code NewJars.unknown} checks
 * {@code isProtected} for any jar it does not know <em>by file name</em>, before the mod-id check
 * can say "same mod, new version". Updating WorldPack renames WorldPack's own jar. So every single
 * update crashed the first launch after it, in the mod that was supposed to be managing the jars.
 */
public final class CoreConfig {

    private static volatile Supplier<List<? extends String>> protectedMods = List::of;
    private static volatile Supplier<List<? extends String>> extraPackRoots = List::of;
    private static volatile BooleanSupplier autoRelaunch = () -> false;

    /**
     * Where one world's folder lives, given the game directory and a level id.
     *
     * <p>The last client-shaped assumption {@code core} was making, and a quiet one: a client keeps
     * its worlds in {@code saves/<id>}, a dedicated server keeps its single world in
     * {@code <gameDir>/<level-name>} with no {@code saves/} anywhere. {@code Storage} had the
     * client's layout hardcoded, so on a server every world record was read from a folder that does
     * not exist and written to one that never would - failing silently in both directions, which is
     * the worst way for a persistence layer to be wrong.
     *
     * <p>The default is the client's layout because every existing caller is the client's, and a
     * side that forgets to install its own gets records that go nowhere rather than records written
     * into somebody else's folder.
     */
    private static volatile BiFunction<Path, String, Path> worldFolder =
            (gameDir, levelId) -> gameDir.resolve("saves").resolve(levelId);

    private CoreConfig() {
    }

    /**
     * Called once by each side's entrypoint, before anything in {@code core} runs.
     *
     * @param protectedMods  mod ids that must never be parked, on top of the built-in list
     * @param extraPackRoots additional folders to treat as pack config roots
     * @param autoRelaunch   whether a switch should try to start the game again by itself. Always
     *                       false on a server, where restarting is the supervisor's job and doing it
     *                       ourselves would take the server out from under it
     */
    public static void install(Supplier<List<? extends String>> protectedMods,
                               Supplier<List<? extends String>> extraPackRoots,
                               BooleanSupplier autoRelaunch) {
        CoreConfig.protectedMods = protectedMods;
        CoreConfig.extraPackRoots = extraPackRoots;
        CoreConfig.autoRelaunch = autoRelaunch;
    }

    public static List<? extends String> protectedMods() {
        try {
            return protectedMods.get();
        } catch (RuntimeException e) {
            // Asked too early - see the class comment. Nothing extra is protected, which is the
            // same answer an unconfigured side gets and the one that renames nothing it should not.
            return List.of();
        }
    }

    public static List<? extends String> extraPackRoots() {
        try {
            return extraPackRoots.get();
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    public static boolean autoRelaunch() {
        try {
            return autoRelaunch.getAsBoolean();
        } catch (RuntimeException e) {
            // Never relaunch on a guess. A restart nobody asked for is the rudest thing this mod
            // can do, and doing it because a config could not be read would be indefensible.
            return false;
        }
    }

    /**
     * Called once by each side's entrypoint, alongside {@link #install}.
     *
     * <p>Separate from {@code install} because it is a fact about disk layout rather than a setting
     * anybody configures - nobody edits this in a config file, and the two sides answer it
     * differently and permanently.
     */
    public static void installWorldFolder(BiFunction<Path, String, Path> resolver) {
        CoreConfig.worldFolder = resolver;
    }

    /** The folder holding one world's data, wherever this side keeps it. */
    public static Path worldFolder(Path gameDir, String levelId) {
        return worldFolder.apply(gameDir, levelId);
    }
}
