package com.example.worldpack.loader;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a pack's desktop icon runs: asks the launcher to start the instance, with a note for
 * WorldPack inside the game saying which pack to open.
 *
 * <p>The launcher does the login. This never sees it: it opens the launcher's own public link, the
 * same one the launcher's desktop shortcuts use, and reads none of its files. A launcher that was
 * not open is kept minimized and closed once the game has taken the note, which is after the login.
 * One that was open already is left alone.
 *
 * <p>Plain Java and Windows only: it runs on a bare class path before any game exists.
 */
public final class PackIcon {
    /**
     * In the instance's config/worldpack: when it was asked for, the pack's name, and the folder of
     * the instance to open when it is not this one, with tabs between.
     */
    public static final String REQUEST_FILE = "open-pack.txt";
    /** A note older than this was left by a start that never got as far as WorldPack. */
    public static final long VALID_MS = 15 * 60 * 1000L;

    /**
     * Values come in through the environment, never through the text of the script: a pack's name
     * can come from somebody else's file.
     *
     * <p>Exit codes: 0 the game took the note, 2 it never did, 3 the launcher is not installed.
     * The window is only ever asked to close, so a launcher with something to say stays open, and
     * it comes back up when no game appears: the login may have run out, and it says so there.
     */
    private static final String SCRIPT = String.join("\n",
            "$ErrorActionPreference = 'SilentlyContinue'",
            "$note = $env:WP_NOTE",
            "$command = (Get-ItemProperty ('Registry::HKEY_CLASSES_ROOT\\' + $env:WP_SCHEME + '\\shell\\open\\command')).'(default)'",
            "if ($command -notmatch '^\\s*(\\x22([^\\x22]+)\\x22|(\\S+))') { exit 3 }",
            "$exe = if ($Matches[2]) { $Matches[2] } else { $Matches[3] }",
            "if (-not (Test-Path -LiteralPath $exe)) { exit 3 }",
            "$name = [IO.Path]::GetFileNameWithoutExtension($exe)",
            "$open = [bool](Get-Process -Name $name)",
            "Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes",
            // Its real windows. A launcher can own hidden helper windows too, and Windows may name one
            // of those as the main window, so only one that can be minimized counts.
            "function Get-LauncherWindows {",
            "  foreach ($p in Get-Process -Name $name) {",
            "    $mine = New-Object Windows.Automation.PropertyCondition([Windows.Automation.AutomationElement]::ProcessIdProperty, $p.Id)",
            "    foreach ($e in [Windows.Automation.AutomationElement]::RootElement.FindAll('Children', $mine)) {",
            "      $window = $null",
            "      if ($e.TryGetCurrentPattern([Windows.Automation.WindowPattern]::Pattern, [ref]$window) -and $window.Current.CanMinimize) { $window }",
            "    }",
            "  }",
            "}",
            "function Set-LauncherWindow($state) {",
            "  $windows = @(Get-LauncherWindows)",
            "  foreach ($w in $windows) { if ($w.Current.WindowVisualState -ne $state) { $w.SetWindowVisualState($state) } }",
            "  $windows.Count -gt 0",
            "}",
            "$start = Get-Date",
            "Start-Process -FilePath $exe -ArgumentList $env:WP_URL -WindowStyle Minimized",
            "$small = $open; $shown = $open; $played = $null; $first = $null",
            "while (Test-Path -LiteralPath $note) {",
            "  $seconds = ((Get-Date) - $start).TotalSeconds",
            "  if ($seconds -gt 840) { exit 2 }",
            // Launchers show their window more than once while starting, so it is kept down for a while.
            "  if (-not $small -and (Set-LauncherWindow 'Minimized')) {",
            "    if (-not $first) { $first = Get-Date }",
            "    if (((Get-Date) - $first).TotalSeconds -gt 12) { $small = $true }",
            "  }",
            "  $game = @(Get-Process -Name java, javaw | Where-Object { $_.StartTime -gt $start }).Count -gt 0",
            // Gone for a while, not just gone: a launcher runs Java for a moment to check it first.
            "  if ($game) { $played = Get-Date }",
            "  elseif ($played -and ((Get-Date) - $played).TotalSeconds -gt 15) {",
            "    if (-not (Test-Path -LiteralPath $note)) { break }",
            "    if (-not $shown) { [void](Set-LauncherWindow 'Normal') }",
            "    exit 2",
            "  }",
            "  elseif (-not $played -and $seconds -gt 45 -and -not $shown) { $small = $true; $shown = Set-LauncherWindow 'Normal' }",
            "  Start-Sleep -Milliseconds 150",
            "}",
            "if ($open -or $shown -or $env:WP_CLOSE -eq 'no') { exit 0 }",
            "Start-Sleep -Seconds 3",
            // Asked once, whenever its window is there: a slow launcher may still be opening it.
            "for ($i = 0; $i -lt 100; $i++) {",
            "  $windows = @(Get-LauncherWindows)",
            "  if ($windows.Count -gt 0) { foreach ($w in $windows) { $w.Close() }; break }",
            "  Start-Sleep -Milliseconds 200",
            "}",
            "exit 0");

    private PackIcon() {
    }

    /** @param args the icon's own file, see {@code core.PackIcons} */
    public static void main(String[] args) {
        if (args.length < 1) return;
        try {
            Path file = Path.of(args[0]);
            Path home = file.toAbsolutePath().getParent();
            // The one WorldPack icon opens the window; a pack's own icon opens that pack.
            if (file.endsWith("last.txt") && PackWindow.open(home)) return;
            String problem = launch(read(file), home);
            if (problem != null) Window.say(problem);
        } catch (IOException | RuntimeException e) {
            Window.say("WorldPack could not open this pack.\n" + e.getMessage());
        }
    }

    /**
     * Opens one pack and waits until the game has it.
     *
     * @param home where the icons' files are
     * @return null, or what went wrong in words for the player
     */
    static String launch(Map<String, String> icon, Path home) {
        try {
            Path folder = Path.of(icon.getOrDefault("folder", ""));
            if (!Files.isDirectory(folder.resolve("mods"))) return "This instance is not there any more: " + folder;
            if (open(Path.of(icon.getOrDefault("lock", "")))) {
                return "This instance is open already. Close Minecraft first, or switch packs from its pack list.";
            }
            Map<String, String> with = new LinkedHashMap<>(icon);
            if (!icon.getOrDefault("url", "").startsWith("modrinth:")) {
                // Modrinth App needs no setting changed, and CurseForge's own link does: so a Modrinth
                // instance logs in, and WorldPack inside it goes on to this one.
                PackWindow.Instance via = PackWindow.carrier(home, folder);
                if (via != null) {
                    with.putAll(Map.of("folder", via.folder().toString(), "url", via.url(), "scheme", "modrinth",
                            "target", folder.toString()));
                } else if (icon.getOrDefault("url", "").isBlank()) {
                    return "Start this instance once from its launcher first. After that it opens from here.";
                }
            }
            return start(with, home);
        } catch (IOException | RuntimeException e) {
            return "WorldPack could not open this pack. " + e.getMessage();
        }
    }

    private static String start(Map<String, String> icon, Path home) throws IOException {
        String pack = icon.getOrDefault("pack", "");
        Path note = PendingPlan.dir(Path.of(icon.get("folder"))).resolve(REQUEST_FILE);
        Files.createDirectories(note.getParent());
        Files.writeString(note, System.currentTimeMillis() + "\t" + pack + "\t"
                + icon.getOrDefault("target", "") + "\n", StandardCharsets.UTF_8);
        Window.opening(pack);
        try {
            int result = powershell(SCRIPT, Map.of("WP_NOTE", note.toAbsolutePath().toString(),
                    "WP_SCHEME", icon.getOrDefault("scheme", ""), "WP_URL", icon.getOrDefault("url", ""),
                    "WP_CLOSE", PackWindow.closesLauncher(home) ? "yes" : "no"), note);
            return result == 3 ? "The launcher this pack was started with is not installed any more." : null;
        } finally {
            Files.deleteIfExists(note);
            Window.close();
        }
    }

    /** Runs a fixed script, hidden, and waits for it. {@code until} closes the small window once it is gone. */
    public static int powershell(String script, Map<String, String> values, Path until) throws IOException {
        String root = System.getenv("SystemRoot");
        Path exe = Path.of(root == null ? "C:\\Windows" : root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        ProcessBuilder builder = new ProcessBuilder(exe.toString(), "-NoProfile", "-NonInteractive", "-Command", script);
        builder.environment().putAll(values);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        process.getOutputStream().close();
        try {
            while (!process.waitFor(300, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (until != null && !Files.exists(until)) Window.close();
            }
            return process.exitValue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    public static Map<String, String> read(Path file) throws IOException {
        Map<String, String> values = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab > 0) values.put(line.substring(0, tab), line.substring(tab + 1));
        }
        return values;
    }

    /** @param folder the instance the pack is in, or null for the one that was started */
    public record Request(String pack, Path folder) {
    }

    /** The pack an icon asked this start for, or null. The note is used up either way. */
    public static Request take(Path gameDir) {
        Path note = PendingPlan.dir(gameDir).resolve(REQUEST_FILE);
        try {
            if (!Files.isRegularFile(note)) return null;
            List<String> lines = Files.readAllLines(note, StandardCharsets.UTF_8);
            Files.delete(note);
            String[] parts = lines.isEmpty() ? new String[0] : lines.get(0).split("\t", -1);
            if (parts.length < 2) return null;
            long age = System.currentTimeMillis() - Long.parseLong(parts[0].trim());
            if (age < 0 || age > VALID_MS) return null;
            return new Request(parts[1], parts.length < 3 || parts[2].isBlank() ? null : Path.of(parts[2]));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Whether a running game holds this instance, see {@code core.InstanceLock}. */
    static boolean open(Path lock) {
        if (!Files.isRegularFile(lock)) return false;
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE);
             FileLock mine = channel.tryLock()) {
            return mine == null;
        } catch (IOException e) {
            return false;
        }
    }

    /** The launcher stays out of sight, so this says something is happening. Never a reason to fail. */
    static final class Window {
        private static javax.swing.JFrame frame;

        static void opening(String pack) {
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> {
                    // Plain text only: a label reads a name starting with <html> as a page.
                    javax.swing.JLabel label = new javax.swing.JLabel();
                    label.putClientProperty("html.disable", Boolean.TRUE);
                    label.setText("Opening " + (pack.isBlank() ? "Minecraft" : pack) + "...");
                    label.setForeground(java.awt.Color.WHITE);
                    label.setFont(label.getFont().deriveFont(16f));
                    label.setBorder(javax.swing.BorderFactory.createEmptyBorder(22, 36, 22, 36));
                    frame = new javax.swing.JFrame("WorldPack");
                    java.net.URL logo = PackIcon.class.getResource("/worldpack-logo.png");
                    if (logo != null) frame.setIconImage(new javax.swing.ImageIcon(logo).getImage());
                    frame.setUndecorated(true);
                    frame.getContentPane().setBackground(new java.awt.Color(0x24, 0x26, 0x2B));
                    frame.add(label);
                    frame.pack();
                    frame.setLocationRelativeTo(null);
                    frame.setVisible(true);
                });
            } catch (Exception | LinkageError e) {
                frame = null;
            }
        }

        static void close() {
            if (frame == null) return;
            javax.swing.JFrame old = frame;
            frame = null;
            javax.swing.SwingUtilities.invokeLater(old::dispose);
        }

        static void say(String text) {
            try {
                javax.swing.JTextArea area = new javax.swing.JTextArea(text);
                area.setEditable(false);
                area.setOpaque(false);
                javax.swing.JOptionPane.showMessageDialog(null, area, "WorldPack",
                        javax.swing.JOptionPane.INFORMATION_MESSAGE);
            } catch (RuntimeException | LinkageError e) {
                System.err.println(text);
            }
        }
    }
}
