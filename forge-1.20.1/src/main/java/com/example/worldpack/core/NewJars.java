package com.example.worldpack.core;

import com.example.worldpack.loader.JarLedger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The mod's half of {@link JarLedger}: it decides what is known, and notices what is not.
 *
 * <p>The split is deliberate and is the whole design. {@link JarLedger} runs in the agent, on a bare
 * classpath, and can only compare strings; this class runs in the game with the real scanner and the
 * real pack files, so it is the one that produces those strings. Everything clever lives here and
 * nothing clever lives in the premain.
 *
 * <h2>Why a jar arriving on its own is worth catching</h2>
 *
 * <p>A pack switch is the only path WorldPack watches. Stopping a server, dropping a jar into
 * {@code mods/} and starting it again goes past all of it: no plan is written, so the agent has
 * nothing to apply and the loader simply loads whatever is enabled. On a dedicated server that is
 * how a client-only jar gets in, and the result is a crash at boot naming a mod nobody chose to
 * install there.
 *
 * <p>So the rule is: a jar WorldPack has never seen does not get to load until somebody says so.
 * Not deleted, not edited - renamed to {@code .jar.disabled}, which is the same reversible thing a
 * pack switch does.
 */
public final class NewJars {

    private NewJars() {
    }

    /**
     * Jars that are enabled right now and that WorldPack has no record of ever seeing.
     *
     * <p>Mirrors the agent's rule with better information: the same three exemptions, but decided
     * from parsed manifests rather than a line scan.
     *
     * @return empty when there is no ledger yet - a first run has no baseline, and treating an
     *         entire modpack as newly arrived is the one outcome worth designing around
     */
    public static List<ModJar> unknown(Path gameDir, List<ModJar> jars) {
        JarLedger.Ledger ledger = JarLedger.read(gameDir);
        if (ledger == null) return List.of();

        List<ModJar> out = new ArrayList<>();
        for (ModJar jar : jars) {
            if (!jar.enabled()) continue;
            if (ledger.knows(jar.fileName())) continue;
            // No mod manifest: a library or a language provider. It declares no id, so an id rule
            // would catch every one of them, and a modpack missing its Kotlin provider fails in a
            // way nobody traces back to here.
            if (jar.mods().isEmpty()) continue;
            // A new file name for a mod id already on record is an update, not an arrival. Asked
            // before isProtected, which reads a config: cheaper, and it means the commonest new
            // file name of all - this mod's own jar, one version later - never asks the question.
            boolean known = false;
            for (String id : jar.modIds()) {
                if (ledger.modIds().contains(id.toLowerCase(Locale.ROOT))) {
                    known = true;
                    break;
                }
            }
            if (known) continue;
            if (LoadoutApplier.isProtected(jar)) continue;
            out.add(jar);
        }
        return out;
    }

    /**
     * Writes down everything currently on disk, and every mod id any pack names.
     *
     * <p>Called at the end of startup, after anything that wanted to react to a new jar already has.
     * The order matters: this is what makes a jar stop being new, so running it first would mean
     * nothing is ever new.
     *
     * <p>Pack ids are included as well as disk ids so that a pack naming a mod which is temporarily
     * absent does not treat that mod as an intruder when it comes back.
     */
    public static void remember(Path gameDir, boolean park, List<ModJar> jars) {
        List<String> names = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        for (ModJar jar : jars) {
            // The canonical name, so a jar parked today is still recognised when a pack re-enables
            // it tomorrow - ".disabled" is a state, not an identity.
            names.add(jar.fileName().toLowerCase(Locale.ROOT));
            for (String id : jar.modIds()) ids.add(id.toLowerCase(Locale.ROOT));
        }
        for (LoadoutProfile profile : Storage.loadProfiles(gameDir)) {
            for (String id : profile.enabledMods) ids.add(id.toLowerCase(Locale.ROOT));
        }
        JarLedger.write(gameDir, park, names, new ArrayList<>(ids));
        // Getting here at all is the proof the agent waits for: whatever it parked last start, the
        // server came up with it parked. Without this the next start would put those jars back.
        JarLedger.provedStart(gameDir);
    }

    /**
     * Records that a pack now names these mod ids, so the agent stops treating them as arrivals.
     *
     * <p>Called wherever a pack is saved, which is the moment a jar someone added by hand becomes a
     * jar WorldPack was asked for. Without it the answer waits for {@link #remember} at the end of
     * the next start - one start too late, because the agent parks before the mod runs at all.
     *
     * @see JarLedger#rememberIds
     */
    public static void rememberPackIds(Path gameDir, LoadoutProfile profile) {
        JarLedger.rememberIds(gameDir, profile.enabledMods);
    }

    /**
     * Records jars WorldPack has just installed, by name.
     *
     * <p>Called at the moment of the download rather than at the next start, because the whole
     * point is to be earlier than the thing that would park them. See
     * {@link JarLedger#rememberFiles}.
     */
    public static void rememberInstalled(Path gameDir, java.util.Collection<String> fileNames) {
        JarLedger.rememberFiles(gameDir, fileNames);
    }

    /**
     * Jars the agent has stopped trying to park, because doing it once cost a start.
     *
     * <p>Consumed by reading: this is news about something that happened, not a standing condition.
     * The condition it leaves behind is a line in the ledger, and that is permanent.
     *
     * @see JarLedger#unparkIfLastStartNeverCameUp
     */
    public static List<String> keptAfterFailure(Path gameDir) {
        List<String> kept = JarLedger.readKept(gameDir);
        if (!kept.isEmpty()) JarLedger.clearKept(gameDir);
        return kept;
    }

    /**
     * Jars the agent parked at this start and that are still parked.
     *
     * <p>Filtered against the disk rather than trusted, because the note outlives the start that
     * wrote it: an operator who re-enabled one by hand should not keep being told about it.
     */
    public static List<String> parked(Path gameDir) {
        List<String> out = new ArrayList<>();
        for (String name : JarLedger.readParked(gameDir)) {
            Path mods = gameDir.resolve("mods");
            if (!java.nio.file.Files.isRegularFile(mods.resolve(name + ".disabled"))) continue;
            // An enabled copy of the same name sitting beside the disabled one. The mod is running
            // this launch, so reporting it as "disabled before this start rather than loaded" would
            // be flatly untrue - and it is the report that sends an operator looking for a bug in
            // the wrong place. The leftover is what a park plus a manual rename leaves behind.
            if (java.nio.file.Files.isRegularFile(mods.resolve(name))) continue;
            out.add(name);
        }
        return out;
    }

    /**
     * Accepts the parked jars: turns them back on and forgets the notice.
     *
     * <p>They are already in the ledger - {@link #remember} recorded them at the start that parked
     * them - so nothing will park them a second time. This is only the rename, and like every
     * rename in this mod it lands at the next start rather than now.
     *
     * @return the names it turned back on
     */
    public static List<String> adopt(Path gameDir) {
        List<String> done = new ArrayList<>();
        for (String name : parked(gameDir)) {
            if (JarLedger.enable(gameDir, name)) done.add(name);
        }
        JarLedger.clearParked(gameDir);
        return done;
    }
}
