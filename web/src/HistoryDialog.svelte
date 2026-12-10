<script lang="ts">
  import { api, ApiError, type NoteVersion } from "./lib/api";
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import { toast } from "./lib/ui.svelte";

  let {
    noteId,
    /** Whether the note's current text, for the "Current" row, read when it's tapped. */
    current,
    canRestore,
    onclose,
  }: { noteId: string; current: () => string; canRestore: boolean; onclose: () => void } = $props();

  let versions = $state<NoteVersion[] | null>(null);
  let error = $state("");
  /** The version being shown, or null for the list. */
  let shown = $state<{ id: number | null; who: string; key: string | null; when: string; text: string } | null>(null);
  let loading = $state(false);
  let restoring = $state(false);

  $effect(() => {
    const id = noteId;
    api
      .history(id)
      .then((v) => (versions = v), (err) => (error = err instanceof ApiError ? err.message : "Couldn't reach the server"));
  });

  /** "just now", "5 min ago", "2 hours ago", "3 days ago", then the date. */
  function ago(ms: number): string {
    const mins = Math.max(0, Math.round((Date.now() - ms) / 60_000));
    if (mins < 1) return "just now";
    if (mins < 60) return `${mins} min ago`;
    const hours = Math.round(mins / 60);
    if (hours < 24) return `${hours} ${hours === 1 ? "hour" : "hours"} ago`;
    const days = Math.round(hours / 24);
    if (days < 7) return `${days} ${days === 1 ? "day" : "days"} ago`;
    return new Date(ms).toLocaleDateString([], { month: "short", day: "numeric" });
  }

  const who = (v: NoteVersion) => (v.key_name ?? v.display_name) || v.user_id || "Someone";

  /** Opens the "Current" row, or fetches a saved version's text. */
  async function open(v: NoteVersion | null) {
    if (v === null) {
      shown = { id: null, who: "Current", key: null, when: "now", text: current() };
      return;
    }
    loading = true;
    try {
      const { text } = await api.historyVersion(noteId, v.id);
      shown = { id: v.id, who: who(v), key: v.key_name, when: ago(v.created_at), text };
    } catch (err) {
      toast(err instanceof ApiError ? err.message : "Couldn't reach the server");
    }
    loading = false;
  }

  /** Makes the shown version the note's text, as a new edit; open editors update live. */
  async function restore() {
    if (!shown?.id || restoring) return;
    restoring = true;
    try {
      await api.restoreVersion(noteId, shown.id);
      toast("Version restored");
      onclose();
    } catch (err) {
      toast(err instanceof ApiError ? err.message : "Couldn't reach the server");
      restoring = false;
    }
  }
</script>

<Dialog title="History" onclose={onclose}>
  {#if shown}
    <p class="state dim">{shown.key ? `Added by agent key ‘${shown.key}’` : shown.who} · {shown.when}</p>
    <pre class="version-text">{shown.text}</pre>
  {:else if error}
    <p class="state error-text">{error}</p>
  {:else if !versions}
    <p class="state dim"><span class="spinner"></span>Loading…</p>
  {:else if !versions.length}
    <p class="state dim">No versions yet — the history starts with the next edit.</p>
  {:else}
    <ul class="boxed-list">
      <li>
        <button class="flat row" onclick={() => open(null)}>
          <Icon name="note" />
          <span class="label">Current</span>
          <span class="dim when">now</span>
        </button>
      </li>
      {#each versions as v (v.id)}
        <li>
          <button class="flat row" disabled={loading} onclick={() => open(v)}>
            <Icon name={v.key_name ? "key" : "clock"} />
            <span class="label">
              {who(v)}
              {#if v.key_name}<span class="dim sub">Agent key</span>{/if}
            </span>
            <span class="dim when">{ago(v.created_at)}</span>
          </button>
        </li>
      {/each}
    </ul>
  {/if}
  {#snippet actions()}
    {#if shown}
      <button onclick={() => (shown = null)}>Back</button>
      {#if canRestore && shown.id !== null}
        <button class="suggested" disabled={restoring} onclick={restore}>Restore This Version</button>
      {/if}
    {:else}
      <button onclick={onclose}>Close</button>
    {/if}
  {/snippet}
</Dialog>

<style>
  .state {
    margin: 0 0 14px;
    font-size: var(--text-sm);
    text-align: center;
  }

  .error-text {
    color: var(--destructive);
  }

  .row {
    width: 100%;
    justify-content: flex-start;
    gap: 12px;
    min-height: 48px;
    padding: 0 14px;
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

  .label .sub {
    display: block;
    font-size: var(--text-sm);
    font-weight: 400;
  }

  .when {
    flex: none;
    font-size: var(--text-sm);
  }

  /* The version's Markdown as plain text: the app's body style, wrapping, never an editor. */
  .version-text {
    margin: 0;
    max-height: min(48vh, 420px);
    overflow-y: auto;
    font: inherit;
    white-space: pre-wrap;
    overflow-wrap: anywhere;
  }
</style>