package net.gofferje.takx.matrix.ui;

import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JTextField;
import javax.swing.UIManager;
import java.awt.Color;
import java.awt.Font;

/** Consistent light/dark palette matched to the current TAKX look and feel brightness. */
final class UiPalette
{
    final Color window;
    final Color sidebar;
    final Color surface;
    final Color surfaceAlt;
    final Color border;
    final Color text;
    final Color muted;
    final Color accent;
    final Color accentText;
    final Color ownBubble;
    final Color ownBubbleText;
    final Color ownBubbleLink;
    final Color otherBubble;
    final Color otherBubbleText;
    final Color otherBubbleLink;
    final Color codeText;
    final Color selected;
    final Color hover;
    final Color success;
    final Color warning;
    final Color danger;
    final Color badgeText;
    final Color[] avatars;

    private UiPalette(boolean dark)
    {
        if (dark)
        {
            window = new Color(0x181A1D);
            sidebar = new Color(0x111316);
            surface = new Color(0x23272D);
            surfaceAlt = new Color(0x2C3138);
            border = new Color(0x3A4048);
            text = new Color(0xE9EEF3);
            muted = new Color(0x929DAA);
            accent = new Color(0x3D8BDE);
            accentText = Color.WHITE;
            ownBubble = new Color(0x24507A);
            ownBubbleText = new Color(0xF2F7FC);
            ownBubbleLink = new Color(0xA9D3FF);
            otherBubble = new Color(0x2E343C);
            otherBubbleText = text;
            otherBubbleLink = new Color(0x7FBEFF);
            codeText = new Color(0xE7C07B);
            selected = new Color(0x253445);
            hover = new Color(0x1E232A);
            success = new Color(0x4AB77D);
            warning = new Color(0xD9A441);
            danger = new Color(0xE26464);
        }
        else
        {
            window = new Color(0xFFFFFF);
            sidebar = new Color(0xF4F5F7);
            surface = new Color(0xFFFFFF);
            surfaceAlt = new Color(0xF0F2F5);
            border = new Color(0xD7DCE2);
            text = new Color(0x1D2126);
            muted = new Color(0x68727E);
            accent = new Color(0x2367B5);
            accentText = Color.WHITE;
            ownBubble = new Color(0xDCEBFF);
            ownBubbleText = new Color(0x102A43);
            ownBubbleLink = new Color(0x14508F);
            otherBubble = new Color(0xF0F2F5);
            otherBubbleText = text;
            otherBubbleLink = new Color(0x1A5FA8);
            codeText = new Color(0x8A3B12);
            selected = new Color(0xDDE9F7);
            hover = new Color(0xECEFF3);
            success = new Color(0x218358);
            warning = new Color(0xA86A12);
            danger = new Color(0xC63D3D);
        }
        badgeText = Color.WHITE;
        avatars = new Color[] {
            new Color(0x2F7F8F), new Color(0x5C6BC0), new Color(0x8E5AA9),
            new Color(0x2E8B57), new Color(0xC06C3A), new Color(0x3D7EC4),
            new Color(0xB0526B), new Color(0x6B7C93)
        };
    }

    static UiPalette current()
    {
        Color base = UIManager.getColor("Panel.background");
        if (base == null)
        {
            return new UiPalette(true);
        }
        double luminance = (0.2126 * base.getRed() + 0.7152 * base.getGreen() + 0.0722 * base.getBlue()) / 255.0;
        return new UiPalette(luminance < 0.5);
    }

    Color avatarColor(String seed)
    {
        int hash = seed == null ? 0 : seed.hashCode();
        return avatars[Math.floorMod(hash, avatars.length)];
    }

    static void stylePrimaryButton(AbstractButton button, UiPalette palette)
    {
        styleButton(button, palette.accent, palette.accentText);
    }

    static void styleSecondaryButton(AbstractButton button, UiPalette palette)
    {
        styleButton(button, palette.surfaceAlt, palette.text);
    }

    static void styleGhostButton(AbstractButton button, UiPalette palette)
    {
        styleButton(button, palette.sidebar, palette.text);
    }

    private static void styleButton(AbstractButton button, Color background, Color foreground)
    {
        button.setFocusPainted(false);
        button.setOpaque(true);
        button.setContentAreaFilled(true);
        button.setBorderPainted(false);
        button.setBackground(background);
        button.setForeground(foreground);
        button.setFont(button.getFont().deriveFont(Font.BOLD, 13f));
        button.setBorder(BorderFactory.createEmptyBorder(8, 14, 8, 14));
    }

    static void styleField(JTextField field, UiPalette palette)
    {
        field.setBackground(palette.surface);
        field.setForeground(palette.text);
        field.setCaretColor(palette.text);
        field.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(palette.border),
            BorderFactory.createEmptyBorder(7, 9, 7, 9)));
    }
}
