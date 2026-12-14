<script lang="ts">
  import { onMount } from "svelte";
  import { fade, slide } from "svelte/transition";
  import { api, ApiError } from "./lib/api";
  import { cachedUser, closeCache, unreachable } from "./lib/offline";
  import Icon from "./lib/Icon.svelte";
  import Overlays from "./lib/Overlays.svelte";
  import QuickOpen from "./lib/QuickOpen.svelte";
  import Shortcuts from "./lib/Shortcuts.svelte";
  import StatusPage from "./lib/StatusPage.svelte";
  import { addableView, app, composeNote, goBack, importable, importNotes, openSettings, parentView, readHash, setUser, startSession, twoPane, viewTitle } from "./lib/store.svelte";
  import { sync } from "./lib/sync";
  import { easeOut, fadeIn, media, motion, page, standalone } from "./lib/ui.svelte";
  import Ask from "./Ask.svelte";
  import Editor from "./Editor.svelte";
  import Join from "./Join.svelte";
  import Login from "./Login.svelte";
  import Settings from "./Settings.svelte";
  import NewNotebookDialog from "./NewNotebookDialog.svelte";
  import NewTaskDialog from "./NewTaskDialog.svelte";
  import NoteList from "./NoteList.svelte";
  import ViewPane from "./View.svelte";
  import Sidebar from "./Sidebar.svelte";
  import Tags from "./Tags.svelte";
  import TabBar from "./TabBar.svelte";
  import Tasks from "./Tasks.svelte";
  import Trash from "./Trash.svelte";

  type Pane = "sidebar" | "list" | "editor";
  const order: Pane[] = ["sidebar", "list", "editor"];

  // The global shortcuts, the same list as the Linux app's (gtk/src/ui/window.rs); Shortcuts.svelte
  // shows it. Ctrl+K (Cmd+K on macOS) opens the quick-open palette, wherever you are in the app.
  let quickOpen = $state(false);
  let shortcuts = $state(false);
  let newTask = $state(false);
  let newNotebook = $state(false);
  function quickOpenKey(e: KeyboardEvent) {
    if (!app.user) return;
    // macOS says meta where the others say Ctrl.
    const mod = e.ctrlKey || e.metaKey;
    const key = e.key.toLowerCase();
    // Typing in a field is left alone unless a modifier is held.
    const t = e.target;
    if (!mod && !e.altKey && t instanceof HTMLElement && ["INPUT", "TEXTAREA", "SELECT"].includes(t.tagName)) return;
    if (mod && !e.shiftKey && !e.altKey && (key === "k" || key === "f")) {
      if (app.settings) return;
      // Skip if CodeMirror's Mod-k handler ran (link insertion with a selection).
      if (e.defaultPrevented) return;
      e.preventDefault();
      quickOpen = true;
    } else if (key === "n" && mod && !e.altKey && e.shiftKey) {
      e.preventDefault();
      newNotebook = true;
    } else if (key === "n" && (mod || e.altKey) && !e.shiftKey) {
      // A browser tab keeps Ctrl+N for itself, so Alt+N is the one that works there.
      e.preventDefault();
      void composeNote();
    } else if (key === "t" && (mod || e.altKey) && !e.shiftKey) {
      e.preventDefault();
      newTask = true;
    } else if (key === "," && mod && !e.shiftKey && !e.altKey) {
      e.preventDefault();
      openSettings();
    } else if ((key === "/" || key === "?") && mod && !e.altKey) {
      e.preventDefault();
      shortcuts = true;
    }
  }

  let checked = $state(false);
  // Invite links are real paths (/join/<token>) so they survive being texted and opened cold.
  const joinToken = location.pathname.match(/^\/join\/([A-Za-z0-9_-]+)$/)?.[1] ?? null;

  /** The pane we just left, so only it and the new one animate. */
  let previous = $state<Pane>(app.pane);
  let current = $state<Pane>(app.pane);
  $effect.pre(() => {
    const next = app.pane;
    if (next === current) return;
    previous = current;
    current = next;
  });

  function position(p: Pane) {
    const d = order.indexOf(p) - order.indexOf(current);
    return d === 0 ? "current" : d < 0 ? "left" : "right";
  }

  // On phones the editor keeps showing the old note while it slides away.
  let shownNote = $state<string | null>(app.noteId);
  $effect(() => {
    const id = app.noteId;
    if (id) {
      shownNote = id;
      return;
    }
    if (!media.phone) {
      shownNote = null;
      return;
    }
    const t = setTimeout(() => (shownNote = null), motion.slide);
    return () => clearTimeout(t);
  });

  // Edge swipe back on phones, for home-screen installs where the browser has no back gesture.
  let shell = $state<HTMLDivElement>();
  let drag = $state<number | null>(null);
  $effect(() => {
    const el = shell;
    if (!el || !standalone) return;
    let startX = 0;
    let startY = 0;
    let tracking = false;
    let lastX = 0;
    let lastT = 0;
    let speed = 0;
    const start = (e: TouchEvent) => {
      const t = e.touches[0];
      const canGoBack = app.noteId !== null || parentView(app.view) !== null;
      tracking = media.phone && canGoBack && !app.settings && e.touches.length === 1 && t.clientX < 28;
      startX = lastX = t.clientX;
      startY = t.clientY;
      lastT = e.timeStamp;
      speed = 0;
    };
    const move = (e: TouchEvent) => {
      if (!tracking) return;
      const t = e.touches[0];
      const dx = t.clientX - startX;
      if (drag === null) {
        if (Math.abs(t.clientY - startY) > Math.abs(dx) && Math.abs(t.clientY - startY) > 8) return void (tracking = false);
        if (dx < 8) return;
      }
      e.preventDefault();
      speed = (t.clientX - lastX) / Math.max(1, e.timeStamp - lastT);
      lastX = t.clientX;
      lastT = e.timeStamp;
      drag = Math.max(0, dx);
    };
    const end = () => {
      if (drag !== null && (drag > innerWidth * 0.35 || speed > 0.4)) goBack();
      tracking = false;
      drag = null;
    };
    el.addEventListener("touchstart", start, { passive: true });
    el.addEventListener("touchmove", move, { passive: false });
    el.addEventListener("touchend", end);
    el.addEventListener("touchcancel", end);
    return () => {
      el.removeEventListener("touchstart", start);
      el.removeEventListener("touchmove", move);
      el.removeEventListener("touchend", end);
      el.removeEventListener("touchcancel", end);
    };
  });

  function dragStyle(p: Pane) {
    if (drag === null) return undefined;
    const d = order.indexOf(p) - order.indexOf(current);
    if (d === 0) return `transform: translateX(${drag}px)`;
    if (d === -1) return `transform: translateX(calc(-30% + ${drag * 0.3}px)); visibility: visible`;
    return undefined;
  }

  // Dropping Markdown files or a zip anywhere imports them into the folder you're in. Images dropped
  // on the editor are left to it, which puts them in the note. This runs in the capture phase so the
  // editor doesn't paste a zip in as text first.
  let dropping = $state(false);
  let dropTimer: ReturnType<typeof setTimeout> | undefined;

  function forImport(e: DragEvent) {
    if (!app.user || !e.dataTransfer?.types.includes("Files")) return false;
    const items = [...e.dataTransfer.items].filter((i) => i.kind === "file");
    const hasImportable = items.some((i) => importable(i.getAsFile() ?? new File([], "")));
    const onEditor = e.target instanceof Element && e.target.closest(".cm-editor");
    // Import when there's Markdown or a zip, or when it's not on a note (drop into the open folder).
    return hasImportable || !onEditor;
  }

  function ondragover(e: DragEvent) {
    if (!forImport(e)) return;
    e.preventDefault();
    e.stopPropagation();
    e.dataTransfer!.dropEffect = "copy";
    dropping = true;
    // dragleave fires for every child crossed, so the overlay goes when dragover stops coming instead.
    clearTimeout(dropTimer);
    dropTimer = setTimeout(() => (dropping = false), 150);
  }

  function ondrop(e: DragEvent) {
    if (!app.user || !e.dataTransfer?.types.includes("Files")) return;
    const files = [...e.dataTransfer!.files].filter(importable);
    if (!files.length) return; // Not Markdown or a zip: let a drop on a note attach it instead.
    e.preventDefault();
    e.stopPropagation();
    dropping = false;
    void importNotes(files, app.view);
  }

  // Wide screens: the sidebar's right edge drags to resize it. The width is remembered per browser.
  const SIDEBAR_MIN = 200;
  const SIDEBAR_MAX = 480;
  const SIDEBAR_START = 260;
  let sidebarWidth = $state(loadSidebarWidth());
  let resizing = $state(false);
  function loadSidebarWidth() {
    try {
      const w = Number(localStorage.getItem("gnotes.sidebar"));
      return w >= SIDEBAR_MIN && w <= SIDEBAR_MAX ? w : SIDEBAR_START;
    } catch {
      return SIDEBAR_START;
    }
  }
  function setSidebarWidth(w: number) {
    sidebarWidth = Math.round(Math.min(SIDEBAR_MAX, Math.max(SIDEBAR_MIN, w)));
    try {
      localStorage.setItem("gnotes.sidebar", String(sidebarWidth));
    } catch {}
  }
  function resizeStart(e: PointerEvent) {
    if (e.button !== 0) return;
    e.preventDefault();
    const handle = e.currentTarget as HTMLElement;
    handle.setPointerCapture(e.pointerId);
    const x0 = e.clientX;
    const w0 = sidebarWidth;
    resizing = true;
    const move = (ev: PointerEvent) => setSidebarWidth(w0 + ev.clientX - x0);
    const end = () => {
      resizing = false;
      handle.removeEventListener("pointermove", move);
      handle.removeEventListener("pointerup", end);
      handle.removeEventListener("pointercancel", end);
    };
    handle.addEventListener("pointermove", move);
    handle.addEventListener("pointerup", end);
    handle.addEventListener("pointercancel", end);
  }
  function resizeKey(e: KeyboardEvent) {
    const step = e.shiftKey ? 40 : 10;
    if (e.key === "ArrowLeft") setSidebarWidth(sidebarWidth - step);
    else if (e.key === "ArrowRight") setSidebarWidth(sidebarWidth + step);
    else if (e.key === "Home") setSidebarWidth(SIDEBAR_MIN);
    else if (e.key === "End") setSidebarWidth(SIDEBAR_MAX);
    else return;
    e.preventDefault();
  }

  // The tab title follows what's open: the note's title, or the view you're in.
  $effect(() => {
    if (!app.user) {
      document.title = "Gnotes";
      return;
    }
    const id = app.noteId;
    const note = id ? app.tree.notes.find((n) => n.id === id) : null;
    const part = id ? (note && note.title ? note.title : "New Note") : viewTitle(app.view, app.tree);
    document.title = `${part} · Gnotes`;
  });

  onMount(() => {
    // A returning user opens at once from the session saved on the device; the server is asked in
    // the background and corrects the view if the saved one is stale.
    const cached = cachedUser();
    if (cached) {
      startSession(cached);
      checked = true;
      api
        .me()
        .then(setUser)
        .catch((err) => {
          if (err instanceof ApiError && err.status === 401) {
            // The session ended server-side (password reset, account disabled): the signed-out path
            // the connection check in startSession takes.
            sync.disconnect();
            // Saved notes stay, in case edits made offline haven't reached the server.
            void closeCache(false);
            app.user = null;
            app.signedOutReason = "You were signed out. Sign in again to continue.";
          }
          // Unreachable: the saved session stands until the connection check hears otherwise.
        });
    } else {
      api
        .me()
        .then(startSession)
        .catch((err) => {
          // No network: open as whoever was signed in last, from what's saved on the device.
          const user = unreachable(err) ? cachedUser() : null;
          if (user) startSession(user);
        })
        .finally(() => (checked = true));
    }
    window.addEventListener("popstate", readHash);
    return () => window.removeEventListener("popstate", readHash);
  });
</script>

<svelte:window ondragovercapture={ondragover} ondropcapture={ondrop} onkeydown={quickOpenKey} />

{#if !checked}
  <div class="splash"><span class="spinner dim"></span></div>
{:else if joinToken}
  <Join token={joinToken} />
{:else if !app.user}
  <Login />
{:else}
  <div class="app-frame">
  <div class="main">
  <div class="shell" class:dragging={drag !== null} class:two-pane={twoPane()} class:reading={!!app.noteId} class:resizing style:--sidebar-w="{sidebarWidth}px" bind:this={shell}>
    {#each order as p (p)}
      <div
        class="pane {p}"
        data-pos={position(p)}
        class:moving={p === current || p === previous}
        style={dragStyle(p)}
        inert={media.phone && position(p) !== "current"}
      >
        {#if p === "sidebar"}
          <Sidebar />
        {:else if p === "list"}
          {#if app.view.kind === "trash"}<Trash />{:else if app.view.kind === "ask"}<Ask />{:else if app.view.kind === "tasks"}<Tasks />{:else if app.view.kind === "tags" || app.view.kind === "tag"}<Tags />{:else if app.view.kind === "view"}<ViewPane />{:else}<NoteList />{/if}
        {:else if shownNote}
          {#key shownNote}
            <div class="note-swap" in:fadeIn={{ duration: motion.fast }}>
              <Editor noteId={shownNote} />
            </div>
          {/key}
        {:else}
          <StatusPage icon="note" title="No Note Selected" description="Pick a note from the list, or start a new one." fill>
            <button class="suggested pill" onclick={() => composeNote()}><Icon name="compose" /> New Note</button>
          </StatusPage>
        {/if}
      </div>
    {/each}
    <!-- svelte-ignore a11y_no_noninteractive_tabindex, a11y_no_noninteractive_element_interactions -->
    <div
      class="resize"
      role="separator"
      aria-orientation="vertical"
      aria-label="Resize sidebar"
      aria-valuenow={sidebarWidth}
      aria-valuemin={SIDEBAR_MIN}
      aria-valuemax={SIDEBAR_MAX}
      tabindex="0"
      title="Drag to resize · double-click to reset"
      onpointerdown={resizeStart}
      ondblclick={() => setSidebarWidth(SIDEBAR_START)}
      onkeydown={resizeKey}
    ></div>
  </div>
  {#if app.settings && media.phone}
    <!-- On phones Account, opened from the avatar, fills the page area like a tab, and the tab bar stays. -->
    <div class="tab-page" in:fadeIn={{ duration: motion.fast }}>
      <Settings tab />
    </div>
  {/if}
  </div>
  <!-- Phones: a quiet strip over the tab bar while the server is out of reach. Wide screens say so in the sidebar's footer. -->
  {#if app.status === "offline" && media.phone && !app.typing}
    <div class="offline-bar" role="status" transition:slide={{ duration: motion.fast, easing: easeOut }}>
      <Icon name="offline" size={14} />Offline · changes sync when you reconnect
    </div>
  {/if}
  {#if media.phone}
    <TabBar />
  {/if}
  </div>

  {#if app.settings && !media.phone}
    <div class="settings-layer" transition:page>
      <Settings />
    </div>
  {/if}
{/if}

{#if dropping}
  {@const into = addableView(app.view)}
  <div class="drop-target" transition:fade={{ duration: motion.fast, easing: easeOut }}>
    <div class="drop-card">
      <StatusPage icon="download" title="Drop to Import" description="Markdown files, a .zip or Evernote exports go into {viewTitle(into, app.tree)}" />
    </div>
  </div>
{/if}

<Overlays />

{#if quickOpen}
  <QuickOpen onclose={() => (quickOpen = false)} />
{/if}

{#if shortcuts}
  <Shortcuts onclose={() => (shortcuts = false)} />
{/if}

{#if newTask}
  <NewTaskDialog onclose={() => (newTask = false)} />
{/if}

{#if newNotebook}
  <NewNotebookDialog parent={null} onclose={() => (newNotebook = false)} />
{/if}

<style>
  .splash {
    display: grid;
    place-items: center;
    height: 100%;
  }

  .app-frame {
    display: flex;
    flex-direction: column;
    height: 100%;
  }

  .main {
    position: relative;
    flex: 1;
    min-height: 0;
    display: flex;
  }

  .offline-bar {
    flex: none;
    display: flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    min-height: 28px;
    padding: 0 16px;
    border-top: 1px solid var(--border);
    background: var(--headerbar-bg);
    color: var(--dim-fg);
    font-size: var(--text-xs);
    font-weight: 600;
    white-space: nowrap;
  }

  .tab-page {
    position: absolute;
    inset: 0;
    z-index: 10;
  }

  .shell {
    position: relative;
    flex: 1;
    min-width: 0;
    min-height: 0;
    display: grid;
    grid-template-columns: var(--sidebar-w, 260px) 1fr;
    overflow: hidden;
    background: var(--view-bg);
  }

  .pane {
    min-width: 0;
    height: 100%;
    overflow: hidden;
  }

  .note-swap {
    height: 100%;
  }

  /* An 8px grab strip over the sidebar's edge; a line shows while you point at it or drag. */
  .resize {
    display: none;
  }

  @media (min-width: 701px) {
    .resize {
      display: block;
      position: absolute;
      top: 0;
      bottom: 0;
      left: calc(var(--sidebar-w, 260px) - 4px);
      z-index: 5;
      width: 8px;
      cursor: col-resize;
      touch-action: none;
    }

    .resize::after {
      content: "";
      position: absolute;
      inset: 0 3px;
      background: transparent;
      transition: background var(--fast) ease;
    }

    .resize:hover::after,
    .resize:focus-visible::after,
    .resizing .resize::after {
      background: var(--button-active);
    }

    .resize:focus-visible {
      outline: none;
    }

    .resizing {
      cursor: col-resize;
      user-select: none;
    }
  }





  .drop-target {
    position: fixed;
    inset: 0;
    z-index: 40;
    display: grid;
    place-items: center;
    padding: 24px;
    background: var(--scrim);
    pointer-events: none;
  }

  .drop-card {
    width: min(360px, 100%);
    padding-bottom: 8px;
    border: 2px dashed var(--accent);
    border-radius: var(--radius-lg);
    background: var(--dialog-bg);
    box-shadow: var(--shadow-lg);
  }

  .settings-layer {
    position: fixed;
    inset: 0;
    z-index: 30;
  }

  /*
    Phone: one pane at a time, like an AdwNavigationView. Panes to the left of the
    current one sit dimmed and slightly offset; panes to the right wait offscreen.
  */
  @media (max-width: 700px) {
    .shell {
      display: block;
    }

    .pane {
      position: absolute;
      inset: 0;
      transform: translateX(100%);
      visibility: hidden;
    }

    .pane::after {
      content: "";
      position: absolute;
      inset: 0;
      background: rgb(0 0 0 / 0%);
      pointer-events: none;
      transition: background var(--slide) ease;
    }

    .sidebar { z-index: 1; }
    .list { z-index: 2; }
    .editor { z-index: 3; }

    .pane[data-pos="left"] {
      transform: translateX(-30%);
    }

    .pane[data-pos="left"]::after {
      background: rgb(0 0 0 / 14%);
    }

    .pane.moving {
      transition:
        transform var(--slide) var(--ease-out),
        visibility 0s linear var(--slide);
    }

    .pane[data-pos="current"] {
      transform: none;
      visibility: visible;
    }

    .pane.moving[data-pos="current"] {
      box-shadow: -6px 0 24px rgb(0 0 0 / 12%);
      transition:
        transform var(--slide) var(--ease-out),
        visibility 0s;
    }

    .dragging .pane {
      transition: none !important;
    }
  }

  /* Wide: the tree and one main pane, showing the folder's page or the open note. */
  @media (min-width: 701px) {
    .shell.two-pane:not(.reading) .editor,
    .shell.two-pane.reading .list {
      display: none;
    }

    /* The folder page keeps a readable width in the middle of the pane. */
    .shell.two-pane .list :global(.scroll) {
      padding-inline: max(12px, calc((100% - 720px) / 2));
    }
  }

  /* .phone-only / .wide-only: one pane at a time vs the sidebar beside the page. */
  @media (min-width: 701px) {
    :global(.phone-only) {
      display: none !important;
    }
  }

  @media (max-width: 700px) {
    .shell :global(.wide-only) {
      display: none !important;
    }
  }
</style>
