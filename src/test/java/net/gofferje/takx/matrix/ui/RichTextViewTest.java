package net.gofferje.takx.matrix.ui;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidCatchingThrowable"})
class RichTextViewTest
{
    @Test
    void rendersLinksClickableAndWrapsLongText() throws Exception
    {
        AtomicReference<RichTextView> viewRef = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() ->
        {
            try
            {
                RichTextView view = new RichTextView(
                    RichTextParser.parsePlain("Open https://example.org now"),
                    new Font(Font.SANS_SERIF, Font.PLAIN, 14),
                    Color.BLACK,
                    Color.BLUE,
                    Color.ORANGE,
                    360,
                    href ->
                    {
                    });
                view.setSize(view.getPreferredSize());
                BufferedImage image = new BufferedImage(Math.max(1, view.getWidth()),
                    Math.max(1, view.getHeight()), BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = image.createGraphics();
                view.paint(graphics);
                graphics.dispose();
                viewRef.set(view);
            }
            catch (Throwable error)
            {
                failure.set(error);
            }
        });
        assertThat(failure.get()).isNull();
        RichTextView view = viewRef.get();
        String found = null;
        for (int x = 0; x < view.getPreferredSize().width; x++)
        {
            String link = view.linkAt(x, 8);
            if (link != null)
            {
                found = link;
                break;
            }
        }
        assertThat(found).isEqualTo("https://example.org");
        assertThat(view.plainText()).contains("https://example.org");
    }

    @Test
    void htmlFormattingAndLongWordsStayBounded() throws Exception
    {
        AtomicReference<DimensionHolder> size = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() ->
        {
            try
            {
                RichTextView view = new RichTextView(
                    RichTextParser.parseHtml("<b>Bold</b> " + "x".repeat(400)),
                    new Font(Font.SANS_SERIF, Font.PLAIN, 14),
                    Color.BLACK,
                    Color.BLUE,
                    Color.ORANGE,
                    200,
                    href ->
                    {
                    });
                size.set(new DimensionHolder(
                    view.getPreferredSize().width, view.getPreferredSize().height));
            }
            catch (Throwable error)
            {
                failure.set(error);
            }
        });
        assertThat(failure.get()).isNull();
        assertThat(size.get().width()).isLessThanOrEqualTo(200);
        assertThat(size.get().height()).isGreaterThan(30);
    }

    private record DimensionHolder(int width, int height)
    {
    }
}
