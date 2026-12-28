package net.gofferje.takx.matrix;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;

import static org.assertj.core.api.Assertions.assertThat;

class MatrixAppPluginTest
{
    @Test
    void pluginClassIsProxyableForWeld() throws Exception
    {
        assertThat(Modifier.isFinal(MatrixAppPlugin.class.getModifiers()))
            .as("Weld must be able to subclass the normal-scoped plugin bean")
            .isFalse();

        Constructor<?> constructor = MatrixAppPlugin.class.getDeclaredConstructor();
        assertThat(Modifier.isPublic(constructor.getModifiers()))
            .as("Weld requires a public no-argument constructor")
            .isTrue();
    }
}
