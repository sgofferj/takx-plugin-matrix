package net.gofferje.takx.matrix.share;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Pure outbound policy matching ODMatrix's map-item sharing rules. */
public final class MapSharePolicy
{
    public static final int MAX_TITLE_CHARS = 512;
    public static final int MAX_COT_UTF8_BYTES = 16 * 1024;

    private MapSharePolicy()
    {
    }

    public static boolean isCotTypeAllowed(String cotType, String how)
    {
        if (cotType == null || cotType.isBlank())
        {
            return false;
        }
        if (cotType.startsWith("a-"))
        {
            return how == null || !how.startsWith("m-");
        }
        return cotType.startsWith("b-m-p-")
            || cotType.startsWith("u-d-")
            || cotType.startsWith("u-rb-a")
            || "b-m-r".equals(cotType);
    }

    public static void validateTitle(String title)
    {
        if (title == null || title.isBlank())
        {
            throw new IllegalArgumentException("Map item has no title");
        }
        int count = title.codePointCount(0, title.length());
        if (count > MAX_TITLE_CHARS)
        {
            throw new IllegalArgumentException("Map item title is too long");
        }
        if (title.chars().anyMatch(Character::isISOControl))
        {
            throw new IllegalArgumentException("Map item title contains control characters");
        }
    }

    public static void validatePosition(double latitude, double longitude)
    {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
            || latitude < -90.0 || latitude > 90.0
            || longitude < -180.0 || longitude > 180.0
            || (latitude == 0.0 && longitude == 0.0))
        {
            throw new IllegalArgumentException(
                "Map item has no valid position (zero or out-of-range coordinates are not shared)");
        }
    }

    public static void validateCotXml(String cotXml)
    {
        if (cotXml == null || cotXml.isEmpty())
        {
            throw new IllegalArgumentException("Map item has no CoT representation");
        }
        if (cotXml.getBytes(StandardCharsets.UTF_8).length > MAX_COT_UTF8_BYTES)
        {
            throw new IllegalArgumentException("CoT representation exceeds 16 KiB");
        }
        String lower = cotXml.toLowerCase(Locale.ROOT);
        if (lower.contains("<!doctype") || lower.contains("<!entity"))
        {
            throw new IllegalArgumentException("CoT XML with DTD/entity declarations is not allowed");
        }
    }
}
