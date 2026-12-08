//! 语音「按住说话」：手机 App 录音流 → 电脑虚拟声卡（macOS BlackHole / Windows VB-CABLE）。
//!
//! 协议见 `docs/protocol.md` §6.3：`voice_down` → 多个 `audio_chunk` → `voice_up`。
//! 这里只做会话边界、大小上限和重采样；真正写声卡的是应用层实现的 [`VoiceSink`]。

use std::time::{Duration, Instant};

/// 单块上限（解码后）。
pub const MAX_CHUNK_BYTES: usize = 256 * 1024;
/// 单会话上限（约 4 分钟 16k 单声道）。
pub const MAX_SESSION_BYTES: usize = 8 * 1024 * 1024;
/// 单次语音会话总时长上限（与 10RemoteHub 实体遥控器 60 秒上限一致）。
pub const MAX_SESSION_DURATION: Duration = Duration::from_secs(60);
/// 语音进行中超过该时长未收到新音频块时自动收尾，防止手机切网半断线把默认麦克风卡在虚拟声卡。
pub const VOICE_IDLE_TIMEOUT: Duration = Duration::from_secs(4);

pub trait VoiceSink: Send + Sync {
    /// 是否检测到可用的虚拟声卡（决定是否在 hello 里声明 `voice` 能力）。
    fn is_ready(&self) -> bool;
    fn start(&self) -> Result<(), String>;
    /// 16 kHz / 16 bit / 单声道 / 小端 PCM。
    fn push_pcm16k(&self, pcm: &[u8]);
    fn end(&self);
}

pub struct NullVoiceSink;

impl VoiceSink for NullVoiceSink {
    fn is_ready(&self) -> bool {
        false
    }
    fn start(&self) -> Result<(), String> {
        Err("未检测到虚拟声卡".to_string())
    }
    fn push_pcm16k(&self, _pcm: &[u8]) {}
    fn end(&self) {}
}

/// 正在进行的语音会话。同一时刻只允许一个（后来者顶替先来者）。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VoiceSession {
    pub owner: u64,
    pub session: String,
    pub total_bytes: usize,
    pub sample_rate: u32,
    pub channels: u16,
    pub started_at: Instant,
    pub last_audio_at: Instant,
}

/// Resample arbitrary-rate mono/multi-channel 16-bit LE PCM to 16 kHz mono LE PCM.
pub fn normalize_pcm_to_16k_mono(pcm: &[u8], sample_rate: u32, channels: u16) -> Vec<u8> {
    if sample_rate == 16_000 && channels == 1 {
        // 奇数字节说明末尾半个采样不完整，丢掉它而不是让声卡读到错位数据。
        return pcm[..pcm.len() & !1].to_vec();
    }
    let ch = channels.max(1) as usize;
    let rate = sample_rate.clamp(8_000, 96_000) as usize;
    let frame_bytes = ch * 2;
    if pcm.len() < frame_bytes {
        return Vec::new();
    }
    let mono: Vec<f32> = pcm
        .chunks_exact(frame_bytes)
        .map(|frame| {
            let sum: f32 = frame
                .chunks_exact(2)
                .map(|b| f32::from(i16::from_le_bytes([b[0], b[1]])))
                .sum();
            sum / ch as f32
        })
        .collect();
    if rate == 16_000 {
        let mut out = Vec::with_capacity(mono.len() * 2);
        for s in mono {
            let v = s.round().clamp(-32768.0, 32767.0) as i16;
            out.extend_from_slice(&v.to_le_bytes());
        }
        return out;
    }
    let out_len = ((mono.len() as u64 * 16_000) / rate as u64).max(1) as usize;
    let step = rate as f64 / 16_000.0;
    let mut out = Vec::with_capacity(out_len * 2);
    for n in 0..out_len {
        let pos = n as f64 * step;
        let i0 = (pos.floor() as usize).min(mono.len() - 1);
        let i1 = (i0 + 1).min(mono.len() - 1);
        let frac = (pos - i0 as f64) as f32;
        let v = (mono[i0] + (mono[i1] - mono[i0]) * frac)
            .round()
            .clamp(-32768.0, 32767.0) as i16;
        out.extend_from_slice(&v.to_le_bytes());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pcm(samples: &[i16]) -> Vec<u8> {
        samples.iter().flat_map(|s| s.to_le_bytes()).collect()
    }

    #[test]
    fn passthrough_16k_mono() {
        let raw = pcm(&[1, -2, 300]);
        assert_eq!(normalize_pcm_to_16k_mono(&raw, 16_000, 1), raw);
    }

    #[test]
    fn downmixes_stereo_and_halves_32k() {
        let raw = pcm(&[100, 300, 100, 300, -50, -150, -50, -150]);
        let out = normalize_pcm_to_16k_mono(&raw, 32_000, 2);
        assert_eq!(out, pcm(&[200, -100]));
    }

    #[test]
    fn too_short_input_is_empty() {
        assert!(normalize_pcm_to_16k_mono(&[1], 16_000, 1).is_empty());
    }
}
