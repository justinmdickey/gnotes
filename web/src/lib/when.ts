// A note's time as its row says it (docs/design/DESIGN-SYSTEM.md 7.4, and gtk/src/ui/lists.rs
// `note_time`): "3:05 PM" today, "Yesterday", "Oct 3", "Oct 3, 2025". Never "5 min ago". Pure,
// no imports, so its test runs with plain node.

/** Which calendar day a date falls on, as a number that only counts days: 0 for January 1, 1970. */
function dayOf(d: Date): number {
  return Math.round(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / (24 * 60 * 60 * 1000));
}

/** A note's when: the clock today, "Yesterday", else "Oct 3" this year and "Oct 3, 2025" before it. */
export function rowWhen(ms: number, now: number = Date.now(), locale?: string): string {
  const d = new Date(ms);
  const n = new Date(now);
  const days = dayOf(d) - dayOf(n);
  if (days === 0) return d.toLocaleTimeString(locale, { hour: "numeric", minute: "2-digit", hour12: true });
  if (days === -1) return "Yesterday";
  return d.toLocaleDateString(locale, d.getFullYear() === n.getFullYear() ? { month: "short", day: "numeric" } : { month: "short", day: "numeric", year: "numeric" });
}
