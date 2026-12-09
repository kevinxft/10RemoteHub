//! Tauri commands & lifecycle glue for 10RemoteHub's「微信扫码遥控」(`remotehub-phone-remote`).

use crate::{LiveRuntime, refresh_tray_menu};
use remotehub_phone_remote::config::{CONFIG_FILE, DesktopConfig, LaunchableApp, parse_layout_file};
use remotehub_phone_remote::{
    RemoteHubPhonePlatform, RemoteHubPhoneVoiceSink, Server, Status,
};
use remotehub_runtime::{PlatformBackend, RuntimeEngine};
use serde::{Deserialize, Serialize};
use std::path::Path;
use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Emitter, State};

#[derive(Debug, Clone, Serialize)]
pub struct PhoneRemoteOverview {
    #[serde(flatten)]
    pub status: Status,
    pub permission_granted: bool,
    pub virtual_mic_installed: bool,
    pub preferred_ip: Option<String>,
}

#[derive(Debug, Clone, Default, Deserialize)]
pub struct PhoneRemoteSettingsPatch {
    pub preferred_ip: Option<String>,
    pub preferred_port: Option<u16>,
    pub voice_enabled: Option<bool>,
}

#[derive(Debug, Clone, Serialize)]
pub struct PhoneModesImportResult {
    pub count: usize,
    pub delivered: usize,
}

pub fn create_phone_server(
    config_dir: &Path,
    platform: Arc<dyn PlatformBackend>,
    engine: Arc<Mutex<RuntimeEngine>>,
) -> Arc<Server> {
    let config_path = config_dir.join(CONFIG_FILE);
    let cfg = DesktopConfig::load(&config_path);
    let phone_platform = RemoteHubPhonePlatform::new(Arc::clone(&platform));
    let phone_voice = RemoteHubPhoneVoiceSink::new(platform, engine);
    Arc::new(Server::new(
        cfg,
        Some(config_path),
        env!("CARGO_PKG_VERSION"),
        phone_platform,
        phone_voice,
    ))
}

pub fn build_overview(rt: &LiveRuntime) -> PhoneRemoteOverview {
    let perms = rt.platform.permissions_status();
    let cfg = rt.phone_remote.config();
    PhoneRemoteOverview {
        status: rt.phone_remote.status(),
        permission_granted: perms.accessibility_granted,
        virtual_mic_installed: perms.virtual_mic_installed,
        preferred_ip: cfg.preferred_ip,
    }
}

/// 把扫码遥控（`remotehub_phone_remote`）的 `log::` 记录写进 `logs/phone-remote.log`，
/// 和 `voice.log` 一样到 512 KB 轮换成 `.log.1`。只收这个模块的记录，其余 `log::` 输出不落盘。
struct PhoneRemoteLogger {
    path: std::path::PathBuf,
    lock: Mutex<()>,
}

impl log::Log for PhoneRemoteLogger {
    fn enabled(&self, meta: &log::Metadata) -> bool {
        meta.target().starts_with("remotehub_phone_remote") && meta.level() <= log::Level::Info
    }

    fn log(&self, record: &log::Record) {
        if !self.enabled(record.metadata()) {
            return;
        }
        let _guard = self.lock.lock();
        if std::fs::metadata(&self.path).is_ok_and(|m| m.len() >= 512 * 1024) {
            let _ = std::fs::rename(&self.path, self.path.with_extension("log.1"));
        }
        let ts = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs_f64())
            .unwrap_or(0.0);
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(&self.path) {
            use std::io::Write;
            let _ = writeln!(f, "{ts:.3} {} {}", record.level(), record.args());
        }
    }

    fn flush(&self) {}
}

pub fn install_phone_remote_log(logs_dir: &Path) {
    let _ = std::fs::create_dir_all(logs_dir);
    let logger = PhoneRemoteLogger { path: logs_dir.join("phone-remote.log"), lock: Mutex::new(()) };
    if log::set_boxed_logger(Box::new(logger)).is_ok() {
        log::set_max_level(log::LevelFilter::Info);
    }
}

pub fn bind_phone_events(app: &AppHandle, server: &Arc<Server>) {
    let handle = app.clone();
    server.set_event_callback(Arc::new(move |_ev| {
        let _ = handle.emit("remotehub://phone-status", ());
        refresh_tray_menu(&handle);
    }));
}

#[tauri::command]
pub fn phone_remote_status(state: State<'_, LiveRuntime>) -> PhoneRemoteOverview {
    build_overview(&state)
}

#[tauri::command]
pub fn phone_remote_set_enabled(
    app: AppHandle,
    state: State<'_, LiveRuntime>,
    enabled: bool,
) -> Result<PhoneRemoteOverview, String> {
    state.phone_remote.update_config(|cfg| {
        cfg.enabled = enabled;
    });
    if enabled {
        state.phone_remote.start()?;
    } else {
        state.phone_remote.stop();
    }
    refresh_tray_menu(&app);
    let _ = app.emit("remotehub://phone-status", ());
    Ok(build_overview(&state))
}

#[tauri::command]
pub fn phone_remote_update_settings(
    app: AppHandle,
    state: State<'_, LiveRuntime>,
    patch: PhoneRemoteSettingsPatch,
) -> Result<PhoneRemoteOverview, String> {
    let old_port = state.phone_remote.config().preferred_port;
    let disable_voice = patch.voice_enabled == Some(false);
    state.phone_remote.update_config(|cfg| {
        if let Some(ip) = patch.preferred_ip {
            let trimmed = ip.trim();
            cfg.preferred_ip = (!trimmed.is_empty()).then(|| trimmed.to_string());
        }
        if let Some(port) = patch.preferred_port {
            cfg.preferred_port = port.max(1024);
        }
        if let Some(voice) = patch.voice_enabled {
            cfg.voice_enabled = voice;
        }
    });
    if disable_voice {
        state.phone_remote.stop_active_voice();
    }
    if state.phone_remote.is_running() && state.phone_remote.config().preferred_port != old_port {
        state.phone_remote.restart()?;
    }
    refresh_tray_menu(&app);
    let _ = app.emit("remotehub://phone-status", ());
    Ok(build_overview(&state))
}

#[tauri::command]
pub fn phone_remote_regenerate_token(
    app: AppHandle,
    state: State<'_, LiveRuntime>,
) -> PhoneRemoteOverview {
    state.phone_remote.regenerate_token();
    refresh_tray_menu(&app);
    let _ = app.emit("remotehub://phone-status", ());
    build_overview(&state)
}

#[tauri::command]
pub fn phone_remote_restart(
    app: AppHandle,
    state: State<'_, LiveRuntime>,
) -> Result<PhoneRemoteOverview, String> {
    state.phone_remote.restart()?;
    refresh_tray_menu(&app);
    let _ = app.emit("remotehub://phone-status", ());
    Ok(build_overview(&state))
}

#[tauri::command]
pub fn phone_remote_disconnect_all(
    app: AppHandle,
    state: State<'_, LiveRuntime>,
) -> PhoneRemoteOverview {
    state.phone_remote.disconnect_all();
    refresh_tray_menu(&app);
    let _ = app.emit("remotehub://phone-status", ());
    build_overview(&state)
}

#[tauri::command]
pub fn phone_remote_add_app(
    state: State<'_, LiveRuntime>,
    name: String,
    path: String,
) -> Result<LaunchableApp, String> {
    let added = state
        .phone_remote
        .update_config(|cfg| cfg.add_app(&name, &path))?;
    state.phone_remote.notify_apps_changed();
    Ok(added)
}

#[tauri::command]
pub fn phone_remote_remove_app(state: State<'_, LiveRuntime>, id: String) {
    state.phone_remote.update_config(|cfg| cfg.remove_app(&id));
    state.phone_remote.notify_apps_changed();
}

#[tauri::command]
pub fn phone_remote_export_modes_json(state: State<'_, LiveRuntime>) -> Result<String, String> {
    let modes = state
        .phone_remote
        .config()
        .phone_modes
        .ok_or_else(|| "当前还没有保存过手机自定义配置".to_string())?;
    serde_json::to_string_pretty(&modes).map_err(|e| format!("导出配置失败：{e}"))
}

#[tauri::command]
pub fn phone_remote_import_modes_json(
    app: AppHandle,
    state: State<'_, LiveRuntime>,
    json_text: String,
) -> Result<PhoneModesImportResult, String> {
    let bundle = parse_layout_file(&json_text)?;
    let count = bundle.custom_modes.len();
    let delivered = state.phone_remote.import_layouts(bundle);
    let _ = app.emit("remotehub://phone-status", ());
    Ok(PhoneModesImportResult { count, delivered })
}

#[tauri::command]
pub fn phone_remote_clear_modes(
    app: AppHandle,
    state: State<'_, LiveRuntime>,
) -> PhoneRemoteOverview {
    state.phone_remote.update_config(|cfg| {
        cfg.phone_modes = None;
        cfg.pending_import = None;
    });
    let _ = app.emit("remotehub://phone-status", ());
    build_overview(&state)
}
