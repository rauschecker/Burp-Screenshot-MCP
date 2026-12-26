package com.burpscreenshot;

import burp.api.montoya.MontoyaApi;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Dimension;
import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

public final class ExtensionController {
    private final MontoyaApi api;
    private final AtomicReference<String> token = new AtomicReference<>(newToken());
    private final AppearanceSettings appearance;
    private final ScreenshotFileStore fileStore;
    private final JTextField port = new JTextField("9879", 6);
    private final JLabel status = new JLabel("Starting...");
    private final JTextArea config = new JTextArea(6, 60);
    private final JButton restart = new JButton("Restart server");
    private final JButton power = new JButton("Start server");
    private final JButton rotate = new JButton("Rotate secret");
    private LocalMcpServer server;
    private int runningPort;
    private boolean running;
    private boolean closed;

    public ExtensionController(MontoyaApi api) {
        this.api = api;
        var preferences = api.persistence().preferences();
        this.appearance = new AppearanceSettings(preferences);
        this.fileStore = new ScreenshotFileStore(preferences);
    }

    private static String newToken() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    public void initialize() {
        SwingUtilities.invokeLater(() -> {
            synchronized (this) {
                if (closed) return;
            }
            JPanel panel = new JPanel(new BorderLayout(8, 8));
            panel.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
            JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
            controls.add(new JLabel("Local port:"));
            controls.add(port);
            controls.add(restart);
            controls.add(power);
            rotate.setEnabled(false);
            controls.add(rotate);
            controls.add(status);
            config.setEditable(false);
            config.setLineWrap(true);
            config.setWrapStyleWord(true);
            JPanel connection = new JPanel(new BorderLayout());
            connection.add(controls, BorderLayout.NORTH);
            JScrollPane configScroll = new JScrollPane(config);
            configScroll.setPreferredSize(new Dimension(700, config.getFontMetrics(config.getFont()).getHeight() * 12 + 8));
            connection.add(configScroll, BorderLayout.CENTER);
            JPanel fileControls = new JPanel(new BorderLayout(6, 0));
            fileControls.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
            fileControls.add(new JLabel("Screenshot folder:"), BorderLayout.WEST);
            JTextField folder = new JTextField();
            folder.setEditable(false);
            folder.setToolTipText("PNG files are kept until manually deleted");
            fileControls.add(folder, BorderLayout.CENTER);
            JPanel fileButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            JButton chooseFolder = new JButton("Choose folder...");
            JButton clearFolder = new JButton("Clear");
            fileButtons.add(chooseFolder);
            fileButtons.add(clearFolder);
            fileControls.add(fileButtons, BorderLayout.EAST);
            connection.add(fileControls, BorderLayout.SOUTH);
            Runnable updateFolder = () -> {
                Path current = fileStore.directory();
                folder.setText(current == null ? "Not configured" : current.toString());
                folder.setCaretPosition(0);
                clearFolder.setEnabled(current != null);
            };
            updateFolder.run();
            chooseFolder.addActionListener(event -> {
                JFileChooser chooser = new JFileChooser();
                chooser.setDialogTitle("Choose screenshot output folder");
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                if (fileStore.directory() != null) chooser.setCurrentDirectory(fileStore.directory().toFile());
                if (chooser.showOpenDialog(panel) != JFileChooser.APPROVE_OPTION) return;
                try {
                    fileStore.setDirectory(chooser.getSelectedFile().toPath());
                    updateFolder.run();
                } catch (IOException | SecurityException | IllegalArgumentException
                         | IllegalStateException | UnsupportedOperationException e) {
                    api.logging().logToError("Screenshot MCP could not configure the output folder", e);
                    JOptionPane.showMessageDialog(panel, "Could not configure folder: " + e.getMessage(),
                            "Screenshot MCP", JOptionPane.ERROR_MESSAGE);
                }
            });
            clearFolder.addActionListener(event -> {
                try {
                    fileStore.clearDirectory();
                    updateFolder.run();
                } catch (SecurityException | IllegalStateException | UnsupportedOperationException e) {
                    api.logging().logToError("Screenshot MCP could not clear the output folder", e);
                    JOptionPane.showMessageDialog(panel, "Could not clear folder: " + e.getMessage(),
                            "Screenshot MCP", JOptionPane.ERROR_MESSAGE);
                }
            });
            panel.add(connection, BorderLayout.NORTH);
            panel.add(new AppearancePanel(api, appearance), BorderLayout.CENTER);
            restart.addActionListener(event -> start());
            power.addActionListener(event -> {
                if (running) stop();
                else start();
            });
            rotate.addActionListener(event -> rotateSecret());
            api.userInterface().registerSuiteTab("Screenshot MCP", panel);
            start();
        });
    }

    private void start() {
        int selectedPort;
        try {
            selectedPort = selectedPort();
        } catch (NumberFormatException e) {
            status.setText("Invalid port (1-65535)");
            return;
        }
        restart.setEnabled(false);
        power.setEnabled(false);
        rotate.setEnabled(false);
        status.setText("Starting...");
        Thread worker = new Thread(() -> {
            String message;
            boolean serverPresent;
            synchronized (this) {
                if (closed) return;
                try {
                    if (server != null) {
                        server.close();
                        server = null;
                    }
                    server = new LocalMcpServer(selectedPort, token,
                            new ScreenshotTool(new HistoryLookup(api), api.userInterface(), appearance, fileStore));
                    message = "Running";
                } catch (Exception e) {
                    api.logging().logToError("Screenshot MCP failed to start or stop", e);
                    message = "Server failed; check port and extension error log";
                } catch (LinkageError | java.util.ServiceConfigurationError e) {
                    api.logging().logToError("Screenshot MCP failed to load a runtime dependency", e);
                    message = "Server failed; check port and extension error log";
                }
                serverPresent = server != null;
            }
            String result = message;
            SwingUtilities.invokeLater(() -> {
                synchronized (this) {
                    if (closed) return;
                }
                status.setText(result);
                running = serverPresent;
                power.setText(running ? "Stop server" : "Start server");
                power.setEnabled(true);
                restart.setEnabled(result.equals("Running"));
                rotate.setEnabled(true);
                if (result.equals("Running")) {
                    runningPort = selectedPort;
                    showConfig(runningPort);
                }
            });
        }, "screenshot-mcp-start");
        worker.setDaemon(true);
        worker.setContextClassLoader(ExtensionController.class.getClassLoader());
        worker.start();
    }

    private void stop() {
        restart.setEnabled(false);
        power.setEnabled(false);
        rotate.setEnabled(false);
        status.setText("Stopping...");
        Thread worker = new Thread(() -> {
            String message;
            boolean serverPresent;
            synchronized (this) {
                if (closed) return;
                try {
                    if (server != null) {
                        server.close();
                        server = null;
                    }
                    message = "Stopped";
                } catch (Exception e) {
                    api.logging().logToError("Screenshot MCP failed to stop", e);
                    message = "Server failed to stop; check extension error log";
                } catch (LinkageError | java.util.ServiceConfigurationError e) {
                    api.logging().logToError("Screenshot MCP failed to stop", e);
                    message = "Server failed to stop; check extension error log";
                }
                serverPresent = server != null;
            }
            String result = message;
            SwingUtilities.invokeLater(() -> {
                synchronized (this) {
                    if (closed) return;
                }
                running = serverPresent;
                status.setText(result);
                power.setText(running ? "Stop server" : "Start server");
                power.setEnabled(true);
                rotate.setEnabled(true);
            });
        }, "screenshot-mcp-stop");
        worker.setDaemon(true);
        worker.start();
    }

    private int selectedPort() {
        int selected = Integer.parseInt(port.getText().trim());
        if (selected < 1 || selected > 65535) throw new NumberFormatException();
        return selected;
    }

    private void rotateSecret() {
        token.set(newToken());
        try {
            showConfig(running ? runningPort : selectedPort());
            status.setText(running ? "Secret rotated; update clients" : "Stopped; secret rotated, update clients");
        } catch (NumberFormatException e) {
            config.setText("");
            status.setText("Secret rotated; enter a valid port to show settings");
        }
    }

    private void showConfig(int selectedPort) {
        config.setText("Cline MCP settings (keep the token private):\n\n"
                + "{\n  \"mcpServers\": {\n    \"burp-screenshot\": {\n"
                + "      \"type\": \"streamableHttp\",\n"
                + "      \"url\": \"http://127.0.0.1:" + selectedPort + "/mcp\",\n"
                + "      \"headers\": {\"Authorization\": \"Bearer " + token.get() + "\"}\n"
                + "    }\n  }\n}");
        config.setCaretPosition(0);
    }

    public synchronized void close() {
        closed = true;
        if (server != null) {
            try {
                server.close();
            } catch (Exception e) {
                api.logging().logToError("Screenshot MCP failed to stop: " + e.getClass().getSimpleName());
            }
            server = null;
        }
    }
}
