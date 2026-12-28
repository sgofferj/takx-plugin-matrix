package net.gofferje.takx.matrix.sidecar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings({"PMD.UnitTestContainsTooManyAsserts", "PMD.AvoidInstantiatingObjectsInLoops"})
class SidecarProcessTest
{
    private static final Path SIDECAR = Path.of(System.getProperty("takx.matrix.sidecar"));

    @TempDir
    Path dataDirectory;

    @Test
    void pingAndGracefulShutdownWork() throws Exception
    {
        SidecarProcess sidecar = SidecarProcess.start(SIDECAR, dataDirectory, new ObjectMapper());
        try (sidecar)
        {
            JsonNode result = sidecar.request("system.ping", null, Duration.ofSeconds(5));
            assertThat(result.path("protocol").asText()).isEqualTo("takx-matrix/1");
            assertThat(result.path("sidecarVersion").asText()).isEqualTo("0.1.0");
            assertThat(result.path("processId").asLong()).isEqualTo(sidecar.pid());
            assertThat(result.path("capabilities").toString()).contains("auth.loginPassword");
        }
        assertThat(sidecar.isAlive()).isFalse();
        sidecar.close();
    }

    @Test
    void unconfiguredSessionStatusIsReported() throws Exception
    {
        try (SidecarProcess sidecar = SidecarProcess.start(SIDECAR, dataDirectory, new ObjectMapper()))
        {
            JsonNode status = sidecar.request("session.status", null, Duration.ofSeconds(5));
            assertThat(status.path("configured").asBoolean()).isFalse();
            assertThat(status.path("locked").asBoolean()).isFalse();
            assertThat(status.path("authenticated").asBoolean()).isFalse();
        }
    }

    @Test
    void unknownMethodReturnsJsonRpcError() throws Exception
    {
        try (SidecarProcess sidecar = SidecarProcess.start(SIDECAR, dataDirectory, new ObjectMapper()))
        {
            assertThatThrownBy(() -> sidecar.request("system.unknown", null, Duration.ofSeconds(5)))
                .isInstanceOfSatisfying(SidecarException.class, error ->
                    assertThat(error.getCode()).isEqualTo(-32601));
        }
    }

    @Test
    void independentStartStopCyclesWork() throws Exception
    {
        for (int i = 0; i < 3; i++)
        {
            try (SidecarProcess sidecar = SidecarProcess.start(SIDECAR, dataDirectory, new ObjectMapper()))
            {
                JsonNode result = sidecar.request("system.ping", null, Duration.ofSeconds(5));
                assertThat(result.path("processId").asLong()).isPositive();
            }
        }
    }
}
