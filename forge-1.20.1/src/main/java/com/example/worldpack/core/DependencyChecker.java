package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import net.minecraft.network.chat.Component;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.forgespi.language.MavenVersionAdapter;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.VersionRange;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates a profile before the player commits to a relaunch.
 *
 * <p>This is the difference between "I turned off a mod and the game died on the next boot" and
 * "the screen told me Village Recruits needs Recruits and Workers". Everything it reports comes
 * from the same {@code mods.toml} data Forge would use, so a BLOCKING issue here really is a crash
 * on the next launch.
 *
 * <p>It checks four things:
 * <ol>
 *   <li>a mandatory dependency that is not enabled — the game will not start;</li>
 *   <li>a dependency that is enabled but outside the required version range;</li>
 *   <li>an optional dependency that is missing — usually intentional, worth a note;</li>
 *   <li>a mod the world has already saved content from being switched off — the dangerous one,
 *       because the game <em>will</em> start and the damage shows up as missing blocks.</li>
 * </ol>
 */
public final class DependencyChecker {

    /** Provided by the game itself, so never "missing" and never togglable. */
    private static final Set<String> BUILT_IN = Set.of("minecraft", "forge", "neoforge", "java");

    /** Whether that id is the game or its loader rather than a mod to get. */
    static boolean partOfTheGame(String modId) {
        return BUILT_IN.contains(modId) || isSelf(modId);
    }

    /**
     * Whether an id has ever been this mod. Worlds played before the rename still list
     * "worldloadout" in their history, and warning that it should be re-enabled would send the
     * player looking for a jar that cannot exist.
     *
     * <p>Asks {@link ModAliases} rather than keeping its own list, so this mod's rename is handled
     * by the same table that handles everyone else's.
     */
    private static boolean isSelf(String modId) {
        return ModAliases.same(WorldPackMod.gameDir(), modId, WorldPackMod.MODID);
    }

    private DependencyChecker() {
    }

    /**
     * Required dependencies this pack would be short of, as ids rather than as sentences.
     *
     * <h2>Why the same question twice, in two shapes</h2>
     *
     * <p>{@link #check} answers for a person: "CosmeticArmorReworkedForked needs architectury,
     * which is not in your mods folder." That is the right answer to show and the wrong one to act
     * on, because acting on it means <b>fetching architectury</b>, and the id is inside an English
     * sentence built from a translation key.
     *
     * <p>The join path has to act. A pack that would not start used to be a refusal - correct, and
     * a dead end: the player is told two mods are short of two libraries, on a screen whose only
     * other button downloads something else entirely. Both of those libraries are on Modrinth. The
     * whole purpose of this mod is that nobody has to go and get them by hand, so it goes and gets
     * them, and for that it needs the ids.
     *
     * @return the mod that would fail, to the ids it is missing; empty when the pack would start
     */
    public static Map<String, Set<String>> missingRequired(LoadoutProfile profile,
                                                           List<ModJar> jars, Side side) {
        Map<String, ModEntry> enabled = new HashMap<>();
        Map<String, ModEntry> bundled = new HashMap<>();
        Set<ModJar> loading = LoadoutApplier.resolve(profile, jars);
        for (ModJar jar : jars) {
            if (!loading.contains(jar) || !jar.readable()) continue;
            for (ModEntry mod : jar.mods()) enabled.put(mod.modId(), mod);
            for (ModEntry mod : jar.bundled()) bundled.putIfAbsent(mod.modId(), mod);
        }
        bundled.forEach(enabled::putIfAbsent);

        Map<String, Set<String>> out = new java.util.LinkedHashMap<>();
        for (ModEntry mod : enabled.values()) {
            for (ModDependency dep : mod.dependencies()) {
                if (!dep.mandatory()) continue;
                if (dep.kind() == ModDependency.Kind.INCOMPATIBLE) continue;
                if (BUILT_IN.contains(dep.modId())) continue;
                if (!dep.appliesTo(side)) continue;
                if (enabled.containsKey(dep.modId())) continue;
                out.computeIfAbsent(mod.modId(), k -> new java.util.LinkedHashSet<>())
                        .add(dep.modId());
            }
        }
        return out;
    }

    /**
     * @param world may be {@code null} when checking a profile that is not tied to a world yet,
     *              which skips the saved-content check.
     * @param side  which side this pack is going to run on. Not guessed here: {@code core} never
     *              asks where it is: see {@link Side}.
     */
    public static List<Issue> check(LoadoutProfile profile, List<ModJar> jars, WorldRecord world,
                                    Side side) {
        List<Issue> issues = new ArrayList<>();

        // What this profile would actually load, and at which version.
        Map<String, ModEntry> enabled = new HashMap<>();
        // Mods carried inside another jar. Collected separately and merged last so that a real jar
        // always wins the id: a bundled copy is a fallback Forge uses only when nothing else has it.
        Map<String, ModEntry> bundled = new HashMap<>();

        // Exactly the jars that will be running, asked of the code that decides it. Filtering on
        // profile.wants instead was subtly but badly wrong: a jar the pack cannot name — a library,
        // a language provider — is always on, yet wants() says no, so nothing it declares or
        // carries counted as present. Kotlin For Forge is the case that showed it. It declares no
        // id of its own, so it was skipped here, while provides() below still found the
        // kotlinforforge it carries — and the screen reported "needs kotlinforforge, which this
        // profile turns off" about a jar the very same screen labelled "always on".
        Set<ModJar> loading = LoadoutApplier.resolve(profile, jars);
        for (ModJar jar : jars) {
            if (!loading.contains(jar)) continue;
            if (!jar.readable()) {
                issues.add(new Issue(Issue.Severity.WARNING, jar.fileName(),
                        Component.translatable("worldpack.issue.unreadable", jar.fileName()).getString()));
                continue;
            }
            for (ModEntry mod : jar.mods()) enabled.put(mod.modId(), mod);
            for (ModEntry mod : jar.bundled()) bundled.putIfAbsent(mod.modId(), mod);
        }
        bundled.forEach(enabled::putIfAbsent);

        // Two jars declaring one mod id used to be a note per mod here. The folder keeps every
        // version some pack asked for, so with a few packs that was a note for most of the list,
        // about something that is not a problem: exactly one loads, and the mod list now shows only
        // that one.

        for (ModEntry mod : enabled.values()) {
            for (ModDependency dep : mod.dependencies()) {
                if (BUILT_IN.contains(dep.modId())) continue;
                // A dependency for the other side cannot break this one.
                if (!dep.appliesTo(side)) continue;

                ModEntry present = enabled.get(dep.modId());
                if (dep.kind() == ModDependency.Kind.INCOMPATIBLE
                        || dep.kind() == ModDependency.Kind.DISCOURAGED) {
                    // Reversed: for these two, having it is the problem and missing it is correct.
                    Issue issue = conflict(mod, dep, present, jars);
                    if (issue != null) issues.add(issue);
                } else if (present == null) {
                    Issue issue = missing(mod, dep, jars);
                    if (issue != null) issues.add(issue);
                } else {
                    checkVersion(mod, dep, present).ifPresent(issues::add);
                }
            }
        }

        // A client restarts onto whichever loader version the pack needs (PackLoader), so what is
        // worth saying is which one it runs on, and blocking only when no version can. So does a
        // server whose host lets it.
        if (side == PackLoader.side()) issues.addAll(loaderIssues(profile, jars));
        else issues.addAll(platformIssues(enabled.values(), side));
        if (world != null) issues.addAll(checkSavedContent(profile, jars, world, enabled.keySet()));

        issues.sort(Comparator.comparing((Issue i) -> i.severity().ordinal()).thenComparing(Issue::modId));
        return issues;
    }

    /**
     * Two mods that refuse to run together, both switched on.
     *
     * <p>The version range on one of these entries reads backwards from every other range in this
     * class: it names the versions that <em>clash</em>. A blank one means every version does.
     *
     * @return the issue, or {@code null} when the two are not in fact both loading
     */
    private static Issue conflict(ModEntry mod, ModDependency dep, ModEntry present,
                                  List<ModJar> jars) {
        if (present == null) return null; // not installed, or switched off: exactly as wanted

        String spec = dep.versionRange();
        if (spec != null && !spec.isBlank()) {
            // A range that does not cover what is installed is not a conflict. Where the installed
            // version cannot be read the entry is left alone rather than guessed at, on the same
            // reasoning as checkVersion: an unreadable version is not evidence of anything.
            if (present.version() == null || present.version().isBlank()
                    || "?".equals(present.version())) {
                return null;
            }
            try {
                VersionRange range = MavenVersionAdapter.createFromVersionSpec(spec);
                if (!range.containsVersion(new DefaultArtifactVersion(present.version()))) {
                    return null;
                }
            } catch (Exception e) {
                return null; // unparseable range: the author's problem, not the player's
            }
        }

        boolean hard = dep.kind() == ModDependency.Kind.INCOMPATIBLE;
        return new Issue(hard ? Issue.Severity.BLOCKING : Issue.Severity.WARNING, mod.modId(),
                Component.translatable(hard ? "worldpack.issue.incompatible"
                                : "worldpack.issue.discouraged",
                        mod.label(), labelFor(dep.modId(), jars)).getString());
    }

    /**
     * What the game itself rules out: mods asking for a loader version this one is not.
     *
     * <p>{@code check} used to skip these outright, because {@code minecraft} and the loader are
     * always present - and present is all the other checks ask. But present at the wrong version
     * is a crash before any mod starts, WorldPack included, so {@link Rollback} cannot undo it
     * either. A modpack built on NeoForge 21.1.262, switched to on 21.1.249, did exactly that:
     * every Fabric API port in it refused to load, and the instance crashed on every launch until
     * the loader was changed in the launcher.
     *
     * <p>The loader only, not {@code minecraft}, and that is measured rather than cautious. JEI
     * 19.64 and Iris 1.8.14 for 1.21.1 both declare {@code minecraft "[1.21, 1.21.1)"} - a range
     * that, read as written, excludes 1.21.1 - and both load on 1.21.1 without complaint. Whatever
     * the loader does with a Minecraft range, it is not this, and a check that disagrees with the
     * loader blocks packs that work. The loader range is the one the crash proved is enforced.
     *
     * <p>One issue per thing asked for, not one per mod. A pack of a hundred API modules all asking
     * for the same NeoForge is one problem, and a hundred lines would bury it.
     *
     * <p>Unknowns pass, as everywhere here: no running version to compare against, or a range the
     * loader cannot parse, says nothing.
     */
    static List<Issue> platformIssues(java.util.Collection<ModEntry> mods, Side side) {
        return platformIssues(mods, side, PackTransfer.Platform.current());
    }

    /** The same against a stated game, which is what makes it checkable outside one. */
    static List<Issue> platformIssues(java.util.Collection<ModEntry> mods, Side side,
                                      PackTransfer.Platform now) {
        if (now == null) return List.of();
        Map<String, String> running = Map.of(
                now.loader(), now.loaderVersion() == null ? "" : now.loaderVersion());

        // id asked for -> the first range that rules this game out, and every mod asking for it
        Map<String, String> range = new java.util.TreeMap<>();
        Map<String, List<String>> who = new java.util.TreeMap<>();
        List<ModEntry> sorted = new ArrayList<>(mods);
        sorted.sort(Comparator.comparing(ModEntry::label));
        for (ModEntry mod : sorted) {
            for (ModDependency dep : mod.dependencies()) {
                if (dep.kind() != ModDependency.Kind.REQUIRED) continue;
                if (!dep.appliesTo(side)) continue;
                String version = running.get(dep.modId());
                if (version == null || runsOn(dep.versionRange(), version)) continue;
                range.putIfAbsent(dep.modId(), dep.versionRange());
                who.computeIfAbsent(dep.modId(), k -> new ArrayList<>()).add(mod.label());
            }
        }

        List<Issue> issues = new ArrayList<>();
        range.forEach((id, spec) -> {
            List<String> names = who.get(id);
            String asking = names.size() == 1 ? names.get(0)
                    : Component.translatable("worldpack.issue.platform_many", names.get(0),
                            names.size() - 1).getString();
            issues.add(new Issue(Issue.Severity.BLOCKING, id,
                    Component.translatable("worldpack.issue.platform", asking,
                            platformName(id), readableRange(spec), running.get(id)).getString()));
        });
        return issues;
    }

    /** The loader version a pack runs on, when it is not the running one, or why none can. */
    static List<Issue> loaderIssues(LoadoutProfile profile, List<ModJar> jars) {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        if (now == null) return List.of();
        PackLoader.Choice choice = PackLoader.choose(profile, jars);
        String name = platformName(now.loader());
        if (PackLoader.onServer()) {
            String refused = ServerLoaders.refuses(WorldPackMod.gameDir(), profile, choice);
            if (refused != null) return List.of(new Issue(Issue.Severity.BLOCKING, now.loader(), refused));
            if (choice.needsList()) {
                return List.of(new Issue(Issue.Severity.INFO, now.loader(), "Its mods refuse " + name + " "
                        + now.loaderVersion() + ": the first switch finds and installs a version they all accept."));
            }
            if (choice.version() == null || choice.version().equals(now.loaderVersion())) return List.of();
            return List.of(new Issue(Issue.Severity.INFO, now.loader(), "Runs on " + name + " " + choice.version()
                    + " (now " + now.loaderVersion() + ")" + (choice.installed() ? "." : ", installed on the first switch.")));
        }
        if (choice.problem() != null) {
            return List.of(new Issue(Issue.Severity.BLOCKING, now.loader(), choice.problem()));
        }
        if (choice.needsList()) {
            return List.of(new Issue(Issue.Severity.INFO, now.loader(), Component.translatable(
                    "worldpack.issue.loader_find", name, now.loaderVersion()).getString()));
        }
        if (choice.version() == null || choice.version().equals(now.loaderVersion())) return List.of();
        return List.of(new Issue(Issue.Severity.INFO, now.loader(), Component.translatable(
                choice.installed() ? "worldpack.issue.loader_other" : "worldpack.issue.loader_install",
                name, choice.version(), now.loaderVersion()).getString()));
    }

    /**
     * The first reason this pack could not start on this game, or null when nothing rules it out.
     *
     * <p>For {@link LoadoutApplier#schedule}, the one place every switch passes through, so that a
     * screen which never showed the issues still cannot write a plan that crashes on launch.
     */
    public static String platformProblem(LoadoutProfile profile, List<ModJar> jars, Side side) {
        Map<String, ModEntry> loading = new HashMap<>();
        Map<String, ModEntry> bundled = new HashMap<>();
        for (ModJar jar : LoadoutApplier.resolve(profile, jars)) {
            if (!jar.readable()) continue;
            for (ModEntry mod : jar.mods()) loading.put(mod.modId(), mod);
            for (ModEntry mod : jar.bundled()) bundled.putIfAbsent(mod.modId(), mod);
        }
        bundled.forEach(loading::putIfAbsent);
        List<Issue> issues = platformIssues(loading.values(), side);
        return issues.isEmpty() ? null : issues.get(0).message();
    }

    /**
     * What one jar, just downloaded, needs of this game's loader that it does not have - as the
     * version asked for ("21.1.265 or newer") - or null when it fits.
     *
     * <p>For code that chooses a build and can choose another. The loader version a mod needs is
     * written only inside the jar, never in Modrinth's version list, so the jar has to be on disk
     * before anyone can tell. Sides are not told apart: a requirement that rules out either one is
     * reason enough to prefer a build that rules out neither.
     */
    public static String jarNeeds(Path jar) {
        return jarNeeds(jar, PackTransfer.Platform.current());
    }

    /** The same against a stated game, which is what makes it checkable outside one. */
    static String jarNeeds(Path jar, PackTransfer.Platform now) {
        if (now == null) return null;
        ModJar read = ModFolderScanner.readOne(jar);
        if (read == null || !read.readable()) return null;
        List<ModEntry> mods = new ArrayList<>(read.mods());
        mods.addAll(read.bundled());
        for (ModEntry mod : mods) {
            for (ModDependency dep : mod.dependencies()) {
                if (dep.kind() != ModDependency.Kind.REQUIRED) continue;
                if (!dep.modId().equals(now.loader())) continue;
                if (!runsOn(dep.versionRange(), now.loaderVersion())) {
                    return readableRange(dep.versionRange());
                }
            }
        }
        return null;
    }

    /** What a person calls the thing a mod is asking for. */
    public static String platformName(String id) {
        return switch (id) {
            case "neoforge" -> "NeoForge";
            case "forge" -> "Forge";
            case "minecraft" -> "Minecraft";
            case "fabric-loader" -> "Fabric";
            case "quilt-loader" -> "Quilt";
            default -> id;
        };
    }

    private static final java.util.regex.Pattern AT_LEAST =
            java.util.regex.Pattern.compile("\\[([^,\\[\\]()]+),\\s*\\)");
    private static final java.util.regex.Pattern EXACTLY =
            java.util.regex.Pattern.compile("\\[([^,\\[\\]()]+)\\]");
    private static final java.util.regex.Pattern BELOW =
            java.util.regex.Pattern.compile("[\\[(][^,\\[\\]()]*,\\s*([^,\\[\\]()]+)\\)");

    /**
     * A Maven range as a person would say it. Only the shapes that are nearly every real case are
     * reworded; anything else is shown as written, which is still accurate.
     */
    static String readableRange(String spec) {
        String s = spec == null ? "" : spec.trim();
        java.util.regex.Matcher m = AT_LEAST.matcher(s);
        // Plain English rather than a key: this ends up inside literal sentences too, and on a
        // server those reach players who have no WorldPack language file.
        if (m.matches()) return m.group(1).trim() + " or newer";
        m = EXACTLY.matcher(s);
        if (m.matches()) return m.group(1).trim();
        // "[21.0.0-beta,21.1.227)": the floor is nearly always "anything for this Minecraft", so the
        // ceiling is what the sentence is about.
        m = BELOW.matcher(s);
        if (m.matches()) return "older than " + m.group(1).trim();
        return s;
    }

    /**
     * Whether a version falls inside a Maven range, for code outside this class.
     *
     * <p>It lives here because this is the half of the mod that is allowed to know about the
     * loader: {@code MavenVersionAdapter} is the loader's own range parser, and {@code core} is
     * otherwise kept clear of it - see {@code core/Side}. Callers that need to judge a version pass
     * this in as a function rather than importing anything.
     *
     * <p>Unknowns say yes. A blank range asks for nothing, an unreadable version is not evidence of
     * anything, and a range the loader itself cannot parse is the author's problem - in all three
     * cases the honest answer is that nothing here rules the build out, which is exactly what every
     * other range check in this class already does.
     */
    public static boolean satisfies(String spec, String version) {
        if (spec == null || spec.isBlank()) return true;
        if (version == null || version.isBlank() || "?".equals(version)) return true;
        try {
            return MavenVersionAdapter.createFromVersionSpec(spec)
                    .containsVersion(new DefaultArtifactVersion(version));
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * Whether a mod asking for this range of the <b>loader</b> starts on this version of it.
     *
     * <p>Not only {@link #satisfies}: both loaders carry a list of exceptions,
     * {@code VersionSupportMatrix}, and it is the loader that decides. On Minecraft 1.21.1 NeoForge
     * also lets a mod through that accepts 21.0.166, and Forge for 1.20.1 one that accepts 47.1.79.
     * Without that, Create: Ballast ({@code [21.0.0-beta,21.1.227)}) was called impossible in Create+,
     * where it runs. Forge 47.2.0 does not have the list yet and 47.3.0 does.
     */
    public static boolean runsOn(String range, String loaderVersion) {
        if (satisfies(range, loaderVersion)) return true;
        if (loaderVersion.startsWith("21.1.")) return satisfies(range, "21.0.166");
        return satisfies("[47.3.0,48)", loaderVersion) && satisfies(range, "47.1.79");
    }

    /**
     * @return the issue, or {@code null} when there is nothing worth saying
     */
    private static Issue missing(ModEntry mod, ModDependency dep, List<ModJar> jars) {
        // Distinguish "you have this jar, just switched off" from "you do not have it at all".
        // The first is one click away; the second means a download.
        boolean available = jars.stream().anyMatch(j -> j.provides(dep.modId()));

        if (!dep.mandatory()) {
            // An optional dependency the player does not even have is not a suggestion, it is a
            // shopping list. Only mention the ones that are one click away.
            if (!available) return null;
            return new Issue(Issue.Severity.INFO, mod.modId(),
                    Component.translatable("worldpack.issue.optional_missing",
                            mod.label(), labelFor(dep.modId(), jars)).getString());
        }
        String key = available ? "worldpack.issue.required_disabled" : "worldpack.issue.required_absent";
        return new Issue(Issue.Severity.BLOCKING, mod.modId(),
                Component.translatable(key, mod.label(), labelFor(dep.modId(), jars)).getString());
    }

    private static java.util.Optional<Issue> checkVersion(ModEntry mod, ModDependency dep, ModEntry present) {
        String spec = dep.versionRange();
        if (spec == null || spec.isBlank()) return java.util.Optional.empty();
        // A version we could not work out is not a version we can judge. A mod may leave it to the
        // jar manifest and then ship no manifest to read it from; treating that as out of range
        // raises a blocking error about a dependency that is present and working.
        if (present.version() == null || present.version().isBlank()
                || "?".equals(present.version())) {
            return java.util.Optional.empty();
        }
        try {
            VersionRange range = MavenVersionAdapter.createFromVersionSpec(spec);
            if (range.containsVersion(new DefaultArtifactVersion(present.version()))) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.of(new Issue(
                    dep.mandatory() ? Issue.Severity.BLOCKING : Issue.Severity.WARNING,
                    mod.modId(),
                    Component.translatable("worldpack.issue.version",
                            mod.label(), dep.modId(), spec, present.version()).getString()));
        } catch (Exception e) {
            // A range Forge itself could not parse is the mod author's problem, not the player's.
            // Reporting it as a version failure would be a false alarm, so say nothing.
            return java.util.Optional.empty();
        }
    }

    /**
     * The check this mod exists for: a mod this world has already booted with is being switched off.
     * Its blocks and entities are in the region files, and loading without it turns them into air or
     * drops them.
     *
     * <p>It runs on {@link WorldRecord#everLoadedMods}, which is written by the game as each world
     * logs in. That is the reason it can be asked at all: the list says what a world <em>actually
     * ran</em>, rather than what a pack currently declares or what a folder currently holds.
     */
    private static List<Issue> checkSavedContent(LoadoutProfile profile, List<ModJar> jars, WorldRecord world,
                                                 Set<String> loading) {
        List<Issue> issues = new ArrayList<>();
        for (String modId : world.everLoadedMods) {
            if (BUILT_IN.contains(modId) || isSelf(modId)) continue;
            if (profile.enabledMods.contains(modId)) continue;
            // Loading anyway, from inside another jar the pack turns on: XaeroLib inside the
            // minimap, the Fabric API modules inside Connector's bundle. The pack's own list never
            // names those, and asking it alone raised dozens of "was loaded" errors about mods
            // that were running fine.
            if (loading.contains(modId)) continue;

            // A jar the profile cannot switch off - a library, a language provider such as Kotlin
            // For Forge, or anything in the protected list - is always on, so it is never missing.
            // Flagging it produced a warning the player could not act on, because clicking the row
            // correctly does nothing.
            if (jars.stream().anyMatch(j -> j.provides(modId) && LoadoutApplier.isProtected(j))) continue;

            // No jar here is known to provide it at all. Then this pack is not what would switch it
            // off: some mods run code they fetch or unpack themselves (Essential downloads its real
            // mod; CustomSkinLoader unpacks its own), and no scan of mods/ can see those. A jar
            // deleted since is the other way to get here, and worth a word, but not a red one.
            boolean known = jars.stream().anyMatch(j -> j.provides(modId));
            issues.add(known
                    ? new Issue(Issue.Severity.BLOCKING, modId,
                            Component.translatable("worldpack.issue.was_loaded", labelFor(modId, jars)).getString())
                    : new Issue(Issue.Severity.WARNING, modId,
                            Component.translatable("worldpack.issue.was_loaded_unseen", modId).getString()));
        }
        return issues;
    }

    /** A mod's display name if we can find its jar, otherwise the bare id. */
    private static String labelFor(String modId, List<ModJar> jars) {
        return jars.stream()
                .filter(j -> j.provides(modId))
                .flatMap(j -> j.mods().stream())
                .filter(m -> m.modId().equals(modId))
                .map(ModEntry::label)
                .findFirst()
                .orElse(modId);
    }

    /**
     * Mods this world has been played with that are <b>not running right now</b>.
     *
     * <p>This is the check that matters at the moment a world is opened, and it deliberately asks
     * the runtime rather than the profile or the mods folder. A profile can match the jars on disk
     * perfectly while the game is still running something else — the launcher may have toggled mods
     * between sessions, a jar may have failed to load, or the world may have no profile at all. Only
     * {@code ModList} knows what is actually loaded.
     *
     * @return the missing mods, worst first: ones still installed (a click away) after ones that
     *         are gone entirely (a download away)
     */
    public static List<MissingMod> missingFromRuntime(WorldRecord world, List<ModJar> jars) {
        List<MissingMod> missing = new ArrayList<>();
        for (String modId : world.everLoadedMods) {
            if (BUILT_IN.contains(modId) || isSelf(modId)) continue;
            if (ModList.get().isLoaded(modId)) continue;
            boolean installed = jars.stream().anyMatch(j -> j.provides(modId));
            missing.add(new MissingMod(modId, labelFor(modId, jars), installed));
        }
        missing.sort(Comparator.comparing(MissingMod::installed).reversed()
                .thenComparing(MissingMod::label, String.CASE_INSENSITIVE_ORDER));
        return missing;
    }

    /**
     * Every mod this world has booted with, labelled, and marked by whether the jar is still here.
     *
     * <p>Unlike {@link #missingFromRuntime} this does not ask what is loaded now — it is a record of
     * the world, shown when there is no pack left to describe it.
     */
    public static List<MissingMod> everLoadedList(WorldRecord world, List<ModJar> jars) {
        List<MissingMod> out = new ArrayList<>();
        for (String modId : world.everLoadedMods) {
            if (BUILT_IN.contains(modId) || isSelf(modId)) continue;
            out.add(new MissingMod(modId, labelFor(modId, jars), jars.stream().anyMatch(j -> j.provides(modId))));
        }
        out.sort(Comparator.comparing(MissingMod::installed).reversed()
                .thenComparing(MissingMod::label, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    /**
     * What putting {@code world} into {@code pack} would change about its mods.
     *
     * <p>Asked before a world is assigned to a pack it was not built for, which is the normal case
     * once a pack has been deleted and its worlds need somewhere to go. Both directions are
     * reported, but they are not equally serious: a mod the world has actually booted with may have
     * blocks, items or entities saved in it, and turning that off can break saved content for good.
     * A mod the pack adds is at worst a surprise.
     *
     * <p>Compared through {@link ModAliases}, so a mod that renamed its id between the last time
     * this world ran and now is not reported as both dropped and added.
     */
    public static PackDiff compare(WorldRecord world, LoadoutProfile pack, List<ModJar> jars) {
        Path gameDir = WorldPackMod.gameDir();

        List<MissingMod> dropped = new ArrayList<>();
        for (String modId : world.everLoadedMods) {
            if (BUILT_IN.contains(modId) || isSelf(modId)) continue;
            boolean kept = pack.enabledMods.stream().anyMatch(id -> ModAliases.same(gameDir, id, modId));
            if (kept) continue;
            boolean installed = jars.stream().anyMatch(j -> j.provides(modId));
            dropped.add(new MissingMod(modId, labelFor(modId, jars), installed));
        }
        dropped.sort(Comparator.comparing(MissingMod::label, String.CASE_INSENSITIVE_ORDER));

        List<String> added = new ArrayList<>();
        for (String modId : pack.enabledMods) {
            if (BUILT_IN.contains(modId) || isSelf(modId)) continue;
            boolean had = world.everLoadedMods.stream().anyMatch(id -> ModAliases.same(gameDir, id, modId));
            if (!had) added.add(labelFor(modId, jars));
        }
        added.sort(String.CASE_INSENSITIVE_ORDER);

        return new PackDiff(dropped, added);
    }

    /**
     * @param dropped mods the world has run with that this pack turns off - the half that can cost
     *                saved content, so it is shown first and in red
     * @param added   mods the pack switches on that the world has never seen
     */
    public record PackDiff(List<MissingMod> dropped, List<String> added) {

        public boolean isEmpty() {
            return dropped.isEmpty() && added.isEmpty();
        }
    }

    /**
     * @param installed whether a jar providing it is still in the mods folder, which is the
     *                  difference between "switch it back on" and "you no longer have this mod"
     */
    public record MissingMod(String modId, String label, boolean installed) {
    }

    public static boolean hasBlocking(List<Issue> issues) {
        return issues.stream().anyMatch(i -> i.severity() == Issue.Severity.BLOCKING);
    }
}
