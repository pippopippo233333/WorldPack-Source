package com.example.worldpack;

import com.example.worldpack.core.ModFolderScanner;
import com.example.worldpack.core.ModJar;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** An instance folder for a test, with real jar files in it, read by the scanner the mod uses. */
public final class TestGame {
    public final Path dir;

    public TestGame(Path dir) throws IOException {
        this.dir = dir;
        Files.createDirectories(dir.resolve("mods"));
        // Some of the code asks the loader for the game folder instead of being told.
        tellLoader(dir);
        keepToTests(dir.resolve("computer"));
    }

    /**
     * WorldPack looks through every instance on the computer and has mods in a folder they share.
     * A test has to see none of the real ones, least of all when it deletes something.
     */
    private static void keepToTests(Path computer) {
        System.setProperty("worldpack.loaderRoot", computer.resolve("loaders").toString());
        try {
            var curseForge = Class.forName("com.example.worldpack.core.CurseForgeFolder").getDeclaredField("found");
            curseForge.setAccessible(true);
            curseForge.set(null, List.of());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Both loaders have this class, each in its own package. */
    private static void tellLoader(Path dir) {
        for (String name : List.of("net.neoforged.fml.loading.FMLPaths", "net.minecraftforge.fml.loading.FMLPaths")) {
            try {
                Class.forName(name).getMethod("loadAbsolutePaths", Path.class).invoke(null, dir);
                return;
            } catch (ClassNotFoundException e) {
                // The other loader's.
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException("No FMLPaths");
    }

    /** One mod to be written as a jar. */
    public static final class Mod {
        private final String id;
        private final String version;
        private final StringBuilder needs = new StringBuilder();
        private final Map<String, byte[]> inside = new LinkedHashMap<>();

        private Mod(String id, String version) {
            this.id = id;
            this.version = version;
        }

        /** Requires another mod, at any version, on both sides. */
        public Mod needs(String other) {
            return needs(other, "BOTH");
        }

        public Mod needs(String other, String side) {
            // Both loaders' ways of saying "required"; each reads its own.
            this.needs.append("[[dependencies.").append(this.id).append("]]\nmodId=\"").append(other)
                    .append("\"\nmandatory=true\ntype=\"required\"\nversionRange=\"[0,)\"\nordering=\"NONE\"\nside=\"")
                    .append(side).append("\"\n");
            return this;
        }

        /** Carries another mod inside its own jar. */
        public Mod carries(Mod other) throws IOException {
            this.inside.put("META-INF/jarjar/" + other.id + "-" + other.version + ".jar", other.bytes());
            return this;
        }

        private byte[] bytes() throws IOException {
            Map<String, byte[]> files = new LinkedHashMap<>(this.inside);
            files.put("META-INF/" + manifest(), ("modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\nlicense=\"x\"\n[[mods]]\nmodId=\""
                    + this.id + "\"\nversion=\"" + this.version + "\"\ndisplayName=\"" + this.id + "\"\n" + this.needs)
                    .getBytes(StandardCharsets.UTF_8));
            return zip(files);
        }
    }

    private static String manifest() {
        return TestGame.class.getResource("/META-INF/neoforge.mods.toml") != null ? "neoforge.mods.toml" : "mods.toml";
    }

    public static Mod mod(String id, String version) {
        return new Mod(id, version);
    }

    private static byte[] zip(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(files, out);
        return out.toByteArray();
    }

    private static void write(Map<String, byte[]> files, OutputStream to) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(to)) {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
    }

    /** Switched on, as {@code id-version.jar}. */
    public TestGame on(Mod mod) throws IOException {
        Files.write(this.dir.resolve("mods").resolve(mod.id + "-" + mod.version + ".jar"), mod.bytes());
        return this;
    }

    /** Switched off, as {@code id-version.jar.disabled}. */
    public TestGame off(Mod mod) throws IOException {
        Files.write(this.dir.resolve("mods").resolve(mod.id + "-" + mod.version + ".jar.disabled"), mod.bytes());
        return this;
    }

    /** A jar that is no mod: a library or a language provider. */
    public TestGame library(String fileName) throws IOException {
        Files.write(this.dir.resolve("mods").resolve(fileName), zip(Map.of("some/Code.class", new byte[]{1})));
        return this;
    }

    public List<ModJar> jars() {
        List<ModJar> jars = ModFolderScanner.scan(this.dir);
        // The scan reads the jars inside jars on a thread and saves them here; the folder is about
        // to be deleted, so that has to be over.
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (!thread.getName().equals("worldpack-bundled-scan")) continue;
            try {
                thread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return jars;
    }

    /** A text file anywhere in the instance. */
    public TestGame file(String path, String text) throws IOException {
        Path file = this.dir.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        return this;
    }

    public String read(String path) throws IOException {
        return Files.readString(this.dir.resolve(path));
    }

    /** Every file in mods/, sorted. */
    public List<String> files() throws IOException {
        try (Stream<Path> all = Files.list(this.dir.resolve("mods"))) {
            return new ArrayList<>(new TreeSet<>(all.map(p -> p.getFileName().toString()).toList()));
        }
    }

    public Path config(String name) {
        return this.dir.resolve("config").resolve("worldpack").resolve(name);
    }
}
