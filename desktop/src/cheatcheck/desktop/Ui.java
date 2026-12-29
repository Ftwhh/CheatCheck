package cheatcheck.desktop;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicButtonUI;
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.*;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;

/** The Crawford look: night blue, snow and gold, taken from the server logo. */
final class Ui {
    static final Color NIGHT = new Color(0x0E1A2B), SIDE = new Color(0x16263C), FIELD = new Color(0x0A1422),
            LINE = new Color(0x3A5677), SNOW = new Color(0xEEF5FB), DIM = new Color(0xA5BAD0),
            GOLD = new Color(0xF2C230), INK = new Color(0x1B1504), BLURPLE = new Color(0x5865F2);
    private static final String FAMILY = pickFont();

    private Ui() {
    }

    private static String pickFont() {
        for (String f : GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames())
            if (f.equals("Segoe UI")) return f;
        return Font.SANS_SERIF;
    }

    static Font font(int style, int size) {
        return new Font(FAMILY, style, size);
    }

    static BufferedImage logo() {
        try (InputStream in = Ui.class.getResourceAsStream("/logo.png")) {
            return ImageIO.read(in);
        } catch (IOException | IllegalArgumentException e) {
            return new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        }
    }

    private static Graphics2D smooth(Graphics g) {
        Graphics2D q = (Graphics2D) g.create();
        q.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        q.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        q.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return q;
    }

    static JComponent picture(BufferedImage img, int size) {
        JComponent c = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D q = smooth(g);
                q.setClip(new RoundRectangle2D.Float(0, 0, size, size, 28, 28));
                q.drawImage(img, 0, 0, size, size, null);
                q.dispose();
            }
        };
        c.setPreferredSize(new Dimension(size, size));
        c.setMaximumSize(new Dimension(size, size));
        return c;
    }

    static JButton button(String text, Color back, Color ink) {
        JButton b = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D q = smooth(g);
                Color c = back == null ? Ui.NIGHT : back;
                if (getModel().isPressed()) c = c.darker();
                else if (getModel().isRollover()) c = back == null ? SIDE : mix(c, Color.WHITE, .15f);
                q.setColor(c);
                q.fillRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 14, 14);
                if (back == null || isFocusOwner()) {
                    q.setColor(isFocusOwner() ? SNOW : LINE);
                    q.setStroke(new BasicStroke(isFocusOwner() ? 2 : 1.4f));
                    q.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 14, 14);
                }
                q.dispose();
                super.paintComponent(g);
            }
        };
        b.setUI(new BasicButtonUI());
        b.setForeground(ink);
        b.setFont(font(Font.BOLD, 15));
        b.setContentAreaFilled(false);
        b.setBorder(new EmptyBorder(11, 20, 12, 20));
        b.setFocusPainted(false);
        b.setRolloverEnabled(true);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return b;
    }

    private static Color mix(Color a, Color b, float k) {
        return new Color(Math.round(a.getRed() + (b.getRed() - a.getRed()) * k), Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * k),
                Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * k));
    }

    static void style(JTextField f, int size) {
        f.setFont(font(Font.BOLD, size));
        f.setBackground(FIELD);
        f.setForeground(SNOW);
        f.setCaretColor(GOLD);
        f.setSelectionColor(GOLD);
        f.setSelectedTextColor(INK);
        edge(f, LINE);
        f.addFocusListener(new FocusAdapter() {
            @Override
            public void focusGained(FocusEvent e) {
                edge(f, GOLD);
            }

            @Override
            public void focusLost(FocusEvent e) {
                edge(f, LINE);
            }
        });
    }

    private static void edge(JTextField f, Color c) {
        f.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(c, 2), new EmptyBorder(7, 11, 7, 11)));
    }

    static JLabel label(String s, int style, int size, Color c) {
        JLabel l = new JLabel(s);
        l.setFont(font(style, size));
        l.setForeground(c);
        return l;
    }

    static JTextArea text(String s, int size, Color c) {
        JTextArea t = new JTextArea(s);
        t.setFont(font(Font.PLAIN, size));
        t.setForeground(c);
        t.setEditable(false);
        t.setFocusable(false);
        t.setOpaque(false);
        t.setLineWrap(true);
        t.setWrapStyleWord(true);
        t.setBorder(null);
        return t;
    }

    static Icon box(boolean on) {
        return new Icon() {
            public int getIconWidth() { return 24; }
            public int getIconHeight() { return 24; }

            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D q = smooth(g);
                q.translate(x, y);
                q.setColor(on ? GOLD : FIELD);
                q.fillRoundRect(1, 1, 21, 21, 7, 7);
                q.setColor(c.isFocusOwner() ? SNOW : on ? GOLD : LINE);
                q.setStroke(new BasicStroke(2));
                q.drawRoundRect(1, 1, 21, 21, 7, 7);
                if (on) {
                    q.setColor(INK);
                    q.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    q.drawPolyline(new int[]{6, 10, 17}, new int[]{12, 16, 8}, 3);
                }
                q.dispose();
            }
        };
    }

    static JScrollPane scroll(JComponent c) {
        JScrollPane s = new JScrollPane(c, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        s.setBorder(BorderFactory.createLineBorder(LINE, 1));
        s.getViewport().setBackground(FIELD);
        s.getVerticalScrollBar().setPreferredSize(new Dimension(10, 0));
        s.getVerticalScrollBar().setUI(new BasicScrollBarUI() {
            @Override
            protected void configureScrollBarColors() {
                thumbColor = LINE;
                trackColor = FIELD;
            }

            @Override
            protected JButton createDecreaseButton(int o) {
                return none();
            }

            @Override
            protected JButton createIncreaseButton(int o) {
                return none();
            }

            private JButton none() {
                JButton b = new JButton();
                b.setPreferredSize(new Dimension(0, 0));
                return b;
            }
        });
        return s;
    }
}
