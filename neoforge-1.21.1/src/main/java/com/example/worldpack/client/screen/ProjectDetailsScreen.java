package com.example.worldpack.client.screen;

import com.example.worldpack.client.RemoteIcon;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.server.ui.UiBuilder;
import com.example.worldpack.server.ui.UiModel.Line;
import com.example.worldpack.server.ui.UiModel.Row;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One Modrinth project: a big picture, the full description and the facts a list row has no room
 * for. Opened from a search result in the operator menu and in the singleplayer mod and modpack
 * browsers.
 *
 * <p>Drawing only. Its two action buttons run whatever the screen that opened it would have done -
 * in the operator menu, the row's own left and right click, so the server cannot tell this page was
 * ever shown and the chest menu, which has no such page, behaves exactly as before.
 *
 * <p>The description comes from Modrinth, asked by this client: the same place the picture already
 * came from.
 */
public class ProjectDetailsScreen extends Screen {

    private static final int MARGIN = 12;
    private static final int PICTURE = 96;
    private static final int LINE = 10;
    private static final int PANEL = 0xE0101010;
    private static final int HEADER_BG = 0xFF1E1E1E;

    /** Pages already fetched this session, so going back and forth costs nothing. */
    private static final Map<String, ModrinthBrowse.Details> CACHE = new ConcurrentHashMap<>();

    private final Screen parent;
    private final String slug;
    private final String logo;
    private final List<Component> intro;
    private final ItemStack fallback;
    private final String primaryLabel;
    private final Runnable primary;
    private final String secondaryLabel;
    private final Runnable secondary;

    private volatile ModrinthBrowse.Details details;
    private volatile boolean failed;
    private final List<FormattedCharSequence> body = new ArrayList<>();
    private int scroll;
    private int bodyTop;
    private int bodyBottom;

    /**
     * @param intro     lines shown beside the picture: author, downloads, the short description
     * @param primary   the main action, run after returning to {@code parent}; null for none
     * @param secondary the other action, likewise
     */
    public ProjectDetailsScreen(Screen parent, String title, String slug, String logo,
                                List<Component> intro, ItemStack fallback,
                                String primaryLabel, Runnable primary,
                                String secondaryLabel, Runnable secondary) {
        super(Component.literal(title));
        this.parent = parent;
        this.slug = slug;
        this.logo = logo == null ? "" : logo;
        this.intro = List.copyOf(intro);
        this.fallback = fallback;
        this.primaryLabel = primaryLabel;
        this.primary = primary;
        this.secondaryLabel = secondaryLabel;
        this.secondary = secondary;
        this.details = CACHE.get(slug);
    }

    /** For a row of the operator menu: its gestures, sent as its own clicks would be. */
    static ProjectDetailsScreen forRow(OperatorScreen parent, Row row) {
        List<Component> intro = new ArrayList<>();
        for (Line line : row.lore()) {
            // The click hints are what this page's buttons replace.
            if (line.text().toLowerCase(Locale.ROOT).contains("click")) continue;
            intro.add(Component.literal(line.text()).withStyle(OperatorScreen.style(line.colour())));
        }
        boolean modpack = row.icon() == com.example.worldpack.server.ui.UiModel.Icon.MODPACK;
        return new ProjectDetailsScreen(parent, row.title(), row.details(), row.logo(), intro,
                new ItemStack(com.example.worldpack.server.menu.ChestUi.item(row.icon())),
                modpack ? "Install newest build" : "Get newest build",
                row.primary() ? () -> parent.actOn(row, false) : null,
                "Choose a version",
                row.secondary() ? () -> parent.actOn(row, true) : null);
    }

    /** For a result of a singleplayer browser. */
    public static ProjectDetailsScreen forProject(Screen parent, ModrinthBrowse.Project project,
                                                  boolean modpack, String primaryLabel,
                                                  Runnable primary, Runnable secondary) {
        return forProject(parent, project, modpack, primaryLabel, primary, secondary, "");
    }

    /**
     * The same, with the home page's reason for recommending it - "Shares 58% of mods with
     * Cogwheel Valley (31 h played)" - as the first line, or nothing when {@code why} is blank.
     */
    public static ProjectDetailsScreen forProject(Screen parent, ModrinthBrowse.Project project,
                                                  boolean modpack, String primaryLabel,
                                                  Runnable primary, Runnable secondary,
                                                  String why) {
        List<Component> intro = new ArrayList<>();
        if (why != null && !why.isBlank()) {
            intro.add(Component.literal("Why this? " + why)
                    .withStyle(net.minecraft.ChatFormatting.GREEN));
        }
        intro.add(Component.literal("by " + project.author() + "  -  "
                + UiBuilder.downloads(project.downloads()) + " downloads")
                .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        if (project.description() != null && !project.description().isBlank()) {
            intro.add(Component.literal(project.description())
                    .withStyle(net.minecraft.ChatFormatting.GRAY));
        }
        if (!project.disclosures().isEmpty()) {
            intro.add(Component.literal("Declares: " + String.join(", ", project.disclosures()))
                    .withStyle(net.minecraft.ChatFormatting.GOLD));
        }
        return new ProjectDetailsScreen(parent, project.title(), project.slug(), project.iconUrl(),
                intro, new ItemStack(com.example.worldpack.server.menu.ChestUi.item(modpack
                        ? com.example.worldpack.server.ui.UiModel.Icon.MODPACK
                        : com.example.worldpack.server.ui.UiModel.Icon.MOD_NEW)),
                primaryLabel, primary, "Choose a version", secondary);
    }

    private boolean fetching;

    private void fetch() {
        String slug = this.slug;
        Thread worker = new Thread(() -> {
            ModrinthBrowse.Details found = null;
            try {
                found = ModrinthBrowse.details(slug);
            } catch (RuntimeException e) {
                com.example.worldpack.WorldPackMod.LOGGER.debug("Could not fetch {}: {}", slug,
                        e.toString());
            }
            ModrinthBrowse.Details result = found;
            if (result != null) CACHE.put(slug, result);
            net.minecraft.client.Minecraft.getInstance().execute(() -> {
                this.details = result;
                this.failed = result == null;
                if (this.minecraft != null && this.minecraft.screen == this) rebuild();
            });
        }, "worldpack-project-details");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    protected void init() {
        if (details == null && !fetching) {
            fetching = true;
            fetch();
        }
        rebuild();
    }

    private void rebuild() {
        clearWidgets();
        int buttons = (primary != null ? 1 : 0) + (secondary != null ? 1 : 0) + 1;
        int w = Math.min(150, (this.width - MARGIN * 2 - 4 * (buttons - 1)) / buttons);
        int total = w * buttons + 4 * (buttons - 1);
        int x = (this.width - total) / 2;
        int y = this.height - 26;
        if (primary != null) {
            addRenderableWidget(Button.builder(Component.literal(primaryLabel)
                            .withStyle(net.minecraft.ChatFormatting.GREEN),
                    b -> act(primary)).bounds(x, y, w, 20).build());
            x += w + 4;
        }
        if (secondary != null) {
            addRenderableWidget(Button.builder(Component.literal(secondaryLabel),
                    b -> act(secondary)).bounds(x, y, w, 20).build());
            x += w + 4;
        }
        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                .bounds(x, y, w, 20).build());

        bodyTop = 30 + PICTURE + 8 + infoLines().size() * LINE + 6;
        bodyBottom = this.height - 34;
        body.clear();
        String text = details != null ? details.body()
                : failed ? "Modrinth did not send this project's page." : "Asking Modrinth...";
        int width = this.width - MARGIN * 2 - 8;
        for (String paragraph : text.split("\n", -1)) {
            if (paragraph.isBlank()) {
                body.add(FormattedCharSequence.EMPTY);
                continue;
            }
            body.addAll(this.font.split(Component.literal(paragraph), width));
        }
        clampScroll();
    }

    private void act(Runnable action) {
        this.minecraft.setScreen(parent);
        action.run();
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------ text

    /** The facts under the picture, once Modrinth has answered. */
    private List<String> infoLines() {
        List<String> out = new ArrayList<>();
        ModrinthBrowse.Details d = details;
        if (d == null) return out;
        if (!d.categories().isEmpty()) out.add("Categories: " + String.join(", ", d.categories()));
        if (!d.loaders().isEmpty()) out.add("Loaders: " + String.join(", ", d.loaders()));
        if (!d.gameVersions().isEmpty()) out.add("Minecraft: " + versions(d.gameVersions()));
        List<String> facts = new ArrayList<>();
        if (!d.license().isBlank()) facts.add("License: " + d.license());
        facts.add(UiBuilder.downloads(d.downloads()) + " downloads");
        facts.add(UiBuilder.downloads(d.followers()) + " followers");
        if (d.updated().length() >= 10) facts.add("Updated " + d.updated().substring(0, 10));
        out.add(String.join("   ", facts));
        String sides = sides(d);
        if (!sides.isEmpty()) out.add(sides);
        if (!d.source().isBlank()) out.add("Source: " + d.source());
        return out;
    }

    /** "1.20.1 - 1.21.4 (12)", or the list itself when it is short. */
    private static String versions(List<String> all) {
        if (all.size() <= 4) return String.join(", ", all);
        return all.get(0) + " - " + all.get(all.size() - 1) + " (" + all.size() + " versions)";
    }

    private static String sides(ModrinthBrowse.Details d) {
        if (d.clientSide().isBlank() && d.serverSide().isBlank()) return "";
        return "Client: " + side(d.clientSide()) + "   Server: " + side(d.serverSide());
    }

    private static String side(String value) {
        return switch (value) {
            case "required" -> "required";
            case "optional" -> "optional";
            case "unsupported" -> "not used";
            default -> value.isBlank() ? "?" : value;
        };
    }

    // ----------------------------------------------------------------- scroll

    private int visibleLines() {
        return Math.max(1, (bodyBottom - bodyTop) / LINE);
    }

    private void clampScroll() {
        int max = Math.max(0, body.size() - visibleLines());
        if (scroll > max) scroll = max;
        if (scroll < 0) scroll = 0;
    }

    /** Shared by the per-tree mouseScrolled and the keys. */
    protected boolean scrollBy(int lines) {
        if (body.size() <= visibleLines()) return false;
        scroll += lines;
        clampScroll();
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == 266) return scrollBy(-visibleLines());
        if (key == 267) return scrollBy(visibleLines());
        if (key == 265) return scrollBy(-1);
        if (key == 264) return scrollBy(1);
        return super.keyPressed(key, scan, modifiers);
    }

    // ----------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, PANEL);
        graphics.fill(0, 0, this.width, 24, HEADER_BG);
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawString(this.font, this.title.copy()
                .withStyle(net.minecraft.ChatFormatting.BOLD), MARGIN, 8, 0xFFFFFF55, false);

        int top = 30;
        drawPicture(graphics, MARGIN, top);

        // Beside the picture: the title, large, then what the row already said.
        int x = MARGIN + PICTURE + 10;
        int textWidth = this.width - x - MARGIN;
        graphics.pose().pushPose();
        graphics.pose().translate((float) x, (float) top, 0.0F);
        graphics.pose().scale(2.0F, 2.0F, 1.0F);
        graphics.drawString(this.font, this.font.plainSubstrByWidth(this.title.getString(),
                textWidth / 2), 0, 0, 0xFFFFFFFF, false);
        graphics.pose().popPose();
        int y = top + 22;
        for (Component line : intro) {
            for (FormattedCharSequence part : this.font.split(line, textWidth)) {
                if (y > top + PICTURE - LINE) break;
                graphics.drawString(this.font, part, x, y, 0xFFFFFFFF, false);
                y += LINE;
            }
        }

        // Under it: the facts.
        y = top + PICTURE + 8;
        for (String info : infoLines()) {
            graphics.drawString(this.font, this.font.plainSubstrByWidth(info,
                    this.width - MARGIN * 2), MARGIN, y, 0xFFAAAAAA, false);
            y += LINE;
        }

        // And the description, scrolling.
        graphics.fill(MARGIN - 4, bodyTop - 3, this.width - MARGIN + 4, bodyBottom + 1, 0x60000000);
        graphics.enableScissor(MARGIN - 4, bodyTop - 3, this.width - MARGIN + 4, bodyBottom + 1);
        int lineY = bodyTop;
        for (int i = scroll; i < body.size() && lineY + LINE <= bodyBottom + LINE; i++) {
            graphics.drawString(this.font, body.get(i), MARGIN, lineY, 0xFFDDDDDD, false);
            lineY += LINE;
        }
        graphics.disableScissor();

        if (body.size() > visibleLines()) {
            int trackTop = bodyTop - 3;
            int trackHeight = bodyBottom - trackTop;
            int thumb = Math.max(12, trackHeight * visibleLines() / body.size());
            int max = Math.max(1, body.size() - visibleLines());
            int thumbTop = trackTop + (trackHeight - thumb) * scroll / max;
            int barX = this.width - MARGIN + 1;
            graphics.fill(barX, trackTop, barX + 3, trackTop + trackHeight, 0x40FFFFFF);
            graphics.fill(barX, thumbTop, barX + 3, thumbTop + thumb, 0xC0FFFFFF);
        }
    }

    private void drawPicture(GuiGraphics graphics, int x, int y) {
        ResourceLocation image = logo.startsWith(UiBuilder.MODRINTH_CDN) ? RemoteIcon.get(logo)
                : null;
        if (image != null) {
            graphics.blit(image, x, y, PICTURE, PICTURE, 0.0F, 0.0F, 1, 1, 1, 1);
            return;
        }
        graphics.pose().pushPose();
        graphics.pose().translate((float) x + 16, (float) y + 16, 0.0F);
        graphics.pose().scale(4.0F, 4.0F, 1.0F);
        graphics.renderItem(fallback, 0, 0);
        graphics.pose().popPose();
    }

    /** Per tree: 1.21.1 passes both axes. */
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0 && scrollBy(scrollY > 0 ? -3 : 3)) return true;
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }
}
