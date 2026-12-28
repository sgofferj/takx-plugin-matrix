package net.gofferje.takx.matrix.share;

import gov.tak.api.comms.commo.IContactManager;
import gov.tak.api.cot.ICotEventReceiver;
import gov.tak.api.engine.map.coords.IGeoPoint;
import gov.tak.api.cot.event.CotEvent;
import gov.tak.api.cot.importer.ImportResult;
import gov.tak.api.maps.PointMapItem;
import gov.takx.api.mapobject.IMapObject;
import gov.takx.api.mapobject.IMapObjectManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.SwingUtilities;
import java.lang.invoke.MethodHandles;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** Explicit "On map" import of Matrix-shared map items into TAKX (never TAK Server). */
@SuppressWarnings({
    "PMD.AvoidCatchingGenericException",
    "PMD.CognitiveComplexity",
    "PMD.GuardLogStatement",
    "PMD.UseObjectForClearerAPI"
})
public final class MapCotImportService implements AutoCloseable
{
    private static final Logger LOG = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());
    private static final int PER_MINUTE = 20;

    public record Outcome(
        boolean imported,
        String message,
        String uid,
        Double latitude,
        Double longitude)
    {
        public Outcome(boolean imported, String message, String uid)
        {
            this(imported, message, uid, null, null);
        }
    }

    private final ICotEventReceiver receiver;
    private final IMapObjectManager mapObjects;
    private final IContactManager contacts;
    private final InboundCotRateLimiter rateLimiter = new InboundCotRateLimiter(PER_MINUTE);
    private final Map<String, String> importedByUid = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable ->
    {
        Thread thread = new Thread(runnable, "Matrix-map-import");
        thread.setDaemon(true);
        return thread;
    });

    public MapCotImportService(
        ICotEventReceiver receiver,
        IMapObjectManager mapObjects,
        IContactManager contacts)
    {
        this.receiver = receiver;
        this.mapObjects = mapObjects;
        this.contacts = contacts;
    }

    public void importCotAsync(
        String cotXml,
        String senderId,
        String senderName,
        String ownUserId,
        Consumer<Outcome> callback)
    {
        importCotAsync(cotXml, senderId, senderName, ownUserId, false, callback);
    }

    public void importCotAsync(
        String cotXml,
        String senderId,
        String senderName,
        String ownUserId,
        boolean allowOtherServer,
        Consumer<Outcome> callback)
    {
        executor.execute(() ->
        {
            Outcome outcome = importNow(
                cotXml, senderId, senderName, ownUserId, allowOtherServer);
            SwingUtilities.invokeLater(() -> callback.accept(outcome));
        });
    }

    public void showOwnAsync(String cotXml, Consumer<Outcome> callback)
    {
        executor.execute(() ->
        {
            Outcome outcome = showOwnNow(cotXml);
            SwingUtilities.invokeLater(() -> callback.accept(outcome));
        });
    }

    Outcome importNow(String cotXml, String senderId, String senderName, String ownUserId)
    {
        return importNow(cotXml, senderId, senderName, ownUserId, false);
    }

    Outcome importNow(
        String cotXml,
        String senderId,
        String senderName,
        String ownUserId,
        boolean allowOtherServer)
    {
        InboundCotPolicy.Refusal markup = InboundCotPolicy.validateMarkup(cotXml);
        if (markup != null)
        {
            return refused(markup);
        }
        CotEvent event;
        try
        {
            event = CotEvent.parse(cotXml);
        }
        catch (RuntimeException e)
        {
            return refused(InboundCotPolicy.Refusal.MARKUP);
        }
        if (event == null || !event.isValid())
        {
            return refused(InboundCotPolicy.Refusal.MARKUP);
        }
        String uid = event.getUID() == null ? "" : event.getUID();
        IMapObject existing = mapObjects == null || uid.isBlank() ? null : mapObjects.getMapObject(uid);
        PointMapItem self = mapObjects == null ? null : mapObjects.getSelfMarker();
        String ownUid = self == null ? null : self.getUid();
        boolean contact = contacts != null && !uid.isBlank()
            && contacts.findContactByUid(uid) != null;
        String placedBy = uid.isBlank() ? null : importedByUid.get(uid);
        InboundCotPolicy.Refusal refusal = InboundCotPolicy.validateEvent(
            event.getType(),
            event.getHow(),
            uid,
            senderId,
            ownUserId,
            ownUid,
            contact,
            existing != null,
            placedBy,
            allowOtherServer);
        if (refusal != null)
        {
            return refused(refusal);
        }
        if (senderId == null || !rateLimiter.allow(senderId, System.currentTimeMillis()))
        {
            return refused(InboundCotPolicy.Refusal.RATE);
        }
        if (receiver == null)
        {
            return new Outcome(false, "TAKX CoT import is unavailable", uid);
        }
        CotEvent safe = new CotEvent(event);
        InboundCotPolicy.pruneAndAttribute(safe, senderId, senderName);
        try
        {
            ImportResult result = receiver.cotEventReceived(safe)
                .get(10, TimeUnit.SECONDS);
            if (result == ImportResult.FAILURE || result == ImportResult.IGNORE)
            {
                return refused(InboundCotPolicy.Refusal.MARKUP);
            }
            importedByUid.put(uid, senderId);
            return new Outcome(true, "Map item added to the map", uid);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return new Outcome(false, "Map item import was interrupted", uid);
        }
        catch (ExecutionException | TimeoutException | RuntimeException e)
        {
            LOG.warn("Could not import Matrix map item: {}", e.getClass().getSimpleName());
            return new Outcome(false, "Could not import the map item", uid);
        }
    }

    Outcome showOwnNow(String cotXml)
    {
        InboundCotPolicy.Refusal markup = InboundCotPolicy.validateMarkup(cotXml);
        if (markup != null)
        {
            return refused(markup);
        }
        CotEvent event;
        try
        {
            event = CotEvent.parse(cotXml);
        }
        catch (RuntimeException e)
        {
            return refused(InboundCotPolicy.Refusal.MARKUP);
        }
        if (event == null || !event.isValid() || event.getUID() == null
            || event.getUID().isBlank())
        {
            return refused(InboundCotPolicy.Refusal.MARKUP);
        }
        String uid = event.getUID();
        IMapObject existing = mapObjects == null ? null : mapObjects.getMapObject(uid);
        if (existing == null)
        {
            IGeoPoint point = event.getPoint();
            if (point != null
                && Double.isFinite(point.getLatitude())
                && Double.isFinite(point.getLongitude())
                && point.getLatitude() >= -90.0 && point.getLatitude() <= 90.0
                && point.getLongitude() >= -180.0 && point.getLongitude() <= 180.0
                && !(point.getLatitude() == 0.0 && point.getLongitude() == 0.0))
            {
                return new Outcome(
                    false,
                    "Map item is no longer on the map; showing its shared position",
                    uid,
                    point.getLatitude(),
                    point.getLongitude());
            }
            return new Outcome(false, "This map item is not on the map anymore", uid);
        }
        return new Outcome(true, "Showing shared map item", uid);
    }

    private static Outcome refused(InboundCotPolicy.Refusal refusal)
    {
        return new Outcome(false, refusal.message(), null);
    }

    @Override
    public void close()
    {
        executor.shutdownNow();
    }
}
