package com.example.worldpack.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Whether a jar in {@code mods/} looks like it belongs on a client only.
 *
 * <h2>Why this exists</h2>
 *
 * <p>A client-only mod in a dedicated server's {@code mods/} is a crash at boot, and a
 * {@code .worldpack} exported from a client is full of them — Embeddium, shaders, minimaps. Parking
 * one is nothing new: it is the jar rename WorldPack already does. Knowing <em>which</em> is the
 * whole problem, and it is a problem about evidence rather than about code.
 *
 * <h2>Knowing versus guessing, and why the wording matters</h2>
 *
 * <p>These verdicts are deliberately not a boolean. A mod that <b>says</b> it is client-only is a
 * fact; a mod that merely looks like one is a guess, and presenting the two the same way is how an
 * operator ends up parking a mod their server needed. So:
 *
 * <ul>
 *   <li>{@link Verdict#CLIENT_DECLARED} — the mod said so. Act on it.</li>
 *   <li>{@link Verdict#CLIENT_LIKELY} — every dependency it declares is client-side and none is
 *       two-sided. Strong, and still a guess. Offer it, never apply it silently.</li>
 *   <li>{@link Verdict#TWO_SIDED_DECLARED} — it declares a dependency that applies to a server, so
 *       it expects to run on one.</li>
 *   <li>{@link Verdict#UNKNOWN} — no evidence either way. <b>Never render this as "server-safe".</b>
 *       Absence of a declaration proves nothing, and most mods declare nothing.</li>
 * </ul>
 *
 * <h2>Measured against real modpacks, which is why tier 2 is not what it was going to be</h2>
 *
 * <p>Across 573 real 1.20.1 jars, exactly <b>six</b> declared {@code clientSideOnly}. Tier 1 alone
 * is therefore almost useless on its own — and notably it misses Embeddium, which is the mod anybody
 * would name first.
 *
 * <p>The obvious tier 2, "a mixin config with only a client block", was written, measured, and
 * <b>thrown away</b>: it flagged 63 of those jars including Jade, Psi, CodeChickenLib and
 * HostileNeuralNetworks, none of which are client-only. Plenty of two-sided mods simply have no
 * server-side mixins. It is a false-positive machine and it would have taught operators to ignore
 * the warning.
 *
 * <p>What replaced it is the dependency sides, which mods declare far more often and much more
 * honestly: on the same corpus it flagged 16 of 573 and 18 of 244, and the only arguable one was
 * AppleSkin — which does declare its single dependency as {@code side="CLIENT"}, so the report is
 * repeating what the mod says rather than inventing anything. Critically it does not flag JEI, and
 * it does catch Embeddium and Sodium.
 *
 * <h2>What this cannot do</h2>
 *
 * <p>It reads what is declared. A mod that declares nothing is invisible to it, and no amount of
 * cleverness here changes that — the only fully reliable tier is the one that observes rather than
 * predicts: boot the server, read the crash, park the mod it names, remember it.
 */
public final class ClientSide {

    /** How much is actually known about a jar's side. */
    public enum Verdict {
        /** The mod declares itself client-only. This is the loader's own answer. */
        CLIENT_DECLARED,
        /** Every dependency it declares is client-side, and none is two-sided. */
        CLIENT_LIKELY,
        /** It declares a dependency that applies on a server, so it expects to run on one. */
        TWO_SIDED_DECLARED,
        /** Nothing is declared. Not the same as safe. */
        UNKNOWN
    }

    /** A verdict and the sentence explaining how it was reached. */
    public record Answer(Verdict verdict, String because) {

        /** Whether this is worth putting in front of an operator as "probably do not ship this". */
        public boolean suspect() {
            return verdict == Verdict.CLIENT_DECLARED || verdict == Verdict.CLIENT_LIKELY;
        }

        /** Whether it is certain enough to act on without asking. */
        public boolean certain() {
            return verdict == Verdict.CLIENT_DECLARED;
        }
    }

    private static final Answer NO_EVIDENCE = new Answer(Verdict.UNKNOWN,
            "declares nothing about which side it runs on");

    private ClientSide() {
    }

    /**
     * Reads a jar's own declarations. Nothing here opens a file — it is all already parsed.
     *
     * <p>A jar with no {@code mods.toml} at all is {@link Verdict#UNKNOWN} rather than anything
     * stronger. Those are libraries and language providers, and they are exactly the jars that must
     * never be parked for looking unclaimed.
     */
    public static Answer of(ModJar jar) {
        if (jar.clientSideOnly()) {
            return new Answer(Verdict.CLIENT_DECLARED, "declares clientSideOnly = true");
        }
        if (jar.mods().isEmpty()) return NO_EVIDENCE;

        int client = 0;
        int both = 0;
        List<String> twoSided = new ArrayList<>();
        for (ModEntry entry : jar.mods()) {
            for (ModDependency dep : entry.dependencies()) {
                String side = dep.side() == null ? "" : dep.side().trim().toUpperCase(
                        java.util.Locale.ROOT);
                if (side.equals("CLIENT")) {
                    client++;
                } else if (side.equals("BOTH") || side.equals("SERVER")) {
                    both++;
                    if (twoSided.size() < 3) twoSided.add(dep.modId());
                }
            }
        }

        if (both > 0) {
            return new Answer(Verdict.TWO_SIDED_DECLARED,
                    "needs " + String.join(", ", twoSided) + " on a server too");
        }
        if (client > 0) {
            return new Answer(Verdict.CLIENT_LIKELY, "every dependency it declares ("
                    + client + ") is client-side, and none is two-sided");
        }
        return NO_EVIDENCE;
    }

    /**
     * Every jar worth warning about, in the order an operator should read them.
     *
     * <p>Protected jars are left out. A jar WorldPack may never park is not a decision anybody has
     * to make, and listing it as a problem only makes the real ones harder to see.
     */
    public static List<ModJar> suspects(List<ModJar> jars) {
        List<ModJar> out = new ArrayList<>();
        for (ModJar jar : jars) {
            if (LoadoutApplier.isProtected(jar)) continue;
            if (of(jar).suspect()) out.add(jar);
        }
        out.sort((a, b) -> {
            boolean ac = of(a).certain();
            boolean bc = of(b).certain();
            // Declared before likely, so the ones that are facts are read first.
            if (ac != bc) return ac ? -1 : 1;
            return a.fileName().compareToIgnoreCase(b.fileName());
        });
        return out;
    }
}
