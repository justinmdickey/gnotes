import { api, ApiError, type Features, type Tree, type TreeNote, type TreeNotebook, type User } from "./api";
import { UNREACHABLE } from "./errors";
import { refreshViews, viewsState } from "./views.svelte";
import { loadSavedTypes, refreshTypes, typeById, typesState } from "./types.svelte";
import { sync, type Status } from "./sync";
import { cache, closeCache, flush, isQueued, loadQueue, openCache, queueNote, rememberUser, uuidv7 } from "./offline";
import { media, toast } from "./ui.svelte";
import { startReminders } from "./reminders.svelte";
import { endChat, startChat } from "./ask.svelte";
import { forgetTasks, refreshTasks } from "./tasks.svelte";

// A websocket blip (a minute offline, one close) shouldn't flash the offline bar: app.status only
// goes "offline" once it has stayed that way this long. The sync client's own state stays real,
// so the offline queue and markDirty are unaffected.
const OFFLINE_GRACE_MS = 1500;
let offlineTimer: ReturnType<typeof setTimeout> | undefined;

/** What the note list shows. */
export type View =
  | { kind: "root" }
  | { kind: "all" }
  | { kind: "notebook"; id: string }
  | { kind: "shared-notes" }
  | { kind: "trash" }
  /** Search and Ask in one screen: Ask once AI search is set up, plain Search before. */
  | { kind: "ask" }
  /** Every open checkbox in every note you can see. */
  | { kind: "tasks" }
  /** Every #tag in your notes, with its count. */
  | { kind: "tags" }
  /** The notes holding one #tag. */
  | { kind: "tag"; tag: string }
  /** A saved view of one type's notes as a table; `new` is one not saved yet. */
  | { kind: "view"; id: string };

/** What opens as a page of its own inside Settings. */
export const SETTINGS_PAGES = ["keys", "people", "ai", "types", "licenses"] as const;
export type SettingsPage = "" | (typeof SETTINGS_PAGES)[number];

export const app = $state({
  user: null as User | null,
  tree: { notebooks: [], notes: [], shared: [] } as Tree,
  /** True once the note tree has loaded (from cache or server), so lists may show empty states. */
  treeLoaded: false,
  status: "connecting" as Status,
  view: { kind: "root" } as View,
  noteId: null as string | null,
  /** Which pane is visible on narrow screens. */
  pane: "list" as "sidebar" | "list" | "editor",
  /** A note just created here, which should open with the cursor ready. */
  freshNote: null as string | null,
  /** What the fresh note was made for instead of typing: a voice memo, or photos already picked. */
  freshAdd: null as "memo" | File[] | null,
  /** Text a fresh note opens with already in it, like Today's note's date heading; the editor inserts it once, when ready. */
  freshInsert: null as string | null,
  /** The type a fresh note starts with (its notebook's default); the editor writes it into the doc once, when ready, so it works offline. */
  freshType: null as string | null,
  /** Counts props_changed messages, so lists built from other notes' properties refetch. */
  propsTick: 0,
  /** The Settings screen covers the whole app while open. */
  settings: false,
  /** The page open inside Settings; "" is its main page. */
  settingsPage: "" as SettingsPage,
  /** The note editor or Ask's field has focus, so the phone's tab bar steps aside for the keyboard. */
  typing: false,
  /** Optional server abilities, like speech-to-text. */
  features: { transcription: false, live_transcription: false, photo_text: false, summaries: false, max_upload: 0, version: "" } as Features,
  /** Bumped by the Notes tab, so the list drops its search and starts over. */
  listReset: 0,
  /** Set by Search (without AI), so the Notes list puts the cursor in its search field. */
  findNotes: false,
  /** A note to open at one line, from the Tasks list; the editor scrolls there and lets it go. */
  jump: null as { note: string; line: number } | null,
  /** Why the user was sent back to the login screen, if it wasn't their choice. */
  signedOutReason: "" as string,
  /** The pass that saves every note on this device: how far it is. */
  notesSaved: { done: 0, total: 0, saving: false } as { done: number; total: number; saving: boolean },
});

/** Wide screens use two panes: the sidebar tree, and either the current page (a folder, Recent, Shared) or the open note. */
export function twoPane(): boolean {
  return !media.phone;
}

export function viewTitle(view: View, tree: Tree): string {
  if (view.kind === "root") return "Notes";
  if (view.kind === "all") return "Recent";
  if (view.kind === "shared-notes") return "Shared";
  if (view.kind === "trash") return "Trash";
  if (view.kind === "ask") return "Scribe";
  if (view.kind === "tasks") return "Tasks";
  if (view.kind === "tags") return "Tags";
  if (view.kind === "tag") return `#${view.tag}`;
  if (view.kind === "view") return viewsState.list.find((v) => v.id === view.id)?.name ?? "New View";
  return tree.notebooks.find((n) => n.id === view.id)?.name ?? "Notes";
}

/** Where new notes from `view` go: Shared, Trash and view-only notebooks can't take them, so the top folder does. */
export function addableView(view: View): View {
  if (view.kind === "shared-notes" || view.kind === "trash" || view.kind === "ask" || view.kind === "tasks" || view.kind === "tags" || view.kind === "tag" || view.kind === "view")
    return { kind: "root" };
  if (view.kind === "notebook") {
    const id = view.id;
    if (app.tree.notebooks.find((n) => n.id === id)?.role === "viewer") return { kind: "root" };
  }
  return view;
}

/**
 * Apple Notes-style compose: make the note and drop straight into it. It's made on the device first and sent to
 * the server in the background, so it opens at once on any connection.
 * `add` starts it with a voice memo recording or the picked photos instead of the cursor.
 */
export async function composeNote(view: View = app.view, add: "memo" | File[] | null = null, into?: { notebook: string | null; type: string }) {
  // From a saved view the note is made where the view says, with its type, and the view stays behind it.
  const stay = into ? view : null;
  view = addableView(view);
  const notebook = into ? into.notebook : view.kind === "notebook" ? view.id : null;
  const id = uuidv7();
  // Always made on the device first, so the note shows at once; online, flush sends it in the background.
  await queueNote(id, notebook);
  const role = notebook ? (app.tree.notebooks.find((n) => n.id === notebook)?.role ?? "editor") : "owner";
  app.tree.notes.push({ id, notebook_id: notebook, title: "", preview: "", owner: app.user!.display_name, role, updated_at: Date.now(), shared: false });
  saveTree();
  app.freshNote = id;
  app.freshAdd = add;
  app.freshInsert = null;
  app.freshType = into ? into.type : defaultTypeOf(notebook);
  navigate(stay ?? view, id);
  if (app.status === "online") void flush().then(() => refreshTree());
}

/** The type new notes in a notebook start with, when it has one that still exists. */
export function defaultTypeOf(notebook: string | null): string | null {
  const id = notebook ? (app.tree.notebooks.find((n) => n.id === notebook)?.default_type_id ?? null) : null;
  return id && typeById(id) && !typeById(id)!.deleted ? id : null;
}

/** Today's note's title and heading: the long-form date, e.g. "Friday, December 4, 2026". */
export function todayTitle(): string {
  return new Date().toLocaleDateString(undefined, { weekday: "long", year: "numeric", month: "long", day: "numeric" });
}

/** The notebook Today uses: the one picked in Settings if you own it, else a top-level "Daily". */
export function dailyNotebook(picked: string | null | undefined, notebooks: TreeNotebook[]) {
  const mine = notebooks.find((n) => n.id === picked && n.role === "owner");
  return mine ?? notebooks.find((n) => n.name === "Daily" && n.role === "owner" && n.parent_id === null);
}

/**
 * The Today action: opens today's note in the "Daily" notebook, making either when missing. A new
 * note starts with the date as a heading, and the editor leaves the cursor on the line under it.
 */
export async function openToday() {
  const title = todayTitle();
  try {
    const daily = () => dailyNotebook(app.user?.daily_notebook_id, app.tree.notebooks);
    let nb = daily();
    if (!nb) {
      await api.createNotebook("Daily", null);
      await refreshTree();
      nb = daily();
    }
    if (!nb) return toast("Couldn't open today's note");
    const view: View = { kind: "notebook", id: nb.id };
    // The tree holds live notes only, so one titled with today's date here is not in the trash.
    const existing = app.tree.notes.find((n) => n.notebook_id === nb!.id && n.role === "owner" && n.title === title);
    if (existing) return navigate(view, existing.id);
    const id = uuidv7();
    await api.createNote(nb.id, id);
    app.freshNote = id;
    app.freshInsert = `# ${title}\n`;
    app.freshType = defaultTypeOf(nb.id);
    navigate(view, id);
    void refreshTree();
  } catch (err) {
    toast(err instanceof ApiError ? err.message : UNREACHABLE);
  }
}

/** Keeps the tree on the device, so the app opens offline. */
export function saveTree() {
  void cache.saveTree($state.snapshot(app.tree));
}

/** Offline, a note's title and preview in lists follow its text here, as the server would. */
export function retitle(id: string, body: string) {
  const note = app.tree.notes.find((n) => n.id === id);
  if (!note) return;
  const [title = "", preview = ""] = body.split("\n").map(plainLine).filter(Boolean);
  if (note.title === title && note.preview === preview) return;
  note.title = title;
  note.preview = preview;
  note.updated_at = Date.now();
  saveTree();
}

/** A line without its Markdown block marks, like the server's `plain_line`. */
function plainLine(line: string): string {
  let l = line.trim().replace(/^#+\s*/, "").replace(/^>+\s*/, "");
  l = l.replace(/^(- \[[ xX]\] |[*+-] |\d+\. )/, "");
  const embed = l.match(/^!\[([^\]]*)\]\(att:[^)]*\)$/);
  if (embed) return embed[1].trim().slice(0, 120);
  return l.replaceAll("**", "").replaceAll("~~", "").replaceAll("`", "").trim().slice(0, 120);
}

/** Files an import takes: Markdown and zips of it. */
export const importable = (f: File) => /\.(md|markdown|txt|zip|enex)$/i.test(f.name);

/** Brings notes in from Markdown files, zips or Evernote exports, then offers to show where they went. */
export async function importNotes(files: File[], view: View = { kind: "root" }) {
  view = addableView(view);
  toast(files.length === 1 ? `Importing ${files[0].name}…` : `Importing ${files.length} files…`, undefined, 60_000);
  try {
    const r = await api.importNotes(files, view.kind === "notebook" ? view.id : null);
    void refreshTree();
    const where: View = r.notebook_id ? { kind: "notebook", id: r.notebook_id } : view;
    const skipped = r.skipped.length ? ` · ${r.skipped.length} skipped` : "";
    toast(`Imported ${r.notes} ${r.notes === 1 ? "note" : "notes"}${skipped}`, { label: "Show", run: () => navigate(where) });
  } catch (err) {
    toast(err instanceof ApiError ? err.message : UNREACHABLE);
  }
}

let refreshing: Promise<void> | null = null;
let stale = false;
let afterTree: (() => void)[] = [];

/**
 * Coalesces bursts of tree_changed, but always refetches once more if a change landed mid-request.
 * `after` runs once the settled tree (including any refetch) is in place.
 */
export function refreshTree(after?: () => void): Promise<void> {
  if (after) afterTree.push(after);
  if (refreshing) {
    stale = true;
    return refreshing;
  }
  stale = false;
  refreshing = api
    .tree()
    .then((t) => {
      // Notes made offline stay listed until the server has them.
      for (const n of app.tree.notes) if (isQueued(n.id) && !t.notes.some((m) => m.id === n.id)) t.notes.push(n);
      app.tree = t;
      app.treeLoaded = true;
      saveTree();
    })
    .catch((e) => {
      console.warn("tree refresh failed", e);
      app.treeLoaded = true;
    })
    .finally(() => {
      refreshing = null;
      if (stale) {
        // The refetch settles the tree; the afters wait for it, still queued.
        void refreshTree();
      } else {
        const fns = afterTree;
        afterTree = [];
        for (const f of fns) f();
      }
    });
  return refreshing;
}

/** The note ids of the tree, for the pass that saves every note on this device. */
function treeNoteIds() {
  return app.tree.notes.map((n) => n.id);
}

/** Fetches the signed-in user again, after another device changed a setting. */
async function refreshMe() {
  try {
    const user = await api.me();
    if (app.user?.id === user.id) setUser(user);
  } catch {}
}

/** Replaces the signed-in user and keeps a copy for opening offline. */
export function setUser(user: User) {
  // An unchanged answer keeps the object, so nothing reading app.user (an open note's presence, say) re-runs.
  if (JSON.stringify(app.user) !== JSON.stringify(user)) app.user = user;
  rememberUser(user);
}

export function startSession(user: User) {
  app.user = user;
  openCache(user);
  void cache.loadTexts();
  // The saved tree shows at once, and is all there is with no network.
  void cache.tree().then((t) => {
    if (t && app.user?.id === user.id && !app.tree.notebooks.length && !app.tree.notes.length) {
      app.tree = t;
      app.treeLoaded = true;
    }
  });
  void loadQueue();
  sync.onTreeChanged = () => void refreshTree(() => sync.saveAll(treeNoteIds));
  sync.onTasksChanged = () => void refreshTasks();
  sync.onMeChanged = () => void refreshMe();
  sync.onTypesChanged = () => void refreshTypes();
  sync.onPropsChanged = () => void app.propsTick++;
  sync.onViewsChanged = () => void refreshViews();
  loadSavedTypes();
  startReminders((fn) => (sync.onReminder = fn));
  sync.onNotesSaved = (done, total, saving) => {
    app.notesSaved = { done, total, saving };
  };
  sync.onStatus = (s) => {
    clearTimeout(offlineTimer);
    if (s === "offline" && app.status === "online" && navigator.onLine !== false) {
      // Hold the offline bar back; a reconnect within the grace cancels it.
      offlineTimer = setTimeout(() => {
        app.status = "offline";
        offlineTimer = undefined;
      }, OFFLINE_GRACE_MS);
    } else {
      app.status = s;
    }
    if (s === "online") {
      void flush().then(() => refreshTree(() => sync.saveAll(treeNoteIds)));
      void refreshTypes();
      // Fetched again after opening offline, when the first try failed.
      api.features().then((f) => (app.features = f), () => {});
    }
    // A dropped connection can mean the session ended (password reset, account disabled).
    if (s === "offline" && app.user) {
      api.me().catch((e) => {
        if (e instanceof ApiError && e.status === 401) {
          sync.disconnect();
          // Saved notes stay, in case edits made offline haven't reached the server; only this account opens them.
          void closeCache(false);
          app.user = null;
          app.signedOutReason = "You were signed out. Sign in again to continue.";
        }
      });
    }
  };
  sync.connect();
  sync.saveAll(treeNoteIds);
  void refreshTree();
  void refreshTypes();
  void refreshViews();
  readHash();
}

export async function endSession() {
  sync.disconnect();
  await api.logout().catch(() => {});
  // Nothing of this account stays on the device for the next person.
  await closeCache(true);
  endChat();
  forgetTasks();
  typesState.list = [];
  viewsState.list = [];
  viewsState.loaded = false;
  app.user = null;
  app.tree = { notebooks: [], notes: [], shared: [] };
  app.treeLoaded = false;
  app.settings = false;
  history.replaceState(null, "", "/#/");
}

// Routes live in the hash so every screen change is a history entry and the phone's
// back button steps back through them:
//   #/                                the top folder: top-level notebooks and loose notes
//   #/all  #/shared  #/nb/<id>        Recent, Shared with You, a notebook
//   #/trash                           deleted notes and notebooks
//   #/ask                             Ask: a conversation with your notes
//   #/tasks                           Tasks: open checkboxes from every note
//   #/tags  #/tag/<tag>               Tags with their counts, and one tag's notes
//   #/settings  #/settings/<page>      Settings, and its pages (SETTINGS_PAGES)
//   #/note/<id>  #/nb/<id>/note/<id>  a note, remembering the list it came from

function viewPath(view: View): string {
  if (view.kind === "notebook") return `nb/${view.id}`;
  if (view.kind === "root") return "";
  if (view.kind === "trash") return "trash";
  if (view.kind === "ask") return "ask";
  if (view.kind === "tasks") return "tasks";
  if (view.kind === "tags") return "tags";
  if (view.kind === "tag") return `tag/${view.tag}`;
  if (view.kind === "view") return `view/${view.id}`;
  return view.kind === "shared-notes" ? "shared" : "all";
}

function hashFor(view: View | null, noteId: string | null): string {
  const path = [viewPath(view ?? { kind: "root" }), noteId ? `note/${noteId}` : ""].filter(Boolean).join("/");
  return `#/${path}`;
}

function apply(view: View | null, noteId: string | null) {
  app.settings = false;
  app.view = view ?? { kind: "root" };
  app.noteId = noteId;
  app.pane = noteId ? "editor" : "list";
}

/** Goes to a screen: a view's note list, or a note inside it. `null` is the top folder. */
export function navigate(view: View | null, noteId: string | null = null, replace = false) {
  apply(view, noteId);
  const hash = hashFor(view, noteId);
  if (location.hash === hash) return;
  if (replace) history.replaceState(history.state, "", hash);
  else history.pushState({ from: location.hash }, "", hash);
}

export function openNote(id: string) {
  navigate(app.view, id);
}

/** Goes to Ask; with a question, starts a new conversation about it. */
export function openAsk(question?: string) {
  navigate({ kind: "ask" });
  if (question) startChat(question);
}

/** Opens Settings, or one of its pages: `#/settings`, `#/settings/keys`. */
export function openSettings(page: SettingsPage = "") {
  const hash = page ? `#/settings/${page}` : "#/settings";
  app.settings = true;
  app.settingsPage = page;
  if (location.hash !== hash) history.pushState({ from: location.hash }, "", hash);
}

/**
 * In-app back always goes to the parent screen (note -> its list -> notebooks). It pops
 * history when the previous entry is that parent, so the phone's back button stays in step.
 */
export function goBack() {
  if (app.settings) {
    if (history.state?.from !== undefined) return history.back();
    if (!app.settingsPage) return navigate(null, null, true);
    app.settingsPage = "";
    return history.replaceState(null, "", "#/settings");
  }
  const parent = app.noteId ? app.view : parentView(app.view);
  // The top folder, Recent and Shared are tabs; there's nothing above them.
  if (!app.noteId && !parent) return;
  if (history.state?.from === hashFor(parent, null)) return history.back();
  navigate(parent, null, true);
}

/** The screen above a note list: a notebook's parent notebook or the top folder, or nothing for tabs. */
export function parentView(view: View): View | null {
  // Trash sits at the bottom of the top folder, and on phones Recent does too; Tags sits with them.
  if (view.kind === "trash" || view.kind === "tags" || view.kind === "view" || (view.kind === "all" && media.phone)) return { kind: "root" };
  // A tag's notes sit under the Tags page.
  if (view.kind === "tag") return { kind: "tags" };
  if (view.kind !== "notebook") return null;
  const nb = app.tree.notebooks.find((n) => n.id === view.id);
  if (nb?.parent_id && app.tree.notebooks.some((n) => n.id === nb.parent_id)) return { kind: "notebook", id: nb.parent_id };
  // A shared notebook's top sits in Shared with You, not in your own folders.
  return nb && nb.role !== "owner" ? { kind: "shared-notes" } : { kind: "root" };
}

/** Where a note or notebook lives, outermost first, for "in Home › Kitchen" labels. */
export function pathOf(notebookId: string | null): string[] {
  const out: string[] = [];
  let id = notebookId;
  while (id) {
    const nb = app.tree.notebooks.find((n) => n.id === id);
    if (!nb) break;
    out.unshift(nb.name);
    id = nb.parent_id;
  }
  return out;
}

/** A notebook and everything inside it, for searching a folder. */
export function subtree(id: string | null): Set<string | null> {
  const out = new Set<string | null>([id]);
  let grew = true;
  while (grew) {
    grew = false;
    for (const nb of app.tree.notebooks) {
      if (!out.has(nb.id) && (id === null ? nb.role === "owner" && (nb.parent_id === null || out.has(nb.parent_id)) : out.has(nb.parent_id))) {
        out.add(nb.id);
        grew = true;
      }
    }
  }
  return out;
}

export function readHash() {
  const h = location.hash.replace(/^#\/?/, "");
  const [first, page = ""] = h.split("/");
  if (first === "settings") {
    app.settings = true;
    app.settingsPage = SETTINGS_PAGES.find((p) => p === page) ?? "";
    return;
  }
  const id = "([0-9a-f-]{36})";
  const note = h.match(new RegExp(`(?:^|/)note/${id}$`))?.[1] ?? null;
  const base = h.replace(/\/?note\/[0-9a-f-]{36}$/, "");
  let view: View = { kind: "root" };
  const nb = base.match(new RegExp(`^nb/${id}$`));
  if (nb) view = { kind: "notebook", id: nb[1] };
  else if (base === "shared") view = { kind: "shared-notes" };
  else if (base === "all") view = { kind: "all" };
  else if (base === "trash") view = { kind: "trash" };
  else if (base === "ask") view = { kind: "ask" };
  else if (base === "tasks") view = { kind: "tasks" };
  else if (base === "tags") view = { kind: "tags" };
  else if (/^view\/(new|[0-9a-f-]{36})$/.test(base))  view = { kind: "view", id: base.slice(5) };
  // A tag may hold "/" (like home/garden), so its name is everything after "tag/".
  else if (base.startsWith("tag/")) view = { kind: "tag", tag: base.slice(4).toLowerCase() };
  apply(view, note);
}

export function notesFor(view: View, tree: Tree): TreeNote[] {
  switch (view.kind) {
    case "root":
      return tree.notes.filter((n) => n.role === "owner" && n.notebook_id === null);
    case "all":
      // Recent: every note you can see, newest first.
      return tree.notes.toSorted((a, b) => b.updated_at - a.updated_at);
    case "notebook":
      return tree.notes.filter((n) => n.notebook_id === view.id);
    case "shared-notes": {
      const direct = new Set(
        tree.shared.filter((s) => s.resource_type === "note" && !s.hidden).map((s) => s.resource_id),
      );
      return tree.notes.filter((n) => direct.has(n.id));
    }
    case "trash":
    case "ask":
    case "tasks":
    case "tags":
    case "tag":
    case "view":
      return [];
  }
}

/** "Shared with Bob", "Shared with Bob and Carol", "Shared with 3 people". Empty when it's no one. */
export function sharedWithLabel(names: string[]) {
  if (!names.length) return "";
  return names.length <= 2 ? `Shared with ${names.join(" and ")}` : `Shared with ${names.length} people`;
}

/** Stable per-user cursor color. */
export function colorFor(userId: string): string {
  const colors = ["user-blue", "user-green", "user-orange", "user-purple", "user-red"];
  let h = 0;
  for (const c of userId) h = (h * 31 + c.charCodeAt(0)) >>> 0;
  return colors[h % colors.length];
}

/** Holds a note at the top of every list it appears in, or lets it drop back. Shown at once; put back if the server refuses. */
export async function pinNote(id: string, pinned: boolean) {
  const note = app.tree.notes.find((n) => n.id === id);
  if (note) {
    note.pinned = pinned;
    saveTree();
  }
  try {
    await api.pinNote(id, pinned);
  } catch {
    if (note) {
      note.pinned = !pinned;
      saveTree();
    }
    toast("Couldn't pin that");
  }
}

/** Moves a note to the trash, with Undo instead of an "are you sure?". Shown at once; put back if the server refuses. */
export async function trashNote(id: string) {
  const at = app.tree.notes.findIndex((n) => n.id === id);
  if (at < 0) return;
  const note = app.tree.notes[at]!;
  app.tree.notes.splice(at, 1);
  if (app.noteId === id) goBack();
  saveTree();
  // The server call is kept; Undo waits for it, so it can't restore a note the server never took.
  const deleted = api.deleteNote(id).then(
    () => true,
    () => false,
  );
  toast("Note moved to trash", {
    label: "Undo",
    run: async () => {
      if (!(await deleted)) return;
      await api.restore("note", id).then(() => refreshTree());
    },
  });
  if (!(await deleted)) {
    app.tree.notes.splice(at, 0, note);
    saveTree();
    toast("Couldn't move that to the trash");
  }
}

/** Moves a notebook to the trash; its notes stay listed until the next tree refresh tidies up. Shown at once; put back if the server refuses. */
export async function trashNotebook(id: string, name: string) {
  const at = app.tree.notebooks.findIndex((n) => n.id === id);
  if (at < 0) return;
  const notebook = app.tree.notebooks[at]!;
  const wasOpen = app.view.kind === "notebook" && app.view.id === id;
  // The parent is worked out before the row goes, while the tree still knows the notebook.
  const above = wasOpen ? parentView(app.view) : null;
  app.tree.notebooks.splice(at, 1);
  if (above) navigate(above, null, true);
  saveTree();
  const deleted = api.deleteNotebook(id).then(
    () => true,
    () => false,
  );
  toast(`“${name}” moved to trash`, {
    label: "Undo",
    run: async () => {
      if (!(await deleted)) return;
      await api.restore("notebook", id).then(() => refreshTree());
    },
  });
  if (!(await deleted)) {
    app.tree.notebooks.splice(at, 0, notebook);
    saveTree();
    if (wasOpen) navigate({ kind: "notebook", id }, null, true);
    toast("Couldn't move that to the trash");
  }
}

/** Renames a notebook, shown at once; the old name comes back if the server refuses. */
export async function renameNotebook(id: string, name: string) {
  const notebook = app.tree.notebooks.find((n) => n.id === id);
  const was = notebook?.name;
  if (notebook) {
    notebook.name = name;
    saveTree();
  }
  try {
    await api.renameNotebook(id, name);
  } catch {
    if (notebook) {
      notebook.name = was!;
      saveTree();
    }
    toast("Couldn't rename that");
  }
}

/** A note or notebook being dragged onto a sidebar folder (desktop only). */
export type Movable = { kind: "note" | "notebook"; id: string };
export const drag = $state({ item: null as Movable | null });

function placeOf(item: Movable) {
  if (item.kind === "note") {
    const n = app.tree.notes.find((x) => x.id === item.id);
    return n && { role: n.role, owner: n.owner, at: n.notebook_id };
  }
  const nb = app.tree.notebooks.find((x) => x.id === item.id);
  return nb && { role: nb.role, owner: nb.owner, at: nb.parent_id };
}

/** Whether `item` can move into `target` (a notebook id, or null for the top folder); the same rules as Move to…. */
export function canMoveTo(item: Movable, target: string | null): boolean {
  const from = placeOf(item);
  if (!from || from.role === "viewer" || from.at === target) return false;
  // Only the owner can put things at the top level.
  if (target === null) return from.role === "owner";
  const nb = app.tree.notebooks.find((x) => x.id === target);
  if (!nb || nb.role === "viewer" || nb.owner !== from.owner) return false;
  // A notebook can't go inside itself or anything in it.
  return item.kind === "note" || !subtree(item.id).has(target);
}

/** Moves a note or notebook, with Undo to put it back. Says whether it moved. */
export async function moveTo(item: Movable, target: string | null): Promise<boolean> {
  const from = placeOf(item)?.at ?? null;
  const send = (to: string | null) => (item.kind === "note" ? api.moveNote(item.id, to) : api.moveNotebook(item.id, to));
  try {
    await send(target);
    await refreshTree();
    const label = target ? (app.tree.notebooks.find((n) => n.id === target)?.name ?? "notebook") : "Notes";
    toast(`Moved to ${label}`, { label: "Undo", run: () => void send(from).then(() => refreshTree()) });
    return true;
  } catch (err) {
    toast(err instanceof ApiError ? err.message : UNREACHABLE);
    return false;
  }
}
