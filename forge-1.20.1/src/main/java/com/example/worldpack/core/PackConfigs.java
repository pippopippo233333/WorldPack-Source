package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;
import com.example.worldpack.loader.PendingPlan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The config files a pack owns.
 *
 * <p>Configs are <b>per pack, not per world</b>, and that follows from when they are read rather
 * than from preference. Everything in {@code config/} is loaded during startup — {@code -client} and
 * {@code -common} TOMLs at mod loading, {@code *-mixins.properties} earlier still — so a config can
 * only change when the game restarts. A pack switch already restarts, and opening a world does not,
 * which makes the pack the only boundary where this is free. (Forge's {@code SERVER} configs are a
 * separate story: they already live in {@code saves/&lt;world&gt;/serverconfig/} and are already
 * per-world without any help from us.)
 *
 * <p>Ownership is opt-in. An unmanaged file stays global and shared by every pack, so nothing is
 * duplicated and nothing silently stops applying until it is asked for.
 *
 * <p>Not only {@code config/}. A modpack keeps its behaviour wherever its mods look for it, and for
 * a scripted pack that is {@code scripts/} or {@code kubejs/} rather than a TOML - files read at
 * startup exactly like configs, so they belong to a pack on exactly the same terms. The roots that
 * may be owned are listed in {@link #ROOTS}; everything else in the instance stays global.
 *
 * <p>A managed file is named <b>relative to the instance folder</b>, root included, so
 * {@code config/village_recruits/general.toml} and {@code scripts/recipes.zs} are both simply names.
 *
 * <p>Layout:
 * <pre>
 * &lt;root&gt;/&lt;file&gt;                                 the live one the game reads
 * config/worldpack/base/&lt;root&gt;/&lt;file&gt;           the untouched original, kept once
 * config/worldpack/packconfigs/&lt;pack&gt;/&lt;root&gt;/&lt;file&gt;   this pack's version
 * </pre>
 */
public final class PackConfigs {

    /**
     * Never offered for adoption, as names relative to the instance folder.
     *
     * <p>{@code fml.toml} configures the mod loader itself and is read before anything here could
     * put it back; our own folder holds the base copies and every pack's files, so offering those
     * back would let a pack own the bookkeeping that decides how packs work.
     */
    private static final Set<String> NEVER =
            Set.of("config/fml.toml", "config/worldpack", "config/worldpack-client.toml");

    /**
     * The instance folders a pack may own files in.
     *
     * <p>All read at startup, so all restart-scoped, which is the only reason a pack can own them at
     * all. {@code scripts} is CraftTweaker, {@code kubejs} is KubeJS - a scripted modpack keeps most
     * of its identity there and none of it in {@code config/} - and {@code defaultconfigs},
     * {@code openloader}, {@code paxi} and {@code datapacks} are the usual homes for data a modpack
     * ships rather than a mod.
     *
     * <p>{@code packmenu} is what a modpack's custom main menu is made of, background and buttons
     * and all - All the Mods 9 keeps it there and nowhere else, so an export without it arrives
     * looking like vanilla. {@code patchouli_books} is the same story for a pack's own guidebooks.
     *
     * <p>Deliberately not here: {@code resourcepacks} and {@code shaderpacks}. Those are live rather
     * than restart-scoped, several can sit side by side without conflicting, and they are large.
     * They travel with an export as plain files instead, and are never swapped.
     *
     * <p>Also not here: anything a <em>player</em> accumulates rather than a modpack ships -
     * {@code saves}, {@code journeymap}, {@code screenshots}, {@code logs}, {@code schematics}.
     * {@code blueprints} looks like modpack content and is not: MineColonies files a player's saved
     * schematics under their own username there, and a pack owning that folder would swap one
     * player's work out for another's on every switch. The line is who put the file there, it is not
     * always obvious from the name, and that is why {@link WPConfig#EXTRA_PACK_ROOTS} exists - a
     * modpack keeping its content somewhere nobody anticipated can have that folder added without
     * waiting for a release.
     */
    private static final List<String> ROOTS = List.of(
            "config", "defaultconfigs", "scripts", "kubejs", "openloader", "paxi", "datapacks",
            "packmenu", "patchouli_books", "global_packs");

    /**
     * How deep a managed folder is walked.
     *
     * <p>Generous, because the shallow bound this once had was chosen when {@code config/} was the
     * only thing a pack could own. A modpack's menu is a resource pack in all but name - All the
     * Mods 9 reaches {@code packmenu/resources/assets/atm/textures/questpics/powah/text/} at eight
     * levels, exactly the old limit - and a file missed by the walk is a file that silently does not
     * travel. What keeps this bounded is the list of roots, not the depth.
     */
    private static final int MAX_DEPTH = 24;

    /** Marks the folder as holding instance-relative names rather than config-relative ones. */
    private static final String LAYOUT_FILE = "layout.txt";
    private static final String LAYOUT_VERSION = "2";

    private PackConfigs() {
    }

    public static Path configDir(Path gameDir) {
        return gameDir.resolve("config");
    }

    public static Path packDir(Path gameDir, String pack) {
        return gameDir.resolve(PendingPlan.PACK_CONFIG_DIR).resolve(PendingPlan.sanitise(pack));
    }

    public static Path baseFile(Path gameDir, String name) {
        return gameDir.resolve(PendingPlan.BASE_DIR).resolve(name);
    }

    public static Path packFile(Path gameDir, String pack, String name) {
        return packDir(gameDir, pack).resolve(name);
    }

    /** The live file the game reads. Names include their root, so this is a plain resolve. */
    public static Path liveFile(Path gameDir, String name) {
        return gameDir.resolve(name);
    }

    /**
     * The files this pack owns, as paths relative to {@code config/}.
     *
     * <p>Recursive, and <b>files only</b>. Plenty of mods keep their config in a subfolder — Village
     * Recruits alone has seven files under {@code config/village_recruits/} — and listing only the
     * top level made those impossible to manage or edit. Directories are never offered as units
     * because owning a folder and a file inside it at the same time would be two rules for one file.
     */
    public static List<String> managed(Path gameDir, String pack) {
        return relativeFiles(packDir(gameDir, pack));
    }

    private static List<String> relativeFiles(Path root) {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(root)) return names;
        try (var stream = Files.walk(root, MAX_DEPTH)) {
            stream.filter(Files::isRegularFile)
                    // Forward slashes on every platform: a name written into a plan on Windows has
                    // to resolve the same way when the helper reads it back.
                    .map(p -> root.relativize(p).toString().replace(java.io.File.separatorChar, '/'))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .forEach(names::add);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not list config files under {}", root, e);
        }
        return names;
    }

    /** Everything in the ownable roots that could be adopted but has not been by this pack. */
    public static List<String> candidates(Path gameDir, String pack) {
        List<String> managed = managed(gameDir, pack);
        List<String> out = new ArrayList<>();
        for (String root : roots()) {
            for (String relative : relativeFiles(gameDir.resolve(root))) {
                String name = root + "/" + relative;
                if (isReserved(name)) continue;
                if (managed.contains(name)) continue;
                out.add(name);
            }
        }
        return out;
    }

    /**
     * The roots in force: the built-in ones plus whatever the player has added.
     *
     * <p>Read each time rather than cached, because it is consulted when a list is rebuilt and never
     * per frame, and because a player who has just added a folder should not have to restart to see
     * it offered.
     */
    private static List<String> roots() {
        List<String> extra = CoreConfig.extraPackRoots().stream()
                .map(String::trim)
                .filter(r -> !r.isEmpty() && !ROOTS.contains(r))
                .toList();
        if (extra.isEmpty()) return ROOTS;
        List<String> all = new ArrayList<>(ROOTS);
        all.addAll(extra);
        return all;
    }

    /** Whether this is one of our own files, or the loader's, rather than the modpack's. */
    private static boolean isReserved(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String reserved : NEVER) {
            if (lower.equals(reserved) || lower.startsWith(reserved + "/")) return true;
        }
        return false;
    }

    /**
     * Moves an older instance's files to instance-relative names.
     *
     * <p>Until 0.2.4 a managed file was named relative to {@code config/}, because that was the only
     * folder a pack could own. Adding the others made the root part of the name, so everything
     * already stored has to gain its {@code config/} prefix - otherwise a pack that owned
     * {@code village_recruits/general.toml} would start writing it to the instance root.
     *
     * <p>Driven by a marker file rather than by inspecting the names: a folder called
     * {@code config/scripts/} would be indistinguishable from the new layout otherwise, and guessing
     * wrong here moves a player's settings somewhere they will never find them.
     */
    public static void migrateLayout(Path gameDir) {
        Path marker = gameDir.resolve(PendingPlan.DIR).resolve(LAYOUT_FILE);
        if (Files.exists(marker)) return;
        try {
            Path packs = gameDir.resolve(PendingPlan.PACK_CONFIG_DIR);
            if (Files.isDirectory(packs)) {
                try (var stream = Files.list(packs)) {
                    for (Path dir : stream.filter(Files::isDirectory).toList()) nestUnderConfig(dir);
                }
            }
            nestUnderConfig(gameDir.resolve(PendingPlan.BASE_DIR));
            prefixPendingPlan(gameDir);

            Files.createDirectories(marker.getParent());
            Files.writeString(marker, LAYOUT_VERSION);
            WorldPackMod.LOGGER.info("Config layout migrated: managed files are now named from the "
                    + "instance folder, so packs can own scripts and datapacks too.");
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not migrate the config layout; leaving it alone", e);
        }
    }

    /** Moves everything directly inside {@code dir} into {@code dir/config/}. */
    private static void nestUnderConfig(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return;
        List<Path> children;
        try (var stream = Files.list(dir)) {
            children = stream.toList();
        }
        if (children.isEmpty()) return;

        Path target = dir.resolve("config");
        Files.createDirectories(target);
        for (Path child : children) {
            if (child.equals(target)) continue;
            Files.move(child, target.resolve(child.getFileName().toString()),
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Gives a switch that was queued by the older version its {@code config/} prefix too.
     *
     * <p>Vanishingly rare - it needs the jar to change between writing a plan and running it - but
     * the plan decides where files are written, and a wrong one scatters them across the instance
     * root rather than failing.
     */
    private static void prefixPendingPlan(Path gameDir) throws IOException {
        Path plan = gameDir.resolve(PendingPlan.DIR).resolve(PendingPlan.PLAN_FILE);
        if (!Files.isRegularFile(plan)) return;
        List<String> lines = new ArrayList<>();
        boolean changed = false;
        for (String line : Files.readAllLines(plan)) {
            if (line.startsWith("config\t") || line.startsWith("unconfig\t")) {
                int tab = line.indexOf('\t');
                line = line.substring(0, tab + 1) + "config/" + line.substring(tab + 1);
                changed = true;
            }
            lines.add(line);
        }
        if (changed) Files.write(plan, lines);
    }

    /**
     * Takes a copy of the live file into this pack, preserving the original first.
     *
     * <p>The base copy is what makes adoption reversible. Without it, the moment a second pack
     * swapped its own version in, the settings the player had globally would be gone.
     */
    public static boolean adopt(Path gameDir, String pack, String name) {
        Path live = liveFile(gameDir, name);
        if (!Files.exists(live)) return false;
        try {
            Path base = baseFile(gameDir, name);
            if (!Files.exists(base)) {
                ensureParent(base);
                copy(live, base);
            }
            Path target = packFile(gameDir, pack, name);
            ensureParent(target);
            copy(live, target);
            WorldPackMod.LOGGER.info("Pack '{}' now owns config '{}'", pack, name);
            return true;
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not adopt config '{}' into '{}'", name, pack, e);
            return false;
        }
    }

    /**
     * Hands a file back to being global.
     *
     * <p>The base copy is deliberately left in place: another pack may still own the same file, and
     * that copy is the only route back to the original for all of them.
     */
    public static void release(Path gameDir, String pack, String name) {
        try {
            Path target = packFile(gameDir, pack, name);
            if (Files.isDirectory(target)) {
                deleteTree(target);
            } else {
                Files.deleteIfExists(target);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not release config '{}' from '{}'", name, pack, e);
        }
    }

    /**
     * Drops every config a pack owned, for a pack that is being deleted.
     *
     * <p>Deleting a pack used to leave its folder behind, which was not only untidy: {@link
     * #planFor} walks every <em>other</em> pack's folder to decide what to restore, so an orphan
     * carried on voting about switches it had nothing to do with.
     *
     * <p>The base copies are deliberately left alone, exactly as in {@link #release}: another pack
     * may still own the same file, and base is the only route back to the original for all of them.
     */
    public static void releaseAll(Path gameDir, String pack) {
        Path dir = packDir(gameDir, pack);
        if (!Files.isDirectory(dir)) return;
        try {
            deleteTree(dir);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not drop the configs owned by '{}'", pack, e);
        }
    }

    /**
     * Gives a new pack the configs an existing one owns.
     *
     * <p>A pack is linked to its configs by name alone, so a copy made under a different name would
     * start out owning nothing. That mattered most on the path players actually take: a preset is
     * turned into an editable pack by copying it, and a preset's own name is already taken, so the
     * copy is always named something else. The mods and video settings came across and the config
     * overrides silently did not.
     */
    public static void copyPack(Path gameDir, String from, String to) {
        if (from.equalsIgnoreCase(to)) return;
        Path source = packDir(gameDir, from);
        if (!Files.isDirectory(source)) return;
        try {
            copy(source, packDir(gameDir, to));
            WorldPackMod.LOGGER.info("Pack '{}' inherited the configs owned by '{}'", to, from);
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not copy configs from '{}' to '{}'", from, to, e);
        }
    }

    /**
     * Moves a pack's adopted configs to follow a rename.
     *
     * <p>Without this a rename would silently strip the pack of every config it owned: the folder is
     * found by name, so the old one would be left behind as an orphan and the renamed pack would
     * look like it had never adopted anything.
     */
    public static void renamePack(Path gameDir, String from, String to) {
        Path source = packDir(gameDir, from);
        Path target = packDir(gameDir, to);
        if (!Files.isDirectory(source) || source.equals(target)) return;
        try {
            copy(source, target);
            deleteTree(source);
            WorldPackMod.LOGGER.info("Configs owned by '{}' now belong to '{}'", from, to);
        } catch (IOException e) {
            // Copy-then-delete rather than a move: a move across the same folder is atomic, but a
            // half-finished one would leave the pack owning nothing at all. Copying first means the
            // worst case is a stale duplicate, not a loss.
            WorldPackMod.LOGGER.error("Could not move the configs from '{}' to '{}'", from, to, e);
        }
    }

    /** Whether the pack has its own copy, in a format whose settings can be changed in game. */
    public static boolean editable(Path gameDir, String pack, String name) {
        return ConfigDocument.supports(name) && Files.isRegularFile(packFile(gameDir, pack, name));
    }

    /**
     * Whether this pack could take the file: it is there, in a folder a pack may own, and not ours.
     *
     * <p>Not {@link #editable}, which asks about the copy a pack only has <em>after</em> taking the
     * file. Checking that one refused every file anybody ever tried to give a server pack. Matched
     * against the list rather than resolved, so a name off the wire never becomes a path.
     */
    public static boolean adoptable(Path gameDir, String pack, String name) {
        return candidates(gameDir, pack).contains(name);
    }

    /** Nested names need their parent created before a copy can land. */
    private static void ensureParent(Path p) throws IOException {
        if (p.getParent() != null) Files.createDirectories(p.getParent());
    }

    /**
     * Roots the game reads as a <b>set</b> rather than by file name.
     *
     * <p>Every script in {@code kubejs/} runs; every button in {@code packmenu/} is drawn; every
     * datapack in {@code datapacks/} loads. Nothing looks a file up by name, so a file left behind
     * by another pack is not overridden - it is simply also in effect.
     *
     * <p>{@code config/} and {@code defaultconfigs/} are the opposite: a mod reads its own file by
     * name and ignores the rest, so files nobody owns are legitimately shared and must be left alone.
     */
    private static final Set<String> SET_FOLDERS = Set.of(
            "scripts", "kubejs", "openloader", "paxi", "datapacks", "packmenu", "patchouli_books",
            "global_packs");

    /**
     * Takes out of the way anything sitting in a set-read folder that this pack does not own.
     *
     * <p>Copying a pack's files in is not enough for these folders, because what is already there
     * stays in effect beside them. All the Mods 9 draws its menu from
     * {@code packmenu/resources/assets/atm/}, while PackMenu had already written its own default
     * buttons to {@code .../assets/packmenu/} in the receiving instance - so the imported menu and
     * the default one rendered on top of each other, twelve files nobody had asked for. A leftover
     * KubeJS script is the same problem with consequences: it would go on running under a pack that
     * has never heard of it.
     *
     * <p>Only for a folder this pack actually uses. A pack owning nothing in {@code kubejs/} is not
     * making a statement about it, and emptying it would be an odd way to interpret silence.
     *
     * <p>Swept files are not deleted outright - they are preserved into {@code base/} first, exactly
     * like a file being adopted, so switching to a pack that does not use the folder puts them back.
     */
    private static void sweepSetFolders(Path gameDir, String pack, PendingPlan plan) {
        List<String> owned = managed(gameDir, pack);
        for (String root : roots()) {
            if (!SET_FOLDERS.contains(root)) continue;
            boolean packUsesIt = owned.stream().anyMatch(n -> n.startsWith(root + "/"));
            if (!packUsesIt) continue;

            for (String relative : relativeFiles(gameDir.resolve(root))) {
                String name = root + "/" + relative;
                if (isReserved(name) || owned.contains(name)) continue;
                plan.configs.putIfAbsent(name, Boolean.FALSE);
            }
        }
    }

    /**
     * What the switch has to do to make {@code config/} match this pack.
     *
     * <p>Files this pack owns are taken from its copy; files any <em>other</em> pack owns have to be
     * put back from base, or the previous pack's version would linger and quietly apply to a pack
     * that never asked for it.
     */
    public static void planFor(Path gameDir, String pack, PendingPlan plan) {
        for (String name : managed(gameDir, pack)) plan.configs.put(name, Boolean.TRUE);

        sweepSetFolders(gameDir, pack, plan);

        Path all = gameDir.resolve(PendingPlan.PACK_CONFIG_DIR);
        if (!Files.isDirectory(all)) return;
        try (var packs = Files.list(all)) {
            for (Path other : packs.toList()) {
                if (!Files.isDirectory(other)) continue;
                if (other.getFileName().toString().equals(PendingPlan.sanitise(pack))) continue;
                // Recursive, to match managed(). A flat listing named the folder rather than the
                // file — "village_recruits" where managed() says "village_recruits/economy.toml" —
                // and the plan then held a directory-level restore that copied the whole base
                // folder over the pack's own file, silently undoing the setting it had just
                // applied.
                for (String name : relativeFiles(other)) plan.configs.putIfAbsent(name, Boolean.FALSE);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not work out which configs to restore", e);
        }
    }

    /**
     * Whether this pack's files are the ones on disk right now.
     *
     * <p>Answered from the record {@link PendingPlan#APPLIED_CONFIGS_FILE} leaves behind, not by
     * comparing the files. Comparison cannot work: mods rewrite their configs as they load, so a
     * pack that is demonstrably loaded still differs from its own stored copies, and the caption
     * would read "needs a restart" for ever. It was also ruinously slow - the pack list asks this
     * for every row, and walking a thousand files to draw a caption made the screen crawl.
     *
     * <p>The fingerprint is what keeps it honest: if the pack's stored files have changed since they
     * were applied, a restart really is owed, and this says so.
     */
    public static boolean matchesDisk(Path gameDir, String pack) {
        Path record = gameDir.resolve(PendingPlan.DIR).resolve(PendingPlan.APPLIED_CONFIGS_FILE);
        if (!Files.isRegularFile(record)) {
            // Nothing has ever been applied here, so only a pack that owns nothing can be in force.
            return managed(gameDir, pack).isEmpty();
        }
        try {
            List<String> lines = Files.readAllLines(record);
            if (lines.isEmpty() || !lines.get(0).equalsIgnoreCase(pack)) return false;
            String applied = lines.size() > 1 ? lines.get(1) : "";
            return applied.equals(PendingPlan.fingerprint(packDir(gameDir, pack)));
        } catch (IOException e) {
            WorldPackMod.LOGGER.error("Could not read which configs are applied", e);
            return true;  // Prefer a missing prompt to one nobody can act on.
        }
    }


    // The file-by-file comparison that used to live here - byte equality, with special cases for
    // TOML and .properties - has been removed rather than kept for reference. It could not answer
    // the question it existed for. Mods rewrite their own configs as they load, so a pack that is
    // demonstrably running still differs from its stored copies, and no amount of format-specific
    // cleverness fixes that: the next format along reorders keys, or drops comments, or overrules a
    // value outright. What is on disk is now recorded when it is put there, by
    // PendingPlan.recordApplied, and read back by matchesDisk above.

    private static void copy(Path from, Path to) throws IOException {
        if (Files.isDirectory(from)) {
            try (var stream = Files.walk(from)) {
                for (Path p : stream.toList()) {
                    Path target = to.resolve(from.relativize(p).toString());
                    if (Files.isDirectory(p)) {
                        Files.createDirectories(target);
                    } else {
                        Files.createDirectories(target.getParent());
                        Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } else {
            Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        try (var stream = Files.walk(dir)) {
            for (Path p : stream.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
