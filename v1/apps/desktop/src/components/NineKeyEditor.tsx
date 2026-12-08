/**
 * Nine-key key registration panel (v0.3.1 `NineKeyBindingEditor`): pick a slot on the right,
 * click the matching key on the remote photo on the left. Auto-identified keys are pre-filled
 * and must be confirmed with 「保存键位」.
 */
import { useEffect, useMemo, useState } from "react";
import { useI18n } from "../i18n";
import {
  CONTROL_ROW,
  KEYPAD_ROWS,
  type NineKeyBindings,
  type NineKeySlot,
  OPTIONAL_SLOTS,
  REQUIRED_SLOTS,
  SLOT_KEY_NAMES,
  SLOT_LABELS,
  bindSlot,
  defaultBindings,
  missingSlots,
  usableButtons,
} from "../nineKey";
import type { ButtonData } from "../types";

export function NineKeyEditor({
  buttons,
  initial,
  pick,
  onSave,
  onCancel,
}: {
  buttons: ButtonData[];
  initial: NineKeyBindings;
  /** Latest key clicked on the remote photo (seq increments per click). */
  pick: { id: string; seq: number } | null;
  onSave: (bindings: NineKeyBindings) => void;
  onCancel: () => void;
}) {
  const { tr, tf } = useI18n();
  const defaults = useMemo(() => defaultBindings(buttons), [buttons]);
  const usableIds = useMemo(() => new Set(usableButtons(buttons).map((b) => b.id)), [buttons]);
  const nameOf = (id?: string) => buttons.find((b) => b.id === id)?.name ?? "";
  const [bindings, setBindings] = useState<NineKeyBindings>(initial);
  const firstMissing = (b: NineKeyBindings): NineKeySlot | "" => missingSlots(b)[0] ?? "";
  const [selected, setSelected] = useState<NineKeySlot | "">(() => firstMissing(initial));
  const [message, setMessage] = useState("");
  const [consumed, setConsumed] = useState(pick?.seq ?? 0);

  useEffect(() => {
    if (!pick || pick.seq === consumed) return;
    setConsumed(pick.seq);
    if (!selected) {
      setMessage(tr("先在右侧选一个要修改的键位，再点左侧遥控器图上的对应键。", "Pick a slot on the right first, then click the matching button on the remote photo."));
      return;
    }
    if (!usableIds.has(pick.id)) {
      setMessage(tr("图上的这个键还没学到实体键码（或是语音键），不能用于九键。", "This key has no learned trigger (or is the voice key) and cannot be used for 9-Key Input."));
      return;
    }
    const { bindings: next, conflict } = bindSlot(bindings, selected, pick.id);
    if (conflict) {
      setMessage(
        tf(
          "「{btn}」已登记为「{conflict}」。请在左侧图上点「{target}」键。",
          "\"{btn}\" is already assigned to \"{conflict}\". Click the \"{target}\" key on the photo.",
          { btn: nameOf(pick.id), conflict: SLOT_KEY_NAMES[conflict], target: SLOT_KEY_NAMES[selected] }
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

  const missing = missingSlots(bindings);
  const done = REQUIRED_SLOTS.length - missing.length;
  const prompt =
    message ||
    (selected
      ? tf("请在左侧遥控器图上点「{slot}」键。", "Click the \"{slot}\" key on the remote photo on the left.", { slot: SLOT_KEY_NAMES[selected] })
      : missing.length === 0
        ? tr(
            "必填键位都已登记。核对无误后点「保存键位」；要修改某个键位，先点它再点图上的键。",
            "All required slots are assigned. Click Save Slots to confirm, or click a slot to change it."
          )
        : tr("选择要修改的键位，再点左侧遥控器图上的对应键。", "Select a slot, then click the matching key on the remote photo."));

  const slotButton = (slot: NineKeySlot) => {
    const bound = bindings[slot];
    const optional = OPTIONAL_SLOTS.includes(slot);
    const status = bound
      ? nameOf(bound) || tr("已登记", "Assigned")
      : optional
        ? tr("可选 · 未设", "Optional")
        : tr("待登记", "Unassigned");
    return (
      <button
        key={slot}
        type="button"
        className={`rh-ninekey-slot ${selected === slot ? "is-selected" : ""} ${
          bound ? "is-bound" : optional ? "is-optional" : "is-missing"
        }`}
        aria-pressed={selected === slot}
        aria-label={`${SLOT_LABELS[slot]}, ${status}`}
        onClick={() => {
          setSelected(slot);
          setMessage("");
        }}
      >
        <span className="rh-ninekey-slot-label">{SLOT_LABELS[slot]}</span>
        <span className="rh-ninekey-slot-status">{status}</span>
      </button>
    );
  };

  return (
    <aside className="rh-inspector rh-ninekey-editor">
      <div className="rh-inspector-head">
        <h3 className="rh-inspector-key-title">{tr("设置九键键位", "Configure 9-Key Slots")}</h3>
        <div className="rh-inspector-summary">
          {tf("已登记 {done} / {total}", "Assigned {done} / {total}", { done, total: REQUIRED_SLOTS.length })}
        </div>
      </div>
      <div className="rh-inspector-body rh-ninekey-body">
      <div className="rh-ninekey-prompt" role="status" aria-live="polite">
        {prompt}
      </div>
      <div className="rh-ninekey-grid">{KEYPAD_ROWS.flat().map(slotButton)}</div>
      <div className="rh-ninekey-grid">{CONTROL_ROW.map(slotButton)}</div>
      <div className="rh-ninekey-grid is-single">{slotButton("back")}</div>
      <div className="rh-card-caption">
        {tr(
          "九键浮层打开时，这些键只用来打字，不会触发它们平时的动作；关掉浮层后恢复原来的功能。所以每个键位都可以指定任意一颗已学的键：能识别的（数字、方向、确定、返回）已自动带入，缺的点图上的键补上。「#」切换拼音 / ABC / 数字，「返回」删字和退出，也都要指定。保存后这只遥控器的所有方案共用这套键位。",
          "While the 9-Key overlay is open, these keys only type and won't trigger their normal bindings; normal behavior resumes once closed. Recognized keys are pre-filled; assign any missing slots on the photo (including # for Pinyin/ABC/Digits and Back for delete/exit). Shared across all profiles on this remote."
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
                  names: missing.map((s) => SLOT_KEY_NAMES[s]).join(tr("、", ", ")),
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
