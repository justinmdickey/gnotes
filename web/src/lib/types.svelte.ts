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

export const KIND_ICON = { text: "kind_text", number: "kind_number", date: "calendar", choice: "kind_choice", rating: "star", link: "link" } as const;
export const KIND_LABEL: Record<PropKind, string> = { text: "Text", number: "Number", date: "Date", choice: "Choice", rating: "Rating", link: "Link to a note" };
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
