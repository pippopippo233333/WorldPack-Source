package com.example.worldpack.net;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.JarLogo;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.PackShare;
import com.example.worldpack.server.ui.UiActions;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Who has WorldPack, and how a screen gets to them.
 *
 * <h2>The channel version is not the mod version, and that is the whole design</h2>
 *
 * <p>The obvious way to give a matching client a better UI is to register the network channel at the
 * mod's version and let the loader sort it out. <b>That is a lockout, on both loaders.</b> An
 * optional channel is only forgiven when it is <em>missing</em> from one side; when both sides have
 * it and the versions differ, negotiation fails and the connection is refused. NeoForge collects
 * that into {@code failureReasons} and returns a failed negotiation; Forge 1.20.1's
 * {@code acceptMissingOr(version)} accepts the exact version, {@code ABSENT} or vanilla, and nothing
 * else.
 *
 * <p>So registering at the mod version would mean that updating WorldPack on the server kicks every
 * player still on the old build — a far worse outcome than the chest menu they would otherwise have
 * got. Instead:
 *
 * <ul>
 *   <li>The channel carries {@link #PROTOCOL}, a number that changes only when the wire format
 *       does, and is registered <b>optional</b> so a client without WorldPack joins normally.</li>
 *   <li>{@link UiCodec#FORMAT} is exchanged in our own {@code hello} and compared <b>here</b>, where
 *       a mismatch means the chest menu for that player and a line saying why. The mod version
 *       travels beside it, only to be named in that line: comparing it instead gave everyone the
 *       chest whenever one side updated first, for builds whose menus were identical.</li>
 * </ul>
 *
 * <h2>Client code is installed, never named</h2>
 *
 * <p>Registration runs on both sides, so a registration body that names the client screen would be
 * enough for the verifier to load a client class on a dedicated server — the failure mode the whole
 * codebase is arranged to avoid. The client half is therefore <em>installed</em> into
 * {@link #installClient} by the client entrypoint, exactly as one-sided config values arrive through
 * {@code CoreConfig}. A server never installs one and never calls one.
 */
public final class WorldPackNet {

    /**
     * The wire format's version, and nothing else.
     *
     * <p>Bumping it refuses the connection of everybody on the other number, so a change to
     * {@link UiCodec} bumps {@link UiCodec#LAYOUT} instead, which costs a chest menu. Do <b>not</b>
     * tie it to the mod version either: see the class comment.
     */
    public static final String PROTOCOL = "4";

    public static final String HELLO = "hello";
    public static final String SCREEN = "screen";
    public static final String ACTION = "action";

    /** Server to client, in answer to the hello: the mods this server is running. */
    public static final String MODS = "mods";

    /** How the per-tree channel sends one screen. */
    @FunctionalInterface
    public interface ScreenSender {
        void send(ServerPlayer player, Screen screen);
    }

    /**
     * How the per-tree channel sends a pack file offer and its bytes.
     *
     * <p>Two methods rather than two functional interfaces, because they are always installed
     * together and a channel that could send one without the other would be a channel with a
     * half-finished protocol on it.
     */
    public interface ShareSender {
        void offer(ServerPlayer player, PackShare.Offer offer, String problem);

        void chunk(ServerPlayer player, int index, byte[] data);
    }

    /**
     * What the client half does with an offer and with the bytes that follow.
     *
     * <p>Installed as an object by the client entrypoint, for the same reason {@link #installClient}
     * takes lambdas: registration runs on both sides, and a body that named a client class would be
     * enough for the verifier to load one on a dedicated server.
     */
    public interface ShareClient {
        void offered(PackShare.Offer offer, String problem);

        void chunk(int index, byte[] data);
    }

    /**
     * How the per-tree channel sends one mod's logo, and how the client asks for one.
     *
     * <p>Server to client is bytes; client to server is the name of a jar and nothing else. That
     * asymmetry is the point: the server accepts no files from anybody, and a request that could
     * name a path rather than a jar would be a way to read the server's disk through its own mod
     * menu. See {@code JarLogo.find}, which matches the name against the mods folder rather than
     * resolving it.
     */
    public interface LogoSender {
        void logo(ServerPlayer player, String file, byte[] data);
    }

    /**
     * What each connected client said in its hello. See {@link #ourHello}.
     *
     * <p>Keyed by UUID rather than by the player object, because the object is replaced on respawn
     * and on a dimension change while the connection — and therefore the answer — stays the same.
     */
    private static final Map<UUID, String> CLIENT_HELLO = new ConcurrentHashMap<>();

    private static volatile ScreenSender screenSender = (player, screen) -> {
    };
    private static volatile Predicate<ServerPlayer> channelPresent = player -> false;
    private static volatile Consumer<Screen> clientOpener = screen -> {
    };
    private static volatile Consumer<UiCodec.Action> actionSender = action -> {
    };

    /** No-ops until a channel installs the real ones, so a missing half is quiet, not fatal. */
    private static volatile ShareSender shareSender = new ShareSender() {
        @Override
        public void offer(ServerPlayer player, PackShare.Offer offer, String problem) {
        }

        @Override
        public void chunk(ServerPlayer player, int index, byte[] data) {
        }
    };

    private static volatile ShareClient shareClient = new ShareClient() {
        @Override
        public void offered(PackShare.Offer offer, String problem) {
        }

        @Override
        public void chunk(int index, byte[] data) {
        }
    };

    private WorldPackNet() {
    }

    // --------------------------------------------------------------- wiring in

    /** Called by the per-tree channel on the server side, once, at registration. */
    public static void installServer(ScreenSender sender, Predicate<ServerPlayer> present) {
        screenSender = sender;
        channelPresent = present;
    }

    /** The pack-file half of the server side, installed by the same call site. */
    public static void installShareServer(ShareSender sender) {
        shareSender = sender;
    }

    public static ShareSender shareSender() {
        return shareSender;
    }

    /** The pack-file half of the client side. See {@link ShareClient} for why it is an object. */
    public static void installShareClient(ShareClient client) {
        shareClient = client;
    }

    /**
     * Called by the client entrypoint. The only place a client class enters this half of the mod,
     * and it enters as a lambda rather than as a name any server-side body mentions.
     */
    public static void installClient(Consumer<Screen> opener, Consumer<UiCodec.Action> sender) {
        clientOpener = opener;
        actionSender = sender;
    }

    // ------------------------------------------------------------------ server

    /** What {@code hello} carries: this build's version, then the menu format it speaks. */
    public static String ourHello() {
        return WorldPackMod.version() + "\t" + UiCodec.FORMAT;
    }

    /** Whether a client that sent this hello reads our screens. An older build sends no format. */
    static boolean speaksOurUi(String hello) {
        if (hello == null) return false;
        int tab = hello.indexOf('\t');
        return tab >= 0 && hello.substring(tab + 1).equals(UiCodec.FORMAT);
    }

    /** Players already told why they have the chest, so it is said once per connection. */
    private static final java.util.Set<UUID> TOLD = ConcurrentHashMap.newKeySet();

    /**
     * Why this player gets the chest although they have WorldPack, or null when there is nothing
     * to say: no WorldPack, no hello yet, the same menu, or told already.
     */
    public static String whyChest(ServerPlayer player) {
        String hello = CLIENT_HELLO.get(player.getUUID());
        if (hello == null || hello.isBlank() || speaksOurUi(hello)) return null;
        if (!TOLD.add(player.getUUID())) return null;
        int tab = hello.indexOf('\t');
        return "This is the simple menu. Your WorldPack (" + (tab < 0 ? hello : hello.substring(0, tab))
                + ") and this server's (" + WorldPackMod.version() + ") use different menu formats. "
                + "Put the same version on both to get the full screen.";
    }

    /**
     * What the client does with the server's mod list, installed by the client entrypoint.
     *
     * <p>Installed rather than called, for the same reason {@code openOnClient} is: this class is
     * loaded on a dedicated server, and a client class named in a body the server verifies is a
     * class the server tries to load.
     */
    private static volatile java.util.function.Consumer<java.util.List<String>> modsClient =
            mods -> {
            };

    public static void installModsClient(
            java.util.function.Consumer<java.util.List<String>> handler) {
        if (handler != null) modsClient = handler;
    }

    public static void modsOnClient(java.util.List<String> mods) {
        modsClient.accept(mods);
    }

    /**
     * The same list, arriving before the join has finished.
     *
     * <p>A separate holder rather than a flag on the first one, because the two arrivals mean
     * different things to the client: one is "you are in, here is what you are short of", the other
     * is "you are not in yet and may never be, so take this down now". Only a loader with a
     * configuration phase can send it, and only that loader's channel calls this.
     */
    private static volatile java.util.function.Consumer<java.util.List<String>> modsEarlyClient =
            mods -> {
            };

    public static void installModsEarlyClient(
            java.util.function.Consumer<java.util.List<String>> handler) {
        if (handler != null) modsEarlyClient = handler;
    }

    public static void modsEarlyOnClient(java.util.List<String> mods) {
        modsEarlyClient.accept(mods);
    }

    /**
     * How many mods one of these messages may name, and how long a name may be.
     *
     * <p>A cap because this arrives from the other end of a socket. A server with more mods than
     * this sends the first {@value #MAX_MODS} of them, which is a truncated answer rather than an
     * unbounded allocation on somebody else's say-so.
     */
    public static final int MAX_MODS = 512;

    public static final int MAX_MOD_ENTRY = 128;

    /**
     * One mod, as the wire carries it: {@code id}, version, and the name the mod calls itself.
     *
     * <h2>Why the name is worth a third field</h2>
     *
     * <p>Modrinth has no "find the project with this mod id" endpoint - its search is over titles -
     * so a mod whose project is named nothing like its id has to be found by guessing at the words
     * in the id. That guessing works when there is punctuation to split on and fails completely
     * when there is not: {@code nochatreports} is <b>No Chat Reports</b>, and searching Modrinth for
     * the id, or for any prefix of it, or for any two-way split of it, returns everything except
     * that project. The words are simply not recoverable from the id.
     *
     * <p>They do not have to be. The server is running the mod and the loader knows what it is
     * called, so the answer is a string we already have - and "No Chat Reports" finds it first try.
     * See {@code Modrinth#resolveById}, which takes it as an extra search and scores the results
     * exactly as before.
     *
     * <p>Third rather than second so that anything reading the old two-field shape keeps working;
     * the whole thing is trimmed to {@link #MAX_MOD_ENTRY} because that is what the codec will
     * accept, and a name is the part worth losing when something has to give.
     */
    public static String modEntry(String id, String version, String displayName) {
        String head = id + "\t" + (version == null ? "" : version);
        if (displayName == null || displayName.isBlank()) return cut(head);
        return cut(head + "\t" + displayName.replace('\t', ' ').trim());
    }

    private static String cut(String entry) {
        return entry.length() <= MAX_MOD_ENTRY ? entry : entry.substring(0, MAX_MOD_ENTRY);
    }

    public static void noteHello(ServerPlayer player, String hello) {
        CLIENT_HELLO.put(player.getUUID(), hello == null ? "" : hello);
    }

    /** Called when a player disconnects, so the table does not grow for the life of the server. */
    public static void forget(UUID player) {
        CLIENT_HELLO.remove(player);
        TOLD.remove(player);
        MENU_OPEN.remove(player);
    }

    /**
     * Players whose client is currently showing a WorldPack screen.
     *
     * <p>The chest menu needs no such record - the player is holding it, and
     * {@code containerMenu instanceof WorldPackMenu} is the whole question. The client screen is
     * drawn by the client, so the only thing the server can know about it is what it last sent.
     *
     * <p>Which makes this an approximation, and an honest one in the direction that matters. A
     * client that closes the screen with Escape does not say so, so this can believe a menu is open
     * that is not - and the cost of that mistake is one wasted packet telling a closed screen to
     * close. The opposite mistake would be believing a menu shut that a player is still reading,
     * which is the thing {@link com.example.worldpack.server.menu.MenuGuard} exists to prevent.
     */
    private static final java.util.Set<UUID> MENU_OPEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Whether the last thing this player was sent was a screen rather than a close. */
    public static boolean hasMenuOpen(ServerPlayer player) {
        return MENU_OPEN.contains(player.getUUID());
    }

    /**
     * Whether this player gets the real screen rather than a chest.
     *
     * <p>Both halves are required. The channel says the client has <em>a</em> WorldPack; the hello's
     * menu format says it reads screens exactly as this one writes them, which is what makes it safe
     * for {@link UiCodec} to put enum ordinals on the wire.
     *
     * <p>A player who has not answered {@code hello} yet gets the chest. That is a real race — the
     * greeting is a round trip and a player could open the menu the instant they join — and the
     * chest is the right thing to lose that race to, because it always works.
     */
    public static boolean hasUi(ServerPlayer player) {
        return channelPresent.test(player)
                && speaksOurUi(CLIENT_HELLO.get(player.getUUID()));
    }

    public static void sendScreen(ServerPlayer player, Screen screen) {
        // Recorded before the send, and by the same call that does it, so there is no path that
        // opens a screen without noting it. null is a close and clears the record.
        if (screen == null) MENU_OPEN.remove(player.getUUID());
        else MENU_OPEN.add(player.getUUID());
        screenSender.send(player, screen);
    }

    /**
     * A click that arrived from a client's screen.
     *
     * <p>Nothing is trusted here beyond "this player sent this". {@code UiActions} re-checks
     * permission, re-reads the disk, and re-applies every rule; a client can name any pack, any jar
     * and any verb, on a screen it was never shown.
     */
    public static void handleAction(ServerPlayer player, UiCodec.Action action) {
        Screen next = UiActions.act(player, action.kind(), action.context(), action.key(),
                action.secondary(), action.text());
        // null is "close the menu", and it travels as a flag rather than as an empty screen.
        sendScreen(player, next);
    }


    // ------------------------------------------------------------------- logos

    private static volatile LogoSender logoSender = (player, file, data) -> {
    };
    private static volatile java.util.function.Consumer<String> logoAsker = file -> {
    };
    private static volatile java.util.function.BiConsumer<String, byte[]> logoClient =
            (file, data) -> {
            };

    /** The logo half of the server side, installed by the same call site as the rest. */
    public static void installLogoServer(LogoSender sender) {
        if (sender != null) logoSender = sender;
    }

    /** The logo half of the client side: how to ask, and what to do with the answer. */
    public static void installLogoClient(java.util.function.Consumer<String> asker,
                                         java.util.function.BiConsumer<String, byte[]> handler) {
        if (asker != null) logoAsker = asker;
        if (handler != null) logoClient = handler;
    }

    /**
     * A client asked for the picture inside one of this server's jars.
     *
     * <h2>Everything about this is checked</h2>
     *
     * <p>The request arrives from the other end of a socket, so it is treated as a claim rather
     * than as an instruction. The player must be allowed to use the menu <em>now</em> - not when
     * they opened it, which is the case {@code MenuGuard} exists for - and must actually have one
     * open, so a client that never opened the mod list cannot read jars out of the server one name
     * at a time. The name is matched against the mods folder rather than resolved as a path.
     *
     * <p>A refusal is silence. Answering "no such jar" would turn this into a way to ask the
     * server which files it has, one guess at a time, and the honest cost of not answering is a
     * row that draws without a picture.
     */
    public static void handleLogoRequest(ServerPlayer player, String file) {
        if (file == null || file.isBlank() || file.length() > MAX_MOD_ENTRY) return;
        if (!hasMenuOpen(player) || !UiActions.mayUse(player)) return;

        ModJar jar = JarLogo.find(WorldPackMod.gameDir(), file);
        if (jar == null) return;
        byte[] bytes = JarLogo.read(jar);
        if (bytes == null) return;
        logoSender.logo(player, jar.enabledFileName(), bytes);
    }

    /** Client to server: please send the picture for this jar. */
    public static void askForLogo(String file) {
        logoAsker.accept(file);
    }

    /** Server to client: here it is. */
    public static void logoOnClient(String file, byte[] data) {
        if (file == null || data == null || data.length == 0
                || data.length > JarLogo.MAX_BYTES) {
            return;
        }
        logoClient.accept(file, data);
    }

    /** Sends the opening screen to a player who has the real UI. */
    public static void openMenu(ServerPlayer player) {
        sendScreen(player, UiActions.home(WorldPackMod.gameDir()));
    }

    // ------------------------------------------------------------------ client

    /** A screen arrived from the server. */
    public static void openOnClient(Screen screen) {
        clientOpener.accept(screen);
    }

    /** The client's screen sends a click back. */
    public static void sendAction(UiCodec.Action action) {
        actionSender.accept(action);
    }

    /** A pack file offer arrived from the server. */
    public static void offerOnClient(PackShare.Offer offer, String problem) {
        shareClient.offered(offer, problem);
    }

    /** Part of a pack file arrived from the server. */
    public static void chunkOnClient(int index, byte[] data) {
        shareClient.chunk(index, data);
    }
}
