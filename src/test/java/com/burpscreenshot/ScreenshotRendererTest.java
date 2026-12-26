package com.burpscreenshot;

import burp.api.montoya.ui.Theme;
import java.awt.Color;
import java.awt.Font;
import java.io.ByteArrayInputStream;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScreenshotRendererTest {
    private static ScreenshotRenderer renderer(Theme theme) {
        return new ScreenshotRenderer(new Font(Font.MONOSPACED, Font.PLAIN, 14),
                new Font(Font.DIALOG, Font.PLAIN, 12), theme);
    }

    private static ScreenshotRenderer.Spec spec(String view, ScreenshotRenderer.Window request,
                                                 ScreenshotRenderer.Window response,
                                                 List<ScreenshotRenderer.Rule> highlights,
                                                 List<ScreenshotRenderer.Rule> redactions) {
        return new ScreenshotRenderer.Spec(42, view, 14, request, response, highlights, redactions);
    }

    @Test
    void redactionProducesIdenticalPixelsForDifferentSecrets() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        var a = renderer.render(spec("request", null, null, List.of(),
                        List.of(new ScreenshotRenderer.Rule("alpha", "request", Color.BLACK))),
                "Authorization: alpha", null);
        var b = renderer.render(spec("request", null, null, List.of(),
                        List.of(new ScreenshotRenderer.Rule("omega", "request", Color.BLACK))),
                "Authorization: omega", null);
        assertArrayEquals(a.png(), b.png());
        assertFalse(a.metadata().contains("alpha"));
    }

    @Test
    void redactsOverlappingAndMultilineMatchesBeforeDrawingHighlights() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        var a = renderer.render(spec("request", null, null,
                        List.of(new ScreenshotRenderer.Rule("aba", "request", Color.RED)),
                        List.of(new ScreenshotRenderer.Rule("aba", "request", Color.BLACK),
                                new ScreenshotRenderer.Rule("ba\nse", "request", Color.BLACK))),
                "ababa\nsecret", null);
        var b = renderer.render(spec("request", null, null,
                        List.of(new ScreenshotRenderer.Rule("xxx", "request", Color.RED)),
                        List.of(new ScreenshotRenderer.Rule("xxx", "request", Color.BLACK),
                                new ScreenshotRenderer.Rule("xx\nse", "request", Color.BLACK))),
                "xxxxx\nsecret", null);
        assertArrayEquals(a.png(), b.png());
        assertTrue(a.metadata().contains("redaction_matches=[2, 1]"));
    }

    @Test
    void highlightsChangePixelsAndBothPanelsReportActualLines() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        var plain = renderer.render(spec("both", new ScreenshotRenderer.Window(2, 2, null, null),
                        new ScreenshotRenderer.Window(null, null, 2, 1), List.of(), List.of()),
                "one\nneedle\nthree", "a\nb\nc\nd");
        var marked = renderer.render(spec("both", new ScreenshotRenderer.Window(2, 2, null, null),
                        new ScreenshotRenderer.Window(null, null, 2, 1),
                        List.of(new ScreenshotRenderer.Rule("needle", "request", Color.RED)), List.of()),
                "one\nneedle\nthree", "a\nb\nc\nd");
        assertFalse(java.util.Arrays.equals(plain.png(), marked.png()));
        int width = ImageIO.read(new ByteArrayInputStream(marked.png())).getWidth();
        assertTrue(width >= 840 && width <= 2000);
        assertTrue(marked.metadata().contains("request lines=2-2/3"));
        assertTrue(marked.metadata().contains("response lines=1-3/4"));
    }

    @Test
    void reportsMissingRedactionAndRejectsOversizeExplicitViewport() {
        var renderer = renderer(Theme.LIGHT);
        var missing = spec("request", null, null, List.of(),
                List.of(new ScreenshotRenderer.Rule("missing", "both", Color.BLACK)));
        assertThrows(IllegalArgumentException.class, () -> renderer.render(missing, "text", null));
        var window = new ScreenshotRenderer.Window(1, 1, null, null);
        var explicit = spec("request", window, null, List.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> renderer.render(explicit, "x".repeat(200_000), null));
        assertThrows(IllegalArgumentException.class, () -> renderer.render(
                spec("response", null, null, List.of(), List.of()), "request", null));
    }

    @Test
    void longMessagesDefaultToBoundedViewportWithoutShrinkingFont() throws Exception {
        var result = renderer(Theme.LIGHT).render(spec("request", null, null, List.of(), List.of()),
                "line\n".repeat(200), null);
        assertTrue(result.metadata().contains("request lines=1-40/201"));
        assertTrue(result.metadata().contains("omitted_after=true"));
    }

    @Test
    void wrapsLongHighlightedLinesAndMarksOmittedContent() throws Exception {
        String text = "a".repeat(180) + "marker" + "b".repeat(180) + "\nnext";
        var result = renderer(Theme.LIGHT).render(spec("request",
                        new ScreenshotRenderer.Window(1, 1, null, null), null,
                        List.of(new ScreenshotRenderer.Rule("marker", "request", Color.BLUE)), List.of()),
                text, null);
        var image = ImageIO.read(new ByteArrayInputStream(result.png()));
        assertTrue(image.getHeight() > 80);
        assertTrue(result.metadata().contains("highlight_matches=[1]"));
        assertTrue(result.metadata().contains("omitted_after=true"));
    }

    @Test
    void themesDifferAndRedactionsRemainOpaqueInBoth() throws Exception {
        var redacted = spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("alpha", "request", Color.RED)),
                List.of(new ScreenshotRenderer.Rule("alpha", "request", Color.BLACK)));
        var replacement = spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("omega", "request", Color.RED)),
                List.of(new ScreenshotRenderer.Rule("omega", "request", Color.BLACK)));
        byte[][] images = new byte[2][];
        int index = 0;
        for (Theme theme : Theme.values()) {
            var renderer = renderer(theme);
            var a = renderer.render(redacted, "GET / HTTP/1.1\nAuthorization: alpha", null);
            var b = renderer.render(replacement, "GET / HTTP/1.1\nAuthorization: omega", null);
            assertArrayEquals(a.png(), b.png());
            images[index++] = a.png();
        }
        assertFalse(java.util.Arrays.equals(images[0], images[1]));
    }

    @Test
    void configuredEditorFontChangesTheRenderedImage() throws Exception {
        var input = spec("request", null, null, List.of(), List.of());
        var mono = renderer(Theme.LIGHT).render(input, "GET / HTTP/1.1\nHost: example.test", null);
        var serif = new ScreenshotRenderer(new Font(Font.SERIF, Font.PLAIN, 14),
                new Font(Font.DIALOG, Font.PLAIN, 12), Theme.LIGHT)
                .render(input, "GET / HTTP/1.1\nHost: example.test", null);
        assertFalse(java.util.Arrays.equals(mono.png(), serif.png()));
    }

    @Test
    void highlightBorderWidthsAreIndependentAndValidated() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        String text = "GET /first HTTP/1.1\nHost: second.example";
        var thin = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("/first", "request", Color.RED, 1f),
                        new ScreenshotRenderer.Rule("second", "request", Color.BLUE, 1f)), List.of()),
                text, null);
        var thick = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("/first", "request", Color.RED, 6f),
                        new ScreenshotRenderer.Rule("second", "request", Color.BLUE, 1f)), List.of()),
                text, null);
        var thinImage = ImageIO.read(new ByteArrayInputStream(thin.png()));
        var thickImage = ImageIO.read(new ByteArrayInputStream(thick.png()));
        assertTrue(countColor(thickImage, Color.RED) > countColor(thinImage, Color.RED));
        assertEquals(countColor(thinImage, Color.BLUE), countColor(thickImage, Color.BLUE));
        assertThrows(IllegalArgumentException.class, () -> renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("/first", "request", Color.RED, 6.1f)), List.of()), text, null));
        assertThrows(IllegalArgumentException.class, () -> renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("/first", "request", Color.RED, 0.4f)), List.of()), text, null));
    }

    @Test
    void thickHighlightDoesNotPaintOverRedactionOnPreviousLine() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        String text = "GET / HTTP/1.1\nsecret\nhighlight";
        var redactions = List.of(new ScreenshotRenderer.Rule("secret", "request", Color.BLACK));
        var plain = renderer.render(spec("request", null, null, List.of(), redactions), text, null);
        var marked = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("highlight", "request", Color.RED, 6f)), redactions), text, null);
        var before = ImageIO.read(new ByteArrayInputStream(plain.png()));
        var after = ImageIO.read(new ByteArrayInputStream(marked.png()));
        var graphics = before.createGraphics();
        try {
            int header = 2 * (graphics.getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 12)).getHeight() + 8);
            int rowHeight = graphics.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 14)).getHeight() + 2;
            for (int y = header + rowHeight; y < header + 2 * rowHeight; y++) {
                for (int x = 0; x < before.getWidth(); x++) {
                    assertEquals(before.getRGB(x, y), after.getRGB(x, y));
                }
            }
        } finally {
            graphics.dispose();
        }
    }

    @Test
    void requestedSixPixelBorderIsRenderedAtFullThickness() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        String text = " ".repeat(20);
        var result = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule(text, "request", Color.RED, 6f)), List.of()), text, null);
        var image = ImageIO.read(new ByteArrayInputStream(result.png()));
        var graphics = image.createGraphics();
        try {
            int header = 2 * (graphics.getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 12)).getHeight() + 8);
            int middle = 30 + 6 + graphics.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 14))
                    .stringWidth(" ".repeat(10));
            int thickness = 0;
            while (image.getRGB(middle, header + thickness) == Color.RED.getRGB()) thickness++;
            assertEquals(6, thickness);
        } finally {
            graphics.dispose();
        }
    }

    @Test
    void paddingAddsTheRequestedSpaceOnEverySide() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        String text = " ".repeat(20);
        int padding = 3;
        int border = 2;
        var image = ImageIO.read(new ByteArrayInputStream(renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule(text, "request", Color.RED, border, padding)), List.of()),
                text, null).png()));
        var graphics = image.createGraphics();
        try {
            int header = 2 * (graphics.getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 12)).getHeight() + 8);
            var fm = graphics.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 14));
            int textLeft = 30 + 6;
            int textRight = textLeft + fm.stringWidth(text);
            int textTop = header + padding + border;
            int textBottom = textTop + fm.getHeight();
            int minX = image.getWidth(), maxX = -1, minY = image.getHeight(), maxY = -1;
            for (int y = header; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (image.getRGB(x, y) == Color.RED.getRGB()) {
                        minX = Math.min(minX, x);
                        maxX = Math.max(maxX, x);
                        minY = Math.min(minY, y);
                        maxY = Math.max(maxY, y);
                    }
                }
            }
            assertEquals(padding, textLeft - minX - border);
            assertEquals(padding, maxX - textRight - border + 1);
            assertEquals(padding, textTop - minY - border);
            assertEquals(padding, maxY - textBottom - border + 1);
        } finally {
            graphics.dispose();
        }
    }

    @Test
    void paddedHighlightsRespectRedactionsAndViewportLimits() throws Exception {
        var renderer = renderer(Theme.DARK);
        var highlight = List.of(new ScreenshotRenderer.Rule("prefix", "request", Color.RED, 6f, 12));
        var a = renderer.render(spec("request", null, null, highlight,
                        List.of(new ScreenshotRenderer.Rule("alpha", "request", Color.BLACK))),
                "prefix: alpha", null);
        var b = renderer.render(spec("request", null, null, highlight,
                        List.of(new ScreenshotRenderer.Rule("omega", "request", Color.BLACK))),
                "prefix: omega", null);
        assertArrayEquals(a.png(), b.png());
        var image = ImageIO.read(new ByteArrayInputStream(a.png()));
        var graphics = image.createGraphics();
        try {
            int header = 2 * (graphics.getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 12)).getHeight() + 8);
            var fm = graphics.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 14));
            int left = 30 + 6 + fm.stringWidth("prefix: ");
            int y = header + 18 + fm.getHeight() / 2;
            for (int x = left; x < left + fm.stringWidth("alpha"); x++) {
                assertEquals(Color.BLACK.getRGB(), image.getRGB(x, y));
            }
        } finally {
            graphics.dispose();
        }
        var viewport = new ScreenshotRenderer.Window(1, 60, null, null);
        var manyLines = renderer.render(spec("request", viewport, null, highlight, List.of()),
                "prefix\n".repeat(60), null);
        assertTrue(manyLines.metadata().contains("request lines=1-60/61"));
        assertThrows(IllegalArgumentException.class, () -> renderer.render(
                spec("request", null, null,
                        List.of(new ScreenshotRenderer.Rule("prefix", "request", Color.RED, 1f, 13)), List.of()),
                "prefix", null));
    }

    @Test
    void maximumPaddingKeepsRectangleInsideImageAtRightEdge() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        String text = " ".repeat(110) + "marker";
        var result = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("marker", "request", Color.RED, 6f, 12)), List.of()), text, null);
        var image = ImageIO.read(new ByteArrayInputStream(result.png()));
        var graphics = image.createGraphics();
        try {
            var fm = graphics.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 14));
            int maxX = -1;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (image.getRGB(x, y) == Color.RED.getRGB()) maxX = Math.max(maxX, x);
                }
            }
            assertEquals(30 + 6 + fm.stringWidth(text) + 12 + 6 - 1, maxX);
            assertTrue(maxX < image.getWidth() - 1);
        } finally {
            graphics.dispose();
        }
    }

    @Test
    void paddingChangesOnlyRectangleWithoutChangingTextRowSpacing() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        String text = "first\nsecond\nthird\ntarget\nfifth\nsixth";
        var unpadded = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("target", "request", Color.RED, 2f, 0)), List.of()),
                text, null);
        var padded = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("target", "request", Color.RED, 2f, 12)), List.of()),
                text, null);
        var before = ImageIO.read(new ByteArrayInputStream(unpadded.png()));
        var after = ImageIO.read(new ByteArrayInputStream(padded.png()));
        assertEquals(before.getWidth(), after.getWidth());
        assertEquals(before.getHeight(), after.getHeight());
        var graphics = before.createGraphics();
        try {
            int header = 2 * (graphics.getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 12)).getHeight() + 8);
            int rowHeight = graphics.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 14)).getHeight() + 2;
            for (int row : new int[]{0, 1, 5}) {
                for (int y = header + row * rowHeight; y < header + (row + 1) * rowHeight; y++) {
                    for (int x = 0; x < before.getWidth(); x++) {
                        assertEquals(before.getRGB(x, y), after.getRGB(x, y));
                    }
                }
            }
        } finally {
            graphics.dispose();
        }
    }

    @Test
    void paddedRectangleCannotPaintOverRedactionOnAnotherLine() throws Exception {
        var renderer = renderer(Theme.LIGHT);
        String text = "target\nsecret\nlast";
        var result = renderer.render(spec("request", null, null,
                List.of(new ScreenshotRenderer.Rule("target", "request", Color.RED, 6f, 12)),
                List.of(new ScreenshotRenderer.Rule("secret", "request", Color.BLACK))), text, null);
        var image = ImageIO.read(new ByteArrayInputStream(result.png()));
        var graphics = image.createGraphics();
        try {
            int header = 2 * (graphics.getFontMetrics(new Font(Font.DIALOG, Font.PLAIN, 12)).getHeight() + 8);
            var fm = graphics.getFontMetrics(new Font(Font.MONOSPACED, Font.PLAIN, 14));
            int textTop = header + 18 + fm.getHeight() + 2;
            int left = 30 + 6;
            for (int y = textTop + 1; y < textTop + fm.getHeight(); y++) {
                for (int x = left; x < left + fm.stringWidth("secret"); x++) {
                    assertEquals(Color.BLACK.getRGB(), image.getRGB(x, y));
                }
            }
        } finally {
            graphics.dispose();
        }
    }

    private static int countColor(java.awt.image.BufferedImage image, Color color) {
        int count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (image.getRGB(x, y) == color.getRGB()) count++;
            }
        }
        return count;
    }
}
