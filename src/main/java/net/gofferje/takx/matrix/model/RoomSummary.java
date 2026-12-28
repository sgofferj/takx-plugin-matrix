package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record RoomSummary(
    String roomId,
    String name,
    String avatarUrl,
    @JsonProperty("isDirect") boolean direct,
    @JsonProperty("isEncrypted") boolean encrypted,
    String membership,
    long unreadMessages,
    long unreadNotifications,
    Long latestTimestampMs)
{
    private static final String INVITED = "invited";

    public String displayLabel()
    {
        StringBuilder label = new StringBuilder(name == null || name.isBlank() ? roomId : name);
        if (direct)
        {
            label.append("  [DM]");
        }
        if (encrypted)
        {
            label.append("  [E2EE]");
        }
        if (INVITED.equals(membership))
        {
            label.append("  [INVITE]");
        }
        long unread = Math.max(unreadMessages, unreadNotifications);
        if (unread > 0)
        {
            label.append("  (").append(unread).append(')');
        }
        return label.toString();
    }
}
