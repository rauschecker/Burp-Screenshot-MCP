package com.burpscreenshot;

import burp.api.montoya.ui.Theme;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.imageio.ImageIO;

final class ScreenshotRenderer {
    static final int MAX_MESSAGE_CHARS = 1_000_000;
    static final float DEFAULT_BORDER_WIDTH = 1.5f;
    static final float MIN_BORDER_WIDTH = 0.5f;
    static final float MAX_BORDER_WIDTH = 6f;
    static final int DEFAULT_PADDING = 0;
    static final int MAX_PADDING = 12;
    private static final int MAX_PANEL_WIDTH = 1000;
    private static final int MIN_PANEL_WIDTH = 420;
    private static final int MAX_HEIGHT = 1800;
    private static final int TEXT_PAD = 6;
    private static final int RIGHT = 12;
    private static final int DEFAULT_LINES = 40;
    private static final int MAX_LINES = 200;
    private static final int MAX_MATCHES = 10_000;

    private final Font editorFont;
    private final Font displayFont;
    private final Theme theme;
    private final Palette palette;

    ScreenshotRenderer(Font editorFont, Font displayFont, Theme theme) {
        this.editorFont = Objects.requireNonNull(editorFont);
        this.displayFont = Objects.requireNonNull(displayFont);
        this.theme = Objects.requireNonNull(theme);
        this.palette = theme == Theme.DARK
                ? new Palette(new Color(43, 45, 48), new Color(49, 51, 54),
                        new Color(220, 223, 228), new Color(140, 171, 226),
                        new Color(157, 160, 165), new Color(85, 88, 92), new Color(240, 117, 45))
                : new Palette(Color.WHITE, new Color(247, 247, 247),
                        new Color(32, 32, 32), new Color(0, 76, 158),
                        new Color(125, 125, 125), new Color(210, 210, 210), new Color(238, 109, 40));
    }

    private record Palette(Color background, Color gutter, Color text, Color header,
                           Color muted, Color border, Color accent) {
    }

    record Rule(String text, String side, Color color, float borderWidth, int padding) {
        Rule(String text, String side, Color color) {
            this(text, side, color, DEFAULT_BORDER_WIDTH, DEFAULT_PADDING);
        }

        Rule(String text, String side, Color color, float borderWidth) {
            this(text, side, color, borderWidth, DEFAULT_PADDING);
        }
    }

    record Window(Integer start, Integer end, Integer center, Integer context) {
        boolean explicit() {
            return start != null || end != null || center != null || context != null;
        }
    }

    record Spec(int id, String view, int fontSize, Window requestWindow, Window responseWindow,
                List<Rule> highlights, List<Rule> redactions) {
    }

    record Result(byte[] png, String metadata) {
    }

    private record Row(String text, boolean[] mask, List<boolean[]> highlights, int line, boolean continuation,
                       int headerChars) {
    }

    private record Panel(String name, int width, int gutterWidth, List<Row> rows, int first, int last, int total, int[] highlights,
                         int[] redactions, boolean omittedBefore, boolean omittedAfter) {
    }

    Result render(Spec spec, String request, String response) throws IOException {
        if (spec.fontSize < 10 || spec.fontSize > 28) {
            throw new IllegalArgumentException("font_size must be between 10 and 28");
        }
        boolean showResponse = !spec.view.equals("request");
        if (!List.of("request", "response", "both").contains(spec.view)) {
            throw new IllegalArgumentException("view must be request, response, or both");
        }
        if (showResponse && response == null) {
            throw new IllegalArgumentException("The selected history item has no response");
        }
        validateRules(spec);
        Font font = editorFont.deriveFont((float) spec.fontSize);
        BufferedImage scratch = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        Graphics2D measure = scratch.createGraphics();
        try {
            measure.setFont(font);
            FontMetrics fm = measure.getFontMetrics();
            FontMetrics uiMetrics = measure.getFontMetrics(displayFont);
            int titleHeight = uiMetrics.getHeight() + 8;
            int tabHeight = uiMetrics.getHeight() + 8;
            int header = titleHeight + tabHeight;
            int paddingSpace = spec.highlights.stream()
                    .filter(rule -> rule.padding > 0)
                    .mapToInt(rule -> rule.padding + (int) Math.ceil(rule.borderWidth))
                    .max().orElse(0);
            int rightOverhang = Math.max(0, paddingSpace - RIGHT);
            int rowHeight = fm.getHeight() + 2;
            int maxRows = (MAX_HEIGHT - header - 20) / rowHeight;
            if (maxRows < 1) throw new IllegalArgumentException("Burp display font is too large to render");
            List<Panel> panels = panels(spec, request, response, fm, maxRows, rightOverhang);
            int topSpace = topOverhang(panels, spec.highlights, rowHeight);
            int allowedRows = (MAX_HEIGHT - header - 20 - topSpace) / rowHeight;
            if (panels.stream().anyMatch(panel -> panel.rows.size() > allowedRows)) {
                if (allowedRows < 1) throw new IllegalArgumentException("Selected viewport does not fit");
                panels = panels(spec, request, response, fm, allowedRows, rightOverhang);
                topSpace = topOverhang(panels, spec.highlights, rowHeight);
            }
            for (int i = 0; i < spec.redactions.size(); i++) {
                int count = 0;
                for (Panel panel : panels) count += panel.redactions[i];
                if (count == 0) {
                    throw new IllegalArgumentException("A requested redaction did not match a selected message");
                }
            }
            int width = panels.stream().mapToInt(Panel::width).sum();
            int rows = panels.stream().mapToInt(p -> p.rows.size()).max().orElse(0);
            int height = header + topSpace + Math.max(1, rows) * rowHeight + 20;
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setColor(palette.background);
                g.fillRect(0, 0, width, height);
                g.setFont(font);
                int x = 0;
                for (Panel panel : panels) {
                    drawPanel(g, panel, x, height, titleHeight, tabHeight, rowHeight, topSpace,
                            fm, uiMetrics, spec.highlights);
                    x += panel.width;
                }
            } finally {
                g.dispose();
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", output)) {
                throw new IOException("PNG encoder unavailable");
            }
            StringBuilder metadata = new StringBuilder("history_id=").append(spec.id)
                    .append("; dimensions=").append(width).append('x').append(height)
                    .append("; theme=").append(theme.name().toLowerCase(java.util.Locale.ROOT))
                    .append("; font_size=").append(spec.fontSize);
            for (Panel panel : panels) {
                metadata.append("; ").append(panel.name).append(" lines=")
                        .append(panel.first).append('-').append(panel.last).append('/').append(panel.total)
                        .append(", omitted_before=").append(panel.omittedBefore)
                        .append(", omitted_after=").append(panel.omittedAfter)
                        .append(", highlight_matches=").append(java.util.Arrays.toString(panel.highlights))
                        .append(", redaction_matches=").append(java.util.Arrays.toString(panel.redactions));
            }
            return new Result(output.toByteArray(), metadata.toString());
        } finally {
            measure.dispose();
        }
    }

    private static List<Panel> panels(Spec spec, String request, String response, FontMetrics fm, int maxRows,
                                      int rightOverhang) {
        List<Panel> panels = new ArrayList<>();
        if (!spec.view.equals("response")) {
            panels.add(panel("request", request, spec.requestWindow, spec, fm, maxRows, rightOverhang));
        }
        if (!spec.view.equals("request")) {
            panels.add(panel("response", response, spec.responseWindow, spec, fm, maxRows, rightOverhang));
        }
        return panels;
    }

    private static int topOverhang(List<Panel> panels, List<Rule> highlights, int rowHeight) {
        int overhang = 0;
        for (Panel panel : panels) {
            for (int row = 0; row < panel.rows.size(); row++) {
                Row current = panel.rows.get(row);
                for (int h = 0; h < highlights.size(); h++) {
                    Rule rule = highlights.get(h);
                    int needed = rule.padding == 0 ? 0
                            : rule.padding + (int) Math.ceil(rule.borderWidth) - row * rowHeight;
                    if (needed <= overhang) continue;
                    boolean[] marks = current.highlights.get(h);
                    for (int i = 0; i < marks.length; i++) {
                        if (marks[i] && !current.mask[i]) {
                            overhang = needed;
                            break;
                        }
                    }
                }
            }
        }
        return overhang;
    }

    private static void validateRules(Spec spec) {
        if (spec.highlights.size() > 32 || spec.redactions.size() > 32) {
            throw new IllegalArgumentException("At most 32 highlights and 32 redactions are allowed");
        }
        for (Rule rule : concat(spec.highlights, spec.redactions)) {
            if (rule.text == null || rule.text.isEmpty() || rule.text.length() > 4096) {
                throw new IllegalArgumentException("Rule text must contain 1 to 4096 characters");
            }
            if (!List.of("request", "response", "both").contains(rule.side)) {
                throw new IllegalArgumentException("Rule side must be request, response, or both");
            }
            if (!spec.view.equals("both") && !rule.side.equals("both") && !rule.side.equals(spec.view)) {
                throw new IllegalArgumentException("Rule targets an unselected side");
            }
        }
        for (Rule rule : spec.highlights) {
            if (!Float.isFinite(rule.borderWidth)
                    || rule.borderWidth < MIN_BORDER_WIDTH || rule.borderWidth > MAX_BORDER_WIDTH) {
                throw new IllegalArgumentException("Highlight border_width must be between 0.5 and 6 pixels");
            }
            if (rule.padding < 0 || rule.padding > MAX_PADDING) {
                throw new IllegalArgumentException("Highlight padding must be between 0 and 12 pixels");
            }
        }
    }

    private static List<Rule> concat(List<Rule> a, List<Rule> b) {
        List<Rule> result = new ArrayList<>(a);
        result.addAll(b);
        return result;
    }

    private static Panel panel(String name, String raw, Window window, Spec spec, FontMetrics fm, int maxRows,
                               int rightOverhang) {
        if (raw == null || raw.length() > MAX_MESSAGE_CHARS) {
            throw new IllegalArgumentException("Message is missing or exceeds the 1,000,000 character limit");
        }
        String text = normalize(raw);
        boolean[] mask = new boolean[text.length()];
        int[] redactions = new int[spec.redactions.size()];
        for (int i = 0; i < redactions.length; i++) {
            Rule rule = spec.redactions.get(i);
            if (applies(rule, name)) redactions[i] = mark(text, normalize(rule.text), mask);
        }
        List<boolean[]> highlights = new ArrayList<>();
        int[] counts = new int[spec.highlights.size()];
        for (int i = 0; i < counts.length; i++) {
            boolean[] marks = new boolean[text.length()];
            Rule rule = spec.highlights.get(i);
            if (applies(rule, name)) counts[i] = mark(text, normalize(rule.text), marks);
            highlights.add(marks);
        }
        char[] safeChars = text.toCharArray();
        for (int i = 0; i < safeChars.length; i++) {
            if (mask[i] && safeChars[i] != '\n') safeChars[i] = '*';
        }
        String safe = new String(safeChars);
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < safe.length(); i++) {
            if (safe.charAt(i) == '\n') starts.add(i + 1);
        }
        int total = starts.size();
        int first = 1;
        int last = Math.min(total, DEFAULT_LINES);
        if (window != null && window.explicit()) {
            if (window.start != null || window.end != null) {
                if (window.start == null || window.end == null || window.center != null || window.context != null) {
                    throw new IllegalArgumentException("Specify start_line and end_line, or center_line and context");
                }
                first = window.start;
                last = window.end;
            } else {
                if (window.center == null || window.context == null || window.context < 0
                        || window.center < 1 || window.center > total) {
                    throw new IllegalArgumentException("Invalid center_line or context");
                }
                first = Math.max(1, window.center - window.context);
                last = (int) Math.min(total, (long) window.center + window.context);
            }
        }
        if (first < 1 || last < first || last > total || last - first + 1 > MAX_LINES) {
            throw new IllegalArgumentException("Viewport is outside the message or exceeds 200 lines");
        }
        int gutterWidth = Math.max(30, fm.stringWidth(Integer.toString(total)) + 16);
        int panelWidth = measureWidth(safe, starts, first, last, fm, gutterWidth, rightOverhang);
        int bodyStart = safe.indexOf("\n\n");
        if (bodyStart < 0) bodyStart = safe.length();
        List<Row> rows = new ArrayList<>();
        int actualLast = first - 1;
        for (int line = first; line <= last; line++) {
            int start = starts.get(line - 1);
            int end = line < total ? starts.get(line) - 1 : safe.length();
            int headerEnd = headerNameEnd(safe, start, end, line, bodyStart);
            List<Row> wrapped = wrap(safe, mask, highlights, start, end, line, headerEnd, fm, panelWidth, gutterWidth,
                    rightOverhang, maxRows - rows.size() + 1);
            if (rows.size() + wrapped.size() > maxRows) {
                if (window != null && window.explicit() || rows.isEmpty()) {
                    throw new IllegalArgumentException("Selected viewport does not fit; choose fewer or shorter lines");
                }
                break;
            }
            rows.addAll(wrapped);
            actualLast = line;
        }
        return new Panel(name, panelWidth, gutterWidth, rows, first, actualLast, total, counts, redactions,
                first > 1, actualLast < total);
    }

    private static int headerNameEnd(String safe, int start, int end, int line, int bodyStart) {
        if (line == 1 || start >= bodyStart) return start;
        int colon = safe.indexOf(':', start);
        if (colon <= start || colon >= end) return start;
        for (int i = start; i < colon; i++) {
            char c = safe.charAt(i);
            if (!(c >= 'a' && c <= 'z') && !(c >= 'A' && c <= 'Z')
                    && !(c >= '0' && c <= '9') && "!#$%&'*+-.^_`|~".indexOf(c) < 0) return start;
        }
        return colon + 1;
    }

    private static int measureWidth(String safe, List<Integer> starts, int first, int last, FontMetrics fm,
                                    int gutterWidth, int rightOverhang) {
        int widest = 0;
        int limit = MAX_PANEL_WIDTH - gutterWidth - TEXT_PAD - RIGHT - rightOverhang;
        for (int line = first; line <= last; line++) {
            int end = line < starts.size() ? starts.get(line) - 1 : safe.length();
            int width = 0;
            for (int pos = starts.get(line - 1); pos < end && width < limit;) {
                int cp = safe.codePointAt(pos);
                width += glyphWidth(fm, cp);
                pos += Character.charCount(cp);
            }
            widest = Math.max(widest, width);
        }
        return Math.max(MIN_PANEL_WIDTH,
                Math.min(MAX_PANEL_WIDTH, gutterWidth + TEXT_PAD + RIGHT + rightOverhang + widest + 2));
    }

    private static String normalize(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static boolean applies(Rule rule, String side) {
        return rule.side.equals("both") || rule.side.equals(side);
    }

    private static int mark(String text, String needle, boolean[] positions) {
        int count = 0;
        for (int from = 0, at; (at = text.indexOf(needle, from)) >= 0; from = at + 1) {
            if (++count > MAX_MATCHES) throw new IllegalArgumentException("Too many rule matches");
            java.util.Arrays.fill(positions, at, at + needle.length(), true);
        }
        return count;
    }

    private static List<Row> wrap(String safe, boolean[] mask, List<boolean[]> highlights,
                                  int start, int end, int line, int headerEnd, FontMetrics fm, int panelWidth,
                                  int gutterWidth, int rightOverhang, int rowLimit) {
        List<Row> rows = new ArrayList<>();
        int pos = start;
        do {
            int rowStart = pos;
            int width = 0;
            while (pos < end) {
                int cp = safe.codePointAt(pos);
                int chars = Character.charCount(cp);
                int next = glyphWidth(fm, cp);
                if (width + next > panelWidth - gutterWidth - TEXT_PAD - RIGHT - rightOverhang && pos > rowStart) break;
                width += next;
                pos += chars;
            }
            List<boolean[]> rowHighlights = new ArrayList<>();
            for (boolean[] marks : highlights) rowHighlights.add(java.util.Arrays.copyOfRange(marks, rowStart, pos));
            rows.add(new Row(safe.substring(rowStart, pos), java.util.Arrays.copyOfRange(mask, rowStart, pos),
                    rowHighlights, line, rowStart != start, Math.max(0, Math.min(pos, headerEnd) - rowStart)));
            if (rows.size() >= rowLimit) break;
        } while (pos < end);
        return rows;
    }

    private static int glyphWidth(FontMetrics fm, int cp) {
        return cp == '\t' ? fm.charWidth(' ') * 4 : fm.stringWidth(new String(Character.toChars(cp)));
    }

    private void drawPanel(Graphics2D g, Panel panel, int x, int height, int titleHeight, int tabHeight,
                           int rowHeight, int topSpace, FontMetrics fm, FontMetrics uiMetrics, List<Rule> highlights) {
        g.setStroke(new BasicStroke(1f));
        int header = titleHeight + tabHeight;
        g.setColor(palette.gutter);
        g.fillRect(x, header, panel.gutterWidth, height - header);
        g.setColor(palette.border);
        g.drawLine(x + panel.width - 1, 0, x + panel.width - 1, height);
        g.drawLine(x, header - 1, x + panel.width - 1, header - 1);
        g.drawLine(x + panel.gutterWidth - 1, header, x + panel.gutterWidth - 1, height);
        g.setFont(displayFont.deriveFont(Font.BOLD));
        g.setColor(palette.text);
        g.drawString(panel.name.equals("request") ? "Request" : "Response", x + 10, 4 + uiMetrics.getAscent());
        g.setFont(displayFont);
        int tabX = x + 10;
        int tabBaseline = titleHeight + 3 + uiMetrics.getAscent();
        g.setColor(palette.muted);
        g.drawString("Pretty", tabX, tabBaseline);
        tabX += uiMetrics.stringWidth("Pretty") + 18;
        g.setColor(palette.text);
        g.drawString("Raw", tabX, tabBaseline);
        g.setColor(palette.accent);
        g.fillRect(tabX - 2, header - 3, uiMetrics.stringWidth("Raw") + 4, 3);
        tabX += uiMetrics.stringWidth("Raw") + 18;
        g.setColor(palette.muted);
        g.drawString("Hex", tabX, tabBaseline);
        g.setFont(editorFont.deriveFont((float) fm.getFont().getSize2D()));
        java.awt.Shape panelClip = g.getClip();
        g.clipRect(x, header, panel.width - 1, height - header);
        for (int row = 0; row < panel.rows.size(); row++) {
            Row current = panel.rows.get(row);
            int textTop = header + topSpace + row * rowHeight;
            int textLeft = x + panel.gutterWidth + TEXT_PAD;
            int[] offsets = new int[current.text.length() + 1];
            for (int i = 0; i < current.text.length();) {
                int cp = current.text.codePointAt(i);
                int chars = Character.charCount(cp);
                for (int j = 1; j < chars; j++) offsets[i + j] = offsets[i];
                offsets[i + chars] = offsets[i] + glyphWidth(fm, cp);
                i += chars;
            }
            for (int h = 0; h < highlights.size(); h++) {
                boolean[] marks = current.highlights.get(h);
                int start = -1;
                for (int i = 0; i <= current.text.length(); i++) {
                    boolean active = i < current.text.length() && marks[i] && !current.mask[i];
                    if (active && start < 0) start = i;
                    if (!active && start >= 0) {
                        g.setColor(highlights.get(h).color);
                        float borderWidth = highlights.get(h).borderWidth;
                        g.setStroke(new BasicStroke(borderWidth));
                        int padding = highlights.get(h).padding;
                        if (padding == 0) {
                            java.awt.Shape clip = g.getClip();
                            g.clipRect(x + panel.gutterWidth, textTop,
                                    panel.width - panel.gutterWidth - 1, rowHeight);
                            int inset = Math.max(1, (int) Math.ceil(borderWidth / 2));
                            g.drawRect(textLeft + offsets[start], textTop + inset,
                                    Math.max(1, offsets[i] - offsets[start]),
                                    Math.max(0, fm.getHeight() + 2 - 2 * inset - 1));
                            g.setClip(clip);
                        } else {
                            float halfStroke = borderWidth / 2;
                            float left = textLeft + offsets[start] - padding - halfStroke;
                            float right = textLeft + offsets[i] + padding + halfStroke;
                            float upper = textTop - padding - halfStroke;
                            float lower = textTop + fm.getHeight() + padding + halfStroke;
                            g.draw(new Rectangle2D.Float(left, upper, right - left, lower - upper));
                        }
                        start = -1;
                    }
                }
            }
        }
        g.setClip(panelClip);
        for (int row = 0; row < panel.rows.size(); row++) {
            Row current = panel.rows.get(row);
            int textTop = header + topSpace + row * rowHeight;
            int baseline = textTop + fm.getAscent();
            g.setColor(palette.muted);
            String number = current.continuation ? "-" : Integer.toString(current.line);
            g.drawString(number, x + panel.gutterWidth - 8 - fm.stringWidth(number), baseline);
            int cursor = x + panel.gutterWidth + TEXT_PAD;
            for (int i = 0; i < current.text.length();) {
                int cp = current.text.codePointAt(i);
                int chars = Character.charCount(cp);
                String glyph = new String(Character.toChars(cp));
                int width = glyphWidth(fm, cp);
                if (current.mask[i]) {
                    g.setColor(Color.BLACK);
                    g.fillRect(cursor, textTop + 1, Math.max(1, width), fm.getHeight() - 1);
                } else {
                    if (cp != '\t') {
                        g.setColor(i < current.headerChars ? palette.header : palette.text);
                        g.drawString(glyph, cursor, baseline);
                    }
                }
                cursor += width;
                i += chars;
            }
        }
    }
}
