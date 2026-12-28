package net.gofferje.takx.matrix.ui;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

final class RoundedPanel extends JPanel
{
    private final int radius;
    private Color fill;

    RoundedPanel(Color fill, int radius)
    {
        this.fill = fill;
        this.radius = radius;
        setOpaque(false);
    }

    void setFill(Color fill)
    {
        this.fill = fill;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics)
    {
        Graphics2D g = (Graphics2D) graphics.create();
        try
        {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(fill);
            g.fillRoundRect(0, 0, getWidth(), getHeight(), radius, radius);
        }
        finally
        {
            g.dispose();
        }
        super.paintComponent(graphics);
    }
}
