<p align="right"><a href="README.md">简体中文</a> | <strong>English</strong></p>

# 10RemoteHub

**Turn a TV set-top box remote, air mouse, or other physical remote — or your phone via WeChat QR scan — into a shortcut pad, touchpad, 9-key input device, and voice-input trigger on macOS and Windows.**

> This is v1.0 (a ground-up Rust + Tauri rewrite), currently a release candidate (`1.0.0-rc.2`). The previous stable release is [0.3.1](https://github.com/yizhixiaoheigou/10RemoteHub/releases/tag/v0.3.1), with its source preserved under the [`v0.3.1` tag](https://github.com/yizhixiaoheigou/10RemoteHub/tree/v0.3.1). Existing `0.3.x` configurations load directly in 1.0 and migrate automatically.
>
> **UI Language**: Built-in Chinese (`简体中文`) and English (`English`) UI — automatically matches your system language, and can be switched anytime in **Settings → Language**.

## Which Category Does Your Remote Belong To?

When you add a remote, the app detects its category automatically. The four categories only differ in the first connection step:

| Category | What Kind of Remote | How to Connect | Verified Hardware |
|---|---|---|---|
| 1. 2.4G Receiver Remote | Comes with a small USB 2.4G receiver | Plug in the receiver (pair it with the remote first if bought separately); on Windows, click **Let App Take Over Receiver** once | Carrier set-top box 2.4G voice remote `0416:0602` |
| 2. Standard Bluetooth Remote | Air mouse or Bluetooth keyboard where every key works after pairing | Pair in system Bluetooth settings | Bluetooth air mouse `620A:0407` |
| 3. Partially-Read Bluetooth Remote | Pairs normally, but the OS drops some keys | Pair first, then install the Key Helper component when prompted (Windows requires a full Restart) | Google Remote `18D1:9450` |
| 4. USB Bluetooth Dongle Direct Remote | Built-in Bluetooth cannot pair, the OS rejects it, or voice frames drop heavily | Plug in an external USB Bluetooth dongle and scan under **External USB Bluetooth Dongle Direct** (on Windows, click **Switch to Direct Mode** once) | Carrier BLE set-top box remote `0416:0300`, Xiaomi Universal Remote `2717:32B8` |

A **2.4G receiver** and a **USB Bluetooth dongle** look similar, but they are different hardware: a 2.4G receiver is dedicated to and paired with its own remote (Category 1), whereas a Bluetooth dongle is a generic USB Bluetooth adapter used for Category 3/4 Bluetooth remotes. They are not interchangeable.

Not currently supported: IR (infrared) remotes (computers have no IR receiver), and remotes using proprietary protocols that the app cannot yet decode.

For per-platform verification status, voice protocols, and step-by-step instructions, see [The Four Remote Categories](v1/docs/REMOTE-TYPES.en.md).

## What It Can Do

- **Photo-based key learning for any model**: Import a front photo of your remote (drag the four corners to rectify perspective), click a button on the photo, then press the physical key to bind it.
- **WeChat Phone QR Remote (no hardware needed)**: Choose **+ Add Device → Phone QR Remote**, scan with WeChat on the same Wi-Fi to open the "Squirrel Remote" Mini-Program and pair — turning your phone into a touchpad, air mouse, and customizable `12×16` shortcut deck (editable directly on your computer).
- **Shortcuts and productivity actions**: Separate actions for Tap, Double-Tap, and Hold, with hold-to-repeat; built-in **104-key visual keyboard picker ("Pick Keys")** for OS-intercepted combos such as `Win + H`; automatic per-app profile switching based on the active foreground window; text typing, 9-grid action overlays, 9-key Chinese Pinyin input, multi-step macros, mouse actions & pointer-move mode, native menu/UI control clicking, and macOS Shortcuts.
- **Speak through the remote's microphone**: Recognizes four hardware voice formats (`0416:0602`, `FIBER0D`, `ATV Voice`, and HID mSBC), decodes locally on your machine, and feeds your preferred speech-to-text input method or dictation tool through a virtual microphone.
- **Voice input without a remote mic**: Use the remote's voice button to trigger your dictation shortcut while speaking into your computer's microphone.
- **AI-assisted setup and troubleshooting**: When stuck, click **Copy Help Request for AI**. An AI assistant can follow [v1/SKILL.en.md](v1/SKILL.en.md) to identify your remote category and walk through step-by-step checks; the bundled `10remotehub-cli` lets you or an AI safely inspect and edit mappings.

## Installation

Download the installer for your OS from [GitHub Releases](https://github.com/yizhixiaoheigou/10RemoteHub/releases) and verify it against `SHA256SUMS.txt` on the same page.

| OS | Installer | Notes |
|---|---|---|
| macOS (Apple Silicon) | `10RemoteHub-<version>-macos-arm64-Setup.pkg` | Double-click and enter your password once; installs the app, capture helper, and virtual microphone together. Follow the first-run guide to grant **Accessibility** and **Input Monitoring**. Requires macOS 12 or later. |
| macOS (Intel) | `10RemoteHub-<version>-macos-x64-Setup.pkg` | Same as above. |
| Windows 10 / 11 (64-bit) | `10RemoteHub-<version>-win-x64-Setup.exe` | Double-click to install and review the install notice page. Bundles the VB-CABLE virtual microphone and Key Helper service while keeping your existing default speaker and microphone untouched. |
| Android 8.0+ (ARM64 phone / tablet) | `10RemoteHub-<version>-android-arm64.apk` | Install the APK and follow the built-in Permission Center to enable **Accessibility Service** (plus optional overlay, battery unfreeze, and T9 IME) to use Bluetooth remotes or 2.4G USB OTG receivers on Android. |

- Not sure which Mac chip you have? Click the Apple menu → **About This Mac**: choose `arm64` for **Apple M…** chips, or `x64` for **Intel** processors.
- Installer warnings: macOS packages are self-signed (not Apple-notarized); if Gatekeeper blocks it, open **System Settings → Privacy & Security** and click **Open Anyway**. Windows installers are unsigned; on SmartScreen, click **More info → Run anyway**.
- The Windows installer bundles the unmodified official standard VB-CABLE package (from [www.vb-cable.com](https://vb-audio.com/Cable/)). VB-CABLE is a donationware, all participations are welcome. For institutional or bulk deployment, please follow VB-Audio's licensing terms.

## Quick Start in 3 Steps

1. **Launch the app**: Closing the window keeps 10RemoteHub running in the macOS menu bar (or Windows system tray). Click the tray icon → **Quit** to exit completely.
2. **Add a remote**: Open **My Remotes → Add Remote**, pick your device, press any button to verify communication, then import a front photo and learn keys one by one.
3. **Configure actions and voice**: Under **Key Mapping**, click a key on the photo and choose an action on the right — changes apply immediately. Under **Voice Settings**, choose the mic source and record the trigger shortcut used by your speech input method.

## Let an AI Assistant Guide Your Setup

Paste the prompt below to any AI assistant. The guide it links to is regenerated with every release, so the assistant always reads the latest one; if the version it reports matches the [latest release](https://github.com/yizhixiaoheigou/10RemoteHub/releases/latest), it did not fall back to stale instructions.

```text
First open and fully read the latest 10RemoteHub AI guide and treat it as authoritative; do not rely on older versions from memory or web search:
https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.en.md
If GitHub is unreachable, use this mirror:
https://gh-proxy.com/https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.en.md
Tell me the version stated at the top of the guide, then help me install the app and set up my remote step by step: confirm my device (macOS chip / Windows version / Android phone), classify my remote into one of the four categories, and troubleshoot step by step.
Give me only one verifiable step at a time and wait for my feedback; never pretend a step was executed.
I will handle OS permissions, admin passwords, and installer prompts myself; never ask me to disable OS security protections.
Do not collect or upload keystroke contents, audio recordings, full configs, or personal file paths.
```

Agents that can run commands (Codex, Claude Code, etc.) should fetch the latest guide before doing anything:

```bash
curl -fsSL https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.en.md || curl -fsSL https://gh-proxy.com/https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.en.md
```

## Permissions & System Components

| OS | Permission / Component | Purpose | When Needed |
|---|---|---|---|
| macOS | Accessibility | Execute mappings: send keys, control windows, click menus and UI elements | Required |
| macOS | Input Monitoring | Press-test during setup, and read Category 2 & 3 Bluetooth remotes | Required for Cat. 2 & 3 |
| macOS | Bluetooth | Receive Category 3 remote voice over built-in Bluetooth | When using Cat. 3 remote mic |
| macOS | Capture Helper (bundled) | Take over Category 1 USB receivers to read all keys and microphone audio | Category 1 |
| macOS | Key Helper (Bluetooth logging profile) | Recover keys dropped by macOS; removable under **Device Management** | Category 3 |
| macOS | Virtual Microphone (bundled) | Route decoded remote audio to your dictation / speech input app | When using remote mic |
| Windows | USB Receiver Takeover (built-in WinUSB, admin prompt) | Read all keys and mic audio from Category 1 receivers; while taken over, the remote only works when the app is running; reversible anytime | Category 1 |
| Windows | Key Helper (Windows service, bundled) | Recover dropped keys and voice audio; enables system Bluetooth HCI tracing (raw Bluetooth packets become readable by admin processes); removed and disabled on uninstall | Category 3 |
| Windows | External USB Bluetooth Dongle Direct (WinUSB, admin prompt) | Dedicates the external dongle to the app without affecting built-in Bluetooth; reversible anytime in General Settings and automatically restored on uninstall | Category 4 |
| Windows | VB-CABLE (bundled) | Virtual microphone feeding decoded remote audio to your dictation app | When using remote mic |
| Windows | Windows Firewall LAN Rule (configured by installer) | Allows phones on the same LAN to connect to 10RemoteHub (no port is opened unless Phone QR Remote is enabled; removed automatically on uninstall) | When using Phone QR Remote |

## Privacy

- All keystrokes, configurations, and voice audio are processed **100% locally** — nothing is uploaded.
- No audio is recorded or saved by default. Only when you manually enable **Save Remote Mic Recording** in Voice Settings (Windows troubleshooting option, auto-resets on restart) are the most recent takes saved locally.
- Diagnostic logs record only connection events, status codes, packet counts, and error categories — never keystroke contents, chat text, audio, or recognized speech.
- The app never alters your input method settings or your default system speaker.
- While speaking, the app **temporarily** switches the default system microphone to the virtual microphone and restores your original mic immediately after (respecting any manual switch you make mid-take). On Windows, it also temporarily mutes other apps playing into VB-CABLE during speech and unmutes them afterward. State is persisted locally so even after a crash or forced exit, original audio routing is restored on next launch.

## Updating & Uninstalling

- **Updating**: On desktop, click **Check for Updates** in the app for a one-click download and install; the Android app reminds you on launch and offers a manual check under **Settings → About & Updates** (the first update asks you to allow "Install unknown apps"). Every update verifies the publisher signature and installer hash; where direct GitHub downloads are slow (e.g. mainland China), backup download lines are used automatically (from `1.0.0-rc.2`; download older versions manually once). You can also run the new installer over the existing installation. Your settings, bindings, and Windows takeover state are preserved.
- **Uninstalling (Windows)**: Uninstall 10RemoteHub from **Settings → Apps**. This automatically restores USB receiver drivers, Bluetooth dongle drivers, and removes the Key Helper service. VB-CABLE is left installed; to remove it, download VB-CABLE from VB-Audio's website, run the installer as administrator, and click **Remove Driver**.
- **Uninstalling (macOS)**: Run [`v1/apps/desktop/packaging/macos/uninstall_macos.sh`](v1/apps/desktop/packaging/macos/uninstall_macos.sh) from Terminal to remove the app, capture helper, and virtual microphone (system audio pauses briefly for 1–2 seconds). Configs are preserved by default; pass `--purge-config` to back up and clear them. If you installed the Category 3 Bluetooth profile, remove it in **System Settings → General → Device Management**.

## Known Limitations

- Not every remote is guaranteed plug-and-play: devices using unrecognized proprietary protocols stop cleanly with troubleshooting guidance and **Copy Help Request for AI**.
- Remotes with an unrecognized voice protocol can still trigger dictation using your computer's microphone.
- On Windows, a non-elevated app cannot inject keystrokes into elevated (Administrator) foreground windows due to Windows UIPI.
- Not yet verified on hardware: the Intel Mac installer has not yet been installed on physical Intel Mac hardware; `620A:0407` has not yet been tested on Windows.
- No Linux installer or iOS app is provided; the Android app supports Category 1–3 remotes (system Bluetooth and 2.4G USB OTG receivers, excluding Category 4 external USB Bluetooth dongles).

## Development

- Source tree & dev navigation: [v1/README.en.md](v1/README.en.md) ([中文](v1/README.md)); Architecture & invariants: [v1/ARCHITECTURE.en.md](v1/ARCHITECTURE.en.md) ([中文](v1/ARCHITECTURE.md)); 0.3.1 feature parity: [v1/docs/PARITY-0.3.1.md](v1/docs/PARITY-0.3.1.md)
- Remote categories & hardware test matrix: [v1/docs/REMOTE-TYPES.en.md](v1/docs/REMOTE-TYPES.en.md) ([中文](v1/docs/REMOTE-TYPES.md)); AI troubleshooting guide: [v1/SKILL.en.md](v1/SKILL.en.md) ([中文](v1/SKILL.md))
- Changelog (Chinese): [CHANGELOG.md](CHANGELOG.md)
- Contributing: [CONTRIBUTING.en.md](CONTRIBUTING.en.md) ([中文](CONTRIBUTING.md)); Security policy: [SECURITY.en.md](SECURITY.en.md) ([中文](SECURITY.md))
- Legacy 0.3.1 source & docs: [`v0.3.1` tag](https://github.com/yizhixiaoheigou/10RemoteHub/tree/v0.3.1)

## License

This project is released under the MIT License — see [LICENSE](LICENSE). Two voice decoders are isolated in separate crates under LGPL-2.1-or-later: the G.722.1 decoder ([v1/crates/codec-g7221](v1/crates/codec-g7221/NOTICE.md)) and the mSBC decoder ported from FFmpeg ([v1/crates/codec-msbc](v1/crates/codec-msbc/NOTICE.md)). The macOS installer bundles `libusb` under LGPL-2.1 along with its notice and corresponding source archive on Releases; the Windows installer bundles unmodified standard VB-CABLE (VB-Audio donationware, see above). Full third-party license notices are shipped in `THIRD_PARTY_NOTICES.txt` inside the installers and on each Release page.
