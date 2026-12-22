package com.example.worldpack.server.menu;

import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;

import java.util.List;

/**
 * Builds the labelled items a menu is made of.
 *
 * <p><b>The only part of the menu that differs between the two trees</b>, which is why it is a
 * class of its own rather than a few lines inside the pages. 1.20.1 stores a custom name and lore
 * as NBT under a {@code display} tag, with each lore line a JSON-serialised component; 1.21.1
 * replaced that with data components ({@code CUSTOM_NAME}, {@code LORE}). Same result, no shared
 * spelling at all. Keeping it here means every page above is byte-identical in both trees, which is
 * the property that makes a cross-tree diff worth running.
 *
 * <p>This is the Forge 1.20.1 version.
 */
public final class MenuIcons {

    private MenuIcons() {
    }

    public static ItemStack icon(ItemLike item, Component name, List<Component> lore) {
        ItemStack stack = new ItemStack(item);
        stack.setHoverName(plain(name));
        if (!lore.isEmpty()) {
            // Lore lines are JSON in 1.20.1, one string per line, and there is no helper for it.
            // Component.Serializer.toJson is the same writer the game uses for the name above, so
            // formatting survives the trip identically in both places.
            ListTag lines = new ListTag();
            for (Component line : lore) {
                lines.add(StringTag.valueOf(Component.Serializer.toJson(plain(line))));
            }
            stack.getOrCreateTagElement(ItemStack.TAG_DISPLAY).put(ItemStack.TAG_LORE, lines);
        }
        return stack;
    }

    public static ItemStack icon(ItemLike item, Component name) {
        return icon(item, name, List.of());
    }

    /**
     * Turns off the italics Minecraft adds to any renamed item.
     *
     * <p>Cosmetic, but the whole menu is renamed items, so without this every line of every label
     * is italic and the thing reads as a pile of loot rather than as a screen. Italic is left
     * <em>explicitly</em> off rather than unset, because unset inherits, and what it inherits here
     * is the italic.
     */
    private static Component plain(Component text) {
        return text.copy().withStyle(style -> style.withItalic(false));
    }
}
