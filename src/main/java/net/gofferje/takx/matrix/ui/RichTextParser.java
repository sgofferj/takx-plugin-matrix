package net.gofferje.takx.matrix.ui;

import java.net.URI;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Converts plain text with URLs or the limited Matrix HTML subset into safe styled spans.
 * No HTML is ever handed to Swing's HTML renderer and element attributes other than safe
 * http(s)/mailto links are ignored.
 */
@SuppressWarnings({
    "PMD.AvoidBranchingStatementAsLastInLoop",
    "PMD.AvoidCatchingGenericException",
    "PMD.AvoidDeeplyNestedIfStmts",
    "PMD.AvoidInstantiatingObjectsInLoops",
    "PMD.CognitiveComplexity",
    "PMD.GodClass",
    "PMD.NullAssignment"
})
public final class RichTextParser
{
    private static final int MAX_SPANS = 2_000;
    private static final int MAX_HREF_CHARS = 2_048;
    private static final int MAX_ENTITY_CHARS = 12;
    private static final char TAG_START = '<';
    private static final char TAG_END = '>';
    private static final char NAMED_REF_START = '&';
    private static final char SCRIPT_ENTITY_START = '#';
    private static final char NON_BREAKING_SPACE = '\u00A0';
    private static final char ZERO_WIDTH_NO_BREAK_SPACE = '\uFEFF';
    private static final String TAG_A = "a";
    private static final String TAG_BR = "br";
    private static final String TAG_LI = "li";
    private static final String TAG_BLOCKQUOTE = "blockquote";
    private static final String HTTP_SCHEME = "http";
    private static final String HTTPS_SCHEME = "https";
    private static final String MAILTO_SCHEME = "mailto";
    private static final String HTTPS_PREFIX = "https://";
    private static final String HTTP_PREFIX = "http://";
    private static final String MAILTO_PREFIX = "mailto:";
    private static final Map<String, String> ENTITIES = builtInEntities();

    public record Span(
        String text,
        boolean bold,
        boolean italic,
        boolean underline,
        boolean strike,
        boolean code,
        String href)
    {
        public Span
        {
            text = text == null ? "" : text;
        }

        public boolean isLink()
        {
            return href != null && !href.isEmpty();
        }
    }

    private record Style(boolean bold, boolean italic, boolean underline, boolean strike,
        boolean code, String href)
    {
    }

    private RichTextParser()
    {
    }

    public static List<Span> forMessage(String body, String formattedHtml)
    {
        if (formattedHtml != null && !formattedHtml.isBlank())
        {
            List<Span> formatted = parseHtml(formattedHtml);
            if (!formatted.isEmpty())
            {
                return formatted;
            }
        }
        return parsePlain(body == null ? "" : body);
    }

    public static List<Span> parsePlain(String text)
    {
        if (text == null || text.isEmpty())
        {
            return List.of();
        }
        Builder builder = new Builder();
        appendLinkified(builder, text, new Style(false, false, false, false, false, null));
        return trim(builder.spans);
    }

    public static List<Span> parseHtml(String html)
    {
        if (html == null || html.isBlank())
        {
            return List.of();
        }
        Builder builder = new Builder();
        int bold = 0;
        int italic = 0;
        int underline = 0;
        int strike = 0;
        int code = 0;
        int pre = 0;
        int hidden = 0;
        String hiddenTag = null;
        Deque<String> links = new LinkedList<>();
        String href = null;
        int index = 0;
        int length = html.length();
        while (index < length && !builder.full())
        {
            char current = html.charAt(index);
            if (current == TAG_START)
            {
                if (html.startsWith("<!--", index))
                {
                    int end = html.indexOf("-->", index + 4);
                    index = end < 0 ? length : end + 3;
                    continue;
                }
                int end = findTagEnd(html, index + 1);
                if (end < 0)
                {
                    if (hidden == 0)
                    {
                        appendText(builder, html.substring(index), pre > 0, style(
                            bold, italic, underline, strike, code, href));
                    }
                    break;
                }
                String tag = html.substring(index + 1, end).trim();
                index = end + 1;
                boolean closing = tag.startsWith("/");
                String body = closing ? tag.substring(1).trim() : tag;
                boolean selfClosing = body.endsWith("/");
                if (selfClosing)
                {
                    body = body.substring(0, body.length() - 1).trim();
                }
                String name = tagName(body);
                if (hidden > 0)
                {
                    if (closing && name.equals(hiddenTag))
                    {
                        hidden--;
                        if (hidden == 0)
                        {
                            hiddenTag = null;
                        }
                    }
                    continue;
                }
                if (!closing && isHiddenTag(name))
                {
                    hidden = 1;
                    hiddenTag = name;
                    continue;
                }
                if (TAG_A.equals(name))
                {
                    if (closing)
                    {
                        href = links.isEmpty() ? null : links.pop();
                    }
                    else if (!selfClosing)
                    {
                        links.push(href);
                        href = safeHref(decodeEntities(attribute(body, "href")));
                    }
                    continue;
                }
                if (TAG_BR.equals(name) && !closing)
                {
                    builder.append("\n", style(bold, italic, underline, strike, code, href));
                    continue;
                }
                if (isBlock(name))
                {
                    Style blockStyle = style(bold, italic, underline, strike, code, href);
                    if (TAG_LI.equals(name) && !closing)
                    {
                        if (!builder.isEmpty() && !builder.lastIsNewline())
                        {
                            builder.append("\n", blockStyle);
                        }
                        builder.append("• ", blockStyle);
                    }
                    else if (TAG_BLOCKQUOTE.equals(name) && !closing)
                    {
                        if (!builder.isEmpty() && !builder.lastIsNewline())
                        {
                            builder.append("\n", blockStyle);
                        }
                        builder.append("> ", blockStyle);
                    }
                    else if (!builder.isEmpty() && !builder.lastIsNewline())
                    {
                        builder.append("\n", blockStyle);
                    }
                    continue;
                }
                if (closing)
                {
                    switch (name)
                    {
                        case "b", "strong" -> bold = Math.max(0, bold - 1);
                        case "i", "em" -> italic = Math.max(0, italic - 1);
                        case "u" -> underline = Math.max(0, underline - 1);
                        case "s", "strike", "del" -> strike = Math.max(0, strike - 1);
                        case "code" -> code = Math.max(0, code - 1);
                        case "pre" -> pre = Math.max(0, pre - 1);
                        default ->
                        {
                            // Unknown closing tags are ignored.
                        }
                    }
                }
                else if (!selfClosing)
                {
                    switch (name)
                    {
                        case "b", "strong" -> bold++;
                        case "i", "em" -> italic++;
                        case "u" -> underline++;
                        case "s", "strike", "del" -> strike++;
                        case "code" -> code++;
                        case "pre" -> pre++;
                        default ->
                        {
                            // Unknown tags are ignored; their text content is kept.
                        }
                    }
                }
                continue;
            }
            int next = html.indexOf('<', index);
            if (next < 0)
            {
                next = length;
            }
            String chunk = html.substring(index, next);
            index = next;
            if (hidden == 0)
            {
                appendText(builder, decodeEntities(chunk), pre > 0,
                    style(bold, italic, underline, strike, code, href));
            }
        }
        return trim(builder.spans);
    }

    public static String safeHref(String raw)
    {
        if (raw == null)
        {
            return null;
        }
        StringBuilder cleaned = new StringBuilder();
        int offset = 0;
        while (offset < raw.length())
        {
            int codePoint = raw.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (!Character.isISOControl(codePoint) && !Character.isWhitespace(codePoint))
            {
                cleaned.appendCodePoint(codePoint);
            }
        }
        String value = cleaned.toString();
        if (value.isEmpty() || value.length() > MAX_HREF_CHARS)
        {
            return null;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        boolean allowedScheme = lower.startsWith(HTTPS_PREFIX)
            || lower.startsWith(HTTP_PREFIX)
            || lower.startsWith(MAILTO_PREFIX);
        if (!allowedScheme)
        {
            return null;
        }
        if (!lower.startsWith(MAILTO_PREFIX) && lower.indexOf("://") + 3 >= lower.length())
        {
            return null;
        }
        try
        {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null)
            {
                return null;
            }
            String normalized = scheme.toLowerCase(Locale.ROOT);
            if (!HTTP_SCHEME.equals(normalized) && !HTTPS_SCHEME.equals(normalized)
                && !MAILTO_SCHEME.equals(normalized))
            {
                return null;
            }
            return value;
        }
        catch (IllegalArgumentException ignored)
        {
            return null;
        }
    }

    private static void appendText(Builder builder, String text, boolean pre, Style style)
    {
        if (text.isEmpty())
        {
            return;
        }
        String normalized = text;
        if (!pre)
        {
            StringBuilder collapsed = new StringBuilder(text.length());
            boolean pendingSpace = false;
            int offset = 0;
            while (offset < text.length())
            {
                int codePoint = text.codePointAt(offset);
                offset += Character.charCount(codePoint);
                if (codePoint == NON_BREAKING_SPACE)
                {
                    if (pendingSpace)
                    {
                        collapsed.append(' ');
                        pendingSpace = false;
                    }
                    collapsed.appendCodePoint(codePoint);
                    continue;
                }
                if (Character.isWhitespace(codePoint) || codePoint == ZERO_WIDTH_NO_BREAK_SPACE)
                {
                    pendingSpace = true;
                    continue;
                }
                if (pendingSpace && !collapsed.isEmpty())
                {
                    collapsed.append(' ');
                }
                pendingSpace = false;
                collapsed.appendCodePoint(codePoint);
            }
            if (pendingSpace && !collapsed.isEmpty())
            {
                collapsed.append(' ');
            }
            normalized = collapsed.toString();
        }
        if (normalized.isEmpty())
        {
            return;
        }
        if (style.href() != null)
        {
            builder.append(normalized, style);
        }
        else
        {
            appendLinkified(builder, normalized, style);
        }
    }

    private static void appendLinkified(Builder builder, String text, Style base)
    {
        int cursor = 0;
        int length = text.length();
        while (cursor < length)
        {
            int match = findLinkStart(text, cursor);
            if (match < 0)
            {
                builder.append(text.substring(cursor), base);
                return;
            }
            if (match > cursor)
            {
                builder.append(text.substring(cursor, match), base);
            }
            int end = findLinkEnd(text, match);
            String candidate = text.substring(match, end);
            String href = safeHref(candidate);
            if (href == null)
            {
                builder.append(text.substring(match, Math.max(match + 1, end)), base);
                cursor = Math.max(match + 1, end);
            }
            else
            {
                builder.append(candidate, new Style(
                    base.bold(), base.italic(), base.underline(), base.strike(), base.code(), href));
                cursor = end;
            }
        }
    }

    private static int findLinkStart(String text, int from)
    {
        int best = -1;
        for (int index = from; index < text.length(); index++)
        {
            if (!linkBoundary(text, index))
            {
                continue;
            }
            if (matchesIgnoreCase(text, index, HTTPS_PREFIX)
                || matchesIgnoreCase(text, index, HTTP_PREFIX)
                || matchesIgnoreCase(text, index, MAILTO_PREFIX))
            {
                best = index;
                break;
            }
        }
        return best;
    }

    private static boolean linkBoundary(String text, int index)
    {
        if (index == 0)
        {
            return true;
        }
        char previous = text.charAt(index - 1);
        return !Character.isLetterOrDigit(previous) && previous != '_';
    }

    private static boolean matchesIgnoreCase(String text, int index, String prefix)
    {
        return index + prefix.length() <= text.length()
            && text.regionMatches(true, index, prefix, 0, prefix.length());
    }

    private static int findLinkEnd(String text, int start)
    {
        int end = start;
        while (end < text.length())
        {
            char character = text.charAt(end);
            if (Character.isWhitespace(character) || character == '<' || character == '>'
                || character == '"' || character == '\'' || Character.isISOControl(character))
            {
                break;
            }
            end++;
        }
        while (end > start)
        {
            char last = text.charAt(end - 1);
            if (".,;:!?".indexOf(last) >= 0)
            {
                end--;
                continue;
            }
            if ((last == ')' && count(text, start, end, '(') < count(text, start, end, ')'))
                || (last == ']' && count(text, start, end, '[') < count(text, start, end, ']'))
                || (last == '}' && count(text, start, end, '{') < count(text, start, end, '}')))
            {
                end--;
                continue;
            }
            break;
        }
        return end;
    }

    private static int count(String text, int start, int end, char target)
    {
        int count = 0;
        for (int index = start; index < end; index++)
        {
            if (text.charAt(index) == target)
            {
                count++;
            }
        }
        return count;
    }

    private static Style style(int bold, int italic, int underline, int strike, int code, String href)
    {
        return new Style(bold > 0, italic > 0, underline > 0, strike > 0, code > 0, href);
    }

    private static boolean isHiddenTag(String name)
    {
        return "mx-reply".equals(name) || "script".equals(name) || "style".equals(name)
            || "head".equals(name) || "title".equals(name) || "template".equals(name);
    }

    private static boolean isBlock(String name)
    {
        return switch (name)
        {
            case "p", "div", "section", "article", "header", "footer", "blockquote",
                "ul", "ol", "li", "tr", "table", "hr" -> true;
            default -> false;
        };
    }

    private static int findTagEnd(String html, int from)
    {
        char quote = 0;
        for (int index = from; index < html.length(); index++)
        {
            char character = html.charAt(index);
            if (quote != 0)
            {
                if (character == quote)
                {
                    quote = 0;
                }
            }
            else if (character == '"' || character == '\'')
            {
                quote = character;
            }
            else if (character == TAG_END)
            {
                return index;
            }
            else if (character == TAG_START)
            {
                return -1;
            }
        }
        return -1;
    }

    private static String tagName(String body)
    {
        int end = 0;
        while (end < body.length()
            && (Character.isLetterOrDigit(body.charAt(end)) || body.charAt(end) == '-'))
        {
            end++;
        }
        return body.substring(0, end).toLowerCase(Locale.ROOT);
    }

    private static String attribute(String body, String wanted)
    {
        int index = tagName(body).length();
        int length = body.length();
        while (index < length)
        {
            while (index < length && Character.isWhitespace(body.charAt(index)))
            {
                index++;
            }
            int nameStart = index;
            while (index < length && !Character.isWhitespace(body.charAt(index))
                && body.charAt(index) != '=')
            {
                index++;
            }
            String name = body.substring(nameStart, index).toLowerCase(Locale.ROOT);
            while (index < length && Character.isWhitespace(body.charAt(index)))
            {
                index++;
            }
            String value = "";
            if (index < length && body.charAt(index) == '=')
            {
                index++;
                while (index < length && Character.isWhitespace(body.charAt(index)))
                {
                    index++;
                }
                if (index < length && (body.charAt(index) == '"' || body.charAt(index) == '\''))
                {
                    char quote = body.charAt(index++);
                    int valueStart = index;
                    while (index < length && body.charAt(index) != quote)
                    {
                        index++;
                    }
                    value = body.substring(valueStart, Math.min(index, length));
                    if (index < length)
                    {
                        index++;
                    }
                }
                else
                {
                    int valueStart = index;
                    while (index < length && !Character.isWhitespace(body.charAt(index)))
                    {
                        index++;
                    }
                    value = body.substring(valueStart, index);
                }
            }
            if (name.equals(wanted))
            {
                return value;
            }
            if (index == nameStart)
            {
                index++;
            }
        }
        return null;
    }

    private static String decodeEntities(String text)
    {
        if (text == null || text.indexOf(NAMED_REF_START) < 0)
        {
            return text == null ? "" : text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length())
        {
            char character = text.charAt(index);
            if (character != NAMED_REF_START)
            {
                out.append(character);
                index++;
                continue;
            }
            int semicolon = text.indexOf(';', index + 1);
            if (semicolon < 0 || semicolon - index > MAX_ENTITY_CHARS)
            {
                out.append(character);
                index++;
                continue;
            }
            String name = text.substring(index + 1, semicolon);
            String replacement = entityValue(name);
            if (replacement == null)
            {
                out.append(character);
                index++;
            }
            else
            {
                out.append(replacement);
                index = semicolon + 1;
            }
        }
        return out.toString();
    }

    private static String entityValue(String name)
    {
        if (name.isEmpty())
        {
            return null;
        }
        if (name.charAt(0) == SCRIPT_ENTITY_START)
        {
            try
            {
                int codePoint;
                if (name.length() > 2 && (name.charAt(1) == 'x' || name.charAt(1) == 'X'))
                {
                    codePoint = Integer.parseInt(name.substring(2), 16);
                }
                else
                {
                    codePoint = Integer.parseInt(name.substring(1), 10);
                }
                if (!Character.isValidCodePoint(codePoint)
                    || codePoint == 0
                    || Character.isISOControl(codePoint))
                {
                    return null;
                }
                return new String(Character.toChars(codePoint));
            }
            catch (NumberFormatException ignored)
            {
                return null;
            }
        }
        return ENTITIES.get(name.toLowerCase(Locale.ROOT));
    }

    private static Map<String, String> builtInEntities()
    {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("amp", "&");
        map.put("lt", "<");
        map.put("gt", ">");
        map.put("quot", "\"");
        map.put("apos", "'");
        map.put("nbsp", "\u00A0");
        map.put("ndash", "–");
        map.put("mdash", "—");
        map.put("hellip", "…");
        map.put("lsquo", "‘");
        map.put("rsquo", "’");
        map.put("ldquo", "“");
        map.put("rdquo", "”");
        map.put("laquo", "«");
        map.put("raquo", "»");
        map.put("bull", "•");
        map.put("middot", "·");
        map.put("copy", "©");
        map.put("reg", "®");
        map.put("trade", "™");
        map.put("deg", "°");
        map.put("plusmn", "±");
        map.put("times", "×");
        map.put("divide", "÷");
        return map;
    }

    private static List<Span> trim(List<Span> input)
    {
        List<Span> spans = new ArrayList<>();
        int first = 0;
        int last = input.size();
        while (first < last)
        {
            Span span = input.get(first);
            String trimmed = trimLeading(span.text());
            if (trimmed.isEmpty())
            {
                first++;
                continue;
            }
            if (!trimmed.equals(span.text()))
            {
                spans.add(withText(span, trimmed));
                first++;
                break;
            }
            spans.add(span);
            first++;
            break;
        }
        List<Span> tail = new ArrayList<>();
        for (int index = first; index < last; index++)
        {
            Span span = input.get(index);
            tail.add(span);
        }
        for (int index = tail.size() - 1; index >= 0; index--)
        {
            Span span = tail.get(index);
            String trimmed = trimTrailing(span.text());
            if (trimmed.isEmpty())
            {
                tail.remove(index);
                continue;
            }
            if (!trimmed.equals(span.text()))
            {
                tail.set(index, withText(span, trimmed));
            }
            break;
        }
        spans.addAll(tail);
        if (spans.size() > MAX_SPANS)
        {
            return List.copyOf(spans.subList(0, MAX_SPANS));
        }
        return List.copyOf(spans);
    }

    private static Span withText(Span span, String text)
    {
        return new Span(text, span.bold(), span.italic(), span.underline(), span.strike(),
            span.code(), span.href());
    }

    private static String trimLeading(String text)
    {
        int index = 0;
        while (index < text.length() && Character.isWhitespace(text.charAt(index)))
        {
            index++;
        }
        return text.substring(index);
    }

    private static String trimTrailing(String text)
    {
        int index = text.length();
        while (index > 0 && Character.isWhitespace(text.charAt(index - 1)))
        {
            index--;
        }
        return text.substring(0, index);
    }

    private static final class Builder
    {
        private final List<Span> spans = new ArrayList<>();

        boolean isEmpty()
        {
            return spans.isEmpty();
        }

        boolean full()
        {
            return spans.size() >= MAX_SPANS * 2;
        }

        boolean lastIsNewline()
        {
            if (spans.isEmpty())
            {
                return false;
            }
            String text = spans.get(spans.size() - 1).text();
            return !text.isEmpty() && text.charAt(text.length() - 1) == '\n';
        }

        void append(String text, Style style)
        {
            if (text == null || text.isEmpty() || full())
            {
                return;
            }
            if (!spans.isEmpty())
            {
                Span previous = spans.get(spans.size() - 1);
                if (previous.bold() == style.bold()
                    && previous.italic() == style.italic()
                    && previous.underline() == style.underline()
                    && previous.strike() == style.strike()
                    && previous.code() == style.code()
                    && java.util.Objects.equals(previous.href(), style.href()))
                {
                    spans.set(spans.size() - 1, new Span(
                        previous.text() + text, previous.bold(), previous.italic(),
                        previous.underline(), previous.strike(), previous.code(),
                        previous.href()));
                    return;
                }
            }
            spans.add(new Span(text, style.bold(), style.italic(), style.underline(),
                style.strike(), style.code(), style.href()));
        }
    }
}
