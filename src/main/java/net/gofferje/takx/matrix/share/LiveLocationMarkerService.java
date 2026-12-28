package net.gofferje.takx.matrix.share;

import gov.tak.api.cot.CoordinatedTime;
import gov.tak.api.cot.ICotEventReceiver;
import gov.tak.api.cot.event.CotDetail;
import gov.tak.api.cot.event.CotEvent;
import gov.tak.api.maps.coords.GeoPoint;
import gov.takx.api.mapobject.IMapObject;
import gov.takx.api.mapobject.IMapObjectManager;
import net.gofferje.takx.matrix.model.LiveLocationShare;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Places Element X live-location shares on the TAKX map via the internal CoT receiver only. */
@SuppressWarnings({"PMD.AvoidCatchingGenericException", "PMD.GuardLogStatement"})
public final class LiveLocationMarkerService
{
    private static final Logger LOG = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    private final ICotEventReceiver receiver;
    private final IMapObjectManager mapObjects;
    private final Set<String> shown = new HashSet<>();

    public LiveLocationMarkerService(ICotEventReceiver receiver, IMapObjectManager mapObjects)
    {
        this.receiver = receiver;
        this.mapObjects = mapObjects;
    }

    public synchronized void update(
        List<LiveLocationShare> shares,
        String me,
        String server,
        Set<String> takUserIds,
        Set<String> takNamesLower,
        long nowMs)
    {
        update(shares, me, server, takUserIds, takNamesLower, nowMs, false);
    }

    public synchronized void update(
        List<LiveLocationShare> shares,
        String me,
        String server,
        Set<String> takUserIds,
        Set<String> takNamesLower,
        long nowMs,
        boolean allowOtherServers)
    {
        List<LiveLocationsPolicy.LiveMarker> markers = LiveLocationsPolicy.markers(
            shares, me, server, takUserIds, takNamesLower, nowMs, allowOtherServers);
        Set<String> current = new HashSet<>();
        for (LiveLocationsPolicy.LiveMarker marker : markers)
        {
            current.add(marker.uid());
        }
        Set<String> removed = new HashSet<>(shown);
        removed.removeAll(current);
        for (String uid : removed)
        {
            removeMarker(uid);
        }
        for (LiveLocationsPolicy.LiveMarker marker : markers)
        {
            dispatch(marker);
        }
        shown.clear();
        shown.addAll(current);
    }

    public synchronized void clear()
    {
        for (String uid : new HashSet<>(shown))
        {
            removeMarker(uid);
        }
        shown.clear();
    }

    private void removeMarker(String uid)
    {
        if (mapObjects == null)
        {
            return;
        }
        try
        {
            IMapObject existing = mapObjects.getMapObject(uid);
            if (existing != null)
            {
                mapObjects.deleteMapObject(existing);
            }
        }
        catch (RuntimeException e)
        {
            LOG.debug("Could not remove live location marker: {}", e.getClass().getSimpleName());
        }
    }

    private void dispatch(LiveLocationsPolicy.LiveMarker marker)
    {
        if (receiver == null)
        {
            return;
        }
        try
        {
            CotEvent event = new CotEvent();
            event.setVersion("2.0");
            event.setUID(marker.uid());
            event.setType("a-f-G");
            event.setHow("m-g");
            event.setTime(new CoordinatedTime(marker.fixMs()));
            event.setStart(new CoordinatedTime());
            event.setStale(new CoordinatedTime(marker.staleMs()));
            event.setPoint(new GeoPoint(
                marker.latitude(), marker.longitude(), 0.0, marker.accuracy(), 0.0));
            CotDetail detail = new CotDetail("detail");
            CotDetail contact = new CotDetail("contact");
            contact.setAttribute("callsign", marker.name());
            detail.addChild(contact);
            CotDetail remarks = new CotDetail("remarks");
            remarks.setInnerText("Live location from " + marker.userId());
            detail.addChild(remarks);
            event.setDetail(detail);
            receiver.cotEventReceived(event);
        }
        catch (RuntimeException e)
        {
            LOG.warn("Could not place live location marker: {}", e.getClass().getSimpleName());
        }
    }
}
