<script lang="ts">
  import Dialog from "./Dialog.svelte";
  import { rank } from "./quickOpen";
  import { app, openNote } from "./store.svelte";

  let { onclose }: { onclose: () => void } = $props();

  let q = $state("");
  let hi = $state(0);
  const results = $derived(rank(app.tree.notes, q));
  $effect(() => {
    q;
    hi = 0;
  });

  const nbName = (id: string | null) => (id ? (app.tree.notebooks.find((n) => n.id === id)?.name ?? "") : "");

  function open(i: number) {
    const note = results[i];
    if (!note) return;
    openNote(note.id);
    onclose();
  }

  function onkey(e: KeyboardEvent) {
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      if (!results.length) return;
      const step = e.key === "ArrowDown" ? 1 : -1;
      hi = (hi + step + results.length) % results.length;
    } else if (e.key === "Enter") {
      e.preventDefault();
      open(hi);
    }
  }
</script>

<Dialog {onclose}>
  <!-- svelte-ignore a11y_autofocus -->
  <input class="query" type="text" bind:value={q} placeholder="Open a note…" aria-label="Open a note" autofocus onkeydown={onkey} />
  {#if results.length}
    <ul class="results" role="listbox" aria-label="Notes">
      {#each results as n, i (n.id)}
        <!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
        <li
          role="option"
          aria-selected={i === hi}
          class="row"
          class:hi={i === hi}
          onmouseenter={() => (hi = i)}
          onclick={() => open(i)}
        >
          <span class="label">{n.title || "New Note"}</span>
          {#if nbName(n.notebook_id)}<span class="nb">{nbName(n.notebook_id)}</span>{/if}
        </li>
      {/each}
    </ul>
  {:else if q.trim()}
    <div class="none dim">No notes match</div>
  {/if}
</Dialog>

<style>
  .query {
    width: 100%;
    margin-bottom: var(--space-lg);
  }

  .results {
    list-style: none;
    margin: 0;
    padding: 0;
  }

  .row {
    display: flex;
    align-items: center;
    gap: var(--space-lg);
    height: 40px;
    padding: 0 var(--space-lg);
    border-radius: var(--radius-sm);
    cursor: pointer;
  }

  .row.hi {
    background: var(--accent-soft);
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
    color: var(--dim-fg);
  }

  .none {
    padding: var(--space-lg);
    text-align: center;
  }
</style>
