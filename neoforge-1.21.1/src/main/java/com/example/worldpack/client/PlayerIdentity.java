package com.example.worldpack.client;

import com.example.worldpack.core.PackTransfer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;

import java.util.UUID;

/**
 * Who is playing, for the one purpose of stamping an export with a name.
 *
 * <p>Lives on the client side of the mod because {@code core} has no business reaching for
 * {@link Minecraft}, and because there is exactly one caller.
 *
 * <p><b>Only the profile name and id are ever read.</b> {@link User} also holds the session access
 * token, and an export is a file made to be handed to other people — the same reason the relaunch
 * command goes to the helper on stdin and never to disk. Nothing in this class touches
 * {@code getAccessToken}, and nothing added to it should.
 */
public final class PlayerIdentity {

    private PlayerIdentity() {
    }

    /**
     * The current player, or {@code null} when the game cannot say who that is.
     *
     * <p>Null is a normal answer, not a failure: an export made without one simply records no
     * author, which is the same state every export written before 0.2.12 is in.
     */
    public static PackTransfer.Author local() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return null;
        User user = mc.getUser();
        if (user == null) return null;

        String name = user.getName();
        if (name == null || name.isBlank()) return null;

        UUID id = user.getProfileId();
        // What the launcher says, recorded as a claim. The importing side re-derives the offline
        // id from the name rather than taking this at face value, because a launcher that lets you
        // pick your own username will happily say "msa" too.
        boolean online = user.getType() != User.Type.LEGACY;
        return new PackTransfer.Author(name, id == null ? "" : id.toString(), online);
    }
}
