// The live Appearance choices: read once from this device, applied to <html> at once on every change.
import { attributes, load, save, type Accent, type Appearance, type Style, type Theme } from "./appearance";

function store(): Storage | undefined {
  try {
    return localStorage;
  } catch {
    return undefined;
  }
}

export const appearance = $state<Appearance>(load(store()));

/** The browser's own bars (address bar, the installed app's title bar) take the header's color. */
function paintBars(custom: boolean) {
  const bar = custom ? getComputedStyle(document.documentElement).getPropertyValue("--headerbar-bg").trim() : "";
  for (const meta of document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]')) {
    meta.dataset.stock ??= meta.content;
    meta.content = bar || meta.dataset.stock;
  }
}

function apply() {
  const root = document.documentElement;
  const attrs = attributes(appearance);
  for (const [name, value] of Object.entries(attrs)) {
    if (value === null) root.removeAttribute(name);
    else root.setAttribute(name, value);
  }
  paintBars(Object.values(attrs).some((v) => v !== null));
}

function change(patch: Partial<Appearance>) {
  Object.assign(appearance, patch);
  save(store(), appearance);
  apply();
}

export const setStyle = (style: Style) => change({ style });
export const setTheme = (theme: Theme) => change({ theme });
export const setAccent = (accent: Accent) => change({ accent });

apply();
