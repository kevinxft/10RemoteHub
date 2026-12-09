//! 输入执行层：跨平台的按键/鼠标状态机 + 各平台最薄的注入接口。
//!
//! 状态（按住的键、按住的鼠标键、连击计数、激光笔归属）全部放在这里，平台层只负责「发一个事件」。
//! 这样 Python 版踩过的坑可以在一个地方、用单元测试守住：
//! - macOS 组合键必须把修饰键标志写进每个事件（pyautogui 不写，⌘C 打出字母 c）；
//! - 修饰键必须在 finally 语义下抬起，否则用户整个键盘被 ⌘ 卡死；
//! - 双击要由被控端按「时间 + 位置」累计连击序号（客户端从不发 clicks:2）；
//! - 断连时松开该连接按住的鼠标键、键盘键并熄灭它点亮的激光笔。

use crate::keys::{self, CommonAction, MediaKey, SemanticAction, WindowOp};
use std::collections::HashMap;
use std::time::{Duration, Instant};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MouseButton {
    Left,
    Right,
    Middle,
}

impl MouseButton {
    pub fn parse(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "right" => Self::Right,
            "middle" => Self::Middle,
            _ => Self::Left,
        }
    }
}

/// 平台注入接口。实现方只发事件，不保存状态。
pub trait Platform: Send + Sync {
    /// `"macos"` | `"windows"` | `"linux"`
    fn os(&self) -> &'static str;
    /// 系统是否允许本程序发键鼠事件（macOS「辅助功能」）。不允许时事件会被系统悄悄丢掉，
    /// 服务端据此提醒手机。
    fn input_allowed(&self) -> bool {
        true
    }
    /// 能不能执行 10RemoteHub 的动作（决定是否声明 `act` 能力）。
    fn supports_actions(&self) -> bool {
        false
    }
    /// 执行一个 10RemoteHub 动作（`Action` 的 JSON：按键 / 组合键、常见操作、窗口、打开程序、快捷指令、鼠标点击）。
    /// 由 10RemoteHub 自己的后端完成（`squirrel-input` 的 `remotehub` 模块）。
    fn run_action(&self, _action: &serde_json::Value) -> Result<(), String> {
        Err("本系统不支持执行动作".to_string())
    }
    /// 前台程序的标识（macOS bundle id）；取不到返回 None。用来按程序挑快捷键（如 PPT 开始放映）。
    fn frontmost_app(&self) -> Option<String> {
        None
    }
    /// 发一个按键事件。`held_mods` 是**这个事件发出后**仍处于按下状态的修饰键（规范名），
    /// macOS 用它设置 `CGEventFlags`；Windows 由系统按真实修饰键事件自行跟踪，可忽略。
    fn key_event(&self, key: &str, down: bool, held_mods: &[&str]) -> Result<(), String>;
    fn media_key(&self, key: MediaKey) -> Result<(), String>;
    /// 相对移动光标。`dragging` 为按住中的鼠标键（macOS 需发 Dragged 事件）。
    fn mouse_move(&self, dx: i32, dy: i32, dragging: Option<MouseButton>) -> Result<(), String>;
    /// `click_state` 是连击序号（1=单击，2=双击…），macOS 写入事件；Windows 系统自行判定可忽略。
    fn mouse_button(&self, button: MouseButton, down: bool, click_state: i64) -> Result<(), String>;
    fn cursor_position(&self) -> Option<(f64, f64)>;
    /// 滚轮。`dy > 0` 上滚，`dx > 0` 右滚，单位与 Python 版一致（macOS 行、Windows 原始 wheel 单位）。
    fn scroll(&self, dx: i32, dy: i32) -> Result<(), String>;
    fn clipboard_get(&self) -> Result<String, String>;
    fn clipboard_set(&self, text: &str) -> Result<(), String>;
    /// 用宿主自己的打字实现输入整段文字；返回 None 表示没有，退回「写剪贴板 + 粘贴组合键」。
    fn type_text(&self, _text: &str) -> Option<Result<(), String>> {
        None
    }
    fn lock_screen(&self) -> Result<(), String>;
    /// 打开程序、文件或文件夹（已经过白名单解析的本机路径/名称）。
    fn open(&self, target: &str) -> Result<(), String>;
    /// 是否能取程序/文件的系统图标（决定是否声明 `app_icons` 能力）。
    fn supports_app_icons(&self) -> bool {
        false
    }
    /// 取 `path` 对应的系统图标，返回 `size`×`size` 左右的 PNG；取不到返回 None（手机端显示首字母）。
    fn app_icon_png(&self, _path: &str, _size: u32) -> Option<Vec<u8>> {
        None
    }
    /// macOS 系统快捷键（调度中心、切换桌面、截图等），按用户在系统设置里的实际键位发送。
    /// 返回 Ok(false) 表示本系统没有/读不到，调用方改用后备组合键。
    fn symbolic_hotkey(&self, _name: &str) -> Result<bool, String> {
        Ok(false)
    }
    /// 是否支持窗口动作（关闭窗口、最小化、退出应用）。
    fn supports_window_ops(&self) -> bool {
        false
    }
    fn window_op(&self, _op: WindowOp) -> Result<(), String> {
        Err("本系统不支持窗口操作".to_string())
    }
    /// 是否能运行 macOS「快捷指令」。
    fn supports_shortcuts(&self) -> bool {
        false
    }
    fn list_shortcuts(&self) -> Vec<String> {
        Vec::new()
    }
    fn run_shortcut(&self, _name: &str) -> Result<(), String> {
        Err("只有 Mac 能运行快捷指令".to_string())
    }
}

/// 修饰键按住超过这个时长且没有后续动作，视为卡键，下一次按键前自动全部松开。
pub const HELD_KEY_TIMEOUT: Duration = Duration::from_secs(15);
/// 刚按下修饰键后，给系统一点时间锁存修饰状态再敲主键（按住 ⌘ 连点 Tab 切应用时需要）。
pub const MODIFIER_LATCH: Duration = Duration::from_millis(65);
pub const DOUBLE_CLICK_INTERVAL: Duration = Duration::from_millis(500);
pub const DOUBLE_CLICK_SLOP: f64 = 5.0;
pub const MAX_CLICKS: i32 = 20;

#[derive(Default)]
struct ClickMemo {
    at: Option<Instant>,
    pos: Option<(f64, f64)>,
    button: Option<MouseButton>,
    state: i64,
}

/// 运行在**单一输入线程**上的执行器，保证 down → move → up 严格有序。
pub struct InputController<P: Platform + ?Sized> {
    platform: std::sync::Arc<P>,
    held_keys: HashMap<u64, Vec<String>>,
    held_buttons: HashMap<u64, Vec<MouseButton>>,
    last_held_activity: Option<Instant>,
    last_mod_down: Option<Instant>,
    click: ClickMemo,
}

impl<P: Platform + ?Sized> InputController<P> {
    pub fn new(platform: std::sync::Arc<P>) -> Self {
        Self {
            platform,
            held_keys: HashMap::new(),
            held_buttons: HashMap::new(),
            last_held_activity: None,
            last_mod_down: None,
            click: ClickMemo::default(),
        }
    }

    pub fn platform(&self) -> &P {
        &self.platform
    }

    fn is_macos(&self) -> bool {
        self.platform.os() == "macos"
    }

    /// 所有连接当前按住的修饰键（去重、按固定顺序）。
    fn held_mods(&self) -> Vec<&'static str> {
        keys::MODIFIERS
            .iter()
            .copied()
            .filter(|m| self.held_keys.values().any(|list| list.iter().any(|k| k == m)))
            .collect()
    }

    fn mods_with(&self, extra: &[String]) -> Vec<&'static str> {
        keys::MODIFIERS
            .iter()
            .copied()
            .filter(|m| {
                extra.iter().any(|k| k == m)
                    || self.held_keys.values().any(|list| list.iter().any(|k| k == m))
            })
            .collect()
    }

    fn wait_modifier_latch(&self) {
        if let Some(at) = self.last_mod_down {
            let elapsed = at.elapsed();
            if elapsed < MODIFIER_LATCH && !self.held_mods().is_empty() {
                std::thread::sleep(MODIFIER_LATCH - elapsed);
            }
        }
    }

    fn expire_stuck_keys(&mut self) {
        let stale = self
            .last_held_activity
            .is_some_and(|at| at.elapsed() > HELD_KEY_TIMEOUT);
        if stale && self.held_keys.values().any(|l| !l.is_empty()) {
            log::warn!("按住的键超过 {} 秒无后续动作，自动松开", HELD_KEY_TIMEOUT.as_secs());
            let conns: Vec<u64> = self.held_keys.keys().copied().collect();
            for conn in conns {
                self.release_keys_of(conn);
            }
        }
    }

    /// `keyboard` 消息：`action` 为 `press`（默认）| `down` | `up`。
    pub fn keyboard(&mut self, conn: u64, raw: &str, action: &str) -> Result<(), String> {
        if let Some(media) = keys::media_key(raw) {
            if action != "up" {
                self.platform.media_key(media)?;
            }
            return Ok(());
        }
        let Some(key) = keys::normalize_key(raw) else {
            log::warn!("不支持的按键: {raw}");
            return Ok(());
        };
        if action != "up" {
            self.expire_stuck_keys();
        }
        match action {
            "down" => {
                let list = self.held_keys.entry(conn).or_default();
                if list.contains(&key) {
                    // 手机端重复 down（长按自动重发）不应叠加，只刷新活动时间。
                    self.last_held_activity = Some(Instant::now());
                    return Ok(());
                }
                list.push(key.clone());
                self.last_held_activity = Some(Instant::now());
                if keys::is_modifier(&key) {
                    self.last_mod_down = Some(Instant::now());
                } else {
                    self.wait_modifier_latch();
                }
                let mods = self.held_mods();
                self.platform.key_event(&key, true, &mods)
            }
            "up" => {
                if let Some(list) = self.held_keys.get_mut(&conn) {
                    list.retain(|k| k != &key);
                }
                self.last_held_activity = Some(Instant::now());
                let mods = self.held_mods();
                self.platform.key_event(&key, false, &mods)
            }
            _ => {
                if keys::is_modifier(&key) {
                    return self.combo(&[key]);
                }
                if !self.held_mods().is_empty() {
                    self.last_held_activity = Some(Instant::now());
                    self.wait_modifier_latch();
                }
                let mods = self.held_mods();
                self.platform.key_event(&key, true, &mods)?;
                self.platform.key_event(&key, false, &mods)
            }
        }
    }

    /// 组合键：修饰键依次按下（标志累加）→ 主键按下抬起 → 修饰键逆序抬起。
    /// 中途任何失败都必须把已按下的修饰键抬起来，否则用户键盘会被修饰键卡住。
    pub fn combo(&mut self, raw_keys: &[String]) -> Result<(), String> {
        let mut normalized: Vec<String> = Vec::new();
        for raw in raw_keys.iter().take(8) {
            match keys::normalize_key(raw) {
                Some(k) if !normalized.contains(&k) => normalized.push(k),
                Some(_) => {}
                None => log::warn!("组合键含未知键名，已忽略: {raw}"),
            }
        }
        if raw_keys.len() > 8 {
            log::warn!("组合键超过 8 键被截断");
        }
        if normalized.is_empty() {
            return Ok(());
        }
        let already = self.held_mods();
        let mods: Vec<String> = normalized
            .iter()
            .filter(|k| keys::is_modifier(k) && !already.contains(&k.as_str()))
            .cloned()
            .collect();
        let plains: Vec<String> = normalized
            .iter()
            .filter(|k| !keys::is_modifier(k))
            .cloned()
            .collect();
        if !already.is_empty() && !plains.is_empty() {
            self.wait_modifier_latch();
        }

        let mut pressed: Vec<String> = Vec::new();
        let mut result = Ok(());
        for m in &mods {
            pressed.push(m.clone());
            let flags = self.mods_with(&pressed);
            if let Err(e) = self.platform.key_event(m, true, &flags) {
                pressed.pop();
                result = Err(e);
                break;
            }
        }
        if result.is_ok() {
            let flags = self.mods_with(&pressed);
            for p in &plains {
                if let Err(e) = self.platform.key_event(p, true, &flags) {
                    result = Err(e);
                    break;
                }
                if let Err(e) = self.platform.key_event(p, false, &flags) {
                    result = Err(e);
                    break;
                }
            }
        }
        while let Some(m) = pressed.pop() {
            let flags = self.mods_with(&pressed);
            if let Err(e) = self.platform.key_event(&m, false, &flags) {
                log::error!("释放修饰键失败: {m}: {e}");
                if result.is_ok() {
                    result = Err(e);
                }
            }
        }
        result
    }

    fn dragging_button(&self) -> Option<MouseButton> {
        let all: Vec<MouseButton> = self.held_buttons.values().flatten().copied().collect();
        if all.contains(&MouseButton::Left) {
            Some(MouseButton::Left)
        } else {
            all.first().copied()
        }
    }

    pub fn mouse_move(&mut self, dx: i32, dy: i32) -> Result<(), String> {
        if dx == 0 && dy == 0 {
            return Ok(());
        }
        let dragging = self.dragging_button();
        self.platform.mouse_move(dx, dy, dragging)
    }

    fn next_click_state(&mut self, button: MouseButton) -> i64 {
        let now = Instant::now();
        let pos = self.platform.cursor_position();
        let near = match (self.click.pos, pos) {
            (Some(a), Some(b)) => {
                (a.0 - b.0).abs() <= DOUBLE_CLICK_SLOP && (a.1 - b.1).abs() <= DOUBLE_CLICK_SLOP
            }
            _ => false,
        };
        let recent = self
            .click
            .at
            .is_some_and(|at| now.duration_since(at) <= DOUBLE_CLICK_INTERVAL);
        let state = if recent && near && self.click.button == Some(button) {
            (self.click.state + 1).min(3)
        } else {
            1
        };
        self.click = ClickMemo {
            at: Some(now),
            pos,
            button: Some(button),
            state,
        };
        state
    }

    pub fn mouse_click(&mut self, button: MouseButton, clicks: i32) -> Result<(), String> {
        let clicks = clicks.clamp(1, MAX_CLICKS);
        for _ in 0..clicks {
            let state = self.next_click_state(button);
            self.platform.mouse_button(button, true, state)?;
            self.platform.mouse_button(button, false, state)?;
        }
        Ok(())
    }

    pub fn mouse_down(&mut self, conn: u64, button: MouseButton) -> Result<(), String> {
        let list = self.held_buttons.entry(conn).or_default();
        if !list.contains(&button) {
            list.push(button);
        }
        let state = self.next_click_state(button);
        self.platform.mouse_button(button, true, state)
    }

    pub fn mouse_up(&mut self, conn: u64, button: MouseButton) -> Result<(), String> {
        if let Some(list) = self.held_buttons.get_mut(&conn) {
            list.retain(|b| *b != button);
        }
        let state = self.click.state.max(1);
        self.platform.mouse_button(button, false, state)
    }

    pub fn wheel(&mut self, dx: i32, dy: i32) -> Result<(), String> {
        if dx == 0 && dy == 0 {
            return Ok(());
        }
        self.platform.scroll(dx, dy)
    }

    /// 文本走剪贴板粘贴法（支持中文与多行）：Windows Ctrl+V，macOS ⌘V。
    pub fn text(&mut self, text: &str) -> Result<(), String> {
        if text.is_empty() {
            return Ok(());
        }
        if let Some(r) = self.platform.type_text(text) {
            return r;
        }
        self.platform.clipboard_set(text)?;
        let paste = if self.is_macos() { "cmd" } else { "ctrl" };
        self.combo(&[paste.to_string(), "v".to_string()])
    }

    /// `media` 消息：PPT 放映键。（红点激光笔 2026-12-07 去掉，旧手机发来的 laser_* 当作不认识的动作忽略。）
    pub fn media(&mut self, action: &str) -> Result<(), String> {
        // Mac 上没有通用的「开始放映」键：Keynote 是 ⌥⌘P，PowerPoint 是 ⌘⇧↩，其他程序才用 F5（1207 真机测试发现）
        if action == "ppt_start" && self.is_macos() {
            if let Some(combo) = self.platform.frontmost_app().as_deref().and_then(keys::mac_slideshow_start) {
                return self.combo(&combo.iter().map(|k| k.to_string()).collect::<Vec<_>>());
            }
        }
        if let Some(key) = keys::ppt_key(action) {
            return self.combo(&[key.to_string()]);
        }
        log::warn!("不支持的媒体动作: {action}");
        Ok(())
    }

    /// `common` 消息：10RemoteHub 同名的「常用动作」。
    pub fn common(&mut self, name: &str) -> Result<(), String> {
        let Some(act) = keys::common_action(name, self.is_macos()) else {
            log::warn!("本系统没有这个常用动作: {name}");
            return Err(format!("这台电脑不支持「{name}」"));
        };
        let owned = |list: Vec<&'static str>| list.into_iter().map(str::to_string).collect::<Vec<_>>();
        match act {
            CommonAction::Combo(list) => self.combo(&owned(list)),
            CommonAction::Media(m) => self.platform.media_key(m),
            CommonAction::Scroll(notches) => {
                // macOS 滚轮按「行」，Windows 按 wheel 单位（120 = 一格），与 Python 版一致。
                let dy = if self.is_macos() { notches } else { notches * 120 };
                self.platform.scroll(0, dy)
            }
            CommonAction::Symbolic(id, fallback) => {
                if self.platform.symbolic_hotkey(id)? {
                    return Ok(());
                }
                match fallback {
                    Some(list) => self.combo(&owned(list)),
                    None => Err(format!("系统里没有设置「{name}」的快捷键")),
                }
            }
            CommonAction::Open(target) => self.platform.open(target),
            CommonAction::LockScreen => self.semantic("lock"),
        }
    }

    pub fn window(&mut self, op: WindowOp) -> Result<(), String> {
        self.platform.window_op(op)
    }

    /// `action` 消息：OS 无关的意图名。
    pub fn semantic(&mut self, name: &str) -> Result<(), String> {
        match keys::semantic_action(name, self.is_macos()) {
            Some(SemanticAction::Combo(list)) => {
                let owned: Vec<String> = list.into_iter().map(str::to_string).collect();
                self.combo(&owned)
            }
            Some(SemanticAction::LockScreen) => {
                if self.is_macos() {
                    self.combo(&["ctrl".to_string(), "cmd".to_string(), "q".to_string()])
                } else {
                    self.platform.lock_screen()
                }
            }
            None => {
                log::warn!("不支持的语义动作: {name}");
                Ok(())
            }
        }
    }

    fn release_keys_of(&mut self, conn: u64) {
        let Some(mut list) = self.held_keys.remove(&conn) else {
            return;
        };
        while let Some(k) = list.pop() {
            let mods = self.mods_with(&list);
            if let Err(e) = self.platform.key_event(&k, false, &mods) {
                log::error!("断连松键失败: {k}: {e}");
            }
        }
    }

    /// 连接断开：松开它按住的鼠标键与键盘键。安全优先，逐项尽力而为。
    pub fn release_conn(&mut self, conn: u64) {
        if let Some(buttons) = self.held_buttons.remove(&conn) {
            for b in buttons {
                if let Err(e) = self.platform.mouse_button(b, false, 1) {
                    log::error!("断连松开鼠标键失败: {e}");
                }
            }
        }
        self.release_keys_of(conn);
    }

    pub fn release_all(&mut self) {
        let conns: Vec<u64> = self
            .held_buttons
            .keys()
            .chain(self.held_keys.keys())
            .copied()
            .collect();
        for conn in conns {
            self.release_conn(conn);
        }
    }
}

/// 测试与无界面环境用的录制平台。
#[derive(Default)]
pub struct RecordingPlatform {
    pub os_name: &'static str,
    pub calls: std::sync::Mutex<Vec<String>>,
    pub clipboard: std::sync::Mutex<String>,
    pub cursor: std::sync::Mutex<(f64, f64)>,
    pub fail_key: std::sync::Mutex<Option<String>>,
    /// 模拟前台程序（bundle id）。
    pub frontmost: std::sync::Mutex<Option<String>>,
    /// 模拟「电脑没给键鼠权限」。
    pub input_denied: std::sync::atomic::AtomicBool,
}

impl RecordingPlatform {
    pub fn new(os_name: &'static str) -> Self {
        Self {
            os_name,
            ..Self::default()
        }
    }

    pub fn take(&self) -> Vec<String> {
        std::mem::take(&mut *self.calls.lock().unwrap())
    }

    fn push(&self, s: String) {
        self.calls.lock().unwrap().push(s);
    }
}

impl Platform for RecordingPlatform {
    fn os(&self) -> &'static str {
        self.os_name
    }
    fn input_allowed(&self) -> bool {
        !self.input_denied.load(std::sync::atomic::Ordering::SeqCst)
    }
    fn frontmost_app(&self) -> Option<String> {
        self.frontmost.lock().unwrap().clone()
    }
    fn supports_actions(&self) -> bool {
        true
    }
    fn run_action(&self, action: &serde_json::Value) -> Result<(), String> {
        self.push(format!("act {action}"));
        Ok(())
    }
    fn key_event(&self, key: &str, down: bool, held_mods: &[&str]) -> Result<(), String> {
        if down && self.fail_key.lock().unwrap().as_deref() == Some(key) {
            return Err(format!("fail {key}"));
        }
        self.push(format!(
            "key {key} {} [{}]",
            if down { "down" } else { "up" },
            held_mods.join("+")
        ));
        Ok(())
    }
    fn media_key(&self, key: MediaKey) -> Result<(), String> {
        self.push(format!("media {key:?}"));
        Ok(())
    }
    fn mouse_move(&self, dx: i32, dy: i32, dragging: Option<MouseButton>) -> Result<(), String> {
        self.push(format!("move {dx} {dy} {dragging:?}"));
        Ok(())
    }
    fn mouse_button(&self, button: MouseButton, down: bool, click_state: i64) -> Result<(), String> {
        self.push(format!(
            "button {button:?} {} {click_state}",
            if down { "down" } else { "up" }
        ));
        Ok(())
    }
    fn cursor_position(&self) -> Option<(f64, f64)> {
        Some(*self.cursor.lock().unwrap())
    }
    fn scroll(&self, dx: i32, dy: i32) -> Result<(), String> {
        self.push(format!("scroll {dx} {dy}"));
        Ok(())
    }
    fn clipboard_get(&self) -> Result<String, String> {
        Ok(self.clipboard.lock().unwrap().clone())
    }
    fn clipboard_set(&self, text: &str) -> Result<(), String> {
        *self.clipboard.lock().unwrap() = text.to_string();
        self.push(format!("clipboard_set {text}"));
        Ok(())
    }
    fn lock_screen(&self) -> Result<(), String> {
        self.push("lock".to_string());
        Ok(())
    }
    fn open(&self, target: &str) -> Result<(), String> {
        self.push(format!("open {target}"));
        Ok(())
    }
    fn symbolic_hotkey(&self, name: &str) -> Result<bool, String> {
        // 测试约定：show_desktop 读得到系统设定，其余走后备组合键。
        if name == "show_desktop" {
            self.push(format!("symbolic {name}"));
            return Ok(true);
        }
        Ok(false)
    }
    fn supports_window_ops(&self) -> bool {
        true
    }
    fn window_op(&self, op: WindowOp) -> Result<(), String> {
        self.push(format!("window {op:?}"));
        Ok(())
    }
    fn supports_shortcuts(&self) -> bool {
        self.os_name == "macos"
    }
    fn list_shortcuts(&self) -> Vec<String> {
        vec!["整理桌面".to_string(), "开会模式".to_string()]
    }
    fn run_shortcut(&self, name: &str) -> Result<(), String> {
        if name == "不存在" {
            return Err("找不到这个快捷指令".to_string());
        }
        self.push(format!("shortcut {name}"));
        Ok(())
    }
    fn supports_app_icons(&self) -> bool {
        true
    }
    fn app_icon_png(&self, path: &str, size: u32) -> Option<Vec<u8>> {
        self.push(format!("icon {path} {size}"));
        // 测试约定：路径含 Calculator 时给一个假 PNG，其他路径当作取不到。
        path.contains("Calculator").then(|| b"\x89PNG-fake".to_vec())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    fn ctl(os: &'static str) -> (Arc<RecordingPlatform>, InputController<RecordingPlatform>) {
        let p = Arc::new(RecordingPlatform::new(os));
        (p.clone(), InputController::new(p))
    }

    fn s(v: &[&str]) -> Vec<String> {
        v.iter().map(|x| x.to_string()).collect()
    }

    #[test]
    fn combo_carries_modifier_flags_on_every_event() {
        let (p, mut c) = ctl("macos");
        c.combo(&s(&["win", "c"])).unwrap();
        assert_eq!(
            p.take(),
            vec![
                "key cmd down [cmd]",
                "key c down [cmd]",
                "key c up [cmd]",
                "key cmd up []",
            ]
        );
    }

    #[test]
    fn combo_releases_modifiers_when_main_key_fails() {
        let (p, mut c) = ctl("macos");
        *p.fail_key.lock().unwrap() = Some("v".to_string());
        assert!(c.combo(&s(&["ctrl", "shift", "v"])).is_err());
        assert_eq!(
            p.take(),
            vec![
                "key ctrl down [ctrl]",
                "key shift down [ctrl+shift]",
                "key shift up [ctrl]",
                "key ctrl up []",
            ]
        );
    }

    #[test]
    fn combo_ignores_unknown_and_duplicate_keys() {
        let (p, mut c) = ctl("windows");
        c.combo(&s(&["ctrl", "hyper", "ctrl", "s"])).unwrap();
        assert_eq!(
            p.take(),
            vec![
                "key ctrl down [ctrl]",
                "key s down [ctrl]",
                "key s up [ctrl]",
                "key ctrl up []",
            ]
        );
    }

    #[test]
    fn held_modifier_is_inherited_by_later_taps() {
        let (p, mut c) = ctl("macos");
        c.keyboard(1, "command", "down").unwrap();
        c.keyboard(1, "tab", "press").unwrap();
        c.keyboard(1, "tab", "press").unwrap();
        c.keyboard(1, "command", "up").unwrap();
        assert_eq!(
            p.take(),
            vec![
                "key cmd down [cmd]",
                "key tab down [cmd]",
                "key tab up [cmd]",
                "key tab down [cmd]",
                "key tab up [cmd]",
                "key cmd up []",
            ]
        );
    }

    #[test]
    fn repeated_down_is_not_stacked() {
        let (p, mut c) = ctl("windows");
        c.keyboard(1, "alt", "down").unwrap();
        c.keyboard(1, "alt", "down").unwrap();
        c.keyboard(1, "alt", "up").unwrap();
        assert_eq!(p.take(), vec!["key alt down [alt]", "key alt up []"]);
    }

    #[test]
    fn media_names_in_keyboard_go_to_media_keys() {
        let (p, mut c) = ctl("macos");
        c.keyboard(1, "volumeup", "press").unwrap();
        c.keyboard(1, "playpause", "up").unwrap();
        assert_eq!(p.take(), vec!["media VolumeUp"]);
    }

    #[test]
    fn disconnect_releases_keys_and_buttons() {
        let (p, mut c) = ctl("macos");
        c.keyboard(7, "shift", "down").unwrap();
        c.keyboard(7, "cmd", "down").unwrap();
        c.mouse_down(7, MouseButton::Left).unwrap();
        p.take();
        c.release_conn(7);
        assert_eq!(p.take(), vec!["button Left up 1", "key cmd up [shift]", "key shift up []"]);
        c.release_conn(7);
        assert!(p.take().is_empty());
    }

    #[test]
    fn disconnect_of_other_conn_keeps_held_keys() {
        let (p, mut c) = ctl("windows");
        c.keyboard(1, "shift", "down").unwrap();
        p.take();
        c.release_conn(2);
        assert!(p.take().is_empty());
    }

    #[test]
    fn drag_moves_report_held_button() {
        let (p, mut c) = ctl("macos");
        c.mouse_down(1, MouseButton::Left).unwrap();
        c.mouse_move(3, -2).unwrap();
        c.mouse_up(1, MouseButton::Left).unwrap();
        c.mouse_move(1, 1).unwrap();
        assert_eq!(
            p.take(),
            vec![
                "button Left down 1",
                "move 3 -2 Some(Left)",
                "button Left up 1",
                "move 1 1 None",
            ]
        );
    }

    #[test]
    fn two_quick_single_clicks_become_double_click() {
        let (p, mut c) = ctl("macos");
        c.mouse_click(MouseButton::Left, 1).unwrap();
        c.mouse_click(MouseButton::Left, 1).unwrap();
        assert_eq!(
            p.take(),
            vec![
                "button Left down 1",
                "button Left up 1",
                "button Left down 2",
                "button Left up 2",
            ]
        );
    }

    #[test]
    fn click_far_away_or_other_button_restarts_count() {
        let (p, mut c) = ctl("macos");
        c.mouse_click(MouseButton::Left, 1).unwrap();
        *p.cursor.lock().unwrap() = (100.0, 100.0);
        c.mouse_click(MouseButton::Left, 1).unwrap();
        c.mouse_click(MouseButton::Right, 1).unwrap();
        let calls = p.take();
        assert_eq!(calls[2], "button Left down 1");
        assert_eq!(calls[4], "button Right down 1");
    }

    #[test]
    fn clicks_are_clamped() {
        let (p, mut c) = ctl("windows");
        c.mouse_click(MouseButton::Left, 999).unwrap();
        assert_eq!(p.take().len(), (MAX_CLICKS * 2) as usize);
    }

    #[test]
    fn text_pastes_with_platform_shortcut() {
        let (p, mut c) = ctl("macos");
        c.text("你好").unwrap();
        assert_eq!(
            p.take(),
            vec![
                "clipboard_set 你好",
                "key cmd down [cmd]",
                "key v down [cmd]",
                "key v up [cmd]",
                "key cmd up []",
            ]
        );
        let (p, mut c) = ctl("windows");
        c.text("x").unwrap();
        assert_eq!(p.take()[1], "key ctrl down [ctrl]");
    }

    #[test]
    fn lock_uses_native_api_on_windows_and_shortcut_on_mac() {
        let (p, mut c) = ctl("windows");
        c.semantic("lock").unwrap();
        assert_eq!(p.take(), vec!["lock"]);
        let (p, mut c) = ctl("macos");
        c.semantic("lock").unwrap();
        assert_eq!(p.take()[2], "key q down [ctrl+cmd]");
    }

    #[test]
    fn common_actions_use_symbolic_hotkey_then_fallback() {
        let (p, mut c) = ctl("macos");
        c.common("show_desktop").unwrap();
        c.common("space_left").unwrap();
        c.common("scroll_down").unwrap();
        c.common("volume_up").unwrap();
        assert_eq!(
            p.take(),
            vec![
                "symbolic show_desktop",
                "key ctrl down [ctrl]",
                "key left down [ctrl]",
                "key left up [ctrl]",
                "key ctrl up []",
                "scroll 0 -3",
                "media VolumeUp",
            ]
        );
        let (p, mut c) = ctl("windows");
        c.common("scroll_up").unwrap();
        c.common("system_settings").unwrap();
        assert!(c.common("space_left").is_err(), "Windows 没有 macOS 的切桌面动作");
        assert_eq!(p.take(), vec!["scroll 0 360", "open ms-settings:"]);
    }

    #[test]
    fn ppt_media_actions_and_retired_laser_ignored() {
        let (p, mut c) = ctl("windows");
        c.media("ppt_next").unwrap();
        // 旧手机还可能发激光指令：不报错、什么也不做
        c.media("laser_on").unwrap();
        c.media("laser_move").unwrap();
        c.media("laser_off").unwrap();
        c.media("bogus").unwrap();
        assert_eq!(p.take(), vec!["key pagedown down []", "key pagedown up []"]);
    }

    #[test]
    fn mac_slideshow_start_follows_the_frontmost_app() {
        let (p, mut c) = ctl("macos");
        *p.frontmost.lock().unwrap() = Some("com.apple.iWork.Keynote".into());
        c.media("ppt_start").unwrap();
        assert_eq!(p.take(), vec!["key alt down [alt]", "key cmd down [alt+cmd]", "key p down [alt+cmd]", "key p up [alt+cmd]", "key cmd up [alt]", "key alt up []"]);
        *p.frontmost.lock().unwrap() = Some("com.microsoft.Powerpoint".into());
        c.media("ppt_start").unwrap();
        assert_eq!(p.take(), vec!["key cmd down [cmd]", "key shift down [shift+cmd]", "key enter down [shift+cmd]", "key enter up [shift+cmd]", "key shift up [cmd]", "key cmd up []"]);
        *p.frontmost.lock().unwrap() = None;
        c.media("ppt_start").unwrap();
        assert_eq!(p.take(), vec!["key f5 down []", "key f5 up []"], "认不出前台程序时还是 F5");
    }
}
