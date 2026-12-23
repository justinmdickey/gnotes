<script lang="ts">
  import Dialog from "./Dialog.svelte";
  import Icon from "./Icon.svelte";
  import { dismiss, doneReminder, enablePush, openReminder, push, reminderLine, reminders, snoozeReminder } from "./reminders.svelte";
  import { dismissToast, holdToast, media, releaseToast, rise, ui } from "./ui.svelte";

  /** The reminder showing: the oldest that came in while the app was open. */
  const alert = $derived(reminders.alerts[0]);
</script>

<!-- A reminder that came while the app was open stays until it's dealt with. -->
{#if alert}
  {#key `${alert.note}:${alert.line}`}
    <div class="reminder-alert" class:phone={media.phone} role="alert" transition:rise>
      <div class="head">
        <span class="badge"><Icon name="bell" /></span>
        <button class="flat what" onclick={() => (dismiss(alert), openReminder(alert))}>
          <strong>{alert.text}</strong>
          <span>{reminderLine(alert)}</span>
        </button>
        <button class="flat icon circular close" aria-label="Dismiss" onclick={() => dismiss(alert)}><Icon name="close" /></button>
      </div>
      <div class="acts">
        <button class="snooze" onclick={() => snoozeReminder(alert)}>Snooze 10 min</button>
        {#if alert.can_tick}
          <button class="suggested" onclick={() => doneReminder(alert)}><Icon name="check" />Done</button>
        {/if}
      </div>
    </div>
  {/key}
{/if}

{#if reminders.askPush}
  <Dialog title="Get reminders on this phone?" onclose={() => (reminders.askPush = false)}>
    <div class="ask-push">
      <span class="big-bell"><Icon name="bell" size={32} /></span>
      <p class="dim">Gnotes sends a notification when a task with a time is due, even when the app is closed.</p>
      <p class="dim small">You can change this in Account.</p>
    </div>
    {#snippet actions()}
      <button onclick={() => (reminders.askPush = false)}>Not Now</button>
      <button class="suggested" disabled={push.busy} onclick={() => enablePush().then(() => (reminders.askPush = false))}>Turn On</button>
    {/snippet}
  </Dialog>
{/if}

<!-- App-wide toasts and confirmations. -->
<div class="toasts" class:phone={media.phone} aria-live="polite">
  {#each ui.toasts as t (t.id)}
  <!-- svelte-ignore a11y_no_static_element_interactions -->
    <div class="toast" transition:rise onpointerenter={holdToast} onpointerleave={releaseToast} onfocusin={holdToast} onfocusout={releaseToast}>
      <span>{t.text}</span>
      {#if t.action}
        <button class="flat action" onclick={() => (dismissToast(t.id), t.action!.run())}>{t.action.label}</button>
      {/if}
    </div>
  {/each}
</div>

{#if ui.confirm}
  {@const c = ui.confirm}
  <Dialog title={c.title} onclose={() => c.resolve(false)}>
    {#if c.body}<p class="body dim">{c.body}</p>{/if}
    {#snippet actions()}
      <button onclick={() => c.resolve(false)}>Cancel</button>
      <button class={c.destructive ? "destructive-action" : "suggested"} onclick={() => c.resolve(true)}>{c.confirm}</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  .toasts {
    position: fixed;
    left: 0;
    right: 0;
    bottom: calc(24px + env(safe-area-inset-bottom));
    z-index: 100;
    display: grid;
    justify-items: center;
    pointer-events: none;
  }

  /* Above the phone's bottom toolbars. */
  .toasts.phone {
    bottom: calc(76px + env(safe-area-inset-bottom));
  }

  /* A reminder card sits where toasts do, so toasts move up over it. */
  :global(body:has(.reminder-alert)) .toasts {
    bottom: calc(24px + 132px + env(safe-area-inset-bottom));
  }

  :global(body:has(.reminder-alert)) .toasts.phone {
    bottom: calc(76px + 132px + env(safe-area-inset-bottom));
  }

  .reminder-alert {
    position: fixed;
    right: 24px;
    bottom: calc(24px + env(safe-area-inset-bottom));
    z-index: 101;
    display: flex;
    flex-direction: column;
    gap: 10px;
    width: min(380px, calc(100vw - 24px));
    padding: 12px;
    border-radius: var(--radius-lg);
    background: var(--toast-bg);
    color: var(--toast-fg);
    box-shadow: 0 6px 24px rgb(0 0 0 / 40%);
    outline: 1px solid rgb(255 255 255 / 12%);
    outline-offset: -1px;
  }

  /* Above the tab bar, full width. */
  .reminder-alert.phone {
    left: 12px;
    right: 12px;
    width: auto;
    bottom: calc(72px + env(safe-area-inset-bottom));
  }

  .reminder-alert .head {
    display: flex;
    align-items: center;
    gap: 10px;
  }

  .badge {
    display: grid;
    place-items: center;
    flex: none;
    width: 36px;
    height: 36px;
    border-radius: 50%;
    background: color-mix(in srgb, var(--accent-bg) 30%, transparent);
    color: var(--toast-action);
  }

  .reminder-alert .what {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    align-items: flex-start;
    gap: 1px;
    min-height: 0;
    padding: 2px 0;
    color: inherit;
    text-align: left;
  }

  .reminder-alert .what:hover {
    background: none;
  }

  .reminder-alert .what strong,
  .reminder-alert .what span {
    max-width: 100%;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .reminder-alert .what span {
    font-size: var(--text-xs);
    color: rgb(255 255 255 / 70%);
  }

  .reminder-alert .close {
    color: rgb(255 255 255 / 70%);
  }

  .reminder-alert .close:hover {
    background: rgb(255 255 255 / 12%);
  }

  .reminder-alert .acts {
    display: flex;
    gap: 8px;
  }

  .reminder-alert .acts button {
    flex: 1;
    min-height: 44px;
    gap: 6px;
  }

  .reminder-alert .snooze {
    background: rgb(255 255 255 / 12%);
    color: var(--toast-fg);
  }

  .reminder-alert .snooze:hover {
    background: rgb(255 255 255 / 18%);
  }

  .ask-push {
    display: flex;
    flex-direction: column;
    align-items: center;
    text-align: center;
  }

  .ask-push p {
    margin: 0 0 8px;
    line-height: 1.45;
  }

  .ask-push .small {
    font-size: var(--text-sm);
  }

  .big-bell {
    display: grid;
    place-items: center;
    width: 64px;
    height: 64px;
    margin: 0 0 12px;
    border-radius: 50%;
    background: var(--accent-soft);
    color: var(--accent);
  }

  /* On a note, toasts sit above its floating actions button instead of beside or on it. */
  :global(body:has(.fab-box)) .toasts.phone {
    bottom: calc(76px + var(--fab-size) + 16px + env(safe-area-inset-bottom));
  }

  /* While a voice memo records, toasts sit above its bar instead of on it. */
  :global(body:has(.recorder)) .toasts {
    bottom: calc(84px + env(safe-area-inset-bottom));
  }

  :global(body:has(.recorder)) .toasts.phone {
    bottom: calc(136px + env(safe-area-inset-bottom));
  }

  .toast {
    grid-area: 1 / 1;
    display: flex;
    align-items: center;
    gap: 12px;
    max-width: calc(100vw - 32px);
    min-height: 44px;
    padding: 6px 6px 6px 18px;
    border-radius: var(--radius-pill);
    background: var(--toast-bg);
    color: var(--toast-fg);
    box-shadow: 0 6px 24px rgb(0 0 0 / 30%);
    pointer-events: auto;
    font-weight: 600;
  }

  .toast:not(:has(.action)) {
    padding-right: 18px;
  }

  .action {
    min-height: 32px;
    border-radius: var(--radius-pill);
    color: var(--toast-action);
  }

  .action:hover {
    background: rgb(255 255 255 / 12%);
  }

  .body {
    margin: -6px 0 8px;
    text-align: center;
    line-height: 1.45;
  }
</style>
