//! Lightweight JSON-lines `evdev` + `uinput` daemon (`remotehub-rootd`).
//!
//! Used by Android Root / Shizuku enhanced mode (compiled for `aarch64-linux-android`) and
//! headless Linux setups: reads stdin JSON commands (`watch`, `tap_keys`, `send_keys`, `scroll`,
//! `mouse_button`, `move_mouse`, `list_devices`, `quit`) and writes stdout JSON events (`key`,
//! `devices`, `ready`, `error`).

use remotehub_core::model::MouseAction;
use remotehub_core::source::SourceEvent;
use remotehub_hal_linux::{
    EvdevTarget, LinuxEvdevReader, UinputInjector, enumerate_linux_hid_devices,
};
use serde::{Deserialize, Serialize};
use std::io::{self, BufRead, Write};
use std::sync::{Arc, Mutex};

#[derive(Debug, Deserialize)]
#[serde(tag = "cmd", rename_all = "snake_case")]
enum RootCmd {
    ListDevices,
    Watch {
        vendor: u16,
        product: u16,
        #[serde(default = "default_true")]
        grab: bool,
    },
    StopWatch,
    TapKeys {
        keys: Vec<String>,
    },
    SendKeys {
        keys: Vec<String>,
        down: bool,
    },
    Scroll {
        up: bool,
    },
    MouseButton {
        button: String,
        down: bool,
    },
    MoveMouse {
        dx: i32,
        dy: i32,
    },
    Quit,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Serialize)]
#[serde(tag = "event", rename_all = "snake_case")]
enum RootEvent {
    Ready { uinput_available: bool },
    Key { trigger: String, down: bool, vendor: u16, product: u16 },
    Devices { items: Vec<DeviceSummary> },
    Ok,
    Error { message: String },
}

#[derive(Debug, Serialize)]
struct DeviceSummary {
    vendor: u16,
    product: u16,
    name: String,
    transport: String,
    connected: bool,
}

fn emit(out: &Arc<Mutex<io::Stdout>>, ev: &RootEvent) {
    if let Ok(line) = serde_json::to_string(ev) {
        if let Ok(mut guard) = out.lock() {
            let _ = writeln!(guard, "{line}");
            let _ = guard.flush();
        }
    }
}

fn parse_mouse_action(name: &str) -> MouseAction {
    match name.trim().to_ascii_lowercase().as_str() {
        "right" => MouseAction::Right,
        "middle" => MouseAction::Middle,
        "left_double" => MouseAction::LeftDouble,
        _ => MouseAction::Left,
    }
}

fn main() {
    let stdout = Arc::new(Mutex::new(io::stdout()));
    let uinput = UinputInjector::new();
    let out_cb = Arc::clone(&stdout);
    let reader = LinuxEvdevReader::spawn(Vec::new(), move |ev| {
        if let SourceEvent::Key {
            trigger,
            down,
            raw_packet,
        } = ev
        {
            let (vendor, product) = raw_packet
                .as_ref()
                .map(|p| (p.vendor, p.product))
                .unwrap_or((0, 0));
            emit(
                &out_cb,
                &RootEvent::Key {
                    trigger,
                    down,
                    vendor,
                    product,
                },
            );
        }
    });

    emit(
        &stdout,
        &RootEvent::Ready {
            uinput_available: UinputInjector::is_available(),
        },
    );

    let stdin = io::stdin();
    for line in stdin.lock().lines() {
        let Ok(raw) = line else { break };
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            continue;
        }
        let cmd: RootCmd = match serde_json::from_str(trimmed) {
            Ok(c) => c,
            Err(e) => {
                emit(
                    &stdout,
                    &RootEvent::Error {
                        message: format!("invalid command: {e}"),
                    },
                );
                continue;
            }
        };
        let res = match cmd {
            RootCmd::ListDevices => {
                let items = enumerate_linux_hid_devices()
                    .into_iter()
                    .map(|d| DeviceSummary {
                        vendor: d.vendor,
                        product: d.product,
                        name: d.name,
                        transport: d.transport,
                        connected: d.exclusive_ready,
                    })
                    .collect();
                emit(&stdout, &RootEvent::Devices { items });
                continue;
            }
            RootCmd::Watch {
                vendor,
                product,
                grab,
            } => {
                reader.set_targets(vec![EvdevTarget {
                    vendor,
                    product,
                    grab_exclusive: grab,
                }]);
                Ok(())
            }
            RootCmd::StopWatch => {
                reader.set_targets(Vec::new());
                Ok(())
            }
            RootCmd::TapKeys { keys } => uinput.tap_keys(&keys),
            RootCmd::SendKeys { keys, down } => uinput.send_keys(&keys, down),
            RootCmd::Scroll { up } => uinput.scroll(up),
            RootCmd::MouseButton { button, down } => {
                uinput.mouse_button(parse_mouse_action(&button), down)
            }
            RootCmd::MoveMouse { dx, dy } => uinput.move_rel(dx, dy),
            RootCmd::Quit => break,
        };
        match res {
            Ok(()) => emit(&stdout, &RootEvent::Ok),
            Err(message) => emit(&stdout, &RootEvent::Error { message }),
        }
    }
}
