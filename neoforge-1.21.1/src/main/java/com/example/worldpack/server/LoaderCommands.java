package com.example.worldpack.server;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.PackLoader;
import com.example.worldpack.core.RemovedJars;
import com.example.worldpack.core.ServerCleanup;
import com.example.worldpack.core.ServerLoaders;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.UnusedJars;
import com.example.worldpack.loader.ServerLoader;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** {@code /worldpack loader} and {@code /worldpack cleanup}; the rest is {@link WorldPackCommands}. */
final class LoaderCommands {

    private LoaderCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> branch() {
        return Commands.literal("loader")
                .executes(c -> overview(c.getSource()))
                .then(Commands.literal("retry").executes(c -> retry(c.getSource())))
                .then(Commands.argument("pack", StringArgumentType.string())
                        .suggests((c, b) -> WorldPackCommands.suggestPacks(c.getSource(), b))
                        .executes(c -> one(c.getSource(), StringArgumentType.getString(c, "pack")))
                        .then(Commands.literal("set")
                                .then(Commands.argument("version", StringArgumentType.greedyString())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(versions(), b))
                                        .executes(c -> set(c.getSource(), StringArgumentType.getString(c, "pack"),
                                                StringArgumentType.getString(c, "version"))))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> cleanupBranch() {
        return Commands.literal("cleanup")
                .executes(c -> cleanup(c.getSource()))
                .then(Commands.literal("delete").executes(c -> cleanupNow(c.getSource(), false)))
                .then(Commands.literal("keep").executes(c -> cleanupNow(c.getSource(), true)))
                .then(Commands.literal("removed").executes(c -> removed(c.getSource())))
                .then(Commands.literal("restore")
                        .then(Commands.argument("file", StringArgumentType.greedyString())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(restorable(c.getSource()), b))
                                .executes(c -> restore(c.getSource(), StringArgumentType.getString(c, "file")))));
    }

    /** auto, host, and the newest versions first. */
    private static List<String> versions() {
        List<String> out = new ArrayList<>(List.of("auto", ServerLoaders.HOST));
        List<String> known = PackLoader.cachedVersions();
        for (int i = known.size() - 1; i >= 0 && out.size() < 40; i--) out.add(known.get(i));
        return out;
    }

    /** "21.1.262 (the host starts 21.1.249)". */
    static String versionNow() {
        String running = PackLoader.running();
        String host = PackLoader.launcher();
        return running == null ? "unknown" : running.equals(host) ? running : running + " (the host starts " + host + ")";
    }

    // ------------------------------------------------------------------ loader

    private static int overview(CommandSourceStack source) {
        if (WorldPackCommands.deny(source)) return 0;
        Path gameDir = WorldPackMod.gameDir();
        say(source, ServerLoaders.name() + " " + versionNow(), ChatFormatting.GOLD);
        ServerLoader.Note note = ServerLoader.note(gameDir);
        if (note != null) say(source, note.text(), ChatFormatting.YELLOW);
        String cannot = ServerLoaders.cannotChange(gameDir);
        if (cannot != null) say(source, "This server cannot change its version: " + cannot, ChatFormatting.YELLOW);
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        List<LoadoutProfile> packs = Storage.loadProfiles(gameDir);
        for (LoadoutProfile pack : packs) say(source, "  " + pack.name + ": " + describe(pack, jars), ChatFormatting.WHITE);
        say(source, "/worldpack loader <pack> set <auto|host|version>", ChatFormatting.GRAY);
        return 1;
    }

    /** What a pack is set to and what that comes to, in one line. */
    private static String describe(LoadoutProfile pack, List<ModJar> jars) {
        PackLoader.Choice choice = PackLoader.choose(pack, jars);
        String set = ServerLoaders.setting(pack);
        String result = choice.problem() != null ? choice.problem()
                : choice.version() == null ? "a version its mods accept, found on the first switch"
                : choice.version() + (choice.installed() ? "" : ", installed on the first switch");
        return set.equals(choice.version()) && choice.installed() ? set : set + " - " + result;
    }

    private static int one(CommandSourceStack source, String name) {
        if (WorldPackCommands.deny(source)) return 0;
        Path gameDir = WorldPackMod.gameDir();
        LoadoutProfile pack = WorldPackCommands.find(gameDir, name);
        if (pack == null) return WorldPackCommands.notFound(source, name);
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        say(source, pack.name + ": " + describe(pack, jars), ChatFormatting.WHITE);
        String refused = ServerLoaders.refuses(gameDir, pack, PackLoader.choose(pack, jars));
        if (refused != null) say(source, refused, ChatFormatting.RED);
        return 1;
    }

    private static int set(CommandSourceStack source, String name, String version) {
        if (WorldPackCommands.deny(source)) return 0;
        Path gameDir = WorldPackMod.gameDir();
        LoadoutProfile pack = WorldPackCommands.find(gameDir, name);
        if (pack == null) return WorldPackCommands.notFound(source, name);
        String problem = ServerLoaders.set(gameDir, pack, version);
        if (problem != null) {
            source.sendFailure(Component.literal(problem));
            return 0;
        }
        one(source, pack.name);
        say(source, "It applies when you switch to it: /worldpack switch " + WorldPackCommands.typed(pack.name), ChatFormatting.GRAY);
        return 1;
    }

    private static int retry(CommandSourceStack source) {
        if (WorldPackCommands.deny(source)) return 0;
        Path gameDir = WorldPackMod.gameDir();
        ServerLoader.forgetNote(gameDir);
        String cannot = ServerLoaders.cannotChange(gameDir);
        say(source, cannot == null ? "The next switch may change the version again."
                : "This server cannot change its version: " + cannot, cannot == null ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
        return 1;
    }

    // ------------------------------------------------------------------ cleanup

    private static int cleanup(CommandSourceStack source) {
        if (WorldPackCommands.deny(source)) return 0;
        Path gameDir = WorldPackMod.gameDir();
        List<UnusedJars.Item> spare = ServerCleanup.show(gameDir);
        if (spare.isEmpty()) {
            say(source, "Every mod here is needed by a pack.", ChatFormatting.GREEN);
        } else {
            say(source, spare.size() + " mod file(s) no pack needs, " + ServerCleanup.readable(ServerCleanup.size(spare)) + ":", ChatFormatting.GOLD);
            for (UnusedJars.Item item : spare) {
                say(source, "  " + item.jar().enabledFileName() + "  " + ServerCleanup.readable(item.size())
                        + (item.instead() == null ? "" : "  (packs use " + item.instead().enabledFileName() + ")"), ChatFormatting.WHITE);
            }
            say(source, "/worldpack cleanup keep removes them, and they can come back for " + RemovedJars.DAYS + " days.",
                    ChatFormatting.YELLOW);
            say(source, "/worldpack cleanup delete deletes them now, for good. This cannot be undone.", ChatFormatting.RED);
        }
        return 1;
    }

    private static int cleanupNow(CommandSourceStack source, boolean keep) {
        if (WorldPackCommands.deny(source)) return 0;
        Path gameDir = WorldPackMod.gameDir();
        // Never what nobody has seen: without a list first, this is the list.
        if (!ServerCleanup.wasShown()) return cleanup(source);
        ServerCleanup.Result result = ServerCleanup.remove(gameDir, null, keep);
        if (result.problem() != null) source.sendFailure(Component.literal(result.problem()));
        say(source, result.said(keep), ChatFormatting.GREEN);
        if (keep && result.done() > 0) say(source, "/worldpack cleanup removed", ChatFormatting.GRAY);
        return result.done();
    }

    private static int removed(CommandSourceStack source) {
        if (WorldPackCommands.deny(source)) return 0;
        List<RemovedJars.Kept> kept = RemovedJars.list(WorldPackMod.gameDir());
        if (kept.isEmpty()) {
            say(source, "There are no removed mods to get back.", ChatFormatting.GRAY);
            return 0;
        }
        for (RemovedJars.Kept k : kept) {
            say(source, "  " + k.name() + "  " + ServerCleanup.readable(k.size()) + "  " + k.left(),
                    ChatFormatting.WHITE);
        }
        say(source, "/worldpack cleanup restore <file|all>", ChatFormatting.YELLOW);
        return kept.size();
    }

    private static List<String> restorable(CommandSourceStack source) {
        if (!WorldPackCommands.mayUse(source)) return List.of();
        List<String> out = new ArrayList<>(List.of("all"));
        for (RemovedJars.Kept k : RemovedJars.list(WorldPackMod.gameDir())) out.add(k.name());
        return out;
    }

    private static int restore(CommandSourceStack source, String file) {
        if (WorldPackCommands.deny(source)) return 0;
        List<RemovedJars.Kept> chosen = RemovedJars.list(WorldPackMod.gameDir()).stream()
                .filter(k -> file.equals("all") || k.name().equals(file)).toList();
        if (chosen.isEmpty()) {
            source.sendFailure(Component.literal("No removed mod file is called '" + file + "'."));
            return 0;
        }
        String problem = RemovedJars.putBack(chosen);
        if (problem != null) source.sendFailure(Component.literal(problem));
        else say(source, "Put back " + chosen.size() + " file(s), switched off.", ChatFormatting.GREEN);
        return chosen.size();
    }

    private static void say(CommandSourceStack source, String text, ChatFormatting colour) {
        source.sendSuccess(() -> Component.literal(text).withStyle(colour), false);
    }
}
