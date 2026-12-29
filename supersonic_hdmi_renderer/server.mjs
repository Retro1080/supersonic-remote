import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import { firefox } from "playwright";

function loadConfig() {
  let fileOpts = {};
  const optionsPath = process.env.OPTIONS_PATH || "/data/options.json";
  try {
    if (fs.existsSync(optionsPath)) {
      fileOpts = JSON.parse(fs.readFileSync(optionsPath, "utf8"));
    }
  } catch (err) {
    console.error(`[config] Failed to read ${optionsPath}:`, err.message);
  }

  const envBool = (name, fallback) => {
    const v = process.env[name];
    if (v === undefined || v === "") return fallback;
    return v === "1" || v.toLowerCase() === "true";
  };

  const haUrlRaw = (process.env.HA_URL || fileOpts.ha_url || "http://homeassistant:8123").trim();
  const haUrl = haUrlRaw.replace(/\/+$/, "");

  return {
    port: Number(process.env.PORT || 8099),
    haUrl,
    haToken: (process.env.HA_TOKEN || fileOpts.ha_token || "").trim(),
    defaultPath: (process.env.DEFAULT_PATH || fileOpts.default_path || "/lovelace/0").trim() || "/lovelace/0",
    width: clampInt(process.env.WIDTH ?? fileOpts.width, 1280, 640, 1920),
    height: clampInt(process.env.HEIGHT ?? fileOpts.height, 720, 480, 1080),
    zoom: clampFloat(process.env.ZOOM ?? fileOpts.zoom, 1.15, 0.5, 2.5),
    jpegQuality: clampInt(process.env.JPEG_QUALITY ?? fileOpts.jpeg_quality, 82, 30, 98),
    refreshIntervalMs: clampInt(process.env.REFRESH_INTERVAL_MS ?? fileOpts.refresh_interval_ms, 2000, 250, 60000),
    idleTabTimeoutMs: clampInt(process.env.IDLE_TAB_TIMEOUT_SEC ?? fileOpts.idle_tab_timeout_sec, 300, 30, 3600) * 1000,
    maxTabs: clampInt(process.env.MAX_TABS ?? fileOpts.max_tabs, 6, 1, 16),
    hideChrome: envBool("HIDE_CHROME", fileOpts.hide_chrome !== false),
  };
}

function clampInt(raw, fallback, min, max) {
  const n = Number.parseInt(String(raw ?? ""), 10);
  if (Number.isNaN(n)) return fallback;
  return Math.max(min, Math.min(max, n));
}

function clampFloat(raw, fallback, min, max) {
  const n = Number.parseFloat(String(raw ?? ""));
  if (Number.isNaN(n)) return fallback;
  return Math.max(min, Math.min(max, n));
}

const config = loadConfig();
const haOrigin = new URL(config.haUrl).origin;

let browserPromise = null;
const tabs = new Map(); // key -> TabSlot

async function getBrowser() {
  if (browserPromise) return browserPromise;

  browserPromise = (async () => {
    console.log("[browser] Launching Firefox (Gecko)...");
    const browser = await firefox.launch({
      headless: true,
    });

    browser.on("disconnected", () => {
      console.warn("[browser] Browser disconnected; clearing pool for auto-relaunch");
      browserPromise = null;
      tabs.clear();
    });
    return browser;
  })().catch((err) => {
    browserPromise = null;
    throw err;
  });

  return browserPromise;
}

function buildTargetUrl(rawPath) {
  const path = (rawPath || config.defaultPath).trim();
  const normalized = path.startsWith("/") ? path : `/${path}`;
  const resolved = new URL(normalized, `${config.haUrl}/`);
  if (resolved.origin !== haOrigin) {
    throw new Error("Path must stay on configured Home Assistant origin");
  }
  return resolved.toString();
}

async function createTab(key, url, width, height, zoom) {
  const browser = await getBrowser();
  const context = await browser.newContext({
    viewport: { width, height },
    deviceScaleFactor: 1,
    ignoreHTTPSErrors: true,
  });

  // Seed Home Assistant Long-Lived Access Token & hide sidebar before first page script runs.
  await context.addInitScript(
    ({ hassUrl, token, hideChrome }) => {
      try {
        if (token) {
          const clientId = `${hassUrl}/`;
          const payload = {
            hassUrl,
            clientId,
            expires: Date.now() + 365 * 24 * 60 * 60 * 1000,
            access_token: token,
            token_type: "Bearer",
            expires_in: 1800,
          };
          window.localStorage.setItem("hassTokens", JSON.stringify(payload));
        }
        if (hideChrome) {
          window.localStorage.setItem("dockedSidebar", JSON.stringify("always_hidden"));
        }
      } catch {
        // Ignore storage errors on non-HA origins.
      }
    },
    { hassUrl: config.haUrl, token: config.haToken, hideChrome: config.hideChrome },
  );

  const page = await context.newPage();
  page.setDefaultTimeout(20_000);

  console.log(`[tab] Opening ${key} -> ${url}`);
  await page.goto(url, { waitUntil: "domcontentloaded" });

  // Wait briefly for HA Lovelace shadow tree to hydrate.
  await page
    .waitForFunction(
      () => Boolean(document.querySelector("home-assistant")),
      { timeout: 10_000 },
    )
    .catch(() => {});

  // Apply zoom and optional Cast-style chromeless CSS (hides sidebar & header).
  await page.evaluate(
    ({ hideChrome, zoomFactor }) => {
      if (zoomFactor !== 1) {
        document.documentElement.style.fontSize = `${Math.round(zoomFactor * 100)}%`;
      }

      if (!hideChrome) return;

      const injectStyle = (root, id, css) => {
        if (!root || root.querySelector(`#${id}`)) return;
        const style = document.createElement("style");
        style.id = id;
        style.textContent = css;
        root.appendChild(style);
      };

      const applyChromeless = () => {
        const ha = document.querySelector("home-assistant");
        const main = ha?.shadowRoot?.querySelector("home-assistant-main");
        if (main?.shadowRoot) {
          injectStyle(
            main.shadowRoot,
            "supersonic-hide-drawer",
            `
              ha-drawer { --mdc-drawer-width: 0px !important; }
              ha-sidebar { display: none !important; }
            `,
          );
          const drawer = main.shadowRoot.querySelector("ha-drawer");
          if (drawer?.shadowRoot) {
            injectStyle(
              drawer.shadowRoot,
              "supersonic-hide-aside",
              `aside.mdc-drawer { display: none !important; }`,
            );
          }
          const resolver = main.shadowRoot.querySelector("partial-panel-resolver");
          const lovelace = resolver?.querySelector("ha-panel-lovelace");
          const huiRoot = lovelace?.shadowRoot?.querySelector("hui-root");
          if (huiRoot?.shadowRoot) {
            injectStyle(
              huiRoot.shadowRoot,
              "supersonic-hide-header",
              `
                .header, app-header { display: none !important; height: 0 !important; }
                :host { --header-height: 0px !important; }
                #view { min-height: 100vh !important; padding-top: 8px !important; }
              `,
            );
          }
        }
      };

      applyChromeless();
      if (!window.__supersonicChromeTimer) {
        window.__supersonicChromeTimer = window.setInterval(applyChromeless, 2000);
      }
    },
    { hideChrome: config.hideChrome, zoomFactor: zoom },
  );

  // Give custom cards a moment to finish initial render.
  await page.waitForTimeout(1200);

  return {
    key,
    url,
    context,
    page,
    lastAccessMs: Date.now(),
    lastCaptureMs: 0,
    lastBuffer: null,
    lastEtag: null,
    inFlight: null,
  };
}

async function closeTab(key) {
  const slot = tabs.get(key);
  if (!slot) return;
  tabs.delete(key);
  console.log(`[tab] Closing ${key}`);
  await slot.context.close().catch(() => {});
}

async function evictIfNeeded() {
  while (tabs.size >= config.maxTabs) {
    let oldestKey = null;
    let oldestTs = Infinity;
    for (const [k, slot] of tabs.entries()) {
      if (slot.lastAccessMs < oldestTs) {
        oldestTs = slot.lastAccessMs;
        oldestKey = k;
      }
    }
    if (!oldestKey) break;
    await closeTab(oldestKey);
  }
}

async function getOrCreateTab(url, width, height, zoom) {
  const key = `${url}|${width}x${height}|z=${zoom.toFixed(2)}`;
  const existing = tabs.get(key);
  if (existing && !existing.page.isClosed()) {
    existing.lastAccessMs = Date.now();
    return existing;
  }
  if (existing) tabs.delete(key);

  await evictIfNeeded();
  const slot = await createTab(key, url, width, height, zoom);
  tabs.set(key, slot);
  return slot;
}

async function captureFrame(slot, quality) {
  const now = Date.now();
  if (slot.lastBuffer && now - slot.lastCaptureMs < config.refreshIntervalMs) {
    return { buffer: slot.lastBuffer, etag: slot.lastEtag };
  }
  if (slot.inFlight) {
    return slot.inFlight;
  }

  slot.inFlight = (async () => {
    try {
      const buffer = await slot.page.screenshot({
        type: "jpeg",
        quality,
        fullPage: false,
      });
      const etag = `"${crypto.createHash("sha1").update(buffer).digest("hex")}"`;
      slot.lastBuffer = buffer;
      slot.lastEtag = etag;
      slot.lastCaptureMs = Date.now();
      return { buffer, etag };
    } catch (err) {
      await closeTab(slot.key);
      throw err;
    } finally {
      slot.inFlight = null;
    }
  })();

  return slot.inFlight;
}

// Reap idle tabs periodically to keep RAM low.
const reaper = setInterval(async () => {
  const cutoff = Date.now() - config.idleTabTimeoutMs;
  for (const [key, slot] of tabs.entries()) {
    if (slot.lastAccessMs < cutoff && !slot.inFlight) {
      await closeTab(key);
    }
  }
}, 30_000);
reaper.unref();

const server = http.createServer(async (req, res) => {
  try {
    const reqUrl = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);

    if (reqUrl.pathname === "/health") {
      const payload = JSON.stringify({
        ok: true,
        browser: "firefox",
        haUrl: config.haUrl,
        activeTabs: tabs.size,
        maxTabs: config.maxTabs,
        uptimeSec: Math.floor(process.uptime()),
      });
      res.writeHead(200, {
        "Content-Type": "application/json",
        "Cache-Control": "no-store",
      });
      res.end(payload);
      return;
    }

    if (reqUrl.pathname === "/frame.jpg") {
      const targetUrl = buildTargetUrl(reqUrl.searchParams.get("path"));
      const w = clampInt(reqUrl.searchParams.get("w"), config.width, 640, 1920);
      const h = clampInt(reqUrl.searchParams.get("h"), config.height, 480, 1080);
      const zoom = clampFloat(reqUrl.searchParams.get("zoom"), config.zoom, 0.5, 2.5);
      const quality = clampInt(reqUrl.searchParams.get("quality"), config.jpegQuality, 30, 98);

      const slot = await getOrCreateTab(targetUrl, w, h, zoom);
      const { buffer, etag } = await captureFrame(slot, quality);

      if (req.headers["if-none-match"] === etag) {
        res.writeHead(304, {
          ETag: etag,
          "Cache-Control": "no-cache",
        });
        res.end();
        return;
      }

      res.writeHead(200, {
        "Content-Type": "image/jpeg",
        "Content-Length": buffer.length,
        ETag: etag,
        "Cache-Control": "no-cache",
      });
      res.end(buffer);
      return;
    }

    res.writeHead(404, { "Content-Type": "text/plain" });
    res.end("Not found. Try /health or /frame.jpg?path=/lovelace/0\n");
  } catch (err) {
    console.error("[http] Request error:", err);
    res.writeHead(500, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ ok: false, error: err.message || String(err) }));
  }
});

server.listen(config.port, "0.0.0.0", () => {
  console.log(
    `[server] Supersonic HDMI Renderer listening on :${config.port} ` +
      `(browser=firefox, ha=${config.haUrl}, default=${config.defaultPath})`,
  );
});

async function shutdown() {
  console.log("[server] Shutting down...");
  server.close();
  for (const key of [...tabs.keys()]) {
    await closeTab(key);
  }
  if (browserPromise) {
    const browser = await browserPromise.catch(() => null);
    await browser?.close().catch(() => {});
  }
  process.exit(0);
}

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
