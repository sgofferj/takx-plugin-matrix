package net.gofferje.takx.matrix.ui;

import net.gofferje.takx.matrix.MatrixWorkspaceController;
import net.gofferje.takx.matrix.model.EmojiItem;
import net.gofferje.takx.matrix.model.SecurityStatus;
import net.gofferje.takx.matrix.model.VerificationFlow;

import javax.swing.BorderFactory;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Window;
import java.util.Arrays;
import java.util.List;

@SuppressWarnings({
    "PMD.CognitiveComplexity",
    "PMD.GodClass",
    "PMD.NonSerializableClass"
})
final class SecurityDialog extends JDialog
{
    private static final String UNKNOWN_VALUE = "unknown";

    private final MatrixWorkspaceController controller;
    private final UiPalette palette;

    private final JLabel deviceLabel = new JLabel(" ");
    private final JLabel verificationLabel = new JLabel(" ");
    private final JLabel recoveryLabel = new JLabel(" ");
    private final JLabel decimalsLabel = new JLabel(" ");
    private final JTextArea flowMessage = textArea(2, false);
    private final JPanel emojiGrid = new JPanel(new GridLayout(0, 4, 8, 8));
    private final JTextArea generatedKeyArea = textArea(3, false);
    private final JLabel generatedKeyLabel = new JLabel(
        "Save this recovery key now. It will not be shown again:");
    private final JPasswordField recoveryKeyField = new JPasswordField(36);

    private final JButton startButton = new JButton("Verify with another device");
    private final JButton acceptButton = new JButton("Accept verification");
    private final JButton confirmButton = new JButton("Codes match");
    private final JButton rejectButton = new JButton("Codes do not match");
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton resetButton = new JButton("Done");
    private final JButton enableRecoveryButton = new JButton("Enable recovery and key backup");
    private final JButton restoreButton = new JButton("Restore from recovery key");

    private SecurityStatus status;

    SecurityDialog(Window owner, MatrixWorkspaceController controller, UiPalette palette)
    {
        super(owner, "Encryption and Device Verification", ModalityType.MODELESS);
        this.controller = controller;
        this.palette = palette;
        setDefaultCloseOperation(HIDE_ON_CLOSE);
        setMinimumSize(new Dimension(560, 560));
        setModalityType(ModalityType.MODELESS);
        buildUi();
    }

    private void buildUi()
    {
        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBackground(palette.window);
        content.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        setContentPane(content);

        JLabel title = new JLabel("Encryption & device verification");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 20f));
        title.setForeground(palette.text);
        content.add(title, BorderLayout.NORTH);

        JPanel sections = new JPanel();
        sections.setLayout(new javax.swing.BoxLayout(sections, javax.swing.BoxLayout.Y_AXIS));
        sections.setOpaque(false);
        sections.add(buildVerificationSection());
        sections.add(javax.swing.Box.createVerticalStrut(12));
        sections.add(buildRecoverySection());
        JScrollPane scroll = new JScrollPane(sections);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(palette.window);
        content.add(scroll, BorderLayout.CENTER);

        JButton closeButton = new JButton("Close");
        UiPalette.styleSecondaryButton(closeButton, palette);
        closeButton.addActionListener(event -> setVisible(false));
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        footer.setOpaque(false);
        footer.add(closeButton);
        content.add(footer, BorderLayout.SOUTH);

        styleSectionLabels();
        wireActions();
    }

    private JPanel buildVerificationSection()
    {
        JPanel panel = sectionPanel();
        JLabel heading = heading("Device verification");
        panel.add(heading, BorderLayout.NORTH);

        JPanel body = new JPanel(new BorderLayout(0, 8));
        body.setOpaque(false);
        JPanel info = new JPanel();
        info.setLayout(new javax.swing.BoxLayout(info, javax.swing.BoxLayout.Y_AXIS));
        info.setOpaque(false);
        info.add(deviceLabel);
        info.add(verificationLabel);
        info.add(javax.swing.Box.createVerticalStrut(6));
        flowMessage.setAlignmentX(LEFT_ALIGNMENT);
        emojiGrid.setOpaque(false);
        emojiGrid.setAlignmentX(LEFT_ALIGNMENT);
        emojiGrid.setVisible(false);
        decimalsLabel.setAlignmentX(LEFT_ALIGNMENT);
        info.add(flowMessage);
        info.add(javax.swing.Box.createVerticalStrut(4));
        info.add(emojiGrid);
        info.add(decimalsLabel);
        body.add(info, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.setOpaque(false);
        UiPalette.stylePrimaryButton(startButton, palette);
        UiPalette.stylePrimaryButton(acceptButton, palette);
        UiPalette.stylePrimaryButton(confirmButton, palette);
        UiPalette.styleSecondaryButton(rejectButton, palette);
        UiPalette.styleSecondaryButton(cancelButton, palette);
        UiPalette.styleSecondaryButton(resetButton, palette);
        buttons.add(startButton);
        buttons.add(acceptButton);
        buttons.add(confirmButton);
        buttons.add(rejectButton);
        buttons.add(cancelButton);
        buttons.add(resetButton);
        body.add(buttons, BorderLayout.SOUTH);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildRecoverySection()
    {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setBackground(palette.surfaceAlt);
        panel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(palette.border),
            BorderFactory.createEmptyBorder(12, 12, 12, 12)));
        JLabel heading = heading("Encryption recovery and key backup");
        panel.add(heading, BorderLayout.NORTH);

        JPanel body = new JPanel();
        body.setLayout(new javax.swing.BoxLayout(body, javax.swing.BoxLayout.Y_AXIS));
        body.setOpaque(false);
        body.add(recoveryLabel);
        body.add(javax.swing.Box.createVerticalStrut(8));

        JPanel enableRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        enableRow.setOpaque(false);
        UiPalette.stylePrimaryButton(enableRecoveryButton, palette);
        enableRow.add(enableRecoveryButton);
        body.add(enableRow);
        body.add(javax.swing.Box.createVerticalStrut(10));

        JLabel restoreLabel = new JLabel("Or restore encryption from another device's recovery key:");
        restoreLabel.setForeground(palette.muted);
        restoreLabel.setAlignmentX(LEFT_ALIGNMENT);
        body.add(restoreLabel);
        body.add(javax.swing.Box.createVerticalStrut(4));

        recoveryKeyField.setAlignmentX(LEFT_ALIGNMENT);
        UiPalette.styleField(recoveryKeyField, palette);
        recoveryKeyField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        body.add(recoveryKeyField);
        body.add(javax.swing.Box.createVerticalStrut(6));

        JPanel restoreRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        restoreRow.setOpaque(false);
        UiPalette.styleSecondaryButton(restoreButton, palette);
        restoreRow.add(restoreButton);
        body.add(restoreRow);
        body.add(javax.swing.Box.createVerticalStrut(10));

        generatedKeyLabel.setForeground(palette.warning);
        generatedKeyLabel.setAlignmentX(LEFT_ALIGNMENT);
        body.add(generatedKeyLabel);
        body.add(javax.swing.Box.createVerticalStrut(4));
        generatedKeyArea.setFont(new Font(Font.MONOSPACED, Font.BOLD, 15));
        generatedKeyArea.setAlignmentX(LEFT_ALIGNMENT);
        JScrollPane keyScroll = new JScrollPane(generatedKeyArea);
        keyScroll.setAlignmentX(LEFT_ALIGNMENT);
        keyScroll.setPreferredSize(new Dimension(100, 74));
        keyScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 74));
        body.add(keyScroll);
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    private JPanel sectionPanel()
    {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setBackground(palette.surfaceAlt);
        panel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(palette.border),
            BorderFactory.createEmptyBorder(12, 12, 12, 12)));
        return panel;
    }

    private JLabel heading(String text)
    {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD, 15f));
        label.setForeground(palette.text);
        return label;
    }

    private JTextArea textArea(int rows, boolean editable)
    {
        JTextArea area = new JTextArea(rows, 34);
        area.setEditable(editable);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        area.setBorder(BorderFactory.createEmptyBorder());
        return area;
    }

    private void styleSectionLabels()
    {
        for (JLabel label : List.of(deviceLabel, verificationLabel, recoveryLabel, decimalsLabel))
        {
            label.setForeground(palette.text);
        }
        flowMessage.setForeground(palette.muted);
        generatedKeyArea.setForeground(palette.text);
        generatedKeyArea.setBackground(palette.surface);
        generatedKeyArea.setOpaque(true);
        generatedKeyArea.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
    }

    private void wireActions()
    {
        startButton.addActionListener(event -> controller.startVerification());
        acceptButton.addActionListener(event -> controller.acceptVerification(flowId()));
        confirmButton.addActionListener(event -> controller.confirmVerification(flowId(), true));
        rejectButton.addActionListener(event -> controller.confirmVerification(flowId(), false));
        cancelButton.addActionListener(event -> controller.cancelVerification());
        resetButton.addActionListener(event -> controller.resetVerification());
        enableRecoveryButton.addActionListener(event -> controller.enableRecovery());
        restoreButton.addActionListener(event ->
        {
            char[] chars = recoveryKeyField.getPassword();
            String key = new String(chars);
            Arrays.fill(chars, '\0');
            recoveryKeyField.setText("");
            if (!key.isBlank())
            {
                controller.recoverWithKey(key);
            }
        });
    }

    private String flowId()
    {
        return status == null || status.flow() == null ? null : status.flow().flowId();
    }

    void updateStatus(SecurityStatus updated)
    {
        SwingUi.onEdt(() -> applyStatus(updated));
    }

    void showRecoveryKey(String recoveryKey)
    {
        SwingUi.onEdt(() ->
        {
            String key = recoveryKey == null ? "" : recoveryKey;
            generatedKeyLabel.setVisible(!key.isBlank());
            generatedKeyArea.setVisible(!key.isBlank());
            generatedKeyArea.setText(key);
            generatedKeyArea.setCaretPosition(0);
            revalidate();
            repaint();
        });
    }

    private void applyStatus(SecurityStatus updated)
    {
        this.status = updated;
        if (updated == null)
        {
            deviceLabel.setText("Device: not signed in");
            verificationLabel.setText("Verification: " + UNKNOWN_VALUE);
            recoveryLabel.setText("Recovery: " + UNKNOWN_VALUE);
            flowMessage.setText(" ");
            updateEmojiGrid(List.of());
            decimalsLabel.setText(" ");
            setFlowActions(false, false, false, false, false, false);
            enableRecoveryButton.setVisible(false);
            restoreButton.setEnabled(false);
            recoveryKeyField.setEnabled(false);
            return;
        }
        boolean secured = verificationSecured(updated);
        deviceLabel.setText("This device: " + safe(updated.deviceId(), UNKNOWN_VALUE)
            + (updated.crossSigningReady() ? "  ·  cross-signing ready" : ""));
        verificationLabel.setText("Verification: " + humanVerification(updated.verificationState()));
        verificationLabel.setForeground(secured ? palette.success : palette.warning);
        recoveryLabel.setText("Recovery/backup: " + humanRecovery(updated.recoveryState()));
        recoveryLabel.setForeground(updated.recoveryEnabled() ? palette.success : palette.warning);

        VerificationFlow flow = updated.flow();
        if (flow == null)
        {
            flowMessage.setText(secured
                ? "This device is verified and cross-signing is ready."
                : "Start verification here, then accept the request on another Matrix device signed in to this account.");
            updateEmojiGrid(List.of());
            decimalsLabel.setText(" ");
            setFlowActions(canOfferStart(updated, null), false, false, false, false, false);
        }
        else
        {
            flowMessage.setText(safe(flow.message(), "Verification: " + flow.state()));
            updateEmojiGrid(flow.emojis());
            if (flow.decimals() != null && flow.decimals().size() == 3)
            {
                decimalsLabel.setText("Numbers: " + flow.decimals().get(0) + "  "
                    + flow.decimals().get(1) + "  " + flow.decimals().get(2));
            }
            else
            {
                decimalsLabel.setText(" ");
            }
            boolean active = !"done".equals(flow.state()) && !"cancelled".equals(flow.state());
            boolean offerStart = canOfferStart(updated, flow);
            boolean accept = flow.canAccept() && !secured;
            boolean confirm = flow.canConfirm() && !secured;
            setFlowActions(
                offerStart,
                accept,
                confirm,
                confirm,
                active,
                !active);
        }

        boolean canRestore = !updated.recoveryEnabled();
        recoveryKeyField.setEnabled(canRestore);
        restoreButton.setEnabled(canRestore);
        recoveryKeyField.setVisible(canRestore);
        restoreButton.setVisible(canRestore);
        enableRecoveryButton.setVisible("disabled".equals(updated.recoveryState())
            || UNKNOWN_VALUE.equals(updated.recoveryState()));
        revalidate();
        repaint();
    }

    private void updateEmojiGrid(List<EmojiItem> emojis)
    {
        emojiGrid.removeAll();
        if (emojis == null || emojis.isEmpty())
        {
            emojiGrid.setVisible(false);
            emojiGrid.revalidate();
            emojiGrid.repaint();
            return;
        }
        for (int index = 0; index < emojis.size(); index++)
        {
            emojiGrid.add(emojiCell(index, emojis.get(index)));
        }
        int rows = (emojis.size() + 3) / 4;
        emojiGrid.setMaximumSize(new Dimension(Integer.MAX_VALUE, rows * 82 + 8));
        emojiGrid.setVisible(true);
        emojiGrid.revalidate();
        emojiGrid.repaint();
    }

    private JPanel emojiCell(int index, EmojiItem item)
    {
        JPanel cell = new JPanel();
        cell.setOpaque(false);
        cell.setLayout(new javax.swing.BoxLayout(cell, javax.swing.BoxLayout.Y_AXIS));

        JLabel iconLabel = new JLabel();
        ImageIcon icon = EmojiImages.icon(item.symbol(), 56);
        if (icon != null)
        {
            iconLabel.setIcon(icon);
        }
        else
        {
            iconLabel.setText("?");
            iconLabel.setForeground(palette.muted);
        }
        iconLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        iconLabel.setToolTipText(item.symbol());
        cell.add(iconLabel);
        cell.add(javax.swing.Box.createVerticalStrut(3));

        JLabel description = new JLabel((index + 1) + ". " + safe(item.description(), ""));
        description.setFont(description.getFont().deriveFont(Font.BOLD, 12f));
        description.setForeground(palette.text);
        description.setAlignmentX(Component.CENTER_ALIGNMENT);
        cell.add(description);
        return cell;
    }

    private void setFlowActions(
        boolean start,
        boolean accept,
        boolean confirm,
        boolean reject,
        boolean cancel,
        boolean reset)
    {
        startButton.setEnabled(start);
        startButton.setVisible(start);
        acceptButton.setEnabled(accept);
        acceptButton.setVisible(accept);
        confirmButton.setEnabled(confirm);
        confirmButton.setVisible(confirm);
        rejectButton.setEnabled(reject);
        rejectButton.setVisible(reject);
        cancelButton.setEnabled(cancel);
        cancelButton.setVisible(cancel);
        resetButton.setEnabled(reset);
        resetButton.setVisible(reset);
    }

    static boolean verificationSecured(SecurityStatus status)
    {
        return status != null && status.verified() && status.crossSigningReady();
    }

    static boolean canOfferStart(SecurityStatus status, VerificationFlow flow)
    {
        if (status == null || verificationSecured(status))
        {
            return false;
        }
        if (flow == null)
        {
            return true;
        }
        boolean active = !"done".equals(flow.state()) && !"cancelled".equals(flow.state());
        return !active && !"done".equals(flow.state());
    }

    private static String humanVerification(String state)
    {
        if (state == null)
        {
            return UNKNOWN_VALUE;
        }
        return switch (state)
        {
            case "verified" -> "verified";
            case "unverified" -> "not verified";
            default -> UNKNOWN_VALUE;
        };
    }

    private static String humanRecovery(String state)
    {
        if (state == null)
        {
            return UNKNOWN_VALUE;
        }
        return switch (state)
        {
            case "enabled" -> "enabled";
            case "incomplete" -> "needs recovery key";
            case "disabled" -> "not enabled";
            default -> UNKNOWN_VALUE;
        };
    }

    private static String safe(String value, String fallback)
    {
        return value == null || value.isBlank() ? fallback : value;
    }
}
