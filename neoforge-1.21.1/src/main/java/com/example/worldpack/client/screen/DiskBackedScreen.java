package com.example.worldpack.client.screen;

/**
 * A screen that shows pack or world data read from disk and must re-read it when a child screen
 * changes something.
 *
 * <p>Exists so the mod editor can be opened from either the pack list or a world list without
 * knowing which, and still refresh the right one on the way back.
 */
public interface DiskBackedScreen {
    void refreshFromDisk();
}
