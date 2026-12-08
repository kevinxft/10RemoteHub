/**
 * Canonical remote key roles and physical zones — ported from v0.3.1 `key_roles.py`.
 *
 * Only keys that built-in features depend on have structured roles:
 * navigation (up/down/left/right/ok/back), keypad (0–9, *, #) and voice. Everything else lives in
 * the function zone with role "" so remotes with arbitrary extra keys are never constrained.
 */
import { tr } from "./i18n";
import type { ButtonData } from "./types";

export const NAVIGATION_ROLES = ["up", "down", "left", "right", "ok", "back"] as const;
export const KEYPAD_ROLES = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "star", "0", "hash"] as const;

export type Zone = "语音" | "数字区" | "方向区" | "功能区";
export const ZONE_ORDER: Zone[] = ["语音", "数字区", "方向区", "功能区"];

export function zoneDisplayName(zone: Zone): string {
  switch (zone) {
    case "语音":
      return tr("语音", "Voice");
    case "数字区":
      return tr("数字区", "Keypad");
    case "方向区":
      return tr("方向区", "Navigation");
    case "功能区":
      return tr("功能区", "Function Keys");
  }
}

export const ROLE_NAMES: Record<string, string> = {
  get up() { return tr("上", "Up"); },
  get down() { return tr("下", "Down"); },
  get left() { return tr("左", "Left"); },
  get right() { return tr("右", "Right"); },
  get ok() { return tr("确定", "OK"); },
  get back() { return tr("返回", "Back"); },
  "0": "0",
  "1": "1",
  "2": "2",
  "3": "3",
  "4": "4",
  "5": "5",
  "6": "6",
  "7": "7",
  "8": "8",
  "9": "9",
  star: "*",
  hash: "#",
  get voice() { return tr("语音", "Voice"); },
};

export function zoneForRole(role: string | undefined | null): Zone {
  if (!role) return "功能区";
  if (role === "voice") return "语音";
  if ((NAVIGATION_ROLES as readonly string[]).includes(role)) return "方向区";
  if ((KEYPAD_ROLES as readonly string[]).includes(role)) return "数字区";
  return "功能区";
}

/** Standard HID Page 7 (Keyboard/Keypad) and Page 12 (Consumer) → core role. */
const STANDARD_HID_ROLES: Record<string, string> = {
  "hid:7:82": "up",
  "hid:7:81": "down",
  "hid:7:80": "left",
  "hid:7:79": "right",
  "hid:7:40": "ok",
  "hid:7:88": "ok",
  "hid:12:65": "ok",
  "hid:12:66": "up",
  "hid:12:67": "down",
  "hid:12:68": "left",
  "hid:12:69": "right",
  "hid:12:548": "back", // AC Back
  "hid:7:41": "back", // Escape
  "hid:7:42": "back", // Backspace
  ...Object.fromEntries(Array.from({ length: 9 }, (_, i) => [`hid:7:${30 + i}`, String(i + 1)])),
  ...Object.fromEntries(Array.from({ length: 9 }, (_, i) => [`hid:7:${89 + i}`, String(i + 1)])),
  "hid:7:39": "0",
  "hid:7:98": "0",
  "hid:7:85": "star", // Keypad *
};

/** Friendly default names for common function/media codes (role stays ""). */
const FRIENDLY_MEDIA_NAMES: Record<string, [string, string]> = {
  "hid:12:233": ["音量 +", "Volume +"],
  "hid:12:234": ["音量 −", "Volume −"],
  "hid:12:226": ["静音", "Mute"],
  "hid:12:547": ["主页", "Home"],
  "hid:7:101": ["菜单", "Menu"],
  "hid:12:64": ["菜单", "Menu"],
  "hid:12:205": ["播放 / 暂停", "Play / Pause"],
  "hid:12:181": ["下一曲", "Next Track"],
  "hid:12:182": ["上一曲", "Previous Track"],
  "hid:12:156": ["频道 +", "Channel +"],
  "hid:12:157": ["频道 −", "Channel −"],
  "hid:7:75": ["上一页", "Page Up"],
  "hid:7:78": ["下一页", "Page Down"],
};

export function inferRoleFromTrigger(trigger: string | undefined | null): string {
  return trigger ? (STANDARD_HID_ROLES[trigger.trim()] ?? "") : "";
}

export function friendlyNameFromTrigger(trigger: string | undefined | null): string {
  if (!trigger) return "";
  const role = STANDARD_HID_ROLES[trigger.trim()];
  if (role) return ROLE_NAMES[role];
  const pair = FRIENDLY_MEDIA_NAMES[trigger.trim()];
  return pair ? tr(pair[0], pair[1]) : "";
}

/** Role of a learned button: explicit role first, then its standard HID trigger(s). */
export function resolveButtonRole(b: Pick<ButtonData, "role" | "trigger" | "extra_triggers">): string {
  if (b.role && ROLE_NAMES[b.role]) return b.role;
  for (const code of [b.trigger, ...(b.extra_triggers ?? [])]) {
    const r = inferRoleFromTrigger(code);
    if (r) return r;
  }
  return "";
}

/** Assign `role` to `id`, keeping each core role unique (v0.3.1 `assign_button_role`). */
export function assignRoleUnique(buttons: ButtonData[], id: string, role: string): ButtonData[] {
  return buttons.map((b) => {
    if (b.id === id) {
      const next: ButtonData = { ...b, role: role || undefined };
      if (role === "voice") next.action = { kind: "voice" };
      else if (b.role === "voice" && b.action.kind === "voice") next.action = { kind: "none" };
      return next;
    }
    if (role && b.role === role) {
      const cleared: ButtonData = { ...b, role: undefined };
      if (role === "voice" && b.action.kind === "voice") cleared.action = { kind: "none" };
      return cleared;
    }
    return b;
  });
}

/** Options for a per-key zone/role picker, grouped by zone. */
export const ROLE_GROUPS: { zone: Zone; options: { value: string; readonly label: string }[] }[] = [
  { zone: "语音", options: [{ value: "voice", get label() { return tr("语音键", "Voice Key"); } }] },
  {
    zone: "数字区",
    options: KEYPAD_ROLES.map((r) => ({
      value: r,
      get label() {
        return tr(`数字 ${ROLE_NAMES[r]}`, `Key ${ROLE_NAMES[r]}`);
      },
    })),
  },
  {
    zone: "方向区",
    options: NAVIGATION_ROLES.map((r) => ({
      value: r,
      get label() {
        return ROLE_NAMES[r];
      },
    })),
  },
  { zone: "功能区", options: [{ value: "", get label() { return tr("功能键（自定义）", "Function Key (Custom)"); } }] },
];
