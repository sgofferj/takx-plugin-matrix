package net.gofferje.takx.matrix.ui;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;

final class AvatarIcon extends JComponent
{
    private static final int AVATAR_LETTERS = 2;

    private final String initialLetters;
    private final Color color;
    private final int size;
    private final Image image;

    AvatarIcon(String name, Color color, int size)
    {
        this(name, color, size, null);
    }

    AvatarIcon(String name, Color color, int size, Image image)
    {
        this.initialLetters = initials(name);
        this.color = color;
        this.size = size;
        this.image = image;
        setOpaque(false);
        setPreferredSize(new Dimension(size, size));
        setMinimumSize(new Dimension(size, size));
        setMaximumSize(new Dimension(size, size));
    }

    static String initials(String name)
    {
        if (name == null || name.isBlank())
        {
            return "?";
        }
        String cleaned = name.replace("@", " ").replace("!", " ").replace("#", " ").trim();
        String[] parts = cleaned.split("[\\s._:\\-\\[\\]()/+]+");
        StringBuilder builder = new StringBuilder();
        for (String part : parts)
        {
            int letter = part.codePoints().filter(Character::isLetter).findFirst().orElse(-1);
            if (letter >= 0)
            {
                builder.appendCodePoint(Character.toUpperCase(letter));
                if (builder.codePointCount(0, builder.length()) == AVATAR_LETTERS)
                {
                    break;
                }
            }
        }
        return builder.length() == 0 ? "#" : builder.toString();
    }

    @Override
    protected void paintComponent(Graphics graphics)
    {
        Graphics2D g = (Graphics2D) graphics.create();
        try
        {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            int diameter = size - 2;
            if (!paintImage(g, diameter))
            {
                g.setColor(color);
                g.fillOval(1, 1, diameter, diameter);
                g.setColor(Color.WHITE);
                Font baseFont = getFont();
                if (baseFont == null)
                {
                    baseFont = new Font(Font.SANS_SERIF, Font.BOLD, 12);
                }
                g.setFont(baseFont.deriveFont(Font.BOLD, Math.max(11f, size * 0.36f)));
                FontMetrics metrics = g.getFontMetrics();
                int width = metrics.stringWidth(initialLetters);
                int x = (size - width) / 2;
                int y = (size - metrics.getHeight()) / 2 + metrics.getAscent();
                g.drawString(initialLetters, x, y);
            }
        }
        finally
        {
            g.dispose();
        }
    }

    private boolean paintImage(Graphics2D g, int diameter)
    {
        if (image == null)
        {
            return false;
        }
        int imageWidth = image.getWidth(this);
        int imageHeight = image.getHeight(this);
        if (imageWidth <= 0 || imageHeight <= 0)
        {
            return false;
        }
        double scale = Math.max(diameter / (double) imageWidth, diameter / (double) imageHeight);
        int width = (int) Math.ceil(imageWidth * scale);
        int height = (int) Math.ceil(imageHeight * scale);
        int x = 1 + (diameter - width) / 2;
        int y = 1 + (diameter - height) / 2;
        g.setClip(new Ellipse2D.Float(1f, 1f, diameter, diameter));
        g.drawImage(image, x, y, width, height, this);
        return true;
    }
}
