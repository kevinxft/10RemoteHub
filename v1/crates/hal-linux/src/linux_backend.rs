//! Full Linux `PlatformBackend` implementation (`remotehub-hal-linux`).
//!
//! Covers X11 and Wayland sessions:
//! - Input injection: kernel `/dev/uinput` (works on both X11 and Wayland), with X11 `xdotool` fallback.
//! - Virtual microphone: zero-driver PipeWire / PulseAudio (`pactl` + `pacat`/`pw-cat`).
//! - Desktop integration: XDG `.desktop` apps, silent XDG autostart, X11 foreground/window control.
//! - Device discovery: USB `nusb` + `sysfs` `/sys/class/input/event*` (Bluetooth & USB HID remotes).

use crate::evdev_uinput::{UinputInjector, enumerate_linux_hid_devices};
use crate::linux_audio::LinuxAudioBridge;
use crate::linux_desktop::{
    autostart_desktop_path, build_autostart_desktop_entry, is_foreground_terminal,
    is_wayland_session, launch_path, migrate_autostart_desktop_entry, scan_launchable_apps, which,
    write_clipboard, x11_foreground_wm_class, x11_list_running_apps,
};
use remotehub_core::model::{MouseAction, UiElementOp, UiElementSpec};
use remotehub_runtime::{
    AudioOutputDeviceInfo, DetectedDevice, LaunchableAppInfo, PermissionsSnapshot, PickedUiElement,
    PlatformBackend, RunningAppInfo, WindowOp, scan_usb_devices_readonly,
};
use std::collections::BTreeMap;
use std::fs;
use std::process::{Command, Stdio};
use std::thread;
use std::time::Duration;

/// Linux desktop platform backend.
pub struct LinuxPlatformBackend {
    uinput: UinputInjector,
    audio: LinuxAudioBridge,
}

impl Default for LinuxPlatformBackend {
    fn default() -> Self {
        Self::new()
    }
}

impl LinuxPlatformBackend {
    pub fn new() -> Self {
        Self {
            uinput: UinputInjector::new(),
            audio: LinuxAudioBridge::new(),
        }
    }

    pub fn set_state_dir(&self, config_dir: &std::path::Path) {
        self.audio.set_state_dir(config_dir);
    }

    fn xdotool_key_fallback(&self, keys: &[String], action: &str) -> Result<(), String> {
        if is_wayland_session() {
            return Err("Wayland 会话需要 /dev/uinput 权限才能模拟按键（请安装 udev 规则后重新登录）".into());
        }
        let xdotool = which("xdotool")
            .ok_or_else(|| "无法访问 /dev/uinput 且未安装 xdotool，无法模拟按键".to_string())?;
        let mapped: Vec<String> = keys.iter().map(|k| xdotool_key_name(k)).collect();
        let chord = mapped.join("+");
        let status = Command::new(xdotool)
            .args([action, "--clearmodifiers", &chord])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .map_err(|e| format!("xdotool 执行失败：{e}"))?;
        if status.success() {
            Ok(())
        } else {
            Err(format!("xdotool {action} {chord} 执行失败"))
        }
    }
}

fn xdotool_key_name(k: &str) -> String {
    match k.trim().to_ascii_lowercase().as_str() {
        "ctrl" | "control" | "lctrl" => "Control_L".into(),
        "rctrl" => "Control_R".into(),
        "shift" | "lshift" => "Shift_L".into(),
        "rshift" => "Shift_R".into(),
        "alt" | "option" | "lalt" => "Alt_L".into(),
        "ralt" => "Alt_R".into(),
        "cmd" | "meta" | "super" | "win" | "lcmd" => "Super_L".into(),
        "rcmd" => "Super_R".into(),
        "enter" | "return" => "Return".into(),
        "esc" | "escape" => "Escape".into(),
        "backspace" => "BackSpace".into(),
        "tab" => "Tab".into(),
        "space" => "space".into(),
        "up" => "Up".into(),
        "down" => "Down".into(),
        "left" => "Left".into(),
        "right" => "Right".into(),
        "pageup" | "page_up" => "Prior".into(),
        "pagedown" | "page_down" => "Next".into(),
        "home" => "Home".into(),
        "end" => "End".into(),
        "insert" => "Insert".into(),
        "delete" | "del" => "Delete".into(),
        "caps_lock" | "capslock" => "Caps_Lock".into(),
        "print_screen" | "printscreen" => "Print".into(),
        "scroll_lock" => "Scroll_Lock".into(),
        "pause" => "Pause".into(),
        "menu" => "Menu".into(),
        "num_lock" => "Num_Lock".into(),
        "num_div" => "KP_Divide".into(),
        "num_mul" => "KP_Multiply".into(),
        "num_sub" => "KP_Subtract".into(),
        "num_add" => "KP_Add".into(),
        "num_enter" => "KP_Enter".into(),
        "num_dec" => "KP_Decimal".into(),
        "num_0" => "KP_0".into(),
        "num_1" => "KP_1".into(),
        "num_2" => "KP_2".into(),
        "num_3" => "KP_3".into(),
        "num_4" => "KP_4".into(),
        "num_5" => "KP_5".into(),
        "num_6" => "KP_6".into(),
        "num_7" => "KP_7".into(),
        "num_8" => "KP_8".into(),
        "num_9" => "KP_9".into(),
        "[" => "bracketleft".into(),
        "]" => "bracketright".into(),
        "-" => "minus".into(),
        "=" => "equal".into(),
        "\\" => "backslash".into(),
        ";" => "semicolon".into(),
        "'" => "apostrophe".into(),
        "," => "comma".into(),
        "." => "period".into(),
        "/" => "slash".into(),
        "`" => "grave".into(),
        "volume_up" => "XF86AudioRaiseVolume".into(),
        "volume_down" => "XF86AudioLowerVolume".into(),
        "mute" => "XF86AudioMute".into(),
        "play_pause" => "XF86AudioPlay".into(),
        "next_track" => "XF86AudioNext".into(),
        "previous_track" => "XF86AudioPrev".into(),
        other => other.to_string(),
    }
}

impl PlatformBackend for LinuxPlatformBackend {
    fn platform_name(&self) -> &'static str {
        "linux"
    }

    fn send_keys(&self, keys: &[String], down: bool) -> Result<(), String> {
        match self.uinput.send_keys_checked(keys, down) {
            Ok(()) => Ok(()),
            Err(err) if err.allow_fallback() => self
                .xdotool_key_fallback(keys, if down { "keydown" } else { "keyup" })
                .map_err(|_| err.into_message()),
            Err(err) => Err(err.into_message()),
        }
    }

    fn tap_keys(&self, keys: &[String]) -> Result<(), String> {
        match self.uinput.tap_keys_checked(keys) {
            Ok(()) => Ok(()),
            Err(err) if err.allow_fallback() => self
                .xdotool_key_fallback(keys, "key")
                .map_err(|_| err.into_message()),
            Err(err) => Err(err.into_message()),
        }
    }

    fn send_media(&self, op: &str) -> Result<(), String> {
        let key = vec![op.to_string()];
        self.tap_keys(&key)
    }

    fn scroll(&self, up: bool) -> Result<(), String> {
        match self.uinput.scroll(up) {
            Ok(()) => Ok(()),
            Err(uinput_err) => {
                if let Some(xdotool) = (!is_wayland_session()).then(|| which("xdotool")).flatten() {
                    let btn = if up { "4" } else { "5" };
                    let ok = Command::new(xdotool)
                        .args(["click", btn])
                        .status()
                        .is_ok_and(|s| s.success());
                    if ok {
                        return Ok(());
                    }
                }
                Err(uinput_err)
            }
        }
    }

    fn mouse_button(&self, button: MouseAction, down: bool) -> Result<(), String> {
        match self.uinput.mouse_button(button, down) {
            Ok(()) => Ok(()),
            Err(uinput_err) => {
                if let Some(xdotool) = (!is_wayland_session()).then(|| which("xdotool")).flatten() {
                    let btn = match button {
                        MouseAction::Left | MouseAction::LeftDouble => "1",
                        MouseAction::Middle => "2",
                        MouseAction::Right => "3",
                    };
                    let op = if down { "mousedown" } else { "mouseup" };
                    let ok = Command::new(xdotool)
                        .args([op, btn])
                        .status()
                        .is_ok_and(|s| s.success());
                    if ok {
                        return Ok(());
                    }
                }
                Err(uinput_err)
            }
        }
    }

    fn mouse_double_click(&self) -> Result<(), String> {
        self.mouse_button(MouseAction::Left, true)?;
        thread::sleep(Duration::from_millis(12));
        self.mouse_button(MouseAction::Left, false)?;
        thread::sleep(Duration::from_millis(40));
        self.mouse_button(MouseAction::Left, true)?;
        thread::sleep(Duration::from_millis(12));
        self.mouse_button(MouseAction::Left, false)
    }

    fn move_mouse_delta(&self, dx: i32, dy: i32) -> Result<(), String> {
        match self.uinput.move_rel(dx, dy) {
            Ok(()) => Ok(()),
            Err(uinput_err) => {
                if let Some(xdotool) = (!is_wayland_session()).then(|| which("xdotool")).flatten() {
                    let ok = Command::new(xdotool)
                        .args(["mousemove_relative", "--", &dx.to_string(), &dy.to_string()])
                        .status()
                        .is_ok_and(|s| s.success());
                    if ok {
                        return Ok(());
                    }
                }
                Err(uinput_err)
            }
        }
    }

    fn type_text(&self, text: &str, enter: bool) -> Result<(), String> {
        write_clipboard(text)?;
        thread::sleep(Duration::from_millis(25));
        let paste_chord: Vec<String> = if is_foreground_terminal() {
            vec!["ctrl".into(), "shift".into(), "v".into()]
        } else {
            vec!["ctrl".into(), "v".into()]
        };
        self.tap_keys(&paste_chord)?;
        if enter {
            thread::sleep(Duration::from_millis(20));
            self.tap_keys(&["enter".into()])?;
        }
        Ok(())
    }

    fn run_common(&self, target: &str) -> Result<(), String> {
        if matches!(
            target,
            "volume_up" | "volume_down" | "mute" | "play_pause" | "previous_track" | "next_track"
        ) {
            return self.send_media(target);
        }
        if target == "scroll_up" {
            return self.scroll(true);
        }
        if target == "scroll_down" {
            return self.scroll(false);
        }
        let chord: &[&str] = match target {
            "copy" => &["ctrl", "c"],
            "paste" => &["ctrl", "v"],
            "cut" => &["ctrl", "x"],
            "undo" => &["ctrl", "z"],
            "select_all" => &["ctrl", "a"],
            "find" => &["ctrl", "f"],
            "save" => &["ctrl", "s"],
            "switch_app" => &["alt", "tab"],
            "previous_app" => &["alt", "shift", "tab"],
            "next_tab" => &["ctrl", "tab"],
            "previous_tab" => &["ctrl", "shift", "tab"],
            "next_window" => &["alt", "`"],
            "previous_window" => &["alt", "shift", "`"],
            "overview" => &["cmd"],
            "system_search" => &["cmd"],
            "show_desktop" => &["ctrl", "alt", "d"],
            "screenshot" => &["printscreen"],
            "page_up" => &["pageup"],
            "page_down" => &["pagedown"],
            "lock_screen" => &["cmd", "l"],
            "fullscreen" => &["f11"],
            "hide_current_app" => &["cmd", "h"],
            "space_left" | "win_desktop_left" => &["ctrl", "alt", "left"],
            "space_right" | "win_desktop_right" => &["ctrl", "alt", "right"],
            "snap_left" => &["cmd", "left"],
            "snap_right" => &["cmd", "right"],
            "maximize_window" => &["cmd", "up"],
            _ => return Err(format!("当前 Linux 桌面暂不支持操作：{target}")),
        };
        let keys: Vec<String> = chord.iter().map(|s| (*s).to_string()).collect();
        self.tap_keys(&keys)
    }

    fn toggle_app(&self, path: &str) -> Result<(), String> {
        if !is_wayland_session() {
            if let Some(wmctrl) = which("wmctrl") {
                let stem = std::path::Path::new(path)
                    .file_stem()
                    .map(|s| s.to_string_lossy().into_owned())
                    .unwrap_or_else(|| path.to_string());
                let activated = Command::new(wmctrl)
                    .args(["-x", "-a", &stem])
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .status()
                    .is_ok_and(|s| s.success());
                if activated {
                    return Ok(());
                }
            }
        }
        launch_path(path)
    }

    fn open_file(&self, path: &str, application: Option<&str>) -> Result<(), String> {
        if let Some(app) = application.map(str::trim).filter(|s| !s.is_empty()) {
            Command::new(app)
                .arg(path)
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("无法用「{app}」打开文件：{e}"))?;
            return Ok(());
        }
        launch_path(path)
    }

    fn window_op(&self, op: WindowOp) -> Result<(), String> {
        match op {
            WindowOp::Minimize => {
                if !is_wayland_session() {
                    if let Some(xdotool) = which("xdotool") {
                        let ok = Command::new(xdotool)
                            .args(["getactivewindow", "windowminimize"])
                            .status()
                            .is_ok_and(|s| s.success());
                        if ok {
                            return Ok(());
                        }
                    }
                }
                self.tap_keys(&["cmd".into(), "h".into()])
            }
            WindowOp::Close => self.tap_keys(&["alt".into(), "f4".into()]),
            WindowOp::QuitApp => self.tap_keys(&["ctrl".into(), "q".into()]),
        }
    }

    fn run_mac_shortcut(&self, _name: &str) -> Result<(), String> {
        Err("快捷指令仅支持 macOS".into())
    }

    fn list_mac_shortcuts(&self) -> Vec<String> {
        Vec::new()
    }

    fn run_ui_element(
        &self,
        _application: &str,
        _op: UiElementOp,
        _spec: &UiElementSpec,
    ) -> Result<(), String> {
        Err("当前 Linux 桌面暂不支持界面控件定位动作".into())
    }

    fn pick_ui_element(&self) -> Result<PickedUiElement, String> {
        Err("当前 Linux 桌面暂不支持界面控件拾取".into())
    }

    fn list_running_apps(&self) -> Vec<RunningAppInfo> {
        x11_list_running_apps()
    }

    fn list_launchable_apps(&self) -> Vec<LaunchableAppInfo> {
        scan_launchable_apps()
    }

    fn run_app_menu(&self, _application: &str, _path: &[String]) -> Result<(), String> {
        Err("当前 Linux 桌面暂不支持应用菜单命令".into())
    }

    fn foreground_app_id(&self) -> Option<String> {
        x11_foreground_wm_class()
    }

    fn focus_chat_input(&self) -> Result<bool, String> {
        Ok(false)
    }

    fn audio_start(&self, gain_db: f32, switch_default_input: bool) -> Result<(), String> {
        self.audio.start(gain_db, switch_default_input, None)
    }

    fn audio_start_with_device(
        &self,
        gain_db: f32,
        switch_default_input: bool,
        output_device: Option<&str>,
    ) -> Result<(), String> {
        self.audio
            .start(gain_db, switch_default_input, output_device)
    }

    fn audio_feed_pcm16k(&self, pcm_le16: &[u8]) -> Result<(), String> {
        self.audio.feed_pcm16k(pcm_le16)
    }

    fn audio_stop(&self) {
        let _ = self.audio.stop();
    }

    fn audio_stop_checked(&self) -> Result<(), String> {
        self.audio.stop()
    }

    fn list_audio_output_devices(&self) -> Vec<AudioOutputDeviceInfo> {
        self.audio.list_output_devices()
    }

    fn is_virtual_mic_ready(&self) -> bool {
        self.audio.is_virtual_mic_ready()
    }

    fn install_virtual_mic(&self) -> Result<String, String> {
        self.audio.ensure_virtual_mic()
    }

    fn autostart_enabled(&self) -> bool {
        autostart_desktop_path().is_some_and(|p| p.exists())
    }

    fn set_autostart(&self, enabled: bool) -> Result<(), String> {
        let path =
            autostart_desktop_path().ok_or_else(|| "无法定位 XDG 自启动目录".to_string())?;
        if !enabled {
            if path.exists() {
                fs::remove_file(&path).map_err(|e| format!("移除开机自启失败：{e}"))?;
            }
            return Ok(());
        }
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("创建自启动目录失败：{e}"))?;
        }
        let exe = std::env::current_exe()
            .map(|p| p.to_string_lossy().into_owned())
            .unwrap_or_else(|_| "/usr/bin/10RemoteHub".into());
        let content = build_autostart_desktop_entry(&exe);
        if fs::read_to_string(&path).ok().as_deref() == Some(content.as_str()) {
            return Ok(());
        }
        fs::write(&path, content).map_err(|e| format!("写入开机自启配置失败：{e}"))
    }

    fn migrate_autostart_if_needed(&self) -> Result<bool, String> {
        let Some(path) = autostart_desktop_path() else {
            return Ok(false);
        };
        if !path.exists() {
            return Ok(false);
        }
        let Ok(existing) = fs::read_to_string(&path) else {
            return Ok(false);
        };
        let Some(updated) = migrate_autostart_desktop_entry(&existing) else {
            return Ok(false);
        };
        fs::write(&path, updated).map_err(|e| format!("迁移开机自启配置失败：{e}"))?;
        Ok(true)
    }

    fn permissions_status(&self) -> PermissionsSnapshot {
        let uinput_ok = UinputInjector::is_available() || (!is_wayland_session() && which("xdotool").is_some());
        let udev_installed = std::path::Path::new("/etc/udev/rules.d/70-10remotehub.rules").exists();
        PermissionsSnapshot {
            accessibility_granted: uinput_ok,
            input_monitoring_granted: udev_installed || uinput_ok,
            virtual_mic_installed: self.audio.is_virtual_mic_ready(),
            driver_service_installed: udev_installed,
            platform: "linux".into(),
        }
    }

    fn open_permission_settings(&self, _kind: &str) -> Result<(), String> {
        Ok(())
    }

    fn list_detected_devices(&self) -> Vec<DetectedDevice> {
        let mut by_key: BTreeMap<(String, u16, u16), DetectedDevice> = BTreeMap::new();
        for dev in enumerate_linux_hid_devices() {
            by_key.insert((dev.transport.clone(), dev.vendor, dev.product), dev);
        }
        for dev in scan_usb_devices_readonly() {
            by_key
                .entry((dev.transport.clone(), dev.vendor, dev.product))
                .or_insert(dev);
        }
        by_key.into_values().collect()
    }

    fn sync_suppressed_keys(
        &self,
        _vendor: u16,
        _product: u16,
        _triggers: &[String],
    ) -> Result<(), String> {
        // On Linux, original-key suppression is enforced directly via `EVIOCGRAB` in `LinuxEvdevReader`
        // (and kernel HID interface detachment in `Usb0416Collector`).
        Ok(())
    }

    fn trigger_exclusive_takeover(&self, _enable: bool) -> Result<String, String> {
        Ok("Linux 通过 udev 权限规则与 EVIOCGRAB 自动接管设备，无需额外驱动切换。".into())
    }
}
