package com.burpscreenshot;

import burp.api.montoya.persistence.Preferences;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

final class ScreenshotFileStore {
    private static final String KEY = "screenshot_mcp_output_directory";
    private final Preferences preferences;
    private volatile Path directory;

    ScreenshotFileStore(Preferences preferences) {
        this.preferences = Objects.requireNonNull(preferences);
        String saved = preferences.getString(KEY);
        if (saved != null) {
            Path path = Path.of(saved);
            if (!path.isAbsolute()) throw new IllegalStateException("Saved screenshot folder must be an absolute path");
            directory = path.normalize();
        }
    }

    Path directory() {
        return directory;
    }

    void setDirectory(Path selected) throws IOException {
        Path real = selected.toRealPath();
        if (!Files.isDirectory(real, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Choose an existing directory");
        }
        preferences.setString(KEY, real.toString());
        directory = real;
    }

    void clearDirectory() {
        preferences.deleteString(KEY);
        directory = null;
    }

    Path nextPath() {
        Path current = directory;
        if (current == null) {
            throw new IllegalStateException("Screenshot folder is not configured; choose one in the Screenshot MCP tab");
        }
        if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("Configured screenshot folder is unavailable; choose an existing folder in the Screenshot MCP tab");
        }
        return current.resolve("burp-screenshot-" + UUID.randomUUID() + ".png");
    }

    void write(Path path, byte[] png) throws IOException {
        Set<OpenOption> options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        FileAttribute<?>[] attributes = Files.getFileAttributeView(path.getParent(), PosixFileAttributeView.class) == null
                ? new FileAttribute<?>[0]
                : new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))};
        boolean created = false;
        try (SeekableByteChannel channel = Files.newByteChannel(path, options, attributes)) {
            created = true;
            ByteBuffer data = ByteBuffer.wrap(png);
            while (data.hasRemaining()) channel.write(data);
        } catch (IOException | SecurityException | UnsupportedOperationException e) {
            if (created) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException | SecurityException cleanup) {
                    var failure = new IOException("Could not save screenshot or remove incomplete file: " + path, e);
                    failure.addSuppressed(cleanup);
                    throw failure;
                }
            }
            throw new IOException("Could not save screenshot in the configured folder: " + e.getMessage(), e);
        }
    }
}
