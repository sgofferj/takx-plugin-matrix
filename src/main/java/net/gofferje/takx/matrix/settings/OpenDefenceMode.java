package net.gofferje.takx.matrix.settings;

/** How much OpenDefence/ODMatrix tactical compatibility is enabled. */
public enum OpenDefenceMode
{
    OFF("Off", false, false),
    RECEIVE_ONLY("Receive only", true, false),
    SEND_ONLY("Send only", false, true),
    FULL("Send and receive", true, true);

    private final String displayLabel;
    private final boolean receive;
    private final boolean send;

    OpenDefenceMode(String displayLabel, boolean receive, boolean send)
    {
        this.displayLabel = displayLabel;
        this.receive = receive;
        this.send = send;
    }

    public String label()
    {
        return displayLabel;
    }

    public boolean allowsReceive()
    {
        return receive;
    }

    public boolean allowsSend()
    {
        return send;
    }

    public static OpenDefenceMode parse(String value)
    {
        if (value == null || value.isBlank())
        {
            return OFF;
        }
        try
        {
            return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        }
        catch (IllegalArgumentException e)
        {
            return OFF;
        }
    }

    @Override
    public String toString()
    {
        return displayLabel;
    }
}
