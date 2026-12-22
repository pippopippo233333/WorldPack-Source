package com.example.worldpack.net;

import com.example.worldpack.WorldPackMod;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistration;
import net.neoforged.neoforgespi.language.IModInfo;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.TreeMap;

/**
 * The mods and network channels this side runs, for {@code server.ModListQuery} and the client's
 * comparison with it. Per tree: the loaders keep both in different places.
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
     * Every payload channel registered here, to whether it is optional.
     *
     * <p>The same table NeoForge negotiates from ({@code NetworkRegistry.PAYLOAD_REGISTRATIONS},
     * private, read by type-safe reflection): a channel that one side registers as required and the
     * other lacks is exactly a refused connection. A channel registered for several protocols counts
     * as optional only if it is optional in all of them. Empty if the table cannot be read, which
     * the comparison treats as "no answer", never as "nothing differs".
     */
    public static Map<String, Boolean> channels() {
        Map<String, Boolean> out = new TreeMap<>();
        try {
            Field field = NetworkRegistry.class.getDeclaredField("PAYLOAD_REGISTRATIONS");
            field.setAccessible(true);
            if (!(field.get(null) instanceof Map<?, ?> byProtocol)) return out;
            for (Object perProtocol : byProtocol.values()) {
                if (!(perProtocol instanceof Map<?, ?> registrations)) continue;
                for (Object value : registrations.values()) {
                    if (!(value instanceof PayloadRegistration<?> registration)) continue;
                    out.merge(registration.id().toString(), registration.optional(),
                            (a, b) -> a && b);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not read the network channel table: {}", e.toString());
            out.clear();
        }
        return out;
    }
}
