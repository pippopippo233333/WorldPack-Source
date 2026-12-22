package com.example.worldpack.core;

/**
 * The game options a world remembers for itself.
 *
 * <p>Every field is boxed on purpose: {@code null} means "this world does not manage this option",
 * so the global value is left alone. That keeps a world from quietly overwriting settings the
 * player never asked it to own.
 *
 * <p>These are all client-side video/interface options, so they apply and revert live — no restart,
 * unlike the mod set.
 */
public class WorldOptionsSnapshot {
    public Integer renderDistance;
    public Integer simulationDistance;
    public Integer fov;
    public Integer guiScale;
    public Integer framerateLimit;
    public Integer biomeBlendRadius;
    public Double entityDistanceScaling;
    public Double gamma;
    public Boolean ambientOcclusion;
    /** {@code FAST}, {@code FANCY} or {@code FABULOUS}. */
    public String graphicsMode;
    /** {@code OFF}, {@code FAST} or {@code FANCY}. */
    public String cloudStatus;

    public boolean isEmpty() {
        return renderDistance == null && simulationDistance == null && fov == null && guiScale == null
                && framerateLimit == null && biomeBlendRadius == null && entityDistanceScaling == null
                && gamma == null && ambientOcclusion == null && graphicsMode == null && cloudStatus == null;
    }

    public WorldOptionsSnapshot copy() {
        WorldOptionsSnapshot s = new WorldOptionsSnapshot();
        s.renderDistance = renderDistance;
        s.simulationDistance = simulationDistance;
        s.fov = fov;
        s.guiScale = guiScale;
        s.framerateLimit = framerateLimit;
        s.biomeBlendRadius = biomeBlendRadius;
        s.entityDistanceScaling = entityDistanceScaling;
        s.gamma = gamma;
        s.ambientOcclusion = ambientOcclusion;
        s.graphicsMode = graphicsMode;
        s.cloudStatus = cloudStatus;
        return s;
    }
}
