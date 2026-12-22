package com.example.worldpack.core;

import java.util.Locale;

/**
 * Deciding whether two spellings of a version are the same build.
 *
 * <p>Three spellings have to be joined up whenever a server's answer meets a download site or a
 * jar on disk:
 *
 * <ul>
 *   <li>what a mod declares for itself in {@code mods.toml}, which is what a status ping reports
 *       and what {@link ModEntry#version()} holds;</li>
 *   <li>what a site numbers the build - Modrinth's {@code version_number}, CurseForge's display
 *       name, which is whatever the author typed;</li>
 *   <li>the name of the jar, which usually contains a version and often not the same one.</li>
 * </ul>
 *
 * <p>Punctuation and case are taken out of the argument first, so {@code 1.0.2-rc1} and
 * {@code 1.0.2rc1} stop being different answers.
 *
 * <p>The version is matched exactly and the file name by containment, which is looser on purpose: a
 * jar called {@code simplebedrockmodel-1.4.0-forge+mc1.20.1.jar} is the build a site numbers
 * {@code 1.4.0}, and nothing but containment reliably joins those. Containment can in principle
 * match too much, where one version string is a prefix of another - that costs one adjacent build,
 * where matching nothing costs the newest build regardless, which is the failure this exists to
 * stop. So the looser test is the safer one here.
 */
public final class Versions {

    private Versions() {
    }

    /**
     * Whether a build described by {@code version} and {@code fileName} is the one asked for.
     *
     * <p>Either description may be null; a null {@code wanted}, or one that is nothing but
     * punctuation, is false, because "no opinion" is not "everything matches".
     */
    public static boolean same(String wanted, String version, String fileName) {
        if (wanted == null) return false;
        String want = squash(wanted);
        if (want.isEmpty()) return false;
        if (version != null && squash(version).equals(want)) return true;
        return fileName != null && squash(fileName).contains(want);
    }

    /** A version string with everything that is only punctuation taken out. */
    public static String squash(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toLowerCase(text.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) out.append(c);
        }
        return out.toString();
    }

    /** Every key lowercased, blanks and Forge's {@code NONE} placeholder dropped. */
    public static java.util.Map<String, String> byModId(java.util.Map<String, String> raw) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (raw == null) return out;
        for (java.util.Map.Entry<String, String> entry : raw.entrySet()) {
            String id = entry.getKey();
            String version = entry.getValue();
            if (id == null || version == null || version.isBlank()) continue;
            // What Forge fills in for a mod that declared no version. It names no build.
            if ("NONE".equals(version)) continue;
            out.put(id.toLowerCase(Locale.ROOT), version);
        }
        return out;
    }
}
