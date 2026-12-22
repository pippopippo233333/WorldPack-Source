package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.PackShare;
import com.example.worldpack.net.WorldPackNet;

import java.nio.file.Path;

/**
 * The client half of receiving a {@code .worldpack} from a server.
 *
 * <h2>Two states and nothing else</h2>
 *
 * <p>There is one offer at a time and one transfer at a time, held here rather than on a screen,
 * because a screen can be closed and a transfer that dies when somebody presses Escape is a transfer
 * that will be restarted from zero over and over. The screen reads this and draws it.
 *
 * <h2>Accepting is a separate act from being offered</h2>
 *
 * <p>{@link #offered} only records. Nothing is written, nothing is asked for, and no byte of the
 * archive is requested until {@link #accept} is called — which happens on the second press of a
 * button whose warning says, in those words, that mods are programs. A server can put an offer in
 * front of somebody; it cannot make them take it.
 *
 * <h2>The client drives the transfer</h2>
 *
 * <p>Chunks arrive in bursts because the client asks for bursts. When one runs out, {@link #chunk}
 * asks for the next, which means the pace is set by how fast this end can write to disk rather than
 * by how fast the server can push - and a client that stops asking simply stops receiving.
 */
public final class PackShareClient {

    /** Matches the server's burst, so one ask is answered by exactly one run of chunks. */
    private static final int BURST = 8;

    private static volatile PackShare.Offer offer = PackShare.Offer.NONE;
    private static volatile String problem = "";
    private static volatile PackShare.Sink sink;
    private static volatile Path landed;
    private static volatile String finished;

    /** How the client sends its "send me more" back. Installed by the per-tree channel. */
    public interface Asker {
        void take(String sha1, int from);
    }

    private static volatile Asker asker = (sha1, from) -> {
    };

    /**
     * Opens the screen that shows an offer.
     *
     * <p>Installed rather than called by name, so that this class - which the server side reaches
     * through {@link WorldPackNet} - never mentions a screen. A dedicated server loading a client
     * class is the failure mode the whole net layer is arranged around.
     */
    private static volatile Runnable opener = () -> {
    };

    private PackShareClient() {
    }

    public static void installAsker(Asker how) {
        asker = how;
    }

    public static void installOpener(Runnable how) {
        opener = how;
    }

    /**
     * Wires this into the shared net layer.
     *
     * <p>Called from the client entrypoint, which is the only place allowed to hand a client
     * implementation to {@link WorldPackNet}.
     */
    public static void install() {
        WorldPackNet.installShareClient(new WorldPackNet.ShareClient() {
            @Override
            public void offered(PackShare.Offer what, String why) {
                PackShareClient.offered(what, why);
            }

            @Override
            public void chunk(int index, byte[] data) {
                PackShareClient.chunk(index, data);
            }
        });
    }

    // ------------------------------------------------------------------ state

    public static PackShare.Offer offer() {
        return offer;
    }

    public static String problem() {
        return problem;
    }

    public static boolean receiving() {
        return sink != null;
    }

    public static float progress() {
        PackShare.Sink current = sink;
        return current == null ? 0f : current.progress();
    }

    /** Where the file ended up, once it did. Null until then. */
    public static Path landed() {
        return landed;
    }

    /** The sentence to show when a transfer has ended, one way or the other. */
    public static String finished() {
        return finished;
    }

    // ------------------------------------------------------------------ incoming

    static void offered(PackShare.Offer what, String why) {
        // A new offer cancels whatever was in flight. The alternative is two sinks writing to one
        // file, and the offer that arrived is the more recent statement of what the server has.
        cancel();
        problem = why == null ? "" : why;
        offer = what == null ? PackShare.Offer.NONE : what;
        finished = null;
        landed = null;

        if (!offer.isEmpty() && !offer.isSane()) {
            problem = "That server offered a file WorldPack will not accept - too big, or malformed.";
            offer = PackShare.Offer.NONE;
        }

        // Shown even when there is nothing on offer. The player asked a question and a screen that
        // only appears on success leaves "did that do anything?" as the answer to the other case.
        opener.run();
    }

    /**
     * Starts taking the file.
     *
     * <p>Called from the screen's second press and nowhere else.
     */
    public static void accept(Path gameDir) {
        if (offer.isEmpty() || !offer.isSane() || sink != null) return;
        landed = PackShare.landingPlace(gameDir, offer.name());
        sink = new PackShare.Sink(landed, offer);
        finished = null;
        asker.take(offer.sha1(), 0);
    }

    static void chunk(int index, byte[] data) {
        PackShare.Sink current = sink;
        if (current == null) return;

        if (!current.accept(index, data)) {
            finished = current.problem();
            current.cancel();
            sink = null;
            WorldPackMod.LOGGER.warn("Pack transfer failed: {}", finished);
            return;
        }

        if (current.complete()) {
            String trouble = current.finish();
            sink = null;
            if (trouble == null) {
                finished = "Saved to exports/" + landed.getFileName()
                        + ". Import it from the pack list to see what is inside.";
                WorldPackMod.LOGGER.info("Received a pack file: {}", landed);
            } else {
                finished = trouble;
                landed = null;
                WorldPackMod.LOGGER.warn("Pack transfer refused: {}", trouble);
            }
            return;
        }

        // The end of a burst, so ask for the next one. Worked out from the index rather than kept
        // as a counter: a duplicate or a re-sent chunk then cannot leave the two ends disagreeing
        // about whose turn it is.
        if ((index + 1) % BURST == 0) asker.take(offer.sha1(), index + 1);
    }

    /** Abandons any transfer, leaving no part file behind. */
    public static void cancel() {
        PackShare.Sink current = sink;
        sink = null;
        if (current != null) current.cancel();
    }

    /** Called when the player leaves a server, so nothing is carried to the next one. */
    public static void forget() {
        cancel();
        offer = PackShare.Offer.NONE;
        problem = "";
        finished = null;
        landed = null;
    }
}
