package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Whether a jar is the build that registers a particular set of network channels.
 *
 * <h2>The one thing a server tells you about its version, without meaning to</h2>
 *
 * <p>A mod mismatch names mod ids and never versions, and that was taken for years as the end of
 * the matter: the server wants a different Numismatics, nobody can say which, go and install the
 * modpack by hand. That answer is the failure this mod exists to remove, and it was wrong anyway.
 *
 * <p>The rejection is a list of <b>channels</b>, and a channel is
 * {@code namespace:path} - {@code numismatics:vendor_configuration},
 * {@code sable:gizmo_move_sub_level}. Only the namespace was ever read, because only the mod id was
 * ever wanted. But those paths are a description of the server's build precise enough to identify
 * it: the mod registers each one from a string constant in its own class files, so the build that
 * has {@code vendor_configuration} and {@code blaze_banker_edit} and {@code open_trust_list} is the
 * build the server is running, and a build that lacks any of them is not.
 *
 * <p>So the version <em>is</em> knowable. Not by asking - nothing answers - but by fetching a
 * candidate and looking inside it. That is what this class is for, and it is the difference between
 * "install the pack yourself" and a button.
 *
 * <h2>How it looks</h2>
 *
 * <p>Every class file in the jar is decompressed and searched for the bytes of each name. Class
 * files hold their string constants as plain modified-UTF-8 in the constant pool, so a channel that
 * the code registers is a byte sequence in the file - no parsing, no bytecode library, and nothing
 * that a shading or a remap would move around.
 *
 * <p>The search ignores case, and that is not tidiness. It was measured: no build of Numismatics
 * contains the string {@code vendor_configuration} at all, and every build up to 1.0.20 contains
 * {@code VENDOR_CONFIGURATION}. Mods on Create's netcode declare their packets as enum constants
 * and derive the channel name from {@code name().toLowerCase()} at runtime, so the lower-case form
 * the server sends down the wire exists only in memory. Matching case-sensitively finds nothing,
 * for every mod written that way, which is a great many of them - and "found nothing" reads to a
 * player as "this cannot be fixed".
 *
 * <p>That measurement is also what says the whole idea works. Numismatics 1.1.0 - the build
 * installed, the one the server refused - has 7 of the 9 channels the server asked for and is
 * missing {@code vendor_container_set_content} and {@code vendor_container_set_slot}, which 1.1.0
 * renamed to {@code salepoint_*}. 1.0.20 has all nine. The rejection identified the build to the
 * release, from nothing but channel names.
 *
 * <p>Nested jars are searched too, one level down, and that is not a nicety either. Create
 * Aeronautics ships as a bundle whose {@code META-INF/jarjar/} holds {@code aeronautics},
 * {@code offroad} and {@code simulated} - three of the mods this very server named - and none of
 * them has a file of its own to look inside. Without the descent, the mods that are hardest to
 * identify by any other means are the ones that could never be identified at all.
 *
 * <h2>What it refuses to guess</h2>
 *
 * <p>A channel whose path is built at runtime cannot be found by looking for it. Item Interactions
 * registers {@code play/0} to {@code play/4} in a loop, and no jar anywhere contains the string
 * {@code play/3}. Those names are dropped rather than counted as absent - a test nothing can pass
 * would reject every build of the mod, which reads to a player as "WorldPack could not find it"
 * when the truth is "WorldPack could not ask".
 *
 * <p>What survives the filter has to match in full. A partial match is not a version: it is either
 * the build the server runs or it is a different one, and installing "nearly" is how a player ends
 * up back on the same disconnect screen having downloaded 40MB.
 */
public final class ChannelFingerprint {

    /** Nested jars are opened one level down, which is where a bundled mod lives. */
    private static final int DEPTH = 1;

    /** A guard against a hostile or broken archive, not a real limit; jars are far under this. */
    private static final long MAX_ENTRY = 64L * 1024 * 1024;

    private ChannelFingerprint() {
    }

    /**
     * The channel names worth searching for, out of everything a rejection named.
     *
     * <p>Dropped: anything with a slash, which is how a generated name looks, and anything short
     * enough to turn up by accident in an unrelated constant. What is left is the ordinary shape of
     * a hand-written channel - {@code vendor_configuration}, {@code stop_tracking_sub_level} - and
     * a jar containing all of those is not containing them by chance.
     *
     * @param channels channel paths, without the namespace
     * @return the ones a jar can be tested against, empty when none of them can
     */
    public static Set<String> testable(Collection<String> channels) {
        Set<String> out = new LinkedHashSet<>();
        for (String channel : channels) {
            if (channel == null) continue;
            String name = channel.trim().toLowerCase(Locale.ROOT);
            if (name.length() < 6) continue;
            if (name.indexOf('/') >= 0) continue;
            boolean letters = false;
            for (int i = 0; i < name.length(); i++) {
                if (Character.isLetter(name.charAt(i))) {
                    letters = true;
                    break;
                }
            }
            if (letters) out.add(name);
        }
        return out;
    }

    /**
     * Whether this jar registers every one of those channels.
     *
     * @param jar   a file on disk, which may be a bundle carrying the mod inside it
     * @param names {@link #testable} output; an empty set is never a match, because a test that
     *              checks nothing would accept the first build offered
     */
    public static boolean carries(Path jar, Set<String> names) {
        if (names.isEmpty()) return false;
        Set<String> left = new HashSet<>(names);
        try (InputStream in = Files.newInputStream(jar)) {
            look(in, left, DEPTH);
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not look inside {}: {}", jar.getFileName(),
                    e.toString());
            return false;
        }
        return left.isEmpty();
    }

    /** Searches one archive, and any archive inside it, striking names off as they are found. */
    private static void look(InputStream stream, Set<String> left, int depth) throws IOException {
        ZipInputStream zip = new ZipInputStream(stream);
        ZipEntry entry;
        while ((entry = zip.getNextEntry()) != null && !left.isEmpty()) {
            if (entry.isDirectory()) continue;
            String name = entry.getName().toLowerCase(Locale.ROOT);
            boolean nested = depth > 0 && name.endsWith(".jar");
            // Everything else that is not code is skipped: a channel name in a language file or a
            // changelog is not evidence that the code registers it.
            if (!nested && !name.endsWith(".class")) continue;

            byte[] bytes = read(zip);
            if (bytes == null) continue;
            if (nested) {
                look(new ByteArrayInputStream(bytes), left, depth - 1);
                continue;
            }
            left.removeIf(needle -> contains(bytes, needle.getBytes(StandardCharsets.US_ASCII)));
        }
    }

    /** One entry, or null when it is implausibly large. */
    private static byte[] read(ZipInputStream zip) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int got;
        while ((got = zip.read(buffer)) > 0) {
            total += got;
            if (total > MAX_ENTRY) return null;
            out.write(buffer, 0, got);
        }
        return out.toByteArray();
    }

    /**
     * Plain byte search, ignoring ASCII case.
     *
     * <p>The haystack is one class file, so nothing cleverer is worth its code. The needle is
     * already lower case, so only the haystack is folded, and only for A-Z - a channel name is
     * {@code [a-z0-9_]} by convention and by every registry that validates one, so there is no
     * character here for which a locale could disagree about what its other case is.
     */
    private static boolean contains(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || needle.length > haystack.length) return false;
        byte first = needle[0];
        int last = haystack.length - needle.length;
        outer:
        for (int i = 0; i <= last; i++) {
            if (fold(haystack[i]) != first) continue;
            for (int j = 1; j < needle.length; j++) {
                if (fold(haystack[i + j]) != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    /** One byte, lower cased if it is an ASCII letter and left alone if it is anything else. */
    private static byte fold(byte b) {
        return b >= 'A' && b <= 'Z' ? (byte) (b + ('a' - 'A')) : b;
    }
}
