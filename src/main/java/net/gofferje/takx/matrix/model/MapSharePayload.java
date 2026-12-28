package net.gofferje.takx.matrix.model;

/** A validated TAKX map item ready to share as an ODMatrix-compatible Matrix location. */
public record MapSharePayload(String title, double latitude, double longitude, String cotXml)
{
}
