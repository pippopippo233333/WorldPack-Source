package com.example.worldpack.net;

import com.example.worldpack.core.PackShare;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/**
 * A pack file offer, and the file itself, on the wire.
 *
 * <h2>Everything read has a limit, and here it matters more than anywhere else</h2>
 *
 * <p>{@link UiCodec} bounds the client-to-server direction because a client is anybody. This codec
 * bounds <b>both</b> directions, because the server-to-client direction is the one carrying an
 * archive full of executable code, and every number in it - the size, the chunk count, the length of
 * a chunk, the number of mod ids - is a number the sender chose. An allocation sized by somebody
 * else's integer is how one packet becomes an out-of-memory error, and a length that disagrees with
 * the offer already accepted is how a transfer becomes a different file than the one that was
 * agreed to.
 *
 * <p>So the reads here are deliberately dull: a cap on every string, a cap on every list, and a
 * chunk that cannot be longer than {@link PackShare#CHUNK} no matter what its header says. What
 * survives all of that is still only <em>plausible</em> - the hash check in {@link PackShare.Sink}
 * is what makes it correct.
 *
 * <p>Shared byte for byte between the trees, like {@link UiCodec}, so the two ends cannot drift on
 * the half of the protocol that decides what is safe to allocate.
 */
public final class ShareCodec {

    private static final int MAX_NAME = 128;
    private static final int MAX_HASH = 64;
    private static final int MAX_ID = 128;
    private static final int MAX_REASON = 256;

    private ShareCodec() {
    }

    /**
     * What the server answered: a pack it will hand over, or a sentence saying why not.
     *
     * <p>One message rather than two, because "there is nothing for you" is an answer and not an
     * error - a server that simply has not shared anything is the ordinary case, and a client that
     * gets no reply at all cannot tell that from a lost packet.
     */
    public record Offered(PackShare.Offer offer, String problem) {
    }

    public static void writeOffer(FriendlyByteBuf buf, PackShare.Offer offer, String problem) {
        boolean has = offer != null && !offer.isEmpty();
        buf.writeBoolean(has);
        buf.writeUtf(problem == null ? "" : problem, MAX_REASON);
        if (!has) return;

        buf.writeUtf(offer.name(), MAX_NAME);
        buf.writeLong(offer.size());
        buf.writeUtf(offer.sha1(), MAX_HASH);
        buf.writeVarInt(offer.worlds());
        // Capped on the way out as well as in. A server with a corrupt manifest should send a short
        // list rather than a packet the other end will refuse.
        List<String> ids = offer.modIds();
        int count = Math.min(ids.size(), PackShare.MAX_MODS_LISTED);
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) buf.writeUtf(ids.get(i), MAX_ID);
    }

    public static Offered readOffer(FriendlyByteBuf buf) {
        boolean has = buf.readBoolean();
        String problem = buf.readUtf(MAX_REASON);
        if (!has) return new Offered(PackShare.Offer.NONE, problem);

        String name = buf.readUtf(MAX_NAME);
        long size = buf.readLong();
        String sha1 = buf.readUtf(MAX_HASH);
        int worlds = buf.readVarInt();

        int count = buf.readVarInt();
        // Clamped before the loop, never after. Reading count entries first and then deciding they
        // were too many is doing the expensive thing before the cheap check.
        if (count < 0 || count > PackShare.MAX_MODS_LISTED) {
            return new Offered(PackShare.Offer.NONE, "That server's answer was malformed.");
        }
        List<String> ids = new ArrayList<>(Math.min(count, 256));
        for (int i = 0; i < count; i++) ids.add(buf.readUtf(MAX_ID));

        if (size < 0 || size > PackShare.MAX_BYTES || worlds < 0) {
            return new Offered(PackShare.Offer.NONE, "That server offered something implausible.");
        }
        return new Offered(new PackShare.Offer(name, size, sha1, List.copyOf(ids), worlds), problem);
    }

    // ------------------------------------------------------------------ the ask

    /**
     * "Send me chunks from here."
     *
     * <p>The hash goes with it so a server can tell that the client is still talking about the
     * offer it accepted, rather than one from before an operator re-shared the pack. A transfer
     * that silently switched files halfway through would produce an archive whose hash matches
     * nothing and whose contents are two halves of different packs.
     */
    public static void writeTake(FriendlyByteBuf buf, String sha1, int from) {
        buf.writeUtf(sha1 == null ? "" : sha1, MAX_HASH);
        buf.writeVarInt(Math.max(0, from));
    }

    public record Take(String sha1, int from) {
    }

    public static Take readTake(FriendlyByteBuf buf) {
        String sha1 = buf.readUtf(MAX_HASH);
        int from = buf.readVarInt();
        return new Take(sha1, Math.max(0, from));
    }

    // ------------------------------------------------------------------ the bytes

    public static void writeChunk(FriendlyByteBuf buf, int index, byte[] data) {
        buf.writeVarInt(index);
        buf.writeVarInt(data.length);
        buf.writeBytes(data);
    }

    /** A chunk with a null body is one that failed to read; the receiver treats it as an end. */
    public record Chunk(int index, byte[] data) {
    }

    public static Chunk readChunk(FriendlyByteBuf buf) {
        int index = buf.readVarInt();
        int length = buf.readVarInt();
        // The cap that matters. Without it the length prefix is an allocation request from
        // whoever is on the other end of the socket.
        if (index < 0 || length <= 0 || length > PackShare.CHUNK) return new Chunk(-1, null);
        if (buf.readableBytes() < length) return new Chunk(-1, null);
        byte[] data = new byte[length];
        buf.readBytes(data);
        return new Chunk(index, data);
    }
}
