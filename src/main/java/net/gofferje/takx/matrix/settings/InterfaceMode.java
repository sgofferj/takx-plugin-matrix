package net.gofferje.takx.matrix.settings;

/** Overall Matrix workspace layout style. */
public enum InterfaceMode
{
    ELEMENT("Element"),
    TAKX("TAKX");

    private final String label;

    InterfaceMode(String label)
    {
        this.label = label;
    }

    public String label()
    {
        return label;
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
        return label;
    }
}
