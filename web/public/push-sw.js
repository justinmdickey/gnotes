// Reminders by Web Push, loaded into the generated service worker (vite.config.ts importScripts).
// The server sends {kind: "reminder", task} (server/src/reminders.rs). When the app is on screen it
// shows the reminder itself, from the websocket, so no notification is shown then.

const timeLabel = (time) => new Date(`2000-01-01T${time}:00`).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
const isoDay = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;

self.addEventListener("push", (event) => {
  let data = null;
  try {
    data = event.data?.json();
  } catch {}
  if (data?.kind !== "reminder") return;
  const t = data.task;
  event.waitUntil(
    (async () => {
      const windows = await self.clients.matchAll({ type: "window", includeUncontrolled: true });
      if (windows.some((w) => w.visibilityState === "visible")) return;
      const actions = [];
      if (t.can_tick) actions.push({ action: "done", title: "Done" });
      actions.push({ action: "snooze", title: "Snooze 10 min" });
      await self.registration.showNotification(t.text, {
        body: [t.title || "New Note", t.time ? timeLabel(t.time) : ""].filter(Boolean).join(" · "),
        tag: `reminder:${t.note}:${t.line}`,
        renotify: true,
        icon: "/icon-192.png",
        badge: "/icon-192.png",
        data: t,
        actions,
      });
    })(),
  );
});

/** Opens the note at the task's line: in an open window if there is one, else a new one. */
async function openTask(t) {
  const windows = await self.clients.matchAll({ type: "window", includeUncontrolled: true });
  const win = windows[0];
  if (win) {
    win.postMessage({ kind: "open-reminder", note: t.note, line: t.line });
    return win.focus();
  }
  return self.clients.openWindow(`/?line=${t.line}#/tasks/note/${t.note}`);
}

const post = (path, body) =>
  fetch(`/api${path}`, { method: "POST", credentials: "same-origin", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });

self.addEventListener("notificationclick", (event) => {
  const t = event.notification.data;
  event.notification.close();
  if (!t) return;
  const task = { note: t.note, line: t.line, text: t.text };
  event.waitUntil(
    (async () => {
      if (event.action === "done") {
        const res = await post("/tasks/toggle", { ...task, done: true, today: isoDay(new Date()) }).catch(() => null);
        // Its line changed, or no network: the note opens so it can be done there.
        if (!res?.ok) return openTask(t);
        return;
      }
      if (event.action === "snooze") {
        const res = await post("/reminders/snooze", task).catch(() => null);
        if (!res?.ok) return openTask(t);
        return;
      }
      return openTask(t);
    })(),
  );
});
