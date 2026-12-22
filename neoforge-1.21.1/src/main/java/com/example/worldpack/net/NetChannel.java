package com.example.worldpack.net;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.protocol.configuration.ServerConfigurationPacketListener;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import com.example.worldpack.core.PackShare;

/**
 * The NeoForge half of the operator-menu channel.
 *
 * <p>One of the two files in WorldPack that genuinely cannot be shared between the trees: NeoForge
 * 1.21.1 registers typed {@code CustomPacketPayload}s through a {@code PayloadRegistrar}, while
 * Forge 1.20.1 builds a {@code SimpleChannel} out of indexed messages and version predicates. The
 * wire format itself <em>is</em> shared — every byte is written and read by {@link UiCodec} — so
 * what differs is only the plumbing that carries it.
 *
 * <h2>{@code optional()} is not a nicety</h2>
 *
 * <p>Without it, a modded client that does not have WorldPack is <b>refused</b>: NeoForge fails
 * negotiation when either side has a non-optional channel the other lacks. Installing WorldPack on a
 * server would stop everyone else joining, which is a spectacularly worse bug than the missing menu
 * it was meant to fix.
 *
 * <p>The registrar's version is {@link WorldPackNet#PROTOCOL} for the reason spelled out there: a
 * <em>present</em> channel whose version differs also fails negotiation, so putting the mod version
 * here would turn every WorldPack update into a lockout.
 *
 * <h2>Handlers run on the main thread</h2>
 *
 * <p>{@code HandlerThread.MAIN} is the registrar's default, so an action handler is already on the
 * server thread by the time it runs — which it must be, since it opens containers, writes files and
 * can start a server shutdown.
 */
public final class NetChannel {

    private NetChannel() {
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(WorldPackMod.MODID, path);
    }

    /** Client to server, once per join: "I have WorldPack, and this is which one." */
    public record HelloPayload(String version) implements CustomPacketPayload {
        public static final Type<HelloPayload> TYPE = new Type<>(id(WorldPackNet.HELLO));
        public static final StreamCodec<FriendlyByteBuf, HelloPayload> CODEC = StreamCodec.of(
                (buf, payload) -> buf.writeUtf(payload.version(), 64),
                buf -> new HelloPayload(buf.readUtf(64)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Server to client: the mods this server is running, id and version, tab separated.
     *
     * <p>It exists because the loader's own checks do not fire for a mod that registers no channel
     * and no required content - the client joins, and whatever the mod adds is quietly missing -
     * and because NeoForge's status ping carries a mod count without any names. This is the one
     * message where both ends are known to speak.
     *
     * <p>Sent twice over, at two moments: once at the start of the configuration phase, where it
     * beats everything that can end a join badly, and once in answer to the hello for a client that
     * has no configuration-phase channel for it. See {@link #onConfiguring}.
     */
    public record ModsPayload(java.util.List<String> mods) implements CustomPacketPayload {
        public static final Type<ModsPayload> TYPE = new Type<>(id(WorldPackNet.MODS));
        public static final StreamCodec<FriendlyByteBuf, ModsPayload> CODEC = StreamCodec.of(
                (buf, payload) -> {
                    java.util.List<String> mods = payload.mods();
                    int count = Math.min(mods.size(), WorldPackNet.MAX_MODS);
                    buf.writeVarInt(count);
                    for (int i = 0; i < count; i++) {
                        buf.writeUtf(mods.get(i), WorldPackNet.MAX_MOD_ENTRY);
                    }
                },
                buf -> {
                    // Bounded before anything is allocated: the count is a number somebody else
                    // sent, and readUtf's own limit is the second half of the same rule.
                    int count = Math.min(buf.readVarInt(), WorldPackNet.MAX_MODS);
                    java.util.List<String> mods = new java.util.ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        mods.add(buf.readUtf(WorldPackNet.MAX_MOD_ENTRY));
                    }
                    return new ModsPayload(mods);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server to client: draw this, or close if there is none. */
    public record ScreenPayload(Screen screen) implements CustomPacketPayload {
        public static final Type<ScreenPayload> TYPE = new Type<>(id(WorldPackNet.SCREEN));
        public static final StreamCodec<FriendlyByteBuf, ScreenPayload> CODEC = StreamCodec.of(
                (buf, payload) -> UiCodec.writeScreen(buf, payload.screen()),
                buf -> new ScreenPayload(UiCodec.readScreen(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server: somebody clicked something. */
    public record ActionPayload(UiCodec.Action action) implements CustomPacketPayload {
        public static final Type<ActionPayload> TYPE = new Type<>(id(WorldPackNet.ACTION));
        public static final StreamCodec<FriendlyByteBuf, ActionPayload> CODEC = StreamCodec.of(
                (buf, payload) -> UiCodec.writeAction(buf, payload.action()),
                buf -> new ActionPayload(UiCodec.readAction(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /*
     * The pack-file messages, added after the fact and deliberately not a protocol bump.
     *
     * <p>{@link WorldPackNet#PROTOCOL} is what both ends must agree on to connect at all, so
     * bumping it locks every client that has not updated out of the server. New message indices do
     * not need one: an old client never sends a take and therefore never receives a chunk, and the
     * shape of every message that already existed is untouched.
     */
    /** Server to client: here is what I have, or why I have not. */
    public record ShareOfferPayload(PackShare.Offer offer, String problem)
            implements CustomPacketPayload {
        public static final Type<ShareOfferPayload> TYPE = new Type<>(id("share_offer"));
        public static final StreamCodec<FriendlyByteBuf, ShareOfferPayload> CODEC = StreamCodec.of(
                (buf, payload) -> ShareCodec.writeOffer(buf, payload.offer(), payload.problem()),
                buf -> {
                    ShareCodec.Offered read = ShareCodec.readOffer(buf);
                    return new ShareOfferPayload(read.offer(), read.problem());
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server: send me a burst starting here. */
    public record ShareTakePayload(String sha1, int from) implements CustomPacketPayload {
        public static final Type<ShareTakePayload> TYPE = new Type<>(id("share_take"));
        public static final StreamCodec<FriendlyByteBuf, ShareTakePayload> CODEC = StreamCodec.of(
                (buf, payload) -> ShareCodec.writeTake(buf, payload.sha1(), payload.from()),
                buf -> {
                    ShareCodec.Take read = ShareCodec.readTake(buf);
                    return new ShareTakePayload(read.sha1(), read.from());
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server to client: part of the file. */
    public record ShareChunkPayload(int index, byte[] data) implements CustomPacketPayload {
        public static final Type<ShareChunkPayload> TYPE = new Type<>(id("share_chunk"));
        public static final StreamCodec<FriendlyByteBuf, ShareChunkPayload> CODEC = StreamCodec.of(
                (buf, payload) -> ShareCodec.writeChunk(buf, payload.index(), payload.data()),
                buf -> {
                    ShareCodec.Chunk read = ShareCodec.readChunk(buf);
                    return new ShareChunkPayload(read.index(), read.data());
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client to server: send me the picture inside this jar. */
    public record LogoTakePayload(String file) implements CustomPacketPayload {
        public static final Type<LogoTakePayload> TYPE = new Type<>(id("logo_take"));
        public static final StreamCodec<FriendlyByteBuf, LogoTakePayload> CODEC = StreamCodec.of(
                (buf, payload) -> buf.writeUtf(payload.file(), WorldPackNet.MAX_MOD_ENTRY),
                buf -> new LogoTakePayload(buf.readUtf(WorldPackNet.MAX_MOD_ENTRY)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Server to client: the picture, whole. Capped so it is always one packet. */
    public record LogoPayload(String file, byte[] data) implements CustomPacketPayload {
        public static final Type<LogoPayload> TYPE = new Type<>(id("logo"));
        public static final StreamCodec<FriendlyByteBuf, LogoPayload> CODEC = StreamCodec.of(
                (buf, payload) -> {
                    buf.writeUtf(payload.file(), WorldPackNet.MAX_MOD_ENTRY);
                    buf.writeByteArray(payload.data());
                },
                buf -> new LogoPayload(buf.readUtf(WorldPackNet.MAX_MOD_ENTRY),
                        buf.readByteArray(com.example.worldpack.core.JarLogo.MAX_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * Registered from whichever entrypoint is running, on the mod event bus.
     *
     * <p>Both sides call it, and both must: a channel only exists if both ends declare it.
     */
    public static void register(RegisterPayloadHandlersEvent event) {
        // optional(): a client without WorldPack must still be able to join. See the class comment.
        PayloadRegistrar registrar = event.registrar(WorldPackNet.PROTOCOL).optional();

        registrar.playToServer(HelloPayload.TYPE, HelloPayload.CODEC, NetChannel::onHello);
        registrar.playToServer(ActionPayload.TYPE, ActionPayload.CODEC, NetChannel::onAction);
        registrar.playToClient(ScreenPayload.TYPE, ScreenPayload.CODEC, NetChannel::onScreen);
        // Both phases, and that is the whole of the fix for a join that dies before the play
        // phase. See onConfiguring below; the handler tells the two apart by the protocol it
        // arrived on. Registering the same id in the configuration phase as well is not a protocol
        // change - a client that only has it in the play phase is an optional channel the server
        // simply does not use, which is what optional() is for.
        registrar.commonToClient(ModsPayload.TYPE, ModsPayload.CODEC, NetChannel::onMods);

        registrar.playToServer(ShareTakePayload.TYPE, ShareTakePayload.CODEC,
                NetChannel::onShareTake);
        registrar.playToClient(ShareOfferPayload.TYPE, ShareOfferPayload.CODEC,
                NetChannel::onShareOffer);
        registrar.playToServer(LogoTakePayload.TYPE, LogoTakePayload.CODEC,
                NetChannel::onLogoTake);
        registrar.playToClient(LogoPayload.TYPE, LogoPayload.CODEC, NetChannel::onLogo);

        registrar.playToClient(ShareChunkPayload.TYPE, ShareChunkPayload.CODEC,
                NetChannel::onShareChunk);

        WorldPackNet.installServer(NetChannel::sendScreen, NetChannel::hasChannel);
        WorldPackNet.installLogoServer((player, file, data) -> {
            if (!hasChannel(player)) return;
            PacketDistributor.sendToPlayer(player, new LogoPayload(file, data));
        });
        WorldPackNet.installShareServer(new WorldPackNet.ShareSender() {
            @Override
            public void offer(ServerPlayer player, PackShare.Offer offer, String problem) {
                if (!hasChannel(player)) return;
                PacketDistributor.sendToPlayer(player, new ShareOfferPayload(offer, problem));
            }

            @Override
            public void chunk(ServerPlayer player, int index, byte[] data) {
                if (!hasChannel(player)) return;
                PacketDistributor.sendToPlayer(player, new ShareChunkPayload(index, data));
            }
        });
    }

    // ------------------------------------------------------------------ server

    /**
     * Sends this server's mod list at the earliest moment the client can be told anything.
     *
     * <h2>Why here and not from a configuration task</h2>
     *
     * <p>{@code RegisterConfigurationTasksEvent} is fired from {@code addOptionalTasks()}, which
     * runs after vanilla's registry sync has been <em>queued</em> but before the first task is
     * <em>started</em>. So a payload sent from this handler is on the wire ahead of every
     * configuration task, while a task registered here would be run after them - and after is too
     * late, because the registry sync is one of the things that ends the connection. The list has to
     * beat the failure it is meant to explain.
     *
     * <p>What it buys, in the order a player meets them:
     *
     * <ul>
     *   <li><b>The registry disconnect</b> - "the server sent registries with unknown keys" - now
     *       arrives at a client that already knows the server's whole mod list, so the offer covers
     *       every missing mod rather than only the ones that registered content.</li>
     *   <li><b>{@code Invalid player data}</b>, which a mod's login payload causes and which names
     *       nothing at all. It used to be one blank screen per offending mod, each teaching the
     *       player nothing. Now the answer is already in hand when it appears.</li>
     * </ul>
     *
     * <p>Not a cure for the loader's own channel-mismatch screen: that one is decided during
     * negotiation, before the configuration phase starts, and there is no point earlier than this
     * to send from.
     *
     * <p>Guarded by {@code hasChannel}, so a client without WorldPack - or an older one that only
     * registered this for the play phase - gets nothing rather than a payload it cannot read.
     */
    public static void onConfiguring(RegisterConfigurationTasksEvent event) {
        ServerConfigurationPacketListener listener = event.getListener();
        if (!listener.hasChannel(ModsPayload.TYPE)) return;
        listener.send(new ModsPayload(ourMods()));
    }

    private static void onHello(HelloPayload payload, IPayloadContext context) {
        if (context.player() instanceof ServerPlayer player) {
            WorldPackNet.noteHello(player, payload.version());
            // Still answered here, and now as the fallback rather than the only delivery: a client
            // that did not get the configuration-phase copy - an older build, whose channel for it
            // exists only in the play phase - gets the list the moment it says hello, exactly as
            // before. The client ignores whichever copy is second. See JoinFix#serverToldUs.
            PacketDistributor.sendToPlayer(player, new ModsPayload(ourMods()));
        }
    }

    /**
     * What this side is running, as the wire wants it.
     *
     * <p>Asked of the loader rather than of {@code mods/}: what a server <em>has on disk</em> and
     * what it is <em>running</em> are different lists, and only the second one is worth sending.
     */
    private static java.util.List<String> ourMods() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (net.neoforged.neoforgespi.language.IModInfo info
                : net.neoforged.fml.ModList.get().getMods()) {
            // Skipped: a jar with no code and no assets is a datapack in a mod's clothing. The
            // client cannot see any difference whether it has it or not, so naming it is telling
            // somebody they are missing something that would change nothing. See ClientContent.
            if (!com.example.worldpack.core.ClientContent.affectsClient(
                    info.getOwningFile().getFile().getFilePath())) {
                continue;
            }
            out.add(WorldPackNet.modEntry(info.getModId(), String.valueOf(info.getVersion()),
                    info.getDisplayName()));
            if (out.size() >= WorldPackNet.MAX_MODS) break;
        }
        return out;
    }

    private static void onLogoTake(LogoTakePayload payload, IPayloadContext context) {
        if (context.player() instanceof ServerPlayer player) {
            WorldPackNet.handleLogoRequest(player, payload.file());
        }
    }

    private static void onLogo(LogoPayload payload, IPayloadContext context) {
        WorldPackNet.logoOnClient(payload.file(), payload.data());
    }

    /** Called from the client side to ask for one mod's picture. */
    public static void sendLogoTake(String file) {
        net.neoforged.neoforge.network.PacketDistributor.sendToServer(new LogoTakePayload(file));
    }

    private static void onAction(ActionPayload payload, IPayloadContext context) {
        if (context.player() instanceof ServerPlayer player) {
            WorldPackNet.handleAction(player, payload.action());
        }
    }

    private static void onShareTake(ShareTakePayload payload, IPayloadContext context) {
        if (context.player() instanceof ServerPlayer player) {
            com.example.worldpack.server.PackShareServer.take(player, payload.sha1(),
                    payload.from());
        }
    }

    private static void sendScreen(ServerPlayer player, Screen screen) {
        if (!hasChannel(player)) return;
        PacketDistributor.sendToPlayer(player, new ScreenPayload(screen));
    }

    private static boolean hasChannel(ServerPlayer player) {
        return player.connection.hasChannel(ScreenPayload.TYPE);
    }

    // ------------------------------------------------------------------ client

    /**
     * Handed straight to the holder, which is the whole point.
     *
     * <p>This method runs on a client, but it names no client class — the screen is opened by
     * whatever the client entrypoint installed. Registration above runs on <b>both</b> sides, and a
     * client class named in a body a server executes is enough for the verifier to try to load it.
     */
    private static void onScreen(ScreenPayload payload, IPayloadContext context) {
        WorldPackNet.openOnClient(payload.screen());
    }

    private static void onMods(ModsPayload payload, IPayloadContext context) {
        // The phase is the difference that matters. In the configuration phase there is no player
        // yet and the connection may still fail, so the list is taken down quietly; in the play
        // phase the player is standing in the world and can be told.
        if (context.protocol() == net.minecraft.network.ConnectionProtocol.CONFIGURATION) {
            WorldPackNet.modsEarlyOnClient(payload.mods());
        } else {
            WorldPackNet.modsOnClient(payload.mods());
        }
    }

    private static void onShareOffer(ShareOfferPayload payload, IPayloadContext context) {
        WorldPackNet.offerOnClient(payload.offer(), payload.problem());
    }

    private static void onShareChunk(ShareChunkPayload payload, IPayloadContext context) {
        WorldPackNet.chunkOnClient(payload.index(), payload.data());
    }

    /** Called from the client side to ask for the next burst of a pack file. */
    public static void sendTake(String sha1, int from) {
        PacketDistributor.sendToServer(new ShareTakePayload(sha1, from));
    }

    /** Called from the client side to greet the server, and to send clicks. */
    public static void sendHello() {
        PacketDistributor.sendToServer(new HelloPayload(WorldPackNet.ourHello()));
    }

    public static void sendAction(UiCodec.Action action) {
        PacketDistributor.sendToServer(new ActionPayload(action));
    }
}
