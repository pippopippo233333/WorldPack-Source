package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.IconCache;
import com.example.worldpack.client.Icons;
import com.example.worldpack.client.ItemSnapshot;
import com.example.worldpack.core.IconStore;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Picks an icon for a pack or a world, from five places, one tab each:
 * <ul>
 *   <li><b>Your images</b>: {@code config/worldpack/icons/}, filled by dragging a PNG onto the game
 *       window. There is no native file dialog: Minecraft ships none, and the AWT and
 *       TinyFileDialogs routes can deadlock against the render thread or hang while fullscreen.
 *   <li><b>Mob faces</b>: the front of a mob's head ({@link Icons#FACES}).
 *   <li><b>Blocks</b> and <b>Items</b>: anything vanilla, drawn as in an inventory.
 *   <li><b>From your mods</b>: a mod's item. Its texture is <i>copied</i> into your images when
 *       picked, because the mod may be switched off in the next pack and its icon must not vanish
 *       with it. Only items whose texture is where the convention puts it are offered, since that
 *       is the file that gets copied.
 * </ul>
 *
 * <p>Default, rather than "none": a pack with no icon of its own shows the grass block, and a world
 * the screenshot the game keeps of it.
 */
public class IconPickerScreen extends Screen {

    private enum Tab {
        IMAGES("worldpack.icon.tab_images"),
        FACES("worldpack.icon.tab_faces"),
        BLOCKS("worldpack.icon.tab_blocks"),
        ITEMS("worldpack.icon.tab_items"),
        MODS("worldpack.icon.tab_mods");

        final String key;

        Tab(String key) {
            this.key = key;
        }
    }

    /** One choice: what is stored when picked, and what the tooltip and the search read. */
    private record Choice(String icon, Component label, String search, Item modItem) {
    }

    private static final int TILE = 40;
    private static final int ICON = 32;

    private final Screen parent;
    private final String current;
    private final Consumer<String> onPicked;

    private Tab tab;
    private EditBox searchBox;
    private TileBoard<Choice> board;
    private final List<Button> tabButtons = new ArrayList<>();
    private Button useButton;
    private Button deleteButton;
    private Component status = Component.empty();
    /** The mods tab's choices, found once per screen: it walks every item and asks for its texture. */
    private List<Choice> modChoices;

    public IconPickerScreen(Screen parent, Component title, String current, Consumer<String> onPicked) {
        super(title);
        this.parent = parent;
        this.current = current == null ? "" : current;
        this.onPicked = onPicked;
        // Open on the tab the current icon came from, so the current choice is in view.
        this.tab = this.current.startsWith("face:") ? Tab.FACES
                : this.current.startsWith("item:") ? (isBlock(this.current) ? Tab.BLOCKS : Tab.ITEMS)
                : Tab.IMAGES;
    }

    private static boolean isBlock(String icon) {
        Item item = Icons.item(icon.substring("item:".length()));
        return item instanceof BlockItem;
    }

    @Override
    protected void init() {
        if (this.board == null) {
            this.board = new TileBoard<>(TILE, TILE, 4, true, Choice::icon, this::paint,
                    new TileBoard.Listener<>() {
                        @Override
                        public void selected(Choice item) {
                            updateButtons();
                        }

                        @Override
                        public void activated(Choice item) {
                            use();
                        }

                        @Override
                        public Component tooltip(Choice item) {
                            return item.label();
                        }
                    });
        }

        this.tabButtons.clear();
        Tab[] tabs = Tab.values();
        int w = 62;
        int x0 = this.width / 2 - (tabs.length * (w + 2) - 2) / 2;
        for (int i = 0; i < tabs.length; i++) {
            Tab t = tabs[i];
            this.tabButtons.add(addRenderableWidget(Button.builder(Component.translatable(t.key), b -> {
                this.tab = t;
                this.status = Component.empty();
                this.board.select(null);
                this.board.scrollToTop();
                reload();
            }).bounds(x0 + i * (w + 2), 24, w, 20).build()));
        }

        this.searchBox = new EditBox(this.font, this.width / 2 - 100, 48, 200, 18, this.searchBox,
                Component.translatable("worldpack.icon.search"));
        this.searchBox.setResponder(s -> reload());
        addWidget(this.searchBox);

        this.board.setBounds(8, 72, this.width - 8, this.height - 66);

        this.useButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.icon.use"),
                        b -> use())
                .bounds(this.width / 2 - 154, this.height - 52, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.icon.none"), b -> pick(""))
                .bounds(this.width / 2 - 50, this.height - 52, 100, 20).build());
        this.deleteButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.icon.delete"), b -> deleteSelected())
                .bounds(this.width / 2 + 54, this.height - 52, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 - 100, this.height - 28, 200, 20).build());

        reload();
        if (this.board.selected() == null) {
            for (TileBoard.Section<Choice> s : this.board.sections()) {
                for (Choice c : s.items()) if (c.icon().equals(this.current)) this.board.select(c);
            }
        }
        updateButtons();
    }

    // ------------------------------------------------------------------ choices

    private void reload() {
        if (this.board == null || this.searchBox == null) return;
        String q = this.searchBox.getValue().toLowerCase(Locale.ROOT).trim();
        List<Choice> shown = new ArrayList<>();
        for (Choice c : choices(this.tab)) if (q.isEmpty() || c.search().contains(q)) shown.add(c);
        Component empty = this.tab == Tab.IMAGES && q.isEmpty()
                ? Component.translatable("worldpack.icon.hint")
                : Component.translatable("worldpack.tiles.no_match");
        this.board.setSections(List.of(new TileBoard.Section<>(this.tab.name(), Component.empty(), null,
                shown, false, empty)));
        for (int i = 0; i < this.tabButtons.size(); i++) {
            this.tabButtons.get(i).active = Tab.values()[i] != this.tab;
        }
        updateButtons();
    }

    private List<Choice> choices(Tab tab) {
        List<Choice> out = new ArrayList<>();
        switch (tab) {
            case IMAGES -> {
                for (String name : IconStore.list(WorldPackMod.gameDir())) {
                    out.add(new Choice(name, Component.literal(name), name.toLowerCase(Locale.ROOT), null));
                }
            }
            case FACES -> {
                for (Icons.Face f : Icons.FACES) {
                    out.add(new Choice("face:" + f.id(), Component.literal(f.label()),
                            f.label().toLowerCase(Locale.ROOT), null));
                }
            }
            case BLOCKS, ITEMS -> {
                for (Item item : BuiltInRegistries.ITEM) {
                    if (item == Items.AIR) continue;
                    ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                    if (!"minecraft".equals(id.getNamespace())) continue;
                    if ((item instanceof BlockItem) != (tab == Tab.BLOCKS)) continue;
                    out.add(itemChoice("item:" + id, item, id, null));
                }
            }
            case MODS -> {
                if (this.modChoices == null) this.modChoices = findModChoices();
                out.addAll(this.modChoices);
            }
        }
        return out;
    }

    private static Choice itemChoice(String icon, Item item, ResourceLocation id, Item modItem) {
        Component name = item.getDescription();
        return new Choice(icon, name.copy().append(Component.literal("  " + id).withStyle(ChatFormatting.DARK_GRAY)),
                (name.getString() + " " + id).toLowerCase(Locale.ROOT), modItem);
    }

    /**
     * Every mod item. Not only those with a texture file of their own name, as when the texture was
     * what got copied: the item is drawn now, so a model whose textures are named otherwise counts.
     */
    private static List<Choice> findModChoices() {
        List<Choice> out = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (item == Items.AIR) continue;
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
            if ("minecraft".equals(id.getNamespace())) continue;
            out.add(itemChoice("mod:" + id, item, id, item));
        }
        return out;
    }

    // ------------------------------------------------------------------ acting

    private void updateButtons() {
        Choice selected = this.board == null ? null : this.board.selected();
        if (this.useButton != null) this.useButton.active = selected != null;
        if (this.deleteButton != null) {
            this.deleteButton.visible = this.tab == Tab.IMAGES;
            this.deleteButton.active = selected != null;
        }
    }

    private void use() {
        Choice c = this.board.selected();
        if (c == null) return;
        if (c.modItem() == null) {
            pick(c.icon());
            return;
        }
        String copied = snapshot(c.modItem());
        if (copied == null) {
            this.status = Component.translatable("worldpack.icon.copy_failed").withStyle(ChatFormatting.RED);
            return;
        }
        pick(copied);
    }

    private void pick(String icon) {
        this.onPicked.accept(icon);
    }

    /** The size a mod item is saved at: four pixels to each of its sixteen, crisp at any tile size. */
    private static final int SNAPSHOT_PIXELS = 64;

    /**
     * Draws a mod item as an inventory shows it and saves that into the library: its file name, or
     * null. A picture rather than a reference, so it still shows in a pack without that mod. One
     * already saved under the item's name is reused.
     *
     * <p>Drawn, not copied from the item's texture file: for a 3D model (Create's wrench) that file
     * is a sheet of the model's faces, and its first square is not the item. See {@link ItemSnapshot}.
     */
    private static String snapshot(Item item) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        Path gameDir = WorldPackMod.gameDir();
        // "_item" on the name, so a picture copied from the texture by an older build is not reused.
        String base = com.example.worldpack.core.Storage.sanitise(id.getNamespace() + "_" + id.getPath() + "_item");
        Path existing = IconStore.dir(gameDir).resolve(base + ".png");
        if (Files.isRegularFile(existing)) return existing.getFileName().toString();
        try (NativeImage image = ItemSnapshot.render(new ItemStack(item), SNAPSHOT_PIXELS)) {
            if (blank(image)) return null;
            Path target = IconStore.reserve(gameDir, base);
            image.writeToFile(target);
            return target.getFileName().toString();
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not save a picture of {} into the icon library: {}", id, e.toString());
            return null;
        }
    }

    /** Nothing drawn at all: an item with no model, which would save as an empty square. */
    private static boolean blank(NativeImage image) {
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getPixelRGBA(x, y) >>> 24) != 0) return false;
            }
        }
        return true;
    }

    /**
     * Deletes an image from the library. Other packs or worlds may use it; there is no reference
     * counting, so this warns rather than checks: a missing icon shows the default, not a crash.
     */
    private void deleteSelected() {
        Choice c = this.board.selected();
        if (c == null || this.tab != Tab.IMAGES) return;
        String fileName = c.icon();
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) {
                IconStore.delete(WorldPackMod.gameDir(), fileName);
                IconCache.forget(fileName);
                this.board.select(null);
            }
            this.minecraft.setScreen(this);
        }, Component.translatable("worldpack.icon.delete_title"),
                Component.translatable("worldpack.icon.delete_body", fileName),
                Component.translatable("worldpack.icon.delete"), CommonComponents.GUI_CANCEL));
    }

    /** Files dropped on the game window land in the library. This is the "browse your PC" route. */
    @Override
    public void onFilesDrop(List<Path> files) {
        int added = 0;
        for (Path file : files) {
            if (IconStore.importImage(WorldPackMod.gameDir(), file) != null) added++;
        }
        if (added > 0) {
            this.tab = Tab.IMAGES;
            reload();
        }
    }

    // ------------------------------------------------------------------ drawing

    private void paint(GuiGraphics g, Choice c, int x, int y, int w, int h, boolean hovered) {
        int ix = x + (w - ICON) / 2;
        int iy = y + (h - ICON) / 2;
        if (c.modItem() != null) {
            Icons.drawItem(g, new ItemStack(c.modItem()), ix, iy, ICON);
        } else if (!Icons.draw(g, c.icon(), ix, iy, ICON)) {
            g.drawCenteredString(this.font, Component.literal("?").withStyle(ChatFormatting.RED),
                    x + w / 2, y + h / 2 - 4, 0xFFFFFF);
        }
        if (c.icon().equals(this.current)) {
            g.fill(x + 1, y + 1, x + 5, y + 5, 0xFF55FF55);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        drawPage(g, mouseX, mouseY, partial);
    }

    /** Everything but the background and the buttons, shared by both trees' {@code render}. */
    private void drawPage(GuiGraphics g, int mouseX, int mouseY, float partial) {
        this.board.render(g, mouseX, mouseY);
        this.searchBox.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);
        Component foot = !this.status.getString().isEmpty() ? this.status
                : this.tab == Tab.IMAGES ? Component.translatable("worldpack.icon.hint").withStyle(ChatFormatting.GRAY)
                : this.tab == Tab.MODS ? Component.translatable("worldpack.icon.mods_hint").withStyle(ChatFormatting.GRAY)
                : Component.empty();
        g.drawCenteredString(this.font, foot, this.width / 2, this.height - 64, 0xFFFFFF);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        return this.board.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return this.board.mouseDragged(mx, my, button) || super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        return this.board.mouseReleased(mx, my, button) || super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        return this.board.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
                || super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }
}
