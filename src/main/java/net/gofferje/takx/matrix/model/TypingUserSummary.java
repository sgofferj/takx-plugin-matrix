package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** One other room member currently typing. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TypingUserSummary(String userId, String name)
{
    public String label()
    {
        return name == null || name.isBlank() ? userId : name;
    }
}
