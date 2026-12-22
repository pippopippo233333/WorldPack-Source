package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.socket.SocketChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.server.MinecraftServer;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Makes this server close a refused connection with a FIN instead of a reset, so the client gets
 * to read why it was refused.
 *
 * <h2>The rejection nobody received</h2>
 *
 * <p>When a join is refused - NeoForge's channel check, most often - the server sends the reasons,
 * sends the disconnect, stops reading ({@code Connection.setReadOnly}) and closes. Anything the
 * client sent after that point is still sitting unread in the server's socket, and a Linux kernel
 * closing a socket with unread data answers with a <b>reset</b>, not a FIN. A Windows client that
 * receives a reset throws away whatever it had received but not yet read - which is the list of
 * reasons, and the disconnect itself. The player gets "Connection reset", and WorldPack, which
 * builds every fix from that list, gets nothing. On a LAN it lost five joins out of six.
 *
 * <p>So a close is turned into a half-close: the output side is shut once everything written has
 * gone (a FIN after the data, which the client reads in full), anything still arriving is read and
 * dropped so nothing is left unread, and the socket itself is closed when the client hangs up, or
 * after {@link #LINGER_SECONDS} at the latest.
 *
 * <h2>What this does not change</h2>
 *
 * <p>The promise of the close is completed at once, exactly as before, so nothing waiting on it
 * blocks - vanilla waits on it from the server thread. The only visible difference is that the
 * connection leaves the server's list up to that many seconds later. It does nothing for a server
 * without WorldPack; that case is the client's retry ({@code ClientEvents}).
 *
 * <p>Installed by reflection, because the listener's channel list is private. Every failure is a
 * log line and the old behaviour, never a server that will not start.
 */
public final class GracefulClose {

    /** The longest a refused connection is kept half-open waiting for the client to hang up. */
    private static final int LINGER_SECONDS = 3;

    private static final String NAME = "worldpack_graceful_close";

    private GracefulClose() {
    }

    /** Adds the handler to every connection this server accepts from now on. */
    public static void install(MinecraftServer server) {
        try {
            Object listener = server.getConnection();
            if (listener == null) return;
            int installed = 0;
            for (Field field : listener.getClass().getDeclaredFields()) {
                if (!List.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                if (!(field.get(listener) instanceof List<?> list)) continue;
                synchronized (list) {
                    for (Object one : list) {
                        if (!(one instanceof ChannelFuture future)) continue;
                        Channel channel = future.channel();
                        if (channel.pipeline().get(NAME) != null) continue;
                        channel.pipeline().addFirst(NAME, new Acceptor());
                        installed++;
                    }
                }
            }
            if (installed == 0) {
                WorldPackMod.LOGGER.debug("No listening channel found; refused joins close as before.");
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            WorldPackMod.LOGGER.debug("Could not install the graceful close: {}", e.toString());
        }
    }

    /** On the listening socket: every accepted connection passes through here as a message. */
    private static final class Acceptor extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof SocketChannel child) {
                try {
                    child.pipeline().addFirst(NAME, new HalfClose());
                    // In front of that: the mod list question is answered before anything else
                    // sees the bytes. See ModListQuery.
                    child.pipeline().addFirst("worldpack_query", ModListQuery.handler());
                } catch (RuntimeException e) {
                    // A name clash or a pipeline that refuses: this connection closes as before.
                }
            }
            ctx.fireChannelRead(msg);
        }

        @Override
        public boolean isSharable() {
            return true;
        }
    }

    /** On one connection, nearest the socket: sees inbound data first and a close last. */
    private static final class HalfClose extends ChannelDuplexHandler {
        private boolean closing;

        @Override
        public void close(ChannelHandlerContext ctx, ChannelPromise promise) throws Exception {
            Channel channel = ctx.channel();
            if (closing || !(channel instanceof SocketChannel socket) || !socket.isActive()
                    || socket.isOutputShutdown()) {
                super.close(ctx, promise);
                return;
            }
            closing = true;
            promise.trySuccess();
            channel.config().setAutoRead(true);
            socket.shutdownOutput().addListener(done -> ctx.executor().schedule(
                    () -> { ctx.close(); }, LINGER_SECONDS, TimeUnit.SECONDS));
            channel.read();
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (closing) {
                // Read so the kernel holds nothing unread at the close, and dropped so nothing
                // above acts on a connection that is already over.
                ReferenceCountUtil.release(msg);
                return;
            }
            ctx.fireChannelRead(msg);
        }

        @Override
        public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
            if (closing && evt instanceof io.netty.channel.socket.ChannelInputShutdownEvent) {
                ctx.close();
                return;
            }
            super.userEventTriggered(ctx, evt);
        }
    }
}
