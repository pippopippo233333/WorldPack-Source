package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.net.ModListing;
import com.google.gson.JsonObject;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Tells a WorldPack client every mod and network channel this server runs, on the game port.
 *
 * <h2>Why</h2>
 *
 * <p>NeoForge refuses a join in rounds: the channels the client has and the server lacks first, and
 * only once there are none, the ones the client is missing. Each round is a fix and a restart, so a
 * client that is both over and under the server's mods paid two restarts for one join. And unlike
 * Forge 1.20.1, a NeoForge server puts no mod list in the server list ping, so nothing let the
 * client see both halves at once.
 *
 * <p>This is that list. A client that has been refused asks for it, works out both rounds with the
 * loader's own rule, and fixes everything in one restart.
 *
 * <h2>How</h2>
 *
 * <p>The game port is the only port a client can be sure to reach - hosting panels open that one and
 * nothing else - so the question comes in there, as the first bytes of a connection:
 * {@link #ASK}. No Minecraft connection ever starts that way. A real one starts with the length of
 * its handshake packet, never zero, or with {@code 0xFE} for the legacy ping. So the handler at the
 * front of each new connection looks at the first read once: the question gets the answer and the
 * connection closes, anything else passes on untouched and the handler takes itself out.
 *
 * <p>Nothing here is a secret: a mod list is what every Forge server already publishes to anybody
 * who pings it. Asked of a server without WorldPack, the bytes are an empty packet, which the
 * server rejects by closing the connection - the client reads that as "no list" and carries on.
 */
public final class ModListQuery {

    /** What a client sends first. A zero-length packet, which no Minecraft client sends. */
    public static final byte[] ASK = {0, 'W', 'P', 'Q'};

    /** What starts the answer, followed by a 4-byte length and that much UTF-8 JSON. */
    public static final byte[] ANSWER = {'W', 'P', 'A', '1'};

    /** The largest answer a client accepts. A few hundred mods come to well under a tenth of this. */
    public static final int MAX_ANSWER = 1 << 20;

    private static volatile byte[] cached;

    private ModListQuery() {
    }

    /** A handler for the front of one new connection. Not sharable: it removes itself. */
    static ChannelInboundHandlerAdapter handler() {
        return new Peek();
    }

    /**
     * The answer, built once. Mods and channels are fixed for the life of the server, so there is
     * nothing to rebuild.
     */
    private static byte[] answer() {
        byte[] have = cached;
        if (have != null) return have;
        JsonObject root = new JsonObject();
        root.addProperty("protocol", 1);
        JsonObject mods = new JsonObject();
        for (Map.Entry<String, String> mod : ModListing.mods().entrySet()) {
            mods.addProperty(mod.getKey(), mod.getValue());
        }
        root.add("mods", mods);
        JsonObject channels = new JsonObject();
        for (Map.Entry<String, Boolean> channel : ModListing.channels().entrySet()) {
            channels.addProperty(channel.getKey(), channel.getValue());
        }
        root.add("channels", channels);
        have = root.toString().getBytes(StandardCharsets.UTF_8);
        cached = have;
        WorldPackMod.LOGGER.info("Mod list for WorldPack clients ready: {} mods, {} channels",
                mods.size(), channels.size());
        return have;
    }

    private static final class Peek extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof ByteBuf buf && isAsk(buf)) {
                buf.release();
                byte[] body;
                try {
                    body = answer();
                } catch (RuntimeException e) {
                    WorldPackMod.LOGGER.warn("Could not list this server's mods: {}", e.toString());
                    ctx.close();
                    return;
                }
                ByteBuf out = ctx.alloc().buffer(ANSWER.length + 4 + body.length);
                out.writeBytes(ANSWER);
                out.writeInt(body.length);
                out.writeBytes(body);
                ctx.writeAndFlush(out).addListener(ChannelFutureListener.CLOSE);
                return;
            }
            // An ordinary connection: out of the way for good, and the bytes go on unchanged.
            ctx.pipeline().remove(this);
            ctx.fireChannelRead(msg);
        }

        private static boolean isAsk(ByteBuf buf) {
            if (buf.readableBytes() < ASK.length) return false;
            int at = buf.readerIndex();
            for (int i = 0; i < ASK.length; i++) {
                if (buf.getByte(at + i) != ASK[i]) return false;
            }
            return true;
        }
    }
}
