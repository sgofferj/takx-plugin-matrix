package net.gofferje.takx.matrix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class MatrixSettingsTest
{
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void defaultsKeepAllOpenDefenceFeaturesOff()
    {
        assertThat(MatrixSettings.DEFAULTS.openDefenceMode()).isEqualTo(OpenDefenceMode.OFF);
        assertThat(MatrixSettings.DEFAULTS.notifyNewMessages()).isTrue();
        assertThat(MatrixSettings.DEFAULTS.interfaceMode()).isEqualTo(InterfaceMode.ELEMENT);
        assertThat(MatrixSettings.DEFAULTS.odAllowOtherServers()).isFalse();
        assertThat(OpenDefenceMode.OFF.allowsReceive()).isFalse();
        assertThat(OpenDefenceMode.OFF.allowsSend()).isFalse();
        assertThat(OpenDefenceMode.RECEIVE_ONLY.allowsReceive()).isTrue();
        assertThat(OpenDefenceMode.RECEIVE_ONLY.allowsSend()).isFalse();
        assertThat(OpenDefenceMode.SEND_ONLY.allowsReceive()).isFalse();
        assertThat(OpenDefenceMode.SEND_ONLY.allowsSend()).isTrue();
        assertThat(OpenDefenceMode.FULL.allowsReceive()).isTrue();
        assertThat(OpenDefenceMode.FULL.allowsSend()).isTrue();
    }

    @Test
    void missingAndInvalidFilesFallBackToOff() throws Exception
    {
        Path directory = Files.createTempDirectory("matrix-settings-");
        Path file = directory.resolve("settings.json");
        assertThat(MatrixSettings.load(file, mapper)).isEqualTo(MatrixSettings.DEFAULTS);
        Files.writeString(file, "{not json");
        assertThat(MatrixSettings.load(file, mapper)).isEqualTo(MatrixSettings.DEFAULTS);
        Files.writeString(file, "{\"notifyNewMessages\":false}");
        MatrixSettings missingMode = MatrixSettings.load(file, mapper);
        assertThat(missingMode.openDefenceMode()).isEqualTo(OpenDefenceMode.OFF);
        assertThat(missingMode.notifyNewMessages()).isFalse();
        Files.writeString(file, "{\"openDefenceMode\":\"UNKNOWN\"}");
        assertThat(MatrixSettings.load(file, mapper).openDefenceMode()).isEqualTo(OpenDefenceMode.OFF);
        Files.writeString(file, "{\"interfaceMode\":\"TAKX\"}");
        assertThat(MatrixSettings.load(file, mapper).interfaceMode()).isEqualTo(InterfaceMode.TAKX);
        Files.writeString(file, "{\"interfaceMode\":\"UNKNOWN\"}");
        assertThat(MatrixSettings.load(file, mapper).interfaceMode()).isEqualTo(InterfaceMode.ELEMENT);
    }

    @Test
    void settingsRoundTripThroughJson() throws Exception
    {
        Path directory = Files.createTempDirectory("matrix-settings-");
        Path file = directory.resolve("matrix").resolve("settings.json");
        MatrixSettings source = new MatrixSettings(
            OpenDefenceMode.FULL, false, InterfaceMode.TAKX, true);
        MatrixSettings.save(file, mapper, source);
        assertThat(MatrixSettings.load(file, mapper)).isEqualTo(source);
        assertThat(MatrixSettings.load(file, mapper).interfaceMode()).isEqualTo(InterfaceMode.TAKX);
        assertThat(MatrixSettings.load(file, mapper).odAllowOtherServers()).isTrue();
    }
}
