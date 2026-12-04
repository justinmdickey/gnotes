<script lang="ts">
  import { untrack } from "svelte";
  import { slide } from "svelte/transition";
  import { cubicOut } from "svelte/easing";
  import { api, type TagInfo, type TagNote } from "./lib/api";
  import Icon from "./lib/Icon.svelte";
  import StatusPage from "./lib/StatusPage.svelte";
  import { app, goBack, navigate, openNote, pathOf } from "./lib/store.svelte";
  import { media, scrollEdge } from "./lib/ui.svelte";

  /** The tag whose notes show, or null for the Tags page itself. */
  const tag = $derived(app.view.kind === "tag" ? app.view.tag : null);
  const title = $derived(tag === null ? "Tags" : `#${tag}`);
  /** The big title has scrolled away, so the headerbar shows the name instead. */
  let compact = $state(false);

  /** Every tag with its count, sorted by tag; null until the first load. */
  let tags = $state<TagInfo[] | null>(null);
  /** The notes holding the tag, newest first; null until the first load. */
  let notes = $state<TagNote[] | null>(null);
  /** The tag `notes` holds, so a refetch of the same tag keeps the old list showing. */
  let loadedTag: string | null = null;

  // Both lists refetch whenever the tree changes — a note's text or title edited here or on
  // another device — and again when the view moves to another tag.
  $effect(() => {
    const view = app.view;
    void app.tree;
    untrack(() => {
      if (view.kind === "tag") {
        if (loadedTag !== view.tag) {
          notes = null;
          loadedTag = view.tag;
        }
        api
          .tagNotes(view.tag)
          .then((n) => (notes = n), () => (notes ??= []));
      } else {
        api
          .tags()
          .then((t) => (tags = t), () => (tags ??= []));
      }
    });
  });

  function when(ms: number) {
    const d = new Date(ms);
    const today = new Date().toDateString() === d.toDateString();
    return today ? d.toLocaleTimeString([], { hour: "numeric", minute: "2-digit" }) : d.toLocaleDateString();
  }

  const reveal = (node: Element) => slide(node, { duration: media.reduced ? 0 : 200, easing: cubicOut });
</script>

<section>
  <header class="headerbar">
    <!-- Phones come here from the bottom of Notes. -->
    <button class="flat icon circular back-icon phone-only" title="Back" aria-label="Back" onclick={goBack}>
      <Icon name="back" />
    </button>
    <div class="title" class:shown={compact} aria-hidden={!compact}>
      <strong>{title}</strong>
    </div>
  </header>

  <div class="scroll" use:scrollEdge onscroll={(e) => (compact = e.currentTarget.scrollTop > 56)}>
    <div class="hero">
      <h1>{title}</h1>
      <span class="dim">{tag === null ? "Words after a # in your notes" : "Notes holding this tag"}</span>
    </div>

    {#if tag === null}
      {#if tags?.length}
        <ul class="boxed-list">
          {#each tags as t (t.tag)}
            <li transition:reveal>
              <button class="flat place-row" onclick={() => navigate({ kind: "tag", tag: t.tag })}>
                <Icon name="tag" />
                <span class="name">#{t.tag}</span>
                <span class="count">{t.count}</span>
                <span class="dim chev"><Icon name="next" /></span>
              </button>
            </li>
          {/each}
        </ul>
      {:else if tags}
        <StatusPage icon="tag" title="No Tags Yet" description="Write #somewhere in a note and it shows up here with its notes." tone="neutral" />
      {/if}
    {:else}
      {#if notes?.length}
        <ul class="boxed-list">
          {#each notes as n (n.id)}
            <li transition:reveal>
              <button class="flat note" onclick={() => openNote(n.id)}>
                <span class="note-title"><span class="t">{n.title || "New Note"}</span></span>
                <span class="meta">
                  <span class="time">{when(n.updated_at)}</span>
                  {#if pathOf(n.notebook_id).length}
                    <span class="where dim"><Icon name="folder" size={12} /><span>{pathOf(n.notebook_id).join(" › ")}</span></span>
                  {/if}
                </span>
              </button>
            </li>
          {/each}
        </ul>
      {:else if notes}
        <StatusPage icon="tag" title="No Notes" description="No note you can see holds #{tag}." tone="neutral" />
      {/if}
    {/if}
  </div>
</section>

<style>
  section {
    position: relative;
    display: flex;
    flex-direction: column;
    height: 100%;
    background: var(--view-bg);
  }

  /* The small headerbar title only appears once the big one scrolls away. */
  .headerbar .title {
    opacity: 0;
    transform: translateY(4px);
    transition:
      opacity var(--fast) ease,
      transform var(--fast) ease;
  }

  .headerbar .title.shown {
    opacity: 1;
    transform: none;
  }

  .scroll {
    flex: 1;
    overflow-y: auto;
    padding: 0 12px 16px;
  }

  .hero {
    display: flex;
    flex-direction: column;
    padding: 4px 4px 14px;
    animation: rise 260ms var(--ease-out) both;
  }

  .hero h1 {
    margin: 0;
    font-size: var(--text-xl);
    font-weight: 800;
    line-height: 1.2;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .hero span {
    font-size: var(--text-sm);
  }

  /* A tag row: the #tag, how many notes hold it, then where it goes. */
  .place-row {
    width: 100%;
    justify-content: flex-start;
    gap: 12px;
    min-height: 56px;
    padding: 0 14px 0 16px;
    border-radius: 0;
    font-size: var(--text-lg);
    font-weight: 500;
    text-align: left;
  }

  .place-row:active:not(:disabled) {
    transform: none;
  }

  .place-row > :global(svg:first-child) {
    flex: none;
    width: var(--icon-touch);
    height: var(--icon-touch);
    color: var(--dim-fg);
  }

  .place-row .name {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .count {
    min-width: 22px;
    padding: 1px 7px;
    border-radius: var(--radius-pill);
    font-size: var(--text-xs);
    font-weight: 700;
    color: var(--dim-fg);
    text-align: center;
  }

  .place-row .chev {
    display: flex;
  }

  /* The note rows read like the Notes list's, which is where they're opened from. */
  .note {
    width: 100%;
    flex-direction: column;
    align-items: stretch;
    gap: 3px;
    padding: 11px 14px;
    border-radius: 0;
    font-weight: 400;
    text-align: left;
  }

  .note:active:not(:disabled) {
    transform: none;
  }

  .note-title {
    display: flex;
    align-items: center;
    gap: 6px;
    min-width: 0;
    font-weight: 700;
  }

  .note-title .t {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .meta {
    display: flex;
    gap: 8px;
    font-size: var(--text-sm);
    min-width: 0;
  }

  .time {
    flex: none;
  }

  .where {
    display: flex;
    align-items: center;
    gap: 5px;
    min-width: 0;
    font-size: var(--text-xs);
    font-weight: 600;
  }

  .where span {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  @media (max-width: 700px) {
    .headerbar .title {
      align-items: center;
      text-align: center;
    }

    .scroll {
      padding: 0 16px 96px;
    }

    .place-row {
      min-height: 64px;
      padding-left: 16px;
    }

    .place-row .name {
      font-size: var(--text-lg);
    }

    .place-row > :global(svg:first-child) {
      color: var(--dim-fg);
    }

    .note {
      padding: 13px 16px;
    }

    .note-title {
      font-size: var(--text-lg);
    }
  }
</style>