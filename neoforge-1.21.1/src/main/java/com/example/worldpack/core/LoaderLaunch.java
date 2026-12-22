package com.example.worldpack.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Turns the command this game was started with into the same command for another installed
 * NeoForge or Forge version of the same Minecraft.
 *
 * <p>Everything a launcher put together stays: Java, memory, the vanilla libraries, natives,
 * assets, and the session. Only what the loader version itself decides changes, and all of that is
 * read from the installed version's own file ({@code versions/<id>/<id>.json}), never written down
 * here - which is what keeps this working for loader versions that do not exist yet:
 *
 * <ul>
 *   <li><b>Classpath</b>: each entry that is one of the loader's libraries (matched by artifact and
 *       classifier, so the launcher's folder layout does not matter) is swapped for the installed
 *       version's copy; the loader's libraries the old version did not have are added.</li>
 *   <li><b>JVM arguments</b>: the loader's own - the module path, {@code -D} properties,
 *       {@code --add-opens} and friends - replace or join the old ones.</li>
 *   <li><b>Program arguments</b>: the loader's {@code --fml.*} and {@code --launchTarget} values
 *       replace the old ones, and {@code --version} names the new id.</li>
 *   <li><b>Main class</b>: the version file's.</li>
 * </ul>
 *
 * <p>The command carries the session access token: nothing here logs it.
 */
public final class LoaderLaunch {

    private LoaderLaunch() {
    }

    /** What the version file says, with its placeholders filled in. */
    record Target(String mainClass, List<String> jvm, List<String> game, Map<String, Path> libraries) {
    }

    /**
     * The command for the installed version {@code versionFile}, or null when the command or the
     * file cannot be read - never a half-converted command.
     */
    public static List<String> retarget(List<String> command, Path versionFile) {
        Target target = read(versionFile);
        if (target == null) return null;
        int cp = command.indexOf("-cp");
        if (cp < 1 || cp + 2 >= command.size()) return null;

        List<String> jvm = new ArrayList<>(command.subList(1, cp));
        String classPath = command.get(cp + 1);
        List<String> program = new ArrayList<>(command.subList(cp + 3, command.size()));

        // Classpath: swap the loader's libraries, keep everything else where the launcher put it.
        Map<String, Path> wanted = new LinkedHashMap<>(target.libraries());
        List<String> entries = new ArrayList<>();
        for (String entry : classPath.split(File.pathSeparator)) {
            if (entry.isBlank()) continue;
            String key = key(Path.of(entry));
            Path mine = key == null ? null : wanted.remove(key);
            entries.add(mine != null ? mine.toString() : entry);
        }
        for (Path rest : wanted.values()) entries.add(rest.toString());

        mergeJvm(jvm, target.jvm());
        mergeProgram(program, target.game());

        String id = versionFile.getFileName().toString().replaceFirst("\\.json$", "");
        setOption(program, "--version", id);

        List<String> out = new ArrayList<>();
        out.add(command.get(0));
        out.addAll(jvm);
        out.add("-cp");
        out.add(String.join(File.pathSeparator, entries));
        out.add(target.mainClass());
        out.addAll(program);
        return out;
    }

    static Target read(Path versionFile) {
        return read(versionFile, Map.of());
    }

    /** The same, with values for placeholders only a whole command needs: see {@link OtherGame}. */
    static Target read(Path versionFile, Map<String, String> values) {
        try {
            JsonObject json = JsonParser.parseString(Files.readString(versionFile, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            Path root = versionFile.getParent().getParent().getParent();
            Path libraries = root.resolve("libraries");
            String id = json.get("id").getAsString();
            Map<String, String> fill = new LinkedHashMap<>(values);
            fill.put("${library_directory}", libraries.toString());
            fill.put("${classpath_separator}", File.pathSeparator);
            fill.putIfAbsent("${version_name}", id);

            Map<String, Path> libs = new LinkedHashMap<>();
            for (JsonElement raw : json.getAsJsonArray("libraries")) {
                JsonObject lib = raw.getAsJsonObject();
                if (!allowed(lib.getAsJsonArray("rules"))) continue;
                String[] coords = lib.get("name").getAsString().split("@")[0].split(":");
                if (coords.length < 3) continue;
                String classifier = coords.length > 3 ? coords[3] : "";
                String file = coords[1] + "-" + coords[2] + (classifier.isEmpty() ? "" : "-" + classifier) + ".jar";
                Path path = libraries.resolve(coords[0].replace('.', '/')).resolve(coords[1])
                        .resolve(coords[2]).resolve(file);
                libs.put(coords[1] + ":" + classifier, path);
            }

            JsonObject arguments = json.getAsJsonObject("arguments");
            return new Target(json.get("mainClass").getAsString(),
                    strings(arguments == null ? null : arguments.getAsJsonArray("jvm"), fill),
                    strings(arguments == null ? null : arguments.getAsJsonArray("game"), fill), libs);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** artifact:classifier of a library jar, from where it sits ({@code .../artifact/version/file}). */
    static String key(Path jar) {
        Path versionDir = jar.getParent();
        Path artifactDir = versionDir == null ? null : versionDir.getParent();
        if (artifactDir == null || artifactDir.getFileName() == null) return null;
        String artifact = artifactDir.getFileName().toString();
        String version = versionDir.getFileName().toString();
        String name = jar.getFileName().toString();
        String stem = artifact + "-" + version;
        if (!name.startsWith(stem) || !name.endsWith(".jar")) return null;
        String rest = name.substring(stem.length(), name.length() - 4);
        return artifact + ":" + (rest.startsWith("-") ? rest.substring(1) : rest);
    }

    /** The loader's JVM arguments replace or join the old ones, flag by flag. */
    static void mergeJvm(List<String> jvm, List<String> loader) {
        for (int i = 0; i < loader.size(); i++) {
            String arg = loader.get(i);
            boolean takesValue = arg.equals("-p") || arg.equals("--module-path") || arg.equals("--add-modules")
                    || arg.equals("--add-opens") || arg.equals("--add-exports") || arg.equals("--add-reads");
            if (takesValue && i + 1 < loader.size()) {
                String value = loader.get(++i);
                if (arg.equals("-p") || arg.equals("--module-path")) {
                    int at = Math.max(jvm.indexOf("-p"), jvm.indexOf("--module-path"));
                    if (at >= 0 && at + 1 < jvm.size()) jvm.set(at + 1, value);
                    else {
                        jvm.add("-p");
                        jvm.add(value);
                    }
                } else if (!hasPair(jvm, arg, value)) {
                    jvm.add(arg);
                    jvm.add(value);
                }
            } else if (arg.startsWith("-D") && arg.contains("=")) {
                String key = arg.substring(0, arg.indexOf('=') + 1);
                int at = -1;
                for (int j = 0; j < jvm.size(); j++) if (jvm.get(j).startsWith(key)) at = j;
                if (at >= 0 && key.equals("-DignoreList=")) {
                    // Both lists: the launcher's names its own copy of the game jar, still on the
                    // classpath, and leaving that out would load the game twice.
                    java.util.Set<String> names = new java.util.LinkedHashSet<>(
                            List.of(jvm.get(at).substring(key.length()).split(",")));
                    names.addAll(List.of(arg.substring(key.length()).split(",")));
                    jvm.set(at, key + String.join(",", names));
                } else if (at >= 0) jvm.set(at, arg);
                else jvm.add(arg);
            } else if (!jvm.contains(arg)) {
                jvm.add(arg);
            }
        }
    }

    /** The loader's {@code --option value} pairs replace the old values or are added. */
    static void mergeProgram(List<String> program, List<String> loader) {
        for (int i = 0; i + 1 < loader.size(); i++) {
            String option = loader.get(i);
            if (!option.startsWith("--")) continue;
            String value = loader.get(i + 1);
            if (value.startsWith("--") || value.contains("${")) continue;
            setOption(program, option, value);
            i++;
        }
    }

    private static void setOption(List<String> program, String option, String value) {
        int at = program.indexOf(option);
        if (at >= 0 && at + 1 < program.size()) program.set(at + 1, value);
        else {
            program.add(option);
            program.add(value);
        }
    }

    private static boolean hasPair(List<String> args, String flag, String value) {
        for (int i = 0; i + 1 < args.size(); i++) {
            if (args.get(i).equals(flag) && args.get(i + 1).equals(value)) return true;
        }
        return false;
    }

    private static List<String> strings(JsonArray array, Map<String, String> fill) {
        List<String> out = new ArrayList<>();
        if (array == null) return out;
        for (JsonElement e : array) {
            // Objects are rule-gated arguments (demo mode, window size, other systems): a launcher's
            // business, and already decided in the command being converted.
            if (!e.isJsonPrimitive()) continue;
            String s = e.getAsString();
            for (Map.Entry<String, String> f : fill.entrySet()) s = s.replace(f.getKey(), f.getValue());
            out.add(s);
        }
        return out;
    }

    /** Launcher library rules, for this operating system. */
    static boolean allowed(JsonArray rules) {
        if (rules == null || rules.isEmpty()) return true;
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String me = os.contains("win") ? "windows" : os.contains("mac") ? "osx" : "linux";
        boolean ok = false;
        for (JsonElement raw : rules) {
            JsonObject rule = raw.getAsJsonObject();
            JsonObject when = rule.getAsJsonObject("os");
            String name = when == null || !when.has("name") ? null : when.get("name").getAsString();
            if (name == null || name.equals(me)) ok = "allow".equals(rule.get("action").getAsString());
        }
        return ok;
    }
}
