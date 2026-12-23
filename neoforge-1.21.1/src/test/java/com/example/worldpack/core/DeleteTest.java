package com.example.worldpack.core;

import com.example.worldpack.TestGame;
import com.example.worldpack.loader.PendingPlan;
import com.example.worldpack.server.ServerWorlds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static com.example.worldpack.TestGame.mod;
import static org.junit.jupiter.api.Assertions.*;

/** Everything a player can delete: mod files no pack needs, removed mods, packs and server worlds. */
class DeleteTest {
    @TempDir
    Path folder;
    private TestGame game;

    @BeforeEach
    void instance() throws Exception {
        this.game = new TestGame(this.folder.resolve("a/game"));
    }

    private LoadoutProfile pack(String name, String... mods) {
        LoadoutProfile pack = new LoadoutProfile(name);
        pack.enabledMods.addAll(List.of(mods));
        Storage.saveProfile(this.game.dir, pack);
        return pack;
    }

    private List<UnusedJars.Item> items() {
        this.game.jars();
        List<UnusedJars.Item> items = UnusedJars.find(this.game.dir, UnusedJars.Scope.HERE);
        this.game.jars();
        return items;
    }

    private UnusedJars.Item item(String file) {
        return items().stream().filter(i -> i.jar().fileName().equals(file)).findFirst().orElseThrow();
    }

    private String remove(boolean keep, UnusedJars.Item... chosen) {
        String problem = UnusedJars.remove(this.game.dir, UnusedJars.Scope.HERE, List.of(chosen), keep);
        this.game.jars();
        return problem;
    }

    // ------------------------------------------------------------ mod files

    @Test
    void onlyWhatNoPackNeedsIsCalledUnused() throws Exception {
        this.game.on(mod("running", "1.0")).off(mod("wanted", "1.0").needs("lib")).off(mod("lib", "1.0")).off(mod("spare", "1.0"));
        this.game.file("mods/broken.jar.disabled", "not a jar");
        pack("P", "wanted");
        assertEquals(List.of("spare-1.0.jar"),
                items().stream().filter(i -> !i.needed()).map(i -> i.jar().fileName()).toList());
    }

    @Test
    void withoutPacksNothingIsUnused() throws Exception {
        this.game.off(mod("spare", "1.0"));
        assertTrue(items().stream().allMatch(UnusedJars.Item::needed));
    }

    @Test
    void aPackHoldsTheVersionItIsPinnedTo() throws Exception {
        this.game.off(mod("alpha", "1.0")).off(mod("alpha", "2.0"));
        LoadoutProfile pack = pack("P", "alpha");
        pack.jarFor.put("alpha", "alpha-1.0.jar");
        Storage.saveProfile(this.game.dir, pack);
        assertTrue(item("alpha-1.0.jar").needed());
    }

    @Test
    void deletesTheChosenFileOnly() throws Exception {
        this.game.off(mod("wanted", "1.0")).off(mod("spare", "1.0")).off(mod("spare2", "1.0"));
        pack("P", "wanted");
        assertNull(remove(false, item("spare-1.0.jar")));
        assertEquals(List.of("spare2-1.0.jar.disabled", "wanted-1.0.jar.disabled"), this.game.files());
        assertEquals(List.of(), RemovedJars.list(this.game.dir));
    }

    /** The list on screen can be old by the time the button is pressed. */
    @Test
    void whatCameIntoUseMeanwhileStays() throws Exception {
        this.game.off(mod("other", "1.0")).off(mod("spare", "1.0"));
        pack("P", "other");
        UnusedJars.Item old = item("spare-1.0.jar");
        pack("Q", "spare");
        assertNotNull(remove(false, old));
        assertEquals(List.of("other-1.0.jar.disabled", "spare-1.0.jar.disabled"), this.game.files());
    }

    @Test
    void aRunningModIsNeverDeleted() throws Exception {
        this.game.on(mod("running", "1.0")).off(mod("wanted", "1.0"));
        pack("P", "wanted");
        assertNotNull(remove(false, item("running-1.0.jar")));
        assertEquals(List.of("running-1.0.jar", "wanted-1.0.jar.disabled"), this.game.files());
    }

    // ------------------------------------------------------------ the 30 days

    @Test
    void aRemovedModComesBackAsItWas() throws Exception {
        this.game.off(mod("wanted", "1.0")).off(mod("spare", "1.0"));
        pack("P", "wanted");
        byte[] before = Files.readAllBytes(this.game.dir.resolve("mods/spare-1.0.jar.disabled"));
        assertNull(remove(true, item("spare-1.0.jar")));
        assertEquals(List.of("wanted-1.0.jar.disabled"), this.game.files());

        List<RemovedJars.Kept> kept = RemovedJars.list(this.game.dir);
        assertEquals(1, kept.size());
        assertEquals(30, kept.get(0).daysLeft());
        assertNull(RemovedJars.putBack(kept));
        assertArrayEquals(before, Files.readAllBytes(this.game.dir.resolve("mods/spare-1.0.jar.disabled")));
        assertEquals(List.of(), RemovedJars.list(this.game.dir));
    }

    @Test
    void puttingBackNeverReplacesANewerFile() throws Exception {
        this.game.off(mod("wanted", "1.0")).off(mod("spare", "1.0"));
        pack("P", "wanted");
        remove(true, item("spare-1.0.jar"));
        this.game.file("mods/spare-1.0.jar", "mine");
        assertNotNull(RemovedJars.putBack(RemovedJars.list(this.game.dir)));
        assertEquals("mine", this.game.read("mods/spare-1.0.jar"));
        assertEquals(1, RemovedJars.list(this.game.dir).size());
    }

    @Test
    void anotherFileOfThatNameRemovedTodayIsNotLost() throws Exception {
        this.game.off(mod("wanted", "1.0")).off(mod("spare", "1.0"));
        pack("P", "wanted");
        String today = "config/worldpack/removed-mods/" + LocalDate.now() + "/spare-1.0.jar";
        this.game.file(today, "the first");
        assertNotNull(remove(true, item("spare-1.0.jar")));
        assertEquals("the first", this.game.read(today));
        assertTrue(this.game.files().contains("spare-1.0.jar.disabled"));
    }

    @Test
    void onlyWhatIsThirtyDaysOldIsDeleted() throws Exception {
        String at = "config/worldpack/removed-mods/";
        this.game.file(at + LocalDate.now().minusDays(29) + "/young.jar", "x")
                .file(at + LocalDate.now().minusDays(30) + "/old.jar", "x")
                .file(at + "notes/mine.jar", "x");
        RemovedJars.expire(this.game.dir);
        assertEquals(List.of("young.jar"), RemovedJars.list(this.game.dir).stream().map(RemovedJars.Kept::name).toList());
        assertFalse(Files.exists(this.game.dir.resolve(at + LocalDate.now().minusDays(30))));
        assertEquals("x", this.game.read(at + "notes/mine.jar"));
    }

    // ------------------------------------------------------------ a server's own clean-up

    @Test
    void aServerDeletesOnlyWhatItShowed() throws Exception {
        this.game.off(mod("wanted", "1.0")).off(mod("spare", "1.0"));
        pack("P", "wanted");
        this.game.jars();
        assertEquals(1, ServerCleanup.show(this.game.dir).size());
        this.game.off(mod("later", "1.0"));
        this.game.jars();
        assertEquals(1, ServerCleanup.remove(this.game.dir, null, false).done());
        this.game.jars();
        assertEquals(List.of("later-1.0.jar.disabled", "wanted-1.0.jar.disabled"), this.game.files());
    }

    @Test
    void aServerWaitsForAQueuedSwitch() throws Exception {
        this.game.off(mod("wanted", "1.0")).off(mod("spare", "1.0"));
        pack("P", "wanted");
        this.game.jars();
        ServerCleanup.show(this.game.dir);
        PendingPlan plan = PendingPlan.create("P", "");
        plan.actions.put("spare-1.0.jar", true);
        plan.write(this.game.dir);
        assertNotNull(ServerCleanup.remove(this.game.dir, null, false).problem());
        assertEquals(List.of("spare-1.0.jar.disabled", "wanted-1.0.jar.disabled"), this.game.files());
    }

    // ------------------------------------------------------------ packs

    @Test
    void deletingAPackLeavesTheOthersAndTheMods() throws Exception {
        this.game.off(mod("alpha", "1.0"));
        LoadoutProfile gone = pack("Gone", "alpha");
        pack("Stays", "alpha");
        for (String name : List.of("Gone", "Stays")) {
            Path config = PackConfigs.packFile(this.game.dir, name, "config/a.toml");
            Files.createDirectories(config.getParent());
            Files.writeString(config, "x=1");
        }
        Storage.deleteProfile(this.game.dir, gone);
        assertEquals(List.of("Stays"), Storage.loadProfiles(this.game.dir).stream().map(p -> p.name).toList());
        assertEquals(List.of(), PackConfigs.managed(this.game.dir, "Gone"));
        assertEquals(List.of("config/a.toml"), PackConfigs.managed(this.game.dir, "Stays"));
        assertEquals(List.of("alpha-1.0.jar.disabled"), this.game.files());
    }

    @Test
    void renamingOverAnotherPacksFileIsRefused() {
        LoadoutProfile one = pack("Caff\u00e8", "alpha");
        LoadoutProfile two = pack("Other", "beta");
        assertFalse(Storage.renamePack(this.game.dir, two, "Caff\u00e9"));
        assertEquals(2, Storage.loadProfiles(this.game.dir).size());
        // Its own file is nobody else's.
        assertTrue(Storage.renamePack(this.game.dir, one, "caff\u00e9"));
        assertEquals(List.of("caff\u00e9", "Other"), Storage.loadProfiles(this.game.dir).stream().map(p -> p.name).toList());
    }

    // ------------------------------------------------------------ a server's worlds

    private void server(String live) throws Exception {
        this.game.file("server.properties", "level-name=" + live + "\n").file("world/level.dat", "x")
                .file("old/level.dat", "x").file("old/region/r.mca", "x").file("backups/level.dat", "x");
        this.game.file("plain/notes.txt", "x");
    }

    @Test
    void deletesOneWorldAfterAsking() throws Exception {
        server("world");
        LoadoutProfile pack = pack("P");
        assertNull(ServerWorlds.use(this.game.dir, pack, "old", false));
        assertNotNull(ServerWorlds.deleteWorld(this.game.dir, "old", false));
        assertTrue(Files.exists(this.game.dir.resolve("old/region/r.mca")));
        assertNull(ServerWorlds.deleteWorld(this.game.dir, "old", true));
        assertFalse(Files.exists(this.game.dir.resolve("old")));
        assertTrue(Files.exists(this.game.dir.resolve("world/level.dat")));
        assertEquals("", Storage.loadProfiles(this.game.dir).get(0).serverWorld);
    }

    @Test
    void refusesWhatIsNoWorldOfThisServer() throws Exception {
        server("world");
        Files.createDirectories(this.folder.resolve("a/outside"));
        Files.writeString(this.folder.resolve("a/outside/level.dat"), "x");
        for (String name : List.of("..", ".", "../outside", "..\\outside", "", "plain", "mods", "nothing", "old/region")) {
            assertNotNull(ServerWorlds.deleteWorld(this.game.dir, name, true), name);
        }
        assertTrue(Files.exists(this.folder.resolve("a/outside/level.dat")));
        assertTrue(Files.exists(this.game.dir.resolve("plain/notes.txt")));
    }

    /** Windows opens "WORLD" and "world." as the folder "world". */
    @Test
    void theRunningWorldIsSafeHoweverItIsWritten() throws Exception {
        server("world");
        for (String name : List.of("world", "WORLD", "World", "world.", "world ")) {
            assertNotNull(ServerWorlds.deleteWorld(this.game.dir, name, true), "'" + name + "'");
            assertTrue(Files.exists(this.game.dir.resolve("world/level.dat")), "'" + name + "'");
        }
    }

    /** A big world can have a part of it on another disk. */
    @Test
    void whatALinkPointsAtIsNeverDeleted() throws Exception {
        server("world");
        Path far = this.folder.resolve("far");
        Files.createDirectories(far);
        Files.writeString(far.resolve("level.dat"), "precious");
        if (!link(this.game.dir.resolve("old/linked"), far) || !link(this.game.dir.resolve("whole"), far)) return;
        ServerWorlds.deleteWorld(this.game.dir, "old", true);
        assertTrue(Files.exists(far.resolve("level.dat")), "inside a world");
        assertNotNull(ServerWorlds.deleteWorld(this.game.dir, "whole", true));
        assertTrue(Files.exists(far.resolve("level.dat")), "the world itself");
        assertFalse(Files.exists(this.game.dir.resolve("old")));
    }

    /** A junction on Windows, which needs no rights and which Java does not call a link. */
    private static boolean link(Path at, Path to) throws Exception {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            Files.createSymbolicLink(at, to);
            return true;
        }
        return new ProcessBuilder("cmd", "/c", "mklink", "/J", at.toString(), to.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0;
    }
}
