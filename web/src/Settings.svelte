<script lang="ts">
  import { untrack } from "svelte";
  import { api, ApiError, inviteUrl, type AdminUser, type ApiKey, type PendingInvite, type ServiceSettings, type TreeNotebook } from "./lib/api";
  import Dialog from "./lib/Dialog.svelte";
  import Icon from "./lib/Icon.svelte";
  import Menu from "./lib/Menu.svelte";
  import ServiceForm from "./ServiceForm.svelte";
  import Shortcuts from "./lib/Shortcuts.svelte";
  import TypeEditor from "./TypeEditor.svelte";
  import { myTypes, propSummary, refreshTypes, typeIcon } from "./lib/types.svelte";
  import type { NoteType } from "./lib/api";
  import { app, colorFor, endSession, goBack, importable, importNotes, openSettings, setUser, type SettingsPage } from "./lib/store.svelte";
  import { ask, media, scrollEdge, toast } from "./lib/ui.svelte";
  import { disablePush, enablePush, push } from "./lib/reminders.svelte";
  import { ACCENTS } from "./lib/accents";
  import { showsAccent, STYLES, THEMES, type Style, type Theme } from "./lib/appearance";
  import { appearance, setAccent, setStyle, setTheme } from "./lib/appearance.svelte";

  /** Shown on phones as a page over the tabs, like them but with a back chevron, rather than a full screen with Back. */
  let { tab = false }: { tab?: boolean } = $props();

  let name = $state(app.user?.display_name ?? "");
  let savedName = $state(app.user?.display_name ?? "");
  let error = $state("");
  let scribe = $state(app.user?.scribe_access ?? "add");
  /** On a phone, the big title has scrolled away, so the headerbar shows it instead. */
  let compact = $state(false);

  let changingPassword = $state(false);
  /** The Keyboard Shortcuts list, opened from About or Ctrl+?. */
  let shortcuts = $state(false);
  let current = $state("");
  let next = $state("");
  let confirmNext = $state("");

  let users = $state<AdminUser[]>([]);
  let invites = $state<PendingInvite[]>([]);
  let resetting = $state<AdminUser | null>(null);
  let resetTo = $state("");
  let newInvite = $state<string | null>(null);
  let picker = $state<HTMLInputElement>();
  const canShare = "share" in navigator;
  const canCopy = "clipboard" in navigator;
  const API_DOCS = "https://github.com/justinmdickey/gnotes/blob/main/docs/API.md";

  const SOURCE = "https://github.com/justinmdickey/gnotes";
  /** The open-source components and their licenses; the app's own comes first. */
  const LICENSES = [
    ["Gnotes", "MIT"],
    ["Svelte", "MIT"],
    ["CodeMirror", "MIT"],
    ["Loro", "MIT"],
    ["Axum, Tokio and serde", "MIT or Apache 2.0"],
    ["SQLite", "Public domain"],
  ];

  const TITLES: Record<SettingsPage, string> = { "": "Settings", keys: "API keys", people: "People", ai: "AI services", types: "Note types", licenses: "Licenses" };
  /** People and AI services are the admins'; anyone else who follows a link to them gets the main page. */
  const page = $derived(!app.user?.is_admin && (app.settingsPage === "people" || app.settingsPage === "ai") ? "" : app.settingsPage);
  const title = $derived(TITLES[page]);

  /** Each page's list: loading until its first answer, then why it couldn't be loaded, or nothing. */
  const load = $state({ keys: { busy: true, error: "" }, people: { busy: true, error: "" }, ai: { busy: true, error: "" } });
  async function fetching(which: keyof typeof load, action: () => Promise<void>) {
    const state = load[which];
    if (state.error) state.busy = true;
    try {
      await action();
      state.error = "";
    } catch (err) {
      state.error = err instanceof ApiError ? err.message : "Couldn't reach the server";
    }
    state.busy = false;
  }

  const loadPeople = () =>
    fetching("people", async () => {
      [users, invites] = await Promise.all([api.adminUsers(), api.invites()]);
    });

  const loadServices = () =>
    fetching("ai", async () => {
      const settings = await api.adminSettings();
      whisper = settings.whisper;
      vision = settings.vision;
      summary = settings.summary;
      embed = settings.embed;
    });

  let whisper = $state<ServiceSettings | null>(null);
  let vision = $state<ServiceSettings | null>(null);
  let summary = $state<ServiceSettings | null>(null);
  let embed = $state<ServiceSettings | null>(null);

  // A page asks again each time it is opened, keeping what it has on screen meanwhile.
  $effect(() => {
    error = "";
    compact = false;
    if (page === "keys") untrack(loadKeys);
    if (page === "people") untrack(loadPeople);
    if (page === "ai") untrack(loadServices);
  });

  /** The Note Types page: the type being edited, or `true` for a new one. */
  let typeEdit = $state<NoteType | true | null>(null);
  let startersBusy = $state(false);
  async function addStarters() {
    startersBusy = true;
    try {
      await api.starterTypes();
      await refreshTypes();
    } catch (e) {
      toast(e instanceof ApiError ? e.message : "Couldn't reach the server");
    } finally {
      startersBusy = false;
    }
  }

  let keys = $state<ApiKey[]>([]);
  /** The New API Key dialog: its form, then the key itself, shown once. */
  let newKey = $state<{ name: string; scope: ApiKey["scope"]; notebook: string | null; token: string } | null>(null);
  /** "One notebook" is picked, even before one is chosen from the list. */
  let limited = $state(false);

  const SCRIBE = { read: "Searches and reads your notes", add: "Also makes notes, adds to them and ticks tasks", full: "Also edits, moves and trashes notes" };
  const SCOPES = { read: "Read only", add: "Add only", write: "Read and write" };

  /** Where a key works, for its row: its notebook's name, or all notes. */
  const whereOf = (key: ApiKey) => (key.notebook_id ? (key.notebook_name ?? "Notebook removed") : "All notes");

  /** Every notebook you can see, in tree order with its depth, for the key's notebook list. */
  const notebookChoices = $derived.by(() => {
    const ids = new Set(app.tree.notebooks.map((n) => n.id));
    const kids = new Map<string | null, TreeNotebook[]>();
    for (const nb of app.tree.notebooks) {
      const parent = nb.parent_id && ids.has(nb.parent_id) ? nb.parent_id : null;
      kids.set(parent, [...(kids.get(parent) ?? []), nb]);
    }
    const out: { id: string; name: string; depth: number }[] = [];
    const walk = (parent: string | null, depth: number) => {
      for (const nb of (kids.get(parent) ?? []).sort((a, b) => a.name.localeCompare(b.name))) {
        out.push({ id: nb.id, name: nb.name, depth });
        walk(nb.id, depth + 1);
      }
    };
    walk(null, 0);
    return out;
  });

  /** Notebooks you own, for the Today setting. */
  const ownedChoices = $derived(notebookChoices.filter((nb) => app.tree.notebooks.find((n) => n.id === nb.id)?.role === "owner"));

  async function saveDaily(e: Event & { currentTarget: HTMLSelectElement }) {
    const id = e.currentTarget.value || null;
    await run(async () => setUser(await api.setDailyNotebook(id)), "Saved");
  }

  function newKeyDialog() {
    error = "";
    limited = false;
    newKey = { name: "", scope: "read", notebook: null, token: "" };
  }

  function limitTo(on: boolean) {
    limited = on;
    if (newKey) newKey.notebook = on ? (newKey.notebook ?? notebookChoices[0]?.id ?? null) : null;
  }

  const loadKeys = () =>
    fetching("keys", async () => {
      keys = await api.apiKeys();
    });

  async function createKey(e: SubmitEvent) {
    e.preventDefault();
    const form = newKey;
    if (!form) return;
    if (await run(async () => (form.token = (await api.createApiKey(form.name, form.scope, form.notebook)).token))) await loadKeys();
  }

  async function copyKey() {
    if (!newKey?.token) return;
    await navigator.clipboard.writeText(newKey.token);
    toast("Key copied");
  }

  async function revokeKey(key: ApiKey) {
    const ok = await ask({
      title: `Revoke “${key.name}”?`,
      body: "Anything using this key stops working right away.",
      confirm: "Revoke",
      destructive: true,
    });
    if (ok && (await run(() => api.revokeApiKey(key.id), "Key revoked"))) await loadKeys();
  }

  /** "just now", "5 min ago", "3 h ago", or the date. */
  function ago(ms: number) {
    const min = Math.round((Date.now() - ms) / 60000);
    if (min < 2) return "just now";
    if (min < 60) return `${min} min ago`;
    if (min < 24 * 60) return `${Math.round(min / 60)} h ago`;
    return day(ms);
  }

  /** Runs an action, showing its error or an optional success notice. */
  async function run(action: () => Promise<unknown>, done = "") {
    error = "";
    try {
      await action();
      if (done) toast(done);
      return true;
    } catch (err) {
      error = err instanceof ApiError ? err.message : "Couldn't reach the server";
      return false;
    }
  }

  async function saveName(e: SubmitEvent) {
    e.preventDefault();
    await run(async () => {
      const user = await api.updateMe(name);
      app.user = user;
      savedName = user.display_name;
    }, "Name saved");
  }

  async function saveScribe() {
    await run(async () => setUser(await api.setScribeAccess(scribe)), "Scribe saved");
  }

  async function savePassword(e: SubmitEvent) {
    e.preventDefault();
    if (next !== confirmNext) {
      error = "The new passwords don't match";
      return;
    }
    if (await run(() => api.changePassword(current, next), "Password changed. Your other devices were signed out.")) {
      changingPassword = false;
      current = next = confirmNext = "";
    }
  }

  async function adminUpdate(user: AdminUser, patch: { is_admin?: boolean; disabled?: boolean }, done: string) {
    await run(() => api.adminUpdateUser(user.id, patch), done);
    await loadPeople();
  }

  async function saveReset(e: SubmitEvent) {
    e.preventDefault();
    const user = resetting;
    if (!user) return;
    if (await run(() => api.adminResetPassword(user.id, resetTo), `${user.display_name}'s password was reset`)) {
      resetting = null;
      resetTo = "";
    }
  }

  async function invite() {
    await run(async () => {
      newInvite = inviteUrl(await api.invite());
    });
    await loadPeople();
  }

  async function sendInvite() {
    if (!newInvite) return;
    if (canShare) await navigator.share({ title: "Gnotes invite", text: `Join me on Gnotes: ${newInvite}`, url: newInvite }).catch(() => {});
    else if (canCopy) {
      await navigator.clipboard.writeText(newInvite);
      toast("Invite link copied");
    }
  }

  function inviteLabel(inv: PendingInvite) {
    if (!inv.resource_id) return "New account";
    const shared =
      inv.resource_type === "notebook"
        ? app.tree.notebooks.find((n) => n.id === inv.resource_id)?.name
        : app.tree.notes.find((n) => n.id === inv.resource_id)?.title;
    return `Shares “${shared || "a note"}”`;
  }

  const day = (ms: number) => new Date(ms).toLocaleDateString([], { month: "short", day: "numeric" });
</script>

<div class="page" class:tab>
  <header class="headerbar">
    {#if !tab}
      <div class="side"><button class="flat back" onclick={goBack}><Icon name="back" /><span>Back</span></button></div>
      <strong class="heading">{title}</strong>
      <div class="side"></div>
    {:else}
      <!-- Opened from your avatar, so no tab is lit: the chevron goes back to where you were. -->
      <div class="side"><button class="flat icon circular back-icon" title="Back" aria-label="Back" onclick={goBack}><Icon name="back" /></button></div>
      <!-- The small title only appears once the big one scrolls away, as on the note lists. -->
      <div class="title" class:shown={compact} aria-hidden={!compact}><strong>{title}</strong></div>
      <div class="side"></div>
    {/if}
  </header>

  {#key page}
  <div class="scroll" use:scrollEdge onscroll={(e) => (compact = tab && e.currentTarget.scrollTop > 40)}>
    <div class="column">
      {#if tab}
        <!-- Titled like the other tabs: a big heading at the top of the page. -->
        <div class="hero" class:sub={page !== ""}><h1>{title}</h1></div>
      {/if}
      {#snippet opens(to: SettingsPage)}
        <li class="opens">
          <button class="row-btn" data-page={to} onclick={() => openSettings(to)}><span class="label">{TITLES[to]}</span><Icon name="next" size={14} /></button>
        </li>
      {/snippet}
      <!-- A list that isn't there yet: a spinner, or why not and Try again. -->
      {#snippet waiting(state: { busy: boolean; error: string }, what: string, again: () => void)}
        <ul class="boxed">
          <li class="waiting" role="status">
            {#if state.busy}
              <span class="spinner"></span> <span class="dim">Loading…</span>
            {:else}
              <span class="label">Couldn't load {what}<span class="dim sub">{state.error}</span></span>
              <button onclick={again}>Try again</button>
            {/if}
          </li>
        </ul>
      {/snippet}
      {#if error && !changingPassword && !resetting && !newKey}<p class="error">{error}</p>{/if}

      {#if page === ""}
        <div class="profile">
          <span class="avatar large {colorFor(app.user?.id ?? '')}">{app.user?.display_name.slice(0, 1).toUpperCase()}</span>
          <strong>{savedName}</strong>
          <span class="dim">@{app.user?.username}{#if app.user?.is_admin}&nbsp;· Admin{/if}</span>
        </div>

        <h2 class="group-title">Server</h2>
        <ul class="boxed">
          <!-- An AdwEntryRow: the label small above the text, which you type into in place. -->
          <li class="entry-row">
            <form class="row-form" onsubmit={saveName}>
              <label class="entry">
                <span class="dim sub">Name</span>
                <input id="display-name" bind:value={name} autocomplete="name" />
              </label>
              {#if name.trim() && name.trim() !== savedName}
                <button class="suggested" type="submit">Save</button>
              {:else}
                <label class="edit dim" for="display-name" title="Edit name"><Icon name="rename" /></label>
              {/if}
            </form>
          </li>
          <li>
            <span class="label">Password</span>
            <button onclick={() => (changingPassword = true)}>Change…</button>
          </li>
          <li>
            <span class="label">Other devices<span class="dim sub">Signs out everywhere but here</span></span>
            <button onclick={() => run(api.logoutOthers, "Other devices were signed out")}>Sign out others</button>
          </li>
          <li>
            <span class="label">This device<span class="dim sub">{app.notesSaved.saving ? `Saving notes… ${app.notesSaved.done} of ${app.notesSaved.total}` : `All ${app.notesSaved.total} notes saved on this device`}</span></span>
            <button class="destructive" onclick={endSession}><Icon name="logout" /> Sign out</button>
          </li>
        </ul>

        <h2 class="group-title">Notes</h2>
        <ul class="boxed">
          <li>
            <label class="label" for="daily-notebook"
              >Daily notebook<span class="dim sub">Where Today keeps its notes</span></label
            >
            <select id="daily-notebook" class="daily-pick" value={app.user?.daily_notebook_id ?? ""} onchange={saveDaily}>
              <option value="">Default (Daily)</option>
              {#each ownedChoices as nb (nb.id)}
                <option value={nb.id}>{"\u2003".repeat(nb.depth)}{nb.name}</option>
              {/each}
            </select>
          </li>
          {#if app.features.ask}
            <li title="Scribe acts as you. It never sees a note you can't, and never shares, unshares or empties the trash.">
              <label class="label" for="scribe-access"
                >Scribe access<span class="dim sub">{app.features.ask_actions ? SCRIBE[scribe] : "This chat model can only answer, not change notes"}</span></label
              >
              <select id="scribe-access" class="daily-pick" bind:value={scribe} onchange={saveScribe}>
                <option value="read">Read only</option>
                <option value="add">Add</option>
                <option value="full">Full</option>
              </select>
            </li>
          {/if}
          <li>
            <span class="label">Import notes<span class="dim sub">Markdown, a zip from Obsidian or Bear, or Evernote (.enex)</span></span>
            <button onclick={() => picker?.click()}>Import…</button>
            <input
              bind:this={picker}
              class="picker"
              type="file"
              multiple
              accept=".md,.markdown,.txt,.zip,.enex,text/markdown,text/plain,application/zip"
              onchange={(e) => {
                const files = [...(e.currentTarget.files ?? [])].filter(importable);
                e.currentTarget.value = "";
                if (files.length) void importNotes(files);
              }}
            />
          </li>
          {@render opens("types")}
        </ul>

        <h2 class="group-title">Sharing</h2>
        <ul class="boxed">
          {@render opens("keys")}
          {#if app.user?.is_admin}
            {@render opens("people")}
            {@render opens("ai")}
          {/if}
        </ul>

        <h2 class="group-title">Notifications</h2>
        <ul class="boxed">
          <li>
            <span class="label"
              >Reminders on this {media.phone ? "phone" : "device"}<span class="dim sub"
                >{push.state === "blocked"
                  ? "Blocked in this browser's settings for Gnotes"
                  : push.state === "install"
                    ? "Add Gnotes to your Home Screen first"
                    : push.state === "unsupported"
                      ? "This browser can't show notifications"
                      : "A notification when a task with a time is due"}</span
              ></span
            >
            <button
              class="switch"
              role="switch"
              aria-checked={push.state === "on"}
              aria-label="Reminders"
              disabled={push.busy || push.state === "install" || push.state === "unsupported"}
              onclick={() => (push.state === "on" ? disablePush() : enablePush())}
            ></button>
          </li>
        </ul>

        <h2 class="group-title">Appearance</h2>
        <ul class="boxed appearance">
          <li>
            <label class="label" for="style-pick">Style</label>
            <select id="style-pick" class="daily-pick" value={appearance.style} onchange={(e) => setStyle(e.currentTarget.value as Style)}>
              {#each STYLES as s (s.id)}
                <option value={s.id}>{s.name}</option>
              {/each}
            </select>
          </li>
          <li>
            <label class="label" for="theme-pick">Theme</label>
            <select id="theme-pick" class="daily-pick" value={appearance.theme} onchange={(e) => setTheme(e.currentTarget.value as Theme)}>
              {#each THEMES as t (t.id)}
                <option value={t.id}>{t.name}</option>
              {/each}
            </select>
          </li>
          {#if showsAccent(appearance)}
            <li class="accent-row">
              <span class="label" id="accent-label">Accent</span>
              <div class="swatches" role="radiogroup" aria-labelledby="accent-label">
                {#each ACCENTS as a (a.id)}
                  <button
                    class="swatch"
                    role="radio"
                    aria-checked={appearance.accent === a.id}
                    aria-label={a.name}
                    title={a.name}
                    style:--swatch={a.fill}
                    onclick={() => setAccent(a.id)}
                  >
                    {#if appearance.accent === a.id}<Icon name="check" size={18} />{/if}
                  </button>
                {/each}
              </div>
            </li>
          {/if}
        </ul>

        <h2 class="group-title">About</h2>
        <ul class="boxed">
          <li class="opens">
            <button class="row-btn" onclick={() => (shortcuts = true)}><span class="label">Keyboard shortcuts</span><Icon name="next" size={14} /></button>
          </li>
          <li class="opens">
            <a class="row-btn" href={SOURCE} target="_blank" rel="noreferrer"><span class="label">Source</span><Icon name="next" size={14} /></a>
          </li>
          {@render opens("licenses")}
        </ul>

        <!-- Last on every client. The web app is the server's, so it updates with it and has nothing to check. -->
        {#if app.features.version}
          <h2 class="group-title">Update</h2>
          <ul class="boxed">
            <li><span class="label">Version</span><span class="dim value version">{app.features.version}</span></li>
          </ul>
        {/if}
      {:else if page === "types"}
        <p class="dim group-note">A type gives a note properties.</p>
        <ul class="boxed types">
          {#each myTypes() as t (t.id)}
            <li class="opens">
              <button class="row-btn" onclick={() => (typeEdit = t)} aria-label="Edit {t.name}">
                <Icon name={typeIcon(t.icon)} />
                <span class="label">{t.name}<span class="dim sub">{propSummary(t) || "No properties"}{t.note_count ? ` · ${t.note_count} ${t.note_count === 1 ? "note" : "notes"}` : ""}</span></span>
                <Icon name="next" size={14} />
              </button>
            </li>
          {/each}
          <li>
            <button class="row-btn accent" disabled={app.status !== "online"} onclick={() => (typeEdit = true)}><Icon name="plus" /><span class="label">New type</span></button>
          </li>
          {#if !["Book", "Recipe", "Plant"].some((n) => myTypes().some((t) => t.name === n))}
            <li>
              <button class="row-btn accent" disabled={app.status !== "online" || startersBusy} onclick={addStarters}><Icon name="plus" /><span class="label">Add starter types<span class="dim sub">Book, Recipe and Plant</span></span></button>
            </li>
          {/if}
          {#if app.status !== "online"}<li><span class="dim sub">Needs a connection</span></li>{/if}
        </ul>
      {:else if page === "keys"}
        <p class="dim group-note">
          Let an agent or script use your notes as you. <a href={API_DOCS} target="_blank" rel="noreferrer">API guide</a>
        </p>
        {#if !keys.length && (load.keys.busy || load.keys.error)}
          {@render waiting(load.keys, "your keys", loadKeys)}
        {:else}
          <ul class="boxed keys">
            {#each keys as key (key.id)}
              <li>
                <Icon name="key" />
                <span class="label">
                  <span>{key.name}</span>
                  <span class="dim sub">
                    {SCOPES[key.scope]} · {whereOf(key)} · {key.last_used_at ? `Used ${ago(key.last_used_at)}` : "Never used"}
                  </span>
                </span>
                <button class="destructive" onclick={() => revokeKey(key)}>Revoke</button>
              </li>
            {/each}
            {#if !keys.length}<li class="dim">No keys yet</li>{/if}
            <li>
              <button class="flat add-person" onclick={newKeyDialog}><Icon name="plus" /> New API key</button>
            </li>
          </ul>
        {/if}
      {:else if page === "people"}
        {#if !users.length}
          {@render waiting(load.people, "people", loadPeople)}
        {:else}
          <ul class="boxed people">
            {#each users as u (u.id)}
              <li class:disabled={u.disabled}>
                <span class="avatar {colorFor(u.id)}">{u.display_name.slice(0, 1).toUpperCase()}</span>
                <span class="label">
                  <span>{u.display_name}{#if u.id === app.user?.id}<span class="dim">&nbsp;(you)</span>{/if}</span>
                  <span class="dim sub">{[`@${u.username}`, u.is_admin && "Admin", u.disabled && "Disabled"].filter(Boolean).join(" · ")}</span>
                </span>
                {#if u.id !== app.user?.id}
                  <Menu
                    label="Manage {u.display_name}"
                    items={[
                      u.is_admin
                        ? { label: "Remove Admin", icon: "shield", onselect: () => adminUpdate(u, { is_admin: false }, `${u.display_name} is no longer an admin`) }
                        : { label: "Make Admin", icon: "shield", onselect: () => adminUpdate(u, { is_admin: true }, `${u.display_name} is now an admin`) },
                      { label: "Reset Password…", icon: "key", onselect: () => ((resetting = u), (resetTo = "")) },
                      u.disabled
                        ? { label: "Enable Account", icon: "check", onselect: () => adminUpdate(u, { disabled: false }, `${u.display_name} can sign in again`) }
                        : {
                            label: "Disable Account",
                            icon: "close",
                            destructive: true,
                            onselect: async () => {
                              const ok = await ask({
                                title: `Disable ${u.display_name}?`,
                                body: "They'll be signed out everywhere and can't sign in until you enable the account again.",
                                confirm: "Disable",
                                destructive: true,
                              });
                              if (ok) adminUpdate(u, { disabled: true }, `${u.display_name} was signed out and can't sign in`);
                            },
                          },
                    ]}
                  />
                {/if}
              </li>
            {/each}
            <li>
              {#if newInvite}
                <div class="invite">
                  <span class="dim sub">Send this link. It works once and expires in 7 days.</span>
                  <div class="link-row">
                    <input class="link" readonly value={newInvite} onfocus={(e) => e.currentTarget.select()} aria-label="Invite link" />
                    {#if canShare || canCopy}
                      <button class="suggested" onclick={sendInvite}>{canShare ? "Send" : "Copy"}</button>
                    {/if}
                  </div>
                </div>
              {:else}
                <button class="flat add-person" onclick={invite}><Icon name="person_add" /> Invite someone new</button>
              {/if}
            </li>
          </ul>
          {#if invites.length}
            <h2 class="group-title">Unused invites</h2>
            <ul class="boxed">
              {#each invites as inv (inv.id)}
                <li>
                  <span class="label">{inviteLabel(inv)}<span class="dim sub">Made {day(inv.created_at)} · expires {day(inv.expires_at)}</span></span>
                  <button class="destructive" onclick={async () => (await run(() => api.revokeInvite(inv.id), "Invite canceled"), await loadPeople())}>Cancel</button>
                </li>
              {/each}
            </ul>
          {/if}
        {/if}
      {:else if page === "ai"}
        <p class="dim group-note">Each one sends data to a service you choose. Nothing is sent while it's off.</p>
        {#if !whisper}
          {@render waiting(load.ai, "the AI services", loadServices)}
        {/if}
        <div class="services">
        {#if whisper}
          <ServiceForm
            name="stt"
            title="Speech-to-text"
            subtitle="Transcribe voice memos"
            explain="Voice memos are sent here to be transcribed. Any OpenAI-compatible service works, such as faster-whisper-server or OpenAI. Add a live URL to see words in the note while you record."
            urlPlaceholder="http://whisper:8000/v1"
            modelPlaceholder="whisper-1"
            live
            bind:settings={whisper}
            test={api.testWhisper}
            save={async (body) => {
              const saved = (await api.saveWhisper(body)).whisper;
              app.features = { ...app.features, transcription: saved.enabled, live_transcription: saved.enabled && !!saved.realtime_url };
              return saved;
            }}
            saved="Speech-to-text saved"
            off="Transcription turned off"
          />
        {/if}

        {#if vision}
          <ServiceForm
            name="vision"
            title="Text from photos"
            subtitle="Read the text in photos"
            explain="Get Text on a photo sends it here, and the text in it is written under the photo. Any OpenAI-compatible service with a vision model works, such as Ollama, llama.cpp or vLLM on your own hardware."
            urlPlaceholder="http://ollama:11434/v1"
            modelPlaceholder="qwen2.5vl"
            bind:settings={vision}
            test={(body) => api.testChat("vision", body)}
            save={async (body) => {
              const saved = await api.saveChat("vision", body);
              app.features = { ...app.features, photo_text: saved.enabled };
              return saved;
            }}
            saved="Text from photos saved"
            off="Text from photos turned off"
          />
        {/if}

        {#if summary}
          <ServiceForm
            name="summaries"
            title="AI summaries"
            subtitle="Summarize notes, and answer Scribe"
            explain="A note's Summary tab sends the note here and shows what comes back: the gist, key points and action items. Nothing is sent until someone opens that tab. Any OpenAI-compatible chat service works, such as Ollama, llama.cpp or vLLM on your own hardware."
            urlPlaceholder="http://ollama:11434/v1"
            modelPlaceholder="llama3.1"
            bind:settings={summary}
            test={(body) => api.testChat("summary", body)}
            save={async (body) => {
              const saved = await api.saveChat("summary", body);
              app.features = { ...app.features, summaries: saved.enabled, ask: saved.enabled && !!embed?.enabled };
              return saved;
            }}
            saved="Summaries saved"
            off="Summaries turned off"
          />
        {/if}

        {#if embed}
          <ServiceForm
            name="embed"
            title="Semantic search"
            subtitle="Find notes by meaning in Scribe"
            explain="Powers Scribe: when you ask a question, it finds notes by meaning, not just matching words, and the AI summaries service answers from them. Notes are sent here in pieces to be indexed, and again after edits. Any OpenAI-compatible embeddings service works, such as Ollama with nomic-embed-text."
            urlPlaceholder="http://ollama:11434/v1"
            modelPlaceholder="nomic-embed-text"
            bind:settings={embed}
            test={(body) => api.testChat("embed", body)}
            save={async (body) => {
              const saved = await api.saveChat("embed", body);
              app.features = { ...app.features, semantic_search: saved.enabled, ask: saved.enabled && !!summary?.enabled };
              return saved;
            }}
            saved="Semantic search saved"
            off="Semantic search turned off"
            reindex={async () => {
              const { notes } = await api.reindexEmbed();
              return `Re-indexing ${notes} ${notes === 1 ? "note" : "notes"}`;
            }}
          />
        {/if}

        </div>
      {:else}
        <ul class="boxed">
          {#each LICENSES as [name, license] (name)}
            <li><span class="label">{name}</span><span class="dim value">{license}</span></li>
          {/each}
        </ul>
      {/if}
    </div>
  </div>
  {/key}
</div>

{#if shortcuts}
  <Shortcuts onclose={() => (shortcuts = false)} />
{/if}

{#if changingPassword}
  <Dialog title="Change Password" onclose={() => (changingPassword = false)}>
    <form id="change-password" class="stack" onsubmit={savePassword}>
      <input type="password" placeholder="Current password" autocomplete="current-password" bind:value={current} required />
      <input type="password" placeholder="New password (8+ characters)" autocomplete="new-password" minlength="8" bind:value={next} required />
      <input type="password" placeholder="Confirm new password" autocomplete="new-password" bind:value={confirmNext} required />
      {#if error}<p class="error">{error}</p>{/if}
    </form>
    {#snippet actions()}
      <button onclick={() => (changingPassword = false)}>Cancel</button>
      <button class="suggested" type="submit" form="change-password">Change</button>
    {/snippet}
  </Dialog>
{/if}

{#if typeEdit}
  <TypeEditor type={typeEdit === true ? undefined : typeEdit} onclose={() => (typeEdit = null)} />
{/if}

{#if newKey}
  <Dialog title={newKey.token ? "Copy Your Key" : "New API Key"} onclose={() => (newKey = null)}>
    {#if newKey.token}
      <div class="stack">
        <p class="dim">This is the only time it's shown. Give it to your agent as <code>Authorization: Bearer &lt;key&gt;</code>.</p>
        <div class="link-row">
          <input class="link mono" readonly value={newKey.token} onfocus={(e) => e.currentTarget.select()} aria-label="API key" />
          {#if canCopy}<button class="suggested" onclick={copyKey}>Copy</button>{/if}
        </div>
      </div>
    {:else}
      <form id="new-key" class="stack" onsubmit={createKey}>
        <!-- svelte-ignore a11y_autofocus -->
        <input placeholder="Name, e.g. Claude agent" maxlength="60" bind:value={newKey.name} required autofocus />
        <div class="choices" role="radiogroup" aria-label="What it can do">
          <label class="choice">
            <input type="radio" name="scope" value="read" bind:group={newKey.scope} />
            <span class="label">Read only<span class="dim sub">Search and read notes</span></span>
          </label>
          <label class="choice">
            <input type="radio" name="scope" value="add" bind:group={newKey.scope} />
            <span class="label">Add only<span class="dim sub">Also make notes and add to the end of a note. Never edits or deletes</span></span>
          </label>
          <label class="choice">
            <input type="radio" name="scope" value="write" bind:group={newKey.scope} />
            <span class="label">Read and write<span class="dim sub">Also make, change, move and trash notes</span></span>
          </label>
        </div>
        <p class="field-label">Where</p>
        <div class="choices" role="radiogroup" aria-label="Where it works">
          <label class="choice">
            <input type="radio" name="where" checked={!limited} onchange={() => limitTo(false)} />
            <span class="label">All notes<span class="dim sub">Everything you can see</span></span>
          </label>
          <label class="choice">
            <input type="radio" name="where" checked={limited} disabled={!notebookChoices.length} onchange={() => limitTo(true)} />
            <span class="label">One notebook<span class="dim sub">And the notebooks inside it</span></span>
          </label>
          {#if limited}
            <div class="choice pick-notebook">
              <Icon name="folder" />
              <select bind:value={newKey.notebook} aria-label="Notebook">
                {#each notebookChoices as nb (nb.id)}
                  <option value={nb.id}>{"\u2003".repeat(nb.depth)}{nb.name}</option>
                {/each}
              </select>
            </div>
          {/if}
        </div>
        {#if error}<p class="error">{error}</p>{/if}
      </form>
    {/if}
    {#snippet actions()}
      {#if newKey?.token}
        <button class="suggested" onclick={() => (newKey = null)}>Done</button>
      {:else}
        <button onclick={() => (newKey = null)}>Cancel</button>
        <button class="suggested" type="submit" form="new-key">Create</button>
      {/if}
    {/snippet}
  </Dialog>
{/if}

{#if resetting}
  <Dialog title="Reset {resetting.display_name}'s Password" onclose={() => (resetting = null)}>
    <form id="reset-password" class="stack" onsubmit={saveReset}>
      <p class="dim">They'll be signed out everywhere. Tell them the new password so they can sign in.</p>
      <input type="text" placeholder="New password (8+ characters)" autocomplete="off" minlength="8" bind:value={resetTo} required />
      {#if error}<p class="error">{error}</p>{/if}
    </form>
    {#snippet actions()}
      <button onclick={() => (resetting = null)}>Cancel</button>
      <button class="suggested" type="submit" form="reset-password">Reset</button>
    {/snippet}
  </Dialog>
{/if}

<style>
  .page {
    display: flex;
    flex-direction: column;
    height: 100%;
    background: var(--window-bg);
  }

  .headerbar {
    background: var(--window-bg);
  }

  /* On a phone it matches the note lists: same background, a bare back chevron, big title. */
  .page.tab,
  .page.tab .headerbar {
    background: var(--view-bg);
  }

  .page.tab .column {
    padding-top: 0;
  }

  /* Three columns, so the small title sits in the middle of the screen. */
  .page.tab .headerbar {
    display: grid;
    grid-template-columns: 1fr minmax(0, auto) 1fr;
  }

  .page.tab .headerbar .title {
    align-items: center;
    text-align: center;
    opacity: 0;
    transform: translateY(4px);
    transition:
      opacity var(--fast) ease,
      transform var(--fast) ease;
  }

  .page.tab .headerbar .title.shown {
    opacity: 1;
    transform: none;
  }

  .hero {
    padding: 4px 4px 6px;
    animation: rise 260ms var(--ease-out) both;
  }

  .hero.sub {
    padding-bottom: 16px;
  }

  .hero h1 {
    margin: 0;
    font-size: var(--text-xl);
    font-weight: 800;
    line-height: 1.2;
  }

  .side {
    flex: 1;
    display: flex;
  }

  .heading {
    font-size: var(--text-md);
  }

  .profile {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 2px;
    padding: 20px 0 4px;
    animation: rise 300ms var(--ease-out) both;
  }

  .profile strong {
    margin-top: 10px;
    font-size: var(--text-xl);
  }

  .avatar.large {
    box-shadow: var(--shadow-md);
  }

  .scroll {
    flex: 1;
    overflow-y: auto;
  }

  /* An AdwPreferencesPage: a centered column of boxed groups. */
  .column {
    max-width: 640px;
    margin: 0 auto;
    padding: 12px 16px calc(32px + env(safe-area-inset-bottom));
  }

  .group-title {
    margin-top: 26px;
  }

  .group-note {
    margin: -4px 4px 10px;
    font-size: var(--text-sm);
  }

  .group-note a {
    color: var(--accent);
  }

  .services {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .boxed {
    margin: 0;
    padding: 0;
    list-style: none;
    border-radius: var(--radius-lg);
    background: var(--card-bg);
    box-shadow: var(--shadow-sm), 0 0 0 1px var(--border);
    overflow: hidden;
  }

  .boxed li {
    display: flex;
    align-items: center;
    gap: 12px;
    min-height: 54px;
    padding: 8px 12px;
  }

  .boxed li + li {
    border-top: 1px solid var(--border);
  }

  /* A row that opens something: all of it takes the click, and it lights under the pointer. */
  .boxed li.opens {
    padding: 0;
  }

  .opens .row-btn {
    padding: 6px 12px;
    border-radius: 0;
    color: inherit;
    font-weight: inherit;
    text-decoration: none;
  }

  .opens .row-btn:active {
    background: var(--button-active);
  }

  @media (hover: hover) {
    .opens .row-btn:hover:not(:active) {
      background: var(--hover);
    }
  }

  .boxed li.disabled .label {
    opacity: 0.6;
  }

  .label {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }

  .sub {
    font-size: var(--text-sm);
  }

  .picker {
    display: none;
  }

  .value {
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .row-form {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
  }

  .entry {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
    cursor: text;
  }

  .entry input {
    min-height: 24px;
    padding: 0;
    border-radius: 0;
    background: transparent;
  }

  /* The row itself shows focus, as an entry would. */
  .entry input:focus {
    box-shadow: none;
  }

  .entry-row {
    cursor: text;
    transition: box-shadow var(--fast) ease;
  }

  .entry-row:focus-within {
    box-shadow: inset 0 0 0 2px color-mix(in srgb, var(--accent-bg) 60%, transparent);
  }

  .edit {
    flex: none;
    display: inline-flex;
    cursor: text;
  }

  .row-btn {
    display: flex;
    align-items: center;
    gap: 12px;
    width: 100%;
    min-height: 54px;
    padding: 6px 0;
    background: transparent;
    justify-content: flex-start;
    text-align: left;
    font-weight: 500;
  }
  .row-btn .label {
    flex: 1;
  }
  .row-btn.accent {
    color: var(--accent);
    min-height: 44px;
  }
  .add-person {
    width: 100%;
    justify-content: flex-start;
    gap: 12px;
    color: var(--accent);
  }

  .invite {
    display: flex;
    flex-direction: column;
    gap: 8px;
    width: 100%;
  }

  .link-row {
    display: flex;
    gap: 8px;
  }

  .link {
    flex: 1;
    min-width: 0;
    font-size: var(--text-sm);
  }

  .stack {
    display: flex;
    flex-direction: column;
    gap: 12px;
  }

  .stack p {
    margin: 0;
  }

  .keys li > :global(svg) {
    flex: none;
    color: var(--dim-fg);
  }

  .mono {
    font-family: var(--font-mono);
  }

  .choices {
    display: flex;
    flex-direction: column;
    border-radius: var(--radius-lg);
    box-shadow: 0 0 0 1px var(--border);
    overflow: hidden;
  }

  .choice {
    display: flex;
    align-items: center;
    gap: 12px;
    min-height: 54px;
    padding: 8px 12px;
    cursor: pointer;
  }

  .choice + .choice {
    border-top: 1px solid var(--border);
  }

  .field-label {
    margin: 4px 4px -4px;
    font-size: var(--text-sm);
    font-weight: 600;
  }

  .daily-pick {
    flex: 0 1 45%;
    min-width: 0;
  }

  /* Accent: its name on a line of its own, the eight swatches spread under it. */
  .boxed li.accent-row {
    flex-direction: column;
    align-items: stretch;
    gap: 4px;
  }

  .swatches {
    display: flex;
    justify-content: space-between;
    /* The discs line up with the row's words: a swatch is a 40px target around a 30px disc. */
    margin: 0 -5px;
  }

  .swatch {
    position: relative;
    width: 40px;
    min-width: 40px;
    height: 40px;
    min-height: 40px;
    padding: 0;
    border-radius: 50%;
    background: transparent;
    color: var(--accent-fg);
  }

  .swatch::before {
    content: "";
    position: absolute;
    inset: 5px;
    border-radius: 50%;
    background: var(--swatch);
  }

  .swatch :global(svg) {
    position: relative;
  }

  .swatch[aria-checked="true"] {
    box-shadow: inset 0 0 0 2px var(--fg);
  }

  .pick-notebook {
    min-height: 48px;
    cursor: default;
  }

  .pick-notebook :global(svg) {
    flex: none;
    color: var(--accent);
  }

  .pick-notebook select {
    flex: 1;
    min-width: 0;
  }

  .choice input {
    flex: none;
    margin: 0;
    accent-color: var(--accent-bg);
  }

  .error {
    margin: 12px 4px 0;
    padding: 10px 12px;
    border-radius: var(--radius);
    animation: shake 300ms ease;
  }

  .error {
    background: color-mix(in srgb, var(--destructive) 15%, transparent);
    color: var(--destructive);
  }

  .stack .error {
    margin: 0;
  }
</style>
