<script lang="ts">
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import { app } from "./lib/store.svelte";

  let {
    noteId,
    propName,
    exclude = [],
    onpick,
    onclose,
  }: {
    /** The note being edited, which can't link to itself. */
    noteId: string;
    propName: string;
    /** Notes already linked, which a multi link doesn't list twice. */
    exclude?: string[];
    onpick: (id: string) => void;
    onclose: () => void;
  } = $props();

  let q = $state("");
  // From the cached tree, so it works offline: most recently edited first, without the note itself.
  const results = $derived(
    app.tree.notes
      .filter((n) => n.id !== noteId && !exclude.includes(n.id) && (!q.trim() || (n.title || "New Note").toLowerCase().includes(q.trim().toLowerCase())))
      .sort((a, b) => b.updated_at - a.updated_at)
      .slice(0, 60),
  );
  const nbName = (id: string | null) => (id ? (app.tree.notebooks.find((n) => n.id === id)?.name ?? "") : "");
</script>

<Dialog title="Link to a note" {onclose}>
  <!-- svelte-ignore a11y_autofocus -->
  <input class="search" type="search" bind:value={q} placeholder="Search notes" aria-label="Search notes for {propName}" autofocus />
  <ul class="boxed-list results" aria-label="Notes">
    {#each results as n (n.id)}
      <li>
        <button class="flat row" onclick={() => (onpick(n.id), onclose())}>
          <Icon name="note" />
          <span class="label">{n.title || "New Note"}</span>
          {#if nbName(n.notebook_id)}<span class="dim nb">{nbName(n.notebook_id)}</span>{/if}
        </button>
      </li>
    {:else}
      <li class="none dim">No notes match</li>
    {/each}
  </ul>
  {#snippet actions()}
    <button onclick={onclose}>Cancel</button>
  {/snippet}
</Dialog>

<style>
  .search {
    width: 100%;
    margin-bottom: var(--space-md);
  }
  .results {
    max-height: min(48vh, 420px);
    overflow-y: auto;
  }
  .row {
    width: 100%;
    justify-content: flex-start;
    gap: var(--space-lg);
    min-height: 48px;
    padding: 0 var(--space-lg);
    border-radius: 0;
    font-weight: 500;
    text-align: left;
  }
  .row :global(svg) {
    flex: none;
    color: var(--accent);
  }
  .label {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .nb {
    flex: none;
    font-size: var(--text-sm);
    font-weight: 400;
  }
  .none {
    padding: var(--space-lg);
    text-align: center;
  }
</style>
