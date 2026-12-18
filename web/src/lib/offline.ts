// What the app keeps on the device so it opens and edits with no server: each opened note's
// Loro snapshot, the last /tree, notes with edits the server may not have yet, and notes made
// while offline. One IndexedDB database per account, deleted on logout. See "PWA → Offline" in docs/DESIGN.md.
import { LoroDoc, type VersionVector } from "loro-crdt";
import { api, ApiError, type NoteType, type TaskItem, type Tree, type User } from "./api";
import { findWhen, nextDate } from "./dates";
import { sync, type NoteHandler } from "./sync";

const STORES = ["notes", "versions", "dirty", "pending", "kv", "texts"] as const;
type Store = (typeof STORES)[number];

let db: Promise<IDBDatabase | null> = Promise.resolve(null);
let dbName = "";

const USER_KEY = "gnotes.user";

/** Opens this account's cache. Without IndexedDB (some private windows) everything is a no-op. */
export function openCache(user: User) {
  try {
    localStorage.setItem(USER_KEY, JSON.stringify(user));
  } catch {}
  if (dbName === `gnotes-${user.id}`) return;
  dbName = `gnotes-${user.id}`;
  db = new Promise((resolve) => {
    try {
      const req = indexedDB.open(dbName, 1);
      req.onupgradeneeded = () => {
        for (const s of STORES) if (!req.result.objectStoreNames.contains(s)) req.result.createObjectStore(s);
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

/** Keeps the signed-in user as last saved, after a setting changes. */
export function rememberUser(user: User) {
  try {
    localStorage.setItem(USER_KEY, JSON.stringify(user));
  } catch {}
}

/** Who was signed in last, so the app can open with no network. */
export function cachedUser(): User | null {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) ?? "null");
  } catch {
    return null;
  }
}

/** Forgets the signed-in account. `wipe` also deletes its saved notes, for Log Out. */
export async function closeCache(wipe: boolean) {
  try {
    localStorage.removeItem(USER_KEY);
  } catch {}
  const name = dbName;
  const open = await db;
  db = Promise.resolve(null);
  dbName = "";
  open?.close();
  if (wipe) {
    texts.clear();
    if (name) {
      try {
        indexedDB.deleteDatabase(name);
      } catch {}
    }
  }
}

function run<T>(store: Store, mode: IDBTransactionMode, work: (s: IDBObjectStore) => IDBRequest): Promise<T | undefined> {
  return db.then(
    (d) =>
      new Promise<T | undefined>((resolve) => {
        if (!d) return resolve(undefined);
        try {
          const req = work(d.transaction(store, mode).objectStore(store));
          req.onsuccess = () => resolve(req.result as T);
          req.onerror = () => resolve(undefined);
        } catch {
          resolve(undefined);
        }
      }),
  );
}

const get = <T>(store: Store, key: string) => run<T>(store, "readonly", (s) => s.get(key));
const put = (store: Store, key: string, value: unknown) => run(store, "readwrite", (s) => s.put(value, key));
const del = (store: Store, key: string) => run(store, "readwrite", (s) => s.delete(key));
const keys = (store: Store) => run<IDBValidKey[]>(store, "readonly", (s) => s.getAllKeys()).then((k) => (k ?? []) as string[]);

export const cache = {
  /** A note's last saved snapshot; it carries its own version vector. */
  note: (id: string) => get<Uint8Array>("notes", id),
  saveNote: (id: string, doc: LoroDoc) =>
    Promise.all([put("notes", id, doc.export({ mode: "snapshot" })), put("versions", id, doc.oplogVersion().encode())]),
  /** The version vector of the saved copy, for asking the server what's new. */
  noteVersion: (id: string) => get<Uint8Array>("versions", id),
  tree: () => get<Tree>("kv", "tree"),
  saveTree: (tree: Tree) => put("kv", "tree", tree),
  types: () => get<NoteType[]>("kv", "types"),
  saveTypes: (types: NoteType[]) => put("kv", "types", types),
  tasks: () => get<TaskItem[]>("kv", "tasks"),
  saveTasks: (tasks: TaskItem[]) => put("kv", "tasks", tasks),
  /** Marks a note as having edits the server may not have. */
  markDirty: (id: string) => put("dirty", id, true),
  clearDirty: (id: string) => del("dirty", id),
  dirtyIds: () => keys("dirty"),
  /** The notes with a copy on this device. */
  noteIds: () => keys("notes"),
  /** Drops a note's copy: it was thrown away, or isn't yours to see anymore. */
  forget: (id: string) => {
    forgetText(id);
    return Promise.all([del("notes", id), del("versions", id), del("dirty", id), del("texts", id)]);
  },
  /** The saved plain text, so a search with no server still finds it after a reload. */
  saveText: (id: string, text: string) => put("texts", id, text),
  loadTexts: () =>
    db.then(
      (d) =>
        new Promise<void>((resolve) => {
          if (!d) return resolve();
          texts.clear();
          try {
            const req = d.transaction("texts", "readonly").objectStore("texts").openCursor();
            req.onsuccess = () => {
              const cur = req.result;
              if (cur) {
                texts.set(cur.key as string, cur.value as string);
                cur.continue();
              } else resolve();
            };
            req.onerror = () => resolve();
          } catch {
            resolve();
          }
        }),
    ),
};

/** Whether an error means the server couldn't be reached (no network, or a proxy saying it's down). */
export function unreachable(err: unknown): boolean {
  return !(err instanceof ApiError) || err.status >= 500;
}

// The plain text of the notes saved on this device, for search with no server. Kept in memory;
// the pass that saves notes fills it, and a note's copy going away takes its text with it.
const texts = new Map<string, string>();

export function savedText(id: string): string | undefined {
  return texts.get(id);
}

export function rememberText(id: string, text: string) {
  texts.set(id, text);
  void cache.saveText(id, text);
}

export function forgetText(id: string) {
  texts.delete(id);
}

/**
 * The note as search reads it: no block marks, emphasis, code fences or attachment links, the way
 * the server's /search reads it, so the words typed are still the words found.
 */
export function plainText(body: string): string {
  const lines: string[] = [];
  let code = false;
  for (let raw of body.split("\n")) {
    let l = raw.trim();
    if (l.startsWith("```")) {
      code = !code;
      continue;
    }
    if (code) continue;
    l = l.replace(/^#+\s*/, "").replace(/^>\s*/, "");
    for (const marker of ["- [ ] ", "- [x] ", "- [X] ", "* ", "- ", "+ "]) {
      if (l.startsWith(marker)) {
        l = l.slice(marker.length);
        break;
      }
    }
    // ![label](att:…) becomes its label, wherever it sits in the line.
    l = l.replace(/!\[([^]]*)\]\(att:[^)]*\)/g, "$1");
    l = l.replace(/\*\*|~~|`|\[\[|\]\]/g, "");
    if (l.trim()) lines.push(l.trim());
  }
  return lines.join("\n");
}

/** A time-ordered UUIDv7, so a note made offline already has the id the server will keep. */
export function uuidv7(): string {
  const b = crypto.getRandomValues(new Uint8Array(16));
  let ms = Date.now();
  for (let i = 5; i >= 0; i--) {
    b[i] = ms % 256;
    ms = Math.floor(ms / 256);
  }
  b[6] = 0x70 | (b[6] & 0x0f);
  b[8] = 0x80 | (b[8] & 0x3f);
  const hex = Array.from(b, (x) => x.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

// Notes made offline wait here until the server takes them. Their editors wait too: joining a
// note the server doesn't have yet would come back not_found.
const waiting = new Map<string, { promise: Promise<void>; resolve: () => void }>();

function wait(id: string) {
  let resolve = () => {};
  const promise = new Promise<void>((r) => (resolve = r));
  waiting.set(id, { promise, resolve });
}

/** Queues a note made offline. */
export async function queueNote(id: string, notebookId: string | null) {
  wait(id);
  await put("pending", id, { notebook_id: notebookId });
}

/** Resolves once the server has the note (right away for notes it already had). */
export function whenCreated(id: string): Promise<void> {
  return waiting.get(id)?.promise ?? Promise.resolve();
}

export const isQueued = (id: string) => waiting.has(id);

/** A queued note left blank never needs to reach the server. */
export async function dropQueued(id: string) {
  waiting.delete(id);
  await del("pending", id);
  await del("notes", id);
}

/** Picks up notes queued in an earlier visit, so their editors wait for them to be made. */
export async function loadQueue() {
  for (const id of await keys("pending")) if (!waiting.has(id)) wait(id);
}

/** Notes open in an editor, which syncs them itself. */
const open = new Set<string>();
export const editing = {
  add: (id: string) => open.add(id),
  delete: (id: string) => open.delete(id),
  has: (id: string) => open.has(id),
};

/**
 * Ticks or unticks a task with no server, in the note's copy on this device, which is then pushed
 * back like any edit made offline. Finds its line the way the server does: by number and text.
 * False when the note has no copy here, is open in an editor (which owns its copy), or the line changed.
 */
export async function tickOffline(task: TaskItem, done: boolean): Promise<boolean> {
  if (open.has(task.note)) return false;
  const saved = await cache.note(task.note);
  if (!saved) return false;
  const doc = new LoroDoc();
  doc.import(saved);
  const body = doc.getText("body");
  const lines = body.toString().split("\n");
  const line = lines[task.line];
  const box = line === undefined ? null : /^(\s*[-*+]\s+\[)[ xX](\].*)$/.exec(line);
  if (!box || !line.includes(task.text)) return false;
  // A repeat stays open and moves to its next date, as the server does it.
  const when = done && task.repeat ? findWhen(line) : null;
  if (when?.repeat) {
    const at = when.from + 1;
    lines[task.line] = line.slice(0, at) + nextDate(when.date, when.repeat) + line.slice(at + 10);
  } else lines[task.line] = `${box[1]}${done ? "x" : " "}${box[2]}`;
  body.update(lines.join("\n"));
  doc.commit();
  // Mark dirty before the content lands, so a concurrent background pass that re-reads the dirty
  // set sees it and skips the note instead of overwriting the tick with the server's copy.
  await cache.markDirty(task.note);
  await cache.saveNote(task.note, doc);
  return true;
}

let flushing = false;
let again = false;

/**
 * Back online: make the notes queued offline, then push edits made offline to notes that
 * aren't open (an open note's editor rejoins on its own).
 */
export async function flush(): Promise<void> {
  if (flushing) {
    again = true;
    return;
  }
  flushing = true;
  again = false;
  try {
    const pendingIds = await keys("pending");
    for (const id of pendingIds) {
      const queued = await get<{ notebook_id: string | null }>("pending", id);
      if (!(await create(id, queued?.notebook_id ?? null))) return;
      await del("pending", id);
      waiting.get(id)?.resolve();
      waiting.delete(id);
    }
    const dirtyIds = await keys("dirty");
    for (const id of dirtyIds) {
      if (!open.has(id)) await upload(id);
    }
  } finally {
    flushing = false;
  }
  if (again) return flush();
}

/** Makes a queued note. False means the server is out of reach again, so try later. */
async function create(id: string, notebookId: string | null): Promise<boolean> {
  try {
    await api.createNote(notebookId, id);
  } catch (err) {
    if (unreachable(err)) return false;
    // 409: an earlier try got through. Otherwise the notebook went away or became view-only
    // while offline; keep the note at the top level rather than lose it.
    if (!(err instanceof ApiError && err.status === 409)) {
      try {
        await api.createNote(null, id);
      } catch (again) {
        if (unreachable(again)) return false;
      }
    }
  }
  return true;
}

/**
 * Syncs one saved note without an editor: join with its version, send what the server lacks,
 * then join again to check the server has it all before forgetting it's dirty.
 */
function upload(id: string): Promise<void> {
  return new Promise((done) => {
    void cache.note(id).then((saved) => {
      if (!saved || open.has(id)) {
        if (!saved) void cache.clearDirty(id);
        return done();
      }
      const doc = new LoroDoc();
      doc.import(saved);
      let pushed = false;
      let lost = false;
      const finish = () => {
        clearTimeout(timer);
        sync.close(id, handler);
        if (open.has(id) || lost) return done();
        void cache.saveNote(id, doc).then(() => done());
      };
      // Gives up quietly if the connection drops; the next reconnect tries again.
      const timer = setTimeout(finish, 10_000);
      const handler: NoteHandler = {
        version: () => doc.oplogVersion(),
        joined(role, server: VersionVector) {
          const cmp = doc.oplogVersion().compare(server);
          if (cmp === 0 || cmp === -1 || role === "viewer" || pushed) {
            if (cmp === 0 || cmp === -1 || role === "viewer") void cache.clearDirty(id);
            return finish();
          }
          pushed = true;
          sync.sendUpdate(id, doc.export({ mode: "update", from: server }));
          sync.rejoin(id);
        },
        update: (data) => void doc.import(data),
        presence() {},
        role() {},
        saved() {},
        lost() {
          // The note is gone or no longer shared here: the edits can't go up, so the copy goes too.
          lost = true;
          void cache.forget(id);
          finish();
        },
        outOfSync: () => sync.rejoin(id),
      };
      sync.open(id, handler);
    });
  });
}
