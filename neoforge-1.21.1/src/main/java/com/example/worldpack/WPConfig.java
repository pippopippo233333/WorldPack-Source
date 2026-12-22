package com.example.worldpack;

import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.List;

/** Client config, written to {@code config/worldpack-client.toml}. */
public final class WPConfig {
    public static final ModConfigSpec SPEC;

    /** Replace vanilla's world list with the WorldPack one (groups, search, per-world buttons). */
    public static final ModConfigSpec.BooleanValue TAKE_OVER_WORLD_SCREEN;
    /** Let worlds remember their own render distance and other video options. */
    public static final ModConfigSpec.BooleanValue PER_WORLD_OPTIONS;
    /** After a profile switch, open the world that caused it as soon as the menu appears. */
    public static final ModConfigSpec.BooleanValue AUTO_OPEN_PENDING_WORLD;
    /** After a fix for a server, reconnect to that server as soon as the menu appears. */
    public static final ModConfigSpec.BooleanValue AUTO_REJOIN_SERVER;
    /** Start the game again automatically after a profile switch. */
    public static final ModConfigSpec.BooleanValue AUTO_RELAUNCH;
    /** Extra mod ids that must never be parked, on top of minecraft/neoforge/worldpack. */
    public static final ModConfigSpec.ConfigValue<List<? extends String>> PROTECTED_MODS;
    /** Extra instance folders a pack may own, for modpacks that keep content somewhere unusual. */
    public static final ModConfigSpec.ConfigValue<List<? extends String>> EXTRA_PACK_ROOTS;
    /** The player's own CurseForge API key. Blank means CurseForge is never contacted. */
    public static final ModConfigSpec.ConfigValue<String> CURSEFORGE_API_KEY;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.comment("WorldPack").push("general");

        TAKE_OVER_WORLD_SCREEN = b
                .comment("Replace the vanilla Singleplayer screen with WorldPack's, which adds",
                        "groups, search and a per-world Loadout button.",
                        "Turn this off to get the vanilla screen back; the mod still works, you just",
                        "reach it from the Mods list instead.")
                .define("takeOverWorldScreen", true);

        PER_WORLD_OPTIONS = b
                .comment("Let each world remember its own render distance, FOV, graphics mode and so on.",
                        "Options are applied when you enter a world and put back when you leave it.")
                .define("perWorldOptions", true);

        AUTO_OPEN_PENDING_WORLD = b
                .comment("After quitting to switch profiles, open the world that asked for the switch",
                        "automatically once the game is back at the main menu.")
                .define("autoOpenPendingWorld", true);

        AUTO_REJOIN_SERVER = b
                .comment("After WorldPack fixes your mods for a server, reconnect to that server",
                        "once the game is back at the main menu, instead of leaving you to find it",
                        "again in the server list.",
                        "Only ever the server you pressed the fix button for, only once per launch,",
                        "and only after a fix you asked for: nothing here joins anything on its own.")
                .define("autoRejoinServer", true);

        AUTO_RELAUNCH = b
                .comment("Start Minecraft again by itself after a profile switch, instead of asking you to.",
                        "The switch always works either way; this only decides who presses play.",
                        "Note that the relaunched game is started directly rather than through your",
                        "launcher, so CurseForge/Prism will show it as closed and will not track the",
                        "new session. Turn this off if you would rather relaunch from the launcher.")
                .define("autoRelaunch", true);

        PROTECTED_MODS = b
                .comment("Mod ids that are never switched off, whatever a profile says.",
                        "minecraft, neoforge and worldpack are always protected and need not be listed.",
                        "Add library and language-provider mods here if a profile keeps parking them,",
                        "for example: [\"kotlinforneoforge\", \"mixinextras\"]")
                .defineList("protectedMods", List.of(), () -> "", o -> o instanceof String);

        EXTRA_PACK_ROOTS = b
                .comment("Extra folders, next to config and scripts, that a pack may own and that",
                        "travel with an export. The built-in list already covers config,",
                        "defaultconfigs, scripts, kubejs, openloader, paxi, datapacks, packmenu,",
                        "patchouli_books and global_packs.",
                        "Add a folder here if a modpack keeps its content somewhere else; leave out",
                        "anything you accumulate yourself, such as saves, journeymap or screenshots,",
                        "since a pack owning those would swap them when you switch.")
                .defineList("extraPackRoots", List.of(), () -> "", o -> o instanceof String);

        CURSEFORGE_API_KEY = b
                .comment("Your own CurseForge API key, used only to look up mods that are not on",
                        "Modrinth. Leave this blank and WorldPack never contacts CurseForge at all;",
                        "it just tells you which mods to go and download yourself.",
                        "WorldPack ships no key of its own on purpose: a key inside the jar could be",
                        "read out of it by anyone, and the person it was issued to would be the one",
                        "answerable for how it got used.",
                        "MOVED. This setting is no longer read. WorldPack now keeps the key",
                        "outside the instance entirely, because a modpack zipped up by hand takes",
                        "the whole config folder with it and this file was in it.",
                        "A key left here is moved to the new file automatically and this is",
                        "blanked; put new ones straight in the new file.",
                        "The key is sent to api.curseforge.com and nowhere else, and is never",
                        "written to a pack, an export or the log.")
                .define("curseforgeApiKey", "");

        b.pop();
        SPEC = b.build();
    }

    private WPConfig() {
    }
}
