package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.JoinPlan;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import net.minecraft.util.GsonHelper;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.NetworkConstants;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.ServerStatusPing;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.Optional;
import java.util.TreeMap;

/**
 * What a server is running, asked before joining it rather than after being turned away.
 *
 * <h2>Why this has to exist at all</h2>
 *
 * <p>WorldPack's first way in was a button on the loader's rejection screen, and that only ever
 * fires for a mod that registered a <b>required network channel</b>. Most content mods register
 * none. Forge classes those as advisory: it writes
 *
 * <pre>Client has mods that are missing on server: [jei, recruits, workers]</pre>
 *
 * <p>to the log and connects anyway. Then {@code GameData.injectSnapshot} rebuilds the client's
 * registries out of the server's, every {@code RegistryObject} belonging to a mod the server does
 * not have goes null, and the first thing to touch one - a creative tab build, which JEI triggers on
 * connect - takes the client down. So the case that actually crashes people is precisely the case
 * that never reached WorldPack.
 *
 * <h2>The data is already on the wire</h2>
 *
 * <p>Forge advertises its full mod list in the <b>server list ping</b>, before any connection is
 * made. {@code ForgeHooksClient.processForgeListPingData} reads it, reduces it to the red or green
 * icon on the server list, and throws the list itself away. {@link ServerStatusPing} is public and
 * so is its codec, so the list is recoverable by asking the server the same question ourselves.
 *
 * <p>That is all this class does: a plain status ping, then Forge's own compatibility rule
 * ({@link IExtensionPoint.DisplayTest}) applied to the answer. The rule is not reimplemented - each
 * mod's own display test is asked, exactly as Forge asks it - so WorldPack's verdict and the icon on
 * the server list can never disagree.
 *
 * <h2>What it does not do</h2>
 *
 * <p>No mixin. WorldPack is a mod that turns other mods on and off, and a mod manager that injects
 * itself into the loader it is managing is a much harder thing to reason about when a pack will not
 * boot. Everything here is public API.
 *
 * <p>No connection: a status ping is the same request the server list makes on its own every time
 * it is opened, it carries no account information, and it is answered before login. And it happens
 * on an explicit press, never at startup and never speculatively - the same rule the Modrinth code
 * follows.
 */
public final class ServerCheck {

    /** Long enough for a server that is awake, short enough that nobody watches a frozen screen. */
    private static final int CONNECT_MILLIS = 6000;
    private static final int READ_MILLIS = 8000;

    /**
     * A hard ceiling on the status document.
     *
     * <p>The length is a varint the other end chooses, so it is a number an untrusted party
     * controls. Vanilla caps its own status JSON at 32767 UTF-16 code points and Forge's binary
     * block is capped at roughly 60000 bytes, so a megabyte is generous by any honest measure and
     * still cannot be turned into an allocation that matters.
     */
    private static final int MAX_BYTES = 1024 * 1024;

    /**
     * What the ping came back with.
     *
     * @param reachable whether the server answered at all
     * @param modded    whether the answer carried Forge data - a vanilla or proxied server does not
     * @param mods      mod id to version marker, exactly as the server advertised it
     * @param channels  the namespaces of the network channels the server registered. A mod's
     *                  channel lives under its own namespace, so this is "which mods there speak
     *                  a protocol" - and it is the list a loader actually refuses a connection
     *                  over. See {@link #compare}.
     */
    public record Answer(boolean reachable, boolean modded, Map<String, String> mods,
                         Set<String> channels) {
        public static final Answer UNREACHABLE = new Answer(false, false, Map.of(), Set.of());
        public static final Answer VANILLA = new Answer(true, false, Map.of(), Set.of());
    }

    /** Namespaces that name no mod anybody installed. */
    private static final Set<String> NOT_MODS = Set.of("minecraft", "forge", "fml");

    private ServerCheck() {
    }

    // ------------------------------------------------------------------ which server

    /**
     * The server highlighted on a multiplayer screen, or null when nothing is selected.
     *
     * <p>{@code JoinMultiplayerScreen.serverSelectionList} is {@code protected}, so this reads it by
     * type rather than by name: a field whose type is a {@link ServerSelectionList} is the list,
     * whatever a future version calls it. Everything past that point is public API.
     *
     * <p>Reflection into another project's private state, so it fails soft. A null here costs a
     * button that says it cannot tell which server is selected; a thrown exception here would
     * take out the multiplayer screen itself.
     */
    public static ServerData selected(Screen screen) {
        try {
            for (Class<?> type = screen.getClass(); type != null; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (!ServerSelectionList.class.isAssignableFrom(field.getType())) continue;
                    field.setAccessible(true);
                    ServerSelectionList list = (ServerSelectionList) field.get(screen);
                    if (list == null) continue;
                    ServerSelectionList.Entry entry = list.getSelected();
                    if (entry instanceof ServerSelectionList.OnlineServerEntry online) {
                        return online.getServerData();
                    }
                    return null;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not read the selected server: {}", e.toString());
        }
        return null;
    }

    // ------------------------------------------------------------------ the ping

    /**
     * Asks the server what it is running. Blocks on a socket, so never call this on the render
     * thread.
     */
    public static Answer ask(ServerData server) {
        return server == null ? Answer.UNREACHABLE : ask(server.ip);
    }

    /** The same, by address. */
    public static Answer ask(String ip) {
        if (ip == null || ip.isBlank()) return Answer.UNREACHABLE;
        ServerData server = new ServerData("", ip, false);

        ServerAddress address = ServerAddress.parseString(server.ip);
        // The game's own resolver, so an SRV record and the block list are both honoured. Doing
        // this by hand would connect to hosts the game itself refuses to.
        Optional<ResolvedServerAddress> resolved = ServerNameResolver.DEFAULT.resolveAddress(address);
        if (resolved.isEmpty()) return Answer.UNREACHABLE;

        String json;
        try {
            json = status(resolved.get().asInetSocketAddress(), address.getHost(), address.getPort());
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.info("Could not ping {}: {}", server.ip, e.toString());
            return Answer.UNREACHABLE;
        }
        if (json == null) return Answer.UNREACHABLE;

        try {
            JsonObject root = GsonHelper.parse(json);
            JsonElement forgeData = root.get("forgeData");
            if (forgeData == null || forgeData.isJsonNull()) return Answer.VANILLA;

            ServerStatusPing ping = ServerStatusPing.CODEC
                    .parse(JsonOps.INSTANCE, forgeData).result().orElse(null);
            if (ping == null) return Answer.VANILLA;
            // fml's own channels are the handshake itself and belong to no mod.
            Set<String> channels = new TreeSet<>();
            ping.channels().keySet().forEach(id -> {
                if (!"fml".equals(id.getNamespace())) channels.add(id.getNamespace());
            });
            return new Answer(true, true, new TreeMap<>(ping.mods()), channels);
        } catch (RuntimeException e) {
            // A malformed status document is the other end's problem, not a reason to lose the
            // screen. Reported as reachable-but-unreadable, which is what it is.
            WorldPackMod.LOGGER.info("Unreadable status from {}: {}", server.ip, e.toString());
            return Answer.VANILLA;
        }
    }

    /**
     * The vanilla status handshake, by hand.
     *
     * <p>Handshake with next-state 1, an empty status request, and one JSON document back. Written
     * out rather than borrowed from {@code ServerStatusPinger} because that class hands its result
     * straight to Forge, which is where the mod list gets discarded - the whole reason this exists.
     */
    private static String status(InetSocketAddress endpoint, String host, int port)
            throws IOException {
        try (Socket socket = new Socket()) {
            socket.setSoTimeout(READ_MILLIS);
            socket.connect(endpoint, CONNECT_MILLIS);

            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());

            ByteArrayOutputStream handshake = new ByteArrayOutputStream();
            DataOutputStream h = new DataOutputStream(handshake);
            writeVarInt(h, 0x00);
            writeVarInt(h, SharedConstants.getCurrentVersion().getProtocolVersion());
            writeString(h, host);
            h.writeShort(port);
            writeVarInt(h, 1); // next state: status
            packet(out, handshake.toByteArray());

            ByteArrayOutputStream request = new ByteArrayOutputStream();
            writeVarInt(new DataOutputStream(request), 0x00);
            packet(out, request.toByteArray());
            out.flush();

            int length = readVarInt(in);
            if (length <= 0 || length > MAX_BYTES) return null;
            if (readVarInt(in) != 0x00) return null;
            int size = readVarInt(in);
            if (size <= 0 || size > MAX_BYTES) return null;
            byte[] bytes = in.readNBytes(size);
            if (bytes.length != size) return null;
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static void packet(DataOutputStream out, byte[] body) throws IOException {
        writeVarInt(out, body.length);
        out.write(body);
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.write(bytes);
    }

    private static void writeVarInt(DataOutputStream out, int value) throws IOException {
        int v = value;
        while ((v & 0xFFFFFF80) != 0) {
            out.writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.writeByte(v);
    }

    /** Five bytes maximum, so a hostile length prefix cannot spin here. */
    private static int readVarInt(DataInputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int b = in.readByte();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
        throw new IOException("VarInt too long");
    }

    // ------------------------------------------------------------------ the verdict

    /**
     * Which of this instance's mods that server will not accept, and which of its own we lack.
     *
     * <p>Both halves are Forge's own rule rather than a rule of ours. Each mod is asked its own
     * {@link IExtensionPoint.DisplayTest} against the version the server advertised - {@code null}
     * when the server does not have it at all - which is character for character what
     * {@code ForgeHooksClient.processForgeListPingData} does to decide whether the server list
     * shows a red icon. A mod that declares itself client-only passes with the server having
     * nothing, and that is the distinction that matters here: a shader pack or a minimap is safe on
     * a server that has never heard of it, and a mod that adds blocks is not.
     *
     * <p>The reverse direction skips anything the server marked {@code IGNORESERVERONLY}, because a
     * server-side-only mod is not something a client is missing.
     *
     * <h2>The display test is not the whole rule, and missing that cost a round trip</h2>
     *
     * <p>A mod's {@link IExtensionPoint.DisplayTest} decides the icon on the server list. It does
     * <b>not</b> decide whether the connection is allowed - that is the channel check, and the two
     * disagree. TaCZ registers two required channels and declares a display test that does not
     * mind, so a server without it shows green, this method said nothing was wrong, and the loader
     * closed the connection with "the server is missing the following mods". A check that answers
     * differently from the thing being checked is worse than no check.
     *
     * <p>So the channels are compared too, and that half is the loader's rule exactly: a channel
     * registered on this client whose namespace the server does not have at all means the loader
     * will refuse. {@link NetworkRegistry#getClientNonVanillaNetworkMods()} is the public list of
     * mods whose channels reject a remote that has not got them - the same list behind
     * {@code canConnectToVanillaServer} - and the {@code fml} namespace is left out of both sides
     * because the handshake belongs to no mod.
     *
     * <p>The two halves are a union rather than one replacing the other. The display test catches
     * a content mod that registers no channel, which is the crash this whole area exists for; the
     * channels catch a mod that registers one and does not mind about versions, which is the
     * refusal above. Neither sees the other's case.
     *
     * <p>Only fills {@code extra} and {@code missing}. A mod on both sides at different versions is
     * <b>missing</b>, not extra: the server advertised which version it runs, {@link JoinPlan} looks
     * for exactly that one on this disk before downloading it, and the pack is pinned to it. It used
     * to be listed as one to take off, so a server running Workers 2.1.0 was said not to have
     * Workers at all, and the 2.1.0 lying switched off in the folder was never used.
     */
    public static JoinPlan.Rejection compare(Answer answer) {
        if (!answer.modded()) return JoinPlan.Rejection.NONE;
        Map<String, String> serverMods = answer.mods();

        Set<String> extras = new LinkedHashSet<>();
        ModList.get().forEachModContainer((modId, container) ->
                container.getCustomExtension(IExtensionPoint.DisplayTest.class).ifPresent(test -> {
                    if (!test.remoteVersionTest().test(serverMods.get(modId), true)) {
                        extras.add(modId);
                    }
                }));

        // Channel names, not mod ids - "tacz:handshake", not "tacz". Compared as they came back
        // the first time, which matched nothing on either side: every channel looked absent from
        // the server, so every mod with one was called an extra and the screen listed
        // "village_recruits:main" as a mod to remove from a server that has village_recruits.
        // Both sides are reduced to the namespace, which is the mod that registered the channel.
        for (String channel : NetworkRegistry.getClientNonVanillaNetworkMods()) {
            int colon = channel.indexOf(':');
            String namespace = colon < 0 ? channel : channel.substring(0, colon);
            if (namespace.isEmpty() || NOT_MODS.contains(namespace)) continue;
            if (!answer.channels().contains(namespace)) extras.add(namespace);
        }
        List<String> missing = new ArrayList<>();
        for (String modId : extras) {
            if (otherBuild(modId, serverMods.get(modId))) missing.add(modId);
        }
        extras.removeAll(missing);
        List<String> extra = new ArrayList<>(extras);

        for (Map.Entry<String, String> entry : serverMods.entrySet()) {
            if (NetworkConstants.IGNORESERVERONLY.equals(entry.getValue())) continue;
            if (ModList.get().isLoaded(entry.getKey())) continue;
            missing.add(entry.getKey());
        }

        return new JoinPlan.Rejection(extra, missing, List.of());
    }

    /** Whether the server has this mod too, at another version than the one running here. */
    private static boolean otherBuild(String modId, String theirs) {
        if (theirs == null || NetworkConstants.IGNORESERVERONLY.equals(theirs)) return false;
        return ModList.get().getModContainerById(modId).map(container -> {
            String marker = container.getCustomExtension(IExtensionPoint.DisplayTest.class)
                    .map(test -> test.suppliedVersion().get()).orElse(null);
            return JoinPlan.differsByBuild(theirs, container.getModInfo().getVersion().toString(),
                    marker);
        }).orElse(false);
    }

    /**
     * The mods you are running that a server not having would not bother.
     *
     * <p>What a pack imported from a server is missing. A server's pack is the server's mods, so
     * switching to it strips the shaders, the minimap and everything else that was never the
     * server's business - and the player then has to put them all back by hand, which is the point
     * at which they stop using packs.
     *
     * <p>The test is the loader's own, and it is the same one that decides the icon on the server
     * list: a mod is asked its {@link IExtensionPoint.DisplayTest} against <b>no</b> server version,
     * which is exactly the situation "this server does not have it" describes. A mod that passes has
     * said it does not mind. A mod that fails wants the server to have it too, and putting that into
     * a server pack is how a client ends up connected to a server without it, which is the crash
     * this whole area exists because of.
     *
     * <p>Mods with no display test at all are left out. Forge does not count them when it decides
     * the server list icon either, and "no opinion" is not the same as "safe" - the direction to be
     * wrong in here is leaving a mod off a pack, which costs one visit to the pack editor, rather
     * than putting one on, which costs a crash on connect.
     */
    public static List<String> keepable() {
        List<String> out = new ArrayList<>();
        ModList.get().forEachModContainer((modId, container) ->
                container.getCustomExtension(IExtensionPoint.DisplayTest.class).ifPresent(test -> {
                    // null: the version a server that does not have this mod would advertise.
                    if (test.remoteVersionTest().test(null, true)) out.add(modId);
                }));
        return out;
    }
}
