package com.example.worldpack.core;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * What WorldPack knows about one save, stored inside the save itself at
 * {@code saves/&lt;id&gt;/worldpack.json}.
 *
 * <p>Living in the save folder means the record travels with the world when it is copied or
 * backed up, and that the world select screen can read it without loading the world.
 */
public class WorldRecord {
    /** The save folder name. Also the id passed to {@code WorldOpenFlows.loadLevel}. */
    public String levelId = "";
    /** Profile this world plays with; empty means "whatever is loaded", i.e. never prompt. */
    public String profile = "";
    /**
     * The pack this world was in before that pack was deleted. Shown, never acted on.
     *
     * <p>Kept separate from {@link #profile} on purpose. The world has to end up genuinely
     * unassigned when its pack goes, or making a new pack that happens to reuse the name would
     * silently adopt worlds the player never pointed at it. Recording the old name here says what
     * happened without it meaning anything.
     */
    public String lastProfile = "";
    /**
     * Free-text category for the world list. Empty means Ungrouped.
     *
     * <p>A {@code /} nests, exactly as in {@link LoadoutProfile#group}: see {@link Groups}.
     */
    public String group = "";
    /** File name in {@code config/worldpack/icons/}, or blank for no icon. */
    public String icon = "";
    /**
     * Every mod id this world has ever actually booted with.
     *
     * <p>This is the safety net behind the strongest warning in the mod: a mod in this set that a
     * profile turns off may have blocks, items or entities saved in the world, and removing it can
     * leave that content permanently broken. A plain "not enabled" warning cannot tell the
     * difference between that and a mod the world never used.
     */
    public Set<String> everLoadedMods = new LinkedHashSet<>();
    /** Per-world game options, or {@code null} when this world does not manage its own. */
    public WorldOptionsSnapshot options;

    public WorldRecord() {
    }

    public WorldRecord(String levelId) {
        this.levelId = levelId;
    }

    public String groupOrDefault() {
        String path = groupPath();
        return path.isEmpty() ? "Ungrouped" : path;
    }

    /** The group as a tidied path, empty for Ungrouped. See {@link LoadoutProfile#groupPath()}. */
    public String groupPath() {
        return Groups.normalise(this.group);
    }
}
