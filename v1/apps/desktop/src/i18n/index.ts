import { useSyncExternalStore } from "react";

export type LanguagePref = "auto" | "zh-CN" | "en";
export type ResolvedLocale = "zh-CN" | "en";

const STORAGE_KEY = "remotehub.language";

export function parseLanguagePref(raw: unknown): LanguagePref {
  if (typeof raw !== "string") return "auto";
  const lower = raw.trim().toLowerCase();
  if (lower === "en" || lower.startsWith("en-")) return "en";
  if (lower === "zh" || lower.startsWith("zh-")) return "zh-CN";
  return "auto";
}

export function resolveLocale(pref: LanguagePref, systemLang?: string): ResolvedLocale {
  if (pref === "en") return "en";
  if (pref === "zh-CN") return "zh-CN";
  const raw = (systemLang ?? detectBrowserLanguage()).trim().toLowerCase();
  if (!raw) return "zh-CN";
  return raw.startsWith("zh") ? "zh-CN" : "en";
}

function detectBrowserLanguage(): string {
  // In pure Node unit tests (no browser DOM), default to zh-CN so legacy copy tests remain stable.
  if (typeof window === "undefined") return "zh-CN";
  const nav = window.navigator;
  if (!nav) return "zh-CN";
  if (Array.isArray(nav.languages) && nav.languages.length > 0 && nav.languages[0]) {
    return nav.languages[0];
  }
  return nav.language || "zh-CN";
}

function readStoredPref(): LanguagePref {
  if (typeof window === "undefined") return "auto";
  try {
    return parseLanguagePref(window.localStorage?.getItem(STORAGE_KEY));
  } catch {
    return "auto";
  }
}

let currentPref: LanguagePref = readStoredPref();
let currentLocale: ResolvedLocale = resolveLocale(currentPref);
const listeners = new Set<() => void>();

function applyDomLang(locale: ResolvedLocale): void {
  if (typeof document !== "undefined" && document.documentElement) {
    document.documentElement.lang = locale;
  }
}

applyDomLang(currentLocale);

function notifyListeners(): void {
  for (const fn of listeners) fn();
}

export function getLanguagePref(): LanguagePref {
  return currentPref;
}

export function getLocale(): ResolvedLocale {
  return currentLocale;
}

export function isEnglish(): boolean {
  return currentLocale === "en";
}

export function setLanguagePref(
  pref: LanguagePref,
  options?: { persistStorage?: boolean; systemLang?: string }
): ResolvedLocale {
  const normalized = parseLanguagePref(pref);
  const nextLocale = resolveLocale(normalized, options?.systemLang);
  const changed = normalized !== currentPref || nextLocale !== currentLocale;
  currentPref = normalized;
  currentLocale = nextLocale;
  applyDomLang(nextLocale);
  if (options?.persistStorage !== false && typeof window !== "undefined") {
    try {
      window.localStorage?.setItem(STORAGE_KEY, normalized);
    } catch {
      // Ignore storage access errors in restricted webviews.
    }
  }
  if (changed) notifyListeners();
  return nextLocale;
}

export function initLocaleFromSettings(settings?: Record<string, unknown>): ResolvedLocale {
  const pref = parseLanguagePref(settings?.language);
  return setLanguagePref(pref);
}

export function subscribeLocale(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

if (typeof window !== "undefined") {
  window.addEventListener("storage", (ev) => {
    if (ev.key === STORAGE_KEY) {
      setLanguagePref(parseLanguagePref(ev.newValue), { persistStorage: false });
    }
  });
}

/** Return localized string for the current UI locale. */
export function tr(zh: string, en: string): string {
  return currentLocale === "en" ? en : zh;
}

/** Interpolate `{key}` placeholders in a localized template string. */
export function tf(zh: string, en: string, vars: Record<string, string | number>): string {
  const tpl = currentLocale === "en" ? en : zh;
  return tpl.replace(/\{([a-zA-Z0-9_]+)\}/g, (_, key: string) =>
    key in vars ? String(vars[key]) : `{${key}}`
  );
}

/** Format a serialized transport enum (`"USB" | "蓝牙"`) for display without altering config data. */
export function displayTransport(transport: string): string {
  if (transport === "蓝牙") return tr("蓝牙", "Bluetooth");
  return transport;
}

/** React hook subscribing to live locale changes across main and HUD windows. */
export function useI18n() {
  const snapshot = useSyncExternalStore(
    subscribeLocale,
    () => `${currentPref}|${currentLocale}`,
    () => "auto|zh-CN"
  );
  const [pref, locale] = snapshot.split("|") as [LanguagePref, ResolvedLocale];
  return {
    pref,
    locale,
    isEn: locale === "en",
    tr,
    tf,
    setLanguagePref,
  };
}
