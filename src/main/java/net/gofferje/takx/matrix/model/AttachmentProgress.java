package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Streamed progress for an attachment queued in the Matrix send queue. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AttachmentProgress(
    String uploadId,
    String roomId,
    String fileName,
    String phase,
    long current,
    long total,
    int percent,
    String message)
{
}
