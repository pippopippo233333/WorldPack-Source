package com.example.worldpack.net;

import com.example.worldpack.server.ui.UiModel.Colour;
import com.example.worldpack.server.ui.UiModel.Icon;
import com.example.worldpack.server.ui.UiModel.Kind;
import com.example.worldpack.server.ui.UiModel.Line;
import com.example.worldpack.server.ui.UiModel.Row;
import com.example.worldpack.server.ui.UiModel.Screen;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/**
 * The operator menu on the wire.
 *
 * <h2>The model is the protocol</h2>
 *
 * <p>There is no separate description of a menu to keep in step with {@code UiModel} — this reads
 * and writes that, field for field. A row gained a "prompt" and the wire gained a prompt, in one
 * place, and a renderer that did not care never had to be touched.
 *
 * <h2>Enum ordinals are safe here, and only here</h2>
 *
 * <p>Sending {@code Kind} and {@code Icon} as ordinals would normally be a trap: reorder the enum
 * and every old client reads a different screen than the one that was sent. It is fine in this
 * protocol because <b>both ends have the same {@link #FORMAT} or no screen is sent at all</b> — a
 * mismatch falls back to the chest menu before a byte of this is exchanged. The format contains the
 * enums' names in order, so adding or moving a value changes it without anybody remembering to.
 *
 * <h2>Everything read has a limit</h2>
 *
 * <p>The server→client direction is our own data and could be trusted. The other direction is not:
 * a client sends {@link Action}, and a client is anybody. So every string has a maximum length and
 * every list a maximum count, enforced while reading rather than after — an allocation sized by a
 * number the sender chose is how a single packet becomes an out-of-memory error.
 *
 * <p>An unknown enum value is <b>not</b> an error worth throwing over either. It is clamped to
 * something harmless, because the alternative is that a malformed packet drops a player's
 * connection.
 */
public final class UiCodec {

    private static final int MAX_TEXT = 256;
    private static final int MAX_LINE = 512;
    private static final int MAX_ROWS = 4096;
    private static final int MAX_CONTROLS = 32;
    private static final int MAX_LORE = 64;

    /**
     * Bump when a screen, row or action gains, loses or moves a field. The enums need no bump.
     *
     * <p>Not {@link WorldPackNet#PROTOCOL}, which refuses the connection of everyone who differs.
     */
    static final int LAYOUT = 1;

    /**
     * What two builds must share to draw each other's screens: the layout, and every enum value in
     * the order its ordinal counts. A wrong {@code Kind} is not cosmetic - a click is answered by
     * kind, so a shifted list would run a different action from the one that was pressed.
     */
    public static final String FORMAT = format();

    private static String format() {
        StringBuilder names = new StringBuilder();
        for (Enum<?>[] values : new Enum<?>[][] {Kind.values(), Icon.values(), Colour.values()}) {
            for (Enum<?> value : values) names.append(value.name()).append(',');
            names.append(';');
        }
        return LAYOUT + "-" + Integer.toHexString(names.toString().hashCode());
    }

    private UiCodec() {
    }

    /**
     * A click, on its way to the server.
     *
     * <p>Deliberately small and deliberately dumb: what screen the client believed it was on, which
     * row, which button, and anything typed. It is a <em>claim</em>, not an instruction —
     * {@code UiActions} re-reads the world and re-checks permission before any of it means
     * anything.
     */
    public record Action(Kind kind, String context, String key, boolean secondary, String text) {
    }

    // ------------------------------------------------------------------ screen

    /**
     * Writes a screen, or the absence of one.
     *
     * <p>{@code null} means "close the menu", which is how {@code UiActions} says an action is
     * finished - switching a pack, or clicking Close. It is a flag on the wire rather than an empty
     * screen, because "no rows" is a thing a real screen can legitimately be.
     */
    public static void writeScreen(FriendlyByteBuf buf, Screen screen) {
        buf.writeBoolean(screen != null);
        if (screen == null) return;
        buf.writeVarInt(screen.kind().ordinal());
        buf.writeUtf(screen.context(), MAX_TEXT);
        buf.writeUtf(screen.title(), MAX_TEXT);
        writeRows(buf, screen.rows());
        writeRows(buf, screen.controls());
        // Appended, and the reason PROTOCOL went to "3".
        buf.writeUtf(screen.status(), MAX_LINE);
    }

    /** @return the screen, or null when the server said to close the menu. */
    public static Screen readScreen(FriendlyByteBuf buf) {
        if (!buf.readBoolean()) return null;
        Kind kind = pick(Kind.values(), buf.readVarInt(), Kind.PACKS);
        String context = buf.readUtf(MAX_TEXT);
        String title = buf.readUtf(MAX_TEXT);
        List<Row> rows = readRows(buf, MAX_ROWS);
        List<Row> controls = readRows(buf, MAX_CONTROLS);
        String status = buf.readUtf(MAX_LINE);
        return new Screen(kind, context, title, rows, controls, status);
    }

    private static void writeRows(FriendlyByteBuf buf, List<Row> rows) {
        buf.writeVarInt(rows.size());
        for (Row row : rows) writeRow(buf, row);
    }

    private static List<Row> readRows(FriendlyByteBuf buf, int max) {
        int count = Math.min(Math.max(0, buf.readVarInt()), max);
        List<Row> rows = new ArrayList<>(Math.min(count, 64));
        for (int i = 0; i < count; i++) rows.add(readRow(buf));
        return List.copyOf(rows);
    }

    private static void writeRow(FriendlyByteBuf buf, Row row) {
        buf.writeUtf(row.key(), MAX_TEXT);
        buf.writeVarInt(row.icon().ordinal());
        buf.writeUtf(row.title(), MAX_TEXT);
        buf.writeVarInt(row.titleColour().ordinal());
        buf.writeVarInt(Math.min(row.lore().size(), MAX_LORE));
        for (int i = 0; i < row.lore().size() && i < MAX_LORE; i++) {
            Line line = row.lore().get(i);
            buf.writeUtf(line.text(), MAX_LINE);
            buf.writeVarInt(line.colour().ordinal());
        }
        // One byte rather than two booleans, and room left for whatever the third flag turns out
        // to be.
        buf.writeByte((row.primary() ? 1 : 0) | (row.secondary() ? 2 : 0));
        buf.writeUtf(row.prompt(), MAX_TEXT);
        buf.writeUtf(row.initial(), MAX_TEXT);
        // Appended, and the reason PROTOCOL went to "2". Every other addition to this format has
        // been a new enum value, which an old reader survives because pick() falls back; a new
        // field is not survivable, because everything after it is then read at the wrong offset.
        buf.writeUtf(row.logo(), MAX_TEXT);
        // Appended likewise; PROTOCOL "4".
        buf.writeUtf(row.details(), MAX_TEXT);
    }

    private static Row readRow(FriendlyByteBuf buf) {
        String key = buf.readUtf(MAX_TEXT);
        Icon icon = pick(Icon.values(), buf.readVarInt(), Icon.NONE);
        String title = buf.readUtf(MAX_TEXT);
        Colour colour = pick(Colour.values(), buf.readVarInt(), Colour.WHITE);

        int loreCount = Math.min(Math.max(0, buf.readVarInt()), MAX_LORE);
        List<Line> lore = new ArrayList<>(loreCount);
        for (int i = 0; i < loreCount; i++) {
            lore.add(new Line(buf.readUtf(MAX_LINE), pick(Colour.values(), buf.readVarInt(),
                    Colour.GRAY)));
        }

        int flags = buf.readByte();
        String prompt = buf.readUtf(MAX_TEXT);
        String initial = buf.readUtf(MAX_TEXT);
        String logo = buf.readUtf(MAX_TEXT);
        String details = buf.readUtf(MAX_TEXT);
        return new Row(key, icon, title, colour, List.copyOf(lore),
                (flags & 1) != 0, (flags & 2) != 0, prompt, initial, logo, details);
    }

    // ------------------------------------------------------------------ action

    public static void writeAction(FriendlyByteBuf buf, Action action) {
        buf.writeVarInt(action.kind().ordinal());
        buf.writeUtf(action.context(), MAX_TEXT);
        buf.writeUtf(action.key(), MAX_TEXT);
        buf.writeBoolean(action.secondary());
        buf.writeUtf(action.text(), MAX_TEXT);
    }

    public static Action readAction(FriendlyByteBuf buf) {
        return new Action(
                pick(Kind.values(), buf.readVarInt(), Kind.PACKS),
                buf.readUtf(MAX_TEXT),
                buf.readUtf(MAX_TEXT),
                buf.readBoolean(),
                buf.readUtf(MAX_TEXT));
    }

    /** An ordinal from the other end is a number, not a promise. */
    private static <T> T pick(T[] values, int ordinal, T fallback) {
        return ordinal >= 0 && ordinal < values.length ? values[ordinal] : fallback;
    }
}
