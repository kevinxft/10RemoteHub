<p align="right"><a href="README.md">简体中文</a> | <strong>English</strong></p>

# 10RemoteHub 1.0 Source Guide

Version 1.0 is a Rust + Tauri rewrite of 10RemoteHub. For user installation, permissions, privacy, and known limitations, see the [root README](../README.en.md); installers are published on [GitHub Releases](https://github.com/yizhixiaoheigou/10RemoteHub/releases).

## Repository Layout

| Path | Purpose |
|---|---|
| `apps/desktop/` | Tauri v2 desktop app, React + TypeScript + Vite frontend (with built-in Chinese/English i18n), and macOS / Windows packaging scripts |
| `apps/android/` | Native Android client (Kotlin + Jetpack Compose + Rust JNI) supporting Bluetooth and 2.4G USB OTG remotes |
| `apps/ios/` | Early iOS prototype (outside current releases) |
| `crates/core/` | Platform-independent core: config schema, hardware wire protocols, gestures, 9-key/9-grid, perspective rectification, and redacted diagnostics |
| `crates/runtime/` | Desktop runtime: key dispatch engine, voice session, chat-focus engine, `0416:0602` USB collector, `Platform` trait, and local CLI control IPC |
| `crates/hal-macos/`, `crates/hal-windows/`, `crates/hal-linux/` | OS-specific input capture, original-key suppression, key/mouse/AX/UIA/X11 injection, and virtual audio routing |
| `crates/ble-hci-direct/` | Direct USB Bluetooth dongle stack over `nusb` (firmware loading, BLE Central, SMP, GATT) |
| `crates/phone-remote/` | WeChat / mobile LAN QR pairing & remote-control server with embedded touchpad panel protocol |
| `crates/ffi-mobile/` | Mobile Rust core JNI / C FFI bridge |
| `crates/cli/` | `10remotehub-cli` for safe user and AI config inspection/editing |
| `crates/codec-*/` | Isolated voice codec crates (`codec-g7221`, `codec-msbc`, `codec-adpcm`) with explicit per-crate license boundaries |
| `scripts/` | Third-party license notice generator, release manifest tools, and protocol research scripts |
| `docs/` | Remote verification matrix, 0.3.1 feature parity notes, and copy/ablation constraints |

Module responsibilities and core architectural invariants are documented in [ARCHITECTURE.en.md](ARCHITECTURE.en.md).

## Developer Entry Points

- Environment, tests, packaging, third-party notices, and PR checklist: [CONTRIBUTING.en.md](../CONTRIBUTING.en.md)
- Four remote categories, voice protocols, and hardware test matrix: [docs/REMOTE-TYPES.en.md](docs/REMOTE-TYPES.en.md)
- Feature parity with 0.3.1 (Chinese): [docs/PARITY-0.3.1.md](docs/PARITY-0.3.1.md)
- Copy & ablation constraints (Chinese): [docs/COPY-AND-ABLATION.md](docs/COPY-AND-ABLATION.md)
- AI CLI & troubleshooting workflow: [SKILL.en.md](SKILL.en.md)
- Changelog (Chinese): [CHANGELOG.md](../CHANGELOG.md)

Standard verification: run `cargo test --workspace` in `v1/`, and `pnpm test` + `pnpm build` in `apps/desktop/`. Detailed dependency setup and packaging commands are maintained exclusively in [CONTRIBUTING.en.md](../CONTRIBUTING.en.md).

## Verification Boundaries

Automated tests use temporary configs and mock devices — they never claim live USB devices, install drivers, change system audio routing, or inject real keystrokes. Offscreen/mock test passes do not substitute for physical hardware testing; record hardware results in `docs/REMOTE-TYPES.md` / `docs/REMOTE-TYPES.en.md`.
