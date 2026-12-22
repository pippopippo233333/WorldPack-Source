package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.ModInstall;
import com.example.worldpack.core.ModrinthBrowse;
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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Modrinth, from inside the loadout editor.
 *
 * <h2>Why the client has its own browser instead of borrowing the server's</h2>
 *
 * <p>The chest menu an operator opens is drawn from {@code UiModel} and driven by {@code UiActions},
 * which take a {@code ServerPlayer} and write to the server's game folder. None of that exists here.
 * A player picking mods for their own singleplayer pack has no server, no player entity on one, and
 * no operator status to check - it is their computer and their mods folder. So this is an ordinary
 * screen that calls {@link ModInstall} directly, and the shared part between the two is
 * {@code ModInstall} itself, which is the part where the mistakes live.
 *
 * <h2>Nothing is asked of Modrinth until somebody asks for it</h2>
 *
 * <p>Reaching this screen takes a deliberate press of <b>Get mods</b>, and that press is what
 * authorises the first search - the popular list for this loader and version. After that, every
 * request is a page turn, a search, or an install. Typing does not search: a responder on the box
 * would put a request behind every keystroke, which is both rude to Modrinth and a way to leak what
 * somebody is typing one letter at a time.
 *
 * <h2>Answers can arrive after the question stopped mattering</h2>
 *
 * <p>Every request carries a ticket from {@link #asked}, and an answer whose ticket is stale is
 * dropped rather than drawn. Page forward twice quickly and the two searches finish in whatever
 * order the network feels like; without the ticket, the second page can be overwritten by the first
 * and the screen ends up showing something nobody asked to see.
 */
public class ModBrowseScreen extends Screen {

    private final ProfileEditScreen parent;
    private final String packName;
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
    private Button categoryButton;
    private Button sortButton;

    /** What was last asked. Kept across {@code init} so a resize does not re-ask. */
    private ModrinthBrowse.Query query;
    private ModrinthBrowse.Results results;
    private List<ModrinthBrowse.Release> versions;

    /** The line under the list: what is happening, or what went wrong. */
    private Component status = Component.empty();
    private boolean busy;
    /** Which file an install is downloading, and how far, drawn in place of the status. */
    private final DownloadProgress progress = new DownloadProgress();

    /**
     * Rising with every request. An answer is drawn only while its ticket is still the newest one,
     * which is what stops a slow reply to an abandoned question from landing on the screen.
     */
    private int asked;

    /**
     * The project whose builds are being listed, or null while showing search results.
     *
     * <p>One screen in two modes rather than two screens, because everything that is hard here -
     * the worker threads, the ticket that drops stale answers, the confirmation, the install - is
     * identical in both. A second screen would have been a copy of all of it wrapped round a
     * different list.
     */
    private ModrinthBrowse.Project versionsOf;

    private int category;
    /**
     * Best match, which is what Modrinth itself opens on.
     *
     * <p>This was "most downloaded", and that was a mistake worth writing down. Modrinth's relevance
     * ranking is four tiers wide - name x4, slug x3, author x2, summary x1, all visible in
     * labrinth's own {@code text_query} - so searching "craftable" puts the project called Craftable
     * first and a mod that merely mentions the word last. Sorting by downloads discards every one of
     * those tiers and re-orders by popularity alone, which put a large Aether addon above the exact
     * name match and made the search look as though it weighed a description the same as a title.
     * It never did; the sort was simply throwing the ranking away.
     */
    private ModrinthBrowse.Sort sort = ModrinthBrowse.Sort.RELEVANCE;
    /** The results on screen are a row's, opened from its title: Back returns to the rows. */
    private boolean fromRow;

    public ModBrowseScreen(ProfileEditScreen parent, String packName) {
        super(Component.translatable("worldpack.browse.title", packName));
        this.parent = parent;
        this.packName = packName;
        this.gameDir = WorldPackMod.gameDir();
        this.loader = PackTransfer.Platform.current().loader();
        this.mcVersion = PackTransfer.Platform.current().minecraft();
    }

    @Override
    protected void init() {
        this.searchBox = new EditBox(this.font, this.width / 2 - 154, 24, 244, 20, this.searchBox,
                Component.translatable("worldpack.browse.search"));
        this.searchBox.setValue(this.query == null ? "" : this.query.text());
        addWidget(this.searchBox);

        addRenderableWidget(Button.builder(Component.translatable("worldpack.browse.go"),
                        b -> search(0))
                .bounds(this.width / 2 + 94, 24, 60, 20).build());

        this.categoryButton = addRenderableWidget(Button.builder(categoryLabel(),
                        b -> cycleCategory())
                .bounds(this.width / 2 - 154, 48, 150, 20).build());
        this.sortButton = addRenderableWidget(Button.builder(sortLabel(), b -> cycleSort())
                .bounds(this.width / 2 + 4, 48, 150, 20).build());

        if (this.list == null) {
            this.list = new ProjectGrid(this.gameDir, this::openProject, this::openRow,
                    this::installSelected, this::updateButtons);
        }
        this.list.setBounds(8, 74, this.width - 8, this.height - 76);

        this.versionsButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.browse.versions"), b -> showVersions())
                .bounds(this.width / 2 - 154, this.height - 52, 150, 20).build());
        this.installButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.browse.install"), b -> installSelected())
                .bounds(this.width / 2 + 4, this.height - 52, 150, 20).build());

        // Modrinth is what this screen can search. A mod that is only on CurseForge cannot be
        // fetched at all without an API key, and almost nobody has one - so the browser downloads
        // it and WorldPack files it, which is the same deal the modpack screen offers.
        addRenderableWidget(Button.builder(Component.translatable("worldpack.elsewhere.button"),
                        b -> this.minecraft.setScreen(new GetElsewhereScreen(this,
                                this.searchBox.getValue(), GetElsewhereScreen.Target.MOD)))
                .bounds(this.width / 2 - 154, this.height - 28, 100, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.shared.button"),
                        b -> this.minecraft.setScreen(new SharedModsScreen(this, this.parent)))
                .bounds(this.width / 2 - 50, this.height - 28, 100, 20)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.shared.button_tip")))
                .build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, b -> onClose())
                .bounds(this.width / 2 + 54, this.height - 28, 100, 20).build());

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
        else if (!this.busy) {
            search(0);
            // Back from a page opened from the rows: the rows are cached, so the tile is there.
            if (this.opened != null && this.list.showingRows()) {
                this.list.select(this.opened);
                this.list.setScrollAmount(this.openedScroll);
            }
        }
        this.opened = null;
        updateButtons();
    }

    // -------------------------------------------------------------- asking

    /**
     * One search, off the render thread.
     *
     * <p>The query is rebuilt from the boxes every time rather than mutated, so a page turn cannot
     * carry a filter somebody changed but never pressed anything to apply.
     */
    private void search(int page) {
        if (this.busy) return;
        if (page == 0 && browsing()) {
            showRows();
            return;
        }
        this.busy = true;
        this.status = Component.translatable("worldpack.browse.asking")
                .withStyle(ChatFormatting.GRAY);
        // The next batch continues the search on screen, not whatever has been typed since.
        boolean more = page > 0 && this.query != null && this.results != null;
        this.query = more ? this.query.withPage(page)
                : new ModrinthBrowse.Query(this.searchBox.getValue().trim(), this.loader,
                        this.mcVersion, categoryName(), false, this.sort, Math.max(0, page));
        updateButtons();

        ModrinthBrowse.Query wanted = this.query;
        int ticket = ++this.asked;
        run("worldpack-browse-search", () -> {
            ModrinthBrowse.Results found = ModrinthBrowse.search(wanted);
            onMain(ticket, () -> {
                this.busy = false;
                if (found == null) {
                    this.status = Component.translatable("worldpack.browse.offline")
                            .withStyle(ChatFormatting.RED);
                } else if (more) {
                    // Added on; the list keeps its place.
                    List<ModrinthBrowse.Project> all = new java.util.ArrayList<>(this.results.projects());
                    all.addAll(found.projects());
                    this.results = new ModrinthBrowse.Results(all, found.page(), found.total());
                    this.list.addProjects(found.projects());
                    this.status = Component.empty();
                } else {
                    this.results = found;
                    this.list.setProjects(found.projects());
                    this.status = found.projects().isEmpty()
                            ? Component.translatable("worldpack.browse.none")
                                    .withStyle(ChatFormatting.YELLOW)
                            : Component.empty();
                }
                updateButtons();
            });
        });
    }

    /**
     * The builds of the selected project.
     *
     * <p>Wanted twice in practice and rarely otherwise: a mod whose newest release broke something,
     * and a pack being matched to a server running a particular build. So it is a button beside the
     * install rather than a step on the way to one.
     */
    private void showVersions() {
        ProjectGrid.Entry selected = this.list.getSelected();
        if (this.busy || selected == null || selected.project() == null) return;
        ModrinthBrowse.Project project = selected.project();

        this.busy = true;
        this.status = Component.translatable("worldpack.browse.asking")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-browse-versions", () -> {
            List<ModrinthBrowse.Release> all =
                    ModrinthBrowse.versions(project.slug(), this.loader, this.mcVersion);
            onMain(ticket, () -> {
                this.busy = false;
                if (all == null || all.isEmpty()) {
                    this.status = Component.translatable("worldpack.browse.no_versions")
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

    /** Nothing typed, no category, no order chosen: the rows, not a search. */
    private boolean browsing() {
        return this.searchBox.getValue().isBlank() && this.category == 0
                && this.sort == ModrinthBrowse.Sort.RELEVANCE;
    }

    /**
     * The rows shown before anything is searched for, as on the modpack home page: the most
     * downloaded, the recently updated, the newest, then one row per category. No "library" row:
     * libraries arrive as what other mods need, not as something to browse.
     */
    private List<ProjectGrid.Row> rows() {
        List<ProjectGrid.Row> rows = new ArrayList<>();
        rows.add(new ProjectGrid.Row("popular", Component.translatable("worldpack.browse.row_popular"),
                ModrinthBrowse.Sort.DOWNLOADS, ""));
        rows.add(new ProjectGrid.Row("updated", Component.translatable("worldpack.browse.row_updated"),
                ModrinthBrowse.Sort.UPDATED, ""));
        rows.add(new ProjectGrid.Row("newest", Component.translatable("worldpack.browse.row_newest"),
                ModrinthBrowse.Sort.NEWEST, ""));
        for (String category : ModrinthBrowse.CATEGORIES) {
            if (category.equals("library")) continue;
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
        this.list.showRows(rows(), (r, page) -> ModrinthBrowse.search(new ModrinthBrowse.Query("",
                this.loader, this.mcVersion, r.category(), false, r.sort(), page)));
        updateButtons();
    }

    /** A row's title: the whole of that row, as a search with its category and order set. */
    private void openRow(ProjectGrid.Row row) {
        this.category = row.category().isEmpty() ? 0 : ModrinthBrowse.CATEGORIES.indexOf(row.category()) + 1;
        this.sort = row.sort();
        this.categoryButton.setMessage(categoryLabel());
        this.sortButton.setMessage(sortLabel());
        this.fromRow = true;
        search(0);
    }

    /** A result was clicked: its page, whose buttons are this screen's own two. */
    private void openProject(ModrinthBrowse.Project project) {
        this.opened = project;
        this.openedScroll = this.list.getScrollAmount();
        this.minecraft.setScreen(ProjectDetailsScreen.forProject(this, project, false,
                "Install newest build", this::installSelected, this::showVersions));
    }

    /** Back out of the version list to the results that led to it, asking Modrinth nothing. */
    private void backToResults() {
        this.versionsOf = null;
        this.versions = null;
        this.status = Component.empty();
        if (this.results != null) this.list.setProjects(this.results.projects());
        else showRows();
        updateButtons();
    }

    private void installSelected() {
        ProjectGrid.Entry selected = this.list.getSelected();
        if (selected == null || this.busy) return;

        // In the version list the selection is a build and the project is the one being listed;
        // in the results it is the project itself and the build is whichever is newest.
        ModrinthBrowse.Project project =
                selected.project() != null ? selected.project() : this.versionsOf;
        if (project == null) return;
        String number = selected.release() == null ? null : selected.release().number();

        this.busy = true;
        this.status = Component.translatable("worldpack.browse.planning", project.title())
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-browse-plan", () -> {
            ModInstall.Plan plan = ModInstall.plan(this.gameDir, project.slug(), number,
                    this.loader, this.mcVersion);
            onMain(ticket, () -> {
                this.busy = false;
                updateButtons();
                confirm(project, plan);
            });
        });
    }

    /**
     * The question, phrased as what would land on the disk.
     *
     * <p>Named jars rather than a count, because the count is the least interesting part: a mod
     * that quietly brings six libraries is worth seeing before it arrives, not after.
     */
    private void confirm(ModrinthBrowse.Project project, ModInstall.Plan plan) {
        if (plan.problem() != null) {
            this.status = Component.literal(plan.problem()).withStyle(ChatFormatting.RED);
            return;
        }
        if (!plan.unresolved().isEmpty()) {
            // Refused rather than offered. Installing part of a chain gives a mod set that cannot
            // start, and a client that cannot start is a client that cannot undo it either.
            this.status = Component.translatable("worldpack.browse.unresolved",
                    String.join(", ", plan.unresolved())).withStyle(ChatFormatting.RED);
            return;
        }

        List<Component> lines = new ArrayList<>();
        int fetching = plan.fetching(this.gameDir);
        lines.add(Component.translatable(fetching == 0
                ? "worldpack.browse.confirm.have" : "worldpack.browse.confirm.get", fetching));
        for (ModrinthBrowse.Release release : plan.chain()) {
            boolean have = ModInstall.onDisk(this.gameDir, release.fileName());
            lines.add(Component.literal("  " + release.fileName())
                    .withStyle(have ? ChatFormatting.DARK_GRAY : ChatFormatting.WHITE));
        }
        if (plan.chain().size() > 1) {
            lines.add(Component.translatable("worldpack.browse.confirm.deps")
                    .withStyle(ChatFormatting.GRAY));
        }
        lines.add(Component.translatable("worldpack.browse.confirm.pack", this.packName)
                .withStyle(ChatFormatting.GRAY));

        Component body = CommonComponents.EMPTY.copy();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) ((net.minecraft.network.chat.MutableComponent) body).append("\n");
            ((net.minecraft.network.chat.MutableComponent) body).append(lines.get(i));
        }

        Minecraft client = this.minecraft;
        client.setScreen(new ConfirmScreen(
                yes -> {
                    client.setScreen(this);
                    if (yes) apply(project, plan);
                },
                Component.translatable("worldpack.browse.confirm.title", project.title()),
                body));
    }

    private void apply(ModrinthBrowse.Project project, ModInstall.Plan plan) {
        this.busy = true;
        this.status = Component.translatable("worldpack.browse.downloading")
                .withStyle(ChatFormatting.GRAY);
        updateButtons();

        int ticket = ++this.asked;
        run("worldpack-browse-install", () -> {
            // Null pack: the jars go to the disk and no profile on it is touched. The screen that
            // sent us here is editing a working copy, and writing the real one behind its back
            // would make its Cancel a lie.
            this.progress.item(project.title(), 1, 1);
            ModInstall.WATCH.set(this.progress);
            ModInstall.Result result;
            try {
                result = ModInstall.apply(this.gameDir, null, project.slug(), plan);
            } finally {
                ModInstall.WATCH.remove();
                this.progress.finish();
            }
            onMain(ticket, () -> {
                this.busy = false;
                updateButtons();
                if (!result.ok()) {
                    this.status = Component.literal(result.problem()).withStyle(ChatFormatting.RED);
                    return;
                }
                this.parent.modsArrived(result.added());
                this.status = withNotes(Component.translatable("worldpack.browse.installed",
                        String.join(", ", result.added())).withStyle(ChatFormatting.GREEN),
                        result.notes());
            });
        });
    }

    /**
     * A status line with the builds that were swapped for older ones on the end, in yellow - the
     * newest needed a newer loader than this game runs. See {@code ModInstall.fetchFitting}.
     */
    static Component withNotes(Component status, List<String> notes) {
        if (notes == null || notes.isEmpty()) return status;
        return status.copy().append(Component.literal(" " + String.join(" ", notes))
                .withStyle(ChatFormatting.YELLOW));
    }

    // -------------------------------------------------------------- threading

    private static void run(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Back on the render thread, and only while the screen is still the one that asked.
     *
     * <p>Two guards, not one. The ticket drops answers to superseded questions; the screen check
     * drops answers to a screen the player has already left, which would otherwise write fields
     * nobody is drawing and, worse, call back into a loadout editor that has been closed.
     */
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

    private String categoryName() {
        return this.category == 0 ? "" : ModrinthBrowse.CATEGORIES.get(this.category - 1);
    }

    private Component categoryLabel() {
        return Component.translatable("worldpack.browse.category", this.category == 0
                ? Component.translatable("worldpack.browse.category.any")
                : Component.literal(categoryName()));
    }

    private Component sortLabel() {
        return Component.translatable("worldpack.browse.sort", this.sort.label());
    }

    private void cycleCategory() {
        this.category = (this.category + 1) % (ModrinthBrowse.CATEGORIES.size() + 1);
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
        boolean listing = this.versionsOf != null;
        this.installButton.active = !this.busy && this.list != null
                && this.list.getSelected() != null;
        // Nothing to list the versions of once you are looking at them.
        this.versionsButton.active = !this.busy && !listing && this.list != null
                && this.list.getSelected() != null;
        this.categoryButton.active = !this.busy && !listing;
        this.sortButton.active = !this.busy && !listing;
    }

    // -------------------------------------------------------------- screen

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        // Enter searches, from anywhere on the screen, because a search box that needs a button is
        // a search box people press Enter at anyway.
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
                        : Component.translatable("worldpack.browse.versions_of",
                                this.versionsOf.title()),
                this.width / 2, 8, 0xFFFFFF);

        // No pages: the next batch is fetched when the end of the list comes into view.
        if (this.results != null && !this.busy && this.versionsOf == null
                && this.results.hasNext() && this.list.nearEnd()) {
            search(this.results.page() + 1);
        }
        if (this.results != null && !this.busy && this.status.getString().isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable("worldpack.browse.showing",
                            this.results.projects().size(), this.results.total())
                    .withStyle(ChatFormatting.DARK_GRAY),
                    this.width / 2, this.height - 66, 0xFFFFFF);
        }
        g.drawCenteredString(this.font, this.busy && this.progress.active() ? this.progress.line() : this.status,
                this.width / 2, this.height - 70, 0xFFFFFF);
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

    /**
     * A jar arrived from somewhere this screen cannot search.
     *
     * <p>The pack is what the player came here to change, so a mod fetched through the browser
     * joins it exactly as an installed one does rather than sitting in the folder unclaimed.
     */
    void jarsChanged() {
        this.parent.modsChanged();
    }

    @Override
    public void onClose() {
        // One step at a time. Back out of a version list to the search that found it, and only
        // then out of the browser - Escape from a version list used to leave the screen entirely,
        // taking the search with it.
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

    // -------------------------------------------------------------- the list

}
