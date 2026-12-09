//! 将手机局域网核心直接桥接到 10RemoteHub 的 [`PlatformBackend`] 与 [`RuntimeEngine`]。
//!
//! - `act` 动作（按键组合、常用操作、打开/收起 App、打开文件、窗口操作、快捷指令、鼠标点击）
//!   100% 走 `10RemoteHub` 自己的 `PlatformBackend` 执行，零重复代码，天然支持 macOS / Windows / Linux；
//! - `toggle_app` 与 `file` 在进入 `run_action` 之前已由 [`crate::server`] 完成白名单 ID → 本机路径校验；
//! - 手机 App「按住说话」PCM 音频流直接走 `10RemoteHub` 虚拟麦克风与聊天框自动聚焦链路。

use crate::input::{MouseButton, Platform};
use crate::keys::{MediaKey, WindowOp};
use crate::voice::VoiceSink;
use remotehub_core::model::{MAX_SHORTCUT_NAME_LENGTH, MouseAction, validate_keys};
use remotehub_runtime::{PlatformBackend, RuntimeEngine, WindowOp as RhWindowOp};
use serde_json::Value;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

pub struct RemoteHubPhonePlatform {
    backend: Arc<dyn PlatformBackend>,
}

impl RemoteHubPhonePlatform {
    pub fn new(backend: Arc<dyn PlatformBackend>) -> Arc<Self> {
        Arc::new(Self { backend })
    }

    /// 供单元测试直接验证 `act` 分派到 `PlatformBackend`。
    pub fn dispatch_action(&self, raw: &Value) -> Result<(), String> {
        let kind = raw.get("kind").and_then(Value::as_str).unwrap_or("");
        let target = raw.get("target").and_then(Value::as_str).unwrap_or("");
        match kind {
            "shortcut" => {
                let keys: Vec<String> = raw
                    .get("keys")
                    .and_then(Value::as_array)
                    .map(|a| a.iter().filter_map(Value::as_str).map(str::to_string).collect())
                    .unwrap_or_default();
                validate_keys(&keys, false, Some(self.backend.platform_name()))
                    .map_err(|e| e.to_string())?;
                self.backend.tap_keys(&keys)
            }
            "common" if target == "app_switcher" => {
                Err("手机端不支持「显示所有应用并选择」".to_string())
            }
            "common" => self.backend.run_common(target),
            "toggle_app" => self.backend.toggle_app(target),
            "file" => self.backend.open_file(target, None),
            "minimize_window" => self.backend.window_op(RhWindowOp::Minimize),
            "close_window" => self.backend.window_op(RhWindowOp::Close),
            "quit_app" => self.backend.window_op(RhWindowOp::QuitApp),
            "mac_shortcut" => {
                let trimmed = target.trim();
                if trimmed.is_empty()
                    || trimmed.chars().count() > MAX_SHORTCUT_NAME_LENGTH
                    || trimmed.chars().any(|c| (c as u32) < 32)
                {
                    return Err("快捷指令名称无效".to_string());
                }
                self.backend.run_mac_shortcut(trimmed)
            }
            "mouse" => match target {
                "left_double" => self.backend.mouse_double_click(),
                "left" => {
                    self.backend.mouse_button(MouseAction::Left, true)?;
                    self.backend.mouse_button(MouseAction::Left, false)
                }
                "right" => {
                    self.backend.mouse_button(MouseAction::Right, true)?;
                    self.backend.mouse_button(MouseAction::Right, false)
                }
                "middle" => {
                    self.backend.mouse_button(MouseAction::Middle, true)?;
                    self.backend.mouse_button(MouseAction::Middle, false)
                }
                _ => Err("不认识的鼠标按键".to_string()),
            },
            other => Err(format!("手机端还不支持这种动作：{other}")),
        }
    }
}

#[cfg(not(any(target_os = "macos", target_os = "windows")))]
fn linux_clipboard_get() -> Result<String, String> {
    use std::process::Command;
    for (bin, args) in [
        ("wl-paste", &["--no-newline"][..]),
        ("xclip", &["-selection", "clipboard", "-o"][..]),
        ("xsel", &["--clipboard", "--output"][..]),
    ] {
        if let Ok(out) = Command::new(bin).args(args).output() {
            if out.status.success() {
                return Ok(String::from_utf8_lossy(&out.stdout).to_string());
            }
        }
    }
    Err("当前 Linux 桌面未安装剪贴板工具（wl-clipboard 或 xclip）".to_string())
}

#[cfg(not(any(target_os = "macos", target_os = "windows")))]
fn linux_clipboard_set(text: &str) -> Result<(), String> {
    use std::io::Write;
    use std::process::{Command, Stdio};
    for (bin, args) in [
        ("wl-copy", &[][..]),
        ("xclip", &["-selection", "clipboard"][..]),
        ("xsel", &["--clipboard", "--input"][..]),
    ] {
        if let Ok(mut child) = Command::new(bin)
            .args(args)
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
        {
            if let Some(mut stdin) = child.stdin.take() {
                let _ = stdin.write_all(text.as_bytes());
            }
            if child.wait().is_ok_and(|s| s.success()) {
                return Ok(());
            }
        }
    }
    Err("当前 Linux 桌面未安装剪贴板工具（wl-clipboard 或 xclip）".to_string())
}

impl Platform for RemoteHubPhonePlatform {
    fn os(&self) -> &'static str {
        self.backend.platform_name()
    }

    fn input_allowed(&self) -> bool {
        self.backend.permissions_status().accessibility_granted
    }

    fn supports_actions(&self) -> bool {
        true
    }

    fn run_action(&self, action: &Value) -> Result<(), String> {
        self.dispatch_action(action)
    }

    fn frontmost_app(&self) -> Option<String> {
        self.backend.foreground_app_id()
    }

    fn key_event(&self, key: &str, down: bool, held_mods: &[&str]) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::key_event(key, down, held_mods);
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::key_event(key, down, held_mods);
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            let _ = held_mods;
            self.backend.send_keys(&[key.to_string()], down)
        }
    }

    fn media_key(&self, key: MediaKey) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            if !self.input_allowed() {
                return Err("请先在「辅助功能」里允许 10RemoteHub".to_string());
            }
            return crate::mac_touchpad::media_key(key);
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::media_key(key);
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            let op = match key {
                MediaKey::VolumeUp => "volume_up",
                MediaKey::VolumeDown => "volume_down",
                MediaKey::Mute => "mute",
                MediaKey::PlayPause => "play_pause",
                MediaKey::NextTrack => "next_track",
                MediaKey::PrevTrack => "previous_track",
            };
            self.backend.send_media(op)
        }
    }

    fn mouse_move(&self, dx: i32, dy: i32, dragging: Option<MouseButton>) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::mouse_move(dx, dy, dragging);
        }
        #[cfg(not(target_os = "macos"))]
        {
            let _ = dragging;
            self.backend.move_mouse_delta(dx, dy)
        }
    }

    fn mouse_button(&self, button: MouseButton, down: bool, click_state: i64) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::mouse_button(button, down, click_state);
        }
        #[cfg(target_os = "windows")]
        {
            let _ = click_state;
            return crate::win_touchpad::mouse_button(button, down);
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            let _ = click_state;
            let mapped = match button {
                MouseButton::Left => MouseAction::Left,
                MouseButton::Right => MouseAction::Right,
                MouseButton::Middle => MouseAction::Middle,
            };
            self.backend.mouse_button(mapped, down)
        }
    }

    fn cursor_position(&self) -> Option<(f64, f64)> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::cursor_position();
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::cursor_position();
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            None
        }
    }

    fn scroll(&self, dx: i32, dy: i32) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::scroll(dx, dy);
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::scroll(dx, dy);
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            let _ = dx;
            if dy != 0 {
                let steps = dy.unsigned_abs().min(10);
                for _ in 0..steps {
                    self.backend.scroll(dy > 0)?;
                }
            }
            Ok(())
        }
    }

    fn clipboard_get(&self) -> Result<String, String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::clipboard_get();
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::clipboard_get();
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            linux_clipboard_get()
        }
    }

    fn type_text(&self, text: &str) -> Option<Result<(), String>> {
        // macOS：单独发 ⌘ 按下再发 V 的粘贴不被前台程序当成 ⌘V（12-09 实机：剪贴板写进了却粘不出来），
        // 改用 10RemoteHub 遥控器「输入文本」同一实现（单行逐字输入，多行走带 ⌘ 标记的粘贴）。
        #[cfg(target_os = "macos")]
        {
            return Some(self.backend.type_text(text, false));
        }
        #[cfg(not(target_os = "macos"))]
        {
            let _ = text;
            None
        }
    }

    fn clipboard_set(&self, text: &str) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::clipboard_set(text);
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::clipboard_set(text);
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            linux_clipboard_set(text)
        }
    }

    fn lock_screen(&self) -> Result<(), String> {
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::lock_screen();
        }
        #[cfg(not(target_os = "windows"))]
        {
            self.backend.run_common("lock_screen")
        }
    }

    fn open(&self, target: &str) -> Result<(), String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::open_target(target);
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::open_target(target);
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            self.backend.open_file(target, None)
        }
    }

    fn supports_app_icons(&self) -> bool {
        cfg!(any(target_os = "macos", target_os = "windows"))
    }

    fn app_icon_png(&self, path: &str, size: u32) -> Option<Vec<u8>> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::icon_png(path, size);
        }
        #[cfg(target_os = "windows")]
        {
            return crate::win_touchpad::icon_png(path, size);
        }
        #[cfg(not(any(target_os = "macos", target_os = "windows")))]
        {
            let _ = (path, size);
            None
        }
    }

    fn symbolic_hotkey(&self, name: &str) -> Result<bool, String> {
        #[cfg(target_os = "macos")]
        {
            return crate::mac_touchpad::symbolic_hotkey(name);
        }
        #[cfg(not(target_os = "macos"))]
        {
            let _ = name;
            Ok(false)
        }
    }

    fn supports_window_ops(&self) -> bool {
        true
    }

    fn window_op(&self, op: WindowOp) -> Result<(), String> {
        let mapped = match op {
            WindowOp::Minimize => RhWindowOp::Minimize,
            WindowOp::Close => RhWindowOp::Close,
            WindowOp::QuitApp => RhWindowOp::QuitApp,
        };
        self.backend.window_op(mapped)
    }

    fn supports_shortcuts(&self) -> bool {
        self.os() == "macos" && std::path::Path::new("/usr/bin/shortcuts").exists()
    }

    fn list_shortcuts(&self) -> Vec<String> {
        self.backend.list_mac_shortcuts()
    }

    fn run_shortcut(&self, name: &str) -> Result<(), String> {
        self.backend.run_mac_shortcut(name)
    }
}

/// 手机 App「按住说话」音频接收器：直接复用 10RemoteHub 的虚拟麦克风、默认输入临时切换与聊天输入框自动聚焦。
pub struct RemoteHubPhoneVoiceSink {
    backend: Arc<dyn PlatformBackend>,
    engine: Arc<Mutex<RuntimeEngine>>,
    active: AtomicBool,
}

impl RemoteHubPhoneVoiceSink {
    pub fn new(backend: Arc<dyn PlatformBackend>, engine: Arc<Mutex<RuntimeEngine>>) -> Arc<Self> {
        Arc::new(Self {
            backend,
            engine,
            active: AtomicBool::new(false),
        })
    }
}

impl VoiceSink for RemoteHubPhoneVoiceSink {
    fn is_ready(&self) -> bool {
        self.backend.permissions_status().virtual_mic_installed
    }

    fn start(&self) -> Result<(), String> {
        if !self.is_ready() {
            return Err("未安装虚拟麦克风".to_string());
        }
        let (gain_db, output_device, auto_focus, chat_apps) = {
            let eng = self.engine.lock().unwrap_or_else(|e| e.into_inner());
            if eng.voice_busy() {
                return Err("实体遥控器正在语音输入中".to_string());
            }
            let gain = eng
                .library
                .active_remote()
                .map(|r| r.voice.gain_db)
                .unwrap_or(6.0);
            let out_dev = eng
                .library
                .active_remote()
                .map(|r| r.voice.output_device.trim().to_string())
                .filter(|s| !s.is_empty());
            (
                gain,
                out_dev,
                eng.chat_focus.voice_auto_focus,
                eng.chat_focus.apps.clone(),
            )
        };
        if auto_focus {
            if let Some(fg) = self.backend.foreground_app_id() {
                let matched_entry = if let Some((_, exact)) = chat_apps
                    .iter()
                    .find(|(k, _)| k.eq_ignore_ascii_case(&fg))
                {
                    exact.enabled.then_some(exact)
                } else {
                    chat_apps
                        .iter()
                        .find(|(k, e)| {
                            e.enabled && remotehub_runtime::engine::exe_app_id_alias_matches(k, &fg)
                        })
                        .map(|(_, e)| e)
                };
                if let Some(entry) = matched_entry {
                    let spec = (entry.mode == "manual").then_some(entry.spec.as_ref()).flatten();
                    self.backend.chat_focus_for_voice(Some(&fg), spec);
                } else if remotehub_runtime::engine::is_known_chat_app(&fg) {
                    self.backend.chat_focus_for_voice(Some(&fg), None);
                }
            }
        }
        self.backend
            .audio_start_with_device(gain_db, true, output_device.as_deref())?;
        self.active.store(true, Ordering::SeqCst);
        Ok(())
    }

    fn push_pcm16k(&self, pcm: &[u8]) {
        if self.active.load(Ordering::SeqCst) {
            let _ = self.backend.audio_feed_pcm16k(pcm);
        }
    }

    fn end(&self) {
        if self.active.swap(false, Ordering::SeqCst) {
            self.backend.audio_stop();
        }
    }
}
