package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.ModrinthBrowse;
import com.example.worldpack.core.PackTransfer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.List;

/**
 * Modrinth modpacks, installed as packs instead of as instances.
 *
 * <h2>What makes this different from every launcher</h2>
 *
 * <p>A launcher installs a modpack by building a new instance around it: another copy of every
 * library, another set of options, another thing to update. This installs it into the instance
 * already open - the jars join the one {@code mods/} folder, and a pack is written naming exactly
 * the ones the modpack asked for. Switching into the modpack is then a restart, switching back out
 * is another, and the mods it has in common with everything else are shared rather than duplicated.
 *
 * <p>The consequence worth knowing is that the modpack's mods are <b>on disk but switched off</b>
 * until the pack is switched to. That is the same thing that happens with every other install here
 * and it is what makes holding a dozen modpacks in one instance possible at all.
 *
 * <h2>Nothing happens without a press</h2>
 *
 * <p>Searching, listing builds and downloading each happen when a button is clicked and never
 * otherwise - no lookups on open, none in the background, none while a world is running. The work
 * runs off the render thread and the answer is dropped if it arrives after the question changed.
 */
public class ModpackBrowseScreen extends Screen {

    private final Screen parent;
    private final Path gameDir;
    private final String loader;
    private final String mcVersion;

    private EditBox searchBox;
    private ProjectGrid list;
    private Button installButton;
    /** The result whose page is open, and where the list was, restored on the way back. */
    private ModrinthBrowse.Project opened;
    private double openedScroll;
    private Button versionsButton;

    private String query = "";
    private ModrinthBrowse.Results results;
    private ModrinthBrowse.Project versionsOf;
    private List<ModrinthBrowse.Release> versions;

    private Component status = Component.empty();
    private boolean busy;

    /** Drops the answer to a question that has since been replaced. See ModBrowseScreen. */
    private int asked;

    /** How a search is ordered, and the category it is limited to; set by the home page's rows. */
    private ModrinthBrowse.Sort sort = ModrinthBrowse.Sort.RELEVANCE;
    private String category = "";
    /** The rows were shown, so backing out of a project's builds returns to them. */
    private boolean browsingRows;
    /** The results on screen are a row's, opened from its title: Back returns to the rows. */
    private boolean fromRow;
    /** A project whose builds to list as soon as the screen opens, from the home page. */
    private ModrinthBrowse.Project versionsFirst;

    public ModpackBrowseScreen(Screen parent) {
        super(Component.translatable("worldpack.modpacks.title"));
        this.parent = parent;
        this.gameDir = WorldPackMod.gameDir();
        this.loader = PackTransfer.Platform.current().loader();
        this.mcVersion = PackTransfer.Platform.current().minecraft();
    }

    /** A search, or a home page row in full: text, order and category. */
    public ModpackBrowseScreen(Screen parent, String query, ModrinthBrowse.Sort sort,
                               String category) {
        this(parent);
        this.query = query == null ? "" : query;
        this.sort = sort == null ? ModrinthBrowse.Sort.RELEVANCE : sort;
        this.category = category == null ? "" : category;
    }

    /** One project's builds, for "Choose a version" on a page opened from the home page. */
    public static ModpackBrowseScreen versionsOf(Screen parent, ModrinthBrowse.Project project) {
        ModpackBrowseScreen screen = new ModpackBrowseScreen(parent);
        screen.versionsFirst = project;
        return screen;
    }

    @Override
    protected void init() {
        this.searchBox = new EditBox(this.font, this.width / 2 - 154, 26, 236, 20, this.searchBox,
                Component.translatable("worldpack.modpacks.search"));
        this.searchBox.setValue(this.query);
        this.searchBox.setResponder(v -> this.query = v);
        addWidget(this.searchBox);

        addRenderableWidget(Button.builder(Component.translatable("worldpack.modpacks.go"),
                        b -> search(0))
                .bounds(this.width / 2 + 86, 26, 68, 20).build());

        if (this.list == null) {
            this.list = new ProjectGrid(null, this::openProject, this::openRow, this::install,
                    this::updateButtons);
        }
        this.list.setBounds(8, 52, this.width - 8, this.height - 76);


        this.versionsButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.modpacks.versions"), b -> showVersions())
                .bounds(this.width / 2 - 154, this.height - 44, 150, 20).build());
        this.installButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.modpacks.install"), b -> install())
                .bounds(this.width / 2 + 4, this.height - 44, 150, 20).build());

        // Modrinth is what this screen can fetch by itself. CurseForge cannot be fetched at all
        // without a key, so it gets the other half of the row and a different mechanism.
        addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.elsewhere.button"),
                        b -> this.minecraft.setScreen(
                                new GetElsewhereScreen(this, this.query,
                                        GetElsewhereScreen.Target.MODPACK)))
                .bounds(this.width / 2 - 154, this.height - 22, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.back"), b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 22, 150, 20).build());

        if (this.versionsOf != null && this.versions != null) this.list.setVersions(this.versions);
        else if (this.results != null) {
            this.list.setProjects(this.results.projects());
            // Back from a project's page: the same result selected, the list where it was, so the
            // page's buttons - which act on the selection - find what they were pressed for.
            if (this.opened != null) {
                this.list.select(this.opened);
                this.list.setScrollAmount(this.openedScroll);
            }
        }
        else if (this.versionsFirst != null && !this.busy) {
            ModrinthBrowse.Project project = this.versionsFirst;
            this.versionsFirst = null;
            listVersions(project);
        }
        else if (!this.busy) {
            search(0);
            if (this.opened != null && this.list.showingRows()) {
                this.list.select(this.opened);
                this.list.setScrollAmount(this.openedScroll);
            }
        }
        this.opened = null;

        updateButtons();
    }

    // ------------------------------------------------------------------ asking

    private void search(int page) {
        if (this.busy || page < 0) return;
        if (page == 0 && browsing()) {
            showRows();
            return;
        }
        this.busy = true;
        this.status = Component.translatable("worldpack.modpacks.searching")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        String text = this.query;
        int ticket = ++this.asked;
        run("worldpack-modpack-search", () -> {
            ModrinthBrowse.Results found = ModrinthBrowse.search(new ModrinthBrowse.Query(
                            text, this.loader, this.mcVersion, this.category, false,
                            text.isBlank() ? this.sort : ModrinthBrowse.Sort.RELEVANCE, page),
                    ModrinthBrowse.MODPACK);
            onMain(ticket, () -> {
                this.busy = false;
                this.versionsOf = null;
                this.versions = null;
                if (found == null) {
                    this.status = Component.translatable("worldpack.modpacks.unreachable")
                            .withStyle(ChatFormatting.RED);
                } else if (page > 0 && this.results != null) {
                    // The next batch of the same search: added on, the list keeps its place.
                    List<ModrinthBrowse.Project> all = new java.util.ArrayList<>(this.results.projects());
                    all.addAll(found.projects());
                    this.results = new ModrinthBrowse.Results(all, found.page(), found.total());
                    this.list.addProjects(found.projects());
                    this.status = Component.empty();
                } else {
                    this.results = found;
                    this.list.setProjects(found.projects());
                    this.status = found.projects().isEmpty()
                            ? Component.translatable("worldpack.modpacks.no_results")
                                    .withStyle(ChatFormatting.YELLOW)
                            : Component.empty();
                }
                updateButtons();
            });
        });
    }

    /** Nothing typed, no category, no order chosen: the rows, not a search. */
    private boolean browsing() {
        return this.query.isBlank() && this.category.isEmpty()
                && this.sort == ModrinthBrowse.Sort.RELEVANCE;
    }

    /** The rows shown before anything is searched for: as the mod search, with modpack categories. */
    private List<ProjectGrid.Row> rows() {
        List<ProjectGrid.Row> rows = new java.util.ArrayList<>();
        rows.add(new ProjectGrid.Row("popular", Component.translatable("worldpack.browse.row_popular"),
                ModrinthBrowse.Sort.DOWNLOADS, ""));
        rows.add(new ProjectGrid.Row("updated", Component.translatable("worldpack.browse.row_updated"),
                ModrinthBrowse.Sort.UPDATED, ""));
        rows.add(new ProjectGrid.Row("newest", Component.translatable("worldpack.browse.row_newest"),
                ModrinthBrowse.Sort.NEWEST, ""));
        for (String category : com.example.worldpack.core.ModrinthHome.CATEGORIES) {
            rows.add(new ProjectGrid.Row("c:" + category,
                    Component.literal(com.example.worldpack.core.Recommender.title(category)),
                    ModrinthBrowse.Sort.DOWNLOADS, category));
        }
        return rows;
    }

    private void showRows() {
        this.browsingRows = true;
        this.results = null;
        this.status = Component.empty();
        this.list.showRows(rows(), (r, page) -> ModrinthBrowse.search(new ModrinthBrowse.Query("",
                this.loader, this.mcVersion, r.category(), false, r.sort(), page), ModrinthBrowse.MODPACK));
        updateButtons();
    }

    /** A row's title: the whole of that row, as a search with its category and order set. */
    private void openRow(ProjectGrid.Row row) {
        this.category = row.category();
        this.sort = row.sort();
        this.fromRow = true;
        search(0);
    }

    /** A result was clicked: its page, whose buttons are this screen's own two. */
    private void openProject(ModrinthBrowse.Project project) {
        this.opened = project;
        this.openedScroll = this.list.getScrollAmount();
        this.minecraft.setScreen(ProjectDetailsScreen.forProject(this, project, true,
                "Install newest build", this::install, this::showVersions));
    }

    private void showVersions() {
        ProjectGrid.Entry selected = this.list.getSelected();
        if (this.busy || selected == null || selected.project() == null) return;
        listVersions(selected.project());
    }

    private void listVersions(ModrinthBrowse.Project project) {
        if (this.busy) return;
        this.busy = true;
        this.status = Component.translatable("worldpack.modpacks.asking")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-modpack-versions", () -> {
            List<ModrinthBrowse.Release> all =
                    ModrinthBrowse.versions(project.slug(), this.loader, this.mcVersion);
            onMain(ticket, () -> {
                this.busy = false;
                if (all.isEmpty()) {
                    this.status = Component.translatable("worldpack.modpacks.no_versions")
                            .withStyle(ChatFormatting.YELLOW);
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

    // ------------------------------------------------------------------ doing it

    private void install() {
        ProjectGrid.Entry selected = this.list.getSelected();
        if (this.busy || selected == null) return;

        ModrinthBrowse.Project project =
                selected.project() != null ? selected.project() : this.versionsOf;
        if (project == null) return;
        ModrinthBrowse.Release chosen = selected.release();

        this.busy = true;
        this.status = Component.translatable("worldpack.modpacks.working", project.title())
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-modpack-install", () -> finish(ticket, ModpackInstaller.install(
                this.gameDir, this.loader, this.mcVersion, project, chosen,
                line -> this.minecraft.execute(() -> {
                    // Only while this install is still the newest thing asked, so browsing during
                    // a long install is not overwritten by its counter.
                    if (this.busy && ticket == this.asked) this.status = line;
                })).message()));
    }

    private void finish(int ticket, Component message) {
        // Not through onMain: an install outlives any browsing done while it ran, and dropping
        // its end because the ticket moved on left busy set and every button dead for good.
        this.minecraft.execute(() -> {
            this.busy = false;
            if (ticket == this.asked) this.status = message;
            if (this.parent instanceof PackListScreen packs) packs.refreshFromDisk();
            updateButtons();
        });
    }

    // ------------------------------------------------------------------ plumbing

    private void run(String name, Runnable work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.warn("{} failed: {}", name, e.toString());
                this.minecraft.execute(() -> {
                    this.busy = false;
                    this.status = Component.translatable("worldpack.modpacks.failed")
                            .withStyle(ChatFormatting.RED);
                    updateButtons();
                });
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
    }

    private void onMain(int ticket, Runnable work) {
        this.minecraft.execute(() -> {
            if (ticket != this.asked) return;
            work.run();
        });
    }

    private void updateButtons() {
        boolean listing = this.versionsOf != null;

        ProjectGrid.Entry selected = this.list == null ? null : this.list.getSelected();
        this.installButton.active = !this.busy && selected != null;
        this.versionsButton.active = !this.busy && !listing && selected != null
                && selected.project() != null;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        // Enter searches, which is what a search box in any other program does.
        if ((key == 257 || key == 335) && this.searchBox.isFocused()) {
            search(0);
            return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override
    public void onClose() {
        if (this.versionsOf != null) {
            this.versionsOf = null;
            this.versions = null;
            if (this.results == null) {
                if (this.browsingRows) {
                    showRows();
                    return;
                }
                // Opened straight onto one project's builds, from the home page: back is back.
                this.minecraft.setScreen(this.parent);
                return;
            }
            this.list.setProjects(this.results.projects());
            this.status = Component.empty();
            updateButtons();
            return;
        }
        if (this.fromRow && !this.list.showingRows()) {
            this.fromRow = false;
            this.category = "";
            this.sort = ModrinthBrowse.Sort.RELEVANCE;
            this.query = "";
            this.searchBox.setValue("");
            showRows();
            return;
        }
        this.minecraft.setScreen(this.parent);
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
                        : Component.translatable("worldpack.modpacks.versions_of",
                                this.versionsOf.title()),
                this.width / 2, 10, 0xFFFFFF);

        // No pages: the next batch is fetched when the end of the list comes into view.
        if (this.results != null && !this.busy && this.versionsOf == null
                && this.results.hasNext() && this.list.nearEnd()) {
            search(this.results.page() + 1);
        }
        if (this.results != null && !this.busy && this.versionsOf == null
                && this.status.getString().isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable("worldpack.browse.showing",
                                    this.results.projects().size(), this.results.total())
                            .withStyle(ChatFormatting.DARK_GRAY),
                    this.width / 2, this.height - 62, 0xFFFFFF);
        }
        g.drawCenteredString(this.font, this.status, this.width / 2, this.height - 62, 0xFFFFFF);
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

}
