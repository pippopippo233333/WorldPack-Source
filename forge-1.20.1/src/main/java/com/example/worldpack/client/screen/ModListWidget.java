package com.example.worldpack.client.screen;

import com.example.worldpack.core.Issue;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.ModEntry;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.client.ModLogoCache;
import net.minecraft.ChatFormatting;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * One row per jar in the mods folder, with a tick showing whether the profile wants it.
 *
 * <p>The unit is the <b>jar</b>, not the mod id, because a single jar can declare several mods and
 * there is no way to load half of one. A jar providing more than one mod says so in its label.
 *
 * <p>A row that a profile cannot switch off — Forge, this mod, anything in the protected list, or a
 * jar with no {@code mods.toml} such as a library — is drawn locked and ignores clicks, rather than
 * letting a player build a profile that would brick the instance.
 */
public class ModListWidget extends ObjectSelectionList<ModListWidget.Entry> {

    private final ProfileEditScreen screen;

    public ModListWidget(ProfileEditScreen screen, Minecraft mc, int width, int height,
                         int top, int bottom, int itemHeight) {
        super(mc, width, height, top, bottom, itemHeight);
        this.screen = screen;
    }

    public void setJars(List<ModJar> jars) {
        double scroll = getScrollAmount();
        clearEntries();
        for (ModJar jar : jars) addEntry(new Entry(jar));
        setScrollAmount(scroll);
    }

    @Override
    public int getRowWidth() {
        return super.getRowWidth() + 90;
    }

    @Override
    protected int getScrollbarPosition() {
        return super.getScrollbarPosition() + 40;
    }

    public class Entry extends ObjectSelectionList.Entry<Entry> {

        private final ModJar jar;
        private final boolean locked;

        Entry(ModJar jar) {
            this.jar = jar;
            this.locked = LoadoutApplier.isProtected(jar);
        }

        @Override
        public void render(GuiGraphics g, int index, int top, int left, int rowWidth, int rowHeight,
                           int mouseX, int mouseY, boolean hovered, float partial) {
            boolean on = ModListWidget.this.screen.isEnabled(this.jar);
            List<Issue> issues = ModListWidget.this.screen.issuesFor(this.jar);
            // Asked for but beaten by another copy of the same mod. Its own state, because "on"
            // and "will actually load" are different questions and showing a plain tick for both
            // is how two versions of Embeddium came to look like they were both running.
            boolean shadowed = on && !this.locked
                    && !ModListWidget.this.screen.willLoad(this.jar);

            ChatFormatting tickColour = this.locked ? ChatFormatting.DARK_GRAY
                    : shadowed ? ChatFormatting.GOLD
                    : on ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY;
            String tick = this.locked ? "[#]" : shadowed ? "[~]" : on ? "[x]" : "[ ]";
            g.drawString(ModListWidget.this.minecraft.font,
                    Component.literal(tick).withStyle(tickColour), left, top + 4, 0xFFFFFF, false);

            // The worst issue on this jar recolours its name, so a problem is visible without
            // reading the summary line at the bottom of the screen.
            ChatFormatting nameColour = on ? ChatFormatting.WHITE : ChatFormatting.GRAY;
            for (Issue issue : issues) {
                if (issue.severity() == Issue.Severity.BLOCKING) {
                    nameColour = ChatFormatting.RED;
                    break;
                }
                if (issue.severity() == Issue.Severity.WARNING) nameColour = ChatFormatting.GOLD;
            }

            // The mod's own logo, when it ships one. Text shifts right only when there is an image,
            // so mods without one are not left with an empty column.
            int textLeft = left + 24;
            ResourceLocation logo = ModLogoCache.get(this.jar);
            if (logo != null) {
                g.blit(logo, left + 24, top + 1, 20, 20, 0.0F, 0.0F, 1, 1, 1, 1);
                textLeft = left + 48;
            }

            g.drawString(ModListWidget.this.minecraft.font,
                    Component.literal(this.jar.label()).withStyle(nameColour), textLeft, top + 1, 0xFFFFFF, false);

            g.drawString(ModListWidget.this.minecraft.font,
                    Component.literal(details()).withStyle(ChatFormatting.DARK_GRAY),
                    textLeft, top + 11, 0xFFFFFF, false);
        }

        /**
         * Mod id and version, plus why the row cannot be clicked when it cannot.
         *
         * <p>A locked row that says nothing reads as a bug — Kotlin For Forge ships no
         * {@code mods.toml} because it is a language provider, so it is always on, and silently
         * swallowing the click looks exactly like a broken button.
         */
        private String details() {
            if (!this.jar.readable()) {
                return this.jar.fileName() + "  " + tr("worldpack.mod.unreadable");
            }
            if (this.jar.mods().isEmpty()) {
                return this.jar.fileName() + "  " + tr(com.example.worldpack.core.ModFolderScanner.fabricOnly(this.jar)
                        ? "worldpack.mod.fabric" : "worldpack.mod.library");
            }
            ModEntry first = this.jar.mods().get(0);
            String s = first.modId() + " " + first.version();
            if (this.locked) s = s + "  " + tr("worldpack.mod.always_on");
            else if (!this.jar.enabled()) s = s + "  " + tr("worldpack.mod.parked");

            // Only said where it can be acted on. A version note on a mod installed once is noise.
            if (ModListWidget.this.screen.isAmbiguous(this.jar)) {
                if (ModListWidget.this.screen.isPinned(this.jar)) {
                    s = s + "  " + tr("worldpack.mod.pinned");
                } else if (ModListWidget.this.screen.willLoad(this.jar)) {
                    s = s + "  " + tr("worldpack.mod.newest");
                } else if (ModListWidget.this.screen.isEnabled(this.jar)) {
                    s = s + "  " + tr("worldpack.mod.shadowed");
                }
            }
            return s;
        }

        private static String tr(String key) {
            return Component.translatable(key).getString();
        }

        /**
         * Left-click toggles the mod; right-click chooses <em>this version</em> of it.
         *
         * <p>Right-click rather than another widget on the row: the choice only exists for a mod
         * that is installed twice, which is rare, and a button that is meaningless on almost every
         * row is worse than a gesture the row itself advertises when it applies.
         */
        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            ModListWidget.this.setSelected(this);
            if (button == 1) {
                ModListWidget.this.screen.pin(this.jar);
                if (ModListWidget.this.screen.isAmbiguous(this.jar)) {
                    ModListWidget.this.minecraft.getSoundManager().play(
                            net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                                    net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
                }
                return true;
            }
            ModListWidget.this.screen.toggle(this.jar);
            if (!this.locked) {
                ModListWidget.this.minecraft.getSoundManager().play(
                        net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                                net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
            }
            return true;
        }

        @Override
        public Component getNarration() {
            return Component.translatable("narrator.select", this.jar.label());
        }
    }
}
