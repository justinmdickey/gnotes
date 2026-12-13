<script lang="ts">
  import { api, ApiError, type PropDef, type PropKind } from "./lib/api";
  import Icon from "./lib/Icon.svelte";
  import Menu from "./lib/Menu.svelte";
  import { app, openNote } from "./lib/store.svelte";
  import LinkPicker from "./LinkPicker.svelte";
  import DateRangeDialog from "./DateRangeDialog.svelte";
  import { formatDate, formatNumber, formatRange, KIND_ICON, KIND_LABEL, rangeEnds, refreshTypes, typeById, typesState } from "./lib/types.svelte";
  import { setValue, type NoteProps, type PropValue } from "./lib/props";
  import { toast } from "./lib/ui.svelte";
  import type { LoroDoc } from "loro-crdt";

  let { doc, noteId, state: ctx, panel = false }: { doc: LoroDoc; noteId: string; state: { props: NoteProps; canEdit: boolean }; panel?: boolean } = $props();

  const type = $derived(typeById(ctx.props.type_id));
  const shown = $derived(type && !type.deleted ? type : undefined);
  const values = $derived(ctx.props.values);
  /** Values the type has no live property for: from a property removed since, or from a type taken off. */
  const others = $derived(
    shown ? Object.entries(values).filter(([id]) => !shown.properties.some((p) => p.id === id)) : [],
  );
  let othersOpen = $state(false);
  const otherName = (id: string) => {
    for (const t of typesState.list) {
      const hit = t.properties.find((p) => p.id === id) ?? t.removed_properties.find((p) => p.id === id);
      if (hit) return hit.name;
    }
    return "Unknown property";
  };
  const show = (v: PropValue) => (Array.isArray(v) ? v.join(", ") : String(v));

  function put(p: PropDef, v: PropValue | undefined) {
    setValue(doc, p.id, v);
  }

  function commitText(p: PropDef, el: HTMLInputElement) {
    const t = el.value.trim();
    put(p, t === "" ? undefined : t.slice(0, 500));
  }
  function commitNumber(p: PropDef, el: HTMLInputElement) {
    const t = el.value.trim().replace(/,/g, ".");
    if (t === "") return put(p, undefined);
    const n = Number(t);
    if (!Number.isFinite(n)) {
      el.value = values[p.id] === undefined ? "" : String(values[p.id]);
      return toast("That isn't a number");
    }
    put(p, n);
  }
  function key(e: KeyboardEvent) {
    if (e.key === "Enter") (e.currentTarget as HTMLElement).blur();
  }
  const rating = (p: PropDef) => (typeof values[p.id] === "number" ? (values[p.id] as number) : 0);
  const optionOf = (p: PropDef) => p.options?.find((o) => o.id === values[p.id]);

  // Add property (artboard 2a): a name and a kind, added to the type for every note that uses it.
  let adding = $state(false);
  let newName = $state("");
  let newKind = $state<PropKind>("text");
  let busy = $state(false);
  let addError = $state("");
  async function addProperty() {
    if (!shown || !newName.trim() || busy) return;
    busy = true;
    addError = "";
    try {
      const props = shown.properties.map((p) => ({ id: p.id, name: p.name, kind: p.kind }));
      const options = newKind === "choice" ? [{ label: "Yes" }, { label: "No" }] : undefined;
      await api.updateType(shown.id, {
        properties: [...props, { name: newName.trim(), kind: newKind, ...(options ? { options } : {}), ...(newKind === "link" && newMulti ? { multi: true } : {}) }],
      });
      await refreshTypes();
      adding = false;
      newName = "";
      newKind = "text";
      newMulti = false;
    } catch (e) {
      addError = e instanceof ApiError ? e.message : "Couldn't reach the server";
    } finally {
      busy = false;
    }
  }
  const offline = $derived(app.status !== "online");
  const kinds: PropKind[] = ["text", "number", "date", "daterange", "choice", "rating", "link"];
  let ranging = $state<PropDef | null>(null);
  let newMulti = $state(false);

  // Links: a note id, or a list of them. A target missing from your tree (trashed, deleted, not
  // shared with you) is shown dim and can't be opened; its title is never known here.
  const ids = (p: PropDef): string[] => {
    const v = values[p.id];
    return Array.isArray(v) ? v : typeof v === "string" ? [v] : [];
  };
  const target = (id: string) => app.tree.notes.find((n) => n.id === id);
  let linking = $state<PropDef | null>(null);
  function addLink(p: PropDef, id: string) {
    put(p, p.multi ? [...ids(p), id] : id);
  }
  function removeLink(p: PropDef, id: string) {
    const rest = ids(p).filter((x) => x !== id);
    put(p, p.multi ? (rest.length ? rest : undefined) : undefined);
  }
  let dateInputs: Record<string, HTMLInputElement> = {};
</script>

{#if shown}
  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_noninteractive_element_interactions -->
  <div class="props" class:panel role="group" aria-label="{shown.name} properties" onclick={(e) => e.stopPropagation()}>
    {#each shown.properties as p (p.id)}
      <div class="prop-label"><Icon name={KIND_ICON[p.kind]} size={14} /><span>{p.name}</span></div>
      <div class="prop-value">
        {#if p.kind === "text"}
          {#if ctx.canEdit}
            <input class="field" value={values[p.id] ?? ""} placeholder="Empty" aria-label={p.name} maxlength="500" onchange={(e) => commitText(p, e.currentTarget)} onkeydown={key} />
          {:else if values[p.id] !== undefined}{values[p.id]}{:else}<span class="dim">Empty</span>{/if}
        {:else if p.kind === "number"}
          {#if ctx.canEdit}
            <input
              class="field number"
              inputmode="decimal"
              placeholder="Empty"
              aria-label={p.name}
              value={typeof values[p.id] === "number" ? formatNumber(values[p.id] as number, p) : ""}
              onfocus={(e) => (e.currentTarget.value = typeof values[p.id] === "number" ? String(values[p.id]) : "")}
              onblur={(e) => (commitNumber(p, e.currentTarget), (e.currentTarget.value = typeof values[p.id] === "number" ? formatNumber(values[p.id] as number, p) : ""))}
              onkeydown={key}
            />
          {:else if typeof values[p.id] === "number"}{formatNumber(values[p.id] as number, p)}{:else}<span class="dim">Empty</span>{/if}
        {:else if p.kind === "date"}
          {#if ctx.canEdit}
            <button class="datebtn" class:dim={typeof values[p.id] !== "string"} aria-label="{p.name}: choose a date" onclick={() => dateInputs[p.id]?.showPicker?.()}>
              {typeof values[p.id] === "string" ? formatDate(values[p.id] as string) : "Empty"}
            </button>
            <input
              class="hiddendate"
              type="date"
              tabindex="-1"
              aria-hidden="true"
              bind:this={dateInputs[p.id]}
              value={typeof values[p.id] === "string" ? values[p.id] : ""}
              onchange={(e) => put(p, e.currentTarget.value || undefined)}
            />
            {#if typeof values[p.id] === "string"}
              <button class="clear flat icon" aria-label="Clear {p.name}" title="Clear" onclick={() => put(p, undefined)}><Icon name="close" size={12} /></button>
            {/if}
          {:else if typeof values[p.id] === "string"}{formatDate(values[p.id] as string)}{:else}<span class="dim">Empty</span>{/if}
        {:else if p.kind === "daterange"}
          {@const r = rangeEnds(values[p.id])}
          {#if ctx.canEdit}
            <button class="datebtn" class:dim={!r} aria-label="{p.name}: choose dates" onclick={() => (ranging = p)}>{formatRange(values[p.id]) ?? "Empty"}</button>
            {#if r}
              <button class="clear flat icon" aria-label="Clear {p.name}" title="Clear" onclick={() => put(p, undefined)}><Icon name="close" size={12} /></button>
            {/if}
          {:else if r}{formatRange(values[p.id])}{:else}<span class="dim">Empty</span>{/if}
        {:else if p.kind === "choice"}
          {@const o = optionOf(p)}
          {#if ctx.canEdit}
            <Menu
              label="{p.name}: choose"
              class="pillbtn"
              items={[
                ...(p.options ?? []).map((x) => ({ label: x.label, checked: x.id === values[p.id], onselect: () => put(p, x.id) })),
                ...(o ? [{ label: "None", onselect: () => put(p, undefined) }] : []),
              ]}
            >
              {#snippet trigger()}{#if o}<span class="status {o.style}">{o.label}</span>{:else}<span class="dim">Empty</span>{/if}{/snippet}
            </Menu>
          {:else if o}<span class="status {o.style}">{o.label}</span>{:else}<span class="dim">Empty</span>{/if}
        {:else if p.kind === "link"}
          {#each ids(p) as id (id)}
            {@const t = target(id)}
            <span class="chip" class:gone={!t}>
              {#if t}
                <button class="chip-open flat" title="Open {t.title || 'New Note'}" onclick={() => openNote(id)}><Icon name="note" size={14} /><span class="chip-title">{t.title || "New Note"}</span></button>
              {:else}
                <span class="chip-open"><Icon name="note" size={14} /><span class="chip-title">Unavailable note</span></span>
              {/if}
              {#if ctx.canEdit}<button class="chip-x flat icon" aria-label="Remove {t?.title || 'link'}" title="Remove" onclick={() => removeLink(p, id)}><Icon name="close" size={12} /></button>{/if}
            </span>
          {/each}
          {#if ctx.canEdit && (p.multi || !ids(p).length)}
            {#if p.multi}
              <button class="plus flat icon" aria-label="Add a note to {p.name}" title="Link a note" onclick={() => (linking = p)}><Icon name="plus" size={14} /></button>
            {:else}
              <button class="datebtn dim" aria-label="{p.name}: choose a note" onclick={() => (linking = p)}>Empty</button>
            {/if}
          {:else if !ids(p).length}<span class="dim">Empty</span>{/if}
        {:else if p.kind === "rating"}
          <span class="stars" role="radiogroup" aria-label={p.name}>
            {#each [1, 2, 3, 4, 5] as n (n)}
              <button
                class="star flat"
                role="radio"
                aria-checked={rating(p) === n}
                aria-label="{n} {n === 1 ? 'star' : 'stars'}"
                disabled={!ctx.canEdit}
                onclick={() => put(p, rating(p) === n ? undefined : n)}
              ><span class="starglyph" class:off={n > rating(p)}><Icon name="star" size={16} /></span></button>
            {/each}
          </span>
          <!-- Beside the text only: in the panel, five outline stars say it and the hint doesn't fit. -->
          {#if !rating(p) && !panel}<span class="dim small">Not rated yet</span>{/if}
        {/if}
      </div>
    {/each}
    {#if others.length}
      <div class="prop-add">
        <button class="flat add-prop" aria-expanded={othersOpen} onclick={() => (othersOpen = !othersOpen)}>
          <Icon name={othersOpen ? "expand" : "next"} size={14} />Other ({others.length})
        </button>
      </div>
      {#if othersOpen}
        {#each others as [id, v] (id)}
          <div class="prop-label"><Icon name="kind_text" size={14} /><span>{otherName(id)}</span></div>
          <div class="prop-value dim">
            {show(v)}
            {#if ctx.canEdit}<button class="clear flat icon" aria-label="Remove {otherName(id)}" title="Remove" onclick={() => setValue(doc, id, undefined)}><Icon name="close" size={12} /></button>{/if}
          </div>
        {/each}
      {/if}
    {/if}
    {#if ctx.canEdit && shown.mine}
      <div class="prop-add">
        <button class="flat add-prop" disabled={offline} title={offline ? "Needs a connection" : ""} onclick={() => (adding = !adding)}>
          <Icon name="plus" size={14} />{offline ? "Needs a connection" : "Add property"}
        </button>
      </div>
      {#if adding}
        <form class="add-pop" onsubmit={(e) => (e.preventDefault(), addProperty())}>
          <!-- svelte-ignore a11y_autofocus -->
          <input class="field name" bind:value={newName} aria-label="Property name" placeholder="Name" maxlength="40" autofocus />
          <div class="cap">Kind</div>
          {#each kinds as k (k)}
            <button type="button" class="menu-item" class:on={newKind === k} onclick={() => (newKind = k)}>
              <Icon name={KIND_ICON[k]} size={16} />{KIND_LABEL[k]}{#if newKind === k}<span class="tick"><Icon name="check" size={16} /></span>{/if}
            </button>
          {/each}
          {#if newKind === "link"}
            <label class="menu-item"><input type="checkbox" bind:checked={newMulti} />More than one</label>
          {/if}
          <div class="hint dim">Every {shown.name} gets this property, empty until you fill it in.</div>
          {#if addError}<p class="error">{addError}</p>{/if}
          <div class="add-actions">
            <button type="button" onclick={() => (adding = false)}>Cancel</button>
            <button type="submit" class="suggested" disabled={!newName.trim() || busy}>Add to {shown.name}</button>
          </div>
        </form>
      {/if}
    {/if}
  </div>
  {#if !panel}<div class="props-rule"></div>{/if}
{/if}

{#if ranging}
  {@const rp = ranging}
  {@const cur = rangeEnds(values[rp.id])}
  <DateRangeDialog
    name={rp.name}
    start={cur?.[0] ?? null}
    end={cur?.[1] ?? null}
    onclose={() => (ranging = null)}
    onset={(a, b) => put(rp, a || b ? [a ?? "", b ?? ""] : undefined)}
  />
{/if}

{#if linking}
  {@const p = linking}
  <LinkPicker {noteId} propName={p.name} exclude={ids(p)} onpick={(id) => addLink(p, id)} onclose={() => (linking = null)} />
{/if}

<style>
  .props {
    display: grid;
    grid-template-columns: 124px minmax(0, 1fr);
    row-gap: var(--space-2xs);
    padding: var(--space-xs) 0 0;
    font-size: var(--text-md);
    font-family: var(--font-ui, inherit);
    line-height: 1.4;
  }
  .props.panel {
    grid-template-columns: 104px minmax(0, 1fr);
    column-gap: var(--space-md);
    padding-top: 0;
  }
  .prop-label {
    display: flex;
    align-items: center;
    gap: var(--space-md);
    min-height: 34px;
    font-size: var(--text-sm);
    color: var(--dim-fg);
  }
  .prop-label span {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .prop-value {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: var(--space-sm);
    min-height: 34px;
    min-width: 0;
  }
  .prop-add {
    grid-column: 1 / -1;
    display: flex;
  }
  .add-prop {
    min-height: 30px;
    padding: 0 var(--space-md) 0 var(--space-sm);
    margin-left: calc(-1 * var(--space-sm));
    font-size: var(--text-sm);
    font-weight: 600;
    color: var(--dim-fg);
    display: inline-flex;
    align-items: center;
    gap: var(--space-sm);
  }
  .add-prop:disabled {
    opacity: 0.6;
  }
  .props-rule {
    height: 1px;
    margin: var(--space-md) 0 var(--space-sm);
    background: var(--border);
  }
  .field {
    width: 100%;
    min-height: 30px;
    padding: 0 var(--space-sm);
    margin-left: calc(-1 * var(--space-sm));
    border: none;
    border-radius: var(--radius-sm);
    background: transparent;
    color: inherit;
    font: inherit;
  }
  .field:hover {
    background: var(--hover);
  }
  .field:focus {
    background: var(--entry-bg);
    outline: none;
  }
  .field::placeholder {
    color: var(--dim-fg);
    opacity: 1;
  }
  .datebtn {
    min-height: 30px;
    padding: 0 var(--space-sm);
    margin-left: calc(-1 * var(--space-sm));
    border-radius: var(--radius-sm);
    background: transparent;
    font: inherit;
    font-weight: 400;
    color: inherit;
  }
  .datebtn:hover {
    background: var(--hover);
  }
  .datebtn.dim {
    color: var(--dim-fg);
  }
  .hiddendate {
    position: absolute;
    width: 1px;
    height: 1px;
    opacity: 0;
    pointer-events: none;
  }
  .clear {
    min-height: 24px;
    min-width: 24px;
    color: var(--dim-fg);
  }
  .status {
    display: inline-flex;
    align-items: center;
    gap: var(--space-sm);
    padding: var(--space-xs) var(--space-md);
    border-radius: var(--radius-pill);
    background: var(--button-bg);
    font-size: var(--text-sm);
    font-weight: 600;
    white-space: nowrap;
  }
  .status.accent {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .status.strong {
    background: var(--fg);
    color: var(--view-bg);
  }
  .stars {
    display: inline-flex;
    gap: var(--space-2xs);
    color: var(--fg);
  }
  .star {
    min-height: 28px;
    min-width: 24px;
    padding: 0;
    background: transparent;
    color: inherit;
  }
  .star:disabled {
    opacity: 1;
  }
  .starglyph.off {
    color: var(--active);
  }
  /* A lit star is solid; the icon is an outline. */
  .starglyph:not(.off) :global(svg),
  .starglyph:not(.off) :global(path) {
    fill: currentColor;
  }
  .small {
    font-size: var(--text-sm);
  }
  .chip {
    display: inline-flex;
    align-items: center;
    max-width: 100%;
    border-radius: var(--radius-pill);
    background: var(--button-bg);
    font-size: var(--text-sm);
    font-weight: 600;
  }
  .chip.gone {
    color: var(--dim-fg);
    font-weight: 400;
  }
  .chip-open {
    display: inline-flex;
    align-items: center;
    gap: var(--space-sm);
    min-height: 28px;
    min-width: 0;
    padding: 0 var(--space-md);
    border-radius: var(--radius-pill);
    background: transparent;
    color: inherit;
    font: inherit;
  }
  button.chip-open:hover {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .chip-title {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .chip-x {
    min-height: 24px;
    min-width: 24px;
    margin-right: var(--space-2xs);
    color: var(--dim-fg);
  }
  .plus {
    min-height: 28px;
    min-width: 28px;
    border-radius: var(--radius-pill);
    background: var(--button-bg);
  }
  .dim {
    color: var(--dim-fg);
  }
  :global(.pillbtn) {
    min-height: 30px;
    padding: 0 var(--space-sm);
    margin-left: calc(-1 * var(--space-sm));
    background: transparent;
    font: inherit;
  }
  .add-pop {
    grid-column: 1 / -1;
    display: flex;
    flex-direction: column;
    gap: var(--space-2xs);
    width: min(288px, 100%);
    padding: var(--space-md);
    margin: var(--space-2xs) 0 var(--space-xs);
    border-radius: var(--radius-md);
    background: var(--popover-bg);
    box-shadow: var(--shadow-md);
  }
  .add-pop .name {
    margin: 0;
    padding: 0 var(--space-md);
    min-height: 36px;
    background: var(--entry-bg);
  }
  .cap {
    margin: var(--space-md) var(--space-md) var(--space-xs);
    font-size: var(--text-xs);
    font-weight: 800;
    color: var(--dim-fg);
  }
  .menu-item {
    display: flex;
    align-items: center;
    justify-content: flex-start;
    gap: var(--space-md);
    min-height: 36px;
    padding: 0 var(--space-md);
    border-radius: var(--radius-sm);
    background: transparent;
    font-weight: 400;
    text-align: left;
  }
  .menu-item.on {
    background: var(--hover);
    font-weight: 600;
  }
  .tick {
    margin-left: auto;
    display: inline-flex;
  }
  .hint {
    margin: var(--space-sm) var(--space-md);
    font-size: var(--text-sm);
    line-height: 1.4;
  }
  .add-actions {
    display: flex;
    gap: var(--space-md);
    justify-content: flex-end;
    margin-top: var(--space-xs);
  }
  .error {
    margin: var(--space-xs) var(--space-md);
    color: var(--destructive);
    font-size: var(--text-sm);
  }
  @media (max-width: 700px) {
    .prop-label,
    .prop-value {
      min-height: 44px;
    }
    .props {
      grid-template-columns: 112px minmax(0, 1fr);
    }
  }
</style>
