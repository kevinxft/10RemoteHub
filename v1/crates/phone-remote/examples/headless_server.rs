//! 无界面测试服务端：使用 `RecordingPlatform`（绝不向真实桌面注入键鼠），供前端 / 嵌入式面板编辑器端到端联调与截图验证。

use remotehub_phone_remote::config::DesktopConfig;
use remotehub_phone_remote::input::RecordingPlatform;
use remotehub_phone_remote::{NullVoiceSink, Server};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

fn main() {
    let mut port: u16 = 18765;
    let mut token = "8f4a2c91e30b7d56".to_string();
    let mut args = std::env::args().skip(1);
    while let Some(a) = args.next() {
        match a.as_str() {
            "--port" => {
                if let Some(p) = args.next().and_then(|s| s.parse().ok()) {
                    port = p;
                }
            }
            "--token" => {
                if let Some(t) = args.next() {
                    token = t;
                }
            }
            _ => {}
        }
    }
    let cfg = DesktopConfig {
        enabled: true,
        token,
        preferred_port: port,
        ..DesktopConfig::default()
    };
    let platform = Arc::new(RecordingPlatform::new("macos"));
    let server = Server::with_bind_host(
        cfg,
        None,
        "1.0.0-alpha.62",
        "127.0.0.1",
        platform,
        Arc::new(NullVoiceSink),
    );
    let st = server.start().expect("failed to start headless phone server");
    println!("READY port={} token={}", st.port, st.token);
    loop {
        thread::sleep(Duration::from_secs(60));
    }
}
