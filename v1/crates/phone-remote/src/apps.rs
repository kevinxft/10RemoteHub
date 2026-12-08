//! 枚举本机「可打开的程序」候选，供「可打开项」面板勾选。不需要管理员权限，不依赖额外库。
//! - macOS：`/Applications`、`/System/Applications`（含 Utilities）、`~/Applications` 下的 `.app`；
//! - Windows：开始菜单（全局与当前用户）里的 `.lnk` 快捷方式。

use serde::Serialize;
use std::path::{Path, PathBuf};

pub const MAX_CANDIDATES: usize = 400;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct AppCandidate {
    pub name: String,
    pub path: String,
}

fn skip_windows_shortcut(name: &str) -> bool {
    let low = name.to_lowercase();
    ["uninstall", "卸载", "readme", "帮助", "help", "release notes", "website"]
        .iter()
        .any(|bad| low.contains(bad))
}

fn walk(dir: &Path, depth: usize, out: &mut Vec<PathBuf>, want: &dyn Fn(&Path) -> bool, descend_into_match: bool) {
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    for entry in entries.flatten() {
        let p = entry.path();
        if want(&p) {
            out.push(p.clone());
            if !descend_into_match {
                continue;
            }
        }
        if depth > 0 && p.is_dir() {
            walk(&p, depth - 1, out, want, descend_into_match);
        }
    }
}

pub fn dedupe_sorted(mut items: Vec<AppCandidate>) -> Vec<AppCandidate> {
    items.retain(|a| !a.name.trim().is_empty() && !a.path.trim().is_empty());
    items.sort_by_key(|a| a.name.to_lowercase());
    items.dedup_by(|a, b| a.name.to_lowercase() == b.name.to_lowercase());
    items.truncate(MAX_CANDIDATES);
    items
}

pub fn mac_app_roots() -> Vec<PathBuf> {
    let mut roots = vec![
        PathBuf::from("/Applications"),
        PathBuf::from("/System/Applications"),
    ];
    if let Some(home) = std::env::var_os("HOME") {
        roots.push(PathBuf::from(home).join("Applications"));
    }
    roots
}

pub fn scan_mac_apps(roots: &[PathBuf]) -> Vec<AppCandidate> {
    let is_app = |p: &Path| p.extension().is_some_and(|e| e == "app");
    let mut found = Vec::new();
    for root in roots {
        // 深度 2：覆盖 /Applications/Utilities、/Applications/Microsoft Office/xxx.app 这类子目录。
        walk(root, 2, &mut found, &is_app, false);
    }
    dedupe_sorted(
        found
            .into_iter()
            .map(|p| AppCandidate {
                name: p.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_default(),
                path: p.to_string_lossy().to_string(),
            })
            .collect(),
    )
}

pub fn windows_start_menu_roots() -> Vec<PathBuf> {
    ["PROGRAMDATA", "APPDATA"]
        .iter()
        .filter_map(std::env::var_os)
        .map(|base| PathBuf::from(base).join("Microsoft").join("Windows").join("Start Menu").join("Programs"))
        .collect()
}

pub fn scan_windows_shortcuts(roots: &[PathBuf]) -> Vec<AppCandidate> {
    let is_lnk = |p: &Path| {
        p.extension()
            .is_some_and(|e| e.eq_ignore_ascii_case("lnk"))
    };
    let mut found = Vec::new();
    for root in roots {
        walk(root, 4, &mut found, &is_lnk, false);
    }
    dedupe_sorted(
        found
            .into_iter()
            .filter_map(|p| {
                let name = p.file_stem()?.to_string_lossy().to_string();
                (!skip_windows_shortcut(&name)).then(|| AppCandidate {
                    name,
                    path: p.to_string_lossy().to_string(),
                })
            })
            .collect(),
    )
}

/// 当前系统的候选列表。
pub fn installed_apps() -> Vec<AppCandidate> {
    if cfg!(target_os = "macos") {
        scan_mac_apps(&mac_app_roots())
    } else if cfg!(target_os = "windows") {
        scan_windows_shortcuts(&windows_start_menu_roots())
    } else {
        Vec::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    fn tmp(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("squirrel-apps-{tag}-{}", crate::config::generate_token()));
        fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn scans_app_bundles_without_descending_into_them() {
        let root = tmp("mac");
        fs::create_dir_all(root.join("Safari.app/Contents/Helper.app")).unwrap();
        fs::create_dir_all(root.join("Utilities/Terminal.app")).unwrap();
        fs::create_dir_all(root.join("notes")).unwrap();
        let apps = scan_mac_apps(std::slice::from_ref(&root));
        let names: Vec<&str> = apps.iter().map(|a| a.name.as_str()).collect();
        assert_eq!(names, vec!["Safari", "Terminal"]);
    }

    #[test]
    fn scans_shortcuts_and_skips_uninstallers() {
        let root = tmp("win");
        fs::create_dir_all(root.join("WPS Office")).unwrap();
        fs::write(root.join("WPS Office/WPS Office.lnk"), b"").unwrap();
        fs::write(root.join("WPS Office/卸载 WPS.lnk"), b"").unwrap();
        fs::write(root.join("Edge.LNK"), b"").unwrap();
        fs::write(root.join("readme.txt"), b"").unwrap();
        let apps = scan_windows_shortcuts(&[root]);
        let names: Vec<&str> = apps.iter().map(|a| a.name.as_str()).collect();
        assert_eq!(names, vec!["Edge", "WPS Office"]);
    }

    #[test]
    fn dedupes_case_insensitively() {
        let items = vec![
            AppCandidate { name: "Zoom".into(), path: "/a".into() },
            AppCandidate { name: "zoom".into(), path: "/b".into() },
            AppCandidate { name: "".into(), path: "/c".into() },
        ];
        assert_eq!(dedupe_sorted(items).len(), 1);
    }
}
