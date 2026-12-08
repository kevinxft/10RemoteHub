//! macOS 触控板（拖拽感知移动、连击序号点击、双向滚轮）、剪贴板、系统快捷键与程序图标提取。
//! 10RemoteHub 自身的动作、窗口与快捷指令均经 `PlatformBackend` 直接执行，此处绝不重复。

use crate::input::MouseButton;
use crate::keycodes::{mac_flags, mac_inherent_vk_flags, mac_vk};
use crate::keys::MediaKey;
use std::ffi::c_void;
use std::path::Path;
use std::process::{Command, Stdio};
use std::ptr;

#[repr(C)]
#[derive(Clone, Copy, Debug)]
struct CGPoint {
    x: f64,
    y: f64,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct CGSize {
    width: f64,
    height: f64,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct CGRect {
    origin: CGPoint,
    size: CGSize,
}

const HID_EVENT_TAP: u32 = 0;
const SCROLL_UNIT_LINE: u32 = 1;
const EV_LEFT_DOWN: u32 = 1;
const EV_LEFT_UP: u32 = 2;
const EV_RIGHT_DOWN: u32 = 3;
const EV_RIGHT_UP: u32 = 4;
const EV_MOUSE_MOVED: u32 = 5;
const EV_LEFT_DRAGGED: u32 = 6;
const EV_RIGHT_DRAGGED: u32 = 7;
const EV_OTHER_DOWN: u32 = 25;
const EV_OTHER_UP: u32 = 26;
const EV_OTHER_DRAGGED: u32 = 27;
const FIELD_CLICK_STATE: u32 = 1;
const FIELD_DELTA_X: u32 = 4;
const FIELD_DELTA_Y: u32 = 5;

#[link(name = "CoreGraphics", kind = "framework")]
unsafe extern "C" {
    fn CGEventCreate(source: *const c_void) -> *mut c_void;
    fn CGEventGetLocation(event: *const c_void) -> CGPoint;
    fn CGGetActiveDisplayList(max: u32, displays: *mut u32, count: *mut u32) -> i32;
    fn CGDisplayBounds(display: u32) -> CGRect;
    fn CGEventCreateKeyboardEvent(source: *const c_void, vk: u16, down: bool) -> *mut c_void;
    fn CGEventSetFlags(event: *mut c_void, flags: u64);
    fn CGEventCreateScrollWheelEvent2(
        source: *const c_void,
        units: u32,
        wheel_count: u32,
        wheel1: i32,
        wheel2: i32,
        wheel3: i32,
    ) -> *mut c_void;
    fn CGEventCreateMouseEvent(source: *const c_void, kind: u32, pos: CGPoint, button: u32) -> *mut c_void;
    fn CGEventSetIntegerValueField(event: *mut c_void, field: u32, value: i64);
    fn CGEventPost(tap: u32, event: *mut c_void);
    fn CGColorSpaceCreateDeviceRGB() -> *mut c_void;
    fn CGColorSpaceRelease(cs: *mut c_void);
    fn CGBitmapContextCreate(
        data: *mut c_void,
        width: usize,
        height: usize,
        bits_per_component: usize,
        bytes_per_row: usize,
        space: *mut c_void,
        bitmap_info: u32,
    ) -> *mut c_void;
    fn CGContextSetInterpolationQuality(ctx: *mut c_void, quality: i32);
    fn CGContextDrawImage(ctx: *mut c_void, rect: CGRect, image: *mut c_void);
    fn CGBitmapContextCreateImage(ctx: *mut c_void) -> *mut c_void;
    fn CGContextRelease(ctx: *mut c_void);
    fn CGImageRelease(image: *mut c_void);
    fn CGSGetSymbolicHotKeyValue(hot_key: u32, key_equiv: *mut u16, virtual_key: *mut u16, modifiers: *mut u32) -> i32;
    fn CGSIsSymbolicHotKeyEnabled(hot_key: u32) -> bool;
}

#[link(name = "CoreFoundation", kind = "framework")]
unsafe extern "C" {
    fn CFRelease(cf: *const c_void);
}

#[link(name = "AppKit", kind = "framework")]
unsafe extern "C" {}

#[link(name = "objc")]
unsafe extern "C" {
    fn objc_getClass(name: *const std::ffi::c_char) -> *mut c_void;
    fn sel_registerName(name: *const std::ffi::c_char) -> *mut c_void;
    fn objc_autoreleasePoolPush() -> *mut c_void;
    fn objc_autoreleasePoolPop(pool: *mut c_void);
    fn objc_msgSend();
}

fn post(ev: *mut c_void, what: &str) -> Result<(), String> {
    if ev.is_null() {
        return Err(format!("无法创建{what}事件，请确认已在「辅助功能」里允许 10RemoteHub"));
    }
    unsafe {
        CGEventPost(HID_EVENT_TAP, ev);
        CFRelease(ev);
    }
    Ok(())
}

fn cursor() -> CGPoint {
    unsafe {
        let ev = CGEventCreate(ptr::null());
        if ev.is_null() {
            return CGPoint { x: 0.0, y: 0.0 };
        }
        let p = CGEventGetLocation(ev);
        CFRelease(ev);
        p
    }
}

fn clamp_to_displays(target: CGPoint) -> CGPoint {
    let mut displays = [0u32; 16];
    let mut count = 0u32;
    if unsafe { CGGetActiveDisplayList(16, displays.as_mut_ptr(), &mut count) } != 0 || count == 0 {
        return target;
    }
    let mut best = target;
    let mut best_d = f64::INFINITY;
    for &d in &displays[..(count as usize).min(16)] {
        let r = unsafe { CGDisplayBounds(d) };
        if r.size.width <= 0.0 || r.size.height <= 0.0 {
            continue;
        }
        let cx = target.x.clamp(r.origin.x, r.origin.x + r.size.width - 1.0);
        let cy = target.y.clamp(r.origin.y, r.origin.y + r.size.height - 1.0);
        let dist = (target.x - cx).powi(2) + (target.y - cy).powi(2);
        if dist == 0.0 {
            return target;
        }
        if dist < best_d {
            best_d = dist;
            best = CGPoint { x: cx, y: cy };
        }
    }
    best
}

pub fn key_event(key: &str, down: bool, held_mods: &[&str]) -> Result<(), String> {
    let vk = mac_vk(key).ok_or_else(|| format!("macOS 不支持此按键：{key}"))?;
    let ev = unsafe { CGEventCreateKeyboardEvent(ptr::null(), vk, down) };
    if !ev.is_null() {
        unsafe { CGEventSetFlags(ev, mac_flags(held_mods) | mac_inherent_vk_flags(vk)) };
    }
    post(ev, "键盘")
}

pub fn media_key(key: MediaKey) -> Result<(), String> {
    let nx: isize = match key {
        MediaKey::VolumeUp => 0,
        MediaKey::VolumeDown => 1,
        MediaKey::Mute => 7,
        MediaKey::PlayPause => 16,
        MediaKey::NextTrack => 17,
        MediaKey::PrevTrack => 18,
    };
    unsafe {
        let pool = objc_autoreleasePoolPush();
        let cls = objc_getClass(c"NSEvent".as_ptr());
        let sel_other = sel_registerName(
            c"otherEventWithType:location:modifierFlags:timestamp:windowNumber:context:subtype:data1:data2:".as_ptr(),
        );
        let sel_cg = sel_registerName(c"CGEvent".as_ptr());
        if cls.is_null() {
            objc_autoreleasePoolPop(pool);
            return Err("无法初始化媒体键事件".to_string());
        }
        type MsgOther = unsafe extern "C" fn(
            *mut c_void,
            *mut c_void,
            usize,
            CGPoint,
            usize,
            f64,
            isize,
            *mut c_void,
            i16,
            isize,
            isize,
        ) -> *mut c_void;
        type MsgPtr = unsafe extern "C" fn(*mut c_void, *mut c_void) -> *mut c_void;
        let send_other: MsgOther = std::mem::transmute(objc_msgSend as *const ());
        let send_ptr: MsgPtr = std::mem::transmute(objc_msgSend as *const ());
        for flags in [0x0A00usize, 0x0B00usize] {
            let data1 = (nx << 16) | flags as isize;
            let ev = send_other(
                cls,
                sel_other,
                14,
                CGPoint { x: 0.0, y: 0.0 },
                flags,
                0.0,
                0,
                ptr::null_mut(),
                8,
                data1,
                -1,
            );
            if !ev.is_null() {
                let cg = send_ptr(ev, sel_cg);
                if !cg.is_null() {
                    CGEventPost(HID_EVENT_TAP, cg);
                }
            }
        }
        objc_autoreleasePoolPop(pool);
    }
    Ok(())
}

pub fn mouse_move(dx: i32, dy: i32, dragging: Option<MouseButton>) -> Result<(), String> {
    let cur = cursor();
    let next = clamp_to_displays(CGPoint {
        x: cur.x + f64::from(dx),
        y: cur.y + f64::from(dy),
    });
    let (kind, button) = match dragging {
        Some(MouseButton::Left) => (EV_LEFT_DRAGGED, 0),
        Some(MouseButton::Right) => (EV_RIGHT_DRAGGED, 1),
        Some(MouseButton::Middle) => (EV_OTHER_DRAGGED, 2),
        None => (EV_MOUSE_MOVED, 0),
    };
    let ev = unsafe { CGEventCreateMouseEvent(ptr::null(), kind, next, button) };
    if !ev.is_null() {
        unsafe {
            CGEventSetIntegerValueField(ev, FIELD_DELTA_X, i64::from(dx));
            CGEventSetIntegerValueField(ev, FIELD_DELTA_Y, i64::from(dy));
        }
    }
    post(ev, "鼠标移动")
}

pub fn mouse_button(button: MouseButton, down: bool, click_state: i64) -> Result<(), String> {
    let (kind, num) = match (button, down) {
        (MouseButton::Left, true) => (EV_LEFT_DOWN, 0),
        (MouseButton::Left, false) => (EV_LEFT_UP, 0),
        (MouseButton::Right, true) => (EV_RIGHT_DOWN, 1),
        (MouseButton::Right, false) => (EV_RIGHT_UP, 1),
        (MouseButton::Middle, true) => (EV_OTHER_DOWN, 2),
        (MouseButton::Middle, false) => (EV_OTHER_UP, 2),
    };
    let ev = unsafe { CGEventCreateMouseEvent(ptr::null(), kind, cursor(), num) };
    if !ev.is_null() {
        unsafe { CGEventSetIntegerValueField(ev, FIELD_CLICK_STATE, click_state.max(1)) };
    }
    post(ev, "鼠标点击")
}

pub fn cursor_position() -> Option<(f64, f64)> {
    let p = cursor();
    Some((p.x, p.y))
}

pub fn scroll(dx: i32, dy: i32) -> Result<(), String> {
    let ev = unsafe { CGEventCreateScrollWheelEvent2(ptr::null(), SCROLL_UNIT_LINE, 2, dy, dx, 0) };
    post(ev, "滚轮")
}

pub fn clipboard_get() -> Result<String, String> {
    let out = Command::new("/usr/bin/pbpaste")
        .env("LC_CTYPE", "UTF-8")
        .output()
        .map_err(|e| format!("读取剪贴板失败：{e}"))?;
    Ok(String::from_utf8_lossy(&out.stdout).to_string())
}

pub fn clipboard_set(text: &str) -> Result<(), String> {
    use std::io::Write;
    let mut child = Command::new("/usr/bin/pbcopy")
        .env("LC_CTYPE", "UTF-8")
        .stdin(Stdio::piped())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("写入剪贴板失败：{e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        stdin
            .write_all(text.as_bytes())
            .map_err(|e| format!("写入剪贴板失败：{e}"))?;
    }
    let status = child.wait().map_err(|e| format!("写入剪贴板失败：{e}"))?;
    if status.success() {
        Ok(())
    } else {
        Err("写入剪贴板失败".to_string())
    }
}

pub fn open_target(target: &str) -> Result<(), String> {
    let mut cmd = Command::new("/usr/bin/open");
    if Path::new(target).exists() || target.contains("://") {
        cmd.arg(target);
    } else {
        cmd.args(["-a", target]);
    }
    let out = cmd.output().map_err(|e| format!("无法打开：{e}"))?;
    if out.status.success() {
        Ok(())
    } else {
        let msg = String::from_utf8_lossy(&out.stderr).trim().to_string();
        Err(if msg.is_empty() { format!("无法打开 {target}") } else { msg })
    }
}

fn symbolic_hotkey_id(name: &str) -> Option<u32> {
    Some(match name {
        "menu_bar" => 7,
        "dock" => 8,
        "focus_next_window" => 9,
        "focus_toolbar" => 10,
        "focus_floating" => 11,
        "next_window" | "previous_window" => 27,
        "screenshot_full" => 28,
        "screenshot_full_clipboard" => 29,
        "screenshot_region" => 30,
        "screenshot_region_clipboard" => 31,
        "overview" => 32,
        "app_overview" => 33,
        "show_desktop" => 36,
        "toggle_dock" => 52,
        "status_menu" => 57,
        "previous_input" => 60,
        "next_input" => 61,
        "system_search" => 64,
        "finder_search" => 65,
        "space_left" => 79,
        "space_right" => 81,
        "screenshot" => 184,
        _ => return None,
    })
}

pub fn symbolic_hotkey(name: &str) -> Result<bool, String> {
    let Some(id) = symbolic_hotkey_id(name) else {
        return Ok(false);
    };
    unsafe {
        if !CGSIsSymbolicHotKeyEnabled(id) {
            return Ok(false);
        }
        let (mut equiv, mut vk, mut mods) = (0u16, 0u16, 0u32);
        if CGSGetSymbolicHotKeyValue(id, &mut equiv, &mut vk, &mut mods) != 0 {
            return Ok(false);
        }
        let mut flags = u64::from(mods) | mac_inherent_vk_flags(vk);
        if name == "previous_window" {
            flags |= 0x0002_0000 | 0x02;
        }
        for down in [true, false] {
            let ev = CGEventCreateKeyboardEvent(ptr::null(), vk, down);
            if !ev.is_null() {
                CGEventSetFlags(ev, flags);
            }
            post(ev, "系统快捷键")?;
        }
    }
    Ok(true)
}

unsafe fn scale_cg_image(src: *mut c_void, side: usize) -> *mut c_void {
    unsafe {
        let cs = CGColorSpaceCreateDeviceRGB();
        let ctx = CGBitmapContextCreate(ptr::null_mut(), side, side, 8, 0, cs, 1);
        CGColorSpaceRelease(cs);
        if ctx.is_null() {
            return ptr::null_mut();
        }
        CGContextSetInterpolationQuality(ctx, 3);
        let s = side as f64;
        CGContextDrawImage(
            ctx,
            CGRect {
                origin: CGPoint { x: 0.0, y: 0.0 },
                size: CGSize { width: s, height: s },
            },
            src,
        );
        let out = CGBitmapContextCreateImage(ctx);
        CGContextRelease(ctx);
        out
    }
}

pub fn icon_png(path: &str, size: u32) -> Option<Vec<u8>> {
    let cpath = std::ffi::CString::new(path).ok()?;
    unsafe {
        type MsgPtr0 = unsafe extern "C" fn(*mut c_void, *mut c_void) -> *mut c_void;
        type MsgPtrPtr = unsafe extern "C" fn(*mut c_void, *mut c_void, *const c_void) -> *mut c_void;
        type MsgCgImage =
            unsafe extern "C" fn(*mut c_void, *mut c_void, *mut CGRect, *mut c_void, *mut c_void) -> *mut c_void;
        type MsgRepr = unsafe extern "C" fn(*mut c_void, *mut c_void, usize, *mut c_void) -> *mut c_void;
        type MsgUsize = unsafe extern "C" fn(*mut c_void, *mut c_void) -> usize;
        type MsgVoid = unsafe extern "C" fn(*mut c_void, *mut c_void);
        let ptr0: MsgPtr0 = std::mem::transmute(objc_msgSend as *const ());
        let ptr_ptr: MsgPtrPtr = std::mem::transmute(objc_msgSend as *const ());
        let cg_image: MsgCgImage = std::mem::transmute(objc_msgSend as *const ());
        let repr: MsgRepr = std::mem::transmute(objc_msgSend as *const ());
        let usize0: MsgUsize = std::mem::transmute(objc_msgSend as *const ());
        let void0: MsgVoid = std::mem::transmute(objc_msgSend as *const ());
        let sel = |name: &std::ffi::CStr| sel_registerName(name.as_ptr());

        let pool = objc_autoreleasePoolPush();
        let out = (|| {
            let ws = ptr0(objc_getClass(c"NSWorkspace".as_ptr()), sel(c"sharedWorkspace"));
            let ns_path = ptr_ptr(
                objc_getClass(c"NSString".as_ptr()),
                sel(c"stringWithUTF8String:"),
                cpath.as_ptr().cast(),
            );
            if ws.is_null() || ns_path.is_null() {
                return None;
            }
            let image = ptr_ptr(ws, sel(c"iconForFile:"), ns_path);
            if image.is_null() {
                return None;
            }
            let side = f64::from(size);
            let mut rect = CGRect {
                origin: CGPoint { x: 0.0, y: 0.0 },
                size: CGSize { width: side, height: side },
            };
            let cg = cg_image(
                image,
                sel(c"CGImageForProposedRect:context:hints:"),
                &mut rect,
                ptr::null_mut(),
                ptr::null_mut(),
            );
            if cg.is_null() {
                return None;
            }
            let scaled = scale_cg_image(cg, size as usize);
            if scaled.is_null() {
                return None;
            }
            let alloc = ptr0(objc_getClass(c"NSBitmapImageRep".as_ptr()), sel(c"alloc"));
            let rep = ptr_ptr(alloc, sel(c"initWithCGImage:"), scaled.cast_const());
            CGImageRelease(scaled);
            if rep.is_null() {
                return None;
            }
            let props = ptr0(objc_getClass(c"NSDictionary".as_ptr()), sel(c"dictionary"));
            let data = repr(rep, sel(c"representationUsingType:properties:"), 4, props);
            let result = if data.is_null() {
                None
            } else {
                let len = usize0(data, sel(c"length"));
                let bytes = ptr0(data, sel(c"bytes")) as *const u8;
                (!bytes.is_null() && len > 0).then(|| std::slice::from_raw_parts(bytes, len).to_vec())
            };
            void0(rep, sel(c"release"));
            result
        })();
        objc_autoreleasePoolPop(pool);
        out
    }
}
