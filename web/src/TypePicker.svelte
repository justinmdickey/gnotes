<script lang="ts">
  import { api, ApiError } from "./lib/api";
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import { app } from "./lib/store.svelte";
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
    /** The notebook the note is in, for its default type (phase 3). */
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
</script>

<Dialog title="Note Type" onclose={onclose}>
  <div class="choices" role="radiogroup" aria-label="Note type">
    <label class="choice">
      <input type="radio" name="type" checked={choice === null} onchange={() => (choice = null)} />
      <span class="lbl">No type<span class="sub dim">A plain note, as now</span></span>
    </label>
    {#each list as t (t.id)}
      <label class="choice">
        <input type="radio" name="type" checked={choice === t.id} onchange={() => (choice = t.id)} />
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
  {#if error}<p class="error">{error}</p>{/if}
  <p class="hint dim">
    The note's text stays as it is.{#if chosen && choice !== current}{" "}{chosen.name} adds {chosen.properties.length} empty {chosen.properties.length === 1 ? "property" : "properties"} above it.{/if}
  </p>
  {#snippet actions()}
    <button onclick={onclose}>Cancel</button>
    <button class="suggested" disabled={choice === current} onclick={() => (onpick(choice), onclose())}>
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
    gap: 2px;
  }
  .choice {
    display: flex;
    align-items: center;
    gap: 12px;
    min-height: 54px;
    padding: 6px 10px;
    border-radius: var(--radius-sm);
    cursor: pointer;
  }
  .choice:hover {
    background: var(--hover);
  }
  .lbl {
    display: flex;
    flex-direction: column;
    gap: 1px;
    min-width: 0;
    font-weight: 600;
  }
  .tname {
    display: inline-flex;
    align-items: center;
    gap: 7px;
  }
  .sub {
    font-size: 13px;
    font-weight: 400;
  }
  .more {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 2px;
    margin-top: 10px;
  }
  .more button {
    display: inline-flex;
    align-items: center;
    gap: 10px;
  }
  .hint {
    margin: 10px 4px 0;
    font-size: 13px;
    line-height: 1.45;
  }
  .error {
    color: var(--destructive);
    font-size: 13px;
  }
  .dim {
    color: var(--dim-fg);
  }
</style>
