package net.gofferje.takx.matrix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.gofferje.takx.matrix.model.AttachmentProgress;
import net.gofferje.takx.matrix.model.RoomSummary;
import net.gofferje.takx.matrix.model.SessionStatus;
import net.gofferje.takx.matrix.model.TimelineEntry;
import net.gofferje.takx.matrix.model.TimelineSnapshot;
import net.gofferje.takx.matrix.model.TypingUserSummary;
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
    private static final String KEY_PARAMS = "params";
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
            .contains("room.invite", "room.locationRule", "avatars.fetch",
                "auth.ssoStart", "attachment.cancel", "room.setTyping");
        JsonNode invite = mapper.readTree(Files.readString(GOLDEN.resolve("room-invite.request.json")));
        assertThat(invite.path("method").asText()).isEqualTo("room.invite");
        assertThat(invite.path(KEY_PARAMS).path("userId").asText()).startsWith("@");
        JsonNode rule = mapper.readTree(
            Files.readString(GOLDEN.resolve("room-location-rule.request.json")));
        assertThat(rule.path(KEY_PARAMS).path("allowOtherServers").asBoolean()).isTrue();
    }

    @Test
    void goldenNotificationFixturesMatchTheNotificationContract() throws Exception
    {
        for (String name : List.of(
            "event-timeline.notification.json", "attachment-progress.notification.json",
            "event-typing.notification.json"))
        {
            JsonNode node = mapper.readTree(Files.readString(GOLDEN.resolve(name)));
            assertThat(node.path("jsonrpc").asText()).as(name).isEqualTo("2.0");
            assertThat(node.has("id")).as(name).isFalse();
            assertThat(node.path("method").asText()).as(name).startsWith("event.");
            assertThat(node.path(KEY_PARAMS).path("sequence").asLong()).as(name).isPositive();
        }
        JsonNode timelineNotification = mapper.readTree(
            Files.readString(GOLDEN.resolve("event-timeline.notification.json")));
        TimelineSnapshot timeline = mapper.treeToValue(
            timelineNotification.path(KEY_PARAMS).path("timeline"), TimelineSnapshot.class);
        assertThat(timeline.roomId()).isEqualTo("!ops:example.org");
        assertThat(timeline.entries()).hasSize(1);
        assertThat(timeline.entries().get(0).readReceipts()).hasSize(1);
        assertThat(timeline.entries().get(0).readReceipts().get(0).label()).isEqualTo("Bob");
        JsonNode attachmentNotification = mapper.readTree(
            Files.readString(GOLDEN.resolve("attachment-progress.notification.json")));
        AttachmentProgress progress = mapper.treeToValue(
            attachmentNotification.path(KEY_PARAMS), AttachmentProgress.class);
        assertThat(progress.uploadId()).isEqualTo("0123456789abcdef0123456789abcdef");
        assertThat(progress.phase()).isEqualTo("uploading");
        assertThat(progress.percent()).isEqualTo(50);
        JsonNode typingNotification = mapper.readTree(
            Files.readString(GOLDEN.resolve("event-typing.notification.json")));
        TypingUserSummary typing = mapper.treeToValue(
            typingNotification.path(KEY_PARAMS).path("typing").get(0),
            TypingUserSummary.class);
        assertThat(typing.label()).isEqualTo("Bob");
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
        assertThat(entry.readReceipts()).isEmpty();
        assertThat(entry.locationLat()).isEqualTo(60.169857);
    }
}
