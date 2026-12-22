package com.example.worldpack.core;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Changing one pack's server.properties settings: the one place the command and the operator menu
 * both go through, so the rules cannot differ between them.
 *
 * <p>The pack stores the value. A switch to the pack writes it into server.properties before the
 * server reads that file; for the pack the server is running now, the value also goes into the
 * standing set ({@code wanted-jars.txt}) so the agent writes it at the next start. Writing the file
 * while the server runs would be pointless: the server saves its own copy over it as it stops.
 */
public final class PackProperties {

    private PackProperties() {
    }

    /**
     * Sets one setting, or with {@code value} null stops managing it.
     *
     * @return null when done, otherwise why not, in a sentence for an operator
     */
    public static String set(Path gameDir, LoadoutProfile pack, String key, String value) {
        if (pack.readOnly) return "'" + pack.name + "' is a preset and belongs to the modpack. Copy it to change it.";
        if (!ServerProperties.PACK_KEYS.contains(key)) {
            return "A pack can set only " + String.join(", ", ServerProperties.PACK_KEYS) + ".";
        }
        if (pack.serverProperties == null) pack.serverProperties = new LinkedHashMap<>();
        if (value == null) {
            pack.serverProperties.remove(key);
        } else {
            String problem = ServerProperties.check(key, value);
            if (problem != null) return problem;
            pack.serverProperties.put(key, value.trim());
        }
        Storage.saveProfile(gameDir, pack);
        if (isLive(gameDir, pack)) {
            LoadoutApplier.recordWanted(gameDir, pack, ModFolderScanner.scan(gameDir));
        }
        return null;
    }

    /** Whether this pack is the one the server's standing set belongs to. */
    public static boolean isLive(Path gameDir, LoadoutProfile pack) {
        var wanted = com.example.worldpack.loader.WantedJars.read(gameDir);
        return wanted != null && wanted.profile().equalsIgnoreCase(pack.name);
    }

    /** The next value in a menu's cycle: each choice in turn, then "not set", then round again. */
    public static String next(String key, String current) {
        List<String> choices = ServerProperties.choices(key);
        if (choices.isEmpty()) return current;
        if (current == null) return choices.get(0);
        int at = choices.indexOf(current);
        return at < 0 || at + 1 >= choices.size() ? null : choices.get(at + 1);
    }
}
