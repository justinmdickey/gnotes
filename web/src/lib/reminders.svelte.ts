// Reminders: a task with a time ("- [ ] Tea @2026-12-10 14:30") comes due. The server sends it to
// open apps over the websocket, which show it as an alert card here, and by Web Push to devices
// that turned notifications on, where the service worker (public/push-sw.js) shows it while the app
// isn't on screen. See server/src/reminders.rs.
import { api, ApiError } from "./api";
import { timeLabel, whenLabel, type Repeat } from "./dates";
import { app, navigate } from "./store.svelte";
import { refreshTasks } from "./tasks.svelte";
import { toast } from "./ui.svelte";

/** A reminder as the server sends it. */
export interface Reminder {
  note: string;
  line: number;
  text: string;
  /** The note's title. */
  title: string;
  due: string | null;
  time: string | null;
  repeat: Repeat | null;
  /** False for a note you can only view: it can be snoozed but not ticked. */
  can_tick: boolean;
}

/** Reminders that came while the app was open, oldest first; the first one shows. */
export const reminders = $state({ alerts: [] as Reminder[], askPush: false });

const same = (a: Pick<Reminder, "note" | "line">, b: Pick<Reminder, "note" | "line">) => a.note === b.note && a.line === b.line;

/** One came in over the websocket. */
export function remind(r: Reminder) {
  reminders.alerts = [...reminders.alerts.filter((a) => !same(a, r)), r];
  navigator.vibrate?.([120, 80, 120]);
  void refreshTasks();
}

export function dismiss(r: Reminder) {
  reminders.alerts = reminders.alerts.filter((a) => !same(a, r));
}

/** "Inbox · 2:50 PM". */
export const reminderLine = (r: Reminder) => [r.title || "New Note", r.time ? timeLabel(r.time) : ""].filter(Boolean).join(" · ");

/** Opens the note at the task's line. */
export function openReminder(r: Pick<Reminder, "note" | "line">) {
  app.jump = { note: r.note, line: r.line };
  navigate(app.view.kind === "tasks" ? app.view : { kind: "tasks" }, r.note);
}

/** Done: ticks it, or moves a repeat on. If its line changed, the note opens instead. */
export async function doneReminder(r: Reminder) {
  dismiss(r);
  try {
    const res = await api.toggleTask(r, true);
    void refreshTasks();
    if (res.next) toast(`Next: ${whenLabel(res.next, r.time).text}`);
    else toast("Checked off", { label: "Undo", run: () => void api.toggleTask(r, false).then(() => refreshTasks()) });
  } catch (e) {
    if (e instanceof ApiError && e.status === 409) {
      toast("That task changed in its note");
      openReminder(r);
    } else toast(e instanceof ApiError ? e.message : "Couldn't reach the server");
  }
}

export async function snoozeReminder(r: Reminder) {
  dismiss(r);
  try {
    await api.snooze(r);
    toast("Snoozed for 10 minutes");
  } catch (e) {
    toast(e instanceof ApiError ? e.message : "Couldn't reach the server");
  }
}

// ---- Notifications on this device (Web Push) ----

const ASKED_KEY = "gnotes.reminders.asked";

export type PushState = "on" | "off" | "blocked" | "install" | "unsupported";
export const push = $state({ state: "off" as PushState, busy: false });

const iOS = () => /iPad|iPhone|iPod/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
const supported = () => "serviceWorker" in navigator && "PushManager" in window && "Notification" in window;

/** The service worker, or null when there isn't one (the dev server) or it doesn't come. */
async function worker(): Promise<ServiceWorkerRegistration | null> {
  if (!("serviceWorker" in navigator)) return null;
  const reg = await navigator.serviceWorker.getRegistration();
  if (!reg) return null;
  return Promise.race([navigator.serviceWorker.ready, new Promise<null>((r) => setTimeout(() => r(null), 4000))]);
}

/** Works out whether this device gets notifications, and tells the server again if it does. */
export async function checkPush() {
  if (!supported()) {
    push.state = iOS() ? "install" : "unsupported";
    return;
  }
  if (Notification.permission === "denied") {
    push.state = "blocked";
    return;
  }
  const sub = await (await worker())?.pushManager.getSubscription();
  push.state = sub && Notification.permission === "granted" ? "on" : "off";
  // The server may have dropped it (a restore, an expired one); subscribing again is harmless.
  if (sub && push.state === "on") void api.pushSubscribe(sub.toJSON()).catch(() => {});
}

const bytes = (b64: string) => Uint8Array.from(atob(b64.replace(/-/g, "+").replace(/_/g, "/")), (c) => c.charCodeAt(0));

export async function enablePush(): Promise<boolean> {
  push.busy = true;
  try {
    if (!supported()) {
      push.state = iOS() ? "install" : "unsupported";
      return false;
    }
    const permission = await Notification.requestPermission();
    if (permission !== "granted") {
      push.state = permission === "denied" ? "blocked" : "off";
      return false;
    }
    const reg = await worker();
    if (!reg) {
      toast("Notifications need the installed app");
      return false;
    }
    const key = await api.pushKey();
    const sub = (await reg.pushManager.getSubscription()) ?? (await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: bytes(key) }));
    await api.pushSubscribe(sub.toJSON());
    push.state = "on";
    return true;
  } catch (e) {
    toast(e instanceof ApiError ? e.message : "Couldn't turn on notifications");
    return false;
  } finally {
    push.busy = false;
  }
}

export async function disablePush() {
  push.busy = true;
  try {
    const sub = await (await worker())?.pushManager.getSubscription();
    if (sub) {
      await api.pushUnsubscribe(sub.endpoint).catch(() => {});
      await sub.unsubscribe();
    }
    push.state = "off";
  } finally {
    push.busy = false;
  }
}

/** After the first task with a time: offers notifications once, if they're possible and not decided yet. */
export function offerPush() {
  try {
    if (localStorage.getItem(ASKED_KEY)) return;
    localStorage.setItem(ASKED_KEY, "1");
  } catch {
    return;
  }
  if (push.state === "off" && supported() && Notification.permission === "default") reminders.askPush = true;
}

/**
 * At sign-in: tells the server this device's time zone, checks notifications, and follows what the
 * service worker asks (a tapped notification on an open app, or a note to open at a line).
 */
export function startReminders(onReminder: (fn: (r: Reminder) => void) => void) {
  onReminder(remind);
  const tz = Intl.DateTimeFormat().resolvedOptions().timeZone;
  if (tz) void api.setTimeZone(tz).catch(() => {});
  void checkPush();
  navigator.serviceWorker?.addEventListener("message", (e) => {
    if (e.data?.kind === "open-reminder") openReminder(e.data);
  });
  // Opened from a notification: "/?line=3#/tasks/note/<id>".
  const line = new URLSearchParams(location.search).get("line");
  const note = /note\/([0-9a-f-]{36})/.exec(location.hash)?.[1];
  if (line && note) {
    app.jump = { note, line: Number(line) };
    history.replaceState(history.state, "", `/${location.hash}`);
  }
}
