package net.gofferje.takx.matrix.ui;

import javax.swing.SwingUtilities;

final class SwingUi
{
    private SwingUi()
    {
    }

    static void onEdt(Runnable action)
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
}
