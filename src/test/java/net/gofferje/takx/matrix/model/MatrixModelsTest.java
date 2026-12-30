package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class MatrixModelsTest
{
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void roomSummaryReadsSidecarBooleanPropertyNames() throws Exception
    {
        RoomSummary room = mapper.readValue("""
            {
              "roomId": "!room:gofferje.net",
              "name": "Ops",
              "isDirect": true,
              "isEncrypted": true,
              "membership": "joined",
              "unreadMessages": 1,
              "unreadNotifications": 3,
              "latestTimestampMs": 1234
            }
            """, RoomSummary.class);

        assertThat(room.direct()).isTrue();
        assertThat(room.encrypted()).isTrue();
        assertThat(room.displayLabel()).contains("Ops", "[DM]", "[E2EE]", "(3)");
    }

    @Test
    void timelineSnapshotHandlesNullEntriesSafely() throws Exception
    {
        TimelineSnapshot snapshot = mapper.readValue(
            "{\"roomId\":\"!room:gofferje.net\",\"entries\":null,\"reachedStart\":false}",
            TimelineSnapshot.class);
        assertThat(snapshot.entries()).isEmpty();
    }

    @Test
    void timelineEntryReadsMediaMetadata() throws Exception
    {
        TimelineEntry entry = mapper.readValue("""
            {
              "itemId": "item-1",
              "eventId": "$event",
              "senderId": "@alice:gofferje.net",
              "senderName": "Alice",
              "timestampMs": 1234,
              "kind": "image",
              "body": "Caption",
              "formattedBody": "<b>Caption</b>",
              "own": false,
              "sendState": "sent",
              "fileName": "photo.png",
              "mimeType": "image/png",
              "mediaSize": 2048,
              "mediaAvailable": true,
              "cotAvailable": false,
              "locationLat": 60.169857,
              "locationLon": 24.938379,
              "locationAccuracy": 5.0,
              "locationTs": 123456,
              "reactions": [
                {"key": "👍", "count": 2, "own": true},
                {"key": "❤️", "count": 1, "own": false}
              ],
              "readReceipts": [
                {"userId": "@bob:gofferje.net", "name": "Bob", "timestampMs": 1240}
              ]
            }
            """, TimelineEntry.class);
        assertThat(entry.formattedBody()).isEqualTo("<b>Caption</b>");
        assertThat(entry.fileName()).isEqualTo("photo.png");
        assertThat(entry.mimeType()).isEqualTo("image/png");
        assertThat(entry.mediaSize()).isEqualTo(2048);
        assertThat(entry.mediaAvailable()).isTrue();
        assertThat(entry.cotAvailable()).isFalse();
        assertThat(entry.locationLat()).isEqualTo(60.169857);
        assertThat(entry.locationLon()).isEqualTo(24.938379);
        assertThat(entry.locationAccuracy()).isEqualTo(5.0);
        assertThat(entry.locationTs()).isEqualTo(123456L);
        assertThat(entry.reactions()).hasSize(2);
        assertThat(entry.reactions().get(0).key()).isEqualTo("👍");
        assertThat(entry.reactions().get(0).count()).isEqualTo(2);
        assertThat(entry.reactions().get(0).own()).isTrue();
        assertThat(entry.reactions().get(1).own()).isFalse();
        assertThat(entry.readReceipts()).hasSize(1);
        assertThat(entry.readReceipts().get(0).label()).isEqualTo("Bob");
        assertThat(entry.readReceipts().get(0).userId()).isEqualTo("@bob:gofferje.net");
        assertThat(entry.readReceipts().get(0).timestampMs()).isEqualTo(1240L);
    }

    @Test
    void timelineEntryDefaultsReactionsWhenMissing() throws Exception
    {
        TimelineEntry entry = mapper.readValue("""
            {
              "itemId": "item-2",
              "eventId": "$event",
              "senderId": "@alice:example.org",
              "senderName": "Alice",
              "timestampMs": 1234,
              "kind": "text",
              "body": "hello",
              "own": true,
              "sendState": "sent"
            }
            """, TimelineEntry.class);
        assertThat(entry.reactions()).isEmpty();
        assertThat(entry.readReceipts()).isEmpty();
    }

    @Test
    void typingUserSummaryFallsBackToUserId() throws Exception
    {
        TypingUserSummary named = mapper.readValue(
            "{\"userId\":\"@alice:example.org\",\"name\":\"Alice\"}", TypingUserSummary.class);
        TypingUserSummary unnamed = mapper.readValue(
            "{\"userId\":\"@bob:example.org\",\"name\":\"  \"}", TypingUserSummary.class);
        assertThat(named.label()).isEqualTo("Alice");
        assertThat(unnamed.label()).isEqualTo("@bob:example.org");
    }

    @Test
    void roomSummaryReadsAvatarUrl() throws Exception
    {
        RoomSummary room = mapper.readValue("""
            {
              "roomId": "!room:gofferje.net",
              "name": "Ops",
              "avatarUrl": "mxc://gofferje.net/abc123",
              "isDirect": false,
              "isEncrypted": true,
              "membership": "joined",
              "unreadMessages": 0,
              "unreadNotifications": 0
            }
            """, RoomSummary.class);

        assertThat(room.avatarUrl()).isEqualTo("mxc://gofferje.net/abc123");
    }

    @Test
    void securityStatusParsesVerificationFlowAndAvatar() throws Exception
    {
        SecurityStatus status = mapper.readValue("""
            {
              "verificationState": "unverified",
              "recoveryState": "enabled",
              "crossSigningReady": true,
              "masterKey": true,
              "selfSigningKey": true,
              "userSigningKey": true,
              "userId": "@alice:gofferje.net",
              "deviceId": "DEVICE",
              "avatarUrl": "mxc://gofferje.net/own",
              "flow": {
                "flowId": "flow-1",
                "state": "sas_ready",
                "incoming": true,
                "emojis": [{"symbol": "🐶", "description": "Dog"}],
                "formattedEmojis": "1. 🐶 Dog",
                "decimals": [1, 2, 3],
                "message": "Compare",
                "otherDeviceId": "OTHER",
                "canAccept": false,
                "canConfirm": true
              }
            }
            """, SecurityStatus.class);

        assertThat(status.avatarUrl()).isEqualTo("mxc://gofferje.net/own");
        assertThat(status.recoveryEnabled()).isTrue();
        assertThat(status.flow()).isNotNull();
        assertThat(status.flow().canConfirm()).isTrue();
        assertThat(status.flow().emojis()).extracting(EmojiItem::description).containsExactly("Dog");
        assertThat(status.flow().decimals()).containsExactly(1, 2, 3);
    }

    @Test
    void attachmentProgressParsesStreamedFields() throws Exception
    {
        AttachmentProgress progress = mapper.readValue("""
            {
              "uploadId": "0123456789abcdef0123456789abcdef",
              "roomId": "!room:gofferje.net",
              "fileName": "photo.png",
              "phase": "uploading",
              "current": 512,
              "total": 1024,
              "percent": 50,
              "message": "retrying",
              "sequence": 7
            }
            """, AttachmentProgress.class);
        assertThat(progress.uploadId()).isEqualTo("0123456789abcdef0123456789abcdef");
        assertThat(progress.phase()).isEqualTo("uploading");
        assertThat(progress.current()).isEqualTo(512);
        assertThat(progress.total()).isEqualTo(1024);
        assertThat(progress.percent()).isEqualTo(50);
        assertThat(progress.message()).isEqualTo("retrying");
    }

    @Test
    void sessionStatusParsesLockedAccount() throws Exception
    {
        SessionStatus status = mapper.readValue("""
            {
              "configured": true,
              "locked": true,
              "authenticated": false,
              "userId": "@alice:gofferje.net",
              "deviceId": "DEVICE",
              "homeserver": "https://matrix.gofferje.net/",
              "connection": "offline"
            }
            """, SessionStatus.class);
        assertThat(status.locked()).isTrue();
        assertThat(status.authenticated()).isFalse();
        assertThat(status.userId()).isEqualTo("@alice:gofferje.net");
    }
}
