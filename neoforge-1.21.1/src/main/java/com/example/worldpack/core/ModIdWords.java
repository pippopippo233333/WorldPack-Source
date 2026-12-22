package com.example.worldpack.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * A mod id, read back as the words somebody ran together to make it.
 *
 * <h2>Why this exists</h2>
 *
 * <p>Modrinth's search is over titles and descriptions, and a mod id is a phrase with the spaces
 * taken out. So searching the id finds nothing at all, while searching its words finds the project
 * immediately - and the gap between those two facts was WorldPack telling players that five mods
 * "are not on Modrinth" when every one of them was:
 *
 * <pre>
 * pipeorgans                  -> pipe organs                    -> Create: Sound of Steam
 * easyanvils                  -> easy anvils                    -> Easy Anvils
 * createqol                   -> create qol                     -> Create: Quality of Life
 * kotlinforforge              -> kotlin for forge               -> Kotlin For Forge
 * createadditionallogistics   -> create additional logistics    -> Create: Additional Logistics
 * cosmeticarmorreworkedforked -> cosmetic armor reworked forked -> Cosmetic Armor Reworked Forked
 * </pre>
 *
 * <h2>Why a word list, when splitting blindly is free</h2>
 *
 * <p>Because it is not free, and it does not work. Splitting an id at every position and asking
 * about each is exponential in the number of words: two-word splits of a 27-character id are eight
 * queries, three-word are hundreds, four-word are thousands, and the one that matters -
 * {@code cosmetic armor reworked forked} - is somewhere in the thousands. It was measured at 48
 * queries a mod and found three of eight.
 *
 * <p>It also cannot be rescued by asking cleverly, because Modrinth requires <b>every</b> term to
 * match. A half-right split is not a warmer answer than a wrong one: {@code cosmetic
 * armorreworkedforked} returns nothing whatsoever, exactly like {@code cosm eticarmorreworkedforked}
 * does, so there is no signal to steer by and no way to confirm one word before guessing the next.
 * Segmentation has to be right before the first request, and being right about where words end is
 * what a word list is.
 *
 * <p>One query instead of fifty, and it is a better query. The cost is a list that will not know
 * every word - and the ids it cannot segment fall through to the older, blinder shapes in
 * {@link Modrinth}, which is exactly where they were before.
 *
 * <h2>What is in the list</h2>
 *
 * <p>The vocabulary of mod names rather than of English: loader and ecosystem words
 * ({@code create}, {@code kotlin}, {@code forge}), the adjectives every third mod is called
 * ({@code better}, {@code simple}, {@code advanced}), and the nouns of what mods add
 * ({@code anvils}, {@code logistics}, {@code peripherals}). It is short on purpose. A word that is
 * missing costs one lookup that falls back to the old behaviour; a word that is wrong - a fragment
 * such as {@code art} or {@code ore} - would segment half the ids in the world incorrectly, which
 * is why nothing under three letters is in here except the handful of real ones.
 */
public final class ModIdWords {

    /** Longest word considered at each step. Longer than any entry below, with room to spare. */
    private static final int LONGEST = 16;

    /** Parts a segmentation may have. Beyond this it is finding fragments, not words. */
    private static final int MAX_PARTS = 5;

    /** Longest run of initials a single part may stand for. Four is bbfe; five is noise. */
    private static final int INITIALS = 4;

    private static final Set<String> WORDS = new LinkedHashSet<>(List.of(
            // loaders, platforms and the words that follow them around
            "create", "forge", "neo", "fabric", "quilt", "kotlin", "for", "mod", "mods", "lib",
            "library", "api", "core", "common", "base", "compat", "addon", "addons", "extras",
            "plus", "deluxe", "reborn", "revamped", "remastered", "redux", "forked", "fork",
            "backport", "vanilla", "client", "server", "config", "configs", "util", "utils",
            // the adjectives
            "easy", "simple", "better", "more", "less", "tiny", "big", "small", "advanced",
            "basic", "extra", "just", "only", "pure", "true", "real", "fast", "light", "heavy",
            "cosmetic", "dynamic", "quality", "additional", "improved", "enhanced", "reworked",
            "modern", "ancient", "classic", "legacy", "custom", "default", "auto", "smart",
            // what mods actually add
            "armor", "armour", "anvil", "anvils", "tool", "tools", "weapon", "weapons", "block",
            "blocks", "item", "items", "entity", "entities", "mob", "mobs", "villager",
            "villagers", "biome", "biomes", "world", "worlds", "dimension", "structure",
            "structures", "recipe", "recipes", "crafting", "inventory", "storage", "chest",
            "chests", "shulker", "boxes", "box", "backpack", "drawers", "pipe", "pipes", "organ",
            "organs", "tube", "hypertube", "rail", "rails", "train", "trains", "cannon",
            "cannons", "radar", "elevator", "logistics", "transport", "energy", "power", "grid",
            "solar", "steam", "engine", "motor", "wire", "cable", "brass", "works", "mission",
            "missions", "money", "bank", "shop", "market", "trade", "trading", "economy",
            "food", "farming", "farmers", "delight", "cooking", "kitchen", "slice", "dice",
            "magic", "combat", "adventure", "decoration", "building", "furniture", "enchant",
            "enchantment", "enchantments", "sound", "sounds", "music", "audio", "visual",
            "particles", "shader", "shaders", "light", "lights", "map", "minimap", "journey",
            "peripheral", "peripherals", "computer", "craft", "interaction", "interactions",
            "atmosphere", "aeronautics", "offroad", "simulated", "numismatics", "sable", "vista",
            "moonlight", "supplementaries", "quark", "curios", "corpse", "lootr", "polymorph",
            "chipped", "comforts", "platform", "spectre", "bits", "bobs", "bogies", "qol"));

    private ModIdWords() {
    }

    /**
     * Search queries built by reading the id as words.
     *
     * <p>The segmentation itself, and then each pair of neighbours run back together. That second
     * shape is not tidiness: Create: Brassworks Missions is one word in its title, so
     * {@code brass works missions} matches nothing and {@code brassworks missions} matches it
     * first try. Which of the two a project used is not knowable from the id, so both are asked -
     * and asking is cheap, because these run at the same time as each other.
     *
     * @return queries best first, or empty when the id is not made of words this knows
     */
    public static List<String> queries(String modId) {
        List<String> words = segment(modId);
        if (words.size() < 2) return List.of();

        List<String> out = new ArrayList<>();
        out.add(String.join(" ", words));
        for (int i = 0; i + 1 < words.size(); i++) {
            List<String> merged = new ArrayList<>(words);
            merged.set(i, words.get(i) + words.get(i + 1));
            merged.remove(i + 1);
            String query = String.join(" ", merged);
            if (!out.contains(query)) out.add(query);
        }
        return out;
    }

    /**
     * The longest run of words this knows at the start of an id.
     *
     * <p>For {@code create_bb} and {@code createbb} alike this is {@code create}. It is what is left
     * to search for when the rest of the id is not words at all - see {@link #titleMatches}.
     *
     * @return the leading words, space separated, or blank when the id does not start with one
     */
    public static String lead(String modId) {
        List<String> out = new ArrayList<>();
        for (String part : parts(modId)) {
            if (!WORDS.contains(part)) break;
            out.add(part);
        }
        return String.join(" ", out);
    }

    /**
     * Whether a project title is what this mod id is short for.
     *
     * <h2>The id that is not words at all</h2>
     *
     * <p>{@code create_bb} is Create: Blocks &amp; Bogies. Nothing recovers "blocks" and "bogies"
     * from "bb" - there is no dictionary in which bb is a word - so every approach that turns an id
     * into a query fails here, and this one was reported as unfindable twice in a row while sitting
     * on Modrinth under a name whose initials it spells.
     *
     * <p>Backwards, then. Rather than making a query out of the id, ask the one query the id does
     * give - its leading word, {@code create} - take a hundred answers, and ask of each title
     * whether the id is its abbreviation. That is a question with a yes or no, and out of a hundred
     * Create addons exactly one title answers yes.
     *
     * <p>How a part is allowed to match: either it <b>is</b> a word of the title, or its letters are
     * the initials of that many words in a row. {@code create} is the word Create; {@code bb} is
     * Blocks, Bogies. The title has to be used up exactly, which is what keeps this honest - Create:
     * Bring back Furnance Engine has four words left after Create and cannot spend them on two
     * letters, so it says no, and it is the project that was wrongly downloaded twice.
     *
     * <p>An id of one part is refused outright. {@code chipped} against Chipped is not an acronym,
     * it is a name, and it is already found by simply searching for it; allowing one part here would
     * let any short id claim any title beginning with the same letters.
     *
     * <p>A yes is a candidate, never a conclusion. What comes back is still opened and checked
     * against the file name by Modrinth; the downloaded jar must still declare the requested id.
     */
    public static boolean titleMatches(String modId, String title) {
        List<String> parts = parts(modId);
        if (parts.size() < 2 || title == null) return false;
        List<String> words = new ArrayList<>();
        for (String word : title.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (!word.isEmpty()) words.add(word);
        }
        return words.size() >= parts.size() && spend(parts, 0, words, 0);
    }

    /** Whether the parts left can use up exactly the words left. */
    private static boolean spend(List<String> parts, int p, List<String> words, int w) {
        if (p == parts.size()) return w == words.size();
        String part = parts.get(p);
        if (w < words.size() && words.get(w).equals(part) && spend(parts, p + 1, words, w + 1)) {
            return true;
        }
        // Or the part is the initials of that many words in a row. Only short parts: five letters
        // read as five first letters matches almost anything, and a five letter word is a word.
        int n = part.length();
        if (n > INITIALS || w + n > words.size()) return false;
        for (int k = 0; k < n; k++) {
            if (words.get(w + k).charAt(0) != part.charAt(k)) return false;
        }
        return spend(parts, p + 1, words, w + n);
    }

    /**
     * An id cut into the pieces somebody wrote it in.
     *
     * <p>Its punctuation first, because that is the author saying where the pieces are, and then
     * each piece split further wherever it starts with words this knows: {@code create_bb} and
     * {@code createbb} both come out as {@code create}, {@code bb}.
     */
    private static List<String> parts(String modId) {
        List<String> out = new ArrayList<>();
        if (modId == null) return out;
        for (String chunk : modId.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            String rest = chunk;
            while (!rest.isEmpty()) {
                String word = leadingWord(rest);
                if (word == null) break;
                out.add(word);
                rest = rest.substring(word.length());
            }
            if (!rest.isEmpty()) out.add(rest);
        }
        return out;
    }

    /** The longest word this knows at the start of that text, or null. */
    private static String leadingWord(String rest) {
        for (int n = Math.min(rest.length(), LONGEST); n >= 2; n--) {
            String head = rest.substring(0, n);
            if (WORDS.contains(head)) return head;
        }
        return null;
    }

    /**
     * The words an id is made of, longest match first.
     *
     * <p>Longest first with backtracking, rather than greedily: {@code createqol} would otherwise
     * stop at {@code create} and fail on {@code qol} only after committing, and an id such as
     * {@code forgeconfigapiport} needs {@code for} to lose to {@code forge}. Backtracking makes
     * that cost nothing to think about.
     *
     * @return the words, or empty when the id cannot be read as words in this list
     */
    public static List<String> segment(String modId) {
        if (modId == null) return List.of();
        StringBuilder letters = new StringBuilder();
        for (char c : modId.toLowerCase(Locale.ROOT).toCharArray()) {
            if (Character.isLetterOrDigit(c)) letters.append(c);
        }
        List<String> out = new ArrayList<>();
        return walk(letters.toString(), out) ? out : List.of();
    }

    private static boolean walk(String rest, List<String> acc) {
        if (rest.isEmpty()) return true;
        if (acc.size() >= MAX_PARTS) return false;
        for (int n = Math.min(rest.length(), LONGEST); n >= 2; n--) {
            String head = rest.substring(0, n);
            if (!WORDS.contains(head)) continue;
            acc.add(head);
            if (walk(rest.substring(n), acc)) return true;
            acc.remove(acc.size() - 1);
        }
        return false;
    }
}
