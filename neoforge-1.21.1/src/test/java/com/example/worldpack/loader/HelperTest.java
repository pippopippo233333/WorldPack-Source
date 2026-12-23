package com.example.worldpack.loader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** The real helper in a Java of its own, waiting for a stand-in game to close and starting another. */
@Timeout(60)
class HelperTest {
    private static final String TOKEN = "secret-session-token-123456";
    @TempDir
    Path game;

    /** Stands in for Minecraft: "wait" until its input closes, "ran" leaves a file, "crash" dies. */
    public static final class FakeGame {
        public static void main(String[] args) throws IOException {
            switch (args[0]) {
                case "wait" -> {
                    while (System.in.read() >= 0) {
                    }
                }
                case "ran" -> Files.writeString(Path.of(args[1]), Files.exists(Path.of("mods/new.jar")) ? "switched" : "too early");
                default -> {
                    System.err.println("cannot start with " + String.join(" ", args));
                    System.exit(3);
                }
            }
        }
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private static ProcessBuilder start(Class<?> main, String... args) {
        List<String> command = new java.util.ArrayList<>(List.of(java(), "-cp", classes(), main.getName()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
    }

    /** Only our own classes: the helper has no Minecraft and no libraries, and must not need any. */
    private static String classes() {
        try {
            return Path.of(PlanRunner.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    + java.io.File.pathSeparator
                    + Path.of(HelperTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs a switch with the game open, closes the game, and waits for the helper. */
    private void switchAndRestart(List<String> next) throws Exception {
        Files.createDirectories(this.game.resolve("mods"));
        Files.writeString(this.game.resolve("mods/old.jar"), "old");
        Files.writeString(this.game.resolve("mods/new.jar.disabled"), "new");
        PendingPlan plan = PendingPlan.create("New", "");
        plan.actions.put("old.jar", false);
        plan.actions.put("new.jar", true);
        plan.write(this.game);

        Process open = start(FakeGame.class, "wait").start();
        Process helper = null;
        try {
            helper = start(PlanRunner.class, this.game.toString(), Long.toString(open.pid()), "--relaunch").start();
            helper.getOutputStream().write((String.join("\n", next) + "\n").getBytes(StandardCharsets.UTF_8));
            helper.getOutputStream().close();
            assertFalse(helper.waitFor(1500, TimeUnit.MILLISECONDS), "it has to wait for the game");
            assertTrue(Files.exists(this.game.resolve("mods/old.jar")), "nothing may change while the game is open");
            open.getOutputStream().close();
            assertTrue(helper.waitFor(40, TimeUnit.SECONDS));
        } finally {
            open.destroyForcibly();
            if (helper != null) helper.destroyForcibly();
        }
        assertTrue(Files.exists(this.game.resolve("mods/old.jar.disabled")));
        assertTrue(Files.exists(this.game.resolve("mods/new.jar")));
        assertNull(PendingPlan.read(this.game), "a plan is used once");
    }

    private void assertNoToken() throws IOException {
        try (var files = Files.walk(this.game)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertFalse(Files.readString(file).contains(TOKEN), "the login must not be in " + file);
            }
        }
    }

    @Test
    void waitsThenSwitchesThenStartsTheGame() throws Exception {
        Path ran = this.game.resolve("ran.txt");
        switchAndRestart(List.of(java(), "-cp", classes(), FakeGame.class.getName(), "ran", ran.toString(),
                "--accessToken", TOKEN, "--gameDir", this.game.toString()));
        assertEquals("switched", Files.readString(ran));
        assertFalse(Files.exists(this.game.resolve("config/worldpack/" + PlanRunner.RELAUNCH_FAILED_FILE)));
        assertNoToken();
    }

    @Test
    void aGameThatDoesNotStartIsExplainedWithoutTheLogin() throws Exception {
        switchAndRestart(List.of(java(), "-cp", classes(), FakeGame.class.getName(), "crash", "--accessToken", TOKEN));
        String problem = Files.readString(this.game.resolve("config/worldpack/" + PlanRunner.RELAUNCH_FAILED_FILE));
        assertTrue(problem.contains("code 3") && problem.contains("cannot start with"), problem);
        assertNoToken();
    }
}
