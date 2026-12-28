package net.gofferje.takx.matrix.model;

/** The user's current position and fix accuracy in metres. */
public record LocationFix(double latitude, double longitude, double accuracy)
{
}
