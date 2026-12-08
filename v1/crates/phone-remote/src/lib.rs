//! 10RemoteHub 手机扫码遥控核心：局域网配对服务（协议 v2）、触控板/飞鼠状态机、面板同步及 `PlatformBackend` 桥接。

pub mod apps;
pub mod bridge;
pub mod config;
pub mod input;
pub mod keycodes;
pub mod keys;
#[cfg(target_os = "macos")]
pub mod mac_touchpad;
pub mod net;
pub mod protocol;
pub mod qr;
pub mod server;
pub mod voice;
#[cfg(target_os = "windows")]
pub mod win_touchpad;
pub mod ws;

pub use bridge::{RemoteHubPhonePlatform, RemoteHubPhoneVoiceSink};
pub use config::{CONFIG_FILE, DesktopConfig, LaunchableApp, PhoneModesBundle};
pub use input::{MouseButton, Platform};
pub use server::{ClientInfo, ModesSummary, Server, ServerEvent, Status};
pub use voice::{NullVoiceSink, VoiceSink};
