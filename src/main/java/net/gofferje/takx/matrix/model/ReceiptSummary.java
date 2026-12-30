package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** One other room member's read receipt for a timeline entry. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReceiptSummary(String userId, String name, long timestampMs)
{
    public String label()
    {
        return name == null || name.isBlank() ? userId : name;
    }
}
