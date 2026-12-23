package com.example.worldpack.loader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The plan file and what is done with it, including when the disk is not as expected. */
class PendingPlanTest {
    @TempDir
    Path game;

    @BeforeEach
    void mods() throws Exception {
        Files.createDirectories(this.game.resolve("mods"));
    }

    private void file(String path, String text) throws Exception {
        Path file = this.game.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private String text(String path) throws Exception {
        return Files.readString(this.game.resolve(path));
    }

    @Test
    void readsBackWhatWasWritten() throws Exception {
        PendingPlan plan = PendingPlan.create("Pack é 雪", "World 1", "server world");
        plan.server = "example.net:25565";
        plan.actions.put("a b [1.0].jar", true);
        plan.actions.put("c.jar", false);
        plan.configs.put("config/x.toml", true);
        plan.properties.put("motd", "a=b = c");
        plan.write(this.game);
        PendingPlan back = PendingPlan.read(this.game);
        assertEquals("Pack é 雪", back.profile);
        assertEquals("World 1", back.world);
        assertEquals("server world", back.level);
        assertEquals("example.net:25565", back.server);
        assertEquals(plan.actions, back.actions);
        assertEquals(plan.configs, back.configs);
        assertEquals(Map.of("motd", "a=b = c"), back.properties);
    }

    @Test
    void aLineFromANewerVersionIsIgnored() throws Exception {
        file("config/worldpack/pending-plan.txt", "# note\nprofile\tP\nsomething-new\tvalue\nno tab here\nenable\ta.jar\n");
        PendingPlan plan = PendingPlan.read(this.game);
        assertEquals("P", plan.profile);
        assertEquals(Map.of("a.jar", true), plan.actions);
    }

    @Test
    void noFileIsNoPlan() {
        assertNull(PendingPlan.read(this.game));
    }

    @Test
    void aMissingFileIsReportedAndTheRestIsDone() throws Exception {
        file("mods/there.jar", "x");
        PendingPlan plan = PendingPlan.create("P", "");
        plan.actions.put("gone.jar", false);
        plan.actions.put("there.jar", false);
        assertEquals(List.of("gone.jar (file is gone)"), plan.execute(this.game));
        assertTrue(Files.exists(this.game.resolve("mods/there.jar.disabled")));
    }

    @Test
    void doingItTwiceChangesNothing() throws Exception {
        file("mods/a.jar", "a");
        file("mods/b.jar.disabled", "b");
        PendingPlan plan = PendingPlan.create("P", "");
        plan.actions.put("a.jar", false);
        plan.actions.put("b.jar", true);
        assertEquals(List.of(), plan.execute(this.game));
        assertEquals(List.of(), plan.execute(this.game));
        assertEquals("a", text("mods/a.jar.disabled"));
        assertEquals("b", text("mods/b.jar"));
    }

    @Test
    void aServerIsPointedAtItsWorld() throws Exception {
        file("server.properties", "#c\nlevel-name=old\nserver-port=25565\n");
        Files.createDirectories(this.game.resolve("new"));
        assertEquals(List.of(), PendingPlan.create("P", "", "new").execute(this.game));
        assertEquals(List.of("#c", "level-name=new", "server-port=25565"),
                Files.readAllLines(this.game.resolve("server.properties")));
    }

    @Test
    void aWorldThatIsGoneIsNeverReplacedByAnEmptyOne() throws Exception {
        file("server.properties", "level-name=old\n");
        assertEquals(1, PendingPlan.create("P", "", "gone").execute(this.game).size());
        assertEquals("level-name=old", text("server.properties").trim());
    }

    @Test
    void aPackCannotOpenOrMoveTheServer() throws Exception {
        file("server.properties", "online-mode=true\nserver-port=25565\npvp=true\n");
        PendingPlan plan = PendingPlan.create("P", "");
        plan.properties.put("online-mode", "false");
        plan.properties.put("server-port", "1");
        plan.properties.put("pvp", "false");
        assertEquals(2, plan.execute(this.game).size());
        assertEquals(List.of("online-mode=true", "server-port=25565", "pvp=false"),
                Files.readAllLines(this.game.resolve("server.properties")));
    }

    @Test
    void thePlayersConfigComesBackAfterThePacks() throws Exception {
        file("config/x.json", "mine");
        file("config/worldpack/packconfigs/P/config/x.json", "packs");
        PendingPlan into = PendingPlan.create("P", "");
        into.configs.put("config/x.json", true);
        assertEquals(List.of(), into.execute(this.game));
        assertEquals("packs", text("config/x.json"));

        PendingPlan out = PendingPlan.create("Other", "");
        out.configs.put("config/x.json", false);
        assertEquals(List.of(), out.execute(this.game));
        assertEquals("mine", text("config/x.json"));
    }
}
