package com.example.worldpack.client.screen;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.core.Credentials;
import com.example.worldpack.core.CurseForgeModpack;
import com.example.worldpack.core.DownloadWatch;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Modpack;
import com.example.worldpack.core.NewJars;
import com.example.worldpack.core.Side;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Getting a mod or modpack from somewhere WorldPack cannot download from.
 *
 * <h2>The problem this solves</h2>
 *
 * <p>CurseForge has no download that works without an API key, and almost nobody has one. That
 * makes a large part of the modding world unreachable from inside the game, and "go and find it
 * yourself, then put it in the right folder" is where most people stop.
 *
 * <p>So the browser does the downloading and this does the filing. The player is sent to the real
 * page - real terms, real advert, the author paid - and while this screen is open WorldPack watches
 * the Downloads folder. When something arrives it is identified by what it actually is rather than
 * by what it is called, and put where it belongs.
 *
 * <p>Deliberately not scraping. The download sits behind a script-driven redirect, so a scraper
 * would break the first time the site changed, and it would be taking files by a route the site did
 * not offer.
 *
 * <h2>Three kinds of file, told apart by their contents</h2>
 *
 * <ul>
 *   <li>A <b>jar</b> goes into {@code mods/}, switched off, and is announced through the same
 *       new-jar path any other arrival uses.</li>
 *   <li>A <b>.mrpack</b> is a Modrinth modpack and is installed as one - which works even here,
 *       because the archive was downloaded by hand rather than fetched.</li>
 *   <li>A <b>.zip</b> holding {@code manifest.json} is a CurseForge modpack. Its own files install;
 *       the mods it merely lists need a key, and the count of those is stated rather than
 *       glossed.</li>
 * </ul>
 *
 * <p>Client only, and only ever for this player's own packs. A server never does any of this: it
 * accepts no files from anybody, and the whole mechanism here is a person downloading something to
 * their own computer.
 */
public class GetElsewhereScreen extends Screen {

    /**
     * Which half of CurseForge to open on.
     *
     * <p>The site keeps mods and modpacks in separate sections and a search in one never finds the
     * other, so sending somebody looking for a mod to the modpack list is the same as sending them
     * nowhere. What arrives afterwards is still identified by its contents rather than by this -
     * a person who searched for a mod and downloaded a modpack still gets a modpack installed.
     */
    public enum Target {
        MOD("mc-mods"),
        MODPACK("modpacks");

        private final String section;

        Target(String section) {
            this.section = section;
        }
    }

    private static final String CURSEFORGE = "https://www.curseforge.com/minecraft/search?page=1"
            + "&pageSize=20&sortBy=relevancy&class=%s&search=%s";

    private final Screen parent;
    private final String search;
    private final Target target;
    private final Path gameDir;

    private DownloadWatch watch;
    private Component status = Component.empty();
    private final List<Component> log = new ArrayList<>();
    private boolean busy;

    /** Set by a CurseForge modpack that could not fetch everything the manifest listed. */
    private List<CurseForgeModpack.Listed> missing = List.of();
    private String missingFor = "";
    private Button missingButton;

    public GetElsewhereScreen(Screen parent, String search, Target target) {
        super(Component.translatable("worldpack.elsewhere.title"));
        this.parent = parent;
        this.search = search == null ? "" : search;
        this.target = target;
        this.gameDir = WorldPackMod.gameDir();
    }

    @Override
    protected void init() {
        if (this.watch == null) {
            this.watch = DownloadWatch.start();
            this.status = this.watch == null
                    ? Component.translatable("worldpack.elsewhere.no_folder")
                            .withStyle(ChatFormatting.YELLOW)
                    : Component.translatable("worldpack.elsewhere.watching",
                                    this.watch.folder().toString())
                            .withStyle(ChatFormatting.GRAY);
        }

        addRenderableWidget(Button.builder(Component.translatable("worldpack.elsewhere.open"),
                        b -> open())
                .bounds(this.width / 2 - 154, this.height - 52, 150, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("worldpack.elsewhere.folder"),
                        b -> openFolder())
                .bounds(this.width / 2 + 4, this.height - 52, 150, 20).build());
        this.missingButton = addRenderableWidget(Button.builder(
                        Component.translatable("worldpack.missing.button"), b -> showMissing())
                .bounds(this.width / 2 - 154, this.height - 28, 150, 20).build());
        this.missingButton.visible = !this.missing.isEmpty();
        addRenderableWidget(Button.builder(Component.translatable("gui.back"), b -> onClose())
                .bounds(this.width / 2 + 4, this.height - 28, 150, 20).build());
    }

    private void open() {
        Util.getPlatform().openUri(java.net.URI.create(
                String.format(CURSEFORGE, this.target.section, urlEncode(this.search))));
    }

    /** Opens the folder itself, for somebody whose browser downloads somewhere else. */
    private void openFolder() {
        Path folder = this.watch != null ? this.watch.folder() : this.gameDir.resolve("mods");
        Util.getPlatform().openUri(folder.toUri());
    }

    @Override
    public void tick() {
        if (this.watch == null || this.busy) return;
        List<Path> arrived = this.watch.arrived();
        if (arrived.isEmpty()) return;

        this.busy = true;
        // The install counter borrows the status line; it goes back to this when the work is done.
        Component idle = this.status;
        List<Path> files = List.copyOf(arrived);
        Thread thread = new Thread(() -> {
            List<Component> lines = new ArrayList<>();
            for (Path file : files) {
                try {
                    lines.add(handle(file));
                } catch (RuntimeException e) {
                    WorldPackMod.LOGGER.warn("Could not take {}: {}", file, e.toString());
                    lines.add(Component.translatable("worldpack.elsewhere.failed",
                            file.getFileName().toString()).withStyle(ChatFormatting.RED));
                }
            }
            this.minecraft.execute(() -> {
                this.busy = false;
                this.status = idle;
                this.log.addAll(lines);
                // The last few only. This is a status area, not a transcript.
                while (this.log.size() > 6) this.log.remove(0);
                if (this.parent instanceof PackListScreen packs) packs.refreshFromDisk();
                if (this.parent instanceof ModBrowseScreen browse) browse.jarsChanged();
                if (this.missingButton != null) {
                    this.missingButton.visible = !this.missing.isEmpty();
                }
            });
        }, "worldpack-elsewhere");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Works out what a downloaded file is and does the right thing with it.
     *
     * <p>By contents, not by extension: a CurseForge modpack and an ordinary zip of somebody's
     * screenshots have the same name ending, and the difference between them is whether there is a
     * {@code manifest.json} inside.
     */
    private Component handle(Path file) {
        String name = file.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);

        if (lower.endsWith(".jar")) return takeJar(file, name);

        if (lower.endsWith(".mrpack")) {
            Modpack.Result result = Modpack.install(this.gameDir, file, null, "", Side.CLIENT,
                    ModpackInstaller.counter(line -> this.minecraft.execute(
                            () -> this.status = line), "worldpack.elsewhere.progress", name));
            return result.ok()
                    ? Component.translatable("worldpack.elsewhere.modpack", result.packName(),
                            result.fetched()).withStyle(ChatFormatting.GREEN)
                    : Component.literal(result.problem()).withStyle(ChatFormatting.RED);
        }

        if (lower.endsWith(".zip") && CurseForgeModpack.looksLikeOne(file)) {
            CurseForgeModpack.Result result = CurseForgeModpack.install(this.gameDir, file, "",
                    Credentials.curseForgeKey());
            if (!result.ok()) {
                return Component.literal(result.problem()).withStyle(ChatFormatting.RED);
            }
            if (result.unresolved() == 0) {
                return Component.translatable("worldpack.elsewhere.modpack", result.packName(),
                        result.fetched()).withStyle(ChatFormatting.GREEN);
            }
            // Said plainly, with the reason, because a pack that is missing most of its mods and
            // does not say so is worse than a refusal. And then followed up: the manifest's own
            // entries are carried through so the next screen can turn them into names and links.
            this.missing = result.missing();
            this.missingFor = result.packName();
            return Component.translatable(result.hadKey()
                                    ? "worldpack.elsewhere.cf_partial"
                                    : "worldpack.elsewhere.cf_nokey",
                            result.packName(), result.fetched(), result.unresolved())
                    .withStyle(ChatFormatting.YELLOW);
        }

        return Component.translatable("worldpack.elsewhere.ignored", name)
                .withStyle(ChatFormatting.DARK_GRAY);
    }

    /**
     * Copies a jar into {@code mods/}, switched off.
     *
     * <p>Copied rather than moved: the file in Downloads is the player's, and a mod that quietly
     * removes things from somebody's Downloads folder is a mod nobody should install. Written
     * straight to the disabled name, so there is no moment where an unaccounted-for jar is sitting
     * in the folder switched on.
     */
    private Component takeJar(Path file, String name) {
        Path target = this.gameDir.resolve("mods").resolve(name + ".disabled");
        try {
            Files.createDirectories(target.getParent());
            if (Files.exists(this.gameDir.resolve("mods").resolve(name)) || Files.exists(target)) {
                return Component.translatable("worldpack.elsewhere.have", name)
                        .withStyle(ChatFormatting.DARK_GRAY);
            }
            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (java.io.IOException e) {
            return Component.translatable("worldpack.elsewhere.failed", name)
                    .withStyle(ChatFormatting.RED);
        }

        // Read back off the disk, exactly as an install does - the ids of a jar are in the jar.
        List<String> ids = new ArrayList<>();
        for (ModJar jar : ModFolderScanner.scan(this.gameDir)) {
            if (jar.enabledFileName().equalsIgnoreCase(name)) ids.addAll(jar.modIds());
        }
        if (ids.isEmpty()) {
            return Component.translatable("worldpack.elsewhere.not_a_mod", name)
                    .withStyle(ChatFormatting.YELLOW);
        }
        NewJars.rememberInstalled(this.gameDir, List.of(name));
        return Component.translatable("worldpack.elsewhere.jar", name, String.join(", ", ids))
                .withStyle(ChatFormatting.GREEN);
    }

    /** What is left after a CurseForge modpack: numbers, until somebody looks them up. */
    private void showMissing() {
        if (this.missing.isEmpty()) return;
        this.minecraft.setScreen(new MissingModsScreen(this, this.missingFor, this.missing));
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        renderDirtBackground(g);
        super.render(g, mouseX, mouseY, partial);
        g.drawCenteredString(this.font, this.title, this.width / 2, 16, 0xFFFFFF);

        int y = 40;
        for (String line : new String[]{
                "worldpack.elsewhere.line1",
                "worldpack.elsewhere.line2",
                "worldpack.elsewhere.line3"}) {
            g.drawCenteredString(this.font, Component.translatable(line)
                    .withStyle(ChatFormatting.GRAY), this.width / 2, y, 0xFFFFFF);
            y += 12;
        }

        g.drawCenteredString(this.font, this.status, this.width / 2, y + 8, 0xFFFFFF);

        int logY = y + 28;
        for (Component line : this.log) {
            g.drawCenteredString(this.font, line, this.width / 2, logY, 0xFFFFFF);
            logY += 12;
        }
    }

    private static String urlEncode(String text) {
        return java.net.URLEncoder.encode(text, java.nio.charset.StandardCharsets.UTF_8);
    }
}
