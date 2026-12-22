package com.example.worldpack.core;

import net.minecraft.ChatFormatting;

/**
 * One problem with a profile, as shown under the mod list.
 *
 * @param severity how badly this breaks things
 * @param modId    the mod the problem is about, for sorting and jump-to
 * @param message  player-facing text, already translated
 */
public record Issue(Issue.Severity severity, String modId, String message) {

    public enum Severity {
        /**
         * The game will not start, or content already in the world will break.
         * A missing hard dependency, or turning off a mod the world has saved content from.
         */
        BLOCKING(ChatFormatting.RED),
        /** Loads, but something will not behave as intended. Version mismatches, missing optionals. */
        WARNING(ChatFormatting.GOLD),
        /** Worth knowing, nothing is wrong. */
        INFO(ChatFormatting.GRAY);

        public final ChatFormatting colour;

        Severity(ChatFormatting colour) {
            this.colour = colour;
        }
    }
}
