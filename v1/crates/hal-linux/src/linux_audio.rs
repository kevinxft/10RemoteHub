//! Zero-driver Linux userspace virtual microphone over PipeWire / PulseAudio.
//!
//! Creates `remotehub.feed` (null sink) + `remotehub.microphone` (remap source named
//! "10RemoteHub Microphone") via `pactl`, persists loaded module IDs and the original
//! default source into `<config_dir>/virtual-mic-restore.json` before switching,
//! streams mono 16 kHz PCM16LE via `pacat` / `pw-cat`, rolls back immediately on any
//! startup failure, and recovers cleanly on restart if a previous process crashed or
//! was killed mid-take (always respecting any manual default-source change by the user).

use remotehub_runtime::AudioOutputDeviceInfo;
use serde::{Deserialize, Serialize};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::{Arc, Mutex};

pub const LINUX_FEED_NODE: &str = "remotehub.feed";
pub const LINUX_MIC_NODE: &str = "remotehub.microphone";
pub const LINUX_FEED_DESC: &str = "10RemoteHub Audio Feed";
pub const LINUX_MIC_DESC: &str = "10RemoteHub Microphone";
pub const STATE_FILE: &str = "virtual-mic-restore.json";

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct LinuxVmicState {
    #[serde(default)]
    pub modules: Vec<u32>,
    #[serde(default)]
    pub saved_default_source: Option<String>,
}

impl LinuxVmicState {
    pub fn is_empty(&self) -> bool {
        self.modules.is_empty() && self.saved_default_source.is_none()
    }
}

fn read_state_file(path: &Path) -> LinuxVmicState {
    std::fs::read(path)
        .ok()
        .and_then(|b| serde_json::from_slice::<LinuxVmicState>(&b).ok())
        .unwrap_or_default()
}

fn write_state_file(path: &Path, state: &LinuxVmicState) {
    if state.is_empty() {
        let _ = std::fs::remove_file(path);
        return;
    }
    if let Ok(json) = serde_json::to_vec_pretty(state) {
        if let Some(dir) = path.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        let tmp = path.with_extension("json.tmp");
        if std::fs::write(&tmp, json).is_ok() {
            let _ = std::fs::rename(&tmp, path);
        }
    }
}

fn which_tool(name: &str) -> Option<PathBuf> {
    let path_var = std::env::var_os("PATH")?;
    for dir in std::env::split_paths(&path_var) {
        let cand = dir.join(name);
        if cand.is_file() {
            return Some(cand);
        }
    }
    None
}

enum PlaybackSink {
    Child { child: Child, stdin: ChildStdin },
    #[cfg(test)]
    Mock(Arc<Mutex<Vec<u8>>>),
}

impl PlaybackSink {
    fn write_all(&mut self, data: &[u8]) -> Result<(), String> {
        match self {
            PlaybackSink::Child { stdin, .. } => stdin
                .write_all(data)
                .map_err(|e| format!("虚拟麦克风音频写入中断：{e}")),
            #[cfg(test)]
            PlaybackSink::Mock(buf) => {
                buf.lock().unwrap().extend_from_slice(data);
                Ok(())
            }
        }
    }

    fn stop(self) {
        match self {
            PlaybackSink::Child { mut child, stdin } => {
                drop(stdin);
                let _ = child.kill();
                let _ = child.wait();
            }
            #[cfg(test)]
            PlaybackSink::Mock(_) => {}
        }
    }
}

trait PulseOps: Send + Sync {
    fn has_pactl(&self) -> bool;
    fn run_pactl(&self, args: &[&str]) -> Result<String, String>;
    fn spawn_playback(&self, target_sink: &str) -> Result<PlaybackSink, String>;
}

struct RealPulseOps;

impl PulseOps for RealPulseOps {
    fn has_pactl(&self) -> bool {
        which_tool("pactl").is_some()
    }

    fn run_pactl(&self, args: &[&str]) -> Result<String, String> {
        let exe = which_tool("pactl").ok_or_else(|| {
            "未找到 pactl 音频工具，无法控制 Linux 虚拟麦克风（请安装 pulseaudio-utils / pipewire-pulse）"
                .to_string()
        })?;
        let out = Command::new(exe)
            .args(args)
            .stdin(Stdio::null())
            .output()
            .map_err(|e| format!("执行 pactl 失败：{e}"))?;
        if !out.status.success() {
            let err = String::from_utf8_lossy(&out.stderr).trim().to_string();
            let stdout = String::from_utf8_lossy(&out.stdout).trim().to_string();
            let detail = if !err.is_empty() { err } else { stdout };
            return Err(format!(
                "pactl {} 失败：{detail}",
                args.first().copied().unwrap_or("")
            ));
        }
        Ok(String::from_utf8_lossy(&out.stdout).trim().to_string())
    }

    fn spawn_playback(&self, target_sink: &str) -> Result<PlaybackSink, String> {
        // Spawn raw PCM16LE 16 kHz mono playback process into our virtual sink (never speakers!).
        let mut child = if let Some(pacat) = which_tool("pacat") {
            Command::new(pacat)
                .args([
                    "--playback",
                    "--raw",
                    "--format=s16le",
                    "--rate=16000",
                    "--channels=1",
                    "--latency-msec=40",
                    &format!("--device={target_sink}"),
                ])
                .stdin(Stdio::piped())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("无法启动 pacat 音频写入：{e}"))?
        } else if let Some(pw_cat) = which_tool("pw-cat") {
            Command::new(pw_cat)
                .args([
                    "--playback",
                    "--raw",
                    "--format=s16",
                    "--rate=16000",
                    "--channels=1",
                    "--target",
                    target_sink,
                    "-",
                ])
                .stdin(Stdio::piped())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()
                .map_err(|e| format!("无法启动 pw-cat 音频写入：{e}"))?
        } else {
            return Err(
                "未找到 pacat 或 pw-cat 音频写入工具（请安装 pulseaudio-utils 或 pipewire-audio）"
                    .into(),
            );
        };

        let Some(stdin) = child.stdin.take() else {
            let _ = child.kill();
            let _ = child.wait();
            return Err("无法获取虚拟麦克风音频管道".into());
        };
        Ok(PlaybackSink::Child { child, stdin })
    }
}

/// Parse `pactl list short sinks` lines into `AudioOutputDeviceInfo`.
pub fn parse_pactl_sinks(stdout: &str) -> Vec<AudioOutputDeviceInfo> {
    stdout
        .lines()
        .filter_map(|line| {
            let mut cols = line.split('\t');
            let _idx = cols.next()?;
            let name = cols.next()?.trim();
            if name.is_empty() {
                return None;
            }
            let is_vmic = name == LINUX_FEED_NODE;
            let friendly = if is_vmic {
                LINUX_FEED_DESC.to_string()
            } else {
                name.to_string()
            };
            Some(AudioOutputDeviceInfo {
                id: name.to_string(),
                name: friendly,
                is_virtual_mic: is_vmic,
            })
        })
        .collect()
}

/// Parse `pactl list short sources` into source names.
pub fn parse_pactl_sources(stdout: &str) -> Vec<String> {
    stdout
        .lines()
        .filter_map(|line| line.split('\t').nth(1).map(|s| s.trim().to_string()))
        .filter(|s| !s.is_empty())
        .collect()
}

/// Parse `pactl list short modules` and return module IDs belonging to our virtual mic nodes.
pub fn find_stale_module_ids(stdout: &str) -> Vec<u32> {
    let mut ids = Vec::new();
    for line in stdout.lines() {
        let mut cols = line.split('\t');
        let Some(id_str) = cols.next() else { continue };
        let _mod_name = cols.next();
        let args = cols.next().unwrap_or("");
        if args.contains(LINUX_FEED_NODE) || args.contains(LINUX_MIC_NODE) {
            if let Ok(id) = id_str.trim().parse::<u32>() {
                ids.push(id);
            }
        }
    }
    ids
}

struct ActiveStream {
    sink: PlaybackSink,
    gain_mul: f32,
}

#[derive(Default)]
struct AudioState {
    state_path: Option<PathBuf>,
    modules: Vec<u32>,
    saved_default_source: Option<String>,
    stream: Option<ActiveStream>,
}

impl AudioState {
    fn persist(&self) {
        if let Some(ref path) = self.state_path {
            write_state_file(
                path,
                &LinuxVmicState {
                    modules: self.modules.clone(),
                    saved_default_source: self.saved_default_source.clone(),
                },
            );
        }
    }
}

pub struct LinuxAudioBridge {
    ops: Arc<dyn PulseOps>,
    state: Mutex<AudioState>,
}

impl Default for LinuxAudioBridge {
    fn default() -> Self {
        Self::new()
    }
}

impl LinuxAudioBridge {
    pub fn new() -> Self {
        Self::with_ops(Arc::new(RealPulseOps))
    }

    fn with_ops(ops: Arc<dyn PulseOps>) -> Self {
        Self {
            ops,
            state: Mutex::new(AudioState::default()),
        }
    }

    /// Persist virtual-mic state under `config_dir` and recover anything an earlier crashed or
    /// force-killed run left behind (restoring the original default source if still pointing at
    /// `remotehub.microphone`, and unloading orphaned `remotehub.*` PipeWire/PulseAudio modules).
    pub fn set_state_dir(&self, config_dir: &Path) {
        let path = config_dir.join(STATE_FILE);
        let left = read_state_file(&path);
        {
            let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            st.state_path = Some(path.clone());
        }
        if !left.is_empty() {
            self.recover_persisted(&left);
            write_state_file(&path, &LinuxVmicState::default());
        } else {
            // Even without a saved file, clean up orphaned modules if no live session owns them
            // and the system is not currently using our virtual mic as an active manual selection.
            let owns_modules = !self
                .state
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .modules
                .is_empty();
            if !owns_modules {
                self.unload_orphaned_modules(&[]);
            }
        }
    }

    fn recover_persisted(&self, left: &LinuxVmicState) {
        if let Some(ref orig) = left.saved_default_source {
            let current = self
                .ops
                .run_pactl(&["get-default-source"])
                .unwrap_or_default();
            // Only restore if the default source is still stuck on our virtual mic;
            // respect any manual switch the user performed after the crash.
            if current == LINUX_MIC_NODE && current != *orig {
                let _ = self.ops.run_pactl(&["set-default-source", orig]);
            }
        }
        self.unload_orphaned_modules(&left.modules);
    }

    fn unload_orphaned_modules(&self, persisted_ids: &[u32]) {
        let mut to_unload: Vec<u32> = Vec::new();
        if let Ok(mods) = self.ops.run_pactl(&["list", "short", "modules"]) {
            for id in find_stale_module_ids(&mods) {
                if !to_unload.contains(&id) {
                    to_unload.push(id);
                }
            }
        }
        for &id in persisted_ids {
            if !to_unload.contains(&id) {
                to_unload.push(id);
            }
        }
        for id in to_unload.into_iter().rev() {
            let _ = self.ops.run_pactl(&["unload-module", &id.to_string()]);
        }
    }

    pub fn is_virtual_mic_ready(&self) -> bool {
        if let Ok(out) = self.ops.run_pactl(&["list", "short", "sources"]) {
            if parse_pactl_sources(&out).iter().any(|s| s == LINUX_MIC_NODE) {
                return true;
            }
        }
        // Zero-driver Linux: if `pactl` is installed, we can spin up the virtual mic on demand.
        self.ops.has_pactl()
    }

    pub fn list_output_devices(&self) -> Vec<AudioOutputDeviceInfo> {
        self.ops
            .run_pactl(&["list", "short", "sinks"])
            .map(|o| parse_pactl_sinks(&o))
            .unwrap_or_default()
    }

    /// Create `remotehub.feed` + `remotehub.microphone` via `pactl` if not already owned by this
    /// process. If orphaned nodes from a crashed previous run are present, clean them up first
    /// so this process owns and tracks the loaded module IDs on disk.
    pub fn ensure_virtual_mic(&self) -> Result<String, String> {
        let owns_modules = !self
            .state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .modules
            .is_empty();
        let sources = self
            .ops
            .run_pactl(&["list", "short", "sources"])
            .map(|o| parse_pactl_sources(&o))
            .unwrap_or_default();
        if owns_modules && sources.iter().any(|s| s == LINUX_MIC_NODE) {
            return Ok("Linux 虚拟麦克风（10RemoteHub Microphone）已就绪。".into());
        }

        // Unload any stale/orphaned modules from a previous crash before loading tracked ones.
        self.unload_orphaned_modules(&[]);

        let feed_desc = LINUX_FEED_DESC.replace(' ', r"\ ");
        let mic_desc = LINUX_MIC_DESC.replace(' ', r"\ ");
        let sink_prop = format!("sink_properties=device.description={feed_desc}");
        let sink_name = format!("sink_name={LINUX_FEED_NODE}");
        let sink_id: u32 = self
            .ops
            .run_pactl(&[
                "load-module",
                "module-null-sink",
                &sink_name,
                &sink_prop,
                "rate=16000",
                "channels=1",
            ])?
            .parse()
            .map_err(|_| "创建虚拟音频输出端失败（模块编号无效）".to_string())?;

        // Persist immediately after loading sink so a crash before remap-source still cleans up.
        {
            let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            st.modules = vec![sink_id];
            st.persist();
        }

        let src_name = format!("source_name={LINUX_MIC_NODE}");
        let master = format!("master={LINUX_FEED_NODE}.monitor");
        let src_prop = format!("source_properties=device.description={mic_desc}");
        let src_res = self.ops.run_pactl(&[
            "load-module",
            "module-remap-source",
            &src_name,
            &master,
            &src_prop,
        ]);
        let src_id: u32 = match src_res.and_then(|s| {
            s.parse::<u32>()
                .map_err(|_| "创建虚拟麦克风输入源失败（模块编号无效）".to_string())
        }) {
            Ok(id) => id,
            Err(e) => {
                let _ = self.ops.run_pactl(&["unload-module", &sink_id.to_string()]);
                let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                st.modules.clear();
                st.persist();
                return Err(e);
            }
        };

        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.modules = vec![sink_id, src_id];
        st.persist();
        Ok("已通过 PipeWire/PulseAudio 创建虚拟麦克风（10RemoteHub Microphone），退出时自动清理。".into())
    }

    fn rollback_default_source(&self, saved_source: Option<String>) {
        if let Some(orig) = saved_source {
            let current = self
                .ops
                .run_pactl(&["get-default-source"])
                .unwrap_or_default();
            if current == LINUX_MIC_NODE && current != orig {
                let _ = self.ops.run_pactl(&["set-default-source", &orig]);
            }
        }
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.saved_default_source = None;
        st.persist();
    }

    pub fn start(
        &self,
        gain_db: f32,
        switch_default_input: bool,
        output_device: Option<&str>,
    ) -> Result<(), String> {
        let _ = self.stop();
        let target_sink = output_device
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(LINUX_FEED_NODE);
        if target_sink == LINUX_FEED_NODE {
            let _ = self.ensure_virtual_mic()?;
        }

        let mut saved_source = None;
        if switch_default_input {
            let original = self.ops.run_pactl(&["get-default-source"])?;
            if !original.is_empty() && original != LINUX_MIC_NODE {
                // Persist recovery record BEFORE touching the system default source so a crash
                // or SIGKILL immediately after set-default-source is recoverable on next start.
                {
                    let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                    st.saved_default_source = Some(original.clone());
                    st.persist();
                }
                if let Err(e) = self.ops.run_pactl(&["set-default-source", LINUX_MIC_NODE]) {
                    self.rollback_default_source(Some(original));
                    return Err(e);
                }
                let confirmed = self
                    .ops
                    .run_pactl(&["get-default-source"])
                    .unwrap_or_default();
                if confirmed != LINUX_MIC_NODE {
                    self.rollback_default_source(Some(original));
                    return Err("系统默认麦克风切换未确认，本次语音已取消".into());
                }
                saved_source = Some(original);
            }
        }

        // Single unified failure rollback path: if pacat / pw-cat cannot be spawned or pipe
        // cannot be acquired, immediately restore the original default source and clear disk state.
        let sink = match self.ops.spawn_playback(target_sink) {
            Ok(s) => s,
            Err(e) => {
                self.rollback_default_source(saved_source);
                return Err(e);
            }
        };

        let gain_mul = 10f32.powf(gain_db.clamp(0.0, 24.0) / 20.0);
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        st.saved_default_source = saved_source;
        st.persist();
        st.stream = Some(ActiveStream { sink, gain_mul });
        Ok(())
    }

    pub fn feed_pcm16k(&self, pcm_le16: &[u8]) -> Result<(), String> {
        if pcm_le16.is_empty() {
            return Ok(());
        }
        let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
        let Some(stream) = st.stream.as_mut() else {
            return Ok(());
        };
        if (stream.gain_mul - 1.0).abs() < 0.001 {
            stream.sink.write_all(pcm_le16)
        } else {
            let mut scaled = Vec::with_capacity(pcm_le16.len());
            for ch in pcm_le16.chunks_exact(2) {
                let sample = f32::from(i16::from_le_bytes([ch[0], ch[1]])) * stream.gain_mul;
                let clamped =
                    sample.round().clamp(f32::from(i16::MIN), f32::from(i16::MAX)) as i16;
                scaled.extend_from_slice(&clamped.to_le_bytes());
            }
            stream.sink.write_all(&scaled)
        }
    }

    pub fn stop(&self) -> Result<(), String> {
        let (stream, saved_source) = {
            let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let pair = (st.stream.take(), st.saved_default_source.take());
            st.persist();
            pair
        };
        if let Some(s) = stream {
            s.sink.stop();
        }
        if let Some(orig) = saved_source {
            // Respect a manual override made by the user while recording.
            let current = self
                .ops
                .run_pactl(&["get-default-source"])
                .unwrap_or_default();
            if current == LINUX_MIC_NODE && current != orig {
                self.ops.run_pactl(&["set-default-source", &orig])?;
            }
        }
        Ok(())
    }

    pub fn teardown_modules(&self) {
        let _ = self.stop();
        let mods = {
            let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            let taken = std::mem::take(&mut st.modules);
            st.persist();
            taken
        };
        for id in mods.into_iter().rev() {
            let _ = self.ops.run_pactl(&["unload-module", &id.to_string()]);
        }
    }
}

impl Drop for LinuxAudioBridge {
    fn drop(&mut self) {
        self.teardown_modules();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU32, Ordering};

    struct FakePulseState {
        default_source: String,
        modules: Vec<(u32, String, String)>,
        next_mod_id: u32,
        fail_spawn: Option<String>,
        calls: Vec<String>,
    }

    struct FakePulseOps {
        inner: Mutex<FakePulseState>,
        audio_out: Arc<Mutex<Vec<u8>>>,
    }

    impl FakePulseOps {
        fn new(default_source: &str) -> Arc<Self> {
            Arc::new(Self {
                inner: Mutex::new(FakePulseState {
                    default_source: default_source.to_string(),
                    modules: Vec::new(),
                    next_mod_id: 100,
                    fail_spawn: None,
                    calls: Vec::new(),
                }),
                audio_out: Arc::new(Mutex::new(Vec::new())),
            })
        }

        fn default_source(&self) -> String {
            self.inner.lock().unwrap().default_source.clone()
        }

        fn module_ids(&self) -> Vec<u32> {
            self.inner.lock().unwrap().modules.iter().map(|m| m.0).collect()
        }
    }

    impl PulseOps for FakePulseOps {
        fn has_pactl(&self) -> bool {
            true
        }

        fn run_pactl(&self, args: &[&str]) -> Result<String, String> {
            let mut st = self.inner.lock().unwrap();
            st.calls.push(args.join(" "));
            match args {
                ["list", "short", "sources"] => {
                    let mut lines = vec![format!("1\t{}\tPipeWire", st.default_source)];
                    if st.modules.iter().any(|(_, _, a)| a.contains(LINUX_MIC_NODE)) {
                        lines.push(format!("2\t{LINUX_MIC_NODE}\tPipeWire"));
                    }
                    Ok(lines.join("\n"))
                }
                ["list", "short", "modules"] => Ok(st
                    .modules
                    .iter()
                    .map(|(id, name, a)| format!("{id}\t{name}\t{a}"))
                    .collect::<Vec<_>>()
                    .join("\n")),
                ["load-module", mod_name, rest @ ..] => {
                    let id = st.next_mod_id;
                    st.next_mod_id += 1;
                    st.modules.push((id, (*mod_name).to_string(), rest.join(" ")));
                    Ok(id.to_string())
                }
                ["unload-module", id_str] => {
                    if let Ok(id) = id_str.parse::<u32>() {
                        st.modules.retain(|(mid, _, _)| *mid != id);
                    }
                    Ok(String::new())
                }
                ["get-default-source"] => Ok(st.default_source.clone()),
                ["set-default-source", src] => {
                    st.default_source = (*src).to_string();
                    Ok(String::new())
                }
                _ => Ok(String::new()),
            }
        }

        fn spawn_playback(&self, _target_sink: &str) -> Result<PlaybackSink, String> {
            let st = self.inner.lock().unwrap();
            if let Some(ref err) = st.fail_spawn {
                return Err(err.clone());
            }
            Ok(PlaybackSink::Mock(Arc::clone(&self.audio_out)))
        }
    }

    fn temp_dir(tag: &str) -> PathBuf {
        static SEQ: AtomicU32 = AtomicU32::new(1);
        let dir = std::env::temp_dir().join(format!(
            "rh-linux-audio-{tag}-{}-{}",
            std::process::id(),
            SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn parses_pactl_sinks_sources_and_stale_modules() {
        let sinks = "42\talsa_output.pci-0000\tPipeWire\ts32le 2ch 48000Hz\tIDLE\n\
                     43\tremotehub.feed\tPipeWire\ts16le 1ch 16000Hz\tRUNNING\n";
        let parsed = parse_pactl_sinks(sinks);
        assert_eq!(parsed.len(), 2);
        assert!(!parsed[0].is_virtual_mic);
        assert!(parsed[1].is_virtual_mic);
        assert_eq!(parsed[1].name, LINUX_FEED_DESC);

        let sources = "50\talsa_input.usb\tPipeWire\n51\tremotehub.microphone\tPipeWire\n";
        assert_eq!(
            parse_pactl_sources(sources),
            vec!["alsa_input.usb", "remotehub.microphone"]
        );

        let modules = "10\tmodule-null-sink\tsink_name=remotehub.feed rate=16000\n\
                       11\tmodule-remap-source\tsource_name=remotehub.microphone master=remotehub.feed.monitor\n\
                       12\tmodule-native-protocol-unix\t\n";
        assert_eq!(find_stale_module_ids(modules), vec![10, 11]);
    }

    #[test]
    fn crash_mid_take_recovers_default_source_and_unloads_orphaned_modules_on_restart() {
        let dir = temp_dir("crash");
        let ops = FakePulseOps::new("alsa_input.usb_mic");

        // Process 1 starts a take and gets SIGKILL'd (mem::forget skips Drop).
        let proc1 = LinuxAudioBridge::with_ops(ops.clone());
        proc1.set_state_dir(&dir);
        proc1.start(0.0, true, None).unwrap();
        assert_eq!(ops.default_source(), LINUX_MIC_NODE);
        assert_eq!(ops.module_ids().len(), 2);
        assert!(dir.join(STATE_FILE).exists());
        std::mem::forget(proc1);

        // Process 2 starts fresh after crash: must restore alsa_input.usb_mic and unload modules.
        let proc2 = LinuxAudioBridge::with_ops(ops.clone());
        proc2.set_state_dir(&dir);
        assert_eq!(ops.default_source(), "alsa_input.usb_mic");
        assert!(ops.module_ids().is_empty(), "orphaned modules must be unloaded");
        assert!(!dir.join(STATE_FILE).exists(), "restore record cleared after recovery");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn crash_recovery_respects_user_manual_default_source_change() {
        let dir = temp_dir("manual-override");
        let ops = FakePulseOps::new("alsa_input.usb_mic");

        let proc1 = LinuxAudioBridge::with_ops(ops.clone());
        proc1.set_state_dir(&dir);
        proc1.start(0.0, true, None).unwrap();
        std::mem::forget(proc1);

        // After crash, user manually picks a headset mic in desktop sound settings.
        ops.inner.lock().unwrap().default_source = "alsa_input.bluetooth_headset".into();

        let proc2 = LinuxAudioBridge::with_ops(ops.clone());
        proc2.set_state_dir(&dir);
        assert_eq!(
            ops.default_source(),
            "alsa_input.bluetooth_headset",
            "must NOT overwrite user's manual microphone choice"
        );
        assert!(ops.module_ids().is_empty(), "still unloads orphaned virtual mic modules");
        assert!(!dir.join(STATE_FILE).exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn playback_spawn_failure_immediately_rolls_back_default_source() {
        let dir = temp_dir("spawn-fail");
        let ops = FakePulseOps::new("alsa_input.usb_mic");
        ops.inner.lock().unwrap().fail_spawn = Some("无法启动 pacat 音频写入：ENOENT".into());

        let bridge = LinuxAudioBridge::with_ops(ops.clone());
        bridge.set_state_dir(&dir);
        let err = bridge.start(0.0, true, None).unwrap_err();
        assert!(err.contains("pacat"), "{err}");
        assert_eq!(
            ops.default_source(),
            "alsa_input.usb_mic",
            "default source must immediately roll back on spawn failure"
        );
        let disk = read_state_file(&dir.join(STATE_FILE));
        assert!(disk.saved_default_source.is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
