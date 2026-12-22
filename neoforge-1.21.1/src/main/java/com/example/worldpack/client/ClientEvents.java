package com.example.worldpack.client;

import com.example.worldpack.WPConfig;
import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.screen.JoinFixScreen;
import com.example.worldpack.client.screen.ServerCheckScreen;
import com.example.worldpack.client.screen.PackListScreen;
import com.example.worldpack.core.JoinPlan;
import com.example.worldpack.core.Rollback;
import com.example.worldpack.net.NetChannel;
import com.example.worldpack.core.RelaunchCommand;
import com.example.worldpack.core.QuickPlayCheck;
import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.OtherGame;
import com.example.worldpack.core.PackLoader;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.core.Storage;
import com.example.worldpack.core.HomeData;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.client.screen.ModpackHomeScreen;
import com.example.worldpack.core.LoadoutProfile;
import com.example.worldpack.core.WorldOptionsSnapshot;
import com.example.worldpack.core.WorldRecord;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

import net.neoforged.neoforge.client.loading.ClientModLoader;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Everything WorldPack does while the game is running: swapping in its world screen, opening a
 * world that a profile switch was waiting on, and moving per-world options in and out.
 */
public class ClientEvents {

    /** The player's own settings, kept while a world's settings are in force. */
    private static WorldOptionsSnapshot globalBackup;
    /** The save currently open, so leaving it writes back to the right record. */
    private static String currentLevelId;
    /** The auto-open only ever fires once, on the first title screen after a switch. */
    private static boolean pendingWorldConsumed;

    /**
     * A world or server waiting for mod loading to end, because the title screen came first.
     *
     * <p>A mod that hides the loading screen (Remove Reloading Screen, {@code hideOverlays =
     * "ALL"}) shows the title screen while mods are still loading, and a world opened then
     * crashed on a mod that had not finished: XaeroLib's permission registry, frozen only in
     * its load-complete step. So the title screen is not proof that loading is over; {@link
     * ClientModLoader#isLoading()} is, and {@link #onClientTick} waits for it.
     */
    private static boolean pendingWaitsForLoading;
    /**
     * The pack a world being created should belong to.
     *
     * <p>Creating a world drops straight into the game rather than returning to the world list, so
     * there is no moment afterwards to tag it. The pack is parked here when Create is pressed and
     * stamped onto whichever world logs in next.
     */
    private static String packForNextNewWorld = "";

    public static void setPackForNextNewWorld(String pack) {
        packForNextNewWorld = pack == null ? "" : pack;
    }

    public static void onClientSetup(FMLClientSetupEvent event) {
        WorldPackMod.LOGGER.info("WorldPack ready ({} mod(s) loaded)", ModList.get().size());

        // Checked once, up front, so the answer is in the log before a player ever needs it rather
        // than discovered at the moment they are waiting for the game to come back.
        // Only the argument COUNT is logged: the command itself carries the session access token.
        if (WPConfig.AUTO_RELAUNCH.get()) {
            int args = RelaunchCommand.build().size();
            if (args > 0) {
                WorldPackMod.LOGGER.info("Automatic relaunch is available ({} arguments recovered)", args);
            } else {
                WorldPackMod.LOGGER.info("Automatic relaunch is NOT available in this setup - "
                        + "profile switches will ask you to start the game yourself.");
            }
        }
        com.example.worldpack.core.OtherGame.register(WorldPackMod.gameDir());
        if (openTheIconsPack()) return;
        if (backOntoThePacksVersion()) return;
        PackLoader.armGuard(WorldPackMod.gameDir());
        quickPlayIntoTheRightPack();
    }

    /** An instance to open from the main menu, because it needs a download the player should see. */
    private static java.util.function.Function<Screen, Screen> elsewhere;

    /**
     * The icon was for an instance of another launcher, and this one only logged in for it: go there.
     * At once when it can start as it did last time, else from the main menu, which shows the steps.
     */
    private static boolean openInstance(Path gameDir, com.example.worldpack.loader.PackIcon.Request asked) {
        OtherGame.Place place = null;
        for (OtherGame.Place p : OtherGame.everywhere(gameDir)) if (p.folder().equals(asked.folder())) place = p;
        if (place == null) {
            WorldPackMod.LOGGER.warn("The desktop icon asked for {}, which has no WorldPack any more", asked.folder());
            return false;
        }
        LoadoutProfile pack = null;
        for (LoadoutProfile p : OtherGame.packs(place.folder())) if (p.name.equalsIgnoreCase(asked.pack())) pack = p;
        WorldPackMod.LOGGER.info("The desktop icon asked for '{}' in '{}'", asked.pack(), place.name());
        if (OtherGame.known(gameDir, place.folder())) {
            OtherGame.Ready ready = OtherGame.prepare(gameDir, place, pack, step -> { });
            if (ready.problem() == null && OtherGame.start(gameDir, ready)) {
                Minecraft.getInstance().stop();
                return true;
            }
            WorldPackMod.LOGGER.warn("Could not go straight to '{}': {}", place.name(), ready.problem());
        }
        OtherGame.Place to = place;
        LoadoutProfile opened = pack;
        elsewhere = back -> new com.example.worldpack.client.screen.OtherGameScreen(back, to, opened);
        return false;
    }

    /**
     * A desktop icon started the launcher for one pack: switch to it when it is not the one loaded.
     * True when the game is on its way out. See {@link com.example.worldpack.loader.PackIcon}.
     */
    private static boolean openTheIconsPack() {
        try {
            Path gameDir = WorldPackMod.gameDir();
            var asked = com.example.worldpack.loader.PackIcon.take(gameDir);
            if (asked == null) return false;
            if (asked.folder() != null && !asked.folder().equals(gameDir.toAbsolutePath().normalize())) {
                return openInstance(gameDir, asked);
            }
            String name = asked.pack();
            if (name.isBlank()) return false;
            LoadoutProfile pack = null;
            for (LoadoutProfile p : Storage.loadProfiles(gameDir)) if (p.name.equalsIgnoreCase(name)) pack = p;
            if (pack == null) {
                WorldPackMod.LOGGER.warn("The desktop icon asked for '{}', which is not a pack here any more", name);
                return false;
            }
            List<ModJar> jars = ModFolderScanner.scan(gameDir);
            if (com.example.worldpack.core.PackIcons.alreadyOpen(gameDir, pack, jars)) {
                WorldPackMod.LOGGER.info("Opened '{}' from its desktop icon", pack.name);
                return false;
            }
            if (!WPConfig.AUTO_RELAUNCH.get() || RelaunchCommand.build().isEmpty()) {
                WorldPackMod.LOGGER.warn("The desktop icon asked for '{}', but the game cannot restart itself "
                        + "here. Switch to it from the pack list.", pack.name);
                return false;
            }
            WorldPackMod.LOGGER.info("The desktop icon asked for '{}'; restarting into it", pack.name);
            boolean scheduled = LoadoutApplier.scheduleAndQuit(gameDir, pack, "", jars,
                    () -> Minecraft.getInstance().stop());
            if (!scheduled) {
                WorldPackMod.LOGGER.warn("Could not switch to '{}': {}", pack.name, LoadoutApplier.lastRefusal);
            }
            return scheduled;
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.warn("Opening the icon's pack failed: {}", e.toString());
            return false;
        }
    }

    /**
     * A launcher start after a pack ran on another loader version: the guard turned off the mods
     * that refuse the launcher's version so this start could happen at all, and now the pack goes
     * back onto its own version with them on. See {@link com.example.worldpack.loader.LoaderGuard}.
     */
    private static boolean backOntoThePacksVersion() {
        try {
            Path gameDir = WorldPackMod.gameDir();
            String name = PackLoader.takeResume(gameDir);
            if (name == null) return false;
            LoadoutProfile pack = null;
            for (LoadoutProfile p : Storage.loadProfiles(gameDir)) if (p.name.equalsIgnoreCase(name)) pack = p;
            if (pack == null) return false;
            List<ModJar> jars = ModFolderScanner.scan(gameDir);
            WorldPackMod.LOGGER.info("'{}' ran on another loader version last time; restarting back onto it",
                    pack.name);
            boolean scheduled = LoadoutApplier.scheduleAndQuit(gameDir, pack, "", jars,
                    () -> Minecraft.getInstance().stop());
            if (!scheduled) {
                WorldPackMod.LOGGER.warn("Could not restart '{}' onto its loader version: {}. Its mods that "
                        + "refuse this version stay off until it is switched to again.", pack.name,
                        LoadoutApplier.lastRefusal);
            }
            return scheduled;
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.warn("Loader version resume failed: {}", e.toString());
            return false;
        }
    }

    /**
     * A launcher sent the game straight into a world whose pack is not what is loaded: switch to
     * that pack and come back into the world, before it can open with the wrong mods.
     *
     * <p>See {@link QuickPlayCheck} for why, and for when it stays out of the way. Runs here, during
     * loading, because quick play opens the world the moment loading ends and nothing after that
     * point can stop it. Quitting now is a game that closes before its main menu ever appeared,
     * which is the least surprising place for a restart to happen.
     *
     * <p>Only with automatic relaunch. Without it the player would see the game close and have to
     * work out why, and opening the world anyway is what they asked for, so it is left to open.
     */
    private static void quickPlayIntoTheRightPack() {
        try {
            String world = QuickPlayCheck.quickPlayWorld(RelaunchCommand.launchArguments());
            if (world == null) return;
            Path gameDir = WorldPackMod.gameDir();
            List<ModJar> jars = ModFolderScanner.scan(gameDir);
            LoadoutProfile pack = QuickPlayCheck.packToSwitchTo(gameDir, world, jars,
                    WorldPackMod.state());
            if (pack == null) return;
            if (!WPConfig.AUTO_RELAUNCH.get() || RelaunchCommand.build().isEmpty()) {
                WorldPackMod.LOGGER.warn("The launcher opened '{}', which belongs to pack '{}', but "
                        + "that pack is not loaded and the game cannot restart itself here. It opens "
                        + "with the mods that are on; switch to '{}' from the pack list first next "
                        + "time.", world, pack.name, pack.name);
                return;
            }
            WorldPackMod.LOGGER.info("The launcher opened '{}', which belongs to pack '{}'. "
                    + "Switching to it and restarting straight back into the world.", world,
                    pack.name);
            // WorldPack opens the world after the relaunch, not the launcher's quick play: that is
            // dropped from every relaunch, see RelaunchCommand.withoutQuickPlay.
            boolean scheduled = LoadoutApplier.scheduleAndQuit(gameDir, pack, world, jars,
                    () -> Minecraft.getInstance().stop());
            if (!scheduled) {
                WorldPackMod.LOGGER.warn("Could not switch to '{}' for '{}': {}", pack.name, world,
                        LoadoutApplier.lastRefusal);
            }
        } catch (RuntimeException e) {
            // Never a reason for the game not to start.
            WorldPackMod.LOGGER.warn("Quick play pack check failed: {}", e.toString());
        }
    }

    // ------------------------------------------------------------- screens

    /**
     * Runs at {@code LOWEST} so it gets the last word on which screen opens.
     *
     * <p>{@link ScreenEvent.Opening} has two getters that are easy to confuse:
     * {@code getNewScreen()} is the mutable screen and reflects what other listeners have already
     * set, while {@code getScreen()} is a final field holding the screen the event was created with
     * and never changes. A mod that tests {@code getScreen()} therefore has a check that can never
     * fail, and its {@code setNewScreen} overwrites whatever anyone before it chose.
     *
     * <p>EasyLAN does exactly that, so at normal priority WorldPack would set the pack list, EasyLAN
     * would then see the unchanged original and swap its own world screen in, and the pack list
     * would simply never appear. Going last means we replace whatever the winner was — and since
     * every one of these mods subclasses {@link SelectWorldScreen}, the check below still matches.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onScreenOpening(ScreenEvent.Opening event) {
        // Already ours: another listener may have re-fired this, and swapping a pack list for a
        // fresh pack list would throw away the screen the player is looking at.
        if (event.getNewScreen() instanceof PackListScreen) return;

        if (event.getNewScreen() instanceof SelectWorldScreen && WPConfig.TAKE_OVER_WORLD_SCREEN.get()) {
            // Singleplayer opens the pack list, not a world list: worlds live inside a pack, and
            // choosing the pack is the decision that costs a relaunch. Replacing rather than
            // decorating because the vanilla world list is a private field of SelectWorldScreen.
            event.setNewScreen(new PackListScreen(null));
            return;
        }

        if (event.getNewScreen() instanceof TitleScreen) {
            // The main menu is the client's proof that this mod set starts, so the snapshot taken
            // before the switch has nothing left to protect against. Outside the
            // pendingWorldConsumed guard on purpose: that fires once per launch by design, and
            // this needs to happen whether or not a world was waiting.
            Rollback.proved(WorldPackMod.gameDir());
        }
        // Back from the packs, which may have changed.
        if (event.getNewScreen() instanceof TitleScreen && pendingWorldConsumed) PackPictures.refresh();
        if (event.getNewScreen() instanceof TitleScreen && !pendingWorldConsumed) {
            if (ClientModLoader.isLoading()) {
                if (!pendingWaitsForLoading) WorldPackMod.LOGGER.info(
                        "The title screen opened before mods finished loading; anything waiting to open waits for them");
                pendingWaitsForLoading = true;
                return;
            }
            pendingWorldConsumed = true;
            com.example.worldpack.core.PackIcons.remember(WorldPackMod.gameDir());
            PackPictures.refresh();
            boolean nothingWaiting = WorldPackMod.state().pendingWorld.isBlank()
                    && WorldPackMod.state().pendingServer.isBlank();
            // A server first, because a fix is for one or the other and never both. The plan that
            // came out of the last launch named exactly one destination.
            if (!rejoinPendingServer()) openPendingWorld();
            // The last crash, once, when nothing else was about to open. Reading it is a few
            // thousand lines at most; working out the fix happens on the screen's own worker.
            if (nothingWaiting) {
                Screen crash = unseenCrash(event.getNewScreen());
                if (crash != null) event.setNewScreen(crash);
            }
            if (elsewhere != null) event.setNewScreen(elsewhere.apply(event.getNewScreen()));
        }
    }


    /** The crash screen for the last report not shown yet, or null when there is none. */
    private static Screen unseenCrash(Screen parent) {
        try {
            java.nio.file.Path gameDir = WorldPackMod.gameDir();
            java.nio.file.Path file = com.example.worldpack.core.CrashReader.unseen(gameDir);
            boolean fromLog = false;
            if (file == null) {
                // No new report: maybe the last run died while starting, before it could write one.
                file = com.example.worldpack.core.CrashReader.unseenLog(gameDir);
                fromLog = true;
            }
            if (file == null) return null;
            com.example.worldpack.core.CrashReader.markSeen(gameDir, file);
            com.example.worldpack.core.CrashReader.Report report = fromLog
                    ? com.example.worldpack.core.CrashReader.readCrashedLog(file)
                    : com.example.worldpack.core.CrashReader.read(file);
            if (report == null) return null;
            return new com.example.worldpack.client.screen.CrashScreen(parent, gameDir, report);
        } catch (RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not read the last crash report: {}", e.toString());
            return null;
        }
    }

    /**
     * Offers a way out of the loader's "you are missing mods" screen.
     *
     * <p>{@code Init.Post} rather than {@code Opening}, so the screen has already laid its own
     * widgets out and ours is added beside them instead of being wiped by its {@code init()}.
     *
     * <p>Decorating, never replacing. The loader's screen carries the full list of what disagreed
     * and a link to the log, and a player whose problem WorldPack cannot solve needs exactly that.
     * A button is added when there is something to offer and nothing changes when there is not -
     * including when a loader update moves the fields {@link JoinFix} reads, which is the case that
     * has to degrade quietly rather than break the screen.
     */
    /**
     * {@code /worldpackfix}, which opens the offer from inside the world.
     *
     * <h2>Why a command, and why a client one</h2>
     *
     * <p>Every other way into {@link JoinFixScreen} starts on a screen the player is already
     * looking at - a rejection, or the server list. Neither exists for the case this is for: the
     * server let the join through, said over WorldPack's channel that it runs mods this client does
     * not have, and the player is standing in a world with the wrong-looking mobs. The advice
     * "go back to the server list and press check server" is a poor answer on Forge and no answer at
     * all on NeoForge, whose status ping carries a mod count and no names - so that screen has
     * nothing to compare and offers nothing.
     *
     * <p>Client-side, so it works on any server, including one with no WorldPack and no permission
     * to give anybody anything. It is registered under its own literal rather than under
     * {@code /worldpack}: that name belongs to the server's command, and a client command that shadowed
     * it would take a server operator's own commands away from them on their own server.
     */
    @SubscribeEvent
    public void onClientCommands(net.neoforged.neoforge.client.event.RegisterClientCommandsEvent event) {
        event.getDispatcher().register(net.minecraft.commands.Commands.literal("worldpackfix")
                .executes(context -> {
                    Minecraft client = Minecraft.getInstance();
                    JoinPlan.Offer offer = JoinFix.offer();
                    if (offer.tier() == JoinPlan.Tier.NOTHING_TO_DO) {
                        context.getSource().sendFailure(Component.literal(
                                "WorldPack has nothing on file for this server. Join it once, or "
                                        + "check it from the server list first."));
                        return 0;
                    }
                    // Next tick: the chat screen is still closing, and a screen set underneath it
                    // is a screen that closes with it.
                    client.execute(() -> client.setScreen(new JoinFixScreen(null, offer)));
                    return 1;
                }));
    }

    @SubscribeEvent
    public void onScreenInit(ScreenEvent.Init.Post event) {
        Screen screen = event.getScreen();

        // Before a join, not after one. This is the only entry point that catches the case that
        // actually crashes people: a mod the server does not have and never objected to, because it
        // registered no network channel. See ServerCheck for why the loader lets that through.
        if (screen instanceof JoinMultiplayerScreen) {
            event.addListener(onTop(screen, check("WorldPack: check server",
                    () -> new ServerCheckScreen(screen, ServerCheck.selected(screen)), 8)));
            return;
        }

        // A join that died on the socket. Often a refusal whose reasons were thrown away by a
        // reset - see JoinFix.isDroppedMidJoin - so it is tried again, a few times, before the
        // player is left looking at a screen that tells them nothing.
        if (JoinFix.isDroppedMidJoin(screen) && retryDroppedJoin()) return;

        // The disconnect that names nothing: a server mod pushed a login payload this client could
        // not read, and vanilla says "Invalid player data" and stops. There is nothing on the screen
        // to read, so nothing is read off it - the offer is built from the mod list the server sent
        // at the start of the configuration phase, which arrived before any of this could happen.
        //
        // When there is no such list - an older server, or Forge 1.20.1, which has no configuration
        // phase to send one in - the button falls back to asking the server, whose ping on that
        // loader does carry mod names. And when neither has anything, nothing is added and the
        // player sees exactly the screen they would have seen without WorldPack.
        if (JoinFix.isSilentFailure(screen)) {
            JoinPlan.Offer blind = JoinFix.offer();
            if (blind.tier() != JoinPlan.Tier.NOTHING_TO_DO) {
                event.addListener(onTop(screen, check("WorldPack: fix this",
                        () -> new JoinFixScreen(screen, blind), 8)));
                openOnce(screen, () -> fixScreen(screen, blind));
                return;
            }
            ServerData asked = Minecraft.getInstance().getCurrentServer();
            if (asked != null) {
                event.addListener(onTop(screen, check("WorldPack: check server",
                        () -> new ServerCheckScreen(screen, asked), 8)));
            }
            return;
        }

        if (!JoinFix.isMismatchScreen(screen)) return;

        JoinPlan.Rejection rejection = JoinFix.read(screen);
        if (rejection.isEmpty()) return;
        JoinFix.remember(rejection);

        JoinPlan.Offer offer = JoinFix.offer();
        if (offer.tier() == JoinPlan.Tier.NOTHING_TO_DO) return;

        // One button, and which of the two ways it takes is not the player's problem to work
        // out.
        //
        // There were two for a build, and that was a mistake. What the loader hands us here is only
        // the mods that registered a required channel; everything else it disagreed about it kept
        // to itself and let the connection through. So "fix this" built a pack from a partial list
        // and left mods enabled that asking the server would have taken off - and "fix this" is
        // plainly the button anybody presses. A choice between a good answer and a worse one is not
        // a choice worth offering.
        //
        // So when there is a server to ask, the button asks it, and the loader's own list becomes
        // the fallback for when it will not answer. Top left in both cases, out of the centre
        // column entirely: the loader stacks its own buttons down the middle and their number
        // varies with what went wrong, so any centred position is a collision waiting for the right
        // rejection - and it collided on the first one, landing on "Back to Server List".
        ServerData current = Minecraft.getInstance().getCurrentServer();
        String ip = current != null ? current.ip : JoinFix.currentAddress();
        event.addListener(onTop(screen, Button.builder(
                        Component.literal("WorldPack: fix this").withStyle(ChatFormatting.GREEN),
                        b -> askThenFix(screen, ip, current))
                .bounds(8, 8, 150, 20)
                .build()));
        if (screen != autoOpenedFor) {
            autoOpenedFor = screen;
            askThenFix(screen, ip, current);
        }
    }

    /**
     * The refusal screen this client last skipped past, so it is skipped once and no more.
     *
     * <p>A refused join goes straight to WorldPack's fix screen rather than leaving the player on
     * the loader's list with a button to find. But the loader's screen is the fix screen's parent,
     * and Back returns to it: opening the fix screen again every time that screen initialised
     * would leave no way back to the server list at all. So each refusal screen is skipped once.
     */
    private Screen autoOpenedFor;

    private void openOnce(Screen over, java.util.function.Supplier<Screen> next) {
        if (over == autoOpenedFor) return;
        autoOpenedFor = over;
        Minecraft mc = Minecraft.getInstance();
        // Next tick: this runs inside the refusal screen's own init.
        mc.execute(() -> {
            if (mc.screen == over) mc.setScreen(next.get());
        });
    }

    /**
     * The fix screen for a refusal, applying itself when this was WorldPack's own rejoin and the
     * fix needs no downloads. See {@link JoinFix#takeAutoRejoin}.
     */
    private static JoinFixScreen fixScreen(Screen parent, JoinPlan.Offer offer) {
        return JoinFixScreen.forRefusal(parent, offer, JoinFix.currentAddress());
    }

    /**
     * Asks the server for its whole mod list, then opens the fix screen.
     *
     * <p>The loader's refusal is one round of a conversation: on NeoForge it names the client's
     * extras first and what it lacks only on the next try, a restart later. A server that answers
     * the question (Forge's ping, or WorldPack's {@code ModListQuery} on NeoForge) describes both at
     * once, and that replaces the round as the fix's input - one restart for the whole join. A
     * server that answers nothing leaves the loader's list exactly as it was.
     *
     * <p>Off the render thread: it is a socket, and on a far server a slow one.
     */
    private void askThenFix(Screen refusal, String ip, ServerData current) {
        Minecraft mc = Minecraft.getInstance();
        Thread worker = new Thread(() -> {
            ServerCheck.Answer answer = ServerCheck.ask(ip);
            JoinPlan.Rejection seen = ServerCheck.compare(answer);
            mc.execute(() -> {
                if (mc.screen != refusal) return;
                if (answer.modded() && !seen.isEmpty()) {
                    JoinFix.rememberComplete(ip, seen);
                    JoinFix.rememberVersions(answer.mods());
                    WorldPackMod.LOGGER.info("{} listed its mods: fixing {} extra and {} missing "
                            + "in one go", ip, seen.extra().size(), seen.missing().size());
                }
                JoinPlan.Offer offer = JoinFix.offer();
                if (offer.tier() == JoinPlan.Tier.NOTHING_TO_DO) {
                    if (current != null) mc.setScreen(new ServerCheckScreen(refusal, current));
                    return;
                }
                mc.setScreen(JoinFixScreen.forRefusal(refusal, offer, ip));
            });
        }, "worldpack-refusal-check");
        worker.setDaemon(true);
        worker.start();
    }

    /** One button, one screen, in the top-left corner clear of the loader's centred column. */

    /**
     * The button this mod added to a vanilla screen, and the screen it was added to.
     *
     * <h2>Why it has to be drawn twice</h2>
     *
     * <p>A disconnect screen draws its message after its widgets. Vanilla can do that safely
     * because its own buttons sit below the message, but a long enough failure - a registry
     * mismatch naming forty entries, which is exactly the case this button exists for - wraps into
     * a block of text taller than the screen, and the top-left corner it is drawn over is where
     * this button is. The button was there and working the whole time; it was simply underneath.
     *
     * <p>Moving it does not fix it: text that overflows the screen has no corner left to move to.
     * So it stays where it is, stays a real widget so that it takes clicks, and is drawn a second
     * time after the screen has finished - over the message rather than under it.
     *
     * <p>Weak, so that holding onto it cannot keep a closed screen alive.
     */
    private static java.lang.ref.WeakReference<Screen> overlayScreen =
            new java.lang.ref.WeakReference<>(null);
    private static java.lang.ref.WeakReference<Button> overlayButton =
            new java.lang.ref.WeakReference<>(null);

    private static Button onTop(Screen screen, Button button) {
        overlayScreen = new java.lang.ref.WeakReference<>(screen);
        overlayButton = new java.lang.ref.WeakReference<>(button);
        return button;
    }

    /**
     * Draws the fix button again, over whatever the screen has painted on top of it.
     *
     * <p>Only for the one screen it was added to, and only while both are still alive - a stale
     * reference draws somebody else's button onto an unrelated screen, which is a worse bug than
     * the one this fixes. Purely visual: the widget underneath is what actually takes the click,
     * so the two cannot disagree about where it is.
     */
    @SubscribeEvent
    public void onScreenRendered(ScreenEvent.Render.Post event) {
        // Here because the connection screen is the last one that knows which server this is, and
        // a frame of it is the only moment the connection object exists to be asked. See
        // JoinFix.noticeConnecting: a mod mismatch is decided before there is a play connection,
        // so without this every note about a server is written under no server at all.
        JoinFix.noticeConnecting(event.getScreen());

        Button button = overlayButton.get();
        if (button == null || overlayScreen.get() != event.getScreen()) return;
        button.render(event.getGuiGraphics(), event.getMouseX(), event.getMouseY(),
                event.getPartialTick());
    }

    private static Button check(String label, java.util.function.Supplier<Screen> open, int y) {
        return Button.builder(Component.literal(label).withStyle(ChatFormatting.GREEN),
                        b -> Minecraft.getInstance().setScreen(open.get()))
                .bounds(8, y, 150, 20)
                .build();
    }

    /**
     * After a fix for a server, go back to that server instead of stopping at the main menu.
     *
     * <h2>What this is, and what it deliberately is not</h2>
     *
     * <p>It is the last step of an errand the player started. They pressed a button that said "fix
     * this and restart"; the fix happened, the restart happened, and the only thing left was to
     * find the server in the list again - a step the mod knew the answer to and used to make the
     * player do by hand.
     *
     * <p>It is <b>not</b> a retry loop, and the difference is the whole of why this is safe to
     * ship. Nothing here fixes anything: the address is armed by one press on one server, consumed
     * on the first title screen of the next launch, and never re-armed by anything that happens
     * afterwards. If the rejoin fails, the player is on a disconnect screen with the ordinary offer
     * on it and the next round costs a press, exactly as it did before. A version that fixed and
     * rejoined by itself would install mods chosen by whoever runs that server, whenever they change
     * their mod list, and could relaunch forever on a mod it cannot get - which is a far worse
     * failure than the click it would have saved.
     *
     * <h2>The guards</h2>
     *
     * <ul>
     *   <li><b>Not when the renames failed.</b> {@code failures} and {@code restartPending} both
     *       mean the loaded mods are not the ones that were asked for, so rejoining would meet the
     *       same rejection and the player would learn nothing from watching it happen again.</li>
     *   <li><b>Once per launch</b>, by the same one-shot guard the world hand-off uses, and consumed
     *       from the state so that it cannot survive into a later launch either.</li>
     *   <li><b>Off by a setting</b>, for anybody who would rather be put back at the menu.</li>
     * </ul>
     *
     * @return true when a reconnect was started, so the world hand-off is skipped
     */
    private boolean rejoinPendingServer() {
        if (!WPConfig.AUTO_REJOIN_SERVER.get()) return false;
        String address = WorldPackMod.state().takePendingServer();
        if (address == null || address.isBlank()) return false;

        if (WorldPackMod.state().restartPending || !WorldPackMod.state().failures.isEmpty()) {
            WorldPackMod.LOGGER.warn("Not rejoining {}: this launch is not running the mods the fix "
                    + "asked for.", address);
            return false;
        }

        Minecraft mc = Minecraft.getInstance();
        WorldPackMod.LOGGER.info("Rejoining {} after the fix that was made for it", address);
        JoinFix.markAutoRejoin(address);
        // Not now, and not on the next tick either. This runs on the first title screen, while the
        // game is still finishing its start-up, and whatever it opens once loading ends replaces the
        // connecting screen. That screen is the only thing ticking the connection, so the join went
        // on unseen and its refusal was never read: no fix screen, no log line, nothing on screen.
        whenSettled(mc, () -> {
            Screen here = mc.screen;
            if (here == null) return;
            ServerData data = knownServer(mc, address);
            ConnectScreen.startConnecting(here, mc, ServerAddress.parseString(address), data,
                    false, null);
        });
        return true;
    }

    /**
     * Runs {@code action} once loading has finished and the same screen has stayed up for a second.
     * Gives up after a minute, so a player who has wandered off into the menus is not yanked onto a
     * server long after the fact.
     */
    private static void whenSettled(Minecraft mc, Runnable action) {
        settle(mc, action, null, 0L, System.currentTimeMillis());
    }

    private static void settle(Minecraft mc, Runnable action, Screen seen, long since, long start) {
        java.util.concurrent.CompletableFuture.delayedExecutor(250,
                java.util.concurrent.TimeUnit.MILLISECONDS).execute(() -> mc.execute(() -> {
            long now = System.currentTimeMillis();
            Screen here = mc.screen;
            boolean calm = mc.getOverlay() == null && here != null;
            if (calm && here == seen && now - since >= 1000) {
                action.run();
                return;
            }
            if (now - start > 60_000) {
                WorldPackMod.LOGGER.warn("Gave up waiting for the menu to settle; not rejoining.");
                return;
            }
            boolean same = calm && here == seen;
            settle(mc, action, calm ? here : null, same ? since : now, start);
        }));
    }

    /** How many times a join that died on the socket is tried again. */
    private static final int DROPPED_JOIN_RETRIES = 4;

    private static String retryAddress = "";
    private static int retries;
    private static long lastRetry;

    /**
     * Connects again to the server a dropped join was for, if it has not been tried too often.
     *
     * <p>Counted per address and forgotten after a minute, so one bad evening does not use up the
     * retries for good, and a server that is simply down is given up on after a handful of tries
     * instead of being hammered.
     *
     * @return true when another attempt was started
     */
    private boolean retryDroppedJoin() {
        String address = JoinFix.currentAddress();
        if (address == null || address.isBlank()) return false;
        long now = System.currentTimeMillis();
        if (!address.equals(retryAddress) || now - lastRetry > 60_000L) {
            retryAddress = address;
            retries = 0;
        }
        if (retries >= DROPPED_JOIN_RETRIES) return false;
        retries++;
        lastRetry = now;

        WorldPackMod.LOGGER.info("The join to {} was cut off before it got anywhere; trying again "
                + "({} of {})", address, retries, DROPPED_JOIN_RETRIES);
        Minecraft mc = Minecraft.getInstance();
        java.util.concurrent.CompletableFuture.delayedExecutor(1, java.util.concurrent.TimeUnit.SECONDS)
                .execute(() -> mc.execute(() -> {
                    // The player moved on while we waited.
                    if (mc.screen == null
                            || !"DisconnectedScreen".equals(mc.screen.getClass().getSimpleName())) {
                        return;
                    }
                    Screen parent = new JoinMultiplayerScreen(new TitleScreen());
                    ServerData data = knownServer(mc, address);
                    ConnectScreen.startConnecting(parent, mc, ServerAddress.parseString(address), data,
                            false, null);
                }));
        return true;
    }

    /**
     * The player's own entry for this address, so their settings for it are kept.
     *
     * <p>Falls back to a bare entry when the server is not in their list - which is the ordinary
     * case for a direct connect, and works the same way vanilla's does.
     */
    private static ServerData knownServer(Minecraft mc, String address) {
        try {
            ServerList list = new ServerList(mc);
            list.load();
            ServerData found = list.get(address);
            if (found != null) return found;
        } catch (RuntimeException e) {
            // A server list that will not load is not a reason to refuse to connect.
            WorldPackMod.LOGGER.debug("Could not read the server list: {}", e.toString());
        }
        return new ServerData(address, address, ServerData.Type.OTHER);
    }

    /** Opens the waiting world or server once mod loading has really ended. */
    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        if (!pendingWaitsForLoading || ClientModLoader.isLoading()) return;
        pendingWaitsForLoading = false;
        if (pendingWorldConsumed) return;
        WorldPackMod.LOGGER.info("Mods finished loading");
        pendingWorldConsumed = true;
        com.example.worldpack.core.PackIcons.remember(WorldPackMod.gameDir());
        PackPictures.refresh();
        boolean nothingWaiting = WorldPackMod.state().pendingWorld.isBlank()
                && WorldPackMod.state().pendingServer.isBlank();
        if (!rejoinPendingServer()) openPendingWorld();
        Minecraft mc = Minecraft.getInstance();
        if (nothingWaiting && mc.screen instanceof TitleScreen) {
            Screen crash = unseenCrash(mc.screen);
            if (crash != null) mc.setScreen(crash);
        }
        if (elsewhere != null) mc.setScreen(elsewhere.apply(mc.screen));
    }

    /**
     * After a relaunch triggered by a profile switch, drop the player straight into the world that
     * caused it. Without this, switching profiles costs a relaunch <em>and</em> a hunt through the
     * world list.
     */
    private void openPendingWorld() {
        if (!WPConfig.AUTO_OPEN_PENDING_WORLD.get()) return;
        String levelId = WorldPackMod.state().takePendingWorld();
        if (levelId == null || levelId.isBlank()) return;

        Minecraft mc = Minecraft.getInstance();
        if (!mc.getLevelSource().levelExists(levelId)) {
            WorldPackMod.LOGGER.warn("Cannot re-open '{}' - the save is gone", levelId);
            return;
        }
        WorldPackMod.LOGGER.info("Opening '{}' after the profile switch", levelId);
        Screen back = mc.screen;
        mc.createWorldOpenFlows().openWorld(levelId, () -> mc.setScreen(back));
    }

    // ------------------------------------------------------------- the operator menu

    /**
     * Tells the server which WorldPack this client is running.
     *
     * <p>The version and the menu format - the server already knows we have <em>a</em> WorldPack,
     * because the channel negotiated. What it cannot know is whether our menus match, which decides
     * whether {@code /worldpack menu} sends this player a real screen or falls back to the chest.
     * The channel itself carries a protocol number rather than the mod version, deliberately: see
     * {@code WorldPackNet}, where getting that wrong is a lockout rather than a missing menu.
     *
     * <p>Guarded by {@code hasChannel}, so joining a server without WorldPack sends nothing at all
     * rather than a payload the other end has no handler for.
     *
     * <p>Separate from {@link #onLoggingIn} below, which returns immediately on anything but a
     * singleplayer world - this one is for real servers above all.
     */
    @SubscribeEvent
    public void onJoinWorked(ClientPlayerNetworkEvent.LoggingIn event) {
        // Got in, so nothing WorldPack noted about this server describes it any more. Done here
        // rather than on the fix screen because that screen only knows what was attempted; this
        // is the one place that knows it worked.
        //
        // Handed to JoinFix whole rather than done here, because there is a second half that has to
        // follow it and must not be a second listener: the configuration phase may have written a
        // note about this very server moments ago, and clearing the notes without replaying it
        // would throw away the answer. Two listeners on one event run in whichever order the bus
        // feels like, and one of those orders is wrong.
        ServerData joined = Minecraft.getInstance().getCurrentServer();
        JoinFix.loggedIn(joined == null ? null : joined.ip);
    }

    @SubscribeEvent
    public void onGreetServer(ClientPlayerNetworkEvent.LoggingIn event) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null || !connection.hasChannel(NetChannel.HelloPayload.TYPE)) return;
        NetChannel.sendHello();
    }

    // ------------------------------------------------------- playtime

    /** The pack this session counts toward, when it started, and whether it is on a server. */
    private static volatile String sessionPack = "";
    private static long sessionStart;
    private static boolean sessionOnServer;

    /**
     * Starts timing a session for the modpack home page. Singleplayer worlds already count their own
     * time in their statistics, so for them this only notes the pack; a server keeps nothing on
     * this machine, so there the minutes are counted here. See {@code core.Playtime}.
     */
    @SubscribeEvent
    public void onTimeStart(ClientPlayerNetworkEvent.LoggingIn event) {
        Minecraft mc = Minecraft.getInstance();
        Path gameDir = WorldPackMod.gameDir();
        sessionStart = System.currentTimeMillis();
        sessionOnServer = mc.getSingleplayerServer() == null;
        sessionPack = "";
        if (!sessionOnServer) {
            String levelId = levelIdOf(mc);
            if (levelId != null) sessionPack = Storage.loadWorldRecord(gameDir, levelId).profile;
            return;
        }
        // Which pack is loaded means comparing every pack with the mods folder: off the render
        // thread, since it reads every jar's manifest.
        Thread worker = new Thread(() -> {
            try {
                List<com.example.worldpack.core.ModJar> jars =
                        com.example.worldpack.core.ModFolderScanner.scan(gameDir);
                for (LoadoutProfile pack : Storage.loadProfiles(gameDir)) {
                    if (LoadoutApplier.matchesDisk(pack, jars)) {
                        sessionPack = pack.name;
                        return;
                    }
                }
            } catch (RuntimeException e) {
                WorldPackMod.LOGGER.debug("Could not tell which pack is loaded: {}", e.toString());
            }
        }, "worldpack-playtime");
        worker.setDaemon(true);
        worker.start();
    }

    @SubscribeEvent
    public void onTimeStop(ClientPlayerNetworkEvent.LoggingOut event) {
        String pack = sessionPack;
        sessionPack = "";
        if (pack == null || pack.isBlank() || sessionStart == 0) return;
        long minutes = (System.currentTimeMillis() - sessionStart) / 60_000L;
        sessionStart = 0;
        HomeData.played(WorldPackMod.gameDir(), pack, sessionOnServer ? minutes : 0);
        ModpackHomeScreen.stale();
    }

    // ------------------------------------------------------- per-world options

    @SubscribeEvent
    public void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() == null) return; // a real server's world is not ours to track

        String levelId = levelIdOf(mc);
        if (levelId == null) return;
        currentLevelId = levelId;

        Path gameDir = WorldPackMod.gameDir();
        WorldRecord record = Storage.loadWorldRecord(gameDir, levelId);

        // Record what actually loaded. This is what later warns the player that switching a mod off
        // would strand content already saved in this world.
        // Our own id is deliberately excluded: it is always on, so recording it could only ever
        // produce a warning telling the player to re-enable the mod showing them the warning.
        Set<String> loaded = ModList.get().getMods().stream()
                .map(m -> m.getModId())
                .filter(id -> !WorldPackMod.MODID.equals(id))
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        boolean grew = record.everLoadedMods.addAll(loaded);

        // A world created from inside a pack joins that pack. Only ever applied to a world that has
        // no pack yet, so re-entering an existing world can never silently reassign it.
        if (!packForNextNewWorld.isEmpty()) {
            if (record.profile == null || record.profile.isBlank()) {
                record.profile = packForNextNewWorld;
                grew = true;
                WorldPackMod.LOGGER.info("'{}' joins the pack '{}'", levelId, packForNextNewWorld);
            }
            packForNextNewWorld = "";
        }

        if (WPConfig.PER_WORLD_OPTIONS.get()) {
            WorldOptionsSnapshot wanted = effectiveOptions(gameDir, record);
            if (wanted != null) {
                globalBackup = OptionsBridge.capture(mc.options);
                OptionsBridge.apply(mc.options, wanted);
            }
        }

        if (grew) Storage.saveWorldRecord(gameDir, record);
    }

    /**
     * The video settings this world should open with.
     *
     * <p>A world's own snapshot beats its pack's: the pack's is a default a modpack author shipped,
     * the world's is something the player set deliberately here. A pack default is what lets a
     * Performance pack actually lower render distance rather than only removing mods.
     *
     * @return the settings to apply, or {@code null} when neither manages them and the player's
     *         global settings should simply be left alone
     */
    private static WorldOptionsSnapshot effectiveOptions(Path gameDir, WorldRecord record) {
        if (record.options != null) return record.options;
        if (record.profile == null || record.profile.isBlank()) return null;
        for (LoadoutProfile pack : Storage.loadProfiles(gameDir)) {
            if (pack.name.equalsIgnoreCase(record.profile)) return pack.options;
        }
        return null;
    }

    @SubscribeEvent
    public void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        if (currentLevelId == null) return;
        Minecraft mc = Minecraft.getInstance();
        Path gameDir = WorldPackMod.gameDir();

        if (globalBackup != null) {
            // Anything the player changed in-game belongs to this world, so read it back before
            // putting the global settings in place.
            WorldRecord record = Storage.loadWorldRecord(gameDir, currentLevelId);
            // Only a world that manages its own settings absorbs in-game changes. If the values came
            // from the pack, writing them back here would silently turn a pack default into a
            // per-world override the player never asked for.
            if (record.options != null) {
                record.options = OptionsBridge.capture(mc.options);
                Storage.saveWorldRecord(gameDir, record);
            }
            OptionsBridge.apply(mc.options, globalBackup);
            globalBackup = null;
        }
        currentLevelId = null;
    }

    /** The save folder name of the running integrated server. */
    private static String levelIdOf(Minecraft mc) {
        try {
            Path root = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            Path name = root.getFileName();
            return name == null ? null : name.toString();
        } catch (Exception e) {
            WorldPackMod.LOGGER.warn("Could not work out which save is open", e);
            return null;
        }
    }

    public static Component modName() {
        return Component.translatable("worldpack.title");
    }
}
