/**
 * Dedicated V0.3.2-parity Chat-Input Auto-Focus Settings Card:
 * - Global toggle: auto-focus when switching back to enabled chat apps
 * - Voice toggle: auto-focus right before starting voice dictation
 * - Explicit app whitelist selectable from running apps, with per-app manual
 *   「学习输入框」 / 「学习聊天记录区域」 hover pickers, 「翻页键滚动聊天记录」 and the latest
 *   focus outcome per app.
 */

import { useCallback, useEffect, useRef, useState } from "react";
import {
  getChatFocusSnapshot,
  getChatFocusStatus,
  listRunningApps,
  reloadChatFocusSnapshot,
  saveChatFocusConfig,
} from "../api";
import { useI18n } from "../i18n";
import { localizeBackendMessage } from "../i18n/backend";
import type { ChatFocusConfigData, ChatFocusStatusEntry, RunningAppInfo } from "../types";
import { UiControlPickerModal } from "./AxPickerModals";
import { SettingCard, SettingRow, StatusPill, ToggleSwitch } from "./Primitives";

interface ChatFocusCardProps {
  onTell: (msg: string, isError?: boolean) => void;
  onSyncVoiceAutoFocus?: (enabled: boolean) => void;
}

const GENERIC_ELECTRON_STEMS: ReadonlySet<string> = new Set([
  "app",
  "main",
  "client",
  "desktop",
  "launcher",
  "updater",
  "setup",
  "helper",
]);

function exeAppAliasMatches(a: string, b: string): boolean {
  const al = a.trim().toLowerCase();
  const bl = b.trim().toLowerCase();
  if (al === bl) return true;
  if (!al.startsWith("exe:") || !bl.startsWith("exe:") || !al.endsWith(".exe") || !bl.endsWith(".exe")) {
    return false;
  }
  const sa = al.slice(4, -4);
  const sb = bl.slice(4, -4);
  if ((sa === "wechat" && sb === "weixin") || (sa === "weixin" && sb === "wechat")) {
    return true;
  }
  const stripApp = (s: string) => (s.endsWith("-app") ? s.slice(0, -4) : null);
  const baseA = stripApp(sa);
  if (baseA && baseA === sb && baseA.length >= 3 && !GENERIC_ELECTRON_STEMS.has(baseA)) {
    return true;
  }
  const baseB = stripApp(sb);
  if (baseB && baseB === sa && baseB.length >= 3 && !GENERIC_ELECTRON_STEMS.has(baseB)) {
    return true;
  }
  return false;
}

function lookupChatFocusStatus(
  statuses: Record<string, ChatFocusStatusEntry>,
  appId: string
): ChatFocusStatusEntry | undefined {
  if (statuses[appId]) return statuses[appId];
  const entries = Object.entries(statuses);
  const exact = entries.find(([k]) => k.toLowerCase() === appId.toLowerCase());
  if (exact) return exact[1];
  return entries.find(([k]) => exeAppAliasMatches(k, appId))?.[1];
}

export function ChatFocusCard({ onTell }: ChatFocusCardProps) {
  const { tr, tf } = useI18n();
  const [config, setConfig] = useState<ChatFocusConfigData>({
    enabled: false,
    voice_auto_focus: true,
    apps: {},
  });
  const [configLoaded, setConfigLoaded] = useState(false);
  const [configLoadError, setConfigLoadError] = useState<string | null>(null);
  const [appsLoadWarn, setAppsLoadWarn] = useState<string | null>(null);
  const [runningApps, setRunningApps] = useState<RunningAppInfo[]>([]);
  const [selectedAddApp, setSelectedAddApp] = useState("");
  const [pickingForApp, setPickingForApp] = useState<{
    appId: string;
    name: string;
    kind: "composer" | "history";
  } | null>(null);
  const [statuses, setStatuses] = useState<Record<string, ChatFocusStatusEntry>>({});

  // What chat focus last did in each listed app, refreshed while this page is open.
  useEffect(() => {
    let alive = true;
    const poll = async () => {
      const list = await getChatFocusStatus();
      if (alive) setStatuses(Object.fromEntries(list.map((e) => [e.app, e])));
    };
    void poll();
    const timer = window.setInterval(() => void poll(), 1500);
    return () => {
      alive = false;
      window.clearInterval(timer);
    };
  }, []);

  const latestConfigRef = useRef<ChatFocusConfigData>(config);
  latestConfigRef.current = config;
  const ackedConfigRef = useRef<ChatFocusConfigData>(config);
  const chatRevisionRef = useRef<string | null>(null);
  const editRevRef = useRef(0);
  const saveChainRef = useRef<Promise<void>>(Promise.resolve());

  const loadInitial = useCallback(async (forceReload = false) => {
    setConfigLoadError(null);
    setAppsLoadWarn(null);
    const [cfgRes, appsRes] = await Promise.allSettled([
      forceReload ? reloadChatFocusSnapshot() : getChatFocusSnapshot(),
      listRunningApps(),
    ]);

    let loadedCfg: ChatFocusConfigData | null = null;
    if (cfgRes.status === "fulfilled") {
      loadedCfg = cfgRes.value.config;
      chatRevisionRef.current = cfgRes.value.revision;
      latestConfigRef.current = cfgRes.value.config;
      ackedConfigRef.current = cfgRes.value.config;
      setConfig(cfgRes.value.config);
      setConfigLoaded(true);
    } else {
      chatRevisionRef.current = null;
      setConfigLoaded(false);
      setConfigLoadError(
        tf(
          "读取聊天输入框配置失败，已锁定编辑以保护原配置：{err}",
          "Failed to load chat input config (editing locked to protect existing file): {err}",
          { err: localizeBackendMessage(String(cfgRes.reason)) }
        )
      );
    }

    if (appsRes.status === "fulfilled") {
      const apps = appsRes.value;
      setRunningApps(apps);
      if (apps.length > 0) {
        const refApps = loadedCfg?.apps ?? latestConfigRef.current.apps;
        const firstUnadded = apps.find((a) => !refApps[a.app_id]);
        setSelectedAddApp((cur) =>
          cur && apps.some((a) => a.app_id === cur) ? cur : firstUnadded?.app_id ?? apps[0].app_id
        );
      }
    } else {
      setAppsLoadWarn(
        tf(
          "未能枚举运行中的应用（不影响已保存的白名单）：{err}",
          "Could not list running apps (saved allowlist unaffected): {err}",
          { err: localizeBackendMessage(String(appsRes.reason)) }
        )
      );
    }
  }, [tf]);

  useEffect(() => {
    void loadInitial();
  }, [loadInitial]);

  const persist = (
    updater: (cur: ChatFocusConfigData) => ChatFocusConfigData,
    successMsg: string
  ) => {
    if (!configLoaded) {
      onTell(
        tr(
          "配置尚未加载完成，已阻止覆盖原文件，请先重试加载。",
          "Configuration has not finished loading yet. Retry loading before making changes."
        ),
        true
      );
      return;
    }
    const rev = ++editRevRef.current;
    const prev = latestConfigRef.current;
    const next = updater(prev);
    latestConfigRef.current = next;
    setConfig(next);

    // Serialize saves strictly in order; an older failed save MUST NEVER roll back a newer
    // queued or already-committed edit (`rev < editRevRef.current`)!
    saveChainRef.current = saveChainRef.current
      .catch(() => {})
      .then(async () => {
        try {
          const nextRev = await saveChatFocusConfig(next, chatRevisionRef.current);
          if (nextRev !== null) {
            chatRevisionRef.current = nextRev;
          }
          ackedConfigRef.current = next;
          if (rev === editRevRef.current) {
            latestConfigRef.current = next;
            setConfig(next);
          }
          onTell(successMsg);
        } catch (err) {
          if (rev === editRevRef.current) {
            const fallback = ackedConfigRef.current;
            latestConfigRef.current = fallback;
            setConfig(fallback);
          }
          onTell(localizeBackendMessage(String(err)), true);
        }
      });
  };

  const configuredEntries = Object.entries(config.apps);
  const addableApps = runningApps.filter((a) => !config.apps[a.app_id]);

  return (
    <>
      {pickingForApp && (
        <UiControlPickerModal
          title={
            pickingForApp.kind === "history"
              ? tf("学习「{name}」的聊天记录区域", 'Learn Chat History Area for "{name}"', {
                  name: pickingForApp.name,
                })
              : tf("学习「{name}」的聊天输入框", 'Learn Chat Input Box for "{name}"', {
                  name: pickingForApp.name,
                })
          }
          initialAppId={pickingForApp.appId}
          initialOp={pickingForApp.kind === "history" ? "history" : "composer"}
          lockOp
          lockApp
          initialSpec={
            pickingForApp.kind === "history"
              ? config.apps[pickingForApp.appId]?.history_spec ?? null
              : config.apps[pickingForApp.appId]?.spec ?? null
          }
          onClose={() => setPickingForApp(null)}
          onConfirm={(picked) => {
            const { appId: targetId, name: targetName, kind } = pickingForApp;
            setPickingForApp(null);
            persist(
              (cur) => {
                const prevEntry = cur.apps[targetId];
                const base = prevEntry ?? { name: targetName, mode: "auto", enabled: true };
                const nextEntry =
                  kind === "history"
                    ? { ...base, history_spec: picked.spec }
                    : { ...base, mode: "manual", enabled: true, spec: picked.spec, locator: undefined };
                return { ...cur, apps: { ...cur.apps, [targetId]: nextEntry } };
              },
              kind === "history"
                ? tf("已学会「{name}」的聊天记录区域", 'Learned chat history area for "{name}"', {
                    name: targetName,
                  })
                : tf("已学会「{name}」的聊天输入框", 'Learned chat input box for "{name}"', {
                    name: targetName,
                  })
            );
          }}
        />
      )}

      <SettingCard
        title={tr("聊天输入框自动聚焦", "Chat Input Auto-Focus")}
        caption={tr(
          "在微信、飞书、Slack 等桌面聊天软件里自动把光标放回输入框，避免切回窗口或按语音键时打字漏字。",
          "Automatically restore focus to the message box in desktop chat apps (WeChat, Feishu, Slack, etc.) so switching back or dictating never drops text."
        )}
        badge={
          <StatusPill tone={config.enabled || config.voice_auto_focus ? "ok" : "neutral"}>
            {config.enabled
              ? tf("已启用（{count}）", "Enabled ({count})", {
                  count: configuredEntries.filter(([, e]) => e.enabled).length || tr("自动", "Auto"),
                })
              : config.voice_auto_focus
                ? tr("仅语音前聚焦", "Before Voice Only")
                : tr("未开启", "Off")}
          </StatusPill>
        }
      >
        {configLoadError && (
          <div className="rh-field-inline" style={{ marginBottom: 10, color: "var(--bad)" }}>
            <span className="rh-card-caption" style={{ color: "var(--bad)" }}>
              {configLoadError}
            </span>
            <button type="button" className="rh-btn is-sm" onClick={() => void loadInitial(true)}>
              {tr("重试加载", "Retry")}
            </button>
          </div>
        )}
        {appsLoadWarn && !configLoadError && (
          <div className="rh-card-caption" style={{ color: "var(--warn)", marginBottom: 8 }}>
            {appsLoadWarn}
          </div>
        )}
        <SettingRow
          bordered={false}
          title={tr("切换回聊天应用时自动聚焦输入框", "Auto-focus when switching back to chat apps")}
          description={tr(
            "从其他窗口切回下方勾选的聊天软件时，自动将光标放回消息输入框（正在弹窗或编辑其他内容时会自动让位）。",
            "Restore cursor focus to the composer when switching back to enabled chat apps (yields automatically when a dialog or another editor is active)."
          )}
          control={
            <ToggleSwitch
              checked={config.enabled}
              disabled={!configLoaded}
              ariaLabel={tr("切换回聊天应用时自动聚焦输入框", "Auto-focus when switching back to chat apps")}
              onChange={(enabled) =>
                persist(
                  (cur) => ({ ...cur, enabled }),
                  enabled
                    ? tr("已开启切回聊天软件自动聚焦", "Enabled auto-focus when returning to chat apps")
                    : tr("已关闭切回聊天软件自动聚焦", "Disabled auto-focus when returning to chat apps")
                )
              }
            />
          }
        />

        <SettingRow
          title={tr("按语音键前自动聚焦聊天输入框", "Auto-focus chat input before voice dictation")}
          description={tr(
            "按下遥控器语音键准备说话时，先自动把光标放回聊天输入框再开始听写。",
            "Move cursor focus back to the chat input box right before starting dictation when you press the Voice key."
          )}
          control={
            <ToggleSwitch
              checked={config.voice_auto_focus}
              disabled={!configLoaded}
              ariaLabel={tr("按语音键前自动聚焦聊天输入框", "Auto-focus chat input before voice dictation")}
              onChange={(voice_auto_focus) => {
                if (!configLoaded) return;
                // `save_chat_focus_config` transactionally commits BOTH `chat-focus.json` and
                // `remotes.json` and emits `LibraryChanged`, avoiding dual-save CAS races (R10-06).
                persist(
                  (cur) => ({ ...cur, voice_auto_focus }),
                  voice_auto_focus
                    ? tr("已开启语音前自动聚焦输入框", "Enabled pre-dictation input auto-focus")
                    : tr("已关闭语音前自动聚焦输入框", "Disabled pre-dictation input auto-focus")
                );
              }}
            />
          }
        />

        <div className="rh-chat-focus-whitelist">
          <div className="rh-field-inline" style={{ marginBottom: 8 }}>
            <span className="rh-field-label">
              {tr(
                "生效应用白名单（可选，可为指定软件手动框定聊天输入框）",
                "Target App Allowlist (optional; lets you manually teach the input box per app)"
              )}
            </span>
            <div style={{ display: "flex", gap: 6, alignItems: "center" }}>
              <select
                className="rh-select is-sm"
                aria-label={tr("选择要加入白名单的运行中应用", "Choose a running app to add")}
                value={selectedAddApp}
                disabled={!configLoaded}
                onChange={(e) => setSelectedAddApp(e.target.value)}
              >
                {addableApps.length === 0 ? (
                  <option value="">{tr("暂无更多运行中的应用", "No more running apps")}</option>
                ) : (
                  addableApps.map((a) => (
                    <option key={a.app_id} value={a.app_id}>
                      {a.name}
                    </option>
                  ))
                )}
              </select>
              <button
                type="button"
                className="rh-btn is-sm is-primary"
                disabled={!configLoaded || !selectedAddApp || !addableApps.some((a) => a.app_id === selectedAddApp)}
                onClick={() => {
                  const chosen = runningApps.find((a) => a.app_id === selectedAddApp);
                  if (!chosen) return;
                  const remaining = addableApps.filter((a) => a.app_id !== chosen.app_id);
                  setSelectedAddApp(remaining[0]?.app_id ?? "");
                  persist(
                    (cur) => ({
                      ...cur,
                      apps: {
                        ...cur.apps,
                        [chosen.app_id]: {
                          name: chosen.name,
                          mode: "auto",
                          enabled: true,
                          spec: null,
                        },
                      },
                    }),
                    tf("已将「{name}」加入聊天输入框聚焦列表", 'Added "{name}" to chat auto-focus list', {
                      name: chosen.name,
                    })
                  );
                }}
              >
                {tr("+ 添加应用", "+ Add App")}
              </button>
              <button
                type="button"
                className="rh-btn is-sm"
                onClick={async () => {
                  try {
                    const list = await listRunningApps();
                    setRunningApps(list);
                    setAppsLoadWarn(null);
                    const nextAdd = list.find((a) => !latestConfigRef.current.apps[a.app_id]);
                    if (nextAdd) setSelectedAddApp(nextAdd.app_id);
                    onTell(
                      tf("已刷新运行中的应用（共 {n} 个）", "Refreshed running apps ({n} found)", {
                        n: list.length,
                      })
                    );
                  } catch (err) {
                    const msg = localizeBackendMessage(String(err));
                    setAppsLoadWarn(msg);
                    onTell(msg, true);
                  }
                }}
              >
                {tr("刷新", "Refresh")}
              </button>
            </div>
          </div>

          {configuredEntries.length === 0 ? (
            <div className="rh-card-caption">
              {tr(
                "当前未指定特定应用；开启上方开关时将自动适配常见聊天软件（微信、飞书、钉钉、Slack、Telegram 等）。若某款软件未能自动识别，点上方「+ 添加应用」后即可手动指定它的聊天输入框。",
                'No specific apps listed yet. When enabled above, common chat apps (WeChat, Feishu, DingTalk, Slack, Telegram, etc.) are detected automatically. If an app isn\'t detected, click "+ Add App" above to teach its input box manually.'
              )}
            </div>
          ) : (
            <div className="rh-chat-focus-list">
              {configuredEntries.map(([appId, entry]) => (
                <div key={appId} className="rh-chat-focus-row">
                  <div className="rh-chat-focus-info">
                    <ToggleSwitch
                      checked={entry.enabled}
                      disabled={!configLoaded}
                      ariaLabel={tf("启用 {name} 自动聚焦", "Enable auto-focus for {name}", {
                        name: entry.name,
                      })}
                      onChange={(enabled) => {
                        persist(
                          (cur) => ({
                            ...cur,
                            apps: {
                              ...cur.apps,
                              [appId]: { ...(cur.apps[appId] ?? entry), enabled },
                            },
                          }),
                          enabled
                            ? tf("已启用「{name}」自动聚焦", 'Enabled auto-focus for "{name}"', {
                                name: entry.name,
                              })
                            : tf("已暂停「{name}」自动聚焦", 'Paused auto-focus for "{name}"', {
                                name: entry.name,
                              })
                        );
                      }}
                    />
                    <div>
                      <div style={{ fontWeight: 600, fontSize: 13 }}>{entry.name}</div>
                      <div className="rh-card-caption">
                        {entry.spec?.signature && !entry.spec.signature.startsWith("struct:")
                          ? tr(
                              "输入框：旧版学习记录，容易失效，请点「重新学习输入框」学一次",
                              'Input box: legacy record (fragile) — click "Re-learn Input Box" to upgrade'
                            )
                          : entry.spec?.signature
                            ? tf("输入框：已学习（{label}）", "Input box: learned ({label})", {
                                label: entry.spec.label || entry.spec.role,
                              })
                            : entry.mode === "manual" && entry.locator
                              ? tr(
                                  "检测到旧版手动定位规则，请点「重新学习输入框」完成升级",
                                  'Legacy manual rule detected — click "Re-learn Input Box" to upgrade'
                                )
                              : tr("输入框：自动识别", "Input box: auto")}
                        {" · "}
                        {entry.history_spec?.signature
                          ? tr("聊天记录区域：已学习", "History area: learned")
                          : tr("聊天记录区域：自动识别", "History area: auto")}
                      </div>
                      {(() => {
                        const st = lookupChatFocusStatus(statuses, appId);
                        if (!st) return null;
                        return (
                          <div
                            className="rh-card-caption"
                            style={{
                              color: ["restored", "already"].includes(st.code)
                                ? "var(--good)"
                                : ["manual_needed", "rebind", "unavailable"].includes(st.code)
                                  ? "var(--warn)"
                                  : undefined,
                            }}
                          >
                            {tf("最近一次：{msg}", "Last result: {msg}", {
                              msg: localizeBackendMessage(st.message),
                            })}
                          </div>
                        );
                      })()}
                      <label
                        className="rh-card-caption"
                        style={{ display: "flex", alignItems: "center", gap: 6, marginTop: 4 }}
                      >
                        <ToggleSwitch
                          checked={Boolean(entry.page_scroll)}
                          disabled={!configLoaded}
                          ariaLabel={tf("{name} 翻页键滚动聊天记录", "Scroll chat history with Page keys in {name}", {
                            name: entry.name,
                          })}
                          onChange={(page_scroll) =>
                            persist(
                              (cur) => ({
                                ...cur,
                                apps: {
                                  ...cur.apps,
                                  [appId]: { ...(cur.apps[appId] ?? entry), page_scroll },
                                },
                              }),
                              page_scroll
                                ? tf(
                                    "「{name}」在前台时，向上/向下翻页改为滚动聊天记录",
                                    'Page Up / Page Down will scroll chat history while "{name}" is active',
                                    { name: entry.name }
                                  )
                                : tf(
                                    "「{name}」的翻页键恢复为普通翻页",
                                    'Restored normal Page keys for "{name}"',
                                    { name: entry.name }
                                  )
                            )
                          }
                        />
                        {tr(
                          "翻页键滚动聊天记录（输入框保持光标，看完直接说话）",
                          "Scroll chat history with Page Up/Down (keeps cursor in input box)"
                        )}
                      </label>
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 6, alignItems: "center" }}>
                    <button
                      type="button"
                      className="rh-btn is-sm"
                      disabled={!configLoaded}
                      onClick={() => setPickingForApp({ appId, name: entry.name, kind: "composer" })}
                    >
                      {entry.spec?.signature || entry.locator
                        ? tr("重新学习输入框…", "Re-learn Input Box…")
                        : tr("学习输入框…", "Learn Input Box…")}
                    </button>
                    <button
                      type="button"
                      className="rh-btn is-sm"
                      disabled={!configLoaded}
                      onClick={() => setPickingForApp({ appId, name: entry.name, kind: "history" })}
                    >
                      {entry.history_spec?.signature
                        ? tr("重新学习聊天记录区域…", "Re-learn History Area…")
                        : tr("学习聊天记录区域…", "Learn History Area…")}
                    </button>
                    {Boolean(entry.history_spec?.signature) && (
                      <button
                        type="button"
                        className="rh-btn is-sm is-quiet"
                        disabled={!configLoaded}
                        onClick={() =>
                          persist(
                            (cur) => ({
                              ...cur,
                              apps: {
                                ...cur.apps,
                                [appId]: { ...(cur.apps[appId] ?? entry), history_spec: null },
                              },
                            }),
                            tf("「{name}」的聊天记录区域恢复为自动识别", 'Reset history area of "{name}" to Auto', {
                              name: entry.name,
                            })
                          )
                        }
                      >
                        {tr("记录区自动", "History Auto")}
                      </button>
                    )}
                    {Boolean(entry.spec?.signature || entry.locator) && (
                      <button
                        type="button"
                        className="rh-btn is-sm is-quiet"
                        disabled={!configLoaded}
                        onClick={() => {
                          persist(
                            (cur) => ({
                              ...cur,
                              apps: {
                                ...cur.apps,
                                [appId]: {
                                  ...(cur.apps[appId] ?? entry),
                                  mode: "auto",
                                  spec: null,
                                  locator: undefined,
                                },
                              },
                            }),
                            tf("已恢复「{name}」为自动识别模式", 'Reset "{name}" input box to Auto', {
                              name: entry.name,
                            })
                          );
                        }}
                      >
                        {tr("输入框自动", "Input Auto")}
                      </button>
                    )}
                    <button
                      type="button"
                      className="rh-link-btn is-danger"
                      disabled={!configLoaded}
                      onClick={() => {
                        persist(
                          (cur) => {
                            const nextApps = { ...cur.apps };
                            delete nextApps[appId];
                            return { ...cur, apps: nextApps };
                          },
                          tf("已移出「{name}」", 'Removed "{name}"', { name: entry.name })
                        );
                      }}
                    >
                      {tr("移除", "Remove")}
                    </button>
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      </SettingCard>
    </>
  );
}
