<script lang="ts">
  import { api, ApiError, type PropDef, type PropKind } from "./lib/api";
  import Icon from "./lib/Icon.svelte";
  import Menu from "./lib/Menu.svelte";
  import { app } from "./lib/store.svelte";
  import { formatDate, formatNumber, KIND_ICON, KIND_LABEL, refreshTypes, typeById, typesState } from "./lib/types.svelte";
  import { setValue, type NoteProps, type PropValue } from "./lib/props";
  import { toast } from "./lib/ui.svelte";
  import type { LoroDoc } from "loro-crdt";

  let { doc, state: ctx }: { doc: LoroDoc; state: { props: NoteProps; canEdit: boolean } } = $props();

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
      await api.updateType(shown.id, { properties: [...props, { name: newName.trim(), kind: newKind, ...(options ? { options } : {}) }] });
      await refreshTypes();
      adding = false;
      newName = "";
      newKind = "text";
    } catch (e) {
      addError = e instanceof ApiError ? e.message : "Couldn't reach the server";
    } finally {
      busy = false;
    }
  }
  const offline = $derived(app.status !== "online");
  const kinds: PropKind[] = ["text", "number", "date", "choice", "rating"];
  let dateInputs: Record<string, HTMLInputElement> = {};
</script>

{#if shown}
  <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_noninteractive_element_interactions -->
  <div class="props" role="group" aria-label="{shown.name} properties" onclick={(e) => e.stopPropagation()}>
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
          {#if !rating(p)}<span class="dim small">Not rated yet</span>{/if}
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
  <div class="props-rule"></div>
{/if}

<style>
  .props {
    display: grid;
    grid-template-columns: 124px minmax(0, 1fr);
    row-gap: 2px;
    padding: 4px 0 0;
    font-size: 15px;
    font-family: var(--font-ui, inherit);
    line-height: 1.4;
  }
  .prop-label {
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 34px;
    font-size: 13px;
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
    gap: 6px;
    min-height: 34px;
    min-width: 0;
  }
  .prop-add {
    grid-column: 1 / -1;
    display: flex;
  }
  .add-prop {
    min-height: 30px;
    padding: 0 10px 0 6px;
    margin-left: -6px;
    font-size: 13px;
    font-weight: 600;
    color: var(--dim-fg);
    display: inline-flex;
    align-items: center;
    gap: 6px;
  }
  .add-prop:disabled {
    opacity: 0.6;
  }
  .props-rule {
    height: 1px;
    margin: 10px 0 6px;
    background: var(--border);
  }
  .field {
    width: 100%;
    min-height: 30px;
    padding: 0 6px;
    margin-left: -6px;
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
    padding: 0 6px;
    margin-left: -6px;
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
    gap: 6px;
    padding: 3px 10px;
    border-radius: 999px;
    background: var(--button-bg);
    font-size: 13px;
    font-weight: 600;
    white-space: nowrap;
  }
  .status.accent {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .status.strong {
    background: rgb(0 0 6 / 80%);
    color: #fff;
  }
  .stars {
    display: inline-flex;
    gap: 2px;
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
    font-size: 13px;
  }
  .dim {
    color: var(--dim-fg);
  }
  :global(.pillbtn) {
    min-height: 30px;
    padding: 0 6px;
    margin-left: -6px;
    background: transparent;
    font: inherit;
  }
  .add-pop {
    grid-column: 1 / -1;
    display: flex;
    flex-direction: column;
    gap: 2px;
    width: min(288px, 100%);
    padding: 8px;
    margin: 2px 0 4px;
    border-radius: var(--radius-md);
    background: var(--popover-bg);
    box-shadow: var(--shadow-md);
  }
  .add-pop .name {
    margin: 0;
    padding: 0 10px;
    min-height: 36px;
    background: var(--entry-bg);
  }
  .cap {
    margin: 8px 8px 4px;
    font-size: 12px;
    font-weight: 800;
    color: var(--dim-fg);
  }
  .menu-item {
    display: flex;
    align-items: center;
    justify-content: flex-start;
    gap: 10px;
    min-height: 36px;
    padding: 0 10px;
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
    margin: 6px 8px;
    font-size: 13px;
    line-height: 1.4;
  }
  .add-actions {
    display: flex;
    gap: 8px;
    justify-content: flex-end;
    margin-top: 4px;
  }
  .error {
    margin: 4px 8px;
    color: var(--destructive);
    font-size: 13px;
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
