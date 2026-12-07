// Who else is in a note, and where their cursor is. Replaces loro-codemirror's ephemeral plugin,
// keeping its store keys and value shape, with two differences:
// - A cursor is stored as the character it follows, the way an editor's own caret behaves: text
//   someone types where your cursor sits goes after it on their screen, as it does on yours.
//   (loro-codemirror stores the character after, so others saw your cursor pushed along.)
// - Other windows and devices signed in as you aren't shown; only other people.
import { EditorSelection, StateEffect, type Extension } from "@codemirror/state";
import { Direction, EditorView, RectangleMarker, ViewPlugin, layer, type LayerMarker, type ViewUpdate } from "@codemirror/view";
import { Cursor, type EphemeralStore, type LoroDoc, type LoroText } from "loro-crdt";

export type PresenceUser = { id: string; name: string; colorClassName: string };
type CursorState = { anchor: Uint8Array; head?: Uint8Array };

export const userKey = (doc: LoroDoc) => `${doc.peerIdStr}-cm-user`;
export const cursorKey = (doc: LoroDoc) => `${doc.peerIdStr}-cm-cursor`;

/** The cursor at `pos`, as the character before it (or, at the very start, the first one). */
function encode(text: LoroText, pos: number, doc: string): Uint8Array | undefined {
  if (pos === 0) return text.getCursor(0, -1)?.encode();
  // Step back over a whole emoji (two UTF-16 units), never into the middle of one.
  const prev = pos >= 2 && /[\uDC00-\uDFFF]/.test(doc[pos - 1]) ? pos - 2 : pos - 1;
  return text.getCursor(prev, 1)?.encode();
}

/** Where an encoded cursor is now in `doc`: just after its character, or where that character was. */
function decode(loro: LoroDoc, bytes: Uint8Array, doc: string): number | null {
  try {
    const at = loro.getCursorPos(Cursor.decode(bytes));
    if (!at) return null;
    const { offset, side } = at;
    if (side <= 0) return offset;
    const code = doc.codePointAt(offset) ?? 0;
    return offset + (code > 0xffff ? 2 : 1);
  } catch {
    return null; // A cursor in text this device hasn't received yet.
  }
}

/** Other people's cursors, by Loro peer. Skips this window and every session of `me`. */
export function others(store: EphemeralStore, doc: LoroDoc, me: string) {
  const states = store.getAllStates() as Record<string, unknown>;
  const out: { peer: string; user: PresenceUser; cursor?: CursorState }[] = [];
  for (const [key, value] of Object.entries(states)) {
    if (!key.endsWith("-cm-user") || !value) continue;
    const peer = key.slice(0, -"-cm-user".length);
    const user = value as PresenceUser;
    if (peer === doc.peerIdStr || user.id === me) continue;
    out.push({ peer, user, cursor: states[`${peer}-cm-cursor`] as CursorState | undefined });
  }
  return out;
}

const refresh = StateEffect.define<null>();

class CursorMarker implements LayerMarker {
  constructor(
    readonly left: number,
    readonly top: number,
    readonly height: number,
    readonly name: string,
    readonly color: string,
  ) {}
  draw() {
    const el = document.createElement("div");
    this.update(el);
    return el;
  }
  update(el: HTMLElement) {
    el.className = `loro-cursor ${this.color}`;
    el.style.left = `${this.left}px`;
    el.style.top = `${this.top}px`;
    el.style.height = `${this.height}px`;
    el.style.setProperty("--name", JSON.stringify(this.name));
    return true;
  }
  eq(o: CursorMarker) {
    return o.left === this.left && o.top === this.top && o.height === this.height && o.name === this.name && o.color === this.color;
  }
}

export function presence(doc: LoroDoc, store: EphemeralStore, user: PresenceUser, getText: (d: LoroDoc) => LoroText): Extension {
  /** Each other person's selection in the current text. */
  const ranges = (view: EditorView) => {
    const text = view.state.doc.toString();
    const len = view.state.doc.length;
    const clamp = (n: number) => Math.max(0, Math.min(len, n));
    return others(store, doc, user.id).flatMap(({ user, cursor }) => {
      if (!cursor?.anchor) return [];
      const anchor = decode(doc, cursor.anchor, text);
      if (anchor === null) return [];
      const head = cursor.head ? (decode(doc, cursor.head, text) ?? anchor) : anchor;
      return [{ user, anchor: clamp(anchor), head: clamp(head) }];
    });
  };
  const changed = (u: ViewUpdate) => u.docChanged || u.viewportChanged || u.transactions.some((t) => t.effects.some((e) => e.is(refresh)));

  const cursors = layer({
    above: true,
    class: "loro-cursor-layer",
    update: changed,
    markers(view) {
      const rect = view.scrollDOM.getBoundingClientRect();
      const left = (view.textDirection === Direction.LTR ? rect.left : rect.right - view.scrollDOM.clientWidth) - view.scrollDOM.scrollLeft;
      const top = rect.top - view.scrollDOM.scrollTop;
      return ranges(view).flatMap(({ user, head }) => {
        const at = view.coordsAtPos(head, 1);
        return at ? [new CursorMarker(at.left - left, at.top - top, at.bottom - at.top, user.name, user.colorClassName)] : [];
      });
    },
  });

  const selections = layer({
    above: false,
    class: "loro-selection-layer",
    update: changed,
    markers: (view) =>
      ranges(view)
        .filter((r) => r.anchor !== r.head)
        .flatMap((r) => RectangleMarker.forRange(view, `loro-selection ${r.user.colorClassName}`, EditorSelection.range(r.anchor, r.head))),
  });

  const publish = ViewPlugin.fromClass(
    class {
      off: () => void;
      timer: ReturnType<typeof setTimeout> | undefined;
      constructor(readonly view: EditorView) {
        this.off = store.subscribe((e) => {
          if (e.by !== "local") setTimeout(() => view.dispatch({ effects: refresh.of(null) }));
        });
      }
      update(u: ViewUpdate) {
        if (!u.selectionSet && !u.focusChanged && !u.docChanged) return;
        // One cursor update a frame: presence keeps only the first of two in the same millisecond,
        // which would leave others seeing your cursor where it was.
        this.timer ??= setTimeout(() => {
          this.timer = undefined;
          this.send();
        }, 16);
      }
      send() {
        const view = this.view;
        if (!view.hasFocus || doc.isDetached()) {
          store.delete(cursorKey(doc));
          return;
        }
        // Who this is goes out first, so others know whose cursor it is before it arrives.
        if (store.get(userKey(doc)) === undefined) store.set(userKey(doc), user);
        const text = getText(doc);
        const str = view.state.doc.toString();
        const { anchor, head } = view.state.selection.main;
        const a = encode(text, anchor, str);
        if (!a) return;
        const h = head !== anchor ? encode(text, head, str) : undefined;
        store.set(cursorKey(doc), h ? { anchor: a, head: h } : { anchor: a });
      }
      destroy() {
        clearTimeout(this.timer);
        this.off();
        store.delete(cursorKey(doc));
        store.delete(userKey(doc));
      }
    },
  );

  return [cursors, selections, publish];
}
