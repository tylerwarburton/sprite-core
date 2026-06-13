export const SPRITE_WIDGET_URI = "ui://sprite-core/avatar.html";

/**
 * The MCP App iframe served to the host. PLACEHOLDER: it renders the current
 * emotion the `express` tool pushes, proving the bridge end-to-end. The real
 * renderer — bundling the host-neutral `@tylerwarburton/sprite-core-client`
 * engine + the Pixellab atlas to animate the sprite — is the next increment
 * (it needs a widget build step to bundle the client + the App bridge into
 * this HTML). Until then this confirms the tool → iframe data path.
 */
export const spriteWidgetHtml = `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1" />
    <title>SpriteCore Avatar</title>
    <style>
      :root { color-scheme: light dark; }
      body {
        margin: 0;
        display: grid;
        place-items: center;
        min-height: 160px;
        font: 600 14px/1.4 system-ui, sans-serif;
      }
      .avatar {
        display: grid;
        place-items: center;
        gap: 8px;
        padding: 20px 28px;
        border-radius: 14px;
        background: color-mix(in srgb, currentColor 8%, transparent);
      }
      .state { font-size: 22px; letter-spacing: 0.02em; }
      .meta { opacity: 0.6; font-weight: 500; }
    </style>
  </head>
  <body>
    <div class="avatar">
      <div class="state" id="state">idle</div>
      <div class="meta" id="meta">SpriteCore · waiting for express()</div>
    </div>
    <script type="module">
      // Minimal bridge listener. MCP Apps push tool results to the iframe over
      // postMessage (JSON-RPC, ui/* methods). We read any structuredContent
      // carrying { state, count } and reflect it. Replaced by the client-js
      // renderer + @modelcontextprotocol/ext-apps App bridge next.
      const stateEl = document.getElementById("state");
      const metaEl = document.getElementById("meta");
      function applyExpression(data) {
        if (!data || typeof data.state !== "string") return;
        stateEl.textContent = data.state;
        metaEl.textContent =
          "SpriteCore · " + data.state + (data.count ? " ×" + data.count : "");
      }
      window.addEventListener("message", (event) => {
        const msg = event.data;
        if (!msg || typeof msg !== "object") return;
        // Tolerate a few shapes until the App bridge is wired.
        const sc =
          msg.structuredContent ??
          msg.params?.structuredContent ??
          msg.result?.structuredContent ??
          msg.toolOutput ??
          null;
        applyExpression(sc);
      });
    </script>
  </body>
</html>
`;
