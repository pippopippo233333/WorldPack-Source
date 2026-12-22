package com.example.worldpack.loader;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The WorldPack window: every pack of every instance, outside the game. Picking one closes the
 * window and does what a pack's own icon does, see {@link PackIcon}.
 *
 * <p>It shows what the game saved ({@code core.PackCatalog}) and changes nothing itself. All text is
 * painted, never set on a label that could read a pack's name as HTML.
 */
@SuppressWarnings("serial") // Swing parts are serializable by birth; these are never saved.
public final class PackWindow {
    /** One file per instance: {@code key<tab>value} lines, then one {@code pack} line per pack. */
    public static final String PACKS = "packs";
    static final String SETTINGS_FILE = "settings.txt";

    private static final Color BACK = new Color(0x1B1D22);
    private static final Color BAR = new Color(0x24262B);
    private static final Color TILE = new Color(0x2B2E35);
    private static final Color TILE_HOVER = new Color(0x343841);
    private static final Color LINE = new Color(0x3A3E48);
    private static final Color TEXT = new Color(0xF2F3F5);
    private static final Color DIM = new Color(0xA7ADB8);
    private static final Color ACCENT = new Color(0x57A64A);
    private static final Color ACCENT_HOVER = new Color(0x67BC58);
    private static final Color WARN = new Color(0xF0B45A);

    record Instance(String name, String game, Path folder, Path lock, String url) {
        /** Whether Modrinth App starts it, which can also log in for the others. */
        boolean modrinth() {
            return this.url.startsWith("modrinth:");
        }
    }

    /** Without a name: an instance no pack was made in yet, opened as it is. */
    record Pack(Instance in, String name, String group, int mods, int worlds, String picture, String about) {
        String title() {
            return this.name.isBlank() ? "Open as it is" : this.name;
        }
    }

    private final Path home;
    private final List<Pack> packs;
    private final Pack last;
    private final Map<String, BufferedImage> pictures = new HashMap<>();
    private final BufferedImage logo;
    private final JFrame frame = new JFrame("WorldPack");
    private final Board board = new Board();
    private final JTextField search = new JTextField();
    private final Line status = new Line();

    private PackWindow(Path home, List<Pack> packs, Pack last) {
        this.home = home;
        this.packs = packs;
        this.last = last;
        this.logo = load(PackWindow.class.getResource("/worldpack-logo.png"));
    }

    /** @return false when there is no list to show yet, so the caller opens the last pack instead */
    static boolean open(Path home) throws IOException {
        List<Pack> packs = read(home.resolve(PACKS));
        if (packs.isEmpty()) return false;
        Map<String, String> was = PackIcon.read(home.resolve("last.txt"));
        Pack last = null;
        for (Pack p : packs) {
            if (p.name.equalsIgnoreCase(was.getOrDefault("pack", ""))
                    && p.in.folder.toString().equalsIgnoreCase(was.getOrDefault("folder", ""))) last = p;
        }
        Pack first = last;
        SwingUtilities.invokeLater(() -> {
            try {
                new PackWindow(home, packs, first).show();
            } catch (RuntimeException e) {
                PackIcon.Window.say("The WorldPack window could not open.\n" + e);
                System.exit(1);
            }
        });
        return true;
    }

    static List<Pack> read(Path dir) {
        List<Pack> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (var files = Files.list(dir)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".txt")).sorted().toList()) {
                try {
                    readOne(file, out);
                } catch (IOException | RuntimeException e) {
                    System.err.println("Skipping " + file + ": " + e);
                }
            }
        } catch (IOException e) {
            System.err.println(e);
        }
        return out;
    }

    private static void readOne(Path file, List<Pack> out) throws IOException {
        Map<String, String> v = PackIcon.read(file);
        Path folder = Path.of(v.getOrDefault("folder", ""));
        // Deleted in its launcher since.
        if (!v.containsKey("folder") || !Files.isDirectory(folder.resolve("mods"))) return;
        Instance in = new Instance(v.getOrDefault("name", ""), v.getOrDefault("game", ""), folder,
                Path.of(v.getOrDefault("lock", "")), v.getOrDefault("url", ""));
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String[] p = line.split("\t", -1);
            if (!p[0].equals("pack") || p.length < 7) continue;
            out.add(new Pack(in, p[1], p[2], Integer.parseInt(p[3]), Integer.parseInt(p[4]), p[5], p[6]));
        }
    }

    /**
     * The Modrinth instance that logs in for one of another launcher: of the same game when there is
     * one, as switching is quickest between those. Null when there is none that is closed.
     */
    static Instance carrier(Path home, Path target) {
        Instance best = null;
        String game = "";
        List<Pack> all = read(home.resolve(PACKS));
        for (Pack p : all) if (p.in.folder.equals(target)) game = p.in.game;
        for (Pack p : all) {
            Instance in = p.in;
            if (!in.modrinth() || in.folder.equals(target) || PackIcon.open(in.lock)) continue;
            if (best == null || !best.game.equals(game) && in.game.equals(game)) best = in;
        }
        return best;
    }

    private boolean ready(Instance in) {
        return !in.url.isBlank() || carries();
    }

    private boolean carries() {
        for (Pack p : this.packs) if (p.in.modrinth()) return true;
        return false;
    }

    // ------------------------------------------------------------------ frame

    private void show() {
        this.frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        if (this.logo != null) this.frame.setIconImage(this.logo);
        this.frame.getContentPane().setBackground(BACK);
        this.frame.add(header(), BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(this.board, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(BACK);
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        scroll.getVerticalScrollBar().setPreferredSize(new Dimension(12, 0));
        scroll.getVerticalScrollBar().setUI(new Bar());
        this.frame.add(scroll, BorderLayout.CENTER);
        this.frame.add(footer(), BorderLayout.SOUTH);
        this.frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowActivated(WindowEvent e) {
                PackWindow.this.board.checkOpen();
            }
        });
        this.board.select(this.last != null ? this.last : this.packs.get(0));
        this.frame.setMinimumSize(new Dimension(520, 380));
        this.frame.setSize(900, 620);
        this.frame.setLocationRelativeTo(null);
        this.frame.setVisible(true);
        this.board.requestFocusInWindow();
    }

    private JComponent header() {
        JPanel bar = new JPanel(new BorderLayout(16, 0));
        bar.setBackground(BAR);
        bar.setBorder(BorderFactory.createEmptyBorder(10, 20, 10, 20));
        JComponent title = new JComponent() {
            @Override
            protected void paintComponent(Graphics graphics) {
                Graphics2D g = smooth(graphics);
                if (PackWindow.this.logo != null) g.drawImage(PackWindow.this.logo, 0, 0, 36, 36, null);
                g.setFont(font("WorldPack", Font.BOLD, 20));
                g.setColor(TEXT);
                g.drawString("WorldPack", 48, 25);
            }
        };
        title.setPreferredSize(new Dimension(180, 36));
        bar.add(title, BorderLayout.WEST);

        this.search.setFont(new Font(Font.DIALOG, Font.PLAIN, 14));
        this.search.setBackground(TILE);
        this.search.setForeground(TEXT);
        this.search.setCaretColor(TEXT);
        this.search.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(LINE),
                BorderFactory.createEmptyBorder(4, 10, 4, 10)));
        this.search.setToolTipText("Search packs");
        this.search.getAccessibleContext().setAccessibleName("Search packs");
        this.search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override
            public void insertUpdate(javax.swing.event.DocumentEvent e) {
                PackWindow.this.board.filter(PackWindow.this.search.getText());
            }

            @Override
            public void removeUpdate(javax.swing.event.DocumentEvent e) {
                insertUpdate(e);
            }

            @Override
            public void changedUpdate(javax.swing.event.DocumentEvent e) {
            }
        });
        key(this.search, KeyEvent.VK_ENTER, () -> this.board.play());
        key(this.search, KeyEvent.VK_DOWN, () -> this.board.requestFocusInWindow());
        key(this.search, KeyEvent.VK_ESCAPE, () -> {
            this.search.setText("");
            this.board.requestFocusInWindow();
        });
        JPanel right = new JPanel(new BorderLayout(10, 0));
        right.setOpaque(false);
        JLabel label = new JLabel("Search");
        label.setForeground(DIM);
        label.setLabelFor(this.search);
        right.add(label, BorderLayout.WEST);
        right.add(this.search, BorderLayout.CENTER);
        right.setPreferredSize(new Dimension(280, 36));
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private JComponent footer() {
        JPanel bar = new JPanel(new BorderLayout(16, 0));
        bar.setBackground(BAR);
        bar.setBorder(BorderFactory.createEmptyBorder(8, 20, 8, 20));
        this.status.setPreferredSize(new Dimension(100, 24));
        bar.add(this.status, BorderLayout.CENTER);
        JCheckBox close = new JCheckBox("Close the launcher after logging in", closesLauncher(this.home));
        close.setOpaque(false);
        close.setForeground(DIM);
        close.setFocusPainted(false);
        close.setToolTipText("Only a launcher WorldPack opened itself. One you had open stays open.");
        close.addActionListener(e -> {
            try {
                Files.writeString(this.home.resolve(SETTINGS_FILE), "close\t" + (close.isSelected() ? "yes" : "no") + "\n",
                        StandardCharsets.UTF_8);
            } catch (IOException x) {
                this.status.say("Could not save that: " + x.getMessage(), WARN);
            }
        });
        bar.add(close, BorderLayout.EAST);
        return bar;
    }

    static boolean closesLauncher(Path home) {
        try {
            Path file = home.resolve(SETTINGS_FILE);
            return !Files.isRegularFile(file) || !"no".equals(PackIcon.read(file).get("close"));
        } catch (IOException e) {
            return true;
        }
    }

    private void start(Pack pack) {
        if (!ready(pack.in)) {
            this.status.say("Start '" + pack.in.name + "' once from its launcher first. After that it opens from here.", WARN);
            return;
        }
        if (PackIcon.open(pack.in.lock)) {
            this.status.say("'" + pack.in.name + "' is open already. Close that game, or switch packs inside it.", WARN);
            return;
        }
        this.frame.setVisible(false);
        Map<String, String> icon = Map.of("pack", pack.name, "folder", pack.in.folder.toString(), "url", pack.in.url,
                "scheme", pack.in.url.substring(0, Math.max(0, pack.in.url.indexOf(':'))), "lock", pack.in.lock.toString());
        new Thread(() -> {
            String problem = PackIcon.launch(icon, this.home);
            SwingUtilities.invokeLater(() -> {
                if (problem == null) System.exit(0);
                this.frame.setVisible(true);
                this.status.say(problem, WARN);
            });
        }, "worldpack-start").start();
    }

    // ------------------------------------------------------------------ board

    /** The packs, painted: the last one large on top, then each instance's in a grid. */
    private final class Board extends Painted implements Scrollable {
        private static final int EDGE = 20;
        private static final int GAP = 10;
        private static final int TILE_H = 68;

        private record Cell(Pack pack, boolean large, Rectangle at) {
            Rectangle button() {
                int w = this.large ? 104 : 36;
                int h = this.large ? 40 : 36;
                return new Rectangle(this.at.x + this.at.width - w - (this.large ? 20 : 12),
                        this.at.y + (this.at.height - h) / 2, w, h);
            }
        }

        private record Heading(String title, String note, int y) {
        }

        private final List<Cell> cells = new ArrayList<>();
        private final List<Heading> headings = new ArrayList<>();
        private final java.util.Set<Path> running = new java.util.HashSet<>();
        private String filter = "";
        private int selected;
        private int hover = -1;
        private boolean overButton;
        private int height;
        private int laidOut = -1;

        Board() {
            setFocusable(true);
            setFocusTraversalKeysEnabled(true);
            getAccessibleContext().setAccessibleName("Packs");
            setToolTipText("");
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mouseMoved(MouseEvent e) {
                    point(at(e), e);
                }

                @Override
                public void mouseExited(MouseEvent e) {
                    point(-1, e);
                }

                @Override
                public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    int i = at(e);
                    if (i < 0 || !SwingUtilities.isLeftMouseButton(e)) return;
                    pick(i);
                    if (cells.get(i).button().contains(e.getPoint()) || e.getClickCount() == 2) play();
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            key(this, KeyEvent.VK_ENTER, this::play);
            key(this, KeyEvent.VK_LEFT, () -> pick(this.selected - 1));
            key(this, KeyEvent.VK_RIGHT, () -> pick(this.selected + 1));
            key(this, KeyEvent.VK_UP, () -> vertical(-1));
            key(this, KeyEvent.VK_DOWN, () -> vertical(1));
            key(this, KeyEvent.VK_HOME, () -> pick(0));
            key(this, KeyEvent.VK_END, () -> pick(this.cells.size() - 1));
            // Typing on the packs searches them.
            addKeyListener(new java.awt.event.KeyAdapter() {
                @Override
                public void keyTyped(KeyEvent e) {
                    if (e.isControlDown() || e.isAltDown() || Character.isISOControl(e.getKeyChar())) return;
                    PackWindow.this.search.requestFocusInWindow();
                    PackWindow.this.search.setText(PackWindow.this.search.getText() + e.getKeyChar());
                }
            });
        }

        void select(Pack pack) {
            arrange(860);
            for (int i = this.cells.size() - 1; i >= 0; i--) if (this.cells.get(i).pack == pack) this.selected = i;
        }

        void filter(String text) {
            this.filter = text.trim().toLowerCase(Locale.ROOT);
            this.selected = 0;
            this.hover = -1;
            this.laidOut = -1;
            PackWindow.this.status.say("", DIM);
            revalidate();
            repaint();
            scrollRectToVisible(new Rectangle(0, 0, 1, 1));
        }

        void checkOpen() {
            this.running.clear();
            for (Pack p : PackWindow.this.packs) if (PackIcon.open(p.in.lock)) this.running.add(p.in.folder);
            repaint();
        }

        void play() {
            if (this.selected >= 0 && this.selected < this.cells.size()) start(this.cells.get(this.selected).pack);
        }

        private int at(MouseEvent e) {
            for (int i = 0; i < this.cells.size(); i++) if (this.cells.get(i).at.contains(e.getPoint())) return i;
            return -1;
        }

        private void point(int i, MouseEvent e) {
            boolean button = i >= 0 && this.cells.get(i).button().contains(e.getPoint());
            if (i == this.hover && button == this.overButton) return;
            this.hover = i;
            this.overButton = button;
            setCursor(Cursor.getPredefinedCursor(button ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            repaint();
        }

        private void pick(int i) {
            if (this.cells.isEmpty()) return;
            this.selected = Math.max(0, Math.min(this.cells.size() - 1, i));
            PackWindow.this.status.say("", DIM);
            Rectangle at = new Rectangle(this.cells.get(this.selected).at);
            // With its heading, so the first row shows which instance it is.
            at.y -= 48;
            at.height += 60;
            scrollRectToVisible(at);
            repaint();
        }

        /** The nearest pack in the next row that way. */
        private void vertical(int way) {
            if (this.cells.isEmpty()) return;
            Rectangle from = this.cells.get(this.selected).at;
            int best = -1;
            long least = Long.MAX_VALUE;
            for (int i = 0; i < this.cells.size(); i++) {
                Rectangle to = this.cells.get(i).at;
                int dy = (to.y - from.y) * way;
                if (dy <= 0) continue;
                long far = dy * 10_000L + Math.abs(to.x - from.x);
                if (far < least) {
                    least = far;
                    best = i;
                }
            }
            if (best >= 0) pick(best);
        }

        private boolean matches(Pack p) {
            return this.filter.isEmpty() || (p.name + "\n" + p.group + "\n" + p.about + "\n" + p.in.name + "\n" + p.in.game)
                    .toLowerCase(Locale.ROOT).contains(this.filter);
        }

        private void arrange(int width) {
            if (width == this.laidOut) return;
            this.laidOut = width;
            this.cells.clear();
            this.headings.clear();
            int inner = Math.max(200, width - 2 * EDGE);
            int y = 18;
            if (PackWindow.this.last != null && this.filter.isEmpty()) {
                this.headings.add(new Heading("Last played", "", y));
                y += 28;
                this.cells.add(new Cell(PackWindow.this.last, true, new Rectangle(EDGE, y, inner, 104)));
                y += 104 + 22;
            }
            int columns = Math.max(1, (inner + GAP) / (250 + GAP));
            int w = (inner - GAP * (columns - 1)) / columns;
            Instance in = null;
            int column = 0;
            for (Pack p : PackWindow.this.packs) {
                if (!matches(p)) continue;
                if (p.in != in) {
                    if (in != null) y += TILE_H + 22;
                    in = p.in;
                    column = 0;
                    String note = in.name.equalsIgnoreCase(in.game) ? "" : in.game;
                    String how = !ready(in) ? "start it once from its launcher first"
                            : !in.modrinth() && carries() ? "logs in through Modrinth App" : "";
                    if (!how.isEmpty()) note += (note.isEmpty() ? "" : "  -  ") + how;
                    this.headings.add(new Heading(in.name, note, y));
                    y += 28;
                } else if (column == columns) {
                    column = 0;
                    y += TILE_H + GAP;
                }
                this.cells.add(new Cell(p, false, new Rectangle(EDGE + column * (w + GAP), y, w, TILE_H)));
                column++;
            }
            if (in != null) y += TILE_H;
            this.height = y + 20;
            this.selected = Math.max(0, Math.min(this.selected, this.cells.size() - 1));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            arrange(getWidth());
            Graphics2D g = smooth(graphics);
            for (Heading h : this.headings) {
                g.setFont(font(h.title, Font.BOLD, 14));
                g.setColor(TEXT);
                String title = fit(g, h.title, getWidth() - 2 * EDGE);
                g.drawString(title, EDGE, h.y + 15);
                int after = EDGE + g.getFontMetrics().stringWidth(title) + 12;
                g.setFont(font(h.note, Font.PLAIN, 13));
                g.setColor(DIM);
                g.drawString(fit(g, h.note, getWidth() - EDGE - after), after, h.y + 15);
            }
            Rectangle clip = g.getClipBounds();
            for (int i = 0; i < this.cells.size(); i++) {
                if (clip == null || this.cells.get(i).at.intersects(clip)) paint(g, this.cells.get(i), i);
            }
            if (this.cells.isEmpty()) {
                g.setFont(font("", Font.PLAIN, 15));
                g.setColor(DIM);
                g.drawString("No pack matches that search.", EDGE, 40);
            }
        }

        private void paint(Graphics2D g, Cell cell, int i) {
            Pack p = cell.pack;
            Rectangle r = cell.at;
            boolean chosen = i == this.selected;
            boolean over = i == this.hover;
            g.setColor(over ? TILE_HOVER : TILE);
            g.fillRoundRect(r.x, r.y, r.width, r.height, 12, 12);
            g.setColor(chosen ? ACCENT : LINE);
            g.setStroke(new BasicStroke(chosen ? 2 : 1));
            g.drawRoundRect(r.x, r.y, r.width - 1, r.height - 1, 12, 12);

            int size = cell.large ? 72 : 44;
            int pad = (r.height - size) / 2;
            BufferedImage image = picture(p.picture);
            if (image != null) drawFitted(g, image, r.x + pad, r.y + pad, size);

            boolean button = cell.large || chosen || over;
            int x = r.x + pad + size + (cell.large ? 18 : 12);
            int room = (button ? cell.button().x : r.x + r.width) - 10 - x;
            g.setFont(font(p.title(), Font.BOLD, cell.large ? 20 : 14));
            g.setColor(ready(p.in) ? TEXT : DIM);
            g.drawString(fit(g, p.title(), room), x, r.y + (cell.large ? 46 : 30));
            String sub = count(p.mods, "mod") + (p.worlds > 0 ? ", " + count(p.worlds, "world") : "");
            if (cell.large) sub = p.in.name + "  -  " + sub;
            else if (!p.group.isBlank()) sub = p.group + "  -  " + sub;
            boolean playing = this.running.contains(p.in.folder);
            if (playing && cell.large) sub = "This instance is open now";
            g.setFont(font(sub, Font.PLAIN, cell.large ? 14 : 12));
            g.setColor(playing && cell.large ? WARN : DIM);
            g.drawString(fit(g, sub, room), x, r.y + (cell.large ? 70 : 48));

            if (!button) return;
            Rectangle b = cell.button();
            g.setColor(!ready(p.in) || playing ? LINE : over && this.overButton ? ACCENT_HOVER : ACCENT);
            g.fillRoundRect(b.x, b.y, b.width, b.height, 10, 10);
            g.setColor(Color.WHITE);
            int tx = b.x + (cell.large ? 24 : 13);
            int ty = b.y + b.height / 2;
            g.fill(new Polygon(new int[]{tx, tx, tx + 12}, new int[]{ty - 7, ty + 7, ty}, 3));
            if (cell.large) {
                g.setFont(font("Play", Font.BOLD, 15));
                g.drawString("Play", tx + 22, ty + 5);
            }
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            int i = at(e);
            // A tooltip is a label: a leading space keeps a name that starts with <html> plain.
            if (i < 0) return null;
            Pack p = this.cells.get(i).pack;
            return " " + p.title() + (p.about.isBlank() ? "" : ": " + p.about) + " ";
        }

        @Override
        public Dimension getPreferredSize() {
            arrange(getParent() == null || getParent().getWidth() == 0 ? 860 : getParent().getWidth());
            return new Dimension(200, this.height);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return 24;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return visible.height - 60;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return getParent() != null && getParent().getHeight() > this.height;
        }
    }

    // ---------------------------------------------------------------- drawing

    /** Drawn by us, but still there for a screen reader: a bare component has no name to read. */
    private abstract static class Painted extends JComponent {
        @Override
        public javax.accessibility.AccessibleContext getAccessibleContext() {
            if (this.accessibleContext == null) this.accessibleContext = new AccessibleJComponent() {
                @Override
                public javax.accessibility.AccessibleRole getAccessibleRole() {
                    return javax.accessibility.AccessibleRole.PANEL;
                }
            };
            return this.accessibleContext;
        }
    }

    /** One line of text at the bottom. */
    private static final class Line extends Painted {
        private String text = "";
        private Color colour = DIM;

        void say(String text, Color colour) {
            this.text = text;
            this.colour = colour;
            setToolTipText(text.isBlank() ? null : " " + text);
            getAccessibleContext().setAccessibleName(text);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = smooth(graphics);
            g.setFont(font(this.text, Font.PLAIN, 13));
            g.setColor(this.colour);
            g.drawString(fit(g, this.text, getWidth()), 0, 16);
        }
    }

    /** A plain dark scroll bar: the standard one is a white stripe on this window. */
    private static final class Bar extends javax.swing.plaf.basic.BasicScrollBarUI {
        @Override
        protected void configureScrollBarColors() {
            this.trackColor = BACK;
            this.thumbColor = LINE;
        }

        @Override
        protected javax.swing.JButton createDecreaseButton(int orientation) {
            javax.swing.JButton none = new javax.swing.JButton();
            none.setPreferredSize(new Dimension(0, 0));
            return none;
        }

        @Override
        protected javax.swing.JButton createIncreaseButton(int orientation) {
            return createDecreaseButton(orientation);
        }

        @Override
        protected void paintThumb(Graphics graphics, JComponent c, Rectangle r) {
            Graphics2D g = smooth(graphics);
            g.setColor(isDragging || isThumbRollover() ? DIM : LINE);
            g.fillRoundRect(r.x + 2, r.y + 2, r.width - 4, r.height - 4, 8, 8);
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle r) {
            g.setColor(BACK);
            g.fillRect(r.x, r.y, r.width, r.height);
        }
    }

    private BufferedImage picture(String file) {
        return this.pictures.computeIfAbsent(file, f -> {
            BufferedImage image = null;
            try {
                if (!f.isBlank() && Files.isRegularFile(Path.of(f))) image = ImageIO.read(Path.of(f).toFile());
            } catch (IOException | RuntimeException e) {
                System.err.println("Could not read " + f + ": " + e);
            }
            return image == null ? this.logo : image;
        });
    }

    private static BufferedImage load(java.net.URL from) {
        try {
            return from == null ? null : ImageIO.read(from);
        } catch (IOException e) {
            return null;
        }
    }

    private static void drawFitted(Graphics2D g, BufferedImage image, int x, int y, int size) {
        double scale = Math.min(size / (double) image.getWidth(), size / (double) image.getHeight());
        int w = (int) Math.round(image.getWidth() * scale);
        int h = (int) Math.round(image.getHeight() * scale);
        // Small pictures are pixel art and stay sharp.
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, scale > 1 ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                : RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(image, x + (size - w) / 2, y + (size - h) / 2, w, h, null);
    }

    private static Graphics2D smooth(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return g;
    }

    /** Windows' own font, or Java's mixed one for a name with letters that font lacks. */
    private static Font font(String text, int style, int size) {
        Font own = new Font("Segoe UI", style, size);
        return own.canDisplayUpTo(text) < 0 ? own : new Font(Font.DIALOG, style, size);
    }

    private static String fit(Graphics2D g, String text, int width) {
        FontMetrics m = g.getFontMetrics();
        if (m.stringWidth(text) <= width) return text;
        int end = text.length();
        while (end > 0 && m.stringWidth(text.substring(0, end) + "...") > width) end = text.offsetByCodePoints(end, -1);
        return text.substring(0, end).stripTrailing() + "...";
    }

    private static String count(int n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    private static void key(JComponent on, int code, Runnable run) {
        Object name = "worldpack-" + code;
        on.getInputMap(JComponent.WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, 0), name);
        on.getActionMap().put(name, new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                run.run();
            }
        });
    }
}
