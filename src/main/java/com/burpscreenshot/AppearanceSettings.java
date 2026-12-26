package com.burpscreenshot;

import burp.api.montoya.persistence.Preferences;
import burp.api.montoya.ui.Theme;
import burp.api.montoya.ui.UserInterface;
import java.awt.Font;
import java.util.List;
import java.util.Objects;

final class AppearanceSettings {
    private static final String KEY = "screenshot_mcp_appearance";

    record Defaults(String theme, Integer fontSize, float borderWidth, int padding) {
        Defaults {
            if (!List.of("auto", "light", "dark").contains(theme)
                    || fontSize != null && (fontSize < 10 || fontSize > 28)
                    || !Float.isFinite(borderWidth) || borderWidth < ScreenshotRenderer.MIN_BORDER_WIDTH
                    || borderWidth > ScreenshotRenderer.MAX_BORDER_WIDTH
                    || padding < 0 || padding > ScreenshotRenderer.MAX_PADDING) {
                throw new IllegalArgumentException("Invalid screenshot appearance settings");
            }
        }
    }

    record Resolved(Theme theme, Font editorFont, Font displayFont, int fontSize, float borderWidth, int padding) {
    }

    private final Preferences preferences;
    private volatile Defaults defaults;

    AppearanceSettings(Preferences preferences) {
        this.preferences = Objects.requireNonNull(preferences);
        String saved = preferences.getString(KEY);
        if (saved == null) {
            defaults = new Defaults("auto", null, ScreenshotRenderer.DEFAULT_BORDER_WIDTH, ScreenshotRenderer.DEFAULT_PADDING);
        } else {
            String[] parts = saved.split(":", -1);
            if (parts.length < 2 || parts.length > 4) {
                throw new IllegalStateException("Invalid saved screenshot appearance settings");
            }
            try {
                float width = parts.length == 2 ? ScreenshotRenderer.DEFAULT_BORDER_WIDTH : Float.parseFloat(parts[2]);
                int padding = parts.length < 4 ? ScreenshotRenderer.DEFAULT_PADDING : Integer.parseInt(parts[3]);
                defaults = new Defaults(parts[0], parts[1].equals("auto") ? null : Integer.valueOf(parts[1]),
                        width, padding);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Invalid saved screenshot appearance settings", e);
            }
        }
    }

    Defaults defaults() {
        return defaults;
    }

    void update(Defaults next) {
        Objects.requireNonNull(next);
        preferences.setString(KEY, next.theme() + ":" + (next.fontSize() == null ? "auto" : next.fontSize())
                + ":" + next.borderWidth() + ":" + next.padding());
        defaults = next;
    }

    Resolved resolve(UserInterface ui, String themeOverride, Integer fontOverride) {
        Defaults current = defaults;
        Font editor = ui.currentEditorFont();
        Font display = ui.currentDisplayFont();
        if (editor == null || display == null) {
            throw new IllegalStateException("Burp did not provide its configured fonts");
        }
        String selectedTheme = themeOverride == null ? current.theme() : themeOverride;
        Theme theme = switch (selectedTheme) {
            case "auto" -> ui.currentTheme();
            case "light" -> Theme.LIGHT;
            case "dark" -> Theme.DARK;
            default -> throw new IllegalArgumentException("theme must be auto, light, or dark");
        };
        if (theme == null) throw new IllegalStateException("Burp did not provide its current theme");
        int size = fontOverride != null ? fontOverride
                : current.fontSize() != null ? current.fontSize() : editor.getSize();
        if (size < 10 || size > 28) {
            throw new IllegalArgumentException("Font size must be 10–28; select or specify font_size if Burp's configured size is outside this range");
        }
        return new Resolved(theme, editor, display, size, current.borderWidth(), current.padding());
    }
}
