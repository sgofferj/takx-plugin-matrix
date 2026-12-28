package net.gofferje.takx.matrix.share;

import gov.tak.api.comms.commo.IContactManager;
import gov.tak.api.cot.event.CotEvent;
import gov.tak.api.cot.exporter.ICotExporterManager;
import gov.tak.api.engine.map.coords.IGeoPoint;
import gov.tak.api.maps.MapItem;
import gov.tak.api.maps.coords.GeoPoint;
import gov.takx.api.mapobject.IMapObject;
import net.gofferje.takx.matrix.model.MapSharePayload;

/** Extracts and validates a user-selected TAKX map item for outbound Matrix sharing. */
@SuppressWarnings("PMD.CognitiveComplexity")
public final class MapSharePreparer
{
    private final ICotExporterManager exporterManager;
    private final IContactManager contactManager;

    public MapSharePreparer(ICotExporterManager exporterManager, IContactManager contactManager)
    {
        this.exporterManager = exporterManager;
        this.contactManager = contactManager;
    }

    public boolean mayOffer(MapItem item)
    {
        if (item == null || item instanceof IMapObject object && object.isSelfMarker())
        {
            return false;
        }
        if (isContact(item))
        {
            return false;
        }
        CotEvent latest = item.getLatestCotEvent();
        String how = latest == null ? null : latest.getHow();
        return MapSharePolicy.isCotTypeAllowed(item.getCotType(), how);
    }

    public MapSharePayload prepare(MapItem item)
    {
        if (item == null)
        {
            throw new IllegalArgumentException("No map item was selected");
        }
        if (item instanceof IMapObject object && object.isSelfMarker())
        {
            throw new IllegalArgumentException("Your own location marker cannot be shared via Matrix");
        }
        if (isContact(item))
        {
            throw new IllegalArgumentException("TAK contacts cannot be shared via Matrix");
        }
        CotEvent cot = export(item);
        if (cot == null)
        {
            throw new IllegalArgumentException("This map item has no shareable CoT representation");
        }
        if (!MapSharePolicy.isCotTypeAllowed(cot.getType(), cot.getHow()))
        {
            throw new IllegalArgumentException(
                "This map item type cannot be shared (" + safeType(cot) + ")");
        }
        if (cot.getUID() == null || cot.getUID().isBlank())
        {
            throw new IllegalArgumentException("Map item has no CoT UID");
        }
        StringBuilder xml = new StringBuilder();
        cot.buildXml(xml);
        String cotXml = xml.toString();
        MapSharePolicy.validateCotXml(cotXml);

        double latitude;
        double longitude;
        IGeoPoint point = cot.getPoint();
        if (point == null && item instanceof IMapObject object)
        {
            GeoPoint location = object.getLocation();
            if (location == null)
            {
                throw new IllegalArgumentException("Map item has no valid position");
            }
            latitude = location.getLatitude();
            longitude = location.getLongitude();
        }
        else if (point == null)
        {
            throw new IllegalArgumentException("Map item has no valid position");
        }
        else
        {
            latitude = point.getLatitude();
            longitude = point.getLongitude();
        }
        MapSharePolicy.validatePosition(latitude, longitude);

        String title = item.getTitle();
        if ((title == null || title.isBlank()) && item instanceof IMapObject object)
        {
            title = object.getName();
        }
        title = sanitizeTitle(title);
        MapSharePolicy.validateTitle(title);
        return new MapSharePayload(title, latitude, longitude, cotXml);
    }

    private CotEvent export(MapItem item)
    {
        if (exporterManager != null && item instanceof IMapObject object)
        {
            CotEvent exported = exporterManager.export(object);
            if (exported != null)
            {
                return exported;
            }
        }
        return item.getLatestCotEvent();
    }

    private boolean isContact(MapItem item)
    {
        String uid = item.getUid();
        return contactManager != null && uid != null && !uid.isBlank()
            && contactManager.findContactByUid(uid) != null;
    }

    private static String sanitizeTitle(String title)
    {
        if (title == null)
        {
            return "";
        }
        String cleaned = title.chars()
            .map(character -> Character.isISOControl(character) ? ' ' : character)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString()
            .trim();
        if (cleaned.isEmpty())
        {
            return "Shared map item";
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MapSharePolicy.MAX_TITLE_CHARS)
        {
            int end = cleaned.offsetByCodePoints(0, MapSharePolicy.MAX_TITLE_CHARS);
            cleaned = cleaned.substring(0, end);
        }
        return cleaned;
    }

    private static String safeType(CotEvent cot)
    {
        return cot.getType() == null || cot.getType().isBlank() ? "unknown type" : cot.getType();
    }
}
