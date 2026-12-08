/**
 * Mouse Move Mode key registration panel: mirrors `NineKeyEditor` with an intuitive cross D-pad
 * layout. Enforces that the opener button cannot be assigned to any of the 5 control slots.
 */
import { useEffect, useMemo, useState } from "react";
import { useI18n } from "../i18n";
import {
  MOUSE_MOVE_OPTIONAL_SLOTS,
  MOUSE_MOVE_REQUIRED_SLOTS,
  MOUSE_MOVE_SLOT_LABELS,
  MOUSE_MOVE_SLOT_NAMES,
  type MouseMoveBindings,
  type MouseMoveSlot,
  bindMouseMoveSlot,
  defaultMouseMoveBindings,
  missingMouseMoveSlots,
  usableMouseMoveButtons,
} from "../mouseMove";
import type { ButtonData } from "../types";

export function MouseMoveEditor({
  buttons,
  openerId,
  openerName,
  initial,
  pick,
  onSave,
  onCancel,
}: {
  buttons: ButtonData[];
  openerId: string;
  openerName: string;
  initial: MouseMoveBindings;
  /** Latest key clicked on the remote photo (seq increments per click). */
  pick: { id: string; seq: number } | null;
  onSave: (bindings: MouseMoveBindings) => void;
  onCancel: () => void;
}) {
  const { tr, tf } = useI18n();
  const defaults = useMemo(() => defaultMouseMoveBindings(buttons, openerId), [buttons, openerId]);
  const usableIds = useMemo(
    () => new Set(usableMouseMoveButtons(buttons).map((b) => b.id)),
    [buttons]
  );
  const nameOf = (id?: string) => buttons.find((b) => b.id === id)?.name ?? "";
  const [bindings, setBindings] = useState<MouseMoveBindings>(initial);
  const firstMissing = (b: MouseMoveBindings): MouseMoveSlot | "" =>
    missingMouseMoveSlots(b)[0] ?? "";
  const [selected, setSelected] = useState<MouseMoveSlot | "">(() => firstMissing(initial));
  const [message, setMessage] = useState("");
  const [consumed, setConsumed] = useState(pick?.seq ?? 0);

  useEffect(() => {
    if (!pick || pick.seq === consumed) return;
    setConsumed(pick.seq);
    if (!selected) {
      setMessage(tr("先在右侧点选一个要修改的键位，再点左侧遥控器图上的对应键。", "Pick a slot on the right first, then click the matching button on the remote photo."));
      return;
    }
    if (!usableIds.has(pick.id)) {
      setMessage(tr("图上的这个键还没学到实体键码（或是语音键），不能用于鼠标移动控制。", "This key has no learned trigger (or is the voice key) and cannot control Mouse Move Mode."));
      return;
    }
    const { bindings: next, conflict, isOpener } = bindMouseMoveSlot(
      bindings,
      selected,
      pick.id,
      openerId
    );
    if (isOpener) {
      const openerLabel = openerName || tr("触发键", "Opener Key");
      if (selected === "back") {
        setMessage(
          tf(
            "「{opener}」本身已支持再按退出鼠标移动模式；返回退出键请点其他按键或留空。",
            "\"{opener}\" already exits Mouse Move Mode when pressed again; choose another key for Back or leave it blank.",
            { opener: openerLabel }
          )
        );
      } else {
        setMessage(
          tf(
            "「{opener}」是进入鼠标移动模式的触发键，不能同时指定为「{slot}」，否则进入后将无法退出。请点其他按键。",
            "\"{opener}\" is the opener key and cannot also be assigned to \"{slot}\", or you wouldn't be able to exit. Pick another key.",
            { opener: openerLabel, slot: MOUSE_MOVE_SLOT_NAMES[selected] }
          )
        );
      }
      return;
    }
    if (conflict) {
      setMessage(
        tf(
          "「{btn}」已指定为「{conflict}」。请在左侧图上另选「{slot}」键。",
          "\"{btn}\" is already assigned to \"{conflict}\". Pick a different key for \"{slot}\".",
          { btn: nameOf(pick.id), conflict: MOUSE_MOVE_SLOT_NAMES[conflict], slot: MOUSE_MOVE_SLOT_NAMES[selected] }
        )
      );
      return;
    }
    const replacing = Boolean(bindings[selected]);
    setBindings(next);
    setMessage("");
    setSelected(replacing ? "" : firstMissing(next));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pick]);

  const missing = missingMouseMoveSlots(bindings);
  const done = MOUSE_MOVE_REQUIRED_SLOTS.length - missing.length;
  const openerFallback = openerName || tr("当前键", "current key");
  const prompt =
    message ||
    (selected
      ? tf(
          "请在左侧遥控器图上点「{slot}」键（不能选触发键「{opener}」）。",
          "Click the \"{slot}\" key on the remote photo (cannot reuse opener \"{opener}\").",
          { slot: MOUSE_MOVE_SLOT_NAMES[selected], opener: openerFallback }
        )
      : missing.length === 0
        ? tr(
            "5 个必选控制键都已就绪。核对无误后点「保存键位」；要调整某个键位，先点它再点左侧图上的键。",
            "All 5 required control keys are ready. Click Save Slots, or click any slot to change it."
          )
        : tr("选择要修改的键位，再点左侧遥控器图上的对应键。", "Select a slot, then click the matching button on the photo."));

  const slotButton = (slot: MouseMoveSlot) => {
    const bound = bindings[slot];
    const optional = MOUSE_MOVE_OPTIONAL_SLOTS.includes(slot);
    const status = bound
      ? nameOf(bound) || tr("已指定", "Assigned")
      : optional
        ? tr("可选 · 自动识别", "Optional · Auto")
        : tr("待指定", "Unassigned");
    return (
      <button
        key={slot}
        type="button"
        className={`rh-ninekey-slot ${selected === slot ? "is-selected" : ""} ${
          bound ? "is-bound" : optional ? "is-optional" : "is-missing"
        }`}
        aria-pressed={selected === slot}
        aria-label={`${MOUSE_MOVE_SLOT_LABELS[slot]}, ${status}`}
        onClick={() => {
          setSelected(slot);
          setMessage("");
        }}
      >
        <span className="rh-ninekey-slot-label">{MOUSE_MOVE_SLOT_LABELS[slot]}</span>
        <span className="rh-ninekey-slot-status">{status}</span>
      </button>
    );
  };

  return (
    <aside className="rh-inspector rh-ninekey-editor">
      <div className="rh-inspector-head">
        <h3 className="rh-inspector-key-title">{tr("设置鼠标移动键位", "Configure Mouse Move Keys")}</h3>
        <div className="rh-inspector-summary">
          {tf("已指定 {done} / {total}", "Assigned {done} / {total}", { done, total: MOUSE_MOVE_REQUIRED_SLOTS.length })}
        </div>
      </div>
      <div className="rh-inspector-body rh-ninekey-body">
        <div className="rh-ninekey-prompt" role="status" aria-live="polite">
          {prompt}
        </div>

        <div className="rh-mousemove-dpad">
          <div className="rh-mousemove-spacer" aria-hidden="true" />
          {slotButton("up")}
          <div className="rh-mousemove-spacer" aria-hidden="true" />
          {slotButton("left")}
          {slotButton("ok")}
          {slotButton("right")}
          <div className="rh-mousemove-spacer" aria-hidden="true" />
          {slotButton("down")}
          <div className="rh-mousemove-spacer" aria-hidden="true" />
        </div>

        <div className="rh-ninekey-grid is-single">{slotButton("back")}</div>

        <div className="rh-card-caption">
          {tf(
            "进入鼠标移动模式后：方向键点按微移、按住持续加速移动（支持斜向）；确定键点按左击、按住不放可拖拽、快速连按双击，且点击后仍保持在移动模式中；再按触发键「{opener}」或返回键退出，其他按键照常可用。",
            "In Mouse Move Mode: tap D-pad to nudge, hold to accelerate (diagonals supported); tap OK to click, hold to drag, double-tap to double-click while staying in mode. Press \"{opener}\" or Back to exit.",
            { opener: openerFallback }
          )}
        </div>

        <div className="rh-ninekey-actions">
          <button
            type="button"
            className="rh-btn is-sm is-quiet"
            disabled={!selected || !bindings[selected]}
            onClick={() => {
              if (!selected) return;
              const next = { ...bindings };
              delete next[selected];
              setBindings(next);
              setMessage("");
            }}
          >
            {tr("清除所选", "Clear Slot")}
          </button>
          {Object.keys(defaults).length > 0 && (
            <button
              type="button"
              className="rh-btn is-sm is-quiet"
              onClick={() => {
                setBindings(defaults);
                setSelected(firstMissing(defaults));
                setMessage("");
              }}
            >
              {tr("恢复自动识别", "Auto-Detect")}
            </button>
          )}
        </div>

        <div className="rh-ninekey-actions">
          <button type="button" className="rh-btn" onClick={onCancel}>
            {tr("取消", "Cancel")}
          </button>
          <button
            type="button"
            className="rh-btn is-primary"
            disabled={missing.length > 0}
            title={
              missing.length > 0
                ? tf("还缺：{names}", "Missing: {names}", {
                    names: missing.map((s) => MOUSE_MOVE_SLOT_NAMES[s]).join(tr("、", ", ")),
                  })
                : ""
            }
            onClick={() => onSave(bindings)}
          >
            {tr("保存键位", "Save Slots")}
          </button>
        </div>
      </div>
    </aside>
  );
}
