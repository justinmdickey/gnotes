// The property grid of a typed note: one block widget right under the first line (the title). Its
// content comes from the editor's reactive props state, not from the text, so typing never rebuilds it.
import { type Extension, type EditorState, StateEffect, StateField } from "@codemirror/state";
import { Decoration, EditorView, WidgetType } from "@codemirror/view";
import { mount, unmount, type Component } from "svelte";

/** Whether the note has a type, so the grid is drawn at all. */
export const showGrid = StateEffect.define<boolean>();

class GridWidget extends WidgetType {
  private app?: Record<string, unknown>;
  constructor(
    private readonly component: Component<any>,
    private readonly props: Record<string, unknown>,
  ) {
    super();
  }
  eq() {
    return true;
  }
  toDOM() {
    const el = document.createElement("div");
    el.className = "cm-propgrid";
    this.app = mount(this.component, { target: el, props: this.props });
    return el;
  }
  destroy() {
    if (this.app) void unmount(this.app);
    this.app = undefined;
  }
  ignoreEvent() {
    return true;
  }
}

export function propGrid(component: Component<any>, props: Record<string, unknown>): Extension {
  const place = (state: EditorState) => Decoration.set([Decoration.widget({ widget: new GridWidget(component, props), block: true, side: 1 }).range(state.doc.line(1).to)]);
  const field = StateField.define<{ on: boolean; decos: ReturnType<typeof place> }>({
    create: () => ({ on: false, decos: Decoration.none }),
    update(v, tr) {
      let on = v.on;
      for (const e of tr.effects) if (e.is(showGrid)) on = e.value;
      if (on === v.on && !(on && tr.docChanged)) return v;
      return { on, decos: on ? place(tr.state) : Decoration.none };
    },
    provide: (f) => EditorView.decorations.from(f, (v) => v.decos),
  });
  return field;
}
