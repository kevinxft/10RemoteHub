/**
 * Nine-key input key registration — ported from v0.3.1 `nine_key.py` / `nine_key_editor.py`.
 *
 * Slots are stored in the nine_key action as `spec.bindings` (slot → button id) and shared by
 * every nine_key action of the remote. They only apply while the nine-key overlay is open — the
 * keys keep their normal actions otherwise — so any learned key may fill any slot, and keys'
 * own roles are never changed. All 16 slots are required: without `#` the overlay cannot switch
 * Pinyin / ABC / Digits and without Back it cannot delete or exit.
 */
import { tf, tr } from "./i18n";
import { resolveButtonRole } from "./keyRoles";
import type { ButtonData } from "./types";

export type NineKeySlot =
  | "1" | "2" | "3" | "4" | "5" | "6" | "7" | "8" | "9"
  | "symbols" | "0" | "mode" | "left" | "confirm" | "right" | "back";

export const KEYPAD_ROWS: NineKeySlot[][] = [
  ["1", "2", "3"],
  ["4", "5", "6"],
  ["7", "8", "9"],
  ["symbols", "0", "mode"],
];
export const CONTROL_ROW: NineKeySlot[] = ["left", "confirm", "right"];
export const OPTIONAL_SLOTS: NineKeySlot[] = [];
export const ALL_SLOTS: NineKeySlot[] = [...KEYPAD_ROWS.flat(), ...CONTROL_ROW, "back"];
export const REQUIRED_SLOTS: NineKeySlot[] = ALL_SLOTS.filter((s) => !OPTIONAL_SLOTS.includes(s));

/** Short name used in prompts. */
export const SLOT_KEY_NAMES: Record<NineKeySlot, string> = {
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
  symbols: "*",
  mode: "#",
  get left() { return tr("左", "Left"); },
  get right() { return tr("右", "Right"); },
  get confirm() { return tr("确定", "OK"); },
  get back() { return tr("返回", "Back"); },
};

/** Slot label with its function in the overlay. */
export const SLOT_LABELS: Record<NineKeySlot, string> = {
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
  get symbols() { return tr("* 标点", "* Symbols"); },
  get mode() { return tr("# 切换", "# Mode"); },
  get left() { return tr("左选词", "Prev Candidate"); },
  get confirm() { return tr("确定上屏", "Confirm"); },
  get right() { return tr("右选词", "Next Candidate"); },
  get back() { return tr("退格 / 退出", "Backspace / Exit"); },
};

const ROLE_TO_SLOT: Record<string, NineKeySlot> = {
  ...(Object.fromEntries("0123456789".split("").map((d) => [d, d])) as Record<string, NineKeySlot>),
  star: "symbols",
  hash: "mode",
  left: "left",
  right: "right",
  ok: "confirm",
  back: "back",
};
export type NineKeyBindings = Partial<Record<NineKeySlot, string>>;

/** Learned keys that can be registered (have a physical trigger, are not the voice key). */
export function usableButtons(buttons: ButtonData[]): ButtonData[] {
  return buttons.filter((b) => b.trigger && b.role !== "voice");
}

/** Auto-identified bindings from each key's role / standard HID code. */
export function defaultBindings(buttons: ButtonData[]): NineKeyBindings {
  const out: NineKeyBindings = {};
  for (const b of usableButtons(buttons)) {
    const slot = ROLE_TO_SLOT[resolveButtonRole(b)];
    if (slot && !out[slot]) out[slot] = b.id;
  }
  return out;
}

/** Saved bindings (still pointing at existing keys) layered over the auto-identified ones. */
export function initialBindings(buttons: ButtonData[], saved: unknown): NineKeyBindings {
  const ids = new Set(usableButtons(buttons).map((b) => b.id));
  const result: NineKeyBindings = { ...defaultBindings(buttons) };
  const savedMap =
    saved && typeof saved === "object" ? ((saved as { bindings?: unknown }).bindings ?? null) : null;
  if (savedMap && typeof savedMap === "object") {
    for (const [slot, id] of Object.entries(savedMap as Record<string, unknown>)) {
      if ((ALL_SLOTS as string[]).includes(slot) && typeof id === "string" && ids.has(id)) {
        // A saved binding wins; drop any auto slot that pointed at the same key.
        for (const [s, other] of Object.entries(result)) if (other === id) delete result[s as NineKeySlot];
        result[slot as NineKeySlot] = id;
      }
    }
  }
  return result;
}

export function missingSlots(bindings: NineKeyBindings, slots: NineKeySlot[] = REQUIRED_SLOTS) {
  return slots.filter((s) => !bindings[s]);
}

/** Bind `slot` to `id`; refuse when the key already holds another slot. */
export function bindSlot(
  bindings: NineKeyBindings,
  slot: NineKeySlot,
  id: string
): { bindings: NineKeyBindings; conflict?: NineKeySlot } {
  const conflict = (Object.entries(bindings) as [NineKeySlot, string][]).find(
    ([s, other]) => other === id && s !== slot
  )?.[0];
  if (conflict) return { bindings, conflict };
  return { bindings: { ...bindings, [slot]: id } };
}

/** Set `bindings` on every nine_key action of these buttons (all gestures). */
export function shareBindings(buttons: ButtonData[], bindings: NineKeyBindings): ButtonData[] {
  const apply = (a: ButtonData["action"]) =>
    a.kind === "nine_key" ? { ...a, spec: { ...(a.spec ?? {}), bindings } } : a;
  return buttons.map((b) => ({
    ...b,
    action: apply(b.action),
    double_action: apply(b.double_action),
    long_action: apply(b.long_action),
  }));
}

/** Inspector status line for a nine_key action (v0.3.1 _nine_key_page texts). */
export function nineKeyStatus(buttons: ButtonData[], saved: unknown): string {
  const usable = usableButtons(buttons).length;
  if (usable < REQUIRED_SLOTS.length) {
    return tf(
      "这只遥控器当前只学了 {usable} 个键，九键输入需要 {req} 个键位（0–9、*、#、左/确定/右、返回，可以用任意已学的键来指定）。请先「补录按键」。",
      "This remote only has {usable} learned keys; 9-Key Input requires {req} keys (0–9, *, #, Left/OK/Right, Back — any learned key can be assigned). Please learn more keys first.",
      { usable, req: REQUIRED_SLOTS.length }
    );
  }
  const bindings = initialBindings(buttons, saved);
  const missing = missingSlots(bindings);
  const hasSaved = Boolean(saved && typeof saved === "object" && (saved as { bindings?: unknown }).bindings);
  if (missing.length === 0) {
    return hasSaved
      ? tr("九键键位已登记，可点下方按钮调整。", "9-Key slots registered. Click below to adjust.")
      : tr("已自动识别全部九键键位，请点下方按钮确认一次。", "Auto-detected all 9-Key slots. Click below to confirm.");
  }
  const sep = tr("、", ", ");
  return tf(
    "已自动识别 {found} 个键位，点下方按钮补选缺少的 {miss} 个键（{names}）。",
    "Auto-detected {found} slots; click below to assign {miss} missing key(s) ({names}).",
    {
      found: REQUIRED_SLOTS.length - missing.length,
      miss: missing.length,
      names: missing.map((s) => SLOT_KEY_NAMES[s]).join(sep),
    }
  );
}
