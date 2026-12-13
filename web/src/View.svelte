<script lang="ts">
  import { untrack } from "svelte";
  import { api, ApiError, type PropDef, type ViewCond, type ViewLayout, type ViewQuery, type ViewRow, type ViewRun } from "./lib/api";
  import Board from "./Board.svelte";
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import Menu, { type MenuItem } from "./lib/Menu.svelte";
  import StatusPage from "./lib/StatusPage.svelte";
  import LinkPicker from "./LinkPicker.svelte";
  import { app, composeNote, goBack, navigate, pathOf } from "./lib/store.svelte";
  import { formatDate, formatNumber, formatRange, KIND_ICON, myTypes, typeById, typeIcon, typesState } from "./lib/types.svelte";
  import { media, scrollEdge, toast } from "./lib/ui.svelte";
  import { refreshViews, viewsState } from "./lib/views.svelte";
  import { unreachable } from "./lib/offline";

  const id = $derived(app.view.kind === "view" ? app.view.id : "");
  const saved = $derived(viewsState.list.find((v) => v.id === id));

  // The view being worked on: what's saved, plus whatever has been changed here and not saved yet.
  let query = $state<ViewQuery | null>(null);
  let layout = $state<ViewLayout | null>(null);
  let initFor = "";
  const clone = <T,>(v: T): T => JSON.parse(JSON.stringify(v));
  // The server hands objects back with their keys in another order, so compare with keys sorted.
  const canon = (v: unknown): string => (Array.isArray(v) ? `[${v.map(canon).join(",")}]` : v && typeof v === "object" ? `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${canon((v as Record<string, unknown>)[k])}`).join(",")}}` : JSON.stringify(v));
  const same = (a: unknown, b: unknown) => canon(a) === canon(b);
  /** The columns a new view over `type` starts with: every property in order, then tags. */
  const defaultLayout = (typeId: string): ViewLayout => ({ kind: "table", columns: [...(typeById(typeId)?.properties.map((p) => p.id) ?? []).slice(0, 11), "tags"] });

  const edited = $derived(!!saved && !!query && !!layout && !same([query, layout], [saved.query, saved.layout]));

  $effect(() => {
    const i = id;
    const s = saved;
    const loaded = typesState.loaded;
    untrack(() => {
      if (i === "new") {
        if (initFor === "new" || !loaded) return;
        const first = myTypes()[0] ?? typesState.list.find((t) => !t.deleted);
        if (!first) return;
        query = { type_id: first.id, where: [], sort: [] };
        layout = defaultLayout(first.id);
        initFor = "new";
      } else if (s && (initFor !== i || !edited)) {
        query = clone(s.query);
        layout = clone(s.layout);
        initFor = i;
      }
    });
  });
  // Leaving for another view starts it from scratch.
  $effect(() => {
    if (id !== initFor && initFor !== "") {
      untrack(() => {
        result = null;
        rows = [];
      });
    }
  });

  const type = $derived(query ? typeById(query.type_id) : undefined);
  const missing = $derived(id !== "new" && viewsState.loaded && !saved);
  const name = $derived(id === "new" ? "New View" : (saved?.name ?? ""));

  // Table and Board: the other half is kept while you look at the first.
  let lastColumns: string[] | null = null;
  const choiceProps = $derived((type?.properties ?? []).filter((p) => p.kind === "choice"));
  const board = $derived(layout?.kind === "board");
  const groupProp = $derived(board ? choiceProps.find((p) => p.id === layout?.group_by) : undefined);
  /** The properties on each card: what the view says, else the first two that aren't the group. */
  const cardProps = $derived(
    !groupProp || !type ? [] : layout?.card?.length ? layout.card.map((c) => type.properties.find((p) => p.id === c)).filter((p): p is PropDef => !!p) : type.properties.filter((p) => p.id !== groupProp.id).slice(0, 2),
  );
  function setKind(kind: "table" | "board") {
    if (!layout || !query || layout.kind === kind) return;
    if (kind === "board") {
      const g = choiceProps[0];
      if (!g) return;
      lastColumns = layout.columns;
      layout = { kind: "board", columns: [], group_by: g.id };
    } else {
      layout = { kind: "table", columns: lastColumns ?? defaultLayout(query.type_id).columns };
    }
  }
  const groupItems = $derived<MenuItem[]>(choiceProps.map((p) => ({ label: p.name, checked: p.id === layout?.group_by, onselect: () => layout && (layout = { ...layout, group_by: p.id }) })));


  // The result: a page of rows at a time.
  let result = $state<ViewRun | null>(null);
  let rows = $state<ViewRun["rows"]>([]);
  let stale = $state(false);
  let loading = $state(false);
  let ticket = 0;

  async function load(more = false) {
    const q = query;
    if (!q || !typesState.loaded) return;
    const mine = ++ticket;
    loading = true;
    try {
      const offset = more ? rows.length : 0;
      const limit = more ? 200 : Math.min(500, Math.max(layout?.kind === "board" ? 500 : 200, rows.length));
      const r = await api.runQuery(clone(q), limit, offset);
      if (mine !== ticket) return;
      result = r;
      rows = more ? [...rows, ...r.rows] : r.rows;
      stale = false;
    } catch (e) {
      if (mine !== ticket) return;
      if (e instanceof ApiError && e.status === 400) {
        toast(e.message);
      } else if (unreachable(e) || app.status !== "online") {
        stale = true;
      } else {
        toast(e instanceof Error ? e.message : "Couldn't run the view");
      }
    } finally {
      if (mine === ticket) loading = false;
    }
  }

  // Every change to the question runs it at once.
  $effect(() => {
    const key = JSON.stringify(query);
    // A board shows up to 500 rows at once, a table 200.
    void layout?.kind;
    untrack(() => {
      if (key !== "null") void load();
    });
  });
  // Changes made elsewhere (another note's values, the tree, the views) refetch, debounced by a second.
  let timer: ReturnType<typeof setTimeout> | undefined;
  let first = true;
  $effect(() => {
    void app.propsTick;
    void app.tree;
    void viewsState.list;
    void typesState.list;
    if (first) return void (first = false);
    clearTimeout(timer);
    timer = setTimeout(() => untrack(() => void load()), 1000);
    return () => clearTimeout(timer);
  });
  $effect(() => {
    if (app.status === "online" && stale) untrack(() => void load());
  });

  // ---- fields, operators, wording -------------------------------------------------------------
  type Kind = "text" | "number" | "rating" | "date" | "choice" | "link" | "title" | "tag" | "notebook" | "updated" | "pinned";
  interface Field {
    id: string;
    name: string;
    kind: Kind;
    prop?: PropDef;
  }
  const BUILTIN: Field[] = [
    { id: "title", name: "Title", kind: "title" },
    { id: "tag", name: "Tag", kind: "tag" },
    { id: "notebook", name: "Notebook", kind: "notebook" },
    { id: "updated", name: "Edited", kind: "updated" },
    { id: "pinned", name: "Pinned", kind: "pinned" },
  ];
  // A date range is two dates to a view: its start (the property's id) and its finish (`<id>.end`).
  const fields = $derived<Field[]>([
    ...(type?.properties ?? []).flatMap((p): Field[] =>
      p.kind === "daterange"
        ? [
            { id: p.id, name: `${p.name} (start)`, kind: "date", prop: p },
            { id: `${p.id}.end`, name: `${p.name} (end)`, kind: "date", prop: p },
          ]
        : [{ id: p.id, name: p.name, kind: p.kind as Kind, prop: p }],
    ),
    ...BUILTIN,
  ]);
  const fieldOf = (fid: string) => fields.find((f) => f.id === fid);

  const WORDS: Record<string, string> = {
    lt: "is under",
    gt: "is over",
    lte: "is at most",
    gte: "is at least",
    eq: "is",
    is: "is",
    is_not: "is not",
    contains: "contains",
    before: "is before",
    after: "is after",
    empty: "is empty",
    not_empty: "is not empty",
    in: "is in",
  };
  const OPS: Record<Kind, string[]> = {
    text: ["contains", "is", "empty", "not_empty"],
    title: ["contains", "is", "empty", "not_empty"],
    number: ["eq", "lt", "lte", "gt", "gte", "empty", "not_empty"],
    rating: ["eq", "lt", "lte", "gt", "gte", "empty", "not_empty"],
    date: ["is", "before", "after", "empty", "not_empty"],
    updated: ["is", "before", "after"],
    choice: ["is", "is_not", "empty", "not_empty"],
    link: ["is", "empty", "not_empty"],
    tag: ["is"],
    notebook: ["in"],
    pinned: ["is"],
  };
  const needsValue = (op: string) => op !== "empty" && op !== "not_empty";

  function shortDate(iso: string) {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
    if (!m) return iso;
    const d = new Date(+m[1], +m[2] - 1, +m[3]);
    return d.toLocaleDateString(undefined, d.getFullYear() === new Date().getFullYear() ? { month: "short", day: "numeric" } : { month: "short", day: "numeric", year: "numeric" });
  }

  function relativeDate(v: string) {
    if (v === "today") return "today";
    const m = /^today([+-])(\d+)$/.exec(v);
    if (!m) return formatDate(v);
    return m[1] === "+" ? `${m[2]} days from now` : `${m[2]} days ago`;
  }

  function valueText(f: Field, c: ViewCond): string {
    const v = c.value;
    if (v === undefined) return "";
    switch (f.kind) {
      case "number":
        return typeof v === "number" ? formatNumber(v, f.prop!) : String(v);
      case "rating":
        return `${v} ${v === 1 ? "star" : "stars"}`;
      case "date":
      case "updated":
        return relativeDate(String(v));
      case "choice": {
        const ids = Array.isArray(v) ? v : [v];
        return ids.map((o) => f.prop?.options?.find((x) => x.id === o)?.label ?? "Unknown").join(" or ");
      }
      case "link":
        return result?.links[String(v)] || app.tree.notes.find((n) => n.id === v)?.title || "a note";
      case "tag":
        return `#${v}`;
      case "notebook":
        return app.tree.notebooks.find((n) => n.id === v)?.name ?? "a notebook";
      case "pinned":
        return v === true ? "pinned" : "not pinned";
      default:
        return String(v);
    }
  }

  const SORTS = {
    title: ["A to Z", "Z to A"],
    updated: ["Oldest first", "Newest first"],
    number: ["Lowest first", "Highest first"],
    rating: ["Lowest first", "Highest first"],
    date: ["Oldest first", "Newest first"],
    text: ["A to Z", "Z to A"],
    choice: ["Option order", "Reverse order"],
  } as const;
  const sortable = $derived(fields.filter((f) => f.kind in SORTS));
  const sortWord = (f: Field, dir: "asc" | "desc") => SORTS[f.kind as keyof typeof SORTS][dir === "asc" ? 0 : 1];
  const sortLabel = $derived.by(() => {
    const s = query?.sort[0];
    const f = s && fieldOf(s.field);
    return f && s ? `${f.name}, ${sortWord(f, s.dir)}` : "Newest edit first";
  });
  const sortItems = $derived<MenuItem[]>([
    { label: "Newest edit first", checked: !query?.sort.length, onselect: () => query && (query.sort = []) },
    ...sortable.flatMap((f) =>
      (["asc", "desc"] as const).map((dir) => ({
        label: `${f.name}: ${sortWord(f, dir)}`,
        checked: query?.sort[0]?.field === f.id && query.sort[0].dir === dir,
        onselect: () => query && (query.sort = [{ field: f.id, dir }]),
      })),
    ),
  ]);

  // ---- type and filter chips ------------------------------------------------------------------
  const typeItems = $derived<MenuItem[]>(
    typesState.list
      .filter((t) => !t.deleted)
      .map((t) => ({ label: t.mine ? t.name : `${t.name} (${t.owner})`, checked: t.id === query?.type_id, onselect: () => changeType(t.id) })),
  );

  function changeType(tid: string) {
    if (!query || query.type_id === tid) return;
    const props = new Set(typeById(tid)?.properties.map((p) => p.id));
    const ok = (f: string) => BUILTIN.some((b) => b.id === f) || props.has(f.replace(/\.end$/, ""));
    query = { type_id: tid, where: query.where.filter((c) => ok(c.field)), sort: query.sort.filter((s) => ok(s.field)) };
    layout = defaultLayout(tid);
    lastColumns = null;
  }

  const addItems = $derived<MenuItem[]>(fields.map((f) => ({ label: f.name, icon: f.prop ? KIND_ICON[f.prop.kind] : undefined, onselect: () => openEditor(null, f.id) })));

  function removeCond(i: number) {
    if (query) query.where = query.where.filter((_, j) => j !== i);
  }

  // The editor for one condition: a new one on `field`, or the one at index `at`.
  let editing = $state<{ at: number | null; field: string; op: string; value: ViewCond["value"]; mode: "on" | "today" | "days"; days: number } | null>(null);
  let picking = $state(false);
  let allTags = $state<string[]>([]);

  function openEditor(at: number | null, field: string) {
    const f = fieldOf(field);
    if (!f || !query) return;
    const c = at === null ? undefined : query.where[at];
    const op = c?.op ?? OPS[f.kind][0];
    let value = c?.value;
    let mode: "on" | "today" | "days" = "on";
    let days = 7;
    if (typeof value === "string" && (f.kind === "date" || f.kind === "updated")) {
      const m = /^today(?:([+-])(\d+))?$/.exec(value);
      if (m) {
        mode = m[1] ? "days" : "today";
        days = m[1] === "-" ? -Number(m[2]) : Number(m[2] ?? 0);
      }
    }
    if (value === undefined && at === null) {
      if (f.kind === "pinned") value = true;
      if (f.kind === "notebook") value = app.tree.notebooks.find((n) => n.role === "owner")?.id;
      if (f.kind === "date" || f.kind === "updated") value = "";
    }
    editing = { at, field, op, value, mode, days };
    if (f.kind === "tag") void api.tags().then((t) => (allTags = t.map((x) => x.tag)), () => {});
  }

  const editingField = $derived(editing ? fieldOf(editing.field) : undefined);

  function finishEditor() {
    const e = editing;
    const f = editingField;
    if (!e || !f || !query) return;
    const cond: ViewCond = { field: e.field, op: e.op };
    if (needsValue(e.op)) {
      let v = e.value;
      if (f.kind === "date" || f.kind === "updated") v = e.mode === "today" ? "today" : e.mode === "days" ? (e.days < 0 ? `today${e.days}` : `today+${e.days}`) : (v ?? "");
      if (f.kind === "number" || f.kind === "rating") v = Number(v);
      if (f.kind === "tag") v = String(v ?? "").trim().replace(/^#/, "").toLowerCase();
      if (v === undefined || v === "" || (typeof v === "number" && Number.isNaN(v))) return toast("Give the condition a value");
      cond.value = v;
    }
    const next = [...query.where];
    if (e.at === null) next.push(cond);
    else next[e.at] = cond;
    query.where = next;
    editing = null;
  }

  const choiceOn = (oid: string) => Array.isArray(editing?.value) ? editing.value.includes(oid) : editing?.value === oid;
  function toggleChoice(oid: string) {
    if (!editing) return;
    const cur = Array.isArray(editing.value) ? editing.value : typeof editing.value === "string" ? [editing.value] : [];
    const next = cur.includes(oid) ? cur.filter((x) => x !== oid) : [...cur, oid];
    editing.value = next.length === 1 ? next[0] : next;
  }

  // ---- saving ---------------------------------------------------------------------------------
  let naming = $state<null | "save" | "saveas" | "rename">(null);
  let nameDraft = $state("");
  let deleting = $state(false);
  let columnsOpen = $state(false);
  let busy = $state(false);

  function askName(kind: "save" | "saveas" | "rename") {
    naming = kind;
    nameDraft = kind === "rename" ? name : kind === "saveas" && saved ? `${saved.name} copy` : "";
  }

  async function saveView() {
    if (!query || !layout) return;
    if (!saved) return askName("save");
    busy = true;
    try {
      await api.updateView(saved.id, { query: clone(query), layout: clone(layout) });
      await refreshViews();
      toast("View saved");
    } catch (e) {
      toast(e instanceof Error ? e.message : "Couldn't save the view");
    } finally {
      busy = false;
    }
  }

  async function submitName(e: Event) {
    e.preventDefault();
    const nm = nameDraft.trim();
    const kind = naming;
    if (!nm || !kind || !query || !layout) return;
    busy = true;
    try {
      if (kind === "rename" && saved) {
        await api.updateView(saved.id, { name: nm });
        await refreshViews();
      } else {
        const v = await api.createView({ name: nm, query: clone(query), layout: clone(layout) });
        await refreshViews();
        naming = null;
        initFor = v.id;
        navigate({ kind: "view", id: v.id }, null, true);
        toast("View saved");
      }
      naming = null;
    } catch (err) {
      toast(err instanceof Error ? err.message : "Couldn't save the view");
    } finally {
      busy = false;
    }
  }

  async function deleteView() {
    if (!saved) return;
    deleting = false;
    try {
      await api.deleteView(saved.id);
      await refreshViews();
      navigate({ kind: "root" });
    } catch (e) {
      toast(e instanceof Error ? e.message : "Couldn't delete the view");
    }
  }

  const menuItems = $derived<MenuItem[]>([
    ...(saved ? [{ label: "Rename", icon: "rename" as const, onselect: () => askName("rename") }] : []),
    { label: "Columns…", icon: "table" as const, onselect: () => (columnsOpen = true) },
    ...(saved ? [{ label: "Delete View", icon: "trash" as const, destructive: true, onselect: () => (deleting = true) }] : []),
  ]);

  // ---- columns --------------------------------------------------------------------------------
  const allColumns = $derived<{ id: string; name: string }[]>([...(type?.properties ?? []).map((p) => ({ id: p.id, name: p.name })), { id: "tags", name: "Tags" }, { id: "notebook", name: "Notebook" }, { id: "updated", name: "Edited" }]);
  function toggleColumn(cid: string) {
    if (!layout) return;
    const on = layout.columns.includes(cid);
    if (!on && layout.columns.length >= 12) return toast("A table has at most 12 columns");
    layout.columns = allColumns.map((c) => c.id).filter((x) => (x === cid ? !on : layout!.columns.includes(x)));
  }
  const chosen = $derived((layout?.columns ?? []).map((cid) => allColumns.find((c) => c.id === cid)).filter((c): c is { id: string; name: string } => !!c));
  // A Tags column with no tags in any row is only a blank strip.
  const columns = $derived(chosen.filter((c) => c.id !== "tags" || anyTags));
  const propOf = (cid: string) => type?.properties.find((p) => p.id === cid);

  // ---- the table ------------------------------------------------------------------------------
  const noun = (n: number) => { const w = (type?.name ?? "note").toLowerCase(); return n === 1 ? w : `${w}s`; };
  const count = $derived(result ? (result.total === result.type_total ? `${result.total} ${noun(result.total)}` : `${result.total} of ${result.type_total} ${noun(result.type_total)}`) : "");
  const anyTags = $derived(rows.some((r) => r.tags.length > 0));
  const filtered = $derived(!!result && result.type_total > 0 && result.total === 0);
  let compact = $state(false);

  function stars(n: number) {
    return "★".repeat(Math.max(0, Math.min(5, Math.round(n))));
  }

  /** New <type> goes where the view says: its notebook condition, else the one notebook that starts notes with this type, else the top. */
  function makeNote(option?: string | null) {
    if (!type?.mine || !query) return;
    const cond = query.where.find((c) => c.field === "notebook" && typeof c.value === "string");
    const own = app.tree.notebooks.filter((n) => n.role === "owner" && n.default_type_id === type.id);
    const notebook = cond ? (cond.value as string) : own.length === 1 ? own[0].id : null;
    if (option && groupProp) return void makeIn(notebook, type.id, groupProp.id, option);
    void composeNote(app.view, null, { notebook, type: type.id });
  }

  /** A note made from a board column: typed, with the column's option set, over REST (boards need a connection). */
  async function makeIn(notebook: string | null, typeId: string, prop: string, option: string) {
    if (app.status !== "online") return toast("Needs a connection");
    const noteId = crypto.randomUUID();
    try {
      await api.createNote(notebook, noteId);
      await api.patchProps(noteId, { type: typeId, properties: { [prop]: option } });
    } catch (e) {
      return toast(e instanceof Error ? e.message : "Couldn't make the note");
    }
    app.freshNote = noteId;
    navigate(app.view, noteId);
  }

  /** You can move a card when you can edit its note: one you own or can edit. */
  function canMove(r: ViewRow) {
    if (app.status !== "online") return false;
    // The tree knows your role on every note you can see, whether it sits in a notebook or was shared on its own.
    const role = app.tree.notes.find((n) => n.id === r.id)?.role ?? (r.notebook_id ? app.tree.notebooks.find((n) => n.id === r.notebook_id)?.role : undefined);
    return role === "owner" || role === "editor";
  }

  /** Sets the group property; the card moves at once and snaps back if the write fails. */
  async function moveCard(r: ViewRow, option: string | null) {
    const g = groupProp?.id;
    if (!g) return;
    const before = rows;
    rows = rows.map((x) => {
      if (x.id !== r.id) return x;
      const props = { ...x.props };
      if (option === null) delete props[g];
      else props[g] = option;
      return { ...x, props };
    });
    try {
      await api.patchProps(r.id, { properties: { [g]: option } });
      void load();
    } catch (e) {
      rows = before;
      toast(e instanceof ApiError && e.status !== 0 ? e.message : "Couldn't move the card");
    }
  }

  function open(noteId: string) {
    navigate(app.view, noteId);
  }

  const reduceCond = (c: ViewCond) => c;
</script>

<section>
  <header class="headerbar">
    <button class="flat icon circular back-icon phone-only" title="Back to Notes" aria-label="Back to Notes" onclick={goBack}>
      <Icon name="back" />
    </button>
    <div class="title" class:shown={compact} aria-hidden={!compact}>
      <strong>{name}</strong>
    </div>
    <div class="actions">
      {#if query}
        <div class="seg" role="group" aria-label="Layout">
          <button class:on={!board} aria-pressed={!board} onclick={() => setKind("table")}>Table</button>
          <button class:on={board} aria-pressed={board} disabled={!choiceProps.length} title={choiceProps.length ? undefined : "Add a Choice property to use a board"} onclick={() => setKind("board")}>Board</button>
        </div>
      {/if}
      {#if type?.mine}
        <button class="suggested icon new" title="New {type.name}" aria-label="New {type.name}" onclick={() => makeNote()}><Icon name="compose" /></button>
      {/if}
      <Menu label="View menu" items={menuItems} class="flat icon circular" />
    </div>
  </header>

  <div class="scroll" use:scrollEdge onscroll={(e) => (compact = e.currentTarget.scrollTop > 56)}>
    {#if missing}
      <StatusPage icon="table" title="No Such View" description="It may have been deleted on another device." tone="neutral" fill>
        <button class="pill" onclick={() => navigate({ kind: "root" })}>Back to Notes</button>
      </StatusPage>
    {:else if !query}
      {#if id === "new" && typesState.loaded && !typesState.list.some((t) => !t.deleted)}
        <StatusPage icon="table" title="Make a Type First" description="A view lists the notes of one type, like Recipe or Book. Add a type from a note's Type menu." tone="neutral" fill />
      {/if}
    {:else}
      <div class="hero">
        <span class="crumb dim">Views</span>
        <h1>{name}</h1>
        <span class="dim count">{count || " "}</span>
      </div>

      <div class="filterbar" role="group" aria-label="Filters">
        <Menu label="Type" items={typeItems} class="chip">
          {#snippet trigger()}{#if type}<Icon name={typeIcon(type.icon)} size={14} />{/if}<span class="cl">Type is <b>{type?.name ?? "gone"}</b></span>{/snippet}
        </Menu>
        {#each query.where as c, i (i)}
          {@const f = fieldOf(c.field)}
          {#if f}
            <span class="chip">
              <button class="chip-main flat" onclick={() => openEditor(i, c.field)} aria-label="Change {f.name} condition">
                <span class="cl">{f.name} {WORDS[c.op] ?? c.op}{#if needsValue(c.op)}{" "}<b>{valueText(f, reduceCond(c))}</b>{/if}</span>
              </button>
              <button class="chip-x flat icon" aria-label="Remove {f.name} condition" title="Remove" onclick={() => removeCond(i)}><Icon name="close" size={12} /></button>
            </span>
          {/if}
        {/each}
        <Menu label="Add a filter" items={addItems} class="chip add">
          {#snippet trigger()}<Icon name="plus" size={12} /><span class="cl">Filter</span>{/snippet}
        </Menu>
        <span class="spacer"></span>
        {#if board && groupProp}
          <Menu label="Group by" items={groupItems} class="chip">
            {#snippet trigger()}<span class="cl">Group by: <b>{groupProp.name}</b></span>{/snippet}
          </Menu>
        {/if}
        <Menu label="Sort" items={sortItems} class="chip">
          {#snippet trigger()}<span class="cl">Sort: <b>{sortLabel}</b></span>{/snippet}
        </Menu>
      </div>
      {#if result?.ignored.length}
        <p class="note dim">{result.ignored.length === 1 ? "A property this view used was removed, so one condition or sort is skipped." : "Properties this view used were removed, so some conditions or sorts are skipped."}</p>
      {/if}

      <div class="statebar" class:empty={id !== "new" && !edited && !stale}>
        {#if id === "new"}
          <span class="state dim">Not saved yet</span>
          <button class="suggested" disabled={busy} onclick={() => askName("save")}>Save View</button>
        {:else if edited}
          <span class="state edited">Edited</span>
          <button disabled={busy} onclick={() => askName("saveas")}>Save as New…</button>
          <button class="suggested" disabled={busy} onclick={saveView}>Save View</button>
        {/if}
        {#if stale}<span class="dim offline">Offline, showing the last result</span>{/if}
      </div>

      {#if result === null}
        <div class="loading dim">{stale ? "Offline" : "Loading…"}</div>
      {:else if filtered || (result.total === 0 && result.type_total === 0)}
        <StatusPage icon="table" title="No Notes Match" description={result.type_total === 0 ? `You have no ${type?.name.toLowerCase() ?? ""} notes yet.` : undefined} tone="neutral">
          {#if query.where.length}<button class="pill" onclick={() => query && (query.where = [])}>Clear Filters</button>{/if}
        </StatusPage>
      {:else if board && groupProp && type}
        <div class:loading>
          <Board {type} group={groupProp} {cardProps} {rows} links={result.links} {canMove} onmove={moveCard} onnew={type.mine ? (o) => makeNote(o) : undefined} onopen={open} />
          {#if result.total > rows.length}
            <button class="flat more" onclick={() => load(true)}>Load More</button>
          {/if}
        </div>
      {:else if board}
        <StatusPage icon="table" title="Nothing to Group By" description="The property this board grouped by was removed." tone="neutral">
          <button class="pill" onclick={() => setKind("table")}>Show as a Table</button>
        </StatusPage>
      {:else}
        <div class="tablebox" class:loading>
          <!-- svelte-ignore a11y_no_redundant_roles -->
          <table role="table">
            <thead role="rowgroup">
              <tr role="row">
                <th role="columnheader" class="title-col">Title</th>
                {#each columns as c (c.id)}
                  {@const p = propOf(c.id)}
                  <th role="columnheader" class:num={p?.kind === "number" || p?.kind === "rating"}>{c.name}</th>
                {/each}
              </tr>
            </thead>
            <tbody role="rowgroup">
              {#each rows as r (r.id)}
                <tr role="row" tabindex="0" onclick={() => open(r.id)} onkeydown={(e) => e.key === "Enter" && open(r.id)}>
                  <td role="cell" class="title-col">{r.title || "New Note"}</td>
                  {#each columns as c (c.id)}
                    {@const p = propOf(c.id)}
                    {@const v = r.props[c.id]}
                    {#if c.id === "tags"}
                      <td role="cell" class="pills" data-label={c.name}>{#each r.tags as t (t)}<span class="tag">#{t}</span>{/each}</td>
                    {:else if c.id === "notebook"}
                      <td role="cell" class="dim meta" data-label={c.name}>{pathOf(r.notebook_id).join(" › ")}</td>
                    {:else if c.id === "updated"}
                      <td role="cell" class="dim meta" data-label={c.name}>{shortDate(new Date(r.updated_at).toLocaleDateString("en-CA"))}</td>
                    {:else if !p || v === undefined}
                      <td role="cell" class="empty"></td>
                    {:else if p.kind === "number"}
                      <td role="cell" class="num labelled" data-label={c.name}>{formatNumber(v as number, p)}</td>
                    {:else if p.kind === "rating"}
                      <td role="cell" class="num stars pills" data-label={c.name} aria-label="{v} of 5">{stars(v as number)}</td>
                    {:else if p.kind === "date"}
                      <td role="cell" class="meta" data-label={c.name}>{shortDate(v as string)}</td>
                    {:else if p.kind === "daterange"}
                      <td role="cell" class="meta" data-label={c.name}>{formatRange(v) ?? ""}</td>
                    {:else if p.kind === "choice"}
                      {@const o = p.options?.find((x) => x.id === v)}
                      <td role="cell" class="pills" data-label={c.name}>{#if o}<span class="status {o.style}">{o.label}</span>{/if}</td>
                    {:else if p.kind === "link"}
                      <td role="cell" class="meta" data-label={c.name}>{(Array.isArray(v) ? v : [v]).map((x) => result?.links[x as string] ?? "").filter(Boolean).join(", ")}</td>
                    {:else}
                      <td role="cell" class="meta" data-label={c.name}>{v}</td>
                    {/if}
                  {/each}
                </tr>
              {/each}
            </tbody>
          </table>
          {#if result.total > rows.length}
            <button class="flat more" onclick={() => load(true)}>Load More</button>
          {/if}
        </div>
      {/if}
    {/if}
  </div>
</section>

{#if editing && editingField}
  {@const f = editingField}
  <Dialog title="{f.name} condition" onclose={() => (editing = null)}>
    <form id="cond-form" class="cond" onsubmit={(e) => (e.preventDefault(), finishEditor())}>
      <label>
        <span class="dim">Condition</span>
        <select bind:value={editing.op} aria-label="Operator">
          {#each OPS[f.kind] as op (op)}<option value={op}>{WORDS[op]}</option>{/each}
        </select>
      </label>
      {#if needsValue(editing.op)}
        {#if f.kind === "text" || f.kind === "title"}
          <!-- svelte-ignore a11y_autofocus -->
          <input aria-label="Value" bind:value={editing.value} maxlength="500" autofocus />
        {:else if f.kind === "number" || f.kind === "rating"}
          <!-- svelte-ignore a11y_autofocus -->
          <input aria-label="Value" inputmode="decimal" bind:value={editing.value} autofocus />
        {:else if f.kind === "date" || f.kind === "updated"}
          <label>
            <span class="dim">When</span>
            <select bind:value={editing.mode} aria-label="Kind of date">
              <option value="on">A date</option>
              <option value="today">Today</option>
              <option value="days">Days from today</option>
            </select>
          </label>
          {#if editing.mode === "on"}
            <input type="date" aria-label="Date" bind:value={editing.value} />
          {:else if editing.mode === "days"}
            <input type="number" aria-label="Days from today (negative for days ago)" bind:value={editing.days} />
            <span class="dim hint">Negative for days ago.</span>
          {/if}
        {:else if f.kind === "choice"}
          <div class="choices" role="group" aria-label="Options">
            {#each f.prop?.options ?? [] as o (o.id)}
              <label class="check"><input type="checkbox" checked={choiceOn(o.id)} onchange={() => toggleChoice(o.id)} /> {o.label}</label>
            {/each}
          </div>
        {:else if f.kind === "link"}
          <button type="button" onclick={() => (picking = true)}>
            {typeof editing.value === "string" ? valueText(f, { field: f.id, op: "is", value: editing.value }) : "Choose a note…"}
          </button>
        {:else if f.kind === "tag"}
          <input aria-label="Tag" list="view-tags" placeholder="work" bind:value={editing.value} />
          <datalist id="view-tags">{#each allTags as t (t)}<option value={t}></option>{/each}</datalist>
        {:else if f.kind === "notebook"}
          <select bind:value={editing.value} aria-label="Notebook">
            {#each app.tree.notebooks as nb (nb.id)}<option value={nb.id}>{[...pathOf(nb.parent_id), nb.name].join(" › ")}</option>{/each}
          </select>
          <span class="dim hint">Includes the notebooks inside it.</span>
        {:else if f.kind === "pinned"}
          <select bind:value={editing.value} aria-label="Pinned">
            <option value={true}>Pinned</option>
            <option value={false}>Not pinned</option>
          </select>
        {/if}
      {/if}
    </form>
    {#snippet actions()}
      <button onclick={() => (editing = null)}>Cancel</button>
      <button class="suggested" type="submit" form="cond-form">{editing?.at === null ? "Add" : "Done"}</button>
    {/snippet}
  </Dialog>
{/if}

{#if picking && editing}
  <LinkPicker noteId="" propName={editingField?.name ?? ""} onpick={(nid) => editing && (editing.value = nid)} onclose={() => (picking = false)} />
{/if}

{#if naming}
  <Dialog title={naming === "rename" ? "Rename View" : naming === "saveas" ? "Save as New View" : "Save View"} onclose={() => (naming = null)}>
    <form id="name-view" onsubmit={submitName}>
      <!-- svelte-ignore a11y_autofocus -->
      <input bind:value={nameDraft} aria-label="View name" placeholder="Name" maxlength="60" autofocus />
    </form>
    {#snippet actions()}
      <button onclick={() => (naming = null)}>Cancel</button>
      <button class="suggested" type="submit" form="name-view" disabled={!nameDraft.trim() || busy}>{naming === "rename" ? "Rename" : "Save"}</button>
    {/snippet}
  </Dialog>
{/if}

{#if columnsOpen && layout}
  <Dialog title="Columns" onclose={() => (columnsOpen = false)}>
    <p class="dim hint">The title is always first.</p>
    <div class="choices" role="group" aria-label="Columns">
      {#each allColumns as c (c.id)}
        <label class="check"><input type="checkbox" checked={layout.columns.includes(c.id)} onchange={() => toggleColumn(c.id)} /> {c.name}</label>
      {/each}
    </div>
    {#snippet actions()}
      <button class="suggested" onclick={() => (columnsOpen = false)}>Done</button>
    {/snippet}
  </Dialog>
{/if}

{#if deleting && saved}
  <Dialog title="Delete “{saved.name}”?" onclose={() => (deleting = false)}>
    <p class="dim">The view goes away. The notes it lists stay where they are.</p>
    {#snippet actions()}
      <button onclick={() => (deleting = false)}>Cancel</button>
      <button class="destructive" onclick={deleteView}>Delete View</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  section {
    position: relative;
    display: flex;
    flex-direction: column;
    height: 100%;
    background: var(--view-bg);
  }

  .headerbar .title {
    opacity: 0;
    transform: translateY(4px);
    transition:
      opacity var(--fast) ease,
      transform var(--fast) ease;
  }

  .headerbar .title.shown {
    opacity: 1;
    transform: none;
  }

  .actions {
    display: flex;
    align-items: center;
    gap: 6px;
    margin-left: auto;
  }


  .scroll {
    flex: 1;
    overflow: auto;
    padding: 0 max(12px, calc((100% - 1080px) / 2)) 24px;
  }

  .hero {
    display: flex;
    flex-direction: column;
    padding: 4px 4px 12px;
    animation: rise 260ms var(--ease-out) both;
  }

  .crumb {
    font-size: var(--text-sm);
    font-weight: 600;
  }

  .hero h1 {
    margin: 0;
    font-size: var(--text-xl);
    font-weight: 800;
    line-height: 1.2;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .count {
    font-size: var(--text-sm);
  }

  .filterbar {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px;
    padding: 0 0 8px;
  }

  .spacer {
    flex: 1;
  }

  /* A chip reads as a sentence: "Time is under 30 min". */
  .filterbar :global(.chip),
  .chip {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 32px;
    padding: 0 12px;
    border-radius: var(--radius-pill);
    background: var(--button-bg);
    font-size: var(--text-sm);
    font-weight: 500;
    white-space: nowrap;
  }

  .chip .chip-main {
    min-height: 32px;
    padding: 0;
    background: transparent;
    font-size: inherit;
    font-weight: inherit;
  }

  .chip:has(.chip-main) {
    padding-right: 4px;
  }

  .chip-x {
    min-width: 24px;
    min-height: 24px;
    padding: 0;
    color: var(--dim-fg);
  }

  .chip b {
    font-weight: 700;
  }

  .filterbar :global(.chip.add) {
    color: var(--accent);
  }

  .filterbar :global(.chip svg) {
    flex: none;
  }

  .note {
    margin: 0 0 8px;
    font-size: var(--text-sm);
  }

  .statebar.empty {
    display: none;
  }

  .statebar {
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 36px;
    padding: 0 0 8px;
    font-size: var(--text-sm);
  }

  .statebar .state {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    font-weight: 600;
    margin-right: auto;
  }

  .statebar .state.edited {
    color: var(--accent);
  }

  .statebar .offline {
    margin-left: auto;
  }

  .loading {
    padding: 24px 4px;
  }

  .tablebox {
    overflow-x: auto;
    border-radius: var(--radius-lg);
    background: var(--card-bg, var(--button-bg));
    box-shadow: 0 0 0 1px var(--border);
  }

  .tablebox.loading {
    opacity: 0.7;
  }

  table {
    width: 100%;
    border-collapse: collapse;
    font-size: var(--text-md);
  }

  th,
  td {
    padding: 10px 14px;
    text-align: left;
    white-space: nowrap;
    vertical-align: middle;
  }

  th {
    position: sticky;
    top: 0;
    border-bottom: 1px solid var(--border);
    color: var(--dim-fg);
    font-size: var(--text-xs);
    font-weight: 700;
    text-transform: none;
  }

  td {
    border-top: 1px solid var(--border);
  }

  tbody tr:first-child td {
    border-top: 0;
  }

  tbody tr {
    cursor: pointer;
  }

  tbody tr:hover,
  tbody tr:focus-visible {
    background: var(--button-bg);
    outline: none;
  }

  .title-col {
    min-width: 180px;
    font-weight: 700;
  }

  td.title-col {
    max-width: 320px;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .num {
    text-align: right;
    font-variant-numeric: tabular-nums;
  }

  .stars {
    letter-spacing: 1px;
  }

  .tag {
    display: inline-block;
    margin-right: 4px;
    padding: 1px 8px;
    border-radius: var(--radius-pill);
    background: var(--button-bg);
    font-size: var(--text-xs);
    font-weight: 600;
  }

  .status {
    display: inline-flex;
    padding: 2px 10px;
    border-radius: var(--radius-pill);
    background: var(--button-bg);
    font-size: var(--text-sm);
    font-weight: 600;
  }

  .status.accent {
    background: var(--accent-soft);
    color: var(--accent);
  }

  .status.strong {
    background: var(--fg);
    color: var(--view-bg);
  }

  .more {
    width: 100%;
    min-height: 44px;
    border-top: 1px solid var(--border);
    border-radius: 0;
    color: var(--accent);
    font-weight: 600;
  }

  .cond {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .cond label {
    display: flex;
    flex-direction: column;
    gap: 4px;
    font-size: var(--text-sm);
  }

  .choices {
    display: flex;
    flex-direction: column;
    gap: 4px;
  }

  .choices .check,
  .cond .check {
    flex-direction: row;
    align-items: center;
    gap: 8px;
    min-height: 36px;
    font-size: var(--text-md);
  }

  .hint {
    font-size: var(--text-xs);
  }

  /* Phone-width pane: each row becomes a card. Title, a dim line of plain values, then pills and stars;
     only numbers keep their label. The ARIA roles on the table stay, since display:block drops the native ones. */
  .tablebox {
    container-type: inline-size;
  }

  @container (max-width: 560px) {
    table,
    thead,
    tbody,
    tr,
    td {
      display: block;
    }

    thead {
      display: none;
    }

    tbody tr {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 4px 8px;
      padding: 12px 16px;
      border-top: 1px solid var(--border);
    }

    tbody tr:first-child {
      border-top: 0;
    }

    tbody tr::before {
      content: "";
      order: 2;
      flex-basis: 100%;
      height: 0;
      margin-top: -4px;
    }

    td {
      padding: 0;
      border: 0;
      white-space: normal;
    }

    td.empty {
      display: none;
    }

    td.title-col {
      flex: 0 0 100%;
      order: 0;
      min-width: 0;
      max-width: none;
      font-size: var(--text-md);
    }

    td.meta,
    td.dim {
      order: 1;
      color: var(--dim-fg);
      font-size: var(--text-sm);
    }

    td.meta ~ td.meta::before,
    td.dim ~ td.meta::before,
    td.meta ~ td.dim::before,
    td.dim ~ td.dim::before {
      content: "·";
      margin-right: 8px;
    }

    td.pills,
    td.labelled {
      order: 3;
    }

    td.num {
      text-align: left;
    }

    td.labelled::before {
      content: attr(data-label) " ";
      color: var(--dim-fg);
      font-size: var(--text-xs);
      margin-right: 4px;
    }
  }

  .seg {
    display: inline-flex;
    padding: 2px;
    border-radius: var(--radius-pill);
    background: var(--button-bg);
  }

  .seg button {
    min-height: 28px;
    padding: 0 12px;
    border-radius: var(--radius-pill);
    background: transparent;
    font-size: var(--text-sm);
    font-weight: 600;
  }

  .seg button.on {
    background: var(--view-bg);
    box-shadow: 0 0 0 1px var(--border);
  }

  .seg button:disabled {
    opacity: 0.45;
  }

  @media (max-width: 700px) {
    .seg button {
      min-height: 36px;
    }

    .scroll {
      padding: 0 16px 96px;
    }

    .headerbar .title {
      align-items: center;
      text-align: center;
    }

    .filterbar :global(.chip),
    .chip {
      min-height: 44px;
    }

    .chip .chip-main {
      min-height: 44px;
    }

    .chip-x {
      min-width: 44px;
      min-height: 44px;
    }
  }
</style>
