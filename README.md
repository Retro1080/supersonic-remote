# Supersonic Remote 

<h6>(Home Assistant + Music Assistant, Android 4.4 / API 19)</h6>

----

Unified, lightweight kiosk launcher ROM built specifically for the **HTC Supersonic (EVO 4G)** running Android 4.4 KitKat (or any API 19+ device). Zero Jetpack Compose, zero WebView, zero Play Services, and zero Sendspin overhead.

## Features
**Device control:** Basic device control for lights, media players, switches, etc. More device types coming soon as they are tested.  

**HDMI support:** A dock with HDMI (or an adapter) will display either a magic-mirror style dashboard (just the time and the current song, & weather if a song is not playing), or, with an optional HA app, a full lovelace dashboard, rendered by HA and sent over the network.   

**Integrated:** The ROM does not *feel* like just an app on android. The remote app *IS* the launcher, it is tied into SystemUI, all settings are in one place. The currently playing song shows up in the status bar.   

**Hardware lights:** You can set the notification/charging LED to be toggled from HA via a helper entity, or use it as a status LED (Amber: Disconnected, Green: Connected). You can also toggle on/off a on-screen connection indicator.   

**OTA Updates:** Easy, automatic updates, pulled from this Github repo. Optional  

**Mostly Stateless:** If something goes wrong it's easy to recover. OTA Operations back up tokens and IPs into a JSON file on the SD Card first, so if something goes wrong and you need to wipe and reflash, you can simply tap "Import from remote_config.json" on first startup and be back in business. 

**Optimized**: The remote app and encompassing custom ROM are stripped to their bones. WiMAX and Cellular support were removed, only WiFi and Bluetooth remain. 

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
  - 
### OTA Updates (App + ROM)

`SupersonicRemote` checks `https://api.github.com/repos/Retro1080/supersonic-remote/releases?per_page=20` directly (via **Settings → System → Updates** or daily automatic Wi-Fi checks) using independent tag namespaces so app releases never hide ROM releases:

- **App OTAs (`vX.Y.Z`, automated via `.github/workflows/release.yml`):**
  - Tag pushes matching `v*` run tests, lint, build a signed `SupersonicRemote.apk` (using the `RELEASE_KEYSTORE_BASE64` secret), attach `SupersonicRemote.apk.sha256`, and publish a GitHub Release.
  - On the device, the app verifies both SHA-256 and matching APK signing certificate, atomically replaces `/system/priv-app/SupersonicRemote.apk` via `su`, clears Dalvik cache entries, and performs a soft reboot (`setprop ctl.restart zygote`). Falls back to Android's package installer if `su` fails.
- **ROM OTAs (`rom-YYYYMMDD`, manual):**
  - Built locally in Docker and uploaded to a GitHub Release with `ev_supersonic_remote-4.4.4-ota.zip` and `.sha256`.
  - On the device, the app checks free space, verifies SHA-256, **dumps current connection settings to `/sdcard/remote_config.json`**, writes `/cache/recovery/openrecoveryscript`, and reboots into TWRP to flash automatically.
  - Version comparisons use `ro.supersonic.rom_version` (falling back to `ro.build.date.utc` on older builds).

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
3. On first launch (when no saved config exists), the app automatically imports `/sdcard/remote_config.json`. You can also import, export, or edit credentials anytime via the gear button in the top bar (including an in-app MA **Sign in & Get Token** button).


## AI Disclosure  
Most of the current codebase was vibecoded. The original Evervolv trees were not. 
Tested on my own Supersonic. 
If you are contributing to this project using an LLM, do not use Anthropic models. They may conflict with the license.

## License disclosure  
The Evervolv ROM trees this custom ROM is based off of are not explicitly compatible with the MITNC (MIT + NO CLAUDE) license used in this project. As such, this repo contains just the patches for them, you'll need to supply your own checkouts. 


