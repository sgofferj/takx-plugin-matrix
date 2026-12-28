package net.gofferje.takx.matrix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Non-secret user preferences stored in the private Matrix data directory. */
public record MatrixSettings(OpenDefenceMode openDefenceMode, boolean notifyNewMessages)
{
    public static final MatrixSettings DEFAULTS = new MatrixSettings(OpenDefenceMode.OFF, true);

    public MatrixSettings
    {
        openDefenceMode = openDefenceMode == null ? OpenDefenceMode.OFF : openDefenceMode;
    }

    public static MatrixSettings load(Path file, ObjectMapper mapper)
    {
        if (file == null || !Files.isRegularFile(file))
        {
            return DEFAULTS;
        }
        try
        {
            JsonNode root = mapper.readTree(file.toFile());
            OpenDefenceMode mode = OpenDefenceMode.parse(root.path("openDefenceMode").asText("OFF"));
            boolean notify = root.path("notifyNewMessages").asBoolean(true);
            return new MatrixSettings(mode, notify);
        }
        catch (IOException | RuntimeException ignored)
        {
            return DEFAULTS;
        }
    }

    public static void save(Path file, ObjectMapper mapper, MatrixSettings settings) throws IOException
    {
        MatrixSettings safe = settings == null ? DEFAULTS : settings;
        ObjectNode root = mapper.createObjectNode();
        root.put("openDefenceMode", safe.openDefenceMode().name());
        root.put("notifyNewMessages", safe.notifyNewMessages());
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null)
        {
            Files.createDirectories(parent);
        }
        Path temporary = Files.createTempFile(parent, ".settings-", ".tmp");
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
}
