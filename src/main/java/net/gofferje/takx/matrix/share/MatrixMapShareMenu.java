package net.gofferje.takx.matrix.share;

import gov.tak.api.maps.MapItem;
import gov.takx.api.ui.contextmenu.ContextMenuAction;
import gov.takx.api.ui.contextmenu.IContextMenu;
import gov.takx.api.ui.contextmenu.IContextMenuManager;

import javax.swing.ImageIcon;
import java.net.URL;

/** Adds the "Send via Matrix" action to TAKX map object context/radial menus. */
public final class MatrixMapShareMenu implements IContextMenuManager.IContextMenuListener
{
    public static final String ACTION_NAME = "Send via Matrix";
    private static final String MENU_ICON_RESOURCE = "/icons/matrix-menu.png";

    public interface Host
    {
        boolean canShareMapItem(MapItem item);

        void requestShareMapItem(MapItem item);
    }

    private final Host host;
    private final ImageIcon icon;

    public MatrixMapShareMenu(Host host)
    {
        this.host = host;
        URL resource = MatrixMapShareMenu.class.getResource(MENU_ICON_RESOURCE);
        this.icon = resource == null ? null : new ImageIcon(resource);
    }

    @Override
    public void onMenuOpening(IContextMenu menu, boolean radial, boolean terrain, MapItem mapItem)
    {
        if (menu == null || terrain || mapItem == null || !host.canShareMapItem(mapItem))
        {
            return;
        }
        boolean alreadyPresent = !menu.findActions(
            action -> ACTION_NAME.equals(action.getName())).isEmpty();
        if (alreadyPresent)
        {
            return;
        }
        final MapItem item = mapItem;
        ContextMenuAction action = ContextMenuAction.builder()
            .setName(ACTION_NAME)
            .setActionListener(event -> host.requestShareMapItem(item))
            .setEnabledSupplier(() -> host.canShareMapItem(item))
            .build();
        if (icon != null)
        {
            action.setIcon(icon);
        }
        menu.addAction(action);
    }
}
