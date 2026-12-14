import { today, type Repeat, type When } from "./dates";
import { messageFor } from "./errors";
export type Role = "viewer" | "editor" | "owner";

export interface User {
  id: string;
  username: string;
  display_name: string;
  is_admin: boolean;
  /** What Scribe may do with your notes. Absent from older servers. */
  scribe_access?: "read" | "add" | "full";
  /** The notebook Today uses; null or absent means a top-level notebook named Daily. */
  daily_notebook_id?: string | null;
}

export interface TreeNotebook {
  id: string;
  parent_id: string | null;
  name: string;
  owner: string;
  role: Role;
  updated_at: number;
  /** Has a share of its own, either given by you or to you. */
  shared: boolean;
  /** Who it's shared with, by display name: only on your own notebooks. Missing from trees saved by older versions. */
  shared_with?: string[];
  /** New notes made here start with this type (its owner's live type). */
  default_type_id?: string | null;
  owner_id?: string;
}

export interface TreeNote {
  id: string;
  notebook_id: string | null;
  title: string;
  preview: string;
  owner: string;
  role: Role;
  updated_at: number;
  shared: boolean;
  /** Who it's shared with, by display name: only on your own notes. Missing from trees saved by older versions. */
  shared_with?: string[];
  /** Its checkboxes are a plain list, kept out of Tasks. Missing from trees saved by older versions. */
  hide_tasks?: boolean;
  /** Pinned to the top of every list it appears in. Missing from trees saved by older versions. */
  pinned?: boolean;
  /** Its note type's id, if it has one. Missing from older servers and trees. */
  type_id?: string | null;
}

export type PropKind = "text" | "number" | "date" | "choice" | "rating" | "link" | "daterange";
export type OptStyle = "plain" | "accent" | "strong";
export interface PropOption {
  id: string;
  label: string;
  style: OptStyle;
}
/** One property of a note type. A note's value for it lives in the note, under `p.<id>`. */
export interface PropDef {
  id: string;
  name: string;
  kind: PropKind;
  options?: PropOption[];
  unit?: string;
  unit_before?: boolean;
  /** A link that holds a list of notes. */
  multi?: boolean;
}
/** A note type, as /types lists it: yours, and others' that a note you can see uses. */
export interface NoteType {
  id: string;
  owner_id: string;
  owner: string;
  mine: boolean;
  name: string;
  icon: string;
  position: number;
  updated_at: number;
  deleted: boolean;
  note_count: number;
  properties: PropDef[];
  removed_properties: { id: string; name: string; kind: PropKind }[];
}
/** What you send to make or change a type's properties: an id keeps a property, no id makes one. */
export interface PropIn {
  id?: string;
  name: string;
  kind: PropKind;
  options?: { id?: string; label: string; style?: OptStyle }[];
  unit?: string;
  unit_before?: boolean;
  multi?: boolean;
}

/** The notes whose link properties point at a note, as /notes/:id/relations groups them. */
export interface RelationGroup {
  type_id: string;
  type_name: string;
  prop_id: string;
  prop_name: string;
  notes: Backlink[];
}

/** A note that links to another one with [[its title]], as /notes/:id/backlinks lists them. */
export interface Backlink {
  id: string;
  title: string;
  notebook_id: string | null;
  updated_at: number;
}

/** One condition of a saved view; `empty` and `not_empty` take no value. */
export interface ViewCond {
  field: string;
  op: string;
  value?: string | number | boolean | string[];
}
export interface ViewSort {
  field: string;
  dir: "asc" | "desc";
}
/** A view is always over one type, which gives the table its columns. */
export interface ViewQuery {
  type_id: string;
  where: ViewCond[];
  sort: ViewSort[];
}
export interface ViewLayout {
  kind: "table" | "board";
  /** A table's columns; empty for a board. */
  columns: string[];
  /** A board's columns are the options of this choice property. */
  group_by?: string;
  /** Properties shown on a board card under its title, at most 3. */
  card?: string[];
}
export interface SavedView {
  id: string;
  name: string;
  query: ViewQuery;
  layout: ViewLayout;
  position: number;
  updated_at: number;
  /** How many notes it holds now; `null` when its type is gone. */
  count: number | null;
}
export interface ViewRow {
  id: string;
  title: string;
  notebook_id: string | null;
  updated_at: number;
  pinned: boolean;
  tags: string[];
  /** The stored values by property id: numbers, text, option ids, note ids. */
  props: Record<string, string | number | string[]>;
}
export interface ViewRun {
  total: number;
  type_total: number;
  /** Conditions and sort keys whose property was removed, which didn't apply. */
  ignored: { field: string; in: "where" | "sort" }[];
  rows: ViewRow[];
  /** The titles of the notes the rows link to, by id. */
  links: Record<string, string>;
}

/** A #tag and how many of your notes hold it, as /tags lists them. */
export interface TagInfo {
  tag: string;
  count: number;
}

/** A note a tag holds, as /tags/:tag/notes lists them. */
export interface TagNote {
  id: string;
  title: string;
  notebook_id: string | null;
  updated_at: number;
}

export interface SharedRoot {
  share_id: string;
  resource_type: "note" | "notebook";
  resource_id: string;
  hidden: boolean;
}

/** Something you deleted directly, not what was swept along inside a deleted notebook. */
export interface TrashItem {
  resource_type: "note" | "notebook";
  id: string;
  /** A notebook's name or a note's title. */
  name: string;
  deleted_at: number;
  /** When the server removes it for good. */
  purge_at: number;
}

export interface Tree {
  notebooks: TreeNotebook[];
  notes: TreeNote[];
  shared: SharedRoot[];
}

export interface ShareInfo {
  id: string;
  username: string;
  display_name: string;
  role: "viewer" | "editor";
}

export interface UserSummary {
  id: string;
  username: string;
  display_name: string;
}

export interface CreatedInvite {
  id: string;
  token: string;
  expires_at: number;
  /** Full link when the server sets GNOTES_INVITE_URL. */
  url?: string;
}

export interface PendingInvite {
  id: string;
  resource_type: "note" | "notebook" | null;
  resource_id: string | null;
  role: string;
  created_at: number;
  expires_at: number;
}

export interface InvitePreview {
  inviter: string;
  shared: string | null;
  expires_at: number;
}

export interface AdminUser {
  id: string;
  username: string;
  display_name: string;
  is_admin: boolean;
  disabled: boolean;
  created_at: number;
}

/** A key an agent or script uses to reach /api/v1 as you. The key itself is only shown when made. */
export interface ApiKey {
  id: string;
  name: string;
  /** `read` may only GET; `add` may also make notes and add to the end of one; `write` may change anything. */
  scope: "read" | "add" | "write";
  created_at: number;
  last_used_at: number | null;
  /** The notebook (and those inside it) the key is limited to; null for all notes. */
  notebook_id: string | null;
  /** That notebook's name; null with no limit, or when the notebook is gone. */
  notebook_name: string | null;
}

export interface AttachmentMeta {
  id: string;
  note_id: string;
  filename: string;
  mime: string;
  size: number;
}

export interface ImportResult {
  notes: number;
  notebooks: number;
  attachments: number;
  /** Files that weren't notes or something a note links to. */
  skipped: string[];
  /** The notebook the first zip became. */
  notebook_id: string | null;
}

/** A piece of a search snippet; `hit` pieces are the words that matched. */
export interface SnippetPart {
  text: string;
  hit: boolean;
}

/** A note that matched a search, best first. Only notes you can see come back. */
/** A checkbox line in a note, from the server's task index (server/src/tasks.rs). */
export interface TaskItem {
  note: string;
  /** The note's title. */
  title: string;
  notebook: string | null;
  /** 0-based line in the note's text. */
  line: number;
  /** The task without its "- [ ]" or due date. */
  text: string;
  done: boolean;
  /** "YYYY-MM-DD", from an "@YYYY-MM-DD" in the line. */
  due: string | null;
  /** "HH:MM", 24-hour, from a time after the date: a reminder then, in local time. */
  time: string | null;
  /** From "every day|weekday|week|month" after the date or time. */
  repeat: Repeat | null;
  /** The column, for a card on a kanban board. */
  column: string | null;
}

export interface SearchResult {
  note: string;
  title: string;
  /** A few words around the match, from anywhere in the note. */
  snippet: SnippetPart[];
  /** Which search found it: "text" (full-text) or "meaning" (semantic search, whose snippet has no hits). */
  source: string;
  /** The attached PDF the snippet came from, when the match is in its text. */
  file?: string;
}

/** One message of an Ask conversation. */
export interface AskMessage {
  role: "user" | "assistant";
  text: string;
}

/** A note Ask found for a question; `n` is its number in the answer's [n] citations. */
export interface AskNote {
  n: number;
  note: string;
  title: string;
  /** The passage that matched, with the question's words as hits. */
  snippet: SnippetPart[];
}

/** The notes Ask found, which come before the answer. */
export interface AskSources {
  /** What was searched: the question, or a follow-up rewritten to stand on its own. */
  query: string;
  /** Its words, lowercased, for marking them in titles. */
  terms: string[];
  notes: AskNote[];
}

/** Ask's finished answer, with [n] citations; null when the notes don't say. `cited` are numbers of notes it was given. */
export interface AskDone {
  answer: string | null;
  cited: number[];
}

/** One thing Scribe did in a turn, as an `action` event. Undo sends it back as it came; `before` and `after` are for the server. */
export interface AskAction {
  /** What changed. */
  kind: "created" | "appended" | "task_added" | "task_done" | "replaced" | "moved" | "trashed" | "notebook_created" | "notebook_renamed" | "notebook_moved" | "notebook_default_type" | "type_created" | "type_updated" | "props_set";
  /** The note's id, or the notebook's for a notebook_ kind. */
  note: string;
  title: string;
  /** What was written. */
  text: string;
  before?: string | null;
  after?: string | null;
  /** The task's line, for task actions. */
  line?: number | null;
}

/** One saved version of a note, as /notes/:id/history lists them: an editing session's end state. */
export interface NoteVersion {
  id: number;
  user_id: string | null;
  display_name: string | null;
  created_at: number;
  /** The API key that made this entry, or null for a person's own edits. */
  key_name: string | null;
}

/** A note's AI summary. `summary` is null until someone asks for one. */
export interface NoteSummary {
  summary: string | null;
  /** The note has changed since this summary was made. */
  stale?: boolean;
  created_at?: number;
}

export interface Features {
  transcription: boolean;
  /** Text appears in the note while a voice memo is being recorded. */
  live_transcription: boolean;
  /** Photos can have the text in them read out, on request. */
  photo_text: boolean;
  /** Notes can be summarized, on request, in their Summary tab. */
  summaries: boolean;
  /** Notes are embedded, so Ask finds them by meaning. Absent from older servers. */
  semantic_search?: boolean;
  /** Questions can be asked of your notes (semantic search plus the summary chat model). */
  ask?: boolean;
  /** Scribe can act, not just answer (the chat model takes tools). Absent from older servers. */
  ask_actions?: boolean;
  max_upload: number;
  /** The server's release, e.g. "0.7.0", or "dev". */
  version: string;
}

/** An outside service the server calls (speech-to-text, photo reading), as Settings shows it. */
export interface ServiceSettings {
  enabled: boolean;
  url: string;
  model: string;
  has_key: boolean;
  from_env: boolean;
  /** Speech-to-text only: the live (websocket) endpoint. */
  realtime_url?: string;
}

/** `key` absent keeps the saved one; null clears it. */
export interface ServiceInput {
  url: string;
  model: string;
  key?: string | null;
  realtime_url?: string;
  /** False switches the service off but keeps what's filled in. */
  enabled?: boolean;
}

export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
  ) {
    super(message);
  }
}

/** A request that hangs would hold the app's first paint, or any caller, indefinitely. */
const REQUEST_TIMEOUT = 15_000;

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  // Uploads can be large and slow on purpose, so they keep all the time they need.
  const timed = !(body instanceof FormData || body instanceof Blob);
  const ctrl = timed ? new AbortController() : null;
  const timer = timed ? setTimeout(() => ctrl?.abort(), REQUEST_TIMEOUT) : undefined;
  try {
    const res = await fetch(`/api${path}`, {
      method,
      headers: body === undefined ? undefined : { "content-type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
      credentials: "same-origin",
      signal: ctrl?.signal,
    });
    // A body that stops arriving after the timeout is the timeout, not an empty reply.
    const data = await res.json().catch((err) => {
      if (ctrl?.signal.aborted) throw err;
      return {};
    });
    if (!res.ok) throw new ApiError(res.status, data.error ?? "unknown", messageFor(res.status, data.message));
    return data as T;
  } catch (err) {
    // A timeout has to surface as what a failed connection is, so `unreachable` accepts it.
    if (err instanceof DOMException && err.name === "AbortError") throw new TypeError("timeout");
    throw err;
  } finally {
    clearTimeout(timer);
  }
}

/**
 * The next turn of an Ask conversation (`messages` ends with the new question). The server streams
 * it: `onSources` gets the notes found, `onText` each piece of the answer as it's written, and the
 * promise resolves with the whole answer.
 */
async function ask(
  messages: AskMessage[],
  on: { onSources: (s: AskSources) => void; onText: (piece: string) => void; onAction?: (a: AskAction) => void },
  signal?: AbortSignal,
): Promise<AskDone> {
  const res = await fetch("/api/ask", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ messages }),
    credentials: "same-origin",
    signal,
  });
  if (!res.ok || !res.body) {
    const data = await res.json().catch(() => ({}));
    throw new ApiError(res.status, data.error ?? "unknown", messageFor(res.status, data.message));
  }
  // Server-sent events: blocks of "event: <name>" and "data: <json>" lines, a blank line apart.
  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = "";
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += value;
    let end;
    while ((end = buffer.indexOf("\n\n")) >= 0) {
      const block = buffer.slice(0, end);
      buffer = buffer.slice(end + 2);
      const name = /^event: ?(.*)$/m.exec(block)?.[1];
      const data = /^data: ?(.*)$/m.exec(block)?.[1];
      if (!name || data === undefined) continue;
      const body = JSON.parse(data);
      if (name === "sources") on.onSources(body);
      else if (name === "delta") on.onText(body.text);
      else if (name === "action") on.onAction?.(body);
      else if (name === "done") return body;
      else if (name === "error") throw new ApiError(409, "conflict", body.message);
    }
  }
  throw new ApiError(0, "unknown", "The answer stopped partway");
}

export const api = {
  me: () => request<User>("GET", "/me"),
  login: (username: string, password: string) => request<User>("POST", "/auth/login", { username, password }),
  logout: () => request("POST", "/auth/logout", {}),
  setupNeeded: () => request<{ needed: boolean }>("GET", "/auth/setup"),
  setup: (username: string, display_name: string, password: string) =>
    request<User>("POST", "/auth/setup", { username, display_name, password }),
  users: () => request<UserSummary[]>("GET", "/users"),
  updateMe: (display_name: string) => request<User>("PATCH", "/me", { display_name }),
  /** What Scribe may do with your notes. */
  setDailyNotebook: (notebook_id: string | null) => request<User>("PATCH", "/me/daily", { notebook_id }),
  setScribeAccess: (access: User["scribe_access"]) => request<User>("PATCH", "/me/scribe", { access }),
  /** The note data this device's copies lack, for the ids asked about; `have` maps an id to the base64 version vector it has (empty for none). The reply holds a page; `rest` is what to ask for again. */
  noteSnapshots: (have: Record<string, string>) =>
    request<{ notes: { id: string; data: string }[]; rest: string[] }>("POST", "/notes/snapshots", { have }),
  /** Takes one of Scribe's changes back (an `action` event's data). */
  undoAskAction: (action: AskAction) => request("POST", "/ask/undo", { action }),
  changePassword: (current: string, next: string) => request("POST", "/me/password", { current, new: next }),
  logoutOthers: () => request("POST", "/me/logout-others", {}),
  apiKeys: () => request<ApiKey[]>("GET", "/me/keys"),
  createApiKey: (name: string, scope: ApiKey["scope"], notebook_id: string | null) =>
    request<{ key: ApiKey; token: string }>("POST", "/me/keys", { name, scope, notebook_id }),
  revokeApiKey: (id: string) => request("DELETE", `/me/keys/${id}`),
  adminUsers: () => request<AdminUser[]>("GET", "/admin/users"),
  adminUpdateUser: (id: string, patch: { is_admin?: boolean; disabled?: boolean }) =>
    request("PATCH", `/admin/users/${id}`, patch),
  adminResetPassword: (id: string, password: string) => request("POST", `/admin/users/${id}/password`, { password }),
  tree: () => request<Tree>("GET", "/tree"),
  types: () => request<{ types: NoteType[] }>("GET", "/types").then((r) => r.types),
  createType: (t: { id?: string; name: string; icon?: string; properties: PropIn[] }) => request<NoteType>("POST", "/types", t),
  updateType: (id: string, patch: { name?: string; icon?: string; position?: number; properties?: PropIn[] }) =>
    request<NoteType>("PATCH", `/types/${id}`, patch),
  deleteType: (id: string) => request("DELETE", `/types/${id}`),
  starterTypes: () => request<{ types: NoteType[] }>("POST", "/types/starter", {}).then((r) => r.types),
  tasks: () => request<{ tasks: TaskItem[] }>("GET", "/tasks").then((r) => r.tasks),
  /** Adds a task to the end of your Inbox note, made the first time. A time or repeat needs a date. */
  addTask: (text: string, when: When | null) =>
    request<{ note: string }>("POST", "/tasks", { text, due: when?.date ?? null, time: when?.time ?? null, repeat: when?.repeat ?? null }),
  /**
   * Ticks or unticks a task on the note's latest text; 409 when that line changed since the list loaded.
   * Ticking a repeating task moves it to its next date instead, which comes back as `next`.
   */
  toggleTask: (t: Pick<TaskItem, "note" | "line" | "text">, done: boolean) =>
    request<{ ok: true; next?: string }>("POST", "/tasks/toggle", { note: t.note, line: t.line, text: t.text, done, today: today() }),
  /** Sends this task's reminder to you again in 10 minutes. The note doesn't change. */
  snooze: (t: Pick<TaskItem, "note" | "line" | "text">) => request("POST", "/reminders/snooze", { note: t.note, line: t.line, text: t.text }),
  /** Tells the server this device's time zone, which reminder times are in. */
  setTimeZone: (tz: string) => request("PUT", "/me/tz", { tz }),
  pushKey: () => request<{ key: string }>("GET", "/push/key").then((r) => r.key),
  pushSubscribe: (sub: PushSubscriptionJSON) => request("POST", "/push/subscribe", sub),
  pushUnsubscribe: (endpoint: string) => request("POST", "/push/unsubscribe", { endpoint }),
  search: (q: string) => request<{ results: SearchResult[] }>("GET", `/search?q=${encodeURIComponent(q)}`),
  /** Notes about what `q` means, even without its words. Empty when semantic search is off. */
  searchMeaning: (q: string) => request<{ results: SearchResult[] }>("GET", `/search/meaning?q=${encodeURIComponent(q)}`),
  ask,

  createNotebook: (name: string, parent_id: string | null) =>
    request<{ id: string }>("POST", "/notebooks", { name, parent_id }),
  renameNotebook: (id: string, name: string) => request("PATCH", `/notebooks/${id}`, { name }),
  moveNotebook: (id: string, parent_id: string | null) => request("PATCH", `/notebooks/${id}`, { parent_id }),
  moveNote: (id: string, notebook_id: string | null) => request("PATCH", `/notes/${id}`, { notebook_id }),
  /** Keeps a note's checkboxes out of Tasks, or lets them back in. */
  hideTasks: (id: string, hide_tasks: boolean) => request("PATCH", `/notes/${id}`, { hide_tasks }),
  /** Holds a note at the top of every list it appears in, or lets it drop back. */
  pinNote: (id: string, pinned: boolean) => request("PUT", `/notes/${id}/pin`, { pinned }),
  /** The notes that link to this one with [[its title]], newest first; only the ones the caller can see. */
  relations: (id: string) => request<{ groups: RelationGroup[] }>("GET", `/notes/${id}/relations`).then((r) => r.groups),
  setDefaultType: (notebook: string, type_id: string | null) => request("PATCH", `/notebooks/${notebook}`, { default_type_id: type_id }),
  backlinks: (id: string) => request<Backlink[]>("GET", `/notes/${id}/backlinks`),
  /** Every #tag in your notes with its count, sorted by tag; trashed notes don't count. */
  tags: () => request<TagInfo[]>("GET", "/tags"),
  views: () => request<{ views: SavedView[] }>("GET", "/views").then((r) => r.views),
  createView: (v: { name: string; query: ViewQuery; layout: ViewLayout }) => request<SavedView>("POST", "/views", v),
  updateView: (id: string, patch: { name?: string; query?: ViewQuery; layout?: ViewLayout; position?: number }) => request<SavedView>("PATCH", `/views/${id}`, patch),
  /** Sets a note's type and values over REST; a moved board card is one of these. `null` clears a value. */
  patchProps: (id: string, body: { type?: string | null; properties?: Record<string, string | number | null> }) => request("PATCH", `/notes/${id}/props`, body),
  deleteView: (id: string) => request("DELETE", `/views/${id}`),
  /** Runs a query without saving it. */
  runQuery: (query: ViewQuery, limit = 200, offset = 0) => request<ViewRun>("POST", "/query", { query, limit, offset }),
  /** The notes holding `tag`, newest first; only the ones the caller can see. */
  tagNotes: (tag: string) => request<TagNote[]>("GET", `/tags/${tag}/notes`),
  deleteNotebook: (id: string) => request("DELETE", `/notebooks/${id}`),
  /** The notebook as a zip of Markdown, for a plain `<a download>` link; the session cookie rides along. */
  exportNotebookUrl: (id: string) => `/api/notebooks/${id}/export`,

  /** `id` is a client-made UUIDv7, so a note made offline keeps the same id. */
  createNote: (notebook_id: string | null, id?: string) => request<{ id: string }>("POST", "/notes", { id, notebook_id }),
  deleteNote: (id: string) => request("DELETE", `/notes/${id}`),
  adminSettings: () =>
    request<{ whisper: ServiceSettings; vision: ServiceSettings; summary: ServiceSettings; embed: ServiceSettings }>("GET", "/admin/settings"),
  saveWhisper: (body: ServiceInput) => request<{ whisper: ServiceSettings }>("PUT", "/admin/settings/whisper", body),
  testWhisper: (body: ServiceInput) => request<{ ok: boolean; message: string }>("POST", "/admin/settings/whisper/test", body),
  /** The services set by URL, model and key: reading photos, summarizing notes, and embeddings for semantic search. */
  saveChat: <K extends "vision" | "summary" | "embed">(kind: K, body: ServiceInput) =>
    request<Record<K, ServiceSettings>>("PUT", `/admin/settings/${kind}`, body).then((r) => r[kind]),
  testChat: (kind: "vision" | "summary" | "embed", body: ServiceInput) =>
    request<{ ok: boolean; message: string }>("POST", `/admin/settings/${kind}/test`, body),
  /** Embeds every note again, for a model swapped under the same name. */
  reindexEmbed: () => request<{ notes: number }>("POST", "/admin/semantic/reindex"),
  summary: (noteId: string) => request<NoteSummary>("GET", `/notes/${noteId}/summary`),
  /** Whose editing session each Loro peer was, for showing who wrote what. */
  authors: (noteId: string) => request<{ peers: Record<string, { user_id: string | null; name: string | null }> }>("GET", `/notes/${noteId}/authors`),
  /** The note's saved versions, newest first; one entry per editing session. */
  history: (noteId: string) => request<NoteVersion[]>("GET", `/notes/${noteId}/history`),
  /** The note's text as it was at a saved version. */
  historyVersion: (noteId: string, vid: number) => request<{ text: string }>("GET", `/notes/${noteId}/history/${vid}`),
  /** Makes a saved version's text the note's current text, as a new edit credited to you. */
  restoreVersion: (noteId: string, vid: number) => request<{ text: string }>("POST", `/notes/${noteId}/history/${vid}/restore`, {}),
  summarize: (noteId: string) => request<NoteSummary>("POST", `/notes/${noteId}/summary`, {}),
  /** `text` improved by the summary chat model, with nothing of it lost. Nothing is saved. */
  tidy: (noteId: string, text: string) => request<{ original: string; text: string }>("POST", `/notes/${noteId}/tidy`, { text }),
  editWithAI: (noteId: string, instruction: string, text: string) =>
    request<{ original: string; text: string }>("POST", `/notes/${noteId}/edit`, { instruction, text }),
  writeWithAI: (noteId: string, prompt: string, text: string, at: number) =>
    request<{ text: string }>("POST", `/notes/${noteId}/write`, { prompt, text, at }),
  photoText: (id: string) => request<{ text: string }>("POST", `/attachments/${id}/text`, {}),
  features: () => request<Features>("GET", "/features"),
  attachmentMeta: (id: string) => request<AttachmentMeta>("GET", `/attachments/${id}/meta`),
  transcribe: (id: string) => request<{ text: string }>("POST", `/attachments/${id}/transcribe`, {}),
  async upload(noteId: string, file: File): Promise<AttachmentMeta> {
    const form = new FormData();
    form.append("note_id", noteId);
    form.append("file", file, file.name);
    const res = await fetch("/api/attachments", { method: "POST", body: form, credentials: "same-origin" });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new ApiError(res.status, data.error ?? "unknown", messageFor(res.status, data.message));
    return data as AttachmentMeta;
  },
  /** Markdown files, zips of them or Evernote exports; a zip or an export becomes a notebook. `notebookId` null is the top folder. */
  async importNotes(files: File[], notebookId: string | null): Promise<ImportResult> {
    const form = new FormData();
    if (notebookId) form.append("notebook_id", notebookId);
    for (const file of files) form.append("file", file, file.name);
    const res = await fetch("/api/import", { method: "POST", body: form, credentials: "same-origin" });
    const data = await res.json().catch(() => ({}));
    if (res.status === 413) throw new ApiError(413, "too_large", "Imports can be up to 200 MB at a time");
    if (!res.ok) throw new ApiError(res.status, data.error ?? "unknown", messageFor(res.status, data.message));
    return data as ImportResult;
  },
  trash: () => request<TrashItem[]>("GET", "/trash"),
  restore: (kind: "note" | "notebook", id: string) => request("POST", `/trash/${kind}/${id}/restore`, {}),
  /** Deletes a trashed item for good, without waiting out the 30 days. */
  deleteForever: (kind: "note" | "notebook", id: string) => request("DELETE", `/trash/${kind}/${id}`),
  emptyTrash: () => request<{ deleted: number }>("DELETE", "/trash"),
  /** Permanently removes the note only if it's blank; the server refuses otherwise. */
  discardNote: (id: string) => request("DELETE", `/notes/${id}?discard=true`),

  shares: (kind: "note" | "notebook", id: string) => request<ShareInfo[]>("GET", `/${kind}s/${id}/shares`),
  share: (resource_type: "note" | "notebook", resource_id: string, username: string, role: string) =>
    request<{ id: string }>("POST", "/shares", { resource_type, resource_id, username, role }),
  setShareRole: (id: string, role: string) => request("PATCH", `/shares/${id}`, { role }),
  unshare: (id: string) => request("DELETE", `/shares/${id}`),

  invite: (resource?: { kind: "note" | "notebook"; id: string }, role = "editor") =>
    request<CreatedInvite>("POST", "/invites", {
      resource_type: resource?.kind ?? null,
      resource_id: resource?.id ?? null,
      role,
    }),
  invites: () => request<PendingInvite[]>("GET", "/invites"),
  revokeInvite: (id: string) => request("DELETE", `/invites/${id}`),
  previewJoin: (token: string) => request<InvitePreview>("GET", `/join/${token}`),
  join: (token: string, username: string, display_name: string, password: string) =>
    request<User>("POST", `/join/${token}`, { username, display_name, password }),
};

export const inviteUrl = (invite: CreatedInvite) => invite.url ?? `${location.origin}/join/${invite.token}`;
