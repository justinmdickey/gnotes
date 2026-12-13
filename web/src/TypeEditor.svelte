<script lang="ts">
  import { api, ApiError, type NoteType, type OptStyle, type PropIn, type PropKind } from "./lib/api";
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import { app } from "./lib/store.svelte";
  import { KIND_ICON, KIND_LABEL, refreshTypes, serverIcon, TYPE_ICONS, typeIcon } from "./lib/types.svelte";
  import { ask } from "./lib/ui.svelte";

  let {
    type,
    onclose,
    onsaved,
  }: { type?: NoteType; onclose: () => void; onsaved?: (t: NoteType) => void } = $props();

  interface Draft {
    id?: string;
    name: string;
    kind: PropKind;
    options: { id?: string; label: string; style: OptStyle }[];
    unit: string;
    unit_before: boolean;
    multi: boolean;
  }
  // svelte-ignore state_referenced_locally
  const seed = (): Draft[] =>
    (type?.properties ?? []).map((p) => ({
      id: p.id,
      name: p.name,
      kind: p.kind,
      options: (p.options ?? []).map((o) => ({ ...o })),
      unit: p.unit ?? "",
      unit_before: p.unit_before ?? false,
      multi: p.multi ?? false,
    }));
  // svelte-ignore state_referenced_locally
  let name = $state(type?.name ?? "");
  // svelte-ignore state_referenced_locally
  let icon = $state(typeIcon(type?.icon ?? "note"));
  let draft = $state<Draft[]>(seed());
  let busy = $state(false);
  let error = $state("");
  const kinds: PropKind[] = ["text", "number", "date", "daterange", "choice", "rating", "link"];
  const styles: OptStyle[] = ["plain", "accent", "strong"];
  const offline = $derived(app.status !== "online");

  function addProp() {
    draft.push({ name: "", kind: "text", options: [], unit: "", unit_before: false, multi: false });
  }
  function move(i: number, d: number) {
    const j = i + d;
    if (j < 0 || j >= draft.length) return;
    [draft[i], draft[j]] = [draft[j], draft[i]];
  }
  function moveOpt(p: Draft, i: number, d: number) {
    const j = i + d;
    if (j < 0 || j >= p.options.length) return;
    [p.options[i], p.options[j]] = [p.options[j], p.options[i]];
  }
  function setKind(p: Draft, k: PropKind) {
    p.kind = k;
    if (k === "choice" && !p.options.length) p.options = [{ label: "Yes", style: "plain" }, { label: "No", style: "plain" }];
  }

  function body(): { name: string; icon: string; properties: PropIn[] } {
    return {
      name: name.trim(),
      icon: serverIcon(icon),
      properties: draft.map((p) => {
        const out: PropIn = { name: p.name.trim(), kind: p.kind };
        if (p.id) out.id = p.id;
        if (p.kind === "choice") out.options = p.options.map((o) => ({ ...(o.id ? { id: o.id } : {}), label: o.label.trim(), style: o.style }));
        if (p.kind === "link" && !p.id) out.multi = p.multi;
        if (p.kind === "number") {
          out.unit = p.unit.trim();
          out.unit_before = p.unit_before;
        }
        return out;
      }),
    };
  }

  async function save() {
    if (!name.trim() || busy) return;
    busy = true;
    error = "";
    try {
      const saved = type ? await api.updateType(type.id, body()) : await api.createType(body());
      await refreshTypes();
      onsaved?.(saved);
      onclose();
    } catch (e) {
      error = e instanceof ApiError ? e.message : "Couldn't reach the server";
    } finally {
      busy = false;
    }
  }

  async function remove() {
    if (!type) return;
    const n = type.note_count;
    const sure = await ask({
      title: `Delete ${type.name}?`,
      body: `${n} ${n === 1 ? "note uses" : "notes use"} ${type.name}. They keep their values, shown under Other.`,
      confirm: "Delete Type",
      destructive: true,
    });
    if (!sure) return;
    try {
      await api.deleteType(type.id);
      await refreshTypes();
      onclose();
    } catch (e) {
      error = e instanceof ApiError ? e.message : "Couldn't reach the server";
    }
  }
</script>

<Dialog title={type ? "Edit Type" : "New Type"} wide {onclose}>
  <form id="type-form" class="form" onsubmit={(e) => (e.preventDefault(), save())}>
    <label class="field"><span class="dim sub">Name</span><input bind:value={name} maxlength="40" placeholder="Book" aria-label="Type name" /></label>
    <div class="icons" role="radiogroup" aria-label="Icon">
      {#each TYPE_ICONS as i (i)}
        <button type="button" class="flat icon iconpick" role="radio" aria-checked={icon === i} aria-label={i} class:on={icon === i} onclick={() => (icon = i)}><Icon name={i} size={16} /></button>
      {/each}
    </div>

    <h3 class="cap">Properties</h3>
    <ul class="plist">
      {#each draft as p, i (i)}
        <li class="prow">
          <div class="line">
            <Icon name={KIND_ICON[p.kind]} size={14} />
            <input class="pname" bind:value={p.name} maxlength="40" placeholder="Property name" aria-label="Property name" />
            {#if p.id}
              <span class="dim kindname">{KIND_LABEL[p.kind]}</span>
            {:else}
              <select bind:value={p.kind} onchange={() => setKind(p, p.kind)} aria-label="Kind">
                {#each kinds as k (k)}<option value={k}>{KIND_LABEL[k]}</option>{/each}
              </select>
            {/if}
            <button type="button" class="flat icon" title="Move up" aria-label="Move up" disabled={i === 0} onclick={() => move(i, -1)}><Icon name="arrow_up" size={14} /></button>
            <button type="button" class="flat icon" title="Move down" aria-label="Move down" disabled={i === draft.length - 1} onclick={() => move(i, 1)}><Icon name="arrow_down" size={14} /></button>
            <button type="button" class="flat icon" title="Remove" aria-label="Remove property" onclick={() => draft.splice(i, 1)}><Icon name="trash" size={14} /></button>
          </div>
          {#if p.kind === "number"}
            <div class="line sub-line">
              <input class="unit" bind:value={p.unit} maxlength="8" placeholder="Unit (min, $)" aria-label="Unit" />
              <label class="check"><input type="checkbox" bind:checked={p.unit_before} />Before the number</label>
            </div>
          {:else if p.kind === "link"}
            <div class="line sub-line">
              {#if p.id}
                <span class="dim kindname">{p.multi ? "A list of notes" : "One note"}</span>
              {:else}
                <label class="check"><input type="checkbox" bind:checked={p.multi} />More than one</label>
              {/if}
            </div>
          {:else if p.kind === "choice"}
            <ul class="opts">
              {#each p.options as o, j (j)}
                <li class="line">
                  <input class="pname" bind:value={o.label} maxlength="40" placeholder="Option" aria-label="Option label" />
                  <select bind:value={o.style} aria-label="Option style">
                    {#each styles as s (s)}<option value={s}>{s[0].toUpperCase() + s.slice(1)}</option>{/each}
                  </select>
                  <button type="button" class="flat icon" aria-label="Move option up" disabled={j === 0} onclick={() => moveOpt(p, j, -1)}><Icon name="arrow_up" size={14} /></button>
                  <button type="button" class="flat icon" aria-label="Move option down" disabled={j === p.options.length - 1} onclick={() => moveOpt(p, j, 1)}><Icon name="arrow_down" size={14} /></button>
                  <button type="button" class="flat icon" aria-label="Remove option" disabled={p.options.length === 1} onclick={() => p.options.splice(j, 1)}><Icon name="close" size={14} /></button>
                </li>
              {/each}
              <li><button type="button" class="flat addopt" onclick={() => p.options.push({ label: "", style: "plain" })}><Icon name="plus" size={14} />Add option</button></li>
            </ul>
          {/if}
        </li>
      {/each}
    </ul>
    <button type="button" class="flat accent addprop" onclick={addProp}><Icon name="plus" />Add property</button>
    {#if error}<p class="error">{error}</p>{/if}
    {#if offline}<p class="dim sub">Needs a connection</p>{/if}
  </form>
  {#snippet actions()}
    {#if type}<button class="destructive" type="button" disabled={offline} onclick={remove}>Delete Type</button>{/if}
    <button onclick={onclose}>Cancel</button>
    <button class="suggested" type="submit" form="type-form" disabled={!name.trim() || busy || offline}>{type ? "Save" : "Create"}</button>
  {/snippet}
</Dialog>

<style>
  .form {
    display: flex;
    flex-direction: column;
    gap: var(--space-md);
  }
  .field {
    display: flex;
    flex-direction: column;
    gap: var(--space-2xs);
  }
  .field input,
  .pname,
  .unit,
  select {
    min-height: 36px;
    padding: 0 var(--space-md);
    border: none;
    border-radius: var(--radius-sm);
    background: var(--entry-bg);
    color: inherit;
    font: inherit;
  }
  .sub {
    font-size: var(--text-sm);
  }
  .dim {
    color: var(--dim-fg);
  }
  .icons {
    display: flex;
    flex-wrap: wrap;
    gap: var(--space-xs);
  }
  .iconpick.on {
    background: var(--accent-soft);
    color: var(--accent);
  }
  .cap {
    margin: var(--space-md) 0 0;
    font-size: var(--text-xs);
    font-weight: 800;
    color: var(--dim-fg);
  }
  .plist,
  .opts {
    list-style: none;
    margin: 0;
    padding: 0;
    display: flex;
    flex-direction: column;
    gap: var(--space-sm);
  }
  .prow {
    padding: var(--space-md);
    border-radius: var(--radius);
    background: var(--card-bg);
    box-shadow: var(--shadow-sm);
  }
  .line {
    display: flex;
    align-items: center;
    gap: var(--space-sm);
  }
  .pname {
    flex: 1;
    min-width: 0;
  }
  .kindname {
    font-size: var(--text-sm);
    min-width: 56px;
  }
  .sub-line,
  .opts {
    margin-top: var(--space-sm);
    padding-left: var(--space-xl);
  }
  .unit {
    width: 130px;
  }
  .check {
    display: inline-flex;
    align-items: center;
    gap: var(--space-sm);
    font-size: var(--text-sm);
  }
  .addopt,
  .addprop {
    display: inline-flex;
    align-items: center;
    gap: var(--space-md);
    align-self: flex-start;
  }
  .error {
    color: var(--destructive);
    font-size: var(--text-sm);
  }
</style>
