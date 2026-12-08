//! Zero-dependency standard Android JNI exports for `org.remotehub.android.core.NativeBridge`.
//!
//! Uses the frozen JNI 1.1/1.6 `JNINativeInterface` vtable offsets (verified against Android NDK
//! `jni.h`) so `remotehub-ffi` builds directly to `libremotehub_ffi.so` with zero extra crates.

#![allow(non_snake_case, clippy::missing_safety_doc)]

use crate::MobileCoreSession;
use std::ffi::{CStr, CString, c_char, c_void};
use std::sync::OnceLock;

type JniEnvPtr = *mut *const *const c_void;
type JObject = *mut c_void;
type JString = *mut c_void;
type JByteArray = *mut c_void;
type JSize = i32;
type JBoolean = u8;
type JInt = i32;
type JLong = i64;

// Frozen JNI 1.1+ JNINativeInterface function table indices (verified against NDK jni.h).
const IDX_NEW_STRING_UTF: usize = 167;
const IDX_GET_STRING_UTF_CHARS: usize = 169;
const IDX_RELEASE_STRING_UTF_CHARS: usize = 170;
const IDX_GET_ARRAY_LENGTH: usize = 171;
const IDX_NEW_BYTE_ARRAY: usize = 176;
const IDX_GET_BYTE_ARRAY_REGION: usize = 200;
const IDX_SET_BYTE_ARRAY_REGION: usize = 208;

static GLOBAL_SESSION: OnceLock<MobileCoreSession> = OnceLock::new();

fn session() -> &'static MobileCoreSession {
    GLOBAL_SESSION.get_or_init(MobileCoreSession::new)
}

unsafe fn jstring_to_rust(env: JniEnvPtr, s: JString) -> String {
    if env.is_null() || s.is_null() {
        return String::new();
    }
    let vtable = unsafe { *env };
    let get_chars: unsafe extern "C" fn(JniEnvPtr, JString, *mut JBoolean) -> *const c_char =
        unsafe { std::mem::transmute(*vtable.add(IDX_GET_STRING_UTF_CHARS)) };
    let release_chars: unsafe extern "C" fn(JniEnvPtr, JString, *const c_char) =
        unsafe { std::mem::transmute(*vtable.add(IDX_RELEASE_STRING_UTF_CHARS)) };
    let ptr = unsafe { get_chars(env, s, std::ptr::null_mut()) };
    if ptr.is_null() {
        return String::new();
    }
    let text = unsafe { CStr::from_ptr(ptr) }.to_string_lossy().into_owned();
    unsafe { release_chars(env, s, ptr) };
    text
}

unsafe fn rust_to_jstring(env: JniEnvPtr, s: &str) -> JString {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let vtable = unsafe { *env };
    let new_utf: unsafe extern "C" fn(JniEnvPtr, *const c_char) -> JString =
        unsafe { std::mem::transmute(*vtable.add(IDX_NEW_STRING_UTF)) };
    let cstr = CString::new(s).unwrap_or_else(|_| CString::new("").unwrap());
    unsafe { new_utf(env, cstr.as_ptr()) }
}

unsafe fn jbytes_to_vec(env: JniEnvPtr, arr: JByteArray) -> Vec<u8> {
    if env.is_null() || arr.is_null() {
        return Vec::new();
    }
    let vtable = unsafe { *env };
    let get_len: unsafe extern "C" fn(JniEnvPtr, JByteArray) -> JSize =
        unsafe { std::mem::transmute(*vtable.add(IDX_GET_ARRAY_LENGTH)) };
    let get_region: unsafe extern "C" fn(JniEnvPtr, JByteArray, JSize, JSize, *mut i8) =
        unsafe { std::mem::transmute(*vtable.add(IDX_GET_BYTE_ARRAY_REGION)) };
    let len = unsafe { get_len(env, arr) };
    if len <= 0 {
        return Vec::new();
    }
    let mut out = vec![0u8; len as usize];
    unsafe { get_region(env, arr, 0, len, out.as_mut_ptr().cast()) };
    out
}

unsafe fn vec_to_jbytes(env: JniEnvPtr, data: &[u8]) -> JByteArray {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let vtable = unsafe { *env };
    let new_arr: unsafe extern "C" fn(JniEnvPtr, JSize) -> JByteArray =
        unsafe { std::mem::transmute(*vtable.add(IDX_NEW_BYTE_ARRAY)) };
    let set_region: unsafe extern "C" fn(JniEnvPtr, JByteArray, JSize, JSize, *const i8) =
        unsafe { std::mem::transmute(*vtable.add(IDX_SET_BYTE_ARRAY_REGION)) };
    let len = data.len().min(i32::MAX as usize) as JSize;
    let arr = unsafe { new_arr(env, len) };
    if !arr.is_null() && len > 0 {
        unsafe { set_region(env, arr, 0, len, data.as_ptr().cast()) };
    }
    arr
}

fn json_str<T: serde::Serialize>(val: &T) -> String {
    serde_json::to_string(val).unwrap_or_else(|_| "{}".into())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_coreVersion(
    env: JniEnvPtr,
    _cls: JObject,
) -> JString {
    unsafe { rust_to_jstring(env, env!("CARGO_PKG_VERSION")) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_registerUsbHidDescriptor(
    env: JniEnvPtr,
    _cls: JObject,
    interface_num: JInt,
    descriptor: JByteArray,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, descriptor) };
    let msg = match session().register_usb_hid_descriptor(interface_num as u8, &bytes) {
        Ok(()) => String::new(),
        Err(e) => e.to_string(),
    };
    unsafe { rust_to_jstring(env, &msg) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_feedUsbKeyReport(
    env: JniEnvPtr,
    _cls: JObject,
    interface_num: JInt,
    packet: JByteArray,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, packet) };
    let out = session()
        .feed_usb_key_report(interface_num as u8, &bytes)
        .unwrap_or_default();
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_usb0416ReadyFrame(
    env: JniEnvPtr,
    _cls: JObject,
) -> JByteArray {
    let frame = session().usb_0416_ready_frame();
    unsafe { vec_to_jbytes(env, &frame) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_feedUsb0416Voice(
    env: JniEnvPtr,
    _cls: JObject,
    packet: JByteArray,
    now_ms: JLong,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, packet) };
    let out = session().feed_usb_0416_voice(&bytes, now_ms.max(0) as u64);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_usb0416SetVoice(
    env: JniEnvPtr,
    _cls: JObject,
    active: JBoolean,
    now_ms: JLong,
) -> JString {
    let out = session().usb_0416_set_voice(active != 0, now_ms.max(0) as u64);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_tickUsb0416(
    env: JniEnvPtr,
    _cls: JObject,
    now_ms: JLong,
) -> JString {
    let out = session().tick_usb_0416(now_ms.max(0) as u64);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_initBleFiber0d(
    env: JniEnvPtr,
    _cls: JObject,
    firmware: JString,
    report_map: JByteArray,
    use_remote_mic: JBoolean,
) -> JString {
    let fw = unsafe { jstring_to_rust(env, firmware) };
    let map = unsafe { jbytes_to_vec(env, report_map) };
    let msg = match session().init_ble_fiber0d(&fw, &map, use_remote_mic != 0) {
        Ok(()) => String::new(),
        Err(e) => e.to_string(),
    };
    unsafe { rust_to_jstring(env, &msg) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_feedBleFiber0d(
    env: JniEnvPtr,
    _cls: JObject,
    report: JInt,
    data: JByteArray,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, data) };
    let out = session().feed_ble_fiber0d(report as u8, &bytes);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_initBleMsbc(
    env: JniEnvPtr,
    _cls: JObject,
    report_map: JByteArray,
    use_remote_mic: JBoolean,
) -> JString {
    let map = unsafe { jbytes_to_vec(env, report_map) };
    let msg = match session().init_ble_msbc(&map, use_remote_mic != 0) {
        Ok(()) => String::new(),
        Err(e) => e.to_string(),
    };
    unsafe { rust_to_jstring(env, &msg) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_feedBleMsbc(
    env: JniEnvPtr,
    _cls: JObject,
    report: JInt,
    data: JByteArray,
    now_ms: JLong,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, data) };
    let out = session().feed_ble_msbc(report as u8, &bytes, now_ms.max(0) as u64);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_bleAtvCapsCommand(
    env: JniEnvPtr,
    _cls: JObject,
) -> JByteArray {
    let cmd = session().ble_atv_caps_command();
    unsafe { vec_to_jbytes(env, &cmd) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_feedBleAtvCtl(
    env: JniEnvPtr,
    _cls: JObject,
    data: JByteArray,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, data) };
    let out = session().feed_ble_atv_ctl(&bytes);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_feedBleAtvRx(
    env: JniEnvPtr,
    _cls: JObject,
    data: JByteArray,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, data) };
    let out = session().feed_ble_atv_rx(&bytes);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_initBleGeneric(
    env: JniEnvPtr,
    _cls: JObject,
    report_map: JByteArray,
) -> JString {
    let map = unsafe { jbytes_to_vec(env, report_map) };
    let msg = match session().init_ble_generic(&map) {
        Ok(()) => String::new(),
        Err(e) => e.to_string(),
    };
    unsafe { rust_to_jstring(env, &msg) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_feedBleGeneric(
    env: JniEnvPtr,
    _cls: JObject,
    report: JInt,
    data: JByteArray,
) -> JString {
    let bytes = unsafe { jbytes_to_vec(env, data) };
    let out = session().feed_ble_generic(report as u8, &bytes);
    unsafe { rust_to_jstring(env, &json_str(&out)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_encodeWavPcm16k(
    env: JniEnvPtr,
    _cls: JObject,
    pcm: JByteArray,
) -> JByteArray {
    let bytes = unsafe { jbytes_to_vec(env, pcm) };
    let wav = session().encode_wav_pcm16k(&bytes);
    unsafe { vec_to_jbytes(env, &wav) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_loadPinyinDictionary(
    env: JniEnvPtr,
    _cls: JObject,
    content: JString,
) -> JString {
    let text = unsafe { jstring_to_rust(env, content) };
    let msg = match session().load_pinyin_dictionary(&text) {
        Ok(()) => String::new(),
        Err(e) => e.to_string(),
    };
    unsafe { rust_to_jstring(env, &msg) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_lookupNineKey(
    env: JniEnvPtr,
    _cls: JObject,
    digits: JString,
) -> JString {
    let d = unsafe { jstring_to_rust(env, digits) };
    let list = session().lookup_nine_key(&d);
    unsafe { rust_to_jstring(env, &json_str(&list)) }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn Java_org_remotehub_android_core_NativeBridge_migrateConfigJson(
    env: JniEnvPtr,
    _cls: JObject,
    raw_json: JString,
) -> JString {
    let text = unsafe { jstring_to_rust(env, raw_json) };
    let res = session()
        .migrate_config_json(&text)
        .unwrap_or_else(|e| format!("ERROR:{e}"));
    unsafe { rust_to_jstring(env, &res) }
}
