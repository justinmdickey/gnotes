<script lang="ts">
  import type { Snippet } from "svelte";
  import Icon from "./Icon.svelte";
  import { atOf, dueLabel, inDays, isoDay, isoTime, nextDate, repeatLabel, timeLabel, weekend, type Repeat, type When } from "./dates";

  /**
   * When a task is due, in chips: a day, a time to be reminded (or a timer: in 10 minutes), and a
   * repeat. Used by New Task and by a task's Reminder sheet in a note. `where` ends the summary line.
   */
  let { when = $bindable(), onpick, where }: { when: When | null; onpick?: () => void; where?: Snippet } = $props();

  /** The timer picked, in minutes: it sets the day and time itself, and doesn't repeat. */
  let timer = $state<number | null>(null);
  let datePicker = $state<HTMLInputElement>();
  let timePicker = $state<HTMLInputElement>();

  const days = [
    { label: "Today", value: inDays(0) },
    { label: "Tomorrow", value: inDays(1) },
    { label: "Weekend", value: weekend() },
    { label: "Next Week", value: inDays(7) },
  ];
  const timers = [
    { label: "In 10 min", minutes: 10 },
    { label: "In 30 min", minutes: 30 },
    { label: "In 1 hour", minutes: 60 },
  ];
  const repeats: { label: string; value: Repeat | null }[] = [
    { label: "Never", value: null },
    { label: "Daily", value: "day" },
    { label: "Weekdays", value: "weekday" },
    { label: "Weekly", value: "week" },
    { label: "Monthly", value: "month" },
  ];

  const date = $derived(when?.date ?? null);
  const time = $derived(when?.time ?? null);
  const repeat = $derived(when?.repeat ?? null);
  /** A date the day chips don't name, picked from the calendar. */
  const otherDate = $derived(date && !days.some((d) => d.value === date) && timer === null ? date : null);

  function set(next: When | null) {
    when = next;
    onpick?.();
  }

  function pickDay(value: string | null) {
    timer = null;
    set(value ? { date: value, time, repeat } : null);
  }

  function pickTimer(minutes: number) {
    const at = new Date(Date.now() + minutes * 60_000);
    timer = minutes;
    set({ date: isoDay(at), time: isoTime(at), repeat: null });
  }

  function noTime() {
    timer = null;
    if (date) set({ date, time: null, repeat });
  }

  function pickRepeat(value: Repeat | null) {
    if (date) set({ date, time, repeat: value });
  }

  function open(input: HTMLInputElement | undefined, value: string) {
    if (!input) return;
    input.value = value;
    try {
      input.showPicker();
    } catch {
      input.focus();
    }
  }

  /** "today", "tomorrow", "Thursday, Dec 10". */
  function dayWords(d: string) {
    const label = dueLabel(d).text;
    if (label === "Today" || label === "Tomorrow") return label.toLowerCase();
    return atOf(d, null).toLocaleDateString([], { weekday: "long", month: "short", day: "numeric" });
  }

  const summary = $derived.by(() => {
    if (!date) return null;
    if (timer !== null && time) return { icon: "timer" as const, text: `Reminds you in ${timer < 60 ? `${timer} minutes` : "1 hour"}, at ${timeLabel(time)}.` };
    if (repeat) {
      const at = time ? ` at ${timeLabel(time)}` : "";
      const on = repeat === "week" ? ` on ${atOf(date, null).toLocaleDateString([], { weekday: "long" })}` : "";
      const next = nextDate(date, repeat, date);
      return { icon: "repeat" as const, text: `${repeatLabel(repeat)}${on}${at}. Ticking it moves it to ${dayWords(next)}.` };
    }
    if (time) return { icon: "bell" as const, text: `Reminds you ${dayWords(date)} at ${timeLabel(time)}.` };
    return { icon: "calendar" as const, text: `Due ${dayWords(date)}.` };
  });
</script>

<div class="when">
  <div class="label">Due</div>
  <div class="chips" role="group" aria-label="Due">
    <button type="button" class="chip" class:on={!date} aria-pressed={!date} onclick={() => pickDay(null)}>No Date</button>
    {#each days as d (d.label)}
      {@const on = date === d.value && timer === null}
      <button type="button" class="chip" class:on aria-pressed={on} onclick={() => pickDay(d.value)}>{d.label}</button>
    {/each}
    <button type="button" class="chip" class:on={!!otherDate} aria-pressed={!!otherDate} onclick={() => open(datePicker, date ?? inDays(0))}>
      {otherDate ? atOf(otherDate, null).toLocaleDateString([], { weekday: "short", month: "short", day: "numeric" }) : "Pick a Date…"}
    </button>
  </div>

  <div class="label">Remind me</div>
  <div class="chips" role="group" aria-label="Remind me">
    <button type="button" class="chip" class:on={!time} aria-pressed={!time} disabled={!date && timer === null} onclick={noTime}>No Time</button>
    {#each timers as t (t.minutes)}
      {@const on = timer === t.minutes}
      <button type="button" class="chip" class:on aria-pressed={on} onclick={() => pickTimer(t.minutes)}><Icon name="timer" size={14} />{t.label}</button>
    {/each}
    <button type="button" class="chip" class:on={!!time && timer === null} aria-pressed={!!time && timer === null} onclick={() => open(timePicker, time ?? "09:00")}>
      {time && timer === null ? timeLabel(time) : "At a Time…"}
    </button>
  </div>

  {#if date && timer === null}
    <div class="label">Repeat</div>
    <div class="chips" role="group" aria-label="Repeat">
      {#each repeats as r (r.label)}
        {@const on = repeat === r.value}
        <button type="button" class="chip" class:on aria-pressed={on} onclick={() => pickRepeat(r.value)}>{r.label}</button>
      {/each}
    </div>
  {/if}

  {#if summary || where}
    <p class="summary dim">
      {#if summary}<Icon name={summary.icon} size={14} />{/if}
      <span>{summary?.text ?? ""} {@render where?.()}</span>
    </p>
  {/if}
</div>

<input
  bind:this={datePicker}
  class="picker"
  type="date"
  tabindex="-1"
  aria-hidden="true"
  onchange={(e) => e.currentTarget.value && pickDay(e.currentTarget.value)}
/>
<input
  bind:this={timePicker}
  class="picker"
  type="time"
  tabindex="-1"
  aria-hidden="true"
  onchange={(e) => {
    const t = e.currentTarget.value;
    if (!t) return;
    timer = null;
    // A time alone is for today, or tomorrow once today's has passed.
    const day = date ?? (atOf(inDays(0), t) > new Date() ? inDays(0) : inDays(1));
    set({ date: day, time: t, repeat });
  }}
/>

<style>
  .label {
    margin: 14px 2px 6px;
    font-size: var(--text-xs);
    font-weight: 700;
    color: var(--dim-fg);
  }

  .chips {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
  }

  .chip {
    gap: 4px;
    min-height: 32px;
    padding: 0 12px;
    border-radius: var(--radius-pill);
    font-size: var(--text-sm);
    font-weight: 600;
    font-variant-numeric: tabular-nums;
  }

  .chip.on {
    background: var(--accent-bg);
    color: var(--accent-fg);
  }

  .summary {
    display: flex;
    align-items: flex-start;
    gap: 6px;
    margin: 14px 2px 0;
    font-size: var(--text-sm);
    line-height: 1.4;
  }

  .summary :global(svg) {
    flex: none;
    margin-top: 2px;
  }

  /* The native pickers open from the chips; the inputs themselves stay out of sight. */
  .picker {
    position: fixed;
    bottom: 0;
    left: 50%;
    width: 1px;
    height: 1px;
    opacity: 0;
    pointer-events: none;
  }
</style>
