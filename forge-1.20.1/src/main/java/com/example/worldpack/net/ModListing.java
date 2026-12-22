package com.example.worldpack.net;

import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.IModInfo;
import net.minecraftforge.network.NetworkRegistry;

import java.util.Map;
import java.util.TreeMap;

/**
 * The mods and network channels this side runs, for {@code server.ModListQuery} and the client's
 * comparison with it. Per tree: the loaders keep both in different places.
 *
 * <p>On Forge the client reads the server list ping instead, which carries all of this already; the
 * server still answers the question, so a newer client has one way to ask either loader.
 */
public final class ModListing {

    private ModListing() {
    }

    /** Mod id to version, every mod the loader loaded. */
    public static Map<String, String> mods() {
        Map<String, String> out = new TreeMap<>();
        for (IModInfo mod : ModList.get().getMods()) {
            out.put(mod.getModId(), mod.getVersion().toString());
        }
        return out;
    }

    /**
     * The channels a client without them is refused over, as required. Forge publishes no list of
     * the optional ones, and nothing compares against them.
     */
    public static Map<String, Boolean> channels() {
        Map<String, Boolean> out = new TreeMap<>();
        for (String channel : NetworkRegistry.getServerNonVanillaNetworkMods()) {
            out.put(channel, false);
        }
        return out;
    }
}
