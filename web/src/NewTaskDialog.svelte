<script lang="ts">
  import { api, ApiError } from "./lib/api";
  import Dialog from "./lib/Dialog.svelte";
  import { app, navigate } from "./lib/store.svelte";
  import { refreshTasks } from "./lib/tasks.svelte";
  import { toast } from "./lib/ui.svelte";
  import type { When } from "./lib/dates";
  import { offerPush } from "./lib/reminders.svelte";
  import WhenPicker from "./lib/WhenPicker.svelte";

  /** A task in one step, from the tab bar's + or Tasks: it goes on the end of your Inbox note. */
  let { onclose }: { onclose: () => void } = $props();

  let text = $state("");
  let when = $state<When | null>(null);
  let error = $state("");
  let busy = $state(false);
  let field = $state<HTMLInputElement>();

  async function add(e: SubmitEvent) {
    e.preventDefault();
    if (!text.trim() || busy) return;
    busy = true;
    try {
      const { note } = await api.addTask(text.trim(), when);
      onclose();
      void refreshTasks();
      if (when?.time) offerPush();
      toast("Added to Inbox", { label: "Show", run: () => navigate(app.view.kind === "tasks" ? app.view : { kind: "root" }, note) });
    } catch (err) {
      error = err instanceof ApiError ? err.message : "Tasks can't be added offline yet";
    } finally {
      busy = false;
    }
  }
</script>

<Dialog title="New Task" {onclose}>
  <form id="new-task" onsubmit={add}>
    <!-- svelte-ignore a11y_autofocus -->
    <input bind:this={field} placeholder="What needs doing?" aria-label="Task" bind:value={text} autofocus enterkeyhint="done" />
    <!-- Picking hands the cursor back to the field, so Enter still adds the task. -->
    <WhenPicker bind:when onpick={() => field?.focus()}>
      {#snippet where()}Goes to your <strong>Inbox</strong> note.{/snippet}
    </WhenPicker>
    {#if error}<p class="error">{error}</p>{/if}
  </form>
  {#snippet actions()}
    <button onclick={onclose}>Cancel</button>
    <button class="suggested" type="submit" form="new-task" disabled={!text.trim() || busy}>Add</button>
  {/snippet}
</Dialog>

<style>
  input {
    width: 100%;
  }

  form :global(.summary strong) {
    color: var(--accent);
  }

  .error {
    color: var(--destructive);
  }
</style>
