package net.gofferje.takx.matrix.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class RichTextParserTest
{
    @Test
    void plainTextDetectsLinksAndTrimsTrailingPunctuation()
    {
        List<RichTextParser.Span> spans = RichTextParser.parsePlain(
            "See https://example.org/docs, and (http://example.net/a). Mail mailto:ops@example.org.");
        StringBuilder text = new StringBuilder();
        for (RichTextParser.Span span : spans)
        {
            text.append(span.text());
            if (span.isLink())
            {
                assertThat(span.href()).matches("https?://[^\\s]+|mailto:[^\\s]+");
            }
        }
        assertThat(text.toString()).isEqualTo(
            "See https://example.org/docs, and (http://example.net/a). Mail mailto:ops@example.org.");
        assertThat(spans.stream().filter(RichTextParser.Span::isLink).map(RichTextParser.Span::href))
            .containsExactly(
                "https://example.org/docs",
                "http://example.net/a",
                "mailto:ops@example.org");
    }

    @Test
    void plainTextDoesNotLinkifyUnsafeSchemesOrEmbeddedWords()
    {
        List<RichTextParser.Span> spans = RichTextParser.parsePlain(
            "javascript:alert(1) xhttps://example.org https://example.org/ok");
        assertThat(spans.stream().filter(RichTextParser.Span::isLink).map(RichTextParser.Span::href))
            .containsExactly("https://example.org/ok");
    }

    @Test
    void htmlParserKeepsOnlySafeFormattingAndDropsHiddenContent()
    {
        String html = "<mx-reply><blockquote>secret quote</blockquote></mx-reply>"
            + "<b>Bold</b> <i>italic</i> <code>code()</code> <s>gone</s> "
            + "<a href=\"https://example.org/a?x=1&amp;y=2\">link</a> "
            + "<a href=\"javascript:alert(1)\">bad</a> <a href=\"data:text/html,x\">bad2</a>"
            + "<script>alert('x')</script><style>x</style>"
            + "<br>next &amp; &lt;safe&gt; &#x1F600;";
        List<RichTextParser.Span> spans = RichTextParser.parseHtml(html);
        String text = spans.stream().map(RichTextParser.Span::text)
            .reduce("", String::concat);
        assertThat(text).doesNotContain("secret quote", "alert", "javascript", "data:");
        assertThat(text).contains(
            "Bold", "italic", "code()", "gone", "link", "next & <safe>", "😀");
        RichTextParser.Span bold = spans.stream()
            .filter(span -> span.text().contains("Bold")).findFirst().orElseThrow();
        assertThat(bold.bold()).isTrue();
        RichTextParser.Span italic = spans.stream()
            .filter(span -> span.text().contains("italic")).findFirst().orElseThrow();
        assertThat(italic.italic()).isTrue();
        RichTextParser.Span code = spans.stream()
            .filter(span -> span.text().contains("code()")).findFirst().orElseThrow();
        assertThat(code.code()).isTrue();
        RichTextParser.Span strike = spans.stream()
            .filter(span -> span.text().contains("gone")).findFirst().orElseThrow();
        assertThat(strike.strike()).isTrue();
        RichTextParser.Span link = spans.stream()
            .filter(span -> "link".equals(span.text())).findFirst().orElseThrow();
        assertThat(link.href()).isEqualTo("https://example.org/a?x=1&y=2");
        assertThat(spans.stream().filter(RichTextParser.Span::isLink))
            .extracting(RichTextParser.Span::href)
            .containsOnly("https://example.org/a?x=1&y=2");
    }

    @Test
    void htmlParserHandlesBlocksListsAndEntities()
    {
        String html = "<p>One<br/>Two</p><ul><li>First</li><li>Second &nbsp; item</li></ul>"
            + "<blockquote>Quote</blockquote>";
        List<RichTextParser.Span> spans = RichTextParser.parseHtml(html);
        String text = spans.stream().map(RichTextParser.Span::text)
            .reduce("", String::concat);
        assertThat(text).contains("One", "Two", "• First", "• Second", "Quote");
    }

    @Test
    void safeHrefAcceptsOnlyHttpHttpsAndMailto()
    {
        assertThat(RichTextParser.safeHref("https://example.org/a")).isEqualTo("https://example.org/a");
        assertThat(RichTextParser.safeHref(" HTTP://example.org ")).isEqualTo("HTTP://example.org");
        assertThat(RichTextParser.safeHref("mailto:ops@example.org")).isEqualTo("mailto:ops@example.org");
        assertThat(RichTextParser.safeHref("javascript:alert(1)")).isNull();
        assertThat(RichTextParser.safeHref("data:text/html,x")).isNull();
        assertThat(RichTextParser.safeHref("file:///etc/passwd")).isNull();
        assertThat(RichTextParser.safeHref("https://")).isNull();
        assertThat(RichTextParser.safeHref("https://example.org/" + "a".repeat(3000))).isNull();
    }
}
