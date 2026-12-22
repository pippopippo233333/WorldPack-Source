package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.PackShare;
import com.example.worldpack.net.WorldPackNet;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The server half of handing a {@code .worldpack} to a player who asked for one.
 *
 * <h2>Nothing is shared until an operator says so, by name</h2>
 *
 * <p>There is no "allow sharing" switch, because a switch like that is answered once and then
 * forgotten, and what it turns on is the ability to put executable code on other people's machines.
 * Instead an operator runs {@code /worldpack share <pack>}, which <b>takes a snapshot then and
 * there</b> — the export is built, hashed and recorded — and that exact file is what anybody gets.
 * Changing the pack afterwards does not change what is being handed out until the operator shares it
 * again, which is the property that makes "what am I actually giving people" a question with an
 * answer.
 *
 * <p>The list of shared packs lives in {@code config/worldpack/shared.txt}, one name per line, so it
 * survives a restart and can be read - or emptied - without the game running.
 *
 * <h2>Flow control is the client's job, deliberately</h2>
 *
 * <p>The server never streams. It sends a burst of {@link #BURST} chunks when asked and then stops,
 * and the client asks again. That means no tick hook, no per-transfer thread, and - the part that
 * matters - no way for a slow client to make the server buffer an unbounded amount of a file in
 * netty's outbound queue. A client that stops asking simply stops receiving, and the transfer state
 * is one small record that goes away when they disconnect.
 */
public final class PackShareServer {

    /** How many chunks one ask is worth. Eight is 2 MiB in flight, which is plenty. */
    private static final int BURST = 8;

    private static final String SHARED_FILE = "shared.txt";

    /** What each player is part-way through receiving. Cleared on disconnect. */
    private static final Map<UUID, Transfer> TRANSFERS = new ConcurrentHashMap<>();

    private record Transfer(Path file, PackShare.Offer offer) {
    }

    private PackShareServer() {
    }

    // ------------------------------------------------------------------ operator side

    /**
     * Snapshots a pack and starts offering it.
     *
     * <p>The export itself is the caller's job — it is slow, and the command that calls this has
     * already got a worker to do it on. What arrives here is a file that exists.
     *
     * @return the offer that will be handed out, or {@link PackShare.Offer#NONE} if the file is not
     *         one this will send
     */
    public static PackShare.Offer share(Path gameDir, String packName, Path file) {
        PackShare.Offer offer = PackShare.describe(file, packName);
        if (offer.isEmpty() || !offer.isSane()) return PackShare.Offer.NONE;

        Set<String> names = shared(gameDir);
        names.add(packName);
        writeShared(gameDir, names);
        WorldPackMod.LOGGER.info("'{}' is now offered to players who ask, as {} ({} MB, {} mods).",
                packName, file.getFileName(), offer.megabytes(), offer.modIds().size());
        return offer;
    }

    /** Stops offering a pack. Any transfer already under way is left to finish. */
    public static boolean unshare(Path gameDir, String packName) {
        Set<String> names = shared(gameDir);
        boolean removed = names.removeIf(n -> n.equalsIgnoreCase(packName));
        if (removed) writeShared(gameDir, names);
        return removed;
    }

    public static Set<String> shared(Path gameDir) {
        Path file = gameDir.resolve("config").resolve(WorldPackMod.MODID).resolve(SHARED_FILE);
        Set<String> names = new LinkedHashSet<>();
        if (!Files.isRegularFile(file)) return names;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String name = line.trim();
                if (!name.isEmpty()) names.add(name);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.warn("Could not read {}: {}", file, e.toString());
        }
        return names;
    }

    private static void writeShared(Path gameDir, Set<String> names) {
        Path file = gameDir.resolve("config").resolve(WorldPackMod.MODID).resolve(SHARED_FILE);
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, new ArrayList<>(names), StandardCharsets.UTF_8);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not write {}: {}", file, e.toString());
        }
    }

    // ------------------------------------------------------------------ player side

    /**
     * Answers "have you got a pack file for me?".
     *
     * <p>Sends an offer, or a sentence saying there is nothing. Never silence: a client cannot tell
     * a server that has shared nothing from a packet that went missing.
     *
     * <p>Blocking — it hashes the archive — so this runs on a worker and posts the send back.
     */
    public static void offerTo(ServerPlayer player, Path gameDir) {
        Set<String> names = shared(gameDir);
        if (names.isEmpty()) {
            send(player, PackShare.Offer.NONE,
                    "This server is not offering a pack file. An operator has to share one first.");
            return;
        }

        // The first shared pack whose file is still there. A name left in the list after somebody
        // deleted the export is a stale entry, not a reason to fail the whole request.
        for (String name : names) {
            Path file = fileFor(gameDir, name);
            PackShare.Offer offer = PackShare.describe(file, name);
            if (offer.isSane()) {
                TRANSFERS.put(player.getUUID(), new Transfer(file, offer));
                send(player, offer, "");
                return;
            }
        }
        send(player, PackShare.Offer.NONE,
                "This server has shared a pack, but its file is missing. Tell an operator.");
    }

    /**
     * Sends the next burst.
     *
     * <p>The hash is checked against the transfer this player is on, so a client that is still
     * asking about an offer the operator has since replaced gets told rather than sent halves of two
     * different files.
     */
    public static void take(ServerPlayer player, String sha1, int from) {
        Transfer transfer = TRANSFERS.get(player.getUUID());
        if (transfer == null) {
            send(player, PackShare.Offer.NONE, "Ask for the pack again - the server has forgotten.");
            return;
        }
        if (sha1 == null || !transfer.offer().sha1().equalsIgnoreCase(sha1)) {
            TRANSFERS.remove(player.getUUID());
            send(player, PackShare.Offer.NONE,
                    "The pack changed while you were downloading it. Start again.");
            return;
        }

        int chunks = transfer.offer().chunks();
        if (from < 0 || from >= chunks) return;

        WorldPackNet.ShareSender sender = WorldPackNet.shareSender();
        int last = Math.min(chunks, from + BURST);
        for (int index = from; index < last; index++) {
            byte[] data = PackShare.chunk(transfer.file(), index);
            if (data == null) {
                // The file changed or went away underneath us. Stopping is the honest answer: the
                // client's hash check would refuse the result anyway, later and more confusingly.
                TRANSFERS.remove(player.getUUID());
                send(player, PackShare.Offer.NONE, "The file could not be read to the end.");
                return;
            }
            sender.chunk(player, index, data);
        }
    }

    /** Called when a player disconnects, so a half-finished transfer is not kept for ever. */
    public static void forget(UUID player) {
        TRANSFERS.remove(player);
    }

    // ------------------------------------------------------------------ plumbing

    /** Where a shared pack's export lives. The same folder {@code /worldpack export} writes to. */
    public static Path fileFor(Path gameDir, String packName) {
        return com.example.worldpack.core.PackTransfer.exportsDir(gameDir)
                .resolve(com.example.worldpack.core.Storage.sanitise(packName)
                        + com.example.worldpack.core.PackTransfer.EXTENSION);
    }

    /** Every shared pack that still has a file, for the operator's own listing. */
    public static List<String> live(Path gameDir) {
        List<String> out = new ArrayList<>();
        for (String name : shared(gameDir)) {
            if (Files.isRegularFile(fileFor(gameDir, name))) out.add(name);
        }
        return out;
    }

    private static void send(ServerPlayer player, PackShare.Offer offer, String problem) {
        WorldPackNet.shareSender().offer(player, offer, problem);
    }

    /** Lower-cased set membership, for a name typed at a command prompt. */
    public static boolean isShared(Path gameDir, String packName) {
        String wanted = packName.toLowerCase(Locale.ROOT);
        for (String name : shared(gameDir)) {
            if (name.toLowerCase(Locale.ROOT).equals(wanted)) return true;
        }
        return false;
    }
}
