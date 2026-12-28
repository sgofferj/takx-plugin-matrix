package net.gofferje.takx.matrix.share;

import net.gofferje.takx.matrix.model.LiveLocationShare;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Mirror of ODMatrix's LiveLocations marker policy. */
@SuppressWarnings({
    "PMD.AvoidInstantiatingObjectsInLoops",
    "PMD.CognitiveComplexity",
    "PMD.GodClass"
})
public final class LiveLocationsPolicy
{
    public static final long FRESH_MS = 10 * 60_000L;
    public static final long SKEW_MS = 60_000L;
    public static final int MAX_MARKERS = 100;
    public static final String UID_PREFIX = "odmatrix-live.";
    private static final Pattern LOCALPART = Pattern.compile("[a-z0-9._=/+-]{1,64}");
    private static final int GEO_URI_PREFIX_LENGTH = 4;
    private static final int PARTS_WITHOUT_ACCURACY = 1;
    private static final int PARTS_WITH_ACCURACY = 2;

    public record LiveMarker(
        String userId,
        String name,
        String uid,
        double latitude,
        double longitude,
        double accuracy,
        long fixMs,
        long staleMs)
    {
    }

    private LiveLocationsPolicy()
    {
    }

    public static List<LiveMarker> markers(
        List<LiveLocationShare> shares,
        String me,
        String server,
        Set<String> takUserIds,
        Set<String> takNamesLower,
        long nowMs)
    {
        return markers(shares, me, server, takUserIds, takNamesLower, nowMs, false);
    }

    public static List<LiveMarker> markers(
        List<LiveLocationShare> shares,
        String me,
        String server,
        Set<String> takUserIds,
        Set<String> takNamesLower,
        long nowMs,
        boolean allowOtherServers)
    {
        if (shares == null || shares.isEmpty()
            || (!allowOtherServers && (server == null || server.isEmpty())))
        {
            return List.of();
        }
        Map<String, LiveMarker> newest = new HashMap<>();
        for (LiveLocationShare share : shares)
        {
            if (share == null || share.userId() == null || share.userId().equals(me))
            {
                continue;
            }
            if (!allowOtherServers && !server.equals(serverPart(share.userId())))
            {
                continue;
            }
            if (takUserIds != null && takUserIds.contains(share.userId()))
            {
                continue;
            }
            String rawName = share.name() == null ? "" : share.name().trim();
            if (takNamesLower != null
                && takNamesLower.contains(rawName.toLowerCase(Locale.ROOT)))
            {
                continue;
            }
            long start = share.startMs();
            long timeout = share.timeoutMs();
            long fix = share.fixMs();
            if (nowMs >= saturatedAdd(start, timeout))
            {
                continue;
            }
            long age = nowMs - fix;
            if (age < -SKEW_MS || age > FRESH_MS)
            {
                continue;
            }
            double[] position = parseGeoUri(share.geoUri());
            if (position == null)
            {
                continue;
            }
            String name = InboundCotPolicy.sanitizeLine(
                rawName.isEmpty() ? share.userId() : rawName, 64);
            if (name.isEmpty())
            {
                name = share.userId();
            }
            long stale = Math.min(saturatedAdd(start, timeout), saturatedAdd(fix, FRESH_MS));
            LiveMarker marker = new LiveMarker(
                share.userId(), name, uid(share.userId()),
                position[0], position[1], position[2], fix, stale);
            LiveMarker previous = newest.get(share.userId());
            if (previous == null || marker.fixMs() > previous.fixMs())
            {
                newest.put(share.userId(), marker);
            }
        }
        List<LiveMarker> result = new ArrayList<>(newest.values());
        result.sort(Comparator.comparingLong(LiveMarker::fixMs).reversed());
        return result.size() <= MAX_MARKERS ? result : List.copyOf(result.subList(0, MAX_MARKERS));
    }

    public static String matrixIdOfCallsign(String callsign, String serverName)
    {
        if (callsign == null || serverName == null || serverName.isEmpty())
        {
            return null;
        }
        String part = callsign.trim().toLowerCase(Locale.ROOT);
        return LOCALPART.matcher(part).matches() ? "@" + part + ":" + serverName : null;
    }

    public static String uid(String userId)
    {
        try
        {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(userId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest)
            {
                hex.append(String.format(Locale.ROOT, "%02x", value));
            }
            return UID_PREFIX + hex.substring(0, 32);
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    public static String serverPart(String userId)
    {
        if (userId == null)
        {
            return "";
        }
        int colon = userId.indexOf(':');
        return colon < 0 || colon == userId.length() - 1 ? "" : userId.substring(colon + 1);
    }

    /** Strict ODMatrix-compatible geo URI parser: returns lat, lon, accuracy or null. */
    @SuppressWarnings("PMD.ReturnEmptyCollectionRatherThanNull")
    public static double[] parseGeoUri(String uri)
    {
        if (uri == null || uri.length() > 100)
        {
            return null;
        }
        String trimmed = uri.trim();
        if (!trimmed.startsWith("geo:"))
        {
            return null;
        }
        String[] parts = trimmed.substring(GEO_URI_PREFIX_LENGTH).split(";", -1);
        String[] coords = parts[0].split(",", -1);
        if (coords.length != 2
            || !validCoord(coords[0])
            || !validCoord(coords[1]))
        {
            return null;
        }
        double accuracy = 0.0;
        if (parts.length > PARTS_WITHOUT_ACCURACY)
        {
            if (parts.length != PARTS_WITH_ACCURACY || !parts[1].startsWith("u="))
            {
                return null;
            }
            String accuracyText = parts[1].substring(2);
            if (!validAccuracy(accuracyText))
            {
                return null;
            }
            try
            {
                accuracy = Double.parseDouble(accuracyText);
            }
            catch (NumberFormatException e)
            {
                return null;
            }
        }
        try
        {
            double latitude = Double.parseDouble(coords[0]);
            double longitude = Double.parseDouble(coords[1]);
            if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90.0 || latitude > 90.0
                || longitude < -180.0 || longitude > 180.0
                || (latitude == 0.0 && longitude == 0.0))
            {
                return null;
            }
            if (!Double.isFinite(accuracy) || accuracy < 0.0)
            {
                accuracy = 0.0;
            }
            return new double[] {latitude, longitude, accuracy};
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private static boolean validCoord(String value)
    {
        String unsigned = value.startsWith("-") ? value.substring(1) : value;
        String integer;
        String fraction = null;
        int dot = unsigned.indexOf('.');
        if (dot >= 0)
        {
            integer = unsigned.substring(0, dot);
            fraction = unsigned.substring(dot + 1);
        }
        else
        {
            integer = unsigned;
        }
        if (integer.isEmpty() || integer.length() > 3 || !digits(integer))
        {
            return false;
        }
        return fraction == null
            || (!fraction.isEmpty() && fraction.length() <= 10 && digits(fraction));
    }

    private static boolean validAccuracy(String value)
    {
        String integer;
        String fraction = null;
        int dot = value.indexOf('.');
        if (dot >= 0)
        {
            integer = value.substring(0, dot);
            fraction = value.substring(dot + 1);
        }
        else
        {
            integer = value;
        }
        if (integer.isEmpty() || integer.length() > 6 || !digits(integer))
        {
            return false;
        }
        return fraction == null || (!fraction.isEmpty() && digits(fraction));
    }

    private static boolean digits(String value)
    {
        for (int index = 0; index < value.length(); index++)
        {
            char character = value.charAt(index);
            if (character < '0' || character > '9')
            {
                return false;
            }
        }
        return true;
    }

    private static long saturatedAdd(long left, long right)
    {
        try
        {
            return Math.addExact(left, right);
        }
        catch (ArithmeticException e)
        {
            return Long.MAX_VALUE;
        }
    }

    static Set<String> takNames(String... names)
    {
        Set<String> result = new HashSet<>();
        for (String name : names)
        {
            if (name != null)
            {
                result.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }
        return result;
    }
}
