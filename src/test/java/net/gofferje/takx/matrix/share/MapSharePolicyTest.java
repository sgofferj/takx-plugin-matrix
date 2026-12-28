package net.gofferje.takx.matrix.share;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidDuplicateLiterals"})
class MapSharePolicyTest
{
    @Test
    void typeAllowListMatchesOpenDefenceOutboundRules()
    {
        assertThat(MapSharePolicy.isCotTypeAllowed("a-f-G", "h-e")).isTrue();
        assertThat(MapSharePolicy.isCotTypeAllowed("b-m-p-s-p-i", "m-g")).isTrue();
        assertThat(MapSharePolicy.isCotTypeAllowed("u-d-f", "h-g-i-g-o")).isTrue();
        assertThat(MapSharePolicy.isCotTypeAllowed("u-rb-a", "h-e")).isTrue();
        assertThat(MapSharePolicy.isCotTypeAllowed("b-m-r", "h-e")).isTrue();
        assertThat(MapSharePolicy.isCotTypeAllowed("a-f-G", "m-g")).isFalse();
        assertThat(MapSharePolicy.isCotTypeAllowed("b-i-v", "h-e")).isFalse();
        assertThat(MapSharePolicy.isCotTypeAllowed("", "h-e")).isFalse();
        assertThat(MapSharePolicy.isCotTypeAllowed(null, "h-e")).isFalse();
    }

    @Test
    void positionsRejectNoFixAndOutOfRange()
    {
        MapSharePolicy.validatePosition(60.169857, 24.938379);
        assertThatThrownBy(() -> MapSharePolicy.validatePosition(0.0, 0.0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MapSharePolicy.validatePosition(Double.NaN, 24.0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MapSharePolicy.validatePosition(91.0, 24.0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MapSharePolicy.validatePosition(60.0, -181.0))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cotXmlRejectsEmptyOversizedAndDtdContent()
    {
        MapSharePolicy.validateCotXml("<event uid=\"1\"/>");
        assertThatThrownBy(() -> MapSharePolicy.validateCotXml(""))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MapSharePolicy.validateCotXml("<!DOCTYPE event><event/>"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MapSharePolicy.validateCotXml("<event><!ENTITY x \"y\"/></event>"))
            .isInstanceOf(IllegalArgumentException.class);
        String oversized = "x".repeat(MapSharePolicy.MAX_COT_UTF8_BYTES + 1);
        assertThatThrownBy(() -> MapSharePolicy.validateCotXml(oversized))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void titlesRejectBlankControlAndTooLong()
    {
        MapSharePolicy.validateTitle("OP North");
        assertThatThrownBy(() -> MapSharePolicy.validateTitle(" "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MapSharePolicy.validateTitle("OP\nNorth"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MapSharePolicy.validateTitle("x".repeat(513)))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
