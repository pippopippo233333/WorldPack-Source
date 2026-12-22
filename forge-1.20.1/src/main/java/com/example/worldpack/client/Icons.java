package com.example.worldpack.client;

import com.example.worldpack.core.IconStore;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Draws a pack's or a world's icon, whatever it is made of.
 *
 * <p>An icon is one string, as it always was, and now names one of three things:
 * <ul>
 *   <li>a file in the icon library (the only kind there used to be);
 *   <li>{@code item:<id>}: a block or item, drawn as the game draws it in an inventory;
 *   <li>{@code face:<mob>}: the front of a mob's head, cut from its texture. The whole texture is
 *       an unfolded skin and reads as noise at icon size; the face is what people recognise.
 * </ul>
 *
 * <p>Blank means the default: the grass block for a pack, and for a world the screenshot the game
 * saves as its {@code icon.png}, as the vanilla world list shows it.
 *
 * <p>A mod's texture is never named here: picking one copies it into the library as a file, so it
 * still shows after switching to a pack without that mod. An {@code item:} id that is not loaded
 * falls back to the default for the same reason.
 */
public final class Icons {

    /** A pack's icon when it has none of its own. */
    public static final String PACK_DEFAULT = "item:minecraft:grass_block";

    private static final ResourceLocation NO_WORLD_ICON =
            ResourceLocation.fromNamespaceAndPath("minecraft", "textures/misc/unknown_server.png");

    /**
     * Where a mob's face is in its texture: the front of the head box, at {@code (u, v)}, {@code w}
     * by {@code h} texels, in a {@code texW} by {@code texH} texture, plus whatever sticks out in
     * front of it.
     */
    public record Face(String id, String label, String texture, int u, int v, int w, int h,
                       int texW, int texH, List<Part> parts) {
        ResourceLocation location() {
            return ResourceLocation.fromNamespaceAndPath("minecraft", this.texture);
        }
    }

    /**
     * A box in front of the face, seen from the front: a snout, a nose, a beak, ears, a hat layer. {@code (u, v)} is that box's front in the texture; {@code (x, y)} is where it
     * sits, in texels from the face's top left, worked out from the game's own model (so a muzzle
     * half a texel off centre is half a texel off centre). {@code texture} is null for the face's
     * own texture, or another of the same layout drawn over it, such as the enderman's eyes.
     */
    public record Part(int u, int v, int w, int h, float x, float y, String texture) {
        static Part front(int u, int v, int w, int h, float x, float y) {
            return new Part(u, v, w, h, x, y, null);
        }
    }

    private static Face face(String id, String label, String texture, int u, int v, int w, int h,
                             int texW, int texH, Part... parts) {
        return new Face(id, label, texture, u, v, w, h, texW, texH, List.of(parts));
    }

    /** A player-shaped head's second layer, which covers the whole face. */
    private static final Part HAT = Part.front(40, 8, 8, 8, 0, 0);
    /** The villager-shaped nose: villagers, illagers, witches. */
    private static final Part NOSE = Part.front(26, 2, 2, 4, 3, 7);

    /**
     * Vanilla mobs whose textures are the same layout on 1.20.1 and 1.21.1. Positions come from the
     * models (PigModel, ChickenModel, WolfModel, FoxModel, VillagerModel, WitchModel,
     * IronGolemModel, PiglinModel, EndermanModel) as of 1.21.1.
     */
    public static final List<Face> FACES = List.of(
            face("steve", "Steve", "textures/entity/player/wide/steve.png", 8, 8, 8, 8, 64, 64, HAT),
            face("alex", "Alex", "textures/entity/player/slim/alex.png", 8, 8, 8, 8, 64, 64, HAT),
            face("creeper", "Creeper", "textures/entity/creeper/creeper.png", 8, 8, 8, 8, 64, 32),
            face("zombie", "Zombie", "textures/entity/zombie/zombie.png", 8, 8, 8, 8, 64, 64, HAT),
            face("husk", "Husk", "textures/entity/zombie/husk.png", 8, 8, 8, 8, 64, 64, HAT),
            face("skeleton", "Skeleton", "textures/entity/skeleton/skeleton.png", 8, 8, 8, 8, 64, 32),
            face("wither_skeleton", "Wither Skeleton", "textures/entity/skeleton/wither_skeleton.png", 8, 8, 8, 8, 64, 32),
            face("stray", "Stray", "textures/entity/skeleton/stray.png", 8, 8, 8, 8, 64, 32),
            // The eyes are a layer of their own, drawn glowing over the head; without it they are
            // the pale placeholder in the base texture.
            face("enderman", "Enderman", "textures/entity/enderman/enderman.png", 8, 8, 8, 8, 64, 32,
                    new Part(8, 8, 8, 8, 0, 0, "textures/entity/enderman/enderman_eyes.png")),
            face("spider", "Spider", "textures/entity/spider/spider.png", 40, 12, 8, 8, 64, 32),
            face("blaze", "Blaze", "textures/entity/blaze.png", 8, 8, 8, 8, 64, 32),
            face("ghast", "Ghast", "textures/entity/ghast/ghast.png", 16, 16, 16, 16, 64, 32),
            face("pig", "Pig", "textures/entity/pig/pig.png", 8, 8, 8, 8, 64, 32,
                    Part.front(17, 17, 4, 3, 2, 4)),
            face("cow", "Cow", "textures/entity/cow/cow.png", 6, 6, 8, 8, 64, 32),
            face("sheep", "Sheep", "textures/entity/sheep/sheep.png", 8, 8, 6, 6, 64, 32),
            face("chicken", "Chicken", "textures/entity/chicken.png", 3, 3, 4, 6, 64, 32,
                    Part.front(16, 6, 2, 2, 1, 4), Part.front(16, 2, 4, 2, 0, 2)),
            face("wolf", "Wolf", "textures/entity/wolf/wolf.png", 4, 4, 6, 6, 64, 32,
                    Part.front(17, 15, 2, 2, 0, -2), Part.front(17, 15, 2, 2, 4, -2),
                    Part.front(4, 14, 3, 3, 1.5F, 3)),
            face("fox", "Fox", "textures/entity/fox/fox.png", 7, 11, 8, 6, 48, 32,
                    Part.front(9, 2, 2, 2, 0, -2), Part.front(16, 2, 2, 2, 6, -2),
                    Part.front(9, 21, 4, 2, 2, 4)),
            face("villager", "Villager", "textures/entity/villager/villager.png", 8, 8, 8, 10, 64, 64, NOSE),
            face("pillager", "Pillager", "textures/entity/illager/pillager.png", 8, 8, 8, 10, 64, 64, NOSE),
            face("witch", "Witch", "textures/entity/witch.png", 8, 8, 8, 10, 64, 128, NOSE,
                    Part.front(10, 74, 10, 2, -1, 0), Part.front(7, 83, 7, 4, 0.75F, -4),
                    Part.front(4, 91, 4, 4, 2.5F, -8), Part.front(1, 96, 1, 2, 4.25F, -10)),
            face("iron_golem", "Iron Golem", "textures/entity/iron_golem/iron_golem.png", 8, 8, 8, 10, 128, 128,
                    Part.front(26, 2, 2, 4, 3, 7)),
            face("snow_golem", "Snow Golem", "textures/entity/snow_golem.png", 8, 8, 8, 8, 64, 64),
            face("piglin", "Piglin", "textures/entity/piglin/piglin.png", 8, 8, 10, 8, 64, 64,
                    Part.front(32, 2, 4, 4, 3, 4), Part.front(3, 5, 1, 2, 7, 6), Part.front(3, 1, 1, 2, 2, 6)));

    private Icons() {
    }

    /**
     * Draws an icon into a {@code size} square.
     *
     * @return false when there was nothing to draw: blank, an unknown face, an item that is not
     *         loaded, or a file that cannot be read. The caller draws its default then.
     */
    public static boolean draw(GuiGraphics g, String icon, int x, int y, int size) {
        if (icon == null || icon.isBlank()) return false;
        if (icon.startsWith("item:")) {
            Item item = item(icon.substring("item:".length()));
            if (item == null) return false;
            drawItem(g, new ItemStack(item), x, y, size);
            return true;
        }
        if (icon.startsWith("face:")) {
            Face face = face(icon.substring("face:".length()));
            if (face == null) return false;
            drawFace(g, face, x, y, size);
            return true;
        }
        ResourceLocation file = IconCache.get(icon);
        if (file == null) return false;
        RenderSystem.enableBlend();
        g.blit(file, x, y, size, size, 0.0F, 0.0F, 1, 1, 1, 1);
        RenderSystem.disableBlend();
        return true;
    }

    /** A pack's icon, or the grass block. */
    public static void drawPack(GuiGraphics g, String icon, int x, int y, int size) {
        if (!draw(g, icon, x, y, size)) draw(g, PACK_DEFAULT, x, y, size);
    }

    /** A world's icon, or the screenshot the game keeps for it, or the vanilla blank. */
    public static void drawWorld(GuiGraphics g, String icon, String levelId, int x, int y, int size) {
        if (draw(g, icon, x, y, size)) return;
        ResourceLocation shot = worldShot(levelId);
        g.blit(shot != null ? shot : NO_WORLD_ICON, x, y, size, size, 0.0F, 0.0F, 1, 1, 1, 1);
    }

    /** The save's own {@code icon.png}, reloaded when the game takes a new one. */
    private static ResourceLocation worldShot(String levelId) {
        if (levelId == null || levelId.isBlank()) return null;
        try {
            Path file = Minecraft.getInstance().getLevelSource().getBaseDir()
                    .resolve(levelId).resolve("icon.png");
            if (!Files.isRegularFile(file)) return null;
            return IconCache.getFile("save/" + levelId + "/" + Files.getLastModifiedTime(file).toMillis(), file);
        } catch (Exception e) {
            return null;
        }
    }

    public static Item item(String id) {
        ResourceLocation location = ResourceLocation.tryParse(id);
        if (location == null) return null;
        Item item = BuiltInRegistries.ITEM.get(location);
        return item == Items.AIR ? null : item;
    }

    public static Face face(String id) {
        for (Face f : FACES) if (f.id().equals(id)) return f;
        return null;
    }

    public static void drawItem(GuiGraphics g, ItemStack stack, int x, int y, int size) {
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        float scale = size / 16.0F;
        g.pose().scale(scale, scale, 1.0F);
        g.renderItem(stack, 0, 0);
        g.pose().popPose();
    }

    /**
     * The face and its parts, as large as fits and centred. The parts can reach past the face (ears
     * above a wolf, a witch's hat), so what is fitted is the box around all of them.
     */
    public static void drawFace(GuiGraphics g, Face f, int x, int y, int size) {
        float minX = 0, minY = 0, maxX = f.w(), maxY = f.h();
        for (Part p : f.parts()) {
            minX = Math.min(minX, p.x());
            minY = Math.min(minY, p.y());
            maxX = Math.max(maxX, p.x() + p.w());
            maxY = Math.max(maxY, p.y() + p.h());
        }
        float scale = size / Math.max(maxX - minX, maxY - minY);
        g.pose().pushPose();
        g.pose().translate(x + (size - (maxX - minX) * scale) / 2F - minX * scale,
                y + (size - (maxY - minY) * scale) / 2F - minY * scale, 0);
        g.pose().scale(scale, scale, 1);
        // Parts are mostly transparent around their edges.
        RenderSystem.enableBlend();
        g.blit(vanilla(f.location()), 0, 0, f.w(), f.h(), f.u(), f.v(), f.w(), f.h(), f.texW(), f.texH());
        for (Part p : f.parts()) part(g, f, p);
        RenderSystem.disableBlend();
        g.pose().popPose();
    }

    private static void part(GuiGraphics g, Face f, Part p) {
        g.pose().pushPose();
        g.pose().translate(p.x(), p.y(), 0);
        ResourceLocation texture = p.texture() == null ? f.location()
                : ResourceLocation.fromNamespaceAndPath("minecraft", p.texture());
        g.blit(vanilla(texture), 0, 0, p.w(), p.h(), p.u(), p.v(), p.w(), p.h(), f.texW(), f.texH());
        g.pose().popPose();
    }

    /** Game texture -> the same texture as Minecraft ships it, loaded under our own name. */
    private static final java.util.Map<ResourceLocation, ResourceLocation> VANILLA = new java.util.HashMap<>();

    /**
     * The texture as Minecraft itself ships it, ignoring resource packs.
     *
     * <p>Every face is a rectangle cut out of an entity texture at fixed coordinates. A resource
     * pack that redraws mobs - Fresh Animations, with its own texture layouts - moves what sits
     * at those coordinates, and the faces came out as scraps of something else. A face is an icon,
     * not a preview of the player's textures, so it is cut from the game's own copy, read once
     * from the built-in pack and kept as a texture of ours. Falls back to the live texture if the
     * built-in one cannot be read.
     */
    private static ResourceLocation vanilla(ResourceLocation texture) {
        return VANILLA.computeIfAbsent(texture, t -> {
            Minecraft mc = Minecraft.getInstance();
            var supplier = mc.getVanillaPackResources()
                    .getResource(net.minecraft.server.packs.PackType.CLIENT_RESOURCES, t);
            if (supplier == null) return t;
            try (java.io.InputStream in = supplier.get()) {
                com.mojang.blaze3d.platform.NativeImage image = com.mojang.blaze3d.platform.NativeImage.read(in);
                ResourceLocation own = ResourceLocation.fromNamespaceAndPath("worldpack",
                        "face/" + t.getNamespace() + "/" + t.getPath());
                mc.getTextureManager().register(own, new net.minecraft.client.renderer.texture.DynamicTexture(image));
                return own;
            } catch (java.io.IOException | RuntimeException e) {
                return t;
            }
        });
    }

    /** Whether the icon is one this class draws without a file. */
    public static boolean isBuiltIn(String icon) {
        return IconStore.isBuiltIn(icon);
    }
}
