package com.example.worldpack.client.screen;

import com.example.worldpack.WPConfig;
import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.JoinFix;
import com.example.worldpack.core.BuildHunt;
import com.example.worldpack.core.ChannelFingerprint;
import com.example.worldpack.core.Carriers;
import com.example.worldpack.core.Credentials;
import com.example.worldpack.core.CurseForge;
import com.example.worldpack.core.JoinPlan;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.DependencyChecker;
import com.example.worldpack.core.Issue;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.Side;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Neighbours;
import com.example.worldpack.core.Modrinth;
import com.example.worldpack.core.PackTransfer;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.Versions;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What to do about a server that would not let you in.
 *
 * <p>Opened from a button added to the loader's own rejection screen. Everything it decides comes
 * from {@link JoinPlan}; this file draws that and nothing more, which is the same split
 * {@code UiBuilder}/{@code UiActions} use on the server. Two renderers, one model, and the model is
 * never in the renderer.
 *
 * <h2>Two shapes of fix, and one of them is free</h2>
 *
 * <p>A rejection can mean "get these mods" or "drop these mods", and the second costs nothing at
 * all — see {@link JoinPlan.Rejection}. The screen says which one it is in the headline, because a
 * player told to fetch mods when the actual fix is to switch three off will go and fetch mods.
 *
 * <h2>The download is the only dangerous thing here, and it is treated that way</h2>
 *
 * <p>Tiers one and two touch nothing but this instance's own files: switching to a pack you made,
 * or building one out of jars already on the disk. They get a single button each and no ceremony,
 * because there is nothing to warn about.
 *
 * <p>The third fetches code off the internet, so:
 *
 * <ul>
 *   <li>the server <b>cannot supply a single byte</b> — every jar comes from Modrinth, verified
 *       against the hash Modrinth itself published (see {@link Modrinth});</li>
 *   <li>the mods that will be installed are listed <b>before</b> anything is pressed;</li>
 *   <li>it takes <b>two</b> presses, and the second one is behind a different, blunter warning than
 *       the first. One press is a decision; two presses is a decision somebody meant.</li>
 * </ul>
 */
public class JoinFixScreen extends Screen {

    private final Screen parent;

    /**
     * Not final, and that is the point.
     *
     * <p>An offer is a statement about what is on the disk, and this screen changes what is on the
     * disk. After a download the old offer still says "you are missing three mods" about three mods
     * that are now sitting in {@code mods/}, and the player is left staring at a stale screen whose
     * only button fetches what it has already fetched. Re-asked from {@link JoinFix#offer()}
     * whenever that could have changed.
     */
    private JoinPlan.Offer offer;

    /** Which press of the download button this is. Reset by anything else the player does. */
    private int confirmations;

    /** Where the title sits, and how tall a line of text is. */
    private static final int TOP = 22;
    private static final int LINE = 10;

    /** The body, wrapped to this window's width. Rebuilt by {@link #init()}, drawn by render. */
    private final List<FormattedCharSequence> lines = new ArrayList<>();

    /**
     * Mods that will come off beside the ones the server named, worked out once.
     *
     * <p>Cached deliberately. Finding these opens jars, and {@code body()} runs from {@code init()}
     * on every resize - answering it per frame would be a file-system read inside the render loop.
     */
    private List<String> collateral = List.of();

    /** What {@code mods/} held at the last {@link #init()}, for the same reason. */
    private List<ModJar> onDisk = List.of();

    /** Set while a worker is talking to Modrinth, so the buttons cannot be pressed twice. */
    private volatile boolean working;
    private volatile String status = "";
    private volatile List<Modrinth.Elsewhere> unavailable = List.of();
    private volatile boolean downloaded;

    /**
     * Mods that came from another instance on this computer rather than off the network.
     *
     * <p>Named on screen rather than counted in with the downloads. Where a mod came from is
     * something a player is entitled to know, and "copied from your other instance" is a different
     * fact from "fetched from Modrinth" - one of them the player already had.
     */
    private volatile List<String> borrowed = List.of();

    /**
     * Why the last press did not restart the game, in the loader's own terms.
     *
     * <p>Empty every other time. This screen's job is to end in a restart, so a press that does not
     * has to say what stopped it.
     */
    private volatile List<String> blocking = List.of();

    /**
     * Mods already on this computer that Modrinth says the downloads cannot run without.
     *
     * <p>Kept across the rebuild that follows a download, because the pack is not built until a
     * later press and nothing else on the way there knows about them - no jar in {@code mods/}
     * declares these, which is the entire reason they have to be carried by hand.
     */
    private volatile List<String> alsoEnable = List.of();

    /**
     * Dependencies this computer does not have, that Modrinth does, and that nobody has agreed to
     * fetch yet.
     *
     * <p>Held rather than acted on. The press that found these was "use the mods you already have",
     * which is the tier that promises to download nothing - so the answer is a button, not a
     * download. Cleared the moment they arrive or the plan changes.
     */
    private volatile List<Modrinth.Hit> needFirst = List.of();

    /** Which build press is waiting on {@link #needFirst}, so it can be finished afterwards. */
    private volatile boolean keepAfterDeps;

    public JoinFixScreen(Screen parent, JoinPlan.Offer offer) {
        this(parent, offer, JoinFix.currentAddress());
    }

    /**
     * The same, told which server this is about.
     *
     * <p>Worth passing explicitly from the server list, where there is no current connection to ask
     * and {@link JoinFix#currentAddress()} would answer with nothing - or, worse, with the last
     * server this client happened to be on.
     *
     * @param serverIp the address the fix is for, or empty when it is not for one
     */
    public JoinFixScreen(Screen parent, JoinPlan.Offer offer, String serverIp) {
        super(Component.literal("WorldPack"));
        this.parent = parent;
        this.offer = offer;
        this.serverIp = serverIp == null ? "" : serverIp;
    }

    /**
     * Where the player was trying to get to, so the restart can finish the journey.
     *
     * <p>Taken now rather than after the restart because it is only knowable now: the address comes
     * from the connection that just failed, and there is no connection on the other side of a
     * relaunch. See {@code LoadoutApplier#scheduleAndRejoin}.
     */
    private final String serverIp;

    /**
     * Applies the fix as soon as the screen opens, for a refusal on WorldPack's own rejoin. Only
     * the two tiers that download nothing: switching to a pack, or building one from jars already
     * here. If the build finds something must be downloaded after all, it stops and waits for a
     * press exactly as it would have done.
     */
    public JoinFixScreen applyingAutomatically() {
        this.autoApply = offer.tier() == JoinPlan.Tier.SWITCH_TO_PACK
                || offer.tier() == JoinPlan.Tier.BUILD_FROM_DISK;
        return this;
    }

    private boolean autoApply;

    /**
     * The fix screen for a refusal, applying itself when this was WorldPack's own rejoin and the
     * fix needs no downloads. See {@link JoinFix#takeAutoRejoin}.
     */
    public static JoinFixScreen forRefusal(Screen parent, JoinPlan.Offer offer, String address) {
        JoinFixScreen fix = new JoinFixScreen(parent, offer, address);
        boolean downloadsNothing = offer.tier() == JoinPlan.Tier.SWITCH_TO_PACK
                || offer.tier() == JoinPlan.Tier.BUILD_FROM_DISK;
        if (JoinFix.takeAutoRejoin() && downloadsNothing && address != null && !address.isBlank()) {
            if (JoinFix.mayAutoFix(address)) {
                JoinFix.countAutoFix(address);
                com.example.worldpack.WorldPackMod.LOGGER.info("The rejoin to {} was refused "
                        + "again; applying the fix automatically ({})", address, offer.tier());
                return fix.applyingAutomatically();
            }
            com.example.worldpack.WorldPackMod.LOGGER.warn("Not fixing {} automatically again: "
                    + "several fixes in a row have not got this client in. Waiting for a press.",
                    address);
        }
        return fix;
    }

    @Override
    protected void init() {
        if (autoApply) {
            autoApply = false;
            status = "Fixing it automatically - nothing needs downloading.";
            if (offer.tier() == JoinPlan.Tier.SWITCH_TO_PACK) {
                this.minecraft.execute(this::switchToPack);
            } else {
                this.minecraft.execute(() -> buildFromDisk(false));
            }
        }
        // Wrapped once, here, and drawn from the result. The download tier's warning is seven lines
        // of prose whose length depends on the mod names in it, so a fixed button position is a
        // button sitting on top of a sentence at some window size or other - which is exactly what
        // it did.
        // Before body(), which reads it. Recomputed here rather than in the constructor because
        // a download changes what is on the disk and therefore what would break.
        this.onDisk = ModFolderScanner.scan(WorldPackMod.gameDir());
        this.collateral = JoinPlan.collateral(JoinFix.rejection(), onDisk);

        lines.clear();
        for (Component paragraph : body()) {
            lines.addAll(this.font.split(paragraph, this.width - 60));
        }

        // The build tier offers two, so the floor has to be one row lower for it. Worked out
        // rather than assumed: the last version assumed one, and a second button would have gone
        // off the bottom of a short window.
        int buttons = offer.tier() == JoinPlan.Tier.BUILD_FROM_DISK ? 2 : 1;
        // The dependency button, when there is one, sits above the rest and takes a row of its own.
        if (!needFirst.isEmpty()) buttons++;
        // And the way out of a download that cannot finish.
        if (canTryAnyway()) buttons++;
        if (offer.tier() == JoinPlan.Tier.VERSION_CLASH && !canHunt()) buttons--;
        int y = TOP + LINE + 6 + lines.size() * LINE + 10;
        // Never off the bottom: a very long list scrolls off rather than pushing the only way out
        // of this screen past the edge of the window.
        y = Math.min(y, this.height - 30 - 24 * buttons);

        // Before the tier's own buttons, because it is the one that has to be pressed first.
        // A player looking at "these are missing" should not have to find the offer to get them
        // underneath the offer that cannot work without them.
        if (!needFirst.isEmpty()) {
            addRenderableWidget(Button.builder(
                    working ? Component.literal("Working...").withStyle(ChatFormatting.GRAY)
                            : Component.literal("Download " + needFirst.size()
                                    + " needed mod(s) from Modrinth and carry on"),
                    b -> getDependencies())
                    .bounds(this.width / 2 - 155, y, 310, 20).build());
            y += 24;
        }

        switch (offer.tier()) {
            case SWITCH_TO_PACK -> addRenderableWidget(Button.builder(
                    Component.literal("Switch to '" + offer.pack().name + "' and restart"),
                    b -> switchToPack()).bounds(this.width / 2 - 155, y, 310, 20).build());

            case BUILD_FROM_DISK -> {
                // Two takes on the same pack, and the difference is only whether it is written to
                // the pack list. Both restart into exactly the same set of jars.
                addRenderableWidget(Button.builder(
                        Component.literal(buildLabel() + " and keep it"),
                        b -> buildFromDisk(true))
                        .bounds(this.width / 2 - 155, y, 310, 20).build());
                addRenderableWidget(Button.builder(
                        Component.literal("Just to join this server - do not keep a pack")
                                .withStyle(ChatFormatting.GRAY),
                        b -> buildFromDisk(false))
                        .bounds(this.width / 2 - 155, y + 24, 310, 20).build());
            }

            case NEEDS_DOWNLOAD -> {
                addRenderableWidget(Button.builder(
                        downloadLabel(), b -> download())
                        .bounds(this.width / 2 - 155, y, 310, 20).build());
                // Under the download, never above it. Getting the mods is still the answer that
                // works; this is the answer for when it cannot be had.
                if (canTryAnyway()) {
                    addRenderableWidget(Button.builder(
                            Component.literal("Try anyway with the " + offer.have().size()
                                    + " mod(s) you have").withStyle(ChatFormatting.YELLOW),
                            b -> buildFromDisk(false))
                            .bounds(this.width / 2 - 155, y + 24, 310, 20).build());
                }
            }

            case VERSION_CLASH -> {
                // Not "switch them off" and not "download them again" - those are the two halves of
                // the loop. This one identifies the build the server runs and fetches that.
                if (canHunt()) {
                    addRenderableWidget(Button.builder(
                            working ? Component.literal("Working...").withStyle(ChatFormatting.GRAY)
                                    : Component.literal("Find the builds this server runs and get "
                                            + "them").withStyle(ChatFormatting.GREEN),
                            b -> hunt()).bounds(this.width / 2 - 155, y, 310, 20).build());
                }
            }

            case NOTHING_TO_DO -> {
                // No button at all. An offer with nothing in it is a screen that should not have
                // been opened, and inventing something for the player to press would be worse.
            }
        }

        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
                .bounds(this.width / 2 - 155, y + 24 * buttons, 310, 20).build());
    }

    /**
     * Whether the player is allowed to go ahead without everything the server asked for.
     *
     * <h2>Why there has to be a way past this tier</h2>
     *
     * <p>The download tier used to be a door with one handle: get the missing mods, or press Back.
     * That is the right shape while the mods are gettable, and the wrong shape the moment they are
     * not - and they are not, more often than the design assumed. A mod bundled inside another jar
     * has no project of its own to fetch ({@link #stillMissing} explains the case at length); a
     * mod on neither Modrinth nor CurseForge cannot be found by any code here; a search can come
     * back with the wrong jar and have it deleted underneath it ({@link #wrongMod}). All three end
     * at the same screen, reading "0 mod(s) downloaded", with the only button offering to do the
     * download again.
     *
     * <p>So after an attempt has been made, the second button appears: build the pack out of what
     * is actually on the disk and restart into it. It is exactly tier two's action taken at tier
     * three, and it is worth having even though it may not work, because <b>this code cannot tell
     * whether it will</b>. The ids it could not find may be riding inside jars that did arrive, in
     * which case the join succeeds; or they may be genuinely absent, in which case the server
     * refuses again and the player is back here having lost a restart. That is the player's call to
     * make and not this screen's, and the text above the button says which of the two it is
     * hoping for.
     *
     * <p>Only after {@code downloaded}, though. Offered before the download it would read as the
     * cheap option and be pressed instead of the one that works.
     *
     * <p>It builds without keeping: a pack assembled from a set known to be short of something is
     * not one to write into the pack list and offer again later. If it turns out to work, tier two
     * offers to keep it on the next visit, by which time nothing is missing.
     */
    private boolean canTryAnyway() {
        return offer.tier() == JoinPlan.Tier.NEEDS_DOWNLOAD && downloaded && !working;
    }

    /**
     * Says what the button will actually do, which is not the same thing in both directions.
     *
     * <p>A fragment, not a sentence: both build buttons finish it differently.
     */
    private String buildLabel() {
        if (offer.isTrimOnly()) {
            return "Turn off " + offer.remove().size() + " mod(s)";
        }
        if (offer.remove().isEmpty()) {
            return "Use the " + offer.have().size() + " mod(s) you already have";
        }
        return "Add " + offer.have().size() + ", remove " + offer.remove().size();
    }

    private Component downloadLabel() {
        if (working) return Component.literal("Working...").withStyle(ChatFormatting.GRAY);
        if (confirmations == 0) {
            return Component.literal("Get " + offer.absent().size()
                    + " missing mod(s) from Modrinth");
        }
        return Component.literal("I understand - download and install them")
                .withStyle(ChatFormatting.RED);
    }

    // ------------------------------------------------------------------ tier one

    private void switchToPack() {
        Path gameDir = WorldPackMod.gameDir();
        List<ModJar> jars = ModFolderScanner.scan(gameDir);
        // The same call a switch from the pack list makes. One relaunch, and the helper does the
        // renames once this process is gone.
        if (wouldNotStart(offer.pack(), jars)) return;
        restartInto(gameDir, offer.pack(), jars);
    }

    /**
     * Restarts into the pack and back to the server, or says why not.
     *
     * <p>A refusal has two very different causes, and both used to be reported as "nothing would
     * change": the restart really would load the same mods, or the pack needs a loader version that
     * is not installed. The second has a reason to show and, usually, a button that fixes it - the
     * same screens a switch from the pack list opens, which then run this again.
     */
    private void restartInto(Path gameDir, LoadoutProfile pack, List<ModJar> jars) {
        if (LoadoutApplier.scheduleAndRejoin(gameDir, pack, serverIp, jars,
                () -> this.minecraft.stop())) {
            return;
        }
        if (LoadoutApplier.lastRefusal == null) {
            nothingWouldChange();
            return;
        }
        working = false;
        status = "Not restarted yet.";
        blocking = List.of(LoadoutApplier.lastRefusal);
        WorldPackScreen.showRefusal(this, () -> restartInto(gameDir, pack,
                ModFolderScanner.scan(gameDir)));
    }

    /**
     * Said instead of restarting, when the restart would load exactly what is running now.
     *
     * <p>The server refused this mod set, and restarting into the same mod set gets the same
     * refusal. That used to happen anyway - "0 jar(s) to rename", restart, rejoin, the same screen -
     * and a player could go round it as often as they pressed the button.
     */
    private void nothingWouldChange() {
        working = false;
        blocking = List.of("Restarting would load exactly the mods that are running now, so the "
                + "server would refuse the same way again.",
                "What it objects to is probably a different build of a mod you already have, "
                + "or a mod another one here needs and cannot be turned off.");
        status = "Not restarting: nothing would change.";
        rebuild();
    }

    // ------------------------------------------------------------------ tier two

    /**
     * Builds the pack and restarts into it, either keeping it or not.
     *
     * <p>The two presses differ by one line, and deliberately: whether a pack is written to the
     * pack list has nothing to do with which jars the next launch runs. The plan on disk carries
     * the renames, so a pack that was never saved boots exactly the same set as one that was.
     *
     * <p>Not saving is the honest option for a server somebody is trying once. A pack list that
     * fills up with "Server pack 4" every time a player looks at a server is a pack list nobody
     * uses, and {@link JoinPlan#buildFor} promises a proposal rather than a pack for that reason.
     * The cost is that afterwards no saved pack matches the disk, so the pack list will show
     * nothing as loaded until the player picks one - which is true, and better said than hidden.
     *
     * @param keep whether to write the pack to the pack list
     */
    private void buildFromDisk(boolean keep) {
        if (working) return;
        working = true;
        status = "Checking what these mods need...";
        rebuild();

        // On a worker, because it asks Modrinth. The press is the explicit action that permits
        // that; nothing here reaches the network until somebody has pressed something.
        Thread worker = new Thread(() -> {
            Path gameDir = WorldPackMod.gameDir();
            List<ModJar> jars = ModFolderScanner.scan(gameDir);
            List<String> shortOf = new ArrayList<>();
            List<String> switchOn = requirements(jars, shortOf);

            // Built here rather than on the other side of the hand-off. JoinPlan.buildFor opens
            // and reads the classes of every jar the pack turns on - see
            // MixinLinks.undeclared - and a second of that on the render thread is a frozen window.
            LoadoutProfile pack = null;
            if (shortOf.isEmpty() && needFirst.isEmpty()) {
                pack = JoinPlan.buildFor(freeName(gameDir), JoinFix.rejection(), jars,
                        JoinFix.versions());
                // What Modrinth said was required and no manifest here admits to. Added after the
                // plan rather than inside it, because JoinPlan reads jars and this came off the
                // network.
                pack.enabledMods.addAll(switchOn);
            }
            // The repair too: it asks Modrinth and downloads, which froze the game for seconds
            // when it ran after the hand-off.
            List<ModJar> ready = pack == null ? jars : repair(pack, jars);
            LoadoutProfile built = pack;
            this.minecraft.execute(() -> finishBuild(keep, gameDir, ready, built, shortOf));
        }, "worldpack-join-build");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * What Modrinth says the server's mods need, for a fix that is downloading nothing.
     *
     * <h2>Why a press that fetches nothing still asks the network</h2>
     *
     * <p>Because a jar's manifest is not the whole truth and this is the path that used to believe
     * it was. Creeper Overhaul's {@code neoforge.mods.toml} declares geckolib and resourcefulconfig;
     * Modrinth's dependency list for the same build declares those <b>and resourcefullib</b>. With
     * every jar already downloaded there is nothing to fetch, so the old version of this method did
     * not exist, the pack was built from manifests alone, and the client died constructing Creeper
     * Overhaul on a class from the library nobody had switched on.
     *
     * <p>The download path learned this in {@link Modrinth#alsoNeeded}. This path has exactly the
     * same problem and had none of the answer, because "nothing to download" was being read as
     * "nothing to find out".
     *
     * @param shortOf filled in with what is required and is not on this computer at all - which
     *                this press cannot solve, and must not pretend to
     * @return mod ids on this disk that have to be in the pack
     */
    private List<String> requirements(List<ModJar> jars, List<String> shortOf) {
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        List<Modrinth.Hit> known = new ArrayList<>();
        // Four at a time: one lookup is one request or several, they share nothing, and one after
        // another took over a minute for two dozen mods. Four stays well inside Modrinth's limit,
        // and Modrinth.get waits out a 429 rather than reading it as "not found".
        List<String> ids = List.copyOf(offer.have());
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                Math.max(1, Math.min(4, ids.size())), r -> {
                    Thread t = new Thread(r, "worldpack-join-lookup");
                    t.setDaemon(true);
                    return t;
                });
        try {
            List<java.util.concurrent.Future<Modrinth.Hit>> answers = new ArrayList<>();
            for (String modId : ids) {
                answers.add(pool.submit(() -> {
                    Modrinth.Hit hit = Modrinth.resolveById(modId, loader, minecraft,
                            JoinFix.wanted(modId), JoinFix.naming(modId));
                    status = "Asking Modrinth what the server's mods need (" + done.incrementAndGet()
                            + "/" + ids.size() + ")...";
                    rebuild();
                    return hit;
                }));
            }
            // In the server's order, whatever order they finished in.
            for (java.util.concurrent.Future<Modrinth.Hit> answer : answers) {
                try {
                    Modrinth.Hit hit = answer.get();
                    if (hit != null) known.add(hit);
                } catch (java.util.concurrent.ExecutionException e) {
                    WorldPackMod.LOGGER.warn("A Modrinth lookup failed: {}", e.getCause().toString());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        if (known.isEmpty()) return List.of(alsoEnable.toArray(new String[0]));

        List<String> unresolved = new ArrayList<>();
        Modrinth.Needed needed = Modrinth.alsoNeeded(known, jars, loader, minecraft, unresolved);
        // Obtainable and not obtainable are different answers and used to share a list. One of
        // them is a button and the other is a sentence, and merging them meant the button could
        // not exist.
        needFirst = needed.download();
        shortOf.addAll(unresolved);

        List<String> out = new ArrayList<>(alsoEnable);
        for (String id : needed.enable()) {
            if (!out.contains(id)) out.add(id);
        }
        return out;
    }

    /** The half that touches the game, back on the thread that is allowed to. */
    private void finishBuild(boolean keep, Path gameDir, List<ModJar> jars, LoadoutProfile pack,
                             List<String> shortOf) {
        working = false;
        if (!shortOf.isEmpty()) {
            // Named as required and not on Modrinth either. Nothing here can fix this one, so it is
            // said plainly rather than restarted into: this is the failure that locks a client out
            // of its own title screen, and WorldPack cannot undo it from inside the game.
            blocking = List.of("These are needed and could not be found on Modrinth: "
                    + String.join(", ", shortOf));
            status = "Not restarting: something needed is missing.";
            rebuild();
            return;
        }
        if (!needFirst.isEmpty()) {
            // Missing, and obtainable. The press that got here promised no downloads, so this is
            // where that press stops and a different one starts - named, counted, and the player's
            // to make.
            keepAfterDeps = keep;
            List<String> names = new ArrayList<>();
            for (Modrinth.Hit hit : needFirst) names.add(hit.fileName());
            blocking = List.of("Needed and not on this computer: " + String.join(", ", names),
                    "Modrinth has all of them. The button above gets them and then carries on.");
            status = "One more step.";
            rebuild();
            return;
        }

        if (pack == null) return;
        // Already repaired on the worker. Before it is saved as well as before the restart. A proposal that cannot start is not
        // one to write into the pack list and leave behind for somebody to switch to later.
        if (wouldNotStart(pack, jars)) return;
        // Saved here and not before: this is the press that means "yes, keep this". Up to this
        // point the pack existed only as a proposal, which is what JoinPlan.buildFor promises.
        if (keep) Storage.saveProfile(gameDir, pack);
        restartInto(gameDir, pack, jars);
    }

    /**
     * Makes a pack startable, by fetching what it is short of and dropping what it cannot have.
     *
     * <h2>The dead end this replaces</h2>
     *
     * <p>A pack built to join a server contains every mod the player already runs, and some of
     * those can be broken in ways that have nothing to do with the server: a mod whose library was
     * never installed, a jar left behind by a pack that was deleted. {@link #wouldNotStart} found
     * them, correctly refused to restart, and left the player on a screen saying
     * "CosmeticArmorReworkedForked needs architectury" with no button that gets architectury. The
     * fix screen had become a screen that describes the problem, which is the one thing this mod is
     * not for.
     *
     * <p>So, in order:
     *
     * <ol>
     *   <li><b>Fetch what is missing.</b> Both of the libraries in that example are on Modrinth
     *       under a project whose jar declares exactly that id, and every download here is the
     *       ordinary one: Modrinth only, hash-checked, parked on arrival, checked afterwards for
     *       the id it was fetched for. A bundled library is looked for inside its carrier, the same
     *       as anywhere else - see {@link Carriers}.</li>
     *   <li><b>Drop what is still broken.</b> A mod whose required library cannot be found will not
     *       load whatever anybody does, so it comes out of the pack rather than out of the plan.
     *       Repeated until nothing changes, because a mod dropped now can be the reason the next
     *       one has to go.</li>
     * </ol>
     *
     * <p>Nothing is deleted and nothing is switched off outside this pack - the jar stays exactly
     * where it is, and the packs the player made are untouched. What is dropped is named on screen,
     * because a mod quietly missing from a pack is how somebody spends an evening wondering where
     * their armour cosmetics went.
     *
     * <p>A mod that cannot be dropped - a library, which is always on whatever a pack says - ends
     * the loop instead of spinning it. {@link #wouldNotStart} then refuses as it always did, which
     * is the right answer for a case nothing here can mend.
     *
     * @return the folder as it now is, since fetching may have added to it
     */
    private List<ModJar> repair(LoadoutProfile pack, List<ModJar> jars) {
        Map<String, java.util.Set<String>> gaps =
                DependencyChecker.missingRequired(pack, jars, Side.CLIENT);
        if (gaps.isEmpty()) return jars;

        java.util.Set<String> wanted = new java.util.LinkedHashSet<>();
        for (java.util.Set<String> ids : gaps.values()) wanted.addAll(ids);
        // Never what the server refuses. A mod left in the pack that needs one of those cannot
        // come along: fetching its library back would rebuild the very set the server just
        // turned away (and Sable beside Sodium is a pack that does not even start). It is dropped
        // below instead, and said so.
        java.util.Set<String> refused = new java.util.HashSet<>();
        for (String id : JoinFix.rejection().extra()) refused.add(id.toLowerCase(java.util.Locale.ROOT));
        wanted.removeIf(id -> refused.contains(id.toLowerCase(java.util.Locale.ROOT)));

        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();
        Path mods = WorldPackMod.gameDir().resolve("mods");
        // The instance next door first, here as everywhere else on this screen.
        List<String> outstanding = new ArrayList<>(wanted);
        List<String> got = new ArrayList<>(borrow(WorldPackMod.gameDir(), outstanding,
                Map.of()));
        for (String id : outstanding) {
            status = "Getting " + id + ", which one of your mods needs...";
            rebuild();
            Modrinth.Hit hit = Modrinth.resolveById(id, loader, minecraft, null, JoinFix.naming(id));
            if (hit == null) {
                for (String project : Carriers.projectsFor(id)) {
                    List<Modrinth.Hit> builds = Modrinth.buildsOf(project, loader, minecraft, 1);
                    if (!builds.isEmpty()) {
                        hit = builds.get(0);
                        break;
                    }
                }
            }
            if (hit == null) continue;
            Path target = mods.resolve(hit.fileName() + ".disabled");
            if (Modrinth.download(hit, target) != null) continue;
            ModJar arrived = ModFolderScanner.readOne(target);
            if (arrived == null || !arrived.provides(id)) {
                // Said out loud. This threw away the right file for a year of afternoons: Kotlin
                // For Forge downloads correctly, carries its mod id in a nested jar, and was read
                // as declaring nothing - so it was deleted here, without a word, and the player was
                // told the mod could not be found. A deletion nobody can see is a bug nobody can
                // find.
                WorldPackMod.LOGGER.warn("Deleted {}: it was fetched for '{}' and does not provide "
                        + "it (it provides {}).", hit.fileName(), id,
                        arrived == null ? "nothing readable" : arrived.modIds());
                try {
                    java.nio.file.Files.deleteIfExists(target);
                } catch (java.io.IOException e) {
                    WorldPackMod.LOGGER.debug("Could not delete {}: {}", target, e.toString());
                }
                continue;
            }
            learn(target, hit.projectId());
            pack.enabledMods.addAll(arrived.modIds());
            got.add(id);
        }

        List<ModJar> now = got.isEmpty() ? jars : ModFolderScanner.scan(WorldPackMod.gameDir());
        if (!got.isEmpty()) {
            // What was fetched or copied has to be in the pack as well as on the disk, or the
            // check below finds the same gap it just filled.
            for (ModJar jar : now) {
                if (jar.modIds().stream().anyMatch(got::contains)) {
                    pack.enabledMods.addAll(jar.modIds());
                }
            }
        }
        List<String> dropped = new ArrayList<>();
        List<String> serverSide = new ArrayList<>();
        for (int round = 0; round < 64; round++) {
            gaps = DependencyChecker.missingRequired(pack, now, Side.CLIENT);
            if (gaps.isEmpty()) break;
            boolean moved = false;
            for (Map.Entry<String, java.util.Set<String>> gap : gaps.entrySet()) {
                String needing = gap.getKey();
                if (!pack.enabledMods.remove(needing)) continue;
                boolean becauseRefused = gap.getValue().stream()
                        .anyMatch(id -> refused.contains(id.toLowerCase(java.util.Locale.ROOT)));
                (becauseRefused ? serverSide : dropped).add(needing);
                moved = true;
            }
            // Nothing left that a pack can decide. wouldNotStart says so properly.
            if (!moved) break;
        }

        List<String> said = new ArrayList<>();
        if (!got.isEmpty()) {
            said.add("Downloaded because your own mods need them: " + String.join(", ", got));
        }
        if (!serverSide.isEmpty()) {
            said.add("Left out of this pack, because they need mods this server refuses: "
                    + String.join(", ", serverSide));
        }
        if (!dropped.isEmpty()) {
            said.add("Left out of this pack, because what they need could not be found: "
                    + String.join(", ", dropped));
        }
        if (!said.isEmpty()) {
            blocking = said;
            WorldPackMod.LOGGER.info("Repairing the pack before restarting: {}", said);
        }
        return now;
    }

    /**
     * Whether this pack would fail in mod loading, asked before the game is asked to restart.
     *
     * <h2>The loop this exists to break</h2>
     *
     * <p>A pack that names a mod whose required dependency is not installed does not "start badly".
     * It does not start at all - the loader resolves dependencies <b>before it constructs any
     * mod</b>, so WorldPack is not running when it fails, {@code Rollback} never counts an attempt,
     * and the automatic recovery that exists for exactly this situation cannot fire. The player is
     * left with a client that crashes on the way to the title screen and no way back in except
     * renaming jars by hand.
     *
     * <p>That happened. A server asked for Creeper Overhaul, it was fetched without
     * {@code resourcefulconfig}, and the client was locked out until a jar was renamed from outside
     * the game. Every part of the fix worked; the last step was a restart into a set nothing had
     * checked.
     *
     * <p>So it is checked here, on the near side of the restart, where there is still a screen to
     * put the answer on. {@link DependencyChecker} is the same code the pack editor and the server
     * already use before switching - the client join path was the one place that never asked it.
     *
     * <p><b>Nothing is disabled and nothing is silently dropped.</b> The mods stay exactly as
     * chosen; the restart is what does not happen. Which mod is short of what is a thing a player
     * can act on - the download button is still there, and so is the pack it was going to build.
     */
    private boolean wouldNotStart(LoadoutProfile pack, List<ModJar> jars) {
        List<Issue> issues = DependencyChecker.check(pack, jars, null, Side.CLIENT);
        if (!DependencyChecker.hasBlocking(issues)) {
            blocking = List.of();
            return false;
        }
        List<String> said = new ArrayList<>();
        for (Issue issue : issues) {
            if (issue.severity() == Issue.Severity.BLOCKING) said.add(issue.message());
        }
        blocking = said;
        status = "Not restarting: this would not have started.";
        WorldPackMod.LOGGER.warn("Refusing to restart into '{}': {}", pack.name, said);
        rebuild();
        return true;
    }

    /**
     * Fetches the dependencies the build press turned up, then finishes that press.
     *
     * <p>Parked on arrival like everything else this screen downloads, and then straight back into
     * {@link #buildFromDisk} with the answer the player already gave. Making them press the same
     * build button a second time would be asking a question that has been answered - they said
     * which build they wanted before any of this was known.
     *
     * <p>No second confirmation. The seven lines of warning belong to the tier that downloads mods
     * the player has never heard of from a list a server sent; this is a library that a mod they
     * already chose cannot run without, named on screen, at the count shown on the button.
     */
    private void getDependencies() {
        if (working || needFirst.isEmpty()) return;
        working = true;
        status = "Downloading " + needFirst.size() + " needed mod(s)...";
        rebuild();

        Thread worker = new Thread(() -> {
            Path modsDir = WorldPackMod.gameDir().resolve("mods");
            List<Modrinth.Elsewhere> failures = new ArrayList<>();
            int done = 0;
            for (Modrinth.Hit hit : needFirst) {
                status = "Downloading " + hit.fileName() + " (" + (++done) + " of "
                        + needFirst.size() + ")";
                String problem = Modrinth.download(hit, modsDir.resolve(hit.fileName()
                        + ".disabled"));
                if (problem != null) {
                    WorldPackMod.LOGGER.warn("Download failed: {}", problem);
                    failures.add(new Modrinth.Elsewhere(hit.fileName(), List.of(), hit.sha1()));
                }
            }
            boolean keep = keepAfterDeps;
            needFirst = List.of();
            working = false;
            this.minecraft.execute(() -> {
                if (!failures.isEmpty()) {
                    unavailable = failures;
                    downloaded = true;
                    status = "Some of those did not download.";
                    blocking = List.of();
                    rebuild();
                    return;
                }
                blocking = List.of();
                status = "";
                // Round two, over a disk that now has them. It finds nothing missing and goes
                // through to the restart, which is what the player pressed for in the first place.
                buildFromDisk(keep);
            });
        }, "worldpack-join-deps");
        worker.setDaemon(true);
        worker.start();
    }

    private static String freeName(Path gameDir) {
        String base = "Server pack";
        List<LoadoutProfile> packs = Storage.loadProfiles(gameDir);
        for (int n = 1; n < 500; n++) {
            String candidate = n == 1 ? base : base + " " + n;
            boolean taken = packs.stream().anyMatch(p -> p.name.equalsIgnoreCase(candidate));
            if (!taken) return candidate;
        }
        return base + " " + System.currentTimeMillis();
    }

    // ---------------------------------------------------------------- tier three

    private void download() {
        if (working) return;
        if (confirmations == 0) {
            // The first press only changes what the button says. Nothing is fetched, nothing is
            // written, and the warning below turns blunt.
            confirmations = 1;
            rebuild();
            return;
        }

        working = true;
        status = "Asking Modrinth about " + offer.absent().size() + " mod(s)...";
        rebuild();

        // Off the render thread, always. Every Modrinth call blocks on a socket, and a frozen title
        // screen is indistinguishable from a crash.
        Thread worker = new Thread(this::fetch, "worldpack-join-download");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Takes what is missing from another instance on this computer, when one has it.
     *
     * <p>The first thing tried and the best answer there is: no search, no download, no guess about
     * which build, and nothing trusted that the player did not already have. See {@link Neighbours}
     * for where it looks and what it will not touch.
     *
     * <p>Whatever it finds is removed from the list the network is then asked about, so a mod is
     * never fetched twice and the count on screen is the truth.
     *
     * @param wanted   mod ids still needed; entries that were copied are removed from it
     * @param versions the versions the server runs, to copy no other; empty takes any
     * @return the ids that came from another instance
     */
    private List<String> borrow(Path gameDir, List<String> wanted, Map<String, String> versions) {
        if (wanted.isEmpty()) return List.of();
        status = "Looking in your other instances...";
        rebuild();
        Map<String, Path> here = Neighbours.find(gameDir, wanted,
                PackTransfer.Platform.current().loader(),
                PackTransfer.Platform.current().minecraft(),
                DependencyChecker::satisfies, versions);
        if (here.isEmpty()) return List.of();

        List<String> got = new ArrayList<>();
        for (Map.Entry<String, Path> entry : here.entrySet()) {
            status = "Copying " + entry.getValue().getFileName() + " from another instance...";
            if (Neighbours.copyIn(gameDir, entry.getValue()) == null) continue;
            got.add(entry.getKey());
            wanted.remove(entry.getKey());
        }
        if (!got.isEmpty()) {
            WorldPackMod.LOGGER.info("Copied {} mod(s) from other instances on this computer: {}",
                    got.size(), got);
        }
        return got;
    }

    private void fetch() {
        Path gameDir = WorldPackMod.gameDir();
        Path modsDir = gameDir.resolve("mods");
        String loader = PackTransfer.Platform.current().loader();
        String minecraft = PackTransfer.Platform.current().minecraft();

        // From the global file, never from this instance's config - see core/Credentials.
        String key = Credentials.curseForgeKey();

        List<Modrinth.Elsewhere> notThere = new ArrayList<>();
        Map<String, Modrinth.Hit> toGet = new LinkedHashMap<>();
        Map<String, CurseForge.Hit> toGetElsewhere = new LinkedHashMap<>();

        // The disk before the network, always. A mod id is not a project name and nothing maps
        // between them - pipeorgans is published as "Create: Sound of Steam" - so a search can fail
        // completely for a mod the player already has in the instance next door. Copying it is
        // free, needs no lookup, and gets the build that pack actually runs rather than the newest.
        List<String> stillAbsent = new ArrayList<>(offer.absent());
        // The server's version or nothing: any other would be copied and still be missing.
        List<String> copied = new ArrayList<>(borrow(gameDir, stillAbsent,
                Versions.byModId(JoinFix.versions())));
        List<String> nowhere = new ArrayList<>();

        for (String modId : stillAbsent) {
            status = "Looking up " + modId + "...";
            // Null unless a server was actually asked; see JoinFix.wanted.
            String wanted = JoinFix.wanted(modId);
            Modrinth.Hit hit = Modrinth.resolveById(modId, loader, minecraft, wanted,
                    JoinFix.naming(modId));
            if (hit != null) {
                toGet.put(modId, hit);
                continue;
            }
            // Modrinth first, always. It answers by file hash elsewhere in the mod, it needs no
            // credential, and a mod that is on both is better fetched from the one this code can
            // check hardest. CurseForge is only asked about what Modrinth does not have, and only
            // when the player has put a key of their own in the config.
            CurseForge.Hit other = CurseForge.resolveById(modId, loader, minecraft, key, wanted);
            if (other != null) {
                toGetElsewhere.put(modId, other);
                continue;
            }
            // Neither site has it, and for a bundled mod neither site ever will: it is not
            // published anywhere on its own. The thing to fetch is whatever carries it. See
            // Carriers - and note that this is still a mod the server asked for, arriving inside
            // the jar its own author ships it in, checked afterwards for the id it was fetched
            // for like every other download here.
            Modrinth.Hit carrier = null;
            for (String project : Carriers.projectsFor(modId)) {
                status = "Looking for what carries " + modId + "...";
                List<Modrinth.Hit> builds = Modrinth.buildsOf(project, loader, minecraft, 1);
                if (builds.isEmpty()) continue;
                carrier = builds.get(0);
                WorldPackMod.LOGGER.info("{} is not published on its own; fetching {} which "
                        + "carries it.", modId, carrier.fileName());
                break;
            }
            if (carrier != null) toGet.put(modId, carrier);
            else nowhere.add(modId);
        }

        // No site has these. Another version from the instance next door is better than nothing,
        // and the screen says which version it is.
        copied.addAll(borrow(gameDir, nowhere, Map.of()));
        for (String modId : nowhere) {
            notThere.add(new Modrinth.Elsewhere(null, List.of(modId), "", JoinFix.naming(modId)));
        }

        // What those mods need. Asked before anything is written, so the count the player is
        // about to watch is the real one - and asked of Modrinth rather than of the server, which
        // never mentioned these at all.
        if (!toGet.isEmpty()) {
            status = "Checking what those mods need...";
            rebuild();
            List<String> unobtainable = new ArrayList<>();
            List<ModJar> here = ModFolderScanner.scan(gameDir);
            Modrinth.Needed needed =
                    Modrinth.alsoNeeded(toGet.values(), here, loader, minecraft, unobtainable);
            for (Modrinth.Hit extra : needed.download()) {
                // Keyed by file name: a dependency arrives as a project and a jar, and no mod id
                // was ever involved. The key is only what a failure would be reported under.
                toGet.putIfAbsent(extra.fileName(), extra);
            }
            alsoEnable = needed.enable();
            for (String name : unobtainable) {
                notThere.add(new Modrinth.Elsewhere(null, List.of(name), ""));
            }
        }

        int done = 0;
        List<String> failed = new ArrayList<>();
        for (Map.Entry<String, Modrinth.Hit> entry : toGet.entrySet()) {
            Modrinth.Hit hit = entry.getValue();
            status = "Downloading " + hit.fileName() + " (" + (++done) + " of " + toGet.size() + ")";
            // Parked on arrival, exactly as an import is. Nothing this screen fetches changes what
            // the game loads until a pack switch says so.
            Path target = modsDir.resolve(hit.fileName() + ".disabled");
            String problem = Modrinth.download(hit, target);
            // Two failures that have to be reported under different names. A download that broke is
            // reported under the file that broke; a jar that turned out to be the wrong mod is not
            // reported under its own name at all, because that name is the answer this code got
            // wrong. Listing the deleted jar tells the player to go and find a file that was never
            // what they needed - which is what the last version did.
            boolean wrong = false;
            if (problem == null) {
                problem = wrongMod(target, entry.getKey());
                wrong = problem != null;
                if (problem == null) learn(target, hit.projectId());
            }
            if (problem != null) {
                failed.add(problem);
                notThere.add(new Modrinth.Elsewhere(wrong ? null : hit.fileName(),
                        List.of(entry.getKey()), hit.sha1(), JoinFix.naming(entry.getKey())));
            }
        }

        for (Map.Entry<String, CurseForge.Hit> entry : toGetElsewhere.entrySet()) {
            CurseForge.Hit hit = entry.getValue();
            status = "Downloading " + hit.fileName() + " from CurseForge (" + (++done) + " of "
                    + (toGet.size() + toGetElsewhere.size()) + ")";
            Path target = modsDir.resolve(hit.fileName() + ".disabled");
            String problem = CurseForge.download(hit, target);
            if (problem != null) {
                failed.add(problem);
                notThere.add(new Modrinth.Elsewhere(hit.fileName(), List.of(entry.getKey()), ""));
            }
        }

        unavailable = notThere;
        downloaded = true;
        working = false;
        borrowed = copied;
        status = toGet.size() + toGetElsewhere.size() - failed.size() + " mod(s) downloaded"
                + (copied.isEmpty() ? "." : ", " + copied.size() + " copied from another instance.");
        for (String problem : failed) WorldPackMod.LOGGER.warn("Download failed: {}", problem);

        rebuild();
    }

    /**
     * Re-asks what the offer is, then redraws.
     *
     * <p>Re-asking is the part that matters. The jars that just arrived are on the disk now, so the
     * plan that was "download three mods" has become "build a pack from what you have" — and until
     * something recomputes it, the screen goes on offering a download of files it has already
     * fetched. That is what made the fix look like it had not worked until the menu was closed and
     * reopened.
     *
     * <p>Safe to call from the worker thread: everything after the hop runs on the render thread,
     * and {@code execute} is how you get there from anywhere.
     */
    private void rebuild() {
        if (this.minecraft == null) return;
        this.minecraft.execute(() -> {
            if (this.minecraft.screen != this) return;
            this.unavailable = stillMissing(this.unavailable);
            JoinPlan.Offer fresh = JoinFix.offer();
            // NOTHING_TO_DO after a download would blank the screen and strand the report of what
            // did and did not arrive, so the old offer is kept and the body says what happened.
            if (fresh.tier() != JoinPlan.Tier.NOTHING_TO_DO) this.offer = fresh;
            // Rebuilding rather than mutating: the button's label, its action and whether it exists
            // at all all depend on state that just changed, and init() is the one place that
            // decides any of them.
            this.rebuildWidgets();
        });
    }

    // ------------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        // Painted before anything else, and this is not decoration.
        //
        // On 1.20.1 a Screen's render() does not clear the frame, and with no world behind it there
        // is nothing else that does either. So the previous screen's pixels stay on the buffer and
        // every frame draws on top of the last - the rejection screen shows through this one, and
        // this screen's own text smears over itself into an unreadable pile. An opaque fill rather
        // than renderBackground() because that method's signature differs between the two versions
        // and this file is shared byte for byte.
        g.fill(0, 0, this.width, this.height, 0xFF101010);
        super.render(g, mouseX, mouseY, partial);

        g.drawCenteredString(this.font, Component.literal(headline())
                .withStyle(ChatFormatting.GOLD), this.width / 2, TOP, 0xFFFFFF);

        int y = TOP + LINE + 6;
        for (FormattedCharSequence line : lines) {
            g.drawCenteredString(this.font, line, this.width / 2, y, 0xFFFFFF);
            y += LINE;
        }
    }

    /** The one sentence that has to be right, because some players will read only this. */
    private String headline() {
        if (offer.tier() == JoinPlan.Tier.VERSION_CLASH) {
            return "You have this server's mods, at the wrong versions";
        }
        if (offer.isTrimOnly()) return "This server refused mods that you are running";
        if (!offer.remove().isEmpty()) return "Your mods and this server's do not match";
        return "This server needs mods you are not running";
    }

    private List<Component> body() {
        List<Component> out = new ArrayList<>();
        if (!status.isEmpty()) {
            out.add(Component.literal(status).withStyle(ChatFormatting.YELLOW));
        }
        if (!borrowed.isEmpty()) {
            out.add(Component.literal("Copied from your other instances, not downloaded: "
                    + String.join(", ", borrowed)).withStyle(ChatFormatting.GREEN));
        }
        if (downloaded) addUnavailable(out);
        if (!alsoEnable.isEmpty()) {
            out.add(Component.literal("Already here and needed, so they go into the pack: "
                    + String.join(", ", alsoEnable)).withStyle(ChatFormatting.WHITE));
        }
        if (!blocking.isEmpty()) {
            out.add(Component.literal("The game would not have started with this, so nothing was "
                    + "restarted:").withStyle(ChatFormatting.RED));
            for (String line : blocking) {
                out.add(Component.literal("  " + line).withStyle(ChatFormatting.WHITE));
            }
            out.add(Component.literal("Install what is named above - the download button gets what "
                    + "Modrinth has - and try again.").withStyle(ChatFormatting.GRAY));
        }

        if (!offer.remove().isEmpty()) {
            out.add(Component.literal("The server does not have, and will not accept: "
                    + String.join(", ", offer.remove())).withStyle(ChatFormatting.WHITE));
        }
        List<String> swapped = new ArrayList<>();
        for (String id : offer.have()) {
            String theirs = JoinFix.wanted(id);
            for (ModJar jar : onDisk) {
                if (!jar.enabled() || !jar.modIds().contains(id) || theirs == null) continue;
                String ours = JoinPlan.versionHere(id, onDisk);
                if (!Versions.same(theirs, ours, jar.enabledFileName())) {
                    swapped.add(id + " " + ours + " to " + theirs);
                }
                break;
            }
        }
        if (!swapped.isEmpty()) {
            out.add(Component.literal("Changed to the server's version: "
                    + String.join(", ", swapped)).withStyle(ChatFormatting.WHITE));
        }
        if (!collateral.isEmpty()) {
            // Named, always. These are switched off on this instance's own judgement rather than
            // because the server asked, so the player has to be told which ones and why.
            out.add(Component.literal("Also switched off, because they only work with those: "
                    + String.join(", ", collateral)).withStyle(ChatFormatting.YELLOW));
        }

        switch (offer.tier()) {
            case SWITCH_TO_PACK -> {
                out.add(Component.literal("You already have a pack that matches this server.")
                        .withStyle(ChatFormatting.GREEN));
                out.add(Component.literal("Nothing is downloaded. The game restarts once.")
                        .withStyle(ChatFormatting.GRAY));
            }
            case BUILD_FROM_DISK -> describeBuild(out);
            case NEEDS_DOWNLOAD -> describeDownload(out);
            case VERSION_CLASH -> describeClash(out);
            case NOTHING_TO_DO -> out.add(Component.literal("WorldPack cannot tell what this "
                    + "server wanted.").withStyle(ChatFormatting.GRAY));
        }

        if (!serverIp.isBlank() && offer.tier() != JoinPlan.Tier.NOTHING_TO_DO) {
            out.add(Component.literal("When the game comes back it will reconnect to " + serverIp
                    + " by itself.").withStyle(ChatFormatting.GRAY));
        }

        if (!JoinFix.rejection().versions().isEmpty()
                && offer.tier() != JoinPlan.Tier.VERSION_CLASH) {
            // Named and then left alone. Knowing an id does not tell us which build would satisfy
            // the server, and downloading a guess is worse than saying that plainly.
            out.add(Component.literal("Different versions of: "
                            + String.join(", ", JoinFix.rejection().versions())
                            + " - WorldPack cannot tell which build the server wants.")
                    .withStyle(ChatFormatting.GRAY));
        }
        return out;
    }

    private void describeBuild(List<Component> out) {
        if (offer.isTrimOnly()) {
            // The free case, and the one worth being loudest about: nothing to fetch, nothing to
            // trust, and nothing to undo afterwards but a pack switch.
            out.add(Component.literal("Nothing needs downloading. Those mods only have to be "
                    + "switched off.").withStyle(ChatFormatting.GREEN));
            out.add(Component.literal("WorldPack will copy what you are running now, without them, "
                    + "and restart.").withStyle(ChatFormatting.GRAY));
            out.add(Component.literal("Your other mods stay on, and the pack you are using now is "
                    + "not changed.").withStyle(ChatFormatting.GRAY));
            keepOrNot(out);
            return;
        }
        out.add(Component.literal("Every mod this server wants is already in your mods folder.")
                .withStyle(ChatFormatting.GREEN));
        if (downloaded) {
            // Said here because this is the screen a player is looking at the moment they wonder.
            // The downloads land .jar.disabled deliberately - see the warning above them - so
            // between the download finishing and this button being pressed, the mods are on the
            // disk and switched off, and a player who checks the mod list in between finds them
            // off and concludes the download did not work.
            out.add(Component.literal("They arrived switched off, which is why they are not in "
                    + "your mod list yet.").withStyle(ChatFormatting.YELLOW));
            out.add(Component.literal("Making the pack is what turns them on.")
                    .withStyle(ChatFormatting.YELLOW));
        } else {
            out.add(Component.literal("A pack can be made from them with nothing downloaded.")
                    .withStyle(ChatFormatting.GRAY));
        }
        keepOrNot(out);
    }

    /**
     * The one case where the answer is that there is no answer here, said at length.
     *
     * <p>It has to be said at length, because the player has just watched two screens contradict
     * each other and will believe the mod is broken - which was a reasonable thing to believe. The
     * screens were both right and so was the loader; the mods are on both sides at different builds,
     * and a channel comparison cannot express that in fewer than two rejections.
     *
     * <p>No button. Every action this screen could offer is one of the two moves that make the loop:
     * switching the mods off produces the "you are missing them" rejection, and turning them back on
     * produces the "we will not accept them" one. The honest thing on offer is the name of the
     * problem and where the fix actually lives, which is the server's own modpack.
     */
    private void describeClash(List<Component> out) {
        out.add(Component.literal("These are on both sides, at builds that do not match: "
                + String.join(", ", JoinFix.rejection().versions()))
                .withStyle(ChatFormatting.YELLOW));
        out.add(Component.literal("That is why one attempt says the server refuses them and the "
                + "next says you are missing them.").withStyle(ChatFormatting.WHITE));
        out.add(Component.literal("Both are true. The mod ids match and the network channels do "
                + "not, which is what a different build looks like.")
                .withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("Switching them off or downloading them again cannot fix it, so "
                + "WorldPack is not offering to.").withStyle(ChatFormatting.GRAY));
        if (canHunt()) {
            // The good answer, and it is worth saying how it works: a player who has just been told
            // their mods are the wrong versions will not otherwise believe a button can know which
            // versions are right.
            out.add(Component.literal("WorldPack can work out which builds those are.")
                    .withStyle(ChatFormatting.GREEN));
            out.add(Component.literal("The server named the network channels its builds register. "
                    + "Only one build of a mod has all of them.").withStyle(ChatFormatting.GRAY));
            out.add(Component.literal("So each one is fetched from Modrinth and looked inside "
                    + "until it matches. Nothing is guessed.").withStyle(ChatFormatting.GRAY));
            out.add(Component.literal("Only mods you already have are touched, and only their "
                    + "version changes. Then the game restarts and rejoins.")
                    .withStyle(ChatFormatting.GRAY));
            return;
        }
        out.add(Component.literal("You need this server's builds, and this server named nothing "
                + "that identifies which they are.").withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("Install the modpack this server publishes, at the version it "
                + "runs. That is the fix.").withStyle(ChatFormatting.GREEN));
    }

    /**
     * Whether the build disagreement is one that can be identified from what the server said.
     *
     * <p>Not always. The server has to have named at least one channel whose name is written in the
     * mod's code rather than generated at runtime - see {@link ChannelFingerprint#testable} - and
     * without one there is nothing to recognise a build by. Offering the button anyway would be
     * offering a search that cannot succeed.
     */
    private boolean canHunt() {
        for (java.util.Set<String> names
                : JoinFix.channelsFor(JoinFix.rejection().versions()).values()) {
            if (!ChannelFingerprint.testable(names).isEmpty()) return true;
        }
        return false;
    }

    /**
     * Finds the builds the server is running, fetches them, and restarts into them.
     *
     * <h2>Why this is a download the mod is willing to make</h2>
     *
     * <p>Tier three's warnings are about installing mods a player has never heard of because a
     * server named them. This is not that: every mod here is <b>already installed on this
     * computer</b>, chosen by the player, and the only thing being fetched is a different build of
     * something they are already running. Nothing new is introduced, and the alternative on offer
     * is a player downloading the server's entire modpack by hand.
     *
     * <p>It still comes from Modrinth and only from Modrinth, hash-checked, parked on arrival, and
     * only on a press - the same rules as every other download in this screen.
     *
     * @see BuildHunt
     */
    private void hunt() {
        if (working) return;
        working = true;
        blocking = List.of();
        status = "Working out which builds this server runs...";
        rebuild();

        Thread worker = new Thread(() -> {
            Path gameDir = WorldPackMod.gameDir();
            BuildHunt.Result result = BuildHunt.hunt(gameDir,
                    JoinFix.channelsFor(JoinFix.rejection().versions()),
                    ModFolderScanner.scan(gameDir),
                    PackTransfer.Platform.current().loader(),
                    PackTransfer.Platform.current().minecraft(),
                    line -> {
                        status = line;
                        rebuild();
                    });
            // The pack and its repair here too, off the render thread: buildFor reads every jar's
            // classes and the repair asks Modrinth.
            LoadoutProfile pack = null;
            List<ModJar> jars = List.of();
            List<String> repaired = List.of();
            if (result.any()) {
                jars = ModFolderScanner.scan(gameDir);
                pack = huntPack(gameDir, result, jars);
                blocking = List.of();
                jars = repair(pack, jars);
                repaired = blocking;
            }
            LoadoutProfile built = pack;
            List<ModJar> ready = jars;
            List<String> notes = repaired;
            this.minecraft.execute(() -> finishHunt(gameDir, result, built, ready, notes));
        }, "worldpack-build-hunt");
        worker.setDaemon(true);
        worker.start();
    }

    /** What to do with what the hunt found, back on the thread that may touch the game. */
    private void finishHunt(Path gameDir, BuildHunt.Result result, LoadoutProfile pack,
                            List<ModJar> jars, List<String> repaired) {
        working = false;
        List<String> said = new ArrayList<>();
        for (java.util.Map.Entry<String, String> up : result.gaveUp().entrySet()) {
            said.add(up.getKey() + ": " + up.getValue());
        }

        if (!result.any()) {
            blocking = said;
            status = "No build could be identified.";
            rebuild();
            return;
        }

        List<String> all = new ArrayList<>(said);
        all.addAll(repaired);
        // Partly solved is still worth restarting for, but it is not silently a success: the
        // server may refuse again over what is left, and the player should know which.
        blocking = all;
        if (wouldNotStart(pack, jars)) return;
        status = "Restarting with " + result.found().size() + " matched build(s).";
        restartInto(gameDir, pack, jars);
    }

    /**
     * The pack for a finished hunt, on the worker. Rescanned by the caller, because the folder has
     * jars in it that it did not have a moment ago and the pack is a statement about the folder.
     */
    private LoadoutProfile huntPack(Path gameDir, BuildHunt.Result result, List<ModJar> jars) {
        LoadoutProfile pack = JoinPlan.buildFor(freeName(gameDir), JoinFix.rejection(), jars,
                JoinFix.versions());

        for (BuildHunt.Found got : result.found()) {
            ModJar arrived = null;
            for (ModJar jar : jars) {
                if (jar.enabledFileName().equalsIgnoreCase(got.fileName())) arrived = jar;
            }
            if (arrived == null) continue;
            // Pinned by file, which is the whole point: both builds are in the folder now, and
            // newest-wins would hand the loader back the one the server just refused.
            pack.unpin(got.replaced());
            pack.pin(arrived);
            pack.enabledMods.addAll(arrived.modIds());
        }
        return pack;
    }

    /** The difference between the two buttons, said once, above both of them. */
    private void keepOrNot(List<Component> out) {
        out.add(Component.literal("Keep it and it joins your pack list. Do not keep it and this "
                + "launch is a one-off.").withStyle(ChatFormatting.DARK_GRAY));
    }

    private void describeDownload(List<Component> out) {
        List<String> named = new ArrayList<>();
        for (String id : offer.absent()) {
            // Both versions, when they are the problem. "Not on this computer" about a mod that is
            // in the folder at another version reads as WorldPack being wrong.
            String theirs = JoinFix.wanted(id);
            String ours = JoinPlan.versionHere(id, onDisk);
            named.add(id + (theirs == null ? "" : " " + theirs)
                    + (ours == null ? "" : " (you have " + ours + ")"));
        }
        out.add(Component.literal(offer.absent().size() + " mod(s) you need and do not have: "
                + String.join(", ", named)).withStyle(ChatFormatting.WHITE));

        if (canTryAnyway()) {
            // The honest version, because the alternative is a button that promises a join and
            // sometimes delivers the same rejection. A mod inside another jar is invisible to every
            // lookup this code can do and perfectly visible to the server once it is loaded.
            out.add(Component.literal("Those could not be fetched. Some mods are not published on "
                    + "their own at all.").withStyle(ChatFormatting.YELLOW));
            out.add(Component.literal("If they ship inside a mod you now have, loading them is the "
                    + "only way to find out - the second button does that.")
                    .withStyle(ChatFormatting.GRAY));
            out.add(Component.literal("It builds a pack from your mods folder and restarts. If the "
                    + "server refuses again, they really are missing.")
                    .withStyle(ChatFormatting.GRAY));
            out.add(Component.literal("Nothing is kept in your pack list, and nothing is deleted.")
                    .withStyle(ChatFormatting.DARK_GRAY));
        }

        if (confirmations == 0) {
            out.add(Component.literal("WorldPack can fetch these from Modrinth. The server sends "
                    + "no files - it only names them.").withStyle(ChatFormatting.GRAY));
            return;
        }

        // The second warning. Blunter than the first on purpose: a player who has pressed once has
        // already decided, and this is the last chance to say the thing that actually matters.
        out.add(Component.literal("Read this before you press again.")
                .withStyle(ChatFormatting.RED));
        out.add(Component.literal("Mods are programs. They run with full access to your computer.")
                .withStyle(ChatFormatting.RED));
        out.add(Component.literal("A server can ask for any mod it likes. Only do this for a "
                + "server you trust.").withStyle(ChatFormatting.YELLOW));
        out.add(Component.literal("Every file comes from Modrinth, not from the server, and is "
                + "checked against Modrinth's own hash.").withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("Nothing is enabled automatically. They arrive disabled.")
                .withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("WorldPack's authors are not responsible for mods you choose "
                + "to install.").withStyle(ChatFormatting.DARK_GRAY));
    }

    /**
     * Records what the jar that just arrived turns out to be carrying.
     *
     * <p>Free knowledge, taken at the only moment it is available: the file is on the disk and the
     * project it came from is in hand. The next server to ask for one of these bundled mods - on
     * this instance or any other on this computer - is answered from the file rather than from the
     * built-in table, and answered for mods nobody thought to put in that table.
     *
     * @see Carriers
     */
    private void learn(Path jar, String projectId) {
        if (projectId == null || projectId.isBlank()) return;
        ModJar got = ModFolderScanner.readOne(jar);
        if (got == null) return;
        List<String> declared = got.modIds();
        List<String> carried = new ArrayList<>();
        for (com.example.worldpack.core.ModEntry inside : got.bundled()) {
            if (!declared.contains(inside.modId())) carried.add(inside.modId());
        }
        Carriers.learn(projectId, carried);
    }

    /**
     * Checks that the jar just downloaded actually contains the mod it was fetched for.
     *
     * <h2>The search can be wrong, and only the file can say so</h2>
     *
     * <p>{@code Modrinth.resolveById} works from names, because names are all a search gives it,
     * and its weakest rule - the file mentions the id somewhere - is there to catch mods whose jar
     * is named after the mod rather than the id. That rule accepted
     * {@code abundant_atmosphere-1.21.1-2.0.0-beta2-neoforge.jar} for the mod id {@code atmosphere},
     * and the name-match rule accepted {@code item-interactions-mod-neoforge+1.21.1-2.1.4.jar} for
     * {@code iteminteractions}. Both downloads succeeded. Neither jar declares the id it was
     * downloaded for.
     *
     * <p>What a player then sees is a screen saying a mod was downloaded and, three lines later,
     * that the same mod is still missing - both of which are true, and neither of which helps. The
     * mods folder meanwhile fills with jars nobody asked for.
     *
     * <p>The jar itself settles it, and it is on the disk by the time this runs. Bundled mods count:
     * a project that carries the id is exactly as good as one that declares it, which is how a
     * carrier such as Easy Shulker Boxes passes. Anything else is deleted where it lies - keeping it
     * would leave the instance holding a mod nobody chose, to satisfy one it does not satisfy.
     *
     * @return null when the jar is what was wanted, or a sentence saying what arrived instead
     */
    private String wrongMod(Path jar, String modId) {
        if (modId == null || modId.isBlank() || !offer.absent().contains(modId)) return null;
        ModJar got = ModFolderScanner.readOne(jar);
        if (got != null && got.provides(modId)) return null;

        String carried = got == null ? "nothing readable" : String.join(", ", got.modIds());
        try {
            java.nio.file.Files.deleteIfExists(jar);
        } catch (java.io.IOException e) {
            WorldPackMod.LOGGER.warn("Could not delete {}, which is not {}: {}",
                    jar.getFileName(), modId, e.toString());
        }
        WorldPackMod.LOGGER.warn("Modrinth's answer for '{}' was {}, which provides {}. Deleted it.",
                modId, jar.getFileName(), carried);
        return jar.getFileName() + " is not " + modId + " (it provides " + carried + ")";
    }

    /**
     * Drops from the "could not be found" list anything that has since turned up.
     *
     * <h2>A mod can arrive without being downloaded</h2>
     *
     * <p>Fuzs ships {@code iteminteractions} - Item Interactions - inside Easy Shulker Boxes, at
     * {@code META-INF/jars/}, and does not publish it on its own anywhere. Modrinth therefore has
     * no project for that id, and it is perfectly correct that the search finds nothing: there is
     * nothing to find.
     *
     * <p>But the server named both mods, so the download fetched Easy Shulker Boxes - and Item
     * Interactions came with it. By the time the player read the screen the mod was on their disk,
     * and the screen was telling them to go and find it on CurseForge, which does not have it
     * either because it is not a separate mod anywhere.
     *
     * <p>The list was built during the download pass and never revisited. This revisits it: asked
     * of the folder as it is now, and counting bundled mods, which is exactly the question
     * {@link JoinPlan#carriedBy} answers. Anything genuinely still absent stays on the list.
     */
    private List<Modrinth.Elsewhere> stillMissing(List<Modrinth.Elsewhere> reported) {
        if (reported.isEmpty()) return reported;
        List<String> asked = new ArrayList<>();
        for (Modrinth.Elsewhere one : reported) asked.addAll(one.modIds());
        if (asked.isEmpty()) return reported;

        List<ModJar> here = ModFolderScanner.scan(WorldPackMod.gameDir());
        java.util.Set<String> arrived = new java.util.HashSet<>(JoinPlan.carriedBy(here, asked));
        for (ModJar jar : here) {
            for (String id : asked) {
                if (jar.provides(id)) arrived.add(id);
            }
        }
        if (arrived.isEmpty()) return reported;

        List<Modrinth.Elsewhere> out = new ArrayList<>();
        for (Modrinth.Elsewhere one : reported) {
            if (!one.modIds().isEmpty() && arrived.containsAll(one.modIds())) continue;
            out.add(one);
        }
        return out;
    }

    /** The list the player has to go and find themselves. Named, never counted. */
    private void addUnavailable(List<Component> out) {
        if (unavailable.isEmpty()) return;
        out.add(Component.literal("Not on Modrinth - you will have to find these yourself:")
                .withStyle(ChatFormatting.RED));
        for (Modrinth.Elsewhere e : unavailable) {
            out.add(Component.literal("  " + e.label()).withStyle(ChatFormatting.WHITE));
        }
        out.add(Component.literal("Most mods that are not on Modrinth are on CurseForge. Search "
                + "there for the names above.").withStyle(ChatFormatting.GRAY));
        // These are the ones left after Carriers was asked, so a bundled mod only reaches this
        // list when nothing on this computer has ever seen what carries it. Saying "they ship
        // inside another mod" to a player at this point is true and useless - the button already
        // tried that - so what is said instead is the one thing that would fix it.
        out.add(Component.literal("Some mods are not separate downloads at all - they ship inside "
                + "another mod, and WorldPack does not yet know which.")
                .withStyle(ChatFormatting.GRAY));
        out.add(Component.literal("Installing any modpack that contains one teaches it, for every "
                + "instance on this computer.").withStyle(ChatFormatting.GRAY));
        if (CurseForge.configured(Credentials.curseForgeKey())) {
            out.add(Component.literal("CurseForge was asked too, with your key, and did not have "
                    + "these either.").withStyle(ChatFormatting.DARK_GRAY));
        } else {
            out.add(Component.literal("WorldPack ships no CurseForge key - one inside the jar could "
                    + "be read out of it. Put your own in " + Credentials.file() + " to "
                    + "have these looked up too.").withStyle(ChatFormatting.DARK_GRAY));
        }
    }

    @Override
    public void onClose() {
        JoinFix.forget();
        this.minecraft.setScreen(parent);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        // Not while a download is part-done: leaving would strand half a pack with no report of
        // what did and did not arrive.
        return !working;
    }
}
