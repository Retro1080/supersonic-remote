# Supersonic HDMI Renderer (Home Assistant App / Add-on)

Headless **Playwright** frame server that renders modern Home Assistant Lovelace dashboards (including HACS custom cards, Sections views, and themes) into frameless `1280×720` JPEG frames for one or more docked **HTC Supersonic** HDMI remotes.

## Features
- **Playwright Firefox (Gecko):** Lightweight, container-friendly headless rendering without Chromium sandbox flags or extra browser bloat.
- **Multi-Supersonic tab pool:** Serves any number of Supersonic remotes from one add-on instance via `?path=/lovelace/<view>`, reusing tabs for identical views and auto-closing idle tabs.
- **Cast-style chromeless TV view:** Automatically injects your Long-Lived Access Token and hides HA's sidebar and top header (no HACS `kiosk-mode` required).
- **ETag / `304 Not Modified`:** Avoids re-downloading or re-blitting unchanged frames on the Supersonic.

## Install on Home Assistant OS (App / Add-on)
1. In Home Assistant, go to **Settings → Apps (Add-ons) → Add-on Store → ⋮ → Repositories**.
2. Add `https://github.com/Retro1080/supersonic-remote`.
3. Install **Supersonic HDMI Renderer**.
4. In **Configuration**, paste a Home Assistant Long-Lived Access Token into `ha_token`, verify `ha_url` (`http://homeassistant:8123` works on HAOS), and start the app.

## Standalone Docker (HA Container)
Copy `docker-compose.example.yml` to `docker-compose.yml`, set `HA_URL` and `HA_TOKEN`, and run:
```bash
docker compose up -d --build
```

## Endpoints
- `GET /health` — JSON status (`browser`, `activeTabs`, `uptimeSec`)
- `GET /frame.jpg?path=/lovelace/tv&zoom=1.15&quality=82&w=1280&h=720` — Rendered JPEG frame (all query parameters optional; defaults come from add-on config).
