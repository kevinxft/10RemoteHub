<p align="right"><a href="ARCHITECTURE.md">简体中文</a> | <strong>English</strong></p>

# 10RemoteHub 1.0 Architecture Contract

## 1. Crate & Application Layers

| Path | License | Responsibilities |
|---|---|---|
| `v1/crates/codec-g7221` | LGPL-2.1-or-later | Pure-Rust G.722.1 (16 kHz / 16 kbit/s) voice decoder (isolated crate preserving LGPL boundary) |
| `v1/crates/codec-msbc` | LGPL-2.1-or-later | Pure-Rust mSBC (16 kHz wideband SBC) decoder ported from FFmpeg `sbcdec.c`, bit-exact against `ffmpeg -f sbc` (used for HID mSBC) |
| `v1/crates/codec-adpcm` | MIT | Pure-Rust IMA-ADPCM decoder and 8 kHz → 16 kHz upsampler (used for ATV Voice) |
| `v1/crates/core` | MIT | Zero-OS-dependency core: HID report descriptor parser, wire state machines (`0416:0602` / `FIBER0D` / `ATV Voice` / HID mSBC) and structural BLE voice selection (`select_ble_voice_protocol`), `InputSource` health model, gesture/hold/9-key/9-grid/macro engines, 4-point homography rectification, Schema v2 config with lossless `0.3.x` migration, and redacted diagnostics |
| `v1/crates/runtime` | MIT | Desktop runtime: key dispatch engine (gestures, per-app layers, repeat, overlays, 9-key/9-grid/macros), voice session & soft-knee conditioning, chat-focus engine, `0416:0602` USB collector, `Platform` trait, and local CLI-to-app control channel |
| `v1/crates/cli` | MIT | Single-binary `10remotehub-cli`: reads/writes config directly and signals the running desktop app to reload |
| `v1/crates/ffi-mobile` | MIT | Mobile JNI/FFI bridge for Android (Kotlin) and iOS (Swift): wraps `0416:0602` OTG, `FIBER0D`, `ATV Voice`, `HID mSBC`, generic BLE HID, WAV encoding, 9-key Pinyin, and config migration |
| `v1/crates/ble-hci-direct` | MIT | `nusb`-based direct USB Bluetooth dongle stack (including `0BDA:*` firmware loading, BLE Central, SMP, GATT) |
| `v1/crates/hal-{macos,windows}` | MIT | OS-specific input capture, native-key suppression, key/mouse/AX/UIA injection, and audio routing (both macOS & Windows verified on physical hardware — see [docs/REMOTE-TYPES.en.md](docs/REMOTE-TYPES.en.md)). Windows virtual mic uses a WASAPI shared-mode writer (`wasapi.rs`) with self-unmute protection and temporary muting of competing CABLE Input sessions; state is persisted in `vmic_state.rs` for crash recovery |
| `v1/crates/hal-linux` | MIT | Linux & Android-Root HAL: `evdev` (`EVIOCGRAB`), `/dev/uinput` (X11/Wayland) + `xdotool` injection, zero-driver PipeWire/PulseAudio virtual mic (with disk-backed `virtual-mic-restore.json` crash recovery and spawn-failure rollback), silent XDG autostart, X11 foreground/window helpers, `udev` rules, and `remotehub-rootd` daemon (compiled & unit-tested on Ubuntu; physical hardware QA pending) |
| `v1/crates/phone-remote` | MIT | WeChat / mobile LAN QR remote-control server: WebSocket v2 protocol, token auth with pre-handshake cap, whitelisted app/file execution, desktop-authoritative panel sync, and watchdog-protected voice bridging; stop / token regeneration half-closes connections and stops executing commands from kicked clients, wildcard binds skip ports already held on `127.0.0.1`, and events are logged to `logs/phone-remote.log` (text by length only) |
| `v1/crates/win-driver-service` | MIT | Lightweight Windows install-time & on-demand WinUSB management service (pre-write GUID → bind → verify → auto-restore on uninstall) |
| `v1/apps/desktop` | MIT | Tauri v2 desktop app (React + TypeScript + Vite with Chinese/English i18n) and NSIS `Setup.exe` / macOS `Setup.pkg` / Linux `.deb` packaging |
| `v1/apps/android` | MIT | Kotlin + Compose Android app bundling `arm64-v8a` `libremotehub_ffi.so` and `libremotehub_rootd.so` (USB OTG, BLE GATT, AccessibilityService, virtual cursor, frosted-glass HUD, offline T9 Pinyin IME, OpenAI-compatible ASR, optional Root `evdev/uinput`, in-app updates (GitHub latest release + publisher signature check + system installer); physical device QA verified on Xiaomi 14 / Android 16 and shipped as signed ARM64 APK) |
| `v1/apps/ios` | MIT | *(Phase 3, prototype)* SwiftUI BLE voice & Shortcuts companion |

## 2. Core Invariants

1. **Strict decoupling of key health and voice health**: `SourceStatus` tracks `keys: ChannelHealth` and `voice: ChannelHealth` independently. Never fake `keys = Ready` from an empty Raw Input hook, and never tear down working key capture because a voice interface failed.
2. **Opaque driver/protocol internals**: The frontend consumes plain-language `ChannelHealth` codes/hints and recovery action enums — raw driver names and USB interface numbers stay out of primary UI copy.
3. **Forward-compatible config**: `remotes.json` Schema v2 loads and losslessly migrates `0.3.x` configs (removing legacy `is_fixed_model` branches, upgrading legacy `app` actions to `toggle_app`, and defaulting new fields such as `general.language`).
4. **Privacy & hardware-naming boundaries**: Logs record only allowlisted enums and numeric error codes. Refer to remotes/receivers/dongles by ID (`VID:PID` or firmware name); only Google Remote (`18D1:9450`) and Xiaomi Universal Remote (`2717:32B8`) are named.
5. **Reversible system changes**: Any temporary system mutation (default mic switch, muting competing CABLE Input streams) is persisted to disk before taking effect, restored immediately on stop, and recovered on next startup after any crash or forced exit.
6. **Updates trust only the signed checksum list**: Desktop and Android take the installer hash solely from a `SHA256SUMS.txt` whose `SHA256SUMS.txt.sig` verifies against the bundled publisher key; downloads may go direct to GitHub or through relay lines (`core::updater::GITHUB_DOWNLOAD_MIRRORS` / Android `AppUpdater.DOWNLOAD_MIRRORS`), which only relay bytes and never change verification.

## 3. Mobile Capability Boundaries (Android Verified on Physical Device & Shipped as Signed APK; iOS Planned)

- **Android scope (Classes 1, 2, and 3 only; Class 4 external-Bluetooth-dongle remotes are intentionally out of scope on Android)**:
  - **Non-root**: Class 1 (`UsbManager` OTG exclusive USB receiver capture for full keys + voice), Class 2 (`AccessibilityService` key remapping / suppression), Class 3 (OS-visible keys + `BluetoothGatt` `ATV Voice`); speech commits directly via `InputMethodService` (no virtual microphone needed).
  - **Root / Shizuku (optional enhancement)**: Reuses the Linux `evdev + uinput` Rust daemon (`libremotehub_rootd.so`) for Class 2/3 full kernel-level key capture, suppression, and hardware key/mouse injection.
- **iOS / iPadOS**: Operates strictly within sandbox boundaries as a `CoreBluetooth` BLE voice transcription + Shortcuts (`AppIntents`) trigger + configuration companion.
