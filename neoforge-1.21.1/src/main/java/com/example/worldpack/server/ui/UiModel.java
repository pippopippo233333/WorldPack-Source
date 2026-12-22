package com.example.worldpack.server.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * What the operator menu contains, described without saying how it is drawn.
 *
 * <h2>Why there is a model at all</h2>
 *
 * <p>WorldPack has two operator UIs. A vanilla client gets a chest full of item labels, because a
 * chest is the only rich interface a client with nothing installed can already draw. A client that
 * has WorldPack gets a real {@code Screen}, over a network channel.
 *
 * <p>Those are two <b>renderers</b>, and they must never become two <b>behaviours</b>. Two code
 * paths that could disagree about who may switch a pack, or about whether a jar is allowed to be
 * turned off, would be a security bug rather than a convenience — the same argument that keeps the
 * chest menu calling the very functions the commands call. So the decisions live here and in
 * {@link UiBuilder} / {@link UiActions}, once, and a renderer only decides what a row looks like.
 *
 * <h2>Nothing in here is a Minecraft class</h2>
 *
 * <p>Deliberate. This model is built on the server and half of it is then <b>serialised to a
 * client</b>, so it is plain data: strings, enums and lists. {@link Colour} rather than
 * {@code ChatFormatting}, {@link Icon} rather than {@code Items}, because the meaning is "this row
 * is a mod that is switched off" and the item chosen to say so is the chest renderer's business.
 *
 * <p>It also means the wire format is the model. There is no second description of a menu to keep
 * in step with this one.
 *
 * <h2>Rows are addressed by key, never by index</h2>
 *
 * <p>A click arrives seconds after the screen was built, and by then a pack may have been deleted
 * from the console. An index would silently address whatever moved into that position; a key
 * addresses the thing that was clicked, or nothing at all — and every action re-reads from disk and
 * re-checks permission before doing anything with it.
 */
public final class UiModel {

    private UiModel() {
    }

    /** Which screen this is. The renderer draws it; {@link UiActions} routes clicks by it. */
    public enum Kind {
        /** Every pack on the server. */
        PACKS,
        /** One pack's mods. */
        MODS,
        /** One pack's world. */
        WORLDS,
        /** "Switch to this pack?" — the page between a click and the server going down. */
        CONFIRM_SWITCH,
        /** "Delete this pack?" — asked for the same reason the command asks twice. */
        CONFIRM_DELETE,
        /**
         * Confirming the deletion of a <em>world</em>, which is a different question entirely.
         *
         * <p>Appended rather than slotted in beside CONFIRM_DELETE on purpose: {@code UiCodec} puts
         * these on the wire as ordinals, so the order is part of the protocol. New values go at the
         * end; reordering them silently changes what an older client draws.
         */
        CONFIRM_DELETE_WORLD,
        /**
         * The config files one pack owns, and the ones it could.
         *
         * <p>Appended, like the one above and for the same reason: ordinals are the wire format.
         * An older client meeting this falls back to PACKS rather than drawing nonsense - see
         * {@code UiCodec.pick} - which is the whole reason appending is safe.
         */
        CONFIGS,
        /**
         * Modrinth, for an operator adding a mod to a pack from inside the game.
         *
         * <p>The only screen here whose rows do not come off this disk. Every other one is rebuilt
         * from files that are already local, which is what lets the menu be stateless - open it
         * twice and you get the same answer, because the answer was never being held anywhere. A
         * search has no such backing, so what would be state is carried in {@code context} and
         * handed back with every click: the page, the words searched for, and the pack being added
         * to. The server still remembers nothing between clicks, which is the property worth
         * keeping.
         *
         * <p>Appended. Ordinals are the wire format; see CONFIGS above.
         */
        BROWSE,
        /**
         * "This will download these five jars" - the question a download is worth asking.
         *
         * <p>Its own kind rather than a reuse of CONFIRM_SWITCH, because the chest renderer keys
         * its three-row confirmation layout off a name beginning with CONFIRM, and because Yes
         * means something different here: a fetch and a write, not a restart.
         */
        CONFIRM_INSTALL,
        /**
         * The builds of one project, for when the newest is not the one wanted.
         *
         * <p>Reached by right-clicking a search result rather than by a button, so that the common
         * case stays one click. Pinning an old build is a real need - a mod whose newest release
         * broke something, a pack matching a server - and it is a rare one; putting it on the
         * secondary click gives it a place without making everybody else walk past it.
         *
         * <p>Appended. Ordinals are the wire format; see CONFIGS.
         */
        BROWSE_VERSIONS,
        /**
         * Every mod here that Modrinth recognises, and the newest build of each.
         *
         * <p>One screen for two things that are the same decision from two directions: a left
         * click takes the newest build, a right click shows every build so an older one can be
         * chosen. Splitting them would have meant two screens differing only in which release the
         * install ends up pointing at.
         *
         * <p>Appended, like every Kind before it, because ordinals are the wire format.
         */
        UPDATES,
        /** The builds of one installed mod, for going back to the one that worked. */
        MOD_VERSIONS,
        /**
         * Modrinth's modpacks, installed into this server as packs rather than as instances.
         *
         * <p>Appended, like every Kind before it. Ordinals are the wire format.
         */
        MODPACKS,
        /** The builds of one modpack. */
        MODPACK_VERSIONS,
        /**
         * The settings inside one config file a pack owns.
         *
         * <p>Appended: ordinals are the wire format.
         */
        CONFIG_EDIT,
        /**
         * Not a screen: a line saying what the server is busy with - a modpack download, a pack
         * switch - pushed to a menu that is already open. It never opens one.
         */
        STATUS,
        /**
         * One pack's server.properties settings.
         *
         * <p>Appended after STATUS: ordinals are the wire format.
         */
        PROPERTIES,
        /** Jars no pack needs, one row each. */
        CLEANUP,
        /** "Delete for good?" The context is one file name, or empty for all that were shown. */
        CONFIRM_CLEANUP,
        /** Removed jars that can still come back. A click puts one back. */
        REMOVED
    }

    /**
     * What a row means, not what it looks like.
     *
     * <p>The chest renderer maps these to items and the screen renderer to colours or sprites. A new
     * icon is added here and given a look in both, which is the point: a renderer that meets an icon
     * it does not know still has to draw something sensible.
     */
    public enum Icon {
        PACK, PACK_LIVE, PACK_BLOCKED,
        MOD_ON, MOD_OFF, MOD_LOCKED,
        WORLD_MINE, WORLD_FREE, WORLD_TAKEN,
        NEW, COPY, RENAME, DELETE, BACK, CLOSE, INFO, PENDING, CONFIRM, CANCEL, WORLD, NONE,
        // Appended. An older client draws these as NONE, which is a sheet of paper and a readable
        // label rather than a missing row.
        CONFIG_ON, CONFIG_OFF, SETTINGS, PIN,
        /**
         * A mod that is not here yet, the box you type a search into, and a page marker.
         *
         * <p>Appended for the same reason every Kind is: {@code UiCodec} writes an icon as its
         * ordinal, and a renderer that does not know one of these falls back to NONE rather than
         * drawing whatever happens to share its number.
         */
        MOD_NEW, SEARCH, PAGE,
        /** A mod with a newer build waiting, or the button that goes looking for them. */
        UPDATE,
        /** A whole modpack. */
        MODPACK
    }

    /** Meaning, not a colour code. The renderers own the actual palette. */
    public enum Colour {
        WHITE, GRAY, DARK_GRAY, GREEN, YELLOW, RED, GOLD
    }

    /** One line of hover text or description. */
    public record Line(String text, Colour colour) {
        public static Line of(String text, Colour colour) {
            return new Line(text, colour);
        }
    }

    /**
     * One clickable thing.
     *
     * @param key       what this row <em>is</em> — a pack name, a jar file name, a world folder, or a
     *                  control verb. Sent back with the click; never an index.
     * @param primary   a left click does something
     * @param secondary a right click does something else
     * @param prompt    non-empty when the action needs a name typed first. The chest opens an anvil
     *                  and the real screen shows a text box; the model only says that it must ask.
     * @param initial   what to pre-fill that box with
     * @param details   a Modrinth project slug the real screen may show a details page for, or
     *                  empty. A chest ignores it, and a click there does what it always did
     */
    public record Row(String key, Icon icon, String title, Colour titleColour, List<Line> lore,
                      boolean primary, boolean secondary, String prompt, String initial,
                      String logo, String details) {

        public static Row of(String key, Icon icon, String title, Colour colour, List<Line> lore,
                             boolean primary, boolean secondary) {
            return new Row(key, icon, title, colour, lore, primary, secondary, "", "", "", "");
        }

        /** A row that is shown and cannot be clicked: a heading, a count, a status. */
        public static Row label(String key, Icon icon, String title, Colour colour,
                                List<Line> lore) {
            return new Row(key, icon, title, colour, lore, false, false, "", "", "", "");
        }

        /** A row whose action needs a name typed first. */
        public Row asking(String prompt, String initial) {
            return new Row(key, icon, title, titleColour, lore, primary, secondary, prompt,
                    initial, logo, details);
        }

        /**
         * A row the real screen opens a details page for before acting: a Modrinth project, by
         * slug. The page offers the row's own two gestures as buttons, so nothing about what a
         * click does changes on the server - only when the real screen sends it.
         */
        public Row withDetails(String slug) {
            return new Row(key, icon, title, titleColour, lore, primary, secondary, prompt,
                    initial, logo, slug == null ? "" : slug);
        }

        public boolean hasDetails() {
            return !details.isEmpty();
        }

        /**
         * A row that has a picture to go with it.
         *
         * <p>The <b>name of a jar</b>, not an image and not a URL. The picture itself is asked for
         * separately by whoever is drawing the row, and only for the rows actually on screen - a
         * server with three hundred mods would otherwise put three hundred images on the wire to
         * fill one page of twenty.
         *
         * <p>A chest ignores this entirely. A slot holds an item, so chest viewers get the item
         * icon and nothing changes for them.
         */
        public Row withLogo(String jarFile) {
            return new Row(key, icon, title, titleColour, lore, primary, secondary, prompt,
                    initial, jarFile == null ? "" : jarFile, details);
        }

        public boolean hasLogo() {
            return !logo.isEmpty();
        }

        public boolean asksForText() {
            return !prompt.isEmpty();
        }

        public boolean clickable() {
            return primary || secondary;
        }
    }

    /**
     * A whole screen.
     *
     * @param context which pack this is about, or empty on the pack list. Sent back with every
     *                click, so an action never has to guess what it is acting on.
     * @param rows    the grid. <b>All</b> of them — paging is a renderer's problem, because a chest
     *                has 45 slots and a real screen scrolls.
     * @param controls the navigation and verbs: new, copy, back, close.
     */
    /**
     * @param status what the server is busy with right now - a modpack download, a pack switch -
     *               or empty. Not part of any one screen: attached as the screen is sent, so every
     *               screen shows it, and refreshed by a {@link Kind#STATUS} push while it changes.
     */
    public record Screen(Kind kind, String context, String title, List<Row> rows,
                         List<Row> controls, String status) {

        public Screen(Kind kind, String context, String title, List<Row> rows,
                      List<Row> controls) {
            this(kind, context, title, rows, controls, "");
        }

        public Screen withStatus(String text) {
            return new Screen(kind, context, title, rows, controls, text == null ? "" : text);
        }

        /** A status push: no rows, nothing to draw but the line itself. */
        public static Screen status(String text) {
            return new Screen(Kind.STATUS, "", "", List.of(), List.of(), text == null ? "" : text);
        }
    }

    /** Builds a screen a piece at a time, so the builders read like the screens they describe. */
    public static final class Builder {
        private final Kind kind;
        private final String context;
        private final String title;
        private final List<Row> rows = new ArrayList<>();
        private final List<Row> controls = new ArrayList<>();

        public Builder(Kind kind, String context, String title) {
            this.kind = kind;
            this.context = context;
            this.title = title;
        }

        public Builder row(Row row) {
            rows.add(row);
            return this;
        }

        public Builder control(Row row) {
            controls.add(row);
            return this;
        }

        public Screen build() {
            return new Screen(kind, context, title, List.copyOf(rows), List.copyOf(controls));
        }
    }
}
