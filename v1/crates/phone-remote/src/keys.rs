//! 按键名归一化与跨平台语义映射。
//!
//! 手机端发来的键名沿用 Python 版被控端的约定（见 `docs/protocol.md` §6.2 键名表与 `key-picker.vue`）：
//! 修饰键 `ctrl/shift/alt/win`（`win` 在 macOS 上就是 ⌘），字母、数字、F1–F24、方向键、符号键等。
//! 这里统一成规范名（canonical token），各平台的键码表只认规范名。

/// 规范修饰键名。`cmd` 在 macOS 是 ⌘ Command，在 Windows 是 ⊞ Win 键。
pub const MODIFIERS: [&str; 4] = ["ctrl", "shift", "alt", "cmd"];

pub fn is_modifier(token: &str) -> bool {
    MODIFIERS.contains(&token)
}

fn is_named_key(token: &str) -> bool {
    matches!(
        token,
        "enter"
            | "esc"
            | "space"
            | "tab"
            | "backspace"
            | "delete"
            | "insert"
            | "home"
            | "end"
            | "pageup"
            | "pagedown"
            | "up"
            | "down"
            | "left"
            | "right"
            | "print_screen"
            | "-"
            | "="
            | "["
            | "]"
            | "\\"
            | ";"
            | "'"
            | ","
            | "."
            | "/"
            | "`"
    )
}

fn is_function_key(token: &str) -> bool {
    token
        .strip_prefix('f')
        .and_then(|n| n.parse::<u8>().ok())
        .is_some_and(|n| (1..=24).contains(&n))
}

/// 把手机端的任意键名归一化为规范名；不认识的返回 `None`（调用方记日志后忽略）。
pub fn normalize_key(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    // 单字符符号键大小写无关，但 `\` 之类不能被 trim 掉，这里只去空白。
    let lower = trimmed.to_ascii_lowercase();
    if lower.is_empty() {
        // 单独一个空格字符也是合法的「空格键」写法。
        return (raw == " ").then(|| "space".to_string());
    }
    let mapped = match lower.as_str() {
        "command" | "cmd" | "meta" | "super" | "win" | "windows" => "cmd",
        "control" | "ctrl" => "ctrl",
        "option" | "opt" | "alt" => "alt",
        "shift" => "shift",
        "return" | "enter" => "enter",
        "escape" | "esc" => "esc",
        "space" | "spacebar" => "space",
        "backspace" | "back" => "backspace",
        "delete" | "del" => "delete",
        "insert" | "ins" => "insert",
        "pageup" | "pgup" | "page_up" => "pageup",
        "pagedown" | "pgdn" | "page_down" => "pagedown",
        "arrowup" => "up",
        "arrowdown" => "down",
        "arrowleft" => "left",
        "arrowright" => "right",
        "printscreen" | "print_screen" | "prtsc" => "print_screen",
        "minus" => "-",
        "equal" | "equals" => "=",
        "bracketleft" => "[",
        "bracketright" => "]",
        "backslash" => "\\",
        "semicolon" => ";",
        "quote" => "'",
        "comma" => ",",
        "period" => ".",
        "slash" => "/",
        "backquote" | "grave" => "`",
        other => other,
    };
    let single_alnum = mapped.len() == 1 && mapped.as_bytes()[0].is_ascii_alphanumeric();
    if single_alnum || is_modifier(mapped) || is_named_key(mapped) || is_function_key(mapped) {
        Some(mapped.to_string())
    } else {
        None
    }
}

/// 系统媒体键。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MediaKey {
    VolumeUp,
    VolumeDown,
    Mute,
    PlayPause,
    NextTrack,
    PrevTrack,
}

pub fn media_key(raw: &str) -> Option<MediaKey> {
    match raw.trim().to_ascii_lowercase().as_str() {
        "volumeup" | "volume_up" => Some(MediaKey::VolumeUp),
        "volumedown" | "volume_down" => Some(MediaKey::VolumeDown),
        "volumemute" | "volume_mute" | "mute" => Some(MediaKey::Mute),
        "playpause" | "play_pause" => Some(MediaKey::PlayPause),
        "nexttrack" | "next_track" => Some(MediaKey::NextTrack),
        "prevtrack" | "previous_track" => Some(MediaKey::PrevTrack),
        _ => None,
    }
}

/// PPT 放映键（`media.action`）。放映中 B=黑屏、W=白屏，PowerPoint / WPS / Keynote 通用。
pub fn ppt_key(action: &str) -> Option<&'static str> {
    match action {
        "ppt_next" => Some("pagedown"),
        "ppt_prev" => Some("pageup"),
        "ppt_start" => Some("f5"),
        "ppt_end" => Some("esc"),
        "ppt_black" => Some("b"),
        "ppt_white" => Some("w"),
        _ => None,
    }
}

/// Mac 上「开始放映」按前台程序挑键：Keynote ⌥⌘P（播放幻灯片），PowerPoint ⌘⇧↩（从头开始）。
pub fn mac_slideshow_start(bundle_id: &str) -> Option<&'static [&'static str]> {
    match bundle_id {
        "com.apple.iWork.Keynote" => Some(&["alt", "cmd", "p"]),
        "com.microsoft.Powerpoint" => Some(&["cmd", "shift", "enter"]),
        _ => None,
    }
}

/// 语义动作翻译结果。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SemanticAction {
    Combo(Vec<&'static str>),
    LockScreen,
}

/// `action.data.name` → 当前系统的实际键位，表见 `docs/protocol.md` §6.3。
pub fn semantic_action(name: &str, is_macos: bool) -> Option<SemanticAction> {
    use SemanticAction::Combo;
    let primary = if is_macos { "cmd" } else { "ctrl" };
    let combo = match name {
        "stop" => vec!["ctrl", "c"],
        "send" => vec!["enter"],
        "newline" => vec!["shift", "enter"],
        "copy" => vec![primary, "c"],
        "paste" => vec![primary, "v"],
        "cut" => vec![primary, "x"],
        "selectAll" => vec![primary, "a"],
        "undo" => vec![primary, "z"],
        "redo" if is_macos => vec!["cmd", "shift", "z"],
        "redo" => vec!["ctrl", "y"],
        "delete" => vec!["backspace"],
        "up" => vec!["up"],
        "down" => vec!["down"],
        "pageUp" => vec!["pageup"],
        "pageDown" => vec!["pagedown"],
        "tab" => vec!["tab"],
        "escape" => vec!["esc"],
        "space" => vec!["space"],
        "find" => vec![primary, "f"],
        "clearScreen" if is_macos => vec!["cmd", "k"],
        "clearScreen" => vec!["ctrl", "l"],
        "switchApp" if is_macos => vec!["cmd", "tab"],
        "switchApp" => vec!["alt", "tab"],
        "screenshot" if is_macos => vec!["cmd", "shift", "4"],
        "screenshot" => vec!["cmd", "shift", "s"],
        "lock" => return Some(SemanticAction::LockScreen),
        _ => return None,
    };
    Some(Combo(combo))
}

/// 「常用动作」（与 10RemoteHub `COMMON_ACTIONS` 同名同义）在当前系统上的做法。
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CommonAction {
    Combo(Vec<&'static str>),
    Media(MediaKey),
    /// 滚动若干「格」（正数向上）。
    Scroll(i32),
    /// macOS 系统快捷键（按用户在「系统设置 → 键盘快捷键」里的实际设定发送）；读不到时用后备组合键。
    Symbolic(&'static str, Option<Vec<&'static str>>),
    /// 打开系统地址（如系统设置）。
    Open(&'static str),
    LockScreen,
}

/// 全部常用动作名（顺序即手机端动作库里的顺序）。各系统支持哪些由 [`common_action`] 决定。
pub const COMMON_ACTION_NAMES: [&str; 58] = [
    "copy", "paste", "cut", "undo", "select_all", "find", "save", "switch_app", "app_switcher", "overview",
    "screenshot", "next_tab", "previous_app", "previous_tab", "next_window", "previous_window", "dock",
    "system_search", "system_settings", "show_desktop", "scroll_up", "scroll_down", "page_up", "page_down",
    "volume_up", "volume_down", "mute", "play_pause", "previous_track", "next_track", "lock_screen",
    "fullscreen", "hide_current_app", "app_overview", "space_left", "space_right", "menu_bar", "status_menu",
    "toggle_dock", "previous_input", "next_input", "finder_search", "focus_next_window", "focus_toolbar",
    "focus_floating", "screenshot_region", "screenshot_full", "screenshot_region_clipboard",
    "screenshot_full_clipboard", "file_explorer", "clipboard_history", "win_input_switch", "win_desktop_left",
    "win_desktop_right", "snap_left", "snap_right", "maximize_window", "task_manager",
];

/// 名称 → 当前系统的做法；该系统没有这个动作时返回 None（手机端就不显示它）。
/// 键位与 10RemoteHub 实机验证过的映射一致（`hal-macos::run_common` / `hal-windows::run_common`）。
pub fn common_action(name: &str, is_macos: bool) -> Option<CommonAction> {
    use CommonAction::*;
    let media = match name {
        "volume_up" => Some(MediaKey::VolumeUp),
        "volume_down" => Some(MediaKey::VolumeDown),
        "mute" => Some(MediaKey::Mute),
        "play_pause" => Some(MediaKey::PlayPause),
        "previous_track" => Some(MediaKey::PrevTrack),
        "next_track" => Some(MediaKey::NextTrack),
        _ => None,
    };
    if let Some(m) = media {
        return Some(Media(m));
    }
    match name {
        "scroll_up" => return Some(Scroll(3)),
        "scroll_down" => return Some(Scroll(-3)),
        "page_up" => return Some(Combo(vec!["pageup"])),
        "page_down" => return Some(Combo(vec!["pagedown"])),
        "next_tab" => return Some(Combo(vec!["ctrl", "tab"])),
        "previous_tab" => return Some(Combo(vec!["ctrl", "shift", "tab"])),
        "lock_screen" => return Some(LockScreen),
        _ => {}
    }
    if is_macos {
        let c = |v: &[&'static str]| Some(Combo(v.to_vec()));
        let sym = |id: &'static str, fallback: Option<&[&'static str]>| Some(Symbolic(id, fallback.map(|f| f.to_vec())));
        return match name {
            "copy" => c(&["cmd", "c"]),
            "paste" => c(&["cmd", "v"]),
            "cut" => c(&["cmd", "x"]),
            "undo" => c(&["cmd", "z"]),
            "select_all" => c(&["cmd", "a"]),
            "find" => c(&["cmd", "f"]),
            "save" => c(&["cmd", "s"]),
            "switch_app" | "app_switcher" => c(&["cmd", "tab"]),
            "previous_app" => c(&["cmd", "shift", "tab"]),
            "next_window" => sym("next_window", Some(&["cmd", "`"])),
            "previous_window" => sym("previous_window", Some(&["cmd", "shift", "`"])),
            "overview" => sym("overview", Some(&["ctrl", "up"])),
            "app_overview" => sym("app_overview", Some(&["ctrl", "down"])),
            "show_desktop" => sym("show_desktop", Some(&["cmd", "f3"])),
            "dock" => sym("dock", Some(&["ctrl", "f3"])),
            "system_search" => sym("system_search", Some(&["cmd", "space"])),
            "finder_search" => sym("finder_search", Some(&["cmd", "alt", "space"])),
            "screenshot" => sym("screenshot", Some(&["cmd", "shift", "5"])),
            "screenshot_full" => sym("screenshot_full", Some(&["cmd", "shift", "3"])),
            "screenshot_region" => sym("screenshot_region", Some(&["cmd", "shift", "4"])),
            "screenshot_full_clipboard" => sym("screenshot_full_clipboard", Some(&["ctrl", "cmd", "shift", "3"])),
            "screenshot_region_clipboard" => sym("screenshot_region_clipboard", Some(&["ctrl", "cmd", "shift", "4"])),
            "space_left" => sym("space_left", Some(&["ctrl", "left"])),
            "space_right" => sym("space_right", Some(&["ctrl", "right"])),
            "menu_bar" => sym("menu_bar", Some(&["ctrl", "f2"])),
            "status_menu" => sym("status_menu", Some(&["ctrl", "f8"])),
            "toggle_dock" => sym("toggle_dock", Some(&["cmd", "alt", "d"])),
            "previous_input" => sym("previous_input", Some(&["ctrl", "space"])),
            "next_input" => sym("next_input", Some(&["ctrl", "alt", "space"])),
            "focus_next_window" => sym("focus_next_window", Some(&["ctrl", "f4"])),
            "focus_toolbar" => sym("focus_toolbar", Some(&["ctrl", "f5"])),
            "focus_floating" => sym("focus_floating", Some(&["ctrl", "f6"])),
            "system_settings" => Some(Open("x-apple.systempreferences:")),
            "fullscreen" => c(&["ctrl", "cmd", "f"]),
            "hide_current_app" => c(&["cmd", "h"]),
            _ => None,
        };
    }
    let c = |v: &[&'static str]| Some(Combo(v.to_vec()));
    match name {
        "copy" => c(&["ctrl", "c"]),
        "paste" => c(&["ctrl", "v"]),
        "cut" => c(&["ctrl", "x"]),
        "undo" => c(&["ctrl", "z"]),
        "select_all" => c(&["ctrl", "a"]),
        "find" => c(&["ctrl", "f"]),
        "save" => c(&["ctrl", "s"]),
        "switch_app" | "app_switcher" => c(&["alt", "tab"]),
        "previous_app" => c(&["alt", "shift", "tab"]),
        "dock" => c(&["cmd", "t"]),
        "system_search" => c(&["cmd", "s"]),
        "show_desktop" => c(&["cmd", "d"]),
        "screenshot" => c(&["cmd", "shift", "s"]),
        "fullscreen" => c(&["f11"]),
        "hide_current_app" => c(&["cmd", "down"]),
        "overview" => c(&["cmd", "tab"]),
        "file_explorer" => c(&["cmd", "e"]),
        "clipboard_history" => c(&["cmd", "v"]),
        "win_input_switch" => c(&["cmd", "space"]),
        "win_desktop_left" => c(&["ctrl", "cmd", "left"]),
        "win_desktop_right" => c(&["ctrl", "cmd", "right"]),
        "snap_left" => c(&["cmd", "left"]),
        "snap_right" => c(&["cmd", "right"]),
        "maximize_window" => c(&["cmd", "up"]),
        "task_manager" => c(&["ctrl", "shift", "esc"]),
        "system_settings" => Some(Open("ms-settings:")),
        _ => None,
    }
}

/// 当前系统支持的常用动作名（写进 hello，手机端据此只显示能用的）。
pub fn common_action_names(is_macos: bool) -> Vec<&'static str> {
    COMMON_ACTION_NAMES
        .iter()
        .copied()
        .filter(|n| common_action(n, is_macos).is_some())
        .collect()
}

/// 按具体操作系统（`"macos"` / `"windows"` / `"linux"`）返回实际可用的常用动作名。
pub fn common_action_names_for_os(os: &str) -> Vec<&'static str> {
    match os {
        "macos" => common_action_names(true),
        "linux" => COMMON_ACTION_NAMES
            .iter()
            .copied()
            .filter(|n| {
                matches!(
                    *n,
                    "copy"
                        | "paste"
                        | "cut"
                        | "undo"
                        | "select_all"
                        | "find"
                        | "save"
                        | "switch_app"
                        | "previous_app"
                        | "next_tab"
                        | "previous_tab"
                        | "next_window"
                        | "previous_window"
                        | "overview"
                        | "system_search"
                        | "show_desktop"
                        | "screenshot"
                        | "scroll_up"
                        | "scroll_down"
                        | "page_up"
                        | "page_down"
                        | "volume_up"
                        | "volume_down"
                        | "mute"
                        | "play_pause"
                        | "previous_track"
                        | "next_track"
                        | "lock_screen"
                        | "fullscreen"
                        | "hide_current_app"
                        | "space_left"
                        | "space_right"
                        | "win_desktop_left"
                        | "win_desktop_right"
                        | "snap_left"
                        | "snap_right"
                        | "maximize_window"
                )
            })
            .collect(),
        _ => common_action_names(false),
    }
}

/// 窗口动作。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WindowOp {
    Close,
    Minimize,
    QuitApp,
}

impl WindowOp {
    pub fn parse(raw: &str) -> Option<Self> {
        match raw {
            "close" => Some(Self::Close),
            "minimize" => Some(Self::Minimize),
            "quit" => Some(Self::QuitApp),
            _ => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_client_key_names() {
        assert_eq!(normalize_key("win").as_deref(), Some("cmd"));
        assert_eq!(normalize_key("Command").as_deref(), Some("cmd"));
        assert_eq!(normalize_key("option").as_deref(), Some("alt"));
        assert_eq!(normalize_key("A").as_deref(), Some("a"));
        assert_eq!(normalize_key("7").as_deref(), Some("7"));
        assert_eq!(normalize_key("F12").as_deref(), Some("f12"));
        assert_eq!(normalize_key("f24").as_deref(), Some("f24"));
        assert_eq!(normalize_key("\\").as_deref(), Some("\\"));
        assert_eq!(normalize_key("pgdn").as_deref(), Some("pagedown"));
        assert_eq!(normalize_key(" ").as_deref(), Some("space"));
    }

    #[test]
    fn rejects_unknown_key_names() {
        assert_eq!(normalize_key(""), None);
        assert_eq!(normalize_key("f25"), None);
        assert_eq!(normalize_key("hyper"), None);
        assert_eq!(normalize_key("ab"), None);
    }

    #[test]
    fn semantic_actions_follow_protocol_table() {
        assert_eq!(semantic_action("copy", true), Some(SemanticAction::Combo(vec!["cmd", "c"])));
        assert_eq!(semantic_action("copy", false), Some(SemanticAction::Combo(vec!["ctrl", "c"])));
        assert_eq!(semantic_action("redo", false), Some(SemanticAction::Combo(vec!["ctrl", "y"])));
        assert_eq!(semantic_action("switchApp", false), Some(SemanticAction::Combo(vec!["alt", "tab"])));
        assert_eq!(semantic_action("screenshot", false), Some(SemanticAction::Combo(vec!["cmd", "shift", "s"])));
        assert_eq!(semantic_action("lock", true), Some(SemanticAction::LockScreen));
        assert_eq!(semantic_action("nope", true), None);
    }

    #[test]
    fn media_and_ppt_names() {
        assert_eq!(media_key("volumeup"), Some(MediaKey::VolumeUp));
        assert_eq!(media_key("playpause"), Some(MediaKey::PlayPause));
        assert_eq!(media_key("enter"), None);
        assert_eq!(ppt_key("ppt_black"), Some("b"));
        assert_eq!(ppt_key("laser_on"), None);
    }

    #[test]
    fn common_actions_cover_every_name_on_at_least_one_system() {
        for n in COMMON_ACTION_NAMES {
            assert!(
                common_action(n, true).is_some() || common_action(n, false).is_some(),
                "{n} 两个系统都没有实现"
            );
            for is_mac in [true, false] {
                if let Some(CommonAction::Combo(keys)) = common_action(n, is_mac) {
                    for k in keys {
                        assert!(normalize_key(k).is_some(), "{n} 用了不认识的键名 {k}");
                    }
                }
                if let Some(CommonAction::Symbolic(_, Some(keys))) = common_action(n, is_mac) {
                    for k in keys {
                        assert!(normalize_key(k).is_some(), "{n} 后备组合键用了不认识的键名 {k}");
                    }
                }
            }
        }
    }

    #[test]
    fn each_system_lists_only_what_it_can_do() {
        let mac = common_action_names(true);
        let win = common_action_names(false);
        assert!(mac.contains(&"space_left") && !win.contains(&"space_left"));
        assert!(win.contains(&"task_manager") && !mac.contains(&"task_manager"));
        assert!(mac.contains(&"copy") && win.contains(&"copy"));
        assert_eq!(common_action("copy", true), Some(CommonAction::Combo(vec!["cmd", "c"])));
        assert_eq!(common_action("copy", false), Some(CommonAction::Combo(vec!["ctrl", "c"])));
        assert_eq!(WindowOp::parse("quit"), Some(WindowOp::QuitApp));
        assert_eq!(WindowOp::parse("explode"), None);
    }

    #[test]
    fn windows_common_actions_are_all_runnable() {
        let src = include_str!("../../hal-windows/src/win_backend.rs");
        let start = src.find("fn run_common(").unwrap();
        let end = start + src[start..].find("fn toggle_app(").unwrap();
        let body = &src[start..end];
        for name in common_action_names(false) {
            if name == "app_switcher" {
                continue;
            }
            assert!(
                body.contains(&format!("\"{name}\"")),
                "Windows run_common 未实现手机常见操作：{name}"
            );
        }
        assert!(!common_action_names(false).contains(&"screenshot_region"));
        assert!(common_action_names(true).contains(&"screenshot_region"));
    }
}
