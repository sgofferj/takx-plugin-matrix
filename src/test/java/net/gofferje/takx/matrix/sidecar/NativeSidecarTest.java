package net.gofferje.takx.matrix.sidecar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
class NativeSidecarTest
{
    @TempDir
    Path temporaryDirectory;

    @Test
    void installsVerifiesAndReusesBundledExecutable() throws Exception
    {
        Path first = NativeSidecar.install(temporaryDirectory, "0.1.0-test");
        assertThat(first).isRegularFile();
        assertThat(first).startsWith(temporaryDirectory);
        assertThat(Files.size(first)).isPositive();
        assertThat(NativeSidecar.sha256Hex(first)).hasSize(64);

        if (Files.getFileStore(first).supportsFileAttributeView("posix"))
        {
            assertThat(Files.getPosixFilePermissions(first))
                .contains(PosixFilePermission.OWNER_EXECUTE)
                .doesNotContain(PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE);
        }

        Path second = NativeSidecar.install(temporaryDirectory, "0.1.0-test");
        assertThat(second).isEqualTo(first);
        assertThat(NativeSidecar.sha256Hex(second)).isEqualTo(NativeSidecar.sha256Hex(first));
    }

    @Test
    void rejectsUnsafeVersionDirectories()
    {
        assertThatThrownBy(() -> NativeSidecar.install(temporaryDirectory, "../escape"))
            .isInstanceOf(IOException.class)
            .hasMessageContaining("Invalid sidecar version");
    }

    @Test
    void reportsTheExpectedNativeTarget()
    {
        assertThat(NativeSidecar.currentTarget().id())
            .isEqualTo(System.getProperty("takx.matrix.nativeTarget"));
    }
}
