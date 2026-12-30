package net.gofferje.takx.matrix;

import com.fasterxml.jackson.databind.ObjectMapper;
import gov.tak.api.comms.commo.IContactManager;
import gov.tak.api.comms.takserver.ITakServerConnectionManager;
import gov.takx.api.notification.INotificationService;
import gov.takx.api.notification.Notification;
import gov.tak.api.contact.IIndividualContact;
import gov.tak.api.contact.IIndividualContactManager;
import gov.tak.api.cot.ICotEventReceiver;
import gov.tak.api.cot.exporter.ICotExporterManager;
import gov.tak.api.maps.MapItem;
import gov.tak.api.maps.PointMapItem;
import gov.tak.api.maps.coords.GeoPoint;
import gov.takx.api.globe.IGlobeDelegate;
import gov.takx.api.globe.IGlobeManager;
import gov.takx.api.filesystem.IVirtualFileSystem;
import gov.takx.api.filesystem.VFSScope;
import gov.takx.api.plugin.annotations.AppPlugin;
import gov.takx.api.plugin.annotations.LibraryDependency;
import gov.takx.api.plugin.annotations.PluginDescriptor;
import gov.takx.api.plugin.annotations.PluginSpecification;
import gov.takx.api.plugin.app.AAppPlugin;
import gov.takx.api.plugin.app.IAppPluginManager;
import gov.takx.api.plugin.support.SupportedPlatformVersion;
import gov.takx.api.ui.ComponentPosition;
import gov.takx.api.ui.IUISpaceManager;
import gov.takx.api.ui.UISpaceFocusEvent;
import gov.takx.api.ui.UISpaceResizeEvent;
import gov.takx.api.ui.UISpaceStateChangeEvent;
import gov.takx.api.ui.UISpaceVisibilityEvent;
import gov.takx.api.mapobject.IMapObjectManager;
import gov.takx.api.ui.contextmenu.IContextMenuManager;
import gov.takx.platform.ui.ComponentDescriptor;
import gov.takx.platform.ui.ComponentDescriptorBuilder;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import net.gofferje.takx.matrix.model.LiveLocationShare;
import net.gofferje.takx.matrix.model.LocationFix;
import net.gofferje.takx.matrix.model.MapSharePayload;
import net.gofferje.takx.matrix.model.RoomSummary;
import net.gofferje.takx.matrix.model.TimelineEntry;
import net.gofferje.takx.matrix.share.LiveLocationMarkerService;
import net.gofferje.takx.matrix.share.LiveLocationsPolicy;
import net.gofferje.takx.matrix.share.MapCotImportService;
import net.gofferje.takx.matrix.share.MapSharePreparer;
import net.gofferje.takx.matrix.share.MatrixMapShareMenu;
import net.gofferje.takx.matrix.settings.ChatWindowConfig;
import net.gofferje.takx.matrix.settings.ChatWindowStateStore;
import net.gofferje.takx.matrix.ui.MatrixPanel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** TAKX entry point for the dedicated Matrix workspace. */
@AppPlugin(
    spec = @PluginSpecification(
        family = MatrixConstants.FAMILY,
        type = MatrixConstants.TYPE,
        version = MatrixConstants.VERSION,
        minimumSupportedVersion = SupportedPlatformVersion.V5_9,
        iconPath = "icons/matrix.svg"),
    descriptor = @PluginDescriptor(
        name = "Matrix",
        description = "Dedicated Matrix workspace backed by the Matrix Rust SDK",
        longDescription = "Rooms and direct messages with end-to-end encryption, attachments, "
            + "persistent sessions and offline recovery. Matrix chat is separate from TAKX GeoChat.",
        vendor = "Stefan Gofferje",
        copyright = "© 2026 Stefan Gofferje"),
    autoStartMode = IAppPluginManager.AutoStartMode.start)
@LibraryDependency("com.fasterxml.jackson.core.jackson-core")
@LibraryDependency("com.fasterxml.jackson.core.jackson-databind")
@LibraryDependency("com.fasterxml.jackson.core.jackson-annotations")
@SuppressWarnings({
    "UnusedDeclaration",
    "PMD.AvoidCatchingGenericException",
    "PMD.AvoidDeeplyNestedIfStmts",
    "PMD.CloseResource",
    "PMD.CognitiveComplexity",
    "PMD.CouplingBetweenObjects",
    "PMD.GodClass",
    "PMD.GuardLogStatement",
    "PMD.NullAssignment"
})
public class MatrixAppPlugin extends AAppPlugin
{
    private static final Logger LOG = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    private final ObjectMapper mapper = new ObjectMapper();
    private volatile boolean running;
    private volatile MatrixPanel panel;
    private volatile MatrixWorkspaceController controller;
    private volatile MapSharePreparer mapSharePreparer;
    private volatile MatrixMapShareMenu mapShareMenu;
    private volatile MapCotImportService mapCotImportService;
    private volatile LiveLocationMarkerService liveLocationMarkerService;
    private final Map<String, ChatWindow> chatWindows = new ConcurrentHashMap<>();
    private final Map<String, ChatWindowConfig> savedChatWindows = new LinkedHashMap<>();
    private Path chatWindowStateFile;
    private Timer persistChatStateTimer;
    private boolean suppressChatStateUpdates;

    private record ChatWindow(RoomSummary room, MatrixPanel component)
    {
    }

    @Inject
    private IContextMenuManager contextMenuManager;

    @Inject
    private ICotExporterManager cotExporterManager;

    @Inject
    private IContactManager contactManager;

    @Inject
    private ICotEventReceiver cotEventReceiver;

    @Inject
    private IMapObjectManager mapObjectManager;

    @Inject
    private IIndividualContactManager individualContactManager;

    @Inject
    private ITakServerConnectionManager takServerConnectionManager;

    @Inject
    private INotificationService notificationService;

    @Override
    public void start()
    {
        synchronized (this)
        {
            if (running)
            {
                return;
            }
            running = true;
        }
        if (mapCotImportService == null)
        {
            mapCotImportService = new MapCotImportService(
                cotEventReceiver, mapObjectManager, contactManager);
        }
        if (liveLocationMarkerService == null)
        {
            liveLocationMarkerService = new LiveLocationMarkerService(
                cotEventReceiver, mapObjectManager);
        }
        setupUI();
        registerMapShareMenu();
    }

    private LocationFix currentUserLocation()
    {
        if (mapObjectManager == null)
        {
            return null;
        }
        PointMapItem self = mapObjectManager.getSelfMarker();
        if (self == null)
        {
            return null;
        }
        GeoPoint point = self.getPoint();
        if (point == null || !point.isValid())
        {
            return null;
        }
        double latitude = point.getLatitude();
        double longitude = point.getLongitude();
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
            || latitude < -90.0 || latitude > 90.0
            || longitude < -180.0 || longitude > 180.0
            || (latitude == 0.0 && longitude == 0.0))
        {
            return null;
        }
        double accuracy = point.getCE();
        if (!Double.isFinite(accuracy) || accuracy < 0.0)
        {
            accuracy = 0.0;
        }
        return new LocationFix(latitude, longitude, accuracy);
    }

    private void showLocationOnMap(LocationFix fix)
    {
        if (fix == null || delegate == null)
        {
            return;
        }
        IGlobeManager manager = delegate.getGlobeManager();
        if (manager == null)
        {
            return;
        }
        IGlobeDelegate globe = manager.getLastFocusedGlobe();
        if (globe == null)
        {
            globe = manager.getPrimaryGlobeDelegate();
        }
        if (globe != null)
        {
            globe.goTo(fix.latitude(), fix.longitude());
        }
    }

    private void updateLiveLocations(List<LiveLocationShare> shares)
    {
        LiveLocationMarkerService service = liveLocationMarkerService;
        MatrixWorkspaceController currentController = controller;
        if (service == null || currentController == null)
        {
            return;
        }
        if (!currentController.odAllowsReceive())
        {
            service.clear();
            return;
        }
        String me = currentController.currentUserId();
        if (me == null || me.isBlank())
        {
            service.clear();
            return;
        }
        String server = LiveLocationsPolicy.serverPart(me);
        Set<String> takUserIds = new HashSet<>();
        Set<String> takNames = new HashSet<>();
        if (individualContactManager != null)
        {
            Set<IIndividualContact> contacts = individualContactManager.getContacts();
            if (contacts != null)
            {
                for (IIndividualContact contact : contacts)
                {
                    if (contact == null || contact.getName() == null)
                    {
                        continue;
                    }
                    String name = contact.getName();
                    takNames.add(name.trim().toLowerCase(Locale.ROOT));
                    String id = LiveLocationsPolicy.matrixIdOfCallsign(name, server);
                    if (id != null)
                    {
                        takUserIds.add(id);
                    }
                }
            }
        }
        service.update(
            shares == null ? List.of() : shares,
            me,
            server,
            takUserIds,
            takNames,
            System.currentTimeMillis(),
            currentController.odAllowOtherServers());
    }

    private void requestImportMapItem(String roomId, TimelineEntry entry)
    {
        MatrixPanel currentPanel = panel;
        MatrixWorkspaceController currentController = controller;
        MapCotImportService service = mapCotImportService;
        if (currentPanel == null || currentController == null || service == null
            || entry == null || !entry.cotAvailable()
            || !currentController.odAllowsReceive())
        {
            return;
        }
        currentController.fetchMapItemCot(roomId, entry.itemId(), (cot, error) ->
        {
            if (error != null)
            {
                currentPanel.onNotice("Could not load map item: " + error);
                return;
            }
            if (entry.own())
            {
                service.showOwnAsync(cot, outcome ->
                    handleImportOutcome(currentPanel, outcome));
            }
            else
            {
                service.importCotAsync(
                    cot,
                    entry.senderId(),
                    entry.senderName(),
                    currentController.currentUserId(),
                    currentController.odAllowOtherServers(),
                    outcome -> handleImportOutcome(currentPanel, outcome));
            }
        });
    }

    private void handleImportOutcome(MatrixPanel currentPanel, MapCotImportService.Outcome outcome)
    {
        if (outcome == null)
        {
            return;
        }
        currentPanel.onNotice(outcome.message());
        if (outcome.latitude() != null && outcome.longitude() != null)
        {
            showLocationOnMap(new LocationFix(outcome.latitude(), outcome.longitude(), 0.0));
            return;
        }
        if (outcome.imported() && outcome.uid() != null)
        {
            try
            {
                delegate.selectMapObject(outcome.uid());
            }
            catch (RuntimeException e)
            {
                LOG.debug("Could not select imported map item: {}", e.toString());
            }
        }
    }

    private void registerMapShareMenu()
    {
        IContextMenuManager menus = contextMenuManager;
        if (menus == null)
        {
            LOG.warn("TAKX context-menu service is unavailable; Send via Matrix will not be offered");
            return;
        }
        MapSharePreparer preparer = new MapSharePreparer(cotExporterManager, contactManager);
        MatrixMapShareMenu menu = new MatrixMapShareMenu(new MatrixMapShareMenu.Host()
        {
            @Override
            public boolean canShareMapItem(MapItem item)
            {
                return canShare(item);
            }

            @Override
            public void requestShareMapItem(MapItem item)
            {
                requestShare(item);
            }
        });
        mapSharePreparer = preparer;
        mapShareMenu = menu;
        menus.addContextMenuListener(menu);
    }

    private boolean canShare(MapItem item)
    {
        MatrixWorkspaceController currentController = controller;
        MapSharePreparer preparer = mapSharePreparer;
        return currentController != null
            && currentController.odAllowsSend()
            && currentController.isAuthenticated()
            && panel != null
            && preparer != null
            && preparer.mayOffer(item);
    }

    private void requestShare(MapItem item)
    {
        MatrixPanel currentPanel = panel;
        MatrixWorkspaceController currentController = controller;
        MapSharePreparer preparer = mapSharePreparer;
        if (currentPanel == null || currentController == null || !currentController.isAuthenticated()
            || preparer == null)
        {
            return;
        }
        if (!currentController.odAllowsSend())
        {
            currentPanel.onNotice("OpenDefence Matrix compatibility is disabled in Settings");
            return;
        }
        try
        {
            MapSharePayload payload = preparer.prepare(item);
            currentPanel.openShareDialog(payload);
        }
        catch (IllegalArgumentException error)
        {
            JOptionPane.showMessageDialog(
                currentPanel,
                error.getMessage(),
                "Send via Matrix",
                JOptionPane.WARNING_MESSAGE);
        }
        catch (RuntimeException error)
        {
            LOG.warn("Could not prepare map item for Matrix sharing: {}", error.getClass().getName());
            JOptionPane.showMessageDialog(
                currentPanel,
                "This map item could not be prepared for sharing.",
                "Send via Matrix",
                JOptionPane.WARNING_MESSAGE);
        }
    }

    private void setupUI()
    {
        if (!SwingUtilities.isEventDispatchThread())
        {
            SwingUtilities.invokeLater(this::setupUI);
            return;
        }
        if (panel != null)
        {
            return;
        }
        MatrixPanel newPanel = new MatrixPanel();
        String domain = TakServerDefaults.domainFromConnections(takServerConnectionManager);
        newPanel.setServerDefaults(
            TakServerDefaults.connectDefault(domain),
            TakServerDefaults.oauthDefault(domain));
        newPanel.setServerDiscoveryAction(() -> startServerDiscovery(newPanel));
        newPanel.setOpenChatWindowHandler(this::openChatWindow);
        newPanel.setCloseChatWindowsHandler(this::closeAllChatWindows);
        newPanel.setMapImportHandler(this::requestImportMapItem);
        newPanel.setLocationProvider(this::currentUserLocation);
        newPanel.setLocationActionHandler(this::showLocationOnMap);
        newPanel.setLiveLocationsHandler(this::updateLiveLocations);
        MatrixWorkspaceController newController = null;
        try
        {
            Path dataRoot = matrixDataRoot();
            chatWindowStateFile = dataRoot.resolve("chat-windows.json");
            List<ChatWindowConfig> saved = ChatWindowStateStore.load(chatWindowStateFile, mapper);
            synchronized (savedChatWindows)
            {
                savedChatWindows.clear();
                for (ChatWindowConfig config : saved)
                {
                    savedChatWindows.putIfAbsent(config.roomId(), config);
                }
                newPanel.setSavedChatRoomIds(new ArrayList<>(savedChatWindows.keySet()));
            }
            newController = new MatrixWorkspaceController(
                dataRoot,
                MatrixConstants.VERSION,
                mapper,
                this::registerPid,
                newPanel,
                this::showNotification);
            newPanel.setController(newController);
        }
        catch (IOException | RuntimeException e)
        {
            LOG.warn("Could not initialize Matrix workspace: {}", e.toString());
            newPanel.onNotice("Could not initialize Matrix data directory: " + e.getMessage());
        }
        panel = newPanel;
        controller = newController;
        startServerDiscovery(newPanel);

        IUISpaceManager uiSpaceManager = delegate.getUISpaceManager();
        if (uiSpaceManager != null)
        {
            ComponentDescriptor descriptor = new ComponentDescriptorBuilder(newPanel, "Matrix")
                .setIcon(MatrixAppPlugin.class.getResource("/icons/matrix.svg"))
                .setTooltipText("Matrix — dedicated encrypted chat workspace")
                .setComponentPosition(ComponentPosition.RIGHT)
                .build();
            uiSpaceManager.addComponent(descriptor, newPanel);
            uiSpaceManager.showComponent(newPanel);
        }
        if (newController != null)
        {
            newController.start();
        }
    }

    private Path matrixDataRoot() throws IOException
    {
        IVirtualFileSystem vfs = delegate.getVirtualFileSystem(VFSScope.Global);
        if (vfs == null || vfs.getFamilyRootDir() == null)
        {
            throw new IOException("TAKX global VFS is unavailable");
        }
        File root = new File(vfs.getFamilyRootDir(), "matrix");
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory())
        {
            throw new IOException("Could not create Matrix data directory");
        }
        return root.toPath();
    }

    private void openChatWindow(RoomSummary room)
    {
        if (!SwingUtilities.isEventDispatchThread())
        {
            SwingUtilities.invokeLater(() -> openChatWindow(room));
            return;
        }
        MatrixWorkspaceController currentController = controller;
        IUISpaceManager uiSpaceManager = delegate.getUISpaceManager();
        if (room == null || currentController == null || room.roomId() == null
            || uiSpaceManager == null)
        {
            return;
        }
        ChatWindow existing = chatWindows.get(room.roomId());
        if (existing != null)
        {
            uiSpaceManager.showComponent(existing.component());
            currentController.markRoomRead(room.roomId());
            return;
        }
        String title = chatTitle(room);
        MatrixPanel chatPanel = new MatrixPanel(true);
        chatPanel.setController(currentController);
        chatPanel.setMapImportHandler(this::requestImportMapItem);
        chatPanel.setLocationProvider(this::currentUserLocation);
        chatPanel.setLocationActionHandler(this::showLocationOnMap);
        chatPanel.setLiveLocationsHandler(this::updateLiveLocations);
        chatPanel.setCloseSelfHandler(() ->
            SwingUtilities.invokeLater(() -> closeChatWindow(room.roomId())));
        ChatWindow window = new ChatWindow(room, chatPanel);
        chatWindows.put(room.roomId(), window);
        ChatWindowConfig saved = savedChatConfig(room.roomId());
        ComponentDescriptorBuilder builder = new ComponentDescriptorBuilder(
            MatrixPanel.class, room.roomId(), title)
            .setIcon(MatrixAppPlugin.class.getResource("/icons/matrix.svg"))
            .setTooltipText("Matrix chat — " + title)
            .setComponentPosition(ComponentPosition.RIGHT)
            .setToolbarButtonVisible(false)
            .setCloseable(true)
            .setExternalizable(true);
        if (saved != null && saved.hasGeometry())
        {
            try
            {
                builder.setExternalizedRect(new Rectangle(
                    saved.x(), saved.y(), saved.width(), saved.height()));
            }
            catch (IllegalArgumentException e)
            {
                LOG.debug("Ignoring invalid saved Matrix chat window geometry: {}", e.toString());
            }
        }
        ComponentDescriptor descriptor = builder.build();
        chatPanel.onSettings(currentController.settings());
        chatPanel.onStatus(currentController.currentStatus(), null);
        chatPanel.showRoom(room);
        try
        {
            uiSpaceManager.addComponent(descriptor, chatPanel);
            uiSpaceManager.setComponentTitleText(chatPanel, title);
            uiSpaceManager.showComponent(chatPanel);
            restoreChatWindowPlacement(uiSpaceManager, chatPanel, saved);
            updateSavedChatWindow(room.roomId(), saved == null
                ? new ChatWindowConfig(room.roomId(), ChatWindowConfig.DOCKED, 0, 0, 0, 0)
                : saved);
        }
        catch (RuntimeException e)
        {
            LOG.warn("Could not open Matrix chat dockable: {}", e.toString());
            closeChatWindowOnEdt(room.roomId());
        }
    }

    private void restoreChatWindowPlacement(
        IUISpaceManager uiSpaceManager,
        MatrixPanel chatPanel,
        ChatWindowConfig saved)
    {
        if (saved == null)
        {
            return;
        }
        try
        {
            if (saved.externalized())
            {
                uiSpaceManager.showExternalizedComponent(chatPanel, true);
            }
            else if (saved.hasGeometry())
            {
                uiSpaceManager.setComponentSize(
                    chatPanel, new Dimension(saved.width(), saved.height()));
            }
        }
        catch (RuntimeException e)
        {
            LOG.debug("Could not restore Matrix chat window placement: {}", e.toString());
        }
    }

    private ChatWindowConfig savedChatConfig(String roomId)
    {
        synchronized (savedChatWindows)
        {
            return savedChatWindows.get(roomId);
        }
    }

    private void updateSavedChatWindow(String roomId, ChatWindowConfig config)
    {
        if (roomId == null || config == null || suppressChatStateUpdates)
        {
            return;
        }
        synchronized (savedChatWindows)
        {
            savedChatWindows.put(roomId, config);
        }
        scheduleChatWindowStatePersist();
    }

    private void removeSavedChatWindow(String roomId)
    {
        if (roomId == null || suppressChatStateUpdates)
        {
            return;
        }
        boolean removed;
        synchronized (savedChatWindows)
        {
            removed = savedChatWindows.remove(roomId) != null;
        }
        if (removed)
        {
            scheduleChatWindowStatePersist();
        }
    }

    private void scheduleChatWindowStatePersist()
    {
        if (chatWindowStateFile == null || suppressChatStateUpdates)
        {
            return;
        }
        Runnable schedule = () ->
        {
            if (persistChatStateTimer == null)
            {
                persistChatStateTimer = new Timer(600, event -> persistChatWindowState());
                persistChatStateTimer.setRepeats(false);
            }
            persistChatStateTimer.restart();
        };
        if (SwingUtilities.isEventDispatchThread())
        {
            schedule.run();
        }
        else
        {
            SwingUtilities.invokeLater(schedule);
        }
    }

    private void persistChatWindowState()
    {
        if (chatWindowStateFile == null)
        {
            return;
        }
        List<ChatWindowConfig> snapshot;
        synchronized (savedChatWindows)
        {
            snapshot = List.copyOf(savedChatWindows.values());
        }
        try
        {
            ChatWindowStateStore.save(chatWindowStateFile, mapper, snapshot);
        }
        catch (IOException | RuntimeException e)
        {
            LOG.debug("Could not save Matrix chat window state: {}", e.toString());
        }
    }

    private static String chatTitle(RoomSummary room)
    {
        String name = room.name();
        if (name == null || name.isBlank())
        {
            name = room.roomId();
        }
        return "Matrix — " + name;
    }

    /** Keeps dockable chat windows synchronized with TAKX's docking lifecycle. */
    public void onUISpaceStateChange(@Observes UISpaceStateChangeEvent event)
    {
        if (event == null || !running || event.getComponent() == null || event.getState() == null)
        {
            return;
        }
        String roomId = roomIdForComponent(event.getComponent());
        if (roomId == null)
        {
            return;
        }
        if (event.getState() == UISpaceStateChangeEvent.DockingState.Closed)
        {
            SwingUtilities.invokeLater(() -> closeChatWindow(roomId));
            return;
        }
        ChatWindowConfig existing = savedChatConfig(roomId);
        String state = event.getState() == UISpaceStateChangeEvent.DockingState.Externalized
            || event.getState() == UISpaceStateChangeEvent.DockingState.MaximalExternalized
            ? ChatWindowConfig.EXTERNALIZED : event.getState().name();
        if (existing == null)
        {
            updateSavedChatWindow(roomId,
                new ChatWindowConfig(roomId, state, 0, 0, 0, 0));
        }
        else
        {
            updateSavedChatWindow(roomId, existing.withDockingState(state));
        }
    }

    /** Sends a read receipt when a Matrix workspace or chat window gains focus. */
    public void onUISpaceFocus(@Observes UISpaceFocusEvent event)
    {
        if (event != null && running && event.hasFocus() && event.getComponent() != null)
        {
            markComponentRoomRead(event.getComponent());
        }
    }

    /** Sends a read receipt when a Matrix workspace or chat window becomes visible. */
    public void onUISpaceVisibility(@Observes UISpaceVisibilityEvent event)
    {
        if (event != null && running && event.isVisible() && event.getComponent() != null)
        {
            markComponentRoomRead(event.getComponent());
        }
    }

    private void markComponentRoomRead(Component component)
    {
        MatrixWorkspaceController currentController = controller;
        if (currentController == null)
        {
            return;
        }
        String roomId = roomIdForComponent(component);
        if (roomId == null && panel != null && Objects.equals(component, panel))
        {
            roomId = panel.currentRoomId();
        }
        if (roomId != null && !roomId.isBlank())
        {
            currentController.markRoomRead(roomId);
        }
    }

    /** Records resized or moved Matrix chat window geometry for the next session. */
    public void onUISpaceResize(@Observes UISpaceResizeEvent event)
    {
        if (event == null || !running || event.getComponent() == null
            || event.getSize() == null)
        {
            return;
        }
        String roomId = roomIdForComponent(event.getComponent());
        if (roomId == null)
        {
            return;
        }
        Rectangle bounds = event.getSize();
        if (bounds.width <= 0 || bounds.height <= 0
            || bounds.width > 8_192 || bounds.height > 8_192)
        {
            return;
        }
        ChatWindowConfig existing = savedChatConfig(roomId);
        ChatWindowConfig updated = existing == null
            ? new ChatWindowConfig(
                roomId, ChatWindowConfig.DOCKED, bounds.x, bounds.y, bounds.width, bounds.height)
            : existing.withGeometry(bounds.x, bounds.y, bounds.width, bounds.height);
        updateSavedChatWindow(roomId, updated);
    }

    private String roomIdForComponent(Component component)
    {
        for (Map.Entry<String, ChatWindow> entry : chatWindows.entrySet())
        {
            if (Objects.equals(entry.getValue().component(), component))
            {
                return entry.getKey();
            }
        }
        return null;
    }

    private void closeChatWindow(String roomId)
    {
        if (!SwingUtilities.isEventDispatchThread())
        {
            SwingUtilities.invokeLater(() -> closeChatWindow(roomId));
            return;
        }
        closeChatWindowOnEdt(roomId);
    }

    private void closeChatWindowOnEdt(String roomId)
    {
        if (roomId == null)
        {
            return;
        }
        ChatWindow window = chatWindows.remove(roomId);
        if (window == null)
        {
            return;
        }
        removeSavedChatWindow(roomId);
        MatrixPanel chatPanel = window.component();
        chatPanel.setCloseSelfHandler(null);
        chatPanel.setMapImportHandler(null);
        chatPanel.setLocationProvider(null);
        chatPanel.setLocationActionHandler(null);
        chatPanel.setLiveLocationsHandler(null);
        chatPanel.setController(null);
        MatrixWorkspaceController currentController = controller;
        if (currentController != null)
        {
            currentController.closeRoom(roomId);
        }
        IUISpaceManager uiSpaceManager = delegate.getUISpaceManager();
        if (uiSpaceManager != null)
        {
            try
            {
                uiSpaceManager.removeComponent(chatPanel);
            }
            catch (RuntimeException e)
            {
                LOG.debug("Could not remove Matrix chat dockable: {}", e.toString());
            }
        }
    }

    private void closeAllChatWindows()
    {
        Runnable task = () ->
        {
            for (String roomId : List.copyOf(chatWindows.keySet()))
            {
                closeChatWindowOnEdt(roomId);
            }
        };
        if (SwingUtilities.isEventDispatchThread())
        {
            task.run();
        }
        else
        {
            try
            {
                SwingUtilities.invokeAndWait(task);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            catch (Exception e)
            {
                LOG.debug("Matrix chat window cleanup failed: {}", e.toString());
            }
        }
    }

    private void startServerDiscovery(MatrixPanel target)
    {
        List<String> hosts = TakServerDefaults.configuredHosts(takServerConnectionManager);
        if (hosts.isEmpty())
        {
            return;
        }
        MatrixServerDiscovery.discoverAsync(hosts, mapper, servers ->
            SwingUtilities.invokeLater(() ->
            {
                if (Objects.equals(panel, target))
                {
                    target.setDiscoveredServers(servers);
                }
            }));
    }

    private void registerPid(long pid)
    {
        try
        {
            delegate.registerExternalProcess(Math.toIntExact(pid));
        }
        catch (RuntimeException e)
        {
            LOG.debug("Could not register Matrix sidecar PID with TAKX: {}", e.toString());
        }
    }

    private void showNotification(String message)
    {
        INotificationService service = notificationService;
        if (service == null || message == null || message.isBlank())
        {
            return;
        }
        SwingUtilities.invokeLater(() ->
        {
            try
            {
                service.show(Notification.builder(message)
                    .setType(Notification.Type.Info)
                    .setLogged(true)
                    .build());
            }
            catch (RuntimeException e)
            {
                LOG.debug("Could not show TAKX notification: {}", e.toString());
            }
        });
    }

    @Override
    public void stop()
    {
        synchronized (this)
        {
            if (!running)
            {
                return;
            }
            running = false;
        }
        MatrixMapShareMenu currentMenu = mapShareMenu;
        mapShareMenu = null;
        if (contextMenuManager != null && currentMenu != null)
        {
            try
            {
                contextMenuManager.removeContextMenuListener(currentMenu);
            }
            catch (RuntimeException e)
            {
                LOG.debug("Could not remove Matrix context menu listener: {}", e.toString());
            }
        }
        MapCotImportService currentImport = mapCotImportService;
        mapCotImportService = null;
        if (currentImport != null)
        {
            currentImport.close();
        }
        if (persistChatStateTimer != null)
        {
            persistChatStateTimer.stop();
            persistChatStateTimer = null;
        }
        persistChatWindowState();
        suppressChatStateUpdates = true;
        try
        {
            closeAllChatWindows();
        }
        finally
        {
            suppressChatStateUpdates = false;
        }
        LiveLocationMarkerService currentLive = liveLocationMarkerService;
        liveLocationMarkerService = null;
        if (currentLive != null)
        {
            currentLive.clear();
        }
        MatrixWorkspaceController currentController = controller;
        controller = null;
        if (currentController != null)
        {
            currentController.close();
        }
        teardownUI();
    }

    private void teardownUI()
    {
        Runnable task = () ->
        {
            MatrixPanel current = panel;
            panel = null;
            if (current != null)
            {
                current.setMapImportHandler(null);
                current.setLocationProvider(null);
                current.setLocationActionHandler(null);
                current.setLiveLocationsHandler(null);
            }
            if (current != null && delegate.getUISpaceManager() != null)
            {
                delegate.getUISpaceManager().removeComponent(current);
            }
        };
        if (SwingUtilities.isEventDispatchThread())
        {
            task.run();
        }
        else
        {
            try
            {
                SwingUtilities.invokeAndWait(task);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            catch (Exception e)
            {
                LOG.debug("Matrix UI teardown failed: {}", e.toString());
            }
        }
    }

    @Override
    public void shutdown()
    {
        stop();
    }
}
