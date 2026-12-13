<script lang="ts">
  // A start and a finish, either of which can be left empty: tap a day to start, tap another to finish. Two months
  // show side by side where there is room. Done keeps what is chosen; the two chips above clear either end.
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import { isoDay, today } from "./lib/dates";
  import { shortDate } from "./lib/types.svelte";

  let {
    name,
    start: start0,
    end: end0,
    onset,
    onclose,
  }: { name: string; start: string | null; end: string | null; onset: (start: string | null, end: string | null) => void; onclose: () => void } = $props();

  // svelte-ignore state_referenced_locally
  let start = $state<string | null>(start0);
  // svelte-ignore state_referenced_locally
  let end = $state<string | null>(end0);
  // The left month: the one holding the start, else the finish, else this one.
  // svelte-ignore state_referenced_locally
  const seed = new Date(`${start0 ?? end0 ?? today()}T12:00:00`);
  let year = $state(seed.getFullYear());
  let month = $state(seed.getMonth());

  const weekInfo = (() => {
    try {
      const l = new Intl.Locale(navigator.language) as Intl.Locale & { getWeekInfo?: () => { firstDay: number }; weekInfo?: { firstDay: number } };
      return (l.getWeekInfo?.() ?? l.weekInfo)?.firstDay ?? 7;
    } catch {
      return 7;
    }
  })();
  // Day names from the first day of the week (1 = Monday … 7 = Sunday).
  const dayNames = Array.from({ length: 7 }, (_, i) => new Date(2023, 0, 1 + ((weekInfo % 7) + i)).toLocaleDateString(undefined, { weekday: "narrow" }));

  interface Cell {
    iso: string;
    day: number;
  }
  function weeks(y: number, m: number): (Cell | null)[][] {
    const first = new Date(y, m, 1);
    const lead = (first.getDay() - (weekInfo % 7) + 7) % 7;
    const count = new Date(y, m + 1, 0).getDate();
    const cells: (Cell | null)[] = [...Array<null>(lead).fill(null), ...Array.from({ length: count }, (_, i) => ({ iso: isoDay(new Date(y, m, i + 1)), day: i + 1 }))];
    while (cells.length % 7) cells.push(null);
    return Array.from({ length: cells.length / 7 }, (_, r) => cells.slice(r * 7, r * 7 + 7));
  }
  const months = $derived([0, 1].map((k) => {
    const d = new Date(year, month + k, 1);
    return { y: d.getFullYear(), m: d.getMonth(), title: d.toLocaleDateString(undefined, { month: "long", year: "numeric" }), weeks: weeks(d.getFullYear(), d.getMonth()) };
  }));

  function step(n: number) {
    const d = new Date(year, month + n, 1);
    year = d.getFullYear();
    month = d.getMonth();
  }

  function pick(iso: string) {
    if (start && end) [start, end] = [iso, null];
    else if (start) {
      if (iso < start) start = iso;
      else end = iso;
    } else if (end) {
      if (iso <= end) start = iso;
      else end = iso;
    } else start = iso;
  }

  const within = (iso: string) => !!start && !!end && iso > start && iso < end;
  const label = (iso: string) => new Date(`${iso}T12:00:00`).toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric", year: "numeric" });
  const next = $derived(!start && !end ? "Tap a start date" : start && !end ? "Tap a finish date, or press Done to keep only the start" : !start ? "Tap a start date" : "Tap a day to choose again");
  const now = today();
</script>

<Dialog title={name} wider {onclose}>
  <div class="ends">
    <div class="end" class:set={!!start}>
      <span class="what">Started</span>
      <span class="when">{start ? shortDate(start) : "Not set"}</span>
      {#if start}<button class="clear flat icon" aria-label="Clear the start" title="Clear" onclick={() => (start = null)}><Icon name="close" size={12} /></button>{/if}
    </div>
    <span class="arrow" aria-hidden="true"><Icon name="next" size={14} /></span>
    <div class="end" class:set={!!end}>
      <span class="what">Finished</span>
      <span class="when">{end ? shortDate(end) : "Not set"}</span>
      {#if end}<button class="clear flat icon" aria-label="Clear the finish" title="Clear" onclick={() => (end = null)}><Icon name="close" size={12} /></button>{/if}
    </div>
  </div>
  <p class="hint">{next}</p>
  <div class="months">
    {#each months as mo, k (mo.title)}
      <div class="month" role="group" aria-label={mo.title}>
        <div class="mhead">
          {#if k === 0}<button class="flat icon" aria-label="Previous month" onclick={() => step(-1)}><Icon name="back" size={16} /></button>{:else}<span class="gap"></span>{/if}
          <strong>{mo.title}</strong>
          {#if k === 1 || months.length === 1}<button class="flat icon" aria-label="Next month" onclick={() => step(1)}><Icon name="next" size={16} /></button>{:else}<span class="gap"></span>{/if}
        </div>
        <div class="grid" role="grid" aria-label={mo.title}>
          {#each dayNames as d, i (i)}<span class="dow" aria-hidden="true">{d}</span>{/each}
          {#each mo.weeks as wk, wi (wi)}
            {#each wk as c, ci (ci)}
              {#if c}
                {@const isStart = c.iso === start}
                {@const isEnd = c.iso === end}
                <button
                  class="day"
                  class:edge={isStart || isEnd}
                  class:inside={within(c.iso)}
                  class:from={isStart && !!end && end !== start}
                  class:to={isEnd && !!start && end !== start}
                  class:today={c.iso === now}
                  aria-label={label(c.iso)}
                  aria-pressed={isStart || isEnd}
                  data-day={c.iso}
                  onclick={() => pick(c.iso)}
                >{c.day}</button>
              {:else}<span></span>{/if}
            {/each}
          {/each}
        </div>
      </div>
    {/each}
  </div>
  {#snippet actions()}
    <button onclick={onclose}>Cancel</button>
    <button class="suggested" onclick={() => (onset(start, end), onclose())}>Done</button>
  {/snippet}
</Dialog>

<style>
  .ends {
    display: flex;
    align-items: center;
    justify-content: center;
    gap: var(--space-sm);
  }
  .end {
    display: flex;
    align-items: center;
    gap: var(--space-sm);
    min-height: 40px;
    padding: 0 var(--space-md);
    border-radius: var(--radius-pill);
    background: var(--button-bg);
    color: var(--dim-fg);
    font-size: var(--text-sm);
  }
  .end.set {
    color: var(--fg);
  }
  .what {
    color: var(--dim-fg);
  }
  .when {
    font-weight: 700;
  }
  .arrow {
    color: var(--dim-fg);
    display: inline-flex;
  }
  .clear {
    min-height: 24px;
    min-width: 24px;
    margin-right: calc(-1 * var(--space-sm));
    color: var(--dim-fg);
  }
  .hint {
    margin: var(--space-sm) 0 var(--space-md);
    text-align: center;
    color: var(--dim-fg);
    font-size: var(--text-sm);
  }
  .months {
    display: flex;
    flex-wrap: wrap;
    gap: var(--space-lg) var(--space-xl);
    justify-content: center;
  }
  .month {
    flex: 1 1 240px;
    max-width: 280px;
  }
  .mhead {
    display: flex;
    align-items: center;
    justify-content: space-between;
    margin-bottom: var(--space-xs);
  }
  .mhead strong {
    font-size: var(--text-md);
  }
  .mhead .flat,
  .gap {
    width: 36px;
    height: 36px;
  }
  .grid {
    display: grid;
    grid-template-columns: repeat(7, 1fr);
    row-gap: 2px;
  }
  .dow {
    text-align: center;
    padding: 4px 0;
    color: var(--dim-fg);
    font-size: var(--text-xs);
    font-weight: 700;
  }
  .day {
    height: 36px;
    border-radius: 0;
    background: transparent;
    color: var(--fg);
    font-weight: 400;
    font-variant-numeric: tabular-nums;
    padding: 0;
  }
  .day:hover:not(.edge) {
    background: var(--hover);
  }
  .day.today:not(.edge) {
    color: var(--accent);
    font-weight: 800;
  }
  .day.inside {
    background: var(--accent-soft);
  }
  .day.edge {
    background: var(--accent-bg);
    color: var(--accent-fg);
    font-weight: 800;
    border-radius: var(--radius-pill);
  }
  .day.from {
    border-radius: var(--radius-pill) 0 0 var(--radius-pill);
  }
  .day.to {
    border-radius: 0 var(--radius-pill) var(--radius-pill) 0;
  }
</style>
