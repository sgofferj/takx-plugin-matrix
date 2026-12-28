package net.gofferje.takx.matrix;

import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Opens URLs and files with the system default application, including outside AWT Desktop support. */
@SuppressWarnings({"PMD.AvoidCatchingGenericException", "PMD.AvoidInstantiatingObjectsInLoops"})
public final class BrowserLauncher
{
    private static final long LAUNCH_WAIT_SECONDS = 2;
    private static final String OPEN_COMMAND = "open";

    private BrowserLauncher()
    {
    }

    public static void openUrl(String url) throws IOException
    {
        if (tryDesktop(Desktop.Action.BROWSE,
            value -> Desktop.getDesktop().browse(URI.create(value)), url))
        {
            return;
        }
        runFirstSuccessful(urlCommands(System.getProperty("os.name", ""), url));
    }

    static void openFile(Path file) throws IOException
    {
        String value = file.toAbsolutePath().toString();
        if (tryDesktop(Desktop.Action.OPEN, ignored -> Desktop.getDesktop().open(file.toFile()), value))
        {
            return;
        }
        runFirstSuccessful(fileCommands(System.getProperty("os.name", ""), value));
    }

    private static boolean tryDesktop(Desktop.Action action, DesktopAction desktopAction, String value)
    {
        try
        {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(action))
            {
                return false;
            }
            desktopAction.run(value);
            return true;
        }
        catch (IOException | RuntimeException ignored)
        {
            return false;
        }
    }

    static void runFirstSuccessful(List<List<String>> candidates) throws IOException
    {
        IOException last = new IOException("No system browser or file launcher is available");
        for (List<String> command : candidates)
        {
            try
            {
                if (launchCandidate(command))
                {
                    return;
                }
            }
            catch (IOException e)
            {
                last = e;
            }
        }
        throw last;
    }

    private static boolean launchCandidate(List<String> command) throws IOException
    {
        ProcessBuilder builder = new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        try
        {
            process.getOutputStream().close();
        }
        catch (IOException ignored)
        {
            // The process may have exited before its stdin could be closed.
        }
        boolean exited;
        try
        {
            exited = process.waitFor(LAUNCH_WAIT_SECONDS, TimeUnit.SECONDS);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("Interrupted while opening the system application", e);
        }
        if (!exited)
        {
            return true;
        }
        if (process.exitValue() == 0)
        {
            return true;
        }
        throw new IOException(
            "Launcher " + command.get(0) + " exited with " + process.exitValue());
    }

    static List<List<String>> urlCommands(String osName, String url)
    {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        List<List<String>> commands = new ArrayList<>();
        if (os.contains("win"))
        {
            commands.add(List.of("rundll32", "url.dll,FileProtocolHandler", url));
            commands.add(List.of("cmd", "/c", "start", "", url));
        }
        else if (os.contains("mac"))
        {
            commands.add(List.of(OPEN_COMMAND, url));
        }
        else
        {
            addLinuxOpeners(commands, url);
        }
        return commands;
    }

    static List<List<String>> fileCommands(String osName, String path)
    {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        List<List<String>> commands = new ArrayList<>();
        if (os.contains("win"))
        {
            commands.add(List.of("rundll32", "shell32.dll,OpenAs_RunDLL", path));
            commands.add(List.of("cmd", "/c", "start", "", path));
        }
        else if (os.contains("mac"))
        {
            commands.add(List.of(OPEN_COMMAND, path));
        }
        else
        {
            addLinuxOpeners(commands, path);
        }
        return commands;
    }

    private static void addLinuxOpeners(List<List<String>> commands, String value)
    {
        commands.add(List.of("xdg-open", value));
        commands.add(List.of("/usr/bin/xdg-open", value));
        commands.add(List.of("gio", OPEN_COMMAND, value));
        commands.add(List.of("/usr/bin/gio", OPEN_COMMAND, value));
        commands.add(List.of("kde-open5", value));
        commands.add(List.of("kioclient5", "exec", value));
    }

    @FunctionalInterface
    private interface DesktopAction
    {
        void run(String value) throws IOException;
    }
}
