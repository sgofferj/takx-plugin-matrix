package net.gofferje.takx.matrix.settings;

/** Overall Matrix workspace layout style. */
public enum InterfaceMode
{
    ELEMENT("Element"),
    TAKX("TAKX");

    private final String displayLabel;

    InterfaceMode(String displayLabel)
    {
        this.displayLabel = displayLabel;
    }

    public String label()
    {
        return displayLabel;
    }

    public static InterfaceMode parse(String value)
    {
        if (value == null || value.isBlank())
        {
            return ELEMENT;
        }
        try
        {
            return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
        }
        catch (IllegalArgumentException e)
        {
            return ELEMENT;
        }
    }

    @Override
    public String toString()
    {
        return displayLabel;
    }
}
