# Burp Screenshot MCP

A Burp Suite extension that renders HTTP proxy history items as PNG images through a local MCP server. The following screenshot shows an example:

![Screenshot output of the Burp Screenshot MCP](screenshot-example.png "Screenshot output of the Burp Screenshot MCP")

Licensed under the [MIT License](LICENSE).

## Build and load

Requires JDK 17 or newer and a Burp version supporting Montoya API 2026.2.

```powershell
.\gradlew.bat build
```

On Unix-like systems, use `./gradlew build`. Load
`build/libs/burp-screenshot-mcp-0.1.0.jar` under **Extensions > Installed**
in Burp.

## Connect an MCP client

The **Screenshot MCP** tab shows the Streamable HTTP endpoint and bearer
token. Configure your client with those settings; the default URL is
`http://127.0.0.1:9879/mcp`. Client configuration formats vary; for example:

```json
{
  "mcpServers": {
    "burp-screenshot": {
      "type": "streamableHttp",
      "url": "http://127.0.0.1:9879/mcp",
      "headers": {"Authorization": "Bearer TOKEN_FROM_BURP_TAB"}
    }
  }
}
```

A new token is generated whenever the extension reloads; update your client accordingly. The tab also lets you start or stop the server, rotate the token, and set appearance defaults with a live preview.

For file output, select an existing folder in the tab using **Choose folder...**. The folder setting persists across reloads. Files remain until manually deleted; **Clear** removes the folder setting without deleting files.

## MCP tool: `screenshot_history`

`history_id` is the Burp HTTP proxy history ID, also returned as `index` by
BurpMCP-Ultra's `proxy_history`. `history_id` and `view` are required.

```json
{
  "history_id": 42,
  "view": "both",
  "output_mode": "file",
  "font_size": 16,
  "theme": "dark",
  "request_viewport": {"start_line": 1, "end_line": 20},
  "response_viewport": {"center_line": 65, "context": 10},
  "highlights": [
    {"text": "GET /example", "side": "request", "color": "#e02020", "border_width": 3, "padding": 2}
  ],
  "redactions": [
    {"text": "sensitive-value", "side": "request"}
  ]
}
```

- `view`: `request`, `response`, or `both` (side-by-side).
- `output_mode`: `inline` (default) returns MCP image content and text
  metadata without saving a file. `file` saves a PNG in the configured folder
  and returns JSON text with its absolute `file_path`, `mime_type`, and
  `metadata`, without image data. File mode fails if the folder is not
  configured or is unavailable; the client must have access to Burp's
  filesystem to use the path.
- `request_viewport` and `response_viewport`: choose either inclusive
  `start_line` and `end_line`, or `center_line` and `context`. Lines are
  1-based. Without a viewport, up to the first 40 lines are selected.
- `theme`: `auto`, `light`, or `dark`; `auto` follows Burp. `font_size` accepts
  10–28. Both default to the settings in the tab.
- `highlights`: literal, case-sensitive strings with `text`, `color`
  (`#RRGGBB`), optional `side` (`request`, `response`, or `both`), optional
  `border_width` (0.5–6 pixels), and optional `padding` (0–12 pixels). Side
  defaults to `both`; border width and padding default to the tab settings.
- `redactions`: literal, case-sensitive strings with `text` and optional
  `side`. Matches are replaced with opaque blocks before rendering and take
  precedence over highlights. Every specified redaction must match. Redaction
  is not automatic; unspecified values remain visible.

Messages must be UTF-8 text without binary control characters and must not use a non-identity `Content-Encoding`. Text metadata reports the dimensions, visible line ranges, omitted content, and match counts.