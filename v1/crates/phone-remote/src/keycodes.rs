//! 规范键名 → 各平台键码。表与 10RemoteHub 实机验证过的映射一致。
//! 放在与平台无关的模块里，两套表都能在任何系统上被单元测试覆盖。

/// macOS 虚拟键码（`kVK_*`）。
pub fn mac_vk(name: &str) -> Option<u16> {
    let code = match name {
        "a" => 0x00,
        "s" => 0x01,
        "d" => 0x02,
        "f" => 0x03,
        "h" => 0x04,
        "g" => 0x05,
        "z" => 0x06,
        "x" => 0x07,
        "c" => 0x08,
        "v" => 0x09,
        "b" => 0x0B,
        "q" => 0x0C,
        "w" => 0x0D,
        "e" => 0x0E,
        "r" => 0x0F,
        "y" => 0x10,
        "t" => 0x11,
        "1" => 0x12,
        "2" => 0x13,
        "3" => 0x14,
        "4" => 0x15,
        "6" => 0x16,
        "5" => 0x17,
        "=" => 0x18,
        "9" => 0x19,
        "7" => 0x1A,
        "-" => 0x1B,
        "8" => 0x1C,
        "0" => 0x1D,
        "]" => 0x1E,
        "o" => 0x1F,
        "u" => 0x20,
        "[" => 0x21,
        "i" => 0x22,
        "p" => 0x23,
        "enter" => 0x24,
        "l" => 0x25,
        "j" => 0x26,
        "'" => 0x27,
        "k" => 0x28,
        ";" => 0x29,
        "\\" => 0x2A,
        "," => 0x2B,
        "/" => 0x2C,
        "n" => 0x2D,
        "m" => 0x2E,
        "." => 0x2F,
        "tab" => 0x30,
        "space" => 0x31,
        "`" => 0x32,
        "backspace" => 0x33,
        "esc" => 0x35,
        "cmd" => 0x37,
        "shift" => 0x38,
        "alt" => 0x3A,
        "ctrl" => 0x3B,
        "f17" => 0x40,
        "f18" => 0x4F,
        "f19" => 0x50,
        "f20" => 0x5A,
        "f5" => 0x60,
        "f6" => 0x61,
        "f7" => 0x62,
        "f3" => 0x63,
        "f8" => 0x64,
        "f9" => 0x65,
        "f11" => 0x67,
        "f13" => 0x69,
        "f16" => 0x6A,
        "f14" => 0x6B,
        "f10" => 0x6D,
        "f12" => 0x6F,
        "f15" => 0x71,
        // Mac 键盘没有 Insert，沿用 Help 键位（多数应用当 Insert 处理）。
        "insert" => 0x72,
        "home" => 0x73,
        "pageup" => 0x74,
        "delete" => 0x75,
        "f4" => 0x76,
        "end" => 0x77,
        "f2" => 0x78,
        "pagedown" => 0x79,
        "f1" => 0x7A,
        "left" => 0x7B,
        "right" => 0x7C,
        "down" => 0x7D,
        "up" => 0x7E,
        _ => return None,
    };
    Some(code)
}

/// macOS `CGEventFlags`：通用修饰位 + 左侧设备位（区分左右修饰键的应用需要）。
pub fn mac_modifier_flag(name: &str) -> u64 {
    match name {
        "shift" => 0x0002_0000 | 0x02,
        "ctrl" => 0x0004_0000 | 0x01,
        "alt" => 0x0008_0000 | 0x20,
        "cmd" => 0x0010_0000 | 0x08,
        _ => 0,
    }
}

pub fn mac_flags(mods: &[&str]) -> u64 {
    mods.iter().fold(0, |acc, m| acc | mac_modifier_flag(m))
}

/// macOS 方向键、功能键、导航键与数字小键盘固有的非修饰 `CGEventFlags`
///（`NumericPad 0x0020_0000` / `Help 0x0040_0000` / `SecondaryFn 0x0080_0000`，对齐 PR #15）。
pub fn mac_inherent_vk_flags(vk: u16) -> u64 {
    const NUM_PAD: u64 = 0x0020_0000;
    const HELP: u64 = 0x0040_0000;
    const SECONDARY_FN: u64 = 0x0080_0000;
    match vk {
        0x7B..=0x7E => NUM_PAD | SECONDARY_FN,
        0x72 => HELP | SECONDARY_FN,
        0x41 | 0x43 | 0x45 | 0x4B | 0x4C | 0x4E | 0x51..=0x59 | 0x5B | 0x5C => NUM_PAD,
        0x3F
        | 0x40
        | 0x47
        | 0x4F
        | 0x50
        | 0x5A
        | 0x60..=0x65
        | 0x67
        | 0x69..=0x6B
        | 0x6D
        | 0x6F
        | 0x71
        | 0x73..=0x7A => SECONDARY_FN,
        _ => 0,
    }
}

/// Windows 虚拟键码与是否为扩展键。
pub fn win_vk(name: &str) -> Option<(u16, bool)> {
    if name.len() == 1 {
        let b = name.as_bytes()[0];
        if b.is_ascii_lowercase() {
            return Some((0x41 + u16::from(b - b'a'), false));
        }
        if b.is_ascii_digit() {
            return Some((0x30 + u16::from(b - b'0'), false));
        }
    }
    if let Some(n) = name.strip_prefix('f').and_then(|r| r.parse::<u16>().ok()) {
        if (1..=24).contains(&n) {
            return Some((0x70 + (n - 1), false));
        }
    }
    let pair = match name {
        "-" => (0xBD, false),
        "=" => (0xBB, false),
        "[" => (0xDB, false),
        "]" => (0xDD, false),
        "\\" => (0xDC, false),
        ";" => (0xBA, false),
        "'" => (0xDE, false),
        "," => (0xBC, false),
        "." => (0xBE, false),
        "/" => (0xBF, false),
        "`" => (0xC0, false),
        "backspace" => (0x08, false),
        "tab" => (0x09, false),
        "enter" => (0x0D, false),
        "shift" => (0x10, false),
        "ctrl" => (0x11, false),
        "alt" => (0x12, false),
        "esc" => (0x1B, false),
        "space" => (0x20, false),
        "pageup" => (0x21, true),
        "pagedown" => (0x22, true),
        "end" => (0x23, true),
        "home" => (0x24, true),
        "left" => (0x25, true),
        "up" => (0x26, true),
        "right" => (0x27, true),
        "down" => (0x28, true),
        "print_screen" => (0x2C, true),
        "insert" => (0x2D, true),
        "delete" => (0x2E, true),
        "cmd" => (0x5B, true),
        _ => return None,
    };
    Some(pair)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 手机端 key-picker / 快捷键预设能发出的全部键名，两个平台都必须有键码（mac 的 F21+ 与 PrintScreen 除外）。
    #[test]
    fn every_client_key_has_a_code() {
        let mut names: Vec<String> = Vec::new();
        names.extend(('a'..='z').map(|c| c.to_string()));
        names.extend(('0'..='9').map(|c| c.to_string()));
        names.extend((1..=12).map(|n| format!("f{n}")));
        for s in [
            "enter", "tab", "esc", "space", "backspace", "delete", "insert", "up", "down", "left", "right",
            "home", "end", "pageup", "pagedown", "-", "=", "[", "]", "\\", ";", "'", ",", ".", "/", "`",
            "ctrl", "shift", "alt", "cmd",
        ] {
            names.push(s.to_string());
        }
        for n in &names {
            assert!(mac_vk(n).is_some(), "mac 缺键码: {n}");
            assert!(win_vk(n).is_some(), "win 缺键码: {n}");
        }
        assert_eq!(win_vk("f24"), Some((0x87, false)));
    }

    #[test]
    fn flags_combine() {
        assert_eq!(mac_flags(&["cmd", "shift"]), 0x0010_0008 | 0x0002_0002);
        assert_eq!(mac_flags(&[]), 0);
        assert_eq!(mac_inherent_vk_flags(mac_vk("left").unwrap()), 0x0020_0000 | 0x0080_0000);
        assert_eq!(mac_inherent_vk_flags(mac_vk("f5").unwrap()), 0x0080_0000);
        assert_eq!(mac_inherent_vk_flags(mac_vk("space").unwrap()), 0);
    }
}
