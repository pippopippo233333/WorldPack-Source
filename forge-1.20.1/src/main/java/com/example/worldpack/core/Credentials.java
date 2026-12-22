package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * Secrets, kept outside the instance on purpose.
 *
 * <h2>Why this is not in the config folder</h2>
 *
 * <p>A CurseForge API key used to live in {@code config/worldpack-client.toml}, and WorldPack's own
 * exporter was careful never to include it - {@code PackConfigs.NEVER} lists that file by name. That
 * protection was worth exactly nothing, because <b>WorldPack's exporter is not how most modpacks are
 * made</b>. People zip up {@code mods/} and {@code config/} by hand, or let a launcher do it, and
 * every one of those routes takes the whole config folder without asking anybody's opinion. A key
 * sitting in that folder gets published the first time its owner shares the pack they built.
 *
 * <p>So it does not sit in that folder. It lives beside the launcher's own data, outside every
 * instance: {@code %APPDATA%/worldpack/} on Windows and {@code ~/.worldpack/} elsewhere. Nothing
 * that copies an instance can reach it, whoever is doing the copying and however careless they are
 * being. It is also then entered once per computer rather than once per instance, which is the
 * behaviour anybody would have expected in the first place.
 *
 * <h2>Client only</h2>
 *
 * <p>A server has no business holding one of these. The key belongs to a person, it is used to fetch
 * that person's own downloads, and a server that held one would be spending somebody's rate limit on
 * behalf of whoever asked it to. Nothing on the server side reads this class, and the file it points
 * at is under the user's home directory, which on a hosted server is not the operator's anyway.
 */
public final class Credentials {

    private Credentials() {
    }

    private static final String CURSEFORGE = "curseforge.apiKey";

    /**
     * Where the file goes.
     *
     * <p>{@code APPDATA} rather than {@code user.home} on Windows because that is where per-user
     * application data belongs and where it is picked up by profile roaming; the home directory is
     * the fallback everywhere else. Neither is inside a Minecraft instance, which is the only
     * property that actually matters here.
     */
    public static Path file() {
        String appData = System.getenv("APPDATA");
        Path base = appData != null && !appData.isBlank()
                ? Paths.get(appData).resolve("worldpack")
                : Paths.get(System.getProperty("user.home", ".")).resolve(".worldpack");
        return base.resolve("credentials.properties");
    }

    /** The player's CurseForge key, or empty when there is not one. Never null. */
    public static String curseForgeKey() {
        return read().getProperty(CURSEFORGE, "").trim();
    }

    /** Whether there is a key to use at all. */
    public static boolean hasCurseForgeKey() {
        return !curseForgeKey().isEmpty();
    }

    /** Stores the key, replacing any there was. A blank value removes it. */
    public static void setCurseForgeKey(String key) {
        Properties props = read();
        if (key == null || key.isBlank()) props.remove(CURSEFORGE);
        else props.setProperty(CURSEFORGE, key.trim());
        write(props);
    }

    /**
     * Takes a key out of the old per-instance config and puts it here.
     *
     * <p>Only when there is not one here already: the global file is the truth once it exists, and
     * an instance whose config still carries a stale key must not be able to overwrite it.
     *
     * @return true when something was moved, which is the caller's cue to blank the old setting -
     *         leaving a copy behind in {@code config/} would defeat the entire point of the move
     */
    public static boolean adopt(String legacy) {
        if (legacy == null || legacy.isBlank()) return false;
        if (hasCurseForgeKey()) return false;
        setCurseForgeKey(legacy);
        // The key itself is never logged, here or anywhere else.
        WorldPackMod.LOGGER.info("Moved your CurseForge API key out of config/worldpack-client.toml "
                + "and into {}, so that exporting or zipping this instance cannot carry it with "
                + "it. Nothing else changes.", file());
        return true;
    }

    // ------------------------------------------------------------------ the file

    private static Properties read() {
        Properties props = new Properties();
        Path path = file();
        if (!Files.isRegularFile(path)) return props;
        try (InputStream in = Files.newInputStream(path)) {
            props.load(in);
        } catch (IOException e) {
            // Deliberately does not name the file's contents. A parse failure here is either an
            // empty file or a corrupted one, and neither is worth risking a key in a log over.
            WorldPackMod.LOGGER.warn("Could not read {}: {}", path, e.toString());
        }
        return props;
    }

    private static void write(Properties props) {
        Path path = file();
        try {
            Files.createDirectories(path.getParent());
            try (OutputStream out = Files.newOutputStream(path)) {
                props.store(out, "WorldPack credentials. Keep this file to yourself.");
            }
            restrict(path);
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not write {}: {}", path, e.toString());
        }
    }

    /**
     * Owner-only, where the filesystem has an opinion.
     *
     * <p>POSIX only. Windows inherits the ACL of the user's own AppData folder, which is already
     * owner-only, and setting an explicit ACL from Java there is a great deal of code for no change
     * in outcome.
     */
    private static void restrict(Path path) {
        try {
            if (!Files.getFileStore(path).supportsFileAttributeView("posix")) return;
            Files.setPosixFilePermissions(path, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException | UnsupportedOperationException e) {
            WorldPackMod.LOGGER.debug("Could not restrict {}: {}",
                    path.getFileName().toString().toLowerCase(Locale.ROOT), e.toString());
        }
    }
}
