package net.gofferje.takx.matrix.ui;

import net.gofferje.takx.matrix.settings.InterfaceMode;
import net.gofferje.takx.matrix.settings.MatrixSettings;
import net.gofferje.takx.matrix.settings.OpenDefenceMode;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.util.function.Consumer;

/** Modal settings dialog for Matrix workspace preferences. */
public final class MatrixSettingsDialog extends JDialog
{
    private final JComboBox<InterfaceMode> interfaceMode;
    private final JComboBox<OpenDefenceMode> odMode;
    private final JCheckBox odAllowOtherServers;
    private final JCheckBox notifications;

    public MatrixSettingsDialog(
        Window owner,
        UiPalette palette,
        MatrixSettings current,
        Consumer<MatrixSettings> onSave)
    {
        super(owner, "Matrix Settings", ModalityType.APPLICATION_MODAL);
        MatrixSettings safe = current == null ? MatrixSettings.DEFAULTS : current;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(500, 400));

        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBackground(palette.window);
        content.setBorder(BorderFactory.createEmptyBorder(16, 16, 14, 16));
        setContentPane(content);

        JLabel title = new JLabel("Matrix Settings");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 20f));
        title.setForeground(palette.text);
        content.add(title, BorderLayout.NORTH);

        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setOpaque(false);

        JLabel interfaceLabel = new JLabel("Interface mode");
        interfaceLabel.setForeground(palette.text);
        interfaceLabel.setFont(interfaceLabel.getFont().deriveFont(Font.BOLD, 13f));
        interfaceLabel.setAlignmentX(LEFT_ALIGNMENT);
        form.add(interfaceLabel);
        form.add(Box.createVerticalStrut(4));
        interfaceMode = new JComboBox<>(new DefaultComboBoxModel<>(InterfaceMode.values()));
        interfaceMode.setSelectedItem(safe.interfaceMode());
        interfaceMode.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        interfaceMode.setAlignmentX(LEFT_ALIGNMENT);
        form.add(interfaceMode);
        form.add(Box.createVerticalStrut(6));
        JLabel interfaceNote = new JLabel(
            "<html><b>Element</b> uses one combined room-list and chat workspace. "
                + "<b>TAKX</b> keeps the room list in one panel and opens each chat in its own "
                + "window so several chats can stay open at once.</html>");
        interfaceNote.setForeground(palette.muted);
        interfaceNote.setFont(interfaceNote.getFont().deriveFont(11f));
        interfaceNote.setAlignmentX(LEFT_ALIGNMENT);
        form.add(interfaceNote);
        form.add(Box.createVerticalStrut(18));

        JLabel odLabel = new JLabel("OpenDefence Matrix compatibility");
        odLabel.setForeground(palette.text);
        odLabel.setFont(odLabel.getFont().deriveFont(Font.BOLD, 13f));
        odLabel.setAlignmentX(LEFT_ALIGNMENT);
        form.add(odLabel);
        form.add(Box.createVerticalStrut(4));

        odMode = new JComboBox<>(new DefaultComboBoxModel<>(OpenDefenceMode.values()));
        odMode.setSelectedItem(safe.openDefenceMode());
        odMode.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        odMode.setAlignmentX(LEFT_ALIGNMENT);
        form.add(odMode);
        form.add(Box.createVerticalStrut(6));

        JLabel odNote = new JLabel(
            "<html>Controls ODMatrix tactical extensions: map-item sharing and import, "
                + "position metadata on messages, and live-location markers. "
                + "Off disables every OpenDefence feature and is the default.</html>");
        odNote.setForeground(palette.muted);
        odNote.setFont(odNote.getFont().deriveFont(11f));
        odNote.setAlignmentX(LEFT_ALIGNMENT);
        form.add(odNote);
        form.add(Box.createVerticalStrut(10));

        odAllowOtherServers = new JCheckBox(
            "Safety override: allow OpenDefence features with users on other servers",
            safe.odAllowOtherServers());
        odAllowOtherServers.setOpaque(false);
        odAllowOtherServers.setForeground(palette.text);
        odAllowOtherServers.setAlignmentX(LEFT_ALIGNMENT);
        odAllowOtherServers.setToolTipText(
            "Off by default. OpenDefence map items, location metadata and live locations "
                + "normally stay within members on your own Matrix homeserver.");
        form.add(odAllowOtherServers);
        form.add(Box.createVerticalStrut(4));
        JLabel overrideNote = new JLabel(
            "<html>Disabled by default so tactical OpenDefence data cannot cross to users on "
                + "other Matrix homeservers through room membership or federation. Enable only "
                + "when you explicitly trust every member in those rooms.</html>");
        overrideNote.setForeground(palette.muted);
        overrideNote.setFont(overrideNote.getFont().deriveFont(11f));
        overrideNote.setAlignmentX(LEFT_ALIGNMENT);
        form.add(overrideNote);
        form.add(Box.createVerticalStrut(18));

        notifications = new JCheckBox(
            "Show a TAKX notification for new messages in other rooms",
            safe.notifyNewMessages());
        notifications.setOpaque(false);
        notifications.setForeground(palette.text);
        notifications.setAlignmentX(LEFT_ALIGNMENT);
        form.add(notifications);

        content.add(form, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.setOpaque(false);
        JButton cancel = new JButton("Cancel");
        JButton save = new JButton("Save");
        UiPalette.styleSecondaryButton(cancel, palette);
        UiPalette.stylePrimaryButton(save, palette);
        cancel.addActionListener(event -> dispose());
        save.addActionListener(event ->
        {
            OpenDefenceMode selected = (OpenDefenceMode) odMode.getSelectedItem();
            InterfaceMode selectedInterface = (InterfaceMode) interfaceMode.getSelectedItem();
            MatrixSettings updated = new MatrixSettings(
                selected == null ? OpenDefenceMode.OFF : selected,
                notifications.isSelected(),
                selectedInterface == null ? InterfaceMode.ELEMENT : selectedInterface,
                odAllowOtherServers.isSelected());
            dispose();
            if (onSave != null)
            {
                onSave.accept(updated);
            }
        });
        buttons.add(cancel);
        buttons.add(save);
        content.add(buttons, BorderLayout.SOUTH);

        pack();
        setLocationRelativeTo(owner);
    }

    public OpenDefenceMode selectedMode()
    {
        Object selected = odMode.getSelectedItem();
        return selected instanceof OpenDefenceMode mode ? mode : OpenDefenceMode.OFF;
    }
}
