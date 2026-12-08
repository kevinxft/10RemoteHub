//! Linux `evdev` (`EVIOCGRAB`) + `/dev/uinput` kernel-level key/mouse capture & injection.
//!
//! Shared directly between Desktop Linux (`.deb` / X11 / Wayland) and Android Root/Shizuku
//! enhanced daemon (`aarch64-linux-android`) for full-key capture, original-key suppression,
//! and hardware-level key/mouse injection.

use remotehub_core::model::MouseAction;
#[cfg(any(target_os = "linux", target_os = "android"))]
use remotehub_core::model::RawKeyPacket;
#[cfg(any(target_os = "linux", target_os = "android"))]
use remotehub_core::source::{ChannelHealth, HealthCode, SourceStatus, TransportKind};
use remotehub_core::source::SourceEvent;
use remotehub_runtime::DetectedDevice;
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
#[cfg(any(target_os = "linux", target_os = "android"))]
use std::time::Duration;

// ---------------------------------------------------------------------------
// Canonical Linux input-event-codes <-> trigger & key name mapping
// ---------------------------------------------------------------------------

/// Translate Linux input-event-codes (`KEY_*`) to canonical HID Page 7 / Page 12 triggers,
/// falling back to `ev:<code>` for vendor-specific keys.
pub fn evdev_code_to_trigger(code: u16) -> String {
    match code {
        1 => "hid:7:41".into(),    // KEY_ESC
        2 => "hid:7:30".into(),    // KEY_1
        3 => "hid:7:31".into(),    // KEY_2
        4 => "hid:7:32".into(),    // KEY_3
        5 => "hid:7:33".into(),    // KEY_4
        6 => "hid:7:34".into(),    // KEY_5
        7 => "hid:7:35".into(),    // KEY_6
        8 => "hid:7:36".into(),    // KEY_7
        9 => "hid:7:37".into(),    // KEY_8
        10 => "hid:7:38".into(),   // KEY_9
        11 => "hid:7:39".into(),   // KEY_0
        14 => "hid:7:42".into(),   // KEY_BACKSPACE
        15 => "hid:7:43".into(),   // KEY_TAB
        28 => "hid:7:40".into(),   // KEY_ENTER
        57 => "hid:7:44".into(),   // KEY_SPACE
        102 => "hid:7:74".into(),  // KEY_HOME
        103 => "hid:7:82".into(),  // KEY_UP
        104 => "hid:7:75".into(),  // KEY_PAGEUP
        105 => "hid:7:80".into(),  // KEY_LEFT
        106 => "hid:7:79".into(),  // KEY_RIGHT
        107 => "hid:7:77".into(),  // KEY_END
        108 => "hid:7:81".into(),  // KEY_DOWN
        109 => "hid:7:78".into(),  // KEY_PAGEDOWN
        111 => "hid:7:76".into(),  // KEY_DELETE
        113 => "hid:12:226".into(), // KEY_MUTE
        114 => "hid:12:234".into(), // KEY_VOLUMEDOWN
        115 => "hid:12:233".into(), // KEY_VOLUMEUP
        127 => "hid:7:101".into(),  // KEY_COMPOSE / MENU
        139 => "hid:12:64".into(),  // KEY_MENU
        158 => "hid:12:548".into(), // KEY_BACK
        159 => "hid:12:549".into(), // KEY_FORWARD
        163 => "hid:12:181".into(), // KEY_NEXTSONG
        164 => "hid:12:205".into(), // KEY_PLAYPAUSE
        165 => "hid:12:182".into(), // KEY_PREVIOUSSONG
        172 => "hid:12:547".into(), // KEY_HOMEPAGE
        217 => "hid:12:545".into(), // KEY_SEARCH
        353 => "hid:12:65".into(),  // KEY_OK / KEY_SELECT
        402 => "hid:12:156".into(), // KEY_CHANNELUP
        403 => "hid:12:157".into(), // KEY_CHANNELDOWN
        other => format!("ev:{other}"),
    }
}

/// Map 10RemoteHub canonical key name (used in shortcuts & common actions) to Linux `KEY_*` code.
pub fn key_name_to_evdev(name: &str) -> Option<u16> {
    let lower = name.trim().to_ascii_lowercase();
    let code = match lower.as_str() {
        // Modifiers
        "ctrl" | "control" | "lctrl" => 29,  // KEY_LEFTCTRL
        "rctrl" => 97,                        // KEY_RIGHTCTRL
        "shift" | "lshift" => 42,             // KEY_LEFTSHIFT
        "rshift" => 54,                       // KEY_RIGHTSHIFT
        "alt" | "option" | "lalt" => 56,      // KEY_LEFTALT
        "ralt" => 100,                        // KEY_RIGHTALT
        "cmd" | "meta" | "super" | "win" | "lcmd" | "lmeta" => 125, // KEY_LEFTMETA
        "rcmd" | "rmeta" => 126,              // KEY_RIGHTMETA
        // Digits
        "1" => 2,
        "2" => 3,
        "3" => 4,
        "4" => 5,
        "5" => 6,
        "6" => 7,
        "7" => 8,
        "8" => 9,
        "9" => 10,
        "0" => 11,
        // Letters (US QWERTY standard Linux keycodes)
        "q" => 16,
        "w" => 17,
        "e" => 18,
        "r" => 19,
        "t" => 20,
        "y" => 21,
        "u" => 22,
        "i" => 23,
        "o" => 24,
        "p" => 25,
        "a" => 30,
        "s" => 31,
        "d" => 32,
        "f" => 33,
        "g" => 34,
        "h" => 35,
        "j" => 36,
        "k" => 37,
        "l" => 38,
        "z" => 44,
        "x" => 45,
        "c" => 46,
        "v" => 47,
        "b" => 48,
        "n" => 49,
        "m" => 50,
        // Punctuation
        "-" | "minus" => 12,
        "=" | "equal" => 13,
        "[" | "leftbracket" => 26,
        "]" | "rightbracket" => 27,
        ";" | "semicolon" => 39,
        "'" | "quote" => 40,
        "`" | "grave" => 41,
        "\\" | "backslash" => 43,
        "," | "comma" => 51,
        "." | "period" => 52,
        "/" | "slash" => 53,
        // Navigation & editing
        "esc" | "escape" => 1,
        "backspace" => 14,
        "tab" => 15,
        "enter" | "return" => 28,
        "space" => 57,
        "capslock" | "caps_lock" => 58,
        "home" => 102,
        "up" => 103,
        "pageup" | "page_up" => 104,
        "left" => 105,
        "right" => 106,
        "end" => 107,
        "down" => 108,
        "pagedown" | "page_down" => 109,
        "insert" => 110,
        "delete" | "del" => 111,
        "printscreen" | "print_screen" | "print" => 99, // KEY_SYSRQ
        "scroll_lock" => 70,
        "pause" => 119,
        "menu" => 127,
        // Numeric keypad
        "num_lock" => 69,
        "num_div" => 98,
        "num_mul" => 55,
        "num_sub" => 74,
        "num_add" => 78,
        "num_enter" => 96,
        "num_dec" => 83,
        "num_7" => 71,
        "num_8" => 72,
        "num_9" => 73,
        "num_4" => 75,
        "num_5" => 76,
        "num_6" => 77,
        "num_1" => 79,
        "num_2" => 80,
        "num_3" => 81,
        "num_0" => 82,
        // Function keys
        "f1" => 59,
        "f2" => 60,
        "f3" => 61,
        "f4" => 62,
        "f5" => 63,
        "f6" => 64,
        "f7" => 65,
        "f8" => 66,
        "f9" => 67,
        "f10" => 68,
        "f11" => 87,
        "f12" => 88,
        "f13" => 183,
        "f14" => 184,
        "f15" => 185,
        "f16" => 186,
        "f17" => 187,
        "f18" => 188,
        "f19" => 189,
        "f20" => 190,
        "f21" => 191,
        "f22" => 192,
        "f23" => 193,
        "f24" => 194,
        // Media & browser navigation
        "mute" => 113,
        "volume_down" => 114,
        "volume_up" => 115,
        "browser_back" | "back" => 158,
        "browser_forward" | "forward" => 159,
        "next_track" => 163,
        "play_pause" => 164,
        "previous_track" => 165,
        _ => return None,
    };
    Some(code)
}

/// Deterministic `70-10remotehub.rules` udev policy installed by `.deb` `postinst`
/// so non-root desktop users can access the `0416:0602` USB receiver, external USB Bluetooth
/// dongles (`0BDA:8771`, `0BDA:B761`, `0A12:0001`), and `/dev/uinput` without `sudo`.
pub fn generate_udev_rules() -> &'static str {
    concat!(
        "# 10RemoteHub USB receiver, external BT dongles & uinput permissions (installed automatically)\n",
        "SUBSYSTEM==\"usb\", ATTR{idVendor}==\"0416\", ATTR{idProduct}==\"0602\", MODE=\"0660\", TAG+=\"uaccess\"\n",
        "SUBSYSTEM==\"hidraw\", ATTRS{idVendor}==\"0416\", ATTRS{idProduct}==\"0602\", MODE=\"0660\", TAG+=\"uaccess\"\n",
        "SUBSYSTEM==\"input\", ATTRS{idVendor}==\"0416\", ATTRS{idProduct}==\"0602\", MODE=\"0660\", TAG+=\"uaccess\"\n",
        "# External USB Bluetooth dongles for direct BLE remote connection\n",
        "SUBSYSTEM==\"usb\", ATTR{idVendor}==\"0bda\", ATTR{idProduct}==\"8771\", MODE=\"0660\", TAG+=\"uaccess\"\n",
        "SUBSYSTEM==\"usb\", ATTR{idVendor}==\"0bda\", ATTR{idProduct}==\"b761\", MODE=\"0660\", TAG+=\"uaccess\"\n",
        "SUBSYSTEM==\"usb\", ATTR{idVendor}==\"0a12\", ATTR{idProduct}==\"0001\", MODE=\"0660\", TAG+=\"uaccess\"\n",
        "# Kernel uinput virtual keyboard/mouse for X11 & Wayland key injection\n",
        "KERNEL==\"uinput\", SUBSYSTEM==\"misc\", MODE=\"0660\", TAG+=\"uaccess\", OPTIONS+=\"static_node=uinput\"\n",
    )
}

// ---------------------------------------------------------------------------
// Sysfs `/sys/class/input/event*` discovery (read-only, non-root safe)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EvdevDeviceInfo {
    pub event_path: PathBuf,
    pub vendor: u16,
    pub product: u16,
    pub bustype: u16,
    pub name: String,
    pub readable: bool,
}

impl EvdevDeviceInfo {
    pub fn transport(&self) -> &'static str {
        // Linux BUS_BLUETOOTH = 0x05, BUS_USB = 0x03
        if self.bustype == 0x05 {
            "os_hid_ble"
        } else {
            "os_hid_usb"
        }
    }
}

fn read_hex_u16(path: &Path) -> Option<u16> {
    let raw = fs::read_to_string(path).ok()?;
    u16::from_str_radix(raw.trim().trim_start_matches("0x"), 16).ok()
}

/// Scan `/sys/class/input/event*` (or a custom root in tests) for physical USB/Bluetooth input devices.
pub fn scan_sysfs_input_devices_in(sys_class_input: &Path, dev_input: &Path) -> Vec<EvdevDeviceInfo> {
    let Ok(entries) = fs::read_dir(sys_class_input) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for entry in entries.flatten() {
        let fname = entry.file_name().to_string_lossy().into_owned();
        if !fname.starts_with("event") {
            continue;
        }
        let dev_dir = entry.path().join("device");
        let id_dir = dev_dir.join("id");
        let Some(vendor) = read_hex_u16(&id_dir.join("vendor")) else {
            continue;
        };
        let Some(product) = read_hex_u16(&id_dir.join("product")) else {
            continue;
        };
        if vendor == 0 && product == 0 {
            continue;
        }
        let bustype = read_hex_u16(&id_dir.join("bustype")).unwrap_or(0);
        // Ignore virtual / i8042 internal devices (only USB=0x03 and Bluetooth=0x05)
        if bustype != 0x03 && bustype != 0x05 {
            continue;
        }
        let name = fs::read_to_string(dev_dir.join("name"))
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        if name.contains("10RemoteHub Virtual") {
            continue;
        }
        let event_path = dev_input.join(&fname);
        let readable = fs::OpenOptions::new().read(true).open(&event_path).is_ok();
        out.push(EvdevDeviceInfo {
            event_path,
            vendor,
            product,
            bustype,
            name,
            readable,
        });
    }
    out.sort_by(|a, b| a.event_path.cmp(&b.event_path));
    out
}

pub fn enumerate_linux_hid_devices() -> Vec<DetectedDevice> {
    let devs = scan_sysfs_input_devices_in(Path::new("/sys/class/input"), Path::new("/dev/input"));
    let mut by_key: BTreeMap<(String, u16, u16), DetectedDevice> = BTreeMap::new();
    for d in devs {
        let transport = d.transport().to_string();
        let entry = by_key.entry((transport.clone(), d.vendor, d.product)).or_insert_with(|| {
            DetectedDevice {
                id: format!("{transport}:{:04x}:{:04x}", d.vendor, d.product),
                vendor: d.vendor,
                product: d.product,
                name: if d.name.is_empty() {
                    format!("{:04X}:{:04X}", d.vendor, d.product)
                } else {
                    d.name.clone()
                },
                transport,
                vendor_id_source: None,
                voice_protocol: ((d.vendor, d.product) == (0x0416, 0x0602))
                    .then(|| "usb_0416".to_string()),
                exclusive_ready: d.readable,
                needs_takeover: !d.readable,
                instance_id: Some(d.event_path.to_string_lossy().into_owned()),
            }
        });
        entry.exclusive_ready = entry.exclusive_ready || d.readable;
        entry.needs_takeover = !entry.exclusive_ready;
    }
    by_key.into_values().collect()
}

// ---------------------------------------------------------------------------
// Native Linux / Android-Root `/dev/uinput` virtual keyboard + mouse injector
// ---------------------------------------------------------------------------

#[cfg(any(target_os = "linux", target_os = "android"))]
mod native_uinput {
    use super::*;
    use std::fs::File;
    use std::io::Write;
    use std::os::unix::io::AsRawFd;

    const EV_SYN: u16 = 0x00;
    const EV_KEY: u16 = 0x01;
    const EV_REL: u16 = 0x02;
    const SYN_REPORT: u16 = 0x00;
    const REL_X: u16 = 0x00;
    const REL_Y: u16 = 0x01;
    const REL_WHEEL: u16 = 0x08;
    const BTN_LEFT: u16 = 0x110;
    const BTN_RIGHT: u16 = 0x111;
    const BTN_MIDDLE: u16 = 0x112;

    // Linux uinput ioctl numbers (identical on x86_64 and aarch64 Linux/Android)
    const UI_DEV_CREATE: libc::c_ulong = 0x5501;
    const UI_DEV_DESTROY: libc::c_ulong = 0x5502;
    const UI_SET_EVBIT: libc::c_ulong = 0x4004_5564;
    const UI_SET_KEYBIT: libc::c_ulong = 0x4004_5565;
    const UI_SET_RELBIT: libc::c_ulong = 0x4004_5566;
    const UI_DEV_SETUP: libc::c_ulong = 0x405C_5503;

    #[repr(C)]
    struct InputId {
        bustype: u16,
        vendor: u16,
        product: u16,
        version: u16,
    }

    #[repr(C)]
    struct UinputSetup {
        id: InputId,
        name: [u8; 80],
        ff_effects_max: u32,
    }

    #[repr(C)]
    struct InputEvent {
        tv_sec: libc::time_t,
        tv_usec: libc::suseconds_t,
        type_: u16,
        code: u16,
        value: i32,
    }

    pub struct UinputDevice {
        file: File,
    }

    impl UinputDevice {
        pub fn open() -> Result<Self, String> {
            let file = fs::OpenOptions::new()
                .write(true)
                .open("/dev/uinput")
                .map_err(|e| format!("无法打开 /dev/uinput（请确认已安装 udev 规则或具备权限）：{e}"))?;
            let fd = file.as_raw_fd();
            unsafe {
                let ioctl_int = |req: libc::c_ulong, val: libc::c_int| -> Result<(), String> {
                    if libc::ioctl(fd, req as _, val) < 0 {
                        Err(format!("uinput ioctl 失败: {}", std::io::Error::last_os_error()))
                    } else {
                        Ok(())
                    }
                };
                ioctl_int(UI_SET_EVBIT, EV_KEY as _)?;
                ioctl_int(UI_SET_EVBIT, EV_REL as _)?;
                ioctl_int(UI_SET_EVBIT, EV_SYN as _)?;

                // Register standard keyboard + media + navigation keycodes (1..=248)
                for code in 1..=248 {
                    let _ = libc::ioctl(fd, UI_SET_KEYBIT as _, code as libc::c_int);
                }
                for btn in [BTN_LEFT, BTN_RIGHT, BTN_MIDDLE] {
                    ioctl_int(UI_SET_KEYBIT, btn as _)?;
                }
                for rel in [REL_X, REL_Y, REL_WHEEL] {
                    ioctl_int(UI_SET_RELBIT, rel as _)?;
                }

                let mut setup = UinputSetup {
                    id: InputId {
                        bustype: 0x06, // BUS_VIRTUAL
                        vendor: 0x10DE,
                        product: 0x0001,
                        version: 1,
                    },
                    name: [0u8; 80],
                    ff_effects_max: 0,
                };
                let label = b"10RemoteHub Virtual Input";
                setup.name[..label.len()].copy_from_slice(label);

                if libc::ioctl(fd, UI_DEV_SETUP as _, &setup) < 0 {
                    return Err(format!(
                        "uinput UI_DEV_SETUP 失败: {}",
                        std::io::Error::last_os_error()
                    ));
                }
                if libc::ioctl(fd, UI_DEV_CREATE as _) < 0 {
                    return Err(format!(
                        "uinput UI_DEV_CREATE 失败: {}",
                        std::io::Error::last_os_error()
                    ));
                }
            }
            // Brief settle so udev / compositor notices the virtual input device.
            thread::sleep(Duration::from_millis(60));
            Ok(Self { file })
        }

        fn write_event(&mut self, type_: u16, code: u16, value: i32) -> Result<(), String> {
            let ev = InputEvent {
                tv_sec: 0,
                tv_usec: 0,
                type_,
                code,
                value,
            };
            let bytes = unsafe {
                std::slice::from_raw_parts(
                    (&ev as *const InputEvent).cast::<u8>(),
                    std::mem::size_of::<InputEvent>(),
                )
            };
            self.file
                .write_all(bytes)
                .map_err(|e| format!("uinput 写入事件失败：{e}"))
        }

        fn syn(&mut self) -> Result<(), String> {
            self.write_event(EV_SYN, SYN_REPORT, 0)
        }

        pub fn key_event(&mut self, code: u16, down: bool) -> Result<(), String> {
            self.write_event(EV_KEY, code, if down { 1 } else { 0 })?;
            self.syn()
        }

        pub fn mouse_button(&mut self, button: MouseAction, down: bool) -> Result<(), String> {
            let code = match button {
                MouseAction::Left | MouseAction::LeftDouble => BTN_LEFT,
                MouseAction::Right => BTN_RIGHT,
                MouseAction::Middle => BTN_MIDDLE,
            };
            self.key_event(code, down)
        }

        pub fn scroll(&mut self, up: bool) -> Result<(), String> {
            self.write_event(EV_REL, REL_WHEEL, if up { 1 } else { -1 })?;
            self.syn()
        }

        pub fn move_rel(&mut self, dx: i32, dy: i32) -> Result<(), String> {
            if dx != 0 {
                self.write_event(EV_REL, REL_X, dx)?;
            }
            if dy != 0 {
                self.write_event(EV_REL, REL_Y, dy)?;
            }
            self.syn()
        }
    }

    impl Drop for UinputDevice {
        fn drop(&mut self) {
            unsafe {
                let _ = libc::ioctl(self.file.as_raw_fd(), UI_DEV_DESTROY as _);
            }
        }
    }
}

/// Thread-safe lazy `/dev/uinput` injector.
pub struct UinputInjector {
    #[cfg(any(target_os = "linux", target_os = "android"))]
    inner: Mutex<Option<native_uinput::UinputDevice>>,
}

impl Default for UinputInjector {
    fn default() -> Self {
        Self::new()
    }
}

impl UinputInjector {
    pub fn new() -> Self {
        Self {
            #[cfg(any(target_os = "linux", target_os = "android"))]
            inner: Mutex::new(None),
        }
    }

    pub fn is_available() -> bool {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            fs::OpenOptions::new().write(true).open("/dev/uinput").is_ok()
        }
        #[cfg(not(any(target_os = "linux", target_os = "android")))]
        {
            false
        }
    }
}

/// Distinguishes pre-injection unavailability (safe to fall back to `xdotool`) from
/// mid-injection failures (already rolled back via reverse key-up; callers must NOT fall back
/// and duplicate keystrokes).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UinputError {
    Unavailable(String),
    InvalidKeys(String),
    PartialWrite(String),
}

impl UinputError {
    pub fn into_message(self) -> String {
        match self {
            UinputError::Unavailable(m)
            | UinputError::InvalidKeys(m)
            | UinputError::PartialWrite(m) => m,
        }
    }

    pub fn allow_fallback(&self) -> bool {
        matches!(self, UinputError::Unavailable(_))
    }
}

/// Validate that every key name in `keys` maps to a known evdev keycode up front.
pub fn validate_evdev_keys(keys: &[String]) -> Result<Vec<u16>, UinputError> {
    if keys.is_empty() {
        return Err(UinputError::InvalidKeys("按键序列为空".into()));
    }
    let mut codes = Vec::with_capacity(keys.len());
    for k in keys {
        let code = key_name_to_evdev(k)
            .ok_or_else(|| UinputError::InvalidKeys(format!("Linux 不支持此按键：{k}")))?;
        codes.push(code);
    }
    Ok(codes)
}

/// Emit key-down (in order) or key-up (in reverse order), rolling back any already-pressed keys
/// in reverse order if a key-down write fails, and continuing best-effort releases on key-up.
pub fn dispatch_key_edges<F>(codes: &[u16], down: bool, mut emit: F) -> Result<(), String>
where
    F: FnMut(u16, bool) -> Result<(), String>,
{
    if down {
        let mut pressed: Vec<u16> = Vec::with_capacity(codes.len());
        for &code in codes {
            if let Err(err) = emit(code, true) {
                for &p in pressed.iter().rev() {
                    let _ = emit(p, false);
                }
                return Err(err);
            }
            pressed.push(code);
        }
        Ok(())
    } else {
        let mut first_err: Option<String> = None;
        for &code in codes.iter().rev() {
            if let Err(err) = emit(code, false) {
                if first_err.is_none() {
                    first_err = Some(err);
                }
            }
        }
        match first_err {
            Some(err) => Err(err),
            None => Ok(()),
        }
    }
}

/// Press all `codes`, wait via `pause`, and release in reverse order; any mid-press failure
/// rolls back already-pressed keys immediately without calling `pause`.
pub fn dispatch_tap_edges<F, P>(codes: &[u16], pause: P, mut emit: F) -> Result<(), String>
where
    F: FnMut(u16, bool) -> Result<(), String>,
    P: FnOnce(),
{
    dispatch_key_edges(codes, true, &mut emit)?;
    pause();
    dispatch_key_edges(codes, false, &mut emit)
}

impl UinputInjector {
    pub fn send_keys_checked(&self, keys: &[String], down: bool) -> Result<(), UinputError> {
        let codes = validate_evdev_keys(keys)?;
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.is_none() {
                *guard = Some(
                    native_uinput::UinputDevice::open().map_err(UinputError::Unavailable)?,
                );
            }
            let dev = guard.as_mut().unwrap();
            dispatch_key_edges(&codes, down, |code, is_down| dev.key_event(code, is_down))
                .map_err(UinputError::PartialWrite)
        }
        #[cfg(not(any(target_os = "linux", target_os = "android")))]
        {
            let _ = (codes, down);
            Err(UinputError::Unavailable(
                "uinput 仅在 Linux / Android-Root 可用".into(),
            ))
        }
    }

    pub fn tap_keys_checked(&self, keys: &[String]) -> Result<(), UinputError> {
        let codes = validate_evdev_keys(keys)?;
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.is_none() {
                *guard = Some(
                    native_uinput::UinputDevice::open().map_err(UinputError::Unavailable)?,
                );
            }
            let dev = guard.as_mut().unwrap();
            dispatch_tap_edges(
                &codes,
                || thread::sleep(Duration::from_millis(12)),
                |code, is_down| dev.key_event(code, is_down),
            )
            .map_err(UinputError::PartialWrite)
        }
        #[cfg(not(any(target_os = "linux", target_os = "android")))]
        {
            let _ = codes;
            Err(UinputError::Unavailable(
                "uinput 仅在 Linux / Android-Root 可用".into(),
            ))
        }
    }

    pub fn send_keys(&self, keys: &[String], down: bool) -> Result<(), String> {
        self.send_keys_checked(keys, down)
            .map_err(UinputError::into_message)
    }

    pub fn tap_keys(&self, keys: &[String]) -> Result<(), String> {
        self.tap_keys_checked(keys)
            .map_err(UinputError::into_message)
    }
}

impl UinputInjector {

    pub fn mouse_button(&self, button: MouseAction, down: bool) -> Result<(), String> {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.is_none() {
                *guard = Some(native_uinput::UinputDevice::open()?);
            }
            guard.as_mut().unwrap().mouse_button(button, down)
        }
        #[cfg(not(any(target_os = "linux", target_os = "android")))]
        {
            let _ = (button, down);
            Err("uinput 仅在 Linux / Android-Root 可用".into())
        }
    }

    pub fn scroll(&self, up: bool) -> Result<(), String> {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.is_none() {
                *guard = Some(native_uinput::UinputDevice::open()?);
            }
            guard.as_mut().unwrap().scroll(up)
        }
        #[cfg(not(any(target_os = "linux", target_os = "android")))]
        {
            let _ = up;
            Err("uinput 仅在 Linux / Android-Root 可用".into())
        }
    }

    pub fn move_rel(&self, dx: i32, dy: i32) -> Result<(), String> {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if guard.is_none() {
                *guard = Some(native_uinput::UinputDevice::open()?);
            }
            guard.as_mut().unwrap().move_rel(dx, dy)
        }
        #[cfg(not(any(target_os = "linux", target_os = "android")))]
        {
            let _ = (dx, dy);
            Err("uinput 仅在 Linux / Android-Root 可用".into())
        }
    }
}

// ---------------------------------------------------------------------------
// Native Linux / Android-Root `/dev/input/event*` exclusive reader (`EVIOCGRAB`)
// ---------------------------------------------------------------------------

/// Target remote for `LinuxEvdevReader`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EvdevTarget {
    pub vendor: u16,
    pub product: u16,
    pub grab_exclusive: bool,
}

/// Background evdev reader with optional `EVIOCGRAB` original-key suppression.
pub struct LinuxEvdevReader {
    stop: Arc<AtomicBool>,
    targets: Arc<Mutex<Vec<EvdevTarget>>>,
    worker: Option<JoinHandle<()>>,
}

impl LinuxEvdevReader {
    pub fn spawn<F>(initial_targets: Vec<EvdevTarget>, on_event: F) -> Self
    where
        F: Fn(SourceEvent) + Send + Sync + 'static,
    {
        let stop = Arc::new(AtomicBool::new(false));
        let targets = Arc::new(Mutex::new(initial_targets));
        let stop_bg = Arc::clone(&stop);
        let targets_bg = Arc::clone(&targets);
        let worker = thread::Builder::new()
            .name("remotehub-linux-evdev".into())
            .spawn(move || {
                #[cfg(any(target_os = "linux", target_os = "android"))]
                run_evdev_loop(stop_bg, targets_bg, on_event);
                #[cfg(not(any(target_os = "linux", target_os = "android")))]
                {
                    let _ = (stop_bg, targets_bg, on_event);
                }
            })
            .ok();
        Self {
            stop,
            targets,
            worker,
        }
    }

    pub fn set_targets(&self, new_targets: Vec<EvdevTarget>) {
        *self.targets.lock().unwrap_or_else(|e| e.into_inner()) = new_targets;
    }
}

impl Drop for LinuxEvdevReader {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(w) = self.worker.take() {
            let _ = w.join();
        }
    }
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn run_evdev_loop<F>(
    stop: Arc<AtomicBool>,
    targets: Arc<Mutex<Vec<EvdevTarget>>>,
    on_event: F,
) where
    F: Fn(SourceEvent) + Send + Sync + 'static,
{
    use std::io::Read;
    use std::os::unix::io::AsRawFd;

    const EV_KEY: u16 = 0x01;
    const EVIOCGRAB: libc::c_ulong = 0x4004_4590;

    #[repr(C)]
    struct InputEvent {
        tv_sec: libc::time_t,
        tv_usec: libc::suseconds_t,
        type_: u16,
        code: u16,
        value: i32,
    }

    struct OpenDev {
        file: fs::File,
        info: EvdevDeviceInfo,
        grabbed: bool,
    }

    impl Drop for OpenDev {
        fn drop(&mut self) {
            if self.grabbed {
                unsafe {
                    let _ = libc::ioctl(self.file.as_raw_fd(), EVIOCGRAB as _, 0 as libc::c_int);
                }
            }
        }
    }

    let mut open_devs: Vec<OpenDev> = Vec::new();
    let mut last_targets: Vec<EvdevTarget> = Vec::new();
    let mut last_scan = std::time::Instant::now() - Duration::from_secs(5);
    let mut reported_ready = false;

    while !stop.load(Ordering::Relaxed) {
        let cur_targets = targets.lock().unwrap_or_else(|e| e.into_inner()).clone();
        let need_rescan = cur_targets != last_targets
            || (open_devs.is_empty() && last_scan.elapsed() >= Duration::from_secs(2));
        if need_rescan {
            open_devs.clear();
            last_targets = cur_targets.clone();
            last_scan = std::time::Instant::now();
            if !cur_targets.is_empty() {
                let found = scan_sysfs_input_devices_in(
                    Path::new("/sys/class/input"),
                    Path::new("/dev/input"),
                );
                for dev in found {
                    let Some(tgt) = cur_targets
                        .iter()
                        .find(|t| t.vendor == dev.vendor && t.product == dev.product)
                    else {
                        continue;
                    };
                    if let Ok(file) = fs::OpenOptions::new().read(true).open(&dev.event_path) {
                        let fd = file.as_raw_fd();
                        unsafe {
                            let flags = libc::fcntl(fd, libc::F_GETFL);
                            if flags >= 0 {
                                let _ = libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK);
                            }
                        }
                        let mut grabbed = false;
                        if tgt.grab_exclusive {
                            unsafe {
                                if libc::ioctl(fd, EVIOCGRAB as _, 1 as libc::c_int) == 0 {
                                    grabbed = true;
                                }
                            }
                        }
                        open_devs.push(OpenDev {
                            file,
                            info: dev,
                            grabbed,
                        });
                    }
                }
            }
            if !open_devs.is_empty() && !reported_ready {
                reported_ready = true;
                let any_grabbed = open_devs.iter().any(|d| d.grabbed);
                on_event(SourceEvent::StatusChanged(SourceStatus {
                    source_id: "linux:evdev".into(),
                    transport: TransportKind::OsHid,
                    keys: ChannelHealth::Ready,
                    voice: ChannelHealth::NotApplicable,
                    exclusive_keys: any_grabbed,
                }));
            } else if open_devs.is_empty() && reported_ready {
                reported_ready = false;
                on_event(SourceEvent::StatusChanged(SourceStatus {
                    source_id: "linux:evdev".into(),
                    transport: TransportKind::OsHid,
                    keys: ChannelHealth::Unavailable {
                        code: HealthCode::WaitingForDevice,
                        hint: "等待系统蓝牙或 HID 遥控器连接".into(),
                    },
                    voice: ChannelHealth::NotApplicable,
                    exclusive_keys: false,
                }));
            }
        }

        if open_devs.is_empty() {
            thread::sleep(Duration::from_millis(120));
            continue;
        }

        let mut pfds: Vec<libc::pollfd> = open_devs
            .iter()
            .map(|d| libc::pollfd {
                fd: d.file.as_raw_fd(),
                events: libc::POLLIN,
                revents: 0,
            })
            .collect();
        let rc = unsafe { libc::poll(pfds.as_mut_ptr(), pfds.len() as _, 80) };
        if rc <= 0 {
            continue;
        }

        let mut disconnected = false;
        let ev_size = std::mem::size_of::<InputEvent>();
        let mut buf = vec![0u8; ev_size];
        for (idx, pfd) in pfds.iter().enumerate() {
            if (pfd.revents & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL)) != 0 {
                disconnected = true;
                continue;
            }
            if (pfd.revents & libc::POLLIN) == 0 {
                continue;
            }
            let dev = &mut open_devs[idx];
            loop {
                match dev.file.read(&mut buf) {
                    Ok(n) if n == ev_size => {
                        let ev: InputEvent =
                            unsafe { std::ptr::read_unaligned(buf.as_ptr().cast()) };
                        if ev.type_ == EV_KEY && (ev.value == 0 || ev.value == 1) {
                            let down = ev.value == 1;
                            let trigger = evdev_code_to_trigger(ev.code);
                            let hex = format!("{:04x}", ev.code);
                            on_event(SourceEvent::Key {
                                trigger,
                                down,
                                raw_packet: Some(RawKeyPacket {
                                    source: "captured".into(),
                                    transport: dev.info.transport().into(),
                                    vendor: dev.info.vendor,
                                    product: dev.info.product,
                                    interface: None,
                                    report_id: None,
                                    usage_page: None,
                                    usage: Some(u32::from(ev.code)),
                                    press_hex: if down { hex.clone() } else { String::new() },
                                    release_hex: if down { String::new() } else { hex },
                                }),
                            });
                        }
                    }
                    Ok(_) => break,
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => break,
                    Err(_) => {
                        disconnected = true;
                        break;
                    }
                }
            }
        }
        if disconnected {
            open_devs.clear();
            last_scan = std::time::Instant::now() - Duration::from_secs(5);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_standard_navigation_media_and_browser_codes() {
        assert_eq!(evdev_code_to_trigger(103), "hid:7:82");
        assert_eq!(evdev_code_to_trigger(115), "hid:12:233");
        assert_eq!(evdev_code_to_trigger(158), "hid:12:548");
        assert_eq!(evdev_code_to_trigger(159), "hid:12:549");
        assert_eq!(evdev_code_to_trigger(582), "ev:582");
        assert_eq!(key_name_to_evdev("ctrl"), Some(29));
        assert_eq!(key_name_to_evdev("browser_back"), Some(158));
        assert_eq!(key_name_to_evdev("browser_forward"), Some(159));
        assert_eq!(key_name_to_evdev("["), Some(26));
        assert_eq!(key_name_to_evdev("]"), Some(27));
    }

    #[test]
    fn udev_rules_cover_usb_receiver_bt_dongles_and_uinput() {
        let rules = generate_udev_rules();
        assert!(rules.contains("0416"));
        assert!(rules.contains("0602"));
        assert!(rules.contains("8771"));
        assert!(rules.contains("b761"));
        assert!(rules.contains("0a12"));
        assert!(rules.contains("uinput"));
    }

    #[test]
    fn scans_mock_sysfs_input_devices_and_skips_virtual_self() {
        let tmp = std::env::temp_dir().join(format!("rh-sysfs-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&tmp);
        let sys = tmp.join("sys");
        let dev = tmp.join("dev");
        fs::create_dir_all(sys.join("event5/device/id")).unwrap();
        fs::create_dir_all(sys.join("event6/device/id")).unwrap();
        fs::create_dir_all(&dev).unwrap();

        fs::write(sys.join("event5/device/id/vendor"), "620a\n").unwrap();
        fs::write(sys.join("event5/device/id/product"), "0407\n").unwrap();
        fs::write(sys.join("event5/device/id/bustype"), "0005\n").unwrap();
        fs::write(sys.join("event5/device/name"), "M5 keyboard\n").unwrap();
        fs::write(dev.join("event5"), b"").unwrap();

        // Our own virtual uinput device must be ignored.
        fs::write(sys.join("event6/device/id/vendor"), "10de\n").unwrap();
        fs::write(sys.join("event6/device/id/product"), "0001\n").unwrap();
        fs::write(sys.join("event6/device/id/bustype"), "0003\n").unwrap();
        fs::write(sys.join("event6/device/name"), "10RemoteHub Virtual Input\n").unwrap();

        let list = scan_sysfs_input_devices_in(&sys, &dev);
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].vendor, 0x620A);
        assert_eq!(list[0].product, 0x0407);
        assert_eq!(list[0].transport(), "os_hid_ble");
        assert!(list[0].readable);

        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn partial_key_injection_rolls_back_pressed_keys_in_reverse_order() {
        let mut events = Vec::new();
        let err = dispatch_tap_edges(
            &[29, 42, 46], // ctrl, shift, c
            || panic!("pause must not run when press fails"),
            |code, down| {
                if code == 46 && down {
                    return Err("write EIO".into());
                }
                events.push((code, down));
                Ok(())
            },
        )
        .unwrap_err();
        assert!(err.contains("EIO"), "{err}");
        // ctrl & shift were pressed, then immediately released in reverse order (shift, ctrl).
        assert_eq!(events, vec![(29, true), (42, true), (42, false), (29, false)]);
    }

    #[test]
    fn release_error_still_releases_remaining_keys_and_forbids_fallback_on_partial_write() {
        let mut events = Vec::new();
        let err = dispatch_key_edges(&[29, 42, 46], false, |code, down| {
            if code == 42 {
                return Err("write EIO on shift".into());
            }
            events.push((code, down));
            Ok(())
        })
        .unwrap_err();
        assert!(err.contains("EIO"), "{err}");
        // Even though shift (42) failed to release, ctrl (29) was still released!
        assert_eq!(events, vec![(46, false), (29, false)]);

        assert!(UinputError::Unavailable("no /dev/uinput".into()).allow_fallback());
        assert!(!UinputError::PartialWrite("EIO".into()).allow_fallback());
        assert!(!UinputError::InvalidKeys("bad".into()).allow_fallback());
        assert!(validate_evdev_keys(&["ctrl".into(), "bogus_key".into()]).is_err());
    }
}
