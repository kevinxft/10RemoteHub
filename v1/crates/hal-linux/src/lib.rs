//! Linux & Android-Root HAL (`remotehub-hal-linux`).

pub mod evdev_uinput;
pub mod linux_audio;
pub mod linux_backend;
pub mod linux_desktop;

pub use evdev_uinput::{
    EvdevDeviceInfo, EvdevTarget, LinuxEvdevReader, UinputInjector, enumerate_linux_hid_devices,
    evdev_code_to_trigger, generate_udev_rules, key_name_to_evdev,
};
pub use linux_audio::{LINUX_FEED_DESC, LINUX_FEED_NODE, LINUX_MIC_DESC, LINUX_MIC_NODE, LinuxAudioBridge};
pub use linux_backend::LinuxPlatformBackend;
pub use linux_desktop::{build_autostart_desktop_entry, is_wayland_session};
