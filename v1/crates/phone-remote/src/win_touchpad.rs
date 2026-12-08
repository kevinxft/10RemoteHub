//! Windows 触控板（横纵双向滚轮、鼠标按键）、剪贴板与程序图标提取。
//! 鼠标相对移动与 10RemoteHub 自身动作均经 `PlatformBackend` 直接执行，此处绝不重复。

use crate::input::MouseButton;
use crate::keycodes::win_vk;
use crate::keys::MediaKey;
use std::ffi::c_void;
use std::mem::size_of;
use windows_sys::Win32::Foundation::{GlobalFree, POINT};
use windows_sys::Win32::System::DataExchange::{
    CloseClipboard, EmptyClipboard, GetClipboardData, IsClipboardFormatAvailable, OpenClipboard, SetClipboardData,
};
use windows_sys::Win32::System::Memory::{GMEM_MOVEABLE, GlobalAlloc, GlobalLock, GlobalUnlock};
use windows_sys::Win32::System::Shutdown::LockWorkStation;
use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
    INPUT, INPUT_0, INPUT_KEYBOARD, INPUT_MOUSE, KEYBDINPUT, KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, MAPVK_VK_TO_VSC,
    MOUSEEVENTF_HWHEEL, MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP, MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP,
    MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP, MOUSEEVENTF_WHEEL, MOUSEINPUT, MapVirtualKeyW, SendInput,
};
use windows_sys::Win32::UI::Shell::ShellExecuteW;
use windows_sys::Win32::UI::WindowsAndMessaging::{GetCursorPos, SW_SHOWNORMAL};

const CF_UNICODETEXT: u32 = 13;

fn send(inputs: &[INPUT]) -> Result<(), String> {
    if inputs.is_empty() {
        return Ok(());
    }
    let sent = unsafe { SendInput(inputs.len() as u32, inputs.as_ptr(), size_of::<INPUT>() as i32) };
    if sent == 0 {
        return Err("按键没有发出去（目标窗口可能以管理员身份运行）".to_string());
    }
    Ok(())
}

fn key_input(vk: u16, extended: bool, down: bool) -> INPUT {
    let mut flags = 0u32;
    if extended {
        flags |= KEYEVENTF_EXTENDEDKEY;
    }
    if !down {
        flags |= KEYEVENTF_KEYUP;
    }
    INPUT {
        r#type: INPUT_KEYBOARD,
        Anonymous: INPUT_0 {
            ki: KEYBDINPUT {
                wVk: vk,
                wScan: unsafe { MapVirtualKeyW(u32::from(vk), MAPVK_VK_TO_VSC) } as u16,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn mouse_input(dx: i32, dy: i32, data: i32, flags: u32) -> INPUT {
    INPUT {
        r#type: INPUT_MOUSE,
        Anonymous: INPUT_0 {
            mi: MOUSEINPUT {
                dx,
                dy,
                mouseData: data as u32,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            },
        },
    }
}

fn cursor() -> Option<(i32, i32)> {
    let mut p = POINT { x: 0, y: 0 };
    (unsafe { GetCursorPos(&mut p) } != 0).then_some((p.x, p.y))
}

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(Some(0)).collect()
}

fn open_clipboard() -> Result<(), String> {
    for _ in 0..10 {
        if unsafe { OpenClipboard(std::ptr::null_mut()) } != 0 {
            return Ok(());
        }
        std::thread::sleep(std::time::Duration::from_millis(20));
    }
    Err("剪贴板正被其他程序占用，请稍后再试".to_string())
}

pub fn key_event(key: &str, down: bool, held_mods: &[&str]) -> Result<(), String> {
    let (vk, ext) = win_vk(key).ok_or_else(|| format!("Windows 不支持此按键：{key}"))?;
    // 「按住切换应用」：Alt 按住时 Tab 按下后停 25ms 再抬起，避免 Windows 10/11 切换器丢掉短促脉冲。
    if !down && key == "tab" && held_mods.contains(&"alt") {
        std::thread::sleep(std::time::Duration::from_millis(25));
    }
    send(&[key_input(vk, ext, down)])
}

pub fn media_key(key: MediaKey) -> Result<(), String> {
    let vk = match key {
        MediaKey::Mute => 0xAD,
        MediaKey::VolumeDown => 0xAE,
        MediaKey::VolumeUp => 0xAF,
        MediaKey::NextTrack => 0xB0,
        MediaKey::PrevTrack => 0xB1,
        MediaKey::PlayPause => 0xB3,
    };
    send(&[key_input(vk, true, true), key_input(vk, true, false)])
}

pub fn mouse_button(button: MouseButton, down: bool) -> Result<(), String> {
    let flag = match (button, down) {
        (MouseButton::Left, true) => MOUSEEVENTF_LEFTDOWN,
        (MouseButton::Left, false) => MOUSEEVENTF_LEFTUP,
        (MouseButton::Right, true) => MOUSEEVENTF_RIGHTDOWN,
        (MouseButton::Right, false) => MOUSEEVENTF_RIGHTUP,
        (MouseButton::Middle, true) => MOUSEEVENTF_MIDDLEDOWN,
        (MouseButton::Middle, false) => MOUSEEVENTF_MIDDLEUP,
    };
    send(&[mouse_input(0, 0, 0, flag)])
}

pub fn cursor_position() -> Option<(f64, f64)> {
    cursor().map(|(x, y)| (f64::from(x), f64::from(y)))
}

pub fn scroll(dx: i32, dy: i32) -> Result<(), String> {
    let mut batch = Vec::with_capacity(2);
    if dy != 0 {
        batch.push(mouse_input(0, 0, dy, MOUSEEVENTF_WHEEL));
    }
    if dx != 0 {
        batch.push(mouse_input(0, 0, dx, MOUSEEVENTF_HWHEEL));
    }
    send(&batch)
}

pub fn clipboard_get() -> Result<String, String> {
    open_clipboard()?;
    let result = unsafe {
        if IsClipboardFormatAvailable(CF_UNICODETEXT) == 0 {
            Ok(String::new())
        } else {
            let handle = GetClipboardData(CF_UNICODETEXT);
            if handle.is_null() {
                Ok(String::new())
            } else {
                let ptr = GlobalLock(handle) as *const u16;
                if ptr.is_null() {
                    Err("读取剪贴板失败".to_string())
                } else {
                    let mut len = 0usize;
                    while *ptr.add(len) != 0 && len < 4 * 1024 * 1024 {
                        len += 1;
                    }
                    let text = String::from_utf16_lossy(std::slice::from_raw_parts(ptr, len));
                    GlobalUnlock(handle);
                    Ok(text)
                }
            }
        }
    };
    unsafe { CloseClipboard() };
    result
}

pub fn clipboard_set(text: &str) -> Result<(), String> {
    let data = wide(text);
    open_clipboard()?;
    let result = unsafe {
        EmptyClipboard();
        let mem = GlobalAlloc(GMEM_MOVEABLE, data.len() * 2);
        if mem.is_null() {
            Err("写入剪贴板失败".to_string())
        } else {
            let dst = GlobalLock(mem) as *mut u16;
            if dst.is_null() {
                GlobalFree(mem);
                Err("写入剪贴板失败".to_string())
            } else {
                std::ptr::copy_nonoverlapping(data.as_ptr(), dst, data.len());
                GlobalUnlock(mem);
                if SetClipboardData(CF_UNICODETEXT, mem).is_null() {
                    GlobalFree(mem);
                    Err("写入剪贴板失败".to_string())
                } else {
                    Ok(())
                }
            }
        }
    };
    unsafe { CloseClipboard() };
    result
}

pub fn lock_screen() -> Result<(), String> {
    if unsafe { LockWorkStation() } != 0 {
        Ok(())
    } else {
        Err("锁屏失败".to_string())
    }
}

pub fn open_target(target: &str) -> Result<(), String> {
    let verb = wide("open");
    let file = wide(target);
    let code = unsafe {
        ShellExecuteW(
            std::ptr::null_mut(),
            verb.as_ptr(),
            file.as_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            SW_SHOWNORMAL,
        )
    } as isize;
    if code > 32 {
        Ok(())
    } else {
        Err(format!("无法打开 {target}（错误码 {code}）"))
    }
}

pub fn icon_png(path: &str, size: u32) -> Option<Vec<u8>> {
    #[link(name = "ole32")]
    unsafe extern "system" {
        fn CoInitializeEx(pv_reserved: *const c_void, dw_coinit: u32) -> i32;
        fn CoUninitialize();
    }
    const COINIT_APARTMENTTHREADED: u32 = 0x2;
    // SHGetFileInfoW 解析 `.lnk` 快捷方式目标图标前要求当前连接线程初始化 COM。
    let hr = unsafe { CoInitializeEx(std::ptr::null(), COINIT_APARTMENTTHREADED) };
    let png = shell_icon_png(path, size);
    if hr == 0 || hr == 1 {
        unsafe { CoUninitialize() };
    }
    png
}

fn shell_icon_png(path: &str, _size: u32) -> Option<Vec<u8>> {
    use windows_sys::Win32::Graphics::Gdi::{
        BI_RGB, BITMAP, BITMAPINFO, BITMAPINFOHEADER, CreateCompatibleDC, DIB_RGB_COLORS, DeleteDC, DeleteObject,
        GetDIBits, GetObjectW,
    };
    use windows_sys::Win32::Storage::FileSystem::FILE_ATTRIBUTE_NORMAL;
    use windows_sys::Win32::UI::Shell::{SHFILEINFOW, SHGFI_ICON, SHGFI_LARGEICON, SHGetFileInfoW};
    use windows_sys::Win32::UI::WindowsAndMessaging::{DestroyIcon, GetIconInfo, ICONINFO};

    let wide_path = wide(path);
    let mut info: SHFILEINFOW = unsafe { std::mem::zeroed() };
    let ok = unsafe {
        SHGetFileInfoW(
            wide_path.as_ptr(),
            FILE_ATTRIBUTE_NORMAL,
            &mut info,
            size_of::<SHFILEINFOW>() as u32,
            SHGFI_ICON | SHGFI_LARGEICON,
        )
    };
    if ok == 0 || info.hIcon.is_null() {
        return None;
    }
    let hicon = info.hIcon;
    let mut ii: ICONINFO = unsafe { std::mem::zeroed() };
    if unsafe { GetIconInfo(hicon, &mut ii) } == 0 {
        unsafe { DestroyIcon(hicon) };
        return None;
    }
    let read_bits = |bitmap: windows_sys::Win32::Graphics::Gdi::HBITMAP, side: i32| -> Option<Vec<u8>> {
        if bitmap.is_null() {
            return None;
        }
        let mut bmi: BITMAPINFO = unsafe { std::mem::zeroed() };
        bmi.bmiHeader = BITMAPINFOHEADER {
            biSize: size_of::<BITMAPINFOHEADER>() as u32,
            biWidth: side,
            biHeight: -side,
            biPlanes: 1,
            biBitCount: 32,
            biCompression: BI_RGB,
            ..unsafe { std::mem::zeroed() }
        };
        let mut buf = vec![0u8; (side * side * 4) as usize];
        let dc = unsafe { CreateCompatibleDC(std::ptr::null_mut()) };
        let lines = unsafe {
            GetDIBits(dc, bitmap, 0, side as u32, buf.as_mut_ptr().cast(), &mut bmi, DIB_RGB_COLORS)
        };
        unsafe { DeleteDC(dc) };
        (lines == side).then_some(buf)
    };
    let side = {
        let mut bm: BITMAP = unsafe { std::mem::zeroed() };
        let got = if ii.hbmColor.is_null() {
            0
        } else {
            unsafe { GetObjectW(ii.hbmColor, size_of::<BITMAP>() as i32, (&mut bm as *mut BITMAP).cast()) }
        };
        if got > 0 && bm.bmWidth > 0 && bm.bmWidth == bm.bmHeight && bm.bmWidth <= 256 {
            bm.bmWidth
        } else {
            32
        }
    };
    let color = read_bits(ii.hbmColor, side);
    let mask = read_bits(ii.hbmMask, side);
    unsafe {
        if !ii.hbmColor.is_null() {
            DeleteObject(ii.hbmColor);
        }
        if !ii.hbmMask.is_null() {
            DeleteObject(ii.hbmMask);
        }
        DestroyIcon(hicon);
    }
    let mut bgra = color?;
    let has_alpha = bgra.chunks_exact(4).any(|px| px[3] != 0);
    let mut rgba = Vec::with_capacity(bgra.len());
    for (i, px) in bgra.chunks_exact_mut(4).enumerate() {
        let alpha = if has_alpha {
            px[3]
        } else {
            match &mask {
                Some(m) if m[i * 4] != 0 => 0,
                _ => 255,
            }
        };
        rgba.extend_from_slice(&[px[2], px[1], px[0], alpha]);
    }
    let mut out = Vec::new();
    {
        let mut enc = png::Encoder::new(&mut out, side as u32, side as u32);
        enc.set_color(png::ColorType::Rgba);
        enc.set_depth(png::BitDepth::Eight);
        let mut writer = enc.write_header().ok()?;
        writer.write_image_data(&rgba).ok()?;
    }
    Some(out)
}
