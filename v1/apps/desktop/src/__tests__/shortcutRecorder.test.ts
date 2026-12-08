import { describe, expect, it } from "vitest";
import {
  formatChordReadable,
  formatKeycapToken,
  parseShortcutKeyEvent,
} from "../components/ShortcutRecorder";

describe("ShortcutRecorder key parsing & visual labels", () => {
  it("uses physical e.code so macOS Option+A and Option+Space parse cleanly", () => {
    const optA = parseShortcutKeyEvent(
      {
        code: "KeyA",
        key: "å",
        altKey: true,
        ctrlKey: false,
        shiftKey: false,
        metaKey: false,
      },
      "darwin"
    );
    expect(optA).toEqual({ kind: "chord", keys: ["alt", "a"], lastSide: "" });

    const optSpace = parseShortcutKeyEvent(
      {
        code: "Space",
        key: "\u00a0",
        altKey: true,
        ctrlKey: false,
        shiftKey: false,
        metaKey: false,
      },
      "darwin"
    );
    expect(optSpace).toEqual({ kind: "chord", keys: ["alt", "space"], lastSide: "" });
  });

  it("identifies left and right modifier keys cleanly for live feedback", () => {
    const leftAlt = parseShortcutKeyEvent(
      {
        code: "AltLeft",
        key: "Alt",
        location: 1,
        altKey: true,
        ctrlKey: false,
        shiftKey: false,
        metaKey: false,
      },
      "win32"
    );
    expect(leftAlt).toEqual({
      kind: "modifier",
      token: "alt",
      side: "left",
      heldModifiers: ["alt"],
    });
    expect(formatKeycapToken("alt", "win32", "left")).toBe("左 Alt");
    expect(formatKeycapToken("alt", "darwin", "left")).toBe("左 ⌥ Option");
    expect(formatChordReadable(["cmd", "shift", "v"], "darwin")).toBe(
      "⌘ Command + ⇧ Shift + V"
    );
  });

  it("accepts bare Escape and system chords as recordable input", () => {
    const bareEscape = parseShortcutKeyEvent(
      {
        code: "Escape",
        key: "Escape",
        altKey: false,
        ctrlKey: false,
        shiftKey: false,
        metaKey: false,
      },
      "win32"
    );
    expect(bareEscape).toEqual({ kind: "chord", keys: ["esc"], lastSide: "" });

    const winL = parseShortcutKeyEvent(
      {
        code: "KeyL",
        key: "l",
        altKey: false,
        ctrlKey: false,
        shiftKey: false,
        metaKey: true,
      },
      "win32"
    );
    expect(winL).toEqual({ kind: "chord", keys: ["cmd", "l"], lastSide: "" });
  });

  it("returns explicit reasons instead of silent failure for unsupported keys", () => {
    const caps = parseShortcutKeyEvent(
      {
        code: "CapsLock",
        key: "CapsLock",
        altKey: false,
        ctrlKey: false,
        shiftKey: false,
        metaKey: false,
      },
      "darwin"
    );
    expect(caps.kind).toBe("unsupported");

    const macPrtSc = parseShortcutKeyEvent(
      {
        code: "PrintScreen",
        key: "PrintScreen",
        altKey: false,
        ctrlKey: false,
        shiftKey: false,
        metaKey: false,
      },
      "darwin"
    );
    expect(macPrtSc.kind).toBe("unsupported");
  });
});

describe("right-hand modifier triggers", () => {
  it("keeps the right side for a single modifier and labels it", async () => {
    const { modifierOnlyKeys } = await import("../components/ShortcutRecorder");
    const { keyLabel } = await import("../presentation");
    expect(modifierOnlyKeys(["alt"], "right")).toEqual(["ralt"]);
    expect(modifierOnlyKeys(["alt"], "left")).toEqual(["alt"]);
    expect(modifierOnlyKeys(["ctrl", "alt"], "right")).toEqual(["ctrl", "alt"]);
    expect(formatKeycapToken("ralt", "darwin")).toBe("右 ⌥ Option");
    expect(formatKeycapToken("ralt", "win32")).toBe("右 Alt");
    expect(keyLabel(["ralt"], "darwin")).toBe("右 ⌥ Option");
    expect(keyLabel(["ralt"], "win32")).toBe("右 Alt");
  });
});

describe("104-key visual keyboard picker & multi-key ordering", () => {
  it("builds an exact 104-key non-overlapping physical grid on Windows, macOS, and Linux", async () => {
    const { buildKeyboard104Specs, buildKeyboard104Tokens } = await import(
      "../components/ShortcutRecorder"
    );
    for (const platform of ["win32", "darwin", "linux"]) {
      const specs = buildKeyboard104Specs(platform);
      const tokens = buildKeyboard104Tokens(platform);
      expect(specs).toHaveLength(104);
      expect(new Set(tokens).size).toBe(104);

      const occupied = new Set<string>();
      for (const s of specs) {
        const rows = s.rowSpan ?? 1;
        for (let r = s.rowStart; r < s.rowStart + rows; r += 1) {
          for (let c = s.colStart; c < s.colStart + s.colSpan; c += 1) {
            expect(c).toBeGreaterThanOrEqual(1);
            expect(c).toBeLessThanOrEqual(92);
            const cell = `${r}:${c}`;
            expect(occupied.has(cell)).toBe(false);
            occupied.add(cell);
          }
        }
      }
    }

    const macTokens = buildKeyboard104Tokens("darwin");
    expect(macTokens).toContain("f13");
    expect(macTokens).toContain("f14");
    expect(macTokens).toContain("f15");
    expect(macTokens).not.toContain("print_screen");

    const winTokens = buildKeyboard104Tokens("win32");
    expect(winTokens).toContain("print_screen");
    expect(winTokens).toContain("scroll_lock");
    expect(winTokens).toContain("pause");
  });

  it("orders modifiers ahead of main keys regardless of click order and supports all 104 keys", async () => {
    const { buildKeyboard104Tokens, orderSelectedKeys } = await import(
      "../components/ShortcutRecorder"
    );
    const { keyLabel } = await import("../presentation");
    const { setLanguagePref } = await import("../i18n");

    expect(orderSelectedKeys(["h"], "win32")).toEqual(["h"]);
    expect(orderSelectedKeys(["h", "cmd"], "win32")).toEqual(["cmd", "h"]);
    expect(formatChordReadable(orderSelectedKeys(["h", "cmd"], "win32"), "win32")).toBe(
      "Win + H"
    );
    expect(orderSelectedKeys(["1", "shift", "ctrl"], "win32")).toEqual([
      "ctrl",
      "shift",
      "1",
    ]);

    const allWin = orderSelectedKeys(buildKeyboard104Tokens("win32"), "win32");
    expect(allWin).toHaveLength(104);
    expect(allWin.slice(0, 8)).toEqual([
      "ctrl",
      "alt",
      "shift",
      "cmd",
      "rctrl",
      "ralt",
      "rshift",
      "rcmd",
    ]);
    expect(formatChordReadable(allWin, "win32")).toContain("104");
    expect(keyLabel(allWin, "win32")).toContain("104");

    setLanguagePref("en");
    try {
      for (const tok of allWin) {
        expect(formatKeycapToken(tok, "win32")).not.toMatch(/[\u4e00-\u9fff]/);
        expect(formatKeycapToken(tok, "darwin")).not.toMatch(/[\u4e00-\u9fff]/);
      }
      expect(formatChordReadable(allWin, "win32")).not.toMatch(/[\u4e00-\u9fff]/);
      expect(keyLabel(allWin, "win32")).not.toMatch(/[\u4e00-\u9fff]/);
    } finally {
      setLanguagePref("zh-CN");
    }
  });
});
