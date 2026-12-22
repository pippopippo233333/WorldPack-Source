package com.example.worldpack.client;

import com.example.worldpack.WPConfig;
import com.example.worldpack.WorldPackMod;
import com.example.worldpack.client.screen.OperatorScreen;
import com.example.worldpack.core.CoreConfig;
import com.example.worldpack.core.Credentials;
import com.example.worldpack.core.LoadoutApplier;
import com.example.worldpack.core.ModJar;
import com.example.worldpack.net.NetChannel;
import com.example.worldpack.net.WorldPackNet;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Everything WorldPack does that a dedicated server must never load.
 *
 * <p>This class exists to be <em>unreachable</em> from the server, not merely unused by it. A
 * client-only class named in the body of a method a dedicated server executes is enough for the
 * verifier to resolve it, and the mod then dies at boot with a {@code NoClassDefFoundError} on a
 * class the server was never going to call. Keeping the client wiring behind a class boundary is
 * what makes the guard real rather than decorative.
 *
 * <p>On NeoForge the boundary is this annotation: a mod may have several {@code @Mod} entrypoints,
 * and one restricted to {@link Dist#CLIENT} is simply not constructed on a server. Forge 1.20.1 has
 * no {@code dist()} on {@code @Mod} and reaches the equivalent class through
 * {@code DistExecutor.unsafeRunWhenOn}. Same split, same class name, different mechanism — one of
 * the platform differences between the two versions.
 *
 * <p>The config is registered here rather than in the common entrypoint because it is a
 * {@link ModConfig.Type#CLIENT} config: a dedicated server never loads one, so reading
 * {@link WPConfig} there would throw rather than return a default. Server settings, when they
 * exist, get their own spec.
 */
@Mod(value = WorldPackMod.MODID, dist = Dist.CLIENT)
public class WorldPackClient {

    /**
     * NeoForge injects the same {@link ModContainer} the common entrypoint would have been given,
     * and this constructor runs after that one: "entrypoints for all dists are always run before
     * entrypoints for a single dist".
     */
    public WorldPackClient(ModContainer container) {
        container.registerConfig(ModConfig.Type.CLIENT, WPConfig.SPEC, "worldpack-client.toml");

        // A key from before the move, taken out of this instance and put in the global file.
        // Waited for rather than read here: registerConfig only registers the spec, and the file
        // behind it is not read until later, so asking for a value in this constructor throws
        // "Cannot get config value before config is loaded" and takes the whole game down with it.
        container.getEventBus().addListener(WorldPackClient::adoptOldKey);

        // Hand core the settings it needs. It must be told rather than reach for
        // WPConfig itself: that is a CLIENT spec, and core is shared with a server that never
        // loads one. Suppliers, not copies, so a config edit still takes effect at once.
        CoreConfig.install(WPConfig.PROTECTED_MODS::get, WPConfig.EXTRA_PACK_ROOTS::get,
                WPConfig.AUTO_RELAUNCH::get);
        // Where this side keeps its worlds. It is also the default, and stated anyway: the server
        // states its own, and a pair of one-line answers in the two entrypoints is how anybody
        // reading either of them finds out that core does not decide this.
        CoreConfig.installWorldFolder((gameDir, levelId) ->
                gameDir.resolve("saves").resolve(levelId));

        // The core/loader half of startup - jar renames and reading what the locator did. It is
        // kept in WorldPackMod because it owns the state it writes.
        WorldPackMod.boot();

        // Jars that turned up in mods/ on their own, disabled on the way out rather than now.
        //
        // The client cannot do what the server's agent does. By the time any mod code runs, the
        // loader has already scanned mods/, already loaded these jars and - on Windows - is holding
        // them open, so a rename here fails outright. What is achievable is that they are off from
        // the *next* launch, which is what LoadoutApplier.parkOnExit arranges. One session of
        // exposure, and on a client that is a cosmetic problem rather than the boot crash the same
        // jar would be on a server.
        LoadoutApplier.parkOnExit(WorldPackMod.gameDir(),
                WorldPackMod.arrivals().stream().map(ModJar::fileName).toList());

        // The operator menu's channel, and the client half of it.
        //
        // Registration happens on both sides because a channel exists only where both ends declare
        // it, and NetChannel names no client class so it is safe on a server. The screen that draws
        // an arriving menu is *installed* here rather than named there, for the reason this whole
        // class exists: a client class mentioned in a body a dedicated server executes is enough
        // for the verifier to load it. Same shape as CoreConfig above - the side-specific half
        // arrives as a lambda from whichever entrypoint is running.
        container.getEventBus().addListener(NetChannel::register);
        container.getEventBus().addListener(NetChannel::onConfiguring);
        WorldPackNet.installClient(OperatorScreen::handle, NetChannel::sendAction);

        // What a server answers the hello with. Installed rather than called from the channel, so
        // that no client class is named in a body a dedicated server verifies.
        WorldPackNet.installModsClient(com.example.worldpack.client.JoinFix::serverToldUs);
        WorldPackNet.installModsEarlyClient(com.example.worldpack.client.JoinFix::serverToldUsEarly);
        // How to ask a server for a mod's picture, and what to do when it answers. Installed
        // rather than named, for the same reason everything else on this line is.
        WorldPackNet.installLogoClient(NetChannel::sendLogoTake,
                com.example.worldpack.client.ServerLogos::arrived);

        // The pack-file half. Installed here for the same reason as the line above: this is the
        // client entrypoint, and it is the only place allowed to hand client code to the net layer.
        com.example.worldpack.client.PackShareClient.install();
        com.example.worldpack.client.PackShareClient.installAsker(NetChannel::sendTake);
        com.example.worldpack.client.PackShareClient.installOpener(() -> {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            // Never over a screen that is already ours: an offer arriving while the download runs
            // would throw away the screen showing its progress.
            if (mc.screen instanceof com.example.worldpack.client.screen.PackOfferScreen) return;
            mc.setScreen(new com.example.worldpack.client.screen.PackOfferScreen(mc.screen));
        });

        NeoForge.EVENT_BUS.register(new ClientEvents());
        container.getEventBus().addListener(MenuKey::register);
        NeoForge.EVENT_BUS.addListener(MenuKey::onTick);
        container.getEventBus().addListener(ClientEvents::onClientSetup);
    }

    /**
     * Moves a CurseForge key left in this instance's config into the global file.
     *
     * <p>Runs when the client config has actually been loaded, which is the earliest moment its
     * values can be read at all. Once only: {@code save()} writes the file back, and a migration
     * that ran again on the reload that causes would be reading a setting it had just blanked.
     *
     * <p>Harmless when there is nothing to move - {@link Credentials#adopt} answers false for a
     * blank setting, which is what every instance created after the move has.
     */
    private static void adoptOldKey(ModConfigEvent.Loading event) {
        if (migrated || event.getConfig().getSpec() != WPConfig.SPEC) return;
        migrated = true;
        if (Credentials.adopt(WPConfig.CURSEFORGE_API_KEY.get())) {
            WPConfig.CURSEFORGE_API_KEY.set("");
            WPConfig.CURSEFORGE_API_KEY.save();
        }
    }

    /** Whether the one-off key migration has already been done this launch. */
    private static boolean migrated;
}
