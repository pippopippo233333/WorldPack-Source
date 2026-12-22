package com.example.worldpack.core;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which NeoForge or Forge versions exist for this Minecraft version, and which of them a set of
 * mods accepts.
 *
 * <p>Read from the loaders' own Maven servers ({@code maven-metadata.xml}), the same place their
 * installers come from. Both loaders are described here by name, so this file is the same in both
 * trees: a 1.21.1 build only ever asks about NeoForge and a 1.20.1 build about Forge.
 */
public final class LoaderVersions {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final Pattern VERSION = Pattern.compile("<version>([^<]+)</version>");

    /** Where one loader publishes, and how its versions and installers are named. */
    public record Loader(String id, String maven, String group, String artifact) {

        /** The loader version as the game reports it, from the Maven version. */
        public String shortVersion(String mavenVersion) {
            int dash = mavenVersion.indexOf('-');
            return "forge".equals(this.id) && dash > 0 ? mavenVersion.substring(dash + 1) : mavenVersion;
        }

        /** The Maven version for a loader version and Minecraft version. */
        public String mavenVersion(String version, String minecraft) {
            return "forge".equals(this.id) ? minecraft + "-" + version : version;
        }

        /** Whether a Maven version belongs to this Minecraft version. */
        boolean forMinecraft(String mavenVersion, String minecraft) {
            if ("forge".equals(this.id)) return mavenVersion.startsWith(minecraft + "-");
            // NeoForge numbers its builds after Minecraft: 21.1.x is 1.21.1, 20.4.x is 1.20.4.
            String[] mc = minecraft.split("\\.");
            if (mc.length < 2) return false;
            String prefix = mc[1] + "." + (mc.length > 2 ? mc[2] : "0") + ".";
            return mavenVersion.startsWith(prefix);
        }

        public String installerUrl(String mavenVersion) {
            return this.maven + "/" + this.group.replace('.', '/') + "/" + this.artifact + "/"
                    + mavenVersion + "/" + this.artifact + "-" + mavenVersion + "-installer.jar";
        }

        /** The name the installer gives the version it installs, under {@code versions/}. */
        public String installedId(String mavenVersion) {
            if ("forge".equals(this.id)) {
                int dash = mavenVersion.indexOf('-');
                return mavenVersion.substring(0, dash) + "-forge-" + mavenVersion.substring(dash + 1);
            }
            return this.artifact + "-" + mavenVersion;
        }
    }

    public static final Loader NEOFORGE = new Loader("neoforge", "https://maven.neoforged.net/releases",
            "net.neoforged", "neoforge");
    public static final Loader FORGE = new Loader("forge", "https://maven.minecraftforge.net",
            "net.minecraftforge", "forge");

    private LoaderVersions() {
    }

    public static Loader byId(String id) {
        return switch (id == null ? "" : id.toLowerCase(Locale.ROOT)) {
            case "neoforge" -> NEOFORGE;
            case "forge" -> FORGE;
            default -> null;
        };
    }

    /**
     * Every version of the loader for this Minecraft version, as the game reports them
     * ({@code 21.1.226}, {@code 47.4.0}), oldest first. Empty when the server cannot be reached.
     * Blocks on the network.
     */
    public static List<String> list(Loader loader, String minecraft) {
        String url = loader.maven() + "/" + loader.group().replace('.', '/') + "/" + loader.artifact()
                + "/maven-metadata.xml";
        List<String> out = new ArrayList<>();
        try {
            HttpClient http = HttpClient.newBuilder().sslContext(Tls.context()).connectTimeout(TIMEOUT)
                    .followRedirects(HttpClient.Redirect.NORMAL).build();
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                            .header("User-Agent", Modrinth.USER_AGENT).timeout(TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) return out;
            Matcher m = VERSION.matcher(response.body());
            while (m.find()) {
                String maven = m.group(1).trim();
                if (loader.forMinecraft(maven, minecraft)) out.add(loader.shortVersion(maven));
            }
        } catch (IOException | RuntimeException e) {
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out;
    }

    /**
     * The newest version every one of these ranges accepts (each a Maven range as a mod's manifest
     * writes it, such as {@code [21.0.0-beta,21.1.227)}), or null when none does. Betas are skipped
     * unless nothing else fits.
     */
    public static String newestAccepting(List<String> versions, Collection<String> ranges) {
        String beta = null;
        for (int i = versions.size() - 1; i >= 0; i--) {
            String v = versions.get(i);
            boolean ok = true;
            for (String range : ranges) {
                if (!DependencyChecker.satisfies(range, v)) {
                    ok = false;
                    break;
                }
            }
            if (!ok) continue;
            if (!v.toLowerCase(Locale.ROOT).contains("beta")) return v;
            if (beta == null) beta = v;
        }
        return beta;
    }
}
