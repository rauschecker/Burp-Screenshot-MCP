package com.burpscreenshot;

import burp.api.montoya.http.message.HttpMessage;
import burp.api.montoya.ui.UserInterface;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema;
import java.awt.Color;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;

final class ScreenshotTool {
    private final HistoryLookup lookup;
    private final UserInterface userInterface;
    private final AppearanceSettings appearance;
    private final ScreenshotFileStore fileStore;
    private final Semaphore rendering = new Semaphore(1);

    ScreenshotTool(HistoryLookup lookup, UserInterface userInterface, AppearanceSettings appearance,
                   ScreenshotFileStore fileStore) {
        this.lookup = Objects.requireNonNull(lookup);
        this.userInterface = Objects.requireNonNull(userInterface);
        this.appearance = Objects.requireNonNull(appearance);
        this.fileStore = Objects.requireNonNull(fileStore);
    }

    static McpSchema.Tool definition() {
        try (InputStream stream = ScreenshotTool.class.getResourceAsStream("/screenshot-schema.json")) {
            if (stream == null) throw new IllegalStateException("Screenshot tool schema is missing");
            return McpSchema.Tool.builder("screenshot_history", McpJsonDefaults.getMapper(),
                    new String(stream.readAllBytes(), StandardCharsets.UTF_8))
                    .description("Render a Burp HTTP history item as PNG. By default, the image is returned directly "
                            + "as image/png MCP image content and is not saved to disk. Set output_mode to file to save "
                            + "the PNG in the folder configured in the Screenshot MCP tab and return JSON text containing "
                            + "its absolute file_path, mime_type and metadata. "
                            + "Saved files remain until deleted. User-specified redactions are opaque. "
                            + "Strings match normalized UTF-8 message text.")
                    .build();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read screenshot tool schema", e);
        }
    }

    McpSchema.CallToolResult call(Map<String, Object> args) {
        if (!rendering.tryAcquire()) return error("A screenshot is already being rendered; try again");
        try {
            String outputMode = (String) args.getOrDefault("output_mode", "inline");
            if (!outputMode.equals("inline") && !outputMode.equals("file")) {
                throw new IllegalArgumentException("output_mode must be inline or file");
            }
            var file = outputMode.equals("file") ? fileStore.nextPath() : null;
            String themeOverride = (String) args.get("theme");
            Integer fontOverride = args.containsKey("font_size") ? ((Number) args.get("font_size")).intValue() : null;
            var style = appearance.resolve(userInterface, themeOverride, fontOverride);
            var spec = parse(args, style.fontSize(), style.borderWidth(), style.padding());
            var item = lookup.find(spec.id());
            String request = spec.view().equals("response") ? null : messageText(item.request());
            String response = spec.view().equals("request") ? null
                    : item.hasResponse() ? messageText(item.response()) : null;
            var image = new ScreenshotRenderer(style.editorFont(), style.displayFont(), style.theme())
                    .render(spec, request, response);
            if (file != null) {
                String result = McpJsonDefaults.getMapper().writeValueAsString(Map.of(
                        "file_path", file.toString(), "mime_type", "image/png", "metadata", image.metadata()));
                fileStore.write(file, image.png());
                return McpSchema.CallToolResult.builder().addTextContent(result).isError(false).build();
            }
            return McpSchema.CallToolResult.builder()
                    .addTextContent(image.metadata())
                    .addContent(McpSchema.ImageContent.builder(
                            Base64.getEncoder().encodeToString(image.png()), "image/png").build())
                    .isError(false).build();
        } catch (IllegalArgumentException | IllegalStateException e) {
            return error(e.getMessage());
        } catch (SecurityException e) {
            return error("Access to the screenshot folder was denied");
        } catch (IOException e) {
            return error(e.getMessage() == null ? "Unable to process screenshot" : e.getMessage());
        } finally {
            rendering.release();
        }
    }

    private static McpSchema.CallToolResult error(String message) {
        return McpSchema.CallToolResult.builder().addTextContent(message).isError(true).build();
    }

    private static String messageText(HttpMessage message) {
        if (message == null) throw new IllegalArgumentException("The selected message is unavailable");
        String encoding = message.headerValue("Content-Encoding");
        if (encoding != null && !encoding.isBlank() && !encoding.equalsIgnoreCase("identity")) {
            throw new IllegalArgumentException("Encoded message bodies are not supported");
        }
        var bytes = message.toByteArray();
        if (bytes.length() > ScreenshotRenderer.MAX_MESSAGE_CHARS * 4) {
            throw new IllegalArgumentException("Message exceeds the byte limit");
        }
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.getBytes())).toString();
            if (text.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                    && cp != '\r' && cp != '\n' && cp != '\t')) {
                throw new IllegalArgumentException("Message contains binary or unsupported control characters");
            }
            return text;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Message is not valid UTF-8 text");
        }
    }

    private static ScreenshotRenderer.Spec parse(Map<String, Object> args, int defaultFontSize,
                                                 float defaultBorderWidth, int defaultPadding) {
        int id = ((Number) args.get("history_id")).intValue();
        String view = (String) args.get("view");
        if (view.equals("request") && args.containsKey("response_viewport")
                || view.equals("response") && args.containsKey("request_viewport")) {
            throw new IllegalArgumentException("A viewport targets an unselected message");
        }
        int size = defaultFontSize;
        return new ScreenshotRenderer.Spec(id, view, size,
                window(args.get("request_viewport")), window(args.get("response_viewport")),
                rules(args.get("highlights"), true, defaultBorderWidth, defaultPadding),
                rules(args.get("redactions"), false, defaultBorderWidth, defaultPadding));
    }

    private static ScreenshotRenderer.Window window(Object value) {
        if (value == null) return null;
        Map<?, ?> map = (Map<?, ?>) value;
        return new ScreenshotRenderer.Window(number(map.get("start_line")), number(map.get("end_line")),
                number(map.get("center_line")), number(map.get("context")));
    }

    private static Integer number(Object value) {
        return value == null ? null : ((Number) value).intValue();
    }

    private static List<ScreenshotRenderer.Rule> rules(Object value, boolean highlight, float defaultBorderWidth,
                                                        int defaultPadding) {
        if (value == null) return List.of();
        List<ScreenshotRenderer.Rule> result = new ArrayList<>();
        for (Object element : (List<?>) value) {
            Map<?, ?> map = (Map<?, ?>) element;
            String side = map.containsKey("side") ? (String) map.get("side") : "both";
            Color color = highlight ? Color.decode((String) map.get("color")) : Color.BLACK;
            float width = highlight && map.containsKey("border_width")
                    ? ((Number) map.get("border_width")).floatValue() : defaultBorderWidth;
            int padding = highlight && map.containsKey("padding")
                    ? ((Number) map.get("padding")).intValue() : defaultPadding;
            result.add(new ScreenshotRenderer.Rule((String) map.get("text"), side, color, width, padding));
        }
        return List.copyOf(result);
    }
}
