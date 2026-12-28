package net.gofferje.takx.matrix.ui;

import net.gofferje.takx.matrix.model.RoomSummary;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.function.Consumer;

/** Matrix room picker for sharing a TAKX map item as an ODMatrix-compatible location message. */
@SuppressWarnings("PMD.NonSerializableClass")
final class ShareRoomDialog extends JDialog
{
    private final UiPalette palette;
    private final Consumer<RoomSummary> onSend;
    private final DefaultListModel<RoomSummary> model = new DefaultListModel<>();
    private final JList<RoomSummary> roomList = new JList<>(model);

    ShareRoomDialog(
        Window owner,
        UiPalette palette,
        List<RoomSummary> rooms,
        String preselectRoomId,
        String itemTitle,
        Consumer<RoomSummary> onSend)
    {
        super(owner, "Send via Matrix", ModalityType.APPLICATION_MODAL);
        this.palette = palette;
        this.onSend = onSend;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(430, 440));
        buildUi(rooms, preselectRoomId, itemTitle);
    }

    private void buildUi(List<RoomSummary> rooms, String preselectRoomId, String itemTitle)
    {
        JPanel content = new JPanel(new BorderLayout(0, 10));
        content.setBackground(palette.window);
        content.setBorder(BorderFactory.createEmptyBorder(16, 16, 14, 16));
        setContentPane(content);

        JPanel header = new JPanel();
        header.setOpaque(false);
        header.setLayout(new javax.swing.BoxLayout(header, javax.swing.BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Send item via Matrix");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));
        title.setForeground(palette.text);
        JLabel subtitle = new JLabel("Choose a room for “" + (itemTitle == null ? "" : itemTitle) + "”");
        subtitle.setForeground(palette.muted);
        header.add(title);
        header.add(javax.swing.Box.createVerticalStrut(4));
        header.add(subtitle);
        content.add(header, BorderLayout.NORTH);

        int selectedIndex = -1;
        for (int index = 0; index < rooms.size(); index++)
        {
            RoomSummary room = rooms.get(index);
            model.addElement(room);
            if (preselectRoomId != null && preselectRoomId.equals(room.roomId()))
            {
                selectedIndex = index;
            }
        }
        roomList.setBackground(palette.surface);
        roomList.setForeground(palette.text);
        roomList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        roomList.setFixedCellHeight(54);
        roomList.setCellRenderer(new RoomRenderer());
        if (selectedIndex >= 0)
        {
            roomList.setSelectedIndex(selectedIndex);
            roomList.ensureIndexIsVisible(selectedIndex);
        }
        JScrollPane scroll = new JScrollPane(roomList);
        scroll.setBorder(BorderFactory.createLineBorder(palette.border));
        scroll.getViewport().setBackground(palette.surface);
        content.add(scroll, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(0, 10));
        footer.setOpaque(false);
        JLabel note = new JLabel(
            "<html>Sends an <b>m.location</b> message with the CoT item in "
                + "<b>fi.opendefence.cot</b> for ODMatrix/TAKX clients. Nothing is sent to TAK Server.</html>");
        note.setForeground(palette.muted);
        note.setFont(note.getFont().deriveFont(11f));
        footer.add(note, BorderLayout.NORTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.setOpaque(false);
        JButton cancel = new JButton("Cancel");
        JButton send = new JButton("Send");
        UiPalette.styleSecondaryButton(cancel, palette);
        UiPalette.stylePrimaryButton(send, palette);
        cancel.addActionListener(event -> dispose());
        send.addActionListener(event -> sendSelected());
        roomList.addMouseListener(new MouseAdapter()
        {
            @Override
            public void mouseClicked(MouseEvent event)
            {
                if (event.getClickCount() == 2 && roomList.locationToIndex(event.getPoint()) >= 0)
                {
                    sendSelected();
                }
            }
        });
        buttons.add(cancel);
        buttons.add(send);
        footer.add(buttons, BorderLayout.SOUTH);
        content.add(footer, BorderLayout.SOUTH);
        setLocationRelativeTo(getOwner());
    }

    private void sendSelected()
    {
        RoomSummary selected = roomList.getSelectedValue();
        if (selected == null)
        {
            return;
        }
        dispose();
        onSend.accept(selected);
    }

    private final class RoomRenderer implements ListCellRenderer<RoomSummary>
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
            cell.setBackground(isSelected ? palette.selected : palette.surface);
            cell.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
            cell.add(
                new AvatarIcon(room.name(), palette.avatarColor(room.roomId()), 36),
                BorderLayout.WEST);
            JPanel text = new JPanel();
            text.setOpaque(false);
            text.setLayout(new javax.swing.BoxLayout(text, javax.swing.BoxLayout.Y_AXIS));
            JLabel name = new JLabel(room.name() == null ? room.roomId() : room.name());
            name.setForeground(palette.text);
            name.setFont(name.getFont().deriveFont(Font.BOLD, 13f));
            String kind = room.direct() ? "Direct message" : "Room";
            JLabel meta = new JLabel(kind + " · "
                + (room.encrypted() ? "End-to-end encrypted" : "Not encrypted"));
            meta.setForeground(palette.muted);
            meta.setFont(meta.getFont().deriveFont(11f));
            text.add(name);
            text.add(javax.swing.Box.createVerticalStrut(2));
            text.add(meta);
            cell.add(text, BorderLayout.CENTER);
            return cell;
        }
    }
}
