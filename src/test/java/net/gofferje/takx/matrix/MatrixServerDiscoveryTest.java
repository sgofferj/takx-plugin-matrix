package net.gofferje.takx.matrix;

import com.fasterxml.jackson.databind.ObjectMapper;
import net.gofferje.takx.matrix.model.DiscoveredServer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidDuplicateLiterals"})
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
    void readsTuwunelStyleOauthIssuerFromBuiltInMetadata()
    {
        Map<String, String> responses = Map.of(
            "https://matrix.meritak.fi/.well-known/matrix/client",
            "{\"m.homeserver\":{\"base_url\":\"https://matrix.meritak.fi/\"}}",
            "https://matrix.meritak.fi/_matrix/client/unstable/org.matrix.msc2965/auth_metadata",
            "{\"issuer\":\"https://matrix.meritak.fi/\","
                + "\"authorization_endpoint\":\"https://matrix.meritak.fi/_tuwunel/oidc/authorize\","
                + "\"token_endpoint\":\"https://matrix.meritak.fi/_tuwunel/oidc/token\","
                + "\"registration_endpoint\":\"https://matrix.meritak.fi/_tuwunel/oidc/registration\"}");
        List<DiscoveredServer> servers = MatrixServerDiscovery.discover(
            List.of("meritak.fi"), mapper, responses::get);
        assertThat(servers).hasSize(1);
        assertThat(servers.get(0).homeserverUrl()).isEqualTo("https://matrix.meritak.fi/");
        assertThat(servers.get(0).oauthIssuer()).isEqualTo("https://matrix.meritak.fi/");
        assertThat(servers.get(0).oauthDefault()).isEqualTo("https://matrix.meritak.fi/");
    }

    @Test
    void discoversServiceSubdomainsAndParentDeploymentDomains()
    {
        Map<String, String> responses = Map.of(
            "https://heroic-haddock.test.pvarki.fi/.well-known/matrix/client",
            "{\"m.homeserver\":{\"base_url\":\"https://matrix.heroic-haddock.test.pvarki.fi/\"},"
                + "\"org.matrix.msc2965.authentication\":"
                + "{\"issuer\":\"https://mas.heroic-haddock.test.pvarki.fi/\"}}",
            "https://solution.dev.pvarki.fi/.well-known/matrix/client",
            "{\"m.homeserver\":{\"base_url\":\"https://matrix.solution.dev.pvarki.fi/\"},"
                + "\"m.authentication\":{\"issuer\":\"https://sso.solution.dev.pvarki.fi/\"}}");
        List<DiscoveredServer> servers = MatrixServerDiscovery.discover(
            List.of(
                "mtls.heroic-haddock.test.pvarki.fi",
                "tak.xxx.solution.dev.pvarki.fi"),
            mapper,
            responses::get);
        assertThat(servers).hasSize(2);
        assertThat(servers.get(0).domain()).isEqualTo("heroic-haddock.test.pvarki.fi");
        assertThat(servers.get(0).homeserverUrl())
            .isEqualTo("https://matrix.heroic-haddock.test.pvarki.fi/");
        assertThat(servers.get(0).oauthIssuer())
            .isEqualTo("https://mas.heroic-haddock.test.pvarki.fi/");
        assertThat(servers.get(1).domain()).isEqualTo("xxx.solution.dev.pvarki.fi");
        assertThat(servers.get(1).homeserverUrl())
            .isEqualTo("https://matrix.solution.dev.pvarki.fi/");
        assertThat(servers.get(1).oauthIssuer()).isEqualTo("https://sso.solution.dev.pvarki.fi/");
    }

    @Test
    void discoversDirectHomeserverWithoutWellKnown()
    {
        Map<String, String> responses = Map.of(
            "https://matrix.example.org/_matrix/client/versions",
            "{\"versions\":[\"v1.1\",\"v1.19\"]}");
        List<DiscoveredServer> servers = MatrixServerDiscovery.discover(
            List.of("tak.example.org"), mapper, responses::get);
        assertThat(servers).hasSize(1);
        assertThat(servers.get(0).homeserverUrl()).isEqualTo("https://matrix.example.org/");
        assertThat(servers.get(0).oauthIssuer()).isNull();
    }

    @Test
    void candidateOrderTriesDeploymentDomainAndServicePrefixes()
    {
        assertThat(MatrixServerDiscovery.baseHosts(
            "mtls.heroic-haddock.test.pvarki.fi", "heroic-haddock.test.pvarki.fi"))
            .containsExactly(
                "heroic-haddock.test.pvarki.fi",
                "mtls.heroic-haddock.test.pvarki.fi",
                "test.pvarki.fi");
        assertThat(MatrixServerDiscovery.candidateBaseUrls("tak.example.org", "example.org"))
            .startsWith(
                "https://example.org",
                "https://matrix.example.org",
                "https://synapse.example.org",
                "https://chat.example.org",
                "https://homeserver.example.org");
        assertThat(MatrixServerDiscovery.validateHttpsUrl("https://mas.example.org/"))
            .isEqualTo("https://mas.example.org/");
        assertThat(MatrixServerDiscovery.validateHttpsUrl("http://mas.example.org/")).isNull();
        assertThat(MatrixServerDiscovery.validateHttpsUrl("https://mas.example.org/?x=1")).isNotNull();
        assertThat(MatrixServerDiscovery.validateHttpsUrl("https://user@mas.example.org/")).isNull();
    }
}
