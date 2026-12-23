// How the app looks on this device: Settings > Appearance. The GTK client has the same three
// choices with the same names and saved values (gtk/src/appearance.rs).
import { ACCENTS, DEFAULT_ACCENT } from "./accents.ts";

/** GTK is the Adwaita look the app always had; OLED is the suite's: black ground, one accent, Inter. */
export const STYLES = [
  { id: "gtk", name: "GTK" },
  { id: "oled", name: "OLED" },
] as const;

export const THEMES = [
  { id: "system", name: "System" },
  { id: "light", name: "Light" },
  { id: "dark", name: "Dark" },
] as const;

export type Style = (typeof STYLES)[number]["id"];
export type Theme = (typeof THEMES)[number]["id"];
export type Accent = (typeof ACCENTS)[number]["id"];

export interface Appearance {
  style: Style;
  theme: Theme;
  accent: Accent;
}

/** What a device that never opened Appearance gets: the app exactly as it was before Style existed. */
export const DEFAULTS: Appearance = { style: "gtk", theme: "system", accent: DEFAULT_ACCENT as Accent };

export const KEYS = { style: "gnotes.style", theme: "gnotes.theme", accent: "gnotes.accent" } as const;

type Store = Pick<Storage, "getItem" | "setItem">;

function oneOf<T extends string>(list: readonly { id: T }[], value: string | null, fallback: T): T {
  return list.some((x) => x.id === value) ? (value as T) : fallback;
}

/** The saved choices; a missing or unknown value (an older or newer build wrote it) is the default. */
export function load(store: Pick<Storage, "getItem"> | undefined): Appearance {
  const get = (key: string) => {
    try {
      return store?.getItem(key) ?? null;
    } catch {
      return null;
    }
  };
  return {
    style: oneOf(STYLES, get(KEYS.style), DEFAULTS.style),
    theme: oneOf(THEMES, get(KEYS.theme), DEFAULTS.theme),
    accent: oneOf(ACCENTS, get(KEYS.accent), DEFAULTS.accent),
  };
}

export function save(store: Store | undefined, a: Appearance) {
  try {
    store?.setItem(KEYS.style, a.style);
    store?.setItem(KEYS.theme, a.theme);
    store?.setItem(KEYS.accent, a.accent);
  } catch {
    // Private mode or a full store: the choice still holds until the tab closes.
  }
}

/** The accent is the OLED style's; the GTK style keeps Adwaita's blue. */
export function showsAccent(a: Appearance): boolean {
  return a.style === "oled";
}

/**
 * The attributes on <html> that the stylesheets read (tokens.css, tokens-oled.css, oled.css); null
 * means absent. The defaults set none, so a device that never chose is styled as before.
 */
export function attributes(a: Appearance): Record<"data-style" | "data-theme" | "data-accent", string | null> {
  return {
    "data-style": a.style === "oled" ? "oled" : null,
    "data-theme": a.theme === "system" ? null : a.theme,
    "data-accent": showsAccent(a) && a.accent !== DEFAULT_ACCENT ? a.accent : null,
  };
}
