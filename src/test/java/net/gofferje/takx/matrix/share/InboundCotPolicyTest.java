package net.gofferje.takx.matrix.share;

import gov.tak.api.cot.event.CotDetail;
import gov.tak.api.cot.event.CotEvent;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidDuplicateLiterals"})
class InboundCotPolicyTest
{
    private static final String OWN = "@alice:gofferje.net";
    private static final String SENDER = "@bob:gofferje.net";

    @Test
    void rejectsOversizedAndDtdMarkup()
    {
        assertThat(InboundCotPolicy.validateMarkup("<event/>")).isNull();
        assertThat(InboundCotPolicy.validateMarkup(""))
            .isEqualTo(InboundCotPolicy.Refusal.SIZE);
        assertThat(InboundCotPolicy.validateMarkup("x".repeat(InboundCotPolicy.MAX_COT_UTF8_BYTES + 1)))
            .isEqualTo(InboundCotPolicy.Refusal.SIZE);
        assertThat(InboundCotPolicy.validateMarkup("<!DOCTYPE event><event/>"))
            .isEqualTo(InboundCotPolicy.Refusal.MARKUP);
        assertThat(InboundCotPolicy.validateMarkup("<event><!entity x \"y\"/></event>"))
            .isEqualTo(InboundCotPolicy.Refusal.MARKUP);
    }

    @Test
    void appliesTypeUidOwnServerAndSourceRules()
    {
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "uid-1", SENDER, OWN, "self", false, false, null)).isNull();
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "m-g", "uid-1", SENDER, OWN, "self", false, false, null))
            .isEqualTo(InboundCotPolicy.Refusal.TRACK);
        assertThat(InboundCotPolicy.validateEvent(
            "b-m-p-s-p-i", "m-g", "uid-1", SENDER, OWN, "self", false, false, null)).isNull();
        assertThat(InboundCotPolicy.validateEvent(
            "b-i-v", "h-e", "uid-1", SENDER, OWN, "self", false, false, null))
            .isEqualTo(InboundCotPolicy.Refusal.KIND);
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "../uid", SENDER, OWN, "self", false, false, null))
            .isEqualTo(InboundCotPolicy.Refusal.UID);
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "uid-1", "@bob:other.net", OWN, "self", false, false, null))
            .isEqualTo(InboundCotPolicy.Refusal.OTHER_SERVER);
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "uid-1", "@bob:other.net", OWN, "self", false, false, null, true))
            .isNull();
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "self", SENDER, OWN, "self", false, false, null))
            .isEqualTo(InboundCotPolicy.Refusal.OWN_MARKER);
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "uid-1", SENDER, OWN, "self", true, false, null))
            .isEqualTo(InboundCotPolicy.Refusal.CONTACT);
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "uid-1", SENDER, OWN, "self", false, true, "@carol:gofferje.net"))
            .isEqualTo(InboundCotPolicy.Refusal.OTHER_SOURCE);
        assertThat(InboundCotPolicy.validateEvent(
            "a-f-G", "h-e", "uid-1", SENDER, OWN, "self", false, true, SENDER)).isNull();
    }

    @Test
    void prunesDetailsAndAddsSanitizedAttribution()
    {
        CotEvent event = new CotEvent();
        event.setUID("uid-1");
        event.setType("a-f-G");
        event.setHow("h-e");
        CotDetail detail = new CotDetail("detail");
        detail.addChild(child("remarks", "original\nremark"));
        detail.addChild(child("color", null));
        detail.addChild(child("__group", null));
        CotDetail contact = new CotDetail("contact");
        contact.setAttribute("callsign", "ALPHA");
        contact.setAttribute("endpoint", "*:-1:stcp");
        detail.addChild(contact);
        CotDetail link = new CotDetail("link");
        link.setAttribute("url", "https://example.invalid/");
        detail.addChild(link);
        event.setDetail(detail);

        InboundCotPolicy.pruneAndAttribute(event, SENDER, "Bob\u202E");

        List<String> names = event.getDetail().getChildren().stream()
            .map(CotDetail::getElementName).toList();
        assertThat(names).contains("remarks", "color", "contact")
            .doesNotContain("__group", "link");
        CotDetail keptContact = event.getDetail().getFirstChildByName("contact");
        assertThat(keptContact.getAttribute("callsign")).isEqualTo("ALPHA");
        assertThat(keptContact.hasAttribute("endpoint")).isFalse();
        CotDetail remarks = event.getDetail().getFirstChildByName("remarks");
        assertThat(remarks.getInnerText())
            .isEqualTo("Shared by Bob (@bob:gofferje.net) over Matrix\noriginal\nremark");
    }

    @Test
    void rateLimiterAllowsTwentyPerMinutePerSender()
    {
        InboundCotRateLimiter limiter = new InboundCotRateLimiter(20);
        for (int i = 0; i < 20; i++)
        {
            assertThat(limiter.allow(SENDER, 1000L)).isTrue();
        }
        assertThat(limiter.allow(SENDER, 1000L)).isFalse();
        assertThat(limiter.allow("@carol:gofferje.net", 1000L)).isTrue();
        assertThat(limiter.allow(SENDER, 61_000L)).isTrue();
    }

    private static CotDetail child(String name, String text)
    {
        CotDetail detail = new CotDetail(name);
        if (text != null)
        {
            detail.setInnerText(text);
        }
        return detail;
    }
}
