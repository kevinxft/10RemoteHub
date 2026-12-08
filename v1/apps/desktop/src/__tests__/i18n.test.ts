import { afterEach, describe, expect, it } from "vitest";
import {
  ACTION_KIND_LABELS,
  COMPATIBILITY_COPY,
  DONGLE_MODE_COPY,
  NAV_TABS,
  ONBOARDING_COPY,
  PAGE_HEADERS,
  SETTINGS_COPY,
  STATUS_COPY,
  VOICE_ALIGNMENT_COPY,
  VOICE_SOURCE_OPTIONS,
} from "../copy";
import {
  ACCESS_LEVELS,
  BOUNDARIES,
  KEY_GUIDANCE,
  MIC_LEVELS,
  REMOTE_KINDS,
  REMOTE_KIND_GUIDE,
  STEP_HELP,
  aiRequest,
  getReceiverPairingHint,
  getReceiverVsDongle,
  getRemoteMicNote,
  getSystemBtWakeHint,
  getUnsupportedRemotesText,
} from "../enrollment";
import {
  displayTransport,
  getLocale,
  initLocaleFromSettings,
  parseLanguagePref,
  resolveLocale,
  setLanguagePref,
  tf,
  tr,
} from "../i18n";
import {
  COMMON_ACTION_EN,
  localizeBackendMessage,
  localizeCommonActionName,
  localizeDeviceName,
  localizeHealthHint,
} from "../i18n/backend";
import { ROLE_GROUPS, ROLE_NAMES, ZONE_ORDER, friendlyNameFromTrigger, zoneDisplayName } from "../keyRoles";
import { MOUSE_MOVE_SLOT_LABELS, MOUSE_MOVE_SLOT_NAMES, mouseMoveStatus } from "../mouseMove";
import { SLOT_KEY_NAMES, nineKeyStatus } from "../nineKey";
import {
  KIND_TITLES,
  MOUSE_TITLES,
  actionText,
  buildPalette,
  calloutMeta,
  chipHint,
  importWarningText,
  platformUnsupported,
} from "../presentation";
import type { ActionData, ButtonData, CommonActionEntry } from "../types";

const HAS_ZH = /[\u4e00-\u9fff]/;

function assertNoChinese(value: unknown, path = "root"): void {
  if (typeof value === "string") {
    expect(value, `Chinese character leaked at ${path}: ${value}`).not.toMatch(HAS_ZH);
    return;
  }
  if (Array.isArray(value)) {
    value.forEach((item, idx) => assertNoChinese(item, `${path}[${idx}]`));
    return;
  }
  if (value && typeof value === "object") {
    for (const [k, v] of Object.entries(value)) {
      // Preserve internal wire enum keys (like Zone names inside ROLE_GROUPS.zone)
      if (k === "zone") continue;
      assertNoChinese(v, `${path}.${k}`);
    }
  }
}

const SAMPLE_COMMON_ACTIONS: CommonActionEntry[] = Object.keys(COMMON_ACTION_EN).map((target) => ({
  target,
  name: target,
}));

const SAMPLE_BUTTONS: ButtonData[] = [
  {
    id: "b-up",
    name: "Up",
    trigger: "hid:7:82",
    role: "up",
    rect: [0.4, 0.2, 0.1, 0.1],
    action: { kind: "common", target: "copy" },
    double_action: { kind: "shortcut", keys: ["cmd", "v"] },
    long_action: { kind: "repeat_single" },
  },
  {
    id: "b-voice",
    name: "Voice",
    trigger: "hid:7:62",
    role: "voice",
    rect: [0.4, 0.5, 0.1, 0.1],
    action: { kind: "voice" },
    double_action: { kind: "none" },
    long_action: { kind: "none" },
  },
];

describe("i18n locale resolution and runtime switching", () => {
  afterEach(() => {
    setLanguagePref("zh-CN");
  });

  it("resolves auto, zh-CN, and en preferences cleanly", () => {
    expect(parseLanguagePref("auto")).toBe("auto");
    expect(parseLanguagePref("zh")).toBe("zh-CN");
    expect(parseLanguagePref("zh-Hans-CN")).toBe("zh-CN");
    expect(parseLanguagePref("en")).toBe("en");
    expect(parseLanguagePref("en-GB")).toBe("en");
    expect(parseLanguagePref(undefined)).toBe("auto");
    expect(parseLanguagePref("fr-FR")).toBe("auto");

    expect(resolveLocale("auto", "en-US")).toBe("en");
    expect(resolveLocale("auto", "ja-JP")).toBe("en");
    expect(resolveLocale("auto", "de-DE")).toBe("en");
    expect(resolveLocale("auto", "zh-CN")).toBe("zh-CN");
    expect(resolveLocale("auto", "zh-Hant-TW")).toBe("zh-CN");
    expect(resolveLocale("zh-CN", "en-US")).toBe("zh-CN");
    expect(resolveLocale("en", "zh-CN")).toBe("en");
  });

  it("initializes from library settings and supports live switching", () => {
    expect(initLocaleFromSettings({ language: "en" })).toBe("en");
    expect(getLocale()).toBe("en");
    expect(tr("中文", "English")).toBe("English");
    expect(tf("共 {n} 个", "{n} items", { n: 5 })).toBe("5 items");
    expect(displayTransport("蓝牙")).toBe("Bluetooth");
    expect(displayTransport("USB")).toBe("USB");
    expect(NAV_TABS[0].label).toBe("My Remotes");

    expect(initLocaleFromSettings({ language: "zh-CN" })).toBe("zh-CN");
    expect(getLocale()).toBe("zh-CN");
    expect(displayTransport("蓝牙")).toBe("蓝牙");
    expect(NAV_TABS[0].label).toBe("我的遥控器");
  });

  it("renders zero Chinese characters in copy/keyRoles/enrollment/mouseMove/nineKey in English mode", () => {
    setLanguagePref("en");

    assertNoChinese(NAV_TABS, "NAV_TABS");
    assertNoChinese(PAGE_HEADERS, "PAGE_HEADERS");
    assertNoChinese(STATUS_COPY, "STATUS_COPY");
    assertNoChinese(VOICE_SOURCE_OPTIONS, "VOICE_SOURCE_OPTIONS");
    assertNoChinese(VOICE_ALIGNMENT_COPY, "VOICE_ALIGNMENT_COPY");
    assertNoChinese(ONBOARDING_COPY, "ONBOARDING_COPY");
    assertNoChinese(ACTION_KIND_LABELS, "ACTION_KIND_LABELS");
    assertNoChinese(COMPATIBILITY_COPY, "COMPATIBILITY_COPY");
    assertNoChinese(SETTINGS_COPY, "SETTINGS_COPY");
    assertNoChinese(DONGLE_MODE_COPY, "DONGLE_MODE_COPY");

    assertNoChinese(ROLE_NAMES, "ROLE_NAMES");
    assertNoChinese(ROLE_GROUPS, "ROLE_GROUPS");
    for (const z of ZONE_ORDER) {
      assertNoChinese(zoneDisplayName(z), `zoneDisplayName(${z})`);
    }
    assertNoChinese(friendlyNameFromTrigger("hid:7:82"), "friendlyNameFromTrigger(up)");
    assertNoChinese(friendlyNameFromTrigger("hid:12:233"), "friendlyNameFromTrigger(vol+)");

    assertNoChinese(SLOT_KEY_NAMES, "SLOT_KEY_NAMES");
    assertNoChinese(nineKeyStatus(SAMPLE_BUTTONS, undefined), "nineKeyStatus");
    assertNoChinese(MOUSE_MOVE_SLOT_NAMES, "MOUSE_MOVE_SLOT_NAMES");
    assertNoChinese(MOUSE_MOVE_SLOT_LABELS, "MOUSE_MOVE_SLOT_LABELS");
    assertNoChinese(mouseMoveStatus(SAMPLE_BUTTONS, undefined, "b-voice"), "mouseMoveStatus");

    assertNoChinese(ACCESS_LEVELS, "ACCESS_LEVELS");
    assertNoChinese(MIC_LEVELS, "MIC_LEVELS");
    assertNoChinese(REMOTE_KINDS, "REMOTE_KINDS");
    assertNoChinese(REMOTE_KIND_GUIDE, "REMOTE_KIND_GUIDE");
    assertNoChinese(KEY_GUIDANCE, "KEY_GUIDANCE");
    assertNoChinese(BOUNDARIES, "BOUNDARIES");
    assertNoChinese(STEP_HELP, "STEP_HELP");
    assertNoChinese(getReceiverPairingHint(), "getReceiverPairingHint");
    assertNoChinese(getSystemBtWakeHint(), "getSystemBtWakeHint");
    assertNoChinese(getReceiverVsDongle(), "getReceiverVsDongle");
    assertNoChinese(getUnsupportedRemotesText(), "getUnsupportedRemotesText");
    assertNoChinese(getRemoteMicNote(), "getRemoteMicNote");
    assertNoChinese(
      aiRequest({
        version: "1.0.0",
        step: "no_keys",
        kase: "voice_private",
        kind: "partial_bt",
        device: { transport: "蓝牙", vendor: 0x18d1, product: 0x9450 },
        diagnostics: "step=no_keys\nplatform=darwin",
      }),
      "aiRequest"
    );
  });

  it("renders zero Chinese characters in presentation and backend helpers in English mode", () => {
    setLanguagePref("en");

    assertNoChinese(MOUSE_TITLES, "MOUSE_TITLES");
    assertNoChinese(KIND_TITLES, "KIND_TITLES");

    const commonMap = new Map(SAMPLE_COMMON_ACTIONS.map((c) => [c.target, c.name]));
    const platforms = ["darwin", "windows", "linux"] as const;
    const gestures = ["single", "double", "long"] as const;

    for (const plat of platforms) {
      for (const gest of gestures) {
        const pal = buildPalette(SAMPLE_COMMON_ACTIONS, plat, gest);
        assertNoChinese(pal, `buildPalette(${plat},${gest})`);
        for (const group of pal) {
          for (const item of group.items) {
            assertNoChinese(chipHint(item.id, plat), `chipHint(${item.id},${plat})`);
          }
        }
      }
    }

    const actions: ActionData[] = [
      { kind: "none" },
      { kind: "voice" },
      { kind: "common", target: "copy" },
      { kind: "shortcut", keys: ["cmd", "c"] },
      { kind: "text", text: "Hello", enter: true },
      { kind: "mouse", target: "left" },
      { kind: "hold", target: "hold", keys: ["shift"] },
      { kind: "hold", target: "latch", keys: ["cmd"] },
      { kind: "toggle_app", target: "/Applications/Safari.app" },
      { kind: "file", target: "/tmp/demo.pdf" },
      { kind: "mac_shortcut", target: "Focus" },
      { kind: "grid", target: "Work", cells: [] },
      { kind: "macro", target: "Copy & Paste", steps: [{ action: { kind: "common", target: "copy" }, delay_ms: 100 }] },
      { kind: "ui_element", target: "press", spec: { label: "Send" } },
      { kind: "app_menu", spec: { path: ["File", "Save"] } },
      { kind: "minimize_window" },
      { kind: "close_window" },
      { kind: "quit_app" },
      { kind: "nine_key" },
      { kind: "mouse_move" },
      { kind: "cheat_sheet" },
      { kind: "repeat_single" },
    ];

    for (const act of actions) {
      assertNoChinese(actionText(act, commonMap, "darwin"), `actionText(${act.kind})`);
      const unsup = platformUnsupported(act, "windows");
      if (unsup) assertNoChinese(unsup, `platformUnsupported(${act.kind})`);
    }

    assertNoChinese(calloutMeta(SAMPLE_BUTTONS[0], null, commonMap, "darwin"), "calloutMeta(normal)");
    assertNoChinese(calloutMeta(SAMPLE_BUTTONS[1], null, commonMap, "darwin"), "calloutMeta(voice)");
    assertNoChinese(
      importWarningText({ unsupported: 2, mouseShadowed: 1, nineKeyIncomplete: 1 }),
      "importWarningText"
    );

    for (const target of Object.keys(COMMON_ACTION_EN)) {
      assertNoChinese(localizeCommonActionName(target, "中文回退"), `localizeCommonActionName(${target})`);
    }
    assertNoChinese(localizeDeviceName("专用 USB 接收器 (0416:0602)"), "localizeDeviceName(usb)");
    assertNoChinese(localizeDeviceName("蓝牙遥控器 (18D1:9450)"), "localizeDeviceName(ble)");
    assertNoChinese(localizeHealthHint("waiting_for_device", "等待接入"), "localizeHealthHint");
    assertNoChinese(localizeBackendMessage("遥控器已恢复响应"), "localizeBackendMessage(exact)");
    assertNoChinese(localizeBackendMessage("已切换到遥控器「Living Room」"), "localizeBackendMessage(pattern)");
    assertNoChinese(localizeBackendMessage("格位 3"), "localizeBackendMessage(grid slot)");
  });
});
