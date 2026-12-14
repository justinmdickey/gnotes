// Shared UI state and motion: screen size, toasts, confirmations and Svelte transitions.
import type { TransitionConfig } from "svelte/transition";

/** One pane at a time with the tab bar; anything wider keeps the sidebar out beside the page. */
const phoneQuery = matchMedia("(max-width: 700px)");
const reducedQuery = matchMedia("(prefers-reduced-motion: reduce)");

export const media = $state({ phone: phoneQuery.matches, reduced: reducedQuery.matches });
phoneQuery.addEventListener("change", (e) => (media.phone = e.matches));
reducedQuery.addEventListener("change", (e) => (media.reduced = e.matches));

/** Installed to the home screen, where there's no browser back swipe of its own. */
export const standalone =
  matchMedia("(display-mode: standalone)").matches || (navigator as { standalone?: boolean }).standalone === true;

export const ms = (n: number) => (media.reduced ? 0 : n);

// One motion language: the durations and curves are the tokens in tokens.css, read once here so
// JS transitions and CSS transitions cannot drift apart.
const readMs = (name: string, fallback: number) => {
  if (typeof document === "undefined") return fallback;
  const v = parseFloat(getComputedStyle(document.documentElement).getPropertyValue(name));
  return Number.isFinite(v) ? v : fallback;
};
export const motion = { fast: readMs("--fast", 150), slide: readMs("--slide", 340) };

/** A CSS cubic-bezier as a timing function: Newton solves for the t that lands on x, then reads y. */
const bezier = (x1: number, y1: number, x2: number, y2: number) => {
  const at = (a: number, b: number, t: number) => ((1 - 3 * b + 3 * a) * t + (3 * b - 6 * a)) * t * t + 3 * a * t;
  const slope = (a: number, b: number, t: number) => 3 * (1 - 3 * b + 3 * a) * t * t + 2 * (3 * b - 6 * a) * t + 3 * a;
  return (x: number) => {
    let t = x;
    for (let i = 0; i < 8; i++) {
      const d = slope(x1, x2, t);
      const err = at(x1, x2, t) - x;
      if (Math.abs(err) < 1e-6) break;
      if (Math.abs(d) < 1e-6) break;
      t -= err / d;
    }
    return at(y1, y2, t);
  };
};
export const easeOut = bezier(0.25, 0.9, 0.3, 1);
export const easeSpring = bezier(0.34, 1.3, 0.64, 1);

export interface Toast {
  id: number;
  text: string;
  action?: { label: string; run: () => void };
}

export interface Confirm {
  title: string;
  body?: string;
  confirm: string;
  destructive?: boolean;
  resolve: (ok: boolean) => void;
}

export const ui = $state({ toasts: [] as Toast[], confirm: null as Confirm | null });

let nextToast = 1;

/** An AdwToast: a short message at the bottom, optionally with one action like Undo. */
let toastTimer: ReturnType<typeof setTimeout> | undefined;
let toastId = 0;

export function toast(text: string, action?: Toast["action"], timeout = action ? 5000 : 2600) {
  const id = nextToast++;
  toastId = id;
  clearTimeout(toastTimer);
  // One at a time, like libadwaita: a new toast replaces the old one.
  ui.toasts = [{ id, text, action }];
  toastTimer = setTimeout(() => dismissToast(id), timeout);
}

/** Holds a toast under the pointer or focus, so an Undo doesn't vanish while it's being read. */
export function holdToast() {
  clearTimeout(toastTimer);
}

/** Lets go of a held toast: it leaves 1500 ms later. */
export function releaseToast() {
  if (!ui.toasts.length) return;
  const id = toastId;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => dismissToast(id), 1500);
}

export function dismissToast(id: number) {
  clearTimeout(toastTimer);
  ui.toasts = ui.toasts.filter((t) => t.id !== id);
}

/** A styled replacement for confirm(). */
export function ask(opts: Omit<Confirm, "resolve">): Promise<boolean> {
  ui.confirm?.resolve(false);
  return new Promise((resolve) => {
    ui.confirm = {
      ...opts,
      resolve: (ok) => {
        ui.confirm = null;
        resolve(ok);
      },
    };
  });
}

/** Dialog panel: a bottom sheet on phones, a gentle zoom elsewhere. */
export function sheet(_node: Element): TransitionConfig {
  if (media.phone) {
    return { duration: ms(motion.slide), easing: easeOut, css: (t) => `transform: translateY(${(1 - t) * 100}%)` };
  }
  return {
    duration: ms(motion.slide),
    easing: easeOut,
    css: (t) => `opacity: ${t}; transform: scale(${0.92 + 0.08 * t})`,
  };
}

/** Popover menus grow out of the button that opened them. */
export function pop(_node: Element): TransitionConfig {
  return {
    duration: ms(motion.fast),
    easing: easeSpring,
    css: (t) => `opacity: ${Math.min(1, t * 1.5)}; transform: scale(${0.9 + 0.1 * t}) translateY(${(1 - t) * -6}px)`,
  };
}

/** A full screen that slides in from the right on phones and fades in elsewhere. */
export function page(_node: Element): TransitionConfig {
  if (media.phone) {
    return { duration: ms(motion.slide), easing: easeOut, css: (t) => `transform: translateX(${(1 - t) * 100}%)` };
  }
  return { duration: ms(motion.slide), easing: easeOut, css: (t) => `opacity: ${t}; transform: scale(${0.98 + 0.02 * t})` };
}

export function fadeIn(_node: Element, { duration = motion.fast } = {}): TransitionConfig {
  return { duration: ms(duration), css: (t) => `opacity: ${t}` };
}

/** Toasts rise from the bottom edge. */
export function rise(_node: Element): TransitionConfig {
  return {
    duration: ms(motion.slide),
    easing: easeSpring,
    css: (t) => `opacity: ${Math.min(1, t * 2)}; transform: translateY(${(1 - t) * 24}px) scale(${0.96 + 0.04 * t})`,
  };
}

/** Small things (avatars, badges) popping in. */
export function bloom(_node: Element): TransitionConfig {
  return { duration: ms(motion.fast), easing: easeSpring, css: (t) => `opacity: ${t}; transform: scale(${0.5 + 0.5 * t})` };
}

/** Adds data-scrolled to the parent while the element is scrolled, so its header can show a divider. */
export function scrollEdge(node: HTMLElement) {
  const target = node.parentElement!;
  const update = () => target.toggleAttribute("data-scrolled", node.scrollTop > 2);
  node.addEventListener("scroll", update, { passive: true });
  update();
  return { destroy: () => node.removeEventListener("scroll", update) };
}

/**
 * Moves an element to the end of <body>, so a popover floats above every pane instead of
 * being clipped or covered by the pane it was opened from.
 */
export function portal(node: HTMLElement) {
  document.body.append(node);
  return { destroy: () => node.remove() };
}
