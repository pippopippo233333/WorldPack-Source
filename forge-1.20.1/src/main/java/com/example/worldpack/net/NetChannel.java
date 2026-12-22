package com.example.worldpack.net;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import com.example.worldpack.core.PackShare;

import java.util.function.Supplier;

/**
 * The Forge 1.20.1 half of the operator-menu channel.
 *
 * <p>One of the two files in WorldPack that genuinely cannot be shared between the trees. NeoForge
 * 1.21.1 registers typed {@code CustomPacketPayload}s through a {@code PayloadRegistrar}; here there
 * is a single {@link SimpleChannel} carrying messages distinguished by an integer index. The wire
 * format itself <em>is</em> shared — every byte is written and read by {@link UiCodec} — so what
 * differs is only the plumbing that carries it, and the two trees' packets are byte-compatible by
 * construction rather than by care.
 *
 * <h2>{@code acceptMissingOr} is not a nicety</h2>
 *
 * <p>Without it, a client that does not have WorldPack is <b>refused</b>: Forge fails the channel
 * check when one side has a channel the other lacks. Installing WorldPack on a server would stop
 * everyone else joining, which is a spectacularly worse bug than the missing menu it was meant to
 * fix. {@code NetworkRegistry.acceptMissingOr(v)} is literally
 * {@code versionCheck.or(ABSENT).or(ACCEPTVANILLA)} — the exact version, no channel at all, or a
 * vanilla client.
 *
 * <p>Note what that list does <em>not</em> contain: a different version. A channel that is present
 * on both sides with mismatched versions is a refused connection, not a degraded one. That is why
 * the version here is {@link WorldPackNet#PROTOCOL} and not the mod version — putting the mod
 * version on the channel would turn every WorldPack update into a lockout for everyone who had not
 * updated yet. The mod versions are compared in our own {@code hello} instead, where a mismatch
 * costs a nicer menu and nothing else.
 *
 * <h2>Handlers are moved to the main thread explicitly</h2>
 *
 * <p>{@code consumerMainThread} wraps the handler in {@code enqueueWork} and sets the packet handled
 * — which an action handler needs, since it opens containers, writes files and can start a server
 * shutdown. NeoForge's registrar defaults to the main thread and needs no equivalent line.
 */
public final class NetChannel {

    private static final int ID_HELLO = 0;
    private static final int ID_ACTION = 1;
    private static final int ID_SCREEN = 2;
    /**
     * The pack-file messages, added after the fact and deliberately not a protocol bump.
     *
     * <p>{@link WorldPackNet#PROTOCOL} is what both ends must agree on to connect at all, so
     * bumping it locks every client that has not updated out of the server. New message indices do
     * not need one: an old client never sends a take and therefore never receives a chunk, and the
     * shape of every message that already existed is untouched.
     */
    private static final int ID_SHARE_OFFER = 3;
    private static final int ID_SHARE_TAKE = 4;
    private static final int ID_SHARE_CHUNK = 5;

    /** Appended, never inserted: an index is the wire format. */
    private static final int ID_MODS = 6;

    /** Appended, because the indices are the wire and renumbering one renumbers all of them. */
    private static final int ID_LOGO_TAKE = 7;
    private static final int ID_LOGO = 8;

    /**
     * Built eagerly in a static initialiser rather than from an event, because Forge 1.20.1 has no
     * registration event for this — {@code newSimpleChannel} is called during mod construction and
     * the channel exists from then on. {@link #register()} is what forces this class to initialise,
     * so the call site reads the same on both trees.
     */
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            // fromNamespaceAndPath, not the constructor: Forge backported the 1.21 factories to
            // 1.20.1 and deprecated the constructors for removal, so the old form is a build
            // warning here - and this tree is kept at zero. It also makes the line identical to the
            // NeoForge copy, which is the smaller of the two wins but the one that lasts.
            ResourceLocation.fromNamespaceAndPath(WorldPackMod.MODID, "ui"),
            () -> WorldPackNet.PROTOCOL,
            NetworkRegistry.acceptMissingOr(WorldPackNet.PROTOCOL),
            NetworkRegistry.acceptMissingOr(WorldPackNet.PROTOCOL));

    private NetChannel() {
    }

    /** Client to server, once per join: "I have WorldPack, and this is which one." */
    public record HelloMsg(String version) {
    }

    /**
     * Server to client: the mods this server is running, id and version, tab separated.
     *
     * <p>Sent in answer to the hello and to nothing else. It exists because the loader's own checks
     * do not fire for a mod that registers no channel and no required content - the client joins,
     * and whatever the mod adds is quietly missing - and because NeoForge's status ping carries a
     * mod count without any names. This is the one message where both ends are known to speak.
     */
    public record ModsMsg(java.util.List<String> mods) {
    }

    /** Server to client: draw this, or close if there is none. */
    public record ScreenMsg(Screen screen) {
    }

    /** Client to server: somebody clicked something. */
    public record ActionMsg(UiCodec.Action action) {
    }

    /** Server to client: here is what I have, or why I have not. */
    public record ShareOfferMsg(PackShare.Offer offer, String problem) {
    }

    /** Client to server: send me a burst starting here. */
    public record ShareTakeMsg(String sha1, int from) {
    }

    /** Server to client: part of the file. */
    public record ShareChunkMsg(int index, byte[] data) {
    }

    /** Client to server: send me the picture inside this jar. */
    public record LogoTakeMsg(String file) {
    }

    /** Server to client: the picture, whole. Capped so it is always one packet. */
    public record LogoMsg(String file, byte[] data) {
    }

    /**
     * Called from whichever entrypoint is running, on both sides — a channel only works if both
     * ends declare it and both ends register the same indices.
     *
     * <p>Idempotent by virtue of the guard: the message registrations would otherwise throw on a
     * second call, and on a client both the common and the client entrypoint have a reason to want
     * this done.
     */
    public static synchronized void register() {
        if (registered) return;
        registered = true;

        CHANNEL.messageBuilder(HelloMsg.class, ID_HELLO, NetworkDirection.PLAY_TO_SERVER)
                .encoder((msg, buf) -> buf.writeUtf(msg.version(), 64))
                .decoder(buf -> new HelloMsg(buf.readUtf(64)))
                .consumerMainThread(NetChannel::onHello)
                .add();

        CHANNEL.messageBuilder(ActionMsg.class, ID_ACTION, NetworkDirection.PLAY_TO_SERVER)
                .encoder((msg, buf) -> UiCodec.writeAction(buf, msg.action()))
                .decoder(buf -> new ActionMsg(UiCodec.readAction(buf)))
                .consumerMainThread(NetChannel::onAction)
                .add();

        CHANNEL.messageBuilder(ModsMsg.class, ID_MODS, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((msg, buf) -> {
                    int count = Math.min(msg.mods().size(), WorldPackNet.MAX_MODS);
                    buf.writeVarInt(count);
                    for (int i = 0; i < count; i++) {
                        buf.writeUtf(msg.mods().get(i), WorldPackNet.MAX_MOD_ENTRY);
                    }
                })
                .decoder(buf -> {
                    // Bounded before anything is allocated: the count is a number somebody else
                    // sent, and readUtf's own limit is the second half of the same rule.
                    int count = Math.min(buf.readVarInt(), WorldPackNet.MAX_MODS);
                    java.util.List<String> mods = new java.util.ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        mods.add(buf.readUtf(WorldPackNet.MAX_MOD_ENTRY));
                    }
                    return new ModsMsg(mods);
                })
                .consumerMainThread(NetChannel::onMods)
                .add();

        CHANNEL.messageBuilder(ScreenMsg.class, ID_SCREEN, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((msg, buf) -> UiCodec.writeScreen(buf, msg.screen()))
                .decoder(buf -> new ScreenMsg(UiCodec.readScreen(buf)))
                .consumerMainThread(NetChannel::onScreen)
                .add();

        CHANNEL.messageBuilder(ShareOfferMsg.class, ID_SHARE_OFFER, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((msg, buf) -> ShareCodec.writeOffer(buf, msg.offer(), msg.problem()))
                .decoder(buf -> {
                    ShareCodec.Offered read = ShareCodec.readOffer(buf);
                    return new ShareOfferMsg(read.offer(), read.problem());
                })
                .consumerMainThread(NetChannel::onShareOffer)
                .add();

        CHANNEL.messageBuilder(ShareTakeMsg.class, ID_SHARE_TAKE, NetworkDirection.PLAY_TO_SERVER)
                .encoder((msg, buf) -> ShareCodec.writeTake(buf, msg.sha1(), msg.from()))
                .decoder(buf -> {
                    ShareCodec.Take read = ShareCodec.readTake(buf);
                    return new ShareTakeMsg(read.sha1(), read.from());
                })
                .consumerMainThread(NetChannel::onShareTake)
                .add();

        CHANNEL.messageBuilder(LogoTakeMsg.class, ID_LOGO_TAKE, NetworkDirection.PLAY_TO_SERVER)
                .encoder((msg, buf) -> buf.writeUtf(msg.file(), WorldPackNet.MAX_MOD_ENTRY))
                .decoder(buf -> new LogoTakeMsg(buf.readUtf(WorldPackNet.MAX_MOD_ENTRY)))
                .consumerMainThread(NetChannel::onLogoTake)
                .add();

        CHANNEL.messageBuilder(LogoMsg.class, ID_LOGO, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((msg, buf) -> {
                    buf.writeUtf(msg.file(), WorldPackNet.MAX_MOD_ENTRY);
                    buf.writeByteArray(msg.data());
                })
                .decoder(buf -> new LogoMsg(buf.readUtf(WorldPackNet.MAX_MOD_ENTRY),
                        buf.readByteArray(com.example.worldpack.core.JarLogo.MAX_BYTES)))
                .consumerMainThread(NetChannel::onLogo)
                .add();

        CHANNEL.messageBuilder(ShareChunkMsg.class, ID_SHARE_CHUNK, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((msg, buf) -> ShareCodec.writeChunk(buf, msg.index(), msg.data()))
                .decoder(buf -> {
                    ShareCodec.Chunk read = ShareCodec.readChunk(buf);
                    return new ShareChunkMsg(read.index(), read.data());
                })
                .consumerMainThread(NetChannel::onShareChunk)
                .add();

        WorldPackNet.installServer(NetChannel::sendScreen, NetChannel::hasChannel);
        WorldPackNet.installLogoServer((player, file, data) -> {
            if (!hasChannel(player)) return;
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new LogoMsg(file, data));
        });
        WorldPackNet.installShareServer(new WorldPackNet.ShareSender() {
            @Override
            public void offer(ServerPlayer player, PackShare.Offer offer, String problem) {
                if (!hasChannel(player)) return;
                CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new ShareOfferMsg(offer, problem));
            }

            @Override
            public void chunk(ServerPlayer player, int index, byte[] data) {
                if (!hasChannel(player)) return;
                CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new ShareChunkMsg(index, data));
            }
        });
    }

    private static boolean registered;

    // ------------------------------------------------------------------ server

    private static void onHello(HelloMsg msg, Supplier<NetworkEvent.Context> context) {
        ServerPlayer player = context.get().getSender();
        if (player == null) return;
        WorldPackNet.noteHello(player, msg.version());
        // Answered here rather than on join, because this is the moment the server knows the other
        // end can be told anything at all.
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new ModsMsg(ourMods()));
    }

    /**
     * What this side is running, as the wire wants it.
     *
     * <p>Asked of the loader rather than of {@code mods/}: what a server <em>has on disk</em> and
     * what it is <em>running</em> are different lists, and only the second one is worth sending.
     */
    private static java.util.List<String> ourMods() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (net.minecraftforge.forgespi.language.IModInfo info
                : net.minecraftforge.fml.ModList.get().getMods()) {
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

    private static void onAction(ActionMsg msg, Supplier<NetworkEvent.Context> context) {
        ServerPlayer player = context.get().getSender();
        if (player != null) WorldPackNet.handleAction(player, msg.action());
    }

    private static void onLogoTake(LogoTakeMsg msg, Supplier<NetworkEvent.Context> context) {
        ServerPlayer player = context.get().getSender();
        if (player != null) WorldPackNet.handleLogoRequest(player, msg.file());
    }

    private static void onLogo(LogoMsg msg, Supplier<NetworkEvent.Context> context) {
        WorldPackNet.logoOnClient(msg.file(), msg.data());
    }

    /** Called from the client side to ask for one mod's picture. */
    public static void sendLogoTake(String file) {
        CHANNEL.sendToServer(new LogoTakeMsg(file));
    }

    private static void onShareTake(ShareTakeMsg msg, Supplier<NetworkEvent.Context> context) {
        ServerPlayer player = context.get().getSender();
        if (player != null) {
            com.example.worldpack.server.PackShareServer.take(player, msg.sha1(), msg.from());
        }
    }

    private static void sendScreen(ServerPlayer player, Screen screen) {
        if (!hasChannel(player)) return;
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new ScreenMsg(screen));
    }

    /**
     * Whether this player's client has our channel at all.
     *
     * <p>Presence, not version: the version is compared in {@code WorldPackNet.hasUi} against what
     * the client said in {@code hello}. A channel that negotiated at all already agreed on
     * {@link WorldPackNet#PROTOCOL}.
     */
    public static boolean hasChannel(ServerPlayer player) {
        // player.connection is the packet listener; its public 'connection' field is the actual
        // Connection. 1.20.2 moved this up to ServerCommonPacketListenerImpl behind a getter, which
        // is why the NeoForge tree spells the same idea differently.
        return CHANNEL.isRemotePresent(player.connection.connection);
    }

    // ------------------------------------------------------------------ client

    /**
     * Handed straight to the holder, which is the whole point.
     *
     * <p>This method runs on a client, but it names no client class — the screen is opened by
     * whatever the client entrypoint installed into {@code WorldPackNet}. Registration above runs on
     * <b>both</b> sides, and a client class named in a body a server executes is enough for the
     * verifier to try to load it.
     */
    private static void onScreen(ScreenMsg msg, Supplier<NetworkEvent.Context> context) {
        WorldPackNet.openOnClient(msg.screen());
    }

    private static void onMods(ModsMsg msg, Supplier<NetworkEvent.Context> context) {
        WorldPackNet.modsOnClient(msg.mods());
    }

    private static void onShareOffer(ShareOfferMsg msg, Supplier<NetworkEvent.Context> context) {
        WorldPackNet.offerOnClient(msg.offer(), msg.problem());
    }

    private static void onShareChunk(ShareChunkMsg msg, Supplier<NetworkEvent.Context> context) {
        WorldPackNet.chunkOnClient(msg.index(), msg.data());
    }

    /** Called from the client side to ask for the next burst of a pack file. */
    public static void sendTake(String sha1, int from) {
        CHANNEL.sendToServer(new ShareTakeMsg(sha1, from));
    }

    /** Called from the client side to greet the server, and to send clicks. */
    public static void sendHello() {
        CHANNEL.sendToServer(new HelloMsg(WorldPackNet.ourHello()));
    }

    public static void sendAction(UiCodec.Action action) {
        CHANNEL.sendToServer(new ActionMsg(action));
    }

    /** Whether the server we are connected to has our channel. Client side only. */
    public static boolean serverHasChannel(net.minecraft.network.Connection connection) {
        return CHANNEL.isRemotePresent(connection);
    }
}
