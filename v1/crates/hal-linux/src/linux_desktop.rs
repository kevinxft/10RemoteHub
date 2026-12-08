//! Linux XDG Desktop Entry catalog, XDG silent autostart, clipboard, and X11/Wayland helpers.

use remotehub_runtime::{LaunchableAppInfo, RunningAppInfo};
use std::collections::BTreeSet;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

pub const AUTOSTART_DESKTOP_NAME: &str = "org.remotehub.desktop.desktop";
const AUTOSTART_HIDDEN_ARG: &str = "--start-hidden";

const LINUX_TERMINALS: &[&str] = &[
    "gnome-terminal",
    "gnome-terminal-server",
    "kgx",
    "ptyxis",
    "konsole",
    "xfce4-terminal",
    "mate-terminal",
    "tilix",
    "terminator",
    "alacritty",
    "kitty",
    "wezterm",
    "wezterm-gui",
    "foot",
    "xterm",
    "uxterm",
    "urxvt",
    "lxterminal",
    "qterminal",
    "guake",
    "yakuake",
    "sakura",
    "hyper",
    "warp-terminal",
];

pub fn is_wayland_session() -> bool {
    if let Ok(st) = std::env::var("XDG_SESSION_TYPE") {
        if st.eq_ignore_ascii_case("wayland") {
            return true;
        }
    }
    std::env::var_os("WAYLAND_DISPLAY").is_some() && std::env::var_os("DISPLAY").is_none()
}

pub fn which(bin: &str) -> Option<PathBuf> {
    let path_var = std::env::var_os("PATH")?;
    for dir in std::env::split_paths(&path_var) {
        let cand = dir.join(bin);
        if cand.is_file() {
            return Some(cand);
        }
    }
    None
}

// ---------------------------------------------------------------------------
// XDG Autostart (`~/.config/autostart/org.remotehub.desktop.desktop`)
// ---------------------------------------------------------------------------

pub fn autostart_desktop_path() -> Option<PathBuf> {
    if let Ok(xdg) = std::env::var("XDG_CONFIG_HOME") {
        let p = PathBuf::from(xdg.trim());
        if p.is_absolute() {
            return Some(p.join("autostart").join(AUTOSTART_DESKTOP_NAME));
        }
    }
    std::env::var_os("HOME").map(|h| {
        PathBuf::from(h)
            .join(".config")
            .join("autostart")
            .join(AUTOSTART_DESKTOP_NAME)
    })
}

/// Build an XDG Desktop Entry launching 10RemoteHub silently into the system tray.
pub fn build_autostart_desktop_entry(exe_path: &str) -> String {
    let escaped = exe_path
        .replace('\\', "\\\\")
        .replace('"', "\\\"")
        .replace('%', "%%");
    format!(
        "[Desktop Entry]\n\
         Type=Application\n\
         Version=1.0\n\
         Name=10RemoteHub\n\
         Comment=Remote controller & voice helper\n\
         Exec=\"{escaped}\" {AUTOSTART_HIDDEN_ARG}\n\
         Terminal=false\n\
         X-GNOME-Autostart-enabled=true\n"
    )
}

/// Upgrade a legacy XDG `.desktop` autostart entry lacking `--start-hidden` in place.
pub fn migrate_autostart_desktop_entry(existing: &str) -> Option<String> {
    let mut found_exec = false
        ;
    let mut changed = false;
    let mut out_lines = Vec::new();
    for line in existing.lines() {
        let trimmed = line.trim_start();
        if !found_exec && trimmed.starts_with("Exec=") {
            found_exec = true;
            let rhs = trimmed["Exec=".len()..].trim();
            if rhs.is_empty()
                || rhs
                    .split_whitespace()
                    .any(|tok| tok == AUTOSTART_HIDDEN_ARG)
            {
                return None;
            }
            let indent = &line[..line.len() - trimmed.len()];
            out_lines.push(format!("{indent}Exec={rhs} {AUTOSTART_HIDDEN_ARG}"));
            changed = true;
        } else {
            out_lines.push(line.to_string());
        }
    }
    if !changed {
        return None;
    }
    let mut out = out_lines.join("\n");
    if existing.ends_with('\n') {
        out.push('\n');
    }
    Some(out)
}

// ---------------------------------------------------------------------------
// XDG `.desktop` application scanner
// ---------------------------------------------------------------------------

pub fn xdg_application_dirs() -> Vec<PathBuf> {
    let home = std::env::var_os("HOME").map(PathBuf::from);
    let mut dirs = Vec::new();
    if let Ok(xdg_data) = std::env::var("XDG_DATA_HOME") {
        let p = PathBuf::from(xdg_data.trim());
        if p.is_absolute() {
            dirs.push(p.join("applications"));
        }
    } else if let Some(ref h) = home {
        dirs.push(h.join(".local/share/applications"));
    }
    let raw_dirs = std::env::var("XDG_DATA_DIRS")
        .unwrap_or_else(|_| "/usr/local/share:/usr/share".to_string());
    for part in raw_dirs.split(':') {
        let trimmed = part.trim();
        if !trimmed.is_empty() {
            dirs.push(PathBuf::from(trimmed).join("applications"));
        }
    }
    if let Some(ref h) = home {
        dirs.push(h.join(".local/share/flatpak/exports/share/applications"));
    }
    dirs.push(PathBuf::from("/var/lib/flatpak/exports/share/applications"));
    dirs.push(PathBuf::from("/var/lib/snapd/desktop/applications"));
    dirs
}

pub fn parse_desktop_entry(path: &Path) -> Option<LaunchableAppInfo> {
    let content = fs::read_to_string(path).ok()?;
    let mut in_entry = false;
    let mut entry_type = String::new();
    let mut no_display = false;
    let mut hidden = false;
    let mut name_default = String::new();
    let mut name_zh = String::new();
    let mut has_exec = false;

    for raw_line in content.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if line.starts_with('[') && line.ends_with(']') {
            in_entry = line == "[Desktop Entry]";
            continue;
        }
        if !in_entry {
            continue;
        }
        let Some((k, v)) = line.split_once('=') else {
            continue;
        };
        let key = k.trim();
        let val = v.trim();
        match key {
            "Type" => entry_type = val.to_string(),
            "NoDisplay" => no_display = val.eq_ignore_ascii_case("true"),
            "Hidden" => hidden = val.eq_ignore_ascii_case("true"),
            "Name" => name_default = val.to_string(),
            "Name[zh_CN]" | "Name[zh]" => {
                if name_zh.is_empty() {
                    name_zh = val.to_string();
                }
            }
            "Exec" => has_exec = !val.is_empty(),
            _ => {}
        }
    }
    if entry_type != "Application" || no_display || hidden || !has_exec {
        return None;
    }
    let stem = path.file_stem()?.to_string_lossy().trim().to_string();
    if stem.eq_ignore_ascii_case("org.remotehub.desktop")
        || stem.eq_ignore_ascii_case("10remotehub")
    {
        return None;
    }
    let name = if !name_zh.is_empty() {
        name_zh
    } else if !name_default.is_empty() {
        name_default
    } else {
        stem.clone()
    };
    Some(LaunchableAppInfo {
        name,
        path: path.to_string_lossy().into_owned(),
        source: "applications".to_string(),
    })
}

pub fn scan_launchable_apps() -> Vec<LaunchableAppInfo> {
    let mut seen = BTreeSet::new();
    let mut out = Vec::new();
    for dir in xdg_application_dirs() {
        let Ok(rd) = fs::read_dir(&dir) else { continue };
        for entry in rd.flatten() {
            let p = entry.path();
            if p.extension().and_then(|e| e.to_str()) != Some("desktop") {
                continue;
            }
            if let Some(app) = parse_desktop_entry(&p) {
                if seen.insert(app.path.to_ascii_lowercase()) {
                    out.push(app);
                }
            }
        }
    }
    out.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
    out
}

// ---------------------------------------------------------------------------
// Clipboard + X11 window/foreground helpers
// ---------------------------------------------------------------------------

pub fn write_clipboard(text: &str) -> Result<(), String> {
    let candidates: &[(&str, &[&str])] = if is_wayland_session() {
        &[("wl-copy", &[]), ("xclip", &["-selection", "clipboard"]), ("xsel", &["--clipboard", "--input"])]
    } else {
        &[("xclip", &["-selection", "clipboard"]), ("xsel", &["--clipboard", "--input"]), ("wl-copy", &[])]
    };
    for (bin, args) in candidates {
        if let Some(exe) = which(bin) {
            let mut child = Command::new(exe)
                .args(*args)
                .stdin(Stdio::piped())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("无法写入剪贴板（{bin}）：{e}"))?;
            if let Some(mut stdin) = child.stdin.take() {
                let _ = stdin.write_all(text.as_bytes());
            }
            let _ = child.wait();
            return Ok(());
        }
    }
    Err("未找到剪贴板工具（请安装 wl-clipboard 或 xclip）".into())
}

/// Query foreground X11 window `WM_CLASS` via `xprop` (returns `None` on Wayland or when `xprop` is absent).
pub fn x11_foreground_wm_class() -> Option<String> {
    if is_wayland_session() || std::env::var_os("DISPLAY").is_none() {
        return None;
    }
    let xprop = which("xprop")?;
    let active = Command::new(&xprop)
        .args(["-root", "_NET_ACTIVE_WINDOW"])
        .output()
        .ok()?;
    let active_str = String::from_utf8_lossy(&active.stdout);
    let win_id = active_str
        .split('#')
        .nth(1)?
        .split(',')
        .next()?
        .trim();
    if win_id.is_empty() || win_id == "0x0" {
        return None;
    }
    let cls = Command::new(&xprop)
        .args(["-id", win_id, "WM_CLASS"])
        .output()
        .ok()?;
    let cls_str = String::from_utf8_lossy(&cls.stdout);
    parse_wm_class(&cls_str)
}

pub fn parse_wm_class(xprop_output: &str) -> Option<String> {
    let rhs = xprop_output.split_once('=')?.1;
    let parts: Vec<String> = rhs
        .split('"')
        .enumerate()
        .filter(|(i, _)| i % 2 == 1)
        .map(|(_, s)| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .collect();
    parts.last().cloned().or_else(|| parts.first().cloned())
}

pub fn is_foreground_terminal() -> bool {
    x11_foreground_wm_class()
        .map(|c| {
            let low = c.to_ascii_lowercase();
            LINUX_TERMINALS.iter().any(|t| *t == low)
        })
        .unwrap_or(false)
}

pub fn x11_list_running_apps() -> Vec<RunningAppInfo> {
    if is_wayland_session() || std::env::var_os("DISPLAY").is_none() {
        return Vec::new();
    }
    let Some(wmctrl) = which("wmctrl") else {
        return Vec::new();
    };
    let Ok(out) = Command::new(wmctrl).args(["-lx"]).output() else {
        return Vec::new();
    };
    let mut seen = BTreeSet::new();
    let mut apps = Vec::new();
    for line in String::from_utf8_lossy(&out.stdout).lines() {
        let cols: Vec<&str> = line.split_whitespace().collect();
        if cols.len() < 4 {
            continue;
        }
        let wm_class = cols[2].split('.').next_back().unwrap_or(cols[2]).trim();
        if wm_class.is_empty()
            || wm_class.eq_ignore_ascii_case("10remotehub")
            || !seen.insert(wm_class.to_ascii_lowercase())
        {
            continue;
        }
        apps.push(RunningAppInfo {
            app_id: wm_class.to_string(),
            name: wm_class.to_string(),
            pid: 0,
        });
    }
    apps
}

pub fn launch_path(path: &str) -> Result<(), String> {
    let p = Path::new(path);
    if p.extension().and_then(|e| e.to_str()) == Some("desktop") {
        if let Some(gio) = which("gio") {
            Command::new(gio)
                .args(["launch", path])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("无法启动应用：{e}"))?;
            return Ok(());
        }
    }
    let opener = which("xdg-open").ok_or_else(|| "未找到 xdg-open，无法打开目标".to_string())?;
    Command::new(opener)
        .arg(path)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("无法打开目标：{e}"))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn autostart_desktop_entry_passes_start_hidden() {
        let entry = build_autostart_desktop_entry("/usr/bin/10RemoteHub");
        assert!(entry.contains("Exec=\"/usr/bin/10RemoteHub\" --start-hidden"));
        assert!(entry.contains("X-GNOME-Autostart-enabled=true"));
        assert_eq!(migrate_autostart_desktop_entry(&entry), None);

        let legacy = "[Desktop Entry]\nType=Application\nName=10RemoteHub\nExec=\"/usr/bin/10RemoteHub\"\nTerminal=false\n";
        let migrated = migrate_autostart_desktop_entry(legacy).expect("legacy desktop entry should migrate");
        assert!(migrated.contains("Exec=\"/usr/bin/10RemoteHub\" --start-hidden\n"));
        assert_eq!(migrate_autostart_desktop_entry(&migrated), None);
    }

    #[test]
    fn parses_wm_class_and_desktop_entry() {
        assert_eq!(
            parse_wm_class("WM_CLASS(STRING) = \"code\", \"Code\""),
            Some("Code".to_string())
        );

        let tmp = std::env::temp_dir().join(format!("rh-desktop-test-{}.desktop", std::process::id()));
        fs::write(
            &tmp,
            "[Desktop Entry]\nType=Application\nName=Firefox\nName[zh_CN]=火狐浏览器\nExec=firefox %u\n",
        )
        .unwrap();
        let parsed = parse_desktop_entry(&tmp).expect("valid desktop entry");
        assert_eq!(parsed.name, "火狐浏览器");
        let _ = fs::remove_file(&tmp);
    }
}
