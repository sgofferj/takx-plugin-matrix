package net.gofferje.takx.matrix.ui;

import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Lightweight styled text renderer for message bubbles with clickable links. */
@SuppressWarnings({
    "PMD.AvoidInstantiatingObjectsInLoops",
    "PMD.CognitiveComplexity",
    "PMD.GodClass"
})
public final class RichTextView extends JComponent
{
    private static final int PADDING_X = 2;
    private static final int PADDING_Y = 2;
    private static final int MIN_CONTENT_WIDTH = 80;
    private static final int MIN_PREFERRED_WIDTH = 28;
    private static final int MIN_LINE_HEIGHT = 16;
    private static final char LINE_FEED = '\n';

    private record Atom(String text, Font font, Color color, boolean underline, boolean strike,
        String href)
    {
    }

    private record PlacedAtom(Atom atom, int x, int width)
    {
    }

    private static final class Line
    {
        private final List<PlacedAtom> atoms = new ArrayList<>();
        private int width;
    }

    private static final class LineHolder
    {
        private Line line;

        private LineHolder(Line line)
        {
            this.line = line;
        }
    }

    private record LinkRegion(int x, int y, int width, int height, String href)
    {
    }

    private final List<Line> lines = new ArrayList<>();
    private final List<LinkRegion> links = new ArrayList<>();
    private final int lineHeight;
    private final int ascent;
    private final Color baseColor;
    private final Color linkColor;
    private final Color codeColor;
    private final Consumer<String> linkHandler;
    private final String accessibleText;

    public RichTextView(
        List<RichTextParser.Span> spans,
        Font baseFont,
        Color foreground,
        Color linkColor,
        Color codeColor,
        int maxWidth,
        Consumer<String> linkHandler)
    {
        this.linkHandler = linkHandler;
        this.baseColor = foreground;
        this.linkColor = linkColor;
        this.codeColor = codeColor;
        setOpaque(false);
        setBorder(null);
        setAlignmentX(LEFT_ALIGNMENT);
        int effectiveMaxWidth = Math.max(MIN_CONTENT_WIDTH, maxWidth);
        Font safeBase = baseFont == null ? new Font(Font.SANS_SERIF, Font.PLAIN, 14) : baseFont;
        FontMetrics metrics = getFontMetrics(safeBase);
        if (metrics == null)
        {
            metrics = new javax.swing.JLabel().getFontMetrics(safeBase);
        }
        lineHeight = Math.max(MIN_LINE_HEIGHT, metrics.getHeight());
        ascent = metrics.getAscent();
        List<RichTextParser.Span> safeSpans = spans == null ? List.of() : spans;
        buildLayout(safeSpans, safeBase, metrics, effectiveMaxWidth);
        rebuildLinks();
        StringBuilder plain = new StringBuilder();
        for (RichTextParser.Span span : safeSpans)
        {
            plain.append(span.text());
        }
        accessibleText = plain.toString();
        if (getAccessibleContext() != null)
        {
            getAccessibleContext().setAccessibleName(accessibleText);
        }
        int maxLineWidth = 0;
        for (Line line : lines)
        {
            maxLineWidth = Math.max(maxLineWidth, line.width);
        }
        int preferredWidth = Math.min(effectiveMaxWidth,
            Math.max(MIN_PREFERRED_WIDTH, maxLineWidth + PADDING_X * 2));
        int preferredHeight = Math.max(lineHeight + PADDING_Y * 2,
            lines.size() * lineHeight + PADDING_Y * 2);
        setPreferredSize(new Dimension(preferredWidth, preferredHeight));
        setMinimumSize(new Dimension(MIN_PREFERRED_WIDTH, lineHeight));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, preferredHeight));
        installMouseHandling();
    }

    public String plainText()
    {
        return accessibleText;
    }

    String linkAt(int x, int y)
    {
        for (LinkRegion link : links)
        {
            if (link.x() <= x && x < link.x() + link.width()
                && link.y() <= y && y < link.y() + link.height())
            {
                return link.href();
            }
        }
        return null;
    }

    private void buildLayout(
        List<RichTextParser.Span> spans,
        Font baseFont,
        FontMetrics baseMetrics,
        int maxWidth)
    {
        LineHolder current = new LineHolder(new Line());
        for (RichTextParser.Span span : spans)
        {
            if (span == null || span.text().isEmpty())
            {
                continue;
            }
            Font font = fontFor(span, baseFont);
            Color color = span.href() != null
                ? linkColor
                : span.code() ? codeColor : baseColor;
            Atom base = new Atom("", font, color, span.underline() || span.href() != null,
                span.strike(), span.href());
            FontMetrics metrics = getFontMetrics(font);
            if (metrics == null)
            {
                metrics = baseMetrics;
            }
            String text = span.text();
            int index = 0;
            while (index < text.length())
            {
                int codePoint = text.codePointAt(index);
                if (codePoint == LINE_FEED)
                {
                    finishLine(current.line);
                    current.line = new Line();
                    index += Character.charCount(codePoint);
                    continue;
                }
                if (isBreakableSpace(codePoint))
                {
                    int start = index;
                    while (index < text.length())
                    {
                        int next = text.codePointAt(index);
                        if (!isBreakableSpace(next))
                        {
                            break;
                        }
                        index += Character.charCount(next);
                    }
                    String spaces = text.substring(start, index);
                    Atom atom = new Atom(spaces, base.font(), base.color(), base.underline(),
                        base.strike(), base.href());
                    appendSpace(current, atom, metrics.stringWidth(spaces), maxWidth);
                    continue;
                }
                int start = index;
                while (index < text.length())
                {
                    int next = text.codePointAt(index);
                    if (next == LINE_FEED || isBreakableSpace(next))
                    {
                        break;
                    }
                    index += Character.charCount(next);
                }
                String word = text.substring(start, index);
                Atom atom = new Atom(word, base.font(), base.color(), base.underline(),
                    base.strike(), base.href());
                appendWord(current, atom, metrics, maxWidth);
            }
        }
        if (!current.line.atoms.isEmpty() || lines.isEmpty())
        {
            finishLine(current.line);
        }
        while (lines.size() > 1 && lines.get(lines.size() - 1).atoms.isEmpty())
        {
            lines.remove(lines.size() - 1);
        }
    }

    private static boolean isBreakableSpace(int codePoint)
    {
        return codePoint == ' ' || codePoint == '\t';
    }

    private static Font fontFor(RichTextParser.Span span, Font base)
    {
        int style = Font.PLAIN;
        if (span.bold())
        {
            style |= Font.BOLD;
        }
        if (span.italic())
        {
            style |= Font.ITALIC;
        }
        String family = span.code() ? Font.MONOSPACED : base.getFamily();
        return new Font(family, style, base.getSize());
    }

    private void appendWord(LineHolder holder, Atom atom, FontMetrics metrics, int maxWidth)
    {
        int width = metrics.stringWidth(atom.text());
        if (holder.line.width + width <= maxWidth
            || holder.line.atoms.isEmpty() && width <= maxWidth)
        {
            place(holder.line, atom, width);
            return;
        }
        if (!holder.line.atoms.isEmpty())
        {
            finishLine(holder.line);
            holder.line = new Line();
        }
        if (width <= maxWidth)
        {
            place(holder.line, atom, width);
            return;
        }
        StringBuilder chunk = new StringBuilder();
        int chunkWidth = 0;
        int offset = 0;
        String text = atom.text();
        while (offset < text.length())
        {
            int codePoint = text.codePointAt(offset);
            String piece = new String(Character.toChars(codePoint));
            int pieceWidth = metrics.stringWidth(piece);
            if (chunkWidth + pieceWidth > maxWidth && !chunk.isEmpty())
            {
                place(holder.line, new Atom(chunk.toString(), atom.font(), atom.color(),
                    atom.underline(), atom.strike(), atom.href()), chunkWidth);
                finishLine(holder.line);
                holder.line = new Line();
                chunk.setLength(0);
                chunkWidth = 0;
            }
            chunk.append(piece);
            chunkWidth += pieceWidth;
            offset += Character.charCount(codePoint);
        }
        if (!chunk.isEmpty())
        {
            place(holder.line, new Atom(chunk.toString(), atom.font(), atom.color(),
                atom.underline(), atom.strike(), atom.href()), chunkWidth);
        }
    }

    private void appendSpace(LineHolder holder, Atom atom, int width, int maxWidth)
    {
        if (holder.line.atoms.isEmpty())
        {
            return;
        }
        if (holder.line.width + width > maxWidth)
        {
            finishLine(holder.line);
            holder.line = new Line();
            return;
        }
        place(holder.line, atom, width);
    }

    private void place(Line line, Atom atom, int width)
    {
        line.atoms.add(new PlacedAtom(atom, line.width, width));
        line.width += width;
    }

    private void finishLine(Line line)
    {
        while (!line.atoms.isEmpty())
        {
            PlacedAtom last = line.atoms.get(line.atoms.size() - 1);
            if (last.atom().text().isBlank())
            {
                line.atoms.remove(line.atoms.size() - 1);
                line.width -= last.width();
            }
            else
            {
                break;
            }
        }
        lines.add(line);
    }

    private void rebuildLinks()
    {
        links.clear();
        int lineIndex = 0;
        for (Line line : lines)
        {
            int top = PADDING_Y + lineIndex * lineHeight;
            for (PlacedAtom placed : line.atoms)
            {
                String href = placed.atom().href();
                if (href != null && !href.isEmpty())
                {
                    links.add(new LinkRegion(
                        PADDING_X + placed.x(), top, Math.max(1, placed.width()),
                        lineHeight, href));
                }
            }
            lineIndex++;
        }
    }

    private void installMouseHandling()
    {
        addMouseListener(new MouseAdapter()
        {
            @Override
            public void mouseClicked(MouseEvent event)
            {
                if (!SwingUtilities.isLeftMouseButton(event))
                {
                    return;
                }
                String href = linkAt(event.getX(), event.getY());
                if (href != null && linkHandler != null)
                {
                    linkHandler.accept(href);
                }
            }

            @Override
            public void mouseExited(MouseEvent event)
            {
                setCursor(Cursor.getDefaultCursor());
                setToolTipText(null);
            }
        });
        addMouseMotionListener(new MouseAdapter()
        {
            @Override
            public void mouseMoved(MouseEvent event)
            {
                String href = linkAt(event.getX(), event.getY());
                setCursor(href == null
                    ? Cursor.getDefaultCursor()
                    : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                setToolTipText(href);
            }
        });
    }

    @Override
    protected void paintComponent(Graphics graphics)
    {
        super.paintComponent(graphics);
        Graphics2D g2 = (Graphics2D) graphics.create();
        try
        {
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int lineIndex = 0;
            for (Line line : lines)
            {
                int top = PADDING_Y + lineIndex * lineHeight;
                int baseline = top + ascent;
                for (PlacedAtom placed : line.atoms)
                {
                    Atom atom = placed.atom();
                    g2.setFont(atom.font());
                    g2.setColor(atom.color());
                    int x = PADDING_X + placed.x();
                    g2.drawString(atom.text(), x, baseline);
                    if (atom.underline())
                    {
                        g2.fillRect(x, baseline + 2, placed.width(), 1);
                    }
                    if (atom.strike())
                    {
                        g2.fillRect(x, baseline - ascent / 3, placed.width(), 1);
                    }
                }
                lineIndex++;
            }
        }
        finally
        {
            g2.dispose();
        }
    }
}
