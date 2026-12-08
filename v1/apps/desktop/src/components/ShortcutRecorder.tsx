/**
 * Tactile, unmistakable keyboard shortcut recorder shared by Mapping Inspector & Voice Settings:
 * - Uses physical `event.code` first so macOS Option-combos (`Option+A` -> `KeyA`, not `å`),
 *   Shift-combos, and active Chinese IME never break recording.
 * - Supports both single modifiers (committed on release if no main key was pressed) AND full
 *   modifier+main combos (committed immediately on main key press) without racing on keydown.
 * - Shows live held keycaps with Left/Right modifier detection, unmistakable green "录制成功"
 *   confirmation (even when re-recording the same key), and explicit warnings for unsupported keys.
 */

import { useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { tf, tr, useI18n } from "../i18n";
import { isMacPlatform, isWinPlatform } from "../presentation";

export type ModifierToken = "ctrl" | "alt" | "shift" | "cmd";
export type KeySide = "left" | "right" | "";

export interface KeyEventLike {
  code?: string;
  key: string;
  location?: number;
  ctrlKey: boolean;
  altKey: boolean;
  shiftKey: boolean;
  metaKey: boolean;
}

export type ParsedKeyResult =
  | {
      kind: "modifier";
      token: ModifierToken;
      side: KeySide;
      heldModifiers: ModifierToken[];
    }
  | {
      kind: "chord";
      keys: string[];
      lastSide: KeySide;
    }
  | {
      kind: "unsupported";
      reason: string;
    };

const CODE_TO_TOKEN: Record<string, string> = {
  Space: "space",
  Enter: "enter",
  NumpadEnter: "enter",
  Escape: "esc",
  Tab: "tab",
  Backspace: "backspace",
  Delete: "delete",
  Insert: "insert",
  Home: "home",
  End: "end",
  PageUp: "pageup",
  PageDown: "pagedown",
  ArrowUp: "up",
  ArrowDown: "down",
  ArrowLeft: "left",
  ArrowRight: "right",
  PrintScreen: "print_screen",
  ContextMenu: "menu",
  Minus: "-",
  Equal: "=",
  BracketLeft: "[",
  BracketRight: "]",
  Backslash: "\\",
  Semicolon: ";",
  Quote: "'",
  Comma: ",",
  Period: ".",
  Slash: "/",
  Backquote: "`",
};

const KEY_FALLBACK_MAP: Record<string, string> = {
  " ": "space",
  enter: "enter",
  escape: "esc",
  tab: "tab",
  backspace: "backspace",
  delete: "delete",
  insert: "insert",
  home: "home",
  end: "end",
  pageup: "pageup",
  pagedown: "pagedown",
  arrowup: "up",
  arrowdown: "down",
  arrowleft: "left",
  arrowright: "right",
  printscreen: "print_screen",
  contextmenu: "menu",
};

const MOD_ORDER: readonly ModifierToken[] = ["ctrl", "alt", "shift", "cmd"];

function collectModifiers(e: KeyEventLike): ModifierToken[] {
  const mods: ModifierToken[] = [];
  if (e.ctrlKey) mods.push("ctrl");
  if (e.altKey) mods.push("alt");
  if (e.shiftKey) mods.push("shift");
  if (e.metaKey) mods.push("cmd");
  return mods;
}

function detectSide(code: string | undefined, location: number | undefined): KeySide {
  if (code?.endsWith("Left") || location === 1) return "left";
  if (code?.endsWith("Right") || location === 2) return "right";
  return "";
}

function modifierFromCodeOrKey(code: string | undefined, rawKey: string): ModifierToken | null {
  if (code === "ControlLeft" || code === "ControlRight" || rawKey === "control") return "ctrl";
  if (code === "AltLeft" || code === "AltRight" || rawKey === "alt") return "alt";
  if (code === "ShiftLeft" || code === "ShiftRight" || rawKey === "shift") return "shift";
  if (code === "MetaLeft" || code === "MetaRight" || rawKey === "meta") return "cmd";
  return null;
}

function mainTokenFromEvent(code: string | undefined, rawKey: string): string | null {
  if (code) {
    if (CODE_TO_TOKEN[code]) return CODE_TO_TOKEN[code];
    if (/^Key[A-Z]$/.test(code)) return code.slice(3).toLowerCase();
    if (/^Digit[0-9]$/.test(code)) return code.slice(5);
    if (/^F([1-9]|1[0-9]|2[0-4])$/.test(code)) return code.toLowerCase();
  }
  if (KEY_FALLBACK_MAP[rawKey]) return KEY_FALLBACK_MAP[rawKey];
  if (/^f([1-9]|1[0-9]|2[0-4])$/.test(rawKey)) return rawKey;
  if (
    rawKey.length === 1 &&
    /^[a-z0-9\-=[\]\\;',./`]$/.test(rawKey)
  ) {
    return rawKey;
  }
  return null;
}

export function parseShortcutKeyEvent(e: KeyEventLike, platform: string): ParsedKeyResult {
  const rawKey = (e.key || "").toLowerCase();
  const code = e.code || "";
  const isMac = isMacPlatform(platform);

  const modToken = modifierFromCodeOrKey(code, rawKey);
  if (modToken) {
    const held = collectModifiers(e);
    if (!held.includes(modToken)) held.push(modToken);
    const ordered = MOD_ORDER.filter((m) => held.includes(m));
    return {
      kind: "modifier",
      token: modToken,
      side: detectSide(code, e.location),
      heldModifiers: ordered,
    };
  }

  if (
    code === "CapsLock" ||
    rawKey === "capslock" ||
    code === "Fn" ||
    rawKey === "fn" ||
    rawKey === "fnlock"
  ) {
    return {
      kind: "unsupported",
      reason: isMac
        ? tr(
            "系统不支持录制「大写锁定 / Fn 键」，请改按 Option / Control / F 键或其他组合键。",
            "Caps Lock and Fn cannot be recorded — try Option, Control, an F-key, or another combo."
          )
        : tr(
            "系统不支持录制「大写锁定 / Fn 键」，请改按 Alt / Ctrl / F 键或其他组合键。",
            "Caps Lock and Fn cannot be recorded — try Alt, Ctrl, an F-key, or another combo."
          ),
    };
  }

  const main = mainTokenFromEvent(code, rawKey);
  if (!main) {
    const label =
      e.key && e.key !== "Unidentified" && e.key !== "Process"
        ? tr(`「${e.key}」`, `"${e.key}"`)
        : tr("该按键", "this key");
    return {
      kind: "unsupported",
      reason: tf(
        "暂不支持录制{label}，请改按字母、数字、方向键、F1–F20 或修饰键组合。",
        "{label} is not supported — press a letter, number, arrow key, F1–F20, or modifier combo.",
        { label }
      ),
    };
  }

  if (isMac && (main === "print_screen" || /^f2[1-4]$/.test(main))) {
    return {
      kind: "unsupported",
      reason: tr("macOS 不支持这个按键，请改按 F1–F20 或其他按键。", "macOS does not support this key — try F1–F20 or another key."),
    };
  }

  const mods = collectModifiers(e);
  const orderedMods = MOD_ORDER.filter((m) => mods.includes(m));
  return {
    kind: "chord",
    keys: [...orderedMods, main],
    lastSide: detectSide(code, e.location),
  };
}

/** Right-hand variants of the modifiers (`ralt` = right Option/Alt) sent with their own key code. */
const RIGHT_MODIFIERS: Record<string, ModifierToken> = {
  rctrl: "ctrl",
  ralt: "alt",
  rshift: "shift",
  rcmd: "cmd",
};

/**
 * Keys stored for a modifier-only recording: a single modifier pressed on the right side keeps
 * that side (`ralt`), since some input methods only listen to e.g. right Option.
 */
export function modifierOnlyKeys(mods: ModifierToken[], side: KeySide): string[] {
  if (mods.length === 1 && side === "right") return [`r${mods[0]}`];
  return [...mods];
}

export function formatKeycapToken(token: string, platform: string, side: KeySide = ""): string {
  if (RIGHT_MODIFIERS[token]) return formatKeycapToken(RIGHT_MODIFIERS[token], platform, "right");
  const isMac = isMacPlatform(platform);
  const isWin = isWinPlatform(platform);
  const sidePrefix = side === "left" ? tr("左 ", "Left ") : side === "right" ? tr("右 ", "Right ") : "";
  switch (token) {
    case "ctrl":
      return isMac ? `${sidePrefix}⌃ Control` : `${sidePrefix}Ctrl`;
    case "alt":
      return isMac ? `${sidePrefix}⌥ Option` : `${sidePrefix}Alt`;
    case "shift":
      return isMac ? `${sidePrefix}⇧ Shift` : `${sidePrefix}Shift`;
    case "cmd":
      return isMac ? `${sidePrefix}⌘ Command` : isWin ? `${sidePrefix}Win` : `${sidePrefix}Super`;
    case "space":
      return tr("空格 Space", "Space");
    case "enter":
      return isMac ? tr("↩ 回车", "↩ Return") : "Enter";
    case "esc":
      return "Esc";
    case "tab":
      return "Tab";
    case "backspace":
      return isMac ? tr("⌫ 退格", "⌫ Delete") : "Backspace";
    case "caps_lock":
      return "Caps Lock";
    case "delete":
      return "Delete";
    case "insert":
      return "Insert";
    case "home":
      return "Home";
    case "end":
      return "End";
    case "pageup":
      return "PgUp";
    case "pagedown":
      return "PgDn";
    case "up":
      return "↑";
    case "down":
      return "↓";
    case "left":
      return "←";
    case "right":
      return "→";
    case "print_screen":
      return "PrtSc";
    case "scroll_lock":
      return "ScrLk";
    case "pause":
      return "Pause";
    case "menu":
      return "Menu";
    case "num_lock":
      return isMac ? "Clear" : "NumLk";
    case "num_div":
      return tr("小键盘 /", "Num /");
    case "num_mul":
      return tr("小键盘 *", "Num *");
    case "num_sub":
      return tr("小键盘 -", "Num -");
    case "num_add":
      return tr("小键盘 +", "Num +");
    case "num_enter":
      return tr("小键盘 Enter", "Num Enter");
    case "num_dec":
      return tr("小键盘 .", "Num .");
    default: {
      if (/^num_[0-9]$/.test(token)) {
        const d = token.slice(4);
        return tf("小键盘 {d}", "Num {d}", { d });
      }
      return token.toUpperCase();
    }
  }
}

export function formatChordReadable(keys: string[], platform: string): string {
  if (!keys.length) return tr("未设置", "Not set");
  if (keys.length > 8) {
    const head = keys
      .slice(0, 5)
      .map((k) => formatKeycapToken(k, platform))
      .join(" + ");
    return tf("{head} 等 {n} 个按键", "{head} +{more} ({n} keys)", {
      head,
      more: keys.length - 5,
      n: keys.length,
    });
  }
  return keys.map((k) => formatKeycapToken(k, platform)).join(" + ");
}

export interface Keyboard104KeySpec {
  token: string;
  topLabel?: string;
  label: string;
  colStart: number;
  colSpan: number;
  rowStart: number;
  rowSpan?: number;
  isModifier?: boolean;
  isAccentZone?: boolean;
  homing?: boolean;
}

const ALL_MODIFIER_ORDER: readonly string[] = [
  "ctrl",
  "alt",
  "shift",
  "cmd",
  "rctrl",
  "ralt",
  "rshift",
  "rcmd",
];

/**
 * Builds the proportional 104-key physical keyboard layout on a 92-column (0.25u per column)
 * × 7-row grid:
 * - Main block: 74 keys (cols 1..60 = 15.0u)
 * - Nav / System / Arrows block: 13 keys (cols 63..74 = 3.0u)
 * - Numeric Keypad block: 17 keys (cols 77..92 = 4.0u)
 * Total = 74 + 13 + 17 = 104 keys.
 */
export function buildKeyboard104Specs(platform: string): Keyboard104KeySpec[] {
  const isMac = isMacPlatform(platform);
  const isWin = isWinPlatform(platform);
  const specs: Keyboard104KeySpec[] = [];

  const push = (spec: Keyboard104KeySpec) => {
    specs.push(spec);
  };

  // Row 1 (F-row + System cluster): 13 + 3 = 16 keys
  push({ token: "esc", label: "Esc", colStart: 1, colSpan: 4, rowStart: 1, isAccentZone: true });
  const fGroups: Array<[number, number[]]> = [
    [9, [1, 2, 3, 4]],
    [27, [5, 6, 7, 8]],
    [45, [9, 10, 11, 12]],
  ];
  for (const [startCol, nums] of fGroups) {
    nums.forEach((n, idx) => {
      push({
        token: `f${n}`,
        label: `F${n}`,
        colStart: startCol + idx * 4,
        colSpan: 4,
        rowStart: 1,
        isAccentZone: startCol === 27,
      });
    });
  }
  if (isMac) {
    push({ token: "f13", label: "F13", colStart: 63, colSpan: 4, rowStart: 1 });
    push({ token: "f14", label: "F14", colStart: 67, colSpan: 4, rowStart: 1 });
    push({ token: "f15", label: "F15", colStart: 71, colSpan: 4, rowStart: 1 });
  } else {
    push({ token: "print_screen", label: "PrtSc", colStart: 63, colSpan: 4, rowStart: 1 });
    push({ token: "scroll_lock", label: "ScrLk", colStart: 67, colSpan: 4, rowStart: 1 });
    push({ token: "pause", label: "Pause", colStart: 71, colSpan: 4, rowStart: 1 });
  }

  // Row 3 (Number row + Ins/Home/PgUp + Numpad top): 14 + 3 + 4 = 21 keys
  const numRow: Array<[string, string, string]> = [
    ["`", "~", "`"],
    ["1", "!", "1"],
    ["2", "@", "2"],
    ["3", "#", "3"],
    ["4", "$", "4"],
    ["5", "%", "5"],
    ["6", "^", "6"],
    ["7", "&", "7"],
    ["8", "*", "8"],
    ["9", "(", "9"],
    ["0", ")", "0"],
    ["-", "_", "-"],
    ["=", "+", "="],
  ];
  numRow.forEach(([token, topLabel, label], idx) => {
    push({ token, topLabel, label, colStart: 1 + idx * 4, colSpan: 4, rowStart: 3 });
  });
  push({
    token: "backspace",
    label: isMac ? "⌫ Delete" : "⌫ Backspace",
    colStart: 53,
    colSpan: 8,
    rowStart: 3,
    isAccentZone: true,
  });
  push({ token: "insert", label: "Ins", colStart: 63, colSpan: 4, rowStart: 3 });
  push({ token: "home", label: "Home", colStart: 67, colSpan: 4, rowStart: 3 });
  push({ token: "pageup", label: "PgUp", colStart: 71, colSpan: 4, rowStart: 3 });
  push({
    token: "num_lock",
    label: isMac ? "Clear" : "Num",
    colStart: 77,
    colSpan: 4,
    rowStart: 3,
    isAccentZone: true,
  });
  push({ token: "num_div", label: "/", colStart: 81, colSpan: 4, rowStart: 3, isAccentZone: true });
  push({ token: "num_mul", label: "*", colStart: 85, colSpan: 4, rowStart: 3, isAccentZone: true });
  push({ token: "num_sub", label: "-", colStart: 89, colSpan: 4, rowStart: 3, isAccentZone: true });

  // Row 4 (QWERTY + Del/End/PgDn + Numpad 7/8/9/+): 14 + 3 + 4 = 21 keys
  push({ token: "tab", label: "Tab ⇥", colStart: 1, colSpan: 6, rowStart: 4, isAccentZone: true });
  const qwerty = ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"];
  qwerty.forEach((ch, idx) => {
    push({ token: ch, label: ch.toUpperCase(), colStart: 7 + idx * 4, colSpan: 4, rowStart: 4 });
  });
  push({ token: "[", topLabel: "{", label: "[", colStart: 47, colSpan: 4, rowStart: 4 });
  push({ token: "]", topLabel: "}", label: "]", colStart: 51, colSpan: 4, rowStart: 4 });
  push({ token: "\\", topLabel: "|", label: "\\", colStart: 55, colSpan: 6, rowStart: 4 });
  push({ token: "delete", label: "Del", colStart: 63, colSpan: 4, rowStart: 4 });
  push({ token: "end", label: "End", colStart: 67, colSpan: 4, rowStart: 4 });
  push({ token: "pagedown", label: "PgDn", colStart: 71, colSpan: 4, rowStart: 4 });
  push({ token: "num_7", label: "7", colStart: 77, colSpan: 4, rowStart: 4 });
  push({ token: "num_8", label: "8", colStart: 81, colSpan: 4, rowStart: 4 });
  push({ token: "num_9", label: "9", colStart: 85, colSpan: 4, rowStart: 4 });
  push({
    token: "num_add",
    label: "+",
    colStart: 89,
    colSpan: 4,
    rowStart: 4,
    rowSpan: 2,
    isAccentZone: true,
  });

  // Row 5 (Home row + Numpad 4/5/6): 13 + 3 = 16 keys
  push({
    token: "caps_lock",
    label: "Caps",
    colStart: 1,
    colSpan: 7,
    rowStart: 5,
    isAccentZone: true,
  });
  const homeRow = ["a", "s", "d", "f", "g", "h", "j", "k", "l"];
  homeRow.forEach((ch, idx) => {
    push({
      token: ch,
      label: ch.toUpperCase(),
      colStart: 8 + idx * 4,
      colSpan: 4,
      rowStart: 5,
      homing: ch === "f" || ch === "j",
    });
  });
  push({ token: ";", topLabel: ":", label: ";", colStart: 44, colSpan: 4, rowStart: 5 });
  push({ token: "'", topLabel: "\"", label: "'", colStart: 48, colSpan: 4, rowStart: 5 });
  push({
    token: "enter",
    label: isMac ? "↩ Return" : "↩ Enter",
    colStart: 52,
    colSpan: 9,
    rowStart: 5,
    isAccentZone: true,
  });
  push({ token: "num_4", label: "4", colStart: 77, colSpan: 4, rowStart: 5 });
  push({ token: "num_5", label: "5", colStart: 81, colSpan: 4, rowStart: 5, homing: true });
  push({ token: "num_6", label: "6", colStart: 85, colSpan: 4, rowStart: 5 });

  // Row 6 (Shift row + Up arrow + Numpad 1/2/3/Enter): 12 + 1 + 4 = 17 keys
  push({
    token: "shift",
    label: isMac ? "⇧ Shift" : "Shift",
    colStart: 1,
    colSpan: 9,
    rowStart: 6,
    isModifier: true,
    isAccentZone: true,
  });
  const bottomAlpha = ["z", "x", "c", "v", "b", "n", "m"];
  bottomAlpha.forEach((ch, idx) => {
    push({ token: ch, label: ch.toUpperCase(), colStart: 10 + idx * 4, colSpan: 4, rowStart: 6 });
  });
  push({ token: ",", topLabel: "<", label: ",", colStart: 38, colSpan: 4, rowStart: 6 });
  push({ token: ".", topLabel: ">", label: ".", colStart: 42, colSpan: 4, rowStart: 6 });
  push({ token: "/", topLabel: "?", label: "/", colStart: 46, colSpan: 4, rowStart: 6 });
  push({
    token: "rshift",
    label: isMac ? "⇧ Shift" : "Shift",
    colStart: 50,
    colSpan: 11,
    rowStart: 6,
    isModifier: true,
    isAccentZone: true,
  });
  push({ token: "up", label: "↑", colStart: 67, colSpan: 4, rowStart: 6, isAccentZone: true });
  push({ token: "num_1", label: "1", colStart: 77, colSpan: 4, rowStart: 6 });
  push({ token: "num_2", label: "2", colStart: 81, colSpan: 4, rowStart: 6 });
  push({ token: "num_3", label: "3", colStart: 85, colSpan: 4, rowStart: 6 });
  push({
    token: "num_enter",
    label: isMac ? "↩" : "Enter",
    colStart: 89,
    colSpan: 4,
    rowStart: 6,
    rowSpan: 2,
    isAccentZone: true,
  });

  // Row 7 (Bottom modifiers + Left/Down/Right + Numpad 0/.): 8 + 3 + 2 = 13 keys
  const winLabel = isWin ? "Win" : "Super";
  const bottomMods: Array<[string, string, number, number, boolean]> = isMac
    ? [
        ["ctrl", "⌃ Ctrl", 1, 5, true],
        ["alt", "⌥ Opt", 6, 5, true],
        ["cmd", "⌘ Cmd", 11, 5, true],
        ["space", "Space", 16, 25, false],
        ["rcmd", "⌘ Cmd", 41, 5, true],
        ["ralt", "⌥ Opt", 46, 5, true],
        ["menu", "Menu", 51, 5, false],
        ["rctrl", "⌃ Ctrl", 56, 5, true],
      ]
    : [
        ["ctrl", "Ctrl", 1, 5, true],
        ["cmd", winLabel, 6, 5, true],
        ["alt", "Alt", 11, 5, true],
        ["space", "Space", 16, 25, false],
        ["ralt", "Alt", 41, 5, true],
        ["rcmd", winLabel, 46, 5, true],
        ["menu", "Menu", 51, 5, false],
        ["rctrl", "Ctrl", 56, 5, true],
      ];
  for (const [token, label, colStart, colSpan, isModifier] of bottomMods) {
    push({
      token,
      label,
      colStart,
      colSpan,
      rowStart: 7,
      isModifier,
      isAccentZone: token !== "space",
    });
  }
  push({ token: "left", label: "←", colStart: 63, colSpan: 4, rowStart: 7, isAccentZone: true });
  push({ token: "down", label: "↓", colStart: 67, colSpan: 4, rowStart: 7, isAccentZone: true });
  push({ token: "right", label: "→", colStart: 71, colSpan: 4, rowStart: 7, isAccentZone: true });
  push({ token: "num_0", label: "0", colStart: 77, colSpan: 8, rowStart: 7 });
  push({ token: "num_dec", label: ".", colStart: 85, colSpan: 4, rowStart: 7 });

  return specs;
}

export function buildKeyboard104Tokens(platform: string): string[] {
  return buildKeyboard104Specs(platform).map((s) => s.token);
}

/**
 * Orders an arbitrary set of manually picked keys so modifiers always come first (pressed down
 * before main keys and released last), followed by main keys in physical keyboard order, plus any
 * pre-existing extra valid tokens (e.g. F16–F20) preserved cleanly.
 */
export function orderSelectedKeys(selected: Iterable<string>, platform: string): string[] {
  const unique = new Set<string>();
  for (const raw of selected) {
    const clean = raw.trim().toLowerCase();
    if (clean) unique.add(clean);
  }
  if (unique.size === 0) return [];

  const ordered: string[] = [];
  for (const mod of ALL_MODIFIER_ORDER) {
    if (unique.has(mod)) {
      ordered.push(mod);
      unique.delete(mod);
    }
  }
  for (const tok of buildKeyboard104Tokens(platform)) {
    if (unique.has(tok)) {
      ordered.push(tok);
      unique.delete(tok);
    }
  }
  for (const extra of unique) {
    ordered.push(extra);
  }
  return ordered;
}

interface ShortcutRecorderProps {
  keys: string[];
  platform: string;
  allowModifierOnly: boolean;
  disabled?: boolean;
  compact?: boolean;
  ariaLabel?: string;
  onRecorded: (keys: string[], detailMessage: string) => void;
}

export function ShortcutRecorder({
  keys,
  platform,
  allowModifierOnly,
  disabled = false,
  compact = false,
  ariaLabel,
  onRecorded,
}: ShortcutRecorderProps) {
  const { tr: t, tf: fmt } = useI18n();
  const resolvedAriaLabel = ariaLabel ?? t("录制快捷键", "Record Shortcut");
  const [recording, setRecording] = useState(false);
  const [pickerOpen, setPickerOpen] = useState(false);
  const [draftSet, setDraftSet] = useState<Set<string>>(() => new Set());
  const [liveMods, setLiveMods] = useState<ModifierToken[]>([]);
  const [liveSide, setLiveSide] = useState<KeySide>("");
  const [feedback, setFeedback] = useState<{
    kind: "ok" | "warn";
    text: string;
    seq: number;
  } | null>(null);

  const pendingModsRef = useRef<ModifierToken[]>([]);
  const pendingSideRef = useRef<KeySide>("");
  const committedInSessionRef = useRef(false);
  const seqRef = useRef(0);
  const boxRef = useRef<HTMLDivElement | null>(null);

  const kbSpecs = useMemo(() => buildKeyboard104Specs(platform), [platform]);
  const orderedDraft = useMemo(() => orderSelectedKeys(draftSet, platform), [draftSet, platform]);

  const stopRecording = () => {
    setRecording(false);
    setLiveMods([]);
    setLiveSide("");
    pendingModsRef.current = [];
    pendingSideRef.current = "";
    committedInSessionRef.current = false;
  };

  const openPicker = () => {
    if (disabled) return;
    stopRecording();
    setFeedback(null);
    setDraftSet(new Set(keys.map((k) => k.toLowerCase())));
    setPickerOpen(true);
  };

  useEffect(() => {
    if (!pickerOpen) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        e.stopImmediatePropagation();
        setPickerOpen(false);
      }
    };
    window.addEventListener("keydown", onKeyDown, true);
    return () => window.removeEventListener("keydown", onKeyDown, true);
  }, [pickerOpen]);

  useEffect(() => {
    if (!recording) return;

    const commit = (recorded: string[], side: KeySide, isModOnly: boolean) => {
      committedInSessionRef.current = true;
      const readable = formatChordReadable(recorded, platform);
      let note = fmt("已录制：{keys}", "Recorded: {keys}", { keys: readable });
      if (isModOnly && recorded.length === 1 && side === "left") {
        note = fmt("已录制：{keys}", "Recorded: {keys}", { keys: formatKeycapToken(recorded[0], platform, side) });
      }
      seqRef.current += 1;
      setFeedback({ kind: "ok", text: note, seq: seqRef.current });
      stopRecording();
      onRecorded(recorded, note);
    };

    const onKeyDown = (e: KeyboardEvent) => {
      e.preventDefault();
      e.stopPropagation();
      e.stopImmediatePropagation();
      if (e.repeat) return;

      const parsed = parseShortcutKeyEvent(e, platform);
      if (parsed.kind === "unsupported") {
        seqRef.current += 1;
        setFeedback({ kind: "warn", text: parsed.reason, seq: seqRef.current });
        return;
      }

      if (parsed.kind === "modifier") {
        pendingModsRef.current = parsed.heldModifiers;
        pendingSideRef.current = parsed.side;
        setLiveMods(parsed.heldModifiers);
        setLiveSide(parsed.side);
        return;
      }

      commit(parsed.keys, parsed.lastSide, false);
    };

    const onKeyUp = (e: KeyboardEvent) => {
      e.preventDefault();
      e.stopPropagation();
      e.stopImmediatePropagation();
      if (committedInSessionRef.current) return;
      if (pendingModsRef.current.length === 0) return;

      if (allowModifierOnly) {
        commit(
          modifierOnlyKeys(pendingModsRef.current, pendingSideRef.current),
          pendingSideRef.current,
          true
        );
      } else {
        const remaining = collectModifiers(e);
        pendingModsRef.current = MOD_ORDER.filter((m) => remaining.includes(m));
        setLiveMods(pendingModsRef.current);
        if (pendingModsRef.current.length === 0) {
          seqRef.current += 1;
          setFeedback({
            kind: "warn",
            text: t(
              "此位置需要包含一个主键（如字母、数字、方向键或 F1–F20），不能单独录制修饰键；若需单独修饰键请用「手动选键」。",
              "A main key (letter, digit, arrow, or F1–F20) is required when recording — use \"Pick Keys\" for standalone modifiers."
            ),
            seq: seqRef.current,
          });
        }
      }
    };

    const onPointerDown = (e: MouseEvent) => {
      if (boxRef.current && !boxRef.current.contains(e.target as Node)) {
        stopRecording();
      }
    };

    const onBlur = () => {
      stopRecording();
    };

    window.addEventListener("keydown", onKeyDown, true);
    window.addEventListener("keyup", onKeyUp, true);
    window.addEventListener("mousedown", onPointerDown, true);
    window.addEventListener("blur", onBlur);
    return () => {
      window.removeEventListener("keydown", onKeyDown, true);
      window.removeEventListener("keyup", onKeyUp, true);
      window.removeEventListener("mousedown", onPointerDown, true);
      window.removeEventListener("blur", onBlur);
    };
  }, [recording, allowModifierOnly, platform, onRecorded]);

  const displayTokens = recording && liveMods.length > 0 ? liveMods : keys;
  const visibleTokens = displayTokens.length > 6 ? displayTokens.slice(0, 5) : displayTokens;
  const hiddenCount = displayTokens.length - visibleTokens.length;

  const toggleDraftToken = (token: string) => {
    setDraftSet((prev) => {
      const next = new Set(prev);
      if (next.has(token)) {
        next.delete(token);
      } else {
        next.add(token);
      }
      return next;
    });
  };

  const applyDraftSelection = () => {
    if (orderedDraft.length === 0) return;
    const readable = formatChordReadable(orderedDraft, platform);
    const note = fmt("已选择：{keys}", "Selected: {keys}", { keys: readable });
    seqRef.current += 1;
    setFeedback({ kind: "ok", text: note, seq: seqRef.current });
    setPickerOpen(false);
    onRecorded(orderedDraft, note);
  };

  const allSelected = kbSpecs.every((s) => draftSet.has(s.token));

  return (
    <div ref={boxRef} className={`rh-sr-wrap ${compact ? "is-compact" : ""}`}>
      <div
        className={`rh-sr-box ${recording ? "is-recording" : ""} ${disabled ? "is-disabled" : ""}`}
        role="group"
        aria-label={resolvedAriaLabel}
      >
        <div className="rh-sr-caps">
          {recording && liveMods.length === 0 ? (
            <span className="rh-sr-prompt">
              {allowModifierOnly
                ? t("请直接按下任意单键、修饰键或组合键…", "Press any key, modifier, or combo…")
                : t("请直接按下快捷键或组合键…", "Press a key or shortcut combo…")}
            </span>
          ) : visibleTokens.length > 0 ? (
            <>
              {visibleTokens.map((tok, idx) => {
                const showSide =
                  recording && displayTokens.length === 1 ? liveSide : "";
                return (
                  <span key={`${tok}-${idx}`} className="rh-sr-cap-item">
                    {idx > 0 && <span className="rh-sr-plus">+</span>}
                    <kbd className={`rh-kbd ${recording ? "is-live" : ""}`}>
                      {formatKeycapToken(tok, platform, showSide)}
                    </kbd>
                  </span>
                );
              })}
              {hiddenCount > 0 && (
                <span className="rh-sr-cap-item">
                  <span className="rh-sr-plus">+</span>
                  <kbd className="rh-kbd is-count">
                    {fmt("另 {more} 键（共 {n}）", "{more} more ({n})", {
                      more: hiddenCount,
                      n: displayTokens.length,
                    })}
                  </kbd>
                </span>
              )}
            </>
          ) : (
            <span className="rh-sr-placeholder">{t("未设置快捷键", "No shortcut set")}</span>
          )}
        </div>

        <div className="rh-sr-actions">
          {recording ? (
            <>
              <button
                type="button"
                className="rh-btn is-sm"
                onClick={openPicker}
              >
                {t("手动选键", "Pick Keys")}
              </button>
              <button
                type="button"
                className="rh-btn is-sm is-quiet"
                onClick={stopRecording}
              >
                {t("取消", "Cancel")}
              </button>
            </>
          ) : (
            <>
              <button
                type="button"
                className="rh-btn is-sm"
                disabled={disabled}
                onClick={() => {
                  setFeedback(null);
                  setLiveMods([]);
                  setLiveSide("");
                  pendingModsRef.current = [];
                  pendingSideRef.current = "";
                  committedInSessionRef.current = false;
                  setRecording(true);
                }}
              >
                {keys.length > 0 ? t("重新录制", "Re-record") : t("点击录制", "Record")}
              </button>
              <button
                type="button"
                className="rh-btn is-sm"
                disabled={disabled}
                onClick={openPicker}
                title={t(
                  "打开 104 键完整键盘手动点选（适合 Win+H 等会被系统直接拦截的组合键）",
                  "Open full 104-key visual keyboard to pick keys directly (ideal for OS-intercepted shortcuts like Win+H)"
                )}
              >
                {t("手动选键", "Pick Keys")}
              </button>
            </>
          )}
        </div>
      </div>

      {recording && liveMods.length > 0 && (
        <div className="rh-sr-live-hint">
          {allowModifierOnly
            ? fmt(
                "已按住「{mods}」· 继续按其他键可组成组合键，直接松开即保存",
                "Holding \"{mods}\" · press another key for a combo, or release to save as standalone",
                {
                  mods: liveMods
                    .map((m, i) => formatKeycapToken(m, platform, i === 0 ? liveSide : ""))
                    .join(" + "),
                }
              )
            : t("继续按一个主键（字母 / 数字 / 方向键 / F 键）即可完成录制", "Press a main key (letter, digit, arrow, or F-key) to finish")}
        </div>
      )}

      {recording && (
        <div className="rh-sr-live-hint">
          {isWinPlatform(platform)
            ? t(
                "Esc 可正常录制，取消请点右侧按钮。若遇到 Win+H 等被系统直接拦截的快捷键，点「手动选键」在键盘上勾选即可。",
                "Esc can be recorded — click Cancel to abort. If Windows intercepts a hotkey like Win+H, click \"Pick Keys\" to select it visually."
              )
            : isMacPlatform(platform)
              ? t(
                  "Esc 可正常录制，取消请点右侧按钮。若遇到 ⌘Space 等被系统直接拦截的快捷键，点「手动选键」在键盘上勾选即可。",
                  "Esc can be recorded — click Cancel to abort. If macOS intercepts a hotkey like ⌘Space, click \"Pick Keys\" to select it visually."
                )
              : t(
                  "Esc 可正常录制，取消请点右侧按钮。若快捷键被系统拦截，点「手动选键」在键盘上勾选即可。",
                  "Esc can be recorded — click Cancel to abort. If the OS intercepts a hotkey, click \"Pick Keys\" to select it visually."
                )}
        </div>
      )}

      {!recording && feedback && (
        <div
          key={feedback.seq}
          className={`rh-sr-feedback ${feedback.kind === "ok" ? "is-ok" : "is-warn"}`}
          role="status"
          aria-live="polite"
        >
          <span>{feedback.kind === "ok" ? "✓" : "!"}</span>
          <span>{feedback.text}</span>
        </div>
      )}

      {pickerOpen &&
        typeof document !== "undefined" &&
        createPortal(
          <div
            className="rh-modal-backdrop is-top rh-kb104-backdrop"
            role="dialog"
            aria-modal="true"
            aria-label={t("手动点选按键（104 键完整键盘）", "Pick Keys on 104-Key Keyboard")}
            onMouseDown={(e) => {
              if (e.target === e.currentTarget) setPickerOpen(false);
            }}
          >
            <div className="rh-kb104-modal">
              <div className="rh-kb104-head">
                <div className="rh-kb104-title-group">
                  <h3 className="rh-kb104-title">
                    {t("手动点选按键", "Click Keys on Keyboard")}
                  </h3>
                  <p className="rh-kb104-sub">
                    {isWinPlatform(platform)
                      ? t(
                          "需要什么键就点亮什么键（例如点 Win + H、Ctrl + Shift + 1），不受系统快捷键拦截影响。",
                          "Click any single key or combination (e.g. Win + H, Ctrl + Shift + 1) without OS hotkey interception."
                        )
                      : t(
                          "需要什么键就点亮什么键（例如点 ⌘ + H、⌃ + ⇧ + 1），不受系统快捷键拦截影响。",
                          "Click any single key or combination (e.g. ⌘ + H, ⌃ + ⇧ + 1) without OS hotkey interception."
                        )}
                  </p>
                </div>
                <button
                  type="button"
                  className="rh-btn is-sm is-quiet"
                  aria-label={t("关闭手动选键", "Close key picker")}
                  onClick={() => setPickerOpen(false)}
                >
                  ✕
                </button>
              </div>

              <div className="rh-kb104-bar">
                <div className="rh-kb104-preview">
                  <span className="rh-kb104-preview-label">
                    {t("当前已选", "Selected")}
                  </span>
                  {orderedDraft.length === 0 ? (
                    <span className="rh-kb104-preview-empty">
                      {t("请在下方键盘点选至少 1 个按键", "Click at least 1 key on the keyboard below")}
                    </span>
                  ) : (
                    <div className="rh-kb104-preview-caps">
                      {(orderedDraft.length > 8 ? orderedDraft.slice(0, 7) : orderedDraft).map(
                        (tok, idx) => (
                          <span key={`${tok}-${idx}`} className="rh-sr-cap-item">
                            {idx > 0 && <span className="rh-sr-plus">+</span>}
                            <kbd className="rh-kbd is-live">
                              {formatKeycapToken(tok, platform)}
                            </kbd>
                          </span>
                        )
                      )}
                      {orderedDraft.length > 8 && (
                        <span className="rh-sr-cap-item">
                          <span className="rh-sr-plus">+</span>
                          <kbd className="rh-kbd is-live">
                            {fmt("另 {more} 键（共 {n} 键）", "{more} more ({n} keys)", {
                              more: orderedDraft.length - 7,
                              n: orderedDraft.length,
                            })}
                          </kbd>
                        </span>
                      )}
                    </div>
                  )}
                </div>

                <div className="rh-kb104-quick">
                  <button
                    type="button"
                    className="rh-btn is-sm"
                    onClick={() => {
                      if (allSelected) {
                        setDraftSet(new Set());
                      } else {
                        setDraftSet(new Set(kbSpecs.map((s) => s.token)));
                      }
                    }}
                  >
                    {allSelected ? t("取消全选", "Deselect All") : t("全选 104 键", "Select All 104")}
                  </button>
                  <button
                    type="button"
                    className="rh-btn is-sm is-quiet"
                    disabled={orderedDraft.length === 0}
                    onClick={() => setDraftSet(new Set())}
                  >
                    {t("清空", "Clear")}
                  </button>
                </div>
              </div>

              <div className="rh-kb104-chassis">
                <div className="rh-kb104-grid">
                  <div
                    className="rh-kb104-leds"
                    aria-hidden="true"
                    style={{ gridColumn: "77 / span 16", gridRow: "1" }}
                  >
                    <span className={`rh-kb104-led ${draftSet.has("num_lock") ? "is-on" : ""}`}>
                      <i></i>NUM
                    </span>
                    <span className={`rh-kb104-led ${draftSet.has("caps_lock") ? "is-on" : ""}`}>
                      <i></i>CAPS
                    </span>
                    <span
                      className={`rh-kb104-led ${
                        draftSet.has("scroll_lock") || orderedDraft.length > 0 ? "is-on" : ""
                      }`}
                    >
                      <i></i>ACT
                    </span>
                  </div>

                  {kbSpecs.map((spec) => {
                    const selected = draftSet.has(spec.token);
                    return (
                      <button
                        key={spec.token}
                        type="button"
                        data-key-token={spec.token}
                        aria-pressed={selected}
                        aria-label={formatKeycapToken(spec.token, platform)}
                        className={[
                          "rh-kb104-key",
                          selected ? "is-selected" : "",
                          spec.isModifier ? "is-mod" : "",
                          spec.isAccentZone ? "is-zone" : "",
                          spec.colSpan <= 4 && spec.label.length >= 4 ? "is-tight" : "",
                          spec.rowSpan && spec.rowSpan > 1 ? "is-tall" : "",
                        ]
                          .filter(Boolean)
                          .join(" ")}
                        style={{
                          gridColumn: `${spec.colStart} / span ${spec.colSpan}`,
                          gridRow: `${spec.rowStart} / span ${spec.rowSpan ?? 1}`,
                        }}
                        onClick={() => toggleDraftToken(spec.token)}
                      >
                        {spec.topLabel && (
                          <span className="rh-kb104-key-top">{spec.topLabel}</span>
                        )}
                        <span className="rh-kb104-key-main">{spec.label}</span>
                        {spec.homing && <span className="rh-kb104-homing" aria-hidden="true" />}
                      </button>
                    );
                  })}
                </div>
              </div>

              <div className="rh-kb104-foot">
                <span className="rh-kb104-foot-hint">
                  {t(
                    "修饰键（Ctrl / Alt / Shift / Win / ⌘）在触发时会自动优先按下、最后松开",
                    "Modifiers (Ctrl / Alt / Shift / Win / ⌘) are automatically pressed first and released last"
                  )}
                </span>
                <div className="rh-kb104-foot-actions">
                  <button
                    type="button"
                    className="rh-btn"
                    onClick={() => setPickerOpen(false)}
                  >
                    {t("取消", "Cancel")}
                  </button>
                  <button
                    type="button"
                    className="rh-btn is-primary"
                    disabled={orderedDraft.length === 0}
                    onClick={applyDraftSelection}
                  >
                    {orderedDraft.length > 0
                      ? fmt("确定（已选 {n} 键）", "Apply ({n})", { n: orderedDraft.length })
                      : t("确定", "Apply")}
                  </button>
                </div>
              </div>
            </div>
          </div>,
          document.body
        )}
    </div>
  );
}
