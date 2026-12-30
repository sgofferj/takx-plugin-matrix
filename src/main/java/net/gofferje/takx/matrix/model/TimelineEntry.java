package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TimelineEntry(
    String itemId,
    String eventId,
    String senderId,
    String senderName,
    long timestampMs,
    String kind,
    String body,
    String formattedBody,
    boolean own,
    String sendState,
    String fileName,
    String mimeType,
    long mediaSize,
    boolean mediaAvailable,
    boolean cotAvailable,
    Double locationLat,
    Double locationLon,
    Double locationAccuracy,
    Long locationTs,
    List<ReactionSummary> reactions,
    List<ReceiptSummary> readReceipts)
{
    public TimelineEntry
    {
        reactions = reactions == null ? List.of() : List.copyOf(reactions);
        readReceipts = readReceipts == null ? List.of() : List.copyOf(readReceipts);
    }
}
