package com.example.worldpack.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Ranks modpacks for the home page, from what the player has played and said - on this machine.
 *
 * <h2>What goes in</h2>
 *
 * <ul>
 *   <li><b>Playtime</b> per installed pack ({@link Playtime}), weighted down as it ages, so the page
 *       follows what the player plays <em>now</em>. Logarithmic, so a pack with 300 hours counts
 *       for more than one with 30 but does not drown everything else out.</li>
 *   <li><b>Mod overlap</b> between a candidate and each installed pack. A candidate's mods come from
 *       the "embedded" dependencies Modrinth lists for its newest version; a pack's mods are its own
 *       mod ids. Both are reduced to the same spelling ({@link #key}) and compared here.</li>
 *   <li><b>Categories</b> of the packs played, liked, hidden and opened.</li>
 *   <li>A little <b>freshness</b> and <b>popularity</b>, so the page does not only repeat itself.</li>
 * </ul>
 *
 * <h2>What never goes out</h2>
 *
 * <p>Nothing in this class touches the network, and nothing it reads is ever sent anywhere. The
 * requests the page makes ({@link ModrinthHome}) are the same for every player on this loader and
 * version; the ranking of their answers happens here.
 *
 * <h2>Every score explains itself</h2>
 *
 * <p>A score is a list of {@link Reason}s with points, never a bare number, so the page can say
 * <em>why</em> - "Shares 58% of mods with Cogwheel Valley (31 h played)" - and so a ranking that
 * looks wrong can be read rather than guessed at.
 */
public final class Recommender {

    /** Half-life of playtime, in days. Something played two months ago counts for about a third. */
    private static final double HALF_LIFE_DAYS = 45.0;

    /** Below this, an installed pack that has been around a week counts as tried and dropped. */
    private static final long BARELY_PLAYED_MINUTES = 30;

    /** Candidates with fewer known mods than this are not compared at all - too little to go on. */
    private static final int MIN_KNOWN_MODS = 5;

    /** The most all of a candidate's categories together can add. */
    private static final int CATEGORY_CAP = 35;

    /** Rarity a candidate is assumed to have at least, so a tiny pack cannot overlap perfectly. */
    private static final double OVERLAP_FLOOR = 25.0;

    /** A candidate, as the page fetched it. */
    public record Candidate(ModrinthBrowse.Project project, Set<String> modKeys) {
    }

    /** An installed pack, as the scoring sees it. */
    public record Installed(String name, Set<String> modKeys, List<String> categories,
                            String sourceSlug, long minutes, long lastDay, long firstSeen) {
    }

    /** One line of a score. */
    public record Reason(String text, int points) {
    }

    /** A candidate with its score. */
    public record Scored(Candidate candidate, int score, List<Reason> reasons,
                         String closestPack, int shared, int known) {

        /** The best positive reason, for the one line a details page has room for. */
        public String why() {
            Reason best = null;
            for (Reason r : reasons) {
                if (r.points() > 0 && (best == null || r.points() > best.points())) best = r;
            }
            return best == null ? "" : best.text();
        }
    }

    private Recommender() {
    }

    // ------------------------------------------------------------------ keys

    /** A mod id or a Modrinth slug, reduced so that {@code ftb-quests} and {@code ftbquests} meet. */
    public static String key(String raw) {
        if (raw == null) return "";
        StringBuilder out = new StringBuilder();
        for (char c : raw.toLowerCase(Locale.ROOT).toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) out.append(c);
        }
        return out.toString();
    }

    public static Set<String> keys(Collection<String> raw) {
        Set<String> out = new HashSet<>();
        for (String r : raw) {
            String k = key(r);
            if (!k.isEmpty()) out.add(k);
        }
        return out;
    }

    // ------------------------------------------------------------------ weights

    /** How much one installed pack says about the player's taste today. */
    public static double weight(Installed pack, long today) {
        double hours = pack.minutes() / 60.0;
        long since = pack.lastDay() <= 0 ? 365 : Math.max(0, today - pack.lastDay());
        return Math.log1p(hours) / Math.log(2) * Math.pow(0.5, since / HALF_LIFE_DAYS);
    }

    /** Installed for at least a week and hardly touched: a mild signal against its style. */
    public static boolean barelyPlayed(Installed pack, long today) {
        return pack.firstSeen() > 0 && today - pack.firstSeen() >= 7
                && pack.minutes() < BARELY_PLAYED_MINUTES;
    }

    // ------------------------------------------------------------------ taste

    /** What the categories mean to this player, with the words to explain each. */
    public static final class Taste {
        final Map<String, Double> affinity = new HashMap<>();
        final Map<String, Double> hours = new HashMap<>();
        final Map<String, Integer> likes = new HashMap<>();
        final Map<String, Integer> hides = new HashMap<>();
        final Map<String, Integer> dropped = new HashMap<>();
        double max;

        public boolean isEmpty() {
            return max <= 0;
        }

        /** Categories the player leans toward, strongest first. */
        public List<String> favourites(int limit) {
            List<String> out = new ArrayList<>();
            affinity.entrySet().stream()
                    .filter(e -> e.getValue() > 0)
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                    .limit(limit)
                    .forEach(e -> out.add(e.getKey()));
            return out;
        }
    }

    public static Taste taste(List<Installed> packs, HomeData.Player player, long today) {
        Taste t = new Taste();
        for (Installed pack : packs) {
            if (pack.categories().isEmpty()) continue;
            if (barelyPlayed(pack, today)) {
                for (String c : pack.categories()) {
                    t.affinity.merge(c, -0.5, Double::sum);
                    t.dropped.merge(c, 1, Integer::sum);
                }
                continue;
            }
            double w = weight(pack, today);
            for (String c : pack.categories()) {
                t.affinity.merge(c, w, Double::sum);
                t.hours.merge(c, pack.minutes() / 60.0, Double::sum);
            }
        }
        for (HomeData.Reaction r : player.liked.values()) {
            for (String c : r.categories) {
                t.affinity.merge(c, 1.0, Double::sum);
                t.likes.merge(c, 1, Integer::sum);
            }
        }
        for (HomeData.Reaction r : player.hidden.values()) {
            for (String c : r.categories) {
                t.affinity.merge(c, -1.5, Double::sum);
                t.hides.merge(c, 1, Integer::sum);
            }
        }
        for (HomeData.Reaction r : player.opened.values()) {
            for (String c : r.categories) {
                t.affinity.merge(c, 0.15 * Math.min(3, r.count), Double::sum);
            }
        }
        for (double v : t.affinity.values()) t.max = Math.max(t.max, v);
        return t;
    }

    // ------------------------------------------------------------------ scoring

    /**
     * Scores every candidate. Installed and hidden packs are left out entirely.
     *
     * @return best first
     */
    public static List<Scored> rank(List<Candidate> candidates, List<Installed> packs,
                                    HomeData.Player player, long today) {
        Taste taste = taste(packs, player, today);
        Map<String, Double> rarity = rarity(candidates);
        Set<String> installedSlugs = new HashSet<>();
        for (Installed pack : packs) {
            if (pack.sourceSlug() != null && !pack.sourceSlug().isEmpty()) {
                installedSlugs.add(pack.sourceSlug());
            }
        }

        List<Scored> out = new ArrayList<>();
        for (Candidate c : candidates) {
            String slug = c.project().slug();
            if (player.hidden.containsKey(slug) || installedSlugs.contains(slug)) continue;
            out.add(score(c, packs, player, taste, rarity, today));
        }
        out.sort(Comparator.comparingInt(Scored::score).reversed());
        return out;
    }

    static Scored score(Candidate c, List<Installed> packs, HomeData.Player player, Taste taste,
                        Map<String, Double> rarity, long today) {
        List<Reason> reasons = new ArrayList<>();
        ModrinthBrowse.Project p = c.project();

        // Overlap with the pack that explains it best: how much of the candidate the player
        // already knows, rare mods counting for more, times how much that pack is played. A big
        // overlap with a pack nobody plays says little, and so does sharing only the libraries
        // every modpack carries.
        Set<String> mods = c.modKeys();
        String closest = "";
        int closestShared = 0;
        double bestOverlap = 0;
        if (mods.size() >= MIN_KNOWN_MODS) {
            for (Installed pack : packs) {
                if (pack.modKeys().isEmpty()) continue;
                Overlap o = overlap(mods, pack.modKeys(), rarity);
                double w = weight(pack, today);
                double value = Math.min(1.0, o.value() * 2.5)
                        * (0.4 + 0.6 * Math.min(1.0, w / 3.0));
                if (o.shared() >= 3 && value > bestOverlap) {
                    bestOverlap = value;
                    closest = pack.name();
                    closestShared = o.shared();
                }
            }
        }
        if (bestOverlap > 0) {
            Installed pack = find(packs, closest);
            long hours = pack == null ? 0 : pack.minutes() / 60;
            reasons.add(new Reason("Shares " + closestShared + " of its " + mods.size()
                    + " mods with " + closest + (hours > 0 ? " (" + hours + " h played)" : ""),
                    (int) Math.round(60 * bestOverlap)));
        }

        // Categories, together worth at most as much as a strong overlap would be.
        if (!taste.isEmpty()) {
            List<Reason> cats = new ArrayList<>();
            int sum = 0;
            for (String cat : p.categories()) {
                Double a = taste.affinity.get(cat);
                if (a == null || a == 0) continue;
                int points = (int) Math.round(25 * a / taste.max);
                if (points == 0) continue;
                cats.add(new Reason(categoryReason(cat, taste, a > 0), points));
                if (points > 0) sum += points;
            }
            double scale = sum > CATEGORY_CAP ? CATEGORY_CAP / (double) sum : 1.0;
            for (Reason r : cats) {
                int points = r.points() > 0 ? (int) Math.round(r.points() * scale) : r.points();
                if (points != 0) reasons.add(new Reason(r.text(), points));
            }
        }

        if (player.liked.containsKey(p.slug())) reasons.add(new Reason("You liked this", 10));

        // Freshness.
        long updated = day(p.updated());
        long created = day(p.created());
        if (created > 0 && today - created <= 14) {
            reasons.add(new Reason("New: released " + ago(today - created), 6));
        } else if (updated > 0 && today - updated <= 30) {
            reasons.add(new Reason("Updated " + ago(today - updated), 4));
        }

        // Popularity, gently: a million downloads is a hint, not an argument.
        int pop = (int) Math.min(8, Math.round(Math.log10(p.downloads() + 1.0) * 1.3));
        if (pop > 0) reasons.add(new Reason(shortNumber(p.downloads()) + " downloads", pop));

        int total = 0;
        for (Reason r : reasons) total += r.points();
        reasons.sort(Comparator.comparingInt(Reason::points).reversed());
        return new Scored(c, total, reasons, closest, closestShared, mods.size());
    }

    /** How much of a candidate's mods a pack holds: a count, and a share weighted by rarity. */
    record Overlap(int shared, double value, double have) {
    }

    static Overlap overlap(Set<String> candidate, Set<String> pack, Map<String, Double> rarity) {
        int shared = 0;
        double have = 0;
        double all = 0;
        for (String m : candidate) {
            double r = rarity.getOrDefault(m, 1.0);
            all += r;
            if (pack.contains(m)) {
                shared++;
                have += r;
            }
        }
        // The floor on the divisor is what keeps a nineteen-mod performance pack, made entirely
        // of the libraries everybody has, from looking like a perfect match for everybody.
        return new Overlap(shared, have / (all + OVERLAP_FLOOR), have);
    }

    /**
     * The candidates closest to one installed pack, by share of mods, for a "Because you played"
     * row. Only those sharing at least three mods.
     */
    public static List<Scored> like(Installed pack, List<Candidate> candidates,
                                    HomeData.Player player, Set<String> installedSlugs) {
        Map<String, Double> rarity = rarity(candidates);
        List<Scored> out = new ArrayList<>();
        for (Candidate c : candidates) {
            String slug = c.project().slug();
            if (player.hidden.containsKey(slug) || installedSlugs.contains(slug)) continue;
            Set<String> mods = c.modKeys();
            if (mods.size() < MIN_KNOWN_MODS) continue;
            Overlap o = overlap(mods, pack.modKeys(), rarity);
            if (o.shared() < 3) continue;
            // Ranked by how much rare overlap there is in total, which is what "shares the most
            // mods" promises: a big pack with sixty of the same mods beats a tiny one with eight.
            int score = (int) Math.round(o.have() * 100);
            out.add(new Scored(c, score, List.of(new Reason("Shares " + o.shared() + " of its "
                    + mods.size() + " mods with " + pack.name(), score)), pack.name(),
                    o.shared(), mods.size()));
        }
        out.sort(Comparator.comparingInt(Scored::score).reversed());
        return out;
    }

    /** The installed pack that says most about the player, if one has been played at all. */
    public static Installed mostPlayed(List<Installed> packs, long today) {
        Installed best = null;
        double bestW = 0;
        for (Installed pack : packs) {
            if (pack.minutes() < 60 || pack.modKeys().isEmpty()) continue;
            double w = weight(pack, today);
            if (w > bestW) {
                bestW = w;
                best = pack;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ plumbing

    /**
     * How much sharing each mod says, from how many candidates carry it: the libraries and
     * performance mods nearly every modpack has count for little, a mod few packs have counts for a
     * lot. Nothing counts for nothing - Create is in half of all modpacks and is still the best
     * sign that somebody likes Create. With too few candidates to tell, every mod counts the same.
     */
    static Map<String, Double> rarity(List<Candidate> candidates) {
        Map<String, Double> out = new HashMap<>();
        int withMods = 0;
        Map<String, Integer> count = new LinkedHashMap<>();
        for (Candidate c : candidates) {
            if (c.modKeys().isEmpty()) continue;
            withMods++;
            for (String m : c.modKeys()) count.merge(m, 1, Integer::sum);
        }
        if (withMods < 10) return out;
        for (Map.Entry<String, Integer> e : count.entrySet()) {
            out.put(e.getKey(), 0.15 + Math.log((withMods + 1.0) / (e.getValue() + 1.0)));
        }
        return out;
    }

    private static String categoryReason(String cat, Taste taste, boolean positive) {
        String name = title(cat);
        if (positive) {
            double h = taste.hours.getOrDefault(cat, 0.0);
            int likes = taste.likes.getOrDefault(cat, 0);
            if (h >= 1) return name + ": you played " + Math.round(h) + " h of " + name + " packs";
            if (likes > 0) return name + ": you liked " + likes + " " + name + " pack"
                    + (likes == 1 ? "" : "s");
            return name + ": packs you looked at";
        }
        int hides = taste.hides.getOrDefault(cat, 0);
        int dropped = taste.dropped.getOrDefault(cat, 0);
        if (hides > 0) return name + ": you hid " + hides + " " + name + " pack"
                + (hides == 1 ? "" : "s");
        if (dropped > 0) return name + ": you hardly played " + dropped + " " + name + " pack"
                + (dropped == 1 ? "" : "s");
        return name;
    }

    private static Installed find(List<Installed> packs, String name) {
        for (Installed p : packs) if (p.name().equals(name)) return p;
        return null;
    }

    /** {@code kitchen-sink} to {@code Kitchen sink}. */
    public static String title(String category) {
        if (category == null || category.isEmpty()) return "";
        String s = category.replace('-', ' ');
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** An ISO timestamp's epoch day, or 0. */
    public static long day(String iso) {
        if (iso == null || iso.length() < 10) return 0;
        try {
            return java.time.LocalDate.parse(iso.substring(0, 10)).toEpochDay();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    public static String ago(long days) {
        if (days <= 0) return "today";
        if (days == 1) return "yesterday";
        if (days < 14) return days + " days ago";
        if (days < 60) return (days / 7) + " weeks ago";
        return (days / 30) + " months ago";
    }

    public static String shortNumber(long n) {
        if (n >= 1_000_000) return String.format(Locale.ROOT, "%.1fM", n / 1_000_000.0);
        if (n >= 1_000) return String.format(Locale.ROOT, "%.0fk", n / 1_000.0);
        return Long.toString(n);
    }
}
