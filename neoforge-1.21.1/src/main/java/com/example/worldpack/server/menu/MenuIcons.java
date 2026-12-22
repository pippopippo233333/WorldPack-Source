package com.example.worldpack.server.menu;

import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.ItemLike;

import java.util.ArrayList;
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
 * <p>This is the NeoForge 1.21.1 version.
 */
public final class MenuIcons {

    private MenuIcons() {
    }

    public static ItemStack icon(ItemLike item, Component name, List<Component> lore) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, plain(name));
        if (!lore.isEmpty()) {
            List<Component> lines = new ArrayList<>(lore.size());
            for (Component line : lore) lines.add(plain(line));
            stack.set(DataComponents.LORE, new ItemLore(lines));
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
