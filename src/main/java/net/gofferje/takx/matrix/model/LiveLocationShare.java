package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record LiveLocationShare(
    String userId,
    String name,
    long startMs,
    long timeoutMs,
    String geoUri,
    long fixMs)
{
}
