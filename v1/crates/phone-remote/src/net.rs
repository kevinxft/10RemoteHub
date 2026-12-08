//! 本机局域网 IPv4 探测（过滤代理 TUN、VPN 与虚拟网卡）和主机名。

use std::net::{SocketAddr, UdpSocket};

pub fn detect_hostname() -> String {
    if let Ok(h) = std::env::var("COMPUTERNAME") {
        let t = h.trim();
        if !t.is_empty() {
            return t.to_string();
        }
    }
    if let Ok(h) = std::env::var("HOSTNAME") {
        let t = h.trim().trim_end_matches(".local");
        if !t.is_empty() {
            return t.to_string();
        }
    }
    #[cfg(unix)]
    if let Ok(out) = std::process::Command::new("/bin/hostname")
        .arg("-s")
        .output()
    {
        if out.status.success() {
            let s = String::from_utf8_lossy(&out.stdout).trim().to_string();
            if !s.is_empty() {
                return s;
            }
        }
    }
    "Computer".to_string()
}

#[cfg_attr(not(unix), allow(dead_code))]
fn is_virtual_iface_name(name: &str) -> bool {
    let lower = name.trim().trim_end_matches(':').to_ascii_lowercase();
    lower.starts_with("lo")
        || lower.starts_with("utun")
        || lower.starts_with("tun")
        || lower.starts_with("tap")
        || lower.starts_with("bridge")
        || lower.starts_with("awdl")
        || lower.starts_with("llw")
        || lower.starts_with("anpi")
        || lower.starts_with("docker")
        || lower.starts_with("veth")
        || lower.starts_with("vmnet")
        || lower.starts_with("vboxnet")
        || lower.starts_with("tailscale")
        || lower.starts_with("wg")
}

fn is_usable_lan_ipv4(ip: std::net::Ipv4Addr) -> bool {
    if ip.is_loopback() || ip.is_unspecified() || ip.is_link_local() || ip.is_broadcast() || ip.is_multicast() {
        return false;
    }
    let [a, b, _, _] = ip.octets();
    // Skip proxy TUN fake-IP range (198.18.0.0/15, e.g. Clash/Mihomo/Surge 198.19.0.1)
    if a == 198 && (b == 18 || b == 19) {
        return false;
    }
    // Skip CGNAT / Tailscale overlay range (100.64.0.0/10)
    if a == 100 && (64..=127).contains(&b) {
        return false;
    }
    true
}

#[cfg_attr(not(unix), allow(dead_code))]
fn lan_ip_priority(iface: &str, ip: std::net::Ipv4Addr) -> (u8, u8) {
    let [a, b, _, _] = ip.octets();
    let range_rank = if a == 192 && b == 168 {
        0
    } else if a == 172 && (16..=31).contains(&b) {
        1
    } else if a == 10 {
        2
    } else {
        3
    };
    let iface_lower = iface.to_ascii_lowercase();
    let iface_rank = if iface_lower == "en0" || iface_lower.contains("wi-fi") || iface_lower.contains("wlan") {
        0
    } else if iface_lower.starts_with("en") || iface_lower.starts_with("eth") {
        1
    } else {
        2
    };
    (range_rank, iface_rank)
}

#[cfg(unix)]
fn parse_unix_ifconfig_lan_ips(raw: &str) -> Vec<String> {
    let mut found: Vec<((u8, u8), String)> = Vec::new();
    let mut current_iface = String::new();
    for line in raw.lines() {
        if !line.starts_with(' ') && !line.starts_with('\t') {
            if let Some(name) = line.split(':').next() {
                current_iface = name.trim().to_string();
            }
            continue;
        }
        if current_iface.is_empty() || is_virtual_iface_name(&current_iface) {
            continue;
        }
        let trimmed = line.trim();
        let addr_str = if let Some(rest) = trimmed.strip_prefix("inet ") {
            rest.split_whitespace().next()
        } else {
            None
        };
        if let Some(s) = addr_str {
            let clean = s.strip_prefix("addr:").unwrap_or(s);
            if let Ok(ip) = clean.parse::<std::net::Ipv4Addr>() {
                if is_usable_lan_ipv4(ip) {
                    let prio = lan_ip_priority(&current_iface, ip);
                    let ip_str = ip.to_string();
                    if !found.iter().any(|(_, existing)| existing == &ip_str) {
                        found.push((prio, ip_str));
                    }
                }
            }
        }
    }
    found.sort_by_key(|(prio, _)| *prio);
    found.into_iter().map(|(_, ip)| ip).collect()
}

/// 按网卡名过滤虚拟网卡、按地址段过滤代理 TUN / VPN，再按「家用网段 + Wi-Fi/有线优先」排序。
fn rank_candidates(cands: Vec<(String, std::net::Ipv4Addr)>) -> Vec<String> {
    let mut found: Vec<((u8, u8), String)> = Vec::new();
    for (iface, ip) in cands {
        if is_virtual_iface_name(&iface) || !is_usable_lan_ipv4(ip) {
            continue;
        }
        let s = ip.to_string();
        if !found.iter().any(|(_, e)| e == &s) {
            found.push((lan_ip_priority(&iface, ip), s));
        }
    }
    found.sort_by_key(|(prio, _)| *prio);
    found.into_iter().map(|(_, ip)| ip).collect()
}

/// 解析 Linux `ip -o -4 addr show` 的输出（没有 ifconfig 的系统上用）。
#[cfg_attr(not(unix), allow(dead_code))]
fn parse_ip_addr_output(raw: &str) -> Vec<String> {
    let cands = raw
        .lines()
        .filter_map(|line| {
            let mut parts = line.split_whitespace();
            let _idx = parts.next()?;
            let iface = parts.next()?.trim_end_matches(':').to_string();
            let _family = parts.next().filter(|f| *f == "inet")?;
            let addr = parts.next()?.split('/').next()?.parse().ok()?;
            Some((iface, addr))
        })
        .collect();
    rank_candidates(cands)
}

#[cfg(windows)]
mod win {
    use std::net::Ipv4Addr;
    use windows_sys::Win32::NetworkManagement::IpHelper::{
        GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER, GAA_FLAG_SKIP_MULTICAST, GetAdaptersAddresses,
        IP_ADAPTER_ADDRESSES_LH,
    };
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};

    const ERROR_BUFFER_OVERFLOW: u32 = 111;
    const IF_TYPE_ETHERNET: u32 = 6;
    const IF_TYPE_WIFI: u32 = 71;
    const OPER_UP: i32 = 1;
    /// 常见虚拟网卡（虚拟机、容器、代理 TUN、VPN、蓝牙）的名称片段。
    const VIRTUAL_HINTS: [&str; 17] = [
        "vethernet", "vmware", "virtualbox", "hyper-v", "tap-", "wintun", "clash", "mihomo", "meta tunnel",
        "tailscale", "zerotier", "wireguard", "loopback", "bluetooth", "npcap", "docker", "wsl",
    ];

    unsafe fn wide_to_string(p: *const u16) -> String {
        if p.is_null() {
            return String::new();
        }
        let mut len = 0usize;
        while unsafe { *p.add(len) } != 0 && len < 512 {
            len += 1;
        }
        String::from_utf16_lossy(unsafe { std::slice::from_raw_parts(p, len) })
    }

    /// 枚举「已连接」的有线 / Wi-Fi 网卡上的 IPv4 地址。返回 (伪网卡名, 地址)，伪名带 eth/wlan 前缀供排序。
    pub fn adapter_ipv4s() -> Vec<(String, Ipv4Addr)> {
        let mut size: u32 = 16 * 1024;
        let mut buf: Vec<u64> = Vec::new();
        let flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
        let mut rc = ERROR_BUFFER_OVERFLOW;
        for _ in 0..3 {
            buf = vec![0u64; (size as usize).div_ceil(8)];
            rc = unsafe {
                GetAdaptersAddresses(
                    u32::from(AF_INET),
                    flags,
                    std::ptr::null(),
                    buf.as_mut_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>(),
                    &mut size,
                )
            };
            if rc != ERROR_BUFFER_OVERFLOW {
                break;
            }
        }
        if rc != 0 {
            return Vec::new();
        }
        let mut out = Vec::new();
        let mut cur = buf.as_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
        while !cur.is_null() {
            let a = unsafe { &*cur };
            cur = a.Next;
            if a.OperStatus != OPER_UP || !(a.IfType == IF_TYPE_ETHERNET || a.IfType == IF_TYPE_WIFI) {
                continue;
            }
            let name = unsafe { wide_to_string(a.FriendlyName) };
            let desc = unsafe { wide_to_string(a.Description) };
            let both = format!("{name} {desc}").to_lowercase();
            if VIRTUAL_HINTS.iter().any(|h| both.contains(h)) {
                continue;
            }
            let prefix = if a.IfType == IF_TYPE_WIFI { "wlan" } else { "eth" };
            let mut uni = a.FirstUnicastAddress;
            while !uni.is_null() {
                let u = unsafe { &*uni };
                uni = u.Next;
                let sa = u.Address.lpSockaddr;
                if sa.is_null() || unsafe { (*sa).sa_family } != AF_INET {
                    continue;
                }
                let sin = unsafe { &*(sa.cast::<SOCKADDR_IN>()) };
                let raw = unsafe { sin.sin_addr.S_un.S_addr };
                out.push((format!("{prefix}:{name}"), Ipv4Addr::from(u32::from_be(raw))));
            }
        }
        out
    }
}

/// Detect the computer's real LAN IPv4 addresses, filtering out proxy TUN (`198.18.0.0/15`)
/// and VPN/Tailscale (`100.64.0.0/10`, `utun*`) virtual interfaces.
pub fn detect_local_ipv4s() -> Vec<String> {
    // Windows 只靠路由探测时，开着代理 TUN（如 Clash 的 TUN 模式）会只探到 198.18.x 而被过滤光，
    // 二维码退成 127.0.0.1、手机连不上。所以先按网卡枚举。
    #[cfg(windows)]
    let mut ips: Vec<String> = rank_candidates(win::adapter_ipv4s());
    #[cfg(not(windows))]
    let mut ips: Vec<String> = Vec::new();

    #[cfg(unix)]
    {
        match std::process::Command::new("/sbin/ifconfig").output() {
            Ok(out) if out.status.success() => {
                ips = parse_unix_ifconfig_lan_ips(&String::from_utf8_lossy(&out.stdout));
            }
            _ => {
                if let Ok(out) = std::process::Command::new("ip").args(["-o", "-4", "addr", "show"]).output() {
                    if out.status.success() {
                        ips = parse_ip_addr_output(&String::from_utf8_lossy(&out.stdout));
                    }
                }
            }
        }
    }

    // UDP routing-table probe (fallback), skipping proxy TUN & CGNAT ranges.
    for probe in ["192.168.1.1:80", "10.0.0.1:80", "8.8.8.8:80", "192.0.2.1:80"] {
        if let Ok(sock) = UdpSocket::bind("0.0.0.0:0") {
            if sock.connect(probe).is_ok() {
                if let Ok(SocketAddr::V4(v4)) = sock.local_addr() {
                    let ip = *v4.ip();
                    if is_usable_lan_ipv4(ip) {
                        let s = ip.to_string();
                        if !ips.contains(&s) {
                            ips.push(s);
                        }
                    }
                }
            }
        }
    }

    if ips.is_empty() {
        ips.push("127.0.0.1".to_string());
    }
    ips
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(unix)]
    #[test]
    fn filters_virtual_and_proxy_addresses() {
        let raw = "lo0: flags=8049<UP,LOOPBACK>\n\tinet 127.0.0.1 netmask 0xff000000\n\
utun4: flags=8051<UP>\n\tinet 198.18.0.1 --> 198.18.0.1\n\
en0: flags=8863<UP>\n\tinet 192.168.1.20 netmask 0xffffff00\n\
en7: flags=8863<UP>\n\tinet 10.0.0.8 netmask 0xff000000\n\
en9: flags=8863<UP>\n\tinet 100.64.0.2 netmask 0xff000000\n";
        assert_eq!(parse_unix_ifconfig_lan_ips(raw), vec!["192.168.1.20", "10.0.0.8"]);
    }

    #[test]
    fn rejects_cgnat_and_tun_ranges() {
        assert!(!is_usable_lan_ipv4("198.19.0.1".parse().unwrap()));
        assert!(!is_usable_lan_ipv4("100.64.0.1".parse().unwrap()));
        assert!(is_usable_lan_ipv4("172.20.1.1".parse().unwrap()));
    }

    #[test]
    fn parses_linux_ip_addr_and_skips_tun_vpn_docker() {
        let raw = "1: lo    inet 127.0.0.1/8 scope host lo\n\
2: enp4s0    inet 192.168.1.30/24 brd 192.168.1.255 scope global enp4s0\n\
3: us-tun    inet 198.18.0.1/30 scope global us-tun\n\
4: tailscale0    inet 100.64.0.9/32 scope global tailscale0\n\
5: docker0    inet 172.17.0.1/16 scope global docker0\n";
        assert_eq!(parse_ip_addr_output(raw), vec!["192.168.1.30"]);
    }

    #[test]
    fn ranks_wifi_and_home_ranges_first() {
        let cands = vec![
            ("eth:以太网 2".to_string(), "10.1.2.3".parse().unwrap()),
            ("wlan:WLAN".to_string(), "192.168.0.8".parse().unwrap()),
            ("eth:Clash".to_string(), "198.18.0.1".parse().unwrap()),
        ];
        assert_eq!(rank_candidates(cands), vec!["192.168.0.8", "10.1.2.3"]);
    }
}
