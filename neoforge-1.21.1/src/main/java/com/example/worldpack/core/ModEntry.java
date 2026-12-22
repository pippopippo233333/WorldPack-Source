package com.example.worldpack.core;

import java.util.List;

/**
 * A single {@code [[mods]]} block. One jar can declare several of these, which is why a jar is
 * toggled as a whole and never per mod id.
 */
public record ModEntry(String modId, String displayName, String version, List<ModDependency> dependencies) {
    public String label() {
        return displayName == null || displayName.isBlank() ? modId : displayName;
    }
}
