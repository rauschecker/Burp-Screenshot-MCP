package com.burpscreenshot;

import burp.api.montoya.persistence.Preferences;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class ScreenshotFileStoreTest {
    @Test
    void persistsFolderAndKeepsSavedFilesWhenCleared(@TempDir Path directory) throws Exception {
        Preferences preferences = preferences();
        var files = new ScreenshotFileStore(preferences);
        assertThrows(IllegalStateException.class, files::nextPath);
        files.setDirectory(directory);
        assertEquals(directory.toRealPath(), new ScreenshotFileStore(preferences).directory());
        Path screenshot = files.nextPath();
        files.write(screenshot, new byte[]{1, 2, 3});
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(screenshot));
        if (Files.getFileAttributeView(screenshot, PosixFileAttributeView.class) != null) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(screenshot));
        }
        files.clearDirectory();
        assertNull(new ScreenshotFileStore(preferences).directory());
        assertTrue(Files.exists(screenshot));
    }

    @Test
    void reportsUnavailableFoldersAndNeverOverwritesExistingFiles(@TempDir Path directory) throws Exception {
        var files = new ScreenshotFileStore(preferences());
        files.setDirectory(directory);
        Path existing = directory.resolve("existing.png");
        Files.writeString(existing, "existing", StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> files.write(existing, new byte[]{1}));
        assertEquals("existing", Files.readString(existing, StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> files.setDirectory(existing));
        assertEquals(directory.toRealPath(), files.directory());
        Path transientFolder = Files.createDirectory(directory.resolve("transient"));
        files.setDirectory(transientFolder);
        Files.delete(transientFolder);
        assertThrows(IllegalStateException.class, files::nextPath);
    }

    private static Preferences preferences() {
        Map<String, String> values = new HashMap<>();
        return (Preferences) Proxy.newProxyInstance(Preferences.class.getClassLoader(),
                new Class<?>[]{Preferences.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getString" -> values.get(args[0]);
                    case "setString" -> values.put((String) args[0], (String) args[1]);
                    case "deleteString" -> values.remove(args[0]);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
