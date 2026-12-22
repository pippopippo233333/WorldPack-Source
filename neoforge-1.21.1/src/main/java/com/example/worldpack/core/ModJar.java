package com.example.worldpack.core;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * A jar in the mods folder, together with everything its {@code mods.toml} declares.
 *
 * <p>{@link #fileName()} is always the <em>enabled</em> name (no {@code .disabled} suffix) so that
 * a jar keeps one identity whichever state it is in.
 *
 * @param logoFile the {@code logoFile} from mods.toml — a path <em>inside the jar</em>, not on disk,
 *                 and blank when the author declared none. This is the same image Forge's own mod
 *                 list shows, so a mod that has a logo anywhere already has it here.
 * @param bundledSource mods carried <em>inside</em> this jar by Forge's JarJar, in
 *                 {@code META-INF/jarjar/}, read only when something asks.
 *                 Forge loads these as real mods, so anything asking "is this mod installed?" has to
 *                 count them — Effortless Building ships Flywheel and Ponder that way, and without
 *                 this the mod screen reported both as absent while the game ran them perfectly.
 *                 Deliberately <b>not</b> part of {@link #modIds()}: see {@link #provides}.
 */
public record ModJar(Path path, String fileName, boolean enabled, List<ModEntry> mods, boolean readable,
                     String logoFile, boolean clientSideOnly,
                     Supplier<List<ModEntry>> bundledSource) {

    // clientSideOnly is a FILE-level key in mods.toml, not a per-mod one - it sits beside modLoader
    // rather than inside [[mods]] - which is why it lives on the jar and not on ModEntry. Forge
    // 1.20.1 reads it in ModFileInfo and turns it into the __FORGE_clientSideOnly file property.
    //
    // NeoForge 1.21.1 has no equivalent key at all: a mod's own dist lives only in the
    // @Mod(dist = ...) annotation, which cannot be read without opening class files, and not at all
    // for a jar the loader has not loaded. So on that tree this is always false and ClientSide falls
    // back to the dependency sides. Documented in ClientSide rather than worked around here.

    /**
     * Mods this jar carries inside itself, read the first time they are wanted.
     *
     * <p>Deferred because finding them means opening every nested jar, and across a 519-jar instance
     * that is the difference between a 114ms scan and a 626ms one. Only the dependency checks ask -
     * the pack list, which is what opens when someone presses Singleplayer, never does - so the cost
     * belongs to the screen that needs the answer rather than to every screen that does not.
     */
    public List<ModEntry> bundled() {
        return bundledSource.get();
    }

    /**
     * Every mod id this jar <em>declares</em>. Toggling the jar toggles all of them together.
     *
     * <p>Bundled mods are excluded on purpose. This list is what decides jar ownership of an id, and
     * a popular library gets embedded in a dozen unrelated jars — counting those would make every
     * one of them collide over it, and the one-jar-per-id rule would switch all but one of them off.
     */
    public List<String> modIds() {
        return mods.stream().map(ModEntry::modId).collect(Collectors.toList());
    }

    /**
     * The ids that decide which jar owns what, for the one-jar-per-id rule.
     *
     * <p>Normally exactly {@link #modIds()}. The exception is a jar that declares nothing of its
     * own: Kotlin For Forge ships as a wrapper whose only {@code mods.toml} lives inside
     * {@code META-INF/jarjar/}, so it declared no id, counted as an unclaimable library, and two
     * versions of it sat in the mods folder both marked "always on". Forge will not start with the
     * same mod twice, and nothing in the pack list could be clicked to fix it, because a pack
     * cannot name an id no jar appears to declare.
     *
     * <p>Bundled ids are still kept out of {@link #modIds()} for every jar that declares its own.
     * A popular library gets embedded in a dozen unrelated jars, and counting those would make all
     * of them collide over it. Falling back to bundled ids <em>only</em> when the jar declares none
     * is narrow enough to be safe: such a jar is a wrapper around what it carries, and what it
     * carries is its identity.
     */
    public List<String> identityIds() {
        if (!mods.isEmpty()) return modIds();
        return bundled().stream().map(ModEntry::modId).distinct().collect(Collectors.toList());
    }

    /**
     * The first declared mod's version, which is what "newest jar wins" is decided on.
     *
     * <p>Falls back to what the jar carries for the same reason {@link #identityIds()} does —
     * otherwise two wrapper jars compare as equal and the choice between them comes down to which
     * file name sorts first, which is how 4.11.0 beats 4.12.0.
     */
    public String primaryVersion() {
        if (!mods.isEmpty()) return mods.get(0).version();
        List<ModEntry> inside = bundled();
        return inside.isEmpty() ? "" : inside.get(0).version();
    }

    /** File name without {@code .disabled}, so a jar compares the same whichever state it is in. */
    public String enabledFileName() {
        return fileName.endsWith(com.example.worldpack.loader.PendingPlan.DISABLED_SUFFIX)
                ? fileName.substring(0,
                        fileName.length() - com.example.worldpack.loader.PendingPlan.DISABLED_SUFFIX.length())
                : fileName;
    }

    public String label() {
        if (mods.isEmpty()) return fileName;
        String first = mods.get(0).label();
        return mods.size() == 1 ? first : first + " (+" + (mods.size() - 1) + ")";
    }

    public String primaryId() {
        return mods.isEmpty() ? fileName : mods.get(0).modId();
    }

    /**
     * Whether this jar puts that mod id into the game, by declaring it or by carrying it.
     *
     * <p>This is the "is it installed?" question, and the answer includes bundled mods — unlike
     * {@link #modIds()}, which answers "what does this jar own?".
     */
    public boolean provides(String modId) {
        // Declared first, and short-circuiting: most questions are answered without ever opening
        // the jar again.
        return mods.stream().anyMatch(m -> m.modId().equals(modId))
                || bundled().stream().anyMatch(m -> m.modId().equals(modId));
    }

    /** The declared or bundled entry for that id, for version checks. */
    public java.util.Optional<ModEntry> entryFor(String modId) {
        return java.util.stream.Stream.concat(mods.stream(), bundled().stream())
                .filter(m -> m.modId().equals(modId)).findFirst();
    }
}
