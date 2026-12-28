package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TimelineSnapshot(String roomId, List<TimelineEntry> entries, boolean reachedStart)
{
    public TimelineSnapshot
    {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }
}
