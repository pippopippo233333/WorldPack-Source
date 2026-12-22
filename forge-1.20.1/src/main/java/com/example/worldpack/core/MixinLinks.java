package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds the dependencies a mod has but never declared, by looking at what its mixins reach into.
 *
 * <h2>Why this has to exist</h2>
 *
 * <p>{@link DependencyChecker} reads {@code mods.toml} and is right about everything written there.
 * The trouble is what is not written there. {@code recruitstacz} bridges TaCZ and Recruits; its
 * {@code mods.toml} is an unedited copy of Forge's template, declaring {@code forge} and
 * {@code minecraft} and <b>naming neither mod it exists to join</b>. Its mixins go straight into
 * {@code com.tacz.guns}.
 *
 * <p>Park TaCZ and that jar does not fail to load — it loads, and then the game dies part-way
 * through mixin application with {@code ClassMetadataNotFoundException}. Forge cannot pre-empt it
 * either, which is why the crash is a stack trace about a missing class rather than a readable
 * "this needs that". A pack manager that switches a mod off and produces an instance that will not
 * start has not done its job, so the missing half of the dependency graph has to be recovered from
 * somewhere.
 *
 * <h2>Where it comes from</h2>
 *
 * <p>A mixin has to name its target class, and the name survives compilation as a plain string in
 * the class file's constant pool. So:
 *
 * <ol>
 *   <li>every jar's <b>owned packages</b> come from its class entry names — read from the zip
 *       directory, nothing decompressed;</li>
 *   <li>a package owned by more than one jar is <b>discarded</b>, so shared roots like
 *       {@code com/mojang} can never implicate anybody;</li>
 *   <li>for a jar that is staying on, only the classes under its own <b>mixin package</b> are
 *       decompressed, and only searched for the package paths of the jars that are going.</li>
 * </ol>
 *
 * <p>That last restriction is what makes this cheap enough to run on a button press. A compat jar's
 * mixin package holds a handful of small classes; the alternative — every class in every jar — is
 * hundreds of megabytes on a real modpack.
 *
 * <h2>What it will and will not say</h2>
 *
 * <p>A hit means one jar's mixin refers to a class name in a package only the other jar provides.
 * That is evidence, not proof: a string in a constant pool could be a coincidence, and a mixin
 * guarded by {@code @Restriction} or a config check might survive its target's absence.
 *
 * <p>So the direction of the error matters. This finds <em>candidates for removal</em>, and being
 * wrong means a mod is switched off that would have been fine — recoverable, and visible, because
 * the screen names everything it turns off. The failure it prevents is an instance that will not
 * boot, which is not recoverable from inside the game at all. Nothing here guesses in the other
 * direction: a jar is never turned <em>on</em> because of what this found.
 */
public final class MixinLinks {

    /** How deep a package has to be before it identifies anybody. */
    private static final int SEGMENTS = 3;

    /** Per class, and generous: a mixin class is a few kilobytes. Guards against a crafted jar. */
    private static final int MAX_CLASS_BYTES = 2 * 1024 * 1024;

    /** Across one whole question, so a pathological modpack cannot make a press take a minute. */
    private static final int MAX_TOTAL_BYTES = 64 * 1024 * 1024;

    private MixinLinks() {
    }

    /**
     * Mod ids that mix into code owned by the mods in {@code going}, and would break without them.
     *
     * <p>Run to a fixed point, so a jar that mixes into a jar that mixes into a departing one is
     * caught too. Bounded to a handful of rounds: a chain longer than that is more likely to be a
     * mistake in here than a real modpack.
     *
     * @param going ids that are being switched off
     * @param jars  every jar in the folder
     * @return ids that have to go with them, never including anything already in {@code going}
     */
    public static List<String> brokenBy(Collection<String> going, List<ModJar> jars) {
        Set<String> doomed = lower(going);
        if (doomed.isEmpty()) return List.of();

        Map<String, List<String>> owners = owners(jars);
        Set<String> extra = new LinkedHashSet<>();

        for (int round = 0; round < 4; round++) {
            Set<String> gonePackages = packagesOwnedBy(owners, union(doomed, extra));
            if (gonePackages.isEmpty()) break;

            List<String> found = new ArrayList<>();
            Budget budget = new Budget();
            Set<String> gone = gonePackages;
            // Each jar is its own zip and its own answer: read several at once, keep them in order.
            List<Set<String>> hits = jars.parallelStream().map(jar -> {
                if (!jar.readable() || jar.mods().isEmpty()) return Set.<String>of();
                Set<String> ids = lower(jar.modIds());
                if (ids.stream().anyMatch(doomed::contains)) return Set.<String>of();
                if (ids.stream().anyMatch(extra::contains)) return Set.<String>of();
                // Never a protected jar. Being wrong about the loader or a language provider costs
                // an instance that will not start, which is the exact outcome this exists to stop.
                if (LoadoutApplier.isProtected(jar)) return Set.<String>of();
                return mixesInto(jar, gone, budget) ? ids : Set.<String>of();
            }).toList();
            for (Set<String> ids : hits) found.addAll(ids);
            if (found.isEmpty()) break;
            extra.addAll(found);
        }

        extra.removeAll(doomed);
        return new ArrayList<>(extra);
    }

    /**
     * Mods that {@code running} reaches into and that nothing in {@code running} provides.
     *
     * <h2>The dependency nobody wrote down</h2>
     *
     * <p>{@link #brokenBy} reads mixins, because a compat jar's whole purpose is elsewhere. This
     * reads ordinary code, because a manifest can be wrong about a mod's own dependencies:
     *
     * <pre>CreeperOverhaul-neoforge-1.21.1-4.0.6.jar declares geckolib, resourcefulconfig.
     * It calls com.teamresourceful.resourcefullib.common.registry.ResourcefulRegistries.</pre>
     *
     * <p>Resourceful Lib was in {@code mods/}, disabled. Every rule WorldPack had said to leave it
     * that way - no manifest named it, no pack named it, and the loader's own dependency check
     * passed the set as fine. Then mod construction died on
     * {@code ClassNotFoundException} and the client could not reach its title screen. Modrinth knew,
     * because the person publishing the file filled the dependency in; the jar did not.
     *
     * <p>So this asks the artefact instead of the paperwork, and it needs no network to do it. The
     * class names a mod calls are in its constant pool as plain strings, exactly like the mixin
     * targets {@link #brokenBy} already reads - the only difference is which classes get opened and
     * which direction the answer points.
     *
     * <h2>What makes it cheap enough</h2>
     *
     * <p>Package names are not searched for one at a time. Every class is scanned once for anything
     * shaped like a package path, and what it yields is looked up in a map - so the cost is the
     * bytes, not the bytes multiplied by the number of candidate mods. Reading a large modpack's
     * enabled jars this way is a second or two, which is why the callers do it on a worker.
     *
     * @param running the jars a pack turns on
     * @param jars    every jar in the folder, parked ones included - those are the candidates
     * @return mod ids of parked jars whose code the running set calls into
     */
    public static List<String> undeclared(Collection<ModJar> running, List<ModJar> jars) {
        return undeclared(running, running, jars);
    }

    /**
     * The same, reading only {@code roots} for what they call.
     *
     * <p>A jar that is running right now has already proved it starts without whatever is parked,
     * so what it names in its classes is optional compat code ("if ComputerCraft is loaded..."),
     * not a dependency. Reading it anyway is how a join fix turned on ComputerCraft, Create Crafts
     * &amp; Additions and Sable for a server that had none of them - a second refusal and a wasted
     * restart. A join build passes only the jars it is switching on.
     */
    public static List<String> undeclared(Collection<ModJar> running, Collection<ModJar> roots,
                                          List<ModJar> jars) {
        Set<String> on = new LinkedHashSet<>();
        for (ModJar jar : running) on.addAll(lower(jar.modIds()));

        // Packages belonging to jars that are not in the running set. A package owned by two jars
        // was already dropped by owners(), so nothing shared can implicate anybody.
        Map<String, List<String>> candidates = new TreeMap<>();
        for (Map.Entry<String, List<String>> entry : owners(jars).entrySet()) {
            if (entry.getValue().stream().anyMatch(on::contains)) continue;
            candidates.put(entry.getKey(), entry.getValue());
        }
        if (candidates.isEmpty()) return List.of();

        Set<String> found = new LinkedHashSet<>();
        Budget budget = new Budget();
        // Several jars at once - this read hundreds of megabytes of classes one jar after another,
        // most of a minute on a big instance - and merged in the original order, so the answer is
        // the same as before.
        List<Set<String>> per = new ArrayList<>(roots).parallelStream().map(jar -> {
            if (!jar.readable() || jar.mods().isEmpty()) return Set.<String>of();
            if (budget.spent.get() > MAX_SCAN_BYTES) return Set.<String>of();
            return referenced(jar, candidates.keySet(), budget);
        }).toList();
        for (Set<String> pkgs : per) {
            for (String pkg : pkgs) found.addAll(candidates.get(pkg));
        }
        if (budget.spent.get() > MAX_SCAN_BYTES) {
            // Out of budget rather than out of answers. Said out loud, because a silent half-scan
            // is a wrong answer that looks like a right one.
            WorldPackMod.LOGGER.warn("Stopped looking for undeclared dependencies after {} MB; "
                    + "what was found so far still counts.", budget.spent.get() / (1024 * 1024));
        }
        return new ArrayList<>(found);
    }

    /** Across one whole scan of a running set. Larger than the mixin budget, and for more jars. */
    private static final long MAX_SCAN_BYTES = 192L * 1024 * 1024;

    /** The candidate packages this jar's classes name. */
    private static Set<String> referenced(ModJar jar, Set<String> candidates, Budget budget) {
        Set<String> out = new LinkedHashSet<>();
        try (ZipFile zip = new ZipFile(jar.path().toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) continue;
                if (budget.spent.get() > MAX_SCAN_BYTES) break;

                byte[] bytes = read(zip, entry, budget);
                if (bytes == null) continue;
                for (String pkg : prefixes(bytes)) {
                    if (candidates.contains(pkg)) out.add(pkg);
                }
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not read {} for what it calls: {}", jar.fileName(),
                    e.toString());
        }
        return out;
    }

    /**
     * Every package path a class file mentions, at {@link #SEGMENTS} segments.
     *
     * <p>One pass over the bytes, collecting runs of the characters a class name is made of and
     * keeping the ones deep enough to identify somebody. The constant pool stores these as plain
     * UTF-8 with a length prefix rather than a terminator, so a run can end in the middle of a name
     * or run into the next entry - neither matters, because a truncated or over-long run simply
     * fails to match a package anybody owns.
     */
    private static Set<String> prefixes(byte[] bytes) {
        Set<String> out = new LinkedHashSet<>();
        int start = -1;
        int slashes = 0;
        for (int i = 0; i <= bytes.length; i++) {
            int c = i == bytes.length ? -1 : bytes[i] & 0xFF;
            boolean part = c == '/' || c == '_' || c == '$'
                    || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            if (part) {
                if (start < 0) {
                    start = i;
                    slashes = 0;
                }
                if (c == '/') {
                    slashes++;
                    if (slashes == SEGMENTS) {
                        out.add(new String(bytes, start, i - start, StandardCharsets.UTF_8));
                    }
                }
                continue;
            }
            start = -1;
        }
        return out;
    }

    // ------------------------------------------------------------------ package ownership

    /**
     * Package path to the mod ids of the single jar that owns it.
     *
     * <p>A {@link TreeMap} keyed by path, and packages claimed by two jars are dropped rather than
     * arbitrated. This is only ever used to say "this package belongs to that mod", and a shared
     * root — {@code com/mojang}, a shaded library, a coremod's own copy of something — cannot say
     * that about anybody.
     */
    private static Map<String, List<String>> owners(List<ModJar> jars) {
        Map<String, List<String>> out = new TreeMap<>();
        Set<String> shared = new LinkedHashSet<>();

        List<Set<String>> packages = jars.parallelStream()
                .map(jar -> !jar.readable() || jar.mods().isEmpty() ? Set.<String>of() : packagesIn(jar))
                .toList();
        for (int i = 0; i < jars.size(); i++) {
            ModJar jar = jars.get(i);
            if (!jar.readable() || jar.mods().isEmpty()) continue;
            List<String> ids = new ArrayList<>(lower(jar.modIds()));
            if (ids.isEmpty()) continue;
            for (String pkg : packages.get(i)) {
                List<String> already = out.putIfAbsent(pkg, ids);
                if (already != null && !already.equals(ids)) shared.add(pkg);
            }
        }

        for (String pkg : shared) out.remove(pkg);
        return out;
    }

    /** The packages a jar's own class files sit in, from entry names only. */
    private static Set<String> packagesIn(ModJar jar) {
        Set<String> out = new LinkedHashSet<>();
        try (ZipFile zip = new ZipFile(jar.path().toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (!name.endsWith(".class")) continue;
                String pkg = prefix(name);
                if (pkg != null) out.add(pkg);
            }
        } catch (IOException | RuntimeException e) {
            // An unreadable jar is one WorldPack says nothing about, here as everywhere else.
            WorldPackMod.LOGGER.debug("Could not read {} for packages: {}", jar.fileName(),
                    e.toString());
        }
        return out;
    }

    /** The first {@link #SEGMENTS} segments of a class path, or null when there are too few. */
    private static String prefix(String entryName) {
        int cut = 0;
        for (int seen = 0; seen < SEGMENTS; seen++) {
            cut = entryName.indexOf('/', cut + 1);
            if (cut < 0) return null;
        }
        return entryName.substring(0, cut);
    }

    private static Set<String> packagesOwnedBy(Map<String, List<String>> owners, Set<String> ids) {
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, List<String>> entry : owners.entrySet()) {
            if (entry.getValue().stream().anyMatch(ids::contains)) out.add(entry.getKey());
        }
        return out;
    }

    // ------------------------------------------------------------------ the mixin side

    /** Whether any of this jar's mixin classes names a class in one of those packages. */
    private static boolean mixesInto(ModJar jar, Set<String> packages, Budget budget) {
        List<byte[]> needles = new ArrayList<>();
        for (String pkg : packages) needles.add((pkg + "/").getBytes(StandardCharsets.UTF_8));

        try (ZipFile zip = new ZipFile(jar.path().toFile())) {
            for (String mixinPackage : mixinPackages(zip)) {
                String dir = mixinPackage.replace('.', '/') + "/";
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!name.startsWith(dir) || !name.endsWith(".class")) continue;
                    if (budget.spent.get() > MAX_TOTAL_BYTES) return false;

                    byte[] bytes = read(zip, entry, budget);
                    if (bytes == null) continue;
                    for (byte[] needle : needles) {
                        if (contains(bytes, needle)) return true;
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            WorldPackMod.LOGGER.debug("Could not read {} for mixin targets: {}", jar.fileName(),
                    e.toString());
        }
        return false;
    }

    /**
     * The {@code package} of every mixin config this jar ships.
     *
     * <p>Found by looking for {@code *.mixins.json} at the jar root, which is where every build
     * tool in this ecosystem puts them, rather than by parsing the manifest's {@code MixinConfigs}
     * or the {@code [[mixins]]} blocks in {@code mods.toml}. Both of those are more correct in
     * principle and neither is more correct in practice, and this needs no TOML reader.
     *
     * <p>The value is pulled out with a string search rather than a JSON parser. The field is a
     * flat string in a small file, {@code core} has no Gson on a bare classpath, and a config this
     * cannot read means one fewer candidate, not a wrong answer.
     */
    private static List<String> mixinPackages(ZipFile zip) {
        List<String> out = new ArrayList<>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            if (name.indexOf('/') >= 0 || !name.endsWith(".mixins.json")) continue;
            if (entry.getSize() > 1024 * 1024) continue;
            try (InputStream in = zip.getInputStream(entry)) {
                String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                String pkg = value(json, "package");
                if (pkg != null && !pkg.isBlank()) out.add(pkg);
            } catch (IOException | RuntimeException e) {
                WorldPackMod.LOGGER.debug("Could not read {}: {}", name, e.toString());
            }
        }
        return out;
    }

    /** The string value of a top-level key, or null. Enough for one flat field in a small file. */
    private static String value(String json, String key) {
        int at = json.indexOf('"' + key + '"');
        if (at < 0) return null;
        int colon = json.indexOf(':', at);
        if (colon < 0) return null;
        int open = json.indexOf('"', colon);
        if (open < 0) return null;
        int close = json.indexOf('"', open + 1);
        if (close < 0) return null;
        return json.substring(open + 1, close);
    }

    private static byte[] read(ZipFile zip, ZipEntry entry, Budget budget) {
        if (entry.getSize() > MAX_CLASS_BYTES) return null;
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] bytes = in.readNBytes(MAX_CLASS_BYTES);
            budget.spent.addAndGet(bytes.length);
            return bytes;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Plain byte search. The names are ASCII in the constant pool, so this needs nothing clever. */
    private static boolean contains(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || needle.length > haystack.length) return false;
        byte first = needle[0];
        int last = haystack.length - needle.length;
        outer:
        for (int i = 0; i <= last; i++) {
            if (haystack[i] != first) continue;
            for (int j = 1; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ small helpers

    /** How many bytes this question has cost so far, threaded through rather than static. */
    /** Shared by the jars being read at once, so an atomic count. */
    private static final class Budget {
        private final java.util.concurrent.atomic.AtomicLong spent = new java.util.concurrent.atomic.AtomicLong();
    }

    private static Set<String> lower(Collection<String> ids) {
        Set<String> out = new LinkedHashSet<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) out.add(id.trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> out = new LinkedHashSet<>(a);
        out.addAll(b);
        return out;
    }
}
