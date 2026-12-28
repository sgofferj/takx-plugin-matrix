package net.gofferje.takx.matrix;

import gov.tak.api.comms.takserver.ITakServerConnection;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidDuplicateLiterals", "PMD.AvoidUsingHardCodedIP"})
class TakServerDefaultsTest
{
    @Test
    void stripsTakLabelOrUsesConfiguredDomain()
    {
        assertThat(TakServerDefaults.domainFromHost("tak.gofferje.net")).isEqualTo("gofferje.net");
        assertThat(TakServerDefaults.domainFromHost(" TAK.Example.FI. ")).isEqualTo("example.fi");
        assertThat(TakServerDefaults.domainFromHost("mtls.heroic-haddock.test.pvarki.fi"))
            .isEqualTo("heroic-haddock.test.pvarki.fi");
        assertThat(TakServerDefaults.domainFromHost("tak.xxx.solution.dev.pvarki.fi"))
            .isEqualTo("xxx.solution.dev.pvarki.fi");
        assertThat(TakServerDefaults.domainFromHost("meritak.fi")).isEqualTo("meritak.fi");
        assertThat(TakServerDefaults.domainFromHost("192.168.1.10")).isNull();
        assertThat(TakServerDefaults.domainFromHost("localhost")).isNull();
        assertThat(TakServerDefaults.domainFromHost("tak..fi")).isNull();
        assertThat(TakServerDefaults.domainFromHost("tak.-bad.fi")).isNull();
        assertThat(TakServerDefaults.connectDefault("example.org")).isEqualTo("example.org");
        assertThat(TakServerDefaults.oauthDefault("example.org")).isEqualTo("mas.example.org");
        assertThat(TakServerDefaults.oauthDefault(null)).isNull();
    }

    @Test
    void usesFirstConfiguredTakServerDomain()
    {
        ITakServerConnection first = mock(ITakServerConnection.class);
        ITakServerConnection second = mock(ITakServerConnection.class);
        when(first.getUri()).thenReturn(URI.create("ssl://tak.example.org:8089"));
        when(second.getUri()).thenReturn(URI.create("ssl://tak.other.org:8089"));
        assertThat(TakServerDefaults.firstDomain(List.of(first, second))).isEqualTo("example.org");

        ITakServerConnection invalid = mock(ITakServerConnection.class);
        ITakServerConnection valid = mock(ITakServerConnection.class);
        when(invalid.getUri()).thenReturn(URI.create("ssl://10.0.0.5:8089"));
        when(valid.getUri()).thenReturn(URI.create("ssl://tak.gofferje.net:8089"));
        assertThat(TakServerDefaults.firstDomain(List.of(invalid, valid))).isEqualTo("gofferje.net");
        assertThat(TakServerDefaults.firstDomain(List.of())).isNull();
    }

    @Test
    void configuredHostsPreservesOrderAndSkipsInvalidHosts()
    {
        gov.tak.api.comms.takserver.ITakServerConnectionManager manager =
            mock(gov.tak.api.comms.takserver.ITakServerConnectionManager.class);
        ITakServerConnection first = mock(ITakServerConnection.class);
        ITakServerConnection second = mock(ITakServerConnection.class);
        ITakServerConnection duplicate = mock(ITakServerConnection.class);
        when(first.getUri()).thenReturn(URI.create("ssl://tak.gofferje.net:8089"));
        when(second.getUri()).thenReturn(URI.create("ssl://meritak.fi:8089"));
        when(duplicate.getUri()).thenReturn(URI.create("ssl://tak.gofferje.net:8089"));
        org.mockito.Mockito.doReturn(List.of(first, second, duplicate))
            .when(manager).getTakServerConnections();
        assertThat(TakServerDefaults.configuredHosts(manager))
            .containsExactly("tak.gofferje.net", "meritak.fi");
    }
}
