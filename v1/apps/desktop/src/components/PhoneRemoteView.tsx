/**
 * Phone QR Remote Workbench ("微信扫码遥控"):
 * - Sub-tab 1「扫码连接」: live QR pairing viewfinder, 4-digit grouped pairing code,
 *   NIC IP selector, port configuration, connected phones list, and virtual-mic voice bridge status.
 * - Sub-tab 2「面板配置」: embeds the pre-built H5 phone editor (`phone-editor/index.html`) connected
 *   over `ws://127.0.0.1:<port>`, expanding full-width when editing a 12×16 button grid and opening
 *   a local authorized app/file picker modal on `feishu: "pick-app"` postMessage.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  addPhoneRemoteApp,
  clearPhoneRemoteModes,
  disconnectAllPhones,
  exportPhoneRemoteModesJson,
  importPhoneRemoteModesJson,
  isTauriRuntime,
  listLaunchableApps,
  openPermissionSettings,
  pickPathDialog,
  regeneratePhoneRemoteToken,
  removePhoneRemoteApp,
  restartPhoneRemoteServer,
  updatePhoneRemoteSettings,
} from "../api";
import { useI18n } from "../i18n";
import { localizeBackendMessage } from "../i18n/backend";
import type { LaunchableAppInfo, PhoneRemoteOverview } from "../types";
import {
  ConfirmModal,
  SegmentedControl,
  SettingCard,
  SettingRow,
  StatusPill,
  ToggleSwitch,
} from "./Primitives";

interface PhoneRemoteViewProps {
  overview: PhoneRemoteOverview;
  onUpdated: (next: PhoneRemoteOverview) => void;
  onDisable: () => void;
  onToast: (msg: string, isError?: boolean) => void;
}

function groupPairingCode(token: string): string[] {
  return token.match(/.{1,4}/g) ?? [token];
}

function isProgramPath(path: string): boolean {
  return /\.(app|exe|lnk)$/i.test(path.replace(/[\\/]+$/, ""));
}

export function PhoneRemoteView({
  overview,
  onUpdated,
  onDisable,
  onToast,
}: PhoneRemoteViewProps) {
  const { locale, tr, tf } = useI18n();
  const [subTab, setSubTab] = useState<"connect" | "configs">("connect");
  const [pairStep, setPairStep] = useState<1 | 2>(() =>
    overview.clients.some((c) => c.authed) ? 2 : 1
  );
  const [portInput, setPortInput] = useState(String(overview.preferred_port || overview.port));
  const [editingGrid, setEditingGrid] = useState(false);
  const [editorMissing, setEditorMissing] = useState(false);
  const [confirmRegen, setConfirmRegen] = useState(false);
  const [confirmClear, setConfirmClear] = useState(false);
  const [confirmDisable, setConfirmDisable] = useState(false);

  // Authorized app / file picker state triggered by iframe `{ feishu: "pick-app", reqId, what }`
  const [pickReq, setPickReq] = useState<{ reqId: number; what: "app" | "file" } | null>(null);
  const [installedApps, setInstalledApps] = useState<LaunchableAppInfo[]>([]);
  const [appsLoading, setAppsLoading] = useState(false);
  const [pickerQuery, setPickerQuery] = useState("");
  const [dropHot, setDropHot] = useState(false);

  const iframeRef = useRef<HTMLIFrameElement | null>(null);
  const importFileRef = useRef<HTMLInputElement | null>(null);
  const editorCheckedRef = useRef(false);

  useEffect(() => {
    setPortInput(String(overview.preferred_port || overview.port));
  }, [overview.preferred_port, overview.port]);

  const authedClients = useMemo(
    () => overview.clients.filter((c) => c.authed),
    [overview.clients]
  );

  const prevAuthedCountRef = useRef(authedClients.length);
  useEffect(() => {
    if (prevAuthedCountRef.current === 0 && authedClients.length > 0) {
      setPairStep(2);
    }
    prevAuthedCountRef.current = authedClients.length;
  }, [authedClients.length]);

  const clientKindLabel = useCallback(
    (kind: string): string => {
      switch (kind) {
        case "weixin":
          return tr("微信小程序", "WeChat Mini-Program");
        case "ios":
          return "iPhone / iPad";
        case "android":
          return tr("安卓手机", "Android");
        case "connecting":
          return tr("正在握手…", "Connecting…");
        default:
          return tr("手机客户端", "Phone");
      }
    },
    [tr]
  );

  const formatSeenTime = useCallback(
    (ms: number): string => {
      if (!ms) return "";
      const d = new Date(ms);
      const now = new Date();
      const sameDay = d.toDateString() === now.toDateString();
      return d.toLocaleString(
        locale === "en" ? "en-US" : "zh-CN",
        sameDay
          ? { hour: "2-digit", minute: "2-digit" }
          : { month: "numeric", day: "numeric", hour: "2-digit", minute: "2-digit" }
      );
    },
    [locale]
  );

  const finishPick = useCallback(
    (app: { id: string; name: string; program: boolean } | null) => {
      const current = pickReq;
      setPickReq(null);
      setDropHot(false);
      if (!current) return;
      try {
        iframeRef.current?.contentWindow?.postMessage(
          { feishu: "picked-app", reqId: current.reqId, app },
          "*"
        );
      } catch {
        // ignore cross-frame teardown
      }
    },
    [pickReq]
  );

  const registerAndFinishPath = useCallback(
    async (name: string, path: string) => {
      try {
        const added = await addPhoneRemoteApp(name, path);
        onUpdated({
          ...overview,
          apps: [...overview.apps.filter((a) => a.id !== added.id), added],
        });
        finishPick({
          id: added.id,
          name: added.name,
          program: isProgramPath(added.path),
        });
      } catch (err) {
        onToast(localizeBackendMessage(String(err)), true);
      }
    },
    [finishPick, onToast, onUpdated, overview]
  );

  // Listen to postMessage from embedded H5 phone editor
  useEffect(() => {
    const onMessage = (e: MessageEvent) => {
      const frameWin = iframeRef.current?.contentWindow;
      if (!frameWin || e.source !== frameWin || !e.data) return;
      const d = e.data as { feishu?: string; on?: boolean; reqId?: number; what?: string };
      if (d.feishu === "editing") {
        setEditingGrid(Boolean(d.on));
      } else if (d.feishu === "pick-app" && typeof d.reqId === "number") {
        const what: "app" | "file" = d.what === "file" ? "file" : "app";
        setPickerQuery("");
        setPickReq({ reqId: d.reqId, what });
        if (what === "app" && installedApps.length === 0) {
          setAppsLoading(true);
          void listLaunchableApps()
            .then((list) => setInstalledApps(list))
            .catch(() => undefined)
            .finally(() => setAppsLoading(false));
        }
      }
    };
    window.addEventListener("message", onMessage);
    return () => window.removeEventListener("message", onMessage);
  }, [installedApps.length]);

  // Support dragging an app/file/folder onto the picker modal in Tauri
  useEffect(() => {
    if (!pickReq || !isTauriRuntime()) return;
    let disposed = false;
    const unlisteners: (() => void)[] = [];
    void import("@tauri-apps/api/event").then(async ({ listen }) => {
      if (disposed) return;
      unlisteners.push(await listen("tauri://drag-enter", () => setDropHot(true)));
      unlisteners.push(await listen("tauri://drag-over", () => setDropHot(true)));
      unlisteners.push(await listen("tauri://drag-leave", () => setDropHot(false)));
      unlisteners.push(
        await listen<{ paths?: string[] }>("tauri://drag-drop", (ev) => {
          setDropHot(false);
          const first = ev.payload?.paths?.find(Boolean);
          if (first) {
            void registerAndFinishPath("", first);
          }
        })
      );
    });
    return () => {
      disposed = true;
      for (const u of unlisteners) u();
    };
  }, [pickReq, registerAndFinishPath]);

  // Check once whether phone-editor/index.html is present
  useEffect(() => {
    if (subTab !== "configs" || editorCheckedRef.current) return;
    editorCheckedRef.current = true;
    fetch("phone-editor/index.html", { method: "HEAD" })
      .then((r) => {
        if (!r.ok) setEditorMissing(true);
      })
      .catch(() => setEditorMissing(true));
  }, [subTab]);

  const editorSrc = useMemo(() => {
    if (!overview.running) return "";
    const q = new URLSearchParams({
      embed: "desktop",
      port: String(overview.port),
      token: overview.token,
      lang: locale === "en" ? "en" : "zh",
      theme: "light",
    });
    return `phone-editor/index.html?${q.toString()}#/pages/configs/configs`;
  }, [overview.running, overview.port, overview.token, locale]);

  const copyText = async (raw: string, label: string) => {
    try {
      await navigator.clipboard.writeText(raw);
      onToast(tf("已复制{label}", "Copied {label}", { label }));
    } catch {
      onToast(tr("复制失败，请手动选中复制", "Copy failed — please select and copy manually"), true);
    }
  };

  const handleExportModes = async () => {
    try {
      const jsonText = await exportPhoneRemoteModesJson();
      const blob = new Blob([jsonText], { type: "application/json;charset=utf-8" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `10RemoteHub-phone-panels-${new Date().toISOString().slice(0, 10)}.json`;
      a.click();
      URL.revokeObjectURL(url);
      onToast(tr("已导出手机面板配置文件", "Exported phone panel profiles"));
    } catch (err) {
      onToast(localizeBackendMessage(String(err)), true);
    }
  };

  const handleImportModesFile = async (file: File) => {
    try {
      const raw = await file.text();
      const res = await importPhoneRemoteModesJson(raw);
      onToast(
        res.delivered > 0
          ? tf(
              "已导入 {n} 套自定义面板，并同步到当前连接的手机",
              "Imported {n} custom panel(s) and synced to connected phone(s)",
              { n: res.count }
            )
          : tf(
              "已导入 {n} 套自定义面板，手机下次连上时会自动加入",
              "Imported {n} custom panel(s); they will merge automatically when your phone connects",
              { n: res.count }
            )
      );
    } catch (err) {
      onToast(localizeBackendMessage(String(err)), true);
    }
  };

  const filteredUsedApps = useMemo(() => {
    if (!pickReq) return [];
    const wantProgram = pickReq.what === "app";
    const q = pickerQuery.trim().toLowerCase();
    return overview.apps.filter(
      (a) =>
        isProgramPath(a.path) === wantProgram &&
        (!q || a.name.toLowerCase().includes(q) || a.path.toLowerCase().includes(q))
    );
  }, [overview.apps, pickReq, pickerQuery]);

  const filteredInstalledApps = useMemo(() => {
    if (!pickReq || pickReq.what !== "app") return [];
    const usedPaths = new Set(overview.apps.map((a) => a.path));
    const q = pickerQuery.trim().toLowerCase();
    return installedApps.filter(
      (c) => !usedPaths.has(c.path) && (!q || c.name.toLowerCase().includes(q))
    );
  }, [installedApps, overview.apps, pickReq, pickerQuery]);

  return (
    <div className="rh-page-scroll rh-phone-view">
      {confirmRegen && (
        <ConfirmModal
          title={tr("更换新的配对码？", "Generate a New Pairing Code?")}
          description={tr(
            "更换后旧二维码立即失效，所有以前配对过的手机都需要重新扫码一次。",
            "Existing QR codes will stop working immediately, and previously paired phones must scan again."
          )}
          confirmLabel={tr("换新配对码", "Regenerate Code")}
          danger
          onCancel={() => setConfirmRegen(false)}
          onConfirm={async () => {
            setConfirmRegen(false);
            const next = await regeneratePhoneRemoteToken();
            onUpdated(next);
            onToast(tr("已生成新配对码，旧连接已断开", "Generated a new pairing code"));
          }}
        />
      )}

      {confirmClear && (
        <ConfirmModal
          title={tr("清除电脑上保存的手机面板？", "Clear Saved Phone Panels?")}
          description={tr(
            "清除后电脑不再保留自定义手机面板，下次连接将回到默认基础面板。建议先另存备份。",
            "Custom phone panels saved on this computer will be removed. Export a backup first if needed."
          )}
          confirmLabel={tr("确认清除", "Clear Panels")}
          danger
          onCancel={() => setConfirmClear(false)}
          onConfirm={async () => {
            setConfirmClear(false);
            const next = await clearPhoneRemoteModes();
            onUpdated(next);
            onToast(tr("已清除电脑上保存的手机面板配置", "Cleared saved phone panel profiles"));
          }}
        />
      )}

      {confirmDisable && (
        <ConfirmModal
          title={tr("移除微信扫码遥控？", "Remove Phone QR Remote?")}
          description={tr(
            "关闭后将断开已连手机并停止局域网监听端口；保存过的面板配置仍会保留在电脑上，随时可在「添加设备」中重新开启。",
            "This disconnects phones and closes the LAN port. Your saved panel configs remain on disk and can be re-enabled anytime from Add Device."
          )}
          confirmLabel={tr("关闭并移除", "Disable & Remove")}
          danger
          onCancel={() => setConfirmDisable(false)}
          onConfirm={() => {
            setConfirmDisable(false);
            onDisable();
          }}
        />
      )}

      <input
        ref={importFileRef}
        type="file"
        accept="application/json,.json"
        style={{ display: "none" }}
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) void handleImportModesFile(f);
          e.target.value = "";
        }}
      />

      {/* Top Bar: Sub-tabs + Live Connection Pill */}
      <div className="rh-phone-toolbar">
        <SegmentedControl
          value={subTab}
          ariaLabel={tr("微信扫码遥控页面切换", "Phone QR Remote Views")}
          options={[
            { value: "connect", label: tr("扫码连接", "QR Pairing") },
            { value: "configs", label: tr("面板配置", "Panel Profiles") },
          ]}
          onChange={(val) => {
            setSubTab(val);
            if (val !== "configs") setEditingGrid(false);
          }}
        />
        <div style={{ display: "inline-flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
          <StatusPill
            tone={!overview.running ? "bad" : authedClients.length > 0 ? "ok" : "accent"}
          >
            {!overview.running
              ? tr("服务未运行", "Service stopped")
              : authedClients.length > 0
                ? tf("已连接 {n} 台手机", "{n} phone(s) connected", { n: authedClients.length })
                : tr("等待手机扫码", "Waiting for phone")}
          </StatusPill>
          <button
            type="button"
            className="rh-btn is-sm is-quiet"
            onClick={() => setConfirmDisable(true)}
          >
            {tr("关闭此设备", "Disable")}
          </button>
        </div>
      </div>

      {/* Warning Banners */}
      {!overview.running && (
        <div className="rh-corrupt-banner" role="alert">
          <div style={{ flex: 1 }}>
            <strong>{tr("局域网遥控服务未能启动", "LAN phone service failed to start")}</strong>
            {overview.last_error && <div className="rh-card-caption">{overview.last_error}</div>}
          </div>
          <button
            type="button"
            className="rh-btn is-sm is-primary"
            onClick={async () => {
              try {
                const next = await restartPhoneRemoteServer();
                onUpdated(next);
                onToast(tr("手机扫码遥控服务已重新启动", "Phone QR service restarted"));
              } catch (err) {
                onToast(localizeBackendMessage(String(err)), true);
              }
            }}
          >
            {tr("重试启动", "Retry")}
          </button>
        </div>
      )}

      {!overview.permission_granted && (
        <div className="rh-phone-warn-banner" role="alert">
          <div style={{ flex: 1 }}>
            <strong>
              {tr(
                "尚未授予「辅助功能」权限，手机发来的点击与按键会被系统拦截",
                "Accessibility permission is required so macOS accepts phone clicks and keystrokes"
              )}
            </strong>
            <div className="rh-card-caption">
              {tr(
                "请在系统设置 → 隐私与安全性 → 辅助功能中勾选 10RemoteHub。",
                "Enable 10RemoteHub in System Settings → Privacy & Security → Accessibility."
              )}
            </div>
          </div>
          <button
            type="button"
            className="rh-btn is-sm is-primary"
            onClick={() => void openPermissionSettings("accessibility")}
          >
            {tr("去开启权限", "Open Settings")}
          </button>
        </div>
      )}

      {subTab === "connect" ? (
        <div className="rh-phone-connect-grid">
          {/* Left: 2-Step Guided QR Flow (Step 1: Open Mini-Program -> Step 2: Scan Pairing QR) */}
          <div className="rh-phone-stage-card">
            <div className="rh-phone-stepper" role="tablist" aria-label={tr("微信扫码连接步骤", "WeChat QR Pairing Steps")}>
              <button
                type="button"
                role="tab"
                aria-selected={pairStep === 1}
                className={`rh-phone-step-tab ${pairStep === 1 ? "is-active" : "is-done"}`}
                onClick={() => setPairStep(1)}
              >
                <span className="rh-phone-step-num">{pairStep === 2 ? "✓" : "1"}</span>
                <span className="rh-phone-step-label">
                  {tr("第 1 步：扫小程序码", "Step 1: Open Mini-Program")}
                </span>
              </button>
              <button
                type="button"
                role="tab"
                aria-selected={pairStep === 2}
                className={`rh-phone-step-tab ${pairStep === 2 ? "is-active" : ""}`}
                onClick={() => setPairStep(2)}
              >
                <span className="rh-phone-step-num">2</span>
                <span className="rh-phone-step-label">
                  {tr("第 2 步：扫连接配对码", "Step 2: Scan Pairing QR")}
                </span>
              </button>
            </div>

            {pairStep === 1 ? (
              <div className="rh-phone-stage is-mp-step">
                <div className="rh-phone-qr-frame is-mp">
                  <img
                    className="rh-phone-qr-img"
                    src="phone-mp-code.jpg"
                    alt={tr("飞鼠遥控器微信小程序码", "Squirrel Remote WeChat Mini-Program code")}
                  />
                  <i className="c-tl" />
                  <i className="c-tr" />
                  <i className="c-bl" />
                  <i className="c-br" />
                </div>

                <div className="rh-phone-creds-col">
                  <div className="rh-phone-step-tag is-mp">
                    {tr("用微信「扫一扫」打开小程序", "Use WeChat Scan to Open")}
                  </div>
                  <div className="rh-phone-stage-headline">
                    {tr("先用微信扫码打开「飞鼠遥控器」", 'Open "Squirrel Remote" in WeChat')}
                  </div>
                  <div className="rh-card-caption" style={{ marginBottom: 10 }}>
                    {tr(
                      "打开手机微信自带的「扫一扫」，对准左侧圆形小程序码直接进入小程序，免去手动搜索。",
                      'Use WeChat\'s built-in "Scan" on your phone to scan the circular code on the left and launch the Mini-Program directly.'
                    )}
                  </div>
                  <div className="rh-card-caption" style={{ marginBottom: 14 }}>
                    {tr(
                      "打开小程序后点下方按钮进入第 2 步；若之前用过、能在微信下拉「最近使用」里找到它，可直接跳过。",
                      'Once the Mini-Program is open, click below for Step 2 — or skip if you already opened it from WeChat\'s "Recently Used" list.'
                    )}
                  </div>

                  <div className="rh-phone-step-actions">
                    <button
                      type="button"
                      className="rh-btn is-primary"
                      onClick={() => setPairStep(2)}
                    >
                      {tr("我已扫码打开小程序 →", "I've Opened Mini-Program →")}
                    </button>
                    <button
                      type="button"
                      className="rh-btn"
                      onClick={() => setPairStep(2)}
                    >
                      {tr("之前扫过，直接跳过", "Used Before — Skip")}
                    </button>
                  </div>
                </div>
              </div>
            ) : (
              <div className={`rh-phone-stage ${authedClients.length > 0 ? "is-live" : ""}`}>
                <div className="rh-phone-qr-frame">
                  <div
                    className="rh-phone-qr-svg"
                    aria-label={tr("手机配对二维码", "Phone pairing QR code")}
                    dangerouslySetInnerHTML={{ __html: overview.qr_svg }}
                  />
                  <i className="c-tl" />
                  <i className="c-tr" />
                  <i className="c-bl" />
                  <i className="c-br" />
                </div>

                <div className="rh-phone-creds-col">
                  <div className={`rh-phone-step-tag ${authedClients.length > 0 ? "is-live" : ""}`}>
                    {authedClients.length > 0
                      ? tr("已配对连接", "Connected")
                      : tr("在小程序内点「扫码连接」", 'Tap "Scan to Connect" in Mini-Program')}
                  </div>
                  <div className="rh-phone-stage-headline">
                    {!overview.running
                      ? tr("局域网服务未运行", "LAN service stopped")
                      : authedClients.length === 1
                        ? tf("已连接：{kind}", "Connected: {kind}", {
                            kind: clientKindLabel(authedClients[0].client_kind),
                          })
                        : authedClients.length > 1
                          ? tf("已同时连接 {n} 台手机", "{n} phones connected", {
                              n: authedClients.length,
                            })
                          : tr("在小程序首页点「扫码连接」扫左码", 'Scan Left QR via "Scan to Connect"')}
                  </div>
                  <div className="rh-card-caption" style={{ marginBottom: 12 }}>
                    {tr(
                      "确保手机与这台电脑连在同一 Wi-Fi 下（注意：此码需用小程序内的「扫码连接」扫描，微信扫一扫无法直接识别）。",
                      'Keep phone and computer on the same Wi-Fi (use "Scan to Connect" inside the Mini-Program; WeChat\'s outer scanner cannot read pairing codes).'
                    )}
                  </div>

                  <div className="rh-phone-cred-grid">
                    <div className="rh-phone-cred-row">
                      <div className="rh-phone-cred-main">
                        <span className="rh-phone-cred-label">{tr("电脑地址", "Address")}</span>
                        <code className="rh-phone-cred-val">{`${overview.host_ip}:${overview.port}`}</code>
                      </div>
                      <button
                        type="button"
                        className="rh-btn is-sm is-quiet"
                        onClick={() =>
                          void copyText(
                            `${overview.host_ip}:${overview.port}`,
                            tr("电脑地址", "address")
                          )
                        }
                      >
                        {tr("复制", "Copy")}
                      </button>
                    </div>

                    <div className="rh-phone-cred-row">
                      <div className="rh-phone-cred-main">
                        <span className="rh-phone-cred-label">{tr("配对码", "Pairing Code")}</span>
                        <code className="rh-phone-cred-val is-grouped">
                          {groupPairingCode(overview.token).map((part, idx) => (
                            <span key={idx}>{part}</span>
                          ))}
                        </code>
                      </div>
                      <button
                        type="button"
                        className="rh-btn is-sm is-quiet"
                        onClick={() => void copyText(overview.token, tr("配对码", "pairing code"))}
                      >
                        {tr("复制", "Copy")}
                      </button>
                    </div>
                  </div>

                  <div className="rh-phone-step2-foot">
                    <span className="rh-card-caption">
                      {tr(
                        "也可在小程序里点「手动输入地址」填入上方两项。",
                        'Or tap "Enter Address Manually" in the Mini-Program.'
                      )}
                    </span>
                    <button
                      type="button"
                      className="rh-btn is-sm is-quiet"
                      onClick={() => setPairStep(1)}
                    >
                      {tr("← 返回小程序码", "← Mini-Program QR")}
                    </button>
                  </div>
                </div>
              </div>
            )}

            <ol className="rh-phone-steps">
              <li>
                <strong>{tr("微信扫小程序码", "Scan Mini-Program Code")}</strong>
                <span>
                  {tr(
                    "首次使用先用微信「扫一扫」扫第 1 步圆形码打开「飞鼠遥控器」",
                    'First time: use WeChat Scan on Step 1\'s circular code to open "Squirrel Remote"'
                  )}
                </span>
              </li>
              <li>
                <strong>{tr("小程序内扫配对码", "Scan Pairing QR Inside")}</strong>
                <span>
                  {tr(
                    "进入小程序后点击首页「扫码连接」，对准第 2 步方形码秒连",
                    'Inside the Mini-Program, tap "Scan to Connect" and point at Step 2\'s square QR'
                  )}
                </span>
              </li>
              <li>
                <strong>{tr("下次下拉直连", "1-Tap Reconnect")}</strong>
                <span>
                  {tr(
                    "配对后自动记住这台电脑，以后微信下拉「最近使用」点开即连",
                    'This computer is remembered — reopen from WeChat\'s "Recently Used" anytime'
                  )}
                </span>
              </li>
            </ol>
          </div>

          {/* Right: Connected Devices + Network & Voice */}
          <div className="rh-phone-side-col">
            <SettingCard
              title={tr("已连接的手机", "Connected Phones")}
              caption={tr(
                "最多支持 4 台手机同时连接；断开连接时会自动松开按住的按键。",
                "Up to 4 phones can connect simultaneously; held keys release automatically on disconnect."
              )}
              badge={
                overview.clients.length > 0 ? (
                  <button
                    type="button"
                    className="rh-btn is-sm"
                    onClick={async () => {
                      const next = await disconnectAllPhones();
                      onUpdated(next);
                      onToast(tr("已断开所有手机连接", "Disconnected all phones"));
                    }}
                  >
                    {tr("断开全部", "Disconnect All")}
                  </button>
                ) : undefined
              }
            >
              {overview.clients.length === 0 ? (
                <div className="rh-card-caption" style={{ padding: "8px 0" }}>
                  {tr("当前还没有手机连入。", "No phones currently connected.")}
                </div>
              ) : (
                <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
                  {overview.clients.map((c) => (
                    <div key={c.conn_id} className="rh-phone-client-row">
                      <div>
                        <div style={{ fontWeight: 600 }}>
                          {clientKindLabel(c.authed ? c.client_kind : "connecting")}
                        </div>
                        <div className="rh-card-caption">
                          {c.peer}
                          {c.authed
                            ? ` · ${tf("连入于 {t}", "since {t}", {
                                t: formatSeenTime(c.connected_at_ms),
                              })}`
                            : ""}
                        </div>
                      </div>
                      <StatusPill tone={c.authed ? "ok" : "neutral"}>
                        {c.authed ? tr("在线", "Live") : tr("握手中", "Handshaking")}
                      </StatusPill>
                    </div>
                  ))}
                </div>
              )}
            </SettingCard>

            <SettingCard
              title={
                overview.clients.some((c) => c.client_kind === "ios" || c.client_kind === "android")
                  ? tr("网络、安全与语音", "Network, Security & Voice")
                  : tr("网络与安全", "Network & Security")
              }
              caption={tr(
                "所有通信仅在本地局域网内完成，不经过任何外部服务器。",
                "All traffic stays strictly inside your local network."
              )}
            >
              <SettingRow
                title={tr("二维码里的网卡地址", "QR Network Interface")}
                description={tr(
                  "电脑同时连着网线和 Wi-Fi 时，请选择手机所在的那个网段",
                  "If connected to both Ethernet and Wi-Fi, pick the subnet your phone is on"
                )}
                control={
                  <select
                    className="rh-select is-sm"
                    aria-label={tr("选择网卡地址", "Select network IP")}
                    disabled={overview.all_ips.length < 2}
                    value={
                      overview.preferred_ip && overview.all_ips.includes(overview.preferred_ip)
                        ? overview.preferred_ip
                        : ""
                    }
                    onChange={async (e) => {
                      try {
                        const next = await updatePhoneRemoteSettings({
                          preferred_ip: e.target.value,
                        });
                        onUpdated(next);
                      } catch (err) {
                        onToast(localizeBackendMessage(String(err)), true);
                      }
                    }}
                  >
                    <option value="">
                      {tf("自动选择（{ip}）", "Automatic ({ip})", {
                        ip: overview.all_ips[0] || overview.host_ip,
                      })}
                    </option>
                    {overview.all_ips.map((ip) => (
                      <option key={ip} value={ip}>
                        {ip}
                      </option>
                    ))}
                  </select>
                }
              />

              <SettingRow
                title={tr("局域网端口", "LAN Port")}
                description={
                  overview.running && overview.port !== overview.preferred_port
                    ? tf(
                        "首选端口 {want} 被占用，当前实际使用 {cur}",
                        "Preferred port {want} busy; currently bound to {cur}",
                        { want: overview.preferred_port, cur: overview.port }
                      )
                    : tf("当前监听端口 {cur}", "Currently listening on port {cur}", {
                        cur: overview.port,
                      })
                }
                control={
                  <div style={{ display: "inline-flex", gap: 6, alignItems: "center" }}>
                    <input
                      type="number"
                      className="rh-input is-sm"
                      style={{ width: 88 }}
                      min={1024}
                      max={65535}
                      value={portInput}
                      onChange={(e) => setPortInput(e.target.value)}
                    />
                    <button
                      type="button"
                      className="rh-btn is-sm"
                      onClick={async () => {
                        const parsed = Number(portInput);
                        if (!Number.isInteger(parsed) || parsed < 1024 || parsed > 65535) {
                          onToast(
                            tr("端口号需在 1024～65535 之间", "Port must be between 1024 and 65535"),
                            true
                          );
                          return;
                        }
                        try {
                          const next = await updatePhoneRemoteSettings({ preferred_port: parsed });
                          onUpdated(next);
                          onToast(
                            tf("已切换到端口 {port}", "Listening on port {port}", {
                              port: next.port,
                            })
                          );
                        } catch (err) {
                          onToast(localizeBackendMessage(String(err)), true);
                        }
                      }}
                    >
                      {tr("应用", "Apply")}
                    </button>
                  </div>
                }
              />

              {overview.clients.some(
                (c) => c.client_kind === "ios" || c.client_kind === "android"
              ) && (
                <SettingRow
                  title={tr("手机 App 按住说话", "Mobile App Push-to-Talk")}
                  description={
                    overview.virtual_mic_installed
                      ? tr(
                          "已接入 10RemoteHub 虚拟麦克风与聊天框自动聚焦",
                          "Connected to 10RemoteHub Virtual Mic & chat auto-focus"
                        )
                      : tr(
                          "尚未安装虚拟麦克风；可在「通用设置」一键安装虚拟声卡",
                          "Virtual microphone not installed yet; install it in Settings to use push-to-talk"
                        )
                  }
                  control={
                    <ToggleSwitch
                      checked={overview.voice_enabled}
                      ariaLabel={tr("允许手机 App 按住说话", "Allow mobile app push-to-talk")}
                      onChange={async (checked) => {
                        try {
                          const next = await updatePhoneRemoteSettings({ voice_enabled: checked });
                          onUpdated(next);
                          onToast(
                            checked
                              ? tr("已开启手机 App 按住说话", "Enabled mobile app push-to-talk")
                              : tr("已关闭手机 App 按住说话", "Disabled mobile app push-to-talk")
                          );
                        } catch (err) {
                          onToast(localizeBackendMessage(String(err)), true);
                        }
                      }}
                    />
                  }
                />
              )}

              <SettingRow
                title={tr("换一个配对码", "Reset Pairing Code")}
                description={tr(
                  "担心二维码被他人扫过时使用；换码后已连手机会立即断开",
                  "Invalidate the current QR code and disconnect all paired phones"
                )}
                bordered={false}
                control={
                  <button
                    type="button"
                    className="rh-btn is-sm"
                    onClick={() => setConfirmRegen(true)}
                  >
                    {tr("换新配对码", "New Code")}
                  </button>
                }
              />
            </SettingCard>
          </div>
        </div>
      ) : (
        /* Sub-tab 2: Embedded Phone Panel Config Editor */
        <div className={`rh-phone-editor-layout ${editingGrid ? "is-editing" : ""}`}>
          <div className="rh-phone-device-frame">
            {editorMissing ? (
              <div className="rh-empty-box" style={{ margin: 24 }}>
                {tr(
                  "当前构建未内置面板编辑器资源，请直接在已连上的手机端「管理配置」中编辑。",
                  'Bundled panel editor assets were not found; edit layouts from "Manage Profiles" on your connected phone.'
                )}
              </div>
            ) : !overview.running ? (
              <div className="rh-empty-box" style={{ margin: 24 }}>
                {tr(
                  "请先启动局域网服务后再编辑手机面板配置。",
                  "Start the LAN service first to edit phone panel profiles."
                )}
              </div>
            ) : (
              <iframe
                ref={iframeRef}
                src={editorSrc}
                title={tr("手机遥控面板编辑器", "Phone Remote Panel Editor")}
              />
            )}
          </div>

          {!editingGrid && (
            <div className="rh-phone-editor-side">
              <SettingCard
                title={tr("配置存在电脑上，以电脑为准", "Profiles Live on This Computer")}
                caption={tr(
                  "手机连上哪台电脑就自动同步显示这台电脑的面板；在左侧直接点进任意一套面板改完保存，连着的手机会立刻跟着变。",
                  "Connecting a phone loads this computer's panels automatically. Edit and save any panel on the left and connected phones update live."
                )}
              >
                <ul className="rh-phone-tips">
                  <li>
                    {tr(
                      "点进一套配置后点「编辑」，左侧是 12×16 手机网格画布，右侧是与 10RemoteHub 完全同源的 12 组动作面板",
                      "Open a profile and click Edit: left is the 12×16 phone grid, right is the 12-group 10RemoteHub action picker"
                    )}
                  </li>
                  <li>
                    {tr(
                      "鼠标按住按钮可拖动换位；选中按钮后拖右下角蓝色把手可调整大小",
                      "Drag buttons with the mouse to rearrange; drag the blue corner handle to resize"
                    )}
                  </li>
                  <li>
                    {tr(
                      "给按钮绑定「打开 / 收起 App」或「打开文件」时，只能在电脑端选定，路径只保存在本机白名单中",
                      '"Open / Hide App" and "Open File" targets are picked here on the computer and enforced by a local whitelist'
                    )}
                  </li>
                </ul>
              </SettingCard>

              <SettingCard
                title={tr("面板配置备份", "Panel Profile Backups")}
                caption={
                  overview.pending_import > 0
                    ? tf(
                        "已有 {n} 套导入面板待发送，手机连上后自动合并",
                        "{n} imported panel(s) queued for the next phone connection",
                        { n: overview.pending_import }
                      )
                    : overview.phone_modes && overview.phone_modes.updated_at_ms > 0
                      ? tf(
                          "已保存 {n} 套自定义面板（最近更新：{t}）",
                          "{n} custom panel(s) saved (updated {t})",
                          {
                            n: overview.phone_modes.custom_count,
                            t: formatSeenTime(overview.phone_modes.updated_at_ms),
                          }
                        )
                      : tr(
                          "尚未保存自定义面板（默认提供标准触控、体感飞鼠、PPT 演示、编程四套面板）",
                          "Using the 4 built-in starter panels (Touchpad, Air Mouse, Presentation, Coding)"
                        )
                }
              >
                <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
                  <button
                    type="button"
                    className="rh-btn is-sm"
                    onClick={() => importFileRef.current?.click()}
                  >
                    {tr("导入面板文件…", "Import Panels…")}
                  </button>
                  <button
                    type="button"
                    className="rh-btn is-sm"
                    disabled={!overview.phone_modes}
                    onClick={() => void handleExportModes()}
                  >
                    {tr("另存为文件…", "Export…")}
                  </button>
                  <button
                    type="button"
                    className="rh-btn is-sm is-danger"
                    disabled={!overview.phone_modes && overview.pending_import === 0}
                    onClick={() => setConfirmClear(true)}
                  >
                    {tr("清除", "Clear")}
                  </button>
                </div>
              </SettingCard>
            </div>
          )}
        </div>
      )}

      {/* Modal: Authorized App / File Picker triggered from embedded H5 editor */}
      {pickReq && (
        <div
          className="rh-modal-backdrop"
          role="dialog"
          aria-modal="true"
          aria-label={
            pickReq.what === "app"
              ? tr("选择一个程序", "Choose an Application")
              : tr("选择文件或文件夹", "Choose a File or Folder")
          }
        >
          <div className="rh-modal-card" style={{ maxWidth: 580 }}>
            <div className="rh-modal-head">
              <h3 className="rh-modal-title">
                {pickReq.what === "app"
                  ? tr("选择允许手机打开的程序", "Choose an Allowed Application")
                  : tr("选择允许手机打开的文件或文件夹", "Choose an Allowed File or Folder")}
              </h3>
              <button type="button" className="rh-btn is-sm" onClick={() => finishPick(null)}>
                {tr("取消", "Cancel")}
              </button>
            </div>

            <div className="rh-card-body" style={{ gap: 12 }}>
              <div className={`rh-phone-dropzone ${dropHot ? "is-hot" : ""}`}>
                <div style={{ flex: 1 }}>
                  <div style={{ fontWeight: 600 }}>
                    {tr(
                      "把程序、快捷方式、文件或文件夹拖到这里，或从电脑中选择",
                      "Drag an app, shortcut, file, or folder here, or browse this computer"
                    )}
                  </div>
                  <div className="rh-card-caption">
                    {tr(
                      "只有在这里选过的项目才允许被手机触发打开，真实路径不会下发给手机。",
                      "Only items selected here can be opened from a phone; local paths are never sent over LAN."
                    )}
                  </div>
                </div>
                <div style={{ display: "inline-flex", gap: 8, flexWrap: "wrap", flexShrink: 0 }}>
                  <button
                    type="button"
                    className="rh-btn is-sm is-primary"
                    onClick={async () => {
                      try {
                        const picked = await pickPathDialog(
                          pickReq.what === "file" ? "file" : "app"
                        );
                        if (picked) {
                          await registerAndFinishPath("", picked);
                        }
                      } catch (err) {
                        onToast(localizeBackendMessage(String(err)), true);
                      }
                    }}
                  >
                    {pickReq.what === "file"
                      ? tr("选文件…", "Pick File…")
                      : tr("从电脑里选…", "Browse…")}
                  </button>
                  {pickReq.what === "file" && (
                    <button
                      type="button"
                      className="rh-btn is-sm"
                      onClick={async () => {
                        try {
                          const picked = await pickPathDialog("folder");
                          if (picked) {
                            await registerAndFinishPath("", picked);
                          }
                        } catch (err) {
                          onToast(localizeBackendMessage(String(err)), true);
                        }
                      }}
                    >
                      {tr("选文件夹…", "Pick Folder…")}
                    </button>
                  )}
                </div>
              </div>

              {(pickReq.what === "app" || filteredUsedApps.length > 0) && (
                <input
                  type="search"
                  className="rh-input"
                  placeholder={tr("搜索程序或已授权项目…", "Search installed apps or allowed items…")}
                  value={pickerQuery}
                  onChange={(e) => setPickerQuery(e.target.value)}
                />
              )}

              <div className="rh-phone-pick-list">
                {filteredUsedApps.length > 0 && (
                  <>
                    <div className="rh-phone-pick-sec">
                      {tr("已授权可打开项", "Previously Allowed Items")}
                    </div>
                    {filteredUsedApps.map((item) => (
                      <div key={item.id} className="rh-phone-pick-row">
                        <button
                          type="button"
                          className="rh-phone-pick-main"
                          onClick={() =>
                            finishPick({
                              id: item.id,
                              name: item.name,
                              program: isProgramPath(item.path),
                            })
                          }
                        >
                          <span style={{ fontWeight: 600 }}>{item.name}</span>
                          <span className="rh-card-caption">{item.path}</span>
                        </button>
                        <button
                          type="button"
                          className="rh-link-btn is-danger"
                          onClick={async () => {
                            await removePhoneRemoteApp(item.id);
                            onUpdated({
                              ...overview,
                              apps: overview.apps.filter((a) => a.id !== item.id),
                            });
                          }}
                        >
                          {tr("移除", "Remove")}
                        </button>
                      </div>
                    ))}
                  </>
                )}

                {pickReq.what === "app" && (
                  <>
                    <div className="rh-phone-pick-sec">
                      {tr("本机已安装的程序", "Installed Applications")}
                    </div>
                    {appsLoading ? (
                      <div className="rh-card-caption" style={{ padding: 12 }}>
                        {tr("正在扫描本机已安装的程序…", "Scanning installed applications…")}
                      </div>
                    ) : filteredInstalledApps.length === 0 ? (
                      <div className="rh-card-caption" style={{ padding: 12 }}>
                        {tr(
                          "没有匹配的程序，可点击上方「从电脑里选…」直接指定。",
                          'No matching apps found — use "Browse…" above to pick directly.'
                        )}
                      </div>
                    ) : (
                      filteredInstalledApps.map((cand) => (
                        <div key={cand.path} className="rh-phone-pick-row">
                          <button
                            type="button"
                            className="rh-phone-pick-main"
                            onClick={() => void registerAndFinishPath(cand.name, cand.path)}
                          >
                            <span style={{ fontWeight: 600 }}>{cand.name}</span>
                            <span className="rh-card-caption">{cand.path}</span>
                          </button>
                        </div>
                      ))
                    )}
                  </>
                )}
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
