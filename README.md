# Supersonic Remote (Home Assistant + Music Assistant, Android 4.4 / API 19)

Unified, lightweight kiosk launcher APK built specifically for the **HTC Supersonic (EVO 4G)** running Android 4.4 KitKat (or any API 19+ device). Zero Jetpack Compose, zero WebView, zero Play Services, and zero Sendspin overhead.

## Architecture

- `:ma-client` — Pure JVM Kotlin JSON-RPC WebSocket client adapted from `music-assistant/mobile-app`'s `:client` module (OkHttp `3.12.13`, `kotlinx.serialization`), with live player/queue events, volume/group control, queue management, library browsing, search, and `imageproxy` thumbnail URL resolution.
- `:ha-client` — Pure JVM Kotlin WebSocket client adapted from `home-assistant/android` (OkHttp `3.12.13`), supporting `auth_required`/`auth`, `lovelace/config` (classic + Sections views), automatic Area Registry fallback, `subscribe_entities` compressed state diffs (with legacy `get_states` + `state_changed` fallback), and domain service calls.
- `:app` — Classic Android View UI tuned for **480×800 px @ 240 dpi (320×533 dp)** with:
  - `CATEGORY_HOME` + `CATEGORY_LAUNCHER` (serves directly as the ROM's home screen).
  - Shared OkHttp `3.12.13` pool + `Tls12SocketFactory` (enables TLSv1.2 on API 19 SSLSockets).
  - Bundled `@mdi/font` (`mdi_webfont.ttf` + `mdi_codepoints.json`) rendered natively with UTF-16 surrogate pairs.
  - `RGB_565` downsampled bitmap cache (`ArtworkLoader`, max 8 MB RAM / 20 MB disk).
  - Hardware key routing:
    - **Volume Up / Down**: step active MA speaker (or group leader) volume by ±5% with HUD overlay.
    - **Home** (capacitive key): toggle between Home Assistant and Music Assistant Now Playing.
    - **Menu**: open Speakers & Groups picker.
    - **Search**: jump to Music Assistant Search.
    - **Back**: pop library drilldown / return to Home tab (never exits launcher).
  - Optional amber notification LED integration (`/sys/class/leds/amber/{blink,brightness}`).

## Build & Verify

```bash
./gradlew :ma-client:test :ha-client:test
./gradlew :app:assembleDebug :app:lintDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`

## Install & Provision on HTC Supersonic

1. Copy and edit `remote_config.example.json` to `remote_config.json`:
   - Set `haUrl` / `haToken` (Home Assistant long-lived access token).
   - Set `haDashboard` (e.g. `"supersonic"` if you create `/lovelace/supersonic` in HA; otherwise leave blank or omit to auto-use Areas & Favorites).
   - Set `maUrl` and either `maToken` or `maUsername` + `maPassword`.
   - Optionally set `ledAlertEntity` (e.g. `"binary_sensor.garage_door"`) and `allowInsecureTls` (`true` for self-signed LAN certs).
2. Install the APK and push the config:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb push remote_config.json /sdcard/remote_config.json
   ```
3. On first launch (when no saved config exists), the app automatically imports `/sdcard/remote_config.json`. You can also import or edit credentials anytime via the gear button in the top bar (including an in-app MA **Sign in & Get Token** button).

## What to Test on Hardware

1. Verify `HA` and `MA` status dots turn green and memory stays well within the Dalvik heap (shown in Settings diagnostics).
2. Test toggling lights, long-pressing for brightness/color temp/RGB presets, climate `−`/`+`, and area/Lovelace tabs.
3. Verify MA album art loads via `imageproxy`, progress bar smoothly interpolates, queue jumps/removes work, and hardware volume buttons adjust the active MA speaker/group with the HUD overlay.
4. Test Wi-Fi disconnect/reconnect (or sleep/wake) to confirm automatic WebSocket recovery.
5. Check whether the `amber` LED blinks when `ledAlertEntity` turns active (requires writable sysfs node on your ROM).
