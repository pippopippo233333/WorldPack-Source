package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.JoinNotes;
import com.example.worldpack.core.JoinPlan;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModEntry;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Storage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads which mods a server turned this player away over, off the loader's own rejection screen.
 *
 * <h2>Why the rejection screen, of all places</h2>
 *
 * <p>There is nowhere earlier. The loader compares mod sets during its handshake, in the
 * login/configuration phase, and closes the connection the moment it disagrees — before WorldPack's
 * channel is in play and before the server could have told the client anything. By the time any of
 * our code runs, the connection is gone and the rejection screen is the only artefact left.
 *
 * <p>It is, however, a good artefact: the loader put the exact set of ids it refused over into it.
 * That is more trustworthy than parsing the message text, which is translated and reflowed.
 *
 * <h2>The direction is the whole problem</h2>
 *
 * <p>A list of mod ids is only half an answer, and taking it for the whole one is a bug with teeth:
 * it builds a pack out of exactly the mods that needed removing. So every id read here is sorted
 * into {@link JoinPlan.Rejection#extra()} or {@link JoinPlan.Rejection#missing()}, and the two
 * loaders record the direction in completely different ways:
 *
 * <ul>
 *   <li><b>Forge 1.20.1</b> keeps <em>one</em> direction per rejection, in a boolean:
 *       {@code mismatchedDataFromServer}. Its {@code missingModData} field means "one side does not
 *       have these" and the boolean says which side — {@code true} for the check the client ran
 *       (its own channels against the server's list, so the client has them and the server does
 *       not), {@code false} for the check the server ran. Without that boolean the field name reads
 *       exactly backwards, which is how this went wrong the first time.</li>
 *   <li><b>NeoForge 1.21.1</b> records the direction per entry, as a translation key inside the
 *       failure {@link Component}: {@code ...failure.missing.client.server} is "present on the
 *       client, missing on the server", and {@code ...failure.missing.server.client} is the
 *       reverse. The component is wrapped in {@code failure.mod} for display, so the keys are
 *       gathered from the whole tree rather than the outermost node.</li>
 * </ul>
 *
 * <p>Both loaders return at the first disagreement they find, so only one direction arrives per
 * attempt. That is fine and is documented on {@link JoinPlan}: each round is correct, and a player
 * with problems in both directions gets told about the second one on the next attempt.
 *
 * <h2>Reflection, narrowly</h2>
 *
 * <p>Those fields are private, so this reads them by name. Reflection into another project's
 * internals is a thing to do sparingly and to bound tightly, so:
 *
 * <ul>
 *   <li><b>An allow-list of field names</b>, never a scan by type. Forge's screen also holds
 *       {@code presentModData} — the mods that matched — and a type-driven sweep would hoover those
 *       up and claim the player is missing mods they are running. An allow-list cannot make that
 *       mistake; a deny-list would have to be updated every time the loader adds a field.</li>
 *   <li><b>Every failure is silent and total.</b> Nothing here throws into the game. If a loader
 *       update renames a field, WorldPack finds no ids, offers nothing, and the player sees the
 *       ordinary rejection screen exactly as they would without the mod installed. In particular,
 *       if the direction cannot be established the ids are <b>dropped rather than guessed</b>: no
 *       button is strictly better than a button that does the opposite of what is needed.</li>
 * </ul>
 *
 * <h2>The namespace is the mod id</h2>
 *
 * <p>Both loaders key these by {@link ResourceLocation}, and both build them from channel ids. A
 * mod registers its channel under its own namespace, so {@code jei:main} is JEI. The path is the
 * channel's name and means nothing here.
 */
public final class JoinFix {

    /** Forge: the ids one side has and the other does not. Which side is the boolean's job. */
    private static final String FORGE_ONE_SIDED = "missingModData";

    /** Forge: ids both sides have at versions that did not agree. Direction does not apply. */
    private static final String FORGE_VERSIONS = "mismatchedModData";

    /** Forge: true when the mismatch was found by the client checking its own channels. */
    private static final String FORGE_DIRECTION = "mismatchedDataFromServer";

    /** NeoForge: every failure, each carrying its own direction in its reason component. */
    private static final String NEO_ALL = "mismatchedChannelData";

    /**
     * Deliberately absent from all of the above: {@code presentModData}, which is the opposite
     * list — the mods that <em>matched</em>. See the class comment; that is the whole reason this
     * is an allow-list of names rather than a sweep by type.
     */
    private static final Set<String> FIELDS =
            Set.of(FORGE_ONE_SIDED, FORGE_VERSIONS, FORGE_DIRECTION, NEO_ALL);

    private static final String NEO_CLIENT_HAS_IT = "failure.missing.client.server";
    private static final String NEO_SERVER_HAS_IT = "failure.missing.server.client";

    /** Namespaces that are never a mod anybody installs. */
    private static final Set<String> NOT_MODS = Set.of("minecraft", "forge", "neoforge", "fml");

    /** What the last rejection said, held until something is done about it. */
    private static JoinPlan.Rejection rejection = JoinPlan.Rejection.NONE;

    /**
     * Mod id to the version string a server advertised for it, when a server was asked.
     *
     * <p>Empty for a rejection read off the loader's screen, which carries ids and no versions -
     * and that is fine, because everything downstream treats a missing entry as "nothing said" and
     * behaves exactly as it did before this existed.
     *
     * <p>Held beside the rejection rather than inside it because it is not part of the rejection. A
     * {@link JoinPlan.Rejection} is what has to change; this is a hint about how, it is available
     * from only one of the two ways of producing one, and folding it in would have every caller of
     * the record carry a field most of them can never fill.
     */
    private static Map<String, String> serverVersions = Map.of();

    /**
     * Mod id to the name that mod calls itself, when a server said.
     *
     * <p>Beside the versions and for the same reason: it is a hint about how to find a mod, not
     * part of what has to change about this computer. What it is for is spelled out on
     * {@code WorldPackNet#modEntry} - some mod ids cannot be searched for, and their names can.
     */
    private static Map<String, String> serverNames = Map.of();

    /**
     * What the configuration phase said, held until there is a player to say it to.
     *
     * <p>The comparison itself is done the moment the list arrives - that is the whole point, since
     * the connection may not survive to the play phase - and what waits here is only the chat
     * message. See {@link #serverToldUsEarly}.
     */
    private static List<String> early = List.of();

    /** Which server {@link #early} is about, so that it cannot be replayed against another one. */
    private static String earlyAddress = "";

    /**
     * Whether this connection has already been told about, so that a second delivery is ignored.
     *
     * <p>Two arrival times means two chances to say the same thing. The configuration phase sends
     * the list where it can, and the reply to the hello sends it again in the play phase for the
     * loader and the builds that have no configuration phase to send it in; whichever gets there
     * first is the one the player hears about. Cleared by {@link #loggedIn}, so the fallback still
     * works on the next connection.
     */
    private static boolean told;

    private JoinFix() {
    }

    /**
     * Whether this is a loader mod-mismatch screen.
     *
     * <p>Matched on the simple class name, because the package differs between the two loaders and
     * the class does not. That keeps this file identical in both trees, which is worth more here
     * than the precision of a full name would buy.
     */
    public static boolean isMismatchScreen(Screen screen) {
        if (screen == null) return false;
        return "ModMismatchDisconnectedScreen".equals(screen.getClass().getSimpleName())
                || isRegistryScreen(screen);
    }

    /**
     * Whether this is the plain disconnect that a missing mod causes when no channel check caught
     * it first.
     *
     * <h2>The screen nobody can read</h2>
     *
     * <p>A server running a mod the client does not have does not always end in the loader's tidy
     * mod-mismatch screen. When the mod registers blocks and items - which is most of them - the
     * connection gets far enough to send registries, the client finds ids it has never heard of,
     * and vanilla disconnects with every single one of them printed:
     *
     * <pre>The server send registries with unknown keys: ResourceKey[minecraft:block /
     * biomeswevegone:blooming_aloe_vera], ResourceKey[minecraft:block /
     * biomeswevegone:rainbow_eucalyptus_planks], ...</pre>
     *
     * <p>Two thousand of those, scrolled off both ends of the window. It is the same information as
     * "you are missing Oh The Biomes We've Gone", and one namespace repeated is all of it: every
     * key names the mod that registered it. So the wall of text is read as what it is, a mod list,
     * and the player gets the ordinary offer instead of a screen they cannot even scroll.
     *
     * <p>Matched on the text and not on the class, because {@code DisconnectedScreen} is also every
     * ordinary kick - a ban, a whitelist, a timeout - and offering to download mods for those would
     * be worse than saying nothing.
     */
    private static boolean isRegistryScreen(Screen screen) {
        if (!"DisconnectedScreen".equals(screen.getClass().getSimpleName())) return false;
        String text = flatten(screen);
        return text.contains(REGISTRY_MARK) || text.contains(REGISTRY_MARK_ALT);
    }

    /**
     * What vanilla says, in the two shapes it has said it in.
     *
     * <p>Both are matched because the wording is not ours and has changed between versions. A
     * string that stops matching costs this feature and nothing else - the screen still opens, it
     * just goes back to being unreadable.
     */
    private static final String REGISTRY_MARK = "registries with unknown keys";

    private static final String REGISTRY_MARK_ALT = "Missing entries in registry";

    /**
     * What the server says when a mod's login payload could not be read, which is nearly nothing.
     *
     * <p>Vanilla's wording is "Invalid player data" and there is not one further word in it: no mod
     * name, no id, no hint that a mod was involved at all. It is what a player gets when a server
     * mod pushes something at the client during login and the client, not having that mod, cannot
     * make sense of it - Jade and a dozen others do exactly this.
     *
     * <p>It is also the case that used to be unbounded. The client is thrown off at the first mod
     * that does it, learns nothing, and meets the next one on the next attempt; a player with three
     * such mods missing gets the same blank screen three times. That is why the server's mod list
     * is now asked for during the configuration phase, before any of this can happen - see
     * {@link #serverToldUsEarly}. By the time this screen appears, the answer is already in hand.
     */
    private static final String INVALID_PLAYER_DATA = "multiplayer.disconnect.invalid_player_data";

    // ------------------------------------------------------- the automatic chain

    /**
     * The server WorldPack itself reconnected to after a restart, until that join is decided.
     *
     * <p>On that join a refusal whose fix needs nothing downloaded is applied without asking: the
     * player already asked, by pressing the fix that led here, and NeoForge simply reports in
     * rounds (extras first, then what is missing), so a second round is the same request
     * continuing. A join the player starts themselves never counts - that one opens the fix
     * screen and waits for a press.
     */
    private static volatile String autoRejoin = "";

    /** Called by the rejoin that follows a fix. */
    public static void markAutoRejoin(String address) {
        autoRejoin = address == null ? "" : address;
    }

    /**
     * Whether this refusal came from the automatic rejoin, consumed by asking.
     *
     * <p>Consumed so that it decides one refusal and no more: the next join, even to the same
     * server, is the player's own.
     */
    public static boolean takeAutoRejoin() {
        String was = autoRejoin;
        autoRejoin = "";
        return !was.isEmpty() && was.equalsIgnoreCase(address());
    }

    /** How many fixes in a row may be applied without a press before the chain stops. */
    private static final int MAX_AUTO_FIXES = 3;

    /**
     * Whether another unattended fix is allowed for this server.
     *
     * <p>A chain that never reaches the world - a fix that does not fix, a server that changes its
     * mods between attempts - would otherwise restart the game for ever. After three the fix
     * screen opens and waits like any other. The count is on disk because the chain runs across
     * restarts, and it is cleared by a join that works.
     */
    public static boolean mayAutoFix(String address) {
        return autoFixes(address) < MAX_AUTO_FIXES;
    }

    public static void countAutoFix(String address) {
        writeAutoFixes(address, autoFixes(address) + 1);
    }

    private static void resetAutoFixes(String address) {
        if (autoFixes(address) > 0) writeAutoFixes(address, 0);
    }

    private static java.nio.file.Path autoFixFile() {
        return WorldPackMod.gameDir().resolve("config").resolve("worldpack")
                .resolve("auto-fixes.txt");
    }

    private static int autoFixes(String address) {
        try {
            java.nio.file.Path file = autoFixFile();
            if (!java.nio.file.Files.isRegularFile(file)) return 0;
            for (String line : java.nio.file.Files.readAllLines(file)) {
                String[] parts = line.split("\t");
                if (parts.length == 2 && parts[0].equalsIgnoreCase(address)) {
                    return Integer.parseInt(parts[1].trim());
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            // Unreadable counts as none; the worst case is one more automatic attempt.
        }
        return 0;
    }

    private static void writeAutoFixes(String address, int count) {
        try {
            java.nio.file.Path file = autoFixFile();
            List<String> out = new ArrayList<>();
            if (java.nio.file.Files.isRegularFile(file)) {
                for (String line : java.nio.file.Files.readAllLines(file)) {
                    String[] parts = line.split("\t");
                    if (parts.length == 2 && !parts[0].equalsIgnoreCase(address)) out.add(line);
                }
            }
            if (count > 0) out.add(address + "\t" + count);
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.write(file, out);
        } catch (java.io.IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not record the automatic fix count: {}", e.toString());
        }
    }

    /**
     * Whether the last connection got as far as the world. Set by {@link #loggedIn}, cleared by
     * every new attempt.
     */
    private static volatile boolean inWorld;

    /**
     * Whether this is a join that died on the socket before it got anywhere.
     *
     * <h2>Why it is worth a second look</h2>
     *
     * <p>A server that refuses a join sends its reasons and closes. When the client was still
     * sending, a Linux server answers the close with a reset, and a Windows client that receives a
     * reset throws away what it had received and not yet read - the reasons, and the disconnect
     * that would have shown them. What is left is "Internal Exception: Connection reset", which
     * says nothing about mods and gives WorldPack nothing to fix. It is a race, and the same join
     * tried again often comes back with the real screen.
     *
     * <p>Only a connection that never reached the world counts: a server that crashed under a
     * player is the same exception, and reconnecting to that in a loop would be no help at all.
     * Matched on the exception's class name in the reason, which is the same in every language,
     * rather than on its message, which is not.
     */
    public static boolean isDroppedMidJoin(Screen screen) {
        if (screen == null || inWorld) return false;
        if (!"DisconnectedScreen".equals(screen.getClass().getSimpleName())) return false;
        if (!keysOn(screen).contains("disconnect.genericReason")) return false;
        String text = flatten(screen);
        return text.contains("java.net.SocketException") || text.contains("java.io.IOException");
    }

    /**
     * Whether this is the disconnect that names nothing.
     *
     * <p>Matched on the translation key rather than on the class, because {@code DisconnectedScreen}
     * is also every ordinary kick, and on the key rather than the text so that it holds in every
     * language. The registry disconnect is excluded because it is the same class and has its own
     * handling, which reads real mod ids out of the message.
     *
     * <p>Nothing is read <em>off</em> this screen - there is nothing on it to read. It is a signal
     * to offer what the configuration phase already told us, and when it told us nothing the
     * player sees the screen exactly as they would without WorldPack.
     */
    public static boolean isSilentFailure(Screen screen) {
        if (screen == null) return false;
        if (!"DisconnectedScreen".equals(screen.getClass().getSimpleName())) return false;
        if (isRegistryScreen(screen)) return false;
        return keysOn(screen).contains(INVALID_PLAYER_DATA);
    }

    /**
     * The namespaces named in a registry disconnect, which are mod ids.
     *
     * <p>{@code ResourceKey[minecraft:block / biomeswevegone:baobab_door]} - the one after the
     * slash is the mod that registered it, and the one before is the registry it went into. Taking
     * the wrong one would report {@code minecraft} as a missing mod, which is why this reads the
     * bracket rather than every colon in the text.
     */
    private static Set<String> namespacesIn(String text) {
        Set<String> out = new LinkedHashSet<>();
        java.util.regex.Matcher matcher = REGISTRY_KEY.matcher(text);
        while (matcher.find()) out.add(matcher.group(1).toLowerCase(Locale.ROOT));
        return out;
    }

    private static final java.util.regex.Pattern REGISTRY_KEY =
            java.util.regex.Pattern.compile("/\\s*([a-z0-9_.-]+):");

    /** Every bit of text on a screen, run together. */
    private static String flatten(Screen screen) {
        StringBuilder out = new StringBuilder(screen.getTitle().getString());
        for (Component component : components(screen)) {
            out.append(' ').append(component.getString());
        }
        return out.toString();
    }

    /**
     * The same walk, read for meaning rather than for words.
     *
     * <p>Translation keys and not text, because the text is whatever language the player is in and
     * a match on an English sentence is a feature that works for English speakers. The keys are the
     * game's own identifiers and are the same everywhere.
     */
    private static Set<String> keysOn(Screen screen) {
        Set<String> out = new LinkedHashSet<>();
        keys(screen.getTitle(), out);
        for (Component component : components(screen)) keys(component, out);
        return out;
    }

    /**
     * Every component a screen is holding, from whatever fields hold them.
     *
     * <p>Reflective and forgiving: the field is {@code reason} on one version and inside a
     * {@code DisconnectionDetails} record on another, and neither name is worth depending on when
     * "read all of them" costs the same.
     */
    private static List<Component> components(Screen screen) {
        List<Component> out = new ArrayList<>();
        Class<?> type = screen.getClass();
        while (type != null && type != Object.class) {
            for (Field field : type.getDeclaredFields()) {
                try {
                    field.setAccessible(true);
                    Object value = field.get(screen);
                    if (value instanceof Component component) {
                        out.add(component);
                    } else if (value != null && value.getClass().isRecord()) {
                        // DisconnectionDetails, in the versions that have one. Its components are
                        // its record components, and asking for them is cheaper than knowing which.
                        for (java.lang.reflect.RecordComponent part
                                : value.getClass().getRecordComponents()) {
                            Object inner = part.getAccessor().invoke(value);
                            if (inner instanceof Component component) {
                                out.add(component);
                            } else if (inner instanceof java.util.Optional<?> maybe
                                    && maybe.orElse(null) instanceof Component component) {
                                out.add(component);
                            }
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    // One unreadable field is one fewer sentence, never a crash on a screen the
                    // player is already stuck on.
                    WorldPackMod.LOGGER.debug("Could not read {}: {}", field.getName(),
                            e.toString());
                }
            }
            type = type.getSuperclass();
        }
        return out;
    }

    /**
     * What a rejection named, sorted by direction, or {@link JoinPlan.Rejection#NONE} when it could
     * not be read.
     *
     * <p>Empty is a perfectly good answer and the caller treats it as one: nothing read means no
     * offer, and the player keeps the screen the loader gave them.
     */
    public static JoinPlan.Rejection read(Screen screen) {
        Set<String> extra = new LinkedHashSet<>();
        Set<String> missing = new LinkedHashSet<>();
        Set<String> versions = new LinkedHashSet<>();
        Map<String, Set<String>> asked = new LinkedHashMap<>();
        // The vanilla registry disconnect, which has no fields to read and says everything in
        // one string. Handled first and on its own: none of the loader shapes below apply to it.
        if (isRegistryScreen(screen)) {
            Set<String> named = namespacesIn(flatten(screen));
            named.removeAll(NOT_MODS);
            return new JoinPlan.Rejection(List.of(), new ArrayList<>(named), List.of());
        }

        try {
            Map<String, Object> found = fields(screen);

            // Forge. The boolean decides everything, so without it the one-sided list is skipped
            // entirely rather than assigned a direction by hope.
            Object direction = found.get(FORGE_DIRECTION);
            if (direction instanceof Boolean fromServer) {
                collect(found.get(FORGE_ONE_SIDED), fromServer ? extra : missing);
            }
            collect(found.get(FORGE_VERSIONS), versions);

            // NeoForge. One map, every entry carrying its own direction.
            if (found.get(NEO_ALL) instanceof Map<?, ?> all) {
                for (Map.Entry<?, ?> entry : all.entrySet()) {
                    Set<String> keys = new LinkedHashSet<>();
                    if (entry.getValue() instanceof Component reason) keys(reason, keys);
                    boolean clientHasIt = keys.stream().anyMatch(k -> k.endsWith(NEO_CLIENT_HAS_IT));
                    boolean serverHasIt = keys.stream().anyMatch(k -> k.endsWith(NEO_SERVER_HAS_IT));
                    if (clientHasIt == serverHasIt) {
                        // Neither, or somehow both. Every other failure key - the flow and version
                        // ones - describes a channel both sides registered, which is a version
                        // problem and not something to add or remove.
                        add(entry.getKey(), versions);
                    } else {
                        add(entry.getKey(), clientHasIt ? extra : missing);
                        // The server's own channel names, which is the only description of its
                        // build that ever crosses the wire. See serverChannels.
                        if (serverHasIt) note(entry.getKey(), asked);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Includes the SecurityException and InaccessibleObjectException a future JVM could
            // raise. A loader that has moved on is not a crash; it is one fewer feature.
            WorldPackMod.LOGGER.debug("Could not read the mod mismatch details: {}", e.toString());
            return JoinPlan.Rejection.NONE;
        }

        extra.removeAll(NOT_MODS);
        missing.removeAll(NOT_MODS);
        versions.removeAll(NOT_MODS);
        for (String id : NOT_MODS) asked.remove(id);
        // Kept even when this round names nothing else useful: the round that identifies a build
        // disagreement is not always the round that can act on it.
        if (!asked.isEmpty()) serverChannels = asked;
        return new JoinPlan.Rejection(new ArrayList<>(extra), new ArrayList<>(missing),
                new ArrayList<>(versions));
    }

    /** The allow-listed fields this screen actually has, read once. */
    private static Map<String, Object> fields(Screen screen) throws ReflectiveOperationException {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (Field field : screen.getClass().getDeclaredFields()) {
            if (!FIELDS.contains(field.getName())) continue;
            field.setAccessible(true);
            out.put(field.getName(), field.get(screen));
        }
        return out;
    }

    /** Takes namespaces out of whatever shape the field turned out to be. */
    private static void collect(Object value, Set<String> into) {
        if (value instanceof Map<?, ?> map) {
            for (Object key : map.keySet()) add(key, into);
        } else if (value instanceof Collection<?> collection) {
            for (Object element : collection) add(element, into);
        }
    }

    private static void add(Object key, Set<String> into) {
        if (key instanceof ResourceLocation id) {
            into.add(id.getNamespace().toLowerCase(Locale.ROOT));
        }
    }

    /**
     * The channel names the server required, kept per mod, for identifying its build.
     *
     * <h2>The part of a rejection that was being thrown away</h2>
     *
     * <p>A rejection is a list of {@link ResourceLocation}s and only the namespace was ever read,
     * because only "which mod" was ever the question. The path was written off in the class comment
     * above as meaning nothing here.
     *
     * <p>It means the version. A channel is registered from a string constant in the mod's own
     * code, so the set of paths under one namespace is a description of the server's build precise
     * enough to pick it out of that project's releases - which is what
     * {@link com.example.worldpack.core.ChannelFingerprint} does with them, and the only reason a
     * build disagreement is fixable at all.
     *
     * <p>Only the ones the <b>server</b> required and this client lacks are kept. The other
     * direction describes the build sitting on this disk, which nobody needs identifying.
     *
     * <p>Session-only, deliberately. These describe one connection, they are large, and the next
     * attempt at the same server produces them again. Nothing is written to disk.
     */
    private static volatile Map<String, Set<String>> serverChannels = Map.of();

    /** Channel paths the server asked for, by mod id. Empty unless a rejection has been read. */
    public static Map<String, Set<String>> wantedChannels() {
        return serverChannels;
    }

    /** Those of them for mods that turned out to be a build disagreement, and only those. */
    public static Map<String, Set<String>> channelsFor(Collection<String> modIds) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (String id : modIds) {
            if (id == null) continue;
            Set<String> names = serverChannels.get(id.toLowerCase(Locale.ROOT));
            if (names != null && !names.isEmpty()) out.put(id.toLowerCase(Locale.ROOT), names);
        }
        return out;
    }

    private static void note(Object key, Map<String, Set<String>> into) {
        if (!(key instanceof ResourceLocation id)) return;
        into.computeIfAbsent(id.getNamespace().toLowerCase(Locale.ROOT),
                k -> new LinkedHashSet<>()).add(id.getPath().toLowerCase(Locale.ROOT));
    }

    /**
     * Every translation key in a component, arguments and siblings included.
     *
     * <p>NeoForge wraps the reason it cares about inside {@code failure.mod} — twice, in fact, once
     * in the negotiator and once in the screen's constructor — so the key that carries the
     * direction is an argument of an argument, never the outermost node.
     */
    private static void keys(Component component, Set<String> into) {
        if (component == null) return;
        if (component.getContents() instanceof TranslatableContents translatable) {
            into.add(translatable.getKey());
            for (Object arg : translatable.getArgs()) {
                if (arg instanceof Component nested) keys(nested, into);
            }
        }
        for (Component sibling : component.getSiblings()) keys(sibling, into);
    }

    // ------------------------------------------------------------------ the offer

    /**
     * What to do when a server says which mods it is running.
     *
     * <h2>The join nobody is told about</h2>
     *
     * <p>Every other path in this class starts from a refusal. This one starts from a join that
     * <b>worked</b>. A server ran Guard Villagers, the client did not have it, the loader let the
     * connection through, and the guards turned up as skeletons - because an entity type the client
     * cannot resolve is not a disconnect, it is a fallback. Nothing was wrong enough to reject and
     * nothing said anything, so the player's only clue was that the mobs looked odd.
     *
     * <p>The status ping cannot cover this on NeoForge: it carries a mod <em>count</em> and no
     * names, which is why {@code ServerCheckScreen} says it has nothing to compare. So the answer
     * comes over WorldPack's own channel, in reply to the hello the client already sends - the one
     * place where both ends are known to speak and a list can simply be asked for.
     *
     * <p><b>Told, not fixed.</b> A server's mod list includes mods no client needs - anything
     * server-side only - and this cannot tell which is which. So it names them and stops. The note
     * it leaves is the same one a rejection leaves, so the offer is already built and waiting the
     * next time the player opens the server list; nothing is downloaded, switched or restarted on
     * the strength of a list that arrived unasked.
     *
     * @param entries {@code id} and version, tab separated, as the server sent them
     */
    public static void serverToldUs(List<String> entries) {
        if (isOurOwn()) return;
        if (told) return;
        Map<String, String> theirs = theirMods(entries);
        if (theirs.isEmpty()) return;
        told = true;

        List<String> missing = missingFrom(theirs);
        String address = address();
        if (missing.isEmpty()) {
            // Said plainly rather than left standing: an old note about this server would otherwise
            // outlive the download that answered it.
            JoinNotes.clear(WorldPackMod.gameDir(), address);
            return;
        }

        rejection = JoinNotes.replace(WorldPackMod.gameDir(), address,
                new JoinPlan.Rejection(List.of(), missing, List.of()));
        rememberVersions(theirs);
        rememberNames(theirNames(entries));
        WorldPackMod.LOGGER.info("This server runs {} mod(s) this client does not have: {}",
                missing.size(), missing);
        tell(missing);
    }

    /**
     * The same list, arriving before the player is in the world.
     *
     * <h2>Why it is worth arriving early</h2>
     *
     * <p>A join is not one check that passes or fails; it is a queue of them, and each one throws
     * the client off at the first thing it disagrees with. The loader compares channels, then
     * vanilla sends registries and the client complains about ids it has never seen, then a mod
     * pushes a login payload the client cannot read and the connection ends with
     * {@code Invalid player data} and no further information. Each of those was a separate round of
     * "fix it and try again", and the last kind repeats once per mod that does it.
     *
     * <p>So on a loader that has a configuration phase, the server sends its mod list at the start
     * of it - before registries, and long before any mod's login payload. The client then holds the
     * complete answer no matter which of those checks ends the connection, and a screen that says
     * nothing can still offer everything. See {@code NetChannel}, where the send is made from the
     * event that runs just before the first configuration task starts.
     *
     * <p><b>Quiet on purpose.</b> Nothing is said in chat, because there is no player to say it to
     * yet, and nothing is downloaded or switched: this is a note being taken, exactly as a rejection
     * would be. If the join then works, {@link #loggedIn} replays it as the ordinary in-world
     * message.
     */
    public static void serverToldUsEarly(List<String> entries) {
        if (isOurOwn()) return;
        Map<String, String> theirs = theirMods(entries);
        if (theirs.isEmpty()) return;

        String address = address();
        early = new ArrayList<>(entries);
        earlyAddress = address;

        List<String> missing = missingFrom(theirs);
        if (missing.isEmpty()) {
            JoinNotes.clear(WorldPackMod.gameDir(), address);
            rejection = JoinPlan.Rejection.NONE;
            return;
        }

        rejection = JoinNotes.replace(WorldPackMod.gameDir(), address,
                new JoinPlan.Rejection(List.of(), missing, List.of()));
        rememberVersions(theirs);
        rememberNames(theirNames(entries));
        WorldPackMod.LOGGER.info("Before this join finished, the server said it runs {} mod(s) "
                + "this client does not have: {}", missing.size(), missing);
    }

    /**
     * The join worked, so the notes about this server stop describing it - and anything the
     * configuration phase found gets said out loud.
     *
     * <h2>Why both halves are one method</h2>
     *
     * <p>They have to happen in this order and nothing else may come between them. Getting in is
     * the only unambiguous evidence that the notes are stale, so the clear has to happen; but the
     * configuration phase may have written a note two seconds earlier that is about the server the
     * player is now standing on, and clearing that would throw away the one thing worth keeping. Two
     * listeners on the same event would have run in whatever order the bus chose, and one of the two
     * orders is wrong.
     *
     * @param serverIp the address that was joined, or null for a world of this client's own
     */
    public static void loggedIn(String serverIp) {
        inWorld = true;
        autoRejoin = "";
        if (serverIp != null && !serverIp.isBlank()) resetAutoFixes(serverIp);
        if (serverIp != null && !serverIp.isBlank()) joined(serverIp);
        told = false;

        List<String> pending = early;
        String about = earlyAddress;
        early = List.of();
        earlyAddress = "";
        // Only when it is about this server. A connection that failed leaves its findings behind,
        // and replaying them against the next server joined would name that one's missing mods as
        // this one's.
        if (!pending.isEmpty() && about.equals(serverIp == null ? "" : serverIp)) {
            serverToldUs(pending);
        }
    }

    /** Whether the server on the other end is this same computer, which has nothing to tell us. */
    private static boolean isOurOwn() {
        // Singleplayer answers its own hello. The integrated server is this JVM, running this
        // client's mods, so "the server has mods you do not have" cannot be true - and anything
        // reported here would be an artefact of how the two lists are gathered rather than a
        // difference between two computers. Nothing to compare, so nothing to say.
        Minecraft self = Minecraft.getInstance();
        return self != null && self.hasSingleplayerServer();
    }

    /**
     * The wire form - {@code id}, version, name - as a map of id to version.
     *
     * <p>Tolerant of an entry with fewer fields than that, because an older server sends two and
     * one that predates versions sends one. A field that is not there is an empty string, which is
     * what "nothing said" already meant everywhere downstream.
     */
    private static Map<String, String> theirMods(List<String> entries) {
        Map<String, String> theirs = new java.util.LinkedHashMap<>();
        for (String entry : entries) {
            String[] parts = split(entry);
            if (parts == null) continue;
            theirs.put(parts[0], parts[1]);
        }
        theirs.remove(WorldPackMod.MODID);
        return theirs;
    }

    /**
     * The same entries as a map of id to the name the mod calls itself.
     *
     * <p>Only the ones that carried one: an older server sends no third field, and an empty map is
     * exactly what this was before the field existed.
     */
    private static Map<String, String> theirNames(List<String> entries) {
        Map<String, String> names = new java.util.LinkedHashMap<>();
        for (String entry : entries) {
            String[] parts = split(entry);
            if (parts == null || parts[2].isEmpty()) continue;
            names.put(parts[0], parts[2]);
        }
        names.remove(WorldPackMod.MODID);
        return names;
    }

    /** One entry as id, version, name, or null when it names nothing worth having. */
    private static String[] split(String entry) {
        if (entry == null || entry.isBlank()) return null;
        String[] parts = entry.split("\t", 3);
        String id = parts[0].trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty() || NOT_MODS.contains(id)) return null;
        return new String[] {
                id,
                parts.length > 1 ? parts[1].trim() : "",
                parts.length > 2 ? parts[2].trim() : "",
        };
    }

    /** Which of those ids this computer cannot provide. */
    private static List<String> missingFrom(Map<String, String> theirs) {
        // What this computer can provide, from the jars rather than from the loader: a parked jar
        // counts as "you have it" for the purpose of not telling somebody to download it again.
        //
        // Bundled ids count too, and leaving them out was a bug with a very confusing face. A
        // server lists what the loader is running, and the loader runs the mods inside
        // META-INF/jarjar/ as real mods; ModJar.modIds() deliberately leaves those out, because it
        // answers "which jar owns this id?" and a library embedded in a dozen jars must not make
        // all twelve collide. Asking an ownership question and reading the answer as "is it
        // installed?" named fabric_api_base, veil and every other carried module as missing while
        // the game was running them - see the note on ModJar#provides, which says exactly this.
        Set<String> here = new LinkedHashSet<>();
        for (ModJar jar : ModFolderScanner.scan(WorldPackMod.gameDir())) {
            for (String id : jar.modIds()) here.add(id.toLowerCase(Locale.ROOT));
            for (ModEntry inside : jar.bundled()) {
                here.add(inside.modId().toLowerCase(Locale.ROOT));
            }
        }

        List<String> missing = new ArrayList<>();
        for (String id : theirs.keySet()) {
            if (!here.contains(id)) missing.add(id);
        }
        return missing;
    }

    /**
     * Says it in chat, once, where somebody standing in the world will see it.
     *
     * <p>No screen is opened. The player is in a world that is working - the mods they are short of
     * are the server's business until they decide otherwise - and taking the game away from
     * somebody who has just joined would be a worse manner than the problem deserves.
     */
    private static void tell(List<String> all) {
        net.minecraft.client.Minecraft client = net.minecraft.client.Minecraft.getInstance();
        client.execute(() -> {
            if (client.player == null) return;
            // Only the ones that put something into the game. The player is in the world, so the
            // loader has already checked blocks, items and entities, and a server mod with any of
            // those that this client lacked would have stopped the join. What is left is mostly
            // performance and client-side mods running on the server for nothing - Lithium,
            // FerriteCore, CIT Resewn - and "things from those mods will look wrong" was simply
            // untrue of them. The test is the registries this client received from the server: a
            // mod with no entry in any of them has nothing to show.
            Set<String> present = new java.util.HashSet<>();
            net.minecraft.client.multiplayer.ClientPacketListener connection = client.getConnection();
            if (connection != null) {
                connection.registryAccess().registries().forEach(entry ->
                        entry.value().keySet().forEach(key -> present.add(key.getNamespace())));
            }
            List<String> missing = new ArrayList<>();
            for (String id : all) if (present.contains(id)) missing.add(id);
            if (missing.isEmpty()) {
                WorldPackMod.LOGGER.info("None of those {} mod(s) adds anything this client "
                        + "received, so nothing is said in chat; /worldpackfix still lists them.",
                        all.size());
                return;
            }
            client.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    "WorldPack: this server runs " + missing.size() + " mod(s) you do not have: "
                            + String.join(", ", missing))
                    .withStyle(net.minecraft.ChatFormatting.GOLD), false);
            // Clickable, and to a client command, because the alternative advice - go back to
            // the server list and check the server - relies on a ping that NeoForge answers with a
            // mod count and no names. There is nothing there to compare, so there is nothing there
            // to press.
            client.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    "Things from those mods will look wrong. Click here, or run /worldpackfix, "
                            + "to see what WorldPack can do about it.")
                    .withStyle(style -> style
                            .withColor(net.minecraft.ChatFormatting.AQUA)
                            .withUnderlined(true)
                            .withClickEvent(new net.minecraft.network.chat.ClickEvent(
                                    net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND,
                                    "/worldpackfix"))), false);
        });
    }

    /**
     * Remembers what the rejection said, so the screen can be opened from a button.
     *
     * <p>Added to what earlier attempts at the same server said rather than replacing it. A loader
     * reports one direction per rejection and the game restarts between rounds, so without
     * {@link JoinNotes} round two offers a pack containing exactly the mod round one refused. See
     * that class for the whole of it.
     */
    public static void remember(JoinPlan.Rejection what) {
        rejection = JoinNotes.merge(WorldPackMod.gameDir(), address(), what);
    }

    /**
     * Remembers a complete answer, replacing anything earlier rounds said.
     *
     * <p>For the status ping, which sees both directions at once and describes the server as it is
     * now. Merging that with an older round could resurrect a mod that has stopped being a problem.
     *
     * @param server the address that was asked, which is not necessarily the one being connected to
     */
    public static void rememberComplete(String server, JoinPlan.Rejection what) {
        rejection = JoinNotes.replace(WorldPackMod.gameDir(), server, what);
    }

    /**
     * Forgets a server because a join to it worked.
     *
     * <p>The only unambiguous evidence that the notes have stopped describing anything. A pack
     * switch is a player trying something; getting in is the thing working.
     */
    public static void joined(String server) {
        JoinNotes.clear(WorldPackMod.gameDir(), server);
    }

    /**
     * The server this client is dealing with, for anything that has to act on it.
     *
     * <p>Public because a fix screen has to write the address down before the restart that follows
     * it: after a relaunch there is no connection left to ask. Empty is the ordinary answer in
     * singleplayer and on the way out of one.
     */
    public static String currentAddress() {
        return address();
    }

    /**
     * The address of a connection being attempted, remembered while it is still knowable.
     *
     * <h2>Why asking the game is not enough</h2>
     *
     * <p>{@code Minecraft.getCurrentServer()} answers from the <b>play</b> connection - in 1.21 it
     * is literally {@code getConnection().getServerData()}, and {@code getConnection()} is the play
     * listener. A mod mismatch is decided during login and configuration, so at the only moment
     * this class is ever asked, there is no play connection and the answer is null.
     *
     * <p>Which quietly disabled everything that keys on a server. {@link JoinNotes} takes an empty
     * address as "no server" and writes nothing, so no round of a rejection could ever see what the
     * round before it was told - and the two-round build disagreement that class exists to catch
     * could not be caught, because there was never a first round on file. The rejoin after a fix
     * was off for the same reason: no address, nothing to reconnect to, and the player sent back to
     * the title screen to find the server by hand.
     *
     * <p>None of that was visible as a failure. The file simply never appeared.
     *
     * <p>So the address is taken while the connection screen is up, which is the last screen that
     * has one. Read off the {@code Connection} rather than from a field of the screen: the screen
     * keeps the connection under a name that can change between versions, while the connection's
     * own type cannot, and this file is shared between two loaders that would not agree about the
     * name.
     */
    private static volatile String attempting = "";

    /**
     * Notices the address of a connection in progress. Cheap, and called every frame.
     *
     * <p>Every failure is a no-op: this is a nicety that makes the notes and the rejoin work, and
     * a loader that has moved the furniture costs those two things rather than a crash on the
     * connection screen.
     */
    public static void noticeConnecting(Screen screen) {
        if (screen == null || !"ConnectScreen".equals(screen.getClass().getSimpleName())) return;
        inWorld = false;
        try {
            for (java.lang.reflect.Field field : screen.getClass().getDeclaredFields()) {
                if (!net.minecraft.network.Connection.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                if (!(field.get(screen) instanceof net.minecraft.network.Connection connection)) {
                    continue;
                }
                java.net.SocketAddress remote = connection.getRemoteAddress();
                if (!(remote instanceof java.net.InetSocketAddress inet)) continue;
                String host = inet.getHostString();
                if (host == null || host.isBlank()) continue;
                // The port is part of the identity - two servers on one host are two servers -
                // but the default one is left off, because that is how the server list writes an
                // address and these two have to agree. A note filed under "host:25565" that every
                // other reader looks up as "host" is a note nobody will ever find again.
                attempting = inet.getPort() == 25565 ? host : host + ":" + inet.getPort();
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Not worth a line per frame. The cost is a note that is not written.
        }
    }

    /**
     * The server this client is dealing with, or empty when there is not one.
     *
     * <p>The play connection first, because it is authoritative and carries the address the player
     * typed or picked. The connection attempt second, for the whole of login and configuration -
     * which is where every mod mismatch is decided. See {@link #noticeConnecting}.
     */
    private static String address() {
        ServerData server = Minecraft.getInstance().getCurrentServer();
        if (server != null && server.ip != null && !server.ip.isBlank()) return server.ip;
        return attempting;
    }

    public static JoinPlan.Rejection rejection() {
        return rejection;
    }

    /**
     * What is on file about one particular server.
     *
     * <h2>Why the address has to be part of the question</h2>
     *
     * <p>{@link #rejection()} is the last answer this session arrived at, about whichever server
     * produced it. That was harmless while the only way to get one was to be rejected by the server
     * you were looking at. It stopped being harmless when a note could be left by a join that
     * <em>worked</em>: join one server, learn it runs three mods you lack, go back to the list, and
     * every other server there would offer to fix you up with the first one's mods.
     *
     * <p>So a screen that is asking about a named server asks with the name.
     */
    public static JoinPlan.Rejection knownFor(String serverIp) {
        if (serverIp == null || serverIp.isBlank()) return JoinPlan.Rejection.NONE;
        return JoinNotes.read(WorldPackMod.gameDir(), serverIp);
    }

    /** The offer for one named server, built from what is on file about that server alone. */
    public static JoinPlan.Offer offerFor(String serverIp) {
        JoinPlan.Rejection known = knownFor(serverIp);
        if (known.isEmpty()) return JoinPlan.NOTHING;
        return JoinPlan.decide(known, ModFolderScanner.scan(WorldPackMod.gameDir()),
                Storage.loadProfiles(WorldPackMod.gameDir()), versions());
    }

    /**
     * Remembers the versions a server said it was running, from a status ping.
     *
     * <p>Kept lowercase-keyed to match how mod ids are stored everywhere else here.
     */
    /**
     * Remembers what a server called each of its mods, for the lookup that has to search by name.
     *
     * <p>Replaced rather than merged, like the versions beside it: this describes one server as it
     * is now, and a name left over from another one is worse than no name at all.
     */
    public static void rememberNames(Map<String, String> names) {
        Map<String, String> copy = new java.util.LinkedHashMap<>();
        if (names != null) {
            for (Map.Entry<String, String> entry : names.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                copy.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        serverNames = copy;
    }

    /**
     * What the server called this mod, or null when nothing said.
     *
     * <p>Null is an ordinary answer: a rejection screen names ids and no names, and so does an
     * older server. The lookup that uses this simply has one fewer search to make.
     */
    public static String naming(String modId) {
        if (modId == null) return null;
        String name = serverNames.get(modId.toLowerCase(Locale.ROOT));
        return name == null || name.isBlank() ? null : name;
    }

    public static void rememberVersions(Map<String, String> versions) {
        Map<String, String> copy = new java.util.LinkedHashMap<>();
        if (versions != null) {
            for (Map.Entry<String, String> entry : versions.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                copy.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        serverVersions = copy;
    }

    /**
     * The version a server said it had of this mod, or null when nothing said.
     *
     * <p>Null is the ordinary answer, not an error: the loader's rejection screen names ids and no
     * versions, so a fix built from one has nothing to offer here and asks for the newest build as
     * it always did.
     */
    public static String wanted(String modId) {
        if (modId == null) return null;
        String version = serverVersions.get(modId.toLowerCase(Locale.ROOT));
        // Forge fills a mod with no version in its metadata with this, and it names no build.
        return version == null || version.isBlank() || "NONE".equals(version) ? null : version;
    }

    /** Everything a ping said about versions, for the parts of the plan that weigh them. */
    public static Map<String, String> versions() {
        return serverVersions;
    }

    public static void forget() {
        rejection = JoinPlan.Rejection.NONE;
        serverVersions = Map.of();
        serverNames = Map.of();
    }

    /**
     * Works out what to offer, from what is on this disk right now.
     *
     * <p>Recomputed on demand rather than cached with the ids: a player can be sitting on this
     * screen having just dropped a jar into {@code mods/} in another window — or having just had
     * WorldPack download one — and the cheap answer being right is worth more than the
     * microseconds.
     */
    public static JoinPlan.Offer offer() {
        if (rejection.isEmpty()) {
            return new JoinPlan.Offer(JoinPlan.Tier.NOTHING_TO_DO, null, List.of(), List.of(),
                    List.of());
        }
        java.nio.file.Path gameDir = WorldPackMod.gameDir();
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        List<LoadoutProfile> packs = Storage.loadProfiles(gameDir);
        return JoinPlan.decide(rejection, jars, packs, serverVersions);
    }
}
