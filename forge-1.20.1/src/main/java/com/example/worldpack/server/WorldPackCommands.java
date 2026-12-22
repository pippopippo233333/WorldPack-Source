package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.agent.WorldPackAgent;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.Issue;
import com.example.worldpack.core.ClientSide;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.NewJars;
import com.example.worldpack.core.PackShare;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.PackConfigs;
import com.example.worldpack.core.ServerSettings;
import com.example.worldpack.core.Side;
import com.example.worldpack.core.Storage;
import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.net.WorldPackNet;
import com.example.worldpack.server.menu.Menus;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.List;

/**
 * {@code /worldpack} — everything ServerPack can do, before there is a menu to do it from.
 *
 * <p>The commands are built first and the chest GUI will sit on top of them, not beside them. The
 * console has no inventory, so anything reachable only by clicking an item is unreachable to the
 * operator this is for — and a server whose owner is on SSH with no game client open is the normal
 * case, not the edge one.
 *
 * <h2>Two things this file has to keep getting right</h2>
 *
 * <p><b>Messages are {@link Component#literal}, never translatable.</b> A vanilla client has no
 * WorldPack language file, so a translation key arrives as the raw key. The players and admins who
 * most need to read these are precisely the ones with nothing installed.
 *
 * <p><b>Permission is checked twice, deliberately.</b> Brigadier's {@code requires} decides whether
 * the command is even offered, and it is re-checked when the command runs. {@code requires} is
 * evaluated when the command tree is sent to a client and cached there, so a change to the access
 * rule would not reach an already-connected player until they reconnect. The check at execution is
 * the one that is actually true.
 */
public final class WorldPackCommands {

    private WorldPackCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("worldpack")
                .requires(WorldPackCommands::mayUse)
                .executes(c -> status(c.getSource()));

        root.then(Commands.literal("list").executes(c -> list(c.getSource())));
        root.then(Commands.literal("status").executes(c -> status(c.getSource())));

        root.then(Commands.literal("info")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> info(c.getSource(),
                                StringArgumentType.getString(c, "pack")))));

        root.then(Commands.literal("switch")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> doSwitch(c.getSource(),
                                StringArgumentType.getString(c, "pack")))));

        root.then(Commands.literal("cancel").executes(c -> cancel(c.getSource())));

        root.then(Commands.literal("menu").executes(c -> menu(c.getSource())));

        root.then(LoaderCommands.branch());
        root.then(LoaderCommands.cleanupBranch());

        root.then(Commands.literal("agent")
                .executes(c -> agent(c.getSource(), false))
                .then(Commands.literal("install")
                        .executes(c -> agent(c.getSource(), false))
                        .then(Commands.literal("confirm")
                                .executes(c -> agent(c.getSource(), true)))));

        root.then(Commands.literal("create")
                .then(Commands.argument("name", StringArgumentType.string())
                        .executes(c -> create(c.getSource(),
                                StringArgumentType.getString(c, "name")))));

        root.then(Commands.literal("mods")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> mods(c.getSource(), StringArgumentType.getString(c, "pack")))
                        .then(Commands.literal("enable")
                                .then(Commands.argument("mod", StringArgumentType.string())
                                        .suggests((c, b) -> suggestMods(c, b))
                                        .executes(c -> setMod(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                StringArgumentType.getString(c, "mod"), true))))
                        .then(Commands.literal("disable")
                                .then(Commands.argument("mod", StringArgumentType.string())
                                        .suggests((c, b) -> suggestMods(c, b))
                                        .executes(c -> setMod(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                StringArgumentType.getString(c, "mod"), false))))
                        // Version pinning, which the client has had all along and a server has
                        // not. Named by jar file rather than by mod id, because the whole point is
                        // choosing between two files that claim the same id.
                        .then(Commands.literal("pin")
                                .then(Commands.argument("jar", StringArgumentType.greedyString())
                                        .suggests((c, b) -> suggestJars(b))
                                        .executes(c -> setPin(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                fileName(c, "jar"), true))))
                        .then(Commands.literal("unpin")
                                .then(Commands.argument("jar", StringArgumentType.greedyString())
                                        .suggests((c, b) -> suggestJars(b))
                                        .executes(c -> setPin(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                fileName(c, "jar"), false))))));

        root.then(Commands.literal("copy")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(c -> copy(c.getSource(),
                                        StringArgumentType.getString(c, "pack"),
                                        StringArgumentType.getString(c, "name"))))));

        root.then(Commands.literal("rename")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(c -> rename(c.getSource(),
                                        StringArgumentType.getString(c, "pack"),
                                        StringArgumentType.getString(c, "name"))))));

        root.then(Commands.literal("delete")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> delete(c.getSource(),
                                StringArgumentType.getString(c, "pack"), false))
                        .then(Commands.literal("confirm")
                                .executes(c -> delete(c.getSource(),
                                        StringArgumentType.getString(c, "pack"), true)))));

        root.then(Commands.literal("world")
                .executes(c -> worlds(c.getSource()))
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> worldOf(c.getSource(),
                                StringArgumentType.getString(c, "pack")))
                        .then(Commands.literal("new")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .executes(c -> newWorld(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                StringArgumentType.getString(c, "name")))))
                        .then(Commands.literal("use")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .suggests((c, b) -> suggestWorlds(c, b))
                                        .executes(c -> useWorld(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                StringArgumentType.getString(c, "name"), false))
                                        .then(Commands.literal("confirm")
                                                .executes(c -> useWorld(c.getSource(),
                                                        StringArgumentType.getString(c, "pack"),
                                                        StringArgumentType.getString(c, "name"),
                                                        true)))))
                        // Confirmed, like deleting a pack - except this one takes the save with it,
                        // so the unconfirmed form prints what is about to go and changes nothing.
                        .then(Commands.literal("delete")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .suggests((c, b) -> suggestWorlds(c, b))
                                        .executes(c -> deleteWorld(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                StringArgumentType.getString(c, "name"), false))
                                        .then(Commands.literal("confirm")
                                                .executes(c -> deleteWorld(c.getSource(),
                                                        StringArgumentType.getString(c, "pack"),
                                                        StringArgumentType.getString(c, "name"),
                                                        true)))))));

        root.then(Commands.literal("config")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> configList(c.getSource(),
                                StringArgumentType.getString(c, "pack")))
                        .then(Commands.literal("add")
                                .then(Commands.argument("file", StringArgumentType.greedyString())
                                        .suggests((c, b) -> suggestConfigs(c, b, false))
                                        .executes(c -> configOwn(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                fileName(c, "file"), true))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("file", StringArgumentType.greedyString())
                                        .suggests((c, b) -> suggestConfigs(c, b, true))
                                        .executes(c -> configOwn(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                fileName(c, "file"), false))))));

        root.then(Commands.literal("properties")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> properties(c.getSource(), StringArgumentType.getString(c, "pack")))
                        .then(Commands.literal("set")
                                .then(Commands.argument("key", StringArgumentType.string())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                                com.example.worldpack.core.ServerProperties.PACK_KEYS, b))
                                        .then(Commands.argument("value", StringArgumentType.greedyString())
                                                .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                                        com.example.worldpack.core.ServerProperties.choices(
                                                                StringArgumentType.getString(c, "key")), b))
                                                .executes(c -> setProperty(c.getSource(),
                                                        StringArgumentType.getString(c, "pack"),
                                                        StringArgumentType.getString(c, "key"),
                                                        StringArgumentType.getString(c, "value"))))))
                        .then(Commands.literal("unset")
                                .then(Commands.argument("key", StringArgumentType.string())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                                com.example.worldpack.core.ServerProperties.PACK_KEYS, b))
                                        .executes(c -> setProperty(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                StringArgumentType.getString(c, "key"), null))))));

        root.then(Commands.literal("describe")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .then(Commands.argument("text", StringArgumentType.greedyString())
                                .executes(c -> describe(c.getSource(),
                                        StringArgumentType.getString(c, "pack"),
                                        StringArgumentType.getString(c, "text"))))));

        root.then(Commands.literal("group")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .then(Commands.argument("path", StringArgumentType.greedyString())
                                .suggests((c, b) -> suggestGroups(c.getSource(), b))
                                .executes(c -> setGroup(c.getSource(),
                                        StringArgumentType.getString(c, "pack"),
                                        StringArgumentType.getString(c, "path"))))));

        root.then(Commands.literal("export")
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> export(c.getSource(),
                                StringArgumentType.getString(c, "pack"), false))
                        .then(Commands.literal("withworld")
                                .executes(c -> export(c.getSource(),
                                        StringArgumentType.getString(c, "pack"), true)))));

        root.then(Commands.literal("import")
                .executes(c -> imports(c.getSource()))
                .then(Commands.argument("file", StringArgumentType.string())
                        .suggests((c, b) -> suggestExports(b))
                        .executes(c -> doImport(c.getSource(),
                                StringArgumentType.getString(c, "file"), false))
                        .then(Commands.literal("confirm")
                                .executes(c -> doImport(c.getSource(),
                                        StringArgumentType.getString(c, "file"), true)))));

        root.then(Commands.literal("share")
                .executes(c -> shareList(c.getSource()))
                .then(Commands.literal("stop")
                        .then(Commands.argument("pack", StringArgumentType.string())
                                .suggests((c, b) -> suggestShared(b))
                                .executes(c -> unshare(c.getSource(),
                                        StringArgumentType.getString(c, "pack")))))
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> suggestPacks(c.getSource(), b))
                        .executes(c -> share(c.getSource(),
                                StringArgumentType.getString(c, "pack")))));

        root.then(Commands.literal("getpack")
                .executes(c -> getPack(c.getSource())));

        root.then(Commands.literal("clientmods")
                .executes(c -> clientMods(c.getSource())));

        root.then(Commands.literal("adopt")
                .executes(c -> adopt(c.getSource(), false))
                .then(Commands.literal("confirm")
                        .executes(c -> adopt(c.getSource(), true))));

        root.then(BrowseCommands.branch());
        root.then(BrowseCommands.modpackBranch());

        root.then(Commands.literal("help")
                .executes(c -> help(c.getSource(), ""))
                .then(Commands.argument("topic", StringArgumentType.string())
                        .suggests((c, b) -> suggestTopics(b))
                        .executes(c -> help(c.getSource(),
                                StringArgumentType.getString(c, "topic")))));

        root.then(accessBranch());

        dispatcher.register(root);
    }

    // ---------------------------------------------------------------- permission

    /**
     * Whether this source may use WorldPack at all.
     *
     * <p>The console and command blocks are never restricted — the access setting is about who can
     * reach it <em>from inside the game</em>, and locking the console out of the mod that changes
     * which mods load would be a way to lock yourself out of your own server.
     */
    static boolean mayUse(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return true;
        ServerSettings settings = ServerSettings.load(gameDir());
        return settings.mayUse(player.getGameProfile().getName(), source.hasPermission(2));
    }

    /** The execution-time half of the check; see the class comment for why there are two. */
    /** Package-private: {@link BrowseCommands} is the same command tree in another file. */
    static boolean deny(CommandSourceStack source) {
        if (mayUse(source)) return false;
        source.sendFailure(Component.literal("You are not allowed to use WorldPack on this server."));
        return true;
    }

    // ------------------------------------------------------------------ commands

    private static int status(CommandSourceStack source) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        ServerSettings settings = ServerSettings.load(gameDir);

        ok(source, Component.literal("WorldPack" + version()).withStyle(ChatFormatting.GOLD));

        boolean agent = System.getProperty(WorldPackAgent.MARKER_PROPERTY) != null;
        ok(source, line("Agent", agent ? "installed - switches take one restart"
                        : "NOT installed - switches take two restarts",
                agent ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        if (!agent) {
            ok(source, Component.literal("  Add to user_jvm_args.txt:  -javaagent:worldpack-agent-*.jar")
                    .withStyle(ChatFormatting.GRAY));
        }

        // What this server is actually running, which is the first thing anybody wants and was
        // the one thing status did not say. "Loaded" is not a guess: matchesDisk compares a pack's
        // mod set against the jars in mods/ right now, and the world is whatever level-name says.
        String live = ServerWorlds.live(gameDir);
        LoadoutProfile loaded = loadedPack(gameDir);
        ok(source, line("Loaded pack", loaded == null
                        ? "none matches the jars in mods/" : loaded.name,
                loaded == null ? ChatFormatting.YELLOW : ChatFormatting.GREEN));
        ok(source, line("Loaded world", live.isBlank() ? "none" : live, ChatFormatting.GREEN));

        ok(source, line(com.example.worldpack.core.ServerLoaders.name(), LoaderCommands.versionNow(), ChatFormatting.WHITE));
        com.example.worldpack.loader.ServerLoader.Note undone = com.example.worldpack.loader.ServerLoader.note(gameDir);
        if (undone != null) ok(source, Component.literal("  " + undone.text()).withStyle(ChatFormatting.YELLOW));

        ok(source, line("Access", settings.access.label()
                + (settings.access == ServerSettings.Access.ALLOWLIST
                ? " (" + settings.allowlist.size() + " player(s))" : ""), ChatFormatting.WHITE));
        ok(source, line("Countdown", settings.switchCountdownSeconds + "s", ChatFormatting.WHITE));
        ok(source, line("Packs", String.valueOf(Storage.loadProfiles(gameDir).size()),
                ChatFormatting.WHITE));

        PendingPlan pending = PendingPlan.read(gameDir);
        if (pending != null && !pending.isEmpty()) {
            ok(source, line("Pending", "'" + pending.profile + "' applies on the next start",
                    ChatFormatting.AQUA));
        }
        return 1;
    }

    private static int list(CommandSourceStack source) {
        if (deny(source)) return 0;
        List<LoadoutProfile> packs = Storage.loadProfiles(gameDir());
        if (packs.isEmpty()) {
            ok(source, Component.literal("No packs yet. Make one from what is loaded now with "
                    + "/worldpack create <name>").withStyle(ChatFormatting.GRAY));
            return 0;
        }
        Path gameDir = gameDir();
        LoadoutProfile loaded = loadedPack(gameDir);
        String live = ServerWorlds.live(gameDir);

        ok(source, Component.literal(packs.size() + " pack(s):").withStyle(ChatFormatting.GOLD));
        for (LoadoutProfile p : packs) {
            String group = p.groupPath().isEmpty() ? "" : "  [" + p.groupPath() + "]";
            // The marker goes in the left margin so the names still line up under each other.
            boolean isLoaded = loaded != null && loaded.name.equals(p.name);
            List<String> owned = ServerWorlds.worldsOf(gameDir, p.name);
            String worlds = owned.isEmpty() ? "no world"
                    : owned.size() == 1 ? owned.get(0)
                    : p.serverWorld + " +" + (owned.size() - 1) + " more";
            ok(source, Component.literal(isLoaded ? "* " : "  ")
                    .withStyle(ChatFormatting.GREEN)
                    .append(Component.literal(p.name)
                    .withStyle(p.readOnly ? ChatFormatting.GRAY : ChatFormatting.WHITE))
                    .append(Component.literal("  " + p.enabledMods.size() + " mod(s)"
                            + "  " + worlds + group
                            + (p.readOnly ? "  (preset)" : ""))
                            .withStyle(ChatFormatting.DARK_GRAY)));
        }
        return packs.size();
    }

    private static int info(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        ok(source, Component.literal(pack.name).withStyle(ChatFormatting.GOLD));
        if (!pack.description.isEmpty()) {
            ok(source, Component.literal("  " + pack.description).withStyle(ChatFormatting.GRAY));
        }
        ok(source, line("Mods", String.valueOf(pack.enabledMods.size()), ChatFormatting.WHITE));
        ok(source, line("On disk now", LoadoutApplier.matchesDisk(pack, jars)
                ? "yes - this is what the server is running" : "no - a switch would change jars",
                ChatFormatting.WHITE));

        // Side.SERVER, not a guess. A CLIENT-side dependency cannot break this server, and
        // reporting one as a problem here would be a false alarm on every graphics library in the
        // pack.
        // Two jars claiming one id, and the pack quietly settling on one of them. Reported
        // before the dependency issues because it changes what "installed" means for everything
        // below it.
        Map<String, List<ModJar>> ambiguous = LoadoutApplier.ambiguous(pack, jars);
        ambiguous.forEach((id, list) -> {
            ok(source, Component.literal("  Two jars provide '" + id + "'. This pack uses "
                            + list.get(0).fileName() + " and ignores " + list.get(1).fileName()
                            + ".").withStyle(ChatFormatting.YELLOW));
            ok(source, Component.literal("    /worldpack mods " + typed(pack.name) + " pin <jar> chooses.")
                    .withStyle(ChatFormatting.DARK_GRAY));
        });

        // The one no other check can see: a mod carried inside another jar, overruled by a loose
        // copy of the same id. See LoadoutApplier.shadowed - it is how an instance was crashed.
        LoadoutApplier.shadowed(pack, jars).forEach((id, pair) -> {
            ok(source, Component.literal("  " + pair.get(0).fileName() + " carries '" + id
                            + "' inside it, and " + pair.get(1).fileName()
                            + " replaces it. The loose jar wins.")
                    .withStyle(ChatFormatting.YELLOW));
            ok(source, Component.literal("    Fine if that was meant. If the carrier breaks, this "
                    + "is why.").withStyle(ChatFormatting.DARK_GRAY));
        });

        List<Issue> issues = DependencyChecker.check(pack, jars, null, Side.SERVER);
        if (issues.isEmpty() && ambiguous.isEmpty()) {
            ok(source, line("Problems", "none found", ChatFormatting.GREEN));
        } else {
            ok(source, line("Problems", issues.size() + " found", ChatFormatting.YELLOW));
            for (Issue i : issues) {
                ok(source, Component.literal("  " + i.severity() + ": " + i.message())
                        .withStyle(i.severity() == Issue.Severity.BLOCKING
                                ? ChatFormatting.RED : ChatFormatting.YELLOW));
            }
        }
        return 1;
    }

    private static int doSwitch(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        // Mods AND world, not mods alone. A pack that was just given a different world has the
        // right jars already, and this switch is the only thing that boots into it.
        boolean live = ServerWorlds.isLive(gameDir, pack, jars);
        boolean worldOnly = LoadoutApplier.matchesDisk(pack, jars);

        List<Issue> issues = DependencyChecker.check(pack, jars, null, Side.SERVER);
        if (DependencyChecker.hasBlocking(issues)) {
            // Blocking means the pack would not work, so a switch would take the server down and
            // bring it back broken - with players kicked for nothing.
            source.sendFailure(Component.literal("'" + pack.name + "' has problems that would stop "
                    + "the server working. Run /worldpack info " + typed(pack.name) + " to see them."));
            return 0;
        }

        if (live) {
            // This used to be a refusal - "already what this server is running, nothing to do" -
            // and it was wrong about the "nothing to do" part often enough to matter. An operator
            // who has just installed a mod into the running pack, or edited its mod list, or
            // changed something under it, is asking for the one thing that makes any of it take
            // effect: a restart. Refusing left them with no command that restarts a server at all,
            // and so with a mod sitting in mods/ that nothing would ever turn on.
            //
            // Nothing is renamed and nothing is lost by allowing it; the cost is a restart the
            // operator explicitly asked for by naming the pack.
            ok(source, Component.literal("'" + pack.name + "' is already what this server is "
                    + "running, so this is a restart and nothing else - no jar is renamed.")
                    .withStyle(ChatFormatting.GRAY));
        } else if (worldOnly) {
            ok(source, Component.literal("Same mods, different world: no jar is renamed, the server "
                    + "just restarts into '" + pack.serverWorld + "'.")
                    .withStyle(ChatFormatting.GRAY));
        }

        ServerSettings settings = ServerSettings.load(gameDir);
        return PackSwitcher.begin(source.getServer(), gameDir, pack, settings,
                c -> source.sendSuccess(() -> c, false)) ? 1 : 0;
    }

    // --------------------------------------------------------------- editing packs

    /**
     * Lists what a pack contains, and what it deliberately leaves out.
     *
     * <p>Shows every jar in {@code mods/}, not only the ones in the pack, because "which mods could
     * I add" is the question somebody running this actually has. A list of what is already there
     * answers the easy half.
     */
    private static int mods(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        List<ModJar> jars = new java.util.ArrayList<>(ModFolderScanner.scan(gameDir));
        jars.sort((a, b) -> a.label().compareToIgnoreCase(b.label()));

        ok(source, Component.literal(pack.name + (pack.readOnly ? "  (preset - copy it to edit)" : ""))
                .withStyle(ChatFormatting.GOLD));
        for (ModJar jar : jars) {
            boolean on = pack.wants(jar);
            // isProtected, not pinned(): see the note in UiBuilder.mods. pinned() is version
            // pinning and answers a different question entirely.
            boolean locked = LoadoutApplier.isProtected(jar);
            ok(source, Component.literal(locked ? "  [always] " : on ? "  [x] " : "  [ ] ")
                    .withStyle(locked ? ChatFormatting.GOLD
                            : on ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY)
                    .append(Component.literal(jar.label())
                            .withStyle(on || locked ? ChatFormatting.WHITE : ChatFormatting.GRAY))
                    .append(Component.literal("  " + String.join(", ", modIds(jar)))
                            .withStyle(ChatFormatting.DARK_GRAY)));
        }
        ok(source, Component.literal("Editing a pack changes no jars. It takes effect on the next "
                + "switch.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static List<String> modIds(ModJar jar) {
        List<String> ids = new java.util.ArrayList<>();
        jar.mods().forEach(m -> ids.add(m.modId()));
        return ids;
    }

    /** Adds or removes one jar from a pack. Nothing on disk moves. */
    private static int setMod(CommandSourceStack source, String name, String modId, boolean enable) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (pack.readOnly) {
            source.sendFailure(Component.literal("'" + pack.name + "' is a preset and belongs to the "
                    + "modpack. Copy it first: /worldpack copy " + typed(pack.name) + " <new name>"));
            return 0;
        }

        ModJar jar = ModFolderScanner.scan(gameDir).stream()
                .filter(j -> modIds(j).stream().anyMatch(id -> id.equalsIgnoreCase(modId)))
                .findFirst().orElse(null);
        if (jar == null) {
            source.sendFailure(Component.literal("No jar in mods/ declares a mod called '" + modId
                    + "'. /worldpack mods " + typed(pack.name) + " lists them."));
            return 0;
        }
        if (LoadoutApplier.isProtected(jar)) {
            // The guard that stops somebody parking a library nothing "claims" and losing, say,
            // Kotlin support with no idea why.
            source.sendFailure(Component.literal("'" + jar.label() + "' is always on and cannot be "
                    + "turned off - it is the loader, WorldPack, a protected mod, or a jar with no "
                    + "mod metadata."));
            return 0;
        }

        pack.set(jar, enable);
        Storage.saveProfile(gameDir, pack);
        ok(source, Component.literal((enable ? "Added " : "Removed ") + jar.label()
                        + (enable ? " to '" : " from '") + pack.name + "'. Now "
                        + pack.enabledMods.size() + " mod(s).").withStyle(ChatFormatting.GREEN));
        ok(source, Component.literal("No jars changed. Run /worldpack switch " + typed(pack.name)
                + " to make it live.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /**
     * Pins or unpins the jar a pack uses for the ids it provides.
     *
     * <p>By file name, because that is what a pin is: two jars declare {@code embeddium} and the
     * pack has to say which file. Naming it by mod id could not express the question.
     */
    private static int setPin(CommandSourceStack source, String name, String jarName,
                              boolean pin) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (preset(source, pack)) return 0;

        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        ModJar jar = jars.stream()
                .filter(j -> j.enabledFileName().equalsIgnoreCase(jarName)
                        || j.fileName().equalsIgnoreCase(jarName))
                .findFirst().orElse(null);
        if (jar == null) {
            source.sendFailure(Component.literal("No jar in mods/ is called '" + jarName + "'."));
            return 0;
        }
        if (jar.modIds().isEmpty()) {
            source.sendFailure(Component.literal("'" + jar.fileName() + "' declares no mod id, so "
                    + "there is nothing for a pack to pin it for."));
            return 0;
        }

        if (pin) pack.pin(jar);
        else pack.unpin(jar);
        Storage.saveProfile(gameDir, pack);

        if (pin) {
            ok(source, Component.literal("'" + pack.name + "' now uses " + jar.enabledFileName()
                            + " for " + String.join(", ", jar.modIds()) + ".")
                    .withStyle(ChatFormatting.GREEN));
        } else {
            ok(source, Component.literal("'" + pack.name + "' is back to the newest installed jar "
                            + "for " + String.join(", ", jar.modIds()) + ".")
                    .withStyle(ChatFormatting.GREEN));
        }
        ok(source, Component.literal("No jars changed. Run /worldpack switch " + typed(pack.name)
                + " to make it live.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /**
     * Which config files this pack owns, and which it could.
     *
     * <p>Configs have been swapped by every pack switch since they existed - the applier plans them
     * beside the jar renames - and until now a server operator had no way to see which files that
     * covered, let alone change it. Three screens do this on a client.
     */
    private static int configList(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        List<String> owned = PackConfigs.managed(gameDir, pack.name);
        ok(source, Component.literal(pack.name + " - config files").withStyle(ChatFormatting.GOLD));
        if (owned.isEmpty()) {
            ok(source, Component.literal("  This pack owns none, so it uses whatever is in "
                    + "config/ at the time.").withStyle(ChatFormatting.GRAY));
        } else {
            for (String file : owned) {
                ok(source, Component.literal("  " + file).withStyle(ChatFormatting.WHITE));
            }
        }

        List<String> could = new ArrayList<>(PackConfigs.candidates(gameDir, pack.name));
        could.removeAll(owned);
        if (!could.isEmpty()) {
            ok(source, Component.literal(could.size() + " more could be owned. "
                            + "/worldpack config " + typed(pack.name) + " add <file>")
                    .withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    /** Takes a config file into this pack, or hands it back to whatever is in config/. */
    private static int configOwn(CommandSourceStack source, String name, String file,
                                 boolean take) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (preset(source, pack)) return 0;

        if (take) {
            if (!PackConfigs.adoptable(gameDir, pack.name, file)) {
                source.sendFailure(Component.literal("'" + file + "' cannot be given to this pack. "
                        + "It has it already, or it is not a config file that is there."));
                return 0;
            }
            if (!PackConfigs.adopt(gameDir, pack.name, file)) {
                source.sendFailure(Component.literal("Could not copy '" + file + "'. The server "
                        + "log says why."));
                return 0;
            }
            ok(source, Component.literal("'" + pack.name + "' now owns " + file
                    + ". Its copy is what a switch to this pack puts in place.")
                    .withStyle(ChatFormatting.GREEN));
        } else {
            // From the pack's own list, so a name with ../ in it cannot delete something else.
            if (!PackConfigs.managed(gameDir, pack.name).contains(file)) {
                source.sendFailure(Component.literal("'" + pack.name + "' does not own '" + file + "'."));
                return 0;
            }
            PackConfigs.release(gameDir, pack.name, file);
            ok(source, Component.literal("'" + pack.name + "' no longer owns " + file
                    + ". The original comes back on the next switch.")
                    .withStyle(ChatFormatting.GREEN));
        }
        return 1;
    }

    /** What a pack sets in server.properties, beside what the file says now. */
    private static int properties(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        ok(source, Component.literal(pack.name + " - server.properties").withStyle(ChatFormatting.GOLD));
        for (String key : com.example.worldpack.core.ServerProperties.PACK_KEYS) {
            String mine = pack.serverProperties == null ? null : pack.serverProperties.get(key);
            String now = com.example.worldpack.core.ServerProperties.read(gameDir, key, "(absent)");
            ok(source, Component.literal("  " + key + ": ").withStyle(ChatFormatting.GRAY)
                    .append(mine == null
                            ? Component.literal("not set").withStyle(ChatFormatting.DARK_GRAY)
                            : Component.literal(mine).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal("   (file: " + now + ")").withStyle(ChatFormatting.DARK_GRAY)));
        }
        ok(source, Component.literal("Not set means the pack leaves it as it is. /worldpack properties "
                + typed(pack.name) + " set <key> <value>").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int setProperty(CommandSourceStack source, String name, String key, String value) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        String problem = com.example.worldpack.core.PackProperties.set(gameDir, pack, key, value);
        if (problem != null) {
            source.sendFailure(Component.literal(problem));
            return 0;
        }
        boolean live = com.example.worldpack.core.PackProperties.isLive(gameDir, pack);
        if (value == null) {
            ok(source, Component.literal("'" + pack.name + "' no longer sets " + key
                    + ". server.properties keeps whatever it has now.").withStyle(ChatFormatting.GREEN));
            return 1;
        }
        ok(source, Component.literal("'" + pack.name + "' sets " + key + "=" + value.trim()
                        + (live ? ". It applies at the next server start." : ". It applies when you switch to it."))
                .withStyle(ChatFormatting.GREEN));
        if (live && System.getProperty(com.example.worldpack.agent.WorldPackAgent.MARKER_PROPERTY) == null) {
            ok(source, Component.literal("The startup agent is not installed, so the server cannot apply it "
                    + "before it reads server.properties. /worldpack agent").withStyle(ChatFormatting.YELLOW));
        }
        return 1;
    }

    /** The pack's one-line description, which the server could show and never set. */
    private static int describe(CommandSourceStack source, String name, String text) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (preset(source, pack)) return 0;

        // "none" clears it, the same word that clears a group. A description is free text, so
        // there has to be some word for "nothing", and one word for both is one thing to learn.
        String clean = "none".equalsIgnoreCase(text.trim()) ? "" : text.trim();
        if (clean.length() > 120) clean = clean.substring(0, 120);
        pack.description = clean;
        Storage.saveProfile(gameDir, pack);
        ok(source, Component.literal(clean.isEmpty()
                        ? "Description cleared for '" + pack.name + "'."
                        : "'" + pack.name + "': " + clean).withStyle(ChatFormatting.GREEN));
        return 1;
    }

    /** The folder a pack sits in, for a server with more packs than fit on one page. */
    private static int setGroup(CommandSourceStack source, String name, String path) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (preset(source, pack)) return 0;

        String clean = "none".equalsIgnoreCase(path.trim()) ? "" : path.trim();
        pack.group = clean;
        Storage.saveProfile(gameDir, pack);
        ok(source, Component.literal(clean.isEmpty()
                        ? "'" + pack.name + "' is no longer in a group."
                        : "'" + pack.name + "' is in " + pack.groupPath() + ".")
                .withStyle(ChatFormatting.GREEN));
        return 1;
    }

    /** The preset refusal, said the same way everywhere it is said. */
    private static boolean preset(CommandSourceStack source, LoadoutProfile pack) {
        if (!pack.readOnly) return false;
        source.sendFailure(Component.literal("'" + pack.name + "' is a preset and belongs to the "
                + "modpack. Copy it first: /worldpack copy " + typed(pack.name) + " <new name>"));
        return true;
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestJars(com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        for (ModJar jar : ModFolderScanner.scan(gameDir())) {
            if (jar.modIds().isEmpty()) continue;
            String file = jar.enabledFileName();
            if (file.toLowerCase(Locale.ROOT).startsWith(unquoted(builder.getRemaining())
                    .toLowerCase(Locale.ROOT))) {
                builder.suggest(file);
            }
        }
        return builder.buildFuture();
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestConfigs(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context,
                           com.mojang.brigadier.suggestion.SuggestionsBuilder builder,
                           boolean ownedOnly) {
        String pack = StringArgumentType.getString(context, "pack");
        Path gameDir = gameDir();
        List<String> names = ownedOnly
                ? PackConfigs.managed(gameDir, pack)
                : PackConfigs.candidates(gameDir, pack);
        String typed = unquoted(builder.getRemaining()).toLowerCase(Locale.ROOT);
        for (String name : names) {
            if (name.toLowerCase(Locale.ROOT).contains(typed)) builder.suggest(name);
        }
        return builder.buildFuture();
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestGroups(CommandSourceStack source,
                          com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        builder.suggest("none");
        for (LoadoutProfile pack : Storage.loadProfiles(gameDir())) {
            if (!pack.group.isBlank()) builder.suggest(pack.group);
        }
        return builder.buildFuture();
    }

    /**
     * Copies a pack under a new name.
     *
     * <p>The way to build a second pack: snapshot what is running, copy it, edit the copy. Before
     * this existed the only route was renaming jars in a file manager and restarting to snapshot
     * the result, which is two restarts and manual file surgery for one pack.
     */
    private static int copy(CommandSourceStack source, String from, String to) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, from);
        if (pack == null) return notFound(source, from);

        String clean = Storage.sanitise(to);
        if (clean.isEmpty()) {
            source.sendFailure(Component.literal("That name cannot be used for a file."));
            return 0;
        }
        if (Storage.nameInUse(gameDir, clean)) {
            source.sendFailure(Component.literal("A pack called '" + clean + "' already exists."));
            return 0;
        }
        // copyAs also clears readOnly, which is what makes copying the way to edit a preset.
        Storage.saveProfile(gameDir, pack.copyAs(clean));
        ok(source, Component.literal("Copied '" + pack.name + "' to '" + clean + "'. Edit it with "
                + "/worldpack mods " + typed(clean)).withStyle(ChatFormatting.GREEN));
        return 1;
    }

    private static int rename(CommandSourceStack source, String name, String to) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (pack.readOnly) {
            source.sendFailure(Component.literal("'" + pack.name + "' is a preset and cannot be "
                    + "renamed. Copy it instead."));
            return 0;
        }
        String clean = Storage.sanitise(to);
        if (clean.isEmpty()) {
            source.sendFailure(Component.literal("That name cannot be used for a file."));
            return 0;
        }
        if (Storage.nameInUse(gameDir, clean)) {
            source.sendFailure(Component.literal("A pack called '" + clean + "' already exists."));
            return 0;
        }
        if (!Storage.renamePack(gameDir, pack, clean)) {
            source.sendFailure(Component.literal("Could not rename '" + pack.name + "'."));
            return 0;
        }
        ok(source, Component.literal("Renamed to '" + clean + "'.").withStyle(ChatFormatting.GREEN));
        return 1;
    }

    /**
     * Deletes a pack, on the second ask.
     *
     * <p>Confirmed rather than immediate. It destroys a curated list that may have taken a while to
     * build, and unlike a switch there is no countdown or restart in the way to make somebody
     * notice what they just typed.
     */
    private static int delete(CommandSourceStack source, String name, boolean confirmed) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (pack.readOnly) {
            source.sendFailure(Component.literal("'" + pack.name + "' is a preset shipped with the "
                    + "modpack, not yours to delete."));
            return 0;
        }
        if (!confirmed) {
            ok(source, Component.literal("Delete '" + pack.name + "' (" + pack.enabledMods.size()
                    + " mod(s))? This cannot be undone.").withStyle(ChatFormatting.YELLOW));
            ok(source, Component.literal("Run /worldpack delete " + typed(pack.name) + " confirm")
                    .withStyle(ChatFormatting.YELLOW));
            return 1;
        }
        Storage.deleteProfile(gameDir, pack);
        ok(source, Component.literal("Deleted '" + pack.name + "'. No jars changed.")
                .withStyle(ChatFormatting.GREEN));
        return 1;
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestMods(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context,
                        com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        List<String> ids = new java.util.ArrayList<>();
        for (ModJar jar : ModFolderScanner.scan(gameDir())) ids.addAll(modIds(jar));
        return SharedSuggestionProvider.suggest(ids, builder);
    }

    private static int cancel(CommandSourceStack source) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        String pack = PackSwitcher.cancelPending(gameDir);
        if (pack == null) {
            ok(source, Component.literal("Nothing is pending.").withStyle(ChatFormatting.GRAY));
            return 0;
        }
        ok(source, Component.literal("Cancelled the pending switch to '" + pack
                + "'. The server will start with what it has now.").withStyle(ChatFormatting.GREEN));
        return 1;
    }

    /**
     * Opens the operator menu, in whichever form this player can actually use.
     *
     * <p>A client running the same build of WorldPack gets a real screen over our own channel;
     * everybody else gets the chest, which works on a client with nothing installed at all. Both
     * draw the same model and route clicks through the same rules - see {@code server.ui}.
     *
     * <p>The chest is the fallback rather than the error case, and it is chosen whenever there is
     * any doubt: no channel, a different WorldPack version, or a greeting that has not arrived yet.
     * Losing that race costs a nicer menu; getting it wrong the other way would send a screen to a
     * client that cannot draw it.
     *
     * <p>Player-only, and that is a statement of fact rather than a restriction: the console has no
     * inventory to open a container into, and no screen either. It is the one WorldPack command a
     * console cannot run, and also the only one that does nothing a console cannot already do.
     */
    private static int menu(CommandSourceStack source) {
        if (deny(source)) return 0;
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("The menu needs a player to open it for. From a "
                    + "console, /worldpack list and /worldpack switch do the same things."));
            return 0;
        }
        Menus.open(player);
        return 1;
    }

    /**
     * Shows how to install the agent on <em>this</em> server, and writes the argfile when told to.
     *
     * <p>Two steps rather than one, and the second one has to be typed in full. Writing the argfile
     * replaces the server's entire launch command on the hosts where it applies, and if the
     * reconstruction is wrong the JVM will not start - which means the mod never runs again to
     * undo it. That is a thing to be asked about, not a thing to do helpfully.
     */
    private static int agent(CommandSourceStack source, boolean confirmed) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        boolean running = System.getProperty(WorldPackAgent.MARKER_PROPERTY) != null;

        ok(source, Component.literal("WorldPack agent").withStyle(ChatFormatting.GOLD));
        ok(source, line("Status", running ? "active - switches take one restart"
                : "not running - switches take two restarts",
                running ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
        ok(source, line("Jar", Files.isRegularFile(AgentInstaller.agentJar(gameDir))
                        ? WorldPackMod.AGENT_JAR_NAME + " - already in place"
                        : WorldPackMod.AGENT_JAR_NAME + " - MISSING",
                ChatFormatting.WHITE));

        if (running) {
            ok(source, Component.literal("Nothing to do.").withStyle(ChatFormatting.GRAY));
            return 1;
        }

        AgentInstaller.ArgfileState state = AgentInstaller.state(gameDir);
        if (state == AgentInstaller.ArgfileState.COPY_OF_GENERATED) {
            // Reached only if the automatic pass at startup did not run or could not write. Worth
            // a line either way: an operator who has been told once that this file is untouchable
            // should be told when that stops being true.
            ok(source, line("Argfile", AgentInstaller.ARGFILE + " exists, but it is only a copy of "
                    + "the loader's own launch file", ChatFormatting.GREEN));
            ok(source, Component.literal("Nobody wrote that by hand, so WorldPack can add the agent "
                    + "line to it rather than asking you to.").withStyle(ChatFormatting.GRAY));
        }
        if (state == AgentInstaller.ArgfileState.FOREIGN) {
            // Somebody else's launch command. Say so and stop - this is the case where being
            // helpful means overwriting the file that decides how the server starts.
            ok(source, line("Argfile", AgentInstaller.ARGFILE + " exists and WorldPack did not "
                    + "write it", ChatFormatting.YELLOW));
            ok(source, Component.literal("That file is this server's launch command. Add this line "
                    + "to the top of it yourself:").withStyle(ChatFormatting.GRAY));
            ok(source, Component.literal("  -javaagent:" + WorldPackMod.AGENT_JAR_NAME)
                    .withStyle(ChatFormatting.WHITE));
            return 0;
        }

        List<String> lines = AgentInstaller.proposedArgfile(gameDir);
        if (lines.isEmpty()) {
            source.sendFailure(Component.literal("WorldPack could not read how this server was "
                    + "started, so it will not guess at a launch command."));
            return 0;
        }

        if (!confirmed) {
            ok(source, Component.literal("This would write " + AgentInstaller.ARGFILE
                    + " next to the server jar, containing:").withStyle(ChatFormatting.GRAY));
            for (String l : lines) {
                ok(source, Component.literal("  " + l).withStyle(ChatFormatting.WHITE));
            }
            ok(source, Component.literal("Some hosts read that file instead of their normal start "
                    + "command. If yours does not, the file is simply ignored.")
                    .withStyle(ChatFormatting.GRAY));
            // Stated at the moment of writing, because this is the one failure the mod cannot
            // repair itself: a loader update that removes the old libraries kills the JVM before
            // any mod loads. WorldPack re-copies the file on any start that succeeds, which covers
            // the rest.
            ok(source, Component.literal("It names this loader version's files. If you UPDATE the "
                    + "loader and the server then will not start, delete that file.")
                    .withStyle(ChatFormatting.YELLOW));
            // The undo, before the action rather than after it. This is the sentence an operator
            // wants in front of them if the next restart goes wrong, and afterwards may be too
            // late to read it.
            ok(source, Component.literal("To undo: delete " + AgentInstaller.ARGFILE
                    + " in the file manager. No console needed.").withStyle(ChatFormatting.GRAY));
            ok(source, Component.literal("Run /worldpack agent install confirm to write it.")
                    .withStyle(ChatFormatting.YELLOW));
            return 1;
        }

        String failure = AgentInstaller.install(gameDir, lines);
        if (failure != null) {
            source.sendFailure(Component.literal(failure));
            return 0;
        }
        ok(source, Component.literal("Wrote " + AgentInstaller.ARGFILE
                + ". Restart the server - the log will say the agent is active.")
                .withStyle(ChatFormatting.GREEN));
        ok(source, Component.literal("If the server will not start, delete that file and it goes "
                + "back to exactly how it started before.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int create(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        String clean = Storage.sanitise(name);
        if (clean.isEmpty()) {
            source.sendFailure(Component.literal("That name cannot be used for a file."));
            return 0;
        }
        if (Storage.nameInUse(gameDir, clean)) {
            source.sendFailure(Component.literal("A pack called '" + clean + "' already exists."));
            return 0;
        }
        LoadoutProfile pack = LoadoutProfile.fromCurrentlyLoaded(clean,
                ModFolderScanner.scan(gameDir));
        Storage.saveProfile(gameDir, pack);
        ok(source, Component.literal("Created '" + clean + "' from the " + pack.enabledMods.size()
                + " mod(s) this server is running.").withStyle(ChatFormatting.GREEN));
        // A pack with no world cannot be switched to, so what happened about the world is said in
        // the same breath as "it exists". Finding it out later, from a refusal, is worse.
        String took = ServerWorlds.adoptLiveWorld(gameDir, pack);
        ok(source, Component.literal(took.isEmpty()
                        ? "It has no world yet: /worldpack world " + typed(clean) + " new <name>"
                        : "It plays the world '" + took + "'.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    // -------------------------------------------------------------------- access

    private static LiteralArgumentBuilder<CommandSourceStack> accessBranch() {
        LiteralArgumentBuilder<CommandSourceStack> access = Commands.literal("access")
                .executes(c -> showAccess(c.getSource()));

        for (ServerSettings.Access mode : ServerSettings.Access.values()) {
            access.then(Commands.literal(mode.name().toLowerCase(java.util.Locale.ROOT))
                    .executes(c -> setAccess(c.getSource(), mode)));
        }

        access.then(Commands.literal("allow")
                .then(Commands.argument("player", StringArgumentType.string())
                        .executes(c -> allow(c.getSource(),
                                StringArgumentType.getString(c, "player"), true))));
        access.then(Commands.literal("deny")
                .then(Commands.argument("player", StringArgumentType.string())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(
                                ServerSettings.load(gameDir()).allowlist, b))
                        .executes(c -> allow(c.getSource(),
                                StringArgumentType.getString(c, "player"), false))));

        access.then(Commands.literal("countdown")
                .then(Commands.argument("seconds", com.mojang.brigadier.arguments.IntegerArgumentType
                                .integer(0, 3600))
                        .executes(c -> setCountdown(c.getSource(),
                                com.mojang.brigadier.arguments.IntegerArgumentType
                                        .getInteger(c, "seconds")))));
        return access;
    }

    private static int showAccess(CommandSourceStack source) {
        if (deny(source)) return 0;
        ServerSettings s = ServerSettings.load(gameDir());
        ok(source, line("Access", s.access.label(), ChatFormatting.WHITE));
        if (s.access == ServerSettings.Access.ALLOWLIST) {
            ok(source, Component.literal("  " + (s.allowlist.isEmpty()
                            ? "nobody is listed, so nobody has in-game access"
                            : String.join(", ", s.allowlist)))
                    .withStyle(s.allowlist.isEmpty() ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        }
        return 1;
    }

    private static int setAccess(CommandSourceStack source, ServerSettings.Access mode) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        ServerSettings s = ServerSettings.load(gameDir);
        s.access = mode;
        if (!s.save(gameDir)) {
            source.sendFailure(Component.literal("Could not save the setting."));
            return 0;
        }
        ok(source, Component.literal("In-game access is now: " + mode.label())
                .withStyle(ChatFormatting.GREEN));

        // Said plainly, because both of these are ways to lock yourself out from in game and the
        // console is the only way back.
        if (mode == ServerSettings.Access.CONSOLE_ONLY) {
            ok(source, Component.literal("Nobody can use WorldPack in game now - console only.")
                    .withStyle(ChatFormatting.YELLOW));
        } else if (mode == ServerSettings.Access.ALLOWLIST && s.allowlist.isEmpty()) {
            ok(source, Component.literal("The allowlist is empty, so nobody has in-game access yet. "
                    + "Add someone with /worldpack access allow <player>.")
                    .withStyle(ChatFormatting.YELLOW));
        }
        return 1;
    }

    private static int allow(CommandSourceStack source, String player, boolean add) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        ServerSettings s = ServerSettings.load(gameDir);
        boolean changed = add ? s.allow(player) : s.deny(player);
        if (!changed) {
            source.sendFailure(Component.literal(add
                    ? "'" + player + "' is already on the list."
                    : "'" + player + "' was not on the list."));
            return 0;
        }
        if (!s.save(gameDir)) {
            source.sendFailure(Component.literal("Could not save the list."));
            return 0;
        }
        ok(source, Component.literal((add ? "Added " : "Removed ") + player
                + (add ? " to" : " from") + " the WorldPack allowlist.")
                .withStyle(ChatFormatting.GREEN));
        if (add && s.access != ServerSettings.Access.ALLOWLIST) {
            // Otherwise this looks like it did nothing, because it did.
            ok(source, Component.literal("Access mode is '" + s.access.label() + "', so the list is "
                    + "not being used yet. /worldpack access allowlist turns it on.")
                    .withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    private static int setCountdown(CommandSourceStack source, int seconds) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        ServerSettings s = ServerSettings.load(gameDir);
        s.switchCountdownSeconds = seconds;
        if (!s.save(gameDir)) {
            source.sendFailure(Component.literal("Could not save the setting."));
            return 0;
        }
        ok(source, Component.literal(seconds == 0
                ? "Switches will now kick players with no warning (the world is still saved first)."
                : "Switches will now warn players " + seconds + "s beforehand.")
                .withStyle(ChatFormatting.GREEN));
        return 1;
    }

    // ---------------------------------------------------------------- worlds

    /**
     * Every world folder on the server, and which pack claims it.
     *
     * <p>Worth having as its own command because the answer lives in three places at once - the
     * folders on disk, {@code level-name}, and each pack's own idea of what it plays - and an
     * operator wondering why a switch was refused should not have to reconcile those by hand.
     */
    /**
     * The pack whose mod set is the one actually on disk, or null when none is.
     *
     * <p>Not "the pack we last switched to" - that is a plan, and a plan can fail. This compares
     * each pack against the jars in {@code mods/} as they are now, which is the only definition
     * that stays true after a switch that half-applied or after somebody edited the folder by hand.
     * It is also what the menu uses to draw the live marker, so the two cannot disagree.
     */
    private static LoadoutProfile loadedPack(Path gameDir) {
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        for (LoadoutProfile p : Storage.loadProfiles(gameDir)) {
            if (LoadoutApplier.matchesDisk(p, jars)) return p;
        }
        return null;
    }

    /**
     * Which jars in {@code mods/} look like they belong on a client only.
     *
     * <p>Deliberately a report and not an action. Parking a mod is the switch's job and the operator
     * decides; what was missing was any way to find out. The wording separates what is <b>known</b>
     * from what is <b>guessed</b>, because the two want different responses and running them
     * together is how somebody parks a mod their server needed.
     *
     * <p>Note what is not printed: a "server-safe" list. Most mods declare nothing at all, and
     * absence of a declaration is not evidence - saying otherwise would be the most damaging thing
     * this command could do.
     */
    /**
     * Snapshots a pack and starts offering the file to anybody who asks.
     *
     * <p>Deliberately a snapshot rather than a switch. What players receive is the file written
     * here, at this moment, so "what am I handing out" has an answer that does not change when
     * somebody edits the pack afterwards - and re-sharing is how you publish a change.
     */
    private static int share(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        ok(source, Component.literal("Building a file for '" + pack.name + "'...")
                .withStyle(ChatFormatting.GRAY));

        // The export walks every jar and hashes them, which on a big pack is seconds, not
        // milliseconds. Doing that on the server thread is a stall everybody feels.
        MinecraftServer server = source.getServer();
        Thread worker = new Thread(() -> {
            PackTransfer.Author author = ServerIdentity.of(server, null);
            // Instance config left out for the same reason /worldpack export leaves it out: a
            // server's config folder holds op lists and settings written for this host.
            Path written = PackTransfer.export(gameDir, pack.name, List.of(pack), List.of(),
                    ModFolderScanner.scan(gameDir), false, author);
            server.execute(() -> {
                if (written == null) {
                    source.sendFailure(Component.literal("The export failed. The log says why."));
                    return;
                }
                PackShare.Offer offer = PackShareServer.share(gameDir, pack.name, written);
                if (offer.isEmpty()) {
                    source.sendFailure(Component.literal("That file is not one WorldPack will "
                            + "send - check its size against the limit in the log."));
                    return;
                }
                ok(source, Component.literal("'" + pack.name + "' is now offered to players.")
                        .withStyle(ChatFormatting.GREEN));
                ok(source, Component.literal("  " + offer.megabytes() + " MB, "
                        + offer.modIds().size() + " mod(s)").withStyle(ChatFormatting.WHITE));
                ok(source, Component.literal("They run /worldpack getpack to see what is in it and "
                        + "decide.").withStyle(ChatFormatting.GRAY));
                ok(source, Component.literal("This is a snapshot. Change the pack and share it "
                        + "again to publish the change.").withStyle(ChatFormatting.DARK_GRAY));
            });
        }, "worldpack-share-export");
        worker.setDaemon(true);
        worker.start();
        return 1;
    }

    private static int unshare(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        if (!PackShareServer.unshare(gameDir(), name)) {
            source.sendFailure(Component.literal("'" + name + "' was not being offered."));
            return 0;
        }
        ok(source, Component.literal("'" + name + "' is no longer offered.")
                .withStyle(ChatFormatting.GREEN));
        return 1;
    }

    private static int shareList(CommandSourceStack source) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        java.util.Set<String> names = PackShareServer.shared(gameDir);
        if (names.isEmpty()) {
            ok(source, Component.literal("Nothing is being offered to players. Share one with "
                    + "/worldpack share <pack>.").withStyle(ChatFormatting.GRAY));
            return 1;
        }
        ok(source, Component.literal("Offered to players:").withStyle(ChatFormatting.GOLD));
        for (String name : names) {
            Path file = PackShareServer.fileFor(gameDir, name);
            boolean there = java.nio.file.Files.isRegularFile(file);
            // A name whose file has gone is worth showing rather than hiding: it is exactly the
            // state where players are told "its file is missing" and nobody knows why.
            ok(source, Component.literal("  " + name
                            + (there ? "  " + human(sizeOf(file)) : "  FILE MISSING"))
                    .withStyle(there ? ChatFormatting.WHITE : ChatFormatting.RED));
        }
        return 1;
    }

    /**
     * Asks the server for its pack file, on behalf of the player who typed it.
     *
     * <p>Open to anybody who may use WorldPack here, not just operators: this is the request half,
     * and what it can produce is an offer on that player's own screen. Deciding whether there is
     * anything to offer at all is {@code /worldpack share}, which is operator-only.
     */
    private static int getPack(CommandSourceStack source) {
        if (deny(source)) return 0;
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            source.sendFailure(Component.literal("Only a player can be sent a file."));
            return 0;
        }
        if (!WorldPackNet.hasUi(player)) {
            source.sendFailure(Component.literal("Your client needs WorldPack "
                    + WorldPackMod.version() + ", like this server, to receive a pack file."));
            return 0;
        }

        Path gameDir = gameDir();
        // Hashing the archive is the slow part, so it happens off the server thread. The send
        // itself is a packet, which is safe from anywhere.
        Thread worker = new Thread(() -> PackShareServer.offerTo(player, gameDir),
                "worldpack-share-offer");
        worker.setDaemon(true);
        worker.start();
        ok(source, Component.literal("Asking the server what it has...")
                .withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestShared(com.mojang.brigadier.suggestion.SuggestionsBuilder b) {
        return suggestNames(PackShareServer.shared(gameDir()), b);
    }

    private static int clientMods(CommandSourceStack source) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        List<ModJar> suspects = ClientSide.suspects(jars);

        ok(source, Component.literal("Client-only mods in mods/")
                .withStyle(ChatFormatting.GOLD));

        if (suspects.isEmpty()) {
            ok(source, Component.literal("  Nothing declares itself client-only, and nothing looks "
                    + "like it.").withStyle(ChatFormatting.GRAY));
        }
        for (ModJar jar : suspects) {
            ClientSide.Answer answer = ClientSide.of(jar);
            boolean known = answer.certain();
            ok(source, Component.literal(known ? "  [known]     " : "  [suspected] ")
                    .withStyle(known ? ChatFormatting.RED : ChatFormatting.YELLOW)
                    .append(Component.literal(jar.fileName())
                            .withStyle(jar.enabled() ? ChatFormatting.WHITE : ChatFormatting.GRAY))
                    .append(Component.literal(jar.enabled() ? "" : "  (already off)")
                            .withStyle(ChatFormatting.DARK_GRAY)));
            ok(source, Component.literal("                " + answer.because())
                    .withStyle(ChatFormatting.DARK_GRAY));
        }

        ok(source, Component.literal("[known] is the mod's own declaration. [suspected] is read off "
                + "the sides of the dependencies it declares - strong, but still a guess.")
                .withStyle(ChatFormatting.GRAY));
        ok(source, Component.literal("Everything else declares nothing, which is NOT the same as "
                + "being server-safe. Most mods declare nothing.")
                .withStyle(ChatFormatting.GRAY));
        ok(source, Component.literal("Nothing was changed. Park one with /worldpack mods <pack> "
                + "disable <modid>.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /**
     * Accepts jars that were added to {@code mods/} outside WorldPack and parked before they loaded.
     *
     * <p>Two steps on purpose. The list is the point of the feature - a client-only jar dropped onto
     * a server is exactly what this catches, and reading the names is what tells an operator that
     * the thing they are about to re-enable is not what they meant to install. So the bare command
     * only shows them.
     */
    private static int adopt(CommandSourceStack source, boolean confirmed) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        List<String> parked = NewJars.parked(gameDir);

        if (parked.isEmpty()) {
            ok(source, Component.literal("No jars are waiting. Nothing has been added to mods/ "
                    + "outside WorldPack since the last start.").withStyle(ChatFormatting.GRAY));
            return 1;
        }

        if (!confirmed) {
            ok(source, Component.literal("Added outside WorldPack and disabled before they loaded:")
                    .withStyle(ChatFormatting.GOLD));
            for (String name : parked) {
                ok(source, Component.literal("  " + name).withStyle(ChatFormatting.WHITE));
            }
            ok(source, Component.literal("Check these are meant for a server - a client-only mod "
                    + "here is a crash at boot. /worldpack clientmods will say what it can.")
                    .withStyle(ChatFormatting.GRAY));
            ok(source, Component.literal("Run /worldpack adopt confirm to turn them on, then "
                    + "restart. Leave them and they stay off; delete the .jar.disabled files to be "
                    + "rid of them.").withStyle(ChatFormatting.GRAY));
            return 1;
        }

        List<String> done = NewJars.adopt(gameDir);
        if (done.isEmpty()) {
            ok(source, Component.literal("None of them could be turned back on - check the files "
                    + "are still in mods/.").withStyle(ChatFormatting.RED));
            return 0;
        }
        ok(source, Component.literal("Turned on " + done.size() + " jar(s): " + String.join(", ",
                done)).withStyle(ChatFormatting.GREEN));
        ok(source, Component.literal("They load at the next restart. Add them to a pack with "
                + "/worldpack mods <pack> enable <modid> so a switch keeps them.")
                .withStyle(ChatFormatting.GRAY));
        return 1;
    }

    // ------------------------------------------------------------------ transfer

    /**
     * Writes a {@code .worldpack} an operator can hand to a player, or to another server.
     *
     * <p>The file format, the manifest, the hashes and the zip-slip checks all existed already; what
     * did not exist was any way to reach them without a game client. A dedicated server's operator is
     * on SSH or a panel console, and "open the export screen" is not something they can do - which
     * made a feature for sharing packs unusable by exactly the half of the audience that has packs
     * worth sharing.
     *
     * <p>Exports land in {@code config/worldpack/exports/}, which every panel's file manager can
     * download from.
     */
    private static int export(CommandSourceStack source, String name, boolean withWorld) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        List<PackTransfer.WorldSource> worlds = new java.util.ArrayList<>();
        if (withWorld) {
            String problem = collectWorld(gameDir, pack, worlds);
            if (problem != null) {
                source.sendFailure(Component.literal(problem));
                return 0;
            }
        }

        // The operator when a player typed it, the console when the console did. On a server in
        // online mode this is an authenticated name rather than one a launcher claimed - see
        // ServerIdentity for why that still is not proof to whoever imports it.
        PackTransfer.Author author = ServerIdentity.of(source.getServer(),
                source.getEntity() instanceof ServerPlayer p ? p : null);

        // Instance config is deliberately left out. A server's config folder holds op lists and mod
        // configs written for this host, and shipping those to a player is a way to leak settings
        // nobody meant to share.
        Path written = PackTransfer.export(gameDir, pack.name, List.of(pack), worlds,
                ModFolderScanner.scan(gameDir), false, author);
        if (written == null) {
            source.sendFailure(Component.literal("The export failed. The server log says why."));
            return 0;
        }

        ok(source, Component.literal("Exported '" + pack.name + "'"
                + (worlds.isEmpty() ? "" : " with its world") + " to:")
                .withStyle(ChatFormatting.GREEN));
        ok(source, Component.literal("  " + gameDir.relativize(written))
                .withStyle(ChatFormatting.WHITE));
        ok(source, Component.literal("  " + human(sizeOf(written)))
                .withStyle(ChatFormatting.DARK_GRAY));
        ok(source, Component.literal("Download it from your panel's file manager and hand it to a "
                + "player, who imports it from WorldPack's menu.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /** @return a sentence saying why the world cannot travel, or null when it is in the list */
    private static String collectWorld(Path gameDir, LoadoutProfile pack,
                                       List<PackTransfer.WorldSource> into) {
        String world = pack.serverWorld;
        if (world == null || world.isBlank()) {
            return "'" + pack.name + "' has no world to export.";
        }
        Path dir = gameDir.resolve(world);
        if (!ServerWorlds.isWorldFolder(dir)) {
            return "'" + pack.name + "' plays '" + world + "', and that is not a world folder.";
        }
        if (world.equals(ServerWorlds.live(gameDir))) {
            // Copying a save the server is actively writing to produces a torn one: region files
            // are mid-write and the player list is not flushed. Refusing beats shipping a corrupt
            // world that only fails once somebody is playing it.
            return "'" + world + "' is the world this server is running right now, and copying it "
                    + "while it is being written to would produce a torn save. Switch to another "
                    + "pack first, or export without 'withworld'.";
        }
        into.add(new PackTransfer.WorldSource(world, world, dir,
                Storage.loadWorldRecord(gameDir, world)));
        return null;
    }

    /** What is sitting in the exports folder, waiting to be imported. */
    private static int imports(CommandSourceStack source) {
        if (deny(source)) return 0;
        List<String> files = exportFiles();
        if (files.isEmpty()) {
            ok(source, Component.literal("Nothing to import. Put a " + PackTransfer.EXTENSION
                    + " file in config/worldpack/exports/ and run this again.")
                    .withStyle(ChatFormatting.GRAY));
            return 1;
        }
        ok(source, Component.literal("Files in config/worldpack/exports/")
                .withStyle(ChatFormatting.GOLD));
        for (String f : files) {
            ok(source, Component.literal("  " + f).withStyle(ChatFormatting.WHITE));
        }
        ok(source, Component.literal("/worldpack import <file> to see what is in one.")
                .withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /**
     * Brings a {@code .worldpack} in, after saying whose it is.
     *
     * <p>Two steps, and the first one is the point. An import writes jars into {@code mods/} - other
     * people's executable code, arriving on a machine that hosts other people's play. The unconfirmed
     * form opens the file, reads the manifest and reports who stamped it and what it carries, and
     * writes nothing at all.
     *
     * <p>Everything lands parked, which is {@code PackTransfer}'s rule rather than this command's: an
     * import never changes what the server loads next start. Enabling any of it is a separate,
     * deliberate pack switch.
     */
    private static int doImport(CommandSourceStack source, String fileName, boolean confirmed) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();

        // A name from a command is not a path until it has been checked. This one is used to open a
        // file, so a traversal here would read anything the server process can - hence the
        // containment check rather than trusting the argument.
        Path dir = PackTransfer.exportsDir(gameDir).normalize();
        Path file = dir.resolve(fileName).normalize();
        if (!file.startsWith(dir) || !Files.isRegularFile(file)) {
            source.sendFailure(Component.literal("No such file in config/worldpack/exports/. Run "
                    + "/worldpack import to list them."));
            return 0;
        }

        if (!confirmed) {
            PackTransfer.Stamp stamp = PackTransfer.stampOf(file);
            ok(source, Component.literal(fileName + "  (" + human(sizeOf(file)) + ")")
                    .withStyle(ChatFormatting.GOLD));
            describeStamp(source, stamp);
            ok(source, Component.literal("Importing writes mod jars from this file into mods/. That "
                    + "is somebody else's code running on your server.")
                    .withStyle(ChatFormatting.RED));
            ok(source, Component.literal("Only do this with a file from someone you trust. "
                    + "Everything arrives disabled and nothing loads until you switch to the pack.")
                    .withStyle(ChatFormatting.YELLOW));
            ok(source, Component.literal("/worldpack import " + typed(fileName) + " confirm")
                    .withStyle(ChatFormatting.YELLOW));
            return 1;
        }

        PackTransfer.Result result = PackTransfer.importFrom(gameDir, file);
        if (result.failed()) {
            source.sendFailure(Component.literal("The import was refused: " + result.error()));
            return 0;
        }

        ok(source, Component.literal("Imported " + result.importedPacks().size() + " pack(s), "
                + result.addedMods().size() + " mod(s), " + result.importedWorlds().size()
                + " world(s).").withStyle(ChatFormatting.GREEN));
        if (!result.skippedMods().isEmpty()) {
            ok(source, Component.literal(result.skippedMods().size() + " mod(s) were already here.")
                    .withStyle(ChatFormatting.GRAY));
        }
        if (!result.renamedPacks().isEmpty()) {
            ok(source, Component.literal("Renamed to avoid a clash: "
                    + String.join(", ", result.renamedPacks())).withStyle(ChatFormatting.YELLOW));
        }
        if (!result.failedWorlds().isEmpty()) {
            ok(source, Component.literal("These worlds did not come through: "
                    + String.join(", ", result.failedWorlds())).withStyle(ChatFormatting.RED));
        }

        // The new jars are on disk parked, so nothing loads them - but they are also unknown to the
        // ledger, and an operator enabling one later should not then be told it arrived behind
        // WorldPack's back. It did not; it arrived through this command.
        NewJars.remember(gameDir, ServerSettings.load(gameDir).parkNewJars,
                ModFolderScanner.scan(gameDir));

        ok(source, Component.literal("Everything is disabled. /worldpack list to see the new "
                + "pack(s), then switch to one.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static void describeStamp(CommandSourceStack source, PackTransfer.Stamp stamp) {
        PackTransfer.Author author = stamp.author();
        if (author == null) {
            ok(source, Component.literal("  Nobody stamped it. It carries no claim about who made "
                    + "it at all.").withStyle(ChatFormatting.YELLOW));
        } else {
            ok(source, Component.literal("  Stamped by: " + author.name())
                    .withStyle(ChatFormatting.WHITE));
            if (author.offlineName()) {
                // Provable, unlike the online claim - see PackTransfer.Author.offlineName.
                ok(source, Component.literal("  That id was computed from the name, so the session "
                        + "was offline. Anyone can type any name in an offline launcher.")
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
        PackTransfer.Platform built = stamp.platform();
        if (built != null) {
            ok(source, Component.literal("  Built for: " + built.loader() + " " + built.minecraft())
                    .withStyle(ChatFormatting.GRAY));
        }
    }

    private static List<String> exportFiles() {
        Path dir = PackTransfer.exportsDir(gameDir());
        if (!Files.isDirectory(dir)) return List.of();
        try (java.util.stream.Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .map(f -> f.getFileName().toString())
                    .filter(n -> n.endsWith(PackTransfer.EXTENSION))
                    .sorted()
                    .toList();
        } catch (java.io.IOException e) {
            return List.of();
        }
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestExports(com.mojang.brigadier.suggestion.SuggestionsBuilder b) {
        return suggestNames(exportFiles(), b);
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (java.io.IOException e) {
            return 0L;
        }
    }

    private static String human(long bytes) {
        if (bytes < 1024L * 1024L) return Math.max(1L, bytes / 1024L) + " KB";
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static int worlds(CommandSourceStack source) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        String live = ServerWorlds.live(gameDir);
        List<String> worlds = ServerWorlds.list(gameDir);

        ok(source, Component.literal("Worlds in this server folder")
                .withStyle(ChatFormatting.GOLD));
        for (String world : worlds) {
            String owner = ServerWorlds.ownerOf(gameDir, world);
            boolean loaded = world.equals(live);
            ok(source, Component.literal(loaded ? "  [live] " : "        ")
                    .withStyle(ChatFormatting.GREEN)
                    .append(Component.literal(world).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(owner.isBlank() ? "  (no pack)" : "  " + owner)
                            .withStyle(owner.isBlank()
                                    ? ChatFormatting.DARK_GRAY : ChatFormatting.GRAY)));
        }
        ok(source, Component.literal("A pack plays one world. Switching packs switches world, on "
                + "the same restart.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /**
     * Every world this pack owns, with the one it plays marked.
     *
     * <p>A pack is not limited to one world - ownership is recorded in each save, and
     * {@code serverWorld} is only which of them boots. So this is a list, and the useful question it
     * answers is "what else could this pack be playing".
     */
    private static int worldOf(CommandSourceStack source, String name) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        List<String> owned = ServerWorlds.worldsOf(gameDir, pack.name);
        String live = ServerWorlds.live(gameDir);

        ok(source, Component.literal("Worlds of '" + pack.name + "'")
                .withStyle(ChatFormatting.GOLD));

        if (owned.isEmpty()) {
            ok(source, Component.literal("  none yet - this pack cannot be switched to.")
                    .withStyle(ChatFormatting.RED));
        }
        for (String world : owned) {
            boolean active = ServerWorlds.isActive(pack, world);
            List<String> ever = ServerWorlds.everLoaded(gameDir, world);
            String tags = (active ? "  [plays]" : "") + (world.equals(live) ? "  [live]" : "")
                    + (ever.isEmpty() ? "  (never booted)" : "  " + ever.size() + " mod(s) loaded");
            ok(source, Component.literal(active ? "  * " : "    ")
                    .withStyle(ChatFormatting.GREEN)
                    .append(Component.literal(world)
                            .withStyle(active ? ChatFormatting.GREEN : ChatFormatting.WHITE))
                    .append(Component.literal(tags).withStyle(ChatFormatting.GRAY)));
        }

        ok(source, Component.literal("  /worldpack world " + typed(pack.name) + " new <name>"
                + "        a brand new world for this pack").withStyle(ChatFormatting.GRAY));
        ok(source, Component.literal("  /worldpack world " + typed(pack.name) + " use <name>"
                + "        play that one instead").withStyle(ChatFormatting.GRAY));
        ok(source, Component.literal("  /worldpack world " + typed(pack.name) + " delete <name>"
                + "     remove it for good").withStyle(ChatFormatting.GRAY));
        if (owned.size() > 1) {
            ok(source, Component.literal("Changing which world it plays takes a restart, like a "
                    + "pack switch - it is the same restart.").withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    /**
     * Deletes a world folder. The only command here that destroys anything unrecoverable.
     *
     * <p>The unconfirmed form is not a prompt for form's sake - it prints what the world is and who
     * plays it, because "world3" tells an operator nothing and the mods it has booted with tell them
     * everything. {@link ServerWorlds#deleteWorld} does the refusing; this only presents it.
     */
    private static int deleteWorld(CommandSourceStack source, String name, String world,
                                   boolean confirmed) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);

        if (!confirmed) {
            String refusal = ServerWorlds.deleteWorld(gameDir, world, false);
            if (refusal != null) {
                // Either a real refusal, or the "confirm it if you mean it" sentence. Both are worth
                // showing exactly as written; only the second one is followed by the detail below.
                source.sendFailure(Component.literal(refusal));
            }
            List<String> ever = ServerWorlds.everLoaded(gameDir, world);
            if (!ever.isEmpty()) {
                ok(source, Component.literal("It has booted with: " + String.join(", ", ever))
                        .withStyle(ChatFormatting.GRAY));
            }
            ok(source, Component.literal("  /worldpack world " + typed(pack.name) + " delete " + typed(world)
                    + " confirm").withStyle(ChatFormatting.RED));
            return 0;
        }

        String problem = ServerWorlds.deleteWorld(gameDir, world, true);
        if (problem != null) {
            source.sendFailure(Component.literal(problem));
            return 0;
        }
        ok(source, Component.literal("Deleted the world '" + world + "'.")
                .withStyle(ChatFormatting.GREEN));

        LoadoutProfile after = find(gameDir, name);
        if (after != null && (after.serverWorld == null || after.serverWorld.isBlank())) {
            ok(source, Component.literal("'" + pack.name + "' has no world now, so it cannot be "
                    + "switched to until you give it one.").withStyle(ChatFormatting.YELLOW));
        } else if (after != null) {
            ok(source, Component.literal("'" + pack.name + "' now plays '" + after.serverWorld
                    + "'.").withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    /**
     * Makes an empty folder and gives it to the pack.
     *
     * <p>Empty is all it takes: the server generates a world into whatever folder
     * {@code level-name} names. Creating it now rather than leaving the name dangling is what lets
     * the switch refuse a missing folder later - the guard that stops a deleted world being
     * replaced by an empty one without anybody noticing.
     */
    private static int newWorld(CommandSourceStack source, String name, String world) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (readOnly(source, pack)) return 0;

        String problem = ServerWorlds.createWorld(gameDir, pack, world.trim());
        if (problem != null) {
            source.sendFailure(Component.literal(problem));
            return 0;
        }
        ok(source, Component.literal("'" + pack.name + "' now plays a new world called '"
                + world.trim() + "'.").withStyle(ChatFormatting.GREEN));
        ok(source, Component.literal("It is empty until the server starts in it, which happens on "
                + "the next switch to this pack.").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int useWorld(CommandSourceStack source, String name, String world,
                                boolean confirmed) {
        if (deny(source)) return 0;
        Path gameDir = gameDir();
        LoadoutProfile pack = find(gameDir, name);
        if (pack == null) return notFound(source, name);
        if (readOnly(source, pack)) return 0;

        String owner = ServerWorlds.ownerOf(gameDir, world);
        if (!confirmed && !owner.isBlank() && !owner.equals(pack.name)) {
            // The mods it has actually booted with, named before the decision rather than after it.
            // A mod in this list that the new pack leaves out has content in those chunks that does
            // not come back when the mod does.
            ok(source, Component.literal("'" + world + "' belongs to '" + owner + "'.")
                    .withStyle(ChatFormatting.YELLOW));
            List<String> ever = ServerWorlds.everLoaded(gameDir, world);
            if (!ever.isEmpty()) {
                ok(source, Component.literal("It has loaded: " + String.join(", ", ever))
                        .withStyle(ChatFormatting.GRAY));
                ok(source, Component.literal("Any of those that '" + pack.name + "' leaves out will "
                        + "lose their blocks and entities from this save, permanently.")
                        .withStyle(ChatFormatting.RED));
            }
            ok(source, Component.literal("Run /worldpack world " + typed(pack.name) + " use " + typed(world)
                    + " confirm").withStyle(ChatFormatting.YELLOW));
            return 1;
        }

        String problem = ServerWorlds.use(gameDir, pack, world, confirmed);
        if (problem != null) {
            source.sendFailure(Component.literal(problem));
            return 0;
        }
        ok(source, Component.literal("'" + pack.name + "' now plays '" + world + "'.")
                .withStyle(ChatFormatting.GREEN));
        // "On the next switch" is useless advice when this pack is the one already loaded, which is
        // the common case: an operator makes a world for the pack they are currently playing. Say
        // the command that actually boots into it.
        if (LoadoutApplier.matchesDisk(pack, ModFolderScanner.scan(gameDir))) {
            ok(source, Component.literal("This pack is loaded now, so run /worldpack switch "
                    + typed(pack.name) + " to restart into it.").withStyle(ChatFormatting.YELLOW));
        } else {
            ok(source, Component.literal("It loads on the next switch to this pack.")
                    .withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    private static boolean readOnly(CommandSourceStack source, LoadoutProfile pack) {
        if (!pack.readOnly) return false;
        source.sendFailure(Component.literal("'" + pack.name + "' is a preset and belongs to the "
                + "modpack. Copy it first: /worldpack copy " + typed(pack.name) + " <new name>"));
        return true;
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestWorlds(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context,
                          com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        return suggestNames(ServerWorlds.list(gameDir()), builder);
    }

    // --------------------------------------------------------------------- bits

    static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
    suggestPacks(CommandSourceStack source, com.mojang.brigadier.suggestion.SuggestionsBuilder b) {
        return suggestNames(
                Storage.loadProfiles(gameDir()).stream().map(p -> p.name).toList(), b);
    }

    /**
     * A name as it has to be typed: in quotes when it holds a space, a slash or anything else the
     * command parser stops at. Every hint and suggestion goes through this, because one that fails
     * when copied is worse than none.
     */
    static String typed(String name) {
        return StringArgumentType.escapeIfRequired(name);
    }

    /** Suggests names ready to run, found by any part of them, with or without the opening quote. */
    static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
    suggestNames(java.util.Collection<String> names, com.mojang.brigadier.suggestion.SuggestionsBuilder b) {
        String part = unquoted(b.getRemaining()).toLowerCase(Locale.ROOT);
        for (String name : names) {
            if (name.toLowerCase(Locale.ROOT).contains(part)) b.suggest(typed(name));
        }
        return b.buildFuture();
    }

    /** A file name that takes the rest of the line. Quotes still work: they used to be needed. */
    private static String fileName(com.mojang.brigadier.context.CommandContext<CommandSourceStack> c,
                                   String argument) {
        return unquoted(StringArgumentType.getString(c, argument).trim());
    }

    static String unquoted(String text) {
        if (!text.startsWith("\"")) return text;
        return text.substring(1, text.length() > 1 && text.endsWith("\"") ? text.length() - 1 : text.length());
    }

    static LoadoutProfile find(Path gameDir, String name) {
        return Storage.loadProfiles(gameDir).stream()
                .filter(p -> p.name.equalsIgnoreCase(name))
                .findFirst().orElse(null);
    }

    static int notFound(CommandSourceStack source, String name) {
        source.sendFailure(Component.literal("No pack called '" + name
                + "'. /worldpack list shows them."));
        return 0;
    }

    private static Component line(String label, String value, ChatFormatting colour) {
        return Component.literal(label + ": ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal(value).withStyle(colour));
    }

    /** false: this is information the operator asked for, not an action other admins need told. */
    // ---------------------------------------------------------------------- help

    /**
     * One line of help: what to type, and what happens.
     *
     * <p>Held as data rather than printed inline so that the overview and the per-topic pages come
     * from the same list. A command that gets a new argument is described in one place, and the
     * topic list cannot drift out of step with the commands that actually exist.
     */
    private record Help(String topic, String usage, String what) {
    }

    /**
     * Every command, in the order somebody meets them.
     *
     * <p>Deliberately not generated from the dispatcher. Brigadier knows the shape of a command and
     * nothing about what it is for, so a generated list would say {@code world <pack> use <name>}
     * without saying that it restarts the server - which is the only part worth reading.
     */
    private static final List<Help> HELP = List.of(
            new Help("packs", "/worldpack",
                    "The same as status. What is loaded, and anything waiting on a restart."),
            new Help("packs", "/worldpack list", "Every pack on this server."),
            new Help("packs", "/worldpack status",
                    "What is running now, whether the agent is installed, and what is pending."),
            new Help("packs", "/worldpack info <pack>",
                    "One pack in full: its mods, its world, and anything that would stop it "
                            + "loading."),
            new Help("packs", "/worldpack create <name>",
                    "A new pack holding exactly the mods that are running right now."),
            new Help("packs", "/worldpack copy <pack> <name>", "Duplicate a pack under a new name."),
            new Help("packs", "/worldpack rename <pack> <name>", "Rename a pack. Its world moves "
                    + "with it."),
            new Help("packs", "/worldpack delete <pack> [confirm]",
                    "Without confirm, says what would go. With it, the pack goes - never its "
                            + "world."),

            new Help("mods", "/worldpack mods <pack>",
                    "Every jar on the server and whether this pack has it on."),
            new Help("mods", "/worldpack mods <pack> enable <mod>",
                    "Add a mod to a pack. Takes effect at the next switch or restart."),
            new Help("mods", "/worldpack mods <pack> disable <mod>",
                    "Take a mod out of a pack. Protected mods stay on whatever a pack says."),
            new Help("mods", "/worldpack mods <pack> pin <jar>",
                    "When two jars claim one mod id, say which file this pack uses."),
            new Help("mods", "/worldpack mods <pack> unpin <jar>",
                    "Back to the newest installed jar for that mod."),
            new Help("packs", "/worldpack config <pack>",
                    "Which config files this pack owns, and which it could."),
            new Help("packs", "/worldpack config <pack> add <file>",
                    "Take a config file into this pack, so a switch puts its copy in place."),
            new Help("packs", "/worldpack config <pack> remove <file>",
                    "Hand a config file back. The original returns on the next switch."),
            new Help("packs", "/worldpack describe <pack> <text>",
                    "A one-line description, or 'none' to clear it."),
            new Help("packs", "/worldpack group <pack> <path>",
                    "Put a pack in a folder, or 'none' to take it out."),
            new Help("mods", "/worldpack clientmods",
                    "Which loaded mods look client-only, so you can see what is wasting server "
                            + "memory."),
            new Help("mods", "/worldpack adopt [confirm]",
                    "Take newly added jars out of the parked list and into the running pack."),

            new Help("worlds", "/worldpack properties <pack>",
                    "What the pack sets in server.properties: difficulty, gamemode, distances, pvp..."),
            new Help("worlds", "/worldpack properties <pack> set <key> <value>",
                    "Applied before the server starts, on a switch and at every start after."),
            new Help("worlds", "/worldpack properties <pack> unset <key>", "Stops managing that key."),
            new Help("worlds", "/worldpack world", "Every world folder, and which pack owns it."),
            new Help("worlds", "/worldpack world <pack>", "The world that pack boots into."),
            new Help("worlds", "/worldpack world <pack> new <name>",
                    "Create an empty world for a pack. Generated on first boot, not now."),
            new Help("worlds", "/worldpack world <pack> use <name> [confirm]",
                    "Point a pack at a different world. Restarts the server if that pack is the "
                            + "one running."),
            new Help("worlds", "/worldpack world <pack> delete <name> [confirm]",
                    "Delete a world folder and everything in it. Never the live one."),

            new Help("transfer", "/worldpack share <pack>",
                    "Build a file for that pack now and offer it to players who ask."),
            new Help("transfer", "/worldpack share",
                    "List what is being offered, and whether each file is still there."),
            new Help("transfer", "/worldpack share stop <pack>",
                    "Stop offering it. A download already running is left to finish."),
            new Help("transfer", "/worldpack getpack",
                    "Ask this server for its pack file. You see every mod in it before deciding."),
            new Help("transfer", "/worldpack export <pack> [withworld]",
                    "Write a .worldpack file to config/worldpack/exports/, ready to download from "
                            + "your panel."),
            new Help("transfer", "/worldpack import",
                    "List the .worldpack files sitting in config/worldpack/exports/."),
            new Help("transfer", "/worldpack import <file>",
                    "Read one without installing it: who stamped it, what is in it, what it would "
                            + "add."),
            new Help("transfer", "/worldpack import <file> confirm",
                    "Install it. Every jar arrives parked, so nothing loads until you switch to "
                            + "it."),

            new Help("server", "/worldpack switch <pack>",
                    "Restart the server into another pack. Players are told before it goes down."),
            new Help("server", "/worldpack cancel", "Call off a switch that has not happened yet."),
            new Help("server", "/worldpack menu", "The same thing as a clickable menu in a chest."),
            new Help("server", "/worldpack loader",
                    "Which NeoForge or Forge version this server and each pack runs on."),
            new Help("server", "/worldpack loader <pack> set <auto|host|version>",
                    "The version a pack runs on. Auto takes the host's version when its mods accept it, "
                            + "and finds one they accept when they do not."),
            new Help("server", "/worldpack loader retry",
                    "Try version changes again after this server's host refused one."),
            new Help("mods", "/worldpack cleanup [keep|delete]",
                    "Mods no pack needs. Keep removes them for 30 days, delete is for good."),
            new Help("mods", "/worldpack cleanup removed", "Removed mods that can still come back."),
            new Help("mods", "/worldpack cleanup restore <file|all>", "Puts them back."),
            new Help("server", "/worldpack agent [install [confirm]]",
                    "The startup agent. With it a switch takes one restart instead of two."),

            new Help("access", "/worldpack access",
                    "Who is allowed to use WorldPack from inside the game."),
            new Help("access", "/worldpack access <mode>",
                    "OPS, ALLOWLIST or EVERYONE. The console is never restricted."),
            new Help("access", "/worldpack access allow <player>",
                    "Add somebody to the allow list."),
            new Help("access", "/worldpack access deny <player>",
                    "Take somebody off it."),
            new Help("access", "/worldpack access countdown <seconds>",
                    "How long players get between a switch being ordered and the server going "
                            + "down. 0 restarts immediately."),

            new Help("browse", "/worldpack browse <words>",
                    "Search Modrinth for mods that run on this server. Ten to a page."),
            new Help("browse", "/worldpack browse",
                    "The same with no words: everything for this loader and version, by relevance."),
            new Help("browse", "/worldpack browse page <n>",
                    "Another page of the last search."),
            new Help("browse", "/worldpack browse mod <slug>",
                    "The builds of one mod that will actually run here. None means it cannot."),
            new Help("browse", "/worldpack browse install <slug> <version> <pack> [confirm]",
                    "Without confirm, lists what would be downloaded including what it depends "
                            + "on. With it, the jars arrive disabled and join that pack."),
            new Help("browse", "/worldpack browse filter",
                    "Category, sort order and open-source-only. Loader and version are locked."),
            new Help("browse", "/worldpack browse filter clear",
                    "Back to no category, best match, everything."),
            new Help("browse", "/worldpack modpack update <pack> [confirm]",
                    "A pack installed from a Modrinth modpack, to the newest build that runs "
                            + "here. Asks for confirm if a world would lose mods it used."),

            new Help("packs", "/worldpack help [topic]",
                    "This. Without a topic, the list of topics."));

    /**
     * The handful somebody actually needs, in the order they need them.
     *
     * <p>Every one of these is listed under its own topic as well, and that repetition is the
     * feature. The topics answer "where would that command live"; this answers "I have just
     * installed this on a server, what do I type". Somebody with a server to run should not have to
     * read six topics to discover that switching packs takes two restarts unless they install the
     * agent - so the shortest useful path through the mod is written down as a list rather than
     * left to be inferred from a complete one.
     *
     * <p>Usages, not copies of the text. A description edited in one place cannot then disagree
     * with itself in another, and an entry here that stops matching a real command shows up as a
     * missing line rather than as a command that no longer exists being advertised.
     */
    private static final List<String> IMPORTANT = List.of(
            "/worldpack status",
            "/worldpack menu",
            "/worldpack agent [install [confirm]]",
            "/worldpack create <name>",
            "/worldpack mods <pack>",
            "/worldpack switch <pack>",
            "/worldpack adopt [confirm]",
            "/worldpack browse <words>",
            "/worldpack world <pack> use <name> [confirm]",
            "/worldpack getpack",
            "/worldpack access <mode>");

    /**
     * The topics, in the order they are worth reading, and what each one covers.
     *
     * <p>Ordered, so the overview reads as a path through the mod rather than as an alphabet.
     */
    private static final java.util.Map<String, String> TOPICS = topics();

    private static java.util.Map<String, String> topics() {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        // First, and deliberately not alphabetical: it is the answer to the question somebody
        // types /worldpack help to ask.
        out.put("important", "the ten to know, if you read nothing else");
        out.put("packs", "making, listing and deleting packs");
        out.put("browse", "finding mods on Modrinth and installing them");
        out.put("mods", "which mods a pack has on");
        out.put("worlds", "which world a pack boots into");
        out.put("transfer", "moving a pack in or out as a .worldpack file");
        out.put("server", "switching, the menu, and the startup agent");
        out.put("access", "who may use any of this");
        return out;
    }

    /**
     * Prints the commands, either all the topics or one of them in full.
     *
     * <p>An overview and then a page each, rather than one long dump: thirty lines of chat scroll
     * the useful part off the top, and somebody who wants to know how to move a pack around does
     * not need the access commands on the way there.
     */
    private static int help(CommandSourceStack source, String topic) {
        if (deny(source)) return 0;

        String wanted = topic.trim().toLowerCase(java.util.Locale.ROOT);
        if (wanted.isEmpty()) {
            ok(source, Component.literal("WorldPack" + version() + " - commands")
                    .withStyle(ChatFormatting.GOLD));
            ok(source, Component.literal("Put quotes around a pack or world name with a space in it. Tab does it for you.")
                    .withStyle(ChatFormatting.GRAY));
            for (java.util.Map.Entry<String, String> entry : TOPICS.entrySet()) {
                ok(source, Component.literal("  " + pad(entry.getKey()))
                        .withStyle(ChatFormatting.YELLOW)
                        .append(Component.literal(entry.getValue())
                                .withStyle(ChatFormatting.GRAY)));
            }
            ok(source, Component.literal("/worldpack help <topic> for the commands in one.")
                    .withStyle(ChatFormatting.GRAY));
            return 1;
        }

        if (!TOPICS.containsKey(wanted)) {
            source.sendFailure(Component.literal("No help topic '" + topic + "'. Try one of: "
                    + String.join(", ", TOPICS.keySet())));
            return 0;
        }

        ok(source, Component.literal(pad(wanted) + TOPICS.get(wanted))
                .withStyle(ChatFormatting.GOLD));

        // The important topic is an order over the same entries rather than a topic of its own, so
        // it is walked by usage. Everything else is the entries that claim that topic, in the order
        // they are written.
        if (wanted.equals("important")) {
            for (String usage : IMPORTANT) {
                for (Help line : HELP) {
                    if (!line.usage().equals(usage)) continue;
                    ok(source, Component.literal("  " + line.usage())
                            .withStyle(ChatFormatting.WHITE));
                    ok(source, Component.literal("    " + line.what())
                            .withStyle(ChatFormatting.GRAY));
                    break;
                }
            }
            ok(source, Component.literal("Each of these is under its own topic too. "
                    + "/worldpack help for all of them.").withStyle(ChatFormatting.GRAY));
            return 1;
        }

        for (Help line : HELP) {
            if (!line.topic().equals(wanted)) continue;
            ok(source, Component.literal("  " + line.usage()).withStyle(ChatFormatting.WHITE));
            ok(source, Component.literal("    " + line.what()).withStyle(ChatFormatting.GRAY));
        }
        return 1;
    }

    /** Topic names padded to a common width, so the overview lines up in a monospace font. */
    private static String pad(String topic) {
        StringBuilder out = new StringBuilder(topic);
        while (out.length() < 10) out.append(' ');
        return out.toString();
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestTopics(com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        String prefix = builder.getRemaining().toLowerCase(java.util.Locale.ROOT);
        for (String topic : TOPICS.keySet()) {
            if (topic.startsWith(prefix)) builder.suggest(topic);
        }
        return builder.buildFuture();
    }

    private static void ok(CommandSourceStack source, Component message) {
        source.sendSuccess(() -> message, false);
    }

    private static Path gameDir() {
        return WorldPackMod.gameDir();
    }

    /**
     * The version from the jar manifest, with a leading space, or nothing at all.
     *
     * <p>Empty in a dev run, where the mod is loaded from a classes directory that has no manifest.
     * The space lives in here rather than at the call site so that "WorldPack " with a trailing
     * space cannot happen - which is exactly what it did the first time.
     */
    private static String version() {
        String v = WorldPackMod.class.getPackage().getImplementationVersion();
        return v == null || v.isBlank() ? "" : " " + v;
    }
}
