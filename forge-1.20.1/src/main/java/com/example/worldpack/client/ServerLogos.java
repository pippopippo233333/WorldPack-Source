package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.net.WorldPackNet;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayInputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Mod logos belonging to a server, drawn on an operator's own screen.
 *
 * <h2>The same idea as ModLogoCache, from the other side of a socket</h2>
 *
 * <p>{@code ModLogoCache} opens a jar in this instance's mods folder and reads the picture out of
 * it. That is not available here: an operator looking at a server's mod list has none of those jars.
 * So the picture is asked for over the channel, one jar at a time, and cached exactly as the local
 * one is.
 *
 * <p>{@link #get} is called while a row is being drawn and returns null until the answer arrives.
 * That is deliberate and is the whole reason this is cheap: the operator screen is paged, so only
 * the twenty rows actually on screen ever ask, and a server with three hundred mods sends twenty
 * pictures rather than three hundred. Paging to the next page asks for the next twenty; coming back
 * asks for nothing, because they are already here.
 *
 * <h2>Why it forgets everything when the screen closes</h2>
 *
 * <p>These textures belong to one server's mods folder, and the next server's
 * {@code create-1.2.3.jar} is not necessarily this one's. Keeping them across connections would
 * eventually draw one server's picture on another server's row, which is a confusing enough bug to
 * be worth simply never having. {@link #forget} is called when the menu closes.
 */
public final class ServerLogos {

    private ServerLogos() {
    }

    /**
     * How many to keep.
     *
     * <p>Generous next to a page of twenty, because paging back and forth through a large mod list
     * should not re-ask for pictures it has already been sent. Every one is a GPU texture, so it is
     * still a bound rather than no answer at all.
     */
    private static final int MAX_KEPT = 256;

    private static final Map<String, ResourceLocation> LOADED =
            new LinkedHashMap<>(16, 0.75f, true);
    private static final Set<String> ASKED = ConcurrentHashMap.newKeySet();
    private static final Set<String> NONE = ConcurrentHashMap.newKeySet();

    /**
     * The texture for one of the server's jars, or null while there is not one.
     *
     * <p>Never blocks. The first call for a jar sends the request and returns null; the row draws
     * without a picture until the answer comes back, and draws without one for ever if the server
     * has nothing to send - which it very often has not, because most mods ship no logo.
     */
    public static ResourceLocation get(String file) {
        if (file == null || file.isBlank() || NONE.contains(key(file))) return null;

        synchronized (LOADED) {
            ResourceLocation known = LOADED.get(key(file));
            if (known != null) return known;
        }
        // Asked once. Without this the request goes out again on every frame the row is visible,
        // which for a mod with no logo is a packet per frame for as long as the screen is open.
        if (ASKED.add(key(file))) WorldPackNet.askForLogo(file);
        return null;
    }

    /**
     * The server answered.
     *
     * <p>Arrives on the network thread and is uploaded on the render thread, because a texture
     * cannot be registered anywhere else.
     */
    public static void arrived(String file, byte[] data) {
        if (file == null || data == null || data.length == 0) return;
        Minecraft.getInstance().execute(() -> upload(file, data));
    }

    /** Drops every texture. Called when the server menu closes. */
    public static void forget() {
        Minecraft mc = Minecraft.getInstance();
        synchronized (LOADED) {
            for (ResourceLocation gone : LOADED.values()) mc.getTextureManager().release(gone);
            LOADED.clear();
        }
        ASKED.clear();
        NONE.clear();
    }

    private static void upload(String file, byte[] data) {
        String key = key(file);
        try (NativeImage image = NativeImage.read(new ByteArrayInputStream(data))) {
            ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                    "worldpack", "serverlogo/" + Integer.toHexString(key.hashCode()));

            // Copied, because the texture takes ownership of what it is handed and the one read
            // above is closed by this block.
            NativeImage owned = new NativeImage(image.format(), image.getWidth(),
                    image.getHeight(), false);
            owned.copyFrom(image);
            Minecraft.getInstance().getTextureManager()
                    .register(location, new DynamicTexture(owned));

            synchronized (LOADED) {
                LOADED.put(key, location);
                while (LOADED.size() > MAX_KEPT) {
                    String oldest = LOADED.keySet().iterator().next();
                    ResourceLocation old = LOADED.remove(oldest);
                    if (old != null) Minecraft.getInstance().getTextureManager().release(old);
                }
            }
        } catch (Exception e) {
            // Remembered as "no picture" so it is not asked for again this session. A logo that
            // will not decode now will not decode in a second either.
            NONE.add(key);
            WorldPackMod.LOGGER.debug("Server logo for {} could not be read: {}", file,
                    e.toString());
        } finally {
            ASKED.remove(key);
        }
    }

    private static String key(String file) {
        return file.toLowerCase(Locale.ROOT);
    }
}
