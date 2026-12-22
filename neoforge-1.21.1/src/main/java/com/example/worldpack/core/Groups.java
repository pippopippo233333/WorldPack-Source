package com.example.worldpack.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Group paths, and the tree the lists draw from them.
 *
 * <p>A group is still one free-text field on a pack or a world. What changed is that a
 * {@code /} inside it now means something: {@code "Modded/Magic/Ars"} is the group <i>Ars</i>,
 * inside <i>Magic</i>, inside <i>Modded</i>. Nothing about the storage format changed - an old
 * one-level group is a path of length one, and a hand-written JSON file needs no migration.
 *
 * <p>Nesting is a display concern and nothing more. A group has never decided which mods load and
 * still does not; putting a pack three folders deep changes where its row is drawn and nothing
 * else. That is worth stating because the folder metaphor invites the opposite assumption -
 * inheritance, where a child group would somehow take settings from its parent. There is none, and
 * adding one would mean a pack's mod set depended on a field the player thinks of as a label.
 *
 * <p>Both levels use this: packs are grouped in the pack list, worlds are grouped inside a pack.
 * The class is deliberately ignorant of which, exactly as {@code GroupEditScreen} is.
 */
public final class Groups {

    public static final String SEPARATOR = "/";

    /**
     * How deep a path may go.
     *
     * <p>Not a technical limit - the tree would happily recurse further. It is an indentation
     * limit: every level costs {@code INDENT} pixels off the left of a row, and a row indented past
     * its own text is worse than a refused nesting. Anything deeper is folded into the last
     * segment rather than dropped, so no part of a player's typing disappears.
     */
    public static final int MAX_DEPTH = 8;

    private Groups() {
    }

    /**
     * Cleans up a path a player typed: blank segments dropped, each one trimmed.
     *
     * <p>So {@code " Modded / / Magic/ "} and {@code "Modded/Magic"} are the same group rather than
     * two that merely look alike. Empty means Ungrouped, which is the state every pack starts in.
     */
    public static String normalise(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String[] parts = raw.split("/");
        List<String> out = new ArrayList<>(parts.length);
        for (String part : parts) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            if (out.size() >= MAX_DEPTH) {
                // Past the limit the rest is folded into the last segment rather than thrown away.
                // Losing the end of somebody's group name silently is not an improvement on a
                // slightly over-indented row.
                out.set(MAX_DEPTH - 1, out.get(MAX_DEPTH - 1) + " " + s);
                continue;
            }
            out.add(s);
        }
        return String.join(SEPARATOR, out);
    }

    public static List<String> segments(String path) {
        String clean = normalise(path);
        return clean.isEmpty() ? List.of() : List.of(clean.split("/"));
    }

    public static int depth(String path) {
        return segments(path).size();
    }

    /** The last segment: what a folder row is labelled with. */
    public static String leaf(String path) {
        List<String> parts = segments(path);
        return parts.isEmpty() ? "" : parts.get(parts.size() - 1);
    }

    /** Everything above the last segment, or empty for a top-level group. */
    public static String parent(String path) {
        List<String> parts = segments(path);
        return parts.size() < 2 ? "" : String.join(SEPARATOR, parts.subList(0, parts.size() - 1));
    }

    /**
     * Whether {@code path} is {@code ancestor} or sits somewhere beneath it.
     *
     * <p>Compared segment by segment rather than as a string prefix: {@code "Magic"} must not
     * swallow {@code "Magictech"}, which a plain {@code startsWith} would.
     */
    public static boolean isUnder(String path, String ancestor) {
        List<String> a = segments(ancestor);
        if (a.isEmpty()) return true;
        List<String> p = segments(path);
        if (p.size() < a.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!p.get(i).equalsIgnoreCase(a.get(i))) return false;
        }
        return true;
    }

    /** The part of {@code path} below {@code root}, or null when it is not under it at all. */
    public static String relative(String path, String root) {
        if (!isUnder(path, root)) return null;
        List<String> p = segments(path);
        return String.join(SEPARATOR, p.subList(segments(root).size(), p.size()));
    }

    /**
     * Every path in use <b>and every folder on the way to one</b>, in order.
     *
     * <p>The intermediate ones matter: with only the paths actually typed, a filter cycling through
     * groups would offer {@code Modded/Magic/Ars} and never {@code Modded}, so there would be no way
     * to ask for "everything modded" - which is the main thing nesting is for.
     */
    public static List<String> expand(Collection<String> paths) {
        TreeSet<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String raw : paths) {
            List<String> parts = segments(raw);
            for (int i = 1; i <= parts.size(); i++) {
                out.add(String.join(SEPARATOR, parts.subList(0, i)));
            }
        }
        return new ArrayList<>(out);
    }

    // ------------------------------------------------------------------ the tree

    /**
     * One line of a list: either a folder to expand, or one of the things being listed.
     *
     * <p>Rows are produced flat, already in draw order, because that is what an
     * {@link net.minecraft.client.gui.components.ObjectSelectionList} wants - it has no notion of a
     * tree, only of rows, and collapsing is therefore "do not emit what is inside" rather than a
     * property of a widget.
     */
    public static final class Row<T> {
        /** What this row is, or null on a folder row. */
        public final T item;
        /** Full path of the folder, or of the item's group. */
        public final String path;
        /** Label for a folder row: the last segment only, since the rest is the indentation. */
        public final String name;
        public final int depth;
        /** Folder row: how many items are underneath, at any depth. */
        public final int count;
        public final boolean collapsed;

        private Row(T item, String path, String name, int depth, int count, boolean collapsed) {
            this.item = item;
            this.path = path;
            this.name = name;
            this.depth = depth;
            this.count = count;
            this.collapsed = collapsed;
        }

        public boolean folder() {
            return this.item == null;
        }
    }

    /**
     * Flattens items into folder rows and item rows, honouring what is collapsed.
     *
     * @param items     already filtered and in the order they should appear within a folder
     * @param groupOf   an item's group path
     * @param root      the path the list is showing, i.e. the group filter; empty for everything
     * @param collapsed folder paths, lowercased, that must not show their contents
     */
    public static <T> List<Row<T>> layout(List<T> items, Function<T, String> groupOf,
                                          String root, Set<String> collapsed) {
        Node<T> tree = new Node<>();
        for (T item : items) {
            String relative = relative(groupOf.apply(item), root);
            if (relative == null) continue;
            tree.at(segments(relative)).items.add(item);
        }
        List<Row<T>> out = new ArrayList<>();
        emit(tree, normalise(root), 0, collapsed, out);
        return out;
    }

    private static <T> void emit(Node<T> node, String path, int depth, Set<String> collapsed,
                                 List<Row<T>> out) {
        for (Map.Entry<String, Node<T>> child : node.children.entrySet()) {
            String full = path.isEmpty() ? child.getKey() : path + SEPARATOR + child.getKey();
            boolean shut = collapsed.contains(full.toLowerCase(Locale.ROOT));
            out.add(new Row<>(null, full, child.getKey(), depth, child.getValue().total(), shut));
            if (!shut) emit(child.getValue(), full, depth + 1, collapsed, out);
        }
        // Folders first, then the items sitting directly in this one. The other order would leave a
        // pack's row separated from its siblings by everything nested below them.
        for (T item : node.items) out.add(new Row<>(item, path, "", depth, 0, false));
    }

    private static final class Node<T> {
        /** Case-insensitive so "Magic" and "magic" are one folder rather than two. */
        final Map<String, Node<T>> children = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final List<T> items = new ArrayList<>();

        Node<T> at(List<String> path) {
            Node<T> node = this;
            for (String segment : path) {
                node = node.children.computeIfAbsent(segment, k -> new Node<>());
            }
            return node;
        }

        int total() {
            int n = this.items.size();
            for (Node<T> child : this.children.values()) n += child.total();
            return n;
        }
    }
}
