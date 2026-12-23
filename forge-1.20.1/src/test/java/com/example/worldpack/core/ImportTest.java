package com.example.worldpack.core;

import com.example.worldpack.TestGame;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.example.worldpack.TestGame.mod;
import static org.junit.jupiter.api.Assertions.*;

/** Packs that come in from a file: a WorldPack export or a Modrinth modpack. */
class ImportTest {
    @TempDir
    Path folder;
    private TestGame from;
    private TestGame to;

    @BeforeEach
    void instances() throws Exception {
        this.from = new TestGame(this.folder.resolve("a/from"));
        this.to = new TestGame(this.folder.resolve("b/to"));
    }

    private static LoadoutProfile pack(String name, String... mods) {
        LoadoutProfile pack = new LoadoutProfile(name);
        pack.enabledMods.addAll(List.of(mods));
        return pack;
    }

    private Path export(List<LoadoutProfile> packs, List<PackTransfer.WorldSource> worlds) {
        Path file = PackTransfer.export(this.from.dir, "Friends", packs, worlds, this.from.jars(), false, null);
        assertNotNull(file);
        return file;
    }

    private PackTransfer.Result importInto(Path file) {
        PackTransfer.Result result = PackTransfer.importFrom(this.to.dir, file);
        this.to.jars();
        return result;
    }

    private LoadoutProfile imported(String name) {
        return Storage.loadProfiles(this.to.dir).stream().filter(p -> p.name.equals(name)).findFirst().orElseThrow();
    }

    /** A file somebody made by hand. */
    private Path archive(String name, Map<String, String> files) throws IOException {
        Path out = this.folder.resolve(name);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(out))) {
            for (Map.Entry<String, String> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out;
    }

    private List<String> everything(Path dir) throws IOException {
        try (Stream<Path> all = Files.walk(dir)) {
            return all.filter(Files::isRegularFile).map(f -> dir.relativize(f).toString().replace('\\', '/')).sorted().toList();
        }
    }

    // ------------------------------------------------------------ what should arrive

    @Test
    void aPackArrivesWithItsModsSwitchedOff() throws Exception {
        this.from.on(mod("alpha", "1.0")).off(mod("beta", "1.0")).on(mod("other", "1.0"));
        this.to.on(mod("mine", "1.0"));
        PackTransfer.Result result = importInto(export(List.of(pack("Night", "alpha", "beta")), List.of()));

        assertNull(result.error());
        assertEquals(List.of("Night"), result.importedPacks());
        assertEquals(List.of("alpha-1.0.jar.disabled", "beta-1.0.jar.disabled", "mine-1.0.jar"), this.to.files());
        assertTrue(imported("Night").enabledMods.containsAll(List.of("alpha", "beta")));
        assertEquals("alpha-1.0.jar", imported("Night").jarFor.get("alpha"));
    }

    @Test
    void aModAlreadyHereIsNotCopiedTwice() throws Exception {
        this.from.on(mod("alpha", "1.0"));
        this.to.on(mod("alpha", "1.0"));
        PackTransfer.Result result = importInto(export(List.of(pack("Night", "alpha")), List.of()));
        assertEquals(List.of("alpha-1.0.jar"), result.skippedMods());
        assertEquals(List.of("alpha-1.0.jar"), this.to.files());
    }

    @Test
    void anotherFileOfTheSameNameIsLeftAlone() throws Exception {
        this.from.on(mod("alpha", "1.0"));
        this.to.file("mods/alpha-1.0.jar", "mine");
        importInto(export(List.of(pack("Night", "alpha")), List.of()));
        assertEquals("mine", this.to.read("mods/alpha-1.0.jar"));
        assertEquals(List.of("alpha-1.0.jar"), this.to.files());
    }

    @Test
    void aPackOfTheSameNameGetsAnother() throws Exception {
        this.from.on(mod("alpha", "1.0"));
        Storage.saveProfile(this.to.dir, pack("night", "mine"));
        PackTransfer.Result result = importInto(export(List.of(pack("Night", "alpha")), List.of()));
        assertEquals(List.of("Night (Friends)"), result.importedPacks());
        assertEquals(java.util.Set.of("mine"), imported("night").enabledMods);
    }

    /** Pack files are named without special letters, so these two would be one file. */
    @Test
    void namesThatShareAFileDoNotReplaceEachOther() throws Exception {
        this.from.on(mod("alpha", "1.0"));
        Path file = export(List.of(pack("Caff\u00e8", "alpha"), pack("Caff\u00e9", "alpha")), List.of());
        importInto(file);
        importInto(file);
        assertEquals(4, Storage.loadProfiles(this.to.dir).size());
    }

    @Test
    void configsArriveInThePackNotInTheGame() throws Exception {
        this.from.on(mod("alpha", "1.0"));
        Path own = PackConfigs.packFile(this.from.dir, "Night", "config/alpha.json");
        Files.createDirectories(own.getParent());
        Files.writeString(own, "theirs");
        this.to.file("config/alpha.json", "mine");
        importInto(export(List.of(pack("Night", "alpha")), List.of()));
        assertEquals("mine", this.to.read("config/alpha.json"));
        assertEquals("theirs", Files.readString(PackConfigs.packFile(this.to.dir, "Night", "config/alpha.json")));
    }

    @Test
    void aWorldArrivesBesideTheOneOfTheSameName() throws Exception {
        this.from.on(mod("alpha", "1.0")).file("saves/Home/level.dat", "theirs").file("saves/Home/region/r.0.0.mca", "land")
                .file("saves/Home/session.lock", "x");
        this.to.file("saves/Home/level.dat", "mine");
        WorldRecord record = new WorldRecord("Home");
        record.profile = "Night";
        PackTransfer.Result result = importInto(export(List.of(pack("Night", "alpha")), List.of(
                new PackTransfer.WorldSource("Home", "Our home", this.from.dir.resolve("saves/Home"), record))));

        assertEquals(List.of("Our home"), result.importedWorlds());
        assertEquals("mine", this.to.read("saves/Home/level.dat"));
        assertEquals("theirs", this.to.read("saves/Home-2/level.dat"));
        assertEquals("land", this.to.read("saves/Home-2/region/r.0.0.mca"));
        assertFalse(Files.exists(this.to.dir.resolve("saves/Home-2/session.lock")));
        assertEquals("Night", Storage.loadWorldRecord(this.to.dir, "Home-2").profile);
    }

    // ------------------------------------------------------------ what must not

    @Test
    void aFileThatReachesOutsideIsRefusedWhole() throws Exception {
        List<String> before = everything(this.folder.resolve("b"));
        String good = "{\"fileName\":\"good.jar\",\"modIds\":[\"good\"]}";
        List<String> bad = List.of(
                "{\"mods\":[" + good + ",{\"fileName\":\"../evil.jar\",\"modIds\":[]}]}",
                "{\"mods\":[" + good + ",{\"fileName\":\"..\\\\evil.jar\",\"modIds\":[]}]}",
                "{\"mods\":[" + good + "],\"extras\":[\"config/evil.txt\"]}",
                "{\"mods\":[" + good + "],\"extras\":[\"resourcepacks/../mods/evil.jar\"]}",
                "{\"mods\":[" + good + "],\"packs\":[{\"name\":\"P\",\"wholeConfigs\":[\"../../evil.txt\"]}]}",
                "{\"mods\":[" + good + "],\"worlds\":[{\"levelId\":\"..\",\"files\":[\"evil.txt\"]}]}",
                "{\"mods\":[" + good + "],\"worlds\":[{\"levelId\":\"w\",\"files\":[\"../../evil.txt\"]}]}",
                "{\"mods\":[" + good + "],\"worlds\":[{\"levelId\":\"w\",\"files\":[\"C:/evil.txt\"]}]}");
        for (String manifest : bad) {
            Path file = archive("bad.worldpack", Map.of("manifest.json", manifest, "mods/good.jar", "x", "mods/../evil.jar", "x"));
            assertEquals("worldpack.import.error_unsafe", PackTransfer.importFrom(this.to.dir, file).error(), manifest);
            assertEquals(before, everything(this.folder.resolve("b")), manifest);
        }
    }

    @Test
    void aDamagedListIsSaidToBeUnreadable() throws Exception {
        for (String manifest : List.of("", "[]", "{\"mods\":null}", "{\"packs\":null}", "{\"extras\":null}",
                "{\"mods\":[null]}", "{\"packs\":[{\"name\":null}]}", "{\"packs\":[{\"name\":\"P\",\"enabledMods\":null}]}",
                "{\"mods\":[{\"fileName\":\"a.jar\"}],\"packs\":[{\"name\":\"P\"}]}")) {
            Path file = archive("bad.worldpack", Map.of("manifest.json", manifest, "mods/a.jar", "x"));
            assertEquals("worldpack.import.error_unreadable", PackTransfer.importFrom(this.to.dir, file).error(), manifest);
            assertEquals(List.of(), this.to.files(), manifest);
        }
        Path noZip = Files.writeString(this.folder.resolve("no.worldpack"), "not a zip");
        assertEquals("worldpack.import.error_unreadable", PackTransfer.importFrom(this.to.dir, noZip).error());
    }

    @Test
    void aNewerFormatIsRefused() throws Exception {
        Path file = archive("new.worldpack", Map.of("manifest.json", "{\"formatVersion\":99}"));
        assertEquals("worldpack.import.error_newer", PackTransfer.importFrom(this.to.dir, file).error());
    }

    private static InputStream breaksAfter(String text) {
        return new SequenceInputStream(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("damaged");
            }
        });
    }

    /** Half a jar would count as "already here" at the next try, and never be mended. */
    @Test
    void aCopyThatBreaksLeavesNothingHalf() throws Exception {
        Path jar = this.to.dir.resolve("mods/alpha.jar.disabled");
        assertThrows(IOException.class, () -> PackTransfer.copyBounded(breaksAfter("half"), jar, new PackTransfer.Budget(1000)));
        assertEquals(List.of(), this.to.files());

        Files.writeString(jar, "good");
        assertThrows(IOException.class, () -> PackTransfer.copyBounded(breaksAfter("half"), jar, new PackTransfer.Budget(1000)));
        assertFalse(PackTransfer.copyBounded(new ByteArrayInputStream(new byte[50]), jar, new PackTransfer.Budget(10)));
        assertEquals("good", Files.readString(jar));
        assertEquals(List.of("alpha.jar.disabled"), this.to.files());
    }

    @Test
    void halfAWorldIsNotLeftBehind() throws Exception {
        this.from.file("saves/Home/level.dat", "0123456789").file("saves/Home/region/r.0.0.mca", "0123456789");
        Path file = export(List.of(), List.of(
                new PackTransfer.WorldSource("Home", "Our home", this.from.dir.resolve("saves/Home"), null)));
        PackTransfer.Result result = PackTransfer.importFrom(this.to.dir, file, new PackTransfer.Budget(15));
        assertEquals(List.of("Our home"), result.failedWorlds());
        assertFalse(Files.exists(this.to.dir.resolve("saves/Home")));
    }

    // ------------------------------------------------------------ Modrinth's modpacks

    /** Instances share their mod files, so writing into one would change it in all of them. */
    @Test
    void aModpacksOwnJarDoesNotChangeOtherInstances() throws Exception {
        this.from.file("mods/alpha.jar", "old");
        Files.createLink(this.to.dir.resolve("mods/alpha.jar"), this.from.dir.resolve("mods/alpha.jar"));
        Modpack.overrides(this.to.dir, archive("p.mrpack", Map.of("overrides/mods/alpha.jar", "new")), Side.CLIENT);
        assertEquals("new", this.to.read("mods/alpha.jar"));
        assertEquals("old", this.from.read("mods/alpha.jar"));
    }

    @Test
    void aModpackWritesOnlyWhereItMay() throws Exception {
        this.to.file("config/worldpack/state.json", "mine").file("options.txt", "mine");
        Map<String, String> files = new LinkedHashMap<>();
        for (String path : List.of("../evil.txt", "options.txt", "saves/w/level.dat", "config/worldpack/state.json",
                "CONFIG/WorldPack/state.json", "config/../options.txt", "config/x/../worldpack/state.json", "config/worldpack./state.json", "mods/../../evil.txt")) {
            files.put("overrides/" + path, "evil");
        }
        files.put("overrides/config/alpha.toml", "fine");
        files.put("server-overrides/config/server.toml", "not here");
        Modpack.overrides(this.to.dir, archive("p.mrpack", files), Side.CLIENT);
        assertEquals("mine", this.to.read("config/worldpack/state.json"));
        assertEquals("mine", this.to.read("options.txt"));
        assertEquals("fine", this.to.read("config/alpha.toml"));
        for (String file : everything(this.folder.resolve("b"))) assertNotEquals("evil",
                Files.readString(this.folder.resolve("b").resolve(file)), file);
        assertFalse(Files.exists(this.to.dir.resolve("config/server.toml")));
    }

    @Test
    void aModpacksListIsReadForThisSide() throws Exception {
        String url = "\"downloads\":[\"https://cdn.modrinth.com/data/abcdefgh/versions/abcdefgh/x.jar\"],\"hashes\":{\"sha1\":\"AB\"}";
        Path file = archive("p.mrpack", Map.of("modrinth.index.json", "{\"name\":\"Big\",\"versionId\":\"2\",\"files\":["
                + "{\"path\":\"mods/both.jar\"," + url + "},"
                + "{\"path\":\"mods/server.jar\",\"env\":{\"client\":\"unsupported\",\"server\":\"required\"}," + url + "},"
                + "{\"path\":\"mods/elsewhere.jar\",\"downloads\":[\"https://example.com/x.jar\"],\"hashes\":{\"sha1\":\"ab\"}}]}"));
        assertEquals(List.of("mods/both.jar"), Modpack.read(file, Side.CLIENT).files().stream().map(Modpack.Wanted::path).toList());
        assertEquals(List.of("mods/both.jar", "mods/server.jar"),
                Modpack.read(file, Side.SERVER).files().stream().map(Modpack.Wanted::path).toList());
        assertNull(Modpack.read(archive("q.mrpack", Map.of("x", "y")), Side.CLIENT));
    }
}
