package com.example.worldpack.server;

import com.example.worldpack.core.PackTransfer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Who a {@code .worldpack} exported from a server says it came from.
 *
 * <p>The client's {@code PlayerIdentity} asks the launcher and writes down what it is told, with a
 * comment saying that the answer is recorded rather than believed. A server is in the better
 * position, and this is the one place in the transfer story where that is true:
 *
 * <ul>
 *   <li>a player running the command has already been <b>authenticated by the server</b> if it is in
 *       online mode, so the name and id are the ones Mojang issued rather than the ones a launcher
 *       claimed;</li>
 *   <li>the server knows whether it is in online mode from
 *       {@link MinecraftServer#usesAuthentication()}, which is a fact about this process rather than
 *       a field in a file.</li>
 * </ul>
 *
 * <p>None of which the <em>importer</em> can verify, and that is the point worth keeping straight: a
 * stamp is provenance, not proof. Anyone can write any bytes into a zip. The stamp is there so an
 * import can say "this came from someone calling themselves X" and let a person decide, exactly as
 * {@code PackTransfer.Author.offlineName} already spells out. It is not, and must never become, an
 * authorisation check.
 */
public final class ServerIdentity {

    private ServerIdentity() {
    }

    /**
     * The operator running the command, or the server itself when the console ran it.
     *
     * @param player null for the console, which has no profile and needs none
     */
    public static PackTransfer.Author of(MinecraftServer server, ServerPlayer player) {
        boolean online = server != null && server.usesAuthentication();
        if (player == null) {
            // The console is not a person, and inventing a name for it would be worse than saying
            // so. An importer showing "server console" learns exactly as much as there is to know.
            return new PackTransfer.Author("server console", "", online);
        }
        return new PackTransfer.Author(player.getGameProfile().getName(),
                player.getGameProfile().getId() == null ? ""
                        : player.getGameProfile().getId().toString(),
                online);
    }
}
