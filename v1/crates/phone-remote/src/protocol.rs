//! 协议 v2 常量与信封工具。契约见仓库根 `docs/protocol.md`，必须与 `client/src/core/protocol.js` 一致。

use serde_json::{Value, json};

pub const PROTOCOL_VERSION: u32 = 2;

/// 可打开项图标的边长（像素）。手机键帽约 40pt，3 倍屏下 96px 足够清晰。
pub const APP_ICON_SIZE: u32 = 96;

/// 配对二维码 scheme。旧值 `wekey` 已弃用，客户端仍兼容解析，这里只生成新值。
pub const PAIR_SCHEME: &str = "squirrelremote";

pub mod msg {
    pub const HELLO: &str = "hello";
    pub const CLIENT_HELLO: &str = "client_hello";
    pub const ACK: &str = "ack";
    pub const ERROR: &str = "error";
    pub const PING: &str = "ping";
    pub const PONG: &str = "pong";
    pub const EVENT: &str = "event";

    pub const KEYBOARD: &str = "keyboard";
    pub const MOUSE_MOVE: &str = "mouse_move";
    pub const MOUSE_CLICK: &str = "mouse_click";
    pub const MOUSE_DOWN: &str = "mouse_down";
    pub const MOUSE_UP: &str = "mouse_up";
    pub const MOUSE_WHEEL: &str = "mouse_wheel";
    pub const MOUSE_LEGACY: &str = "mouse";
    pub const TEXT: &str = "text";

    pub const SHORTCUT: &str = "shortcut";
    pub const MEDIA: &str = "media";
    pub const ACTION: &str = "action";
    pub const LAUNCH_APP: &str = "launch_app";
    pub const LIST_APPS: &str = "list_apps";
    pub const APP_ICON: &str = "app_icon";

    pub const VOICE_DOWN: &str = "voice_down";
    pub const VOICE_UP: &str = "voice_up";
    pub const AUDIO_CHUNK: &str = "audio_chunk";

    pub const CLIPBOARD_PUSH: &str = "clipboard_push";
    pub const CLIPBOARD_PULL: &str = "clipboard_pull";
    pub const CLIPBOARD_DATA: &str = "clipboard_data";

    pub const MODES_SYNC: &str = "modes_sync";

    /// 整个动作（10RemoteHub 的 Action JSON）原样发来，由 10RemoteHub 的后端执行。
    pub const ACT: &str = "act";
    pub const COMMON: &str = "common";
    pub const WINDOW: &str = "window";
    pub const LIST_SHORTCUTS: &str = "list_shortcuts";
    pub const RUN_SHORTCUT: &str = "run_shortcut";

    pub const FILE_BEGIN: &str = "file_begin";
    pub const FILE_CHUNK: &str = "file_chunk";
    pub const FILE_END: &str = "file_end";
}

pub mod err {
    pub const AUTH_FAILED: &str = "AUTH_FAILED";
    pub const UNSUPPORTED: &str = "UNSUPPORTED";
    pub const BAD_REQUEST: &str = "BAD_REQUEST";
    pub const APP_NOT_ALLOWED: &str = "APP_NOT_ALLOWED";
    pub const LAUNCH_FAILED: &str = "LAUNCH_FAILED";
    pub const INTERNAL: &str = "INTERNAL";
    pub const SERVER_BUSY: &str = "SERVER_BUSY";
}

pub fn envelope(kind: &str, data: Value, id: Option<&str>) -> Value {
    match id {
        Some(id) if !id.is_empty() => json!({ "v": PROTOCOL_VERSION, "type": kind, "id": id, "data": data }),
        _ => json!({ "v": PROTOCOL_VERSION, "type": kind, "data": data }),
    }
}

pub fn ack(id: Option<&str>) -> Value {
    envelope(msg::ACK, json!({ "ok": true }), id)
}

pub fn error(code: &str, message: &str, id: Option<&str>) -> Value {
    envelope(msg::ERROR, json!({ "code": code, "msg": message }), id)
}

pub fn pong(t: Option<&Value>) -> Value {
    match t {
        Some(ts) => envelope(msg::PONG, json!({ "t": ts }), None),
        None => envelope(msg::PONG, json!({}), None),
    }
}

pub fn event(name: &str, extra: Value) -> Value {
    let mut obj = match extra {
        Value::Object(map) => map,
        _ => serde_json::Map::new(),
    };
    obj.insert("name".to_string(), Value::String(name.to_string()));
    envelope(msg::EVENT, Value::Object(obj), None)
}

pub fn pair_uri(ip: &str, port: u16, token: &str) -> String {
    if token.is_empty() {
        format!("{PAIR_SCHEME}://{ip}:{port}")
    } else {
        format!("{PAIR_SCHEME}://{ip}:{port}?token={token}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn envelope_omits_empty_id() {
        assert_eq!(envelope("x", json!({}), Some("")).get("id"), None);
        assert_eq!(envelope("x", json!({}), Some("a1"))["id"], "a1");
        assert_eq!(ack(Some("h1"))["data"]["ok"], true);
        assert_eq!(error(err::AUTH_FAILED, "m", None)["data"]["code"], "AUTH_FAILED");
    }

    #[test]
    fn pair_uri_matches_client_parser_format() {
        assert_eq!(
            pair_uri("192.168.1.5", 8765, "ab12cd34ef567890"),
            "squirrelremote://192.168.1.5:8765?token=ab12cd34ef567890"
        );
    }

    #[test]
    fn event_keeps_extra_fields() {
        let ev = event("modes_updated", json!({ "modes": { "v": 1 } }));
        assert_eq!(ev["data"]["name"], "modes_updated");
        assert_eq!(ev["data"]["modes"]["v"], 1);
    }
}
