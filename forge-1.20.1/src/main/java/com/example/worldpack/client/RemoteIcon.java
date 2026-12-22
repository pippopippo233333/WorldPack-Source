package com.example.worldpack.client;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.Modrinth;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import javax.imageio.ImageReader;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Project icons from Modrinth, decoded and handed to the texture manager.
 *
 * <h2>Why there is a decoder in this mod at all</h2>
 *
 * <p>Modrinth serves icons as webp - twelve of twelve sampled from the front page - and Minecraft
 * cannot read one. {@code NativeImage} is STB, which handles PNG, JPEG, TGA, BMP and GIF and stops.
 * So the browser either shows no icons or carries a webp decoder, and it carries one: TwelveMonkeys'
 * ImageIO plugin, shaded and relocated by the {@code shadeWebp} task. Pure Java, no native library,
 * both lossy and lossless.
 *
 * <p>It is reached by {@link #SPI_CLASS} rather than by an import, and that is deliberate. The
 * shading relocates its package, so an import would name something that does not exist until the
 * jar is assembled; a name looked up at runtime is the same string before and after relocation. It
 * also means nothing in {@code src/} depends on the library, which is what keeps the shading out of
 * the reobfuscation pipeline entirely.
 *
 * <p>The reader is built directly instead of through {@code ImageIO.getImageReaders}. Plugin
 * discovery is a {@code ServiceLoader} scan, and the loader a mod's classes live in is not a place
 * to rely on one: a scan that quietly finds nothing produces a client with no icons and no error,
 * which is the worst way for this to fail.
 *
 * <h2>The hundredfold mistake, written down so nobody makes it twice</h2>
 *
 * <p>{@link MemoryCacheImageInputStream} is not an optimisation. {@code ImageIO.createImageInputStream}
 * on a stream returns a {@code FileCacheImageInputStream}, which spools the bytes to a temporary
 * file and reads them back off the disk - measured at <b>112 ms</b> per 96x96 icon against
 * <b>0.86 ms</b> for the in-memory stream. Same decoder, same image, one class name.
 *
 * <h2>What this costs a player</h2>
 *
 * <p>Nothing outside the browse screen. Icons are fetched when a row is drawn and never otherwise -
 * no ticking, no preloading, nothing running once the screen closes. A server never calls any of
 * this: the server-side browser is a chest, and a chest can show an item and not an image.
 */
public final class RemoteIcon {

    private RemoteIcon() {
    }

    /**
     * The shaded reader, by the name it has after relocation.
     *
     * <p>Must match the {@code relocate} line in {@code build.gradle}. If one moves without the
     * other, icons stop appearing and nothing else breaks - which is why the failure is logged once
     * rather than swallowed.
     */
    private static final String SPI_CLASS =
            "com.example.worldpack.shaded.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi";

    /** Icons are 96px on Modrinth; drawn smaller, but scaling down is the renderer's business. */
    private static final int MAX_BYTES = 1024 * 1024;

    /**
     * How many textures to keep.
     *
     * <p>A page holds ten, and somebody paging through a search will pass hundreds. Every one is a
     * GPU texture that nothing else will ever free, so the oldest go when the map is full - about
     * 4.5 MB of video memory at the cap, which is a rounding error next to a resource pack and a
     * bound worth having anyway.
     */
    private static final int MAX_KEPT = 128;

    private static final Map<String, ResourceLocation> LOADED =
            new LinkedHashMap<>(16, 0.75f, true);
    private static final Set<String> ASKED = ConcurrentHashMap.newKeySet();
    private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();

    private static HttpClient http;
    private static ImageReaderSpi spi;
    private static boolean spiChecked;

    /**
     * The texture for one icon URL, or null while there is not one yet.
     *
     * <p>Never blocks and never throws. The first call for a URL starts a fetch and returns null;
     * the row draws without an icon until the answer arrives, which is the correct behaviour for
     * something that may never arrive at all.
     */
    public static ResourceLocation get(String url) {
        if (url == null || url.isBlank() || FAILED.contains(url)) return null;

        synchronized (LOADED) {
            ResourceLocation known = LOADED.get(url);
            if (known != null) return known;
        }
        if (ASKED.add(url)) fetch(url);
        return null;
    }

    private static void fetch(String url) {
        Thread worker = new Thread(() -> {
            try {
                byte[] bytes = download(url);
                if (bytes == null) {
                    FAILED.add(url);
                    return;
                }
                BufferedImage image = shrink(decode(bytes));
                if (image == null) {
                    FAILED.add(url);
                    return;
                }
                // The upload has to be on the render thread; the decode above must not be.
                Minecraft.getInstance().execute(() -> upload(url, image));
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.debug("Icon {} could not be loaded: {}", url, e.toString());
                FAILED.add(url);
            } finally {
                ASKED.remove(url);
            }
        }, "worldpack-icon");
        worker.setDaemon(true);
        worker.start();
    }

    private static byte[] download(String url) {
        // Only Modrinth's own content host. A project's icon URL arrives over the network like
        // everything else on that screen, and following an arbitrary one would make this client
        // fetch whatever a search result asked it to.
        if (!url.startsWith("https://cdn.modrinth.com/")) {
            WorldPackMod.LOGGER.debug("Not fetching an icon from outside Modrinth's CDN: {}", url);
            return null;
        }
        try {
            if (http == null) {
                http = HttpClient.newBuilder()
                        .sslContext(com.example.worldpack.core.Tls.context())
                        .connectTimeout(Duration.ofSeconds(8))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build();
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("User-Agent", Modrinth.USER_AGENT)
                    .GET()
                    .build();
            HttpResponse<byte[]> response =
                    http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) return null;
            byte[] body = response.body();
            return body != null && body.length > 0 && body.length <= MAX_BYTES ? body : null;
        } catch (Exception e) {
            WorldPackMod.LOGGER.debug("Icon {} could not be fetched: {}", url, e.toString());
            return null;
        }
    }

    /**
     * WebP goes through the shaded reader; everything else - PNG, JPEG, GIF - through the JDK's own.
     *
     * <p>This used to hand every icon to the WebP reader, whatever it was, so the one in ten
     * modpacks whose icon is a PNG or a GIF (9 PNG and 1 GIF in Modrinth's top 100 NeoForge 1.21.1
     * modpacks) failed to decode and drew as a coloured square with a letter on it.
     */
    private static BufferedImage decode(byte[] bytes) {
        if (!isWebp(bytes)) {
            try {
                return javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes));
            } catch (Exception e) {
                WorldPackMod.LOGGER.debug("An icon could not be decoded: {}", e.toString());
                return null;
            }
        }
        try {
            ImageReaderSpi reader = webpReader();
            if (reader == null) return null;
            ImageReader instance = reader.createReaderInstance(null);
            try (MemoryCacheImageInputStream in =
                         new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                instance.setInput(in);
                return instance.read(0);
            } finally {
                instance.dispose();
            }
        } catch (Exception e) {
            WorldPackMod.LOGGER.debug("An icon could not be decoded: {}", e.toString());
            return null;
        }
    }

    /**
     * The largest side an icon is kept at. Tiles draw at 64 px; Modrinth's own WebP thumbnails are
     * 96. A PNG icon is often the full upload - Cobblemon's is 512x512, a megabyte of video memory
     * where 128 px is 64 KB - and up to {@link #MAX_KEPT} of these live for the session.
     */
    private static final int MAX_SIDE = 128;

    /**
     * An icon scaled down to {@link #MAX_SIDE}, on the worker thread, so neither the upload nor the
     * texture pays for pixels nobody can see. Smaller ones are returned as they are.
     */
    private static BufferedImage shrink(BufferedImage image) {
        if (image == null) return null;
        int w = image.getWidth();
        int h = image.getHeight();
        if (w <= MAX_SIDE && h <= MAX_SIDE) return image;
        double scale = (double) MAX_SIDE / Math.max(w, h);
        int nw = Math.max(1, (int) Math.round(w * scale));
        int nh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, 0, 0, nw, nh, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** {@code RIFF....WEBP}: the container header every WebP file starts with. */
    private static boolean isWebp(byte[] b) {
        return b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
    }

    private static synchronized ImageReaderSpi webpReader() {
        if (spiChecked) return spi;
        spiChecked = true;
        try {
            spi = (ImageReaderSpi) Class.forName(SPI_CLASS).getConstructor().newInstance();
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Said once, at INFO, because it means every icon on the browse screen will be blank
            // and there is no other symptom to go on.
            WorldPackMod.LOGGER.info("No webp decoder in this build ({}), so Modrinth icons will "
                    + "not be shown. Everything else works as normal.", e.toString());
            spi = null;
        }
        return spi;
    }

    private static void upload(String url, BufferedImage image) {
        try {
            int w = image.getWidth();
            int h = image.getHeight();
            if (w <= 0 || h <= 0 || w > MAX_SIDE || h > MAX_SIDE) {
                // Marked failed, not just skipped: get() asks again for anything not loaded and
                // not failed, so a skip here was a fresh download every frame the tile was drawn.
                FAILED.add(url);
                return;
            }

            NativeImage native_ = new NativeImage(NativeImage.Format.RGBA, w, h, false);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = image.getRGB(x, y);
                    // NativeImage is ABGR in memory; getRGB is ARGB. Red and blue swap places.
                    int a = (argb >>> 24) & 0xFF;
                    int r = (argb >> 16) & 0xFF;
                    int g = (argb >> 8) & 0xFF;
                    int b = argb & 0xFF;
                    native_.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
                }
            }

            ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                    "worldpack", "modrinth/" + Integer.toHexString(url.hashCode()));
            Minecraft.getInstance().getTextureManager()
                    .register(location, new DynamicTexture(native_));

            synchronized (LOADED) {
                LOADED.put(url, location);
                while (LOADED.size() > MAX_KEPT) {
                    String oldest = LOADED.keySet().iterator().next();
                    ResourceLocation gone = LOADED.remove(oldest);
                    if (gone != null) Minecraft.getInstance().getTextureManager().release(gone);
                }
            }
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.debug("Icon {} could not be uploaded: {}", url, e.toString());
            FAILED.add(url);
        }
    }
}
