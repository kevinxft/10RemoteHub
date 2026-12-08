/**
 * Mouse Move Mode key registration — mirrors `nineKey.ts`.
 *
 * Five control slots (`up`, `down`, `left`, `right`, `ok`) are required; `back` is optional
 * (auto-detected from the remote's back key when present). None of the 5 control slots may reuse
 * the opener button that enters Mouse Move Mode, preventing the user from getting locked in.
 */
import { tf, tr } from "./i18n";
import { resolveButtonRole } from "./keyRoles";
import type { ButtonData } from "./types";

export type MouseMoveSlot = "up" | "down" | "left" | "right" | "ok" | "back";

export const MOUSE_MOVE_REQUIRED_SLOTS: MouseMoveSlot[] = ["up", "down", "left", "right", "ok"];
export const MOUSE_MOVE_OPTIONAL_SLOTS: MouseMoveSlot[] = ["back"];
export const MOUSE_MOVE_ALL_SLOTS: MouseMoveSlot[] = [
  ...MOUSE_MOVE_REQUIRED_SLOTS,
  ...MOUSE_MOVE_OPTIONAL_SLOTS,
];

export const MOUSE_MOVE_SLOT_NAMES: Record<MouseMoveSlot, string> = {
  get up() { return tr("上", "Up"); },
  get down() { return tr("下", "Down"); },
  get left() { return tr("左", "Left"); },
  get right() { return tr("右", "Right"); },
  get ok() { return tr("确定", "OK"); },
  get back() { return tr("返回", "Back"); },
};

export const MOUSE_MOVE_SLOT_LABELS: Record<MouseMoveSlot, string> = {
  get up() { return tr("↑ 上移", "↑ Move Up"); },
  get down() { return tr("↓ 下移", "↓ Move Down"); },
  get left() { return tr("← 左移", "← Move Left"); },
  get right() { return tr("→ 右移", "→ Move Right"); },
  get ok() { return tr("● 确定 / 拖拽", "● Click / Drag"); },
  get back() { return tr("↩ 返回退出（可选）", "↩ Back to Exit (Optional)"); },
};

const ROLE_TO_SLOT: Record<string, MouseMoveSlot> = {
  up: "up",
  down: "down",
  left: "left",
  right: "right",
  ok: "ok",
  back: "back",
};

export type MouseMoveBindings = Partial<Record<MouseMoveSlot, string>>;

/** Learned buttons eligible to serve as mouse control keys (have a trigger, not voice). */
export function usableMouseMoveButtons(buttons: ButtonData[]): ButtonData[] {
  return buttons.filter((b) => b.trigger && b.role !== "voice");
}

/** Auto-identified bindings from each key's role / HID code, excluding `openerId`. */
export function defaultMouseMoveBindings(
  buttons: ButtonData[],
  openerId?: string
): MouseMoveBindings {
  const out: MouseMoveBindings = {};
  for (const b of usableMouseMoveButtons(buttons)) {
    if (openerId && b.id === openerId) continue;
    const slot = ROLE_TO_SLOT[resolveButtonRole(b)];
    if (slot && !out[slot]) out[slot] = b.id;
  }
  return out;
}

/** Saved bindings (still valid and not colliding with `openerId`) layered over auto-detected ones. */
export function initialMouseMoveBindings(
  buttons: ButtonData[],
  saved: unknown,
  openerId?: string
): MouseMoveBindings {
  const ids = new Set(usableMouseMoveButtons(buttons).map((b) => b.id));
  const result: MouseMoveBindings = { ...defaultMouseMoveBindings(buttons, openerId) };
  const savedMap =
    saved && typeof saved === "object"
      ? ((saved as { bindings?: unknown }).bindings ?? null)
      : null;
  if (savedMap && typeof savedMap === "object") {
    for (const [slot, id] of Object.entries(savedMap as Record<string, unknown>)) {
      if (
        (MOUSE_MOVE_ALL_SLOTS as string[]).includes(slot) &&
        typeof id === "string" &&
        ids.has(id) &&
        (!openerId || id !== openerId)
      ) {
        for (const [s, other] of Object.entries(result)) {
          if (other === id) delete result[s as MouseMoveSlot];
        }
        result[slot as MouseMoveSlot] = id;
      }
    }
  }
  return result;
}

export function missingMouseMoveSlots(
  bindings: MouseMoveBindings,
  slots: MouseMoveSlot[] = MOUSE_MOVE_REQUIRED_SLOTS
): MouseMoveSlot[] {
  return slots.filter((s) => !bindings[s]);
}

/** Bind `slot` to `id`; reject opener conflicts and duplicate slot assignments. */
export function bindMouseMoveSlot(
  bindings: MouseMoveBindings,
  slot: MouseMoveSlot,
  id: string,
  openerId?: string
): { bindings: MouseMoveBindings; conflict?: MouseMoveSlot; isOpener?: boolean } {
  if (openerId && id === openerId) {
    return { bindings, isOpener: true };
  }
  const conflict = (Object.entries(bindings) as [MouseMoveSlot, string][]).find(
    ([s, other]) => other === id && s !== slot
  )?.[0];
  if (conflict) return { bindings, conflict };
  return { bindings: { ...bindings, [slot]: id } };
}

/** Inspector status line for a `mouse_move` action. */
export function mouseMoveStatus(
  buttons: ButtonData[],
  saved: unknown,
  openerId?: string
): string {
  const usable = usableMouseMoveButtons(buttons).filter((b) => b.id !== openerId).length;
  if (usable < MOUSE_MOVE_REQUIRED_SLOTS.length) {
    return tf(
      "除当前触发键外，这只遥控器仅学了 {usable} 个可用按键；鼠标移动模式至少需要 5 个其他按键（上、下、左、右、确定）。请先「补录按键」或换一颗触发键。",
      "Besides the opener key, this remote only has {usable} usable learned keys; Mouse Move Mode requires at least 5 other keys (Up, Down, Left, Right, OK). Learn more keys or pick a different opener.",
      { usable }
    );
  }
  const bindings = initialMouseMoveBindings(buttons, saved, openerId);
  const missing = missingMouseMoveSlots(bindings);
  const hasSaved = Boolean(
    saved &&
      typeof saved === "object" &&
      (saved as { bindings?: Record<string, unknown> }).bindings &&
      Object.keys((saved as { bindings: Record<string, unknown> }).bindings).length > 0
  );
  if (missing.length === 0) {
    return hasSaved
      ? tr(
          "鼠标移动控制键已设置（方向键移动/长按加速，确定键左击/长按拖拽/连按双击），可点下方按钮调整。",
          "Mouse Move controls configured (D-pad moves / hold accelerates; OK clicks / holds to drag / double-clicks). Click below to adjust."
        )
      : tr(
          "已自动识别上、下、左、右与确定键，请点下方按钮确认键位。",
          "Auto-detected Up, Down, Left, Right, and OK keys. Click below to confirm."
        );
  }
  const sep = tr("、", ", ");
  return tf(
    "已自动识别 {found} / 5 个控制键，还缺「{missing}」，请点下方按钮补选。",
    "Auto-detected {found} / 5 control keys; missing {missing}. Click below to assign.",
    {
      found: MOUSE_MOVE_REQUIRED_SLOTS.length - missing.length,
      missing: missing.map((s) => MOUSE_MOVE_SLOT_NAMES[s]).join(sep),
    }
  );
}
