// Note types: fetched at start and when the server says they changed, kept on the device with the tree.
import { api, type NoteType, type PropDef, type PropKind } from "./api";
import { cache } from "./offline";

export const typesState = $state({ list: [] as NoteType[], loaded: false });

export const typeById = (id: string | null | undefined) => (id ? typesState.list.find((t) => t.id === id) : undefined);
/** Live types you own, in the order you set. */
export const myTypes = () => typesState.list.filter((t) => t.mine && !t.deleted).sort((a, b) => a.position - b.position || a.name.localeCompare(b.name));

let inflight: Promise<void> | null = null;
let again = false;

export function refreshTypes(): Promise<void> {
  if (inflight) {
    again = true;
    return inflight;
  }
  inflight = api
    .types()
    .then((list) => {
      typesState.list = list;
      typesState.loaded = true;
      void cache.saveTypes($state.snapshot(list));
    })
    .catch((e) => console.warn("types refresh failed", e))
    .finally(() => {
      inflight = null;
      if (again) {
        again = false;
        void refreshTypes();
      }
    });
  return inflight;
}

export function loadSavedTypes() {
  void cache.types().then((t) => {
    if (t && !typesState.list.length) typesState.list = t;
  });
}

export const KIND_ICON = { text: "kind_text", number: "kind_number", date: "calendar", daterange: "kind_daterange", choice: "kind_choice", rating: "star", link: "link" } as const;
export const KIND_LABEL: Record<PropKind, string> = { text: "Text", number: "Number", date: "Date", choice: "Choice", rating: "Rating", link: "Link to a note", daterange: "Date range" };
export const TYPE_ICONS = ["note", "book", "recipe", "car", "plant", "person_type", "place", "project", "money", "health", "home", "star"] as const;
/** The server's icon names; `person` there is `person_type` here (the other is a filled avatar). */
export const typeIcon = (name: string) => (name === "person" ? "person_type" : (TYPE_ICONS as readonly string[]).includes(name) ? name : "note") as (typeof TYPE_ICONS)[number];
export const serverIcon = (name: string) => (name === "person_type" ? "person" : name);

/** "Time · Serves · Source": a type's property names, for a picker's second line. */
export const propSummary = (t: NoteType) => t.properties.map((p) => p.name).join(" · ");

export function formatNumber(n: number, p: PropDef): string {
  const s = new Intl.NumberFormat(undefined, { maximumFractionDigits: 6 }).format(n);
  if (!p.unit) return s;
  return p.unit_before ? `${p.unit}${s}` : `${s} ${p.unit}`;
}

export function formatDate(iso: string): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
  if (!m) return iso;
  const d = new Date(+m[1], +m[2] - 1, +m[3]);
  return d.toLocaleDateString(undefined, { month: "short", day: "numeric", year: "numeric" });
}

/**
 * A date range's value as `[start, end]`, an end left open as null; null when it holds neither. A note's own value is a
 * list of two strings; a view's row (and the agent API) says `{ start, end }`.
 */
export function rangeEnds(v: unknown): [string | null, string | null] | null {
  let a: unknown, b: unknown;
  if (Array.isArray(v) && v.length === 2) [a, b] = v;
  else if (v && typeof v === "object" && !Array.isArray(v)) ({ start: a, end: b } = v as { start?: unknown; end?: unknown });
  else return null;
  const s = (x: unknown) => (typeof x === "string" && x ? x : null);
  return s(a) || s(b) ? [s(a), s(b)] : null;
}

/** A day as "Dec 3", with the year when it isn't this one. */
export function shortDate(iso: string): string {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
  if (!m) return iso;
  const d = new Date(+m[1], +m[2] - 1, +m[3]);
  return d.toLocaleDateString(undefined, d.getFullYear() === new Date().getFullYear() ? { month: "short", day: "numeric" } : { month: "short", day: "numeric", year: "numeric" });
}

/** "Dec 3 → Dec 12", "Started Dec 3" (still going), "Finished Dec 12"; null when empty. */
export function formatRange(v: unknown): string | null {
  const r = rangeEnds(v);
  if (!r) return null;
  const [a, b] = r;
  if (a && b) return `${shortDate(a)} \u2192 ${shortDate(b)}`;
  return a ? `Started ${shortDate(a)}` : `Finished ${shortDate(b!)}`;
}
