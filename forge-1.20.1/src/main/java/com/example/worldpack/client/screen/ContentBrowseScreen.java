package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.PackContent;
import com.example.worldpack.core.PackTransfer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Resource packs and shader packs from Modrinth, from the pack list.
 *
 * <p>The same rows-then-grid browser as the mod search ({@link ProjectGrid}), and the same rules: a
 * request only when somebody asks for one, a ticket that drops stale answers, the project page on a
 * click. What differs is what an install is. Neither kind is a mod, so there is no dependency chain,
 * no pack to add it to and no restart: one hash-checked zip goes into {@code resourcepacks/} or
 * {@code shaderpacks/}, and the game can use it straight away. A resource pack is offered to be
 * turned on there and then; a shader pack opens the shader mod's own screen to be picked, because
 * only that mod knows how to switch one.
 */
public class ContentBrowseScreen extends Screen {

    /** Iris's public API, present with Iris on NeoForge and with Oculus on Forge. */
    private static final String IRIS_API = "net.irisshaders.iris.api.v0.IrisApi";

    private final Screen parent;
    private final Path gameDir;
    private final String mcVersion;
    private PackContent.Kind kind;

    private EditBox searchBox;
    private ProjectGrid list;
    private Button kindButton;
    private Button categoryButton;
    private Button sortButton;
    private Button versionsButton;
    private Button installButton;
    private Button shaderButton;
    private ModrinthBrowse.Project opened;
    private double openedScroll;

    private ModrinthBrowse.Query query;
    private ModrinthBrowse.Results results;
    private List<ModrinthBrowse.Release> versions;
    private ModrinthBrowse.Project versionsOf;

    private Component status = Component.empty();
    private boolean busy;
    private int asked;
    private int category;
    private ModrinthBrowse.Sort sort = ModrinthBrowse.Sort.RELEVANCE;
    private boolean fromRow;

    public ContentBrowseScreen(Screen parent, PackContent.Kind kind) {
        super(Component.translatable("worldpack.content.title"));
        this.parent = parent;
        this.kind = kind;
        this.gameDir = WorldPackMod.gameDir();
        this.mcVersion = PackTransfer.Platform.current().minecraft();
    }

    @Override
    protected void init() {
        this.kindButton = addRenderableWidget(Button.builder(kindLabel(), b -> switchKind())
                .bounds(this.width / 2 - 154, 24, 96, 20).build());
        this.searchBox = new EditBox(this.font, this.width / 2 - 54, 24, 144, 20, this.searchBox,
                Component.translatable("worldpack.browse.search"));
        this.searchBox.setValue(this.query == null ? "" : this.query.text());
        addWidget(this.searchBox);
        addRenderableWidget(Button.builder(Component.translatable("worldpack.browse.go"),
                        b -> search(0))
                .bounds(this.width / 2 + 94, 24, 60, 20).build());

        this.categoryButton = addRenderableWidget(Button.builder(categoryLabel(), b -> cycleCategory())
                .bounds(this.width / 2 - 154, 48, 150, 20).build());
        this.sortButton = addRenderableWidget(Button.builder(sortLabel(), b -> cycleSort())
                .bounds(this.width / 2 + 4, 48, 150, 20).build());

        if (this.list == null) {
            // No game folder: the grid's "you have this" mark looks in mods/, which is not where
            // any of this goes.
            this.list = new ProjectGrid(null, this::openProject, this::openRow,
                    this::installSelected, this::updateButtons);
        }
        this.list.setBounds(8, 74, this.width - 8, this.height - 76);

        this.versionsButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.browse.versions"), b -> showVersions())
                .bounds(this.width / 2 - 154, this.height - 52, 150, 20).build());
        this.installButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.content.get"), b -> installSelected())
                .bounds(this.width / 2 + 4, this.height - 52, 150, 20).build());

        // Bottom left: the place to use what was downloaded. Resource packs are vanilla's own
        // screen, reached from Options as always; shader packs are only switchable from the shader
        // mod's screen, so that one is a button here.
        this.shaderButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.content.shader_screen"), b -> openShaderScreen())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        if (this.versionsOf != null && this.versions != null) this.list.setVersions(this.versions);
        else if (this.results != null) {
            this.list.setProjects(this.results.projects());
            if (this.opened != null) {
                this.list.select(this.opened);
                this.list.setScrollAmount(this.openedScroll);
            }
        } else if (!this.busy) {
            search(0);
            if (this.opened != null && this.list.showingRows()) {
                this.list.select(this.opened);
                this.list.setScrollAmount(this.openedScroll);
            }
        }
        this.opened = null;
        updateButtons();
    }

    // -------------------------------------------------------------- asking

    private ModrinthBrowse.Query queryFor(String text, String categoryName, ModrinthBrowse.Sort order, int page) {
        return new ModrinthBrowse.Query(text, this.kind.loader(), this.mcVersion, categoryName, false,
                order, Math.max(0, page));
    }

    private void search(int page) {
        if (this.busy) return;
        if (page == 0 && browsing()) {
            showRows();
            return;
        }
        this.busy = true;
        this.status = Component.translatable("worldpack.browse.asking").withStyle(ChatFormatting.GRAY);
        boolean more = page > 0 && this.query != null && this.results != null;
        this.query = more ? this.query.withPage(page)
                : queryFor(this.searchBox.getValue().trim(), categoryName(), this.sort, page);
        updateButtons();

        ModrinthBrowse.Query wanted = this.query;
        String type = this.kind.projectType();
        int ticket = ++this.asked;
        run("worldpack-content-search", () -> {
            ModrinthBrowse.Results found = ModrinthBrowse.search(wanted, type);
            onMain(ticket, () -> {
                this.busy = false;
                if (found == null) {
                    this.status = Component.translatable("worldpack.browse.offline").withStyle(ChatFormatting.RED);
                } else if (more) {
                    List<ModrinthBrowse.Project> all = new ArrayList<>(this.results.projects());
                    all.addAll(found.projects());
                    this.results = new ModrinthBrowse.Results(all, found.page(), found.total());
                    this.list.addProjects(found.projects());
                    this.status = Component.empty();
                } else {
                    this.results = found;
                    this.list.setProjects(found.projects());
                    this.status = found.projects().isEmpty()
                            ? Component.translatable("worldpack.browse.none").withStyle(ChatFormatting.YELLOW)
                            : Component.empty();
                }
                updateButtons();
            });
        });
    }

    private void showVersions() {
        ProjectGrid.Entry selected = this.list.getSelected();
        if (this.busy || selected == null || selected.project() == null) return;
        ModrinthBrowse.Project project = selected.project();
        this.busy = true;
        this.status = Component.translatable("worldpack.browse.asking").withStyle(ChatFormatting.GRAY);
        updateButtons();

        String loader = this.kind.loader();
        int ticket = ++this.asked;
        run("worldpack-content-versions", () -> {
            List<ModrinthBrowse.Release> all = ModrinthBrowse.versions(project.slug(), loader, this.mcVersion);
            onMain(ticket, () -> {
                this.busy = false;
                if (all.isEmpty()) {
                    this.status = Component.translatable("worldpack.browse.no_versions").withStyle(ChatFormatting.YELLOW);
                } else {
                    this.versionsOf = project;
                    this.versions = all;
                    this.list.setVersions(all);
                    this.status = Component.empty();
                }
                updateButtons();
            });
        });
    }

    private boolean browsing() {
        return this.searchBox.getValue().isBlank() && this.category == 0
                && this.sort == ModrinthBrowse.Sort.RELEVANCE;
    }

    /** Popular, updated and newest, then one row per category, as in the mod search. */
    private List<ProjectGrid.Row> rows() {
        List<ProjectGrid.Row> rows = new ArrayList<>();
        rows.add(new ProjectGrid.Row("popular", Component.translatable("worldpack.browse.row_popular"),
                ModrinthBrowse.Sort.DOWNLOADS, ""));
        rows.add(new ProjectGrid.Row("updated", Component.translatable("worldpack.browse.row_updated"),
                ModrinthBrowse.Sort.UPDATED, ""));
        rows.add(new ProjectGrid.Row("newest", Component.translatable("worldpack.browse.row_newest"),
                ModrinthBrowse.Sort.NEWEST, ""));
        for (String category : this.kind.categories()) {
            rows.add(new ProjectGrid.Row("c:" + category,
                    Component.literal(com.example.worldpack.core.Recommender.title(category)),
                    ModrinthBrowse.Sort.DOWNLOADS, category));
        }
        return rows;
    }

    private void showRows() {
        this.query = null;
        this.results = null;
        this.status = Component.empty();
        String type = this.kind.projectType();
        this.list.showRows(rows(), (r, page) -> ModrinthBrowse.search(queryFor("", r.category(), r.sort(), page), type));
        updateButtons();
    }

    private void openRow(ProjectGrid.Row row) {
        this.category = row.category().isEmpty() ? 0 : this.kind.categories().indexOf(row.category()) + 1;
        this.sort = row.sort();
        this.categoryButton.setMessage(categoryLabel());
        this.sortButton.setMessage(sortLabel());
        this.fromRow = true;
        search(0);
    }

    private void openProject(ModrinthBrowse.Project project) {
        this.opened = project;
        this.openedScroll = this.list.getScrollAmount();
        this.minecraft.setScreen(ProjectDetailsScreen.forProject(this, project, false,
                "Get newest build", this::installSelected, this::showVersions));
    }

    private void backToResults() {
        this.versionsOf = null;
        this.versions = null;
        this.status = Component.empty();
        if (this.results != null) this.list.setProjects(this.results.projects());
        else showRows();
        updateButtons();
    }

    /** Resource packs, then shaders, each opening on its own rows. */
    private void switchKind() {
        if (this.busy) return;
        this.kind = this.kind == PackContent.Kind.RESOURCE_PACK
                ? PackContent.Kind.SHADER : PackContent.Kind.RESOURCE_PACK;
        this.kindButton.setMessage(kindLabel());
        this.category = 0;
        this.sort = ModrinthBrowse.Sort.RELEVANCE;
        this.fromRow = false;
        this.versionsOf = null;
        this.versions = null;
        this.categoryButton.setMessage(categoryLabel());
        this.sortButton.setMessage(sortLabel());
        this.searchBox.setValue("");
        // A new ticket, so rows or results still on their way for the other kind are dropped.
        ++this.asked;
        this.list.setScrollAmount(0);
        showRows();
    }

    // -------------------------------------------------------------- installing

    /** The selected build, or the newest one of the selected project, asked for first. */
    private void installSelected() {
        ProjectGrid.Entry selected = this.list.getSelected();
        if (selected == null || this.busy) return;
        ModrinthBrowse.Project project = selected.project() != null ? selected.project() : this.versionsOf;
        if (project == null) return;
        if (selected.release() != null) {
            confirm(project, selected.release());
            return;
        }
        this.busy = true;
        this.status = Component.translatable("worldpack.browse.asking").withStyle(ChatFormatting.GRAY);
        updateButtons();
        String loader = this.kind.loader();
        int ticket = ++this.asked;
        run("worldpack-content-newest", () -> {
            List<ModrinthBrowse.Release> all = ModrinthBrowse.versions(project.slug(), loader, this.mcVersion);
            // Newest stable first; a project with only betas still offers its newest beta.
            ModrinthBrowse.Release pick = all.stream().filter(ModrinthBrowse.Release::stable).findFirst()
                    .orElse(all.isEmpty() ? null : all.get(0));
            onMain(ticket, () -> {
                this.busy = false;
                updateButtons();
                if (pick == null) {
                    this.status = Component.translatable("worldpack.browse.no_versions").withStyle(ChatFormatting.YELLOW);
                } else {
                    confirm(project, pick);
                }
            });
        });
    }

    private void confirm(ModrinthBrowse.Project project, ModrinthBrowse.Release release) {
        if (PackContent.installed(this.gameDir, this.kind, release)) {
            afterInstall(PackContent.safeName(release));
            return;
        }
        Component body = Component.translatable(this.kind == PackContent.Kind.SHADER
                        ? "worldpack.content.confirm_shader" : "worldpack.content.confirm_pack",
                release.fileName(), Math.max(1, release.size() / (1024 * 1024)));
        Minecraft client = this.minecraft;
        client.setScreen(new ConfirmScreen(yes -> {
            client.setScreen(this);
            if (yes) download(project, release);
        }, Component.translatable("worldpack.content.confirm_title", project.title()), body));
    }

    private void download(ModrinthBrowse.Project project, ModrinthBrowse.Release release) {
        this.busy = true;
        this.status = Component.translatable("worldpack.browse.downloading").withStyle(ChatFormatting.GRAY);
        updateButtons();
        PackContent.Kind into = this.kind;
        int ticket = ++this.asked;
        run("worldpack-content-download", () -> {
            PackContent.Result result = PackContent.install(this.gameDir, into, project.slug(), release);
            onMain(ticket, () -> {
                this.busy = false;
                updateButtons();
                if (!result.ok()) {
                    this.status = Component.literal(result.problem()).withStyle(ChatFormatting.RED);
                    return;
                }
                afterInstall(result.fileName());
            });
        });
    }

    /** A resource pack is offered to be turned on now; a shader pack opens the shader screen. */
    private void afterInstall(String fileName) {
        if (this.kind == PackContent.Kind.SHADER) {
            this.status = Component.translatable(shaderModPresent()
                    ? "worldpack.content.shader_ready" : "worldpack.content.shader_no_mod", fileName)
                    .withStyle(shaderModPresent() ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
            if (shaderModPresent()) openShaderScreen();
            return;
        }
        Minecraft client = this.minecraft;
        client.setScreen(new ConfirmScreen(yes -> {
            client.setScreen(this);
            this.status = yes ? turnOn(fileName)
                    : Component.translatable("worldpack.content.pack_ready", fileName).withStyle(ChatFormatting.GREEN);
        }, Component.translatable("worldpack.content.turn_on_title"),
                Component.translatable("worldpack.content.turn_on_body", fileName)));
    }

    /**
     * Turns a downloaded resource pack on, on top of the ones already on, and reloads.
     *
     * <p>Exactly what the Resource Packs screen does when Done is pressed: the repository is
     * re-read so it sees the new file, the selection changes, and {@code Options.updateResourcePacks}
     * saves it and reloads. A pack made for another version is left off - vanilla asks before
     * turning one of those on, and that question is the player's to answer in vanilla's screen.
     */
    private Component turnOn(String fileName) {
        PackRepository repo = this.minecraft.getResourcePackRepository();
        repo.reload();
        String id = "file/" + fileName;
        Pack pack = repo.getPack(id);
        if (pack == null) {
            return Component.translatable("worldpack.content.pack_missing", fileName).withStyle(ChatFormatting.RED);
        }
        if (!pack.getCompatibility().isCompatible()) {
            return Component.translatable("worldpack.content.pack_other_version", fileName).withStyle(ChatFormatting.YELLOW);
        }
        List<String> ids = new ArrayList<>(repo.getSelectedIds());
        ids.remove(id);
        // Above every pack the player chose, but under any pinned to the top, as vanilla keeps them.
        int at = ids.size();
        while (at > 0) {
            Pack below = repo.getPack(ids.get(at - 1));
            if (below == null || !below.isFixedPosition() || below.getDefaultPosition() != Pack.Position.TOP) break;
            at--;
        }
        ids.add(at, id);
        repo.setSelected(ids);
        this.minecraft.options.updateResourcePacks(repo);
        return Component.translatable("worldpack.content.pack_on", fileName).withStyle(ChatFormatting.GREEN);
    }

    // -------------------------------------------------------------- shaders

    /** Whether Iris or Oculus is loaded, by its public API class rather than by mod id. */
    private static boolean shaderModPresent() {
        try {
            Class.forName(IRIS_API, false, ContentBrowseScreen.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * The shader mod's own settings screen, through its public API, so a downloaded shader pack can
     * be picked there. Reflection, because neither Iris nor Oculus is a dependency of this mod.
     */
    private void openShaderScreen() {
        if (!shaderModPresent()) {
            this.status = Component.translatable("worldpack.content.shader_no_mod_short").withStyle(ChatFormatting.YELLOW);
            return;
        }
        try {
            Class<?> api = Class.forName(IRIS_API, true, ContentBrowseScreen.class.getClassLoader());
            Object instance = api.getMethod("getInstance").invoke(null);
            Object screen = api.getMethod("openMainIrisScreenObj", Object.class).invoke(instance, this);
            if (screen instanceof Screen s) {
                this.minecraft.setScreen(s);
                return;
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            WorldPackMod.LOGGER.info("Could not open the shader mod's screen: {}", e.toString());
        }
        this.status = Component.translatable("worldpack.content.shader_screen_failed").withStyle(ChatFormatting.YELLOW);
    }

    // -------------------------------------------------------------- threading

    private static void run(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
    }

    private void onMain(int ticket, Runnable work) {
        Minecraft client = this.minecraft;
        if (client == null) return;
        client.execute(() -> {
            if (ticket != this.asked) return;
            if (client.screen != this && !(client.screen instanceof ConfirmScreen)) return;
            work.run();
        });
    }

    // -------------------------------------------------------------- filters

    private Component kindLabel() {
        return Component.translatable(this.kind == PackContent.Kind.SHADER
                ? "worldpack.content.kind_shaders" : "worldpack.content.kind_packs");
    }

    private String categoryName() {
        return this.category == 0 ? "" : this.kind.categories().get(this.category - 1);
    }

    private Component categoryLabel() {
        return Component.translatable("worldpack.browse.category", this.category == 0
                ? Component.translatable("worldpack.browse.category.any")
                : Component.literal(com.example.worldpack.core.Recommender.title(categoryName())));
    }

    private Component sortLabel() {
        return Component.translatable("worldpack.browse.sort", this.sort.label());
    }

    private void cycleCategory() {
        this.category = (this.category + 1) % (this.kind.categories().size() + 1);
        this.categoryButton.setMessage(categoryLabel());
        search(0);
    }

    private void cycleSort() {
        ModrinthBrowse.Sort[] all = ModrinthBrowse.Sort.values();
        this.sort = all[(this.sort.ordinal() + 1) % all.length];
        this.sortButton.setMessage(sortLabel());
        search(0);
    }

    private void updateButtons() {
        if (this.installButton == null) return;
        boolean listing = this.versionsOf != null;
        boolean any = this.list != null && this.list.getSelected() != null;
        this.installButton.active = !this.busy && any;
        this.versionsButton.active = !this.busy && !listing && any;
        this.categoryButton.active = !this.busy && !listing;
        this.sortButton.active = !this.busy && !listing;
        this.kindButton.active = !this.busy;
        this.shaderButton.visible = this.kind == PackContent.Kind.SHADER;
    }

    // -------------------------------------------------------------- screen

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        if ((key == 257 || key == 335) && this.searchBox.isFocused()) {
            search(0);
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void tick() {
        this.searchBox.tick();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        drawPage(g, mouseX, mouseY, partial);
        super.render(g, mouseX, mouseY, partial);
    }

    /** Everything but the background and the buttons, shared by both trees' {@code render}. */
    private void drawPage(GuiGraphics g, int mouseX, int mouseY, float partial) {
        this.list.render(g, mouseX, mouseY);
        this.searchBox.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.versionsOf == null ? this.title
                        : Component.translatable("worldpack.browse.versions_of", this.versionsOf.title()),
                this.width / 2, 8, 0xFFFFFF);

        if (this.results != null && !this.busy && this.versionsOf == null
                && this.results.hasNext() && this.list.nearEnd()) {
            search(this.results.page() + 1);
        }
        Component line = this.status;
        if (line.getString().isEmpty() && this.kind == PackContent.Kind.SHADER && !shaderModPresent()) {
            line = Component.translatable("worldpack.content.shader_no_mod_short").withStyle(ChatFormatting.YELLOW);
        }
        g.drawCenteredString(this.font, line, this.width / 2, this.height - 66, 0xFFFFFF);
        updateButtons();
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) return true;
        return this.list.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        return this.list.mouseDragged(mx, my, button) || super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        return this.list.mouseReleased(mx, my, button) || super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        return this.list.mouseScrolled(mouseX, mouseY, 0, delta)
                || super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public void onClose() {
        if (this.versionsOf != null) {
            backToResults();
            return;
        }
        if (this.fromRow && !this.list.showingRows()) {
            this.fromRow = false;
            this.category = 0;
            this.sort = ModrinthBrowse.Sort.RELEVANCE;
            this.categoryButton.setMessage(categoryLabel());
            this.sortButton.setMessage(sortLabel());
            this.searchBox.setValue("");
            showRows();
            return;
        }
        this.minecraft.setScreen(this.parent);
    }
}
