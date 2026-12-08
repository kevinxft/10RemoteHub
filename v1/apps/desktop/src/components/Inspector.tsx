/**
 * Right-hand 328px Inspector modeled directly on 0.3.2 `ui/inspector.py`:
 * - Frozen top header: Segmented gesture selector (单击/双击/长按), key title & summary,
 *   contextual inline value editor, plain-language hint, clear/mute/test controls.
 * - Scrollable lower body: Dedicated Voice Key editor OR 2-column categorized 1-click Palette
 *   + collapsible 「名称与位置」 disclosure.
 */

import { useEffect, useMemo, useState } from "react";
import { useI18n } from "../i18n";
import { localizeBackendMessage } from "../i18n/backend";
import { mouseMoveStatus } from "../mouseMove";
import { nineKeyStatus } from "../nineKey";
import { listLaunchableApps, pickPathDialog, subscribeFileDrop } from "../api";
import {
  actionText,
  buildPalette,
  canRepeatSingleAction,
  chipHint,
  chipId,
  defaultActionForChip,
  effectiveButton,
  isMacPlatform,
  isVoiceButton,
  needsInlineEditor,
  platformUnsupported,
} from "../presentation";
import type {
  ActionData,
  AppLayerData,
  ButtonData,
  CommonActionEntry,
  GestureSlot,
  LaunchableAppInfo,
  RemoteData,
} from "../types";
import { AppMenuPickerModal, UiControlPickerModal } from "./AxPickerModals";
import { GridEditorModal, MacroEditorModal } from "./GridMacroModals";
import { Disclosure, SegmentedControl, ToggleSwitch } from "./Primitives";
import { formatChordReadable, ShortcutRecorder } from "./ShortcutRecorder";

interface InspectorProps {
  remote: RemoteData;
  button: ButtonData | null;
  layer: AppLayerData | null;
  gesture: GestureSlot;
  editMode: boolean;
  commonActions: CommonActionEntry[];
  commonMap: ReadonlyMap<string, string>;
  macShortcuts: string[];
  platform: string;
  onGestureChange: (g: GestureSlot) => void;
  onAssignAction: (gesture: GestureSlot, action: ActionData) => void;
  onClearAction: (gesture: GestureSlot) => void;
  onMuteInLayer: (gesture: GestureSlot) => void;
  onTestAction: (action: ActionData) => void;
  onUpdateVoice?: (patch: Partial<RemoteData["voice"]>) => void;
  onGoVoiceSettings: () => void;
  onRenameButton: (name: string) => void;
  onUpdateRect: (rect: [number, number, number, number]) => void;
  onToggleEditMode: (on: boolean) => void;
  onReplacePhoto: (file: File) => void;
  onRemoveButton: () => void;
  /** Reports an unsaved text draft (with its save callback) so the app can ask before leaving. */
  onPendingTextChange?: (pending: { save: () => void } | null) => void;
  /** Open the nine-key key registration panel for the current gesture. */
  onOpenNineKey?: () => void;
  /** Open the mouse-move key registration panel for the current gesture. */
  onOpenMouseMove?: () => void;
}

export function Inspector({
  remote,
  button,
  layer,
  gesture,
  editMode,
  commonActions,
  commonMap,
  macShortcuts,
  platform,
  onGestureChange,
  onAssignAction,
  onClearAction,
  onMuteInLayer,
  onTestAction,
  onUpdateVoice: _onUpdateVoice,
  onGoVoiceSettings,
  onRenameButton,
  onUpdateRect,
  onToggleEditMode,
  onReplacePhoto,
  onRemoveButton,
  onPendingTextChange,
  onOpenNineKey,
  onOpenMouseMove,
}: InspectorProps) {
  const { locale, tr, tf } = useI18n();
  const [draftChip, setDraftChip] = useState<string | null>(null);

  const [textDraft, setTextDraft] = useState("");
  const [textEnter, setTextEnter] = useState(false);
  const [targetDraft, setTargetDraft] = useState("");
  const [appDraft, setAppDraft] = useState("");
  const [menuPathDraft, setMenuPathDraft] = useState("");
  const [nameDraft, setNameDraft] = useState("");
  const [detailsOpen, setDetailsOpen] = useState(false);
  const [gridModalOpen, setGridModalOpen] = useState(false);
  const [macroModalOpen, setMacroModalOpen] = useState(false);
  const [uiPickerOpen, setUiPickerOpen] = useState(false);
  const [menuPickerOpen, setMenuPickerOpen] = useState(false);
  const [browseError, setBrowseError] = useState("");
  const [launchableApps, setLaunchableApps] = useState<LaunchableAppInfo[]>([]);
  const [launchableLoading, setLaunchableLoading] = useState(false);
  const [appPickerOpen, setAppPickerOpen] = useState(false);
  const [appFilter, setAppFilter] = useState("");
  const [dropHover, setDropHover] = useState(false);

  const profileButtons =
    (remote?.profiles.find((p) => p.id === remote.active_profile_id) ?? remote?.profiles[0])?.buttons ?? [];
  const voiceKey = isVoiceButton(button);
  const effBtn = useMemo(() => (button ? effectiveButton(button, layer) : null), [button, layer]);

  const savedAction: ActionData = useMemo(() => {
    if (!button) return { kind: "none" };
    if (layer) {
      const ov = layer.overrides[button.id]?.[gesture];
      if (ov) return ov;
      return { kind: "none" };
    }
    return gesture === "single"
      ? button.action
      : gesture === "double"
        ? button.double_action
        : button.long_action;
  }, [button, layer, gesture]);

  const inheritedAction: ActionData | null = useMemo(() => {
    if (!button || !layer) return null;
    if (layer.overrides[button.id]?.[gesture]) return null;
    return gesture === "single"
      ? button.action
      : gesture === "double"
        ? button.double_action
        : button.long_action;
  }, [button, layer, gesture]);

  const activeChip = draftChip ?? chipId(savedAction);
  const unsupportedWhy = draftChip ? null : platformUnsupported(savedAction, platform);
  const mouseExclusive = Boolean(effBtn && effBtn.action.kind === "mouse");

  // Sync local field drafts when key / layer / gesture / savedAction changes
  useEffect(() => {
    setDraftChip(null);
    setTextDraft(savedAction.kind === "text" ? (savedAction.text ?? "") : "");
    setTextEnter(savedAction.kind === "text" ? Boolean(savedAction.enter) : false);
    setTargetDraft(savedAction.target ?? "");
    setAppDraft(savedAction.application ?? "");
    setMenuPathDraft(
      savedAction.kind === "app_menu"
        ? (((savedAction.spec as Record<string, unknown> | undefined)?.path as string[] | undefined) ?? []).join("/")
        : ""
    );
    setNameDraft(button?.name ?? "");
    setAppPickerOpen(false);
    setAppFilter("");
    setDropHover(false);
  }, [button?.id, layer?.id, gesture, savedAction]);

  const pathEditorOpen = !voiceKey && (activeChip === "toggle_app" || activeChip === "file");

  const loadLaunchableApps = async () => {
    setLaunchableLoading(true);
    setBrowseError("");
    try {
      const list = await listLaunchableApps();
      setLaunchableApps(list);
    } catch (err) {
      setBrowseError(localizeBackendMessage(String(err)));
    } finally {
      setLaunchableLoading(false);
    }
  };

  useEffect(() => {
    if (!pathEditorOpen || !button) {
      setDropHover(false);
      return;
    }
    let alive = true;
    let unlisten: (() => void) | null = null;
    void subscribeFileDrop((ev) => {
      if (!alive) return;
      if (ev.type === "hover") {
        setDropHover(true);
      } else if (ev.type === "leave") {
        setDropHover(false);
      } else if (ev.type === "drop") {
        setDropHover(false);
        const first = ev.paths.find((p) => p.trim().length > 0)?.trim();
        if (!first) return;
        setBrowseError("");
        setTargetDraft(first);
        setDraftChip(null);
        setAppPickerOpen(false);
        onAssignAction(
          gesture,
          activeChip === "file"
            ? { kind: "file", target: first, application: appDraft.trim() }
            : { kind: "toggle_app", target: first }
        );
      }
    }).then((fn) => {
      if (alive) {
        unlisten = fn;
      } else {
        fn();
      }
    });
    return () => {
      alive = false;
      unlisten?.();
    };
  }, [pathEditorOpen, activeChip, button?.id, gesture, appDraft, onAssignAction]);

  const filteredLaunchableApps = useMemo(() => {
    const q = appFilter.trim().toLowerCase();
    if (!q) return launchableApps;
    return launchableApps.filter(
      (a) => a.name.toLowerCase().includes(q) || a.path.toLowerCase().includes(q)
    );
  }, [launchableApps, appFilter]);

  const textDirty =
    activeChip === "text" &&
    (textDraft !== (savedAction.kind === "text" ? (savedAction.text ?? "") : "") ||
      textEnter !== (savedAction.kind === "text" ? Boolean(savedAction.enter) : false));

  useEffect(() => {
    if (!onPendingTextChange) return;
    onPendingTextChange(
      textDirty && textDraft.length > 0
        ? { save: () => onAssignAction(gesture, { kind: "text", text: textDraft, enter: textEnter }) }
        : null
    );
  }, [textDirty, textDraft, textEnter, gesture, onAssignAction, onPendingTextChange]);
  useEffect(() => () => onPendingTextChange?.(null), [onPendingTextChange]);

  const palette = useMemo(
    () => buildPalette(commonActions, platform, gesture),
    [commonActions, platform, gesture, locale]
  );

  const hasLayerOverride = Boolean(button && layer?.overrides[button.id]?.[gesture]);
  const canClear = layer ? hasLayerOverride : savedAction.kind !== "none";

  const handleChooseChip = (ident: string) => {
    if (!button || voiceKey) return;
    if (needsInlineEditor(ident)) {
      setDraftChip(ident);
      if (ident === "hold" || ident === "latch") {
        const mod = savedAction.kind === "hold" && savedAction.keys?.[0] ? savedAction.keys[0] : ident === "latch" ? "cmd" : "shift";
        onAssignAction(gesture, { kind: "hold", target: ident, keys: [mod] });
      } else if (ident === "nine_key") {
        // v0.3.1: register (or confirm auto-identified) keys first; the action is saved from there.
        setDraftChip(null);
        onOpenNineKey?.();
      } else if (ident === "mouse_move") {
        setDraftChip(null);
        onOpenMouseMove?.();
      }
      return;
    }
    setDraftChip(null);
    onAssignAction(gesture, defaultActionForChip(ident));
  };

  if (!button) {
    return (
      <aside className="rh-inspector">
        <div className="rh-inspector-head">
          <h3 className="rh-inspector-key-title">{tr("选择一个按键", "Select a Button")}</h3>
          <div className="rh-inspector-summary">
            {tr("在左侧遥控器照片上点任意按键或引线。", "Click any button or callout on the remote photo on the left.")}
          </div>
        </div>
      </aside>
    );
  }

  const gestureLabel =
    gesture === "single"
      ? tr("单击", "Single")
      : gesture === "double"
        ? tr("双击", "Double")
        : tr("长按", "Long Press");
  const baseGestureAction = button
    ? gesture === "single"
      ? button.action
      : gesture === "double"
        ? button.double_action
        : button.long_action
    : undefined;
  const baseGestureText =
    !baseGestureAction || baseGestureAction.kind === "none"
      ? tr("未设置", "Unassigned")
      : actionText(baseGestureAction, commonMap, platform);
  const summaryText = textDirty
    ? tf("未保存 · 原动作保留：{act}", "Unsaved · Current: {act}", {
        act: actionText(savedAction, commonMap, platform),
      })
    : layer && !hasLayerOverride
      ? tf("继承全局默认：{act}", "Inherits Global Default: {act}", {
          act: actionText(inheritedAction ?? { kind: "none" }, commonMap, platform),
        })
      : tf("{gesture}动作：{act}", "{gesture}: {act}", {
          gesture: gestureLabel,
          act: actionText(savedAction, commonMap, platform),
        });

  const modifierChoices = isMacPlatform(platform)
    ? [
        { id: "cmd", label: "⌘ Command" },
        { id: "ctrl", label: "⌃ Control" },
        { id: "alt", label: "⌥ Option" },
        { id: "shift", label: "⇧ Shift" },
      ]
    : [
        { id: "ctrl", label: "Ctrl" },
        { id: "alt", label: "Alt" },
        { id: "shift", label: "Shift" },
        { id: "cmd", label: "Win" },
      ];

  return (
    <aside className="rh-inspector" aria-label={tr("按键动作检查器", "Button Action Inspector")}>
      {gridModalOpen && (
        <GridEditorModal
          buttonName={button.name}
          initialAction={savedAction.kind === "grid" ? savedAction : defaultActionForChip("grid")}
          commonActions={commonActions}
          macShortcuts={macShortcuts}
          platform={platform}
          onClose={() => setGridModalOpen(false)}
          onSave={(act) => {
            setGridModalOpen(false);
            setDraftChip(null);
            onAssignAction(gesture, act);
          }}
        />
      )}

      {macroModalOpen && (
        <MacroEditorModal
          buttonName={button.name}
          initialAction={savedAction.kind === "macro" ? savedAction : defaultActionForChip("macro")}
          commonActions={commonActions}
          macShortcuts={macShortcuts}
          platform={platform}
          onClose={() => setMacroModalOpen(false)}
          onSave={(act) => {
            setMacroModalOpen(false);
            setDraftChip(null);
            onAssignAction(gesture, act);
          }}
        />
      )}

      {uiPickerOpen && (
        <UiControlPickerModal
          initialAppId={
            savedAction.kind === "ui_element"
              ? (savedAction.application ?? layer?.app_id ?? "")
              : (layer?.app_id ?? "")
          }
          initialOp={
            savedAction.kind === "ui_element" && savedAction.target === "focus"
              ? "focus"
              : "press"
          }
          initialSpec={
            savedAction.kind === "ui_element"
              ? (savedAction.spec as {
                  app_name?: string;
                  role?: string;
                  label?: string;
                  signature?: string;
                } | null)
              : null
          }
          onClose={() => setUiPickerOpen(false)}
          onConfirm={(picked) => {
            setUiPickerOpen(false);
            setDraftChip(null);
            onAssignAction(gesture, {
              kind: "ui_element",
              application: picked.application || layer?.app_id || "",
              target: picked.op,
              spec: picked.spec,
            });
          }}
        />
      )}

      {menuPickerOpen && (
        <AppMenuPickerModal
          initialAppId={
            savedAction.kind === "app_menu"
              ? (savedAction.application ?? layer?.app_id ?? "")
              : (layer?.app_id ?? "")
          }
          initialPath={
            savedAction.kind === "app_menu"
              ? (((savedAction.spec as Record<string, unknown> | undefined)?.path as string[] | undefined) ?? [])
              : []
          }
          onClose={() => setMenuPickerOpen(false)}
          onConfirm={(picked) => {
            setMenuPickerOpen(false);
            setDraftChip(null);
            setMenuPathDraft(picked.path.join("/"));
            onAssignAction(gesture, {
              kind: "app_menu",
              application: picked.application,
              spec: { path: picked.path },
            });
          }}
        />
      )}

      {/* Frozen Top Header */}
      <div className="rh-inspector-head">
        <SegmentedControl
          compact
          ariaLabel={tr("选择按键手势", "Choose button gesture")}
          value={voiceKey || mouseExclusive ? "single" : gesture}
          options={[
            {
              value: "single",
              label: tr("单击", "Single"),
              tip: tr(
                "轻按一下就执行。这个键若也设了「双击」，会稍等 0.28 秒确认没有第二下再执行。",
                "Runs on a single tap. If Double Press is also assigned, waits 0.28s to confirm no second press arrives."
              ),
            },
            {
              value: "double",
              label: tr("双击", "Double"),
              disabled: voiceKey || mouseExclusive,
              tip: voiceKey
                ? tr(
                    "语音键固定为按住说话，不能设置双击。",
                    "The Voice key is dedicated to voice input and cannot have a Double Press action."
                  )
                : mouseExclusive
                  ? tr(
                      "模拟鼠标会独占整颗按键，不能再设置双击。",
                      "Mouse actions take over the entire button and cannot combine with Double Press."
                    )
                  : tr(
                      "0.28 秒内连按两下时执行；不设置则这个键没有双击。",
                      "Runs when pressed twice within 0.28s. Leave unassigned to keep single press instant."
                    ),
            },
            {
              value: "long",
              label: tr("长按", "Long Press"),
              disabled: voiceKey || mouseExclusive,
              tip: voiceKey
                ? tr(
                    "语音键固定为按住说话，不能设置长按。",
                    "The Voice key is dedicated to voice input and cannot have a Long Press action."
                  )
                : mouseExclusive
                  ? tr(
                      "模拟鼠标会独占整颗按键，不能再设置长按。",
                      "Mouse actions take over the entire button and cannot combine with Long Press."
                    )
                  : tr(
                      "按住超过 0.55 秒时执行，不用等松手；不设置则这个键没有长按。",
                      "Triggers after holding for 0.55s (no release needed). Leave unassigned to disable."
                    ),
            },
          ]}
          onChange={(g) => onGestureChange(g)}
        />

        <div className="rh-inspector-key-row">
          <h3 className="rh-inspector-key-title">{button.name}</h3>
          {layer && (
            <span className="rh-card-caption">
              {hasLayerOverride ? `★ ${layer.name}` : tr("继承全局", "Inherited")}
            </span>
          )}
        </div>

        <div className={`rh-inspector-summary ${textDirty ? "is-dirty" : ""}`}>{summaryText}</div>

        {/* Inline Value Editor (only when selected action kind needs parameters) */}
        {!voiceKey && activeChip === "shortcut" && (
          <div className="rh-inline-editor">
            <ShortcutRecorder
              compact
              ariaLabel={tr("录制按键或组合键", "Record key or shortcut")}
              keys={savedAction.kind === "shortcut" ? (savedAction.keys ?? []) : []}
              platform={platform}
              allowModifierOnly={false}
              onRecorded={(chord) => {
                setDraftChip(null);
                onAssignAction(gesture, { kind: "shortcut", keys: chord });
              }}
            />
          </div>
        )}

        {!voiceKey && activeChip === "text" && (
          <div className="rh-inline-editor">
            <textarea
              className="rh-textarea"
              placeholder={tr(
                "输入按下此键时自动粘贴的文本（支持中文与多行）",
                "Text to paste automatically when pressed (supports Unicode and multiple lines)"
              )}
              value={textDraft}
              onChange={(e) => setTextDraft(e.target.value)}
            />
            <div className="rh-field-inline">
              <span className="rh-card-caption">{tr("输入后自动按回车发送", "Press Enter after pasting")}</span>
              <ToggleSwitch
                checked={textEnter}
                ariaLabel={tr("输入后自动按回车发送", "Press Enter after pasting")}
                onChange={setTextEnter}
              />
            </div>
            <div style={{ display: "flex", justifyContent: "flex-end" }}>
              <button
                type="button"
                className="rh-btn is-sm is-primary"
                title={tr(
                  "保存后按键就把这段文字粘贴到当前光标处。",
                  "Pastes this text at the active cursor position when pressed."
                )}
                disabled={!textDraft.length}
                onClick={() => {
                  setDraftChip(null);
                  onAssignAction(gesture, { kind: "text", text: textDraft, enter: textEnter });
                }}
              >
                {tr("保存文本", "Save Text")}
              </button>
            </div>
          </div>
        )}

        {!voiceKey && (activeChip === "hold" || activeChip === "latch") && (
          <div className="rh-inline-editor">
            <label className="rh-field-label" htmlFor="rh-mod-select">
              {activeChip === "hold"
                ? tr("选择要按住的修饰键", "Choose modifier key to hold")
                : tr("选择要保持的修饰键", "Choose modifier key to latch")}
            </label>
            <select
              id="rh-mod-select"
              className="rh-select is-sm"
              value={savedAction.kind === "hold" ? (savedAction.keys?.[0] ?? "shift") : "shift"}
              onChange={(e) => {
                setDraftChip(null);
                onAssignAction(gesture, {
                  kind: "hold",
                  target: activeChip,
                  keys: [e.target.value],
                });
              }}
            >
              {modifierChoices.map((m) => (
                <option key={m.id} value={m.id}>
                  {m.label}
                </option>
              ))}
            </select>
          </div>
        )}

        {!voiceKey && (activeChip === "toggle_app" || activeChip === "file") && (
          <div className="rh-inline-editor">
            <div
              className={`rh-drop-zone${dropHover ? " is-over" : ""}`}
              role="button"
              tabIndex={0}
              onClick={async () => {
                if (activeChip === "toggle_app") {
                  const next = !appPickerOpen;
                  setAppPickerOpen(next);
                  if (next && launchableApps.length === 0) {
                    await loadLaunchableApps();
                  }
                } else {
                  setBrowseError("");
                  try {
                    const picked = await pickPathDialog("file");
                    if (picked) {
                      setTargetDraft(picked);
                      setDraftChip(null);
                      onAssignAction(gesture, {
                        kind: "file",
                        target: picked,
                        application: appDraft.trim(),
                      });
                    }
                  } catch (err) {
                    setBrowseError(localizeBackendMessage(String(err)));
                  }
                }
              }}
              onKeyDown={(e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  e.currentTarget.click();
                }
              }}
            >
              <div className="rh-drop-zone-title">
                {dropHover
                  ? tr("松手即可绑定此路径", "Drop to bind this path")
                  : activeChip === "toggle_app"
                    ? tr(
                        "把桌面应用图标拖到这里，或点此从列表选",
                        "Drop an app icon here, or click to pick from list"
                      )
                    : tr(
                        "把要打开的文件拖到这里，或点此浏览",
                        "Drop a file or folder here, or click to browse"
                      )}
              </div>
              <div className="rh-drop-zone-sub">
                {activeChip === "toggle_app"
                  ? isMacPlatform(platform)
                    ? tr(
                        "支持直接拖入 .app，或从本机「应用程序」列表搜索",
                        "Drop any .app bundle, or search installed Applications"
                      )
                    : tr(
                        "支持直接拖入桌面快捷方式 / .exe，或从本机列表（含公用桌面）搜索",
                        "Drop a desktop shortcut / .exe, or search installed apps"
                      )
                  : tr("支持任意文件或文件夹，拖入即自动保存", "Supports any file or folder — saves on drop")}
              </div>
            </div>

            {activeChip === "toggle_app" && (
              <div style={{ display: "flex", gap: 6 }}>
                <button
                  type="button"
                  className="rh-btn is-sm"
                  style={{ flex: 1 }}
                  onClick={async () => {
                    const next = !appPickerOpen;
                    setAppPickerOpen(next);
                    if (next && launchableApps.length === 0) {
                      await loadLaunchableApps();
                    }
                  }}
                >
                  {appPickerOpen
                    ? tr("收起应用列表", "Hide App List")
                    : tr("从本机应用列表选…", "Pick Installed App…")}
                </button>
                <button
                  type="button"
                  className="rh-btn is-sm"
                  title={tr("从磁盘浏览 .exe / .lnk / .app。", "Browse disk for .exe / .lnk / .app.")}
                  onClick={async () => {
                    setBrowseError("");
                    try {
                      const picked = await pickPathDialog("app");
                      if (picked) {
                        setTargetDraft(picked);
                        setDraftChip(null);
                        setAppPickerOpen(false);
                        onAssignAction(gesture, { kind: "toggle_app", target: picked });
                      }
                    } catch (err) {
                      setBrowseError(localizeBackendMessage(String(err)));
                    }
                  }}
                >
                  {tr("浏览磁盘…", "Browse…")}
                </button>
              </div>
            )}

            {activeChip === "toggle_app" && appPickerOpen && (
              <div className="rh-app-picker-panel">
                <div style={{ display: "flex", gap: 6 }}>
                  <input
                    className="rh-input is-sm"
                    style={{ flex: 1 }}
                    type="text"
                    placeholder={tr("搜索应用名（如 微信、QQ、WorkBuddy）…", "Search app name (e.g. Chrome, Slack)…")}
                    value={appFilter}
                    onChange={(e) => setAppFilter(e.target.value)}
                    autoFocus
                  />
                  <button
                    type="button"
                    className="rh-btn is-sm"
                    disabled={launchableLoading}
                    onClick={() => void loadLaunchableApps()}
                  >
                    {launchableLoading ? tr("读取中…", "Loading…") : tr("刷新", "Refresh")}
                  </button>
                </div>
                <div className="rh-app-picker-list">
                  {launchableLoading && launchableApps.length === 0 ? (
                    <div className="rh-card-caption">
                      {tr("正在扫描桌面、开始菜单与运行中应用…", "Scanning installed and running apps…")}
                    </div>
                  ) : filteredLaunchableApps.length === 0 ? (
                    <div className="rh-card-caption">
                      {tr(
                        "未找到匹配的应用，可直接把桌面图标拖到上方虚线框内。",
                        "No matching apps found. You can drag an app icon onto the drop zone above."
                      )}
                    </div>
                  ) : (
                    filteredLaunchableApps.map((item) => {
                      const tag =
                        item.source === "running"
                          ? tr("运行中", "Running")
                          : item.source === "desktop"
                            ? tr("桌面", "Desktop")
                            : item.source === "start_menu"
                              ? tr("开始菜单", "Start Menu")
                              : item.source === "applications"
                                ? tr("应用程序", "Applications")
                                : "";
                      return (
                        <button
                          key={`${item.name}-${item.path}`}
                          type="button"
                          className="rh-app-picker-item"
                          title={item.path}
                          onClick={() => {
                            setTargetDraft(item.path);
                            setDraftChip(null);
                            setAppPickerOpen(false);
                            setBrowseError("");
                            onAssignAction(gesture, { kind: "toggle_app", target: item.path });
                          }}
                        >
                          <span className="rh-app-picker-name">{item.name}</span>
                          {tag && (
                            <span
                              className={`rh-app-picker-tag${item.source === "running" ? " is-running" : ""}`}
                            >
                              {tag}
                            </span>
                          )}
                        </button>
                      );
                    })
                  )}
                </div>
              </div>
            )}

            <label className="rh-field-label" htmlFor="rh-target-path">
              {activeChip === "toggle_app"
                ? tr("应用程序路径（也可直接粘贴）", "Application Path (or paste directly)")
                : tr("目标文件路径", "Target File Path")}
            </label>
            <div style={{ display: "flex", gap: 6 }}>
              <input
                id="rh-target-path"
                className="rh-input is-sm"
                style={{ flex: 1 }}
                type="text"
                placeholder={
                  activeChip === "toggle_app"
                    ? isMacPlatform(platform)
                      ? "/Applications/Notes.app"
                      : "C:\\Program Files\\...\\app.exe"
                    : tr("选择、拖入或输入文件路径", "Pick, drop, or enter file path")
                }
                value={targetDraft}
                onChange={(e) => setTargetDraft(e.target.value)}
              />
              {activeChip === "file" && (
                <button
                  type="button"
                  className="rh-btn is-sm"
                  title={tr("从磁盘上选择要打开的文件。", "Browse disk for a file to open.")}
                  onClick={async () => {
                    setBrowseError("");
                    try {
                      const picked = await pickPathDialog("file");
                      if (picked) {
                        setTargetDraft(picked);
                        setDraftChip(null);
                        onAssignAction(gesture, {
                          kind: "file",
                          target: picked,
                          application: appDraft.trim(),
                        });
                      }
                    } catch (err) {
                      setBrowseError(localizeBackendMessage(String(err)));
                    }
                  }}
                >
                  {tr("浏览…", "Browse…")}
                </button>
              )}
            </div>
            {activeChip === "file" && (
              <div style={{ display: "flex", gap: 6 }}>
                <input
                  className="rh-input is-sm"
                  style={{ flex: 1 }}
                  type="text"
                  placeholder={tr("打开方式（留空使用系统默认）", "Open with (leave blank for system default)")}
                  value={appDraft}
                  onChange={(e) => setAppDraft(e.target.value)}
                />
                <button
                  type="button"
                  className="rh-btn is-sm"
                  title={tr("从「应用程序」里选择要打开的 App。", "Choose an app to open this file with.")}
                  onClick={async () => {
                    setBrowseError("");
                    try {
                      const picked = await pickPathDialog("app");
                      if (picked) setAppDraft(picked);
                    } catch (err) {
                      setBrowseError(localizeBackendMessage(String(err)));
                    }
                  }}
                >
                  {tr("选择 App…", "Choose App…")}
                </button>
              </div>
            )}
            {browseError && (
              <div className="rh-card-caption" style={{ color: "var(--bad)" }}>
                {browseError}
              </div>
            )}
            <div style={{ display: "flex", justifyContent: "flex-end" }}>
              <button
                type="button"
                className="rh-btn is-sm is-primary"
                title={tr(
                  "保存后按键就用上面的方式打开这个文件或 App。",
                  "Saves this path so pressing the button opens it."
                )}
                disabled={!targetDraft.trim()}
                onClick={() => {
                  setDraftChip(null);
                  setAppPickerOpen(false);
                  onAssignAction(
                    gesture,
                    activeChip === "file"
                      ? { kind: "file", target: targetDraft.trim(), application: appDraft.trim() }
                      : { kind: "toggle_app", target: targetDraft.trim() }
                  );
                }}
              >
                {tr("保存路径", "Save Path")}
              </button>
            </div>
          </div>
        )}

        {!voiceKey && activeChip === "mac_shortcut" && (
          <div className="rh-inline-editor">
            <label className="rh-field-label" htmlFor="rh-mac-sc">
              {tr("选择或输入快捷指令名称", "Pick or enter Apple Shortcut name")}
            </label>
            <input
              id="rh-mac-sc"
              className="rh-input is-sm"
              list="rh-mac-shortcuts-list"
              placeholder={tr("例如：专注模式", "e.g. Focus Mode")}
              value={targetDraft}
              onChange={(e) => setTargetDraft(e.target.value)}
            />
            <datalist id="rh-mac-shortcuts-list">
              {macShortcuts.map((s) => (
                <option key={s} value={s} />
              ))}
            </datalist>
            <div style={{ display: "flex", justifyContent: "flex-end" }}>
              <button
                type="button"
                className="rh-btn is-sm is-primary"
                title={tr("保存后按键就运行这个快捷指令。", "Runs this Apple Shortcut when pressed.")}
                disabled={!targetDraft.trim()}
                onClick={() => {
                  setDraftChip(null);
                  onAssignAction(gesture, { kind: "mac_shortcut", target: targetDraft.trim() });
                }}
              >
                {tr("保存快捷指令", "Save Shortcut")}
              </button>
            </div>
          </div>
        )}

        {!voiceKey && activeChip === "nine_key" && savedAction.kind === "nine_key" && (
          <div className="rh-inline-editor">
            <div className="rh-card-caption">{nineKeyStatus(profileButtons, savedAction.spec)}</div>
            <button
              type="button"
              className="rh-btn is-sm is-primary"
              title={tr(
                "重新指定遥控器上哪颗键对应九键的数字 0–9、方向、确定、退格和切换。",
                "Reassign which remote keys map to digits 0–9, arrows, OK, Backspace, and Switch."
              )}
              onClick={() => onOpenNineKey?.()}
            >
              {tr("调整九键键位…", "Configure T9 Keys…")}
            </button>
          </div>
        )}

        {!voiceKey && activeChip === "mouse_move" && savedAction.kind === "mouse_move" && (
          <div className="rh-inline-editor">
            <div className="rh-card-caption">
              {mouseMoveStatus(profileButtons, savedAction.spec, button.id)}
            </div>
            <button
              type="button"
              className="rh-btn is-sm is-primary"
              title={tr(
                "重新指定鼠标移动模式的上、下、左、右、确定及可选返回键（触发键不可与 5 个控制键重合）。",
                "Reassign Up, Down, Left, Right, OK, and optional Back keys for cursor mode (cannot overlap with the trigger key)."
              )}
              onClick={() => onOpenMouseMove?.()}
            >
              {tr("调整鼠标控制键…", "Configure Cursor Keys…")}
            </button>
          </div>
        )}

        {!voiceKey && activeChip === "grid" && (
          <div className="rh-inline-editor">
            <div className="rh-mini-grid-3x3">
              {Array.from({ length: 9 }, (_, i) => {
                const cell = savedAction.kind === "grid" ? savedAction.cells?.[i] : undefined;
                const empty = !cell || cell.action.kind === "none";
                const label = empty
                  ? `${i + 1} · ${tr("空", "Empty")}`
                  : `${i + 1} · ${cell.title || tr("已设", "Set")}`;
                return (
                  <button
                    key={i}
                    type="button"
                    className={`rh-mini-grid-tile ${empty ? "is-empty" : ""}`}
                    title={
                      empty
                        ? tf("第 {n} 格还没有动作，点击设置", "Slot {n} is empty — click to configure", {
                            n: i + 1,
                          })
                        : tf("第 {n} 格：{title}，点击修改", "Slot {n}: {title} — click to edit", {
                            n: i + 1,
                            title: cell.title || tr("已设置动作", "Assigned"),
                          })
                    }
                    onClick={() => setGridModalOpen(true)}
                  >
                    {label}
                  </button>
                );
              })}
            </div>
            <button
              type="button"
              className="rh-btn is-sm is-primary"
              title={tr(
                "设置 3×3 面板每一格的名字和动作；按遥控器数字 1–9 直接执行对应格。",
                "Configure each cell in the 3×3 panel; press digits 1–9 on your remote to trigger directly."
              )}
              onClick={() => setGridModalOpen(true)}
            >
              {tr("配置九宫格…", "Configure 3×3 Grid…")}
            </button>
          </div>
        )}

        {!voiceKey && activeChip === "macro" && (
          <div className="rh-inline-editor">
            <div className="rh-card-caption">
              {savedAction.kind === "macro" && savedAction.steps?.length
                ? tf("已编排 {n} 步连续动作", "{n} steps configured", {
                    n: savedAction.steps.length,
                  })
                : tr("点击下方按钮编排 1–8 步连续动作", "Click below to build a 1–8 step sequence")}
            </div>
            <button
              type="button"
              className="rh-btn is-sm is-primary"
              title={tr(
                "按顺序编排最多 8 步操作（按键、文本、等待等）；执行中按返回键可随时中止。",
                "Chain up to 8 actions (shortcuts, text, waits); press Back on the remote anytime to abort."
              )}
              onClick={() => setMacroModalOpen(true)}
            >
              {tr("配置动作链…", "Configure Macro…")}
            </button>
          </div>
        )}

        {!voiceKey && activeChip === "ui_element" && (
          <div className="rh-inline-editor">
            {savedAction.kind === "ui_element" && savedAction.spec ? (
              <div className="rh-card-caption">
                {savedAction.target === "focus"
                  ? tr("已绑定聚焦控件：", "Bound focus target: ")
                  : tr("已绑定点击控件：", "Bound click target: ")}
                <strong>
                  {String((savedAction.spec as Record<string, unknown>).label ?? tr("界面控件", "UI Control"))}
                </strong>
                {String((savedAction.spec as Record<string, unknown>).app_name ?? "") ||
                savedAction.application
                  ? ` (${String((savedAction.spec as Record<string, unknown>).app_name ?? "") || savedAction.application})`
                  : ""}
              </div>
            ) : (
              <div className="rh-card-caption">
                {tr(
                  "支持悬停自动捕捉目标软件中的任意按钮或输入框（无需手动输入）。",
                  "Hover to automatically capture any button or input field inside a running app."
                )}
              </div>
            )}
            <button
              type="button"
              className="rh-btn is-sm is-primary"
              title={tr(
                "在屏幕上指定一个按钮或区域：按键时直接点击它，或把焦点移到它（如滚动区、输入框）。",
                "Pick an on-screen button or region to click or focus directly when pressed."
              )}
              onClick={() => setUiPickerOpen(true)}
            >
              {savedAction.kind === "ui_element"
                ? tr("重新指定界面控件…", "Re-pick UI Control…")
                : tr("指定界面控件…", "Pick UI Control…")}
            </button>
          </div>
        )}

        {!voiceKey && activeChip === "app_menu" && (
          <div className="rh-inline-editor">
            {savedAction.kind === "app_menu" &&
            (((savedAction.spec as Record<string, unknown> | undefined)?.path as string[] | undefined)
              ?.length ?? 0) >= 2 ? (
              <div className="rh-card-caption">
                {tr("已选菜单：", "Menu item: ")}
                <strong>
                  {(
                    ((savedAction.spec as Record<string, unknown> | undefined)?.path as
                      | string[]
                      | undefined) ?? []
                  ).join(" → ")}
                </strong>
                {savedAction.application
                  ? tf("（仅限 {app}）", " ({app} only)", { app: savedAction.application })
                  : tr("（前台任意应用）", " (any foreground app)")}
              </div>
            ) : (
              <div className="rh-card-caption">
                {tr(
                  "从运行中的应用顶部菜单栏里直接点选命令，支持任意层级子菜单。",
                  "Pick any command directly from a running app's menu bar, including nested submenus."
                )}
              </div>
            )}
            <div style={{ display: "flex", gap: 6 }}>
              <button
                type="button"
                className="rh-btn is-sm is-primary"
                title={tr(
                  "从目标应用顶部菜单栏里点选一个命令；以后按键就直接执行它，不占用快捷键。",
                  "Pick a menu command to trigger directly without needing a keyboard shortcut."
                )}
                style={{ flex: 1 }}
                onClick={() => setMenuPickerOpen(true)}
              >
                {menuPathDraft
                  ? tr("重新选择菜单命令…", "Change Menu Command…")
                  : tr("选择菜单命令…", "Pick Menu Command…")}
              </button>
            </div>
          </div>
        )}

        {unsupportedWhy && (
          <div className="rh-inspector-hint is-warn" role="note">
            {tf(
              "当前系统无法执行这个动作：{why}。配置已保留，可以改选其他动作。",
              "Cannot run on this OS: {why}. Saved configuration is preserved; you may pick another action.",
              { why: unsupportedWhy }
            )}
          </div>
        )}
        <div className="rh-inspector-hint">
          {voiceKey ? (
            tr(
              "语音键固定负责开始与结束语音输入（单次最长 60 秒），不会与其他按键冲突。",
              "The Voice key is dedicated to starting and stopping dictation (up to 60s per session) without conflicting with other buttons."
            )
          ) : activeChip === "repeat_single" && effBtn ? (
            effBtn.action.kind === "none" ? (
              tr(
                "当前尚未设置「单击」动作；请先切回「单击」选一个动作，按住就会连续触发它。",
                'No "Single" press action is assigned yet. Assign a Single press action first so holding repeats it.'
              )
            ) : !canRepeatSingleAction(effBtn.action) ? (
              tf(
                "当前单击动作（{act}）不支持连续重复。可以连发的是按键/组合键、文本，以及滚动、翻页、音量、切歌、标签页、窗口、桌面切换和撤销这类常见操作。",
                'The current Single action ({act}) cannot auto-repeat. Repeatable actions include shortcuts, text, scrolling, paging, volume, tracks, tabs, windows, desktops, and undo.',
                { act: actionText(effBtn.action, commonMap, platform) }
              )
            ) : (
              tf(
                "按住不放将每隔 80ms 连续触发单击动作「{act}」，松手即停（可与双击共存）。",
                'Holding repeats "{act}" every 80 ms until released (compatible with Double Press).',
                { act: actionText(effBtn.action, commonMap, platform) }
              )
            )
          ) : (
            chipHint(activeChip, platform)
          )}
        </div>

        {!voiceKey && (
          <div className="rh-inspector-actions">
            {canClear && (
              <button
                type="button"
                className="rh-btn is-sm is-danger"
                title={
                  layer
                    ? tf(
                        "移除此应用对{gesture}的覆盖，恢复全局默认（{base}）",
                        "Remove this app's {gesture} override and restore Global Default ({base})",
                        { gesture: gestureLabel, base: baseGestureText }
                      )
                    : tr(
                        "只清除当前手势；另外两种手势的设置保留",
                        "Clears only this gesture; the other two gestures remain unchanged"
                      )
                }
                onClick={() => {
                  setDraftChip(null);
                  onClearAction(gesture);
                }}
              >
                {layer
                  ? tr("恢复继承全局", "Restore Global")
                  : tf("清除{gesture}", "Clear {gesture}", { gesture: gestureLabel })}
              </button>
            )}
            {layer && (
              <button
                type="button"
                className="rh-btn is-sm is-quiet"
                title={tr(
                  "只在此应用中屏蔽当前手势，不影响全局默认",
                  "Disable this gesture only in this app without changing Global Default"
                )}
                onClick={() => {
                  setDraftChip(null);
                  onMuteInLayer(gesture);
                }}
              >
                {tr("此应用无操作", "No Action Here")}
              </button>
            )}
            <span className="rh-spacer" />
            {savedAction.kind !== "none" &&
              savedAction.kind !== "voice" &&
              savedAction.kind !== "repeat_single" && (
                <button
                  type="button"
                  className="rh-btn is-sm"
                  title={tr(
                    "立刻执行一次当前动作，看看效果；不用拿起遥控器。",
                    "Trigger this action immediately to test it without touching the remote."
                  )}
                  onClick={() => onTestAction(savedAction)}
                >
                  {tr("测试", "Test")}
                </button>
              )}
          </div>
        )}
      </div>

      {/* Scrollable Lower Body */}
      <div className="rh-inspector-body">
        {voiceKey ? (
          <div className="rh-card-body">
            <div className="rh-voice-summary-card">
              <div className="rh-voice-summary-row">
                <span className="rh-field-label">{tr("麦克风来源", "Microphone Source")}</span>
                <strong>
                  {remote.voice.mic_source === "remote"
                    ? tr("用遥控器麦克风", "Remote Microphone")
                    : remote.voice.mic_source === "computer"
                      ? tr("用电脑麦克风", "Computer Microphone")
                      : tr("未启用", "Off")}
                </strong>
              </div>
              {remote.voice.mic_source !== "disabled" && (
                <>
                  <div className="rh-voice-summary-row">
                    <span className="rh-field-label">{tr("语音软件唤起键", "Voice App Trigger")}</span>
                    <strong>
                      {remote.voice.trigger_mode === "manual"
                        ? tr("手动控制识别软件", "Manual")
                        : formatChordReadable(remote.voice.trigger_keys, platform)}
                    </strong>
                  </div>
                  <div className="rh-voice-summary-row">
                    <span className="rh-field-label">{tr("怎么说话", "Recording Mode")}</span>
                    <strong>
                      {remote.voice.record_mode === "hold"
                        ? tr("按住说话", "Hold to Talk")
                        : tr("按一下切换", "Press to Toggle")}
                    </strong>
                  </div>
                </>
              )}
            </div>

            <div className="rh-card-caption">
              {tr(
                "所有语音麦克风、唤起快捷键和识别软件对齐设置统一在「语音设置」页面管理，避免多处修改产生混淆。",
                'Manage microphone source, trigger hotkeys, and dictation alignment together in the "Voice" tab.'
              )}
            </div>

            <button
              type="button"
              className="rh-btn is-primary"
              title={tr(
                "麦克风来源、识别软件的唤起键和录音方式（按住说话或按一下开始/再按结束）都在「语音设置」页调整。",
                "Configure microphone source, dictation hotkeys, and recording mode in the Voice tab."
              )}
              onClick={onGoVoiceSettings}
            >
              {tr("前往「语音设置」配置 →", "Open Voice Settings →")}
            </button>
          </div>
        ) : (
          <>
            <div className="rh-side-caption">
              {tr("选择当前手势要执行的动作", "Choose an action for this gesture")}
            </div>
            {palette.map((group) => (
              <div key={group.group} className="rh-palette-group">
                <div className="rh-palette-group-title">{group.group}</div>
                <div className="rh-palette-grid">
                  {group.items.map((item) => (
                    <button
                      key={item.id}
                      type="button"
                      title={chipHint(item.id, platform)}
                      className={`rh-chip ${activeChip === item.id ? "is-active" : ""}`}
                      onClick={() => handleChooseChip(item.id)}
                    >
                      {item.title}
                    </button>
                  ))}
                </div>
              </div>
            ))}
          </>
        )}

        {/* Collapsible 「名称与位置」 (hidden while editing an App Layer, per DESIGN.md) */}
        {!layer && (
          <div style={{ borderTop: "1px solid var(--line)", paddingTop: 10 }}>
            <Disclosure
              label={tr("名称与位置", "Name & Position")}
              open={detailsOpen}
              onToggle={() => setDetailsOpen((v) => !v)}
            >
              <div className="rh-field-stack">
                <label className="rh-field-label" htmlFor="rh-btn-name">
                  {tr("按键名称", "Button Name")}
                </label>
                <input
                  id="rh-btn-name"
                  className="rh-input is-sm"
                  type="text"
                  value={nameDraft}
                  onChange={(e) => setNameDraft(e.target.value)}
                  onBlur={() => {
                    const trimmed = nameDraft.trim();
                    if (trimmed && trimmed !== button.name) onRenameButton(trimmed);
                  }}
                />
              </div>

              <div className="rh-field-inline">
                <span className="rh-field-label">{tr("在照片上框选位置", "Edit Position on Photo")}</span>
                <ToggleSwitch
                  checked={editMode}
                  ariaLabel={tr("在照片上框选位置", "Edit Position on Photo")}
                  onChange={onToggleEditMode}
                />
              </div>

              <div className="rh-rect-grid">
                {(["X", "Y", tr("宽", "W"), tr("高", "H")] as const).map((axis, idx) => (
                  <label key={idx} className="rh-rect-input">
                    <span>{axis}</span>
                    <input
                      type="number"
                      step={0.5}
                      min={0}
                      max={100}
                      value={Number((button.rect[idx] * 100).toFixed(1))}
                      onChange={(e) => {
                        const pct = Math.max(0, Math.min(100, Number(e.target.value) || 0));
                        const next: [number, number, number, number] = [...button.rect];
                        next[idx] = Number((pct / 100).toFixed(4));
                        onUpdateRect(next);
                      }}
                    />
                    <span>%</span>
                  </label>
                ))}
              </div>

              <div className="rh-field-stack">
                <div className="rh-field-inline">
                  <span className="rh-field-label">{tr("初始按键报文", "Raw Key Packet")}</span>
                  <span className="rh-card-caption">
                    {button.raw_packet?.source === "captured"
                      ? tr("已实测记录", "Captured")
                      : button.raw_packet?.press_hex
                        ? tr("已记录（导出时保留）", "Saved (included in export)")
                        : tr("首次按下后自动记录", "Auto-captured on first press")}
                  </span>
                </div>
                {button.raw_packet?.press_hex && (
                  <code className="rh-mono" style={{ fontSize: 11, wordBreak: "break-all" }}>
                    {button.raw_packet.press_hex}
                    {button.raw_packet.release_hex ? ` / ${button.raw_packet.release_hex}` : ""}
                  </code>
                )}
              </div>

              <div className="rh-field-inline">
                <label className="rh-btn is-sm" style={{ cursor: "pointer" }}>
                  {tr("更换照片…", "Replace Photo…")}
                  <input
                    type="file"
                    accept="image/png,image/jpeg,image/webp"
                    style={{ display: "none" }}
                    onChange={(e) => {
                      const f = e.target.files?.[0];
                      if (f) onReplacePhoto(f);
                      e.target.value = "";
                    }}
                  />
                </label>
                <button
                  type="button"
                  className="rh-link-btn is-danger"
                  onClick={onRemoveButton}
                >
                  {tr("移除这个键", "Remove Button")}
                </button>
              </div>
            </Disclosure>
          </div>
        )}
      </div>
    </aside>
  );
}
