package net.gofferje.takx.matrix;

import com.fasterxml.jackson.databind.ObjectMapper;
import net.gofferje.takx.matrix.model.DiscoveredServer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MatrixServerDiscoveryTest
{
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void discoversBothConfiguredServersWithoutAssumingMasHost()
    {
        Map<String, String> responses = Map.of(
            "https://gofferje.net/.well-known/matrix/client",
            "{\"m.homeserver\":{\"base_url\":\"https://matrix.gofferje.net/\"},"
                + "\"m.authentication\":{\"issuer\":\"https://mas.gofferje.net/\"}}",
            "https://matrix.meritak.fi/.well-known/matrix/client",
            "{\"m.homeserver\":{\"base_url\":\"https://matrix.meritak.fi/\"}}",
            "https://matrix.meritak.fi/_matrix/client/v1/auth_metadata",
            "{\"errcode\":\"M_UNRECOGNIZED\"}",
            "https://meritak.fi/.well-known/openid-configuration",
            "<html>not oidc</html>",
            "https://mas.meritak.fi/.well-known/openid-configuration",
            "<html>not oidc</html>",
            "https://sso.meritak.fi/.well-known/openid-configuration",
            "<html>not oidc</html>",
            "https://auth.meritak.fi/.well-known/openid-configuration",
            "<html>Lldap</html>");
        List<DiscoveredServer> servers = MatrixServerDiscovery.discover(
            List.of("tak.gofferje.net", "meritak.fi"), mapper, responses::get);

        assertThat(servers).hasSize(2);
        DiscoveredServer gofferje = servers.get(0);
        assertThat(gofferje.domain()).isEqualTo("gofferje.net");
        assertThat(gofferje.homeserverUrl()).isEqualTo("https://matrix.gofferje.net/");
        assertThat(gofferje.oauthIssuer()).isEqualTo("https://mas.gofferje.net/");
        assertThat(gofferje.passwordDefault()).isEqualTo("https://matrix.gofferje.net/");
        assertThat(gofferje.oauthDefault()).isEqualTo("https://mas.gofferje.net/");

        DiscoveredServer meritak = servers.get(1);
        assertThat(meritak.domain()).isEqualTo("meritak.fi");
        assertThat(meritak.homeserverUrl()).isEqualTo("https://matrix.meritak.fi/");
        assertThat(meritak.oauthIssuer()).isNull();
        assertThat(meritak.passwordDefault()).isEqualTo("https://matrix.meritak.fi/");
        assertThat(meritak.oauthDefault()).isEqualTo("mas.meritak.fi");
    }

    @Test
    void readsOauthIssuerFromHomeserverAuthMetadataWhenWellKnownOmitsIt()
    {
        Map<String, String> responses = Map.of(
            "https://example.org/.well-known/matrix/client",
            "{\"m.homeserver\":{\"base_url\":\"https://matrix.example.org/\"}}",
            "https://matrix.example.org/_matrix/client/v1/auth_metadata",
            "{\"issuer\":\"https://sso.example.org/\","
                + "\"authorization_endpoint\":\"https://sso.example.org/authorize\","
                + "\"token_endpoint\":\"https://sso.example.org/token\"}");
        List<DiscoveredServer> servers = MatrixServerDiscovery.discover(
            List.of("tak.example.org"), mapper, responses::get);
        assertThat(servers).hasSize(1);
        assertThat(servers.get(0).oauthIssuer()).isEqualTo("https://sso.example.org/");
    }

    @Test
    void candidateOrderTriesDomainBeforePrefixedHostsAndRejectsUnsafeUrls()
    {
        assertThat(MatrixServerDiscovery.candidateBaseUrls("tak.example.org", "example.org"))
            .containsExactly(
                "https://example.org",
                "https://matrix.example.org",
                "https://synapse.example.org",
                "https://www.example.org",
                "https://chat.example.org",
                "https://tak.example.org");
        assertThat(MatrixServerDiscovery.validateHttpsUrl("https://mas.example.org/"))
            .isEqualTo("https://mas.example.org/");
        assertThat(MatrixServerDiscovery.validateHttpsUrl("http://mas.example.org/")).isNull();
        assertThat(MatrixServerDiscovery.validateHttpsUrl("https://mas.example.org/?x=1")).isNotNull();
        assertThat(MatrixServerDiscovery.validateHttpsUrl("https://user@mas.example.org/")).isNull();
    }
}
