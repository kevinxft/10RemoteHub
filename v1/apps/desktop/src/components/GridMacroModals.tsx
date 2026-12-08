/**
 * Clean dedicated modals for 3x3 Grid Panel, Multi-Step Macro Builder, and App Layer creation.
 * Full 0.3.2 parity: platform-filtered common actions, macOS Shortcuts (#6), custom shortcuts,
 * text typing, app toggle, preserved imported actions, step reordering, single-step test, and Escape close.
 */

import { useEffect, useMemo, useRef, useState } from "react";
import { getForegroundApp, testAction } from "../api";
import {
  actionText,
  filterCommonActionsForPlatform,
  isMacPlatform,
} from "../presentation";
import { useI18n } from "../i18n";
import { localizeBackendMessage, localizeCommonActionName } from "../i18n/backend";
import type { ActionData, CommonActionEntry, GridCellData, MacroStepData } from "../types";

type SubActionMode =
  | "none"
  | "common"
  | "minimize_window"
  | "close_window"
  | "quit_app"
  | "shortcut"
  | "text"
  | "toggle_app"
  | "mac_shortcut"
  | "preserved";

function classifyAction(action: ActionData, allowNone: boolean): SubActionMode {
  if (action.kind === "none") return allowNone ? "none" : "common";
  if (action.kind === "common") return "common";
  if (
    action.kind === "minimize_window" ||
    action.kind === "close_window" ||
    action.kind === "quit_app" ||
    action.kind === "shortcut" ||
    action.kind === "text" ||
    action.kind === "toggle_app" ||
    action.kind === "mac_shortcut"
  ) {
    return action.kind;
  }
  return "preserved";
}

function SubActionInlineFields({
  action,
  platform,
  filteredCommons,
  commonMap,
  macShortcuts,
  allowNone,
  onChange,
}: {
  action: ActionData;
  platform: string;
  filteredCommons: CommonActionEntry[];
  commonMap: Map<string, string>;
  macShortcuts: string[];
  allowNone: boolean;
  onChange: (next: ActionData, suggestedTitle?: string) => void;
}) {
  const { tr, tf } = useI18n();
  const isMac = isMacPlatform(platform);
  const mode = classifyAction(action, allowNone);

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 6, flex: 1 }}>
      <select
        className="rh-select is-sm"
        value={mode}
        onChange={(e) => {
          const nextMode = e.target.value as SubActionMode;
          if (nextMode === "none") {
            onChange({ kind: "none" });
          } else if (nextMode === "common") {
            const first = filteredCommons[0];
            onChange(
              { kind: "common", target: first?.target ?? "copy" },
              first
                ? localizeCommonActionName(first.target, first.name)
                : tr("复制", "Copy")
            );
          } else if (
            nextMode === "minimize_window" ||
            nextMode === "close_window" ||
            nextMode === "quit_app"
          ) {
            const label =
              nextMode === "minimize_window"
                ? tr("收起窗口", "Minimize Window")
                : nextMode === "close_window"
                  ? tr("关闭窗口", "Close Window")
                  : tr("退出应用", "Quit App");
            onChange({ kind: nextMode }, label);
          } else if (nextMode === "shortcut") {
            onChange(
              { kind: "shortcut", keys: isMac ? ["cmd", "c"] : ["ctrl", "c"] },
              tr("快捷键", "Shortcut")
            );
          } else if (nextMode === "text") {
            onChange({ kind: "text", text: "", enter: false }, tr("输入文本", "Type Text"));
          } else if (nextMode === "toggle_app") {
            onChange({ kind: "toggle_app", target: "" }, tr("打开应用", "Open App"));
          } else if (nextMode === "mac_shortcut") {
            const firstSc = macShortcuts[0] ?? "";
            onChange(
              { kind: "mac_shortcut", target: firstSc },
              firstSc || tr("快捷指令", "Shortcut")
            );
          }
        }}
      >
        {allowNone && <option value="none">{tr("空槽位", "Empty Slot")}</option>}
        <option value="common">{tr("常用操作", "Common Action")}</option>
        <option value="shortcut">{tr("按键 / 组合键", "Key / Shortcut")}</option>
        <option value="text">{tr("输入文本", "Type Text")}</option>
        <option value="toggle_app">{tr("打开 / 切换应用", "Open / Switch App")}</option>
        {isMac && <option value="mac_shortcut">{tr("运行快捷指令", "Run Apple Shortcut")}</option>}
        <option value="minimize_window">{tr("收起当前窗口", "Minimize Window")}</option>
        <option value="close_window">{tr("关闭当前窗口", "Close Window")}</option>
        <option value="quit_app">{tr("退出当前应用", "Quit App")}</option>
        {mode === "preserved" && (
          <option value="preserved">
            {tf("保留原动作（{act}）", "Keep Existing ({act})", {
              act: actionText(action, commonMap, platform),
            })}
          </option>
        )}
      </select>

      {mode === "common" && (
        <select
          className="rh-select is-sm"
          value={action.target ?? filteredCommons[0]?.target ?? "copy"}
          onChange={(e) => {
            const target = e.target.value;
            const matched = filteredCommons.find((c) => c.target === target);
            onChange(
              { kind: "common", target },
              matched ? localizeCommonActionName(matched.target, matched.name) : undefined
            );
          }}
        >
          {action.target && !filteredCommons.some((c) => c.target === action.target) && (
            <option value={action.target}>
              {tf("{name}（当前系统不支持）", "{name} (unsupported on this OS)", {
                name: localizeCommonActionName(
                  action.target,
                  commonMap.get(action.target) ?? action.target
                ),
              })}
            </option>
          )}
          {filteredCommons.map((c) => (
            <option key={c.target} value={c.target}>
              {localizeCommonActionName(c.target, c.name)}
            </option>
          ))}
        </select>
      )}

      {mode === "shortcut" && (
        <input
          className="rh-input is-sm"
          type="text"
          placeholder={
            isMac
              ? tr("用 + 分隔，如 cmd+s 或 alt+space", "Separate with +, e.g. cmd+s or alt+space")
              : tr("用 + 分隔，如 ctrl+s", "Separate with +, e.g. ctrl+s")
          }
          value={(action.keys ?? []).join("+")}
          onChange={(e) => {
            const keys = e.target.value
              .split("+")
              .map((s) => s.trim().toLowerCase())
              .filter(Boolean);
            onChange({ kind: "shortcut", keys });
          }}
        />
      )}

      {mode === "text" && (
        <div style={{ display: "flex", gap: 6, alignItems: "center" }}>
          <input
            className="rh-input is-sm"
            style={{ flex: 1 }}
            type="text"
            placeholder={tr("输入要自动发送的文字", "Text to paste automatically")}
            value={action.text ?? ""}
            onChange={(e) =>
              onChange({ kind: "text", text: e.target.value, enter: Boolean(action.enter) })
            }
          />
          <label className="rh-card-caption" style={{ whiteSpace: "nowrap" }}>
            <input
              type="checkbox"
              checked={Boolean(action.enter)}
              onChange={(e) =>
                onChange({ kind: "text", text: action.text ?? "", enter: e.target.checked })
              }
            />{" "}
            {tr("回车", "Enter")}
          </label>
        </div>
      )}

      {mode === "toggle_app" && (
        <input
          className="rh-input is-sm"
          type="text"
          placeholder={
            isMac
              ? tr("如 /Applications/Safari.app", "e.g. /Applications/Safari.app")
              : tr("如 C:\\Program Files\\...\\app.exe", "e.g. C:\\Program Files\\...\\app.exe")
          }
          value={action.target ?? ""}
          onChange={(e) => onChange({ kind: "toggle_app", target: e.target.value })}
        />
      )}

      {mode === "mac_shortcut" && (
        <div style={{ display: "flex", flexDirection: "column", gap: 4 }}>
          {macShortcuts.length > 0 && (
            <select
              className="rh-select is-sm"
              value={macShortcuts.includes(action.target ?? "") ? (action.target ?? "") : ""}
              onChange={(e) => {
                if (e.target.value) {
                  onChange({ kind: "mac_shortcut", target: e.target.value }, e.target.value);
                }
              }}
            >
              <option value="">{tr("从系统快捷指令选择…", "Pick from Apple Shortcuts…")}</option>
              {macShortcuts.map((sc) => (
                <option key={sc} value={sc}>
                  {sc}
                </option>
              ))}
            </select>
          )}
          <input
            className="rh-input is-sm"
            type="text"
            placeholder={tr("快捷指令精确名称", "Exact Shortcut name")}
            value={action.target ?? ""}
            onChange={(e) =>
              onChange({ kind: "mac_shortcut", target: e.target.value }, e.target.value)
            }
          />
        </div>
      )}
    </div>
  );
}

/** Closing an editor with unsaved edits (Escape, 关闭, 取消) asks first instead of dropping them. */
function useDiscardGuard(snapshot: string, onClose: () => void) {
  const initial = useRef(snapshot);
  const [asking, setAsking] = useState(false);
  const dirty = snapshot !== initial.current;
  const latest = useRef({ dirty, asking, onClose });
  latest.current = { dirty, asking, onClose };
  const requestClose = () => {
    if (latest.current.dirty) setAsking(true);
    else latest.current.onClose();
  };
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      if (latest.current.asking) setAsking(false);
      else if (latest.current.dirty) setAsking(true);
      else latest.current.onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);
  return { asking, setAsking, requestClose };
}

function DiscardBar({ onDiscard, onKeep }: { onDiscard: () => void; onKeep: () => void }) {
  const { tr } = useI18n();
  return (
    <div className="rh-modal-footer-right" role="alert">
      <span className="rh-card-caption">
        {tr("改动还没保存，关闭会丢失。", "Unsaved changes will be lost if you close.")}
      </span>
      <button type="button" className="rh-btn is-danger" onClick={onDiscard}>
        {tr("放弃改动", "Discard")}
      </button>
      <button type="button" className="rh-btn is-primary" autoFocus onClick={onKeep}>
        {tr("继续编辑", "Keep Editing")}
      </button>
    </div>
  );
}

export function GridEditorModal({
  buttonName,
  initialAction,
  commonActions,
  macShortcuts = [],
  platform = "darwin",
  onClose,
  onSave,
}: {
  buttonName: string;
  initialAction: ActionData;
  commonActions: CommonActionEntry[];
  macShortcuts?: string[];
  platform?: string;
  onClose: () => void;
  onSave: (action: ActionData) => void;
}) {
  const { tr, tf } = useI18n();
  const [title, setTitle] = useState(initialAction.target ?? "");
  const [cells, setCells] = useState<GridCellData[]>(() => {
    const src = initialAction.cells ?? [];
    return Array.from({ length: 9 }, (_, i) => src[i] ?? { title: "", action: { kind: "none" } });
  });
  const guard = useDiscardGuard(JSON.stringify({ title, cells }), onClose);

  const filteredCommons = useMemo(
    () =>
      filterCommonActionsForPlatform(commonActions, platform).filter(
        (c) => c.target !== "app_switcher"
      ),
    [commonActions, platform]
  );
  const commonMap = useMemo(
    () => new Map(commonActions.map((c) => [c.target, c.name])),
    [commonActions]
  );

  const configured = cells.filter((c) => c.action.kind !== "none").length;

  return (
    <div
      className="rh-modal-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label={tr("配置九宫格面板", "Configure 3×3 Grid Panel")}
    >
      <div className="rh-modal-card is-wide">
        <div className="rh-modal-head">
          <h3 className="rh-modal-title">
            {tf("配置九宫格面板 · {btn}", "Configure 3×3 Grid Panel · {btn}", { btn: buttonName })}
          </h3>
          <button type="button" className="rh-btn is-sm" onClick={guard.requestClose}>
            {tr("关闭", "Close")}
          </button>
        </div>

        <div className="rh-field-stack">
          <label className="rh-field-label" htmlFor="rh-grid-title">
            {tr("面板标题（可选）", "Panel Title (optional)")}
          </label>
          <input
            id="rh-grid-title"
            className="rh-input"
            type="text"
            maxLength={60}
            placeholder={tr("例如：剪辑常用、办公快捷", "e.g. Video Editing, Quick Office")}
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>

        <div className="rh-grid-editor-cells">
          {cells.map((cell, idx) => (
            <div key={idx} className="rh-grid-editor-cell">
              <div className="rh-field-label">
                {tf("格位 {n}", "Slot {n}", { n: idx + 1 })}
              </div>
              <input
                className="rh-input is-sm"
                type="text"
                placeholder={tf("显示名称 {n}", "Label {n}", { n: idx + 1 })}
                value={cell.title}
                onChange={(e) => {
                  const next = [...cells];
                  next[idx] = { ...cell, title: e.target.value };
                  setCells(next);
                }}
              />
              <SubActionInlineFields
                action={cell.action}
                platform={platform}
                filteredCommons={filteredCommons}
                commonMap={commonMap}
                macShortcuts={macShortcuts}
                allowNone={true}
                onChange={(nextAct, suggestedTitle) => {
                  const next = [...cells];
                  next[idx] = {
                    title: cell.title || suggestedTitle || "",
                    action: nextAct,
                  };
                  setCells(next);
                }}
              />
            </div>
          ))}
        </div>

        <div className="rh-modal-footer">
          <span className="rh-card-caption">
            {tf(
              "已配置 {n} / 9 格（至少设置 1 格即可保存）",
              "{n} / 9 slots configured (at least 1 required to save)",
              { n: configured }
            )}
          </span>
          {guard.asking ? (
            <DiscardBar onDiscard={onClose} onKeep={() => guard.setAsking(false)} />
          ) : (
            <div className="rh-modal-footer-right">
              <button type="button" className="rh-btn" onClick={guard.requestClose}>
                {tr("取消", "Cancel")}
              </button>
              <button
                type="button"
                className="rh-btn is-primary"
                disabled={configured === 0}
                onClick={() => onSave({ kind: "grid", target: title.trim(), cells })}
              >
                {tr("保存九宫格", "Save Grid")}
              </button>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

export function MacroEditorModal({
  buttonName,
  initialAction,
  commonActions,
  macShortcuts = [],
  platform = "darwin",
  onClose,
  onSave,
}: {
  buttonName: string;
  initialAction: ActionData;
  commonActions: CommonActionEntry[];
  macShortcuts?: string[];
  platform?: string;
  onClose: () => void;
  onSave: (action: ActionData) => void;
}) {
  const { tr, tf } = useI18n();
  const [title, setTitle] = useState(initialAction.target ?? "");
  const [steps, setSteps] = useState<MacroStepData[]>(() =>
    initialAction.steps && initialAction.steps.length > 0
      ? initialAction.steps
      : [{ action: { kind: "common", target: "copy" }, delay_ms: 120 }]
  );
  const [stepMsg, setStepMsg] = useState("");
  const guard = useDiscardGuard(JSON.stringify({ title, steps }), onClose);

  const filteredCommons = useMemo(
    () =>
      filterCommonActionsForPlatform(commonActions, platform).filter(
        (c) => c.target !== "app_switcher"
      ),
    [commonActions, platform]
  );
  const commonMap = useMemo(
    () => new Map(commonActions.map((c) => [c.target, c.name])),
    [commonActions]
  );

  // v0.3.1 macro_editor.apply_template: keep any text / app already entered.
  const applyTemplate = (name: "paste_enter" | "app_paste") => {
    const text = steps.find((st) => st.action.kind === "text" && st.action.text)?.action.text ?? "";
    const app =
      steps.find((st) => (st.action.kind === "toggle_app" || st.action.kind === "app") && st.action.target)
        ?.action.target ?? "";
    setSteps(
      name === "paste_enter"
        ? [
            { action: { kind: "text", text, enter: false }, delay_ms: 120 },
            { action: { kind: "shortcut", keys: ["enter"] }, delay_ms: 120 },
          ]
        : [
            { action: { kind: "toggle_app", target: app }, delay_ms: 450 },
            { action: { kind: "text", text, enter: false }, delay_ms: 120 },
          ]
    );
    setStepMsg(
      name === "paste_enter"
        ? tr(
            "已套用模板：粘贴后按回车建议间隔 120 ms。",
            "Template applied: 120 ms delay recommended between paste and Enter."
          )
        : tr(
            "已套用模板：启动应用后建议等待 450 ms 再粘贴。",
            "Template applied: 450 ms delay recommended after launching app before pasting."
          )
    );
  };

  const moveStep = (idx: number, dir: -1 | 1) => {
    const to = idx + dir;
    if (to < 0 || to >= steps.length) return;
    const next = [...steps];
    [next[idx], next[to]] = [next[to], next[idx]];
    setSteps(next);
  };

  return (
    <div
      className="rh-modal-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label={tr("配置多步动作链", "Configure Multi-Step Macro")}
    >
      <div className="rh-modal-card is-wide">
        <div className="rh-modal-head">
          <h3 className="rh-modal-title">
            {tf("配置多步动作链 · {btn}", "Configure Multi-Step Macro · {btn}", { btn: buttonName })}
          </h3>
          <button type="button" className="rh-btn is-sm" onClick={guard.requestClose}>
            {tr("关闭", "Close")}
          </button>
        </div>

        <div className="rh-field-stack">
          <label className="rh-field-label" htmlFor="rh-macro-title">
            {tr(
              "动作链名称（可选；运行中按遥控器返回键可随时中止）",
              "Macro Name (optional; press Back on the remote anytime to abort)"
            )}
          </label>
          <input
            id="rh-macro-title"
            className="rh-input"
            type="text"
            maxLength={60}
            placeholder={tr("例如：复制并切换应用", "e.g. Copy & Switch App")}
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>

        <div className="rh-macro-templates">
          <span className="rh-card-caption">
            {tr(
              "常用模板（会替换下方步骤，已填的文字和应用会保留）：",
              "Templates (replaces steps below while keeping your text & app):"
            )}
          </span>
          <button type="button" className="rh-btn is-sm is-quiet" onClick={() => applyTemplate("paste_enter")}>
            {tr("模板：粘贴文本并回车", "Template: Paste & Enter")}
          </button>
          <button type="button" className="rh-btn is-sm is-quiet" onClick={() => applyTemplate("app_paste")}>
            {tr("模板：打开应用并粘贴", "Template: Open App & Paste")}
          </button>
        </div>

        <div className="rh-card-body">
          {steps.map((step, idx) => (
            <div key={idx} className="rh-macro-step-row" style={{ alignItems: "flex-start" }}>
              <span className="rh-macro-index">{idx + 1}</span>
              <SubActionInlineFields
                action={step.action}
                platform={platform}
                filteredCommons={filteredCommons}
                commonMap={commonMap}
                macShortcuts={macShortcuts}
                allowNone={false}
                onChange={(nextAct) => {
                  const next = [...steps];
                  next[idx] = { ...step, action: nextAct };
                  setSteps(next);
                }}
              />
              <span className="rh-field-label" style={{ paddingTop: 6 }}>
                {tr("等待", "Wait")}
              </span>
              <input
                className="rh-input is-sm"
                type="number"
                min={0}
                max={10000}
                style={{ width: 72 }}
                value={step.delay_ms}
                onChange={(e) => {
                  const next = [...steps];
                  next[idx] = {
                    ...step,
                    delay_ms: Math.max(0, Math.min(10000, Number(e.target.value) || 0)),
                  };
                  setSteps(next);
                }}
              />
              <span className="rh-field-label" style={{ paddingTop: 6 }}>ms</span>
              <div style={{ display: "inline-flex", gap: 4, paddingTop: 2 }}>
                <button
                  type="button"
                  className="rh-btn is-sm is-quiet"
                  disabled={idx === 0}
                  title={tr("上移", "Move up")}
                  onClick={() => moveStep(idx, -1)}
                >
                  ↑
                </button>
                <button
                  type="button"
                  className="rh-btn is-sm is-quiet"
                  disabled={idx === steps.length - 1}
                  title={tr("下移", "Move down")}
                  onClick={() => moveStep(idx, 1)}
                >
                  ↓
                </button>
                <button
                  type="button"
                  className="rh-btn is-sm"
                  title={tr("测试此步骤", "Test this step")}
                  onClick={async () => {
                    setStepMsg("");
                    try {
                      await testAction(step.action);
                      setStepMsg(tf("步骤 {n} 测试已执行", "Step {n} executed", { n: idx + 1 }));
                    } catch (err) {
                      setStepMsg(
                        tf("步骤 {n} 失败：{err}", "Step {n} failed: {err}", {
                          n: idx + 1,
                          err: localizeBackendMessage(String(err)),
                        })
                      );
                    }
                  }}
                >
                  {tr("测", "Test")}
                </button>
                <button
                  type="button"
                  className="rh-link-btn is-danger"
                  disabled={steps.length <= 1}
                  onClick={() => setSteps(steps.filter((_, i) => i !== idx))}
                >
                  {tr("移除", "Remove")}
                </button>
              </div>
            </div>
          ))}
          {stepMsg && <div className="rh-card-caption">{stepMsg}</div>}
          <div className="rh-card-caption">
            {tr(
              "安全提示：任一步骤出错会自动停止后续步骤；等待期间按遥控器返回键可立即中止。",
              "Safety: Execution stops automatically if any step fails. Press Back on the remote during any wait to cancel immediately."
            )}
          </div>
        </div>

        <div className="rh-modal-footer">
          <button
            type="button"
            className="rh-btn is-sm"
            disabled={steps.length >= 8}
            onClick={() =>
              setSteps([...steps, { action: { kind: "common", target: "paste" }, delay_ms: 120 }])
            }
          >
            {tf("+ 添加步骤（{n}/8）", "+ Add Step ({n}/8)", { n: steps.length })}
          </button>
          {guard.asking ? (
            <DiscardBar onDiscard={onClose} onKeep={() => guard.setAsking(false)} />
          ) : (
            <div className="rh-modal-footer-right">
              <button type="button" className="rh-btn" onClick={guard.requestClose}>
                {tr("取消", "Cancel")}
              </button>
              <button
                type="button"
                className="rh-btn is-primary"
                onClick={() => onSave({ kind: "macro", target: title.trim(), steps })}
              >
                {tr("保存动作链", "Save Macro")}
              </button>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

export function AddLayerModal({
  platform,
  onClose,
  onCreate,
}: {
  platform: string;
  onClose: () => void;
  onCreate: (appId: string, name: string) => void;
}) {
  const { tr } = useI18n();
  const [appId, setAppId] = useState("");
  const [name, setName] = useState("");
  const [probing, setProbing] = useState(false);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const handleCaptureForeground = async () => {
    setProbing(true);
    try {
      // Wait 2.5 seconds so the user can switch to the target app window!
      await new Promise((r) => window.setTimeout(r, 2500));
      const fg = await getForegroundApp();
      if (fg) {
        setAppId(fg);
        if (!name.trim()) {
          const pretty = fg.replace(/^exe:/i, "").replace(/\.exe$/i, "").split(".").pop() ?? fg;
          setName(pretty);
        }
      }
    } finally {
      setProbing(false);
    }
  };

  return (
    <div
      className="rh-modal-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label={tr("新建应用覆盖层", "New App Override Layer")}
    >
      <div className="rh-modal-card" style={{ width: "min(460px, 92vw)" }}>
        <div className="rh-modal-head">
          <h3 className="rh-modal-title">{tr("新建应用覆盖层", "New App Override Layer")}</h3>
          <button type="button" className="rh-btn is-sm" onClick={onClose}>
            {tr("关闭", "Close")}
          </button>
        </div>

        <p className="rh-card-caption">
          {tr(
            "为指定软件创建专属按键覆盖层；未重定义的按键自动继承全局默认。点「2.5 秒后抓取」后切到目标软件窗口即可自动读取。",
            'Create app-specific key overrides; unassigned keys inherit the Global Default. Click "Capture in 2.5s" and switch to the target app to fill automatically.'
          )}
        </p>

        <div className="rh-field-stack">
          <label className="rh-field-label" htmlFor="rh-layer-appid">
            {tr("应用标识", "App Identifier")}
          </label>
          <div style={{ display: "flex", gap: 8 }}>
            <input
              id="rh-layer-appid"
              className="rh-input"
              type="text"
              placeholder={
                isMacPlatform(platform)
                  ? tr("例如 com.microsoft.VSCode", "e.g. com.microsoft.VSCode")
                  : tr("例如 exe:code.exe", "e.g. exe:code.exe")
              }
              value={appId}
              onChange={(e) => setAppId(e.target.value)}
            />
            <button
              type="button"
              className="rh-btn"
              disabled={probing}
              onClick={() => void handleCaptureForeground()}
            >
              {probing
                ? tr("请切到目标窗口…", "Switch to target window…")
                : tr("2.5 秒后抓取", "Capture in 2.5s")}
            </button>
          </div>
        </div>

        <div className="rh-field-stack">
          <label className="rh-field-label" htmlFor="rh-layer-name">
            {tr("显示名称", "Display Name")}
          </label>
          <input
            id="rh-layer-name"
            className="rh-input"
            type="text"
            placeholder={tr("例如：VS Code、剪映、浏览器", "e.g. VS Code, Premiere, Browser")}
            value={name}
            onChange={(e) => setName(e.target.value)}
          />
        </div>

        <div className="rh-modal-footer">
          <span />
          <div className="rh-modal-footer-right">
            <button type="button" className="rh-btn" onClick={onClose}>
              {tr("取消", "Cancel")}
            </button>
            <button
              type="button"
              className="rh-btn is-primary"
              disabled={!appId.trim()}
              onClick={() => onCreate(appId.trim(), name.trim() || appId.trim())}
            >
              {tr("创建应用层", "Create Layer")}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
