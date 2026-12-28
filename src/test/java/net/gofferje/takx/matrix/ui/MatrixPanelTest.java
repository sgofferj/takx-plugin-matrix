package net.gofferje.takx.matrix.ui;

import net.gofferje.takx.matrix.MatrixWorkspaceController;
import net.gofferje.takx.matrix.model.DiscoveredServer;
import net.gofferje.takx.matrix.model.RoomSummary;
import net.gofferje.takx.matrix.model.SecurityStatus;
import net.gofferje.takx.matrix.model.SessionStatus;
import net.gofferje.takx.matrix.settings.MatrixSettings;
import net.gofferje.takx.matrix.settings.OpenDefenceMode;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({
    "PMD.UnitTestContainsTooManyAsserts",
    "PMD.AvoidCatchingThrowable",
    "PMD.AvoidAccessibilityAlteration",
    "PMD.AvoidDuplicateLiterals"
})
class MatrixPanelTest
{
    @Test
    void constructorAndAllCardLayoutsAreValid() throws Exception
    {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<MatrixPanel> panelRef = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() ->
        {
            try
            {
                MatrixPanel panel = new MatrixPanel();
                assertThat(panel.currentCardName()).isEqualTo("startup");
                assertThat(panel.getMinimumSize().width).isLessThanOrEqualTo(320);
                panel.setSize(800, 600);
                CardLayout cards = (CardLayout) panel.getLayout();
                for (String card : new String[] {"startup", "login", "locked", "workspace"})
                {
                    cards.show(panel, card);
                    layoutRecursively(panel);
                }
                panelRef.set(panel);
            }
            catch (Throwable error)
            {
                failure.set(error);
            }
        });

        assertThat(failure.get()).isNull();
        assertThat(panelRef.get().getLayout()).isInstanceOf(CardLayout.class);
        assertThat(panelRef.get().getComponentCount()).isEqualTo(4);
    }

    @Test
    void loginDefaultsAreNotHardcodedAndSettingsControlOpenDefenceVisibility() throws Exception
    {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<String> connect = new AtomicReference<>();
        AtomicReference<String> oauth = new AtomicReference<>();
        AtomicReference<Boolean> hiddenOff = new AtomicReference<>();
        AtomicReference<Boolean> shownOn = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() ->
        {
            try
            {
                MatrixPanel panel = new MatrixPanel();
                connect.set(panel.connectServerText());
                oauth.set(panel.oauthServerText());
                panel.setServerDefaults("example.org", "mas.example.org");
                assertThat(panel.connectServerText()).isEqualTo("example.org");
                assertThat(panel.oauthServerText()).isEqualTo("mas.example.org");
                panel.setDiscoveredServers(List.of(
                    new DiscoveredServer(
                        "tak.gofferje.net", "gofferje.net",
                        "https://matrix.gofferje.net/", "https://mas.gofferje.net/"),
                    new DiscoveredServer(
                        "meritak.fi", "meritak.fi",
                        "https://matrix.meritak.fi/", null)));
                assertThat(panel.connectServerText()).isEqualTo("https://matrix.gofferje.net/");
                assertThat(panel.oauthServerText()).isEqualTo("https://mas.gofferje.net/");
                panel.onSettings(new MatrixSettings(OpenDefenceMode.OFF, true));
                hiddenOff.set(!panel.locationToggleVisible());
                panel.onSettings(new MatrixSettings(OpenDefenceMode.SEND_ONLY, true));
                shownOn.set(panel.locationToggleVisible());
                assertThat(panel.mainPaneAttached()).isTrue();
                panel.onSettings(new MatrixSettings(
                    OpenDefenceMode.OFF, true,
                    net.gofferje.takx.matrix.settings.InterfaceMode.TAKX));
                assertThat(panel.mainPaneAttached())
                    .as("TAKX mode shows only the room-list panel in the Matrix window")
                    .isFalse();
                panel.onSettings(new MatrixSettings(
                    OpenDefenceMode.OFF, true,
                    net.gofferje.takx.matrix.settings.InterfaceMode.ELEMENT));
                assertThat(panel.mainPaneAttached()).isTrue();
                MatrixPanel chatOnly = new MatrixPanel(true);
                assertThat(chatOnly.getMinimumSize().width).isLessThanOrEqualTo(320);
                chatOnly.onSettings(new MatrixSettings(
                    OpenDefenceMode.OFF, true,
                    net.gofferje.takx.matrix.settings.InterfaceMode.TAKX));
                assertThat(chatOnly.mainPaneAttached())
                    .as("TAKX chat-only panels always keep their chat pane")
                    .isTrue();
            }
            catch (Throwable error)
            {
                failure.set(error);
            }
        });
        assertThat(failure.get()).isNull();
        assertThat(connect.get()).isEmpty();
        assertThat(oauth.get()).isEmpty();
        assertThat(hiddenOff.get()).isTrue();
        assertThat(shownOn.get()).isTrue();
    }

    @Test
    void workspaceRendersRoomsAndAvatarsWithoutController() throws Exception
    {
        Path avatarFile = Files.createTempFile("matrix-avatar-", ".png");
        BufferedImage avatar = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = avatar.createGraphics();
        graphics.setColor(java.awt.Color.ORANGE);
        graphics.fillRect(0, 0, 16, 16);
        graphics.dispose();
        ImageIO.write(avatar, "png", avatarFile.toFile());
        try
        {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() ->
            {
                try
                {
                    MatrixPanel panel = new MatrixPanel();
                    panel.onStatus(new SessionStatus(
                        true, false, true, "@alice:gofferje.net", "DEVICE",
                        "https://matrix.gofferje.net/", "online"), null);
                    panel.onSecurity(new SecurityStatus(
                        "verified", "enabled", true, true, true, true,
                        "@alice:gofferje.net", "DEVICE", "mxc://gofferje.net/own", null));
                    panel.onRooms(new MatrixWorkspaceController.RoomList(List.of(
                        new RoomSummary(
                            "!room:gofferje.net", "Ops", "mxc://gofferje.net/room",
                            false, true, "joined", 1, 2, 1234L)), "online"), null);
                    panel.onAvatar("mxc://gofferje.net/room", avatarFile);
                    panel.onAvatar("mxc://gofferje.net/own", avatarFile);
                    panel.onLocationRule("!room:gofferje.net", true);
                    panel.onLiveLocations(List.of());
                    panel.setSize(900, 620);
                    layoutRecursively(panel);
                    BufferedImage rendered = new BufferedImage(900, 620, BufferedImage.TYPE_INT_ARGB);
                    Graphics2D panelGraphics = rendered.createGraphics();
                    panel.paint(panelGraphics);
                    panelGraphics.dispose();
                }
                catch (Throwable error)
                {
                    failure.set(error);
                }
            });
            assertThat(failure.get()).isNull();
        }
        finally
        {
            Files.deleteIfExists(avatarFile);
        }
    }

    @Test
    void timelineRendersFormattedHtmlReactionsAndLocations() throws Exception
    {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() ->
        {
            try
            {
                MatrixPanel panel = new MatrixPanel();
                panel.onStatus(new SessionStatus(
                    true, false, true, "@alice:gofferje.net", "DEVICE",
                    "https://matrix.gofferje.net/", "online"), null);
                panel.onSettings(new MatrixSettings(
                    OpenDefenceMode.FULL, true,
                    net.gofferje.takx.matrix.settings.InterfaceMode.ELEMENT, true));
                java.lang.reflect.Field roomField =
                    MatrixPanel.class.getDeclaredField("selectedRoomId");
                roomField.setAccessible(true);
                roomField.set(panel, "!room:gofferje.net");
                panel.onTimeline(new net.gofferje.takx.matrix.model.TimelineSnapshot(
                    "!room:gofferje.net",
                    List.of(
                        new net.gofferje.takx.matrix.model.TimelineEntry(
                            "item-1", "$event", "@alice:gofferje.net", "Alice",
                            1_700_000_000_000L, "text",
                            "Hello bold link",
                            "<b>Hello</b> <a href=\"https://example.org\">link</a>",
                            true, "sent", null, null, 0L, false, false,
                            60.169857, 24.938379, 5.0, 1L,
                            List.of(new net.gofferje.takx.matrix.model.ReactionSummary(
                                "👍", 2, true)))),
                    true), null);
                panel.setSize(900, 620);
                layoutRecursively(panel);
                BufferedImage rendered = new BufferedImage(900, 620, BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = rendered.createGraphics();
                panel.paint(graphics);
                graphics.dispose();
            }
            catch (Throwable error)
            {
                failure.set(error);
            }
        });
        assertThat(failure.get()).isNull();
    }

    private static void layoutRecursively(Component component)
    {
        if (component instanceof Container container)
        {
            container.doLayout();
            for (Component child : container.getComponents())
            {
                layoutRecursively(child);
            }
        }
    }
}
