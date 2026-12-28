package net.gofferje.takx.matrix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Loads and atomically saves the non-secret list of open Matrix chat windows. */
public final class ChatWindowStateStore
{
    private static final int MAX_WINDOWS = 32;
    private static final int MAX_ROOM_ID_CHARS = 512;
    private static final int MAX_DIMENSION = 8_192;
    private static final int MAX_OFFSET = 100_000;

    private ChatWindowStateStore()
    {
    }

    public static List<ChatWindowConfig> load(Path file, ObjectMapper mapper)
    {
        if (file == null || mapper == null || !Files.isRegularFile(file))
        {
            return List.of();
        }
        try
        {
            JsonNode root = mapper.readTree(file.toFile());
            JsonNode windows = root.path("windows");
            if (!windows.isArray())
            {
                return List.of();
            }
            List<ChatWindowConfig> result = new ArrayList<>();
            for (JsonNode node : windows)
            {
                ChatWindowConfig config = parse(node);
                if (config != null)
                {
                    result.add(config);
                    if (result.size() >= MAX_WINDOWS)
                    {
                        break;
                    }
                }
            }
            return List.copyOf(result);
        }
        catch (IOException | IllegalArgumentException ignored)
        {
            return List.of();
        }
    }

    public static void save(Path file, ObjectMapper mapper, List<ChatWindowConfig> windows)
        throws IOException
    {
        ObjectNode root = mapper.createObjectNode();
        ArrayNode array = root.putArray("windows");
        if (windows != null)
        {
            int count = 0;
            for (ChatWindowConfig config : windows)
            {
                if (config == null || count >= MAX_WINDOWS)
                {
                    continue;
                }
                if (config.roomId().isBlank() || config.roomId().length() > MAX_ROOM_ID_CHARS)
                {
                    continue;
                }
                ObjectNode item = array.addObject();
                item.put("roomId", config.roomId());
                item.put("dockingState", config.dockingState());
                item.put("x", config.x());
                item.put("y", config.y());
                item.put("width", config.width());
                item.put("height", config.height());
                count++;
            }
        }
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null)
        {
            Files.createDirectories(parent);
        }
        Path temporary = Files.createTempFile(parent, ".chat-windows-", ".tmp");
        try
        {
            mapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), root);
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
    }

    private static ChatWindowConfig parse(JsonNode node)
    {
        if (node == null || !node.isObject())
        {
            return null;
        }
        String roomId = node.path("roomId").asText("");
        if (roomId.isBlank() || roomId.length() > MAX_ROOM_ID_CHARS
            || roomId.chars().anyMatch(Character::isISOControl))
        {
            return null;
        }
        String state = sanitizeState(node.path("dockingState").asText(ChatWindowConfig.DOCKED));
        int x = clamp(node.path("x").asInt(0), -MAX_OFFSET, MAX_OFFSET);
        int y = clamp(node.path("y").asInt(0), -MAX_OFFSET, MAX_OFFSET);
        int width = clamp(node.path("width").asInt(0), 0, MAX_DIMENSION);
        int height = clamp(node.path("height").asInt(0), 0, MAX_DIMENSION);
        if (width < 120 || height < 80)
        {
            width = 0;
            height = 0;
        }
        return new ChatWindowConfig(roomId, state, x, y, width, height);
    }

    private static String sanitizeState(String state)
    {
        if (ChatWindowConfig.EXTERNALIZED.equals(state)
            || ChatWindowConfig.DOCKED.equals(state)
            || "MaximalDocked".equals(state)
            || "FlapButton".equals(state)
            || "StackTab".equals(state)
            || "MaximalExternalized".equals(state))
        {
            return state;
        }
        return ChatWindowConfig.DOCKED;
    }

    private static int clamp(int value, int minimum, int maximum)
    {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
