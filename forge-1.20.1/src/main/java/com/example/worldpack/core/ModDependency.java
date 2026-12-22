package com.example.worldpack.core;

import java.util.Locale;

/**
 * One {@code [[dependencies.x]]} entry out of a mod's manifest.
 *
 * <p>The interesting field is {@link Kind}. Forge 1.20.1 wrote {@code mandatory = true/false}, so a
 * dependency was a yes-or-no; NeoForge writes {@code type =} one of four words, and two of those
 * four mean the opposite of a requirement. Both spellings are read, because a mods folder collects
 * jars built for either loader and a misread {@code incompatible} becomes a demand for the very mod
 * the author is refusing to run beside.
 *
 * @param modId        the mod being depended on
 * @param kind         what the author is asking for — see {@link Kind}
 * @param versionRange a Maven range such as {@code [1.14.2.3,)}; empty means every version. On an
 *                     {@link Kind#INCOMPATIBLE} entry this is the range that <em>conflicts</em>,
 *                     not the range that satisfies
 * @param side         {@code BOTH}, {@code CLIENT} or {@code SERVER}
 */
public record ModDependency(String modId, Kind kind, String versionRange, String side) {

    /** What a dependency entry is asking for. */
    public enum Kind {
        /** Must be present, or the game will not start. */
        REQUIRED,
        /** Load after this if it happens to be there. A hint, not a requirement. */
        OPTIONAL,
        /** Must <em>not</em> be present. Usually a fork of the same mod, or the mod it forked from. */
        INCOMPATIBLE,
        /** Works, but the author would rather it were not there. */
        DISCOURAGED;

        /**
         * The kind a manifest is declaring, from whichever of the two spellings it uses.
         *
         * @param type      NeoForge's {@code type}, or null
         * @param mandatory Forge's {@code mandatory}, or null
         */
        public static Kind of(Object type, Object mandatory) {
            if (type instanceof String s) {
                switch (s.toLowerCase(Locale.ROOT)) {
                    case "required":
                        return REQUIRED;
                    case "optional":
                        return OPTIONAL;
                    case "incompatible":
                        return INCOMPATIBLE;
                    case "discouraged":
                        return DISCOURAGED;
                    default:
                        // A word from a newer loader than this build knows about. Treated as a hint
                        // rather than a requirement: guessing REQUIRED here would raise a blocking
                        // error about a mod that is running perfectly well.
                        return OPTIONAL;
                }
            }
            if (mandatory instanceof Boolean b) return b ? REQUIRED : OPTIONAL;
            // Neither key present. Both loaders default a dependency to required.
            return REQUIRED;
        }
    }

    public boolean mandatory() {
        return this.kind == Kind.REQUIRED;
    }

    /**
     * Whether this dependency is one that {@code side} actually has to satisfy.
     *
     * <p>A {@code side="SERVER"} dependency cannot break a client and a {@code side="CLIENT"} one
     * cannot break a server; {@code BOTH}, which is the default and by far the common case, binds
     * everywhere. Getting this backwards does not fail loudly - it silently checks the wrong half of
     * the manifest and reports nothing, which is worse than not checking at all, because the caller
     * believes it was checked.
     */
    public boolean appliesTo(Side which) {
        if ("BOTH".equalsIgnoreCase(side)) return true;
        return which == Side.CLIENT
                ? "CLIENT".equalsIgnoreCase(side)
                : "SERVER".equalsIgnoreCase(side);
    }
}
