package com.example.worldpack.client;

import com.example.worldpack.core.WorldOptionsSnapshot;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;

/**
 * Moves values between {@link Options} and a {@link WorldOptionsSnapshot}.
 *
 * <p>All of these are client video/interface options, so they take effect immediately — this is the
 * half of WorldPack that needs no restart at all.
 *
 * <p>A {@code null} field means "this world does not manage this option", and
 * {@link #apply} leaves the live value untouched. That is what stops a world from quietly taking
 * ownership of every setting the moment it is first opened.
 */
public final class OptionsBridge {

    private OptionsBridge() {
    }

    public static WorldOptionsSnapshot capture(Options o) {
        WorldOptionsSnapshot s = new WorldOptionsSnapshot();
        s.renderDistance = o.renderDistance().get();
        s.simulationDistance = o.simulationDistance().get();
        s.fov = o.fov().get();
        s.guiScale = o.guiScale().get();
        s.framerateLimit = o.framerateLimit().get();
        s.biomeBlendRadius = o.biomeBlendRadius().get();
        s.entityDistanceScaling = o.entityDistanceScaling().get();
        s.gamma = o.gamma().get();
        s.ambientOcclusion = o.ambientOcclusion().get();
        s.graphicsMode = o.graphicsMode().get().name();
        s.cloudStatus = o.cloudStatus().get().name();
        return s;
    }

    /** @return true when anything actually changed, so the caller knows to rebuild the world render. */
    public static boolean apply(Options o, WorldOptionsSnapshot s) {
        if (s == null) return false;
        boolean changed = false;
        changed |= set(o.renderDistance(), s.renderDistance);
        changed |= set(o.simulationDistance(), s.simulationDistance);
        changed |= set(o.fov(), s.fov);
        changed |= set(o.framerateLimit(), s.framerateLimit);
        changed |= set(o.biomeBlendRadius(), s.biomeBlendRadius);
        changed |= set(o.entityDistanceScaling(), s.entityDistanceScaling);
        changed |= set(o.gamma(), s.gamma);
        changed |= set(o.ambientOcclusion(), s.ambientOcclusion);
        changed |= set(o.graphicsMode(), parse(GraphicsStatus.class, s.graphicsMode));
        changed |= set(o.cloudStatus(), parse(CloudStatus.class, s.cloudStatus));

        // GUI scale is separated out because it needs a display resize, not a chunk rebuild.
        boolean scaleChanged = set(o.guiScale(), s.guiScale);

        if (changed || scaleChanged) {
            o.save();
            Minecraft mc = Minecraft.getInstance();
            if (scaleChanged) mc.resizeDisplay();
            if (changed && mc.levelRenderer != null) mc.levelRenderer.allChanged();
        }
        return changed || scaleChanged;
    }

    private static <T> boolean set(OptionInstance<T> option, T value) {
        if (value == null || value.equals(option.get())) return false;
        option.set(value);
        return true;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String name) {
        if (name == null) return null;
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException e) {
            // A value written by a newer version, or hand-edited. Ignoring it is better than
            // throwing on world entry.
            return null;
        }
    }
}
