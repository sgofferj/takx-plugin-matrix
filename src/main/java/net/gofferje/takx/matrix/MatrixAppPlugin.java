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
import gov.takx.api.mapobject.IMapObjectManager;
import gov.takx.api.ui.contextmenu.IContextMenuManager;
import gov.takx.platform.ui.ComponentDescriptor;
import gov.takx.platform.ui.ComponentDescriptorBuilder;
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
import net.gofferje.takx.matrix.ui.MatrixPanel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
@SuppressWarnings("UnusedDeclaration")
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

    private record ChatWindow(RoomSummary room, JDialog dialog, MatrixPanel panel)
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
            System.currentTimeMillis());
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
                .setIcon(getClass().getClassLoader().getResource("icons/matrix.svg"))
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
        if (room == null || currentController == null || room.roomId() == null)
        {
            return;
        }
        ChatWindow existing = chatWindows.get(room.roomId());
        if (existing != null)
        {
            existing.dialog().toFront();
            existing.dialog().requestFocus();
            return;
        }
        Window owner = panel == null ? null : SwingUtilities.getWindowAncestor(panel);
        JDialog dialog = new JDialog(
            owner, "Matrix — " + (room.name() == null ? room.roomId() : room.name()),
            Dialog.ModalityType.MODELESS);
        MatrixPanel chatPanel = new MatrixPanel(true);
        chatPanel.setController(currentController);
        ChatWindow[] holder = new ChatWindow[1];
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setContentPane(chatPanel);
        dialog.setMinimumSize(new Dimension(340, 320));
        dialog.setSize(560, 640);
        ChatWindow window = new ChatWindow(room, dialog, chatPanel);
        holder[0] = window;
        chatWindows.put(room.roomId(), window);
        chatPanel.setCloseSelfHandler(dialog::dispose);
        dialog.addWindowListener(new WindowAdapter()
        {
            @Override
            public void windowClosed(WindowEvent event)
            {
                ChatWindow closed = holder[0];
                currentController.removeListener(chatPanel);
                currentController.closeRoom(room.roomId());
                if (closed != null)
                {
                    chatWindows.remove(room.roomId(), closed);
                }
            }
        });
        chatPanel.onSettings(currentController.settings());
        chatPanel.onStatus(currentController.currentStatus(), null);
        chatPanel.showRoom(room);
        dialog.setLocationRelativeTo(owner);
        int offset = (chatWindows.size() % 6) * 26;
        dialog.setLocation(dialog.getX() + offset, dialog.getY() + offset);
        dialog.setVisible(true);
    }

    private void closeAllChatWindows()
    {
        Runnable task = () ->
        {
            for (ChatWindow window : List.copyOf(chatWindows.values()))
            {
                window.dialog().dispose();
            }
            chatWindows.clear();
        };
        if (SwingUtilities.isEventDispatchThread())
        {
            task.run();
        }
        else
        {
            SwingUtilities.invokeLater(task);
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
                if (panel == target)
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
        closeAllChatWindows();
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
