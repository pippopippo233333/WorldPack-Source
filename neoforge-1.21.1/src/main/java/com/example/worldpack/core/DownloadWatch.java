package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Noticing a file the player just downloaded in their browser.
 *
 * <h2>Why this exists at all</h2>
 *
 * <p>CurseForge has no download anybody can use without an API key, and hardly anybody has one -
 * they are issued per developer, through a console, for a platform most players never sign in to.
 * Mods that live only on CurseForge are therefore unreachable from inside the game, and telling
 * somebody "go and find this yourself, then put it in the right folder" is the point at which most
 * people give up.
 *
 * <p>Scraping the site instead was the obvious alternative and is the wrong one: the download is
 * behind a script-driven redirect, so it would break the first time they touched the page, and it
 * would be taking files by a route the site did not offer. So the browser does the downloading -
 * the player sees the real page, the real terms and the real advert that pays the author - and this
 * only notices the file arriving and puts it where it belongs.
 *
 * <h2>What keeps it from being a file grabber</h2>
 *
 * <p>It is not a background service. It runs only while a screen that started it is open, only over
 * the one folder browsers download into, and it reports only files that <b>appeared after it
 * started</b> - the folder is listed once at the beginning and everything already there is invisible
 * to it for ever. It never deletes or moves anything on its own; it hands the path back and the
 * screen asks the player.
 *
 * <p>A file is also ignored until it has stopped growing. A browser writes a download in place -
 * often through a {@code .crdownload} or {@code .part} placeholder first - and a jar read halfway
 * through arriving is a corrupt jar that looks exactly like a real one.
 */
public final class DownloadWatch {

    /** Extensions worth telling anybody about. Everything else in the folder is not our business. */
    private static final List<String> INTERESTING = List.of(".jar", ".mrpack", ".zip");

    /** How long a file must stop changing before it is called finished. */
    private static final long SETTLE_MILLIS = 1200;

    /** Nothing a browser is still writing is this old, and nothing we want is bigger. */
    private static final long MAX_BYTES = 2L * 1024L * 1024L * 1024L;

    private final Path folder;
    private final Set<String> ignore = new HashSet<>();

    private DownloadWatch(Path folder) {
        this.folder = folder;
    }

    /**
     * Starts watching, taking everything already in the folder as invisible.
     *
     * @return null when there is no folder to watch, which is not an error worth stopping over -
     *         the caller falls back to asking the player to point at the file themselves
     */
    public static DownloadWatch start() {
        Path folder = downloads();
        if (folder == null) return null;
        DownloadWatch watch = new DownloadWatch(folder);
        watch.ignore.addAll(watch.names());
        WorldPackMod.LOGGER.debug("Watching {} for a download ({} file(s) already there)",
                folder, watch.ignore.size());
        return watch;
    }

    /** The folder being watched, so a screen can tell the player where to look. */
    public Path folder() {
        return folder;
    }

    /**
     * Anything new and finished since the last call.
     *
     * <p>Returned once each: a file reported here joins the ignore list, so a screen polling this
     * every tick is handed each download exactly one time.
     */
    public List<Path> arrived() {
        List<Path> out = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (String name : names()) {
            if (ignore.contains(name)) continue;

            String lower = name.toLowerCase(Locale.ROOT);
            boolean wanted = false;
            for (String extension : INTERESTING) {
                if (lower.endsWith(extension)) wanted = true;
            }
            // Not interesting is still remembered, or an unrelated download sitting in the folder
            // would be examined again on every poll for as long as the screen is open.
            if (!wanted) {
                ignore.add(name);
                continue;
            }

            Path file = folder.resolve(name);
            try {
                if (!Files.isRegularFile(file)) continue;
                long size = Files.size(file);
                if (size <= 0 || size > MAX_BYTES) continue;
                // Still arriving. Left alone and looked at again next time rather than skipped,
                // which is the difference between "wait a moment" and "your download was ignored".
                if (now - Files.getLastModifiedTime(file).toMillis() < SETTLE_MILLIS) continue;
            } catch (IOException e) {
                continue;
            }

            ignore.add(name);
            out.add(file);
        }
        return out;
    }

    private Set<String> names() {
        Set<String> out = new HashSet<>();
        try (Stream<Path> files = Files.list(folder)) {
            files.forEach(file -> out.add(file.getFileName().toString()));
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not list {}: {}", folder, e.toString());
        }
        return out;
    }

    /**
     * Where this computer's browser downloads land.
     *
     * <p>{@code USERPROFILE/Downloads} on Windows and {@code ~/Downloads} elsewhere, which is the
     * default for every mainstream browser on all three platforms. Somebody who has moved theirs
     * gets no watching and the fallback instead, which is why the fallback has to exist.
     */
    private static Path downloads() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) return null;
        Path folder = Paths.get(home).resolve("Downloads");
        return Files.isDirectory(folder) ? folder : null;
    }
}
