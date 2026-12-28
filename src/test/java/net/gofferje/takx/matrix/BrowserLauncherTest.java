package net.gofferje.takx.matrix;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class BrowserLauncherTest
{
    private static final String URL = "https://mas.example.org/authorize?client_id=x";

    @Test
    void linuxUsesArgumentListOpenersWithoutAShell()
    {
        List<List<String>> commands = BrowserLauncher.urlCommands("Linux", URL);
        assertThat(commands).isNotEmpty();
        assertThat(commands.get(0)).containsExactly("xdg-open", URL);
        assertThat(commands).anySatisfy(command -> assertThat(command).containsExactly("gio", "open", URL));
        assertThat(commands).allSatisfy(command -> assertThat(command).contains(URL));
    }

    @Test
    void windowsAndMacUsePlatformOpeners()
    {
        assertThat(BrowserLauncher.urlCommands("Windows 11", URL).get(0))
            .containsExactly("rundll32", "url.dll,FileProtocolHandler", URL);
        assertThat(BrowserLauncher.urlCommands("Mac OS X", URL).get(0))
            .containsExactly("open", URL);
        assertThat(BrowserLauncher.fileCommands("Linux", "/tmp/a b.txt").get(0))
            .containsExactly("xdg-open", "/tmp/a b.txt");
    }

    @Test
    void commandLauncherConsumesOutputAndStdinSafely()
    {
        String javaExecutable = java.nio.file.Path.of(
            System.getProperty("java.home"), "bin", "java").toString();
        assertThatCode(() -> BrowserLauncher.runFirstSuccessful(List.of(
            List.of(javaExecutable, "-version")))).doesNotThrowAnyException();
    }
}
