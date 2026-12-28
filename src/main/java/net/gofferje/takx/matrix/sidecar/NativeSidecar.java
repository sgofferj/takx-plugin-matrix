package net.gofferje.takx.matrix.sidecar;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/** Selects, verifies, and installs the native sidecar bundled for the current OS/architecture. */
public final class NativeSidecar
{
    private NativeSidecar()
    {
    }

    public record Target(String id, String executableName)
    {
    }

    public static Target currentTarget()
    {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        if (!("amd64".equals(arch) || "x86_64".equals(arch)))
        {
            throw new IllegalStateException("Unsupported Matrix sidecar architecture: " + arch);
        }
        if (os.contains("linux"))
        {
            return new Target("linux-x86_64", "takx-matrixd");
        }
        if (os.contains("windows"))
        {
            return new Target("windows-x86_64", "takx-matrixd.exe");
        }
        throw new IllegalStateException("Unsupported Matrix sidecar OS: " + os);
    }

    public static Path install(Path dataRoot, String version) throws IOException
    {
        if (version == null || !version.matches("[A-Za-z0-9._-]+"))
        {
            throw new IOException("Invalid sidecar version");
        }
        Target target = currentTarget();
        String resource = "/native/" + target.id() + "/" + target.executableName();
        Path directory = dataRoot.resolve("bin").resolve(version).resolve(target.id());
        Path destination = directory.resolve(target.executableName());
        if (Files.isSymbolicLink(destination))
        {
            throw new IOException("Sidecar destination must not be a symbolic link");
        }

        byte[] expectedHash;
        try (InputStream input = resource(resource))
        {
            expectedHash = sha256(input);
        }
        if (Files.isRegularFile(destination) && MessageDigest.isEqual(expectedHash, sha256(destination)))
        {
            makeOwnerExecutable(destination);
            return destination;
        }

        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, target.executableName(), ".tmp");
        try
        {
            try (InputStream input = resource(resource))
            {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            if (!MessageDigest.isEqual(expectedHash, sha256(temporary)))
            {
                throw new IOException("Sidecar hash mismatch after extraction");
            }
            makeOwnerExecutable(temporary);
            try
            {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException e)
            {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
        return destination;
    }

    private static InputStream resource(String path) throws IOException
    {
        InputStream input = NativeSidecar.class.getResourceAsStream(path);
        if (input == null)
        {
            throw new IOException("Bundled sidecar not found: " + path);
        }
        return input;
    }

    private static void makeOwnerExecutable(Path path) throws IOException
    {
        try
        {
            Set<PosixFilePermission> permissions = EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(path, permissions);
        }
        catch (UnsupportedOperationException e)
        {
            // Windows ACLs are inherited from the per-user data directory.
            return;
        }
    }

    private static byte[] sha256(Path path) throws IOException
    {
        try (InputStream input = Files.newInputStream(path))
        {
            return sha256(input);
        }
    }

    private static byte[] sha256(InputStream input) throws IOException
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            while (true)
            {
                int read = input.read(buffer);
                if (read < 0)
                {
                    break;
                }
                if (read > 0)
                {
                    digest.update(buffer, 0, read);
                }
            }
            return digest.digest();
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    public static String sha256Hex(Path path) throws IOException
    {
        return HexFormat.of().formatHex(sha256(path));
    }
}
