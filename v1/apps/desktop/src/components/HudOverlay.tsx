import { useEffect, useMemo, useState } from "react";
import { hudClickGridCell } from "../api";
import { tr, useI18n } from "../i18n";
import { localizeBackendMessage } from "../i18n/backend";
import type { HudSnapshot, ProfileData, RemoteLibraryData } from "../types";
import { RemoteCanvas, resolveProfilePhotoSrc } from "./RemoteCanvas";

type NineKeyHud = Extract<HudSnapshot, { kind: "nine_key" }>;
type CheatSheetHud = Extract<HudSnapshot, { kind: "cheat_sheet" }>;
type MouseMoveHud = Extract<HudSnapshot, { kind: "mouse_move" }>;

const KEYPAD: { digit: string; readonly letters: string }[] = [
  { digit: "1", get letters() { return tr("选词", "Pick"); } },
  { digit: "2", letters: "ABC" },
  { digit: "3", letters: "DEF" },
  { digit: "4", letters: "GHI" },
  { digit: "5", letters: "JKL" },
  { digit: "6", letters: "MNO" },
  { digit: "7", letters: "PQRS" },
  { digit: "8", letters: "TUV" },
  { digit: "9", letters: "WXYZ" },
  { digit: "*", get letters() { return tr("标点", "Sym"); } },
  { digit: "0", get letters() { return tr("空格", "Space"); } },
  { digit: "#", get letters() { return tr("切换", "Mode"); } },
];
const CANDIDATES_PER_PAGE = 4;
const HIGHLIGHT_MS = 160;
function nineKeyPromptForMode(modeLabel: string): string {
  if (modeLabel === "拼音") return tr("按数字键输入拼音", "Press digits for Pinyin");
  if (modeLabel === "ABC") return tr("重复按同键切换字母", "Press repeatedly to cycle letters");
  if (modeLabel === "123") return tr("输入数字", "Enter digits");
  return tr("按数字键输入", "Press digits to type");
}
function displayNineKeyMode(modeLabel: string): string {
  if (modeLabel === "拼音") return tr("拼音", "Pinyin");
  if (modeLabel === "标点") return tr("标点", "Symbols");
  return modeLabel;
}
function localizeVoiceHudLabel(label: string): string {
  if (label === "正在录音…") return tr("正在录音…", "Listening…");
  if (label === "遥控器收音中…") return tr("遥控器收音中…", "Remote mic active…");
  if (label === "正在识别…") return tr("正在识别…", "Processing…");
  if (label === "电脑麦克风") return tr("电脑麦克风", "Computer Mic");
  if (label === "遥控器麦克风") return tr("遥控器麦克风", "Remote Mic");
  return localizeBackendMessage(label);
}
const NO_OP = () => undefined;

function NineKeyCard({ hud, compact }: { hud: NineKeyHud; compact: boolean }) {
  const { tr: t } = useI18n();
  // Light the pressed key briefly (v0.3.1 `nine_key_pulse`, 160 ms); every snapshot is a new object.
  const [lit, setLit] = useState("");
  useEffect(() => {
    if (!hud.highlight) {
      setLit("");
      return;
    }
    setLit(hud.highlight);
    const t = window.setTimeout(() => setLit(""), HIGHLIGHT_MS);
    return () => window.clearTimeout(t);
  }, [hud]);

  const names = hud.key_names ?? {};
  const short = (s: string | undefined, n: number) => (s ?? "").slice(0, n);
  const selected = hud.selected;
  const start = Math.floor(selected / CANDIDATES_PER_PAGE) * CANDIDATES_PER_PAGE;
  const shown = hud.candidates.slice(start, start + CANDIDATES_PER_PAGE);

  let preview = hud.draft || nineKeyPromptForMode(hud.mode_label);
  if (hud.symbol_mode) preview = t("选择标点和符号", "Choose punctuation or symbol");
  else if (hud.draft && hud.pinyin) preview = `${hud.draft}  ·  ${hud.pinyin}`;
  const placeholder = !hud.draft && !hud.symbol_mode;

  const controls: string[] = [];
  if (hud.candidates.length > 0 && names.left && names.right) {
    controls.push(`${short(names.left, 5)}/${short(names.right, 5)} ${t("选择", "Select")}`);
  }
  controls.push(`${short(names.confirm || t("确定", "OK"), 6)} ${t("上屏", "Confirm")}`);
  if (!hud.symbol_mode && names.mode) controls.push(`${short(names.mode, 5)} ${t("切换", "Mode")}`);
  if (hud.candidates.length > CANDIDATES_PER_PAGE) {
    controls.push(`${selected + 1}/${hud.candidates.length}`);
  } else if (hud.candidates.length === 0 && !names.exit) {
    controls.push(`${short(names.back || t("返回", "Back"), 7)} ${t("退格/退出", "Del/Exit")}`);
  }
  if (names.exit) {
    controls.push(`${names.exit_mode === "hold" ? t("长按", "Hold ") : ""}${short(names.exit, 7)} ${t("退出", "Exit")}`);
  }
  const hint = (hud.notice ? localizeBackendMessage(hud.notice) : "") || controls.join("   ");

  return (
    <div className={`hud-card hud-input-card hud-nk ${compact ? "is-compact" : ""}`}>
      {!compact && (
        <div className="hud-nk-keypad" aria-hidden="true">
          {KEYPAD.map((k) => (
            <div key={k.digit} className={`hud-nk-key ${lit === k.digit ? "is-lit" : ""}`}>
              <span className="hud-nk-digit">{k.digit}</span>
              <span className="hud-nk-letters">{k.letters}</span>
            </div>
          ))}
        </div>
      )}
      <div className="hud-nk-main">
        <div className="hud-head">
          <span className="hud-accent" />
          <strong className="hud-title">{t("九键输入", "9-Key Input")}</strong>
          <span className="hud-mode-pill">{displayNineKeyMode(hud.mode_label)}</span>
        </div>
        <div className="hud-nk-field">
          <span className={`hud-nk-composition ${placeholder ? "is-placeholder" : ""}`}>{preview}</span>
        </div>
        <div className="hud-nk-cands">
          {Array.from({ length: CANDIDATES_PER_PAGE }, (_, i) => {
            const text = shown[i] ?? "";
            return (
              <span
                key={i}
                className={`hud-nk-cand ${text && start + i === selected ? "is-selected" : ""} ${
                  text ? "" : "is-empty"
                }`}
              >
                {text}
              </span>
            );
          })}
        </div>
        <div className="hud-nk-hint">{hint}</div>
      </div>
    </div>
  );
}

function findCheatProfile(hud: CheatSheetHud, library: RemoteLibraryData | null): ProfileData | null {
  if (!library || !hud.remote_id || !hud.profile_id) return null;
  const remote = library.remotes.find((r) => r.id === hud.remote_id);
  return remote?.profiles.find((p) => p.id === hud.profile_id) ?? null;
}

function CheatSheetCard({
  hud,
  library,
  commonMap,
  platform,
}: {
  hud: CheatSheetHud;
  library: RemoteLibraryData | null;
  commonMap: ReadonlyMap<string, string>;
  platform: string;
}) {
  const { tr: t, tf } = useI18n();
  const profile = useMemo(() => findCheatProfile(hud, library), [hud, library]);
  const layer = useMemo(
    () => (profile && hud.layer_id ? profile.app_layers.find((l) => l.id === hud.layer_id) ?? null : null),
    [profile, hud.layer_id]
  );
  const hasPhoto = profile ? resolveProfilePhotoSrc(profile) !== null : false;
  const noPressed = useMemo(() => new Set<string>(), []);

  return (
    <div className={`hud-card hud-cheat ${hasPhoto ? "has-photo" : ""}`}>
      <div className="hud-cheat-head">
        <span className="hud-accent" />
        <strong className="hud-title">{t("遥控器键位速查", "Remote Key Cheat Sheet")}</strong>
        <span className={`hud-mode-pill ${layer ? "is-layer" : "is-neutral"}`}>
          {layer ? tf("★ {name} 专属层", "★ {name} Layer", { name: layer.name }) : t("全局默认层", "Global Default")}
        </span>
        <span className="hud-cheat-remote">
          {hud.remote_name} · {hud.profile_name}
        </span>
      </div>
      {profile && hasPhoto ? (
        <div className="hud-cheat-stage">
          <RemoteCanvas
            profile={profile}
            layer={layer}
            selectedId=""
            pressedIds={noPressed}
            editMode={false}
            commonMap={commonMap}
            platform={platform}
            onSelect={NO_OP}
            onActivate={NO_OP}
            onRegionDragged={NO_OP}
          />
        </div>
      ) : (
        <div className="hud-cheat-list">
          {hud.entries.map((e, i) => {
            const parts = [
              e.tap && (e.double || e.hold ? `${t("单击", "Tap")} ${e.tap}` : e.tap),
              e.double && `${t("双击", "2×")} ${e.double}`,
              e.hold && `${t("长按", "Hold")} ${e.hold}`,
            ].filter(Boolean);
            return (
              <div key={i} className={`hud-cheat-row ${parts.length ? "" : "is-empty"}`}>
                <span className="hud-cheat-key">{e.name}</span>
                <span className="hud-cheat-action">{parts.join(" · ") || t("未设置", "Unbound")}</span>
              </div>
            );
          })}
        </div>
      )}
      <div className="hud-cheat-foot">
        {t(
          "松开按键收起 · 不操作 6 秒后自动关闭（★ 为当前应用专属设置）",
          "Release to hide · Auto-closes after 6 s idle (★ = per-app override)"
        )}
      </div>
    </div>
  );
}

function MouseMoveCard({ hud }: { hud: MouseMoveHud }) {
  const { tr: t, tf } = useI18n();
  const dir = hud.active_dir ?? "";
  const up = dir.includes("up");
  const down = dir.includes("down");
  const left = dir.includes("left");
  const right = dir.includes("right");
  const dragging = Boolean(hud.left_held);
  const okName = (hud.ok_label || t("确定", "OK")).slice(0, 6);
  const openerName = (hud.opener_label || t("触发键", "Opener")).slice(0, 8);
  const backName = (hud.back_label || "").slice(0, 6);
  const exitText = backName
    ? tf("再按「{opener}」或「{back}」退出", "Press \"{opener}\" or \"{back}\" to exit", { opener: openerName, back: backName })
    : tf("再按「{opener}」退出", "Press \"{opener}\" to exit", { opener: openerName });

  return (
    <div className={`hud-card hud-mousemove-card ${dragging ? "is-dragging" : ""}`} role="status" aria-live="polite">
      <div className="hud-mousemove-dpad" aria-hidden="true">
        <span />
        <span className={`hud-mm-key ${up ? "is-lit" : ""}`}>↑</span>
        <span />
        <span className={`hud-mm-key ${left ? "is-lit" : ""}`}>←</span>
        <span className={`hud-mm-key is-ok ${dragging ? "is-drag" : ""}`}>●</span>
        <span className={`hud-mm-key ${right ? "is-lit" : ""}`}>→</span>
        <span />
        <span className={`hud-mm-key ${down ? "is-lit" : ""}`}>↓</span>
        <span />
      </div>
      <div className="hud-mousemove-main">
        <div className="hud-mousemove-head">
          <span className={`hud-mousemove-dot ${dragging ? "is-drag" : ""}`} />
          <strong className="hud-title">{t("鼠标移动模式", "Mouse Move Mode")}</strong>
          <span className={`hud-mode-pill ${dragging ? "is-drag" : ""}`}>
            {dragging ? t("拖拽中", "Dragging") : dir ? t("移动中", "Moving") : t("已开启", "Active")}
          </span>
        </div>
        <div className="hud-mousemove-hint">
          {tf(
            "方向键移动（长按加速） · {ok}左击 / 长按拖拽 / 连按双击",
            "D-pad moves (hold to accelerate) · {ok}: Click / Hold Drag / Double-Click",
            { ok: okName }
          )}
        </div>
        <div className="hud-mousemove-exit">{exitText}</div>
      </div>
    </div>
  );
}

export function HudOverlay({
  hud,
  compact = false,
  library = null,
  commonMap = new Map<string, string>(),
  platform = "darwin",
}: {
  hud: HudSnapshot;
  compact?: boolean;
  library?: RemoteLibraryData | null;
  commonMap?: ReadonlyMap<string, string>;
  platform?: string;
}) {
  const { tr: t } = useI18n();
  if (hud.kind === "hidden") return null;

  return (
    <div className="hud-overlay">
      {hud.kind === "grid" && (
        <div className="hud-card">
          <h3>{hud.title || t("九宫格面板", "9-Grid Panel")}</h3>
          <div className="hud-grid">
            {hud.cells.map((cell, idx) => (
              <button
                key={cell.index}
                type="button"
                disabled={cell.empty}
                className={`hud-grid-cell ${idx === hud.selected ? "active" : ""} ${
                  cell.empty ? "empty" : ""
                }`}
                onClick={() => void hudClickGridCell(idx)}
              >
                <span className="hud-cell-num">{cell.index}</span>
                <strong>{localizeBackendMessage(cell.title)}</strong>
              </button>
            ))}
          </div>
        </div>
      )}

      {hud.kind === "nine_key" && <NineKeyCard hud={hud} compact={compact} />}

      {hud.kind === "cheat_sheet" && (
        <CheatSheetCard hud={hud} library={library} commonMap={commonMap} platform={platform} />
      )}

      {hud.kind === "app_switcher" && (
        <div className="hud-card">
          <strong>{t("方向键切换应用 · 确定键选择 · 返回键取消", "Arrows switch apps · OK confirms · Back cancels")}</strong>
        </div>
      )}

      {hud.kind === "voice_status" && (
        <div className="hud-card hud-voice-card" role="status" aria-live="polite">
          <div className="hud-voice-row">
            <span className={`hud-voice-dot ${hud.remote_mic ? "is-remote" : "is-pc"}`} />
            <strong>{localizeVoiceHudLabel(hud.label)}</strong>
          </div>
          {hud.remote_mic && (
            <div className="hud-voice-meter" aria-hidden="true">
              <div
                className="hud-voice-meter-fill"
                style={{ width: `${Math.max(8, Math.min(100, hud.level))}%` }}
              />
            </div>
          )}
        </div>
      )}

      {hud.kind === "mouse_move" && <MouseMoveCard hud={hud} />}

      {hud.kind === "toast" && (
        <div className={`hud-card hud-toast-card ${hud.is_error ? "is-error" : ""}`}>
          <strong>{localizeBackendMessage(hud.message)}</strong>
        </div>
      )}
    </div>
  );
}
