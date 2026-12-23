package com.example.worldpack.core;

import com.example.worldpack.TestGame;
import com.example.worldpack.loader.PendingPlan;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.example.worldpack.TestGame.mod;
import static org.junit.jupiter.api.Assertions.*;

/** From a pack to the files in mods/: what is worked out, written, renamed and undone. */
class SwitchTest {
    @TempDir
    Path folder;
    private TestGame game;

    @BeforeEach
    void instance() throws Exception {
        this.game = new TestGame(this.folder);
    }

    private static LoadoutProfile pack(String name, String... mods) {
        LoadoutProfile pack = new LoadoutProfile(name);
        pack.enabledMods.addAll(List.of(mods));
        return pack;
    }

    /** The whole way: worked out in the game, through the plan file, done by the helper. */
    private List<String> switchTo(LoadoutProfile pack) throws Exception {
        PendingPlan plan = PendingPlan.create(pack.name, "");
        for (LoadoutApplier.Rename r : LoadoutApplier.plan(pack, this.game.jars())) {
            plan.actions.put(r.jar().fileName(), r.enable());
        }
        plan.write(this.folder);
        return PendingPlan.read(this.folder).execute(this.folder);
    }

    @Test
    void turnsOnOnlyThePacksMods() throws Exception {
        this.game.on(mod("alpha", "1.0")).on(mod("beta", "1.0")).off(mod("gamma", "1.0"));
        assertEquals(List.of(), switchTo(pack("P", "alpha", "gamma")));
        assertEquals(List.of("alpha-1.0.jar", "beta-1.0.jar.disabled", "gamma-1.0.jar"), this.game.files());
    }

    @Test
    void goingBackRestoresEveryFile() throws Exception {
        this.game.on(mod("alpha", "1.0")).on(mod("beta", "1.0")).off(mod("gamma", "1.0"));
        List<String> before = this.game.files();
        switchTo(pack("P", "gamma"));
        assertNotEquals(before, this.game.files());
        switchTo(pack("Q", "alpha", "beta"));
        assertEquals(before, this.game.files());
    }

    @Test
    void aPackAlreadyLoadedNeedsNoRename() throws Exception {
        this.game.on(mod("alpha", "1.0")).off(mod("beta", "1.0"));
        assertEquals(List.of(), LoadoutApplier.plan(pack("P", "alpha"), this.game.jars()));
    }

    @Test
    void worldPackAndLibrariesStayOn() throws Exception {
        this.game.on(mod("worldpack", "1.0")).library("kotlin-lib.jar").on(mod("alpha", "1.0"));
        switchTo(pack("Empty"));
        assertEquals(List.of("alpha-1.0.jar.disabled", "kotlin-lib.jar", "worldpack-1.0.jar"), this.game.files());
    }

    @Test
    void aRequiredModComesOnWithIt() throws Exception {
        this.game.off(mod("alpha", "1.0").needs("lib")).off(mod("lib", "1.0").needs("deep")).off(mod("deep", "1.0"));
        switchTo(pack("P", "alpha"));
        assertEquals(List.of("alpha-1.0.jar", "deep-1.0.jar", "lib-1.0.jar"), this.game.files());
    }

    @Test
    void onlyOneBuildOfAModIsOn() throws Exception {
        this.game.on(mod("alpha", "1.9")).off(mod("alpha", "1.10"));
        switchTo(pack("P", "alpha"));
        // 1.10 is newer than 1.9, which comparing them as text gets wrong.
        assertEquals(List.of("alpha-1.10.jar", "alpha-1.9.jar.disabled"), this.game.files());
    }

    @Test
    void aPinnedBuildWinsOverANewerOne() throws Exception {
        this.game.off(mod("alpha", "1.0")).on(mod("alpha", "2.0"));
        LoadoutProfile pack = pack("P", "alpha");
        pack.jarFor.put("alpha", "alpha-1.0.jar");
        switchTo(pack);
        assertEquals(List.of("alpha-1.0.jar", "alpha-2.0.jar.disabled"), this.game.files());
    }

    @Test
    void anUpdatedFileIsStillInThePack() throws Exception {
        this.game.on(mod("create", "0.5.1"));
        LoadoutProfile pack = LoadoutProfile.fromCurrentlyLoaded("P", this.game.jars());
        Files.delete(this.folder.resolve("mods/create-0.5.1.jar"));
        this.game.off(mod("create", "0.5.2"));
        switchTo(pack);
        assertEquals(List.of("create-0.5.2.jar"), this.game.files());
    }

    @Test
    void aFailedStartPutsTheOldModsBack() throws Exception {
        this.game.on(mod("alpha", "1.0")).off(mod("beta", "1.0"));
        List<String> before = this.game.files();
        Rollback.arm(this.folder, "Old", "world", this.game.jars());
        switchTo(pack("New", "beta"));

        assertFalse(Rollback.failedToStart(Rollback.readAndCount(this.folder)), "the first start is only counted");
        Rollback.Snapshot second = Rollback.readAndCount(this.folder);
        assertTrue(Rollback.failedToStart(second));
        assertEquals("Old", second.profile());
        assertEquals(List.of(), Rollback.restore(this.folder, second));
        assertEquals(before, this.game.files());
        assertNull(Rollback.readAndCount(this.folder), "undone once, not at every start");
    }

    @Test
    void aStartThatWorkedIsNeverUndone() throws Exception {
        this.game.on(mod("alpha", "1.0"));
        Rollback.arm(this.folder, "Old", "", this.game.jars());
        Rollback.readAndCount(this.folder);
        Rollback.proved(this.folder);
        assertNull(Rollback.readAndCount(this.folder));
    }

    @Test
    void whatTheHelperDidReachesTheGameOnce() throws Exception {
        PendingPlan plan = PendingPlan.create("Pack é 雪", "My World");
        plan.server = "play.example.net:25565";
        plan.writeApplied(this.folder, List.of("x.jar (file is gone)"));
        LoadoutState state = LoadoutState.read(this.folder);
        assertEquals("Pack é 雪", state.appliedProfile);
        assertEquals("My World", state.pendingWorld);
        assertEquals("play.example.net:25565", state.pendingServer);
        assertEquals(List.of("x.jar (file is gone)"), state.failures);
        assertEquals("", LoadoutState.read(this.folder).pendingWorld, "or every later start opens that world");
    }
}
