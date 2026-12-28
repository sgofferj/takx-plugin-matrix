package net.gofferje.takx.matrix.ui;

import javax.imageio.ImageIO;
import javax.swing.ImageIcon;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Loads bundled Twemoji images for Matrix SAS verification symbols. */
final class EmojiImages
{
    private static final Map<String, ImageIcon> CACHE = new ConcurrentHashMap<>();

    private EmojiImages()
    {
    }

    static String resourceKey(String symbol)
    {
        if (symbol == null)
        {
            return "";
        }
        StringBuilder key = new StringBuilder();
        symbol.codePoints()
            .filter(codePoint -> codePoint != 0xFE0F && codePoint != 0xFE0E)
            .forEach(codePoint ->
            {
                if (key.length() > 0)
                {
                    key.append('-');
                }
                key.append(Integer.toHexString(codePoint));
            });
        return key.toString();
    }

    static ImageIcon icon(String symbol, int size)
    {
        if (symbol == null || symbol.isBlank() || size <= 0)
        {
            return null;
        }
        String key = resourceKey(symbol);
        if (key.isEmpty())
        {
            return null;
        }
        return CACHE.computeIfAbsent(key + "@" + size, ignored -> load(key, size));
    }

    private static ImageIcon load(String key, int size)
    {
        try (InputStream input = EmojiImages.class.getResourceAsStream("/emoji/" + key + ".png"))
        {
            if (input == null)
            {
                return null;
            }
            BufferedImage source = ImageIO.read(input);
            if (source == null)
            {
                return null;
            }
            BufferedImage scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = scaled.createGraphics();
            try
            {
                graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                graphics.drawImage(source, 0, 0, size, size, null);
            }
            finally
            {
                graphics.dispose();
            }
            return new ImageIcon(scaled);
        }
        catch (IOException e)
        {
            return null;
        }
    }
}
