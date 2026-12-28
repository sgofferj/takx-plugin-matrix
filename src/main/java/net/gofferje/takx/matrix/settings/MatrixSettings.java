package net.gofferje.takx.matrix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Non-secret user preferences stored in the private Matrix data directory. */
public record MatrixSettings(
    OpenDefenceMode openDefenceMode,
    boolean notifyNewMessages,
    InterfaceMode interfaceMode,
    boolean odAllowOtherServers)
{
    public static final MatrixSettings DEFAULTS = new MatrixSettings(
        OpenDefenceMode.OFF, true, InterfaceMode.ELEMENT, false);

    public MatrixSettings(OpenDefenceMode openDefenceMode, boolean notifyNewMessages)
    {
        this(openDefenceMode, notifyNewMessages, InterfaceMode.ELEMENT, false);
    }

    public MatrixSettings(
        OpenDefenceMode openDefenceMode,
        boolean notifyNewMessages,
        InterfaceMode interfaceMode)
    {
        this(openDefenceMode, notifyNewMessages, interfaceMode, false);
    }

    public MatrixSettings
    {
        openDefenceMode = openDefenceMode == null ? OpenDefenceMode.OFF : openDefenceMode;
        interfaceMode = interfaceMode == null ? InterfaceMode.ELEMENT : interfaceMode;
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
            InterfaceMode interfaceMode = InterfaceMode.parse(
                root.path("interfaceMode").asText("ELEMENT"));
            boolean allowOtherServers = root.path("odAllowOtherServers").asBoolean(false);
            return new MatrixSettings(mode, notify, interfaceMode, allowOtherServers);
        }
        catch (IOException | IllegalArgumentException ignored)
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
        root.put("interfaceMode", safe.interfaceMode().name());
        root.put("odAllowOtherServers", safe.odAllowOtherServers());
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
