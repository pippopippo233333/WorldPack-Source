package com.example.worldpack.core;

import java.nio.file.Path;
import java.util.List;

/**
 * Whether a launch that goes straight into a world - a launcher's "Jump in" or "Play" on a world,
 * which passes {@code --quickPlaySingleplayer <world>} - is about to open it with another pack's
 * mods.
 *
 * <h2>Why it has to be caught before the world opens</h2>
 *
 * <p>Every other way into a world goes through WorldPack's own screens, which switch to the
 * world's pack first. A launcher's quick play skips all of them, and the world opens with whatever
 * the last pack left in {@code mods/}. At best a mod the world does not have crashes it on the way
 * in; at worst it loads, and Minecraft drops every block and item of the world's own mods that are
 * not there - for good, on the next save. And the world's {@link WorldRecord#everLoadedMods} picks
 * up the wrong pack's mods, which then haunt every later warning about it.
 *
 * <p>So when the world names a pack and that pack is not what is on disk, the answer is the
 * ordinary switch: write the plan, quit, let the helper rename, and relaunch into the world,
 * now with its own mods. WorldPack opens it once the title screen appears rather than through the
 * launcher's quick play, which a relaunch never carries ({@code RelaunchCommand.withoutQuickPlay}).
 * One restart, which is what entering that world from the pack list costs too.
 *
 * <h2>When it does nothing</h2>
 *
 * <ul>
 *   <li>The world has no pack. It is not WorldPack's to manage.</li>
 *   <li>The world's pack is already what is on disk.</li>
 *   <li><b>This launch is itself the result of a switch</b>, a roll-back, or one still owed. A
 *       switch that did not land the pack exactly - a rename that failed, a jar the pack names that
 *       is not here - would otherwise ask for the same switch on every launch, forever. Once is
 *       enough; after that the player gets the world as it is and the pack list says what is
 *       wrong.</li>
 * </ul>
 */
public final class QuickPlayCheck {

    private QuickPlayCheck() {
    }

    /** The world a launch was told to open straight away, or null. */
    public static String quickPlayWorld(String[] args) {
        if (args == null) return null;
        for (int i = 0; i + 1 < args.length; i++) {
            if ("--quickPlaySingleplayer".equals(args[i])) {
                String world = args[i + 1];
                return world == null || world.isBlank() || world.startsWith("--") ? null : world;
            }
        }
        return null;
    }

    /**
     * The pack to switch to before this world may open, or null when it may open as things are.
     *
     * @param state what this launch already is - see the class comment on why a launch that came
     *              out of a switch never asks for another
     */
    public static LoadoutProfile packToSwitchTo(Path gameDir, String levelId, List<ModJar> jars,
                                                LoadoutState state) {
        if (levelId == null || levelId.isBlank()) return null;
        if (state != null && (!state.appliedProfile.isBlank() || !state.rolledBackTo.isBlank()
                || state.restartPending || !state.failures.isEmpty())) {
            return null;
        }
        WorldRecord record = Storage.loadWorldRecord(gameDir, levelId);
        if (record.profile == null || record.profile.isBlank()) return null;

        LoadoutProfile pack = null;
        for (LoadoutProfile profile : Storage.loadProfiles(gameDir)) {
            if (profile.name.equals(record.profile)) {
                pack = profile;
                break;
            }
        }
        if (pack == null) return null;
        // Mods only. A pack whose config copies differ from config/ is still the right set of
        // mods, and a restart over a config file would be one the player could not explain.
        return LoadoutApplier.plan(pack, jars).isEmpty() ? null : pack;
    }
}
