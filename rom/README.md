# HTC Supersonic (`PC36100`) — Evervolv KitKat 4.4.4 Kiosk ROM

Custom stripped **Evervolv KitKat (`android-4.4.4_r2` / `KTU84Q`)** ROM turning an `S-OFF` **HTC EVO 4G (`supersonic`)** into a dedicated **Home Assistant + Music Assistant** remote with [`SupersonicRemote`](../supersonic-remote) baked into `/system/priv-app/` as the sole HOME launcher.

---

## Build Output & Checksums

| File | Size | Purpose |
|------|------|---------|
| [`ev_supersonic_remote-4.4.4-ota.zip`](ev_supersonic_remote-4.4.4-ota.zip) | 102 MiB | TWRP-flashable ROM package |
| [`ev_supersonic_remote-4.4.4-ota.zip.md5sum`](ev_supersonic_remote-4.4.4-ota.zip.md5sum) | — | MD5 checksum |
| [`ev_supersonic_remote-4.4.4-ota.zip.sha256sum`](ev_supersonic_remote-4.4.4-ota.zip.sha256sum) | — | SHA-256 checksum |
| `src/out/target/product/supersonic/boot.img` | 2,142,208 B (81.72% of 2.5 MiB MTD limit) | XZ-compressed Linux 2.6.38.8 kernel + stripped ramdisk |
| `src/out/target/product/supersonic/system.img` | 175,682,496 B (47.87% of 350 MiB MTD limit) | Uncompressed `system/` image (~159.34 MiB payload in zip) |

- **MD5:** `b00eff2e7bb4ea46a6983105b1cce4c0`
- **SHA-256:** `1641ff905f1a557d7bd4cc576b2a15726bf3782fef07572a2ac89379b97234e4`

---

## Key ROM Customizations

- **Sole HOME Launcher:** `SupersonicRemote.apk` (API 19 multidex release build, v1-signed, `PRESIGNED`) installed in `/system/priv-app/SupersonicRemote.apk`, overriding `Launcher2`, `Launcher3`, `Home`, `Provision`, `OneTimeInitializer`, and `QuickSearchBox`.
  - *Note on APK signing:* KitKat's `BUILD_PREBUILT` runs legacy `zipalign`, which strips the APK Signature Scheme v2 block (8 KB) while leaving every archive entry byte-identical and v1 JAR-signed (`jarsigner -verify` passes). Android 4.4 KitKat only verifies v1 JAR signatures, though modern `apksigner` will note the stripped v2 block header.
- **Modern TLS 1.2 & Root CAs:**
  - `libcore/crypto/src/main/java/org/conscrypt/NativeCrypto.java`: registers 14 OpenSSL 1.0.1e TLS 1.2 AES-GCM & SHA-256/384 cipher suites, prepends them to `getDefaultCipherSuites()`, and sets default protocols to `TLSv1`, `TLSv1.1`, `TLSv1.2`.
  - `libcore/luni/src/main/files/cacerts/`: regenerated from Mozilla's `cacert.pem` via [`scripts/update_cacerts.py`](scripts/update_cacerts.py) using OpenSSL `-subject_hash_old` (113 root CAs, including ISRG Root X1 `6187b673.0`).
- **Kernel Stripping (`evervolv_supersonic_defconfig`):**
  - Disabled WiMAX (`CONFIG_WIMAX`, `CONFIG_WIMAX_SQN`), `MSM_RMNET`, `CIFS`, USB diag/RNDIS/accessory, IPv6 tunnels, `FTRACE`/`SCHED_DEBUG`/`SCHEDSTATS`, camera sensors, and `MSM_HDMI`.
  - Kept `CONFIG_KERNEL_XZ=y`, `CONFIG_MSM_SMD=y`, `CONFIG_MSM_ONCRPCROUTER=y` (required for battery/charging/audio ARM9 RPC), `CONFIG_BCMDHD=m`, `CONFIG_MSM_KGSL=y`, `CONFIG_ION=y`, `CONFIG_ZRAM=y`, `CONFIG_KSM=y`, and `CONFIG_SWAP=y`.
- **Memory & Performance:**
  - Re-enabled Dalvik JIT (removed `dalvik.vm.jit.codecachesize=0`) while keeping `ro.config.low_ram=true`.
  - Enabled 96 MB zram0 swap (`100663296` bytes via busybox `mkswap`/`swapon`, `swappiness=60`) in `init.qcom.post_boot.sh`.
- **Stripped Bloat / Hardware:**
  - Removed WiMAX daemons/blobs, camera HAL/blobs, GPS HAL/configs, `libhtc_ril.so`, CDMA/APN configs, Evervolv bloat (`EV*`, `Theme*`, `AndroidTerm`, `Torch`, `openssh`/`vim`/`rsync`, `10apps2sd`), and stock user apps (`Browser`, `Email`, `Calendar`, `Gallery2`, `Camera2`, `Dialer`, `Mms`, `Contacts`, `DeskClock`, `Launcher2`, `Launcher3`, `Provision`, etc.).
  - Set `ro.radio.noril=yes` and added `on property:ro.radio.noril=yes` → `stop ril-daemon` in `init.supersonic.rc`.
  - Retained `TeleService.apk` / `ContactsProvider.apk` / `TelephonyProvider.apk` only as inert framework stubs so `Settings.apk` does not crash.
- **Kiosk Defaults (`SettingsProvider` & `framework-res` overlays):**
  - Lockscreen disabled, stay awake on AC & USB (`STAY_ON_WHILE_PLUGGED_IN=3` in `DatabaseHelper.java`), Wi-Fi always on with sleep policy `NEVER` (`2`), airplane mode on with `cell,wimax,nfc` only (Wi-Fi & Bluetooth remain enabled), portrait rotation locked, `0666` permissions on `/sys/class/leds/{green,amber}/{brightness,blink}` for `LedController`.
- **Build-Time Fixes for KitKat + OpenJDK 7:**
  - `build/core/main.mk`: set `requires_openjdk := true` under `EXPERIMENTAL_USE_JAVA7` on Linux.
  - `external/proguard/lib/proguard.jar`: upgraded from ProGuard 4.4 to CyanogenMod 11 (`cm-11.0`) ProGuard 4.10 for Java 7 class format `51.0`.
  - `packages/apps/SupersonicRemote/Android.mk`: left `LOCAL_DEX_PREOPT` unset (`base_rules.mk` checks `ifdef LOCAL_DEX_PREOPT`).
  - `prebuilts/qemu-kernel/arm/LINUX_KERNEL_COPYING`: copied from `kernel/htc/qsd8k/COPYING` to satisfy notice-file packaging after removing `qemu-kernel`.
  - `device/htc/supersonic/full_supersonic.mk`: inherited `frameworks/webview/chromium/chromium.mk` and explicitly added `cacerts` to `PRODUCT_PACKAGES`.

---

## Flashing Instructions (TWRP on `S-OFF` HTC Supersonic)

> **Backup first!** Coming from CM7, perform a full TWRP backup (`boot`, `system`, `data`) before wiping.
> **Warning:** This ROM has been built and statically verified in the VM, **not yet tested on physical hardware.**

1. Copy `ev_supersonic_remote-4.4.4-ota.zip` (and optionally `ev_supersonic_remote-4.4.4-ota.zip.md5sum`) to the SD card:
   ```bash
   adb push /home/antigravity/supersonic-rom/ev_supersonic_remote-4.4.4-ota.zip /sdcard/
   ```
2. Boot into **TWRP**.
3. **Wipe → Advanced Wipe:** wipe `Dalvik Cache`, `System`, `Data`, and `Cache` (clean flash from CM7 is required).
4. **Install:** select `ev_supersonic_remote-4.4.4-ota.zip` and swipe to flash.
5. **Reboot → System.** First boot will build Dalvik cache and land directly inside `SupersonicRemote` (no Setup Wizard or stock launcher).
6. Connect to Wi-Fi via **Settings** (accessible from the app settings button / notification shade) or pre-stage configuration below.

### Zero-Typing HA / MA Provisioning (`/sdcard/remote_config.json`)

Copy your edited config (based on [`/home/antigravity/supersonic-remote/remote_config.example.json`](../supersonic-remote/remote_config.example.json)) to the SD card before launching the app:

```bash
adb push remote_config.json /sdcard/remote_config.json
```

`SupersonicRemote` automatically imports `/sdcard/remote_config.json` on startup.

---

## Rebuilding

### 1. Rebuild `SupersonicRemote` APK (Host)

```bash
./gradlew :app:assembleRelease
cp app/build/outputs/apk/release/app-release.apk \
  /home/antigravity/supersonic-rom/src/packages/apps/SupersonicRemote/SupersonicRemote.apk
```

### 2. Rebuild Docker Builder Image (If Needed)

```bash
docker build --build-arg UID=$(id -u) --build-arg GID=$(id -g) \
  -t supersonic-kitkat-builder:latest \
  /home/antigravity/supersonic-rom/docker
```

### 3. Rebuild ROM OTA `.zip` (Offline Inside Container)

```bash
docker run --rm \
  -v /home/antigravity/supersonic-rom:/home/antigravity/supersonic-rom \
  -w /home/antigravity/supersonic-rom/src \
  supersonic-kitkat-builder:latest \
  bash -c "source build/envsetup.sh && lunch ev_supersonic-userdebug && make -j4 otapackage"
```

*Note:* If you run a clean build (`make clobber`), the generated stub `out/target/common/obj/JAVA_LIBRARIES/android_stubs_current_intermediates/src/android/telephony/gsm/SmsMessage.java` may need its stray top-level `static` modifier removed (`public static class SmsMessage` → `public class SmsMessage`) for OpenJDK 7 compilation.

The built package is written to `src/out/target/product/supersonic/ev_supersonic-4.4.4-RemoteKiosk.zip`.

### 4. Publishing a Manual ROM OTA Release

ROM builds are too large (~50 GB tree) for free GitHub-hosted runners, so publish ROM OTAs manually using `rom-YYYYMMDD` tags:

1. Rebuild with an explicit date version if desired (`SUPERSONIC_ROM_VERSION=20261226 make -j4 otapackage`).
2. Generate checksum:
   ```bash
   sha256sum ev_supersonic_remote-4.4.4-ota.zip > ev_supersonic_remote-4.4.4-ota.zip.sha256
   ```
3. Create a GitHub Release tagged `rom-YYYYMMDD` with both `ev_supersonic_remote-4.4.4-ota.zip` and `ev_supersonic_remote-4.4.4-ota.zip.sha256` attached.
4. The remote's **Settings → System → Updates** page will detect it independently of `vX.Y.Z` app releases, verify SHA-256, back up connection settings to `/sdcard/remote_config.json`, write `/cache/recovery/openrecoveryscript`, and reboot into TWRP.

*Note on `su` permissions when pushing `su` via ADB:* always set `chown 0:0 /system/xbin/su && chmod 6755 /system/xbin/su`.
