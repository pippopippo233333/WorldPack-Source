package com.example.worldpack.core;

import com.example.worldpack.WorldPackMod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What earlier attempts at one server said, kept across restarts.
 *
 * <h2>Why this has to be a file</h2>
 *
 * <p>Both loaders stop at the <em>first</em> disagreement they find and report only that one. A
 * player with extra mods <b>and</b> missing mods is told about the extras, fixes those, restarts,
 * and is then told about the missing ones — each round correct, and each round knowing nothing
 * about the last.
 *
 * <p>That is survivable for tiers 2 and 3, which only ever act on what they were told. It is not
 * survivable for tier 1. Round two sees "you are missing recruits, workers, jei", finds a pack
 * naming all three, and offers it — without knowing that round one refused {@code tacz} and that
 * this pack has {@code tacz} in it. Switching to it walks straight back into the first rejection.
 * That is not a hypothetical; it is what happened, and the player went round three times.
 *
 * <p>A static field cannot fix it, because acting on a rejection restarts the game. The only place
 * the knowledge survives is disk.
 *
 * <h2>What is stored, and what is not</h2>
 *
 * <p>One line per server: when it was last written, the address, the extras and the missing. Mod
 * ids and a host name — nothing about the player, nothing that was not already in the server list.
 *
 * <p>Notes are dropped the moment a join to that server succeeds, which is the only unambiguous
 * evidence that they no longer describe anything. Failing that they expire, and the file is capped:
 * a stale note is a wrong answer waiting to be given, so the bias is towards forgetting.
 *
 * <h2>The third thing a note can say</h2>
 *
 * <p>Extra and missing were assumed to be opposites, and for a mod that is on one side only,
 * they are. They are not opposites for a mod that is on <b>both</b> sides at different builds,
 * and that mod is named in both directions - correctly, both times, by a loader that is only
 * ever comparing channel names:
 *
 * <ul>
 *   <li>the client's newer Numismatics registers {@code numismatics:salepoint_purchase}, which
 *       the server has never heard of, so the server "does not have numismatics";</li>
 *   <li>the server's older Numismatics requires {@code numismatics:vendor_configuration}, which
 *       the client has never heard of, so the client "is missing numismatics".</li>
 * </ul>
 *
 * <p>Both sentences are true at once, and each one is a complete answer to the wrong question.
 * Acting on either produces the other, which is a loop with a restart in it: switch the mod off
 * to satisfy round one, be told to install it in round two, install it, be told to switch it
 * off. A player can go round that forever, and one did.
 *
 * <p>So a direction reversing on an id is not read as a correction. It is proof that both sides
 * have the mod, and the disagreement is about the build - which nothing here can fix, because a
 * rejection screen names ids and never versions. Those ids move to a third list that is
 * reported and never acted on, and they stay there: it is the one fact about a server that
 * cannot stop being true while both sides are unchanged.
 */
public final class JoinNotes {

    private static final String FILE = "join-notes.txt";

    /** Servers remembered at once. Oldest go first; nobody is fixing a join at forty servers. */
    private static final int MAX_SERVERS = 32;

    /** Days a note survives without being confirmed by another rejection. */
    private static final long KEEP_DAYS = 30;

    /** Ids per direction per server. A rejection naming more than this is not one we can fix. */
    private static final int MAX_IDS = 256;

    private JoinNotes() {
    }

    /**
     * Adds what this rejection said to what earlier ones did, and answers with the total.
     *
     * <p>The newest observation wins for any single id, <b>unless</b> the newest observation is the
     * opposite of the remembered one. That is the case the class comment is about: extra and
     * missing are opposites for a mod one side is without, and are both true at once for a mod
     * whose builds differ. A reversal is therefore evidence, not an update, and the id is filed
     * where nothing will act on it.
     *
     * <p>Version disagreements the loader itself reported are not accumulated - it names them per
     * connection and they are shown, never acted on. The ones worked out here are accumulated,
     * because they were worked out from two rounds and would be lost by the third.
     */
    public static JoinPlan.Rejection merge(Path gameDir, String server,
                                           JoinPlan.Rejection fresh) {
        String key = key(server);
        if (key.isEmpty()) return fresh;

        Map<String, Note> notes = read(gameDir);
        Note note = notes.computeIfAbsent(key, k -> new Note());
        note.day = today();

        // Per direction, and this is the whole point of the method rather than a detail of it.
        //
        // A loader reports ONE direction per rejection, but it reports ALL of that direction: the
        // screen listing what the server will not accept lists everything it will not accept. So a
        // fresh answer in a direction is the current truth for that direction and REPLACES what was
        // remembered, while the direction it said nothing about is kept, because "not mentioned
        // this round" is not the same as "no longer a problem".
        //
        // Unioning both directions was wrong in a way that only shows up when a server changes.
        // The note could then only ever grow until a join succeeded: an operator who disables a mod
        // leaves every client that had already been turned away still being told to install it,
        // with each new attempt folded into the old list instead of correcting it. What that looks
        // like from the outside is a fix-it screen demanding mods the server visibly is not running.
        Set<String> freshExtra = lower(fresh.extra());
        Set<String> freshMissing = lower(fresh.missing());

        // Before anything is overwritten, because the evidence is exactly the disagreement between
        // what is remembered and what has just arrived. One round later it is unrecoverable.
        for (String id : freshExtra) {
            if (note.missing.contains(id)) note.clash.add(id);
        }
        for (String id : freshMissing) {
            if (note.extra.contains(id)) note.clash.add(id);
        }

        if (!freshExtra.isEmpty()) {
            note.extra.clear();
            note.extra.addAll(freshExtra);
        }
        if (!freshMissing.isEmpty()) {
            note.missing.clear();
            note.missing.addAll(freshMissing);
        }
        // Still worth doing across directions: a mod named in one direction now cannot also be a
        // problem in the other, whichever round put it there.
        note.missing.removeAll(freshExtra);
        note.extra.removeAll(freshMissing);
        // And a build difference is never again offered as a mod to add or to take away, however
        // loudly this round's rejection names it. This is the line that ends the loop.
        note.extra.removeAll(note.clash);
        note.missing.removeAll(note.clash);
        trim(note);
        if (note.extra.isEmpty() && note.missing.isEmpty() && note.clash.isEmpty()) {
            notes.remove(key);
        }
        write(gameDir, notes);

        return new JoinPlan.Rejection(new ArrayList<>(note.extra), new ArrayList<>(note.missing),
                both(fresh.versions(), note.clash));
    }

    /** The loader's own version list plus the ones two rounds proved, without repeats. */
    private static List<String> both(List<String> reported, Set<String> found) {
        Set<String> out = new LinkedHashSet<>(lower(reported));
        out.addAll(found);
        return new ArrayList<>(out);
    }

    /**
     * Replaces everything known about a server with one complete answer.
     *
     * <p>For the status ping, which sees both directions at once. Merging there would be wrong:
     * the ping is what the server runs <em>now</em>, so an id it does not mention is an id that is
     * no longer a problem, and folding in an older round could resurrect one.
     */
    public static JoinPlan.Rejection replace(Path gameDir, String server,
                                             JoinPlan.Rejection complete) {
        String key = key(server);
        if (key.isEmpty()) return complete;

        Map<String, Note> notes = read(gameDir);
        Note note = new Note();
        note.day = today();
        note.extra.addAll(lower(complete.extra()));
        note.missing.addAll(lower(complete.missing()));

        // A ping sees both directions at once, so a build difference is not spread over two rounds
        // here - it arrives as one id in both lists. Carried over as well, because a ping that
        // cannot see versions does not disprove one that could.
        Note before = notes.get(key);
        if (before != null) {
            for (String id : before.clash) {
                if (note.extra.contains(id) || note.missing.contains(id)) note.clash.add(id);
            }
        }
        for (String id : note.extra) {
            if (note.missing.contains(id)) note.clash.add(id);
        }
        note.extra.removeAll(note.clash);
        note.missing.removeAll(note.clash);

        trim(note);
        if (note.extra.isEmpty() && note.missing.isEmpty() && note.clash.isEmpty()) {
            notes.remove(key);
        } else {
            notes.put(key, note);
        }
        write(gameDir, notes);
        return new JoinPlan.Rejection(new ArrayList<>(note.extra), new ArrayList<>(note.missing),
                both(complete.versions(), note.clash));
    }

    /**
     * What is on file about one server, without changing anything.
     *
     * <p>Every other reader of these notes is a writer as well, which was fine while the only
     * question was "what did the round that just happened say". It stopped being fine when a note
     * could be about a server nobody is currently looking at - see {@code JoinFix.knownFor}.
     *
     * @return what that server was short of, or {@link JoinPlan.Rejection#NONE} for a server with
     *         nothing on file
     */
    public static JoinPlan.Rejection read(Path gameDir, String server) {
        String key = key(server);
        if (key.isEmpty()) return JoinPlan.Rejection.NONE;
        Note note = read(gameDir).get(key);
        if (note == null) return JoinPlan.Rejection.NONE;
        return new JoinPlan.Rejection(new java.util.ArrayList<>(note.extra),
                new java.util.ArrayList<>(note.missing), new java.util.ArrayList<>(note.clash));
    }

    /**
     * Forgets a server, because a join to it worked.
     *
     * <p>The one unambiguous signal there is. Everything else — a pack switch, a jar appearing in
     * {@code mods/} — is a player trying something, not evidence that it worked.
     */
    public static void clear(Path gameDir, String server) {
        String key = key(server);
        if (key.isEmpty()) return;
        Map<String, Note> notes = read(gameDir);
        if (notes.remove(key) != null) write(gameDir, notes);
    }

    // ------------------------------------------------------------------ the file

    private static final class Note {
        long day;
        final Set<String> extra = new LinkedHashSet<>();
        final Set<String> missing = new LinkedHashSet<>();
        /** Ids both sides have at builds that do not agree. Reported, never acted on. */
        final Set<String> clash = new LinkedHashSet<>();
    }

    /**
     * Reads the file, dropping anything expired or unreadable.
     *
     * <p>Every failure is silent and total, as everywhere else on this path: a note is a
     * convenience, and a corrupt one costs a slightly worse offer rather than a screen that
     * throws.
     */
    private static Map<String, Note> read(Path gameDir) {
        Map<String, Note> out = new LinkedHashMap<>();
        Path file = Storage.configDir(gameDir).resolve(FILE);
        if (!Files.isRegularFile(file)) return out;
        long cutoff = today() - KEEP_DAYS;
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", -1);
                // Four was the whole line before build differences were a thing worth writing
                // down. A file written by that build still reads, and a file written by this one
                // still reads on it - the fifth field is simply not seen there.
                if (parts.length < 4) continue;
                long day;
                try {
                    day = Long.parseLong(parts[0].trim());
                } catch (NumberFormatException e) {
                    continue;
                }
                if (day < cutoff) continue;
                String key = key(parts[1]);
                if (key.isEmpty()) continue;
                Note note = new Note();
                note.day = day;
                note.extra.addAll(split(parts[2]));
                note.missing.addAll(split(parts[3]));
                if (parts.length > 4) note.clash.addAll(split(parts[4]));
                note.extra.removeAll(note.clash);
                note.missing.removeAll(note.clash);
                if (note.extra.isEmpty() && note.missing.isEmpty() && note.clash.isEmpty()) {
                    continue;
                }
                trim(note);
                out.put(key, note);
            }
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not read {}: {}", FILE, e.toString());
        }
        return out;
    }

    private static void write(Path gameDir, Map<String, Note> notes) {
        // Newest first, then cut. A player who is fixing a join now cares more than one who was
        // fixing a different join a fortnight ago.
        List<Map.Entry<String, Note>> ordered = new ArrayList<>(notes.entrySet());
        ordered.sort((a, b) -> Long.compare(b.getValue().day, a.getValue().day));

        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, Note> entry : ordered) {
            if (lines.size() >= MAX_SERVERS) break;
            Note note = entry.getValue();
            lines.add(note.day + "\t" + entry.getKey()
                    + "\t" + String.join(",", note.extra)
                    + "\t" + String.join(",", note.missing)
                    + "\t" + String.join(",", note.clash));
        }
        Path file = Storage.configDir(gameDir).resolve(FILE);
        try {
            Files.createDirectories(file.getParent());
            if (lines.isEmpty()) Files.deleteIfExists(file);
            else Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            WorldPackMod.LOGGER.debug("Could not write {}: {}", FILE, e.toString());
        }
    }

    // ------------------------------------------------------------------ shapes

    /**
     * A server address reduced to something that can be a key and a field in a tab-separated file.
     *
     * <p>Anything but a letter, digit, dot, colon or dash is dropped rather than escaped. Two
     * addresses cannot collide into one by that alone, and an address that arrives with a tab or a
     * newline in it is not an address.
     */
    private static String key(String server) {
        if (server == null) return "";
        StringBuilder out = new StringBuilder(server.length());
        for (int i = 0; i < server.length() && out.length() < 128; i++) {
            char c = Character.toLowerCase(server.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == ':' || c == '-' || c == '_') {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static Set<String> lower(List<String> ids) {
        Set<String> out = new LinkedHashSet<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) out.add(id.trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static Set<String> split(String field) {
        Set<String> out = new LinkedHashSet<>();
        for (String part : field.split(",")) {
            String id = part.trim().toLowerCase(Locale.ROOT);
            // A colon cannot be in a mod id. It can be in a channel name, and one build wrote
            // channel names in here by mistake - so this also throws those out on the way back in
            // rather than leaving them to be offered as mods to remove for the next month.
            if (!id.isEmpty() && id.indexOf(':') < 0) out.add(id);
        }
        return out;
    }

    private static void trim(Note note) {
        cut(note.extra);
        cut(note.missing);
        cut(note.clash);
    }

    private static void cut(Set<String> ids) {
        while (ids.size() > MAX_IDS) {
            ids.remove(ids.iterator().next());
        }
    }

    private static long today() {
        return System.currentTimeMillis() / 86_400_000L;
    }
}
