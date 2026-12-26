package com.burpscreenshot;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.proxy.ProxyHistoryFilter;
import burp.api.montoya.proxy.ProxyHttpRequestResponse;
import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.ui.Theme;
import burp.api.montoya.ui.UserInterface;
import io.modelcontextprotocol.json.McpJsonDefaults;
import java.awt.Font;
import java.lang.reflect.Proxy;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LocalMcpServerTest {
    @Test
    @Order(1)
    void requiresAuthRejectsOriginsAndServesMcpImage(@TempDir Path directory) throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        String token = "test-token";
        var activeToken = new AtomicReference<>(token);
        URI uri = URI.create("http://127.0.0.1:" + port + "/mcp");
        var client = HttpClient.newHttpClient();
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader incompatible = new ClassLoader(original) {
            @Override
            public java.util.Enumeration<java.net.URL> getResources(String name) throws java.io.IOException {
                if (name.startsWith("META-INF/services/io.modelcontextprotocol.")) {
                    return Collections.emptyEnumeration();
                }
                return super.getResources(name);
            }
        };
        LocalMcpServer started;
        var appearance = appearance();
        var files = fileStore();
        try {
            thread.setContextClassLoader(incompatible);
            started = new LocalMcpServer(port, activeToken, tool(
                    "GET / HTTP/1.1\r\nAuthorization: secret\r\n\r\n".getBytes(StandardCharsets.UTF_8), appearance, files));
            assertSame(incompatible, thread.getContextClassLoader());
        } finally {
            thread.setContextClassLoader(original);
        }
        try (var server = started) {
            var unauthorized = client.send(request(uri, null, null, "{}"), BodyHandlers.ofString());
            assertEquals(401, unauthorized.statusCode());
            var crossOrigin = client.send(request(uri, token, "https://example.test", "{}"), BodyHandlers.ofString());
            assertEquals(403, crossOrigin.statusCode());
            var init = client.send(request(uri, token, null,
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}"),
                    BodyHandlers.ofString());
            assertEquals(200, init.statusCode(), init.body());
            String session = init.headers().firstValue("mcp-session-id").orElseThrow();
            var notification = withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
            assertEquals(202, client.send(notification, BodyHandlers.ofString()).statusCode());
            var tools = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":16,\"method\":\"tools/list\"}"), BodyHandlers.ofString());
            assertEquals(200, tools.statusCode(), tools.body());
            assertTrue(tools.body().contains("Render a Burp HTTP history item as PNG. By default, the image is returned directly "
                    + "as image/png MCP image content and is not saved to disk. Set output_mode to file to save "
                    + "the PNG in the folder configured in the Screenshot MCP tab and return JSON text containing "
                    + "its absolute file_path, mime_type and metadata. Saved files remain until deleted. "
                    + "User-specified redactions are opaque. Strings match normalized UTF-8 message text."), tools.body());
            var call = withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"redactions\":[{\"text\":\"secret\"}]}}}");
            var result = client.send(call, BodyHandlers.ofString());
            assertEquals(200, result.statusCode(), result.body());
            assertTrue(result.body().contains("image/png"), result.body());
            assertTrue(result.body().contains("theme=dark; font_size=16"), result.body());
            assertFalse(result.body().contains("secret"));
            assertFalse(result.body().contains("\"isError\":true"), result.body());
            var data = Pattern.compile("\"data\"\\s*:\\s*\"([A-Za-z0-9+/=]+)\"").matcher(result.body());
            assertTrue(data.find());
            var image = ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(data.group(1))));
            assertNotNull(image);
            assertTrue(image.getWidth() > 0 && image.getHeight() > 0);
            String fileCall = "{\"jsonrpc\":\"2.0\",\"id\":17,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"output_mode\":\"file\",\"redactions\":[{\"text\":\"secret\"}]}}}";
            var missingFolder = client.send(withSession(uri, token, session, fileCall), BodyHandlers.ofString());
            assertTrue(missingFolder.body().contains("\"isError\":true"), missingFolder.body());
            assertTrue(missingFolder.body().contains("folder is not configured"), missingFolder.body());
            files.setDirectory(directory);
            var inlineWithFolder = client.send(call, BodyHandlers.ofString());
            assertEquals(imageData(result.body()), imageData(inlineWithFolder.body()));
            try (var entries = Files.list(directory)) {
                assertEquals(0, entries.count());
            }
            var saved = client.send(withSession(uri, token, session, fileCall), BodyHandlers.ofString());
            assertEquals(200, saved.statusCode(), saved.body());
            var savedResult = fileResult(saved.body());
            Path file = Path.of((String) savedResult.get("file_path"));
            assertTrue(file.isAbsolute());
            assertEquals(directory.toRealPath(), file.getParent());
            assertEquals("image/png", savedResult.get("mime_type"));
            assertTrue(((String) savedResult.get("metadata")).contains("history_id=42"));
            assertArrayEquals(Base64.getDecoder().decode(data.group(1)), Files.readAllBytes(file));
            var second = fileResult(client.send(withSession(uri, token, session, fileCall), BodyHandlers.ofString()).body());
            assertNotEquals(file.toString(), second.get("file_path"));
            assertTrue(Files.exists(file));
            Path unavailable = Files.createDirectory(directory.resolve("unavailable"));
            files.setDirectory(unavailable);
            Files.delete(unavailable);
            var unavailableResult = client.send(withSession(uri, token, session, fileCall), BodyHandlers.ofString());
            assertTrue(unavailableResult.body().contains("\"isError\":true"), unavailableResult.body());
            assertTrue(unavailableResult.body().contains("folder is unavailable"), unavailableResult.body());
            files.setDirectory(directory);
            var override = withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"theme\":\"light\",\"font_size\":12}}}");
            var overrideResult = client.send(override, BodyHandlers.ofString());
            assertTrue(overrideResult.body().contains("theme=light; font_size=12"), overrideResult.body());
            appearance.update(new AppearanceSettings.Defaults("light", 20, 4f, 3));
            var savedDefaults = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\"}}}"),
                    BodyHandlers.ofString());
            assertTrue(savedDefaults.body().contains("theme=light; font_size=20"), savedDefaults.body());
            var autoOverride = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"theme\":\"auto\"}}}"),
                    BodyHandlers.ofString());
            assertTrue(autoOverride.body().contains("theme=dark; font_size=20"), autoOverride.body());
            var defaultWidth = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"highlights\":[{\"text\":\"GET\",\"color\":\"#ff0000\"}]}}}"),
                    BodyHandlers.ofString());
            var explicitWidth = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"highlights\":[{\"text\":\"GET\",\"color\":\"#ff0000\",\"border_width\":4,\"padding\":3}]}}}"),
                    BodyHandlers.ofString());
            var differentWidth = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":13,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"highlights\":[{\"text\":\"GET\",\"color\":\"#ff0000\",\"border_width\":1}]}}}"),
                    BodyHandlers.ofString());
            assertEquals(imageData(defaultWidth.body()), imageData(explicitWidth.body()));
            assertNotEquals(imageData(defaultWidth.body()), imageData(differentWidth.body()));
            var differentPadding = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":14,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"highlights\":[{\"text\":\"GET\",\"color\":\"#ff0000\",\"padding\":0}]}}}"),
                    BodyHandlers.ofString());
            assertNotEquals(imageData(defaultWidth.body()), imageData(differentPadding.body()));
            var invalidPadding = client.send(withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":15,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"highlights\":[{\"text\":\"GET\",\"color\":\"#ff0000\",\"padding\":13}]}}}"),
                    BodyHandlers.ofString());
            assertTrue(invalidPadding.body().contains("\"isError\":true"), invalidPadding.body());
            var invalidRedaction = withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"redactions\":[{\"text\":\"missing\"}]}}}");
            var failure = client.send(invalidRedaction, BodyHandlers.ofString());
            assertTrue(failure.body().contains("\"isError\":true"), failure.body());
            assertFalse(failure.body().contains("missing"));
            var invalidSchema = withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"font_size\":2}}}");
            assertTrue(client.send(invalidSchema, BodyHandlers.ofString()).body().contains("\"isError\":true"));
            var invalidBorder = withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":8,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"highlights\":[{\"text\":\"GET\",\"color\":\"#ff0000\",\"border_width\":7}]}}}");
            assertTrue(client.send(invalidBorder, BodyHandlers.ofString()).body().contains("\"isError\":true"));
            var validBorder = withSession(uri, token, session,
                    "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\",\"highlights\":[{\"text\":\"GET\",\"color\":\"#ff0000\",\"border_width\":6}]}}}");
            assertTrue(client.send(validBorder, BodyHandlers.ofString()).body().contains("image/png"));
            activeToken.set("rotated-test-token");
            assertEquals(401, client.send(call, BodyHandlers.ofString()).statusCode());
            var afterRotation = withSession(uri, "rotated-test-token", session,
                    "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":{\"name\":\"screenshot_history\",\"arguments\":{\"history_id\":42,\"view\":\"request\"}}}");
            assertEquals(200, client.send(afterRotation, BodyHandlers.ofString()).statusCode());
        }
        assertThrows(java.io.IOException.class, () -> client.send(request(uri, token, null, "{}"), BodyHandlers.ofString()));
    }

    @Test
    void hostValidationRejectsUnexpectedNames() {
        assertTrue(LocalMcpServer.validHost("127.0.0.1:9879", 9879));
        assertTrue(LocalMcpServer.validHost("localhost:9879", 9879));
        assertFalse(LocalMcpServer.validHost("attacker.test:9879", 9879));
        assertFalse(LocalMcpServer.validHost("127.0.0.1:9878", 9879));
    }

    @Test
    void rejectsBinaryMessagesAndMissingResponses() {
        var binary = tool(new byte[]{'a', 0, 'b'});
        var binaryResult = binary.call(Map.of("history_id", 42, "view", "request"));
        assertTrue(binaryResult.isError());
        var missing = tool("GET /\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        var responseResult = missing.call(Map.of("history_id", 42, "view", "response"));
        assertTrue(responseResult.isError());
    }

    private static ScreenshotTool tool(byte[] raw) {
        return tool(raw, appearance());
    }

    private static ScreenshotFileStore fileStore() {
        Map<String, String> values = new HashMap<>();
        Preferences preferences = mock(Preferences.class, (method, args) -> switch (method) {
            case "getString" -> values.get(args[0]);
            case "setString" -> values.put((String) args[0], (String) args[1]);
            case "deleteString" -> values.remove(args[0]);
            default -> throw new UnsupportedOperationException(method);
        });
        return new ScreenshotFileStore(preferences);
    }

    private static Map<?, ?> fileResult(String response) throws Exception {
        String payload = response.startsWith("{") ? response : response.lines()
                .filter(line -> line.startsWith("data:"))
                .map(line -> line.substring(5).stripLeading())
                .collect(java.util.stream.Collectors.joining("\n"));
        Map<?, ?> root = McpJsonDefaults.getMapper().readValue(payload, Map.class);
        Map<?, ?> result = (Map<?, ?>) root.get("result");
        assertEquals(Boolean.FALSE, result.get("isError"));
        List<?> content = (List<?>) result.get("content");
        assertEquals(1, content.size());
        Map<?, ?> text = (Map<?, ?>) content.get(0);
        assertEquals("text", text.get("type"));
        return McpJsonDefaults.getMapper().readValue((String) text.get("text"), Map.class);
    }

    private static String imageData(String response) {
        var data = Pattern.compile("\"data\"\\s*:\\s*\"([A-Za-z0-9+/=]+)\"").matcher(response);
        assertTrue(data.find());
        return data.group(1);
    }

    private static AppearanceSettings appearance() {
        Preferences preferences = mock(Preferences.class, (method, args) -> {
            if (method.equals("getString") || method.equals("setString")) return null;
            throw new UnsupportedOperationException(method);
        });
        return new AppearanceSettings(preferences);
    }

    private static ScreenshotTool tool(byte[] raw, AppearanceSettings appearance) {
        return tool(raw, appearance, fileStore());
    }

    private static ScreenshotTool tool(byte[] raw, AppearanceSettings appearance, ScreenshotFileStore files) {
        UserInterface ui = mock(UserInterface.class, (method, args) -> switch (method) {
            case "currentTheme" -> Theme.DARK;
            case "currentEditorFont" -> new Font(Font.MONOSPACED, Font.PLAIN, 16);
            case "currentDisplayFont" -> new Font(Font.DIALOG, Font.PLAIN, 12);
            default -> throw new UnsupportedOperationException(method);
        });
        return new ScreenshotTool(lookup(raw), ui, appearance, files);
    }

    private static java.net.http.HttpRequest request(URI uri, String token, String origin, String body) {
        var builder = java.net.http.HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (origin != null) builder.header("Origin", origin);
        return builder.POST(BodyPublishers.ofString(body)).build();
    }

    private static java.net.http.HttpRequest withSession(URI uri, String token, String session, String body) {
        return java.net.http.HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .header("Authorization", "Bearer " + token)
                .header("Mcp-Session-Id", session)
                .header("MCP-Protocol-Version", "2025-11-25")
                .POST(BodyPublishers.ofString(body)).build();
    }

    private static HistoryLookup lookup(byte[] raw) {
        ByteArray bytes = mock(ByteArray.class, (method, args) -> switch (method) {
            case "length" -> raw.length;
            case "getBytes" -> raw;
            default -> throw new UnsupportedOperationException(method);
        });
        HttpRequest request = mock(HttpRequest.class, (method, args) -> switch (method) {
            case "headerValue" -> null;
            case "toByteArray" -> bytes;
            default -> throw new UnsupportedOperationException(method);
        });
        ProxyHttpRequestResponse item = mock(ProxyHttpRequestResponse.class, (method, args) -> switch (method) {
            case "id" -> 42;
            case "request" -> request;
            case "hasResponse" -> false;
            default -> throw new UnsupportedOperationException(method);
        });
        var proxy = mock(burp.api.montoya.proxy.Proxy.class, (method, args) -> {
            if (method.equals("history")) {
                return ((ProxyHistoryFilter) args[0]).matches(item) ? List.of(item) : List.of();
            }
            throw new UnsupportedOperationException(method);
        });
        MontoyaApi api = mock(MontoyaApi.class, (method, args) -> {
            if (method.equals("proxy")) return proxy;
            throw new UnsupportedOperationException(method);
        });
        return new HistoryLookup(api);
    }

    private interface MockCall {
        Object call(String method, Object[] args);
    }

    private static <T> T mock(Class<T> type, MockCall call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> call.call(method.getName(), args)));
    }
}
