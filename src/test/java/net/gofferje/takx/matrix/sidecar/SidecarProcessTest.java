package net.gofferje.takx.matrix.sidecar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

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
            assertThat(result.path("sidecarVersion").asText()).isEqualTo("0.2.0");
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

    @Test
    void notificationsAreRoutedSeparatelyFromResponses() throws Exception
    {
        Assumptions.assumeFalse(
            System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows"));
        Path script = dataDirectory.resolve("fake-sidecar.sh");
        Files.writeString(script, """
            #!/bin/sh
            while IFS= read -r line; do
              id=$(printf '%s' "$line" | sed -n 's/.*"id":\\([0-9]*\\).*/\\1/p')
              case "$line" in
                *'"system.shutdown"'*)
                  printf '{"jsonrpc":"2.0","id":%s,"result":{"stopping":true}}\\n' "$id"
                  exit 0
                  ;;
              esac
              printf '{"jsonrpc":"2.0","method":"event.status","params":{"sequence":1,"status":{"configured":false,"locked":false,"authenticated":false,"connection":"offline"}}}\\n'
              printf '{"jsonrpc":"2.0","id":%s,"result":{"echo":true}}\\n' "$id"
            done
            """);
        Files.setPosixFilePermissions(script, EnumSet.of(
            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE));
        List<JsonNode> notifications = new CopyOnWriteArrayList<>();
        try (SidecarProcess sidecar = SidecarProcess.start(
            script, dataDirectory, new ObjectMapper()))
        {
            sidecar.setNotificationHandler(notifications::add);
            JsonNode result = sidecar.request("test.echo", null, Duration.ofSeconds(5));
            assertThat(result.path("echo").asBoolean()).isTrue();
            for (int i = 0; i < 50 && notifications.isEmpty(); i++)
            {
                Thread.sleep(20);
            }
            assertThat(notifications).hasSize(1);
            assertThat(notifications.get(0).path("method").asText()).isEqualTo("event.status");
            assertThat(notifications.get(0).path("params").path("sequence").asLong())
                .isEqualTo(1);
        }
    }
}
