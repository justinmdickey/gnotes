<script lang="ts">
  import { onMount, tick } from "svelte";
  import type { SnippetPart } from "./lib/api";
  import { answerParts, ask, cards, chat, endChat, startChat, titleParts, undoAction } from "./lib/ask.svelte";
  import type { AskAction } from "./lib/api";
  import AccountButton from "./lib/AccountButton.svelte";
  import Icon from "./lib/Icon.svelte";
  import StatusPage from "./lib/StatusPage.svelte";
  import { app, navigate, openNote, pathOf, viewTitle } from "./lib/store.svelte";
  import { media, scrollEdge, toast } from "./lib/ui.svelte";

  /**
   * Scribe: a conversation with your notes, the app's AI search. Sending a message finds notes by
   * words and meaning, answers from them, and at a level that can act, changes your notes; each
   * change shows as a card with an Undo. Plain word search is the notes list's. What's typed and
   * the conversation live in lib/ask, so they're still here after a visit to another tab.
   */
  const ai = $derived(!!app.features.ask);
  const chatting = $derived(ai && chat.turns.length > 0);
  const level = $derived(app.user?.scribe_access ?? "add");

  let scroller = $state<HTMLElement>();
  let field = $state<HTMLInputElement>();

  // A new question goes to the top, with its answer appearing under it. Coming back to the tab shows the latest one.
  let shown = 0;
  $effect(() => {
    const n = chat.turns.length;
    if (!n || n === shown) return;
    const smooth = shown > 0;
    shown = n;
    void tick().then(() => scroller?.querySelector(".turn:last-child")?.scrollIntoView({ block: "start", behavior: smooth ? "smooth" : "instant" }));
  });

  onMount(() => {
    // A keyboard is ready to type into on wide screens; a phone's would cover the screen.
    if (!media.phone && !chatting) field?.focus();
    return () => (app.typing = false);
  });

  function send(e: SubmitEvent) {
    e.preventDefault();
    const text = chat.draft.trim();
    // A phone puts its keyboard away, so the answer has the screen.
    if (media.phone) field?.blur();
    if (!text || chat.busy) return;
    if (chatting) {
      chat.draft = "";
      void ask(text);
    } else startChat(text);
  }

  /** Where a note lives, as in search results. */
  function where(id: string) {
    const note = app.tree.notes.find((n) => n.id === id);
    if (!note) return null;
    const path = pathOf(note.notebook_id);
    return {
      icon: note.notebook_id ? ("folder" as const) : note.role === "owner" ? ("home" as const) : ("people" as const),
      text: path.length ? path.join(" › ") : note.role === "owner" ? "Notes" : `Shared by ${note.owner}`,
    };
  }

  /** An action's icon, by what it did. */
  function actionIcon(kind: string) {
    switch (kind) {
      case "created": return "note";
      case "appended": return "plus";
      case "task_added": return "checklist";
      case "task_done": return "check";
      case "replaced": return "rename";
      case "moved": return "move";
      case "trashed": return "trash";
      case "notebook_created": return "newfolder";
      case "notebook_renamed": return "rename";
      case "notebook_moved": return "move";
      case "notebook_default_type": return "newfolder";
      case "type_created": case "type_updated": return "kind_choice";
      case "props_set": return "table";
      default: return "sparkle";
    }
  }

  /** What Scribe can do at the current level, for the empty page. */
  const levelLine = $derived(
    level === "read"
      ? "Scribe can search and read your notes and answer."
      : level === "add"
        ? "Scribe can search and read your notes, and make notes and notebooks, add to notes, add and tick tasks."
        : "Scribe can search and read your notes, and also change, move and trash them, and rename notebooks.",
  );
  const examples = $derived(
    level === "read"
      ? ["Where is my garage note?", "What's due this week?"]
      : level === "add"
        ? ["Add milk to Groceries", "Make a note for the plumber's quote, $4,200"]
        : ["Tick off the oil change", "Add an emoji to each notebook"],
  );

  /** Takes one of Scribe's changes back, and strikes the card's button. */
  let undone = $state<Set<string>>(new Set());
  async function undo(turnKey: string, a: AskAction) {
    try {
      await undoAction(a);
      undone = new Set([...undone, turnKey]);
    } catch {
      toast("Couldn't undo that");
    }
  }

  /** Opens the note or notebook an action touched; task actions, at the task's line. */
  function openAction(a: AskAction) {
    if (a.kind.startsWith("type_")) return;
    if (a.kind.startsWith("notebook_")) return navigate({ kind: "notebook", id: a.note });
    if (a.line != null) app.jump = { note: a.note, line: a.line };
    openNote(a.note);
  }
</script>

{#snippet marked(parts: SnippetPart[])}{#each parts as part, i (i)}{#if part.hit}<mark>{part.text}</mark>{:else}{part.text}{/if}{/each}{/snippet}

<!-- What Scribe did in a turn: an icon, the note's title, the text it wrote, and an Undo. -->
{#snippet actionCard(key: string, a: AskAction)}
  <div class="action" class:undone={undone.has(key)}>
    <button class="flat body" onclick={() => openAction(a)}>
      <Icon name={actionIcon(a.kind)} />
      <span class="a">
        <span class="t">{a.title || "New Note"}</span>
        {#if a.text}<span class="dim sub">{a.text}</span>{/if}
      </span>
    </button>
    {#if !undone.has(key)}
      <button class="flat" onclick={() => undo(key, a)}>Undo</button>
    {/if}
  </div>
{/snippet}

<!-- A found note: its number, title, the passage that matched, and where it lives. -->
{#snippet card(id: string, title: SnippetPart[], snippet: SnippetPart[], n: number)}
  {@const place = where(id)}
  <li>
    <button class="flat card" onclick={() => openNote(id)}>
      <span class="head">
        <span class="num" aria-hidden="true">{n}</span>
        <span class="t">{#if title.length}{@render marked(title)}{:else}New Note{/if}</span>
      </span>
      {#if snippet.length}<span class="dim snippet">{@render marked(snippet)}</span>{/if}
      {#if place}<span class="where dim"><Icon name={place.icon} size={12} /><span>{place.text}</span></span>{/if}
    </button>
  </li>
{/snippet}

<section>
  <header class="headerbar">
    <div class="start"></div>
    <div class="title"><strong>{viewTitle(app.view, app.tree)}</strong></div>
    <div class="end">
      {#if chatting}
        <button class="flat icon new-chat" title="New chat" aria-label="New chat" onclick={() => (endChat(), field?.focus())}>
          <Icon name="newchat" />
        </button>
      {/if}
      <AccountButton class="phone-only" />
    </div>
  </header>

  <div class="scroll" use:scrollEdge bind:this={scroller}>
    {#if chatting}
      <div class="turns">
        {#each chat.turns as turn, i (i)}
          <section class="turn" aria-busy={!turn.cited && !turn.error}>
            <p class="question">{turn.question}</p>
            {#each turn.actions as a, j (j)}
              {@render actionCard(`${i}:${j}`, a)}
            {/each}
            {#if turn.error}
              <p class="error">{turn.error}</p>
            {:else}
              <!-- Scribe searches only when it needs to, so a turn may find no notes at all. -->
              {@const n = turn.notes?.length ?? 0}
              {#if turn.answer}
                <p class="answer">{#each answerParts(turn) as part, j (j)}{#if "n" in part}<button class="cite" title={part.title || "New Note"} onclick={() => openNote(part.note)}>{part.n}</button>{:else}{part.text}{/if}{/each}</p>
              {:else if !turn.cited}
                <p class="dim status"><span class="spinner"></span> {n ? `Reading ${n === 1 ? "1 note" : `${n} notes`}…` : "Thinking…"}</p>
              {:else if turn.none && n}
                <p class="dim status">Your notes don't seem to say. These came closest:</p>
              {:else if turn.none && !turn.actions.length}
                <p class="dim status">Nothing in your notes matches that. Try asking another way.</p>
              {/if}
              {#if n}
                <ul class="boxed-list cards">
                  {#each cards(turn) as note (note.n)}
                    {@render card(note.note, note.title ? titleParts(note.title, turn.terms) : [], note.snippet, note.n)}
                  {/each}
                </ul>
              {/if}
            {/if}
          </section>
        {/each}
      </div>
      {#if chat.turns.some((t) => t.answer)}
        <p class="dim disclaimer">Written by AI from your notes. It can get things wrong.</p>
      {/if}
    {:else if ai}
      <StatusPage icon="sparkle" title="Scribe" description={levelLine} fill>
        {#each examples as e (e)}
          <button class="suggested chip" onclick={() => startChat(e)}>{e}</button>
        {/each}
      </StatusPage>
    {:else}
      <StatusPage icon="sparkle" title="Scribe Isn't Set Up" description="An admin can turn on Semantic Search and Summaries in Settings." fill />
    {/if}
  </div>

  {#if ai}
    <form class="composer" onsubmit={send}>
      <label class="field">
        <Icon name="sparkle" />
        <input
          bind:this={field}
          bind:value={chat.draft}
          placeholder={chatting ? "Ask a follow-up…" : "Ask or tell Scribe…"}
          aria-label={chatting ? "Ask a follow-up" : "Ask or tell Scribe"}
          enterkeyhint="send"
          maxlength="1000"
          onfocus={() => (app.typing = media.phone)}
          onblur={() => (app.typing = false)}
        />
      </label>
      <button class="suggested icon circular send" type="submit" title="Send to Scribe" aria-label="Send to Scribe" disabled={chat.busy || !chat.draft.trim()}>
        <Icon name="send" />
      </button>
    </form>
  {/if}
</section>

<style>
  section {
    position: relative;
    display: flex;
    flex-direction: column;
    height: 100%;
    background: var(--view-bg);
  }

  /* Wide screens lay the headerbar out as one row; the groups only matter on phones. */
  .start,
  .end {
    display: contents;
  }

  .scroll {
    flex: 1;
    overflow-y: auto;
    padding: 4px 12px 16px;
  }

  .turn {
    /* Room above a new question when it scrolls to the top. */
    scroll-margin-top: 8px;
  }

  .turn + .turn {
    margin-top: 22px;
    padding-top: 18px;
    border-top: 1px solid var(--border);
  }

  /* What was asked, like a sent message: on the right, in a soft accent bubble. */
  .question {
    width: fit-content;
    max-width: 85%;
    margin: 8px 0 12px auto;
    padding: 8px 12px;
    border-radius: var(--radius-lg) var(--radius-lg) var(--radius-sm) var(--radius-lg);
    background: var(--accent-soft);
    font-weight: 600;
    overflow-wrap: anywhere;
  }

  .status {
    display: flex;
    align-items: center;
    gap: 10px;
    margin: 4px 0 12px;
  }

  .error {
    color: var(--destructive);
  }

  /* Plain text from the model, so its line breaks and "- " lists show as written. */
  .answer {
    margin: 0 0 12px;
    line-height: 1.5;
    white-space: pre-line;
    overflow-wrap: anywhere;
  }

  /* A citation: the note's number, small and round, in the accent color since it links somewhere. */
  .cite,
  .num {
    display: inline-grid;
    place-items: center;
    min-width: 20px;
    min-height: 20px;
    padding: 0 5px;
    border-radius: var(--radius-pill);
    background: var(--accent-soft);
    color: var(--accent);
    font-size: var(--text-xs);
    font-weight: 700;
    line-height: 1;
  }

  .cite {
    margin: 0 1px 0 3px;
    vertical-align: 0.1em;
  }

  .card {
    width: 100%;
    flex-direction: column;
    align-items: stretch;
    gap: 3px;
    padding: 10px 14px;
    border-radius: 0;
    font-weight: 400;
    text-align: left;
  }

  .card:active:not(:disabled) {
    transform: none;
  }

  .head {
    display: flex;
    align-items: center;
    gap: 8px;
    min-width: 0;
    font-weight: 700;
  }

  .num {
    flex: none;
  }

  .head .t {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .snippet {
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    overflow: hidden;
    overflow-wrap: anywhere;
    font-size: var(--text-sm);
  }

  /* Matched words, marked like search results. */
  .card mark {
    padding: 0 2px;
    border-radius: 3px;
    background: var(--highlight-bg);
    color: var(--highlight-fg);
    box-decoration-break: clone;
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

  .disclaimer {
    margin: 14px 0 0;
    font-size: var(--text-sm);
  }

  /* What Scribe did: a row like a found note's card, with an Undo beside it. */
  .action {
    display: flex;
    align-items: center;
    gap: 8px;
    margin: 0 0 12px;
    padding: 10px 14px;
    border-radius: var(--radius);
    background: var(--view-bg);
    box-shadow: inset 0 0 0 1px var(--border);
  }

  .action .body {
    flex: 1;
    min-width: 0;
    flex-direction: row;
    align-items: center;
    justify-content: flex-start;
    gap: 10px;
    padding: 0;
    text-align: left;
  }

  .action .a {
    display: flex;
    flex-direction: column;
    min-width: 0;
  }

  .action .t {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
    font-weight: 700;
  }

  .action .sub {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .action.undone {
    opacity: 0.55;
  }

  /* The empty page's example chips: suggested buttons, wrapped. */
  .chip {
    margin: 8px 8px 0 0;
  }

  /* The one field, pinned under the results or the conversation, with send beside it. */
  .composer {
    flex: none;
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 8px 12px 10px;
  }

  .field {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 0 4px 0 12px;
    border-radius: var(--radius);
    background: var(--entry-bg);
    color: var(--dim-fg);
    transition: box-shadow var(--fast) ease;
  }

  .field:focus-within {
    box-shadow: 0 0 0 2px color-mix(in srgb, var(--accent-bg) 60%, transparent);
  }

  .field input {
    flex: 1;
    min-width: 0;
    background: transparent;
    padding-left: 0;
    box-shadow: none;
    color: var(--fg);
  }

  /* As tall as the field, so the two line up. */
  .send {
    flex: none;
    width: 40px;
    min-height: 40px;
  }

  /* The page keeps a readable width in the middle of the pane, like a folder page. */
  @media (min-width: 701px) {
    .composer {
      padding-inline: max(12px, calc((100% - 720px) / 2));
    }
  }

  @media (max-width: 700px) {
    /* Three columns, so the title sits in the middle of the screen whatever buttons are on each side. */
    .headerbar {
      display: grid;
      grid-template-columns: 1fr minmax(0, auto) 1fr;
    }

    .start,
    .end {
      display: flex;
      align-items: center;
      gap: 4px;
    }

    .end {
      justify-content: flex-end;
    }

    .headerbar .title {
      align-items: center;
      text-align: center;
    }

    .scroll {
      padding: 4px 16px 16px;
    }

    .composer {
      padding: 8px 16px 10px;
    }

    .field input {
      min-height: 42px;
    }

    .send {
      width: 42px;
      min-height: 42px;
    }

    .card {
      padding: 12px 16px;
    }

    .head .t {
      font-size: var(--text-lg);
    }
  }
</style>
