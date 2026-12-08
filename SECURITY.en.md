<p align="right"><a href="SECURITY.md">简体中文</a> | <strong>English</strong></p>

# Security Policy

Active development is on the `1.0.0-alpha.x` line (currently `1.0.0-alpha.62`+); the previous stable release `0.3.1` remains as a maintenance baseline. Please specify the exact version number and operating system in any vulnerability report.

**Never post secrets, personal keybindings/text macros, audio recordings, full configs, or logs containing personal file paths in public issues.** A vulnerability report should include affected versions, platforms, minimal reproduction steps, and impact, with sensitive details shared privately.

The app's **Copy Diagnostics for AI** output contains only redacted status fields and error codes; **Export Logs** includes diagnostic state and recent log tails without audio recordings, typed text, or recognized speech. Still, please review exported files before sharing. Config backups and local troubleshooting recordings stay on your machine.

For private disclosure, please submit a report through GitHub's [Report a vulnerability](https://github.com/yizhixiaoheigou/10RemoteHub/security/advisories/new) page (GitHub login required). If the advisory form is temporarily unavailable, please wait for the maintainer to restore it rather than filing a public issue.

Privileged actions (Windows USB receiver / Bluetooth dongle WinUSB takeover, Key Helper service, macOS capture helper installation) run only after explicit user confirmation via OS elevation prompts and can be reverted inside the app or on uninstall. In-app automatic installer downloads verify both the publisher signature (`SHA256SUMS.txt.sig`) and the `SHA256SUMS.txt` digest; unsigned alpha builds do not auto-download and instead direct users to verify and download manually from Releases. After a vulnerability is reported, we will reproduce, fix, and verify affected platforms before coordinating disclosure.
