//! 电脑端持久化配置：配对码、端口、可打开项、已配对设备、手机布局备份与偏好设置。
//!
//! 存在每台电脑自己的用户数据目录（macOS `~/Library/Application Support/飞鼠遥控器/`，
//! Windows `%APPDATA%\飞鼠遥控器\`），不跟程序放在一起，避免签名后的程序包被写坏。

use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::fs;
use std::path::Path;

pub const DEFAULT_PORT: u16 = 8765;
pub const PORT_SCAN_END: u16 = 8785;
pub const MAX_APPS: usize = 64;
pub const MAX_PAIRED: usize = 16;
pub const CONFIG_FILE: &str = "phone-remote.json";
/// Python 版被控端留下的配对码与可打开项文件名（迁移用）。
pub const LEGACY_TOKEN_FILE: &str = ".feishu_token";
pub const LEGACY_APPS_FILE: &str = ".feishu_apps.json";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LaunchableApp {
    pub id: String,
    pub name: String,
    pub path: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PublicApp {
    pub id: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct PairedPhone {
    /// `weixin` | `ios` | `android` | `app` | `unknown`
    pub client_kind: String,
    pub label: String,
    pub last_seen_ms: u64,
}

fn default_modes_version() -> u32 {
    1
}
fn default_modes_app() -> String {
    "feishu-remote".to_string()
}
fn default_last_mode() -> String {
    "standard".to_string()
}

/// 手机端自定义布局备份，与 `client/src/config/backup.js` 的导出格式一致。
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PhoneModesBundle {
    #[serde(default = "default_modes_version")]
    pub v: u32,
    #[serde(default = "default_modes_app")]
    pub app: String,
    #[serde(default)]
    pub custom_modes: Vec<serde_json::Value>,
    #[serde(default)]
    pub mode_overlays: serde_json::Map<String, serde_json::Value>,
    #[serde(default = "default_last_mode")]
    pub last_mode: String,
    #[serde(default)]
    pub updated_at_ms: u64,
}

/// 读取手机端「导出面板」得到的文件（也就是网上分享的面板文件）。只取自定义面板；
/// 对预设面板的改动属于各人自己的手机，不随文件带进别人的手机。
pub fn parse_layout_file(raw: &str) -> Result<PhoneModesBundle, String> {
    let v: serde_json::Value = serde_json::from_str(raw.trim_start_matches('\u{feff}'))
        .map_err(|_| "这不是飞鼠遥控器的配置文件".to_string())?;
    if v.get("v").and_then(|x| x.as_u64()) != Some(1) {
        return Err("这不是飞鼠遥控器的配置文件，或者版本不对".to_string());
    }
    let customs: Vec<serde_json::Value> = v
        .get("custom_modes")
        .and_then(|x| x.as_array())
        .map(|list| {
            list.iter()
                .filter(|m| m.get("components").and_then(|c| c.as_array()).is_some_and(|c| !c.is_empty()))
                .cloned()
                .collect()
        })
        .unwrap_or_default();
    if customs.is_empty() {
        return Err("文件里没有可以导入的自定义配置".to_string());
    }
    Ok(PhoneModesBundle {
        custom_modes: customs,
        ..PhoneModesBundle::default()
    })
}

impl Default for PhoneModesBundle {
    fn default() -> Self {
        Self {
            v: 1,
            app: default_modes_app(),
            custom_modes: Vec::new(),
            mode_overlays: serde_json::Map::new(),
            last_mode: default_last_mode(),
            updated_at_ms: 0,
        }
    }
}

impl PhoneModesBundle {
    /// 手机刚装好或清过数据时上传的是空布局；这种情况不能覆盖电脑上的备份。
    pub fn is_empty(&self) -> bool {
        self.custom_modes.is_empty() && self.mode_overlays.is_empty()
    }

    /// 配置内容是否相同（不看上次用的是哪个配置、什么时候改的）。
    pub fn same_content(&self, other: &Self) -> bool {
        self.custom_modes == other.custom_modes && self.mode_overlays == other.mode_overlays
    }
}

fn default_true() -> bool {
    true
}
fn default_port() -> u16 {
    DEFAULT_PORT
}
fn default_language() -> String {
    "auto".to_string()
}
fn default_theme() -> String {
    "auto".to_string()
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct DesktopConfig {
    /// 是否已在 10RemoteHub「添加设备 → 微信扫码遥控」中启用手机局域网服务。
    #[serde(default)]
    pub enabled: bool,
    #[serde(default)]
    pub token: String,
    #[serde(default = "default_port")]
    pub preferred_port: u16,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preferred_ip: Option<String>,
    #[serde(default)]
    pub apps: Vec<LaunchableApp>,
    #[serde(default)]
    pub paired: Vec<PairedPhone>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub phone_modes: Option<PhoneModesBundle>,
    /// 从文件导入、还没送到手机上的面板（手机下次连上时加进去，送达后清空）。
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub pending_import: Option<PhoneModesBundle>,
    #[serde(default = "default_true")]
    pub voice_enabled: bool,
    /// `auto` | `zh` | `en`
    #[serde(default = "default_language")]
    pub language: String,
    /// 外观：`auto`（跟随系统）| `light` | `dark`
    #[serde(default = "default_theme")]
    pub theme: String,
    #[serde(default = "default_true")]
    pub auto_check_update: bool,
    /// 开机自启时是否只在菜单栏/托盘常驻、不弹主窗口。
    #[serde(default = "default_true")]
    pub start_hidden_on_login: bool,
    /// 首次启动引导是否已完成。
    #[serde(default)]
    pub onboarded: bool,
    /// 是否已从 Python 版导入过配对码和可打开项。
    #[serde(default)]
    pub legacy_imported: bool,
}

impl Default for DesktopConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            token: generate_token(),
            preferred_port: DEFAULT_PORT,
            preferred_ip: None,
            apps: Vec::new(),
            paired: Vec::new(),
            phone_modes: None,
            pending_import: None,
            voice_enabled: true,
            language: default_language(),
            theme: default_theme(),
            auto_check_update: true,
            start_hidden_on_login: true,
            onboarded: false,
            legacy_imported: false,
        }
    }
}

/// 64bit 随机配对码（16 位小写十六进制），与协议 §9 一致。
pub fn generate_token() -> String {
    let mut bytes = [0u8; 8];
    if getrandom::getrandom(&mut bytes).is_err() {
        // 系统随机源不可用极罕见；退回时间+地址熵，仍然每台机器不同。
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let addr = &bytes as *const _ as usize as u128;
        bytes = ((nanos ^ (addr << 17)) as u64).to_le_bytes();
    }
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn is_valid_token(token: &str) -> bool {
    (16..=64).contains(&token.len()) && token.bytes().all(|b| b.is_ascii_hexdigit())
}

/// 与 Python 版 `config._slug_id` 相同的规则，保证迁移前后同名项得到同一个 id。
pub fn slug_app_id(name: &str, taken: &BTreeSet<String>) -> String {
    let lower = name.to_lowercase();
    let mut base = String::new();
    let mut in_gap = false;
    for ch in lower.chars() {
        if ch.is_ascii_lowercase() || ch.is_ascii_digit() {
            base.push(ch);
            in_gap = false;
        } else if !in_gap {
            base.push('_');
            in_gap = true;
        }
    }
    let trimmed = base.trim_matches('_');
    let root = if trimmed.is_empty() { "app" } else { trimmed };
    let mut candidate = root.to_string();
    let mut idx = 1usize;
    while taken.contains(&candidate) {
        idx += 1;
        candidate = format!("{root}_{idx}");
    }
    candidate
}

pub fn atomic_write(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir)?;
    }
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, bytes)?;
    fs::rename(&tmp, path)
}

impl DesktopConfig {
    pub fn ensure_valid(&mut self) {
        if !is_valid_token(&self.token) {
            self.token = generate_token();
        }
        if self.preferred_port == 0 {
            self.preferred_port = DEFAULT_PORT;
        }
        self.apps
            .retain(|a| !a.id.trim().is_empty() && !a.path.trim().is_empty());
        let mut seen = BTreeSet::new();
        self.apps.retain(|a| seen.insert(a.id.clone()));
        self.apps.truncate(MAX_APPS);
        self.paired.truncate(MAX_PAIRED);
        if !matches!(self.language.as_str(), "auto" | "zh" | "en") {
            self.language = default_language();
        }
        if !matches!(self.theme.as_str(), "auto" | "light" | "dark") {
            self.theme = default_theme();
        }
    }

    pub fn load(path: &Path) -> Self {
        let mut cfg = match fs::read_to_string(path) {
            Ok(raw) => match serde_json::from_str::<Self>(&raw) {
                Ok(cfg) => cfg,
                Err(e) => {
                    log::error!("配置文件损坏，已备份并使用默认值: {e}");
                    let _ = fs::copy(path, path.with_extension("broken.json"));
                    Self::default()
                }
            },
            Err(_) => Self::default(),
        };
        cfg.ensure_valid();
        cfg
    }

    pub fn save(&mut self, path: &Path) -> Result<(), String> {
        self.ensure_valid();
        let json = serde_json::to_string_pretty(self).map_err(|e| format!("序列化配置失败：{e}"))?;
        atomic_write(path, json.as_bytes()).map_err(|e| format!("保存配置失败：{e}"))
    }

    /// 导入 Python 版留下的配对码与可打开项：已配对的手机不用重新扫码，按钮里引用的 id 也保持不变。
    /// 返回是否导入了任何东西。
    pub fn import_legacy(&mut self, legacy_dir: &Path) -> bool {
        let mut changed = false;
        if let Ok(raw) = fs::read_to_string(legacy_dir.join(LEGACY_TOKEN_FILE)) {
            let t = raw.trim();
            if is_valid_token(t) {
                self.token = t.to_string();
                changed = true;
            }
        }
        if let Ok(raw) = fs::read_to_string(legacy_dir.join(LEGACY_APPS_FILE)) {
            if let Ok(items) = serde_json::from_str::<Vec<serde_json::Value>>(&raw) {
                for it in items {
                    let id = it.get("id").and_then(|v| v.as_str()).unwrap_or("").trim();
                    let path = it.get("path").and_then(|v| v.as_str()).unwrap_or("").trim();
                    if id.is_empty() || path.is_empty() || self.apps.iter().any(|a| a.id == id) {
                        continue;
                    }
                    let name = it
                        .get("name")
                        .and_then(|v| v.as_str())
                        .filter(|n| !n.trim().is_empty())
                        .unwrap_or(id);
                    self.apps.push(LaunchableApp {
                        id: id.to_string(),
                        name: name.to_string(),
                        path: path.to_string(),
                    });
                    changed = true;
                }
            }
        }
        self.legacy_imported = true;
        self.ensure_valid();
        changed
    }

    pub fn public_apps(&self) -> Vec<PublicApp> {
        self.apps
            .iter()
            .map(|a| PublicApp {
                id: a.id.clone(),
                name: if a.name.trim().is_empty() { a.id.clone() } else { a.name.clone() },
            })
            .collect()
    }

    pub fn resolve_app(&self, app_id: &str) -> Option<&LaunchableApp> {
        self.apps.iter().find(|a| a.id == app_id)
    }

    pub fn add_app(&mut self, name: &str, path: &str) -> Result<LaunchableApp, String> {
        let clean_path = path.trim();
        if clean_path.is_empty() || clean_path.contains('\0') {
            return Err("程序或文件路径无效".to_string());
        }
        if self.apps.len() >= MAX_APPS {
            return Err(format!("最多添加 {MAX_APPS} 个可打开项"));
        }
        if let Some(existing) = self.apps.iter().find(|a| a.path == clean_path) {
            return Ok(existing.clone());
        }
        let clean_name = if name.trim().is_empty() {
            Path::new(clean_path)
                .file_stem()
                .and_then(|s| s.to_str())
                .unwrap_or("未命名")
                .to_string()
        } else {
            name.trim().to_string()
        };
        let taken: BTreeSet<String> = self.apps.iter().map(|a| a.id.clone()).collect();
        let item = LaunchableApp {
            id: slug_app_id(&clean_name, &taken),
            name: clean_name,
            path: clean_path.to_string(),
        };
        self.apps.push(item.clone());
        Ok(item)
    }

    pub fn remove_app(&mut self, app_id: &str) -> bool {
        let before = self.apps.len();
        self.apps.retain(|a| a.id != app_id);
        before != self.apps.len()
    }

    pub fn rename_app(&mut self, app_id: &str, name: &str) -> bool {
        let clean = name.trim();
        if clean.is_empty() {
            return false;
        }
        match self.apps.iter_mut().find(|a| a.id == app_id) {
            Some(a) => {
                a.name = clean.to_string();
                true
            }
            None => false,
        }
    }

    pub fn move_app(&mut self, app_id: &str, delta: i32) -> bool {
        let Some(idx) = self.apps.iter().position(|a| a.id == app_id) else {
            return false;
        };
        let target = idx as i64 + i64::from(delta);
        if target < 0 || target >= self.apps.len() as i64 {
            return false;
        }
        self.apps.swap(idx, target as usize);
        true
    }

    pub fn record_paired(&mut self, client_kind: &str, now_ms: u64) {
        let kind = match client_kind.trim().to_ascii_lowercase().as_str() {
            "weixin" => "weixin",
            "ios" => "ios",
            "android" => "android",
            "app" => "app",
            _ => "unknown",
        };
        if let Some(existing) = self.paired.iter_mut().find(|p| p.client_kind == kind) {
            existing.last_seen_ms = now_ms;
            return;
        }
        let label = match kind {
            "weixin" => "微信小程序",
            "ios" => "iPhone / iPad",
            "android" => "Android",
            "app" => "手机 App",
            _ => "手机",
        };
        self.paired.insert(
            0,
            PairedPhone {
                client_kind: kind.to_string(),
                label: label.to_string(),
                last_seen_ms: now_ms,
            },
        );
        self.paired.truncate(MAX_PAIRED);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmpdir(tag: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("squirrel-cfg-{tag}-{}", generate_token()));
        fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn token_is_64bit_hex() {
        let t = generate_token();
        assert_eq!(t.len(), 16);
        assert!(is_valid_token(&t));
        assert_ne!(t, generate_token());
        assert!(!is_valid_token("abc123"));
    }

    #[test]
    fn slug_matches_python_rules() {
        let taken = BTreeSet::new();
        assert_eq!(slug_app_id("Visual Studio Code", &taken), "visual_studio_code");
        assert_eq!(slug_app_id("计算器", &taken), "app");
        assert_eq!(slug_app_id("  WPS--Office ", &taken), "wps_office");
        let taken: BTreeSet<String> = ["app".to_string(), "app_2".to_string()].into();
        assert_eq!(slug_app_id("微信", &taken), "app_3");
    }

    #[test]
    fn save_and_load_round_trip() {
        let dir = tmpdir("rt");
        let path = dir.join(CONFIG_FILE);
        let mut cfg = DesktopConfig::default();
        cfg.add_app("Safari", "/Applications/Safari.app").unwrap();
        cfg.language = "en".into();
        cfg.save(&path).unwrap();
        let loaded = DesktopConfig::load(&path);
        assert_eq!(loaded, cfg);
    }

    #[test]
    fn broken_file_falls_back_and_is_kept_for_inspection() {
        let dir = tmpdir("broken");
        let path = dir.join(CONFIG_FILE);
        fs::write(&path, "{not json").unwrap();
        let cfg = DesktopConfig::load(&path);
        assert!(is_valid_token(&cfg.token));
        assert!(path.with_extension("broken.json").exists());
    }

    #[test]
    fn imports_python_token_and_apps_keeping_ids() {
        let dir = tmpdir("legacy");
        fs::write(dir.join(LEGACY_TOKEN_FILE), "0123456789abcdef\n").unwrap();
        fs::write(
            dir.join(LEGACY_APPS_FILE),
            r#"[{"id":"app","name":"计算器","path":"/System/Applications/Calculator.app"},
               {"id":"bad"},{"id":"safari","path":"/Applications/Safari.app"}]"#,
        )
        .unwrap();
        let mut cfg = DesktopConfig::default();
        assert!(cfg.import_legacy(&dir));
        assert_eq!(cfg.token, "0123456789abcdef");
        assert_eq!(cfg.apps.len(), 2);
        assert_eq!(cfg.apps[0].id, "app");
        assert_eq!(cfg.apps[1].name, "safari");
        assert!(cfg.legacy_imported);
    }

    #[test]
    fn short_legacy_token_is_not_imported() {
        let dir = tmpdir("short");
        fs::write(dir.join(LEGACY_TOKEN_FILE), "a1b2c3").unwrap();
        let mut cfg = DesktopConfig::default();
        let before = cfg.token.clone();
        cfg.import_legacy(&dir);
        assert_eq!(cfg.token, before);
    }

    #[test]
    fn app_list_management() {
        let mut cfg = DesktopConfig::default();
        let a = cfg.add_app("", "/Applications/Notes.app").unwrap();
        assert_eq!(a.name, "Notes");
        let again = cfg.add_app("Other", "/Applications/Notes.app").unwrap();
        assert_eq!(again.id, a.id, "同一路径不重复添加");
        let b = cfg.add_app("Notes", "/tmp/notes.txt").unwrap();
        assert_ne!(a.id, b.id);
        assert!(cfg.rename_app(&b.id, "笔记"));
        assert!(!cfg.rename_app(&b.id, "  "));
        assert!(cfg.move_app(&b.id, -1));
        assert_eq!(cfg.apps[0].id, b.id);
        assert!(!cfg.move_app(&b.id, -1));
        assert_eq!(cfg.public_apps()[0].name, "笔记");
        assert!(cfg.remove_app(&a.id));
        assert!(cfg.resolve_app(&a.id).is_none());
        assert!(cfg.add_app("x", "  ").is_err());
    }

    #[test]
    fn theme_defaults_to_auto_and_rejects_unknown_values() {
        let old: DesktopConfig = serde_json::from_str(r#"{"token":"0123456789abcdef"}"#).unwrap();
        assert_eq!(old.theme, "auto", "旧配置文件没有 theme 字段时跟随系统");
        let mut cfg = DesktopConfig { theme: "purple".into(), ..Default::default() };
        cfg.ensure_valid();
        assert_eq!(cfg.theme, "auto");
    }

    #[test]
    fn layout_file_keeps_only_non_empty_custom_panels() {
        let raw = r#"{"v":1,"app":"feishu-remote","custom_modes":[
            {"key":"custom_1","name":"剪辑","components":[{"type":"touchpad"}]},
            {"key":"custom_2","name":"空的","components":[]}],
            "mode_overlays":{"standard":{"components":[{"type":"touchpad"}]}},"last_mode":"custom_1"}"#;
        let b = parse_layout_file(raw).unwrap();
        assert_eq!(b.custom_modes.len(), 1);
        assert_eq!(b.custom_modes[0]["name"], "剪辑");
        assert!(b.mode_overlays.is_empty(), "预设面板的改动不随文件导入");
        assert!(parse_layout_file("<html>").is_err());
        assert!(parse_layout_file(r#"{"v":2,"custom_modes":[]}"#).is_err());
        assert!(parse_layout_file(r#"{"v":1,"custom_modes":[]}"#).is_err());
    }

    #[test]
    fn paired_devices_are_deduplicated_by_kind() {
        let mut cfg = DesktopConfig::default();
        cfg.record_paired("ios", 1);
        cfg.record_paired("weixin", 2);
        cfg.record_paired("ios", 3);
        assert_eq!(cfg.paired.len(), 2);
        assert_eq!(cfg.paired.iter().find(|p| p.client_kind == "ios").unwrap().last_seen_ms, 3);
    }
}
