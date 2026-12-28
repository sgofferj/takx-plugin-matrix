package net.gofferje.takx.matrix.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record VerificationFlow(
    String flowId,
    String state,
    boolean incoming,
    List<EmojiItem> emojis,
    String formattedEmojis,
    List<Integer> decimals,
    String message,
    String otherDeviceId,
    boolean canAccept,
    boolean canConfirm)
{
    public VerificationFlow
    {
        emojis = emojis == null ? List.of() : List.copyOf(emojis);
        decimals = decimals == null ? List.of() : List.copyOf(decimals);
    }
}
