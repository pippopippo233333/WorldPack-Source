package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.Issue;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.Side;
import com.example.worldpack.core.PackConfigs;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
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
import java.util.Locale;

/**
 * The loadout editor: pick this world's profile, and choose which mods that profile turns on.
 *
 * <p>Two things distinguish it from a plain checkbox list:
 * <ul>
 *   <li>the issue line under the list is recalculated on every single toggle, so the player sees
 *       "Village Recruits requires Recruits" the moment they switch Recruits off, not on the next
 *       launch;</li>
 *   <li><b>Save</b> only records the choice. Nothing is renamed and the game is not quit until the
 *       player actually plays the world. Editing a loadout should never be the thing that closes
 *       Minecraft.</li>
 * </ul>
 */
public class ProfileEditScreen extends Screen {

    private final DiskBackedScreen parent;
    /**
     * The world being configured, or {@code null} when a pack is being edited on its own.
     *
     * <p>A pack with no worlds in it yet still has to be editable — that is exactly the state
     * "New pack" leaves you in — so everything world-specific here is optional: the
     * already-played-with check needs a world's history, and only a world has a pack to be assigned.
     */
    private final WorldRecord record;
    /** Pack to open when there is no world to take one from. */
    private final String initialPack;
    /**
     * Every jar in the mods folder.
     *
     * <p>Not final any more. It used to be a snapshot taken when the screen opened, which was true
     * for as long as the only thing this screen could do was tick boxes. "Get mods" downloads a jar
     * into that folder while the screen is open, and a list rebuilt from a stale snapshot would not
     * show the thing somebody just asked for.
     */
    private List<ModJar> jars;

    /** Exactly the jars this pack would load, and the ids more than one jar offers. Per edit. */
    private java.util.Set<ModJar> loading = java.util.Set.of();
    private java.util.Map<String, List<ModJar>> ambiguous = java.util.Map.of();
    private final List<LoadoutProfile> profiles;

    /** The profile being edited — a working copy, so Cancel really cancels. */
    private LoadoutProfile working;
    private List<Issue> issues = List.of();

    private EditBox searchBox;
    private String search = "";
    private ModListWidget list;
    private Button profileButton;
    private Button saveButton;
    private Button getModsButton;
    private Button updatesButton;
    /** Looks for builds of refusing mods that run on this loader version. See {@link #fitBuilds}. */
    private Button fitButton;
    /** The mods this pack loads whose own build refuses this loader version. */
    private List<ModJar> refusing = List.of();
    private volatile boolean fitting;
    /** What the last search found, shown on the button's tooltip. */
    private Component fitResult;
    private Button deleteButton;

    /** Edit the mods of one world's pack. */
    public ProfileEditScreen(DiskBackedScreen parent, WorldRecord record, String worldName,
                             List<ModJar> jars, List<LoadoutProfile> profiles) {
        this(parent, record, "", Component.translatable("worldpack.loadout.title", worldName), jars, profiles);
    }

    /** Edit a pack directly, with no world involved. */
    public ProfileEditScreen(DiskBackedScreen parent, String packName,
                             List<ModJar> jars, List<LoadoutProfile> profiles) {
        this(parent, null, packName, Component.translatable("worldpack.loadout.pack_title", packName), jars, profiles);
    }

    private ProfileEditScreen(DiskBackedScreen parent, WorldRecord record, String initialPack,
                              Component title, List<ModJar> jars, List<LoadoutProfile> profiles) {
        super(title);
        this.parent = parent;
        this.record = record;
        this.initialPack = initialPack;
        this.jars = jars;
        this.profiles = new ArrayList<>(profiles);
        this.working = pickInitialProfile();
    }

    /**
     * Starts from the world's own profile if it has one. Otherwise it starts from what is loaded
     * right now, so the first thing a player sees is their current setup rather than an empty list
     * they would have to rebuild by hand.
     */
    private LoadoutProfile pickInitialProfile() {
        String wanted = this.record != null && this.record.profile != null && !this.record.profile.isBlank()
                ? this.record.profile
                : this.initialPack;
        if (wanted != null && !wanted.isBlank()) {
            for (LoadoutProfile p : this.profiles) {
                if (p.name.equalsIgnoreCase(wanted)) return working(p);
            }
        }
        if (!this.profiles.isEmpty()) return working(this.profiles.get(0));
        return LoadoutProfile.fromCurrentlyLoaded("Default", this.jars);
    }

    /**
     * A detached copy to edit, keeping {@code readOnly} so a pack preset still forces a copy on
     * save. Losing that flag here would let a preset be silently shadowed by an edited profile of
     * the same name.
     */
    private static LoadoutProfile working(LoadoutProfile source) {
        LoadoutProfile copy = source.copyAs(source.name);
        copy.readOnly = source.readOnly;
        return copy;
    }

    @Override
    protected void init() {
        this.profileButton = addRenderableWidget(Button.builder(profileLabel(), b -> cycleProfile())
                .bounds(this.width / 2 - 154, 24, 150, 20).build());

        this.searchBox = new EditBox(this.font, this.width / 2 + 4, 24, 150, 20, this.searchBox,
                Component.translatable("worldpack.loadout.search"));
        this.searchBox.setValue(this.search);
        this.searchBox.setResponder(v -> {
            this.search = v;
            refreshList();
        });
        addWidget(this.searchBox);

        this.list = new ModListWidget(this, this.minecraft, this.width, this.height, 52, this.height - 98, 24);
        addWidget(this.list);

        // Five across the row that held four, at widths that fit each label rather than one
        // width for all of them. The alternative was shortening "Match loaded" to make an even
        // split work, and renaming a button somebody already knows to make room for a new one is
        // paying for the new thing with the old one.
        addRenderableWidget(Button.builder(Component.translatable("worldpack.loadout.new"), b -> newProfile())
                .bounds(this.width / 2 - 154, this.height - 52, 60, 20).build());
        this.deleteButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.loadout.delete"), b -> deleteProfile())
                .bounds(this.width / 2 - 92, this.height - 52, 44, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.loadout.enable_all"),
                        b -> setAll(true))
                .bounds(this.width / 2 - 46, this.height - 52, 62, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.loadout.match_loaded"),
                        b -> matchLoaded())
                .bounds(this.width / 2 + 18, this.height - 52, 74, 20).build());
        this.getModsButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.loadout.get_mods"), b -> getMods())
                .bounds(this.width / 2 + 94, this.height - 52, 60, 20).build());

        // Its own row, in the band the list stops short of. The row below is full - five buttons
        // from edge to edge - and shortening one of those to make room would be paying for the new
        // thing with a button somebody already knows.
        this.updatesButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.loadout.updates"), b -> updates())
                .bounds(this.width / 2 + 4, this.height - 76, 150, 20).build());
        // Beside Updates, and only while a mod's own build refuses this loader version.
        this.fitButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.loadout.fit"), b -> fitBuilds())
                .bounds(this.width / 2 - 154, this.height - 76, 150, 20).build());
        updateFitButton();

        this.saveButton = addRenderableWidget(Button.builder(Component.translatable("worldpack.loadout.save"),
                        b -> save())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());

        refreshList();
        updateDeleteButton();
        updateGetModsButton();
        recheck();
    }

    // -------------------------------------------------------------- getting more

    /**
     * Opens the Modrinth browser, which may add jars to the folder this screen is listing.
     *
     * <p>Off for a preset, because {@code ModInstall} would refuse the write anyway and a button
     * that opens a screen in order to fail at the end of it is worse than one that is plainly
     * unavailable. The tooltip says which of the two it is.
     */
    /**
     * Newer builds of what is already here, and every other build of each.
     *
     * <p>Off for a preset for the same reason {@link #getMods} is: the write would be refused at
     * the end, and a button that opens a screen in order to fail is worse than one plainly
     * unavailable.
     */
    private void updates() {
        if (this.working.readOnly) return;
        this.minecraft.setScreen(new ModUpdateScreen(this, this.working));
    }

    private void getMods() {
        if (this.working.readOnly) return;
        this.minecraft.setScreen(new ModBrowseScreen(this, this.working.name));
    }

    private void updateGetModsButton() {
        if (this.getModsButton == null) return;
        this.getModsButton.active = !this.working.readOnly;
        if (this.updatesButton != null) this.updatesButton.active = !this.working.readOnly;
        this.getModsButton.setTooltip(this.working.readOnly
                ? net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.loadout.get_mods.preset"))
                : net.minecraft.client.gui.components.Tooltip.create(
                        Component.translatable("worldpack.loadout.get_mods.tip")));
    }

    /**
     * Jars have arrived in the mods folder; take them into the profile being edited.
     *
     * <p>Ticked in the <b>working copy</b> and nowhere else, so Cancel still cancels. The jars
     * themselves stay - a download is a file on a disk and there is no honest way to un-download it
     * when somebody backs out - but a jar no profile turns on is a jar that does nothing, which is
     * the same state every other unused mod in that folder is already in.
     *
     * <p>The folder is rescanned rather than the ids trusted: what a pack stores is mod ids, and
     * the only place the ids of a jar that arrived a second ago are written down is the jar.
     */
    /**
     * A version switch changed the folder and the working copy, but not this list.
     *
     * <p>Unlike {@link #modsArrived} nothing is added to the pack here: {@code ModUpdate.switchTo}
     * has already set the enabled ids and the pin on the working copy directly. All that is left is
     * to notice the new jar on disk and re-run the dependency check against it.
     */
    private void updateFitButton() {
        if (this.fitButton == null) return;
        this.fitButton.visible = this.fitting || !this.refusing.isEmpty() || this.fitResult != null;
        this.fitButton.active = !this.fitting && !this.refusing.isEmpty() && !this.working.readOnly;
        this.fitButton.setMessage(Component.translatable(this.fitting ? "worldpack.loadout.fit_working"
                : "worldpack.loadout.fit"));
        Component tip = this.fitResult != null ? this.fitResult
                : Component.translatable("worldpack.loadout.fit_tip", this.refusing.stream()
                        .map(ModJar::label).collect(java.util.stream.Collectors.joining(", ")));
        this.fitButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(tip));
    }

    /**
     * For each mod this pack loads whose build refuses this loader version, looks on Modrinth for
     * one of its other builds that does not, and switches the pack to it - downloaded, and pinned so
     * the pack resolves to it rather than to the newest. See {@code core.BuildFit}.
     *
     * <p>The worker edits a detached copy of the pack, because this screen keeps drawing the
     * working one; the copy replaces it on the render thread, unless another pack was picked in the
     * meantime. Not saved: Save still saves, Cancel still cancels.
     */
    private void fitBuilds() {
        if (this.fitting || this.refusing.isEmpty() || this.working.readOnly) return;
        this.fitting = true;
        this.fitResult = null;
        updateFitButton();
        LoadoutProfile editing = this.working;
        LoadoutProfile copy = working(editing);
        List<ModJar> targets = this.refusing;
        List<ModJar> all = this.jars;
        com.example.worldpack.core.PackTransfer.Platform now = com.example.worldpack.core.PackTransfer.Platform.current();
        java.nio.file.Path gameDir = WorldPackMod.gameDir();
        Thread worker = new Thread(() -> {
            List<String> lines = new ArrayList<>();
            boolean changed = false;
            for (ModJar jar : targets) {
                try {
                    com.example.worldpack.core.BuildFit.Fit fit =
                            com.example.worldpack.core.BuildFit.find(gameDir, jar, all, Side.CLIENT, now);
                    if (!fit.found()) {
                        lines.add(fit.problem());
                        continue;
                    }
                    com.example.worldpack.core.ModInstall.Result result =
                            com.example.worldpack.core.ModUpdate.switchTo(gameDir, copy, jar, fit.projectId(),
                                    fit.release(), now.loader(), now.minecraft(), false, false);
                    if (result.ok()) {
                        changed = true;
                        lines.add(Component.translatable("worldpack.loadout.fit_switched", jar.label(),
                                fit.release().number()).getString());
                    } else {
                        lines.add(result.problem());
                    }
                } catch (RuntimeException ex) {
                    WorldPackMod.LOGGER.warn("Looking for a build of {} that fits failed: {}", jar.label(), ex.toString());
                    lines.add(jar.label() + ": " + ex.getMessage());
                }
            }
            boolean any = changed;
            this.minecraft.execute(() -> {
                this.fitting = false;
                if (any && this.working == editing) this.working = copy;
                this.fitResult = Component.literal(String.join("\n", lines));
                if (any) modsChanged();
                else updateFitButton();
            });
        }, "worldpack-build-fit");
        worker.setDaemon(true);
        worker.start();
    }

    void modsChanged() {
        this.jars = ModFolderScanner.scan(WorldPackMod.gameDir());
        refreshList();
        recheck();
    }

    void modsArrived(java.util.Set<String> ids) {
        this.jars = ModFolderScanner.scan(WorldPackMod.gameDir());
        this.working.enabledMods.addAll(ids);
        refreshList();
        recheck();
    }

    // -------------------------------------------------------------- profile

    private Component profileLabel() {
        Component name = Component.literal(this.working.name)
                .withStyle(this.working.readOnly ? ChatFormatting.AQUA : ChatFormatting.WHITE);
        return Component.translatable("worldpack.loadout.profile", name);
    }

    private void cycleProfile() {
        if (this.profiles.isEmpty()) return;
        int i = -1;
        for (int n = 0; n < this.profiles.size(); n++) {
            if (this.profiles.get(n).name.equalsIgnoreCase(this.working.name)) {
                i = n;
                break;
            }
        }
        this.working = working(this.profiles.get((i + 1) % this.profiles.size()));
        this.profileButton.setMessage(profileLabel());
        updateDeleteButton();
        updateGetModsButton();
        refreshList();
        recheck();
    }

    /**
     * A preset shipped by the pack cannot be written to, so editing one has to start a copy. Doing
     * that silently would be worse: the player would think they had changed the preset.
     */
    private void newProfile() {
        LoadoutProfile copy = this.working.copyAs(nextName(this.working.name));
        Storage.saveProfile(WorldPackMod.gameDir(), copy);
        // The configs are keyed by pack name, so the copy has to be given its own set; without
        // this it would look identical to the original and quietly behave differently.
        PackConfigs.copyPack(WorldPackMod.gameDir(), this.working.name, copy.name);
        this.profiles.add(copy);
        this.working = copy;
        this.profileButton.setMessage(profileLabel());
        updateDeleteButton();
        updateGetModsButton();
        recheck();
    }

    /**
     * Numbers from a stable base rather than appending to the current name, so pressing New three
     * times gives "Default 2", "Default 3", "Default 4" — not "Default copy copy copy".
     */
    private String nextName(String source) {
        String base = source.replaceAll("\\s+\\d+$", "").trim();
        if (base.isEmpty()) base = "Profile";
        for (int n = 2; ; n++) {
            String candidate = base + " " + n;
            if (!nameTaken(candidate)) return candidate;
        }
    }

    private boolean nameTaken(String name) {
        return this.profiles.stream().anyMatch(p -> Storage.sameName(p.name, name));
    }

    /**
     * Deletes the profile being edited. Worlds pointing at it are left alone deliberately — their
     * row turns red with "missing profile", which tells the player what happened, whereas silently
     * clearing the field would just look like the setting had never been made.
     */
    private void deleteProfile() {
        if (this.working.readOnly) return;
        LoadoutProfile doomed = this.working;
        this.minecraft.setScreen(new ConfirmScreen(confirmed -> {
            if (confirmed) {
                Storage.deleteProfile(WorldPackMod.gameDir(), doomed);
                this.profiles.removeIf(p -> p.name.equalsIgnoreCase(doomed.name));
                this.working = this.profiles.isEmpty()
                        ? LoadoutProfile.fromCurrentlyLoaded("Default", this.jars)
                        : working(this.profiles.get(0));
            }
            this.minecraft.setScreen(this);
        },
                Component.translatable("worldpack.loadout.delete_title"),
                Component.translatable("worldpack.loadout.delete_body", doomed.name)));
    }

    /**
     * Only a pack shipped by the modpack cannot be deleted. Deleting the last one used to be
     * blocked too, which left the button permanently dead for anyone with a single pack and no way
     * to tell why.
     */
    private void updateDeleteButton() {
        if (this.deleteButton != null) this.deleteButton.active = !this.working.readOnly;
    }

    // ---------------------------------------------------------------- edits

    void toggle(ModJar jar) {
        if (LoadoutApplier.isProtected(jar)) return;
        this.working.set(jar, !this.working.wants(jar));
        recheck();
    }

    boolean isEnabled(ModJar jar) {
        if (ModFolderScanner.fabricOnly(jar)) return this.loading.contains(jar);
        return LoadoutApplier.isProtected(jar) || this.working.wants(jar);
    }

    /**
     * Whether this jar is the one that would actually load, rather than merely being asked for.
     *
     * <p>The distinction only exists when two installed jars declare the same mod id - two versions
     * of Embeddium, which is what importing another modpack produces. A pack names ids, both jars
     * provide the id, and so the row for each one shows a tick while {@link LoadoutApplier#resolve}
     * lets exactly one of them through. Both ticked and one loading is a screen that lies.
     */
    boolean willLoad(ModJar jar) {
        return this.loading.contains(jar);
    }

    /** Whether this pack has explicitly asked for this jar rather than taking the newest. */
    boolean isPinned(ModJar jar) {
        return this.working.pinned(jar);
    }

    /**
     * Chooses this jar for the ids it provides, or lets go of the choice.
     *
     * <p>Only offered where it means something. A pin on an id only one jar provides is invisible
     * until a second copy appears, at which point it silently decides something the player set for
     * no reason they would remember.
     */
    void pin(ModJar jar) {
        if (!isAmbiguous(jar)) return;
        if (this.working.pinned(jar)) this.working.unpin(jar);
        else this.working.pin(jar);
        recheck();
    }

    /** Whether another installed jar declares one of the same mod ids. */
    boolean isAmbiguous(ModJar jar) {
        return this.ambiguous.keySet().stream().anyMatch(jar::provides);
    }

    private void setAll(boolean enabled) {
        for (ModJar jar : this.jars) this.working.set(jar, enabled);
        recheck();
    }

    /** Reset the profile to whatever is actually loaded right now. */
    private void matchLoaded() {
        this.working.enabledMods.clear();
        // Through set(), so a starter jar that is off on disk is recorded as off rather than
        // reading as "not decided", which keeps it on.
        for (ModJar jar : this.jars) this.working.set(jar, jar.enabled());
        recheck();
    }

    private void recheck() {
        // Worked out here, once per edit, because every row's render asks about it and resolve()
        // walks the whole jar list. Doing it per row would make it quadratic in a 500-mod instance.
        this.loading = LoadoutApplier.resolve(this.working, this.jars);
        this.ambiguous = LoadoutApplier.ambiguous(this.working, this.jars);
        this.issues = DependencyChecker.check(this.working, this.jars, this.record, Side.CLIENT);
        this.refusing = com.example.worldpack.core.BuildFit.refusing(this.working, this.jars, Side.CLIENT,
                com.example.worldpack.core.PackTransfer.Platform.current());
        updateFitButton();
        if (this.saveButton != null) this.saveButton.setMessage(saveLabel());
        refreshList();
    }

    private Component saveLabel() {
        if (this.working.readOnly) {
            return Component.translatable("worldpack.loadout.save_copy").withStyle(ChatFormatting.AQUA);
        }
        return Component.translatable("worldpack.loadout.save");
    }

    /**
     * Records the choice and goes back. Deliberately does not apply anything: the relaunch happens
     * when the player presses Play, so they can edit several worlds in one sitting.
     */
    private void save() {
        Path gameDir = WorldPackMod.gameDir();

        if (this.working.readOnly) {
            // Saving over a pack preset is not allowed, so make the copy the player clearly meant.
            newProfile();
        }
        Storage.saveProfile(gameDir, this.working);

        // Only a world can belong to a pack; editing a pack on its own just saves the pack.
        if (this.record != null) {
            this.record.profile = this.working.name;
            Storage.saveWorldRecord(gameDir, this.record);
        }

        this.parent.refreshFromDisk();
        this.minecraft.setScreen((net.minecraft.client.gui.screens.Screen) this.parent);
    }

    private void refreshList() {
        if (this.list == null) return;
        String q = this.search.toLowerCase(Locale.ROOT).trim();
        List<ModJar> visible = new ArrayList<>();
        java.util.Set<ModJar> shown = oneVersionEach();
        for (ModJar jar : this.jars) {
            if (!shown.contains(jar)) continue;
            if (q.isEmpty() || jar.label().toLowerCase(Locale.ROOT).contains(q)
                    || jar.fileName().toLowerCase(Locale.ROOT).contains(q)
                    || jar.modIds().stream().anyMatch(id -> id.toLowerCase(Locale.ROOT).contains(q))) {
                visible.add(jar);
            }
        }
        this.list.setJars(visible);
    }

    /**
     * One jar per mod: the version this pack loads, or for a mod it leaves off, the one it would
     * load if switched on.
     *
     * <p>The mods folder keeps every version some pack asked for, and listing each one gave rows
     * that could be ticked but never load - three JEIs, three world maps - which read as a broken
     * list. Another version is chosen from Updates > Versions, which installs and pins it, so
     * nothing is lost by not drawing the others. Jars with no mod id of their own are always shown.
     */
    private java.util.Set<ModJar> oneVersionEach() {
        java.util.Comparator<ModJar> preferred = LoadoutApplier.preference(this.working);
        List<ModJar> order = new ArrayList<>(this.jars);
        order.sort(java.util.Comparator.<ModJar, Boolean>comparing(j -> !this.loading.contains(j))
                .thenComparing(preferred));
        java.util.Set<String> claimed = new java.util.HashSet<>();
        java.util.Set<ModJar> keep = new java.util.HashSet<>();
        for (ModJar jar : order) {
            List<String> ids = jar.identityIds();
            if (!ids.isEmpty() && ids.stream().anyMatch(claimed::contains)) continue;
            keep.add(jar);
            claimed.addAll(ids);
        }
        return keep;
    }

    // -------------------------------------------------------------- render


    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // super first: on 1.21.1 Screen.render draws the background, so calling it
        // last would paint over everything below.
        super.render(g, mouseX, mouseY, partial);
        this.list.render(g, mouseX, mouseY, partial);
        this.searchBox.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 8, 0xFFFFFF);

        renderIssues(g);
    }

    /**
     * Problems first, then at most one suggestion.
     *
     * <p>Problems (a missing requirement, a version mismatch) are things that will break the game,
     * so up to three are listed with a count of any others. Suggestions ("can also use") are
     * optional and endless on a large pack — a wall of them buries the problems, so exactly one is
     * shown. Because the whole list is recalculated on every toggle, acting on that one suggestion
     * makes the next take its place, which is the intended way through them.
     */
    private void renderIssues(GuiGraphics g) {
        List<Issue> problems = this.issues.stream()
                .filter(i -> i.severity() != Issue.Severity.INFO)
                .toList();
        Issue suggestion = this.issues.stream()
                .filter(i -> i.severity() == Issue.Severity.INFO)
                .findFirst().orElse(null);

        int y = this.height - 94;

        if (problems.isEmpty()) {
            g.drawCenteredString(this.font, Component.translatable("worldpack.issue.none")
                    .withStyle(ChatFormatting.GREEN), this.width / 2, y, 0xFFFFFF);
            y += 10;
        } else {
            int shown = Math.min(3, problems.size());
            for (int i = 0; i < shown; i++) {
                Issue issue = problems.get(i);
                g.drawCenteredString(this.font,
                        Component.literal(issue.message()).withStyle(issue.severity().colour),
                        this.width / 2, y, 0xFFFFFF);
                y += 10;
            }
            if (problems.size() > shown) {
                g.drawCenteredString(this.font,
                        Component.translatable("worldpack.issue.more", problems.size() - shown)
                                .withStyle(ChatFormatting.GRAY),
                        this.width / 2, y, 0xFFFFFF);
                y += 10;
            }
        }

        if (suggestion != null) {
            g.drawCenteredString(this.font,
                    Component.literal(suggestion.message()).withStyle(suggestion.severity().colour),
                    this.width / 2, y, 0xFFFFFF);
        }
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        return super.keyPressed(key, scan, mods) || this.searchBox.keyPressed(key, scan, mods);
    }

    @Override
    public boolean charTyped(char c, int mods) {
        return this.searchBox.charTyped(c, mods);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen((net.minecraft.client.gui.screens.Screen) this.parent);
    }

    /** Issues affecting one particular jar, for the tooltip on its row. */
    List<Issue> issuesFor(ModJar jar) {
        return this.issues.stream().filter(i -> jar.provides(i.modId()) || jar.fileName().equals(i.modId())).toList();
    }
}
