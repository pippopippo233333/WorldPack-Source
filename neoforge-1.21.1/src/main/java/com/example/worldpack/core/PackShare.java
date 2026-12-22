package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Handing a whole {@code .worldpack} file from a server to a client that asked for one.
 *
 * <h2>This is the one place a server supplies executable bytes, and it is built to be that</h2>
 *
 * <p>Everywhere else in WorldPack the rule is absolute: a server names files and Modrinth supplies
 * them, so the operator of any server you click on cannot put code in your {@code mods/} folder.
 * That rule has a real cost, and it is the reason this exists — a server whose modpack is not
 * entirely on Modrinth cannot be joined by that route at all, and plenty of packs contain a jar that
 * is on CurseForge, or on nobody's index, or written by the operator.
 *
 * <p>So this is the deliberate exception, and every part of its shape is about making it a decision
 * rather than a default:
 *
 * <ul>
 *   <li><b>The text comes first, and separately.</b> An {@link Offer} is a name, a size, a hash and
 *       <em>the full list of mods inside</em>. It is sent, and read, before a single byte of the
 *       archive is asked for. That is the whole point of moving the file rather than a manifest of
 *       things to install: you can see what is in it, and then you can look at the file itself.</li>
 *   <li><b>Nothing is ever pushed.</b> A server cannot start one of these. The client asks, the
 *       server offers, the client accepts, and each of those is a separate message.</li>
 *   <li><b>The file lands in {@code exports/}, not in {@code mods/}.</b> What arrives is an archive
 *       sitting on the disk. It becomes mods only by going through the ordinary import, which lists
 *       everything it would add and is the same screen a file from a friend goes through.</li>
 *   <li><b>The hash is agreed before the transfer and checked after it.</b> A file that does not
 *       match the offer it was accepted from is deleted rather than kept.</li>
 *   <li><b>Every size is bounded before anything is allocated.</b> Both the whole file and each
 *       chunk, on the way in and the way out.</li>
 * </ul>
 *
 * <p>What none of that does is make the mods inside safe. They are somebody else's programs and they
 * will run with full access to the machine, exactly as any mod does. The screen says so in those
 * words, twice, and this class refuses to be the thing that made it easy to skip reading.
 *
 * <h2>Side-agnostic on purpose</h2>
 *
 * <p>No Minecraft types, no networking, no logging beyond the mod's own logger: chunking, bounds and
 * verification only. The per-tree channels carry the bytes; what a byte is allowed to be is decided
 * here, once, so the two trees cannot drift on the half that matters.
 */
public final class PackShare {

    /**
     * How much of the file rides in one packet.
     *
     * <p>Well under the 1 MiB a custom payload may carry, and deliberately not near it: the packet
     * has a header, the connection has other traffic, and a transfer that wedges a player's
     * connection to save a few round trips is a bad trade. A 256 MiB pack is a thousand of these.
     */
    public static final int CHUNK = 256 * 1024;

    /**
     * The largest file this will move, either way.
     *
     * <p>A ceiling rather than a target. Operators who want to share a bigger pack should put it
     * somewhere a browser can fetch it; a game connection is not a file server, and the failure mode
     * of pretending otherwise is a player whose game is unplayable for ten minutes.
     */
    public static final long MAX_BYTES = 512L * 1024L * 1024L;

    /** No manifest names this many mods, and a claim that one does is not worth allocating for. */
    public static final int MAX_MODS_LISTED = 4096;

    private PackShare() {
    }

    /**
     * What a server says it has, before it is asked for any of it.
     *
     * <p>Text, entirely. This is the message a person reads and decides on, so it carries the thing
     * a decision needs — what the mods are — rather than only what a transfer needs.
     *
     * @param name   the pack's name, for display and for what the file gets called
     * @param size   the archive's length in bytes
     * @param sha1   the archive's SHA-1, agreed here and checked on arrival
     * @param modIds every mod id inside, so the list can be read before anything is accepted
     * @param worlds how many saves ride along, which is usually where the size went
     */
    public record Offer(String name, long size, String sha1, List<String> modIds, int worlds) {

        public static final Offer NONE = new Offer("", 0L, "", List.of(), 0);

        public boolean isEmpty() {
            return name.isBlank() || size <= 0 || sha1.isBlank();
        }

        /** Whether this is something we are willing to receive at all, before asking for byte one. */
        public boolean isSane() {
            return !isEmpty() && size <= MAX_BYTES && modIds.size() <= MAX_MODS_LISTED
                    && chunks() > 0;
        }

        public int chunks() {
            long n = (size + CHUNK - 1) / CHUNK;
            return n > Integer.MAX_VALUE ? -1 : (int) n;
        }

        /** Megabytes, for a sentence a person reads rather than a number a protocol uses. */
        public long megabytes() {
            return size / (1024L * 1024L);
        }
    }

    // ------------------------------------------------------------------ the offer

    /**
     * Describes a file that is about to be offered, reading its manifest for the mod list.
     *
     * <p>Blocking: it hashes the whole archive. Called on a worker, never on a server tick.
     *
     * @return the offer, or {@link Offer#NONE} if the file is missing, too big or unreadable
     */
    public static Offer describe(Path file, String name) {
        try {
            if (!Files.isRegularFile(file)) return Offer.NONE;
            long size = Files.size(file);
            if (size <= 0 || size > MAX_BYTES) {
                WorldPackMod.LOGGER.warn("{} is {} bytes, which is more than WorldPack will send "
                        + "over a game connection.", file.getFileName(), size);
                return Offer.NONE;
            }

            String sha1 = PackTransfer.sha1(file);
            if (sha1 == null || sha1.isBlank()) return Offer.NONE;

            PackTransfer.Manifest manifest = PackTransfer.manifestOf(file);
            List<String> modIds = new ArrayList<>();
            if (manifest != null) {
                for (PackTransfer.Mod mod : manifest.mods) {
                    for (String id : mod.modIds()) {
                        if (!modIds.contains(id)) modIds.add(id);
                    }
                    if (modIds.size() > MAX_MODS_LISTED) break;
                }
            }
            int worlds = manifest == null ? 0 : manifest.worlds.size();
            return new Offer(name, size, sha1.toLowerCase(Locale.ROOT), modIds, worlds);
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not describe {}: {}", file, e.toString());
            return Offer.NONE;
        }
    }

    // ------------------------------------------------------------------ sending

    /**
     * Reads one chunk of a file by index.
     *
     * <p>Positional rather than streaming, so a transfer holds no open handle between packets. A
     * server sending to four players is four independent reads of the same file, and nothing has to
     * be kept alive across ticks except an integer.
     *
     * @return the bytes, or null when the index is out of range or the read failed
     */
    public static byte[] chunk(Path file, int index) {
        if (index < 0) return null;
        long from = (long) index * CHUNK;
        try (var channel = Files.newByteChannel(file, StandardOpenOption.READ)) {
            long size = channel.size();
            if (from >= size) return null;
            int length = (int) Math.min(CHUNK, size - from);
            java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(length);
            channel.position(from);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) return null;
            }
            return buffer.array();
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not read chunk {} of {}: {}", index, file, e.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------ receiving

    /**
     * Collects an incoming file, and refuses to produce one that is not what was agreed.
     *
     * <p>Written to a {@code .part} beside the destination and moved into place only once the hash
     * matches, so a transfer that is abandoned - the server restarts, the player disconnects, the
     * connection dies - leaves something obviously unfinished rather than a {@code .worldpack} that
     * looks importable and is half a file.
     *
     * <p>Chunks must arrive in order. They do, over a single ordered channel, and a sink that
     * accepted them out of order would need to buffer an arbitrary amount of somebody else's data
     * to do it.
     */
    public static final class Sink {

        private final Path target;
        private final Path part;
        private final Offer offer;

        private OutputStream out;
        private int next;
        private long written;
        private String problem;

        public Sink(Path target, Offer offer) {
            this.target = target;
            this.part = target.resolveSibling(target.getFileName() + ".part");
            this.offer = offer;
        }

        public Offer offer() {
            return offer;
        }

        /** How far along, 0 to 1, for something to draw. */
        public float progress() {
            return offer.size() <= 0 ? 0f : Math.min(1f, (float) written / (float) offer.size());
        }

        public boolean failed() {
            return problem != null;
        }

        public String problem() {
            return problem;
        }

        /**
         * Takes one chunk.
         *
         * @return true while the transfer is still healthy; false once it has failed
         */
        public boolean accept(int index, byte[] data) {
            if (problem != null) return false;
            if (data == null || data.length == 0 || data.length > CHUNK) {
                return fail("A chunk arrived that was not a sensible size.");
            }
            if (index != next) {
                return fail("Chunks arrived out of order (wanted " + next + ", got " + index + ").");
            }
            // Bounded against the size that was agreed, not against the size being claimed now.
            if (written + data.length > offer.size()) {
                return fail("The server sent more than it offered.");
            }

            try {
                if (out == null) {
                    Files.createDirectories(part.getParent());
                    out = Files.newOutputStream(part);
                }
                out.write(data);
            } catch (IOException e) {
                return fail("Could not write " + part.getFileName() + ": " + e);
            }

            written += data.length;
            next++;
            return true;
        }

        public boolean complete() {
            return problem == null && written == offer.size();
        }

        /**
         * Closes the file, checks it, and moves it into place.
         *
         * <p>The hash check is the step that makes accepting bytes from a server survivable at all:
         * everything before it can be wrong, and this is where a file that is not the one described
         * in the offer stops being a file at all.
         *
         * @return null on success, or a sentence saying what went wrong
         */
        public String finish() {
            close();
            if (problem != null) {
                discard();
                return problem;
            }
            if (written != offer.size()) {
                discard();
                return "The transfer stopped early - " + written + " of " + offer.size() + " bytes.";
            }

            String got = PackTransfer.sha1(part);
            if (got == null || !got.equalsIgnoreCase(offer.sha1())) {
                discard();
                return "What arrived did not match what was offered. It was not kept.";
            }

            try {
                Files.createDirectories(target.getParent());
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                discard();
                return "Could not put the file in place: " + e;
            }
            return null;
        }

        /** Abandons the transfer, leaving nothing behind. Safe to call more than once. */
        public void cancel() {
            close();
            discard();
        }

        private boolean fail(String why) {
            problem = why;
            close();
            return false;
        }

        private void close() {
            if (out == null) return;
            try {
                out.close();
            } catch (IOException ignored) {
                // Nothing useful to do: the file is about to be deleted or verified either way.
            }
            out = null;
        }

        private void discard() {
            try {
                // After close(), always. On Windows deleting an open file simply fails, and the
                // half-written part would survive to confuse the next attempt.
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                WorldPackMod.LOGGER.warn("A part file could not be removed: {}", part);
            }
        }
    }

    /**
     * Where a received pack is written, under a name that cannot escape the folder.
     *
     * <p>The name came from a server, so it is treated as text somebody else chose:
     * {@link Storage#sanitise} strips everything that is not a plain file name, and a name that
     * sanitises to nothing gets a fixed one rather than an empty path.
     */
    public static Path landingPlace(Path gameDir, String name) {
        String safe = Storage.sanitise(name == null ? "" : name);
        if (safe.isBlank()) safe = "server-pack";
        return PackTransfer.exportsDir(gameDir).resolve(safe + PackTransfer.EXTENSION);
    }

    /** Reads a stream fully with a hard ceiling, for callers that must not trust a length. */
    public static byte[] readBounded(InputStream in, int max) throws IOException {
        byte[] buffer = new byte[Math.min(max, 64 * 1024)];
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int read;
        while ((read = in.read(buffer)) > 0) {
            if (out.size() + read > max) throw new IOException("Larger than " + max + " bytes.");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
