package net.gofferje.takx.matrix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.gofferje.takx.matrix.model.RoomSummary;
import net.gofferje.takx.matrix.model.SessionStatus;
import net.gofferje.takx.matrix.model.TimelineEntry;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class ProtocolFixturesTest
{
    private static final Path GOLDEN = Path.of("protocol", "v1", "golden");
    private static final String FIELD_RESULT = "result";
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void goldenEnvelopesAndCapabilitiesMatchTheContract() throws Exception
    {
        for (String name : List.of(
            "system-ping.request.json", "system-ping.response.json",
            "session-status.response.json", "rooms-list.response.json",
            "room-timeline.response.json", "room-invite.request.json",
            "room-invite.response.json", "room-location-rule.request.json",
            "error-not-configured.response.json"))
        {
            JsonNode node = mapper.readTree(Files.readString(GOLDEN.resolve(name)));
            assertThat(node.path("jsonrpc").asText()).as(name).isEqualTo("2.0");
            assertThat(node.has("id")).as(name).isTrue();
        }
        JsonNode ping = mapper.readTree(Files.readString(GOLDEN.resolve("system-ping.response.json")));
        assertThat(ping.path(FIELD_RESULT).path("protocol").asText()).isEqualTo("takx-matrix/1");
        assertThat(ping.path(FIELD_RESULT).path("capabilities").toString())
            .contains("room.invite", "room.locationRule", "avatars.fetch");
        JsonNode invite = mapper.readTree(Files.readString(GOLDEN.resolve("room-invite.request.json")));
        assertThat(invite.path("method").asText()).isEqualTo("room.invite");
        assertThat(invite.path("params").path("userId").asText()).startsWith("@");
        JsonNode rule = mapper.readTree(
            Files.readString(GOLDEN.resolve("room-location-rule.request.json")));
        assertThat(rule.path("params").path("allowOtherServers").asBoolean()).isTrue();
    }

    @Test
    void goldenPayloadsDeserializeIntoPluginModels() throws Exception
    {
        SessionStatus status = mapper.treeToValue(
            mapper.readTree(Files.readString(GOLDEN.resolve("session-status.response.json")))
                .path(FIELD_RESULT),
            SessionStatus.class);
        assertThat(status.authenticated()).isTrue();
        RoomSummary room = mapper.treeToValue(
            mapper.readTree(Files.readString(GOLDEN.resolve("rooms-list.response.json")))
                .path(FIELD_RESULT).path("rooms").get(0),
            RoomSummary.class);
        assertThat(room.encrypted()).isTrue();
        assertThat(room.direct()).isFalse();
        TimelineEntry entry = mapper.treeToValue(
            mapper.readTree(Files.readString(GOLDEN.resolve("room-timeline.response.json")))
                .path(FIELD_RESULT).path("entries").get(0),
            TimelineEntry.class);
        assertThat(entry.formattedBody()).contains("<b>Bold</b>");
        assertThat(entry.reactions()).hasSize(1);
        assertThat(entry.reactions().get(0).own()).isTrue();
        assertThat(entry.locationLat()).isEqualTo(60.169857);
    }
}
