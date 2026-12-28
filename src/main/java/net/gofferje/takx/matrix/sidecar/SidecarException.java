package net.gofferje.takx.matrix.sidecar;

import java.io.IOException;

/** A JSON-RPC error or protocol failure reported by the Matrix sidecar. */
public class SidecarException extends IOException
{
    private final int code;

    public SidecarException(int code, String message)
    {
        super(message);
        this.code = code;
    }

    public SidecarException(String message)
    {
        this(0, message);
    }

    public SidecarException(String message, Throwable cause)
    {
        super(message, cause);
        this.code = 0;
    }

    public int getCode()
    {
        return code;
    }
}
