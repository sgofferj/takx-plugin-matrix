package net.gofferje.takx.matrix.settings;

/** Persisted TAKX chat window room assignment, dock state and last known geometry. */
public record ChatWindowConfig(
    String roomId,
    String dockingState,
    int x,
    int y,
    int width,
    int height)
{
    public static final String DOCKED = "Docked";
    public static final String EXTERNALIZED = "Externalized";

    public ChatWindowConfig
    {
        roomId = roomId == null ? "" : roomId;
        dockingState = dockingState == null || dockingState.isBlank() ? DOCKED : dockingState;
    }

    public boolean externalized()
    {
        return EXTERNALIZED.equals(dockingState) || "MaximalExternalized".equals(dockingState);
    }

    public boolean hasGeometry()
    {
        return width > 0 && height > 0;
    }

    public ChatWindowConfig withDockingState(String state)
    {
        return new ChatWindowConfig(roomId, state, x, y, width, height);
    }

    public ChatWindowConfig withGeometry(int newX, int newY, int newWidth, int newHeight)
    {
        return new ChatWindowConfig(roomId, dockingState, newX, newY, newWidth, newHeight);
    }
}
