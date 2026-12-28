package net.gofferje.takx.matrix;

/** Compile-time constants. {@code VERSION} is substituted from projectVersion.txt. */
public abstract class MatrixConstants
{
    public static final String FAMILY = "net.gofferje.takx.matrix";
    public static final String TYPE = "Matrix";
    public static final String VERSION = "${project.rootVersion}";
    public static final String PROTOCOL = "takx-matrix/1";
    public static final String CLIENT_URI = "https://github.com/sgofferj/takx-plugin-matrix";

    private MatrixConstants()
    {
    }
}
