package com.example.worldpack.client;

import com.example.worldpack.core.JoinPlan.Rejection;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Reading which mods a server refused over, off the screens the loaders show for it. */
class RefusalScreenTest {
    private static ResourceLocation id(String text) {
        return ResourceLocation.tryParse(text);
    }

    /** Forge's screen: one direction at a time, and a flag that says which. */
    private static final class ForgeScreen extends Screen {
        final Map<ResourceLocation, String> missingModData;
        final Map<ResourceLocation, String> mismatchedModData;
        final boolean mismatchedDataFromServer;

        ForgeScreen(boolean clientHasThem, List<String> oneSided, List<String> versions) {
            super(Component.literal(""));
            this.missingModData = map(oneSided);
            this.mismatchedModData = map(versions);
            this.mismatchedDataFromServer = clientHasThem;
        }

        private static Map<ResourceLocation, String> map(List<String> ids) {
            return ids.stream().collect(Collectors.toMap(RefusalScreenTest::id, x -> ""));
        }
    }

    /** NeoForge's: every channel with its own reason. */
    private static final class NeoForgeScreen extends Screen {
        final Map<ResourceLocation, Component> mismatchedChannelData = new LinkedHashMap<>();

        NeoForgeScreen() {
            super(Component.literal(""));
        }

        NeoForgeScreen with(String channel, String key) {
            this.mismatchedChannelData.put(id(channel),
                    Component.literal("Channel: ").append(Component.translatable(key)));
            return this;
        }
    }

    private static final class DisconnectedScreen extends Screen {
        final Component reason;

        DisconnectedScreen(String reason) {
            super(Component.literal("Lost"));
            this.reason = Component.literal(reason);
        }
    }

    @Test
    void forgeSaysWhichSideHasTheMod() {
        Rejection ours = JoinFix.read(new ForgeScreen(true, List.of("alpha:main"), List.of()));
        assertEquals(List.of("alpha"), ours.extra());
        assertEquals(List.of(), ours.missing());
        Rejection theirs = JoinFix.read(new ForgeScreen(false, List.of("beta:main"), List.of("gamma:net")));
        assertEquals(List.of(), theirs.extra());
        assertEquals(List.of("beta"), theirs.missing());
        assertEquals(List.of("gamma"), theirs.versions());
    }

    @Test
    void neoForgeSaysItForEveryChannel() {
        Rejection read = JoinFix.read(new NeoForgeScreen()
                .with("alpha:a", "neoforge.network.negotiation.failure.missing.client.server")
                .with("beta:b", "neoforge.network.negotiation.failure.missing.server.client")
                .with("gamma:c", "neoforge.network.negotiation.failure.version.mismatch"));
        assertEquals(List.of("alpha"), read.extra());
        assertEquals(List.of("beta"), read.missing());
        assertEquals(List.of("gamma"), read.versions());
    }

    @Test
    void minecraftsOwnRegistryMessageNamesTheMods() {
        DisconnectedScreen screen = new DisconnectedScreen("Received 2 registries with unknown keys from server: "
                + "minecraft:block / create:cogwheel, minecraft:item / minecraft:x");
        assertTrue(JoinFix.isMismatchScreen(screen));
        assertEquals(List.of("create"), JoinFix.read(screen).missing());
    }

    @Test
    void anOrdinaryDisconnectIsNotAboutMods() {
        assertFalse(JoinFix.isMismatchScreen(new DisconnectedScreen("You are banned")));
        assertFalse(JoinFix.isMismatchScreen(null));
    }

    /** The mod reads the loader's screen by these names; an update that renames them breaks it silently. */
    @Test
    void theLoadersScreenStillHasTheFieldsWeRead() throws Exception {
        String neo = "net.neoforged.neoforge.client.gui.ModMismatchDisconnectedScreen";
        String forge = "net.minecraftforge.client.gui.ModMismatchDisconnectedScreen";
        boolean onNeo = getClass().getResource("/" + neo.replace('.', '/') + ".class") != null;
        Class<?> real = Class.forName(onNeo ? neo : forge, false, getClass().getClassLoader());
        Set<String> has = Arrays.stream(real.getDeclaredFields()).map(java.lang.reflect.Field::getName)
                .collect(Collectors.toSet());
        Set<String> read = onNeo ? Set.of("mismatchedChannelData")
                : Set.of("missingModData", "mismatchedModData", "mismatchedDataFromServer");
        assertTrue(has.containsAll(read), has.toString());
    }
}
