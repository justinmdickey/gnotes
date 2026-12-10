<script lang="ts">
  import { api, ApiError } from "./lib/api";
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import { app, refreshTree } from "./lib/store.svelte";
  import { refreshTypes, propSummary, typeIcon, typeById, typesState } from "./lib/types.svelte";
  import TypeEditor from "./TypeEditor.svelte";

  let {
    current,
    notebook,
    isOwner,
    onpick,
    onclose,
  }: {
    /** The note's type id now, or null. */
    current: string | null;
    /** The notebook the note is in, for its default type. */
    notebook?: string | null;
    isOwner: boolean;
    onpick: (id: string | null) => void;
    onclose: () => void;
  } = $props();

  // Types the note's owner has that you can see, which is every live type here except other people's
  // unless the note already uses one of those.
  const list = $derived(
    typesState.list
      .filter((t) => !t.deleted && (t.mine || t.id === current))
      .sort((a, b) => a.position - b.position || a.name.localeCompare(b.name)),
  );
  // svelte-ignore state_referenced_locally
  let choice = $state<string | null>(current);
  const chosen = $derived(typeById(choice));
  const offline = $derived(app.status !== "online");
  let editing = $state(false);
  let busy = $state(false);
  let error = $state("");
  const hasStarters = $derived(["Book", "Recipe", "Plant"].some((n) => typesState.list.some((t) => t.mine && !t.deleted && t.name === n)));

  async function starters() {
    busy = true;
    error = "";
    try {
      await api.starterTypes();
      await refreshTypes();
    } catch (e) {
      error = e instanceof ApiError ? e.message : "Couldn't reach the server";
    } finally {
      busy = false;
    }
  }
  const name = $derived(chosen?.name ?? "No type");

  // "New notes in <Notebook> start as a <Type>": the notebook's owner sets it, saved with Use.
  const nb = $derived(notebook ? app.tree.notebooks.find((n) => n.id === notebook) : undefined);
  const canDefault = $derived(isOwner && !!nb && nb.role === "owner" && !!chosen && !offline);
  const defaultNow = $derived(!!chosen && nb?.default_type_id === chosen.id);
  let asDefault = $state<boolean | null>(null);
  const wantDefault = $derived(asDefault ?? defaultNow);
  const pick = (id: string | null) => {
    choice = id;
    asDefault = null;
  };
  async function use() {
    if (canDefault && nb && wantDefault !== defaultNow) {
      try {
        await api.setDefaultType(nb.id, wantDefault ? choice : null);
        await refreshTree();
      } catch (e) {
        error = e instanceof ApiError ? e.message : "Couldn't reach the server";
        return;
      }
    }
    if (choice !== current) onpick(choice);
    onclose();
  }
</script>

<Dialog title="Note Type" onclose={onclose}>
  <div class="choices" role="radiogroup" aria-label="Note type">
    <label class="choice">
      <input type="radio" name="type" checked={choice === null} onchange={() => pick(null)} />
      <span class="lbl">No type<span class="sub dim">A plain note, as now</span></span>
    </label>
    {#each list as t (t.id)}
      <label class="choice">
        <input type="radio" name="type" checked={choice === t.id} onchange={() => pick(t.id)} />
        <span class="lbl"><span class="tname"><Icon name={typeIcon(t.icon)} size={14} />{t.name}</span><span class="sub dim">{propSummary(t)}</span></span>
      </label>
    {/each}
  </div>
  {#if isOwner}
    <div class="more">
      <button class="flat accent" disabled={offline} onclick={() => (editing = true)}><Icon name="plus" />New Type</button>
      {#if !hasStarters}
        <button class="flat accent" disabled={offline || busy} onclick={starters}><Icon name="plus" />Add Starter Types</button>
      {/if}
      {#if offline}<span class="dim sub">Needs a connection</span>{/if}
    </div>
  {/if}
  {#if canDefault && nb && chosen}
    <label class="default"><input type="checkbox" checked={wantDefault} onchange={(e) => (asDefault = e.currentTarget.checked)} />New notes in {nb.name} start as a {chosen.name}</label>
  {/if}
  {#if error}<p class="error">{error}</p>{/if}
  <p class="hint dim">
    The note's text stays as it is.{#if chosen && choice !== current}{" "}{chosen.name} adds {chosen.properties.length} empty {chosen.properties.length === 1 ? "property" : "properties"} above it.{/if}{#if canDefault && nb && chosen}{" "}{choice !== current ? "…and new" : "New"} notes in {nb.name} can start as a {chosen.name}.{/if}
  </p>
  {#snippet actions()}
    <button onclick={onclose}>Cancel</button>
    <button class="suggested" disabled={choice === current && wantDefault === defaultNow} onclick={use}>
      {choice === null ? "Use No Type" : `Use ${name}`}
    </button>
  {/snippet}
</Dialog>

{#if editing}
  <TypeEditor
    onclose={() => (editing = false)}
    onsaved={(t) => {
      choice = t.id;
      editing = false;
    }}
  />
{/if}

<style>
  .choices {
    display: flex;
    flex-direction: column;
    gap: var(--space-2xs);
  }
  .choice {
    display: flex;
    align-items: center;
    gap: var(--space-lg);
    min-height: 54px;
    padding: var(--space-sm) var(--space-md);
    border-radius: var(--radius-sm);
    cursor: pointer;
  }
  .choice:hover {
    background: var(--hover);
  }
  .lbl {
    display: flex;
    flex-direction: column;
    gap: var(--space-2xs);
    min-width: 0;
    font-weight: 600;
  }
  .tname {
    display: inline-flex;
    align-items: center;
    gap: var(--space-sm);
  }
  .sub {
    font-size: var(--text-sm);
    font-weight: 400;
  }
  .more {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: var(--space-2xs);
    margin-top: var(--space-md);
  }
  .more button {
    display: inline-flex;
    align-items: center;
    gap: var(--space-md);
  }
  .default {
    display: flex;
    align-items: center;
    gap: var(--space-md);
    margin: var(--space-lg) var(--space-xs) 0;
    font-size: var(--text-sm);
  }
  .hint {
    margin: var(--space-md) var(--space-xs) 0;
    font-size: var(--text-sm);
    line-height: 1.45;
  }
  .error {
    color: var(--destructive);
    font-size: var(--text-sm);
  }
  .dim {
    color: var(--dim-fg);
  }
</style>
