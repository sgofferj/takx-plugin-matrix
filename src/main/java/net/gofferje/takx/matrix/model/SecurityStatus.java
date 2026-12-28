package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SecurityStatus(
    String verificationState,
    String recoveryState,
    boolean crossSigningReady,
    boolean masterKey,
    boolean selfSigningKey,
    boolean userSigningKey,
    String userId,
    String deviceId,
    String avatarUrl,
    VerificationFlow flow)
{
    public boolean verified()
    {
        return "verified".equals(verificationState);
    }

    public boolean recoveryEnabled()
    {
        return "enabled".equals(recoveryState);
    }
}
