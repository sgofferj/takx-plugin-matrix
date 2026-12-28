package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SessionStatus(
    boolean configured,
    boolean locked,
    boolean authenticated,
    String userId,
    String deviceId,
    String homeserver,
    String connection)
{
    public static SessionStatus unconfigured()
    {
        return new SessionStatus(false, false, false, null, null, null, "offline");
    }
}
