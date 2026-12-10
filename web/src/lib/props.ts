// A note's type and property values live in the Loro doc's root map "props": `type` holds the type's
// id and `p.<property id>` each value. A value cleared is a deleted key. Writes carry the origin
// "props" so the note's undo history (which excludes it) never undoes them.
import type { LoroDoc } from "loro-crdt";

export type PropValue = string | number | string[];
export interface NoteProps {
  type_id: string | null;
  values: Record<string, PropValue>;
}
export const PROPS_ORIGIN = "props";

/** Reading never creates the map: asking for a root container that isn't there would register it in the doc. */
export function readProps(doc: LoroDoc): NoteProps {
  const out: NoteProps = { type_id: null, values: {} };
  if (!("props" in (doc.getShallowValue() as Record<string, unknown>))) return out;
  const raw = doc.getMap("props").toJSON() as Record<string, unknown>;
  if (typeof raw.type === "string") out.type_id = raw.type;
  for (const [k, v] of Object.entries(raw)) {
    if (!k.startsWith("p.")) continue;
    if (typeof v === "string" || (typeof v === "number" && Number.isFinite(v)) || (Array.isArray(v) && v.every((x) => typeof x === "string"))) {
      out.values[k.slice(2)] = v as PropValue;
    }
  }
  return out;
}

const same = (a: unknown, b: unknown) => JSON.stringify(a) === JSON.stringify(b);

/** Sets or clears (`undefined`) one value; nothing is written when it's already so. */
export function setValue(doc: LoroDoc, id: string, value: PropValue | undefined) {
  const key = `p.${id}`;
  const cur = readProps(doc).values[id];
  if (same(cur, value) || (cur === undefined && value === undefined)) return;
  const map = doc.getMap("props");
  if (value === undefined) map.delete(key);
  else map.set(key, value);
  doc.commit({ origin: PROPS_ORIGIN });
}

/** Sets or removes the note's type. The values stay in the note either way. */
export function setType(doc: LoroDoc, id: string | null) {
  if (readProps(doc).type_id === id) return;
  const map = doc.getMap("props");
  if (id === null) map.delete("type");
  else map.set("type", id);
  doc.commit({ origin: PROPS_ORIGIN });
}
