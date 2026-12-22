package com.example.worldpack.core;

/**
 * Which side a check is being made for.
 *
 * <p>This exists so that {@code core} never has to <em>ask</em>. The rule the whole shared half of
 * this mod lives by is that nothing in {@code core} or {@code loader} reads {@code FMLEnvironment},
 * {@code Dist} or {@code ModList} to work out where it is running — the side arrives as a parameter,
 * from a caller that already knows.
 *
 * <p>The reason is not tidiness. {@code core} is shared by a shipping client mod and a server that
 * is still being built, and a dist branch buried inside a shared class is the failure mode to fear:
 * the client path breaks quietly, in production, in code nobody was editing. A parameter puts that
 * branch at the call site where it is visible and where a compiler error appears if a new caller
 * forgets it.
 *
 * <p>Deliberately <b>not</b> the loader's own {@code Dist}. That type is a platform class, differs
 * between the two trees, and importing it here would put a loader dependency into the one package
 * that has to stay free of them.
 */
public enum Side {
    CLIENT,
    SERVER;

    public boolean isClient() {
        return this == CLIENT;
    }
}
