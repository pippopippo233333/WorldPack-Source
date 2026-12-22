package com.example.worldpack.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.glfw.GLFW;

/**
 * The key that opens the operator menu: K, unless the player has changed it in Controls.
 *
 * <p>It only sends {@code /worldpack menu}, the same command an operator would type. So it opens
 * nothing the command would not, permission is decided by the server exactly as before, and a
 * server without WorldPack answers "unknown command", which is true. Never over another screen:
 * a key pressed while typing in a box is a letter, not a request.
 *
 * <p>The one file of the menu that has to be per tree: the key and tick events live in different
 * packages, and Forge's tick event has two phases.
 */
public final class MenuKey {

    public static final KeyMapping KEY = new KeyMapping("key.worldpack.menu",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "key.categories.worldpack");

    private MenuKey() {
    }

    public static void register(RegisterKeyMappingsEvent event) {
        event.register(KEY);
    }

    public static void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        while (KEY.consumeClick()) open();
    }

    private static void open() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.screen != null) return;
        mc.player.connection.sendCommand("worldpack menu");
    }
}
