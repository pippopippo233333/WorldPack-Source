package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PackIcon;
import com.example.worldpack.loader.PendingPlan;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Desktop icons that open one pack: see {@link PackIcon} for what they do when clicked.
 *
 * <p>The launcher's id for this instance is learned while it is known for certain, on a start by the
 * launcher, and kept in the instance. For Modrinth App it comes from the app's plain log; its
 * database would have it too, but that also holds the login, which WorldPack never opens.
 */
public final class PackIcons {
    private static final String LINK_FILE = "launcher-link.txt";
    private static final Pattern RUN = Pattern.compile("^(\\S+)\\s.*?\\brun\\{instance_id=\"([A-Za-z0-9:_-]+)\"");

    /** Copies the path in at the end: the shell's own shortcut writer refuses some letters in names. */
    private static final String SHORTCUT = String.join("\n",
            "$ErrorActionPreference = 'Stop'",
            "$s = (New-Object -ComObject WScript.Shell).CreateShortcut($env:WP_TEMP)",
            "$s.TargetPath = $env:WP_JAVA",
            "$s.Arguments = $env:WP_ARGS",
            "$s.WorkingDirectory = $env:WP_DIR",
            "$s.IconLocation = $env:WP_ICON",
            "$s.Description = 'Opens this pack in Minecraft with WorldPack'",
            "$s.Save()",
            "Move-Item -LiteralPath $env:WP_TEMP -Destination (Join-Path ([Environment]::GetFolderPath('Desktop')) $env:WP_NAME) -Force");

    private PackIcons() {
    }

    public static boolean supported() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    static Path home() {
        return LoaderInstall.root().resolveSibling("icons");
    }

    /** One per game: the two are built for different Java versions. */
    private static Path starter() {
        return home().resolve("start-" + PackTransfer.Platform.current().loader() + ".jar");
    }

    /** At a start by the launcher: remembers its link to this instance and updates the icons' program. */
    static void register(Path gameDir) {
        if (!supported()) return;
        Thread worker = new Thread(() -> {
            try {
                String url = link(gameDir);
                Path file = PendingPlan.dir(gameDir).resolve(LINK_FILE);
                if (url != null && !(Files.isRegularFile(file) && Files.readString(file).trim().equals(url))) {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, url + "\n", StandardCharsets.UTF_8);
                }
                if (!Files.isRegularFile(starter())) return;
                // An icon that opened this game still runs from that file for a few seconds.
                Thread.sleep(60_000);
                writeStarter();
            } catch (IOException | RuntimeException e) {
                WorldPackMod.LOGGER.warn("Could not update the desktop icons: {}", e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "worldpack-icons");
        worker.setDaemon(true);
        worker.start();
    }

    /** Whether the one WorldPack icon was ever made: nothing is saved for its window before that. */
    public static boolean hasLast() {
        return supported() && Files.isRegularFile(last());
    }

    /** The pack the WorldPack window selects. Only kept up to date once its icon exists. */
    private static Path last() {
        return home().resolve("last.txt");
    }

    /**
     * The main menu came up, so the pack that is loaded works: the window selects it from now on.
     */
    public static void remember(Path gameDir) {
        if (!hasLast() || WorldPackMod.state().restartPending) return;
        try {
            String url = knownLink(gameDir);
            // Without one it still opens, through another instance that has it.
            writeRecord(last(), gameDir, loadedPack(gameDir), url == null ? "" : url);
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not note the last pack for the desktop icon: {}", e.toString());
        }
    }

    /**
     * Puts the one WorldPack icon on the desktop, which opens the window with every pack, the last
     * one loaded in any instance selected.
     *
     * @return null when it is there, else the translation key of what is missing
     */
    public static String createLast(Path gameDir) {
        return create(gameDir, loadedPack(gameDir), last(), "WorldPack");
    }

    /**
     * Puts an icon for this pack on the desktop, replacing its earlier one. Takes about a second.
     *
     * @return null when it is there, else the translation key of what is missing
     */
    public static String create(Path gameDir, LoadoutProfile pack) {
        String key = gameDir.toAbsolutePath().normalize() + "\n" + pack.name;
        return create(gameDir, pack.name, home().resolve(
                UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)) + ".txt"), fileName(pack.name) + " - WorldPack");
    }

    private static String create(Path gameDir, String pack, Path record, String name) {
        try {
            String url = knownLink(gameDir);
            if (url == null) url = link(gameDir);
            if (url == null) return "worldpack.desktop.no_launcher";
            Files.createDirectories(home());
            if (!writeStarter()) return "worldpack.desktop.failed";
            writeRecord(record, gameDir, pack, url);
            Path icon = home().resolve("worldpack.ico");
            Files.write(icon, ico());

            String args = "-cp \"" + starter() + "\" " + PackIcon.class.getName() + " \"" + record + "\"";
            int result = PackIcon.powershell(SHORTCUT, Map.of(
                    "WP_TEMP", record.resolveSibling(record.getFileName().toString().replace(".txt", ".lnk")).toString(),
                    "WP_JAVA", Path.of(System.getProperty("java.home"), "bin", "javaw.exe").toString(),
                    "WP_ARGS", args, "WP_DIR", home().toString(), "WP_ICON", icon.toString(),
                    "WP_NAME", name + ".lnk"), null);
            if (result != 0) WorldPackMod.LOGGER.warn("Windows did not make the desktop icon ({})", result);
            return result == 0 ? null : "worldpack.desktop.failed";
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.warn("Could not make a desktop icon: {}", e.toString());
            return "worldpack.desktop.failed";
        }
    }

    /**
     * Whether the launcher's start already is this pack, so a restart would only cost time.
     *
     * <p>Not {@code LoadoutApplier.restartChangesNothing}: that also asks whether every jar on disk
     * is running, for a game that may have been open a while, and a jar the loader leaves out
     * because another one carries a newer copy never is. This game started from that disk just now.
     */
    public static boolean alreadyOpen(Path gameDir, LoadoutProfile pack, List<ModJar> jars) {
        if (WorldPackMod.state().restartPending || !pack.name.equalsIgnoreCase(loadedPack(gameDir))) return false;
        if (!LoadoutApplier.plan(pack, jars).isEmpty() || !PackConfigs.matchesDisk(gameDir, pack.name)) return false;
        String loader = PackLoader.choose(pack, jars).version();
        if (loader != null && !loader.equals(PackLoader.running())) return false;
        // The launcher knows nothing of a pack that asks for more memory than it gives.
        return PackMemory.forRestart(pack) <= PackMemory.launcherMb() + 64;
    }

    private static String loadedPack(Path gameDir) {
        var wanted = com.example.worldpack.loader.WantedJars.read(gameDir);
        return wanted == null || wanted.profile() == null ? "" : wanted.profile();
    }

    static String knownLink(Path gameDir) throws IOException {
        Path file = PendingPlan.dir(gameDir).resolve(LINK_FILE);
        String url = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8).trim() : "";
        return url.contains("://") ? url : curseLink(gameDir);
    }

    private static void writeRecord(Path file, Path gameDir, String pack, String url) throws IOException {
        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.write(part, List.of("pack\t" + pack, "folder\t" + gameDir.toAbsolutePath().normalize(), "url\t" + url,
                "scheme\t" + url.substring(0, Math.max(0, url.indexOf(':'))), "lock\t" + OtherGame.lockFile(gameDir)),
                StandardCharsets.UTF_8);
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /** A pack's name as Windows allows it, so "Create+" stays "Create+". */
    static String fileName(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return s.length() > 100 ? s.substring(0, 100).trim() : s;
    }

    private static boolean writeStarter() throws IOException {
        byte[] jar;
        try (InputStream in = PackIcons.class.getResourceAsStream("/worldpack/agent.jar")) {
            if (in == null) return false;
            jar = in.readAllBytes();
        }
        Path file = starter();
        if (Files.isRegularFile(file) && Arrays.equals(Files.readAllBytes(file), jar)) return true;
        Path part = file.resolveSibling(file.getFileName() + ".part");
        Files.write(part, jar);
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    // -------------------------------------------------------------- the launcher

    /** CurseForge's link for one of its instances, which its own file names; null for any other. */
    private static String curseLink(Path gameDir) throws IOException {
        Path curse = gameDir.resolve("minecraftinstance.json");
        if (Files.isRegularFile(curse)) {
            try (Reader in = Files.newBufferedReader(curse, StandardCharsets.UTF_8)) {
                var guid = JsonParser.parseReader(in).getAsJsonObject().get("guid");
                if (guid == null || !guid.getAsString().matches("[A-Za-z0-9-]+")) return null;
                return "curseforge://launch-game?instanceId=" + guid.getAsString() + "&gameId=432";
            }
        }
        return null;
    }

    /** The launcher's own link that starts this instance, or null when it has none or is not known. */
    static String link(Path gameDir) throws IOException {
        String curse = curseLink(gameDir);
        if (curse != null) return curse;
        if (!PackLoader.launcherStarted() || !byModrinth()) return null;
        Path profiles = gameDir.toAbsolutePath().normalize().getParent();
        if (profiles == null || profiles.getParent() == null) return null;
        Path logs = profiles.resolveSibling("launcher_logs");
        if (!Files.isDirectory(logs)) return null;
        Instant started = ProcessHandle.current().info().startInstant().orElse(null);
        String id = started == null ? null : startedInstance(logs, started);
        return id == null ? null : "modrinth://launch/instance/" + id.replace(":", "%3A");
    }

    /**
     * Whether Modrinth App itself started this process. A game opened from another instance looks
     * the same otherwise, and the log's last start is that other instance.
     */
    private static boolean byModrinth() {
        return ProcessHandle.current().parent().flatMap(p -> p.info().command())
                .map(c -> c.toLowerCase(Locale.ROOT).contains("modrinth")).orElse(false);
    }

    /**
     * The instance Modrinth App started at that moment. Null when it started two around then: the
     * log names no folder, and a wrong id would open somebody else's instance.
     */
    static String startedInstance(Path logs, Instant started) throws IOException {
        List<Path> recent;
        try (var files = Files.list(logs)) {
            recent = files.filter(p -> p.toString().endsWith(".log"))
                    .sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed()).limit(4).toList();
        }
        Set<String> near = new HashSet<>();
        for (Path log : recent) {
            try (var lines = Files.newBufferedReader(log, StandardCharsets.UTF_8)) {
                for (String line; (line = lines.readLine()) != null; ) {
                    if (!line.contains("run{instance_id=")) continue;
                    Matcher m = RUN.matcher(line);
                    if (!m.find()) continue;
                    long before = started.getEpochSecond() - OffsetDateTime.parse(m.group(1)).toEpochSecond();
                    if (before >= -2 && before <= 60) near.add(m.group(2));
                }
            } catch (IOException | RuntimeException e) {
                WorldPackMod.LOGGER.debug("Skipping {}: {}", log.getFileName(), e.toString());
            }
        }
        return near.size() == 1 ? near.iterator().next() : null;
    }

    // --------------------------------------------------------------- the picture

    /** WorldPack's own picture as a Windows icon: the 256x256 PNG behind the 22 bytes Windows wants. */
    private static byte[] ico() throws IOException {
        byte[] png;
        try (InputStream in = PackIcons.class.getResourceAsStream("/worldpack-logo.png")) {
            if (in == null) throw new IOException("no picture for the icon");
            png = in.readAllBytes();
        }
        ByteBuffer ico = ByteBuffer.allocate(22 + png.length).order(ByteOrder.LITTLE_ENDIAN);
        // A size of 0 means 256.
        ico.putShort((short) 0).putShort((short) 1).putShort((short) 1);
        ico.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0).putShort((short) 1).putShort((short) 32);
        ico.putInt(png.length).putInt(22).put(png);
        return ico.array();
    }
}
