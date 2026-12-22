package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModInstall;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Storage;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Finding mods on Modrinth from inside the game, and putting them on the server.
 *
 * <h2>Why this is a separate class</h2>
 *
 * <p>Everything else in {@code WorldPackCommands} answers out of files this server already has, on
 * the thread that asked. Every command here blocks on a socket first, so each one is two halves: a
 * worker that asks Modrinth, and a hop back onto the server thread to say what it found. Mixing
 * that into a class where nothing else can block would make it very easy to add a fifth command
 * that forgets to.
 *
 * <h2>The rules that do not bend</h2>
 *
 * <ul>
 *   <li><b>Nothing is asked unless somebody typed a command.</b> No prefetch, no background page
 *       two, no "while we are here". This is the same rule the join fix and the status ping follow,
 *       and it is the reason WorldPack can be described honestly as not phoning home.</li>
 *   <li><b>Downloads arrive parked.</b> A jar lands as {@code .jar.disabled} and the mod id goes
 *       into a pack. Nothing about the running server changes until somebody switches, so a
 *       mis-click costs a file rather than the next restart.</li>
 *   <li><b>Only what will run here.</b> The loader and Minecraft version are locked into every
 *       search, and a build is only offered from the version list, which asks for the files
 *       themselves. See {@link ModrinthBrowse}.</li>
 * </ul>
 */
public final class BrowseCommands {

    /**
     * What each player is filtering by, until the server restarts.
     *
     * <p>In memory rather than on disk on purpose. This is the state of somebody looking at
     * something, not a setting the server has - persisting it would mean an operator's category
     * filter from last week silently narrowing a search they make today, which is exactly the bug
     * that makes people say a search is broken.
     *
     * <p>Keyed by UUID, and the console gets one of its own. Bounded by the number of people who
     * have run the command since the last restart, which is not a number worth trimming.
     */
    private static final Map<UUID, Filters> FILTERS = new LinkedHashMap<>();

    /** The last search each player made, so "next page" has something to be the next page of. */
    private static final Map<UUID, ModrinthBrowse.Query> LAST = new LinkedHashMap<>();

    private static final UUID CONSOLE = new UUID(0L, 0L);

    private record Filters(String category, boolean openSource, ModrinthBrowse.Sort sort) {

        static Filters none() {
            return new Filters("", false, ModrinthBrowse.Sort.RELEVANCE);
        }
    }

    private BrowseCommands() {
    }

    // ------------------------------------------------------------------ the tree

    public static LiteralArgumentBuilder<CommandSourceStack> branch() {
        LiteralArgumentBuilder<CommandSourceStack> browse = Commands.literal("browse")
                .executes(c -> search(c.getSource(), "", 0));

        browse.then(Commands.literal("page")
                .then(Commands.argument("number", IntegerArgumentType.integer(1, 1000))
                        .executes(c -> again(c.getSource(),
                                IntegerArgumentType.getInteger(c, "number") - 1))));

        browse.then(Commands.literal("mod")
                .then(Commands.argument("slug", StringArgumentType.string())
                        .executes(c -> versions(c.getSource(),
                                StringArgumentType.getString(c, "slug")))));

        browse.then(Commands.literal("install")
                .then(Commands.argument("slug", StringArgumentType.string())
                        .then(Commands.argument("version", StringArgumentType.string())
                                .then(Commands.argument("pack", StringArgumentType.string())
                                        .suggests((c, b) -> suggestPacks(b))
                                        .executes(c -> install(c.getSource(),
                                                StringArgumentType.getString(c, "slug"),
                                                StringArgumentType.getString(c, "version"),
                                                StringArgumentType.getString(c, "pack"), false))
                                        .then(Commands.literal("confirm")
                                                .executes(c -> install(c.getSource(),
                                                        StringArgumentType.getString(c, "slug"),
                                                        StringArgumentType.getString(c, "version"),
                                                        StringArgumentType.getString(c, "pack"),
                                                        true)))))));

        browse.then(filters());

        // Last, so a bare word is a search and not a mistyped subcommand. Brigadier tries literals
        // before arguments, so "page", "mod", "install" and "filter" are not searchable words -
        // said in the help rather than left to be discovered.
        browse.then(Commands.argument("query", StringArgumentType.greedyString())
                .executes(c -> search(c.getSource(),
                        StringArgumentType.getString(c, "query"), 0)));
        return browse;
    }

    /**
     * {@code /worldpack modpack update <pack> [confirm]}: a pack installed from a Modrinth modpack,
     * brought to a newer build of it.
     *
     * <p>Here because the console cannot open the operator menu, and the rule is that nothing is
     * reachable only by clicking. The same {@link ModpackUpdates} the menu runs.
     */
    public static LiteralArgumentBuilder<CommandSourceStack> modpackBranch() {
        return Commands.literal("modpack")
                .then(Commands.literal("update")
                        .then(Commands.argument("pack", StringArgumentType.string())
                                .suggests((c, b) -> suggestPacks(b))
                                .executes(c -> updateModpack(c.getSource(),
                                        StringArgumentType.getString(c, "pack"), false))
                                .then(Commands.literal("confirm")
                                        .executes(c -> updateModpack(c.getSource(),
                                                StringArgumentType.getString(c, "pack"),
                                                true)))));
    }

    private static int updateModpack(CommandSourceStack source, String pack, boolean confirmed) {
        if (WorldPackCommands.deny(source)) return 0;
        PackTransfer.Platform now = PackTransfer.Platform.current();
        if (!com.example.worldpack.server.ui.ServerTasks.startInstall("update of " + pack)) {
            source.sendFailure(Component.literal("Already installing '"
                    + com.example.worldpack.server.ui.ServerTasks.installing()
                    + "'. One at a time; try again when it is done."));
            return 0;
        }
        return run(source, "Updating the modpack of '" + pack + "'...", out -> {
            try {
                ModpackUpdates.Outcome outcome = ModpackUpdates.run(WorldPackMod.gameDir(), pack,
                        confirmed, now);
                if (outcome.problem() != null) {
                    out.fail(outcome.problem());
                } else if (outcome.check() != null) {
                    out.say(Component.literal("'" + pack + "' is up to date: "
                            + (outcome.check().current() == null ? "the newest build"
                            : outcome.check().current().number())
                            + " is the newest build for this server.")
                            .withStyle(ChatFormatting.GREEN));
                } else if (outcome.risky() != null) {
                    out.say(Component.literal(outcome.risky().release().number() + " no longer has "
                            + "mods these worlds have saved content from. Their blocks and items "
                            + "would go missing there:").withStyle(ChatFormatting.GOLD));
                    outcome.risky().atRisk().forEach((world, ids) -> out.say(Component.literal(
                            "  " + world + ": " + String.join(", ", ids))
                            .withStyle(ChatFormatting.YELLOW)));
                    String again = "/worldpack modpack update " + quote(pack) + " confirm";
                    out.say(Component.literal("Nothing has changed; the new files are parked. To "
                                    + "update anyway: ").withStyle(ChatFormatting.GRAY)
                            .append(button(again, again, "Applies the build downloaded above")));
                } else {
                    List<List<String>> report = outcome.report(pack);
                    for (String line : report.get(0)) {
                        out.say(Component.literal(line).withStyle(ChatFormatting.GREEN));
                    }
                    for (String line : report.get(1)) {
                        out.say(Component.literal(line).withStyle(ChatFormatting.YELLOW));
                    }
                }
            } finally {
                com.example.worldpack.server.ui.ServerTasks.finishInstall();
            }
        });
    }

    private static LiteralArgumentBuilder<CommandSourceStack> filters() {
        LiteralArgumentBuilder<CommandSourceStack> filter = Commands.literal("filter")
                .executes(c -> showFilters(c.getSource()));

        filter.then(Commands.literal("category")
                .then(Commands.argument("name", StringArgumentType.string())
                        .suggests((c, b) -> {
                            List<String> all = new ArrayList<>(ModrinthBrowse.CATEGORIES);
                            all.add(0, "none");
                            return SharedSuggestionProvider.suggest(all, b);
                        })
                        .executes(c -> setCategory(c.getSource(),
                                StringArgumentType.getString(c, "name")))));

        filter.then(Commands.literal("sort")
                .then(Commands.argument("order", StringArgumentType.string())
                        .suggests((c, b) -> {
                            List<String> all = new ArrayList<>();
                            for (ModrinthBrowse.Sort s : ModrinthBrowse.Sort.values()) {
                                all.add(s.index());
                            }
                            return SharedSuggestionProvider.suggest(all, b);
                        })
                        .executes(c -> setSort(c.getSource(),
                                StringArgumentType.getString(c, "order")))));

        filter.then(Commands.literal("opensource")
                .then(Commands.argument("only", com.mojang.brigadier.arguments.BoolArgumentType
                                .bool())
                        .executes(c -> setOpenSource(c.getSource(),
                                com.mojang.brigadier.arguments.BoolArgumentType
                                        .getBool(c, "only")))));

        filter.then(Commands.literal("clear").executes(c -> clearFilters(c.getSource())));
        return filter;
    }

    // ------------------------------------------------------------------ searching

    private static int search(CommandSourceStack source, String text, int page) {
        if (WorldPackCommands.deny(source)) return 0;
        Filters filters = filters(source);
        ModrinthBrowse.Query query = new ModrinthBrowse.Query(text,
                PackTransfer.Platform.current().loader(),
                PackTransfer.Platform.current().minecraft(),
                filters.category(), filters.openSource(), filters.sort(), page);
        LAST.put(key(source), query);
        return run(source, text.isBlank() ? "Asking Modrinth..." : "Searching Modrinth for '"
                + text + "'...", out -> showResults(out, query));
    }

    /** The same search one page along, which is what a "next page" button means. */
    private static int again(CommandSourceStack source, int page) {
        if (WorldPackCommands.deny(source)) return 0;
        ModrinthBrowse.Query last = LAST.get(key(source));
        if (last == null) {
            source.sendFailure(Component.literal("Nothing has been searched for yet. "
                    + "/worldpack browse <words> first."));
            return 0;
        }
        ModrinthBrowse.Query query = last.withPage(page);
        LAST.put(key(source), query);
        return run(source, "Page " + (page + 1) + "...", out -> showResults(out, query));
    }

    private static void showResults(Out out, ModrinthBrowse.Query query) {
        ModrinthBrowse.Results results = ModrinthBrowse.search(query);
        if (results == null) {
            out.fail("Modrinth could not be reached.");
            return;
        }
        if (results.projects().isEmpty()) {
            out.say(Component.literal(query.page() == 0
                    ? "Nothing on Modrinth matches that, for " + query.loader() + " "
                            + query.minecraft() + "."
                    : "No page " + (query.page() + 1) + " - that was past the end.")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }

        out.say(Component.literal("Modrinth - page " + (results.page() + 1) + " of "
                + results.pages() + ", " + results.total() + " mod(s)")
                .withStyle(ChatFormatting.GOLD));
        out.say(Component.literal("  " + query.loader() + " " + query.minecraft()
                + describeFilters(new Filters(query.category(), query.openSourceOnly(), query.sort()))).withStyle(ChatFormatting.DARK_GRAY));

        for (ModrinthBrowse.Project project : results.projects()) {
            // The title is the button. Clicking it runs the versions command, which is the only
            // thing anybody wants to do next.
            out.say(Component.literal("  " + project.title())
                    .withStyle(Style.EMPTY.withColor(ChatFormatting.WHITE).withBold(true)
                            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                                    "/worldpack browse mod " + quote(project.slug())))
                            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                    Component.literal("Show the builds of " + project.title()
                                            + " that run on this server"))))
                    .append(Component.literal("  by " + project.author() + "  "
                            + compact(project.downloads()) + " downloads")
                            .withStyle(ChatFormatting.DARK_GRAY)));
            if (!project.description().isBlank()) {
                out.say(Component.literal("    " + trim(project.description(), 90))
                        .withStyle(ChatFormatting.GRAY));
            }

            List<Component> tail = new ArrayList<>();
            if (!project.categories().isEmpty()) {
                tail.add(Component.literal(String.join(", ", project.categories()))
                        .withStyle(ChatFormatting.DARK_GRAY));
            }
            if (!project.license().isBlank()) {
                tail.add(Component.literal(project.license()).withStyle(ChatFormatting.DARK_GRAY));
            }
            if (!tail.isEmpty()) {
                Component joined = Component.literal("    ");
                for (int i = 0; i < tail.size(); i++) {
                    if (i > 0) {
                        ((net.minecraft.network.chat.MutableComponent) joined)
                                .append(Component.literal("  ").withStyle(ChatFormatting.DARK_GRAY));
                    }
                    ((net.minecraft.network.chat.MutableComponent) joined).append(tail.get(i));
                }
                out.say(joined);
            }
            // Said out loud, never used to filter. Modrinth accepts disclosure_types as a facet but
            // refuses its negation, so "hide anything with ads" is not a thing the API can do -
            // and pretending otherwise by dropping rows would quietly break the page counts.
            if (!project.disclosures().isEmpty()) {
                out.say(Component.literal("    declares: "
                        + String.join(", ", project.disclosures()))
                        .withStyle(ChatFormatting.YELLOW));
            }
        }

        if (results.hasNext()) {
            out.say(button("  Next page", "/worldpack browse page " + (results.page() + 2),
                    "Page " + (results.page() + 2) + " of " + results.pages()));
        }
        if (results.page() > 0) {
            out.say(button("  Previous page", "/worldpack browse page " + results.page(),
                    "Page " + results.page()));
        }
    }

    // ------------------------------------------------------------------ versions

    private static int versions(CommandSourceStack source, String slug) {
        if (WorldPackCommands.deny(source)) return 0;
        return run(source, "Asking Modrinth about " + slug + "...",
                out -> showVersions(out, slug));
    }

    private static void showVersions(Out out, String slug) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();
        List<ModrinthBrowse.Release> releases = ModrinthBrowse.versions(slug, loader, minecraft);

        if (releases.isEmpty()) {
            // The refusal the whole design exists for. A project's page can list this Minecraft
            // version and this loader and still have no file that is both, because the page shows
            // the union over every file it has.
            out.fail("'" + slug + "' has no build for " + loader + " "
                    + minecraft + ", so there is nothing here that would load.");
            return;
        }

        out.say(Component.literal(slug + " - builds for " + loader + " " + minecraft)
                .withStyle(ChatFormatting.GOLD));
        out.say(Component.literal("  https://modrinth.com/mod/" + slug)
                .withStyle(ChatFormatting.DARK_GRAY));

        int shown = 0;
        for (ModrinthBrowse.Release release : releases) {
            if (shown++ >= ModrinthBrowse.PER_PAGE) {
                out.say(Component.literal("  ...and " + (releases.size() - shown + 1)
                        + " older build(s).").withStyle(ChatFormatting.DARK_GRAY));
                break;
            }
            Component row = Component.literal("  " + release.number())
                    .withStyle(Style.EMPTY
                            .withColor(release.stable() ? ChatFormatting.GREEN
                                    : ChatFormatting.YELLOW)
                            .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                                    "/worldpack browse install " + quote(slug) + " "
                                            + quote(release.number()) + " "))
                            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                    Component.literal(release.fileName()))))
                    .append(Component.literal("  " + release.type()
                            + (release.requires().isEmpty() ? ""
                                    : "  needs " + release.requires().size() + " other mod(s)"))
                            .withStyle(ChatFormatting.DARK_GRAY));
            out.say(row);
        }
        out.say(Component.literal("Click a version, then add the pack name it goes into.")
                .withStyle(ChatFormatting.GRAY));
    }

    // ------------------------------------------------------------------ installing

    private static int install(CommandSourceStack source, String slug, String versionNumber,
                               String packName, boolean confirmed) {
        if (WorldPackCommands.deny(source)) return 0;
        Path gameDir = WorldPackMod.gameDir();
        LoadoutProfile pack = WorldPackCommands.find(gameDir, packName);
        if (pack == null) {
            source.sendFailure(Component.literal("No pack called '" + packName
                    + "'. /worldpack list shows them."));
            return 0;
        }
        if (pack.readOnly) {
            source.sendFailure(Component.literal("'" + pack.name + "' is a preset and "
                    + "belongs to the modpack. Copy it first."));
            return 0;
        }
        return run(source, "Asking Modrinth about " + slug + " " + versionNumber + "...",
                out -> doInstall(out, gameDir, pack, slug, versionNumber, confirmed));
    }

    private static void doInstall(Out out, Path gameDir, LoadoutProfile pack,
                                  String slug, String versionNumber, boolean confirmed) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        // Everything this build cannot run without, and everything those cannot run without. Built
        // whether or not it is confirmed, because the list IS the question.
        ModInstall.Plan plan = ModInstall.plan(gameDir, slug, versionNumber, loader, minecraft);
        if (plan.problem() != null) {
            out.fail(plan.problem());
            return;
        }

        // Which of them are already here, remembered now. After the download they all are, and a
        // report that called every jar "downloaded" would be claiming work it did not do.
        Set<String> had = new LinkedHashSet<>();
        for (ModrinthBrowse.Release release : plan.chain()) {
            if (ModInstall.onDisk(gameDir, release.fileName())) had.add(release.fileName());
        }

        if (!confirmed) {
            int fetching = plan.chain().size() - had.size();
            out.say(Component.literal(fetching == 0
                    ? "Everything this needs is already on the server:"
                    : "This would download " + fetching + " jar(s):")
                    .withStyle(ChatFormatting.GOLD));
            for (ModrinthBrowse.Release release : plan.chain()) {
                boolean have = had.contains(release.fileName());
                out.say(Component.literal("  " + release.fileName())
                        .withStyle(have ? ChatFormatting.DARK_GRAY : ChatFormatting.WHITE)
                        .append(Component.literal(have ? "  already here" : "")
                                .withStyle(ChatFormatting.DARK_GRAY)));
            }
            if (plan.chain().size() > 1) {
                out.say(Component.literal("The first is what you asked for; the rest are what "
                        + "it cannot run without.").withStyle(ChatFormatting.GRAY));
            }
            if (!plan.unresolved().isEmpty()) {
                out.say(Component.literal("It also needs, and Modrinth has no build here for: "
                        + String.join(", ", plan.unresolved())).withStyle(ChatFormatting.RED));
                out.say(Component.literal("Installing anyway would give you a mod that cannot "
                        + "start. Find those first.").withStyle(ChatFormatting.RED));
                return;
            }
            out.say(Component.literal("They arrive disabled and go into '" + pack.name
                    + "'. Nothing changes until you switch to it.")
                    .withStyle(ChatFormatting.GRAY));
            out.say(button("Run this to confirm",
                    "/worldpack browse install " + quote(slug) + " " + quote(versionNumber) + " "
                            + quote(pack.name) + " confirm",
                    fetching == 0 ? "Add " + plan.chain().size() + " mod(s) to the pack"
                            : "Download " + fetching + " jar(s)"));
            return;
        }

        ModInstall.Result result = ModInstall.apply(gameDir, pack, slug, plan);
        if (!result.ok()) {
            out.fail(result.problem());
            return;
        }
        for (String file : result.files()) {
            boolean have = had.contains(file);
            out.say(Component.literal((have ? "  already here: " : "  downloaded ") + file)
                    .withStyle(have ? ChatFormatting.DARK_GRAY : ChatFormatting.GREEN));
        }
        for (String note : result.notes()) {
            out.say(Component.literal("  " + note).withStyle(ChatFormatting.YELLOW));
        }

        if (result.added().isEmpty()) {
            out.say(Component.literal("'" + pack.name + "' already listed "
                    + String.join(", ", result.already()) + ", so the pack is unchanged.")
                    .withStyle(ChatFormatting.YELLOW));
        } else {
            out.say(Component.literal("Added " + String.join(", ", result.added()) + " to '"
                    + pack.name + "'.").withStyle(ChatFormatting.GREEN));
            if (!result.already().isEmpty()) {
                out.say(Component.literal("  " + String.join(", ", result.already())
                        + " was already in the pack.").withStyle(ChatFormatting.DARK_GRAY));
            }
        }
        out.say(Component.literal("Switch to that pack to load it: /worldpack switch "
                + quote(pack.name)).withStyle(ChatFormatting.GRAY));
    }

    // ------------------------------------------------------------------ filters

    private static int showFilters(CommandSourceStack source) {
        if (WorldPackCommands.deny(source)) return 0;
        Filters filters = filters(source);
        ok(source, Component.literal("Browse filters").withStyle(ChatFormatting.GOLD));
        ok(source, Component.literal("  loader/version: "
                + PackTransfer.Platform.current().loader() + " "
                + PackTransfer.Platform.current().minecraft() + " (locked)")
                .withStyle(ChatFormatting.DARK_GRAY));
        ok(source, Component.literal("  category: "
                + (filters.category().isBlank() ? "any" : filters.category()))
                .withStyle(ChatFormatting.WHITE));
        ok(source, Component.literal("  sort: " + filters.sort().label())
                .withStyle(ChatFormatting.WHITE));
        ok(source, Component.literal("  open source only: " + filters.openSource())
                .withStyle(ChatFormatting.WHITE));
        ok(source, Component.literal("/worldpack browse filter category|sort|opensource|clear")
                .withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private static int setCategory(CommandSourceStack source, String name) {
        if (WorldPackCommands.deny(source)) return 0;
        String clean = name.trim().toLowerCase(Locale.ROOT);
        if (clean.equals("none") || clean.equals("any")) clean = "";
        if (!clean.isEmpty() && !ModrinthBrowse.CATEGORIES.contains(clean)) {
            source.sendFailure(Component.literal("No category '" + name + "'. One of: "
                    + String.join(", ", ModrinthBrowse.CATEGORIES)));
            return 0;
        }
        Filters filters = filters(source);
        FILTERS.put(key(source), new Filters(clean, filters.openSource(), filters.sort()));
        return showFilters(source);
    }

    private static int setSort(CommandSourceStack source, String order) {
        if (WorldPackCommands.deny(source)) return 0;
        Filters filters = filters(source);
        FILTERS.put(key(source), new Filters(filters.category(), filters.openSource(),
                ModrinthBrowse.Sort.of(order)));
        return showFilters(source);
    }

    private static int setOpenSource(CommandSourceStack source, boolean only) {
        if (WorldPackCommands.deny(source)) return 0;
        Filters filters = filters(source);
        FILTERS.put(key(source), new Filters(filters.category(), only, filters.sort()));
        return showFilters(source);
    }

    private static int clearFilters(CommandSourceStack source) {
        if (WorldPackCommands.deny(source)) return 0;
        FILTERS.remove(key(source));
        return showFilters(source);
    }

    private static Filters filters(CommandSourceStack source) {
        return FILTERS.getOrDefault(key(source), Filters.none());
    }

    private static String describeFilters(Filters filters) {
        StringBuilder sb = new StringBuilder();
        if (!filters.category().isBlank()) sb.append("  ").append(filters.category());
        if (filters.openSource()) sb.append("  open source");
        if (filters.sort() != ModrinthBrowse.Sort.RELEVANCE) {
            sb.append("  ").append(filters.sort().label());
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ plumbing

    /**
     * What a worker has to say, held until the server thread can say it.
     *
     * <p>The whole reason this type exists: a worker must not touch a connection, and the work
     * cannot happen on the thread that may. So the worker writes down what it would have said and
     * the server thread says it, in order, in one go.
     */
    private static final class Out {

        private final List<Component> lines = new ArrayList<>();
        private String failure;

        void say(Component line) {
            lines.add(line);
        }

        void fail(String sentence) {
            failure = sentence;
        }
    }

    /**
     * Asks on a worker thread, answers on the server thread, and in that order.
     *
     * <p>Both halves matter and the order is the whole point. A blocking socket read on the server
     * thread is a server that has stopped ticking - on a Modrinth timeout, for thirty seconds, with
     * everybody frozen. And {@code sendSuccess} from a worker touches connection state from the
     * wrong thread, which fails rarely enough to look like it works and then corrupts a packet
     * under load.
     *
     * <p>So {@code work} runs entirely off-thread and is handed an {@link Out} rather than a source:
     * it cannot send anything even by accident, because it has nothing to send with.
     */
    private static int run(CommandSourceStack source, String waiting,
                           java.util.function.Consumer<Out> work) {
        ok(source, Component.literal(waiting).withStyle(ChatFormatting.GRAY));
        net.minecraft.server.MinecraftServer server = source.getServer();
        Thread worker = new Thread(() -> {
            Out out = new Out();
            try {
                work.accept(out);
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.warn("Modrinth browse failed: {}", e.toString());
                out.fail("That did not work: " + e);
            }
            try {
                server.execute(() -> {
                    for (Component line : out.lines) ok(source, line);
                    if (out.failure != null) {
                        source.sendFailure(Component.literal(out.failure));
                    }
                });
            } catch (RuntimeException e) {
                // The server is going down, so there is nobody to tell. Not worth a stack trace.
                WorldPackMod.LOGGER.debug("Nowhere to deliver a browse result: {}", e.toString());
            }
        }, "worldpack-browse");
        worker.setDaemon(true);
        worker.start();
        return 1;
    }

    private static Component button(String label, String command, String hover) {
        return Component.literal(label).withStyle(Style.EMPTY
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal(hover))));
    }

    private static java.util.concurrent.CompletableFuture<com.mojang.brigadier.suggestion.Suggestions>
            suggestPacks(com.mojang.brigadier.suggestion.SuggestionsBuilder builder) {
        List<String> names = new ArrayList<>();
        for (LoadoutProfile profile : Storage.loadProfiles(WorldPackMod.gameDir())) {
            if (!profile.readOnly) names.add(profile.name);
        }
        return WorldPackCommands.suggestNames(names, builder);
    }

    /** Quoted only when it has to be, because a quoted name in chat is a name somebody retypes. */
    private static String quote(String raw) {
        return WorldPackCommands.typed(raw);
    }

    private static String trim(String text, int max) {
        String flat = text.replace('\n', ' ').trim();
        return flat.length() <= max ? flat : flat.substring(0, max - 1) + "…";
    }

    private static String compact(long value) {
        if (value >= 1_000_000) return (value / 100_000) / 10.0 + "M";
        if (value >= 1_000) return (value / 100) / 10.0 + "k";
        return String.valueOf(value);
    }

    private static UUID key(CommandSourceStack source) {
        return source.getEntity() instanceof ServerPlayer player ? player.getUUID() : CONSOLE;
    }

    private static void ok(CommandSourceStack source, Component message) {
        source.sendSuccess(() -> message, false);
    }
}
