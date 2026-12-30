package net.gofferje.takx.matrix.ui;

import net.gofferje.takx.matrix.BrowserLauncher;
import net.gofferje.takx.matrix.MatrixWorkspaceController;
import net.gofferje.takx.matrix.model.AttachmentProgress;
import net.gofferje.takx.matrix.model.DiscoveredServer;
import net.gofferje.takx.matrix.model.LiveLocationShare;
import net.gofferje.takx.matrix.model.LocationFix;
import net.gofferje.takx.matrix.model.MapSharePayload;
import net.gofferje.takx.matrix.model.ReactionSummary;
import net.gofferje.takx.matrix.model.ReceiptSummary;
import net.gofferje.takx.matrix.model.RoomSummary;
import net.gofferje.takx.matrix.model.SecurityStatus;
import net.gofferje.takx.matrix.model.SessionStatus;
import net.gofferje.takx.matrix.model.TimelineEntry;
import net.gofferje.takx.matrix.model.TimelineSnapshot;
import net.gofferje.takx.matrix.model.TypingUserSummary;
import net.gofferje.takx.matrix.settings.InterfaceMode;
import net.gofferje.takx.matrix.settings.MatrixSettings;
import net.gofferje.takx.matrix.settings.OpenDefenceMode;

import javax.imageio.ImageIO;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JPasswordField;
import javax.swing.JProgressBar;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Matrix-style workspace: sign-in, rooms, bubbles/composer and encryption verification. */
@SuppressWarnings({
    "PMD.AvoidCatchingGenericException",
    "PMD.AvoidDuplicateLiterals",
    "PMD.AvoidInstantiatingObjectsInLoops",
    "PMD.CognitiveComplexity",
    "PMD.CouplingBetweenObjects",
    "PMD.GodClass",
    "PMD.NonSerializableClass",
    "PMD.NullAssignment",
    "PMD.UnusedAssignment"
})
public final class MatrixPanel extends JPanel implements MatrixWorkspaceController.Listener
{
    private static final String CARD_STARTUP = "startup";
    private static final String CARD_LOGIN = "login";
    private static final String CARD_LOCKED = "locked";
    private static final String CARD_WORKSPACE = "workspace";
    private static final String MAIN_EMPTY = "empty";
    private static final String MAIN_ROOM = "room";
    private static final DateTimeFormatter TIME_FORMAT =
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DAY_FORMAT =
        DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_DATE =
        DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH).withZone(ZoneId.systemDefault());
    private static final int BUBBLE_WIDTH = 360;
    private static final int NOTICE_TIMEOUT_MS = 5_000;
    private static final int SCROLL_PAGINATION_THRESHOLD = 32;
    private static final int MAX_REACTION_LABEL_CHARS = 16;
    private static final int MAX_RECEIPT_NAME_CHARS = 24;
    private static final int MAX_TOOLTIP_RECEIPTS = 12;
    private static final int SINGLE_RECEIPT = 1;
    private static final int TYPING_IDLE_MS = 3_000;
    private static final int TYPING_REFRESH_MS = 1_000;
    private static final int TYPING_EXPIRY_MS = 8_000;
    private static final int TYPING_DISPLAY_LIMIT = 2;
    private static final int MAX_UPLOAD_NAME_CHARS = 28;
    private static final int BYTES_PER_KIB = 1024;
    private static final long BYTES_PER_MIB = 1024L * 1024;
    private static final long BYTES_PER_GIB = BYTES_PER_MIB * 1024;
    private static final double MIN_ACCURACY_DISPLAY = 0.0;
    private static final String LOCATION_OFF = "Location: Off";
    private static final String LOCATION_ON = "Location: On";
    private static final String LOCATION_NA = "Location: N/A";
    private static final String MEMBERSHIP_JOINED = "joined";
    private static final String MEMBERSHIP_INVITED = "invited";
    private static final String META_SEPARATOR = "  \u00b7  ";
    private static final String KIND_IMAGE = "image";

    private final UiPalette palette = UiPalette.current();
    private final Timer noticeTimer;
    private final Timer typingIdleTimer;
    private final Timer typingExpiryTimer;
    private final CardLayout cards = new CardLayout();
    private final CardLayout mainCards = new CardLayout();

    private final JPanel startupCard = new JPanel(new BorderLayout());
    private final JPanel loginCard = new JPanel(new BorderLayout());
    private final JPanel lockedCard = new JPanel(new GridBagLayout());
    private final JPanel workspaceCard = new JPanel(new BorderLayout());

    private final JTextField passwordServer = new JTextField(18);
    private final JTextField passwordUsername = new JTextField(18);
    private final JPasswordField passwordField = new JPasswordField(18);
    private final JButton passwordSignIn = new JButton("Sign in");

    private final JTextField oauthServer = new JTextField(18);
    private final JButton oauthSignIn = new JButton("Sign in with browser");
    private final JButton oauthCancel = new JButton("Cancel sign-in");
    private final JComboBox<DiscoveredServer> serverCombo = new JComboBox<>();
    private final JButton refreshServersButton = new JButton("Refresh");

    private final JLabel lockedAccount = new JLabel(" ");
    private final JButton retryUnlockButton = new JButton("Try again");
    private final JButton lockedLogout = new JButton("Remove local account data");

    private final JLabel accountLabel = new JLabel("Signed out");
    private final JPanel accountAvatarHolder = new JPanel(new BorderLayout());
    private final Map<String, Image> avatarImages = new HashMap<>();
    private final Map<String, Image> mediaImages = new HashMap<>();
    private final Set<String> mediaFailures = new HashSet<>();
    private final JLabel connectionLabel = new JLabel("offline");
    private final JTextField roomSearch = new JTextField();
    private final DefaultListModel<RoomSummary> roomModel = new DefaultListModel<>();
    private final JList<RoomSummary> roomList = new JList<>(roomModel);
    private final List<RoomSummary> allRooms = new ArrayList<>();

    private final JPanel mainPanel = new JPanel(mainCards);
    private JPanel sidebarPanel;
    private final JPanel roomAvatarHolder = new JPanel(new BorderLayout());
    private final JLabel roomTitle = new JLabel(" ");
    private final JLabel roomSubtitleLabel = new JLabel(" ");
    private final JLabel typingLabel = new JLabel(" ");
    private final JButton inviteButton = new JButton("Invite…");
    private final JPanel timelinePanel = new JPanel();
    private final JScrollPane timelineScroll = new JScrollPane(timelinePanel);
    private final JTextArea composer = new JTextArea(2, 16);
    private final JButton attachButton = new JButton("Attach");
    private final JToggleButton locationButton = new JToggleButton(LOCATION_OFF);
    private final JButton sendButton = new JButton("Send");
    private final JPanel uploadPanel = new JPanel(new BorderLayout(6, 0));
    private final JLabel uploadLabel = new JLabel(" ");
    private final JProgressBar uploadProgress = new JProgressBar(0, 100);
    private final JButton cancelUploadButton = new JButton("Cancel");
    private final JButton securityButton = new JButton("Security");
    private final JButton settingsButton = new JButton("Settings");
    private final JButton logoutButton = new JButton("Sign out");
    private final JButton joinRoomButton = new JButton("Join…");
    private final JButton newDmButton = new JButton("New DM…");
    private final JButton acceptInviteButton = new JButton("Accept");
    private final JButton declineInviteButton = new JButton("Decline");

    private final JLabel loginNotice = new JLabel(" ");
    private final JLabel lockedNotice = new JLabel(" ");
    private final JLabel workspaceNotice = new JLabel(" ");
    private final boolean chatOnly;
    private JLabel emptyTitleLabel;
    private JLabel emptySubtitleLabel;

    private MatrixWorkspaceController controller;
    private Consumer<RoomSummary> openChatWindowHandler;
    private Runnable closeChatWindowsHandler;
    private Runnable closeSelfHandler;
    private BiConsumer<String, TimelineEntry> mapImportHandler;
    private Consumer<List<LiveLocationShare>> liveLocationsHandler;
    private Consumer<LocationFix> locationActionHandler;
    private Supplier<LocationFix> locationProvider;
    private SecurityDialog securityDialog;
    private SecurityStatus securityStatus;
    private String currentUserId;
    private RoomListSnapshot lastRoomList;
    private TimelineSnapshot lastTimeline;
    private String selectedRoomId;
    private RoomSummary selectedRoom;
    private boolean updatingRoomList;
    private boolean busy;
    private boolean oauthWaiting;
    private boolean composerEnabled;
    private boolean reachedStart;
    private boolean loadingOlder;
    private boolean selectedRoomLocationAllowed;
    private TimelineSnapshot renderedTimeline;
    private List<String> pendingSavedChatRoomIds = List.of();
    private MatrixSettings settings = MatrixSettings.DEFAULTS;
    private DiscoveredServer selectedDiscoveredServer;
    private Runnable serverDiscoveryAction;
    private boolean updatingServerSelection;
    private boolean discoveryInitialized;
    private String currentCard = CARD_STARTUP;
    private String activeUploadId;
    private boolean typingSent;
    private String typingRoomId;
    private long typingSentAtMs;

    private record RoomListSnapshot(List<RoomSummary> rooms, String connection)
    {
    }

    public MatrixPanel()
    {
        this(false);
    }

    public MatrixPanel(boolean chatOnly)
    {
        super();
        this.chatOnly = chatOnly;
        setLayout(cards);
        setBackground(palette.window);
        setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
        noticeTimer = new Timer(NOTICE_TIMEOUT_MS, event -> clearNotice());
        noticeTimer.setRepeats(false);
        typingIdleTimer = new Timer(TYPING_IDLE_MS, event -> stopTyping());
        typingIdleTimer.setRepeats(false);
        typingExpiryTimer = new Timer(TYPING_EXPIRY_MS, event -> clearTypingIndicator());
        typingExpiryTimer.setRepeats(false);
        startupCard.setBackground(palette.window);
        buildLoginCard();
        buildLockedCard();
        buildWorkspaceCard();
        add(startupCard, CARD_STARTUP);
        add(loginCard, CARD_LOGIN);
        add(lockedCard, CARD_LOCKED);
        add(workspaceCard, CARD_WORKSPACE);
        showCard(CARD_STARTUP);
        setPreferredSize(new Dimension(chatOnly ? 520 : 760, 560));
        setMinimumSize(new Dimension(chatOnly ? 280 : 300, 260));
        updateLocationVisibility();
        updateEmptyStateText();
        refreshComposerState();
    }

    public void setOpenChatWindowHandler(Consumer<RoomSummary> handler)
    {
        openChatWindowHandler = handler;
    }

    public void setCloseChatWindowsHandler(Runnable handler)
    {
        closeChatWindowsHandler = handler;
    }

    public void setCloseSelfHandler(Runnable handler)
    {
        closeSelfHandler = handler;
    }

    @Override
    public Dimension getMinimumSize()
    {
        return new Dimension(300, 260);
    }

    String currentCardName()
    {
        return currentCard;
    }

    boolean mainPaneAttached()
    {
        return Objects.equals(mainPanel.getParent(), workspaceCard);
    }

    public void setController(MatrixWorkspaceController controller)
    {
        stopTyping();
        if (this.controller != null)
        {
            this.controller.removeListener(this);
        }
        this.controller = controller;
        if (controller != null)
        {
            controller.addListener(this);
            settings = controller.settings();
            updateLocationVisibility();
            updateEmptyStateText();
            applyWorkspaceLayout();
        }
    }

    public void setServerDefaults(String connectServer, String oauthServerDefault)
    {
        if (connectServer != null && !connectServer.isBlank())
        {
            passwordServer.setText(connectServer);
        }
        if (oauthServerDefault != null && !oauthServerDefault.isBlank())
        {
            oauthServer.setText(oauthServerDefault);
        }
        discoveryInitialized = false;
    }

    public void setServerDiscoveryAction(Runnable action)
    {
        serverDiscoveryAction = action;
    }

    public void setSavedChatRoomIds(List<String> roomIds)
    {
        pendingSavedChatRoomIds = roomIds == null ? List.of() : List.copyOf(roomIds);
    }

    public void refreshDiscoveredServers()
    {
        if (serverDiscoveryAction != null)
        {
            serverDiscoveryAction.run();
        }
    }

    public void setDiscoveredServers(List<DiscoveredServer> servers)
    {
        List<DiscoveredServer> safe = servers == null ? List.of() : List.copyOf(servers);
        updatingServerSelection = true;
        try
        {
            serverCombo.setModel(new DefaultComboBoxModel<>(safe.toArray(new DiscoveredServer[0])));
            if (safe.isEmpty())
            {
                selectedDiscoveredServer = null;
                return;
            }
            DiscoveredServer target = null;
            if (!discoveryInitialized)
            {
                target = safe.get(0);
                discoveryInitialized = true;
            }
            else if (selectedDiscoveredServer != null)
            {
                for (DiscoveredServer server : safe)
                {
                    if (Objects.equals(server.takHost(), selectedDiscoveredServer.takHost())
                        && Objects.equals(server.homeserverUrl(), selectedDiscoveredServer.homeserverUrl()))
                    {
                        target = server;
                        break;
                    }
                }
            }
            if (target != null)
            {
                serverCombo.setSelectedItem(target);
                applyDiscoveredServer(target);
            }
        }
        finally
        {
            updatingServerSelection = false;
        }
    }

    private void applyDiscoveredServer(DiscoveredServer server)
    {
        if (server == null)
        {
            return;
        }
        selectedDiscoveredServer = server;
        passwordServer.setText(server.passwordDefault());
        oauthServer.setText(server.oauthDefault());
    }

    private String oauthHomeserverHint()
    {
        DiscoveredServer server = selectedDiscoveredServer;
        if (server == null || server.homeserverUrl() == null)
        {
            return null;
        }
        String text = oauthServer.getText() == null ? "" : oauthServer.getText().trim();
        if (text.isEmpty())
        {
            return null;
        }
        if (sameUrl(text, server.oauthIssuer())
            || sameUrl(text, server.homeserverUrl())
            || sameUrl(text, server.oauthDefault())
            || text.equals(server.domain())
            || text.equals(server.homeserverHost())
            || text.equals("mas." + server.domain()))
        {
            return server.homeserverUrl();
        }
        return null;
    }

    private static boolean sameUrl(String left, String right)
    {
        if (left == null || right == null)
        {
            return false;
        }
        String a = left.trim();
        String b = right.trim();
        while (a.endsWith("/"))
        {
            a = a.substring(0, a.length() - 1);
        }
        while (b.endsWith("/"))
        {
            b = b.substring(0, b.length() - 1);
        }
        return a.equalsIgnoreCase(b);
    }

    String connectServerText()
    {
        return passwordServer.getText();
    }

    String oauthServerText()
    {
        return oauthServer.getText();
    }

    boolean locationToggleVisible()
    {
        return locationButton.isVisible();
    }

    public void setMapImportHandler(BiConsumer<String, TimelineEntry> handler)
    {
        this.mapImportHandler = handler;
    }

    public void setLiveLocationsHandler(Consumer<List<LiveLocationShare>> handler)
    {
        this.liveLocationsHandler = handler;
    }

    public void setLocationActionHandler(Consumer<LocationFix> handler)
    {
        this.locationActionHandler = handler;
    }

    public void setLocationProvider(Supplier<LocationFix> provider)
    {
        this.locationProvider = provider;
    }

    private void buildLoginCard()
    {
        loginCard.setBackground(palette.window);
        JPanel center = new JPanel(new GridBagLayout());
        center.setBackground(palette.window);
        RoundedPanel card = new RoundedPanel(palette.surface, 18);
        card.setLayout(new BorderLayout(0, 14));
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(palette.border),
            BorderFactory.createEmptyBorder(24, 24, 20, 24)));
        card.setPreferredSize(new Dimension(400, 510));

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Matrix");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 28f));
        title.setForeground(palette.text);
        JLabel subtitle = new JLabel("Sign in to your encrypted Matrix account");
        subtitle.setForeground(palette.muted);
        top.add(title);
        top.add(Box.createVerticalStrut(4));
        top.add(subtitle);
        top.add(Box.createVerticalStrut(10));
        JLabel serversLabel = new JLabel("TAK servers");
        serversLabel.setForeground(palette.muted);
        serversLabel.setFont(serversLabel.getFont().deriveFont(11f));
        serversLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        top.add(serversLabel);
        top.add(Box.createVerticalStrut(3));
        serverCombo.setBackground(palette.surface);
        serverCombo.setForeground(palette.text);
        serverCombo.setPrototypeDisplayValue(new DiscoveredServer(
            "", "example.org", "https://matrix.example.org/", "https://mas.example.org/"));
        serverCombo.setToolTipText(
            "Matrix homeserver and MAS discovered from the configured TAK servers");
        serverCombo.addActionListener(event ->
        {
            if (!updatingServerSelection)
            {
                Object selected = serverCombo.getSelectedItem();
                if (selected instanceof DiscoveredServer server)
                {
                    applyDiscoveredServer(server);
                }
            }
        });
        UiPalette.styleSecondaryButton(refreshServersButton, palette);
        refreshServersButton.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        refreshServersButton.setToolTipText("Probe configured TAK servers again");
        refreshServersButton.addActionListener(event -> refreshDiscoveredServers());
        JPanel serverRow = new JPanel(new BorderLayout(6, 0));
        serverRow.setOpaque(false);
        serverRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        serverRow.add(serverCombo, BorderLayout.CENTER);
        serverRow.add(refreshServersButton, BorderLayout.EAST);
        serverRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        top.add(serverRow);
        card.add(top, BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setBackground(palette.surface);
        tabs.setForeground(palette.text);
        tabs.addTab("Password", scrollForm(buildPasswordForm()));
        tabs.addTab("OAuth", scrollForm(buildOAuthForm()));
        card.add(tabs, BorderLayout.CENTER);

        JLabel note = new JLabel(
            "<html>Your Matrix password is used only to sign in and is never stored. " +
            "The device token is encrypted with a key held by the operating system credential store.</html>");
        note.setForeground(palette.muted);
        loginNotice.setForeground(palette.danger);
        JPanel footer = new JPanel(new BorderLayout(0, 8));
        footer.setOpaque(false);
        footer.add(note, BorderLayout.CENTER);
        footer.add(loginNotice, BorderLayout.SOUTH);
        card.add(footer, BorderLayout.SOUTH);

        center.add(card);
        loginCard.add(center, BorderLayout.CENTER);
    }

    private JPanel buildPasswordForm()
    {
        JPanel form = formPanel();
        int row = 0;
        addRow(form, row++, "Server or homeserver", passwordServer);
        passwordServer.setToolTipText(
            "Matrix server name (for example example.org) or full HTTPS homeserver URL");
        addRow(form, row++, "Username or Matrix ID", passwordUsername);
        addRow(form, row++, "Password", passwordField);
        passwordSignIn.addActionListener(event -> submitPasswordLogin());
        UiPalette.stylePrimaryButton(passwordSignIn, palette);
        form.add(fullWidth(passwordSignIn), formRow(row));
        return form;
    }

    private JPanel buildOAuthForm()
    {
        JPanel form = formPanel();
        int row = 0;
        addRow(form, row++, "Server or MAS address", oauthServer);
        oauthServer.setToolTipText(
            "Matrix server name, homeserver URL, or MAS issuer URL");
        JLabel hint = new JLabel(
            "<html><body style='width: 220px'>Opens your Matrix authentication provider in the "
                + "system web browser, falling back to legacy Matrix SSO when native OAuth is "
                + "unavailable. No password is entered in TAKX.</body></html>");
        hint.setForeground(palette.muted);
        hint.setFont(hint.getFont().deriveFont(11f));
        GridBagConstraints hintConstraints = new GridBagConstraints();
        hintConstraints.gridx = 0;
        hintConstraints.gridy = row++;
        hintConstraints.gridwidth = 2;
        hintConstraints.weightx = 1.0;
        hintConstraints.fill = GridBagConstraints.HORIZONTAL;
        hintConstraints.insets = new Insets(6, 2, 4, 2);
        form.add(hint, hintConstraints);
        oauthSignIn.addActionListener(event -> submitOAuthLogin());
        oauthCancel.addActionListener(event ->
        {
            if (controller != null)
            {
                controller.cancelOAuth();
            }
        });
        UiPalette.stylePrimaryButton(oauthSignIn, palette);
        UiPalette.styleSecondaryButton(oauthCancel, palette);
        oauthCancel.setVisible(false);
        JPanel buttonRow = new JPanel(new BorderLayout(6, 0));
        buttonRow.setOpaque(false);
        buttonRow.add(oauthSignIn, BorderLayout.CENTER);
        buttonRow.add(oauthCancel, BorderLayout.EAST);
        form.add(buttonRow, formRow(row));
        return form;
    }

    private void buildLockedCard()
    {
        lockedCard.setBackground(palette.window);
        JPanel message = new JPanel();
        message.setOpaque(false);
        message.setLayout(new BoxLayout(message, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Saved Matrix session");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 22f));
        title.setForeground(palette.text);
        title.setAlignmentX(CENTER_ALIGNMENT);
        lockedAccount.setForeground(palette.muted);
        lockedAccount.setAlignmentX(CENTER_ALIGNMENT);
        JLabel explanation = new JLabel(
            "The saved device session could not be restored automatically. " +
            "Check that the OS credential store is available, then try again.");
        explanation.setForeground(palette.muted);
        explanation.setAlignmentX(CENTER_ALIGNMENT);
        message.add(title);
        message.add(Box.createVerticalStrut(8));
        message.add(lockedAccount);
        message.add(Box.createVerticalStrut(12));
        message.add(explanation);
        message.add(Box.createVerticalStrut(18));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        buttons.setOpaque(false);
        UiPalette.stylePrimaryButton(retryUnlockButton, palette);
        UiPalette.styleSecondaryButton(lockedLogout, palette);
        buttons.add(retryUnlockButton);
        buttons.add(lockedLogout);
        buttons.setAlignmentX(CENTER_ALIGNMENT);
        message.add(buttons);
        message.add(Box.createVerticalStrut(14));
        lockedNotice.setForeground(palette.danger);
        lockedNotice.setAlignmentX(CENTER_ALIGNMENT);
        message.add(lockedNotice);

        retryUnlockButton.addActionListener(event ->
        {
            if (controller != null)
            {
                controller.unlock();
            }
        });
        lockedLogout.addActionListener(event -> confirmLogout());
        lockedCard.add(message);
    }

    private void buildWorkspaceCard()
    {
        workspaceCard.setBackground(palette.window);
        if (!chatOnly)
        {
            sidebarPanel = buildSidebar();
        }
        buildMainArea();
        workspaceNotice.setForeground(palette.muted);
        workspaceNotice.setBorder(BorderFactory.createEmptyBorder(4, 14, 6, 14));
        applyWorkspaceLayout();
    }

    private void applyWorkspaceLayout()
    {
        boolean listOnly = !chatOnly && isTakxMode();
        workspaceCard.removeAll();
        if (!chatOnly && sidebarPanel != null)
        {
            workspaceCard.add(sidebarPanel, listOnly ? BorderLayout.CENTER : BorderLayout.WEST);
        }
        if (!listOnly)
        {
            workspaceCard.add(mainPanel, BorderLayout.CENTER);
        }
        workspaceCard.add(workspaceNotice, BorderLayout.SOUTH);
        workspaceCard.revalidate();
        workspaceCard.repaint();
    }

    private JPanel buildSidebar()
    {
        JPanel sidebar = new JPanel(new BorderLayout(0, 8));
        sidebar.setBackground(palette.sidebar);
        sidebar.setPreferredSize(new Dimension(260, 100));
        sidebar.setMinimumSize(new Dimension(180, 100));
        sidebar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 0, 1, palette.border),
            BorderFactory.createEmptyBorder(12, 10, 10, 10)));

        JPanel header = new JPanel(new BorderLayout(8, 8));
        header.setOpaque(false);
        JLabel title = new JLabel("Matrix");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 20f));
        title.setForeground(palette.text);
        connectionLabel.setOpaque(true);
        connectionLabel.setFont(connectionLabel.getFont().deriveFont(Font.BOLD, 11f));
        connectionLabel.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        header.add(title, BorderLayout.WEST);
        header.add(connectionLabel, BorderLayout.EAST);
        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.setOpaque(false);
        top.add(header, BorderLayout.NORTH);
        accountLabel.setForeground(palette.muted);
        accountLabel.setFont(accountLabel.getFont().deriveFont(12f));
        accountAvatarHolder.setOpaque(false);
        JPanel accountRow = new JPanel(new BorderLayout(8, 0));
        accountRow.setOpaque(false);
        accountRow.add(accountAvatarHolder, BorderLayout.WEST);
        accountRow.add(accountLabel, BorderLayout.CENTER);
        top.add(accountRow, BorderLayout.SOUTH);
        sidebar.add(top, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(0, 8));
        center.setOpaque(false);
        roomSearch.putClientProperty("JTextField.placeholderText", "Search rooms");
        roomSearch.setToolTipText("Search rooms");
        UiPalette.styleField(roomSearch, palette);
        roomSearch.getDocument().addDocumentListener(new DocumentListener()
        {
            @Override
            public void insertUpdate(DocumentEvent event)
            {
                filterRooms();
            }

            @Override
            public void removeUpdate(DocumentEvent event)
            {
                filterRooms();
            }

            @Override
            public void changedUpdate(DocumentEvent event)
            {
                filterRooms();
            }
        });
        JPanel searchArea = new JPanel();
        searchArea.setOpaque(false);
        searchArea.setLayout(new BoxLayout(searchArea, BoxLayout.Y_AXIS));
        searchArea.add(roomSearch);
        searchArea.add(Box.createVerticalStrut(6));
        JPanel roomActions = new JPanel(new java.awt.GridLayout(1, 2, 6, 0));
        roomActions.setOpaque(false);
        UiPalette.styleSecondaryButton(joinRoomButton, palette);
        UiPalette.styleSecondaryButton(newDmButton, palette);
        joinRoomButton.setToolTipText("Join a room by ID or #alias:server");
        newDmButton.setToolTipText("Start or open a direct message with a Matrix user");
        joinRoomButton.addActionListener(event -> promptJoinRoom());
        newDmButton.addActionListener(event -> promptNewDm());
        roomActions.add(joinRoomButton);
        roomActions.add(newDmButton);
        roomActions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        searchArea.add(roomActions);
        center.add(searchArea, BorderLayout.NORTH);

        roomList.setBackground(palette.sidebar);
        roomList.setForeground(palette.text);
        roomList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        roomList.setCellRenderer(new RoomCellRenderer());
        roomList.setFixedCellHeight(64);
        roomList.addListSelectionListener(event ->
        {
            if (!event.getValueIsAdjusting() && !updatingRoomList)
            {
                RoomSummary room = roomList.getSelectedValue();
                if (room != null && controller != null)
                {
                    openRoom(room);
                }
            }
        });
        roomList.addMouseListener(new MouseAdapter()
        {
            @Override
            public void mouseClicked(MouseEvent event)
            {
                if (isTakxMode() && !chatOnly && event.getButton() == MouseEvent.BUTTON1)
                {
                    int index = roomList.locationToIndex(event.getPoint());
                    if (index >= 0 && roomList.getCellBounds(index, index) != null
                        && roomList.getCellBounds(index, index).contains(event.getPoint()))
                    {
                        RoomSummary room = roomModel.getElementAt(index);
                        openRoom(room);
                    }
                }
            }

            @Override
            public void mousePressed(MouseEvent event)
            {
                showRoomPopupIfNeeded(event);
            }

            @Override
            public void mouseReleased(MouseEvent event)
            {
                showRoomPopupIfNeeded(event);
            }
        });
        JScrollPane roomScroll = new JScrollPane(roomList);
        roomScroll.setBorder(BorderFactory.createEmptyBorder());
        roomScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        roomScroll.getViewport().setBackground(palette.sidebar);
        center.add(roomScroll, BorderLayout.CENTER);
        sidebar.add(center, BorderLayout.CENTER);

        JPanel footer = new JPanel();
        footer.setOpaque(false);
        footer.setLayout(new BoxLayout(footer, BoxLayout.Y_AXIS));
        JPanel footerTop = new JPanel(new java.awt.GridLayout(1, 2, 6, 0));
        footerTop.setOpaque(false);
        UiPalette.styleSecondaryButton(settingsButton, palette);
        UiPalette.styleSecondaryButton(securityButton, palette);
        settingsButton.addActionListener(event -> openSettingsDialog());
        securityButton.addActionListener(event -> openSecurityDialog());
        footerTop.add(settingsButton);
        footerTop.add(securityButton);
        footerTop.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        footer.add(footerTop);
        footer.add(Box.createVerticalStrut(6));
        JPanel logoutRow = new JPanel(new BorderLayout());
        logoutRow.setOpaque(false);
        UiPalette.styleGhostButton(logoutButton, palette);
        logoutButton.addActionListener(event -> confirmLogout());
        logoutRow.add(logoutButton, BorderLayout.CENTER);
        logoutRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        footer.add(logoutRow);
        sidebar.add(footer, BorderLayout.SOUTH);
        return sidebar;
    }

    private JPanel buildMainArea()
    {
        mainPanel.setBackground(palette.window);
        mainPanel.add(buildEmptyState(), MAIN_EMPTY);
        mainPanel.add(buildRoomView(), MAIN_ROOM);
        mainCards.show(mainPanel, MAIN_EMPTY);
        return mainPanel;
    }

    private JPanel buildEmptyState()
    {
        JPanel empty = new JPanel(new GridBagLayout());
        empty.setBackground(palette.window);
        JPanel text = new JPanel();
        text.setOpaque(false);
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        emptyTitleLabel = new JLabel("Select a conversation");
        emptyTitleLabel.setFont(emptyTitleLabel.getFont().deriveFont(Font.BOLD, 22f));
        emptyTitleLabel.setForeground(palette.text);
        emptyTitleLabel.setAlignmentX(CENTER_ALIGNMENT);
        emptySubtitleLabel = new JLabel("Choose a room on the left to read and send messages.");
        emptySubtitleLabel.setForeground(palette.muted);
        emptySubtitleLabel.setAlignmentX(CENTER_ALIGNMENT);
        text.add(emptyTitleLabel);
        text.add(Box.createVerticalStrut(6));
        text.add(emptySubtitleLabel);
        empty.add(text);
        return empty;
    }

    private JPanel buildRoomView()
    {
        JPanel room = new JPanel(new BorderLayout());
        room.setBackground(palette.window);

        JPanel header = new JPanel(new BorderLayout(10, 0));
        header.setBackground(palette.surface);
        header.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, palette.border),
            BorderFactory.createEmptyBorder(10, 14, 10, 14)));
        roomAvatarHolder.setOpaque(false);
        header.add(roomAvatarHolder, BorderLayout.WEST);

        JPanel titles = new JPanel();
        titles.setOpaque(false);
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        roomTitle.setFont(roomTitle.getFont().deriveFont(Font.BOLD, 16f));
        roomTitle.setForeground(palette.text);
        roomSubtitleLabel.setForeground(palette.muted);
        roomSubtitleLabel.setFont(roomSubtitleLabel.getFont().deriveFont(12f));
        typingLabel.setForeground(palette.accent);
        typingLabel.setFont(typingLabel.getFont().deriveFont(Font.ITALIC, 12f));
        typingLabel.setVisible(false);
        titles.add(roomTitle);
        titles.add(roomSubtitleLabel);
        titles.add(typingLabel);
        header.add(titles, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.setOpaque(false);
        UiPalette.styleSecondaryButton(inviteButton, palette);
        UiPalette.stylePrimaryButton(acceptInviteButton, palette);
        UiPalette.styleSecondaryButton(declineInviteButton, palette);
        inviteButton.setToolTipText("Invite a Matrix user to this room");
        inviteButton.setVisible(false);
        acceptInviteButton.setVisible(false);
        declineInviteButton.setVisible(false);
        inviteButton.addActionListener(event ->
        {
            if (controller != null && selectedRoomId != null && selectedRoom != null
                && MEMBERSHIP_JOINED.equals(selectedRoom.membership()))
            {
                promptInviteToRoom(selectedRoom.roomId(), selectedRoom.name());
            }
        });
        acceptInviteButton.addActionListener(event ->
        {
            if (controller != null && selectedRoomId != null)
            {
                controller.acceptInvite(selectedRoomId);
            }
        });
        declineInviteButton.addActionListener(event ->
        {
            if (controller != null && selectedRoomId != null)
            {
                controller.declineInvite(selectedRoomId);
            }
        });
        actions.add(inviteButton);
        actions.add(acceptInviteButton);
        actions.add(declineInviteButton);
        header.add(actions, BorderLayout.EAST);
        room.add(header, BorderLayout.NORTH);

        timelinePanel.setLayout(new BoxLayout(timelinePanel, BoxLayout.Y_AXIS));
        timelinePanel.setBackground(palette.window);
        timelinePanel.setBorder(BorderFactory.createEmptyBorder(10, 14, 10, 14));
        timelineScroll.setBorder(BorderFactory.createEmptyBorder());
        timelineScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        timelineScroll.getViewport().setBackground(palette.window);
        timelineScroll.getVerticalScrollBar().setUnitIncrement(18);
        timelineScroll.getVerticalScrollBar().addAdjustmentListener(event -> maybeLoadOlder());
        timelineScroll.getViewport().addChangeListener(event -> maybeLoadOlder());
        room.add(timelineScroll, BorderLayout.CENTER);

        room.add(buildComposer(), BorderLayout.SOUTH);
        return room;
    }

    private JPanel buildComposer()
    {
        JPanel wrapper = new JPanel(new BorderLayout(0, 6));
        wrapper.setBackground(palette.window);
        wrapper.setBorder(BorderFactory.createEmptyBorder(8, 14, 12, 14));
        RoundedPanel box = new RoundedPanel(palette.surfaceAlt, 16);
        box.setLayout(new BorderLayout(8, 0));
        box.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 8));

        composer.setOpaque(false);
        composer.setForeground(palette.text);
        composer.setCaretColor(palette.text);
        composer.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        composer.setLineWrap(true);
        composer.setWrapStyleWord(true);
        composer.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        composer.getDocument().addDocumentListener(new DocumentListener()
        {
            @Override
            public void insertUpdate(DocumentEvent event)
            {
                refreshComposerState();
            }

            @Override
            public void removeUpdate(DocumentEvent event)
            {
                refreshComposerState();
            }

            @Override
            public void changedUpdate(DocumentEvent event)
            {
                refreshComposerState();
            }
        });
        composer.getInputMap(JComponent.WHEN_FOCUSED).put(
            KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "matrix-send");
        composer.getActionMap().put("matrix-send", new AbstractAction()
        {
            @Override
            public void actionPerformed(ActionEvent event)
            {
                submitText();
            }
        });
        box.add(composer, BorderLayout.CENTER);

        UiPalette.styleSecondaryButton(attachButton, palette);
        attachButton.setBackground(palette.surface);
        attachButton.setForeground(palette.text);
        attachButton.setToolTipText("Send an image or file");
        attachButton.addActionListener(event -> chooseAttachment());
        UiPalette.styleSecondaryButton(locationButton, palette);
        locationButton.setBackground(palette.surface);
        locationButton.setForeground(palette.text);
        locationButton.setFocusPainted(false);
        locationButton.setToolTipText("Share your current position with messages in this room");
        locationButton.addActionListener(event -> toggleLocationShare());
        UiPalette.stylePrimaryButton(sendButton, palette);
        sendButton.addActionListener(event -> submitText());
        box.add(sendButton, BorderLayout.EAST);
        wrapper.add(box, BorderLayout.CENTER);

        JPanel composerActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        composerActions.setOpaque(false);
        composerActions.add(attachButton);
        composerActions.add(locationButton);
        uploadPanel.setOpaque(false);
        uploadPanel.setVisible(false);
        uploadLabel.setForeground(palette.muted);
        uploadProgress.setStringPainted(true);
        cancelUploadButton.addActionListener(event ->
        {
            if (controller != null && activeUploadId != null)
            {
                controller.cancelAttachment(activeUploadId);
            }
        });
        UiPalette.styleSecondaryButton(cancelUploadButton, palette);
        uploadPanel.add(uploadLabel, BorderLayout.WEST);
        uploadPanel.add(uploadProgress, BorderLayout.CENTER);
        uploadPanel.add(cancelUploadButton, BorderLayout.EAST);
        JPanel bottom = new JPanel(new BorderLayout(0, 4));
        bottom.setOpaque(false);
        bottom.add(composerActions, BorderLayout.NORTH);
        bottom.add(uploadPanel, BorderLayout.SOUTH);
        wrapper.add(bottom, BorderLayout.SOUTH);
        return wrapper;
    }

    private JPanel formPanel()
    {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBackground(palette.surface);
        form.setBorder(BorderFactory.createEmptyBorder(16, 4, 8, 4));
        return form;
    }

    private JScrollPane scrollForm(JPanel form)
    {
        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(palette.surface);
        return scroll;
    }

    private void addRow(JPanel form, int row, String labelText, JComponent field)
    {
        JLabel label = new JLabel(labelText);
        label.setForeground(palette.muted);
        label.setFont(label.getFont().deriveFont(12f));
        GridBagConstraints labelConstraints = new GridBagConstraints();
        labelConstraints.gridx = 0;
        labelConstraints.gridy = row;
        labelConstraints.anchor = GridBagConstraints.WEST;
        labelConstraints.insets = new Insets(4, 2, 4, 10);
        form.add(label, labelConstraints);

        if (field instanceof JTextField textField)
        {
            UiPalette.styleField(textField, palette);
        }
        GridBagConstraints fieldConstraints = new GridBagConstraints();
        fieldConstraints.gridx = 1;
        fieldConstraints.gridy = row;
        fieldConstraints.weightx = 1.0;
        fieldConstraints.fill = GridBagConstraints.HORIZONTAL;
        fieldConstraints.insets = new Insets(4, 0, 4, 2);
        form.add(field, fieldConstraints);
    }

    private GridBagConstraints formRow(int row)
    {
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.gridy = row;
        constraints.gridwidth = 2;
        constraints.weightx = 1.0;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.insets = new Insets(14, 2, 2, 2);
        return constraints;
    }

    private static JPanel fullWidth(JButton button)
    {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setOpaque(false);
        panel.add(button, BorderLayout.CENTER);
        return panel;
    }

    private void submitPasswordLogin()
    {
        if (controller == null)
        {
            return;
        }
        char[] chars = passwordField.getPassword();
        String password = new String(chars);
        Arrays.fill(chars, '\0');
        passwordField.setText("");
        setLoginBusy(true);
        controller.loginPassword(
            passwordServer.getText().trim(),
            passwordUsername.getText().trim(),
            password);
    }

    private void submitOAuthLogin()
    {
        if (controller == null)
        {
            return;
        }
        String server = oauthServer.getText() == null ? "" : oauthServer.getText().trim();
        if (server.isEmpty())
        {
            setNotice("Enter your Matrix server or MAS address");
            return;
        }
        controller.loginOAuth(server, oauthHomeserverHint());
    }

    private void setOAuthWaiting(boolean waiting)
    {
        oauthWaiting = waiting;
        oauthSignIn.setVisible(!waiting);
        oauthCancel.setVisible(waiting);
        oauthCancel.setEnabled(waiting);
        passwordSignIn.setEnabled(!busy && !waiting);
        retryUnlockButton.setEnabled(!busy && !waiting);
    }

    private void setLoginBusy(boolean value)
    {
        passwordSignIn.setEnabled(!value && !oauthWaiting);
        oauthSignIn.setEnabled(!value && !oauthWaiting);
        retryUnlockButton.setEnabled(!value && !oauthWaiting);
    }

    private void promptJoinRoom()
    {
        if (controller == null)
        {
            return;
        }
        String value = (String) javax.swing.JOptionPane.showInputDialog(
            this,
            "Room ID (!room:server) or alias (#alias:server):",
            "Join Matrix room",
            javax.swing.JOptionPane.QUESTION_MESSAGE,
            null,
            null,
            "");
        if (value != null && !value.isBlank())
        {
            controller.joinRoom(value.trim());
        }
    }

    private void promptInviteToRoom(String roomId, String roomName)
    {
        if (controller == null || roomId == null)
        {
            return;
        }
        String title = roomName == null || roomName.isBlank() ? roomId : roomName;
        String value = (String) javax.swing.JOptionPane.showInputDialog(
            this,
            "Invite Matrix user (@user:server) to " + title + ":",
            "Invite to Matrix room",
            javax.swing.JOptionPane.QUESTION_MESSAGE,
            null,
            null,
            "");
        if (value != null && !value.isBlank())
        {
            controller.inviteToRoom(roomId, value.trim());
        }
    }

    private void promptNewDm()
    {
        if (controller == null)
        {
            return;
        }
        String value = (String) javax.swing.JOptionPane.showInputDialog(
            this,
            "Matrix user ID (@user:server):",
            "New direct message",
            javax.swing.JOptionPane.QUESTION_MESSAGE,
            null,
            null,
            "");
        if (value != null && !value.isBlank())
        {
            controller.createDirectMessage(value.trim());
        }
    }

    private void openSettingsDialog()
    {
        if (controller == null)
        {
            return;
        }
        MatrixSettingsDialog dialog = new MatrixSettingsDialog(
            SwingUtilities.getWindowAncestor(this),
            palette,
            controller.settings(),
            controller::updateSettings);
        dialog.setVisible(true);
    }

    private void confirmLogout()
    {
        int choice = javax.swing.JOptionPane.showConfirmDialog(
            this,
            "Sign out and remove the Matrix session, encryption stores and cached files from this computer?",
            "Sign out of Matrix",
            javax.swing.JOptionPane.YES_NO_OPTION,
            javax.swing.JOptionPane.WARNING_MESSAGE);
        if (choice == javax.swing.JOptionPane.YES_OPTION && controller != null)
        {
            controller.logout();
        }
    }

    private boolean isTakxMode()
    {
        return settings != null && settings.interfaceMode() == InterfaceMode.TAKX;
    }

    private void updateEmptyStateText()
    {
        if (emptyTitleLabel == null || emptySubtitleLabel == null)
        {
            return;
        }
        if (isTakxMode())
        {
            emptyTitleLabel.setText("Open a chat window");
            emptySubtitleLabel.setText("Select a room to open it in its own window. Multiple chats can stay open.");
        }
        else
        {
            emptyTitleLabel.setText("Select a conversation");
            emptySubtitleLabel.setText("Choose a room on the left to read and send messages.");
        }
    }

    private void openRoom(RoomSummary room)
    {
        if (controller == null || room == null)
        {
            return;
        }
        if (!chatOnly && isTakxMode())
        {
            if (openChatWindowHandler != null)
            {
                openChatWindowHandler.accept(room);
            }
            return;
        }
        showRoomInPanel(room);
    }

    public void showRoom(RoomSummary room)
    {
        if (controller != null && room != null)
        {
            showRoomInPanel(room);
        }
    }

    public String currentRoomId()
    {
        return selectedRoomId;
    }

    private void showRoomInPanel(RoomSummary room)
    {
        stopTyping();
        clearTypingIndicator();
        selectedRoom = room;
        selectedRoomId = room.roomId();
        selectedRoomLocationAllowed = false;
        boolean invited = MEMBERSHIP_INVITED.equals(room.membership());
        inviteButton.setVisible(!invited);
        acceptInviteButton.setVisible(invited);
        declineInviteButton.setVisible(invited);
        updateLocationToggle();
        lastTimeline = null;
        renderedTimeline = null;
        loadingOlder = false;
        timelinePanel.removeAll();
        if (invited)
        {
            JLabel label = new JLabel(
                "<html><b>You have been invited to " + escapeHtml(room.name())
                    + ".</b><br>Accept to join the conversation or decline the invitation.</html>");
            label.setForeground(palette.text);
            label.setBorder(BorderFactory.createEmptyBorder(20, 20, 20, 20));
            label.setAlignmentX(Component.CENTER_ALIGNMENT);
            timelinePanel.add(label);
        }
        else
        {
            timelinePanel.add(Box.createVerticalGlue());
        }
        timelinePanel.revalidate();
        timelinePanel.repaint();
        roomTitle.setText(room.name());
        roomSubtitleLabel.setText(roomSubtitle(room));
        setRoomAvatar(room);
        mainCards.show(mainPanel, MAIN_ROOM);
        setComposerEnabled(!invited);
        if (!invited)
        {
            controller.openRoom(room.roomId());
        }
    }

    private static String escapeHtml(String value)
    {
        if (value == null)
        {
            return "";
        }
        return value.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;");
    }

    private void setRoomAvatar(RoomSummary room)
    {
        roomAvatarHolder.removeAll();
        roomAvatarHolder.add(
            new AvatarIcon(room.name(), palette.avatarColor(room.roomId()), 40, avatarImage(room.avatarUrl())),
            BorderLayout.CENTER);
        roomAvatarHolder.revalidate();
        roomAvatarHolder.repaint();
        requestAvatar(room.avatarUrl());
    }

    private void updateAccountAvatar()
    {
        String name = currentUserId == null || currentUserId.isBlank() ? "?" : currentUserId;
        String avatarUrl = securityStatus == null ? null : securityStatus.avatarUrl();
        accountAvatarHolder.removeAll();
        accountAvatarHolder.add(
            new AvatarIcon(name, palette.avatarColor(name), 28, avatarImage(avatarUrl)),
            BorderLayout.CENTER);
        accountAvatarHolder.revalidate();
        accountAvatarHolder.repaint();
        requestAvatar(avatarUrl);
    }

    private Image avatarImage(String mxcUrl)
    {
        return mxcUrl == null ? null : avatarImages.get(mxcUrl);
    }

    private void requestAvatar(String mxcUrl)
    {
        if (controller != null && mxcUrl != null && mxcUrl.startsWith("mxc://"))
        {
            controller.loadAvatar(mxcUrl);
        }
    }

    private void submitText()
    {
        String text = composer.getText();
        if (controller == null || selectedRoomId == null || text == null || text.isBlank() || busy)
        {
            return;
        }
        stopTyping();
        controller.sendText(selectedRoomId, text, selectedLocationFix());
    }

    private boolean odAllowsSend()
    {
        return settings != null && settings.openDefenceMode().allowsSend();
    }

    private boolean odAllowsReceive()
    {
        return settings != null && settings.openDefenceMode().allowsReceive();
    }

    private void updateLocationVisibility()
    {
        locationButton.setVisible(odAllowsSend());
        updateLocationToggle();
    }

    private void toggleLocationShare()
    {
        if (!odAllowsSend() || !selectedRoomLocationAllowed)
        {
            updateLocationToggle();
            return;
        }
        if (controller != null && selectedRoomId != null)
        {
            controller.setLocationOptIn(selectedRoomId, locationButton.isSelected());
        }
        updateLocationToggle();
    }

    private void updateLocationToggle()
    {
        boolean sendAllowed = odAllowsSend();
        boolean enabled = sendAllowed
            && selectedRoomId != null
            && selectedRoomLocationAllowed
            && controller != null
            && controller.locationOptIn(selectedRoomId);
        locationButton.setSelected(enabled);
        if (!sendAllowed)
        {
            locationButton.setText(LOCATION_OFF);
        }
        else if (selectedRoomId == null)
        {
            locationButton.setText(LOCATION_OFF);
            locationButton.setToolTipText("Share your current position with messages in this room");
        }
        else if (!selectedRoomLocationAllowed)
        {
            locationButton.setText(LOCATION_NA);
            locationButton.setToolTipText(
                "Location sharing requires an encrypted room where all joined members are on your homeserver");
        }
        else
        {
            locationButton.setText(enabled ? LOCATION_ON : LOCATION_OFF);
            locationButton.setToolTipText(enabled
                ? "Your current position is attached to messages sent in this room"
                : "Share your current position with messages in this room");
        }
        locationButton.setEnabled(sendAllowed && composerEnabled && !busy && selectedRoomLocationAllowed);
    }

    private LocationFix selectedLocationFix()
    {
        if (!odAllowsSend() || locationButton == null || !locationButton.isSelected()
            || !selectedRoomLocationAllowed || locationProvider == null)
        {
            return null;
        }
        LocationFix fix = locationProvider.get();
        if (fix == null)
        {
            setNotice("Location is enabled but no position fix is available; sending without location");
        }
        return fix;
    }

    private void setComposerEnabled(boolean enabled)
    {
        composerEnabled = enabled;
        refreshComposerState();
        if (enabled)
        {
            SwingUtilities.invokeLater(this::maybeLoadOlder);
        }
    }

    private void maybeLoadOlder()
    {
        if (loadingOlder || reachedStart || selectedRoomId == null || controller == null
            || lastTimeline == null || !composerEnabled)
        {
            return;
        }
        JScrollBar bar = timelineScroll.getVerticalScrollBar();
        if (bar.getValue() <= SCROLL_PAGINATION_THRESHOLD)
        {
            loadingOlder = true;
            controller.loadOlder(selectedRoomId);
        }
    }

    private void showRoomPopupIfNeeded(MouseEvent event)
    {
        if (!event.isPopupTrigger() || controller == null)
        {
            return;
        }
        int index = roomList.locationToIndex(event.getPoint());
        if (index < 0 || roomList.getCellBounds(index, index) == null
            || !roomList.getCellBounds(index, index).contains(event.getPoint()))
        {
            return;
        }
        RoomSummary room = roomModel.getElementAt(index);
        JPopupMenu menu = new JPopupMenu();
        JMenuItem invite = new JMenuItem("Invite to room…");
        invite.setEnabled(MEMBERSHIP_JOINED.equals(room.membership()));
        invite.addActionListener(action -> promptInviteToRoom(room.roomId(), room.name()));
        menu.add(invite);
        menu.show(roomList, event.getX(), event.getY());
    }

    private void refreshComposerState()
    {
        boolean canType = composerEnabled && !busy;
        composer.setEnabled(canType);
        attachButton.setEnabled(canType);
        locationButton.setEnabled(canType && odAllowsSend() && selectedRoomLocationAllowed);
        sendButton.setEnabled(canType && composer.getText() != null && !composer.getText().isBlank());
        updateTypingState(canType);
    }

    private void updateTypingState(boolean canType)
    {
        String roomId = selectedRoomId;
        String text = composer.getText();
        boolean shouldType = canType && controller != null && roomId != null
            && text != null && !text.isBlank();
        if (!shouldType)
        {
            stopTyping();
            return;
        }
        if (typingSent && !roomId.equals(typingRoomId))
        {
            stopTyping();
        }
        long now = System.currentTimeMillis();
        if (!typingSent || now - typingSentAtMs >= TYPING_REFRESH_MS)
        {
            controller.setTyping(roomId, true);
            typingSent = true;
            typingRoomId = roomId;
            typingSentAtMs = now;
        }
        typingIdleTimer.restart();
    }

    private void stopTyping()
    {
        typingIdleTimer.stop();
        if (typingSent && typingRoomId != null && controller != null)
        {
            controller.setTyping(typingRoomId, false);
        }
        typingSent = false;
        typingRoomId = null;
        typingSentAtMs = 0L;
    }

    private void showCard(String card)
    {
        currentCard = card;
        cards.show(this, card);
        revalidate();
        repaint();
    }

    private void chooseAttachment()
    {
        if (controller == null || selectedRoomId == null || busy)
        {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Send attachment via Matrix");
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION)
        {
            return;
        }
        File selected = chooser.getSelectedFile();
        if (selected == null || !selected.isFile())
        {
            setNotice("Select a regular file");
            return;
        }
        if (selected.length() <= 0 || selected.length() > 50L * 1024 * 1024)
        {
            setNotice("Attachment must be between 1 byte and 50 MiB");
            return;
        }
        String text = composer.getText();
        String caption = text == null || text.isBlank() ? null : text;
        controller.sendAttachment(
            selectedRoomId, selected.toPath(), caption, selectedLocationFix());
    }

    private void filterRooms()
    {
        String query = roomSearch.getText() == null ? "" : roomSearch.getText().trim().toLowerCase(Locale.ROOT);
        List<RoomSummary> filtered = new ArrayList<>();
        for (RoomSummary room : allRooms)
        {
            String name = room.name() == null ? "" : room.name().toLowerCase(Locale.ROOT);
            if (query.isEmpty() || name.contains(query) || room.roomId().toLowerCase(Locale.ROOT).contains(query))
            {
                filtered.add(room);
            }
        }
        updatingRoomList = true;
        try
        {
            roomModel.clear();
            for (RoomSummary room : filtered)
            {
                roomModel.addElement(room);
            }
            if (selectedRoomId != null)
            {
                for (int index = 0; index < roomModel.size(); index++)
                {
                    if (selectedRoomId.equals(roomModel.get(index).roomId()))
                    {
                        roomList.setSelectedIndex(index);
                        break;
                    }
                }
            }
        }
        finally
        {
            updatingRoomList = false;
        }
    }

    public void openShareDialog(MapSharePayload payload)
    {
        if (!SwingUtilities.isEventDispatchThread())
        {
            SwingUtilities.invokeLater(() -> openShareDialog(payload));
            return;
        }
        if (controller == null || !controller.isAuthenticated())
        {
            setNotice("Sign in to Matrix before sharing a map item");
            return;
        }
        if (!odAllowsSend())
        {
            setNotice("OpenDefence Matrix compatibility is disabled in Settings");
            return;
        }
        List<RoomSummary> rooms = allRooms.stream()
            .filter(room -> MEMBERSHIP_JOINED.equals(room.membership()))
            .toList();
        if (rooms.isEmpty())
        {
            setNotice("No joined Matrix rooms are available to share to");
            return;
        }
        ShareRoomDialog dialog = new ShareRoomDialog(
            SwingUtilities.getWindowAncestor(this),
            palette,
            rooms,
            selectedRoomId,
            payload.title(),
            room -> controller.shareMapItem(room.roomId(), payload));
        dialog.setVisible(true);
    }

    private void openSecurityDialog()
    {
        if (securityDialog == null)
        {
            Window owner = SwingUtilities.getWindowAncestor(this);
            securityDialog = new SecurityDialog(owner, controller, palette);
        }
        securityDialog.updateStatus(securityStatus);
        securityDialog.setLocationRelativeTo(this);
        securityDialog.setVisible(true);
    }

    // MatrixWorkspaceController.Listener

    @Override
    public void onStatus(SessionStatus status, String error)
    {
        if (error != null)
        {
            setNotice(error);
        }
        if (status != null && status.authenticated())
        {
            currentUserId = status.userId();
            accountLabel.setText(status.userId());
            updateConnection(status.connection());
            updateAccountAvatar();
            showCard(CARD_WORKSPACE);
        }
        else if (chatOnly)
        {
            if (closeSelfHandler != null)
            {
                closeSelfHandler.run();
            }
        }
        else if (status != null && status.locked())
        {
            lockedAccount.setText(status.userId() + META_SEPARATOR + status.homeserver());
            showCard(CARD_LOCKED);
        }
        else
        {
            if (closeChatWindowsHandler != null)
            {
                closeChatWindowsHandler.run();
            }
            clearWorkspace();
            showCard(CARD_LOGIN);
        }
    }

    @Override
    public void onRooms(MatrixWorkspaceController.RoomList rooms, String error)
    {
        if (error != null)
        {
            setNotice(error);
        }
        List<RoomSummary> incoming = rooms == null ? List.of() : rooms.rooms();
        String connection = rooms == null ? "offline" : rooms.connection();
        RoomListSnapshot snapshot = new RoomListSnapshot(incoming, connection);
        if (snapshot.equals(lastRoomList))
        {
            return;
        }
        lastRoomList = snapshot;
        updateConnection(connection);
        allRooms.clear();
        allRooms.addAll(incoming);
        if (selectedRoomId != null && allRooms.stream().noneMatch(room -> selectedRoomId.equals(room.roomId())))
        {
            onRoomClosed();
        }
        if (selectedRoomId != null)
        {
            RoomSummary updated = allRooms.stream()
                .filter(room -> selectedRoomId.equals(room.roomId()))
                .findFirst()
                .orElse(null);
            if (updated != null && selectedRoom == null
                || updated != null && !Objects.equals(selectedRoom.avatarUrl(), updated.avatarUrl())
                || updated != null && !Objects.equals(selectedRoom.name(), updated.name())
                || updated != null && !Objects.equals(selectedRoom.membership(), updated.membership()))
            {
                boolean wasInvited = selectedRoom != null && MEMBERSHIP_INVITED.equals(selectedRoom.membership());
                boolean nowJoined = MEMBERSHIP_JOINED.equals(updated.membership());
                selectedRoom = updated;
                roomTitle.setText(updated.name());
                roomSubtitleLabel.setText(roomSubtitle(updated));
                setRoomAvatar(updated);
                inviteButton.setVisible(nowJoined);
                acceptInviteButton.setVisible(MEMBERSHIP_INVITED.equals(updated.membership()));
                declineInviteButton.setVisible(MEMBERSHIP_INVITED.equals(updated.membership()));
                if (wasInvited && nowJoined)
                {
                    openRoom(updated);
                }
            }
        }
        for (RoomSummary room : allRooms)
        {
            requestAvatar(room.avatarUrl());
        }
        filterRooms();
        roomList.repaint();
        restoreSavedChatWindows();
    }

    private void restoreSavedChatWindows()
    {
        if (chatOnly || pendingSavedChatRoomIds.isEmpty() || !isTakxMode()
            || openChatWindowHandler == null || allRooms.isEmpty())
        {
            return;
        }
        List<String> pending = pendingSavedChatRoomIds;
        pendingSavedChatRoomIds = List.of();
        for (String roomId : pending)
        {
            for (RoomSummary room : allRooms)
            {
                if (roomId != null && roomId.equals(room.roomId())
                    && MEMBERSHIP_JOINED.equals(room.membership()))
                {
                    openChatWindowHandler.accept(room);
                    break;
                }
            }
        }
    }

    private void updateConnection(String connection)
    {
        String value = connection == null ? "offline" : connection;
        connectionLabel.setText(value);
        Color background = switch (value)
        {
            case "online" -> palette.success;
            case "connecting" -> palette.warning;
            case "error" -> palette.danger;
            default -> palette.muted;
        };
        connectionLabel.setBackground(background);
        connectionLabel.setForeground(Color.WHITE);
    }

    @Override
    public void onTimeline(TimelineSnapshot timeline, String error)
    {
        if (error != null)
        {
            loadingOlder = false;
            setNotice(error);
            return;
        }
        if (timeline == null || selectedRoomId == null || !selectedRoomId.equals(timeline.roomId()))
        {
            return;
        }
        loadingOlder = false;
        if (timeline.equals(lastTimeline))
        {
            return;
        }
        lastTimeline = timeline;
        reachedStart = timeline.reachedStart();
        renderTimeline(timeline);
    }

    @Override
    public void onTyping(String roomId, List<TypingUserSummary> typing)
    {
        if (roomId == null || !roomId.equals(selectedRoomId))
        {
            return;
        }
        updateTypingIndicator(typing);
    }

    private void updateTypingIndicator(List<TypingUserSummary> typing)
    {
        String text = typingText(typing);
        typingExpiryTimer.stop();
        typingLabel.setText(text.isEmpty() ? " " : text);
        typingLabel.setVisible(!text.isEmpty());
        if (!text.isEmpty())
        {
            typingExpiryTimer.restart();
        }
        typingLabel.getParent().revalidate();
        typingLabel.getParent().repaint();
    }

    private void clearTypingIndicator()
    {
        typingExpiryTimer.stop();
        typingLabel.setText(" ");
        if (typingLabel.isVisible())
        {
            typingLabel.setVisible(false);
            typingLabel.getParent().revalidate();
            typingLabel.getParent().repaint();
        }
    }

    static String typingText(List<TypingUserSummary> typing)
    {
        if (typing == null || typing.isEmpty())
        {
            return "";
        }
        String first = shortenDisplayName(typing.get(0).label());
        if (typing.size() == SINGLE_RECEIPT)
        {
            return first + " is typing…";
        }
        if (typing.size() <= TYPING_DISPLAY_LIMIT)
        {
            String second = shortenDisplayName(typing.get(1).label());
            return first + " and " + second + " are typing…";
        }
        return first + " and " + (typing.size() - 1) + " others are typing…";
    }

    @Override
    public void onLocationRule(String roomId, boolean allowed)
    {
        if (roomId != null && roomId.equals(selectedRoomId))
        {
            selectedRoomLocationAllowed = allowed;
            updateLocationToggle();
        }
    }

    @Override
    public void onLiveLocations(List<LiveLocationShare> shares)
    {
        if (liveLocationsHandler != null)
        {
            liveLocationsHandler.accept(shares == null ? List.of() : shares);
        }
    }

    @Override
    public void onSecurity(SecurityStatus status)
    {
        securityStatus = status;
        if (status != null && status.userId() != null)
        {
            currentUserId = status.userId();
        }
        updateAccountAvatar();
        if (status == null)
        {
            securityButton.setText("Security");
        }
        else if (status.verified() && status.crossSigningReady())
        {
            securityButton.setText("Security · Verified");
        }
        else if (status.verified())
        {
            securityButton.setText("Security · Check");
        }
        else
        {
            securityButton.setText("Security · Verify");
        }
        if (securityDialog != null)
        {
            securityDialog.updateStatus(status);
        }
    }

    @Override
    public void onAvatar(String mxcUrl, Path file)
    {
        if (mxcUrl == null || file == null || avatarImages.containsKey(mxcUrl))
        {
            return;
        }
        try
        {
            BufferedImage loaded = ImageIO.read(file.toFile());
            if (loaded == null)
            {
                return;
            }
            avatarImages.put(mxcUrl, loaded);
        }
        catch (IOException e)
        {
            return;
        }
        roomList.repaint();
        if (selectedRoom != null && mxcUrl.equals(selectedRoom.avatarUrl()))
        {
            setRoomAvatar(selectedRoom);
        }
        if (securityStatus != null && mxcUrl.equals(securityStatus.avatarUrl()))
        {
            updateAccountAvatar();
        }
    }

    @Override
    public void onMediaThumbnail(String roomId, String itemId, Path file)
    {
        if (roomId == null || itemId == null)
        {
            return;
        }
        String key = mediaKey(roomId, itemId);
        if (file == null)
        {
            mediaFailures.add(key);
        }
        else if (!mediaImages.containsKey(key))
        {
            try
            {
                BufferedImage loaded = ImageIO.read(file.toFile());
                if (loaded == null)
                {
                    mediaFailures.add(key);
                }
                else
                {
                    mediaImages.put(key, loaded);
                }
            }
            catch (IOException e)
            {
                mediaFailures.add(key);
            }
        }
        if (roomId.equals(selectedRoomId) && lastTimeline != null)
        {
            renderTimeline(lastTimeline);
        }
    }

    @Override
    public void onRecoveryKey(String recoveryKey)
    {
        if (chatOnly)
        {
            return;
        }
        if (securityDialog == null)
        {
            openSecurityDialog();
        }
        securityDialog.showRecoveryKey(recoveryKey);
    }

    @Override
    public void onRoomClosed()
    {
        stopTyping();
        clearTypingIndicator();
        selectedRoomId = null;
        selectedRoom = null;
        selectedRoomLocationAllowed = false;
        inviteButton.setVisible(false);
        acceptInviteButton.setVisible(false);
        declineInviteButton.setVisible(false);
        updateLocationToggle();
        reachedStart = false;
        loadingOlder = false;
        lastTimeline = null;
        renderedTimeline = null;
        updatingRoomList = true;
        roomList.clearSelection();
        updatingRoomList = false;
        roomTitle.setText(" ");
        roomSubtitleLabel.setText(" ");
        timelinePanel.removeAll();
        timelinePanel.revalidate();
        timelinePanel.repaint();
        composer.setText("");
        setComposerEnabled(false);
        mainCards.show(mainPanel, MAIN_EMPTY);
        clearUploadProgress();
        if (chatOnly && closeSelfHandler != null)
        {
            closeSelfHandler.run();
        }
    }

    private void clearUploadProgress()
    {
        activeUploadId = null;
        uploadProgress.setValue(0);
        uploadLabel.setText(" ");
        uploadPanel.setVisible(false);
        uploadPanel.revalidate();
        uploadPanel.repaint();
    }

    private void clearWorkspace()
    {
        allRooms.clear();
        avatarImages.clear();
        mediaImages.clear();
        mediaFailures.clear();
        currentUserId = null;
        securityStatus = null;
        updateAccountAvatar();
        lastRoomList = null;
        lastTimeline = null;
        renderedTimeline = null;
        updatingRoomList = true;
        roomModel.clear();
        updatingRoomList = false;
        onRoomClosed();
    }

    @Override
    public void onTextQueued(String roomId)
    {
        if (roomId != null && !roomId.equals(selectedRoomId))
        {
            return;
        }
        composer.setText("");
        composer.requestFocusInWindow();
        setNotice("Message queued");
    }

    @Override
    public void onNotice(String message)
    {
        setNotice(message);
    }

    @Override
    public void onBusy(boolean nowBusy)
    {
        busy = nowBusy;
        setLoginBusy(busy);
        logoutButton.setEnabled(!busy);
        securityButton.setEnabled(!busy);
        settingsButton.setEnabled(!busy);
        joinRoomButton.setEnabled(!busy);
        newDmButton.setEnabled(!busy);
        refreshComposerState();
    }

    @Override
    public void onSettings(MatrixSettings updated)
    {
        MatrixSettings previous = settings;
        settings = updated == null ? MatrixSettings.DEFAULTS : updated;
        if (!chatOnly && previous != null
            && previous.interfaceMode() != settings.interfaceMode())
        {
            if (settings.interfaceMode() == InterfaceMode.ELEMENT)
            {
                if (closeChatWindowsHandler != null)
                {
                    closeChatWindowsHandler.run();
                }
            }
            else if (selectedRoomId != null)
            {
                if (closeChatWindowsHandler != null)
                {
                    closeChatWindowsHandler.run();
                }
                onRoomClosed();
            }
            updatingRoomList = true;
            try
            {
                roomList.clearSelection();
            }
            finally
            {
                updatingRoomList = false;
            }
        }
        updateLocationVisibility();
        updateEmptyStateText();
        applyWorkspaceLayout();
        if (lastTimeline != null && selectedRoomId != null
            && selectedRoomId.equals(lastTimeline.roomId()))
        {
            renderTimeline(lastTimeline);
        }
        if (liveLocationsHandler != null && !odAllowsReceive())
        {
            liveLocationsHandler.accept(List.of());
        }
    }

    @Override
    public void onOAuthWaiting(boolean waiting)
    {
        setOAuthWaiting(waiting);
    }

    @Override
    public void onAttachmentProgress(AttachmentProgress progress)
    {
        if (progress == null || progress.roomId() == null || selectedRoomId == null
            || !selectedRoomId.equals(progress.roomId()))
        {
            return;
        }
        String phase = progress.phase() == null ? "" : progress.phase();
        boolean active = activeUploadId == null || activeUploadId.equals(progress.uploadId());
        switch (phase)
        {
            case "done" ->
            {
                if (active)
                {
                    clearUploadProgress();
                }
                setNotice("Attachment sent");
            }
            case "failed" ->
            {
                if (active)
                {
                    clearUploadProgress();
                }
                String message = progress.message();
                setNotice(message == null || message.isBlank()
                    ? "Attachment failed" : "Attachment failed: " + message);
            }
            case "cancelled" ->
            {
                if (active)
                {
                    clearUploadProgress();
                }
                setNotice("Attachment cancelled");
            }
            default -> showUploadProgress(progress, phase);
        }
    }

    private void showUploadProgress(AttachmentProgress progress, String phase)
    {
        activeUploadId = progress.uploadId();
        int percent = Math.max(0, Math.min(100, progress.percent()));
        String action = switch (phase)
        {
            case "queued" -> "Queued";
            case "sending" -> "Sending";
            case "retrying" -> "Retrying";
            default -> "Uploading";
        };
        String name = progress.fileName();
        if (name == null || name.isBlank())
        {
            name = "attachment";
        }
        if (name.length() > MAX_UPLOAD_NAME_CHARS)
        {
            name = name.substring(0, MAX_UPLOAD_NAME_CHARS - 3) + "…";
        }
        uploadLabel.setText(action + " " + name);
        uploadProgress.setValue(percent);
        uploadProgress.setString(percent + "%");
        uploadPanel.setVisible(true);
        uploadPanel.revalidate();
        uploadPanel.repaint();
    }

    private void setNotice(String message)
    {
        String text = message == null || message.isBlank() ? " " : message;
        loginNotice.setText(text);
        lockedNotice.setText(text);
        workspaceNotice.setText(text);
        noticeTimer.stop();
        if (!" ".equals(text))
        {
            noticeTimer.restart();
        }
    }

    private void clearNotice()
    {
        loginNotice.setText(" ");
        lockedNotice.setText(" ");
        workspaceNotice.setText(" ");
    }

    private void renderTimeline(TimelineSnapshot snapshot)
    {
        JScrollBar bar = timelineScroll.getVerticalScrollBar();
        int previousScroll = bar.getValue();
        int previousMax = bar.getMaximum();
        boolean atBottom = bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 50;
        boolean firstRender = timelinePanel.getComponentCount() == 0;
        boolean prepended = olderEntriesWerePrepended(renderedTimeline, snapshot);
        timelinePanel.removeAll();

        LocalDate previousDay = null;
        TimelineEntry previous = null;
        for (TimelineEntry entry : snapshot.entries())
        {
            LocalDate day = Instant.ofEpochMilli(entry.timestampMs())
                .atZone(ZoneId.systemDefault())
                .toLocalDate();
            if (previousDay == null || !previousDay.equals(day))
            {
                timelinePanel.add(dateDivider(day));
                previousDay = day;
                previous = null;
            }
            boolean grouped = previous != null
                && previous.senderId().equals(entry.senderId())
                && Math.abs(entry.timestampMs() - previous.timestampMs()) <= 5 * 60_000L;
            timelinePanel.add(messageRow(entry, !grouped));
            previous = entry;
        }
        if (snapshot.entries().isEmpty())
        {
            JLabel empty = new JLabel("No messages loaded");
            empty.setForeground(palette.muted);
            empty.setAlignmentX(CENTER_ALIGNMENT);
            timelinePanel.add(empty);
        }
        timelinePanel.add(Box.createVerticalGlue());
        renderedTimeline = snapshot;
        timelinePanel.revalidate();
        timelinePanel.repaint();
        if (atBottom || firstRender)
        {
            SwingUtilities.invokeLater(() -> {
                bar.setValue(bar.getMaximum());
                maybeLoadOlder();
            });
        }
        else
        {
            SwingUtilities.invokeLater(() -> {
                int delta = prepended ? Math.max(0, bar.getMaximum() - previousMax) : 0;
                bar.setValue(Math.min(bar.getMaximum(), previousScroll + delta));
                maybeLoadOlder();
            });
        }
    }

    private static boolean olderEntriesWerePrepended(
        TimelineSnapshot previous, TimelineSnapshot current)
    {
        if (previous == null || current == null
            || !Objects.equals(previous.roomId(), current.roomId())
            || previous.entries().isEmpty() || current.entries().size() <= previous.entries().size())
        {
            return false;
        }
        String previousFirst = previous.entries().get(0).itemId();
        if (previousFirst == null)
        {
            return false;
        }
        for (int index = 1; index < current.entries().size(); index++)
        {
            if (previousFirst.equals(current.entries().get(index).itemId()))
            {
                return true;
            }
        }
        return false;
    }

    private JComponent dateDivider(LocalDate day)
    {
        JLabel label = new JLabel(day.format(DAY_FORMAT));
        label.setForeground(palette.muted);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 11f));
        JPanel row = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 6));
        row.setOpaque(false);
        row.add(label);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        Dimension preferred = row.getPreferredSize();
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, preferred.height));
        return row;
    }

    private JComponent messageRow(TimelineEntry entry, boolean showMeta)
    {
        boolean own = entry.own();
        Color background = own ? palette.ownBubble : palette.otherBubble;
        Color foreground = own ? palette.ownBubbleText : palette.otherBubbleText;

        RoundedPanel bubble = new RoundedPanel(background, 16);
        bubble.setLayout(new BoxLayout(bubble, BoxLayout.Y_AXIS));
        bubble.setBorder(BorderFactory.createEmptyBorder(7, 11, 7, 11));

        String sender = entry.senderName() == null || entry.senderName().isBlank()
            ? entry.senderId() : entry.senderName();
        Color linkColor = own ? palette.ownBubbleLink : palette.otherBubbleLink;
        if (showMeta)
        {
            String meta = (own ? "You" : sender) + "  " + TIME_FORMAT.format(Instant.ofEpochMilli(entry.timestampMs()));
            JLabel metaLabel = new JLabel(meta);
            metaLabel.setFont(metaLabel.getFont().deriveFont(Font.BOLD, 11f));
            metaLabel.setForeground(own ? new Color(0xC7DEF5) : palette.muted);
            metaLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            bubble.add(metaLabel);
            bubble.add(Box.createVerticalStrut(2));
        }
        if (odAllowsReceive() && isMapItemEntry(entry))
        {
            addMapItemContent(bubble, entry, foreground, own, linkColor);
        }
        else if (isMediaEntry(entry))
        {
            addMediaContent(bubble, entry, foreground, own, linkColor);
        }
        else
        {
            bubble.add(messageBody(entry, foreground, linkColor));
        }
        if (odAllowsReceive() && entry.locationLat() != null && entry.locationLon() != null)
        {
            addLocationChip(bubble, entry, own);
        }
        if (!"system".equals(entry.kind()) && !"redacted".equals(entry.kind()))
        {
            addReactionControls(bubble, entry);
            addReceiptStatus(bubble, entry);
        }

        JPanel line = new JPanel(new FlowLayout(own ? FlowLayout.RIGHT : FlowLayout.LEFT, 0, 0));
        line.setOpaque(false);
        line.add(bubble);
        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        row.setBorder(BorderFactory.createEmptyBorder(showMeta ? 7 : 2, 0, 2, 0));
        row.add(line, BorderLayout.CENTER);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        Dimension preferred = row.getPreferredSize();
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, preferred.height));
        return row;
    }

    private void addReceiptStatus(RoundedPanel bubble, TimelineEntry entry)
    {
        if (!entry.own())
        {
            return;
        }
        String state = entry.sendState();
        if ("sending".equals(state) || "failed".equals(state))
        {
            JLabel stateLabel = new JLabel("failed".equals(state) ? "Not delivered" : "Sending…");
            stateLabel.setFont(stateLabel.getFont().deriveFont(10f));
            stateLabel.setForeground("failed".equals(state) ? palette.danger : palette.muted);
            stateLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            bubble.add(Box.createVerticalStrut(2));
            bubble.add(stateLabel);
            return;
        }
        if (!"sent".equals(state))
        {
            return;
        }
        List<ReceiptSummary> receipts = entry.readReceipts();
        JLabel stateLabel = new JLabel(receiptSummaryText(receipts));
        stateLabel.setFont(stateLabel.getFont().deriveFont(10f));
        stateLabel.setForeground(receipts.isEmpty() ? palette.muted : palette.success);
        stateLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        if (!receipts.isEmpty())
        {
            stateLabel.setToolTipText(receiptTooltipText(receipts));
        }
        bubble.add(Box.createVerticalStrut(2));
        bubble.add(stateLabel);
    }

    static String receiptSummaryText(List<ReceiptSummary> receipts)
    {
        if (receipts == null || receipts.isEmpty())
        {
            return "Sent ✓";
        }
        String first = shortenDisplayName(receipts.get(0).label());
        if (receipts.size() == SINGLE_RECEIPT)
        {
            return "Read by " + first;
        }
        return "Read by " + first + " +" + (receipts.size() - 1);
    }

    static String receiptTooltipText(List<ReceiptSummary> receipts)
    {
        if (receipts == null || receipts.isEmpty())
        {
            return "";
        }
        StringBuilder text = new StringBuilder("Read by ");
        int shown = Math.min(receipts.size(), MAX_TOOLTIP_RECEIPTS);
        for (int index = 0; index < shown; index++)
        {
            if (index > 0)
            {
                text.append(", ");
            }
            ReceiptSummary receipt = receipts.get(index);
            text.append(shortenDisplayName(receipt.label()));
            if (receipt.timestampMs() > 0)
            {
                text.append(" (")
                    .append(TIME_FORMAT.format(Instant.ofEpochMilli(receipt.timestampMs())))
                    .append(')');
            }
        }
        if (receipts.size() > shown)
        {
            text.append(" +").append(receipts.size() - shown).append(" more");
        }
        return text.toString();
    }

    private static String shortenDisplayName(String name)
    {
        String safe = name == null ? "" : name.trim();
        if (safe.length() <= MAX_RECEIPT_NAME_CHARS)
        {
            return safe;
        }
        return safe.substring(0, MAX_RECEIPT_NAME_CHARS - 1) + "…";
    }

    private void addLocationChip(RoundedPanel bubble, TimelineEntry entry, boolean own)
    {
        double latitude = entry.locationLat();
        double longitude = entry.locationLon();
        double accuracy = entry.locationAccuracy() == null ? 0.0 : entry.locationAccuracy();
        String text = "📍 " + formatCoordinate(latitude) + ", " + formatCoordinate(longitude);
        if (accuracy > MIN_ACCURACY_DISPLAY)
        {
            text += String.format(Locale.ROOT, "  ±%.0f m", accuracy);
        }
        JButton location = new JButton(text);
        UiPalette.styleSecondaryButton(location, palette);
        location.setBackground(own ? palette.ownBubble : palette.otherBubble);
        location.setForeground(own ? palette.ownBubbleText : palette.otherBubbleText);
        location.setAlignmentX(Component.LEFT_ALIGNMENT);
        location.setToolTipText("Show this message position on the map");
        location.addActionListener(event ->
        {
            if (locationActionHandler != null)
            {
                locationActionHandler.accept(new LocationFix(latitude, longitude, accuracy));
            }
        });
        bubble.add(Box.createVerticalStrut(4));
        bubble.add(location);
    }

    private void addReactionControls(RoundedPanel bubble, TimelineEntry entry)
    {
        List<ReactionSummary> reactions = entry.reactions();
        if (reactions.isEmpty() && entry.itemId() == null)
        {
            return;
        }
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (ReactionSummary reaction : reactions)
        {
            if (reaction == null || reaction.key() == null || reaction.key().isEmpty())
            {
                continue;
            }
            JButton chip = new JButton(displayReactionKey(reaction.key()) + " " + reaction.count());
            styleReactionButton(chip, reaction.own());
            chip.setToolTipText(reaction.own()
                ? "Remove your " + reaction.key() + " reaction"
                : "React with " + reaction.key());
            chip.addActionListener(event -> toggleReaction(entry, reaction.key()));
            row.add(chip);
        }
        JButton add = new JButton("React");
        styleReactionButton(add, false);
        add.setToolTipText("Add a reaction");
        add.addActionListener(event -> showReactionPicker(add, entry));
        row.add(add);
        bubble.add(Box.createVerticalStrut(4));
        bubble.add(row);
    }

    private void styleReactionButton(JButton button, boolean own)
    {
        UiPalette.styleSecondaryButton(button, palette);
        button.setFont(button.getFont().deriveFont(Font.PLAIN, 11f));
        button.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(own ? palette.accent : palette.border),
            BorderFactory.createEmptyBorder(2, 6, 2, 6)));
        if (own)
        {
            button.setBackground(palette.selected);
        }
    }

    private static String displayReactionKey(String key)
    {
        int count = key.codePointCount(0, key.length());
        if (count <= MAX_REACTION_LABEL_CHARS)
        {
            return key;
        }
        int end = key.offsetByCodePoints(0, MAX_REACTION_LABEL_CHARS);
        return key.substring(0, end) + "…";
    }

    private void showReactionPicker(JButton anchor, TimelineEntry entry)
    {
        javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu();
        for (String key : List.of("👍", "❤️", "😂", "😮", "😢", "🎉", "🙏", "👀"))
        {
            javax.swing.JMenuItem item = new javax.swing.JMenuItem(key);
            item.addActionListener(event -> toggleReaction(entry, key));
            menu.add(item);
        }
        menu.addSeparator();
        javax.swing.JMenuItem custom = new javax.swing.JMenuItem("Custom…");
        custom.addActionListener(event ->
        {
            String value = (String) javax.swing.JOptionPane.showInputDialog(
                this,
                "Reaction (emoji or short text):",
                "React",
                javax.swing.JOptionPane.QUESTION_MESSAGE,
                null,
                null,
                "👍");
            if (value != null && !value.isBlank())
            {
                toggleReaction(entry, value.trim());
            }
        });
        menu.add(custom);
        menu.show(anchor, 0, anchor.getHeight());
    }

    private void toggleReaction(TimelineEntry entry, String key)
    {
        if (controller != null && selectedRoomId != null && entry.itemId() != null)
        {
            controller.toggleReaction(selectedRoomId, entry.itemId(), key);
        }
    }

    private static String formatCoordinate(double value)
    {
        String formatted = String.format(Locale.ROOT, "%.6f", value)
            .replaceAll("0+$", "")
            .replaceAll("\\.$", "");
        return "-0".equals(formatted) ? "0" : formatted;
    }

    private static boolean isMapItemEntry(TimelineEntry entry)
    {
        return entry.cotAvailable() && "location".equals(entry.kind());
    }

    private void addMapItemContent(
        RoundedPanel bubble,
        TimelineEntry entry,
        Color foreground,
        boolean own,
        Color linkColor)
    {
        Color metaColor = own ? new Color(0xC7DEF5) : palette.muted;
        String title = entry.body() == null || entry.body().isBlank()
            ? "Shared map item" : entry.body();
        bubble.add(bubbleText(title, foreground, linkColor));
        JTextArea meta = bubbleText("Matrix map item", metaColor);
        meta.setFont(meta.getFont().deriveFont(11f));
        bubble.add(meta);
        bubble.add(Box.createVerticalStrut(4));
        JButton open = new JButton(own ? "Show on map" : "On map");
        UiPalette.styleSecondaryButton(open, palette);
        open.setAlignmentX(Component.LEFT_ALIGNMENT);
        open.addActionListener(event ->
        {
            if (mapImportHandler != null && selectedRoomId != null)
            {
                mapImportHandler.accept(selectedRoomId, entry);
            }
            else
            {
                setNotice("Map import is unavailable");
            }
        });
        bubble.add(open);
    }

    private boolean isMediaEntry(TimelineEntry entry)
    {
        if (!entry.mediaAvailable() || entry.kind() == null)
        {
            return false;
        }
        return switch (entry.kind())
        {
            case "image", "file", "audio", "video" -> true;
            default -> false;
        };
    }

    private void addMediaContent(
        RoundedPanel bubble,
        TimelineEntry entry,
        Color foreground,
        boolean own,
        Color linkColor)
    {
        Color metaColor = own ? new Color(0xC7DEF5) : palette.muted;
        String kind = entry.kind();
        String fileName = safeFileName(entry);
        if (KIND_IMAGE.equals(kind) && controller != null && selectedRoomId != null)
        {
            String key = mediaKey(selectedRoomId, entry.itemId());
            Image preview = mediaImages.get(key);
            if (preview != null)
            {
                JLabel imageLabel = new JLabel(new ImageIcon(preview));
                imageLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
                bubble.add(imageLabel);
                bubble.add(Box.createVerticalStrut(4));
            }
            else if (mediaFailures.contains(key))
            {
                JTextArea unavailable = bubbleText("Image preview unavailable", metaColor);
                unavailable.setFont(unavailable.getFont().deriveFont(12f));
                bubble.add(unavailable);
                bubble.add(Box.createVerticalStrut(3));
            }
            else
            {
                controller.loadMediaThumbnail(selectedRoomId, entry.itemId());
                JTextArea loading = bubbleText("Loading image preview…", metaColor);
                loading.setFont(loading.getFont().deriveFont(12f));
                bubble.add(loading);
                bubble.add(Box.createVerticalStrut(3));
            }
        }

        JTextArea name = bubbleText(fileName, foreground);
        name.setFont(name.getFont().deriveFont(Font.BOLD, 13f));
        bubble.add(name);
        String meta = mediaMeta(entry);
        if (!meta.isBlank())
        {
            JTextArea metaArea = bubbleText(meta, metaColor);
            metaArea.setFont(metaArea.getFont().deriveFont(11f));
            bubble.add(metaArea);
        }
        String caption = entry.body() == null ? "" : entry.body();
        if (!caption.isBlank() && !caption.equals(entry.fileName()) && !caption.equals(fileName))
        {
            bubble.add(Box.createVerticalStrut(3));
            bubble.add(richText(entry.formattedBody(), caption, foreground, linkColor));
        }
        JButton save = new JButton("Save");
        UiPalette.styleSecondaryButton(save, palette);
        JButton open = new JButton("Open");
        UiPalette.styleSecondaryButton(open, palette);
        open.setToolTipText("Download and open with the system application");
        save.addActionListener(event -> saveAttachment(entry));
        open.addActionListener(event -> openAttachment(entry));
        JPanel mediaActions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        mediaActions.setOpaque(false);
        mediaActions.setAlignmentX(Component.LEFT_ALIGNMENT);
        mediaActions.add(save);
        mediaActions.add(open);
        bubble.add(Box.createVerticalStrut(4));
        bubble.add(mediaActions);
    }

    private void openAttachment(TimelineEntry entry)
    {
        if (controller == null || selectedRoomId == null)
        {
            return;
        }
        int choice = javax.swing.JOptionPane.showConfirmDialog(
            this,
            "Open “" + safeFileName(entry) + "” with the system application?",
            "Open attachment",
            javax.swing.JOptionPane.YES_NO_OPTION,
            javax.swing.JOptionPane.QUESTION_MESSAGE);
        if (choice == javax.swing.JOptionPane.YES_OPTION)
        {
            controller.openAttachment(selectedRoomId, entry.itemId(), defaultFileName(entry));
        }
    }

    private void saveAttachment(TimelineEntry entry)
    {
        if (controller == null || selectedRoomId == null)
        {
            return;
        }
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save attachment");
        chooser.setSelectedFile(new File(defaultFileName(entry)));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION)
        {
            return;
        }
        File target = chooser.getSelectedFile();
        if (target == null)
        {
            return;
        }
        if (target.exists())
        {
            int choice = javax.swing.JOptionPane.showConfirmDialog(
                this,
                "Replace the existing file?",
                "Save attachment",
                javax.swing.JOptionPane.YES_NO_OPTION,
                javax.swing.JOptionPane.WARNING_MESSAGE);
            if (choice != javax.swing.JOptionPane.YES_OPTION)
            {
                return;
            }
        }
        controller.saveAttachment(selectedRoomId, entry.itemId(), target.toPath());
    }

    private static String mediaKey(String roomId, String itemId)
    {
        return roomId + "\n" + itemId;
    }

    private static String safeFileName(TimelineEntry entry)
    {
        String name = entry.fileName();
        if (name == null || name.isBlank())
        {
            name = entry.body();
        }
        if (name == null || name.isBlank())
        {
            name = entry.kind() == null ? "attachment" : entry.kind();
        }
        StringBuilder cleaned = new StringBuilder();
        name.codePoints()
            .filter(codePoint -> !Character.isISOControl(codePoint))
            .limit(160)
            .forEach(cleaned::appendCodePoint);
        String result = cleaned.toString().trim();
        return result.isBlank() ? "attachment" : result;
    }

    private static String defaultFileName(TimelineEntry entry)
    {
        String name = safeFileName(entry).replace('/', '_').replace('\\', '_').replace(':', '_');
        return name.isBlank() ? "attachment" : name;
    }

    private static String mediaMeta(TimelineEntry entry)
    {
        StringBuilder meta = new StringBuilder();
        String kind = entry.kind();
        String label = switch (kind == null ? "" : kind)
        {
            case KIND_IMAGE -> "Image";
            case "audio" -> "Audio";
            case "video" -> "Video";
            default -> "File";
        };
        meta.append(label);
        String mimeType = entry.mimeType();
        if (mimeType != null && !mimeType.isBlank())
        {
            StringBuilder cleaned = new StringBuilder();
            mimeType.codePoints()
                .filter(codePoint -> !Character.isISOControl(codePoint))
                .limit(80)
                .forEach(cleaned::appendCodePoint);
            meta.append(META_SEPARATOR).append(cleaned);
        }
        if (entry.mediaSize() > 0)
        {
            meta.append(META_SEPARATOR).append(formatSize(entry.mediaSize()));
        }
        return meta.toString();
    }

    private static String formatSize(long bytes)
    {
        if (bytes < BYTES_PER_KIB)
        {
            return bytes + " B";
        }
        if (bytes < BYTES_PER_MIB)
        {
            return String.format(Locale.ROOT, "%.1f KB", bytes / (double) BYTES_PER_KIB);
        }
        if (bytes < BYTES_PER_GIB)
        {
            return String.format(Locale.ROOT, "%.1f MB", bytes / (double) BYTES_PER_MIB);
        }
        return String.format(Locale.ROOT, "%.1f GB", bytes / (double) BYTES_PER_GIB);
    }

    private JTextArea bubbleText(String value, Color foreground)
    {
        JTextArea text = new JTextArea(value == null ? "" : value);
        text.setEditable(false);
        text.setOpaque(false);
        text.setForeground(foreground);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setBorder(BorderFactory.createEmptyBorder());
        text.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        text.setAlignmentX(Component.LEFT_ALIGNMENT);
        int longest = 0;
        for (String line : text.getText().split("\\n", -1))
        {
            longest = Math.max(longest, text.getFontMetrics(text.getFont()).stringWidth(line));
        }
        int width = text.getText().contains("\n")
            ? BUBBLE_WIDTH
            : Math.min(BUBBLE_WIDTH, Math.max(36, longest + 6));
        text.setSize(new Dimension(width, Short.MAX_VALUE));
        Dimension preferred = text.getPreferredSize();
        text.setPreferredSize(new Dimension(width, Math.max(18, preferred.height)));
        text.setMinimumSize(new Dimension(30, 18));
        return text;
    }

    private RichTextView bubbleText(String value, Color foreground, Color linkColor)
    {
        return richText(null, value, foreground, linkColor);
    }

    private RichTextView messageBody(TimelineEntry entry, Color foreground, Color linkColor)
    {
        String kind = entry.kind() == null ? "" : entry.kind();
        boolean supportsHtml = "text".equals(kind) || "notice".equals(kind) || "emote".equals(kind);
        String plain = formatBody(entry);
        if (supportsHtml && entry.formattedBody() != null && !entry.formattedBody().isBlank())
        {
            List<RichTextParser.Span> spans = RichTextParser.parseHtml(entry.formattedBody());
            if ("emote".equals(kind) && !spans.isEmpty())
            {
                List<RichTextParser.Span> prefixed = new ArrayList<>(spans.size() + 1);
                prefixed.add(new RichTextParser.Span(
                    "* ", false, true, false, false, false, null));
                prefixed.addAll(spans);
                spans = prefixed;
            }
            if (!spans.isEmpty())
            {
                return new RichTextView(
                    spans, bubbleFont(), foreground, linkColor, palette.codeText,
                    BUBBLE_WIDTH, this::openLink);
            }
        }
        return richText(null, plain, foreground, linkColor);
    }

    private RichTextView richText(
        String formattedHtml, String plain, Color foreground, Color linkColor)
    {
        List<RichTextParser.Span> spans = RichTextParser.forMessage(plain, formattedHtml);
        return new RichTextView(
            spans, bubbleFont(), foreground, linkColor, palette.codeText,
            BUBBLE_WIDTH, this::openLink);
    }

    private static Font bubbleFont()
    {
        return new Font(Font.SANS_SERIF, Font.PLAIN, 14);
    }

    private void openLink(String href)
    {
        try
        {
            BrowserLauncher.openUrl(href);
        }
        catch (IOException | RuntimeException e)
        {
            setNotice("Could not open link: "
                + (e.getMessage() == null ? "browser launch failed" : e.getMessage()));
        }
    }

    private static String formatBody(TimelineEntry entry)
    {
        String body = entry.body() == null ? "" : entry.body();
        String kind = entry.kind() == null ? "unsupported" : entry.kind();
        return switch (kind)
        {
            case "text", "notice", "system", "redacted", "undecryptable" -> body;
            case "emote" -> "* " + body;
            case KIND_IMAGE -> "[image] " + body;
            case "file" -> "[file] " + body;
            case "audio" -> "[audio] " + body;
            case "video" -> "[video] " + body;
            case "location" -> "[location] " + body;
            case "live_location" -> body.isBlank() ? "Live location" : "Live location · " + body;
            default -> "[" + kind + "] " + body;
        };
    }

    private static String roomSubtitle(RoomSummary room)
    {
        String kind;
        if (MEMBERSHIP_INVITED.equals(room.membership()))
        {
            kind = "Invitation";
        }
        else if (room.direct())
        {
            kind = "Direct message";
        }
        else
        {
            kind = "Room";
        }
        return kind + META_SEPARATOR + (room.encrypted() ? "End-to-end encrypted" : "Not encrypted");
    }

    private static String timeLabel(Long timestamp)
    {
        if (timestamp == null || timestamp <= 0)
        {
            return "";
        }
        Instant instant = Instant.ofEpochMilli(timestamp);
        LocalDate day = instant.atZone(ZoneId.systemDefault()).toLocalDate();
        if (day.equals(LocalDate.now()))
        {
            return TIME_FORMAT.format(instant);
        }
        return SHORT_DATE.format(instant);
    }

    @Override
    public void removeNotify()
    {
        noticeTimer.stop();
        if (securityDialog != null)
        {
            securityDialog.dispose();
            securityDialog = null;
        }
        super.removeNotify();
    }

    private final class RoomCellRenderer implements ListCellRenderer<RoomSummary>
    {
        @Override
        public Component getListCellRendererComponent(
            JList<? extends RoomSummary> list,
            RoomSummary room,
            int index,
            boolean isSelected,
            boolean cellHasFocus)
        {
            JPanel cell = new JPanel(new BorderLayout(10, 0));
            cell.setOpaque(true);
            cell.setBackground(isSelected ? palette.selected : palette.sidebar);
            cell.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, palette.border),
                BorderFactory.createEmptyBorder(8, 8, 8, 8)));
            cell.add(
                new AvatarIcon(room.name(), palette.avatarColor(room.roomId()), 38, avatarImage(room.avatarUrl())),
                BorderLayout.WEST);

            JPanel text = new JPanel();
            text.setOpaque(false);
            text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
            long unread = Math.max(room.unreadMessages(), room.unreadNotifications());
            JLabel name = new JLabel(room.name() == null ? room.roomId() : room.name());
            name.setForeground(palette.text);
            name.setFont(name.getFont().deriveFont(unread > 0 ? Font.BOLD : Font.PLAIN, 14f));
            JLabel subtitle = new JLabel(roomSubtitle(room));
            subtitle.setForeground(palette.muted);
            subtitle.setFont(subtitle.getFont().deriveFont(11f));
            text.add(name);
            text.add(Box.createVerticalStrut(2));
            text.add(subtitle);
            cell.add(text, BorderLayout.CENTER);

            JPanel right = new JPanel();
            right.setOpaque(false);
            right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
            JLabel time = new JLabel(timeLabel(room.latestTimestampMs()));
            time.setForeground(palette.muted);
            time.setFont(time.getFont().deriveFont(10f));
            time.setAlignmentX(Component.RIGHT_ALIGNMENT);
            right.add(time);
            right.add(Box.createVerticalStrut(8));
            if (unread > 0)
            {
                JLabel badge = new JLabel(unread > 99 ? "99+" : Long.toString(unread));
                badge.setOpaque(true);
                badge.setBackground(palette.accent);
                badge.setForeground(palette.badgeText);
                badge.setFont(badge.getFont().deriveFont(Font.BOLD, 10f));
                badge.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
                badge.setAlignmentX(Component.RIGHT_ALIGNMENT);
                right.add(badge);
            }
            cell.add(right, BorderLayout.EAST);
            cell.setToolTipText(room.roomId());
            return cell;
        }
    }
}
