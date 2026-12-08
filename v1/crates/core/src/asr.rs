//! OpenAI-compatible ASR HTTP bridge helpers (`POST /v1/audio/transcriptions`).
//!
//! Zero OS / HTTP-client dependencies: builds standard 16 kHz mono PCM16 WAV payloads,
//! RFC 7578 `multipart/form-data` bodies, and parses JSON/plain-text transcription responses.
//! Works identically with local open-source ASR servers (`whisper.cpp`, `faster-whisper-server`,
//! `Speaches`, `FunASR`, `SenseVoice`) and remote OpenAI-compatible endpoints across Linux,
//! macOS, Windows, and Android.

use serde::{Deserialize, Serialize};

/// Configuration for an OpenAI-compatible speech-to-text endpoint.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AsrEndpointConfig {
    /// Base URL or full transcriptions endpoint, e.g. `http://127.0.0.1:8080/v1/audio/transcriptions`
    /// or `http://127.0.0.1:8080`.
    pub endpoint_url: String,
    /// Model name passed in the `model` multipart field (e.g. `whisper-1`, `base`, `sensevoice`).
    #[serde(default = "default_model")]
    pub model: String,
    /// Optional BCP-47 / ISO-639-1 language hint (e.g. `zh`, `en`). Empty omits the field.
    #[serde(default)]
    pub language: String,
    /// Optional bearer token for remote/authenticated servers. Never logged.
    #[serde(default)]
    pub api_key: String,
}

fn default_model() -> String {
    "whisper-1".to_string()
}

impl Default for AsrEndpointConfig {
    fn default() -> Self {
        Self {
            endpoint_url: "http://127.0.0.1:8080/v1/audio/transcriptions".to_string(),
            model: default_model(),
            language: "zh".to_string(),
            api_key: String::new(),
        }
    }
}

impl AsrEndpointConfig {
    /// Normalize user-entered base URL to the `/v1/audio/transcriptions` endpoint.
    pub fn resolved_url(&self) -> Result<String, String> {
        let trimmed = self.endpoint_url.trim().trim_end_matches('/');
        if trimmed.is_empty() {
            return Err("未配置开源语音识别（ASR）服务地址".into());
        }
        if !trimmed.starts_with("http://") && !trimmed.starts_with("https://") {
            return Err("ASR 服务地址必须以 http:// 或 https:// 开头".into());
        }
        if trimmed.ends_with("/audio/transcriptions") || trimmed.ends_with("/inference") {
            return Ok(trimmed.to_string());
        }
        if trimmed.ends_with("/v1") {
            return Ok(format!("{trimmed}/audio/transcriptions"));
        }
        Ok(format!("{trimmed}/v1/audio/transcriptions"))
    }
}

/// Wrap raw 16 kHz mono 16-bit signed little-endian PCM bytes in a standard RIFF/WAVE header.
pub fn encode_wav_pcm16k(pcm_le16: &[u8]) -> Vec<u8> {
    let data_len = pcm_le16.len() as u32;
    let file_size_minus_8 = 36u32.saturating_add(data_len);
    let sample_rate: u32 = 16_000;
    let channels: u16 = 1;
    let bits_per_sample: u16 = 16;
    let byte_rate: u32 = sample_rate * u32::from(channels) * u32::from(bits_per_sample / 8);
    let block_align: u16 = channels * (bits_per_sample / 8);

    let mut out = Vec::with_capacity(44 + pcm_le16.len());
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&file_size_minus_8.to_le_bytes());
    out.extend_from_slice(b"WAVE");
    out.extend_from_slice(b"fmt ");
    out.extend_from_slice(&16u32.to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes()); // PCM
    out.extend_from_slice(&channels.to_le_bytes());
    out.extend_from_slice(&sample_rate.to_le_bytes());
    out.extend_from_slice(&byte_rate.to_le_bytes());
    out.extend_from_slice(&block_align.to_le_bytes());
    out.extend_from_slice(&bits_per_sample.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_len.to_le_bytes());
    out.extend_from_slice(pcm_le16);
    out
}

/// Build an RFC 7578 `multipart/form-data` request body for `/v1/audio/transcriptions`.
/// Returns `(content_type_header, body_bytes)`.
pub fn build_transcription_multipart(
    wav_bytes: &[u8],
    model: &str,
    language: Option<&str>,
) -> (String, Vec<u8>) {
    let boundary = "----10RemoteHubAsrBoundary9F3A7C21";
    let mut body = Vec::with_capacity(wav_bytes.len() + 512);

    let mut push_field = |name: &str, value: &str| {
        body.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
        body.extend_from_slice(
            format!("Content-Disposition: form-data; name=\"{name}\"\r\n\r\n{value}\r\n")
                .as_bytes(),
        );
    };

    let model_name = if model.trim().is_empty() {
        "whisper-1"
    } else {
        model.trim()
    };
    push_field("model", model_name);
    push_field("response_format", "json");
    if let Some(lang) = language.map(str::trim).filter(|s| !s.is_empty()) {
        push_field("language", lang);
    }

    body.extend_from_slice(format!("--{boundary}\r\n").as_bytes());
    body.extend_from_slice(
        b"Content-Disposition: form-data; name=\"file\"; filename=\"voice.wav\"\r\nContent-Type: audio/wav\r\n\r\n",
    );
    body.extend_from_slice(wav_bytes);
    body.extend_from_slice(format!("\r\n--{boundary}--\r\n").as_bytes());

    (format!("multipart/form-data; boundary={boundary}"), body)
}

/// Extract recognized text from an OpenAI-compatible JSON (`{"text": "..."}`) or plain-text reply.
pub fn parse_transcription_response(body: &str) -> Result<String, String> {
    let trimmed = body.trim();
    if trimmed.is_empty() {
        return Ok(String::new());
    }
    if trimmed.starts_with('{') {
        let v: serde_json::Value = serde_json::from_str(trimmed)
            .map_err(|e| format!("ASR 返回的 JSON 无法解析：{e}"))?;
        if let Some(err) = v
            .get("error")
            .and_then(|e| e.get("message").and_then(|m| m.as_str()).or_else(|| e.as_str()))
        {
            return Err(format!("ASR 服务返回错误：{err}"));
        }
        if let Some(text) = v.get("text").and_then(|t| t.as_str()) {
            return Ok(text.trim().to_string());
        }
        if let Some(text) = v.get("result").and_then(|t| t.as_str()) {
            return Ok(text.trim().to_string());
        }
        return Err("ASR 返回中缺少 text 字段".into());
    }
    Ok(trimmed.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_valid_16k_mono_pcm16_wav() {
        let pcm = [0x01u8, 0x02, 0x03, 0x04];
        let wav = encode_wav_pcm16k(&pcm);
        assert_eq!(&wav[0..4], b"RIFF");
        assert_eq!(&wav[8..12], b"WAVE");
        assert_eq!(u16::from_le_bytes([wav[20], wav[21]]), 1);
        assert_eq!(u16::from_le_bytes([wav[22], wav[23]]), 1);
        assert_eq!(u32::from_le_bytes([wav[24], wav[25], wav[26], wav[27]]), 16_000);
        assert_eq!(u32::from_le_bytes([wav[40], wav[41], wav[42], wav[43]]), 4);
        assert_eq!(&wav[44..], &pcm);
    }

    #[test]
    fn resolves_base_and_full_asr_urls() {
        let mut cfg = AsrEndpointConfig::default();
        assert_eq!(
            cfg.resolved_url().unwrap(),
            "http://127.0.0.1:8080/v1/audio/transcriptions"
        );
        cfg.endpoint_url = "http://127.0.0.1:8000".into();
        assert_eq!(
            cfg.resolved_url().unwrap(),
            "http://127.0.0.1:8000/v1/audio/transcriptions"
        );
        cfg.endpoint_url = "http://127.0.0.1:8000/v1/".into();
        assert_eq!(
            cfg.resolved_url().unwrap(),
            "http://127.0.0.1:8000/v1/audio/transcriptions"
        );
        cfg.endpoint_url = "http://127.0.0.1:8178/inference".into();
        assert_eq!(cfg.resolved_url().unwrap(), "http://127.0.0.1:8178/inference");
        cfg.endpoint_url = "ftp://bad".into();
        assert!(cfg.resolved_url().is_err());
    }

    #[test]
    fn builds_multipart_and_parses_json_or_text_responses() {
        let wav = encode_wav_pcm16k(&[0u8; 32]);
        let (ct, body) = build_transcription_multipart(&wav, "sensevoice", Some("zh"));
        assert!(ct.starts_with("multipart/form-data; boundary="));
        let text_prefix = String::from_utf8_lossy(&body);
        assert!(text_prefix.contains("name=\"model\"\r\n\r\nsensevoice"));
        assert!(text_prefix.contains("name=\"language\"\r\n\r\nzh"));
        assert!(text_prefix.contains("filename=\"voice.wav\""));

        assert_eq!(
            parse_transcription_response(r#"{"text":" 你好世界 "}"#).unwrap(),
            "你好世界"
        );
        assert_eq!(
            parse_transcription_response("plain transcript\n").unwrap(),
            "plain transcript"
        );
        assert!(parse_transcription_response(r#"{"error":{"message":"model missing"}}"#).is_err());
    }
}
