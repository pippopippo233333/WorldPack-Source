package com.example.worldpack.core;

import com.example.worldpack.TestGame;
import com.example.worldpack.core.JoinPlan.Offer;
import com.example.worldpack.core.JoinPlan.Rejection;
import com.example.worldpack.core.JoinPlan.Tier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.example.worldpack.TestGame.mod;
import static org.junit.jupiter.api.Assertions.*;

/** What is offered after a server refused, and whether the pack built from it could get in. */
class JoinPlanTest {
    @TempDir
    Path folder;
    private TestGame game;

    @BeforeEach
    void instance() throws Exception {
        this.game = new TestGame(this.folder);
    }

    private static Rejection missing(String... ids) {
        return new Rejection(List.of(), List.of(ids), List.of());
    }

    private static Rejection extra(String... ids) {
        return new Rejection(List.of(ids), List.of(), List.of());
    }

    private static LoadoutProfile pack(String name, String... mods) {
        LoadoutProfile pack = new LoadoutProfile(name);
        pack.enabledMods.addAll(List.of(mods));
        return pack;
    }

    /** The mods that would really load with this pack. */
    private Set<String> loads(LoadoutProfile pack) {
        Set<String> out = new TreeSet<>();
        for (ModJar jar : LoadoutApplier.resolve(pack, this.game.jars())) {
            out.add(jar.modIds().get(0) + " " + jar.primaryVersion());
        }
        return out;
    }

    @Test
    void aModThatIsNotHereIsDownloaded() throws Exception {
        this.game.on(mod("alpha", "1.0"));
        Offer offer = JoinPlan.decide(missing("Server_Mod"), this.game.jars(), List.of());
        assertEquals(Tier.NEEDS_DOWNLOAD, offer.tier());
        assertEquals(List.of("server_mod"), offer.absent());
    }

    @Test
    void aModThatIsOffIsOnlyTurnedOn() throws Exception {
        this.game.on(mod("alpha", "1.0")).off(mod("beta", "1.0"));
        Offer offer = JoinPlan.decide(missing("beta"), this.game.jars(), List.of());
        assertEquals(Tier.BUILD_FROM_DISK, offer.tier());
        assertFalse(offer.needsNetwork());
        assertEquals(Set.of("alpha 1.0", "beta 1.0"),
                loads(JoinPlan.buildFor("J", missing("beta"), this.game.jars())));
    }

    @Test
    void aModTheServerRefusesIsTurnedOffAndNotDownloaded() throws Exception {
        this.game.on(mod("alpha", "1.0")).on(mod("beta", "1.0"));
        Offer offer = JoinPlan.decide(extra("beta"), this.game.jars(), List.of());
        assertTrue(offer.isTrimOnly());
        assertEquals(List.of("beta"), offer.remove());
        assertEquals(Set.of("alpha 1.0"), loads(JoinPlan.buildFor("J", extra("beta"), this.game.jars())));
    }

    @Test
    void whatNeedsARefusedModGoesToo() throws Exception {
        this.game.on(mod("corgilib", "1.0")).on(mod("biomes", "1.0").needs("corgilib"))
                .on(mod("addon", "1.0").needs("biomes")).on(mod("alpha", "1.0"));
        // Left on, any of them would switch corgilib back on and the server would refuse again.
        assertEquals(Set.of("alpha 1.0"), loads(JoinPlan.buildFor("J", extra("corgilib"), this.game.jars())));
        assertEquals(Set.of("biomes", "addon"),
                Set.copyOf(JoinPlan.collateral(extra("corgilib"), this.game.jars())));
    }

    @Test
    void aServerOnlyRequirementDoesNotRemoveAMod() throws Exception {
        this.game.on(mod("lib", "1.0")).on(mod("alpha", "1.0").needs("lib", "SERVER"));
        assertEquals(Set.of("alpha 1.0"), loads(JoinPlan.buildFor("J", extra("lib"), this.game.jars())));
    }

    @Test
    void aJarCarryingARefusedModIsTurnedOff() throws Exception {
        this.game.on(mod("bundle", "1.0").carries(mod("aeronautics", "1.0"))).on(mod("alpha", "1.0"));
        assertEquals(Set.of("alpha 1.0"), loads(JoinPlan.buildFor("J", extra("aeronautics"), this.game.jars())));
    }

    @Test
    void aModInsideAnotherIsNotMissing() throws Exception {
        this.game.on(mod("tacz", "1.0").carries(mod("bedrock", "2.2.2")));
        assertEquals(List.of(), JoinPlan.decide(missing("bedrock"), this.game.jars(), List.of()).absent());
    }

    @Test
    void theWrongVersionIsNotHavingIt() throws Exception {
        this.game.on(mod("lib", "2.0.0"));
        Offer offer = JoinPlan.decide(missing("lib"), this.game.jars(), List.of(), Map.of("lib", "1.4.0"));
        assertEquals(Tier.NEEDS_DOWNLOAD, offer.tier());
        assertEquals(List.of("lib"), offer.absent());
    }

    @Test
    void theServersVersionIsUsedOverANewerOne() throws Exception {
        this.game.on(mod("lib", "2.0.0")).off(mod("lib", "1.4.0"));
        LoadoutProfile pack = JoinPlan.buildFor("J", missing("lib"), this.game.jars(), Map.of("lib", "1.4.0"));
        assertEquals(Set.of("lib 1.4.0"), loads(pack));
    }

    @Test
    void theBuildsThatRunNowAreKept() throws Exception {
        this.game.on(mod("alpha", "1.0")).off(mod("alpha", "2.0")).on(mod("beta", "1.0"));
        assertEquals(Set.of("alpha 1.0"), loads(JoinPlan.buildFor("J", extra("beta"), this.game.jars())));
    }

    @Test
    void aPackThatFitsIsOfferedFirst() throws Exception {
        this.game.on(mod("alpha", "1.0")).off(mod("beta", "1.0"));
        LoadoutProfile fits = pack("Fits", "alpha", "beta");
        Offer offer = JoinPlan.decide(missing("beta"), this.game.jars(), List.of(pack("Not", "alpha"), fits));
        assertEquals(Tier.SWITCH_TO_PACK, offer.tier());
        assertSame(fits, offer.pack());
    }

    @Test
    void anEmptyPackIsNoAnswerToOneModTooMany() throws Exception {
        this.game.on(mod("alpha", "1.0")).on(mod("beta", "1.0"));
        Offer offer = JoinPlan.decide(extra("beta"), this.game.jars(), List.of(pack("Vanilla")));
        assertEquals(Tier.BUILD_FROM_DISK, offer.tier());
    }

    @Test
    void theRunningPackIsNeverTheAnswer() throws Exception {
        this.game.on(mod("alpha", "1.0"));
        Offer offer = JoinPlan.decide(missing("alpha"), this.game.jars(), List.of(pack("Running", "alpha")));
        assertNotEquals(Tier.SWITCH_TO_PACK, offer.tier());
    }

    @Test
    void worldPackItselfIsNeverTheProblem() throws Exception {
        this.game.on(mod("worldpack", "1.0"));
        assertEquals(Tier.NOTHING_TO_DO, JoinPlan.decide(extra("worldpack"), this.game.jars(), List.of()).tier());
        assertEquals(Tier.NOTHING_TO_DO, JoinPlan.decide(missing("worldpack"), this.game.jars(), List.of()).tier());
    }

    @Test
    void anotherBuildOnBothSidesIsSaid() throws Exception {
        this.game.on(mod("alpha", "1.0"));
        Rejection clash = new Rejection(List.of(), List.of(), List.of("alpha"));
        assertEquals(Tier.VERSION_CLASH, JoinPlan.decide(clash, this.game.jars(), List.of()).tier());
        // Uninstalled since: then it is an ordinary missing mod.
        Rejection gone = new Rejection(List.of(), List.of(), List.of("beta"));
        assertEquals(List.of("beta"), JoinPlan.decide(gone, this.game.jars(), List.of()).absent());
    }

    @Test
    void aSecondRefusalKeepsWhatTheFirstSaid() {
        JoinNotes.merge(this.folder, "Example.net", extra("mine"));
        Rejection both = JoinNotes.merge(this.folder, "example.net", missing("theirs"));
        assertEquals(List.of("mine"), both.extra());
        assertEquals(List.of("theirs"), both.missing());
        assertTrue(JoinNotes.read(this.folder, "other.net").isEmpty(), "each server has its own");
    }

    @Test
    void aModRefusedBothWaysIsAVersionProblem() {
        JoinNotes.merge(this.folder, "s", missing("alpha"));
        Rejection now = JoinNotes.merge(this.folder, "s", extra("alpha"));
        assertEquals(List.of("alpha"), now.versions());
        assertTrue(now.isEmpty(), "installing and removing it in turns never ends");
        JoinNotes.clear(this.folder, "s");
        assertEquals(List.of(), JoinNotes.read(this.folder, "s").versions());
    }

    @Test
    void versionsAreTheSameHoweverTheyAreWritten() {
        assertTrue(Versions.same("1.4.0", "1.4.0", null));
        assertTrue(Versions.same("1.20.1-1.4.0", "1.4.0", "lib-1.20.1-1.4.0.jar"));
        assertFalse(Versions.same("1.4.0", "2.0.0", "lib-2.0.0.jar"));
        assertFalse(Versions.same(null, "1.0", "lib.jar"));
        assertFalse(Versions.same("", "1.0", "lib.jar"));
    }
}
