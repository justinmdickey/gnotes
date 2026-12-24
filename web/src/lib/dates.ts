// Due dates on tasks: "@YYYY-MM-DD" in a checkbox line (server/src/tasks.rs reads the same form).
// A time after it ("@2026-12-10 14:30", 24-hour, local) makes it a reminder; "every day|weekday|
// week|month" after that makes it repeat.
import type { EditorView } from "@codemirror/view";

/** A day as "YYYY-MM-DD" in local time, the form due dates are written in. */
export function isoDay(d: Date): string {
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

export const today = () => isoDay(new Date());

export function inDays(n: number): string {
  const d = new Date();
  d.setDate(d.getDate() + n);
  return isoDay(d);
}

/** The coming Saturday; on a Saturday, the next one. */
export const weekend = () => inDays((6 - new Date().getDay() + 7) % 7 || 7);

const DAY = 24 * 60 * 60 * 1000;
const dateOf = (s: string) => new Date(`${s}T12:00:00`);

/** "Today", "Tomorrow", "2 days late", "Fri", "Oct 20", and whether it's late or today. */
export function dueLabel(due: string): { text: string; tone: "late" | "today" | "" } {
  const days = Math.round((dateOf(due).getTime() - dateOf(today()).getTime()) / DAY);
  if (Number.isNaN(days)) return { text: due, tone: "" };
  if (days === 0) return { text: "Today", tone: "today" };
  if (days === 1) return { text: "Tomorrow", tone: "" };
  if (days === -1) return { text: "Yesterday", tone: "late" };
  if (days < 0) return { text: `${-days} days late`, tone: "late" };
  return { text: dateOf(due).toLocaleDateString([], days < 7 ? { weekday: "short" } : { month: "short", day: "numeric" }), tone: "" };
}

export type Repeat = "day" | "weekday" | "week" | "month";
export const REPEATS: Repeat[] = ["day", "weekday", "week", "month"];

/** When a task is due, as its line says. */
export interface When {
  date: string;
  time: string | null;
  repeat: Repeat | null;
}

/** An "@YYYY-MM-DD" standing on its own, with the time and repeat right after it, as the server finds it. */
export const DUE = /(^|\s)@(\d{4}-\d{2}-\d{2})(?: ((?:[01]\d|2[0-3]):[0-5]\d))?(?: every (day|weekday|week|month))?(?![\p{L}\p{N}])/u;

/** The first due date in `text`, with where its "@…" starts and how long it is. */
export function findWhen(text: string): (When & { from: number; length: number }) | null {
  const m = DUE.exec(text);
  if (!m) return null;
  const from = m.index + m[1].length;
  return { date: m[2], time: m[3] ?? null, repeat: (m[4] as Repeat) ?? null, from, length: m[0].length - m[1].length };
}

/** How a `When` is written in a line: "@2026-12-10 14:30 every week". */
export function writeWhen(w: When): string {
  return `@${w.date}${w.time ? ` ${w.time}` : ""}${w.repeat ? ` every ${w.repeat}` : ""}`;
}

/** Sets when the line the cursor is on is due (null takes it off), in place or at the line's end, in one step. */
export function setWhen(view: EditorView, when: When | null) {
  const line = view.state.doc.lineAt(view.state.selection.main.head);
  const m = findWhen(line.text);
  const changes = [];
  if (m) {
    // With nothing new, the space before it goes too.
    const from = line.from + m.from - (when || m.from === 0 ? 0 : 1);
    changes.push({ from, to: line.from + m.from + m.length, insert: when ? writeWhen(when) : "" });
  } else if (when) {
    changes.push({ from: line.to, insert: `${line.text.endsWith(" ") ? "" : " "}${writeWhen(when)}` });
  }
  if (changes.length) view.dispatch({ changes, userEvent: "input.due" });
  view.focus();
}

/** Sets just the due date of the line the cursor is on, keeping its time and repeat. */
export function setDue(view: EditorView, date: string | null) {
  const line = view.state.doc.lineAt(view.state.selection.main.head);
  const m = findWhen(line.text);
  setWhen(view, date ? { date, time: m?.time ?? null, repeat: m?.repeat ?? null } : null);
}

/** A local Date at a task's date and time (noon without a time). */
export const atOf = (date: string, time: string | null) => new Date(`${date}T${time ?? "12:00"}:00`);

/** "HH:MM" as this device writes times: "2:30 PM" or "14:30". */
export const timeLabel = (time: string) => atOf("2000-01-01", time).toLocaleTimeString([], { hour: "numeric", minute: "2-digit", hour12: true });

/** A time as "HH:MM", in local time. */
export const isoTime = (d: Date) => `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;

/** "Every day", "Every weekday", "Every week", "Every month". */
export const repeatLabel = (r: Repeat) => `Every ${r}`;

/** "Today 2:30 PM", "Tomorrow 8:00 AM", "Thu 7:00 PM", "2 days late"; without a time, as `dueLabel`. */
export function whenLabel(date: string, time: string | null): { text: string; tone: "late" | "today" | "" } {
  const day = dueLabel(date);
  if (!time) return day;
  if (day.tone === "late") return day;
  return { text: `${day.text} ${timeLabel(time)}`, tone: day.tone };
}

/** The `n`th time `repeat` comes after `date`. */
function step(date: string, repeat: Repeat, n: number): string {
  const d = dateOf(date);
  if (repeat === "day") d.setDate(d.getDate() + n);
  else if (repeat === "week") d.setDate(d.getDate() + 7 * n);
  else if (repeat === "month") {
    const day = d.getDate();
    d.setDate(1);
    d.setMonth(d.getMonth() + n);
    // The 31st in a shorter month is its last day.
    d.setDate(Math.min(day, new Date(d.getFullYear(), d.getMonth() + 1, 0).getDate()));
  } else {
    for (let left = n; left > 0; ) {
      d.setDate(d.getDate() + 1);
      if (d.getDay() !== 0 && d.getDay() !== 6) left--;
    }
  }
  return isoDay(d);
}

/** A repeat's next date after `date` that's after today, as the server counts it (tasks.rs `next_date`). */
export function nextDate(date: string, repeat: Repeat, now = today()): string {
  for (let n = 1; n < 10000; n++) {
    const next = step(date, repeat, n);
    if (next > now) return next;
  }
  return date;
}
