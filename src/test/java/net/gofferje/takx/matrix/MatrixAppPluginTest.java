package net.gofferje.takx.matrix;

import gov.takx.api.ui.UISpaceFocusEvent;
import gov.takx.api.ui.UISpaceStateChangeEvent;
import gov.takx.api.ui.UISpaceVisibilityEvent;
import jakarta.enterprise.event.Observes;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@SuppressWarnings("PMD.UnitTestContainsTooManyAsserts")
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

    @Test
    void observesTakxDockableCloseEvents() throws Exception
    {
        Method method = MatrixAppPlugin.class.getMethod(
            "onUISpaceStateChange", UISpaceStateChangeEvent.class);
        assertThat(method.getParameters()[0].isAnnotationPresent(Observes.class))
            .as("TAKX CDI must deliver dockable close events to the plugin")
            .isTrue();
        assertThatCode(() -> new MatrixAppPlugin().onUISpaceStateChange(null))
            .doesNotThrowAnyException();
    }

    @Test
    void observesTakxDockableResizeEvents() throws Exception
    {
        Method method = MatrixAppPlugin.class.getMethod(
            "onUISpaceResize", gov.takx.api.ui.UISpaceResizeEvent.class);
        assertThat(method.getParameters()[0].isAnnotationPresent(Observes.class))
            .as("TAKX CDI must deliver dockable resize events to the plugin")
            .isTrue();
        assertThatCode(() -> new MatrixAppPlugin().onUISpaceResize(null))
            .doesNotThrowAnyException();
    }

    @Test
    void observesTakxFocusAndVisibilityEventsForReadReceipts() throws Exception
    {
        Method focus = MatrixAppPlugin.class.getMethod(
            "onUISpaceFocus", UISpaceFocusEvent.class);
        assertThat(focus.getParameters()[0].isAnnotationPresent(Observes.class))
            .as("TAKX CDI must deliver component focus events to the plugin")
            .isTrue();
        Method visibility = MatrixAppPlugin.class.getMethod(
            "onUISpaceVisibility", UISpaceVisibilityEvent.class);
        assertThat(visibility.getParameters()[0].isAnnotationPresent(Observes.class))
            .as("TAKX CDI must deliver component visibility events to the plugin")
            .isTrue();
        assertThatCode(() -> new MatrixAppPlugin().onUISpaceFocus(null))
            .doesNotThrowAnyException();
        assertThatCode(() -> new MatrixAppPlugin().onUISpaceVisibility(null))
            .doesNotThrowAnyException();
    }
}
