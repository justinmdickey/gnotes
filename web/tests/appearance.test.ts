// Settings > Appearance: what a device gets by default, what is saved, and what reaches the page.
// Run with: node --test tests/appearance.test.ts
import assert from "node:assert/strict";
import test from "node:test";
import { ACCENTS, DEFAULT_ACCENT } from "../src/lib/accents.ts";
import { attributes, DEFAULTS, KEYS, load, save, showsAccent, STYLES, THEMES } from "../src/lib/appearance.ts";

function memory(seed: Record<string, string> = {}) {
  const data = new Map(Object.entries(seed));
  return { getItem: (k: string) => data.get(k) ?? null, setItem: (k: string, v: string) => void data.set(k, v), data };
}

test("a device that never chose gets the GTK style, the system theme and gold", () => {
  assert.deepEqual(load(memory()), { style: "gtk", theme: "system", accent: "gold" });
  assert.deepEqual(load(undefined), DEFAULTS);
});

test("the defaults put nothing on the page, so an update changes nothing", () => {
  assert.deepEqual(attributes(DEFAULTS), { "data-style": null, "data-theme": null, "data-accent": null });
});

test("the choices and their names, in the order shown", () => {
  assert.deepEqual(STYLES.map((s) => s.name), ["GTK", "OLED"]);
  assert.deepEqual(THEMES.map((t) => t.name), ["System", "Light", "Dark"]);
  assert.deepEqual(ACCENTS.map((a) => a.name), ["Gold", "Orange", "Red", "Pink", "Purple", "Blue", "Teal", "Green"]);
  assert.equal(DEFAULT_ACCENT, "gold");
  assert.equal(ACCENTS[0].fill, "#e9b949");
});

test("what is saved is read back", () => {
  const store = memory();
  save(store, { style: "oled", theme: "light", accent: "teal" });
  assert.equal(store.data.get(KEYS.style), "oled");
  assert.deepEqual(load(store), { style: "oled", theme: "light", accent: "teal" });
});

test("an unknown saved value is the default, one by one", () => {
  const store = memory({ [KEYS.style]: "neon", [KEYS.theme]: "dark", [KEYS.accent]: "mauve" });
  assert.deepEqual(load(store), { style: "gtk", theme: "dark", accent: "gold" });
});

test("a store that throws (private mode) falls back to the defaults and saving does not throw", () => {
  const broken = {
    getItem: () => {
      throw new Error("denied");
    },
    setItem: () => {
      throw new Error("denied");
    },
  };
  assert.deepEqual(load(broken), DEFAULTS);
  save(broken, DEFAULTS);
});

test("the accent row shows only with OLED", () => {
  assert.equal(showsAccent({ ...DEFAULTS, style: "gtk" }), false);
  assert.equal(showsAccent({ ...DEFAULTS, style: "oled" }), true);
});

test("OLED, a forced theme and an accent reach the page", () => {
  assert.deepEqual(attributes({ style: "oled", theme: "dark", accent: "blue" }), { "data-style": "oled", "data-theme": "dark", "data-accent": "blue" });
  // Gold is the stylesheet's own value: no attribute.
  assert.deepEqual(attributes({ style: "oled", theme: "system", accent: "gold" }), { "data-style": "oled", "data-theme": null, "data-accent": null });
});

test("the theme works in the GTK style too, and a saved accent waits there unused", () => {
  assert.deepEqual(attributes({ style: "gtk", theme: "light", accent: "blue" }), { "data-style": null, "data-theme": "light", "data-accent": null });
});
