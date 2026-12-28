package net.gofferje.takx.matrix.ui;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class AvatarIconTest
{
    @Test
    void avatarImageIsPaintedInsideCircle()
    {
        BufferedImage source = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        Graphics2D sourceGraphics = source.createGraphics();
        sourceGraphics.setColor(Color.RED);
        sourceGraphics.fillRect(0, 0, 8, 8);
        sourceGraphics.dispose();

        AvatarIcon icon = new AvatarIcon("Ops", Color.BLUE, 40, source);
        icon.setSize(40, 40);
        BufferedImage target = new BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = target.createGraphics();
        icon.paint(graphics);
        graphics.dispose();

        Color center = new Color(target.getRGB(20, 20), true);
        Color corner = new Color(target.getRGB(0, 0), true);
        assertThat(center.getRed()).isGreaterThan(150);
        assertThat(center.getBlue()).isLessThan(100);
        assertThat(corner.getAlpha()).isZero();
    }

    @Test
    void initialsUseLettersAndNeverNumbers()
    {
        assertThat(AvatarIcon.initials("FinNOTAM 2026")).isEqualTo("F");
        assertThat(AvatarIcon.initials("10 Ops Team")).isEqualTo("OT");
        assertThat(AvatarIcon.initials("Room 42")).isEqualTo("R");
        assertThat(AvatarIcon.initials("123 456")).isEqualTo("#");
        assertThat(AvatarIcon.initials("Ops Team")).isEqualTo("OT");
    }

    @Test
    void initialsFallbackPaintsWithoutImage()
    {
        AvatarIcon icon = new AvatarIcon("Ops Team", Color.BLUE, 32);
        icon.setSize(32, 32);
        BufferedImage target = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = target.createGraphics();
        icon.paint(graphics);
        graphics.dispose();

        assertThat(new Color(target.getRGB(16, 16), true).getAlpha()).isGreaterThan(0);
    }
}
