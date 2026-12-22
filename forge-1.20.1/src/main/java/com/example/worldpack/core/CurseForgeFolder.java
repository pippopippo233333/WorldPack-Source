package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Where the CurseForge app keeps its instances, so the ones with WorldPack are found from an
 * instance of another launcher. Only the folder's place is read, never the app's own files.
 */
final class CurseForgeFolder {
    private static List<Path> found;

    private CurseForgeFolder() {
    }

    /** Its instance folders; looked up once per game. */
    static synchronized List<Path> instances() {
        if (found == null) found = look();
        return found;
    }

    private static List<Path> look() {
        Path root = moved();
        if (root == null) root = Path.of(System.getProperty("user.home"), "curseforge", "minecraft");
        Path dir = root.resolve("Instances");
        if (!Files.isDirectory(dir)) return List.of();
        try (var files = Files.list(dir)) {
            return files.filter(f -> Files.isDirectory(f.resolve("mods"))).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** The folder the player moved it to, which Windows' registry has, or null. */
    private static Path moved() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) return null;
        try {
            String windows = System.getenv("SystemRoot");
            Process p = new ProcessBuilder(Path.of(windows == null ? "C:\\Windows" : windows, "System32", "reg.exe").toString(),
                    "query", "HKCU\\Software\\Overwolf\\CurseForge", "/v", "minecraft_root")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            p.getOutputStream().close();
            // The console's own letters, not UTF-8: a folder can be called anything.
            String codepage = System.getProperty("stdout.encoding", System.getProperty("native.encoding", "UTF-8"));
            Charset letters = Charset.isSupported(codepage) ? Charset.forName(codepage) : Charset.defaultCharset();
            String out = new String(p.getInputStream().readAllBytes(), letters);
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroy();
            for (String line : out.split("\\R")) {
                int at = line.indexOf("REG_SZ");
                if (at < 0) continue;
                Path path = Path.of(line.substring(at + "REG_SZ".length()).trim());
                if (Files.isDirectory(path)) return path;
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not look up CurseForge's folder: {}", e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return null;
    }
}
