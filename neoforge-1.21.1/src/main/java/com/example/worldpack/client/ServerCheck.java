package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.ClientSide;
import com.example.worldpack.core.JoinPlan;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerData;

import com.example.worldpack.net.ModListing;
import com.example.worldpack.server.ModListQuery;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import net.neoforged.fml.ModList;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What a server is running, asked before joining it rather than after being turned away.
 *
 * <h2>Why this has to exist at all</h2>
 *
 * <p>WorldPack's first way in was a button on the loader's rejection screen, and that only ever
 * fires for a mod that registered a <b>required network channel</b>. Most content mods register
 * none, so the loader connects anyway. The client's registries are then rebuilt out of the
 * server's, every registry object belonging to a mod the server does not have goes null, and the
 * first thing to touch one takes the client down. The case that actually crashes people is
 * precisely the case that never reached WorldPack.
 *
 * <h2>The part this loader cannot do</h2>
 *
 * <p>On Forge 1.20.1 the full server mod list is in the server list ping, and the Forge copy of this
 * class recovers it. <b>NeoForge 1.21.1 does not send one.</b> That is not an omission on our side:
 * {@code net.neoforged.neoforge.client.ExtendedServerListData} still exists in 21.1.248 and nothing
 * in the loader constructs it, so there is no mod list on the wire to read, by any means - a mixin
 * would find nothing either.
 *
 * <p>A server running WorldPack fills the gap itself: it answers {@link ModListQuery}'s question on
 * the game port with every mod and channel it runs, and {@link #compare} applies NeoForge's own
 * channel rule in both directions at once - the two rounds the loader would have refused in, one
 * restart instead of two. A server without WorldPack does not answer, and this side says honestly
 * that it got no list. Inventing a comparison out of no data would be worse than saying there is
 * none: the entire value of this check is that its verdict is the loader's own.
 */
public final class ServerCheck {

    /**
     * What the ping came back with.
     *
     * @param reachable whether the server answered at all
     * @param modded    whether the answer carried a mod list - only from a WorldPack server here
     * @param mods      mod id to version, exactly as the server reported it
     * @param channels  the namespaces of the server's channels
     * @param serverChannels every channel id the server registered, to whether it is optional
     */
    public record Answer(boolean reachable, boolean modded, Map<String, String> mods,
                         Set<String> channels, Map<String, Boolean> serverChannels) {
        public static final Answer UNREACHABLE = new Answer(false, false, Map.of(), Set.of(), Map.of());
        public static final Answer VANILLA = new Answer(true, false, Map.of(), Set.of(), Map.of());
    }

    /** Namespaces that are the platform, not a mod anybody could add or remove. */
    private static final Set<String> NOT_MODS = Set.of("minecraft", "neoforge", "c", "fml", "forge",
            WorldPackMod.MODID);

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
     * button that says it cannot tell which server is selected; a thrown exception here would take
     * out the multiplayer screen itself.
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

    public static Answer ask(ServerData server) {
        return server == null ? Answer.UNREACHABLE : ask(server.ip);
    }

    /**
     * Asks a server what it runs. Blocks on a socket, so never call this on the render thread.
     *
     * <p>Only a WorldPack server answers. Anything else closes the connection, which is
     * {@link Answer#VANILLA}: reachable, no list.
     */
    public static Answer ask(String ip) {
        if (ip == null || ip.isBlank()) return Answer.UNREACHABLE;
        ServerAddress address = ServerAddress.parseString(ip);
        // The game's own resolver, so an SRV record and the block list are both honoured.
        Optional<ResolvedServerAddress> resolved = ServerNameResolver.DEFAULT.resolveAddress(address);
        if (resolved.isEmpty()) return Answer.UNREACHABLE;

        byte[] body;
        try (Socket socket = new Socket()) {
            try {
                socket.connect(resolved.get().asInetSocketAddress(), 5000);
            } catch (IOException e) {
                WorldPackMod.LOGGER.info("Could not reach {}: {}", ip, e.toString());
                return Answer.UNREACHABLE;
            }
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(ModListQuery.ASK);
            out.flush();
            DataInputStream in = new DataInputStream(socket.getInputStream());
            byte[] magic = new byte[ModListQuery.ANSWER.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, ModListQuery.ANSWER)) return Answer.VANILLA;
            int length = in.readInt();
            if (length < 0 || length > ModListQuery.MAX_ANSWER) return Answer.VANILLA;
            body = new byte[length];
            in.readFully(body);
        } catch (IOException e) {
            // Closed on us, which is what a server without WorldPack does with the question.
            WorldPackMod.LOGGER.info("{} sent no mod list (not a WorldPack server, or an older one)",
                    ip);
            return Answer.VANILLA;
        }

        try {
            JsonObject root = JsonParser.parseString(new String(body, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            Map<String, String> mods = new TreeMap<>();
            for (Map.Entry<String, JsonElement> mod : root.getAsJsonObject("mods").entrySet()) {
                mods.put(mod.getKey(), mod.getValue().getAsString());
            }
            Map<String, Boolean> serverChannels = new TreeMap<>();
            Set<String> namespaces = new TreeSet<>();
            for (Map.Entry<String, JsonElement> channel
                    : root.getAsJsonObject("channels").entrySet()) {
                serverChannels.put(channel.getKey(), channel.getValue().getAsBoolean());
                namespaces.add(namespace(channel.getKey()));
            }
            WorldPackMod.LOGGER.info("{} runs WorldPack and listed {} mods and {} channels", ip,
                    mods.size(), serverChannels.size());
            return new Answer(true, true, mods, namespaces, serverChannels);
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.info("Unreadable mod list from {}: {}", ip, e.toString());
            return Answer.VANILLA;
        }
    }

    private static String namespace(String channel) {
        int colon = channel.indexOf(':');
        return colon < 0 ? channel : channel.substring(0, colon);
    }

    // ------------------------------------------------------------------ the verdict

    /**
     * Which of this instance's mods that server will not accept, and which of its own we lack.
     *
     * <p>NeoForge's own rule, applied to both tables at once: a channel one side registers as
     * required and the other does not register at all is a refused connection. The loader reports
     * the client's extras first and what it lacks only on the next try; this sees both. Reduced to
     * namespaces, which are the mods that registered the channels.
     *
     * <p>A server mod the client already has, but whose channel it lacks, is a version
     * disagreement, not a missing mod, and is left for the loader's refusal to describe. Nothing to
     * compare without an answer, or when this side's own table cannot be read.
     */
    public static JoinPlan.Rejection compare(Answer answer) {
        if (!answer.modded() || answer.serverChannels().isEmpty()) return JoinPlan.Rejection.NONE;
        Map<String, Boolean> mine = ModListing.channels();
        if (mine.isEmpty()) return JoinPlan.Rejection.NONE;
        Map<String, Boolean> theirs = answer.serverChannels();

        Set<String> extra = new LinkedHashSet<>();
        for (Map.Entry<String, Boolean> channel : mine.entrySet()) {
            if (channel.getValue() || theirs.containsKey(channel.getKey())) continue;
            String mod = namespace(channel.getKey());
            if (!mod.isEmpty() && !NOT_MODS.contains(mod)) extra.add(mod);
        }
        Set<String> missing = new LinkedHashSet<>();
        for (Map.Entry<String, Boolean> channel : theirs.entrySet()) {
            if (channel.getValue() || mine.containsKey(channel.getKey())) continue;
            String mod = namespace(channel.getKey());
            if (mod.isEmpty() || NOT_MODS.contains(mod) || ModList.get().isLoaded(mod)) continue;
            missing.add(mod);
        }
        return new JoinPlan.Rejection(new ArrayList<>(extra), new ArrayList<>(missing), List.of());
    }

    /**
     * The mods you are running that a server not having would not bother.
     *
     * <p>What a pack imported from a server is missing: a server's pack is the server's mods, so
     * switching to it strips the shaders, the minimap and everything that was never the server's
     * business.
     *
     * <p>The Forge copy asks each mod its own {@code DisplayTest}, which is the loader's own answer
     * and the one that decides the server list icon. NeoForge 1.21.1 has no equivalent to ask, so
     * this falls back to {@link ClientSide} - what the jar's metadata declares about its sides.
     * That is a weaker instrument and it is honest about being one: {@code CLIENT_DECLARED} only,
     * never the {@code CLIENT_LIKELY} guess, because a wrong answer here puts a mod into a pack
     * that will be used to join a server without it.
     */
    public static List<String> keepable() {
        List<String> out = new ArrayList<>();
        for (ModJar jar : ModFolderScanner.scan(WorldPackMod.gameDir())) {
            if (ClientSide.of(jar).verdict() != ClientSide.Verdict.CLIENT_DECLARED) continue;
            out.addAll(jar.modIds());
        }
        return out;
    }
}
