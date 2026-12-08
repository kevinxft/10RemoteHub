<p align="right"><a href="CONTRIBUTING.md">简体中文</a> | <strong>English</strong></p>

# Contributing

The v1.0 codebase lives under `v1/` (Rust + Tauri backend, React + TypeScript + Vite frontend). You will need Rust stable, Node.js, and pnpm.

- **Tests**: Run `cargo test --workspace` inside `v1/`; for the frontend, run `pnpm install`, `pnpm test`, and `pnpm build` (includes TypeScript type-checking) inside `v1/apps/desktop`.
- **Windows installer**: Run `v1/apps/desktop/packaging/windows/build_setup_exe.ps1 -VbCableZip <official-vbcable-zip>` on Windows (runs all tests before packaging).
- **macOS installer**: Run `v1/apps/desktop/packaging/macos/build_release_mac.sh` for both architectures and `build_setup_pkg.sh` to assemble the `.pkg`. The bundled `libusb` is built from official source targeting macOS 12 via `build_libusb.sh`.
- **Android APK**: Run `v1/apps/android/scripts/build_rust_android.sh` to cross-compile and strip `arm64-v8a` Rust native libraries, then run `gradle :app:testDebugUnitTest :app:assembleRelease` in `v1/apps/android`, followed by `zipalign` and `apksigner`.
- **Third-party notices**: Whenever Rust or npm dependencies change, run `python3 v1/scripts/third_party_notices.py` to refresh the bundled `THIRD_PARTY_NOTICES.txt`.
- **Path hygiene**: All platform packaging scripts remap local machine paths out of release binaries (`--remap-path-prefix`). Before publishing, verify with `strings` that no personal paths leak into release binaries.

Automated tests default to temporary config directories and mock devices. Never take over live USB devices, install drivers, modify default audio routing, or inject real foreground keystrokes inside automated tests. Keep simulated verification distinct from physical hardware testing — passing offscreen tests does not count as hardware-verified.

Bug-fix PRs should include reproduction steps, affected platforms, and regression tests. Before committing, inspect your diff and never commit audio recordings, personal configs, full logs, device serial numbers, Bluetooth MAC addresses, secrets, build outputs, or proprietary third-party binaries. Use example configs for screenshots, and document the author, source, and license for any new assets. Preserve original third-party copyrights and licenses — never re-license third-party code under the project's MIT license.

For new dependencies, explain their purpose, license, and packaging scope. When changing driver takeover, Key Helper, default audio routing, or update flows, include failure, exit, and recovery tests.

Regular bugs and feature requests can be filed as public GitHub issues. For security vulnerabilities, please follow [SECURITY.en.md](SECURITY.en.md). Pull request descriptions should explain the problem, the fixed behavior, what was verified, and what remains unverified.
