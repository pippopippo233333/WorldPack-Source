package com.example.worldpack.core;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Whether a mod may run on a loader version: the same answer as the loader's own, or it is a false alarm. */
class LoaderRulesTest {
    /** Create: Ballast in Create+, which NeoForge starts although its range ends before the version. */
    private static final String BALLAST = "[21.0.0-beta,21.1.227)";

    @Test
    void whatNeoForgeLetsThroughIsNoProblem() {
        assertTrue(DependencyChecker.runsOn(BALLAST, "21.1.249"));
        assertTrue(DependencyChecker.runsOn("[21.0.166]", "21.1.1"));
        assertFalse(DependencyChecker.runsOn("[21.1.300,)", "21.1.249"), "too old is still too old");
        assertFalse(DependencyChecker.runsOn("[21.1.0,21.1.227)", "21.1.249"), "it never accepted 21.0.166");
        assertFalse(DependencyChecker.runsOn(BALLAST, "21.4.10"), "only Minecraft 1.21.1 has the exception");
    }

    @Test
    void whatForgeLetsThroughIsNoProblem() {
        assertTrue(DependencyChecker.runsOn("[47,47.2)", "47.4.16"));
        assertFalse(DependencyChecker.runsOn("[47.5,)", "47.4.16"));
        assertFalse(DependencyChecker.runsOn("[47,47.1.90)", "47.2.0"), "older Forge has no exception");
        assertFalse(DependencyChecker.runsOn("[46,47)", "47.4.16"));
    }

    @Test
    void aPackWithBothKindsStaysOnTheLaunchersVersion() {
        LoadoutProfile pack = new LoadoutProfile("Create+");
        Map<String, List<String>> who = Map.of(BALLAST, List.of("Create: Ballast"), "[21.1.227,)", List.of("Sable"));
        PackLoader.Choice choice = PackLoader.choose(pack, who, List.of(), LoaderVersions.byId("neoforge"),
                "1.21.1", "21.1.249", "21.1.249");
        assertEquals("21.1.249", choice.version());
        assertNull(choice.problem());
        assertTrue(choice.ready());
    }

    /** The exception is written in the loader. If an update changes it, ours has to follow. */
    @Test
    void theLoaderStillHasTheException() throws Exception {
        boolean neo = getClass().getResource("/net/neoforged/fml/loading/VersionSupportMatrix.class") != null;
        String path = neo ? "/net/neoforged/fml/loading/VersionSupportMatrix.class"
                : "/net/minecraftforge/fml/loading/VersionSupportMatrix.class";
        try (InputStream in = getClass().getResourceAsStream(path)) {
            assertNotNull(in, path);
            String code = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(code.contains(neo ? "21.0.166" : "47.1.79"));
        }
    }
}
