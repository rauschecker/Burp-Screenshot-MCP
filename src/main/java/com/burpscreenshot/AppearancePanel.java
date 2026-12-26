package com.burpscreenshot;

import burp.api.montoya.MontoyaApi;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingWorker;

final class AppearancePanel extends JPanel {
    private static final String REQUEST = "GET /products?id=12 HTTP/1.1\r\n"
            + "Host: example.test\r\nAccept: application/json\r\nUser-Agent: Screenshot-MCP\r\n\r\n";
    private static final String RESPONSE = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n"
            + "Cache-Control: no-store\r\n\r\n{\"status\":\"ok\",\"items\":3}";
    private final MontoyaApi api;
    private final AppearanceSettings settings;
    private final JComboBox<String> theme = new JComboBox<>(new String[]{"Auto (Burp)", "Light", "Dark"});
    private final JComboBox<String> fontSize = new JComboBox<>();
    private final JSpinner borderWidth = new JSpinner(new SpinnerNumberModel(1.5, 0.5, 6.0, 0.5));
    private final JSpinner padding = new JSpinner(new SpinnerNumberModel(0, 0, 12, 1));
    private final JLabel preview = new JLabel("Rendering preview...", SwingConstants.LEFT);
    private final JLabel message = new JLabel("Render preview:");
    private boolean restoring;
    private long revision;

    AppearancePanel(MontoyaApi api, AppearanceSettings settings) {
        super(new BorderLayout(8, 8));
        this.api = api;
        this.settings = settings;
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 5));
        controls.add(new JLabel("Screenshot theme:"));
        controls.add(Box.createHorizontalStrut(5));
        controls.add(theme);
        controls.add(Box.createHorizontalStrut(5));
        controls.add(new JLabel("Font size:"));
        fontSize.addItem("Burp default");
        for (int i = 10; i <= 28; i++) fontSize.addItem(Integer.toString(i));
        controls.add(Box.createHorizontalStrut(5));
        controls.add(fontSize);
        controls.add(Box.createHorizontalStrut(5));
        controls.add(new JLabel("Border width (px):"));
        borderWidth.setEditor(new JSpinner.NumberEditor(borderWidth, "0.##"));
        controls.add(Box.createHorizontalStrut(5));
        controls.add(borderWidth);
        controls.add(Box.createHorizontalStrut(5));
        controls.add(new JLabel("Padding (px):"));
        controls.add(Box.createHorizontalStrut(5));
        controls.add(padding);
        JButton refresh = new JButton("Refresh preview");
        controls.add(Box.createHorizontalStrut(5));
        controls.add(refresh);
        JScrollPane controlsScroll = new JScrollPane(controls, JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        controlsScroll.setBorder(BorderFactory.createEmptyBorder());
        controlsScroll.setPreferredSize(new Dimension(0, controls.getPreferredSize().height));
        controlsScroll.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent event) {
                int height = controls.getPreferredSize().height;
                if (controls.getPreferredSize().width > controlsScroll.getWidth()) {
                    height += controlsScroll.getHorizontalScrollBar().getPreferredSize().height;
                }
                if (height != controlsScroll.getPreferredSize().height) {
                    controlsScroll.setPreferredSize(new Dimension(0, height));
                    controlsScroll.revalidate();
                }
            }
        });
        JPanel heading = new JPanel(new BorderLayout());
        heading.add(controlsScroll, BorderLayout.NORTH);
        heading.add(message, BorderLayout.SOUTH);
        add(heading, BorderLayout.NORTH);
        preview.setVerticalAlignment(SwingConstants.TOP);
        JPanel previewContainer = new JPanel(new GridBagLayout());
        var previewConstraints = new GridBagConstraints();
        previewConstraints.anchor = GridBagConstraints.NORTHWEST;
        previewConstraints.weightx = 1;
        previewConstraints.weighty = 1;
        previewContainer.add(new JScrollPane(preview), previewConstraints);
        add(previewContainer, BorderLayout.CENTER);
        restoreControls();
        theme.addActionListener(event -> changeSettings());
        fontSize.addActionListener(event -> changeSettings());
        borderWidth.addChangeListener(event -> changeSettings());
        padding.addChangeListener(event -> changeSettings());
        refresh.addActionListener(event -> renderPreview());
        renderPreview();
    }

    private void restoreControls() {
        restoring = true;
        try {
            var current = settings.defaults();
            theme.setSelectedIndex(switch (current.theme()) {
                case "auto" -> 0;
                case "light" -> 1;
                case "dark" -> 2;
                default -> throw new IllegalStateException("Invalid saved theme");
            });
            fontSize.setSelectedItem(current.fontSize() == null ? "Burp default" : current.fontSize().toString());
            borderWidth.setValue((double) current.borderWidth());
            padding.setValue(current.padding());
        } finally {
            restoring = false;
        }
    }

    private void changeSettings() {
        if (restoring) return;
        String selectedTheme = switch (theme.getSelectedIndex()) {
            case 0 -> "auto";
            case 1 -> "light";
            case 2 -> "dark";
            default -> throw new IllegalStateException("No theme selected");
        };
        Integer selectedSize = fontSize.getSelectedIndex() == 0 ? null
                : Integer.valueOf((String) fontSize.getSelectedItem());
        float selectedWidth = ((Number) borderWidth.getValue()).floatValue();
        int selectedPadding = ((Number) padding.getValue()).intValue();
        try {
            settings.update(new AppearanceSettings.Defaults(selectedTheme, selectedSize, selectedWidth, selectedPadding));
            message.setText("Render preview:");
            renderPreview();
        } catch (RuntimeException e) {
            restoreControls();
            message.setText("Could not save appearance; check extension error log.");
            api.logging().logToError("Screenshot MCP could not save appearance settings", e);
        }
    }

    private void renderPreview() {
        long currentRevision = ++revision;
        final AppearanceSettings.Resolved style;
        try {
            style = settings.resolve(api.userInterface(), null, null);
        } catch (IllegalArgumentException | IllegalStateException e) {
            preview.setIcon(null);
            preview.setText("Preview unavailable: " + e.getMessage());
            return;
        }
        new SwingWorker<ImageIcon, Void>() {
            @Override
            protected ImageIcon doInBackground() throws IOException {
                var spec = new ScreenshotRenderer.Spec(0, "both", style.fontSize(), null, null,
                        List.of(new ScreenshotRenderer.Rule("/products", "request", new Color(230, 120, 35),
                                style.borderWidth(), style.padding())),
                        List.of());
                var result = new ScreenshotRenderer(style.editorFont(), style.displayFont(), style.theme())
                        .render(spec, REQUEST, RESPONSE);
                var image = ImageIO.read(new ByteArrayInputStream(result.png()));
                if (image == null) throw new IOException("Cannot decode preview PNG");
                return new ImageIcon(image);
            }

            @Override
            protected void done() {
                if (currentRevision != revision) return;
                try {
                    preview.setIcon(get());
                    preview.setText(null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    preview.setIcon(null);
                    preview.setText("Preview interrupted.");
                    api.logging().logToError("Screenshot MCP preview interrupted", e);
                } catch (ExecutionException e) {
                    preview.setIcon(null);
                    preview.setText("Preview failed; check extension error log.");
                    api.logging().logToError("Screenshot MCP preview failed", e.getCause());
                }
            }
        }.execute();
    }
}
