package com.example.worldpack.client;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;

/**
 * An item drawn the way an inventory draws it, as a picture.
 *
 * <p>For the icon library. Copying an item's texture file is right only for flat items: a 3D model
 * (Create's wrench) has a texture that is a sheet of the model's faces, and the first square of that
 * sheet is what the pack ended up showing. Drawing the item into an off-screen target and reading
 * the pixels back gives exactly what the picker showed, model or not.
 *
 * <p>Per tree: the model-view stack is a {@code Matrix4fStack} on 1.21.1 and a {@code PoseStack} on
 * 1.20.1. Render thread only.
 */
public final class ItemSnapshot {

    private ItemSnapshot() {
    }

    /** The item at {@code size} pixels square, transparent around it; the caller closes it. */
    public static NativeImage render(ItemStack stack, int size) {
        return render(size, g -> g.renderItem(stack, 0, 0));
    }

    /** Whatever {@code paint} draws into one 16-unit slot, at {@code size} pixels square. */
    public static NativeImage render(int size, java.util.function.Consumer<GuiGraphics> paint) {
        RenderSystem.assertOnRenderThread();
        Minecraft mc = Minecraft.getInstance();
        TextureTarget target = new TextureTarget(size, size, true, Minecraft.ON_OSX);
        PoseStack modelView = RenderSystem.getModelViewStack();
        RenderSystem.backupProjectionMatrix();
        modelView.pushPose();
        try {
            target.setClearColor(0, 0, 0, 0);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);
            // The GUI's own projection, sized to one 16-unit item slot.
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, 16, 16, 0, 1000, 21000),
                    VertexSorting.ORTHOGRAPHIC_Z);
            modelView.setIdentity();
            modelView.translate(0, 0, -11000);
            RenderSystem.applyModelViewMatrix();
            Lighting.setupFor3DItems();

            GuiGraphics g = new GuiGraphics(mc, mc.renderBuffers().bufferSource());
            paint.accept(g);
            g.flush();

            NativeImage image = new NativeImage(size, size, false);
            RenderSystem.bindTexture(target.getColorTextureId());
            image.downloadTexture(0, false);
            image.flipY();
            return image;
        } finally {
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.restoreProjectionMatrix();
            target.destroyBuffers();
            mc.getMainRenderTarget().bindWrite(true);
        }
    }
}
