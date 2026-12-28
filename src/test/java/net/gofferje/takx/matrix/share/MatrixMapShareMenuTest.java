package net.gofferje.takx.matrix.share;

import gov.tak.api.maps.MapItem;
import gov.takx.api.ui.contextmenu.ContextMenuAction;
import gov.takx.api.ui.contextmenu.IContextMenu;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class MatrixMapShareMenuTest
{
    @Test
    void addsNamedActionWithPluginIcon()
    {
        MatrixMapShareMenu.Host host = mock(MatrixMapShareMenu.Host.class);
        IContextMenu menu = mock(IContextMenu.class);
        MapItem item = mock(MapItem.class);
        when(menu.findActions(any())).thenReturn(List.of());
        when(host.canShareMapItem(item)).thenReturn(true);

        MatrixMapShareMenu listener = new MatrixMapShareMenu(host);
        listener.onMenuOpening(menu, true, false, item);

        ArgumentCaptor<ContextMenuAction> captor = ArgumentCaptor.forClass(ContextMenuAction.class);
        verify(menu).addAction(captor.capture());
        ContextMenuAction action = captor.getValue();
        assertThat(action.getName()).isEqualTo(MatrixMapShareMenu.ACTION_NAME);
        assertThat(action.getIcon()).isNotNull();
        assertThat(action.getIcon().getIconWidth()).isEqualTo(96);
        assertThat(action.getIcon().getIconHeight()).isEqualTo(96);
        assertThat(action.getIconUrl()).isNull();
    }

    @Test
    void skipsActionWhenSharingIsNotAvailable()
    {
        MatrixMapShareMenu.Host host = mock(MatrixMapShareMenu.Host.class);
        IContextMenu menu = mock(IContextMenu.class);
        MapItem item = mock(MapItem.class);
        when(host.canShareMapItem(item)).thenReturn(false);

        new MatrixMapShareMenu(host).onMenuOpening(menu, true, false, item);

        verify(menu, org.mockito.Mockito.never()).addAction(any());
    }

    @Test
    void ignoresTerrainAndEmptyMenus()
    {
        MatrixMapShareMenu.Host host = mock(MatrixMapShareMenu.Host.class);
        IContextMenu menu = mock(IContextMenu.class);
        MatrixMapShareMenu listener = new MatrixMapShareMenu(host);

        listener.onMenuOpening(menu, true, true, mock(MapItem.class));
        listener.onMenuOpening(menu, true, false, null);

        verify(menu, org.mockito.Mockito.never()).addAction(any());
    }
}
