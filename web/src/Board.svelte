<script lang="ts">
  // A board: a view's notes as cards in one column per option of a choice property. Moving a card
  // sets that property on the note; that is the only way a view changes a note.
  import type { NoteType, PropDef, ViewRow } from "./lib/api";
  import Icon from "./lib/Icon.svelte";
  import Menu from "./lib/Menu.svelte";
  import { formatNumber, formatRange } from "./lib/types.svelte";
  import { media } from "./lib/ui.svelte";

  let {
    type,
    group,
    cardProps,
    rows,
    links,
    canMove,
    onmove,
    onnew,
    onopen,
  }: {
    type: NoteType;
    group: PropDef;
    cardProps: PropDef[];
    rows: ViewRow[];
    links: Record<string, string>;
    canMove: (row: ViewRow) => boolean;
    onmove: (row: ViewRow, option: string | null) => void;
    /** Makes a note of this type with the group property set; absent when you can't make notes of it. */
    onnew?: (option: string | null) => void;
    onopen: (id: string) => void;
  } = $props();

  const options = $derived(group.options ?? []);
  const valueOf = (r: ViewRow) => (typeof r.props[group.id] === "string" ? (r.props[group.id] as string) : null);
  const known = $derived(new Set(options.map((o) => o.id)));
  // Rows without a value, or with an option that has since been removed, go in "No <property>".
  const loose = $derived(rows.filter((r) => { const v = valueOf(r); return v === null || !known.has(v); }));
  const columns = $derived([
    ...(loose.length ? [{ id: null as string | null, label: `No ${group.name}`, style: "plain", rows: loose }] : []),
    ...options.map((o) => ({ id: o.id as string | null, label: o.label, style: o.style as string, rows: rows.filter((r) => valueOf(r) === o.id) })),
  ]);

  function shortDate(iso: string) {
    const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
    if (!m) return iso;
    const d = new Date(+m[1], +m[2] - 1, +m[3]);
    return d.toLocaleDateString(undefined, d.getFullYear() === new Date().getFullYear() ? { month: "short", day: "numeric" } : { month: "short", day: "numeric", year: "numeric" });
  }

  /** One property of a card as text; `null` when the note has no value. */
  function show(r: ViewRow, p: PropDef): { text: string; stars?: boolean } | null {
    const v = r.props[p.id];
    if (v === undefined || v === "" || (Array.isArray(v) && !v.length)) return null;
    switch (p.kind) {
      case "rating": return { text: "★".repeat(Math.max(0, Math.min(5, Math.round(+v)))), stars: true };
      case "number": return { text: formatNumber(+v, p) };
      case "date": return { text: shortDate(String(v)) };
      case "daterange": { const t = formatRange(v); return t ? { text: t } : null; }
      case "choice": return { text: p.options?.find((o) => o.id === v)?.label ?? "" };
      case "link": return { text: (Array.isArray(v) ? v : [v]).map((x) => links[x as string] ?? "").filter(Boolean).join(", ") };
      default: return { text: String(v) };
    }
  }

  const lead = (r: ViewRow) => (cardProps[0] ? show(r, cardProps[0]) : null);
  const foot = (r: ViewRow) =>
    cardProps.slice(1).map((p) => ({ p, v: show(r, p) })).filter((x): x is { p: PropDef; v: { text: string; stars?: boolean } } => !!x.v && !!x.v.text);

  // ---- dragging: a mouse on a wide screen; touch and keyboard use the card's menu -------------
  let dragging = $state<string | null>(null);
  let over = $state<string | null | undefined>(undefined);
  const wide = $derived(!media.phone);

  function dragstart(e: DragEvent, r: ViewRow) {
    if (!e.dataTransfer || !canMove(r)) return e.preventDefault();
    e.dataTransfer.setData("text/plain", r.id);
    e.dataTransfer.effectAllowed = "move";
    dragging = r.id;
  }
  function drop(e: DragEvent, option: string | null) {
    e.preventDefault();
    const id = dragging;
    dragging = null;
    over = undefined;
    const r = rows.find((x) => x.id === id);
    if (r && valueOf(r) !== option) onmove(r, option);
  }

  // A right click opens the card's menu at the pointer.
  let context = $state<{ row: ViewRow; x: number; y: number } | null>(null);
  const moveItems = (r: ViewRow) =>
    columns.filter((c) => c.id !== null).map((c) => ({ label: `Move to ${c.label}`, checked: valueOf(r) === c.id, onselect: () => valueOf(r) !== c.id && onmove(r, c.id) }));
</script>

{#snippet note()}
<p class="hint dim">
  {#if wide}Dragging a card to another column changes that {type.name.toLowerCase()}'s {group.name.toLowerCase()}. Nothing else in the note changes.{:else}Use ⋮ › Move to to change a {type.name.toLowerCase()}'s {group.name.toLowerCase()}.{/if}
</p>
{/snippet}
{#if !wide}{@render note()}{/if}
<div class="board" role="group" aria-label="{group.name} board">
  {#each columns as c (c.id ?? "none")}
    <section class="col" class:over={over === c.id && dragging !== null} aria-label="{c.label}, {c.rows.length}"
      ondragover={(e) => { if (dragging) { e.preventDefault(); over = c.id; } }}
      ondragleave={(e) => { if (!(e.currentTarget as HTMLElement).contains(e.relatedTarget as Node)) over = undefined; }}
      ondrop={(e) => drop(e, c.id)}>
      <header>
        <span class="status {c.style}">{c.label}</span>
        <span class="n dim">{c.rows.length}</span>
      </header>
      <ul>
        {#each c.rows as r (r.id)}
          {@const l = lead(r)}
          {@const f = foot(r)}
          {@const mv = canMove(r)}
          <li class:dragging={dragging === r.id}>
            <div class="card" role="button" tabindex="0" draggable={wide && mv} aria-label={r.title || "New Note"}
              ondragstart={(e) => dragstart(e, r)} ondragend={() => { dragging = null; over = undefined; }}
              onclick={() => onopen(r.id)} onkeydown={(e) => e.key === "Enter" && onopen(r.id)}
              oncontextmenu={(e) => { if (mv) { e.preventDefault(); context = { row: r, x: e.clientX, y: e.clientY }; } }}>
              <strong>{r.title || "New Note"}</strong>
              {#if l?.text}<span class="lead dim">{l.text}</span>{/if}
              {#if f.length}
                <span class="foot dim">
                  {#each f as x (x.p.id)}<span class:stars={x.v.stars}>{#if x.p.kind === "date"}{x.p.name} {/if}{x.v.text}</span>{/each}
                </span>
              {/if}
            </div>
            {#if mv}
              <span class="more"><Menu label="Move {r.title || 'note'}" items={moveItems(r)} class="flat icon circular" /></span>
            {/if}
          </li>
        {/each}
      </ul>
      {#if onnew}
        <button class="flat newbtn" onclick={() => onnew(c.id)}><Icon name="plus" size={14} />New {type.name}</button>
      {/if}
    </section>
  {/each}
</div>
{#if wide}{@render note()}{/if}
{#if context}
  <Menu label="Card menu" items={moveItems(context.row)} point={{ x: context.x, y: context.y }} onclose={() => (context = null)} />
{/if}



<style>
  .board {
    display: flex;
    gap: 12px;
    align-items: flex-start;
    overflow-x: auto;
    padding: 2px 2px 12px;
    scroll-snap-type: x proximity;
  }

  .col {
    flex: 1 0 220px;
    max-width: 340px;
    display: flex;
    flex-direction: column;
    gap: 8px;
    padding: 10px;
    border-radius: var(--radius-lg);
    background: var(--button-bg);
    scroll-snap-align: start;
    transition: box-shadow 0.1s;
  }

  .col.over {
    box-shadow: 0 0 0 2px var(--accent);
  }

  header {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 2px 4px;
  }

  .n {
    font-size: var(--text-sm);
    font-variant-numeric: tabular-nums;
  }

  ul {
    display: flex;
    flex-direction: column;
    gap: 8px;
    margin: 0;
    padding: 0;
    list-style: none;
  }

  li {
    position: relative;
  }

  li.dragging {
    opacity: 0.4;
  }

  .card {
    display: flex;
    flex-direction: column;
    gap: 2px;
    padding: 10px 40px 10px 12px;
    border-radius: var(--radius-md, 10px);
    background: var(--view-bg);
    box-shadow: 0 0 0 1px var(--border);
    cursor: pointer;
    text-align: left;
  }

  .card[draggable="true"] {
    cursor: grab;
  }

  .card:hover,
  .card:focus-visible {
    box-shadow: 0 0 0 1px var(--accent);
    outline: none;
  }

  .card strong {
    font-size: var(--text-md);
    overflow-wrap: anywhere;
  }

  .lead {
    font-size: var(--text-sm);
  }

  .foot {
    display: flex;
    flex-wrap: wrap;
    gap: 2px 10px;
    margin-top: 4px;
    font-size: var(--text-xs);
  }

  .foot .stars {
    letter-spacing: 1px;
  }

  .more {
    position: absolute;
    top: 4px;
    right: 4px;
  }

  .newbtn {
    justify-content: flex-start;
    gap: 6px;
    min-height: 36px;
    color: var(--accent);
    font-weight: 600;
  }

  .status {
    display: inline-flex;
    padding: 2px 10px;
    border-radius: var(--radius-pill);
    background: var(--view-bg);
    box-shadow: 0 0 0 1px var(--border);
    font-size: var(--text-sm);
    font-weight: 600;
  }

  .status.accent {
    background: var(--accent-soft);
    color: var(--accent);
    box-shadow: none;
  }

  .status.strong {
    background: var(--fg);
    color: var(--view-bg);
    box-shadow: none;
  }

  .hint {
    margin: 6px 0;
    font-size: var(--text-xs);
  }

  @media (max-width: 700px) {
    .col {
      flex: 0 0 min(82vw, 320px);
    }

    .more :global(button) {
      min-width: 44px;
      min-height: 44px;
    }

    .newbtn {
      min-height: 44px;
    }
  }
</style>
