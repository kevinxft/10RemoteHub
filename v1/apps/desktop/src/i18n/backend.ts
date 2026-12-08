import { getLocale } from "./index";

/** English display names for all 58 built-in `common` action targets (`crates/core/src/model.rs`). */
export const COMMON_ACTION_EN: Record<string, string> = {
  copy: "Copy",
  paste: "Paste",
  cut: "Cut",
  undo: "Undo",
  select_all: "Select All",
  find: "Find on Page",
  save: "Save",
  switch_app: "Switch App",
  app_switcher: "Show App Switcher",
  overview: "Show All Windows",
  screenshot: "Screenshot",
  next_tab: "Next Tab",
  previous_app: "Previous App",
  previous_tab: "Previous Tab",
  next_window: "Next App Window",
  previous_window: "Previous App Window",
  dock: "Focus Dock",
  system_search: "System Search",
  system_settings: "System Settings",
  show_desktop: "Show Desktop",
  scroll_up: "Scroll Up",
  scroll_down: "Scroll Down",
  page_up: "Page Up",
  page_down: "Page Down",
  volume_up: "Volume +",
  volume_down: "Volume −",
  mute: "Mute",
  play_pause: "Play / Pause",
  previous_track: "Previous Track",
  next_track: "Next Track",
  lock_screen: "Lock Screen",
  fullscreen: "Full Screen",
  hide_current_app: "Hide Current App",
  app_overview: "Show App Windows",
  space_left: "Previous Desktop Space",
  space_right: "Next Desktop Space",
  menu_bar: "Focus Menu Bar",
  status_menu: "Focus Status Menu",
  toggle_dock: "Show / Hide Dock",
  previous_input: "Previous Input Source",
  next_input: "Next Input Source",
  finder_search: "Search in Finder",
  focus_next_window: "Focus Next Window",
  focus_toolbar: "Focus Toolbar",
  focus_floating: "Focus Floating Window",
  screenshot_region: "Capture Selection",
  screenshot_full: "Capture Full Screen",
  screenshot_region_clipboard: "Copy Selection Screenshot",
  screenshot_full_clipboard: "Copy Full Screen Screenshot",
  file_explorer: "Open File Explorer",
  clipboard_history: "Clipboard History",
  win_input_switch: "Switch Input Method",
  win_desktop_left: "Previous Virtual Desktop",
  win_desktop_right: "Next Virtual Desktop",
  snap_left: "Snap Window Left",
  snap_right: "Snap Window Right",
  maximize_window: "Maximize Window",
  task_manager: "Open Task Manager",
};

export function localizeCommonActionName(target: string, fallbackName: string): string {
  if (getLocale() !== "en") return fallbackName;
  return COMMON_ACTION_EN[target] ?? fallbackName;
}

/** Translate generic backend-synthesized device names when displaying in English. */
export function localizeDeviceName(name: string): string {
  if (getLocale() !== "en" || !name) return name;
  return name
    .replace(/^专用 USB 接收器/, "Dedicated USB Receiver")
    .replace(/^USB 遥控器/, "USB Remote")
    .replace(/^USB 蓝牙棒/, "USB Bluetooth Dongle")
    .replace(/^蓝牙遥控器/, "Bluetooth Remote")
    .replace(/^未命名遥控器$/, "Untitled Remote")
    .replace(/^我的遥控器$/, "My Remote")
    .replace(/^默认方案$/, "Default Profile");
}

const HEALTH_CODE_FALLBACK_EN: Record<string, string> = {
  waiting_for_device: "Waiting for remote — plug in the receiver or connect via Bluetooth, then click Re-detect.",
  driver_interface_inactive: "Receiver interface could not open — unplug/replug the receiver and click Re-detect.",
  driver_takeover_required: "Click Take Over USB Receiver in General Settings so the app can read all keys and audio.",
  permission_missing: "Required system permission is not granted — check General Settings.",
  virtual_mic_missing: "Virtual microphone is not installed or ready — check Voice Settings.",
  voice_channel_unavailable: "Remote microphone channel is currently unavailable (keys still work).",
  rtk_firmware_missing: "External Bluetooth dongle firmware is missing.",
  device_busy: "Device is currently busy or claimed by another program.",
  io_error: "Device communication error — try reconnecting and clicking Re-detect.",
};

const EXACT_MESSAGES_EN: Record<string, string> = {
  "已有一段录音正在测试，请先停止": "A recording test is already running — stop it first.",
  "正在语音输入，结束后再测试": "Voice input is active — finish speaking before testing.",
  "请先添加遥控器": "Please add a remote first.",
  "已停止录音测试": "Recording test stopped.",
  "录音测试播放完毕：请看识别软件是否写出了文字": "Recording test finished playing — check whether your dictation app typed the text.",
  "录音测试进行中，结束后再检查": "Recording test is in progress — wait until it finishes.",
  "正在语音输入，结束后再检查": "Voice input is active — wait until it finishes before checking.",
  "当前系统暂不支持录下遥控器的声音": "Saving remote mic recordings is not supported on this OS.",
  "已停止当前语音会话并释放快捷键": "Voice session stopped and shortcut released.",
  "遥控器已暂停响应并释放按键（可从托盘菜单恢复）": "Remotes paused and keys released (resume from the tray menu).",
  "遥控器已恢复响应": "Remotes resumed.",
  "蓝牙棒后台服务未就绪": "External Bluetooth dongle background service is not ready.",
  "当前没有选中遥控器": "No remote is currently selected.",
  "找不到指定的配置方案，请刷新后重试": "Selected profile could not be found — refresh and try again.",
  "请选择一个按键或组合键": "Please choose a key or shortcut.",
  "组合键包含重复或不支持的按键": "Shortcut contains duplicate or unsupported keys.",
  "组合键需要一个主键；语音触发允许单独修饰键": "A shortcut needs one main key; modifier-only is allowed for voice triggers.",
  "仅支持 macOS": "macOS only.",
  "已保存": "Saved.",
  "蓝牙棒暂时打不开，请拔下重插后再点「扫描」": "Could not open the Bluetooth dongle — unplug and replug it, then click Scan.",
  "等待遥控器接入，请插入接收器或连接蓝牙后点「重新检测」。": "Waiting for remote — plug in the receiver or connect via Bluetooth, then click Re-detect.",
  "未发现支持的外接 USB 蓝牙棒": "No supported external USB Bluetooth dongle detected.",
  "电脑蓝牙已关闭，遥控器麦克风暂不可用。": "Bluetooth is turned off — remote microphone is temporarily unavailable.",
  "电脑蓝牙已关闭：遥控器麦克风需要打开蓝牙。": "Bluetooth is off — turn on Bluetooth to use the remote microphone.",
  "没有蓝牙权限，遥控器麦克风不可用。": "Bluetooth permission is not granted — remote microphone is unavailable.",
  "遥控器麦克风需要蓝牙权限：请在「系统设置 → 隐私与安全性 → 蓝牙」里允许 10RemoteHub。": "Bluetooth permission is required for the remote mic — enable 10RemoteHub in System Settings → Privacy & Security → Bluetooth.",
  "这只遥控器不支持遥控器麦克风": "This remote does not support a built-in remote microphone.",
  "虚拟麦克风尚未就绪，请在「语音」页检查虚拟麦克风或改选「用电脑麦克风」。": "Virtual microphone is not ready — check Voice settings or switch to Computer Microphone.",
  "遥控器语音采集通道暂未就绪，请检查接收器连接或改选「用电脑麦克风」。": "Remote voice channel is not ready — check receiver connection or switch to Computer Microphone.",
  "遥控器麦克风接口（MI_03）暂未打开，按键仍可正常使用。": "Remote microphone interface (MI_03) is not open yet; remote buttons still work normally.",
};

const PATTERN_MESSAGES_EN: [RegExp, (...args: string[]) => string][] = [
  [/^格位 (\d+)$/, (_, n) => `Slot ${n}`],
  [/^未找到指定的音频输出设备「(.+)」，请检查音频路由设置或改选「用电脑麦克风」。$/, (_, dev) => `Selected audio output device "${dev}" was not found — check audio routing or switch to Computer Microphone.`],
  [/^已切换到遥控器「(.+)」$/, (_, n) => `Switched to remote "${n}"`],
  [/^已切换到配置方案「(.+)」$/, (_, n) => `Switched to profile "${n}"`],
  [/^已切换到方案「(.+)」$/, (_, n) => `Switched to profile "${n}"`],
  [/^虚拟麦克风未就绪：(.+)$/, (_, e) => `Virtual microphone is not ready: ${e}`],
  [/^找不到桌面文件夹：(.+)$/, (_, e) => `Desktop folder not found: ${e}`],
  [/^保存日志失败：(.+)$/, (_, e) => `Failed to save logs: ${e}`],
  [/^蓝牙扫描任务异常中断：(.+)$/, (_, e) => `Bluetooth scan interrupted: ${e}`],
  [/^蓝牙连接任务异常中断：(.+)$/, (_, e) => `Bluetooth connection interrupted: ${e}`],
  [/^控件拾取任务异常中断：(.+)$/, (_, e) => `UI element picker interrupted: ${e}`],
  [/^输入框探测异常：(.+)$/, (_, e) => `Input box probe error: ${e}`],
  [/^聊天记录区域探测异常：(.+)$/, (_, e) => `Chat history area probe error: ${e}`],
  [/^控件悬停探测异常：(.+)$/, (_, e) => `UI element hover probe error: ${e}`],
  [/^读取已运行应用列表失败：(.+)$/, (_, e) => `Failed to list running apps: ${e}`],
  [/^读取本机应用列表失败：(.+)$/, (_, e) => `Failed to list installed apps: ${e}`],
  [/^读取应用菜单栏失败：(.+)$/, (_, e) => `Failed to read app menu bar: ${e}`],
  [/^文件选择弹窗异常：(.+)$/, (_, e) => `File picker error: ${e}`],
  [/^虚拟麦克风安装任务异常中断：(.+)$/, (_, e) => `Virtual microphone installation interrupted: ${e}`],
  [/^驱动切换任务异常中断：(.+)$/, (_, e) => `Driver switch interrupted: ${e}`],
  [/^不支持的导出范围：(.+)$/, (_, s) => `Unsupported export scope: ${s}`],
  [/^找不到指定的遥控器（(.+)），请刷新列表后重试$/, (_, id) => `Remote (${id}) not found — refresh and try again.`],
  [/^导出方案失败：(.+)$/, (_, e) => `Failed to export profile: ${e}`],
  [/^配置文件解析失败：(.+)$/, (_, e) => `Failed to parse config file: ${e}`],
  [/^备份中的聊天聚焦配置无效：(.+)$/, (_, e) => `Invalid chat-focus config in backup: ${e}`],
  [/^序列化聊天聚焦配置失败：(.+)$/, (_, e) => `Failed to serialize chat-focus config: ${e}`],
  [/^无法触发语音输入法快捷键：(.+)$/, (_, e) => `Could not trigger voice shortcut: ${e}`],
  [/^释放语音快捷键失败：(.+)$/, (_, e) => `Failed to release voice shortcut: ${e}`],
  [/^遥控器音频写入失败：(.+)$/, (_, e) => `Failed to write remote audio: ${e}`],
  [/^鼠标移动模式键位名称无效：(.+)$/, (_, s) => `Invalid Mouse Move Mode slot name: ${s}`],
  [/^当前处于只读或损坏保护状态[：:](.+)$/, (_, e) => `Config is in read-only recovery mode: ${e}`],
  [/^配置已被外部程序（如 CLI）更新，请刷新后再保存/, () => "Config was modified externally (e.g., via CLI). Reloading latest changes…"],
  [/^应用切换器被系统拦截.+$/, () => "App Switcher was blocked by Windows (foreground window is elevated)."],
  [/^缺少辅助功能权限.+$/, () => "Accessibility permission is required in System Settings."],
  [/^未安装虚拟麦克风.+$/, () => "Virtual microphone is not installed."],
];

/** Translate a backend status/error/toast message into English when English UI is active. */
export function localizeBackendMessage(raw: string): string {
  if (getLocale() !== "en" || !raw) return raw;
  const trimmed = raw.trim();
  if (EXACT_MESSAGES_EN[trimmed]) return EXACT_MESSAGES_EN[trimmed];
  for (const [re, fmt] of PATTERN_MESSAGES_EN) {
    const m = trimmed.match(re);
    if (m) return fmt(...m);
  }
  return localizeDeviceName(raw);
}

/** Translate a `ChannelHealth.hint` using exact/pattern match first, then `HealthCode` fallback. */
export function localizeHealthHint(code: string | undefined, rawHint: string | undefined): string {
  if (getLocale() !== "en") return rawHint ?? "";
  if (rawHint) {
    const mapped = localizeBackendMessage(rawHint);
    if (mapped !== rawHint || !/[\u4e00-\u9fff]/.test(mapped)) return mapped;
  }
  if (code && HEALTH_CODE_FALLBACK_EN[code]) return HEALTH_CODE_FALLBACK_EN[code];
  return rawHint ?? "";
}
