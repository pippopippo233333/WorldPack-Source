package com.example.worldpack.core;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What to offer a player who has just been turned away from a server over mods.
 *
 * <p>The whole decision, and none of the drawing. The screen asks this class what the options are
 * and renders them; the tiers, their order, and what each one costs live here, once, so that the
 * answer cannot differ between two places that ask the same question.
 *
 * <h2>A rejection has two directions, and they are not the same problem</h2>
 *
 * <p>This was got wrong once, and expensively, so it is written down. A loader refuses a connection
 * for either of two reasons, and the fix for one is the opposite of the fix for the other:
 *
 * <ul>
 *   <li><b>The server has mods you do not.</b> You need to get them. This is the case everybody
 *       pictures, and the only one the first version of this class handled.</li>
 *   <li><b>You have mods the server does not.</b> Nothing needs downloading at all — those mods
 *       have to come <em>off</em>. Both loaders check this direction first, so for anyone with a
 *       few extra mods installed it is the direction that actually fires.</li>
 * </ul>
 *
 * <p>{@link Rejection} keeps the two apart, because a list of mod ids on its own does not say which
 * it is. Treating the second as the first builds a pack containing precisely the mods that have to
 * go, disables everything else, and hands the loader a mod whose dependencies it has just parked.
 *
 * <h2>The tiers, cheapest first</h2>
 *
 * <ol>
 *   <li><b>You already have a pack for this.</b> Some pack you have made lists every mod the server
 *       asked for and none of the ones it refused. Switching to it is one restart and touches
 *       nothing else.</li>
 *   <li><b>Your disk already has what it takes.</b> Every mod to add is a jar sitting in
 *       {@code mods/} already — parked, or enabled but in no pack — or there is nothing to add at
 *       all and the fix is only to take mods away. A pack is built out of what is on disk with
 *       <b>nothing downloaded</b>. It is offered unsaved, because a player fixing one join should
 *       not silently acquire a pack they never asked for.</li>
 *   <li><b>You do not have them.</b> Only now does anything come off the network, and even then
 *       only from Modrinth — see {@link Modrinth} for why the server is never allowed to supply the
 *       bytes. This is the tier with the warnings on it.</li>
 * </ol>
 *
 * <p>The order is not cosmetic. Each tier is strictly more expensive and strictly more dangerous
 * than the one above, so the cheapest answer that works is the one that gets offered, and a player
 * only reaches a download when the two harmless options genuinely do not apply.
 *
 * <h2>What a rejection means, and what it does not</h2>
 *
 * <p>The ids come from the loader's own refusal, which names what it refused over. That is
 * trustworthy about <em>this</em> connection and says nothing about versions: a rejection can name
 * a mod the player has at a different version, and it can name a mod id that no Modrinth project
 * shares a name with. Both are handled by saying so rather than by guessing.
 *
 * <p>It is also only ever <em>one</em> direction per attempt. Both loaders return at the first
 * disagreement they find, so a player who has extra mods <em>and</em> is missing some is told about
 * the extras, and hears about the missing ones on the next attempt. Two rounds, each of them
 * correct, rather than one round of guesswork.
 */
public final class JoinPlan {

    private JoinPlan() {
    }

    /**
     * What a loader refused over, with the direction kept.
     *
     * @param extra    mod ids <b>this client has and the server does not</b>. These have to be
     *                 switched off; downloading anything for them is meaningless.
     * @param missing  mod ids <b>the server has and this client does not</b>. These have to be
     *                 obtained, from disk if possible and from Modrinth if not.
     * @param versions mod ids both sides have at incompatible versions. Recorded and shown, never
     *                 acted on: an id alone cannot say which version would satisfy the server, and
     *                 installing a guess is worse than saying so.
     */
    public record Rejection(List<String> extra, List<String> missing, List<String> versions) {

        public static final Rejection NONE = new Rejection(List.of(), List.of(), List.of());

        public boolean isEmpty() {
            return extra.isEmpty() && missing.isEmpty();
        }
    }

    /** Which offer applies, in the order they are tried. */
    public enum Tier {
        /** Nothing actionable was named; the rejection was about something else. */
        NOTHING_TO_DO,
        /**
         * Both sides have the mods and disagree about which build.
         *
         * <p>Its own tier rather than {@link #NOTHING_TO_DO} because there is a great deal to say
         * and nothing to do, and those are different screens. Silence here is what sent a player
         * round the same two rejections until they counted the laps.
         */
        VERSION_CLASH,
        /** A pack you already have covers it. One restart. */
        SWITCH_TO_PACK,
        /** Everything needed is already on disk, or the fix is only to remove mods. No download. */
        BUILD_FROM_DISK,
        /** Some jars are not here. This is the one that reaches the network. */
        NEEDS_DOWNLOAD
    }

    /**
     * The answer.
     *
     * @param tier   what to offer
     * @param pack   for {@link Tier#SWITCH_TO_PACK}, the pack that covers it
     * @param have   ids the server wants that are on disk already, whether enabled or parked
     * @param absent ids the server wants with no jar here at all — what tier 3 would have to fetch
     * @param remove ids to switch off, because the server does not have them
     */
    public record Offer(Tier tier, LoadoutProfile pack, List<String> have, List<String> absent,
                        List<String> remove) {

        public boolean needsNetwork() {
            return tier == Tier.NEEDS_DOWNLOAD;
        }

        /** True when the whole fix is taking mods away — the case that costs nothing at all. */
        public boolean isTrimOnly() {
            return have.isEmpty() && absent.isEmpty() && !remove.isEmpty();
        }
    }

    /** Nothing to offer. Public because a caller with no rejection on file needs to say so too. */
    public static final Offer NOTHING =
            new Offer(Tier.NOTHING_TO_DO, null, List.of(), List.of(), List.of());

    /**
     * Works out the cheapest thing that would get this player onto that server.
     *
     * @param rejection what the loader refused over, with the direction kept
     * @param jars      what is in {@code mods/}, enabled and parked alike
     * @param packs     the player's own packs
     */
    public static Offer decide(Rejection rejection, List<ModJar> jars,
                               List<LoadoutProfile> packs) {
        return decide(rejection, jars, packs, Map.of());
    }

    /**
     * The same, told which version of each mod the server said it was running.
     *
     * <p>Which changes what "already on disk" means, and it had to. A jar declaring the right mod id
     * at the wrong version counted as having the mod, the answer came back "everything you need is
     * already here", and nothing was downloaded - so the version-matching in {@link Modrinth} never
     * ran at all. That is not a hypothetical: an instance had {@code simplebedrockmodel} 2.0.0 on
     * disk against a server on the 1.x line, was told it had nothing to fetch, and died in
     * {@code common_setup} because the server's {@code tacz} was built against the API 2.0.0
     * removed.
     *
     * <p>So a wanted mod whose only jar here is the wrong version is <b>absent</b>. It costs a
     * download that the old answer skipped, and the download is the point.
     *
     * @param serverVersions mod id to the version a server advertised. Empty when the fix came off
     *                       a loader rejection screen, which names ids and no versions - and then
     *                       every id behaves exactly as it did before this existed.
     */
    public static Offer decide(Rejection rejection, List<ModJar> jars, List<LoadoutProfile> packs,
                               Map<String, String> serverVersions) {
        // WorldPack is never part of the answer, in either direction. Its channel is optional
        // precisely so that it is never the reason a join fails, so offering to install it - or to
        // switch it off - to fix a join it did not break would be nonsense.
        Set<String> wanted = lower(rejection.missing());
        Set<String> unwanted = lower(rejection.extra());
        wanted.remove(WorldPackModId.VALUE);
        unwanted.remove(WorldPackModId.VALUE);

        // A build disagreement stops being one the moment the mod is not installed any more.
        //
        // Those ids are remembered across restarts on purpose - see JoinNotes, where they are the
        // answer to a rejection that reverses direction every other attempt - and the fact they
        // record is "both sides have this mod, at different builds". Uninstall the mod and that
        // sentence is false: what is left is an ordinary missing mod, and the ordinary answer is to
        // fetch it. Left alone, the note would instead suppress the download of a mod the player no
        // longer has, forever, which is the note outliving the thing it was about.
        //
        // Asked of the folder rather than of the note, because the folder is where the truth is.
        for (String id : lower(rejection.versions())) {
            if (id.equals(WorldPackModId.VALUE)) continue;
            if (unwanted.contains(id) || wanted.contains(id)) continue;
            boolean here = jars.stream().anyMatch(jar -> jar.provides(id));
            if (!here) wanted.add(id);
        }

        if (wanted.isEmpty() && unwanted.isEmpty()) {
            // Nothing to add and nothing to take away, but not nothing to say: see JoinNotes, which
            // is where an id ends up once it has been named in both directions.
            return rejection.versions().isEmpty() ? NOTHING
                    : new Offer(Tier.VERSION_CLASH, null, List.of(), List.of(), List.of());
        }

        Map<String, String> versions = Versions.byModId(serverVersions);

        // Tier 1 for a rejection that is only about mods coming off. Skipped entirely for years,
        // for the reason set out just below, and that was too blunt: a player who had made a pack
        // for exactly this server was told to build a second one, because the server named nothing
        // to add.
        //
        // The test is strict enough that the vanilla trap cannot spring. A pack qualifies only if
        // it is what tier 2 would have built - it names none of the mods going, and it names every
        // mod running now that is staying. An empty pack fails the second half on the first jar,
        // and so does any pack that happens to omit something unrelated. When one does qualify it
        // beats building: it is saved, it is named, and it has its own world and configs.
        if (wanted.isEmpty() && !unwanted.isEmpty()) {
            Set<String> going = new LinkedHashSet<>(unwanted);
            going.addAll(lower(collateral(rejection, jars)));
            Set<String> keeping = new LinkedHashSet<>();
            for (ModJar jar : jars) {
                if (!jar.enabled()) continue;
                for (String id : jar.modIds()) {
                    String low = id.toLowerCase(Locale.ROOT);
                    if (!going.contains(low)) keeping.add(low);
                }
            }
            for (LoadoutProfile pack : packs) {
                if (alreadyRunning(pack, jars)) continue;
                Set<String> named = lower(pack.enabledMods);
                if (named.stream().anyMatch(going::contains)) continue;
                if (!named.containsAll(keeping)) continue;
                return new Offer(Tier.SWITCH_TO_PACK, pack, List.of(), List.of(),
                        new ArrayList<>(unwanted));
            }
        }

        // Tier 1, but only when there is something to add. With nothing to add, every pack that
        // happens to omit the offending mods "qualifies" - an empty vanilla pack most of all - and
        // offering to switch a player to vanilla in order to drop three mods is a worse answer than
        // the minimal edit tier 2 makes. Checked against what a pack *names*, not against what is
        // enabled right now: a pack is a statement of intent, and switching to it is what makes it
        // true.
        if (!wanted.isEmpty()) {
            for (LoadoutProfile pack : packs) {
                if (alreadyRunning(pack, jars)) continue;
                Set<String> named = lower(pack.enabledMods);
                if (!named.containsAll(wanted)) continue;
                if (named.stream().anyMatch(unwanted::contains)) continue;
                // Naming the id is not enough when the server named a version too. Two jars can
                // provide one id, the pack settles on exactly one of them, and a pack that settles
                // on the wrong one is not a pack that gets onto this server - it is the crash this
                // whole path exists to stop, arrived at by the cheapest tier.
                if (!settlesOnRightVersions(pack, jars, wanted, versions)) continue;
                return new Offer(Tier.SWITCH_TO_PACK, pack, new ArrayList<>(wanted), List.of(),
                        new ArrayList<>(unwanted));
            }
        }

        // Tier 2 or 3, decided by what is actually on disk. A parked jar counts: parked is a state,
        // not an absence, and turning one back on costs nothing and downloads nothing.
        List<String> have = new ArrayList<>();
        List<String> absent = new ArrayList<>();
        for (String id : wanted) {
            if (jarProviding(id, versions.get(id), jars) != null) have.add(id);
            else absent.add(id);
        }

        // Anything still missing might not be missing at all. Dropped from the answer entirely
        // rather than moved to `have`: a mod inside somebody else's jar cannot be switched on or
        // off, so there is nothing for a pack to say about it.
        absent.removeAll(carried(jars, absent));

        return new Offer(absent.isEmpty() ? Tier.BUILD_FROM_DISK : Tier.NEEDS_DOWNLOAD, null,
                have, absent, new ArrayList<>(unwanted));
    }

    /**
     * Whether this pack is what the game is running already.
     *
     * <p>Offering it is never an answer. The server has just refused this mod set, so a button
     * saying "switch to 'Pack' and restart" for the pack already loaded costs a restart and lands
     * the player back on the same rejection. It looked plausible only because a bug upstream was
     * naming mods the server does have, leaving every pack qualifying - but a guard that cannot
     * fire is the right shape for this whether or not anything upstream is wrong.
     */
    private static boolean alreadyRunning(LoadoutProfile pack, List<ModJar> jars) {
        return LoadoutApplier.matchesDisk(pack, jars);
    }

    /**
     * The jar here that provides {@code id}, at {@code version} when one was asked for.
     *
     * <p>Null when no jar provides the id, and also when one does at some other version - because
     * the wrong version of a library is not the library. Enabled and parked alike: parked is a
     * state, not an absence.
     *
     * <p>With no version asked for, the first jar providing the id, which is what this did before
     * versions were available at all.
     */
    private static ModJar jarProviding(String id, String version, List<ModJar> jars) {
        for (ModJar jar : jars) {
            String declared = declaredVersion(jar, id);
            if (declared == null) continue;
            if (version == null) return jar;
            if (Versions.same(version, declared, jar.enabledFileName())) return jar;
        }
        return null;
    }

    /**
     * Which of these ids are already installed <em>inside</em> another jar.
     *
     * <p>Forge's JarJar lets a mod ship its dependencies in {@code META-INF/jarjar/}, and it loads
     * them as real mods. They are deliberately not part of {@link ModJar#modIds()}, because that
     * list decides which jar owns an id and a popular library embedded in a dozen jars would make
     * all twelve collide over it. But "which jar owns this id" and "is this mod installed" are
     * different questions, and this is the second one.
     *
     * <p>Getting that wrong is not cosmetic, and it is what brought an instance down. A server
     * running TaCZ advertises {@code simplebedrockmodel}, because TaCZ carries 2.2.2 inside itself
     * and Forge loads it. No loose jar here declared that id, so it was called absent and fetched -
     * and a loose 2.0.0 in {@code mods/} takes precedence over the copy inside TaCZ, so TaCZ ended
     * up running against a version that had removed the class it was compiled against. The download
     * created the problem it was meant to solve.
     *
     * <p>Only asked about ids that look absent, and only then, because {@link ModJar#bundled()}
     * opens every nested jar - across a large instance that is the difference between a 114ms scan
     * and a 626ms one. Nothing pays for it unless something is actually missing.
     */
    /**
     * Which of these mod ids are already here, inside somebody else's jar.
     *
     * <p>Public because the join-fix screen has to ask again after a download. See
     * {@code JoinFixScreen#stillMissing}: a mod that ships bundled is fetched by fetching its
     * carrier, and the list of what could not be found is built before the carrier arrives.
     */
    public static Set<String> carriedBy(List<ModJar> jars, List<String> looksAbsent) {
        return carried(jars, looksAbsent);
    }

    private static Set<String> carried(List<ModJar> jars, List<String> looksAbsent) {
        if (looksAbsent.isEmpty()) return Set.of();
        Set<String> looking = new LinkedHashSet<>(looksAbsent);
        Set<String> found = new LinkedHashSet<>();
        for (ModJar jar : jars) {
            // Parked jars count, for the same reason they count in jarProviding: parked is a
            // state and not an absence, and a plan that switches the carrier back on brings what
            // it carries with it. Filtering on enabled() here meant a server advertising a mod
            // that TaCZ carries was told to download it whenever TaCZ happened to be off.
            for (ModEntry inside : jar.bundled()) {
                String id = inside.modId() == null
                        ? null : inside.modId().toLowerCase(Locale.ROOT);
                if (id != null && looking.contains(id)) found.add(id);
            }
            if (found.size() == looking.size()) break;
        }
        return found;
    }

    /**
     * The version this jar declares for one mod id, or null when it does not declare that id.
     *
     * <p>Per entry rather than {@link ModJar#primaryVersion()}: one jar can carry several
     * {@code [[mods]]} blocks at different versions, and the one being asked about is the one that
     * matters.
     */
    private static String declaredVersion(ModJar jar, String id) {
        for (ModEntry mod : jar.mods()) {
            if (mod.modId() != null && mod.modId().equalsIgnoreCase(id)) {
                return mod.version() == null ? "" : mod.version();
            }
        }
        return null;
    }

    /**
     * Whether this jar declares the mod, at a version that is not the one asked for.
     *
     * <p>False for a jar that only carries the mod inside it, as {@link #carried} is: nothing here
     * can swap a nested copy. False too when no version was asked for.
     */
    static boolean isOtherBuild(ModJar jar, String id, String version) {
        if (version == null) return false;
        String declared = declaredVersion(jar, id);
        return declared != null && !Versions.same(version, declared, jar.enabledFileName());
    }

    /**
     * The version of this mod in the folder, the one switched on before any other, or null when no
     * jar declares it. For saying "you have 1.2.9" beside a mod the server runs at 1.3.4.
     */
    public static String versionHere(String id, List<ModJar> jars) {
        String parked = null;
        for (ModJar jar : jars) {
            String declared = declaredVersion(jar, id);
            if (declared == null) continue;
            if (jar.enabled()) return declared;
            if (parked == null) parked = declared;
        }
        return parked;
    }

    /**
     * Whether a mod both sides have is simply at another build on the server, so that the fix is to
     * swap it rather than to switch it off.
     *
     * @param theirs what the server advertised for it, or null when it does not have it
     * @param ours   the version running here
     * @param marker what the mod here advertises about itself. When that is not its own version, the
     *               mod advertises something else - a protocol number, a placeholder - and what the
     *               server sent does not name a build either
     */
    public static boolean differsByBuild(String theirs, String ours, String marker) {
        return theirs != null && !theirs.isBlank() && ours != null && ours.equals(marker)
                && !theirs.equals(ours);
    }

    /**
     * Whether switching to this pack would actually run the versions the server named.
     *
     * <p>Asked of {@link LoadoutApplier#resolve}, not of the pack's id list, because the id list
     * cannot answer it: the pack names {@code simplebedrockmodel} and two jars provide it, and
     * which one gets switched on is decided by the pin-then-newest rule inside the applier. Asking
     * anything else here would be asking a different question from the one the next launch answers.
     */
    private static boolean settlesOnRightVersions(LoadoutProfile pack, List<ModJar> jars,
                                                  Set<String> wanted,
                                                  Map<String, String> versions) {
        if (versions.isEmpty()) return true;
        java.util.Collection<ModJar> on = null;
        for (String id : wanted) {
            String version = versions.get(id);
            if (version == null) continue;
            if (on == null) on = LoadoutApplier.resolve(pack, jars);
            if (jarProviding(id, version, new ArrayList<>(on)) == null) return false;
        }
        return true;
    }

    /**
     * Mods that have to come off as well, because they only work with something that is going.
     *
     * <p>Separate from the rejection, and it is not the server's opinion: the server refused
     * {@code tacz}, and it is this instance's own business that {@code recruitstacz} mixes into
     * TaCZ's classes and dies without them. See {@link MixinLinks} for how that is found and why
     * {@code mods.toml} cannot answer it.
     *
     * <h2>Two ways a mod can be broken by another one leaving</h2>
     *
     * <p>{@link MixinLinks} finds the silent kind - a mixin into another mod's classes, which no
     * manifest mentions. The loud kind is a mod that simply <b>says</b> it needs the mod that is
     * going, and for a long time this did not look at that at all, because the loud kind used to
     * announce itself: FML refuses to start with a required dependency missing, so the player got
     * an error naming both mods.
     *
     * <p>It stopped announcing itself the moment {@code LoadoutApplier.resolve} started keeping the
     * required dependencies of enabled mods switched on - which it does so that a pack cannot
     * disable something its own mods need. The two rules then cancelled out exactly:
     *
     * <ol>
     *   <li>the server has no {@code corgilib}, so the fix takes it off;</li>
     *   <li>Oh The Biomes We've Gone stays on, because it has no network channel and mixes into
     *       nothing, so neither the rejection nor {@link MixinLinks} names it;</li>
     *   <li>it declares {@code corgilib} required, so resolve switches corgilib back on;</li>
     *   <li>the join fails on {@code corgilib} again, with the same screen, forever.</li>
     * </ol>
     *
     * <p>So declared requirements are followed too, and transitively: if taking {@code corgilib}
     * off takes Biomes We've Gone off, anything that needed <em>that</em> goes as well. A
     * {@code side = "SERVER"} requirement is ignored - it cannot break a client, and this whole
     * path is a client trying to join.
     *
     * <p>Asked by both {@link #buildFor} and the screen, so what is removed and what is listed as
     * being removed cannot disagree.
     */
    public static List<String> collateral(Rejection rejection, List<ModJar> jars) {
        Set<String> going = lower(rejection.extra());
        going.remove(WorldPackModId.VALUE);
        if (going.isEmpty()) return List.of();

        Set<String> extra = new LinkedHashSet<>(MixinLinks.brokenBy(going, jars));
        Set<String> gone = new LinkedHashSet<>(going);
        for (String id : extra) gone.add(id.toLowerCase(Locale.ROOT));

        // A fixed point rather than one pass: a mod that goes now may be the reason the next one
        // has to. Bounded by the number of jars, since every round adds at least one id or stops.
        boolean again = true;
        while (again) {
            again = false;
            for (ModJar jar : jars) {
                if (!jar.enabled()) continue;
                // Never a library or the loader itself. Those are not the player's to lose over a
                // join, and resolve would keep them on anyway.
                if (LoadoutApplier.isProtected(jar)) continue;
                List<String> ids = jar.modIds();
                if (ids.stream().anyMatch(id -> gone.contains(id.toLowerCase(Locale.ROOT)))) {
                    continue;
                }
                if (!needsSomethingGoing(jar, gone)) continue;
                for (String id : ids) {
                    String low = id.toLowerCase(Locale.ROOT);
                    if (gone.add(low) && !going.contains(low)) extra.add(low);
                }
                again = true;
            }
        }
        return new ArrayList<>(extra);
    }

    /** Whether this jar declares a requirement, binding on a client, on a mod that is going. */
    private static boolean needsSomethingGoing(ModJar jar, Set<String> gone) {
        for (ModEntry mod : jar.mods()) {
            for (ModDependency dep : mod.dependencies()) {
                if (!dep.mandatory()) continue;
                // A server-side requirement cannot stop a client starting.
                if ("SERVER".equalsIgnoreCase(dep.side())) continue;
                String id = dep.modId();
                if (id != null && gone.contains(id.toLowerCase(Locale.ROOT))) return true;
            }
        }
        return false;
    }

    /**
     * A pack that would get onto that server, built out of this instance as it stands.
     *
     * <p>An <b>edit of what is running</b>, not a fresh minimal set. Start from the jars that are
     * enabled right now, take out the ones the server refused, put in the ones it wants, and keep
     * whatever is protected. Anything else the player had on — their shaders, their minimap, the
     * client-only mods no server ever sees — stays on, because a fix for one join has no business
     * stripping an instance back to the bone.
     *
     * <p>Protected mods survive even a rejection naming them. A pack that parks the loader is a
     * pack that does not boot, and a player who cannot start the game is worse off than a player
     * who cannot join one server.
     *
     * <p>{@link #collateral} mods come off too. Removing a mod that another mod silently depends on
     * is how the first two attempts at this produced instances that crashed on the next launch, and
     * both times the pack was exactly what it had been asked for.
     *
     * <p>Not saved by whoever calls this. The screen offers to keep it as a separate, deliberate
     * press.
     */
    public static LoadoutProfile buildFor(String name, Rejection rejection, List<ModJar> jars) {
        return buildFor(name, rejection, jars, Map.of());
    }

    /**
     * The same, pinning the versions the server named.
     *
     * <p>Without the pin the pack names an id and the applier picks the newest jar providing it,
     * which is exactly the jar that does not work: a player who has just downloaded 1.4.0 because
     * the server asked for it still has 2.0.0 sitting in the folder, and newest-wins hands the next
     * launch 2.0.0 again. The download would have been for nothing and the crash identical.
     *
     * @param serverVersions mod id to the version a server advertised; empty pins nothing
     */
    public static LoadoutProfile buildFor(String name, Rejection rejection, List<ModJar> jars,
                                          Map<String, String> serverVersions) {
        LoadoutProfile pack = new LoadoutProfile(name);
        pack.description = "Built to join a server.";

        Set<String> unwanted = lower(rejection.extra());
        unwanted.remove(WorldPackModId.VALUE);
        // Whatever else would break, taken out in the same pass. A pack that boots is the whole
        // point; one that is minimal and crashes during mixin application is not a pack.
        unwanted.addAll(collateral(rejection, jars));

        // A jar that carries a refused mod inside it is refused too. Create Aeronautics ships as
        // "aeronautics_bundled", an id no server names, with aeronautics, offroad and simulated
        // nested in META-INF/jarjar: turning those three ids off left the outer jar on, it loaded
        // them anyway, and the pack could not start. Its own id goes on the list as well, so
        // nothing below switches it back on as somebody's dependency.
        for (ModJar jar : jars) {
            if (LoadoutApplier.isProtected(jar)) continue;
            boolean carries = jar.bundled().stream()
                    .anyMatch(m -> unwanted.contains(m.modId().toLowerCase(Locale.ROOT)));
            if (carries) unwanted.addAll(lower(jar.modIds()));
        }

        for (ModJar jar : jars) {
            boolean refused = jar.modIds().stream()
                    .anyMatch(id -> unwanted.contains(id.toLowerCase(Locale.ROOT)));
            if (LoadoutApplier.isProtected(jar) || (jar.enabled() && !refused)) {
                pack.enabledMods.addAll(jar.modIds());
            }
            // The build that is running, not only the mod. A folder shared by several packs holds
            // several builds of one mod, and newest-wins swapped twenty of them in one go: a pack
            // meant to be "what you run now, minus these" asked for a NeoForge nobody had
            // installed. Only for a mod with more than one build here, so the pack stays readable.
            if (jar.enabled() && !refused && jars.stream().anyMatch(other -> other != jar
                    && other.modIds().stream().anyMatch(jar.modIds()::contains))) {
                pack.pin(jar);
            }
            // A starter jar (Essential) that no pack has decided about counts as on. Here it is a
            // decision: it is off now, so it stays off.
            if (!jar.enabled() && jar.modIds().stream().anyMatch(ModFolderScanner::isStarterId)
                    && jars.stream().noneMatch(other -> other.enabled()
                    && other.modIds().stream().anyMatch(jar.modIds()::contains))) {
                pack.set(jar, false);
            }
        }

        Set<String> wanted = lower(rejection.missing());
        wanted.remove(WorldPackModId.VALUE);
        // A mod carried inside another jar is already running and no jar here can be toggled to
        // provide it, so naming it in a pack says nothing. See carried().
        wanted.removeAll(carried(jars, new ArrayList<>(wanted)));
        pack.enabledMods.addAll(wanted);

        // Everything the chosen set cannot start without, whether or not it is enabled today.
        // Last, so it sees the downloads as well as what was already on.
        addRequiredDependencies(pack, jars, unwanted);
        // And then the ones no manifest admits to, read out of the code itself.
        addUndeclaredDependencies(pack, jars, unwanted);

        // Pinned by file name, which is what a pin is; see LoadoutProfile.pin. Only for ids the
        // server actually named a version for, so a fix built from a loader rejection screen pins
        // nothing and behaves as it always did.
        Map<String, String> versions = Versions.byModId(serverVersions);
        for (String id : wanted) {
            String version = versions.get(id);
            if (version == null) continue;
            ModJar match = jarProviding(id, version, jars);
            if (match != null) pack.pin(match);
        }
        return pack;
    }

    /**
     * Turns on whatever the pack's own mods cannot run without.
     *
     * <p><b>The case.</b> A player downloads the mod a server asked for; it needs geckolib; geckolib
     * is sitting in {@code mods/} disabled from some earlier pack. Every rule above says to leave it
     * alone - the server never named it, and it is not enabled right now, and those were the only
     * two ways into this pack. So the next launch loads a mod whose dependency was never turned on
     * and dies before the title screen, having just been told the problem was solved.
     *
     * <p>Only what is already on this computer. A dependency nobody has is a download, which is a
     * different screen and a different decision; this is about a jar the player has and does not
     * know they need.
     *
     * <p>Only {@code REQUIRED}. Optional dependencies are a hint about load order and turning them
     * on would be a fix quietly installing mods nobody asked for.
     *
     * <p><b>Never a mod the server refused.</b> That set is the whole reason this pack exists, and
     * adding one back through the side door would build a pack that cannot join the server it was
     * built to join - trading a crash for a rejection, which is not a trade.
     *
     * <p>To a fixed point, because a dependency has dependencies. Bounded by the jar count rather
     * than trusted to terminate: a cycle through two mods that require each other is legal in a
     * manifest and would otherwise spin here forever.
     */
    private static void addRequiredDependencies(LoadoutProfile pack, List<ModJar> jars,
                                                Set<String> unwanted) {
        Set<String> have = lower(pack.enabledMods);
        for (int pass = 0; pass <= jars.size(); pass++) {
            Set<String> missing = new LinkedHashSet<>();
            for (ModJar jar : jars) {
                // Only the jars this pack actually turns on get a say in what else it needs.
                if (jar.modIds().stream().noneMatch(id -> have.contains(id.toLowerCase(Locale.ROOT)))) {
                    continue;
                }
                for (ModEntry entry : jar.mods()) {
                    for (ModDependency dep : entry.dependencies()) {
                        if (dep.kind() != ModDependency.Kind.REQUIRED) continue;
                        String id = dep.modId() == null ? "" : dep.modId().toLowerCase(Locale.ROOT);
                        // The loader and the game are not jars and can never be enabled.
                        if (id.isBlank() || NOT_A_JAR.contains(id)) continue;
                        if (have.contains(id) || unwanted.contains(id)) continue;
                        missing.add(id);
                    }
                }
            }
            if (missing.isEmpty()) return;

            boolean grew = false;
            for (String id : missing) {
                for (ModJar jar : jars) {
                    // provides(), not modIds(): a jar carrying the dependency inside it satisfies
                    // the requirement just as well, and enabling that jar is how you get it.
                    if (!jar.provides(id)) continue;
                    if (forAnotherLoader(jar)) continue;
                    if (jar.modIds().stream()
                            .anyMatch(o -> unwanted.contains(o.toLowerCase(Locale.ROOT)))) {
                        // The only jar that could provide it is one the server turned away. Left
                        // for the screen to report rather than silently resolved either way.
                        continue;
                    }
                    for (String own : jar.modIds()) {
                        grew |= have.add(own.toLowerCase(Locale.ROOT));
                        pack.enabledMods.add(own);
                    }
                    break;
                }
            }
            // Nothing on disk can satisfy what is left, so another pass would find the same list.
            if (!grew) return;
        }
    }

    /**
     * Turns on parked jars that the pack's own mods call into without ever declaring them.
     *
     * <p><b>The case, and it is not rare.</b> Creeper Overhaul's manifest declares geckolib and
     * resourcefulconfig. Its code calls {@code com.teamresourceful.resourcefullib}, and Resourceful
     * Lib was parked. {@link #addRequiredDependencies} cannot help - it believes manifests, and this
     * manifest is simply missing a line. The pack was correct by every rule available to it and the
     * client died in mod construction on a class that was sitting in {@code mods/} switched off.
     *
     * <p>See {@link MixinLinks#undeclared} for how the answer is got and what it costs. Two rounds,
     * because a jar switched on here can call into a third that is also parked, and no more than
     * that: the chains this catches are libraries, and libraries are not stacked deep.
     *
     * <p>Never a mod the server refused, for the same reason nothing else here adds one back.
     */
    private static void addUndeclaredDependencies(LoadoutProfile pack, List<ModJar> jars,
                                                  Set<String> unwanted) {
        for (int round = 0; round < 2; round++) {
            java.util.Collection<ModJar> running = LoadoutApplier.resolve(pack, jars);
            // Only what this build switches on: a jar enabled on disk is running now, so it
            // evidently starts without anything that is parked. See MixinLinks.undeclared.
            List<ModJar> arriving = new ArrayList<>();
            for (ModJar jar : running) if (!jar.enabled()) arriving.add(jar);
            if (arriving.isEmpty()) return;
            List<String> found = MixinLinks.undeclared(running, arriving, jars);
            boolean grew = false;
            for (String id : found) {
                if (unwanted.contains(id) || NOT_A_JAR.contains(id)) continue;
                if (pack.enabledMods.stream().anyMatch(have -> have.equalsIgnoreCase(id))) continue;
                pack.enabledMods.add(id);
                grew = true;
                com.example.worldpack.WorldPackMod.LOGGER.info(
                        "Turning on '{}': something this pack runs calls its code, though no "
                                + "manifest here says it is a dependency.", id);
            }
            if (!grew) return;
        }
    }

    /** Dependency ids that name the platform rather than a jar in {@code mods/}. */
    /**
     * Whether a jar in this folder is built for the other loader.
     *
     * <h2>Why a dependency can be sitting right there and still not be the answer</h2>
     *
     * <p>A mods folder collects jars, and not all of them are for this game. WorldPack itself puts
     * them there - a jar copied from the instance next door, a download that turned out to be the
     * wrong build - and a player's folder collects them the ordinary way, by having been a different
     * pack once. All of it is parked and harmless until something goes looking for a mod id.
     *
     * <p>Then it is not harmless. Vista needed {@code moonlight}; a Forge 1.20.1 moonlight was in
     * the folder; the id matched, so it was switched on, and the game refused to start with
     * <i>needs moonlight [1.21-3.3.1,), but you have 1.20-2.16.14</i>. That is worse than the
     * missing mod it replaced: a mod that is absent gets downloaded, and a mod that is present but
     * wrong just fails.
     *
     * <p>Asked of the jar rather than of its file name. A mod that requires the loader this game is
     * not running said so itself, in its manifest, and that is a fact rather than a guess about what
     * {@code -forge-} in a file name means. Nothing else is judged here - a jar that names no loader
     * is left alone - because the point is only to stop the folder from answering a question with
     * something that cannot possibly be the answer.
     */
    private static boolean forAnotherLoader(ModJar jar) {
        PackTransfer.Platform now = PackTransfer.Platform.current();
        String running = now == null || now.loader() == null ? ""
                : now.loader().toLowerCase(Locale.ROOT);
        if (running.isEmpty()) return false;
        for (ModEntry mod : jar.mods()) {
            for (ModDependency dep : mod.dependencies()) {
                if (dep.kind() != ModDependency.Kind.REQUIRED) continue;
                String on = dep.modId() == null ? "" : dep.modId().toLowerCase(Locale.ROOT);
                if (LOADER_IDS.contains(on) && !on.equals(running)) return true;
            }
        }
        return false;
    }

    /** Mod ids that are a loader rather than a mod. Requiring one is a jar naming its game. */
    private static final Set<String> LOADER_IDS =
            Set.of("forge", "neoforge", "fabricloader", "fabric", "quilt_loader", "quilt");

    private static final Set<String> NOT_A_JAR =
            Set.of("minecraft", "forge", "neoforge", "fml", "java");

    /**
     * The hashes of jars this instance already has, so a download can skip them.
     *
     * <p>Worth doing before asking Modrinth anything: the fastest request is the one not made, and
     * a player joining a second server built on the same base usually has most of it.
     */
    public static List<String> hashesOnDisk(Path gameDir, List<ModJar> jars) {
        List<String> out = new ArrayList<>();
        for (ModJar jar : jars) {
            String sha1 = PackTransfer.sha1(jar.path());
            if (sha1 != null && !sha1.isBlank()) out.add(sha1);
        }
        return out;
    }

    private static Set<String> lower(Iterable<String> ids) {
        Set<String> out = new LinkedHashSet<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) out.add(id.trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /**
     * Our own mod id, without naming {@code WorldPackMod} from {@code core}.
     *
     * <p>{@code core} is the half that does not know which side it is on and does not reach for the
     * mod class; this keeps that true for the sake of one string.
     */
    private static final class WorldPackModId {
        private static final String VALUE = "worldpack";
    }
}
