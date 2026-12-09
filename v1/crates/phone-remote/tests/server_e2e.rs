//! 端到端：真实 TCP + WebSocket 连接到服务，按手机端的消息顺序走一遍，核对平台层收到的事件。

use serde_json::{Value, json};
use remotehub_phone_remote::config::DesktopConfig;
use remotehub_phone_remote::input::{Platform, RecordingPlatform};
use remotehub_phone_remote::voice::NullVoiceSink;
use remotehub_phone_remote::ws::{self, WsFrame};
use remotehub_phone_remote::{Server, VoiceSink};
use std::io::{Read, Write};
use std::net::TcpStream;
use std::sync::Arc;
use std::time::{Duration, Instant};

const TOKEN: &str = "0123456789abcdef";

struct Client {
    stream: TcpStream,
}

impl Client {
    fn connect(port: u16) -> Self {
        let mut stream = TcpStream::connect(("127.0.0.1", port)).unwrap();
        stream.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        let req = format!(
            "GET / HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\
             Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
        );
        stream.write_all(req.as_bytes()).unwrap();
        let mut buf = Vec::new();
        let mut byte = [0u8; 1];
        while !buf.ends_with(b"\r\n\r\n") {
            stream.read_exact(&mut byte).unwrap();
            buf.push(byte[0]);
        }
        let head = String::from_utf8_lossy(&buf);
        assert!(head.starts_with("HTTP/1.1 101"), "{head}");
        assert!(head.contains("s3pPLMBiTxaQ9kYGzzhZRbK+xOo="));
        Self { stream }
    }

    fn send(&mut self, v: Value) {
        let payload = v.to_string().into_bytes();
        let mask = [0x11u8, 0x22, 0x33, 0x44];
        let mut frame = vec![0x81u8];
        let len = payload.len();
        if len <= 125 {
            frame.push(0x80 | len as u8);
        } else if len <= u16::MAX as usize {
            frame.push(0x80 | 126);
            frame.extend_from_slice(&(len as u16).to_be_bytes());
        } else {
            frame.push(0x80 | 127);
            frame.extend_from_slice(&(len as u64).to_be_bytes());
        }
        frame.extend_from_slice(&mask);
        frame.extend(payload.iter().enumerate().map(|(i, b)| b ^ mask[i & 3]));
        self.stream.write_all(&frame).unwrap();
    }

    fn recv(&mut self) -> Value {
        match ws::read_ws_frame(&mut self.stream).unwrap() {
            WsFrame::Text(t) => serde_json::from_str(&t).unwrap(),
            other => panic!("unexpected frame {other:?}"),
        }
    }

    fn recv_type(&mut self, kind: &str) -> Value {
        loop {
            let v = self.recv();
            if v["type"] == kind {
                return v;
            }
        }
    }

    fn closed(&mut self) -> bool {
        match ws::read_ws_frame(&mut self.stream) {
            Ok(WsFrame::Close) | Err(_) => true,
            Ok(WsFrame::Text(_)) => self.closed(),
            _ => false,
        }
    }

    fn pair(port: u16) -> Self {
        Self::pair_with(port, &[])
    }

    fn pair_with(port: u16, features: &[&str]) -> Self {
        let mut c = Self::connect(port);
        let hello = c.recv();
        assert_eq!(hello["type"], "hello");
        c.send(json!({ "v": 2, "type": "client_hello", "id": "h1", "data": { "protocol": 2, "client": "ios", "token": TOKEN, "features": features } }));
        let ack = c.recv();
        assert_eq!(ack["type"], "ack", "{ack}");
        assert_eq!(ack["id"], "h1");
        c
    }
}

fn start() -> (Server, Arc<RecordingPlatform>, u16) {
    start_with_voice(Arc::new(NullVoiceSink))
}

fn start_with_voice(voice: Arc<dyn VoiceSink>) -> (Server, Arc<RecordingPlatform>, u16) {
    let platform = Arc::new(RecordingPlatform::new("macos"));
    let mut cfg = DesktopConfig {
        token: TOKEN.to_string(),
        preferred_port: 0,
        ..Default::default()
    };
    cfg.add_app("Calculator", "/System/Applications/Calculator.app").unwrap();
    let server = Server::with_bind_host(
        cfg,
        None,
        "9.9.9",
        "127.0.0.1",
        platform.clone() as Arc<dyn Platform>,
        voice,
    );
    let status = server.start().unwrap();
    (server, platform, status.port)
}

fn wait_for(platform: &RecordingPlatform, needle: &str) -> Vec<String> {
    let deadline = Instant::now() + Duration::from_secs(3);
    loop {
        let calls = platform.calls.lock().unwrap().clone();
        if calls.iter().any(|c| c == needle) || Instant::now() > deadline {
            return calls;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
}

#[test]
fn hello_declares_capabilities_and_apps_without_paths() {
    let (_server, _p, port) = start();
    let mut c = Client::connect(port);
    let hello = c.recv();
    assert_eq!(hello["v"], 2);
    let d = &hello["data"];
    assert_eq!(d["protocol"], 2);
    assert_eq!(d["os"], "macos");
    assert_eq!(d["version"], "9.9.9");
    assert_eq!(d["auth_required"], true);
    let caps: Vec<&str> = d["caps"].as_array().unwrap().iter().map(|c| c.as_str().unwrap()).collect();
    for cap in ["keyboard", "mouse", "text", "shortcut", "media", "actions", "launch_app", "clipboard", "mode_sync"] {
        assert!(caps.contains(&cap), "missing {cap}");
    }
    assert!(!caps.contains(&"voice"), "没有虚拟声卡时不能声明 voice");
    assert_eq!(d["apps"][0]["name"], "Calculator");
    assert!(d["apps"][0].get("path").is_none(), "路径永不下发");
}

#[test]
fn wrong_token_is_rejected_and_connection_closed() {
    let (_server, p, port) = start();
    let mut c = Client::connect(port);
    c.recv();
    c.send(json!({ "v": 2, "type": "keyboard", "data": { "key": "a" } }));
    let e = c.recv();
    assert_eq!(e["data"]["code"], "AUTH_FAILED", "未配对的输入被拒绝");
    c.send(json!({ "v": 2, "type": "ping", "data": { "t": 5 } }));
    assert_eq!(c.recv()["data"]["t"], 5, "未配对也回 pong");
    c.send(json!({ "v": 2, "type": "client_hello", "id": "h", "data": { "token": "ffffffffffffffff" } }));
    let e = c.recv();
    assert_eq!(e["type"], "error");
    assert_eq!(e["data"]["code"], "AUTH_FAILED");
    assert!(c.closed());
    assert!(p.take().is_empty(), "鉴权失败不能产生任何输入");
}

#[test]
fn keyboard_mouse_and_shortcuts_reach_platform_in_order() {
    let (_server, p, port) = start();
    let mut c = Client::pair(port);
    c.send(json!({ "v": 2, "type": "shortcut", "data": { "keys": ["win", "c"] } }));
    c.send(json!({ "v": 2, "type": "mouse_down", "data": { "button": "left" } }));
    c.send(json!({ "v": 2, "type": "mouse_move", "data": { "dx": 12, "dy": -4 } }));
    c.send(json!({ "v": 2, "type": "mouse_up", "data": { "button": "left" } }));
    c.send(json!({ "v": 2, "type": "mouse_wheel", "data": { "dx": 0, "dy": -3 } }));
    c.send(json!({ "v": 2, "type": "action", "data": { "name": "undo" } }));
    c.send(json!({ "type": "mouse", "data": { "action": "move", "dx": 1, "dy": 1 } }));
    let calls = wait_for(&p, "move 1 1 None");
    assert_eq!(
        calls,
        vec![
            "key cmd down [cmd]",
            "key c down [cmd]",
            "key c up [cmd]",
            "key cmd up []",
            "button Left down 1",
            "move 12 -4 Some(Left)",
            "button Left up 1",
            "scroll 0 -3",
            "key cmd down [cmd]",
            "key z down [cmd]",
            "key z up [cmd]",
            "key cmd up []",
            "move 1 1 None",
        ]
    );
}

#[test]
fn disconnect_mid_drag_releases_button_and_held_modifier() {
    let (_server, p, port) = start();
    {
        let mut c = Client::pair(port);
        c.send(json!({ "v": 2, "type": "keyboard", "data": { "key": "command", "action": "down" } }));
        c.send(json!({ "v": 2, "type": "mouse_down", "data": { "button": "left" } }));
        wait_for(&p, "button Left down 1");
    }
    let calls = wait_for(&p, "key cmd up []");
    let tail: Vec<&str> = calls.iter().rev().take(2).rev().map(String::as_str).collect();
    assert_eq!(tail, vec!["button Left up 1", "key cmd up []"]);
}

#[test]
fn launch_app_only_accepts_whitelisted_ids() {
    let (server, p, port) = start();
    let app_id = server.config().apps[0].id.clone();
    let mut c = Client::pair(port);
    c.send(json!({ "v": 2, "type": "launch_app", "id": "l1", "data": { "app_id": app_id } }));
    let ok = c.recv_type("ack");
    assert_eq!(ok["id"], "l1");
    c.send(json!({ "v": 2, "type": "launch_app", "id": "l2", "data": { "app_id": "/bin/sh" } }));
    let e = c.recv_type("error");
    assert_eq!(e["id"], "l2");
    assert_eq!(e["data"]["code"], "APP_NOT_ALLOWED");
    assert!(p.take().contains(&"open /System/Applications/Calculator.app".to_string()));
    c.send(json!({ "v": 2, "type": "list_apps", "id": "la" }));
    let list = c.recv_type("list_apps");
    assert_eq!(list["data"]["apps"][0]["id"], app_id);
}

#[test]
fn app_icons_are_served_by_whitelisted_id_and_cached() {
    let (server, p, port) = start();
    let calc = server.config().apps[0].id.clone();
    server.update_config(|cfg| cfg.add_app("Notes", "/Applications/Notes.app").map(|_| ())).unwrap();
    let notes = server.config().apps[1].id.clone();
    let mut c = Client::connect(port);
    let hello = c.recv();
    assert!(hello["data"]["caps"].as_array().unwrap().iter().any(|v| v == "app_icons"));
    c.send(json!({ "v": 2, "type": "client_hello", "id": "h", "data": { "token": TOKEN } }));
    c.recv();
    for _ in 0..2 {
        c.send(json!({ "v": 2, "type": "app_icon", "id": "i1", "data": { "app_id": calc } }));
        let r = c.recv_type("app_icon");
        assert_eq!(r["id"], "i1");
        assert_eq!(r["data"]["app_id"], calc.as_str());
        assert_eq!(ws::base64_decode(r["data"]["png"].as_str().unwrap()).unwrap(), b"\x89PNG-fake");
    }
    c.send(json!({ "v": 2, "type": "app_icon", "id": "i2", "data": { "app_id": notes } }));
    assert_eq!(c.recv_type("error")["data"]["code"], "UNSUPPORTED");
    c.send(json!({ "v": 2, "type": "app_icon", "id": "i3", "data": { "app_id": "../../etc" } }));
    assert_eq!(c.recv_type("error")["data"]["code"], "APP_NOT_ALLOWED");
    let icon_calls = p.take().iter().filter(|c| c.starts_with("icon ")).count();
    assert_eq!(icon_calls, 2, "同一路径只取一次图标");
}

#[test]
fn common_window_and_shortcut_actions() {
    let (_server, p, port) = start();
    let mut c = Client::connect(port);
    let hello = c.recv();
    let caps: Vec<&str> = hello["data"]["caps"].as_array().unwrap().iter().map(|v| v.as_str().unwrap()).collect();
    for cap in ["common_actions", "window_ops", "mac_shortcuts"] {
        assert!(caps.contains(&cap), "缺 {cap}");
    }
    let names = hello["data"]["common_actions"].as_array().unwrap();
    assert!(names.iter().any(|n| n == "space_left"), "macOS 列出切桌面");
    assert!(!names.iter().any(|n| n == "task_manager"), "macOS 不列 Windows 任务管理器");
    c.send(json!({ "v": 2, "type": "client_hello", "id": "h", "data": { "token": TOKEN } }));
    c.recv();
    c.send(json!({ "v": 2, "type": "common", "data": { "name": "show_desktop" } }));
    c.send(json!({ "v": 2, "type": "window", "data": { "op": "minimize" } }));
    c.send(json!({ "v": 2, "type": "list_shortcuts", "id": "ls" }));
    let list = c.recv_type("list_shortcuts");
    assert_eq!(list["data"]["names"][1], "开会模式");
    c.send(json!({ "v": 2, "type": "run_shortcut", "id": "r1", "data": { "name": "开会模式" } }));
    assert_eq!(c.recv_type("ack")["id"], "r1");
    c.send(json!({ "v": 2, "type": "run_shortcut", "id": "r2", "data": { "name": "不存在" } }));
    assert_eq!(c.recv_type("error")["data"]["code"], "LAUNCH_FAILED");
    c.send(json!({ "v": 2, "type": "common", "id": "x", "data": { "name": "task_manager" } }));
    assert_eq!(c.recv_type("error")["data"]["code"], "UNSUPPORTED", "Mac 上点 Windows 专属动作给出明确错误");
    let calls = wait_for(&p, "shortcut 开会模式");
    assert!(calls.contains(&"symbolic show_desktop".to_string()));
    assert!(calls.contains(&"window Minimize".to_string()));
}

#[test]
fn missing_input_permission_is_reported_to_the_phone() {
    use std::sync::atomic::Ordering;
    let (_server, p, port) = start();
    p.input_denied.store(true, Ordering::SeqCst);
    let mut c = Client::connect(port);
    assert_eq!(c.recv()["data"]["input_allowed"], false, "hello 里告诉手机没权限");
    c.send(json!({ "v": 2, "type": "client_hello", "id": "h", "data": { "token": TOKEN } }));
    c.recv_type("ack");
    c.send(json!({ "v": 2, "type": "keyboard", "data": { "key": "a" } }));
    assert_eq!(c.recv_type("event")["data"]["name"], "input_blocked", "按了没权限的键要提醒");
    p.input_denied.store(false, Ordering::SeqCst);
    std::thread::sleep(Duration::from_millis(1100));
    c.send(json!({ "v": 2, "type": "keyboard", "data": { "key": "a" } }));
    assert_eq!(c.recv_type("event")["data"]["name"], "input_allowed", "授权后告诉手机恢复了");
}

#[test]
fn act_runs_remotehub_actions_and_guards_paths() {
    let (_server, p, port) = start();
    let mut c = Client::connect(port);
    let hello = c.recv();
    assert!(hello["data"]["caps"].as_array().unwrap().iter().any(|v| v == "act"), "声明 act 能力");
    c.send(json!({ "v": 2, "type": "client_hello", "id": "h", "data": { "token": TOKEN } }));
    c.recv_type("ack");
    // 动作原样交给后端
    c.send(json!({ "v": 2, "type": "act", "id": "a1", "data": { "kind": "common", "target": "copy" } }));
    assert_eq!(c.recv_type("ack")["id"], "a1");
    c.send(json!({ "v": 2, "type": "act", "data": { "kind": "shortcut", "keys": ["cmd", "shift", "4"] } }));
    c.send(json!({ "v": 2, "type": "act", "id": "a2", "data": { "kind": "close_window" } }));
    assert_eq!(c.recv_type("ack")["id"], "a2");
    // 打开程序：手机只给 id，路径由电脑端按白名单换出来
    let apps = hello["data"]["apps"].as_array().unwrap();
    let id = apps[0]["id"].as_str().unwrap().to_string();
    c.send(json!({ "v": 2, "type": "act", "id": "a3", "data": { "kind": "toggle_app", "target": id } }));
    assert_eq!(c.recv_type("ack")["id"], "a3");
    // 不在白名单的 id、手机直接给路径、手机上没有的动作种类：都不收
    c.send(json!({ "v": 2, "type": "act", "id": "b1", "data": { "kind": "toggle_app", "target": "/Applications/Terminal.app" } }));
    assert_eq!(c.recv_type("error")["data"]["code"], "APP_NOT_ALLOWED");
    c.send(json!({ "v": 2, "type": "act", "id": "b2", "data": { "kind": "file", "target": "/etc/passwd" } }));
    assert_eq!(c.recv_type("error")["data"]["code"], "APP_NOT_ALLOWED", "手机给的路径不认，只认电脑端记下的编号");
    c.send(json!({ "v": 2, "type": "act", "id": "b3", "data": { "kind": "text", "text": "rm -rf", "enter": true } }));
    assert_eq!(c.recv_type("error")["data"]["code"], "UNSUPPORTED");
    let calls = wait_for(&p, r#"act {"kind":"toggle_app","target":"/System/Applications/Calculator.app"}"#);
    assert!(calls.contains(&r#"act {"kind":"common","target":"copy"}"#.to_string()), "{calls:?}");
    assert!(calls.contains(&r#"act {"keys":["cmd","shift","4"],"kind":"shortcut"}"#.to_string()), "{calls:?}");
    assert!(calls.contains(&r#"act {"kind":"close_window"}"#.to_string()), "{calls:?}");
    assert!(!calls.iter().any(|l| l.contains("passwd") || l.contains("Terminal") || l.contains("rm -rf")), "{calls:?}");
}

#[test]
fn clipboard_and_text_round_trip() {
    let (_server, p, port) = start();
    let mut c = Client::pair(port);
    c.send(json!({ "v": 2, "type": "clipboard_push", "data": { "text": "手机→电脑" } }));
    c.send(json!({ "v": 2, "type": "clipboard_pull", "id": "c1", "data": {} }));
    let data = c.recv_type("clipboard_data");
    assert_eq!(data["id"], "c1");
    assert_eq!(data["data"]["text"], "手机→电脑");
    let long = "长".repeat(20_000);
    c.send(json!({ "v": 2, "type": "text", "data": { "text": long } }));
    wait_for(&p, "key cmd up []");
    let clip = p.clipboard.lock().unwrap().clone();
    assert!(clip.len() <= 32 * 1024 && clip.chars().all(|ch| ch == '长'), "截断落在字符边界");
}

#[test]
fn file_transfer_reports_unsupported() {
    let (_server, _p, port) = start();
    let mut c = Client::pair(port);
    c.send(json!({ "v": 2, "type": "file_begin", "id": "f1", "data": {} }));
    let e = c.recv_type("error");
    assert_eq!(e["data"]["code"], "UNSUPPORTED");
}

#[test]
fn phone_layout_backup_and_restore() {
    let (server, _p, port) = start();
    let mut phone = Client::pair(port);
    phone.send(json!({ "v": 2, "type": "modes_sync", "id": "m1", "data": {
        "v": 1, "app": "feishu-remote", "custom_modes": [{ "key": "custom_1", "name": "剪辑" }],
        "mode_overlays": {}, "last_mode": "custom_1", "updated_at_ms": 100, "force": false } }));
    phone.recv_type("ack");
    let summary = server.status().phone_modes.unwrap();
    assert_eq!(summary.custom_count, 1);

    // 新手机（空布局）连上来：电脑把备份推回去，而不是被空布局覆盖。
    let mut fresh = Client::pair(port);
    fresh.send(json!({ "v": 2, "type": "modes_sync", "data": {
        "v": 1, "custom_modes": [], "mode_overlays": {}, "last_mode": "standard", "updated_at_ms": 200, "force": false } }));
    let ev = fresh.recv_type("event");
    assert_eq!(ev["data"]["name"], "modes_updated");
    assert_eq!(ev["data"]["modes"]["custom_modes"][0]["name"], "剪辑");
    assert_eq!(server.status().phone_modes.unwrap().custom_count, 1);

    // 用户在手机上主动删光（force=true）：以手机为准。
    phone.send(json!({ "v": 2, "type": "modes_sync", "id": "m2", "data": {
        "v": 1, "custom_modes": [], "mode_overlays": {}, "updated_at_ms": 300, "force": true } }));
    phone.recv_type("ack");
    assert_eq!(server.status().phone_modes.unwrap().custom_count, 0);
}

fn modes(name: &str, ts: u64, force: bool) -> Value {
    json!({ "v": 1, "app": "feishu-remote", "custom_modes": [{ "key": "custom_1", "name": name }],
            "mode_overlays": {}, "last_mode": "standard", "updated_at_ms": ts, "force": force })
}

#[test]
fn configs_live_on_the_computer() {
    let (server, _p, port) = start();
    // 电脑端窗口里的编辑器：客户端类型 desktop，不算「配对过的手机」
    let mut editor = Client::connect(port);
    editor.recv();
    editor.send(json!({ "v": 2, "type": "client_hello", "id": "e", "data": { "client": "desktop", "token": TOKEN } }));
    editor.recv_type("ack");
    assert!(server.status().paired.is_empty(), "编辑器不记进配对过的手机");
    assert!(server.status().clients.is_empty(), "界面上不把编辑器算成已连接的手机");

    // 手机先连着，配置是「手机版」
    let mut phone = Client::pair(port);
    phone.send(json!({ "v": 2, "type": "modes_sync", "id": "p1", "data": modes("手机版", 100, false) }));
    phone.recv_type("ack");
    assert_eq!(editor.recv_type("event")["data"]["modes"]["custom_modes"][0]["name"], "手机版", "手机的配置推给编辑器");

    // 在电脑上改：手机立刻收到
    editor.send(json!({ "v": 2, "type": "modes_sync", "id": "e1", "data": modes("电脑改的", 200, true) }));
    editor.recv_type("ack");
    let ev = phone.recv_type("event");
    assert_eq!(ev["data"]["name"], "modes_updated");
    assert_eq!(ev["data"]["modes"]["custom_modes"][0]["name"], "电脑改的");
    assert_eq!(ev["data"]["modes"]["updated_at_ms"], 200, "带上修改时间，手机记下来");

    // 一台没跟上的手机连上来（它的配置是更早改的）：电脑把新的推给它，不被旧的盖掉
    let mut stale = Client::pair(port);
    stale.send(json!({ "v": 2, "type": "modes_sync", "id": "s1", "data": modes("旧的", 150, false) }));
    stale.recv_type("ack");
    assert_eq!(stale.recv_type("event")["data"]["modes"]["custom_modes"][0]["name"], "电脑改的");
    assert_eq!(server.status().phone_modes.unwrap().updated_at_ms, 200);

    // 另一台手机连上来，带着别处的配置，时间还更晚：照样以电脑为准（它只是来报到，不是保存）
    let mut other = Client::pair(port);
    other.send(json!({ "v": 2, "type": "modes_sync", "id": "o1", "data": modes("别的电脑上的", 9_999, false) }));
    other.recv_type("ack");
    assert_eq!(other.recv_type("event")["data"]["modes"]["custom_modes"][0]["name"], "电脑改的");
    assert_eq!(server.status().phone_modes.unwrap().updated_at_ms, 200, "电脑上的没被冲掉");

    // 连着这台电脑时在手机上保存：收下，编辑器跟着变
    phone.send(json!({ "v": 2, "type": "modes_sync", "id": "p2", "data": modes("手机又改", 300, true) }));
    phone.recv_type("ack");
    assert_eq!(editor.recv_type("event")["data"]["modes"]["custom_modes"][0]["name"], "手机又改");
}

#[test]
fn regenerating_token_disconnects_paired_phones() {
    let (server, _p, port) = start();
    let mut c = Client::pair(port);
    let old = server.status().token;
    server.regenerate_token();
    assert_ne!(server.status().token, old);
    assert!(c.closed());
    let mut again = Client::connect(port);
    again.recv();
    again.send(json!({ "v": 2, "type": "client_hello", "data": { "token": TOKEN } }));
    assert_eq!(again.recv()["data"]["code"], "AUTH_FAILED");
}

#[test]
fn kicked_phone_input_is_ignored_while_connection_drains() {
    let (server, p, port) = start();
    let mut c = Client::pair(port);
    server.regenerate_token();
    // 服务端只关了发送方向，手机这边仍能写；写进来的指令必须一条都不执行。
    c.send(json!({ "v": 2, "type": "mouse_move", "data": { "dx": 5, "dy": 5 } }));
    c.send(json!({ "v": 2, "type": "shortcut", "data": { "keys": ["cmd", "q"] } }));
    std::thread::sleep(Duration::from_millis(600));
    let calls = p.calls.lock().unwrap().clone();
    assert!(calls.is_empty(), "被踢后的指令不应执行: {calls:?}");
    assert!(c.closed());
}

#[test]
fn rejects_fifth_connection() {
    let (_server, _p, port) = start();
    let _keep: Vec<Client> = (0..4).map(|_| Client::pair(port)).collect();
    let mut extra = Client::connect(port);
    let e = extra.recv();
    assert_eq!(e["data"]["code"], "SERVER_BUSY");
}

#[test]
fn status_reports_connected_clients_and_pair_uri() {
    let (server, _p, port) = start();
    let _c = Client::pair(port);
    let st = server.status();
    assert!(st.running);
    assert_eq!(st.port, port);
    assert!(st.pair_uri.starts_with("squirrelremote://"));
    assert!(st.pair_uri.ends_with(&format!(":{port}?token={TOKEN}")));
    assert!(st.qr_svg.starts_with("<svg"));
    assert_eq!(st.clients.len(), 1);
    assert_eq!(st.clients[0].client_kind, "ios");
    assert_eq!(st.paired[0].client_kind, "ios");
}

struct ReadySink {
    log: std::sync::Mutex<Vec<String>>,
}

impl VoiceSink for ReadySink {
    fn is_ready(&self) -> bool {
        true
    }
    fn start(&self) -> Result<(), String> {
        self.log.lock().unwrap().push("start".into());
        Ok(())
    }
    fn push_pcm16k(&self, pcm: &[u8]) {
        self.log.lock().unwrap().push(format!("pcm {}", pcm.len()));
    }
    fn end(&self) {
        self.log.lock().unwrap().push("end".into());
    }
}

#[test]
fn voice_session_streams_pcm_and_ignores_stale_sessions() {
    let sink = Arc::new(ReadySink { log: Default::default() });
    let (_server, _p, port) = start_with_voice(sink.clone());
    let mut c = Client::connect(port);
    let hello = c.recv();
    assert!(hello["data"]["caps"].as_array().unwrap().iter().any(|v| v == "voice"));
    c.send(json!({ "v": 2, "type": "client_hello", "id": "h", "data": { "token": TOKEN, "client": "android" } }));
    c.recv();
    let pcm = ws::base64_encode(&[0u8; 640]);
    c.send(json!({ "v": 2, "type": "voice_down", "data": { "session": "s1", "format": { "sample_rate": 16000, "channels": 1, "sampwidth": 2 } } }));
    c.send(json!({ "v": 2, "type": "audio_chunk", "data": { "session": "s1", "bytes": pcm } }));
    c.send(json!({ "v": 2, "type": "audio_chunk", "data": { "session": "old", "bytes": pcm } }));
    c.send(json!({ "v": 2, "type": "voice_up", "data": { "session": "s1" } }));
    c.send(json!({ "v": 2, "type": "ping", "id": "p", "data": {} }));
    c.recv_type("pong");
    let deadline = Instant::now() + Duration::from_secs(3);
    while sink.log.lock().unwrap().len() < 3 && Instant::now() < deadline {
        std::thread::sleep(Duration::from_millis(10));
    }
    assert_eq!(*sink.log.lock().unwrap(), vec!["start", "pcm 640", "end"]);
}

#[test]
fn stop_notifies_clients_and_frees_port() {
    let (server, _p, port) = start();
    let mut c = Client::pair(port);
    server.stop();
    let ev = c.recv();
    assert_eq!(ev["data"]["name"], "server_closing");
    assert!(!server.is_running());
    assert!(std::net::TcpListener::bind(("127.0.0.1", port)).is_ok(), "停止后端口应释放");
}

fn layout(name: &str) -> remotehub_phone_remote::config::PhoneModesBundle {
    remotehub_phone_remote::config::parse_layout_file(&format!(
        r#"{{"v":1,"custom_modes":[{{"key":"custom_1","name":"{name}","components":[{{"type":"touchpad"}}]}}]}}"#
    ))
    .unwrap()
}

fn sync_upload() -> Value {
    json!({ "v": 2, "type": "modes_sync", "id": "m", "data": {
        "v": 1, "custom_modes": [{ "key": "custom_1", "name": "我的", "components": [{ "type": "touchpad" }] }],
        "mode_overlays": {}, "updated_at_ms": 1, "force": false } })
}

#[test]
fn imported_layouts_wait_for_a_phone_that_understands_them() {
    let (server, _p, port) = start();
    assert_eq!(server.import_layouts(layout("剪辑")), 0, "没有手机连着，先存着");
    assert_eq!(server.status().pending_import, 1);

    // 老版本手机：不声明 modes_import，不给它发，面板继续等。
    let mut old = Client::pair(port);
    old.send(sync_upload());
    assert_eq!(old.recv()["type"], "ack");
    old.send(json!({ "v": 2, "type": "ping", "data": { "t": 1 } }));
    assert_eq!(old.recv()["type"], "pong", "老手机只收到 ack 和 pong，没有导入事件");
    assert_eq!(server.status().pending_import, 1);

    // 新版本手机：连上后第一次同步布局时收到导入事件，电脑上随即清空。
    let mut new = Client::pair_with(port, &["modes_import"]);
    new.send(sync_upload());
    assert_eq!(new.recv()["type"], "ack");
    let ev = new.recv();
    assert_eq!(ev["data"]["name"], "modes_import");
    assert_eq!(ev["data"]["count"], 1);
    assert_eq!(ev["data"]["modes"]["custom_modes"][0]["name"], "剪辑");
    assert_eq!(server.status().pending_import, 0);

    // 再同步一次不会重复送。
    new.send(sync_upload());
    assert_eq!(new.recv()["type"], "ack");
    new.send(json!({ "v": 2, "type": "ping", "data": { "t": 2 } }));
    assert_eq!(new.recv()["type"], "pong");
}

#[test]
fn import_reaches_an_already_connected_phone_immediately() {
    let (server, _p, port) = start();
    let mut phone = Client::pair_with(port, &["modes_import"]);
    std::thread::sleep(Duration::from_millis(100));
    assert_eq!(server.import_layouts(layout("PPT 大字")), 1);
    let ev = phone.recv_type("event");
    assert_eq!(ev["data"]["name"], "modes_import");
    assert_eq!(server.status().pending_import, 0);
}

struct RecordingVoiceSink {
    log: std::sync::Mutex<Vec<String>>,
}

impl RecordingVoiceSink {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            log: std::sync::Mutex::new(Vec::new()),
        })
    }

    fn wait_for(&self, needle: &str, timeout: Duration) -> Vec<String> {
        let deadline = Instant::now() + timeout;
        loop {
            let snap = self.log.lock().unwrap().clone();
            if snap.iter().any(|s| s == needle) || Instant::now() >= deadline {
                return snap;
            }
            std::thread::sleep(Duration::from_millis(15));
        }
    }
}

impl VoiceSink for RecordingVoiceSink {
    fn is_ready(&self) -> bool {
        true
    }
    fn start(&self) -> Result<(), String> {
        self.log.lock().unwrap().push("start".into());
        Ok(())
    }
    fn push_pcm16k(&self, pcm: &[u8]) {
        self.log.lock().unwrap().push(format!("pcm {}", pcm.len()));
    }
    fn end(&self) {
        self.log.lock().unwrap().push("end".into());
    }
}

#[test]
fn voice_idle_half_open_watchdog_ends_session_and_restores_mic() {
    let sink = RecordingVoiceSink::new();
    let (server, _p, port) = start_with_voice(sink.clone());
    server.set_voice_limits_for_test(Duration::from_secs(5), Duration::from_millis(150), 1024 * 1024);

    let mut c = Client::pair(port);
    c.send(json!({
        "v": 2,
        "type": "voice_down",
        "data": { "session": "s_idle", "format": { "sample_rate": 16000, "channels": 1 } }
    }));
    // Keep TCP connection open without sending audio_chunk or voice_up (simulates network drop / half-open).
    let log = sink.wait_for("end", Duration::from_secs(2));
    assert_eq!(log, vec!["start", "end"]);
}

#[test]
fn voice_byte_cap_ends_session_instead_of_leaking_virtual_mic() {
    let sink = RecordingVoiceSink::new();
    let (server, _p, port) = start_with_voice(sink.clone());
    server.set_voice_limits_for_test(Duration::from_secs(10), Duration::from_secs(5), 500);

    let mut c = Client::pair(port);
    let chunk = ws::base64_encode(&[0u8; 320]);
    c.send(json!({
        "v": 2,
        "type": "voice_down",
        "data": { "session": "s_cap", "format": { "sample_rate": 16000, "channels": 1 } }
    }));
    c.send(json!({ "v": 2, "type": "audio_chunk", "data": { "session": "s_cap", "bytes": chunk } }));
    // Second 320-byte chunk pushes total to 640 > 500 bytes -> must auto-end immediately.
    c.send(json!({ "v": 2, "type": "audio_chunk", "data": { "session": "s_cap", "bytes": chunk } }));
    let log = sink.wait_for("end", Duration::from_secs(2));
    assert_eq!(log, vec!["start", "pcm 320", "end"]);
}

#[test]
fn disabling_voice_mid_session_stops_active_take_and_blocks_existing_connection() {
    let sink = RecordingVoiceSink::new();
    let (server, _p, port) = start_with_voice(sink.clone());
    server.set_voice_limits_for_test(Duration::from_secs(10), Duration::from_secs(5), 1024 * 1024);

    let mut c = Client::pair(port);
    let chunk = ws::base64_encode(&[0u8; 160]);
    c.send(json!({
        "v": 2,
        "type": "voice_down",
        "data": { "session": "s_live", "format": { "sample_rate": 16000, "channels": 1 } }
    }));
    c.send(json!({ "v": 2, "type": "audio_chunk", "data": { "session": "s_live", "bytes": chunk } }));
    assert!(sink.wait_for("pcm 160", Duration::from_secs(2)).contains(&"pcm 160".to_string()));

    // User toggles off "Allow phone hold-to-talk" on desktop while phone is still connected.
    server.update_config(|cfg| cfg.voice_enabled = false);
    let log = sink.wait_for("end", Duration::from_secs(2));
    assert_eq!(log, vec!["start", "pcm 160", "end"]);

    // Existing socket trying to start a new voice session or push audio must be ignored.
    c.send(json!({
        "v": 2,
        "type": "voice_down",
        "data": { "session": "s_after", "format": { "sample_rate": 16000, "channels": 1 } }
    }));
    c.send(json!({ "v": 2, "type": "audio_chunk", "data": { "session": "s_after", "bytes": chunk } }));
    c.send(json!({ "v": 2, "type": "ping", "data": { "t": 9 } }));
    assert_eq!(c.recv_type("pong")["data"]["t"], 9);
    std::thread::sleep(Duration::from_millis(80));
    assert_eq!(*sink.log.lock().unwrap(), vec!["start", "pcm 160", "end"]);
}

#[test]
fn voice_max_duration_watchdog_and_server_stop_both_end_session() {
    let sink = RecordingVoiceSink::new();
    let (server, _p, port) = start_with_voice(sink.clone());
    server.set_voice_limits_for_test(Duration::from_millis(160), Duration::from_secs(5), 1024 * 1024);

    let mut c = Client::pair(port);
    let chunk = ws::base64_encode(&[0u8; 64]);
    c.send(json!({
        "v": 2,
        "type": "voice_down",
        "data": { "session": "s_dur", "format": { "sample_rate": 16000, "channels": 1 } }
    }));
    // Keep sending audio chunks so idle timer keeps resetting, but total duration still trips at 160 ms.
    for _ in 0..8 {
        c.send(json!({ "v": 2, "type": "audio_chunk", "data": { "session": "s_dur", "bytes": chunk } }));
        std::thread::sleep(Duration::from_millis(35));
    }
    let log = sink.wait_for("end", Duration::from_secs(2));
    assert!(log.first().map(String::as_str) == Some("start"), "{log:?}");
    assert!(log.last().map(String::as_str) == Some("end"), "{log:?}");

    // Also verify server.stop() cleanly calls voice.end() for an active session.
    server.set_voice_limits_for_test(Duration::from_secs(10), Duration::from_secs(5), 1024 * 1024);
    c.send(json!({
        "v": 2,
        "type": "voice_down",
        "data": { "session": "s_stop", "format": { "sample_rate": 16000, "channels": 1 } }
    }));
    let before = sink.log.lock().unwrap().iter().filter(|s| s.as_str() == "start").count();
    let deadline = Instant::now() + Duration::from_secs(2);
    while sink.log.lock().unwrap().iter().filter(|s| s.as_str() == "start").count() <= before
        && Instant::now() < deadline
    {
        std::thread::sleep(Duration::from_millis(10));
    }
    server.stop();
    let starts = sink.log.lock().unwrap().iter().filter(|s| s.as_str() == "start").count();
    let ends = sink.log.lock().unwrap().iter().filter(|s| s.as_str() == "end").count();
    assert_eq!(starts, ends, "every voice start must have a matching end");
}

#[test]
fn pre_handshake_connection_cap_rejects_unauthenticated_tcp_flood() {
    let (_server, _p, port) = start();
    // Open MAX_CONCURRENT_HANDLERS raw TCP sockets without sending HTTP upgrade headers.
    let mut held = Vec::new();
    for _ in 0..remotehub_phone_remote::server::MAX_CONCURRENT_HANDLERS {
        held.push(TcpStream::connect(("127.0.0.1", port)).unwrap());
    }
    std::thread::sleep(Duration::from_millis(120));
    // Next raw TCP socket should be immediately closed by the accept loop instead of spawning unbounded threads.
    let mut extra = TcpStream::connect(("127.0.0.1", port)).unwrap();
    extra.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
    let mut buf = [0u8; 16];
    let n = extra.read(&mut buf).unwrap_or(0);
    assert_eq!(n, 0, "excess pre-handshake connection must be closed immediately");
    drop(held);
}
