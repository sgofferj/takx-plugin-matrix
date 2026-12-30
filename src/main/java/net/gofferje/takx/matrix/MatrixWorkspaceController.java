package net.gofferje.takx.matrix;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.gofferje.takx.matrix.model.AttachmentProgress;
import net.gofferje.takx.matrix.model.LiveLocationShare;
import net.gofferje.takx.matrix.model.LocationFix;
import net.gofferje.takx.matrix.model.MapSharePayload;
import net.gofferje.takx.matrix.model.RecoveryEnableResult;
import net.gofferje.takx.matrix.model.RoomSummary;
import net.gofferje.takx.matrix.model.SecurityStatus;
import net.gofferje.takx.matrix.model.SessionStatus;
import net.gofferje.takx.matrix.model.TimelineSnapshot;
import net.gofferje.takx.matrix.model.TypingUserSummary;
import net.gofferje.takx.matrix.settings.MatrixSettings;
import net.gofferje.takx.matrix.settings.OpenDefenceMode;
import net.gofferje.takx.matrix.sidecar.NativeSidecar;
import net.gofferje.takx.matrix.sidecar.SidecarProcess;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Coordinates the sidecar and exposes asynchronous operations to the Swing workspace. */
@SuppressWarnings({
    "PMD.AvoidCatchingGenericException",
    "PMD.AvoidDuplicateLiterals",
    "PMD.CloseResource",
    "PMD.CognitiveComplexity",
    "PMD.CouplingBetweenObjects",
    "PMD.ExcessivePublicCount",
    "PMD.GodClass",
    "PMD.NullAssignment",
    "PMD.UnusedAssignment"
})
public final class MatrixWorkspaceController implements AutoCloseable
{
    public interface Listener
    {
        void onStatus(SessionStatus status, String error);

        void onRooms(RoomList rooms, String error);

        void onTimeline(TimelineSnapshot timeline, String error);

        void onTyping(String roomId, List<TypingUserSummary> typing);

        void onSecurity(SecurityStatus status);

        void onLocationRule(String roomId, boolean allowed);

        void onLiveLocations(List<LiveLocationShare> shares);

        void onAvatar(String mxcUrl, Path file);

        void onMediaThumbnail(String roomId, String itemId, Path file);

        void onRecoveryKey(String recoveryKey);

        void onRoomClosed();

        void onTextQueued(String roomId);

        void onNotice(String message);

        void onBusy(boolean busy);

        void onSettings(MatrixSettings settings);

        void onOAuthWaiting(boolean waiting);

        void onAttachmentProgress(AttachmentProgress progress);
    }

    public record RoomList(List<RoomSummary> rooms, String connection)
    {
        public RoomList
        {
            rooms = rooms == null ? List.of() : List.copyOf(rooms);
            connection = connection == null ? "offline" : connection;
        }
    }

    private static final int MAX_TEXT_CHARS = 16_000;
    private static final Duration NORMAL_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration AUTH_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration SECURITY_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration AVATAR_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration ATTACHMENT_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration MEDIA_TIMEOUT = Duration.ofSeconds(120);
    private static final String KEY_ROOM_ID = "roomId";
    private static final String KEY_FLOW_ID = "flowId";
    private static final String KEY_PATH = "path";
    private static final String KEY_ITEM_ID = "itemId";

    private final Path dataRoot;
    private final Path settingsFile;
    private final String version;
    private final ObjectMapper mapper;
    private final LongConsumer pidRegistrar;
    private final Consumer<String> notifier;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Set<String> openRoomIds = ConcurrentHashMap.newKeySet();
    private final Set<String> paginationRooms = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService executor;
    private final ExecutorService avatarExecutor;
    private final ExecutorService mediaExecutor;
    private final Map<String, Path> avatarCache = new ConcurrentHashMap<>();
    private final Set<String> avatarAttempts = ConcurrentHashMap.newKeySet();
    private final Map<String, Path> thumbnailCache = new ConcurrentHashMap<>();
    private final Set<String> thumbnailAttempts = ConcurrentHashMap.newKeySet();
    private final Map<String, Boolean> locationOptIns = new ConcurrentHashMap<>();
    private final Map<String, Long> notificationBaseline = new HashMap<>();
    private final Map<String, Long> lastNotificationAt = new HashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong noticeSerial = new AtomicLong();

    private volatile SidecarProcess sidecar;
    private volatile SessionStatus status = SessionStatus.unconfigured();
    private volatile SecurityStatus securityStatus;
    private volatile MatrixSettings currentSettings;
    private volatile List<LiveLocationShare> lastLiveShares = List.of();
    private volatile OAuthCallbackServer oauthServer;
    private volatile String oauthFlowId;
    private volatile String browserLoginKind = "oauth";
    private boolean notificationBaselineReady;
    private boolean reconnectScheduled;

    public MatrixWorkspaceController(
        Path dataRoot,
        String version,
        ObjectMapper mapper,
        LongConsumer pidRegistrar,
        Listener listener)
    {
        this(dataRoot, version, mapper, pidRegistrar, listener, null);
    }

    public MatrixWorkspaceController(
        Path dataRoot,
        String version,
        ObjectMapper mapper,
        LongConsumer pidRegistrar,
        Listener listener,
        Consumer<String> notifier)
    {
        this.dataRoot = dataRoot;
        this.settingsFile = dataRoot.resolve("settings.json");
        this.version = version;
        this.mapper = mapper;
        this.pidRegistrar = pidRegistrar;
        if (listener != null)
        {
            this.listeners.add(listener);
        }
        this.notifier = notifier;
        this.currentSettings = MatrixSettings.load(settingsFile, mapper);
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable ->
        {
            Thread thread = new Thread(runnable, "Matrix-workspace");
            thread.setDaemon(true);
            return thread;
        });
        this.avatarExecutor = Executors.newSingleThreadExecutor(runnable ->
        {
            Thread thread = new Thread(runnable, "Matrix-avatars");
            thread.setDaemon(true);
            return thread;
        });
        this.mediaExecutor = Executors.newSingleThreadExecutor(runnable ->
        {
            Thread thread = new Thread(runnable, "Matrix-media");
            thread.setDaemon(true);
            return thread;
        });
        loadLocationOptIns();
    }

    public void addListener(Listener listener)
    {
        if (listener != null && !listeners.contains(listener))
        {
            listeners.add(listener);
        }
    }

    public void removeListener(Listener listener)
    {
        if (listener != null)
        {
            listeners.remove(listener);
        }
    }

    public SessionStatus currentStatus()
    {
        return status;
    }

    private void loadLocationOptIns()
    {
        Path file = dataRoot.resolve("location-prefs.json");
        if (!Files.isRegularFile(file))
        {
            return;
        }
        try
        {
            Map<String, Boolean> loaded = mapper.readValue(
                file.toFile(), new TypeReference<Map<String, Boolean>>()
                {
                });
            if (loaded != null)
            {
                loaded.forEach((roomId, enabled) ->
                {
                    if (roomId != null && Boolean.TRUE.equals(enabled))
                    {
                        locationOptIns.put(roomId, true);
                    }
                });
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // Invalid preferences are ignored; location sharing still defaults to off.
        }
    }

    private synchronized void saveLocationOptIns()
    {
        try
        {
            Path file = dataRoot.resolve("location-prefs.json");
            Path temporary = Files.createTempFile(dataRoot, ".location-prefs-", ".tmp");
            try
            {
                mapper.writeValue(temporary.toFile(), locationOptIns);
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            finally
            {
                Files.deleteIfExists(temporary);
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // The in-memory opt-in remains valid for this session.
        }
    }

    public boolean locationOptIn(String roomId)
    {
        return roomId != null && Boolean.TRUE.equals(locationOptIns.get(roomId));
    }

    public void setLocationOptIn(String roomId, boolean enabled)
    {
        if (roomId == null)
        {
            return;
        }
        if (enabled)
        {
            locationOptIns.put(roomId, true);
        }
        else
        {
            locationOptIns.remove(roomId);
        }
        executor.execute(this::saveLocationOptIns);
    }

    public void start()
    {
        executor.execute(this::startInternal);
    }

    public MatrixSettings settings()
    {
        return currentSettings == null ? MatrixSettings.DEFAULTS : currentSettings;
    }

    public OpenDefenceMode openDefenceMode()
    {
        return settings().openDefenceMode();
    }

    public boolean odAllowsReceive()
    {
        return openDefenceMode().allowsReceive();
    }

    public boolean odAllowsSend()
    {
        return openDefenceMode().allowsSend();
    }

    public boolean odAllowOtherServers()
    {
        return settings().odAllowOtherServers();
    }

    public void updateSettings(MatrixSettings updated)
    {
        MatrixSettings safe = updated == null ? MatrixSettings.DEFAULTS : updated;
        currentSettings = safe;
        if (closed.get())
        {
            return;
        }
        executor.execute(() ->
        {
            try
            {
                MatrixSettings.save(settingsFile, mapper, safe);
            }
            catch (IOException | RuntimeException e)
            {
                publishNotice("Could not save settings: " + safeMessage(e));
            }
            publishSettings(safe);
            if (!safe.openDefenceMode().allowsReceive() && !lastLiveShares.isEmpty())
            {
                lastLiveShares = List.of();
                publishLiveLocations(List.of());
            }
            else if (safe.openDefenceMode().allowsReceive())
            {
                pollLiveLocations();
            }
            refreshOpenLocationRules();
            if (!safe.notifyNewMessages())
            {
                notificationBaseline.clear();
                lastNotificationAt.clear();
                notificationBaselineReady = false;
            }
            publishNotice("Settings saved");
        });
    }

    public void setOdCompatibility(OpenDefenceMode mode)
    {
        MatrixSettings current = settings();
        updateSettings(new MatrixSettings(
            mode, current.notifyNewMessages(), current.interfaceMode(),
            current.odAllowOtherServers()));
    }

    private void refreshOpenLocationRules()
    {
        if (closed.get() || !status.authenticated())
        {
            return;
        }
        for (String roomId : List.copyOf(openRoomIds))
        {
            try
            {
                JsonNode rule = request(
                    "room.locationRule", locationRuleParams(roomId), NORMAL_TIMEOUT);
                publishLocationRule(roomId, rule.path("allowed").asBoolean(false));
            }
            catch (IOException | RuntimeException ignored)
            {
                // A failed rule check keeps the toggle disabled for that room.
            }
        }
    }

    private ObjectNode locationRuleParams(String roomId)
    {
        ObjectNode params = mapper.createObjectNode();
        params.put(KEY_ROOM_ID, roomId);
        params.put("allowOtherServers", odAllowOtherServers());
        return params;
    }

    private void startInternal()
    {
        try
        {
            publishSettings(settings());
            SessionStatus initial = loadStatus();
            publishStatus(initial);
            if (initial.authenticated())
            {
                publishSecurity(loadSecurity());
                publishRooms(readRooms());
                pollLiveLocations();
            }
        }
        catch (IOException | RuntimeException e)
        {
            publishStatus(SessionStatus.unconfigured());
            publishNotice("Could not start Matrix: " + safeMessage(e));
        }
    }

    public void loginPassword(String server, String username, String password)
    {
        submitUi("Signing in…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put("server", server);
            params.put("username", username);
            params.put("password", password);
            JsonNode result = request("auth.loginPassword", params, AUTH_TIMEOUT);
            SessionStatus newStatus = mapper.treeToValue(result, SessionStatus.class);
            publishStatus(newStatus);
            publishRooms(readRooms());
            publishSecurity(loadSecurity());
            publishNotice("Signed in");
            return null;
        });
    }

    public void loginOAuth(String server)
    {
        loginOAuth(server, null);
    }

    public void loginOAuth(String server, String homeserver)
    {
        if (closed.get())
        {
            return;
        }
        if (server == null || server.isBlank())
        {
            publishNotice("Enter your Matrix server or MAS address");
            return;
        }
        String serverText = server.trim();
        String homeserverText = homeserver == null || homeserver.isBlank() ? null : homeserver.trim();
        executor.execute(() ->
        {
            if (oauthServer != null || oauthFlowId != null)
            {
                publishNotice("A browser sign-in is already in progress");
                return;
            }
            OAuthCallbackServer callbackServer = null;
            String startedFlowId = null;
            String startedKind = "oauth";
            try
            {
                callbackServer = OAuthCallbackServer.start(this::onOAuthCallback);
                ObjectNode params = mapper.createObjectNode();
                params.put("server", serverText);
                params.put("redirectUri", callbackServer.redirectUri());
                if (homeserverText != null)
                {
                    params.put("homeserver", homeserverText);
                }
                JsonNode result;
                try
                {
                    result = request("auth.oauthStart", params, AUTH_TIMEOUT);
                }
                catch (IOException | RuntimeException oauthError)
                {
                    publishNotice("OAuth sign-in is unavailable; trying legacy SSO…");
                    startedKind = "sso";
                    result = request("auth.ssoStart", params, AUTH_TIMEOUT);
                }
                startedFlowId = result.path(KEY_FLOW_ID).asText("");
                String url = result.path("url").asText("");
                if (!startedFlowId.isBlank() && !url.isBlank())
                {
                    oauthServer = callbackServer;
                    oauthFlowId = startedFlowId;
                    browserLoginKind = startedKind;
                    publishOAuthWaiting(true);
                    publishNotice("Complete sign-in in your web browser…");
                    openBrowser(url, startedFlowId);
                    return;
                }
                failOAuthStart(callbackServer, startedFlowId, startedKind,
                    "Matrix server did not start browser sign-in");
            }
            catch (IOException | RuntimeException e)
            {
                failOAuthStart(callbackServer, startedFlowId, startedKind, safeMessage(e));
            }
        });
    }

    private void failOAuthStart(
        OAuthCallbackServer callbackServer,
        String startedFlowId,
        String kind,
        String notice)
    {
        if (callbackServer != null)
        {
            callbackServer.close();
        }
        cleanupOAuthState();
        if (startedFlowId != null && !startedFlowId.isBlank())
        {
            cancelOAuthOnSidecar(startedFlowId, kind);
        }
        publishOAuthWaiting(false);
        publishNotice(notice);
    }

    public void cancelOAuth()
    {
        if (closed.get())
        {
            return;
        }
        executor.execute(() -> cancelOAuthInternal("Sign-in cancelled", true));
    }

    private void openBrowser(String url, String flowId)
    {
        try
        {
            BrowserLauncher.openUrl(url);
        }
        catch (IOException | RuntimeException e)
        {
            if (!closed.get() && flowId.equals(oauthFlowId))
            {
                cancelOAuthInternal("Could not open browser: " + safeMessage(e), true);
            }
        }
    }

    private void onOAuthCallback(String callbackUrl)
    {
        String flowId = oauthFlowId;
        if (flowId == null || callbackUrl == null)
        {
            return;
        }
        if (!closed.get())
        {
            executor.execute(() -> finishOAuth(flowId, callbackUrl));
        }
    }

    private void finishOAuth(String flowId, String callbackUrl)
    {
        if (flowId == null || !flowId.equals(oauthFlowId))
        {
            return;
        }
        String kind = browserLoginKind;
        try
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_FLOW_ID, flowId);
            params.put("callbackUrl", callbackUrl);
            String method = "sso".equals(kind) ? "auth.ssoFinish" : "auth.oauthFinish";
            JsonNode result = request(method, params, AUTH_TIMEOUT);
            SessionStatus newStatus = mapper.treeToValue(result, SessionStatus.class);
            cleanupOAuthState();
            publishOAuthWaiting(false);
            publishSettings(settings());
            publishStatus(newStatus);
            publishRooms(readRooms());
            publishSecurity(loadSecurity());
            publishNotice("Signed in");
        }
        catch (IOException | RuntimeException e)
        {
            cleanupOAuthState();
            publishOAuthWaiting(false);
            publishNotice(safeMessage(e));
        }
    }

    private void cancelOAuthInternal(String notice, boolean informSidecar)
    {
        String flowId = oauthFlowId;
        String kind = browserLoginKind;
        cleanupOAuthState();
        if (informSidecar && flowId != null)
        {
            cancelOAuthOnSidecar(flowId, kind);
        }
        publishOAuthWaiting(false);
        if (notice != null && !notice.isBlank())
        {
            publishNotice(notice);
        }
    }

    private void cancelOAuthOnSidecar(String flowId, String kind)
    {
        try
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_FLOW_ID, flowId);
            String method = "sso".equals(kind) ? "auth.ssoCancel" : "auth.oauthCancel";
            request(method, params, NORMAL_TIMEOUT);
        }
        catch (IOException | RuntimeException ignored)
        {
            // The sidecar also removes pending sign-in data on logout/exit.
        }
    }

    private void cleanupOAuthState()
    {
        OAuthCallbackServer server = oauthServer;
        oauthServer = null;
        oauthFlowId = null;
        browserLoginKind = "oauth";
        if (server != null)
        {
            server.close();
        }
    }

    public void unlock()
    {
        submitUi("Restoring account…", () ->
        {
            JsonNode result = request("session.unlock", mapper.createObjectNode(), AUTH_TIMEOUT);
            SessionStatus newStatus = mapper.treeToValue(result, SessionStatus.class);
            publishStatus(newStatus);
            publishRooms(readRooms());
            publishSecurity(loadSecurity());
            publishNotice("Account restored");
            return null;
        });
    }

    public void logout()
    {
        submitUi("Signing out…", () ->
        {
            request("session.logout", mapper.createObjectNode(), NORMAL_TIMEOUT);
            cleanupOAuthState();
            publishOAuthWaiting(false);
            openRoomIds.clear();
            paginationRooms.clear();
            avatarCache.clear();
            avatarAttempts.clear();
            thumbnailCache.clear();
            thumbnailAttempts.clear();
            locationOptIns.clear();
            saveLocationOptIns();
            notificationBaseline.clear();
            lastNotificationAt.clear();
            notificationBaselineReady = false;
            lastLiveShares = List.of();
            publishRoomClosed();
            publishRooms(new RoomList(List.of(), "offline"));
            publishSecurity(null);
            publishLocationRule(null, false);
            publishLiveLocations(List.of());
            publishStatus(loadStatus());
            publishNotice("Signed out and local Matrix data removed");
            return null;
        });
    }

    public void openRoom(String roomId)
    {
        if (roomId == null || roomId.isBlank())
        {
            return;
        }
        openRoomIds.add(roomId);
        submitUi("Opening room…", () ->
        {
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put(KEY_ROOM_ID, roomId);
                JsonNode result = request("room.open", params, NORMAL_TIMEOUT);
                publishTimeline(mapper.treeToValue(result, TimelineSnapshot.class));
                try
                {
                    request("room.markRead", params, NORMAL_TIMEOUT);
                }
                catch (IOException | RuntimeException ignored)
                {
                    // A read receipt is best-effort; the timeline is already usable.
                }
                boolean locationAllowed = false;
                if (odAllowsSend())
                {
                    try
                    {
                        JsonNode rule = request(
                            "room.locationRule", locationRuleParams(roomId), NORMAL_TIMEOUT);
                        locationAllowed = rule.path("allowed").asBoolean(false);
                    }
                    catch (IOException | RuntimeException ignored)
                    {
                        // Location sharing stays disabled when the room rule cannot be checked.
                    }
                }
                publishLocationRule(roomId, locationAllowed);
                return null;
            }
            catch (IOException | RuntimeException e)
            {
                openRoomIds.remove(roomId);
                throw e;
            }
        });
    }

    public void closeRoom(String roomId)
    {
        if (roomId != null)
        {
            openRoomIds.remove(roomId);
            paginationRooms.remove(roomId);
        }
    }

    public void markRoomRead(String roomId)
    {
        if (closed.get() || roomId == null || roomId.isBlank())
        {
            return;
        }
        executor.execute(() ->
        {
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put(KEY_ROOM_ID, roomId);
                request("room.markRead", params, NORMAL_TIMEOUT);
            }
            catch (IOException | RuntimeException ignored)
            {
                // Read receipts are best-effort and must not disrupt the UI.
            }
        });
    }

    public void setTyping(String roomId, boolean typing)
    {
        if (closed.get() || roomId == null || roomId.isBlank())
        {
            return;
        }
        executor.execute(() ->
        {
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put(KEY_ROOM_ID, roomId);
                params.put("typing", typing);
                request("room.setTyping", params, NORMAL_TIMEOUT);
            }
            catch (IOException | RuntimeException ignored)
            {
                // Typing state is ephemeral and best-effort.
            }
        });
    }

    public void loadOlder()
    {
        if (openRoomIds.isEmpty())
        {
            return;
        }
        loadOlder(openRoomIds.iterator().next());
    }

    public void loadOlder(String roomId)
    {
        if (roomId == null || closed.get() || !openRoomIds.contains(roomId)
            || !paginationRooms.add(roomId))
        {
            return;
        }
        submitUi("Loading older messages…", () ->
        {
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put(KEY_ROOM_ID, roomId);
                params.put("count", 30);
                JsonNode result = request("room.paginate", params, NORMAL_TIMEOUT);
                publishTimeline(mapper.treeToValue(result, TimelineSnapshot.class));
                return null;
            }
            finally
            {
                paginationRooms.remove(roomId);
            }
        });
    }

    public void sendText(String roomId, String text, LocationFix location)
    {
        if (roomId == null || text == null || text.isEmpty())
        {
            return;
        }
        if (text.codePointCount(0, text.length()) > MAX_TEXT_CHARS)

        {
            publishNotice("Message is too long (maximum " + MAX_TEXT_CHARS + " characters)");
            return;
        }
        LocationFix effectiveLocation = odAllowsSend() ? location : null;
        submitUi("Sending…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            params.put("text", text);
            params.put("allowOtherServers", odAllowOtherServers());
            applyLocation(params, effectiveLocation);
            request("room.sendText", params, NORMAL_TIMEOUT);
            publishTextQueued(roomId);
            ObjectNode timelineParams = mapper.createObjectNode();
            timelineParams.put(KEY_ROOM_ID, roomId);
            JsonNode timeline = request("room.timeline", timelineParams, NORMAL_TIMEOUT);
            publishTimeline(mapper.treeToValue(timeline, TimelineSnapshot.class));
            return null;
        });
    }

    private void applyLocation(ObjectNode params, LocationFix location)
    {
        if (location == null || !odAllowsSend())
        {
            return;
        }
        ObjectNode locationNode = mapper.createObjectNode();
        locationNode.put("latitude", location.latitude());
        locationNode.put("longitude", location.longitude());
        locationNode.put("accuracy", location.accuracy());
        params.set("location", locationNode);
    }

    public void joinRoom(String roomIdOrAlias)
    {
        if (roomIdOrAlias == null || roomIdOrAlias.isBlank())
        {
            publishNotice("Enter a room ID or #alias:server");
            return;
        }
        String target = roomIdOrAlias.trim();
        submitUi("Joining room…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put("roomIdOrAlias", target);
            request("room.join", params, AUTH_TIMEOUT);
            publishRooms(readRooms());
            publishNotice("Joined room");
            return null;
        });
    }

    public void inviteToRoom(String roomId, String userId)
    {
        if (roomId == null || roomId.isBlank())
        {
            return;
        }
        if (userId == null || userId.isBlank())
        {
            publishNotice("Enter a Matrix user ID such as @alice:example.org");
            return;
        }
        String target = userId.trim();
        submitUi("Inviting user…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            params.put("userId", target);
            request("room.invite", params, AUTH_TIMEOUT);
            publishNotice("Invitation sent to " + target);
            return null;
        });
    }

    public void acceptInvite(String roomId)
    {
        if (roomId == null || roomId.isBlank())
        {
            return;
        }
        submitUi("Accepting invitation…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            request("room.acceptInvite", params, AUTH_TIMEOUT);
            publishRooms(readRooms());
            publishNotice("Invitation accepted");
            return null;
        });
    }

    public void declineInvite(String roomId)
    {
        if (roomId == null || roomId.isBlank())
        {
            return;
        }
        submitUi("Declining invitation…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            request("room.declineInvite", params, AUTH_TIMEOUT);
            openRoomIds.remove(roomId);
            publishRooms(readRooms());
            publishNotice("Invitation declined");
            return null;
        });
    }

    public void createDirectMessage(String userId)
    {
        if (userId == null || userId.isBlank())
        {
            publishNotice("Enter a Matrix user ID such as @alice:example.org");
            return;
        }
        String target = userId.trim();
        submitUi("Starting direct message…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put("userId", target);
            JsonNode result = request("dm.create", params, AUTH_TIMEOUT);
            boolean created = result.path("created").asBoolean(false);
            publishRooms(readRooms());
            publishNotice(created ? "Direct message created" : "Existing direct message opened");
            return null;
        });
    }

    public void startVerification()
    {
        submitUi("Starting device verification…", () ->
        {
            JsonNode result = request(
                "security.verificationStart", mapper.createObjectNode(), NORMAL_TIMEOUT);
            publishSecurity(mapper.treeToValue(result, SecurityStatus.class));
            return null;
        });
    }

    public void acceptVerification(String flowId)
    {
        submitUi("Accepting verification…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            if (flowId != null)
            {
                params.put(KEY_FLOW_ID, flowId);
            }
            JsonNode result = request("security.verificationAccept", params, NORMAL_TIMEOUT);
            publishSecurity(mapper.treeToValue(result, SecurityStatus.class));
            return null;
        });
    }

    public void confirmVerification(String flowId, boolean approve)
    {
        submitUi(approve ? "Confirming verification…" : "Rejecting verification…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            if (flowId != null)
            {
                params.put(KEY_FLOW_ID, flowId);
            }
            params.put("approve", approve);
            JsonNode result = request("security.verificationConfirm", params, NORMAL_TIMEOUT);
            publishSecurity(mapper.treeToValue(result, SecurityStatus.class));
            return null;
        });
    }

    public void cancelVerification()
    {
        submitUi("Cancelling verification…", () ->
        {
            JsonNode result = request(
                "security.verificationCancel", mapper.createObjectNode(), NORMAL_TIMEOUT);
            publishSecurity(mapper.treeToValue(result, SecurityStatus.class));
            return null;
        });
    }

    public void resetVerification()
    {
        submitUi("", () ->
        {
            JsonNode result = request(
                "security.verificationReset", mapper.createObjectNode(), NORMAL_TIMEOUT);
            publishSecurity(mapper.treeToValue(result, SecurityStatus.class));
            return null;
        });
    }

    public void recoverWithKey(String recoveryKey)
    {
        submitUi("Restoring encryption from recovery key…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put("recoveryKey", recoveryKey);
            JsonNode result = request("security.recover", params, SECURITY_TIMEOUT);
            publishSecurity(mapper.treeToValue(result, SecurityStatus.class));
            reloadOpenRooms();
            publishNotice("Encryption secrets restored");
            return null;
        });
    }

    public void enableRecovery()
    {
        submitUi("Creating encryption recovery backup…", () ->
        {
            JsonNode result = request(
                "security.enableRecovery", mapper.createObjectNode(), SECURITY_TIMEOUT);
            RecoveryEnableResult enabled =
                mapper.treeToValue(result, RecoveryEnableResult.class);
            if (enabled.recoveryKey() != null)
            {
                publishRecoveryKey(enabled.recoveryKey());
            }
            if (enabled.status() != null)
            {
                publishSecurity(enabled.status());
            }
            publishNotice("Encryption recovery enabled");
            return null;
        });
    }

    private void reloadOpenRooms()
    {
        for (String roomId : List.copyOf(openRoomIds))
        {
            reloadRoom(roomId);
        }
    }

    private void reloadRoom(String roomId)
    {
        if (roomId == null)
        {
            return;
        }
        try
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            JsonNode result = request("room.timeline", params, NORMAL_TIMEOUT);
            publishTimeline(mapper.treeToValue(result, TimelineSnapshot.class));
        }
        catch (IOException | RuntimeException ignored)
        {
            // The next periodic refresh will report a persistent failure.
        }
    }

    public void loadAvatar(String mxcUrl)
    {
        if (closed.get() || mxcUrl == null || !mxcUrl.startsWith("mxc://") || mxcUrl.length() > 512)
        {
            return;
        }
        Path cached = avatarCache.get(mxcUrl);
        if (cached != null && Files.isRegularFile(cached))
        {
            publishAvatar(mxcUrl, cached);
            return;
        }
        if (!avatarAttempts.add(mxcUrl))
        {
            return;
        }
        avatarExecutor.execute(() ->
        {
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put("mxcUrl", mxcUrl);
                JsonNode result = request("avatars.fetch", params, AVATAR_TIMEOUT);
                String pathText = result.path(KEY_PATH).asText("");
                if (!pathText.isBlank())
                {
                    Path path = Path.of(pathText);
                    if (Files.isRegularFile(path))
                    {
                        avatarCache.put(mxcUrl, path);
                        publishAvatar(mxcUrl, path);
                    }
                }
            }
            catch (IOException | RuntimeException ignored)
            {
                // Missing or unavailable avatars keep the initials fallback.
            }
        });
    }

    public boolean isAuthenticated()
    {
        return status.authenticated();
    }

    public String currentUserId()
    {
        SessionStatus current = status;
        return current == null ? null : current.userId();
    }

    public void fetchMapItemCot(String roomId, String itemId, BiConsumer<String, String> callback)
    {
        if (roomId == null || itemId == null || callback == null)
        {
            return;
        }
        if (!odAllowsReceive())
        {
            onEdt(() -> callback.accept(null, "OpenDefence Matrix compatibility is disabled"));
            return;
        }
        mediaExecutor.execute(() ->
        {
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put(KEY_ROOM_ID, roomId);
                params.put(KEY_ITEM_ID, itemId);
                JsonNode result = request("room.mapItemCot", params, NORMAL_TIMEOUT);
                String cot = result.path("cot").asText("");
                if (cot.isBlank())
                {
                    onEdt(() -> callback.accept(null, "Map item data is missing"));
                }
                else
                {
                    onEdt(() -> callback.accept(cot, null));
                }
            }
            catch (IOException | RuntimeException e)
            {
                String error = safeMessage(e);
                onEdt(() -> callback.accept(null, error));
            }
        });
    }

    public void shareMapItem(String roomId, MapSharePayload payload)
    {
        if (roomId == null || payload == null)
        {
            return;
        }
        if (!odAllowsSend())
        {
            publishNotice("OpenDefence Matrix compatibility is disabled in Settings");
            return;
        }
        submitUi("Sending map item via Matrix…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            params.put("body", payload.title());
            params.put("latitude", payload.latitude());
            params.put("longitude", payload.longitude());
            params.put("cotXml", payload.cotXml());
            request("room.sendMapItem", params, NORMAL_TIMEOUT);
            publishNotice("Map item sent via Matrix");
            reloadRoom(roomId);
            return null;
        });
    }

    public void sendAttachment(String roomId, Path file, String caption, LocationFix location)
    {
        if (roomId == null || file == null)
        {
            return;
        }
        if (!Files.isRegularFile(file))
        {
            publishNotice("Attachment file is not readable");
            return;
        }
        LocationFix effectiveLocation = odAllowsSend() ? location : null;
        submitUi("Queueing attachment…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            params.put(KEY_PATH, file.toAbsolutePath().toString());
            if (caption != null && !caption.isBlank())
            {
                params.put("caption", caption);
            }
            params.put("allowOtherServers", odAllowOtherServers());
            applyLocation(params, effectiveLocation);
            request("room.sendAttachment", params, ATTACHMENT_TIMEOUT);
            publishTextQueued(roomId);
            publishNotice("Attachment queued");
            return null;
        });
    }

    public void cancelAttachment(String uploadId)
    {
        if (uploadId == null || uploadId.isBlank() || closed.get())
        {
            return;
        }
        executor.execute(() ->
        {
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put("uploadId", uploadId);
                JsonNode result = request("attachment.cancel", params, NORMAL_TIMEOUT);
                if (!result.path("cancelled").asBoolean(false))
                {
                    publishNotice("Attachment could not be cancelled");
                }
            }
            catch (IOException | RuntimeException e)
            {
                publishNotice(safeMessage(e));
            }
        });
    }

    public void toggleReaction(String roomId, String itemId, String key)
    {
        if (roomId == null || itemId == null || key == null || key.isEmpty())
        {
            return;
        }
        if (key.codePointCount(0, key.length()) > 64 || key.chars().anyMatch(Character::isISOControl))
        {
            publishNotice("Reaction is too long or invalid");
            return;
        }
        submitUi("Updating reaction…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            params.put(KEY_ITEM_ID, itemId);
            params.put("key", key);
            request("room.toggleReaction", params, NORMAL_TIMEOUT);
            reloadRoom(roomId);
            return null;
        });
    }

    public void loadMediaThumbnail(String roomId, String itemId)
    {
        if (closed.get() || roomId == null || itemId == null)
        {
            return;
        }
        String key = mediaKey(roomId, itemId);
        Path cached = thumbnailCache.get(key);
        if (cached != null && Files.isRegularFile(cached))
        {
            publishMediaThumbnail(roomId, itemId, cached);
            return;
        }
        if (!thumbnailAttempts.add(key))
        {
            return;
        }
        mediaExecutor.execute(() ->
        {
            Path result = null;
            try
            {
                ObjectNode params = mapper.createObjectNode();
                params.put(KEY_ROOM_ID, roomId);
                params.put(KEY_ITEM_ID, itemId);
                JsonNode response = request("media.thumbnail", params, MEDIA_TIMEOUT);
                String pathText = response.path(KEY_PATH).asText("");
                if (!pathText.isBlank())
                {
                    Path path = Path.of(pathText);
                    if (Files.isRegularFile(path))
                    {
                        result = path;
                        thumbnailCache.put(key, path);
                    }
                }
            }
            catch (IOException | RuntimeException ignored)
            {
                // The timeline shows a missing-preview state and still allows saving.
            }
            publishMediaThumbnail(roomId, itemId, result);
        });
    }

    public void saveAttachment(String roomId, String itemId, Path destination)
    {
        if (roomId == null || itemId == null || destination == null)
        {
            return;
        }
        submitUi("Downloading attachment…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            params.put(KEY_ITEM_ID, itemId);
            JsonNode response = request("media.download", params, MEDIA_TIMEOUT);
            String pathText = response.path(KEY_PATH).asText("");
            if (pathText.isBlank())
            {
                throw new IOException("Downloaded attachment path is missing");
            }
            Path source = Path.of(pathText);
            if (!Files.isRegularFile(source))
            {
                throw new IOException("Downloaded attachment is missing");
            }
            Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
            publishNotice("Attachment saved");
            return null;
        });
    }

    public void openAttachment(String roomId, String itemId, String fileName)
    {
        if (roomId == null || itemId == null)
        {
            return;
        }
        submitUi("Downloading attachment…", () ->
        {
            ObjectNode params = mapper.createObjectNode();
            params.put(KEY_ROOM_ID, roomId);
            params.put(KEY_ITEM_ID, itemId);
            JsonNode response = request("media.download", params, MEDIA_TIMEOUT);
            String pathText = response.path(KEY_PATH).asText("");
            if (pathText.isBlank())
            {
                throw new IOException("Downloaded attachment path is missing");
            }
            Path source = Path.of(pathText);
            if (!Files.isRegularFile(source))
            {
                throw new IOException("Downloaded attachment is missing");
            }
            String safeName = safeOpenFileName(fileName);
            Path directory = Files.createTempDirectory("takx-matrix-open-");
            Path target = directory.resolve(safeName).normalize();
            if (!target.startsWith(directory))
            {
                throw new IOException("Invalid attachment filename");
            }
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            try
            {
                BrowserLauncher.openFile(target);
                publishNotice("Opened attachment");
            }
            catch (IOException | RuntimeException e)
            {
                publishNotice("Could not open attachment: " + safeMessage(e));
            }
            return null;
        });
    }

    private static String safeOpenFileName(String name)
    {
        if (name == null || name.isBlank())
        {
            return "attachment";
        }
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0)
        {
            base = base.substring(slash + 1);
        }
        StringBuilder cleaned = new StringBuilder();
        base.codePoints()
            .filter(codePoint -> !Character.isISOControl(codePoint))
            .limit(120)
            .forEach(cleaned::appendCodePoint);
        String result = cleaned.toString().trim();
        while (result.startsWith("."))
        {
            result = result.substring(1);
        }
        return result.isBlank() ? "attachment" : result;
    }

    private static String mediaKey(String roomId, String itemId)
    {
        return roomId + "\n" + itemId;
    }

    private void submitUi(String busyText, Operation operation)
    {
        if (closed.get())
        {
            return;
        }
        executor.execute(() ->
        {
            publishBusy(true, busyText);
            long busyNoticeSerial = noticeSerial.get();
            try
            {
                operation.run();
                if (noticeSerial.get() == busyNoticeSerial)
                {
                    publishNotice("");
                }
            }
            catch (IOException | RuntimeException e)
            {
                publishNotice(safeMessage(e));
            }
            finally
            {
                publishBusy(false, "");
            }
        });
    }

    @FunctionalInterface
    private interface Operation
    {
        Void run() throws IOException;
    }

    private void onSidecarNotification(JsonNode notification)
    {
        if (closed.get() || notification == null)
        {
            return;
        }
        executor.execute(() -> handleSidecarNotification(notification));
    }

    private void handleSidecarNotification(JsonNode notification)
    {
        if (closed.get())
        {
            return;
        }
        try
        {
            String method = notification.path("method").asText("");
            JsonNode params = notification.path("params");
            switch (method)
            {
                case "event.status" -> handleStatusEvent(params.path("status"));
                case "event.rooms" -> handleRoomsEvent(params);
                case "event.timeline" -> handleTimelineEvent(params.path("timeline"));
                case "event.typing" -> handleTypingEvent(params);
                case "event.security" -> handleSecurityEvent(params.path("security"));
                case "event.liveLocations" -> handleLiveLocationsEvent(params.path("shares"));
                case "event.attachment" -> handleAttachmentEvent(params);
                default ->
                {
                    // Unknown events are ignored for forward compatibility.
                }
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // A malformed or stale event must not stop later streamed updates.
        }
    }

    private void handleStatusEvent(JsonNode node) throws IOException
    {
        if (node == null || !node.isObject())
        {
            return;
        }
        SessionStatus newStatus = mapper.treeToValue(node, SessionStatus.class);
        if (newStatus == null || newStatus.equals(status))
        {
            return;
        }
        publishStatus(newStatus);
        if (!newStatus.authenticated())
        {
            if (!openRoomIds.isEmpty())
            {
                openRoomIds.clear();
                paginationRooms.clear();
                publishRoomClosed();
            }
            publishRooms(new RoomList(List.of(), newStatus.connection()));
            publishSecurity(null);
            if (!lastLiveShares.isEmpty())
            {
                lastLiveShares = List.of();
                publishLiveLocations(List.of());
            }
        }
    }

    private void handleRoomsEvent(JsonNode params) throws IOException
    {
        if (params == null || !params.isObject())
        {
            return;
        }
        List<RoomSummary> rooms = params.path("rooms").isArray()
            ? mapper.convertValue(params.path("rooms"), new TypeReference<List<RoomSummary>>()
            {
            })
            : List.of();
        publishRooms(new RoomList(rooms, params.path("connection").asText("offline")));
    }

    private void handleTimelineEvent(JsonNode node) throws IOException
    {
        if (node == null || !node.isObject())
        {
            return;
        }
        TimelineSnapshot timeline = mapper.treeToValue(node, TimelineSnapshot.class);
        if (timeline == null || timeline.roomId() == null
            || !openRoomIds.contains(timeline.roomId()))
        {
            return;
        }
        publishTimeline(timeline);
    }

    private void handleTypingEvent(JsonNode params)
    {
        if (params == null || !params.isObject())
        {
            return;
        }
        String roomId = params.path(KEY_ROOM_ID).asText("");
        if (roomId.isBlank() || !openRoomIds.contains(roomId))
        {
            return;
        }
        List<TypingUserSummary> typing = params.path("typing").isArray()
            ? mapper.convertValue(
                params.path("typing"), new TypeReference<List<TypingUserSummary>>()
                {
                })
            : List.of();
        List<TypingUserSummary> safe = typing == null ? List.of() : List.copyOf(typing);
        forEachListener(listener -> listener.onTyping(roomId, safe));
    }

    private void handleSecurityEvent(JsonNode node) throws IOException
    {
        SecurityStatus newSecurity = node == null || node.isNull() || node.isMissingNode()
            ? null
            : mapper.treeToValue(node, SecurityStatus.class);
        if (Objects.equals(newSecurity, securityStatus))
        {
            return;
        }
        publishSecurity(newSecurity);
    }

    private void handleLiveLocationsEvent(JsonNode node) throws IOException
    {
        List<LiveLocationShare> shares = node != null && node.isArray()
            ? mapper.convertValue(node, new TypeReference<List<LiveLocationShare>>()
            {
            })
            : List.of();
        shares = shares == null ? List.of() : List.copyOf(shares);
        if (!odAllowsReceive())
        {
            shares = List.of();
        }
        if (shares.equals(lastLiveShares))
        {
            return;
        }
        lastLiveShares = shares;
        publishLiveLocations(shares);
    }

    private void handleAttachmentEvent(JsonNode params) throws IOException
    {
        if (params == null || !params.isObject())
        {
            return;
        }
        AttachmentProgress progress = mapper.treeToValue(params, AttachmentProgress.class);
        if (progress != null)
        {
            publishAttachmentProgress(progress);
        }
    }

    private void onSidecarClosed()
    {
        if (closed.get())
        {
            return;
        }
        executor.execute(() ->
        {
            if (closed.get())
            {
                return;
            }
            publishNotice("Matrix connection lost; reconnecting…");
            closeDeadSidecar();
            scheduleReconnect(2_000L);
        });
    }

    private void scheduleReconnect(long delayMs)
    {
        if (closed.get() || reconnectScheduled)
        {
            return;
        }
        reconnectScheduled = true;
        executor.schedule(() ->
        {
            reconnectScheduled = false;
            reconnectAfterClose();
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private void reconnectAfterClose()
    {
        if (closed.get())
        {
            return;
        }
        try
        {
            SessionStatus current = loadStatus();
            publishStatus(current);
            publishSecurity(current.authenticated() ? loadSecurity() : null);
            if (!current.authenticated())
            {
                return;
            }
            publishRooms(readRooms());
            for (String roomId : List.copyOf(openRoomIds))
            {
                try
                {
                    ObjectNode params = mapper.createObjectNode();
                    params.put(KEY_ROOM_ID, roomId);
                    JsonNode result = request("room.open", params, NORMAL_TIMEOUT);
                    publishTimeline(mapper.treeToValue(result, TimelineSnapshot.class));
                }
                catch (IOException | RuntimeException ignored)
                {
                    // Other open chats can still be restored.
                }
            }
            pollLiveLocations();
        }
        catch (IOException | RuntimeException e)
        {
            publishNotice("Matrix connection problem: " + safeMessage(e));
            closeDeadSidecar();
            scheduleReconnect(5_000L);
        }
    }

    private void pollLiveLocations()
    {
        if (!odAllowsReceive())
        {
            if (!lastLiveShares.isEmpty())
            {
                lastLiveShares = List.of();
                publishLiveLocations(List.of());
            }
            return;
        }
        try
        {
            JsonNode result = request(
                "liveLocations.list", mapper.createObjectNode(), NORMAL_TIMEOUT);
            List<LiveLocationShare> shares = mapper.convertValue(
                result.path("shares"),
                new TypeReference<List<LiveLocationShare>>()
                {
                });
            shares = shares == null ? List.of() : List.copyOf(shares);
            if (!shares.equals(lastLiveShares))
            {
                lastLiveShares = shares;
                publishLiveLocations(shares);
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // Live locations are best-effort; keep the map in its last consistent state.
        }
    }

    private SessionStatus loadStatus() throws IOException
    {
        return mapper.treeToValue(
            request("session.status", mapper.createObjectNode(), NORMAL_TIMEOUT),
            SessionStatus.class);
    }

    private SecurityStatus loadSecurity() throws IOException
    {
        JsonNode result = request("security.status", mapper.createObjectNode(), NORMAL_TIMEOUT);
        return mapper.treeToValue(result, SecurityStatus.class);
    }

    private RoomList readRooms() throws IOException
    {
        JsonNode result = request("rooms.list", mapper.createObjectNode(), NORMAL_TIMEOUT);
        List<RoomSummary> rooms = mapper.convertValue(
            result.path("rooms"),
            new TypeReference<List<RoomSummary>>()
            {
            });
        return new RoomList(rooms, result.path("connection").asText("offline"));
    }

    private JsonNode request(String method, JsonNode params, Duration timeout)
        throws IOException
    {
        ensureSidecar();
        try
        {
            return sidecar.request(method, params, timeout);
        }
        catch (IOException e)
        {
            if (sidecar == null || !sidecar.isAlive())
            {
                closeDeadSidecar();
            }
            throw e;
        }
    }

    private synchronized void ensureSidecar() throws IOException
    {
        SidecarProcess current = sidecar;
        if (current != null && current.isAlive())
        {
            return;
        }
        closeDeadSidecar();
        Path executable = NativeSidecar.install(dataRoot, version);
        SidecarProcess started = SidecarProcess.start(executable, dataRoot, mapper);
        started.setNotificationHandler(this::onSidecarNotification);
        started.setCloseHandler(this::onSidecarClosed);
        sidecar = started;
        try
        {
            pidRegistrar.accept(started.pid());
        }
        catch (RuntimeException ignored)
        {
            // PID registration is a convenience for TAKX shutdown handling.
        }
    }

    private synchronized void closeDeadSidecar()
    {
        SidecarProcess current = sidecar;
        sidecar = null;
        if (current != null)
        {
            try
            {
                current.close();
            }
            catch (IOException ignored)
            {
                // The process is already being discarded.
            }
        }
    }

    private static String safeMessage(Exception error)
    {
        String message = error.getMessage();
        if (message == null || message.isBlank())
        {
            return error.getClass().getSimpleName();
        }
        return message.length() > 300 ? message.substring(0, 300) : message;
    }

    private void forEachListener(java.util.function.Consumer<Listener> action)
    {
        onEdt(() ->
        {
            for (Listener target : listeners)
            {
                try
                {
                    action.accept(target);
                }
                catch (RuntimeException ignored)
                {
                    // One panel failing to render must not block other listeners.
                }
            }
        });
    }

    private void publishStatus(SessionStatus newStatus)
    {
        status = newStatus;
        forEachListener(listener -> listener.onStatus(newStatus, null));
    }

    private void publishRooms(RoomList rooms)
    {
        detectNewMessages(rooms == null ? List.of() : rooms.rooms());
        forEachListener(listener -> listener.onRooms(rooms, null));
    }

    private void detectNewMessages(List<RoomSummary> rooms)
    {
        if (!settings().notifyNewMessages())
        {
            notificationBaseline.clear();
            lastNotificationAt.clear();
            notificationBaselineReady = false;
            return;
        }
        if (rooms.isEmpty())
        {
            notificationBaseline.clear();
            lastNotificationAt.clear();
            notificationBaselineReady = false;
            return;
        }
        if (!notificationBaselineReady)
        {
            for (RoomSummary room : rooms)
            {
                if (room != null && "joined".equals(room.membership())
                    && room.latestTimestampMs() != null && room.roomId() != null)
                {
                    notificationBaseline.put(room.roomId(), room.latestTimestampMs());
                }
            }
            notificationBaselineReady = true;
            return;
        }
        long now = System.currentTimeMillis();
        for (RoomSummary room : rooms)
        {
            if (room == null || room.roomId() == null || room.latestTimestampMs() == null
                || !"joined".equals(room.membership()))
            {
                continue;
            }
            Long previous = notificationBaseline.put(room.roomId(), room.latestTimestampMs());
            if (previous == null || room.latestTimestampMs() <= previous
                || openRoomIds.contains(room.roomId()))
            {
                continue;
            }
            Long last = lastNotificationAt.get(room.roomId());
            if (last != null && now - last < 15_000L)
            {
                continue;
            }
            lastNotificationAt.put(room.roomId(), now);
            if (notifier != null)
            {
                String name = room.name() == null || room.name().isBlank()
                    ? room.roomId() : room.name();
                try
                {
                    notifier.accept("New Matrix message in " + name);
                }
                catch (RuntimeException ignored)
                {
                    // Notifications are best-effort and must never break sync.
                }
            }
        }
    }

    private void publishSettings(MatrixSettings current)
    {
        MatrixSettings value = current == null ? MatrixSettings.DEFAULTS : current;
        forEachListener(listener -> listener.onSettings(value));
    }

    private void publishOAuthWaiting(boolean waiting)
    {
        forEachListener(listener -> listener.onOAuthWaiting(waiting));
    }

    private void publishAttachmentProgress(AttachmentProgress progress)
    {
        forEachListener(listener -> listener.onAttachmentProgress(progress));
    }

    private void publishTimeline(TimelineSnapshot timeline)
    {
        forEachListener(listener -> listener.onTimeline(timeline, null));
    }

    private void publishSecurity(SecurityStatus newSecurity)
    {
        securityStatus = newSecurity;
        forEachListener(listener -> listener.onSecurity(newSecurity));
    }

    private void publishAvatar(String mxcUrl, Path file)
    {
        forEachListener(listener -> listener.onAvatar(mxcUrl, file));
    }

    private void publishLocationRule(String roomId, boolean allowed)
    {
        forEachListener(listener -> listener.onLocationRule(roomId, allowed));
    }

    private void publishLiveLocations(List<LiveLocationShare> shares)
    {
        forEachListener(listener -> listener.onLiveLocations(shares));
    }

    private void publishMediaThumbnail(String roomId, String itemId, Path file)
    {
        onEdt(() -> {
            for (Listener listener : listeners)
            {
                try
                {
                    listener.onMediaThumbnail(roomId, itemId, file);
                }
                catch (RuntimeException ignored)
                {
                    // Keep notifying remaining panels.
                }
            }
        });
    }

    private void publishRecoveryKey(String recoveryKey)
    {
        forEachListener(listener -> listener.onRecoveryKey(recoveryKey));
    }

    private void publishRoomClosed()
    {
        forEachListener(Listener::onRoomClosed);
    }

    private void publishTextQueued(String roomId)
    {
        forEachListener(listener -> listener.onTextQueued(roomId));
    }

    private void publishNotice(String message)
    {
        noticeSerial.incrementAndGet();
        forEachListener(listener -> listener.onNotice(message));
    }

    private void publishBusy(boolean busy, String message)
    {
        forEachListener(listener -> listener.onBusy(busy));
        if (busy && message != null && !message.isBlank())
        {
            publishNotice(message);
        }
    }

    private static void onEdt(Runnable action)
    {
        if (SwingUtilities.isEventDispatchThread())
        {
            action.run();
        }
        else
        {
            SwingUtilities.invokeLater(action);
        }
    }

    @Override
    public void close()
    {
        if (!closed.compareAndSet(false, true))
        {
            return;
        }
        cleanupOAuthState();
        executor.shutdownNow();
        avatarExecutor.shutdownNow();
        mediaExecutor.shutdownNow();
        closeDeadSidecar();
    }
}
