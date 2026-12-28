package net.gofferje.takx.matrix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class ChatWindowStateStoreTest
{
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void roundTripsOpenWindowsGeometryAndState() throws Exception
    {
        Path directory = Files.createTempDirectory("matrix-chat-state-");
        Path file = directory.resolve("matrix").resolve("chat-windows.json");
        List<ChatWindowConfig> windows = List.of(
            new ChatWindowConfig(
                "!one:example.org", ChatWindowConfig.EXTERNALIZED, 120, 80, 640, 480),
            new ChatWindowConfig("!two:example.org", ChatWindowConfig.DOCKED, 0, 0, 360, 300));
        ChatWindowStateStore.save(file, mapper, windows);
        assertThat(ChatWindowStateStore.load(file, mapper)).isEqualTo(windows);
    }

    @Test
    void ignoresMissingInvalidAndUnsafeEntries() throws Exception
    {
        Path directory = Files.createTempDirectory("matrix-chat-state-");
        Path file = directory.resolve("chat-windows.json");
        assertThat(ChatWindowStateStore.load(file, mapper)).isEmpty();
        Files.writeString(file, "{broken");
        assertThat(ChatWindowStateStore.load(file, mapper)).isEmpty();
        Files.writeString(file, """
            {"windows":[
              {"roomId":"","dockingState":"Docked"},
              {"roomId":"!ok:example.org","dockingState":"bogus","x":999999,"y":-5,
               "width":10,"height":10},
              "nope"
            ]}
            """);
        List<ChatWindowConfig> loaded = ChatWindowStateStore.load(file, mapper);
        assertThat(loaded).hasSize(1);
        ChatWindowConfig config = loaded.get(0);
        assertThat(config.roomId()).isEqualTo("!ok:example.org");
        assertThat(config.dockingState()).isEqualTo(ChatWindowConfig.DOCKED);
        assertThat(config.x()).isEqualTo(100_000);
        assertThat(config.y()).isEqualTo(-5);
        assertThat(config.hasGeometry()).isFalse();
    }
}
