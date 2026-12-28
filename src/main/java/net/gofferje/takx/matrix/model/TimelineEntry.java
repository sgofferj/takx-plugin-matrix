package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TimelineEntry(
    String itemId,
    String eventId,
    String senderId,
    String senderName,
    long timestampMs,
    String kind,
    String body,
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
    Long locationTs)
{
}
