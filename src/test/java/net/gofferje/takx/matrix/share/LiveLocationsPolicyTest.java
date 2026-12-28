package net.gofferje.takx.matrix.share;

import net.gofferje.takx.matrix.model.LiveLocationShare;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidDuplicateLiterals"})
class LiveLocationsPolicyTest
{
    private static final long NOW = 1_800_000_000_000L;

    @Test
    void appliesServerFreshnessContactAndNewestFixRules()
    {
        List<LiveLocationShare> shares = List.of(
            share("@bob:gofferje.net", "Bob", "geo:60.169857,24.938379;u=5", NOW - 60_000),
            share("@bob:gofferje.net", "Bob", "geo:60.170000,24.940000;u=8", NOW - 10_000),
            share("@alice:gofferje.net", "Me", "geo:60.1,24.9;u=5", NOW - 10_000),
            share("@carol:other.net", "Other", "geo:60.2,24.9;u=5", NOW - 10_000),
            share("@dave:gofferje.net", "Dave", "geo:60.3,24.9;u=5", NOW - 11 * 60_000),
            share("@erin:gofferje.net", "Erin", "geo:0,0;u=5", NOW - 10_000),
            share("@frank:gofferje.net", "FRANK", "geo:60.4,24.9;u=5", NOW - 10_000),
            share("@grace:gofferje.net", "Grace", "geo:60.5,24.9;u=5", NOW - 10_000, 5_000));
        List<LiveLocationsPolicy.LiveMarker> markers = LiveLocationsPolicy.markers(
            shares,
            "@alice:gofferje.net",
            "gofferje.net",
            Set.of("@frank:gofferje.net"),
            Set.of("grace"),
            NOW);
        assertThat(markers).hasSize(1);
        LiveLocationsPolicy.LiveMarker bob = markers.get(0);
        assertThat(bob.userId()).isEqualTo("@bob:gofferje.net");
        assertThat(bob.name()).isEqualTo("Bob");
        assertThat(bob.latitude()).isEqualTo(60.17);
        assertThat(bob.accuracy()).isEqualTo(8.0);
        assertThat(bob.fixMs()).isEqualTo(NOW - 10_000);
        assertThat(bob.uid()).startsWith("odmatrix-live.").hasSize("odmatrix-live.".length() + 32);
        assertThat(bob.staleMs()).isEqualTo(NOW + 10 * 60_000 - 10_000);

        List<LiveLocationsPolicy.LiveMarker> crossServer = LiveLocationsPolicy.markers(
            shares,
            "@alice:gofferje.net",
            "gofferje.net",
            Set.of("@frank:gofferje.net"),
            Set.of("grace"),
            NOW,
            true);
        assertThat(crossServer)
            .extracting(LiveLocationsPolicy.LiveMarker::userId)
            .containsExactlyInAnyOrder("@bob:gofferje.net", "@carol:other.net");
    }

    @Test
    void parsesStrictGeoUris()
    {
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:60.169857,24.938379;u=5"))
            .containsExactly(60.169857, 24.938379, 5.0);
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:-33.5,151")).containsExactly(-33.5, 151.0, 0.0);
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:0,0")).isNull();
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:91,10")).isNull();
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:10,181")).isNull();
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:60.1,24.9;crs=wgs84")).isNull();
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:60.1,24.9;u=5 javascript:x")).isNull();
        assertThat(LiveLocationsPolicy.parseGeoUri("geo:" + "1".repeat(200))).isNull();
    }

    @Test
    void derivesMatrixIdsAndStableMarkerUids()
    {
        assertThat(LiveLocationsPolicy.matrixIdOfCallsign(" Eagle_1 ", "example.org"))
            .isEqualTo("@eagle_1:example.org");
        assertThat(LiveLocationsPolicy.matrixIdOfCallsign("bad callsign", "example.org")).isNull();
        assertThat(LiveLocationsPolicy.uid("@bob:gofferje.net"))
            .isEqualTo(LiveLocationsPolicy.uid("@bob:gofferje.net"))
            .startsWith("odmatrix-live.");
    }

    private static LiveLocationShare share(String userId, String name, String geoUri, long fixMs)
    {
        return share(userId, name, geoUri, fixMs, 3_600_000);
    }

    private static LiveLocationShare share(
        String userId, String name, String geoUri, long fixMs, long timeoutMs)
    {
        return new LiveLocationShare(userId, name, NOW - 120_000, timeoutMs, geoUri, fixMs);
    }
}
