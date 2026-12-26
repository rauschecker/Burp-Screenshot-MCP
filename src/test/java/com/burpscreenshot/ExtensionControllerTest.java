package com.burpscreenshot;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.persistence.Persistence;
import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.ui.Theme;
import burp.api.montoya.ui.UserInterface;
import java.awt.Font;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionControllerTest {
    @Test
    void controlsRotateSecretAndStopAndStartTheListener() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        var tab = new AtomicReference<JPanel>();
        var started = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var startedAgain = new CountDownLatch(1);
        var startCount = new AtomicInteger();
        Preferences preferences = mock(Preferences.class, (method, args) -> {
            if (method.equals("getString")) return null;
            throw new UnsupportedOperationException(method);
        });
        Persistence persistence = mock(Persistence.class, (method, args) -> {
            if (method.equals("preferences")) return preferences;
            throw new UnsupportedOperationException(method);
        });
        UserInterface ui = mock(UserInterface.class, (method, args) -> switch (method) {
            case "currentTheme" -> Theme.LIGHT;
            case "currentEditorFont" -> new Font(Font.MONOSPACED, Font.PLAIN, 14);
            case "currentDisplayFont" -> new Font(Font.DIALOG, Font.PLAIN, 12);
            case "registerSuiteTab" -> {
                var panel = (JPanel) args[1];
                tab.set(panel);
                var connection = (JPanel) panel.getComponent(0);
                var controls = (JPanel) connection.getComponent(0);
                ((JTextField) controls.getComponent(1)).setText(Integer.toString(port));
                ((JLabel) controls.getComponent(5)).addPropertyChangeListener("text", event -> {
                    if ("Stopped".equals(event.getNewValue())) stopped.countDown();
                    if ("Running".equals(event.getNewValue())) {
                        if (startCount.getAndIncrement() == 0) started.countDown();
                        else startedAgain.countDown();
                    }
                });
                yield null;
            }
            default -> throw new UnsupportedOperationException(method);
        });
        MontoyaApi api = mock(MontoyaApi.class, (method, args) -> switch (method) {
            case "persistence" -> persistence;
            case "userInterface" -> ui;
            default -> throw new UnsupportedOperationException(method);
        });
        var controller = new ExtensionController(api);
        try {
            controller.initialize();
            assertTrue(started.await(15, TimeUnit.SECONDS), "server did not start");
            var oldToken = new AtomicReference<String>();
            var newToken = new AtomicReference<String>();
            var stoppedToken = new AtomicReference<String>();
            SwingUtilities.invokeAndWait(() -> {
                var panel = tab.get();
                panel.setSize(panel.getPreferredSize());
                panel.doLayout();
                assertTrue(panel.getComponent(0).getX() >= 8);
                assertTrue(panel.getComponent(1).getX() >= 8);
                for (var component : panel.getComponents()) {
                    assertTrue(panel.getWidth() - component.getX() - component.getWidth() >= 8);
                }
                var connection = (JPanel) tab.get().getComponent(0);
                var controls = (JPanel) connection.getComponent(0);
                var scroll = (JScrollPane) connection.getComponent(1);
                var config = (JTextArea) scroll.getViewport().getView();
                var fileControls = (JPanel) connection.getComponent(2);
                connection.setSize(connection.getPreferredSize());
                connection.doLayout();
                fileControls.doLayout();
                assertTrue(fileControls.getY() + fileControls.getComponent(0).getY()
                        - (scroll.getY() + scroll.getHeight()) >= 8,
                        "screenshot folder controls should have space above them");
                scroll.setSize(scroll.getPreferredSize());
                scroll.doLayout();
                scroll.getViewport().doLayout();
                assertFalse(scroll.getVerticalScrollBar().isVisible(), "configuration should fit at its preferred size");
                assertTrue(scroll.getViewport().getViewSize().height <= scroll.getViewport().getExtentSize().height,
                        "configuration should fit without vertical scrolling");
                assertFalse(config.getText().contains("Screenshots may contain sensitive data"));
                oldToken.set(tokenFrom(config));
                assertEquals("Stop server", ((JButton) controls.getComponent(3)).getText());
                ((JButton) controls.getComponent(4)).doClick();
                newToken.set(tokenFrom(config));
                assertNotEquals(oldToken.get(), newToken.get());
                assertEquals("Secret rotated; update clients", ((JLabel) controls.getComponent(5)).getText());
            });
            URI uri = URI.create("http://127.0.0.1:" + port + "/mcp");
            var client = HttpClient.newHttpClient();
            assertEquals(401, client.send(initialize(uri, oldToken.get()), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, client.send(initialize(uri, newToken.get()), HttpResponse.BodyHandlers.ofString()).statusCode());
            SwingUtilities.invokeAndWait(() -> {
                var connection = (JPanel) tab.get().getComponent(0);
                var controls = (JPanel) connection.getComponent(0);
                ((JButton) controls.getComponent(3)).doClick();
            });
            assertTrue(stopped.await(15, TimeUnit.SECONDS), "server did not stop");
            SwingUtilities.invokeAndWait(() -> {
                var connection = (JPanel) tab.get().getComponent(0);
                var controls = (JPanel) connection.getComponent(0);
                assertEquals("Start server", ((JButton) controls.getComponent(3)).getText());
                assertTrue(((JButton) controls.getComponent(4)).isEnabled());
                ((JButton) controls.getComponent(4)).doClick();
                var config = (JTextArea) ((JScrollPane) connection.getComponent(1)).getViewport().getView();
                stoppedToken.set(tokenFrom(config));
                assertNotEquals(newToken.get(), stoppedToken.get());
                assertEquals("Stopped; secret rotated, update clients", ((JLabel) controls.getComponent(5)).getText());
            });
            assertThrows(java.io.IOException.class,
                    () -> client.send(initialize(uri, newToken.get()), HttpResponse.BodyHandlers.ofString()));
            SwingUtilities.invokeAndWait(() -> {
                var connection = (JPanel) tab.get().getComponent(0);
                var controls = (JPanel) connection.getComponent(0);
                ((JButton) controls.getComponent(3)).doClick();
            });
            assertTrue(startedAgain.await(15, TimeUnit.SECONDS), "server did not restart");
            assertEquals(401, client.send(initialize(uri, newToken.get()), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(200, client.send(initialize(uri, stoppedToken.get()), HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            controller.close();
        }
    }

    private static String tokenFrom(JTextArea config) {
        var match = Pattern.compile("Bearer ([A-Za-z0-9_-]+)").matcher(config.getText());
        assertTrue(match.find());
        return match.group(1);
    }

    private static HttpRequest initialize(URI uri, String token) {
        return HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}"))
                .build();
    }

    private interface MockCall {
        Object call(String method, Object[] args);
    }

    private static <T> T mock(Class<T> type, MockCall call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> call.call(method.getName(), args)));
    }
}
