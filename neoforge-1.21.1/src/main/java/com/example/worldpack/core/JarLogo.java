package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The picture a mod ships inside its own jar.
 *
 * <h2>Why the server reads these at all</h2>
 *
 * <p>An operator looking at a server's mod list is looking at jars they do not have. {@code
 * ModLogoCache} draws a logo by opening the jar on disk, which works beautifully for a client
 * looking at its own mods folder and not at all for this: there is no local copy to open.
 *
 * <p>So the bytes travel. That is the honest cost of the only approach that covers every mod - a
 * private build, something off CurseForge, a jar that was never published anywhere - because the
 * jar is the one place the picture is guaranteed to be. Looking the mod up on Modrinth instead
 * would have cost nothing on the wire and would have been blank for exactly the mods an operator
 * most wants to identify, besides telling Modrinth the hash of everything the server runs.
 *
 * <h2>What keeps it from being expensive</h2>
 *
 * <p>Nothing here is sent unasked. The client requests one logo at a time, for rows it is actually
 * drawing, and the operator screen is paged - so a three hundred mod server sends the twenty on
 * screen, not three hundred. Anything larger than {@link #MAX_BYTES} is refused rather than
 * resized: a mod shipping a two megabyte logo is unusual enough that going without its picture is
 * a better answer than putting it on a game connection.
 *
 * <p>Read straight out of the zip with no decoding. The server has no business decoding an image -
 * it has no GPU, no texture manager and nothing to show - and handing raw bytes to the side that
 * does is both faster and one less thing that can throw on a machine nobody is sitting at.
 */
public final class JarLogo {

    private JarLogo() {
    }

    /**
     * The most a logo may be.
     *
     * <p>Matches {@code PackShare.CHUNK}, so one logo is always one packet and none of the
     * chunking, reassembly and partial-transfer handling that pack sharing needs applies here.
     * Real mod logos are a few kilobytes; this is a ceiling, not a target.
     */
    public static final int MAX_BYTES = 256 * 1024;

    /**
     * The logo bytes for a jar, or null when there are none to be had.
     *
     * <p>Null covers every ordinary reason as well as every unusual one: the mod declares no
     * {@code logoFile}, the file it declares is not in the jar, the jar is unreadable, the picture
     * is too big. None of those are worth reporting to anybody - a mod without a logo is not a
     * problem, it is most mods - so the caller draws the row without a picture and says nothing.
     */
    public static byte[] read(ModJar jar) {
        if (jar == null || jar.logoFile() == null || jar.logoFile().isBlank()) return null;
        if (!Files.isRegularFile(jar.path())) return null;

        // The path on disk may end in .disabled; the zip does not care, and a parked mod is
        // exactly one an operator is likely to be looking at.
        try (ZipFile zip = new ZipFile(jar.path().toFile())) {
            String name = jar.logoFile().startsWith("/")
                    ? jar.logoFile().substring(1)
                    : jar.logoFile();
            ZipEntry entry = zip.getEntry(name);
            if (entry == null || entry.getSize() > MAX_BYTES) return null;

            try (InputStream in = zip.getInputStream(entry)) {
                byte[] bytes = in.readAllBytes();
                if (bytes.length == 0 || bytes.length > MAX_BYTES) return null;
                // PNG only, checked by its own first eight bytes rather than by the file
                // extension. The client decodes these with NativeImage, which is STB and would
                // simply fail on anything else; refusing here means the failure is a row without
                // a picture instead of a packet sent for nothing.
                return png(bytes) ? bytes : null;
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("No usable logo in {}: {}", jar.fileName(), e.toString());
            return null;
        }
    }

    /** Whether these bytes begin with the PNG signature. */
    private static boolean png(byte[] b) {
        return b.length > 8
                && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'
                && b[4] == '\r' && b[5] == '\n' && (b[6] & 0xFF) == 0x1A && b[7] == '\n';
    }

    /**
     * Finds the jar a request names.
     *
     * <p>By file name, compared against the name with any {@code .disabled} taken off, because that
     * is what the row was labelled with. Matched against the folder rather than trusted: the name
     * arrives from a client, and resolving it as a path would let one ask for any file on the
     * server by calling it a logo.
     */
    public static ModJar find(Path gameDir, String fileName) {
        if (fileName == null || fileName.isBlank()) return null;
        String wanted = fileName.toLowerCase(Locale.ROOT);
        for (ModJar jar : ModFolderScanner.scan(gameDir)) {
            if (jar.enabledFileName().toLowerCase(Locale.ROOT).equals(wanted)) return jar;
        }
        return null;
    }
}
