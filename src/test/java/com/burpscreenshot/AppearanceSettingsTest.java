package com.burpscreenshot;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.ui.Theme;
import burp.api.montoya.ui.UserInterface;
import java.awt.Font;
import java.awt.event.ComponentEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.ImageIcon;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AppearanceSettingsTest {
    private final Map<String, String> saved = new HashMap<>();
    private final Preferences preferences = mock(Preferences.class, (method, args) -> switch (method) {
        case "getString" -> saved.get(args[0]);
        case "setString" -> saved.put((String) args[0], (String) args[1]);
        default -> throw new UnsupportedOperationException(method);
    });
    private final AtomicReference<Theme> burpTheme = new AtomicReference<>(Theme.LIGHT);
    private final UserInterface ui = mock(UserInterface.class, (method, args) -> switch (method) {
        case "currentTheme" -> burpTheme.get();
        case "currentEditorFont" -> new Font(Font.MONOSPACED, Font.PLAIN, 16);
        case "currentDisplayFont" -> new Font(Font.DIALOG, Font.PLAIN, 12);
        default -> throw new UnsupportedOperationException(method);
    });

    @Test
    void defaultsPersistAndExplicitParametersOverrideThem() {
        var settings = new AppearanceSettings(preferences);
        assertEquals(Theme.LIGHT, settings.resolve(ui, null, null).theme());
        assertEquals(16, settings.resolve(ui, null, null).fontSize());
        burpTheme.set(Theme.DARK);
        assertEquals(Theme.DARK, settings.resolve(ui, null, null).theme());

        settings.update(new AppearanceSettings.Defaults("light", 18, 3.5f, 4));
        var reloaded = new AppearanceSettings(preferences);
        assertEquals(new AppearanceSettings.Defaults("light", 18, 3.5f, 4), reloaded.defaults());
        assertEquals(Theme.LIGHT, reloaded.resolve(ui, null, null).theme());
        assertEquals(18, reloaded.resolve(ui, null, null).fontSize());
        assertEquals(3.5f, reloaded.resolve(ui, null, null).borderWidth());
        assertEquals(4, reloaded.resolve(ui, null, null).padding());
        assertEquals(Theme.DARK, reloaded.resolve(ui, "auto", 12).theme());
        assertEquals(12, reloaded.resolve(ui, "auto", 12).fontSize());
        assertEquals(Theme.DARK, reloaded.resolve(ui, "dark", null).theme());
    }

    @Test
    void failedSaveDoesNotChangeTheActiveDefaults() {
        var broken = mock(Preferences.class, (method, args) -> {
            if (method.equals("getString")) return null;
            throw new IllegalStateException("save failed");
        });
        var settings = new AppearanceSettings(broken);
        assertThrows(IllegalStateException.class,
                () -> settings.update(new AppearanceSettings.Defaults("dark", 20, 3f, 2)));
        assertEquals(new AppearanceSettings.Defaults("auto", null, 1.5f, 0), settings.defaults());
    }

    @Test
    void previousSavedSettingsRetainThemeAndFont() {
        saved.put("screenshot_mcp_appearance", "dark:17");
        assertEquals(new AppearanceSettings.Defaults("dark", 17, 1.5f, 0),
                new AppearanceSettings(preferences).defaults());
        saved.put("screenshot_mcp_appearance", "light:18:4.0");
        assertEquals(new AppearanceSettings.Defaults("light", 18, 4f, 0),
                new AppearanceSettings(preferences).defaults());
    }

    @Test
    void controlsUpdatePersistentDefaultsAndRenderThePreview() throws Exception {
        var settings = new AppearanceSettings(preferences);
        MontoyaApi api = mock(MontoyaApi.class, (method, args) -> {
            if (method.equals("userInterface")) return ui;
            throw new UnsupportedOperationException(method);
        });
        var panelRef = new AtomicReference<AppearancePanel>();
        var previewRef = new AtomicReference<JLabel>();
        var changed = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            var panel = new AppearancePanel(api, settings);
            panelRef.set(panel);
            var controls = controls(panel);
            var preview = (JLabel) previewScroll(panel).getViewport().getView();
            previewRef.set(preview);
            preview.addPropertyChangeListener("icon", event -> {
                if (event.getNewValue() != null) changed.countDown();
            });
            ((JComboBox<?>) controls.getComponent(2)).setSelectedIndex(2);
            ((JComboBox<?>) controls.getComponent(6)).setSelectedItem("18");
        });
        assertTrue(changed.await(10, TimeUnit.SECONDS), "preview did not render");
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(new AppearanceSettings.Defaults("dark", 18, 1.5f, 0), settings.defaults());
            assertEquals(settings.defaults(), new AppearanceSettings(preferences).defaults());
            var icon = (ImageIcon) previewRef.get().getIcon();
            assertNotNull(icon);
            var image = (BufferedImage) icon.getImage();
            assertEquals(0x2b2d30, image.getRGB(0, 0) & 0xffffff);
            var panel = panelRef.get();
            panel.setSize(2000, 1500);
            panel.doLayout();
            var container = (JPanel) panel.getComponent(1);
            container.doLayout();
            var scroll = previewScroll(panel);
            scroll.doLayout();
            assertEquals(scroll.getPreferredSize(), scroll.getSize());
            assertTrue(scroll.getHeight() < container.getHeight());
            assertFalse(scroll.getHorizontalScrollBar().isVisible());
            assertFalse(scroll.getVerticalScrollBar().isVisible());
            panel.setSize(220, 180);
            panel.doLayout();
            container.doLayout();
            scroll.doLayout();
            assertTrue(scroll.getWidth() < scroll.getPreferredSize().width);
            assertTrue(scroll.getHeight() < scroll.getPreferredSize().height);
            assertTrue(scroll.getHorizontalScrollBar().isVisible());
            assertTrue(scroll.getVerticalScrollBar().isVisible());
        });
        var oldCount = new AtomicReference<Integer>();
        var widthChanged = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            var image = (BufferedImage) ((ImageIcon) previewRef.get().getIcon()).getImage();
            oldCount.set(countOrange(image));
            previewRef.get().addPropertyChangeListener("icon", event -> {
                if (event.getNewValue() != null) widthChanged.countDown();
            });
            var controls = controls(panelRef.get());
            ((JSpinner) controls.getComponent(10)).setValue(4.0);
        });
        assertTrue(widthChanged.await(10, TimeUnit.SECONDS), "updated preview did not render");
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(new AppearanceSettings.Defaults("dark", 18, 4f, 0), settings.defaults());
            assertEquals(settings.defaults(), new AppearanceSettings(preferences).defaults());
            var image = (BufferedImage) ((ImageIcon) previewRef.get().getIcon()).getImage();
            assertTrue(countOrange(image) > oldCount.get());
        });
        var oldHeight = new AtomicReference<Integer>();
        var paddingChanged = new CountDownLatch(1);
        SwingUtilities.invokeAndWait(() -> {
            oldHeight.set(((ImageIcon) previewRef.get().getIcon()).getIconHeight());
            previewRef.get().addPropertyChangeListener("icon", event -> {
                if (event.getNewValue() != null) paddingChanged.countDown();
            });
            var controls = controls(panelRef.get());
            ((JSpinner) controls.getComponent(14)).setValue(3);
        });
        assertTrue(paddingChanged.await(10, TimeUnit.SECONDS), "padding preview did not render");
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(new AppearanceSettings.Defaults("dark", 18, 4f, 3), settings.defaults());
            assertEquals(settings.defaults(), new AppearanceSettings(preferences).defaults());
            assertEquals(7, ((ImageIcon) previewRef.get().getIcon()).getIconHeight() - oldHeight.get());
            var panel = panelRef.get();
            panel.setSize(2000, 1500);
            panel.doLayout();
            ((JPanel) panel.getComponent(1)).doLayout();
            var scroll = previewScroll(panel);
            assertEquals(scroll.getPreferredSize(), scroll.getSize());
            assertEquals(previewRef.get().getIcon().getIconHeight() + scroll.getInsets().top
                    + scroll.getInsets().bottom, scroll.getHeight());
        });
    }

    @Test
    void controlsStayOnOneRowAndScrollWhenNarrow() throws Exception {
        var settings = new AppearanceSettings(preferences);
        var rendered = new CountDownLatch(1);
        MontoyaApi api = mock(MontoyaApi.class, (method, args) -> {
            if (method.equals("userInterface")) return ui;
            throw new UnsupportedOperationException(method);
        });
        SwingUtilities.invokeAndWait(() -> {
            var panel = new AppearancePanel(api, settings);
            var preview = (JLabel) previewScroll(panel).getViewport().getView();
            preview.addPropertyChangeListener("icon", event -> {
                if (event.getNewValue() != null) rendered.countDown();
            });
            var scroll = (JScrollPane) ((JPanel) panel.getComponent(0)).getComponent(0);
            var controls = controls(panel);
            controls.setSize(controls.getPreferredSize());
            controls.doLayout();
            assertEquals(0, controls.getComponent(0).getX());
            assertTrue(controls.getComponent(2).getX() > controls.getComponent(0).getWidth());
            int center = controls.getComponent(2).getY() + controls.getComponent(2).getHeight() / 2;
            for (int index : new int[]{6, 10, 14}) {
                var component = controls.getComponent(index);
                assertTrue(Math.abs(center - component.getY() - component.getHeight() / 2) <= 1);
            }
            scroll.setSize(200, scroll.getPreferredSize().height);
            var event = new ComponentEvent(scroll, ComponentEvent.COMPONENT_RESIZED);
            for (var listener : scroll.getComponentListeners()) listener.componentResized(event);
            scroll.setSize(200, scroll.getPreferredSize().height);
            scroll.doLayout();
            assertTrue(scroll.getHorizontalScrollBar().isVisible());
            assertTrue(scroll.getViewport().getExtentSize().height >= controls.getPreferredSize().height);
            scroll.setSize(controls.getPreferredSize().width + 20, scroll.getPreferredSize().height);
            for (var listener : scroll.getComponentListeners()) listener.componentResized(event);
            assertEquals(controls.getPreferredSize().height, scroll.getPreferredSize().height);
        });
        assertTrue(rendered.await(10, TimeUnit.SECONDS), "preview did not render");
    }

    private static JPanel controls(AppearancePanel panel) {
        var heading = (JPanel) panel.getComponent(0);
        return (JPanel) ((JScrollPane) heading.getComponent(0)).getViewport().getView();
    }

    private static JScrollPane previewScroll(AppearancePanel panel) {
        return (JScrollPane) ((JPanel) panel.getComponent(1)).getComponent(0);
    }

    private static int countOrange(BufferedImage image) {
        int count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0xffffff) == 0xe67823) count++;
            }
        }
        return count;
    }

    private interface MockCall {
        Object call(String method, Object[] args);
    }

    private static <T> T mock(Class<T> type, MockCall call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> call.call(method.getName(), args)));
    }
}
