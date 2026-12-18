//! The signed-in app's state, like `web/src/lib/store.svelte.ts`: the tree, the connection, and the
//! notes open over the websocket. Lives on the GTK thread.

use std::{
    cell::{Cell, RefCell},
    collections::HashMap,
    rc::Rc,
};

use gtk::glib;
use loro::VersionVector;

use base64::Engine as _;

/// Base64 of the version vector bytes, as `POST /notes/snapshots` wants.
fn encode64(b: &[u8]) -> String {
    base64::engine::general_purpose::STANDARD.encode(b)
}

fn decode64(s: &str) -> Option<Vec<u8>> {
    base64::engine::general_purpose::STANDARD.decode(s).ok()
}

use crate::{
    api::{Api, Features, NoteType, Role, Tree, TreeNotebook, TreeNote, User},
    bg,
    cache::{Cache, Queued, Session},
    note::NoteDoc,
    sync::{Event, Status, SyncClient},
};

/// An open note, as the websocket sees it. See `NoteHandler` in web/src/lib/sync.ts.
pub trait NoteHandler {
    /// The local version to join with, or None to get a full snapshot.
    fn version(&self) -> Option<VersionVector>;
    fn joined(&self, role: Role, server: VersionVector);
    fn update(&self, data: &[u8]);
    fn presence(&self, data: &[u8]);
    fn role(&self, role: Role);
    /// Access was removed (`revoked`), or the note is gone (`not_found`).
    fn lost(&self, reason: &str);
    fn out_of_sync(&self);
}

type Listener = Box<dyn Fn()>;
/// Called on a change; returns false once it's no longer needed (its page or editor is gone).
type Watcher = Rc<dyn Fn() -> bool>;

/// Calls each watcher, dropping those that are done. Watchers may add others while this runs.
fn notify(watchers: &RefCell<Vec<Watcher>>) {
    let now: Vec<Watcher> = watchers.borrow().clone();
    let done: Vec<*const ()> = now.iter().filter(|f| !f()).map(|f| Rc::as_ptr(f) as *const ()).collect();
    if !done.is_empty() {
        watchers.borrow_mut().retain(|f| !done.contains(&(Rc::as_ptr(f) as *const ())));
    }
}

pub struct Store {
    pub api: Api,
    /// Notes on this computer, through the built-in server.
    pub local: bool,
    user: RefCell<User>,
    /// Which optional services the server has on; refreshed when they may have changed.
    pub features: RefCell<Features>,
    features_watchers: RefCell<Vec<Watcher>>,
    pub cache: Cache,
    pub sync: SyncClient,
    pub tree: RefCell<Tree>,
    /// Note types, kept beside the tree and on this computer.
    pub types: RefCell<Vec<NoteType>>,
    types_watchers: RefCell<Vec<Watcher>>,
    /// Saved views (online only).
    pub views: RefCell<Vec<crate::api::SavedView>>,
    views_watchers: RefCell<Vec<Watcher>>,
    props_watchers: RefCell<Vec<Watcher>>,
    pub status: Cell<Status>,
    notes: RefCell<HashMap<String, Rc<dyn NoteHandler>>>,
    tree_watchers: RefCell<Vec<Watcher>>,
    /// Pages showing tasks, told when some note's tasks change.
    tasks_watchers: RefCell<Vec<Watcher>>,
    status_watchers: RefCell<Vec<Watcher>>,
    /// Shows a short message at the bottom of the window.
    pub toast: RefCell<Option<Box<dyn Fn(&str)>>>,
    /// The server no longer knows this session.
    pub on_signed_out: RefCell<Option<Listener>>,
    /// Shows a reminder that came in (window.rs: a desktop notification).
    pub on_reminder: RefCell<Option<Box<dyn Fn(crate::api::Reminder)>>>,
    /// A note made here that the server refused (window.rs: closes its editor if it's open).
    pub on_note_failed: RefCell<Option<Box<dyn Fn(&str)>>>,
    /// Notes closed blank while their create was still in flight, discarded once it lands.
    discards: RefCell<std::collections::HashSet<String>>,
    refreshing: Cell<bool>,
    refresh_again: Cell<bool>,
    /// The background pass that keeps the notes on this computer up to date, one at a time.
    saving_all: Cell<bool>,
    save_again: Cell<bool>,
    /// What was read out of each saved copy (its version and text) as of the file's last change,
    /// so the pass and offline search don't decode every note each time.
    saved: RefCell<HashMap<String, Saved>>,
    /// Notes this client just made, known to be empty, so they can be typed in before the server answers.
    fresh: RefCell<std::collections::HashSet<String>>,
    /// The type a note made here starts with (its notebook's default), until its editor writes it into the doc.
    fresh_type: RefCell<std::collections::HashMap<String, String>>,
}

impl Store {
    pub fn start(session: &Session) -> Rc<Store> {
        let api = Api::resume(session.server.clone(), session.token.clone());
        // The built-in server's address changes each start; its copies stay in one place.
        let cache = Cache::for_account(if session.local { "local" } else { &session.server }, &session.user.id);
        let (sync, events) = {
            let _rt = crate::runtime().enter();
            SyncClient::start(api.clone())
        };
        let types = cache.types();
        let mut tree = cache.tree().unwrap_or_default();
        add_queued(&mut tree, &cache.queued());
        let store = Rc::new(Store {
            api,
            local: session.local,
            user: RefCell::new(session.user.clone()),
            features: Default::default(),
            features_watchers: Default::default(),
            cache,
            sync,
            tree: RefCell::new(tree),
            types: RefCell::new(types),
            types_watchers: Default::default(),
            views: Default::default(),
            views_watchers: Default::default(),
            props_watchers: Default::default(),
            status: Cell::new(Status::Connecting),
            notes: Default::default(),
            tree_watchers: Default::default(),
            tasks_watchers: Default::default(),
            status_watchers: Default::default(),
            toast: Default::default(),
            on_signed_out: Default::default(),
            on_reminder: Default::default(),
            on_note_failed: Default::default(),
            discards: Default::default(),
            refreshing: Cell::new(false),
            refresh_again: Cell::new(false),
            saving_all: Cell::new(false),
            save_again: Cell::new(false),
            saved: Default::default(),
            fresh: Default::default(),
            fresh_type: Default::default(),
        });
        store.refresh_features();
        store.refresh_types();
        store.refresh_views();
        // Reminder times are wall-clock times here, so the server learns where here is.
        if let Some(tz) = time_zone() {
            let api = store.api.clone();
            glib::spawn_future_local(async move {
                let _ = bg(async move { api.set_time_zone(&tz).await }).await;
            });
        }
        let weak = Rc::downgrade(&store);
        glib::spawn_future_local(async move {
            while let Ok(ev) = events.recv().await {
                let Some(store) = weak.upgrade() else { break };
                store.handle(ev);
            }
        });
        store
    }

    pub fn user(&self) -> User {
        self.user.borrow().clone()
    }

    /// After a name change: kept for next time too.
    pub fn set_user(&self, user: User) {
        let session = Session { server: self.api.base.clone(), token: self.api.token.clone(), user: user.clone(), local: self.local };
        let _ = session.save();
        *self.user.borrow_mut() = user;
        self.tree_changed();
    }

    /// Calls `f` when the server's optional services change, until it returns false.
    pub fn on_features(&self, f: impl Fn() -> bool + 'static) {
        self.features_watchers.borrow_mut().push(Rc::new(f));
    }

    pub fn refresh_features(self: &Rc<Self>) {
        let store = self.clone();
        glib::spawn_future_local(async move {
            let api = store.api.clone();
            if let Ok(f) = bg(async move { api.features().await }).await {
                *store.features.borrow_mut() = f;
                notify(&store.features_watchers);
            }
        });
    }

    /// Calls `f` when some note's type or values change, until it returns false.
    pub fn on_props(&self, f: impl Fn() -> bool + 'static) {
        self.props_watchers.borrow_mut().push(Rc::new(f));
    }

    /// Calls `f` when the note types change, until it returns false.
    pub fn on_types(&self, f: impl Fn() -> bool + 'static) {
        self.types_watchers.borrow_mut().push(Rc::new(f));
    }

    /// Calls `f` when the saved views change, until it returns false.
    pub fn on_views(&self, f: impl Fn() -> bool + 'static) {
        self.views_watchers.borrow_mut().push(Rc::new(f));
    }

    pub fn refresh_views(self: &Rc<Self>) {
        if self.local {
            return;
        }
        let store = self.clone();
        glib::spawn_future_local(async move {
            let api = store.api.clone();
            if let Ok(list) = bg(async move { api.views().await }).await {
                *store.views.borrow_mut() = list;
                notify(&store.views_watchers);
            }
        });
    }

    pub fn refresh_types(self: &Rc<Self>) {
        let store = self.clone();
        glib::spawn_future_local(async move {
            let api = store.api.clone();
            if let Ok(list) = bg(async move { api.types().await }).await {
                store.cache.save_types(&list);
                *store.types.borrow_mut() = list;
                notify(&store.types_watchers);
            }
        });
    }

    /// A note just made from a view starts with this type.
    pub fn start_typed(&self, note: &str, type_id: &str) {
        self.fresh_type.borrow_mut().insert(note.to_owned(), type_id.to_owned());
    }

    /// The type with this id, if you can see it.
    pub fn type_by_id(&self, id: &str) -> Option<NoteType> {
        self.types.borrow().iter().find(|t| t.id == id).cloned()
    }

    /// Your own live types, in the order you set.
    pub fn my_types(&self) -> Vec<NoteType> {
        let mut v: Vec<NoteType> = self.types.borrow().iter().filter(|t| t.mine && !t.deleted).cloned().collect();
        v.sort_by(|a, b| a.position.cmp(&b.position).then_with(|| a.name.cmp(&b.name)));
        v
    }

    pub fn toast(&self, msg: &str) {
        if let Some(t) = &*self.toast.borrow() {
            t(msg);
        }
    }

    /// Calls `f` after each change to the tree, until it returns false.
    pub fn on_tree(&self, f: impl Fn() -> bool + 'static) {
        self.tree_watchers.borrow_mut().push(Rc::new(f));
    }

    /// Calls `f` when some note's tasks change, until it returns false.
    pub fn on_tasks(&self, f: impl Fn() -> bool + 'static) {
        self.tasks_watchers.borrow_mut().push(Rc::new(f));
    }

    /// Calls `f` when the connection changes, until it returns false.
    pub fn on_status(&self, f: impl Fn() -> bool + 'static) {
        self.status_watchers.borrow_mut().push(Rc::new(f));
    }

    pub(crate) fn tree_changed(&self) {
        notify(&self.tree_watchers);
    }

    fn handler(&self, note: &str) -> Option<Rc<dyn NoteHandler>> {
        self.notes.borrow().get(note).cloned()
    }

    fn handle(self: &Rc<Self>, ev: Event) {
        match ev {
            Event::Status(s) => {
                self.status.set(s);
                notify(&self.status_watchers);
                if s == Status::Online {
                    self.refresh_features();
                    self.refresh_types();
                    self.refresh_views();
                    let store = self.clone();
                    glib::spawn_future_local(async move { store.back_online().await });
                }
            }
            Event::TreeChanged => self.refresh_tree(),
            Event::TasksChanged => notify(&self.tasks_watchers),
            Event::TypesChanged => self.refresh_types(),
            Event::ViewsChanged => self.refresh_views(),
            Event::PropsChanged => notify(&self.props_watchers),
            Event::MeChanged => {
                let (store, api) = (self.clone(), self.api.clone());
                glib::spawn_future_local(async move {
                    if let Ok(user) = bg(async move { api.me().await }).await
                        && user.id == store.user().id
                    {
                        store.set_user(user);
                    }
                });
            }
            Event::Reminder(r) => {
                if let Some(f) = &*self.on_reminder.borrow() {
                    f(r);
                }
            }
            Event::Joined { note, role, version } => {
                if let Some(h) = self.handler(&note) {
                    h.joined(role, version);
                }
            }
            Event::Update { note, data } => {
                if let Some(h) = self.handler(&note) {
                    h.update(&data);
                }
            }
            Event::Presence { note, data } => {
                if let Some(h) = self.handler(&note) {
                    h.presence(&data);
                }
            }
            Event::Role { note, role } => {
                if let Some(h) = self.handler(&note) {
                    h.role(role);
                }
            }
            Event::Revoked { note } => {
                if let Some(h) = self.notes.borrow_mut().remove(&note) {
                    h.lost("revoked");
                }
            }
            Event::Error { note: Some(note), code } => match code.as_str() {
                "not_found" => {
                    if let Some(h) = self.notes.borrow_mut().remove(&note) {
                        h.lost("not_found");
                    }
                }
                "out_of_sync" => {
                    if let Some(h) = self.handler(&note) {
                        h.out_of_sync();
                    }
                }
                _ => eprintln!("sync error on {note}: {code}"),
            },
            Event::Error { note: None, code } => eprintln!("sync error: {code}"),
            Event::SignedOut => {
                if let Some(f) = &*self.on_signed_out.borrow() {
                    f();
                }
            }
        }
    }

    /// Creates notes made offline, then rejoins open notes and pushes edits made to closed ones.
    async fn back_online(self: &Rc<Self>) {
        for q in self.cache.queued() {
            let api = self.api.clone();
            let (id, nb) = (q.id.clone(), q.notebook_id.clone());
            let mut made = bg(async move { api.create_note(nb.as_deref(), Some(&id)).await }).await;
            if made.as_ref().is_err_and(|e| e.status() == Some(404)) {
                // Its notebook is gone: make it at the top level instead.
                let api = self.api.clone();
                let id = q.id.clone();
                made = bg(async move { api.create_note(None, Some(&id)).await }).await;
            }
            match made {
                Ok(_) => self.cache.unqueue(&q.id),
                Err(e) if e.is_offline() => return,
                Err(e) => eprintln!("creating offline note {}: {e}", q.id),
            }
        }
        let open: Vec<(String, Rc<dyn NoteHandler>)> =
            self.notes.borrow().iter().map(|(k, v)| (k.clone(), v.clone())).collect();
        for (id, h) in open {
            self.sync.join(&id, h.version().as_ref());
        }
        let dirty: Vec<String> =
            self.cache.dirty().into_iter().filter(|id| !self.notes.borrow().contains_key(id)).collect();
        for id in dirty {
            self.flush_note(&id);
        }
    }

    /// Whether this client just made the note (once: the answer is used up).
    pub fn take_fresh(&self, id: &str) -> bool {
        self.fresh.borrow_mut().remove(id)
    }

    /// A note closed blank while its create was in flight: discard it once the server has it.
    /// Discarding straight away could land before the create, on another connection.
    pub fn mark_discard(&self, id: &str) {
        self.discards.borrow_mut().insert(id.to_owned());
    }

    /// The type a note this client just made should start with, once.
    pub fn take_fresh_type(&self, id: &str) -> Option<String> {
        self.fresh_type.borrow_mut().remove(id)
    }

    /// The type new notes in a notebook start with, when it has one that still exists.
    pub fn default_type_of(&self, notebook: &str) -> Option<String> {
        let id = self.tree.borrow().notebooks.iter().find(|n| n.id == notebook)?.default_type_id.clone()?;
        self.type_by_id(&id).filter(|t| !t.deleted).map(|t| t.id)
    }

    pub fn is_queued(&self, id: &str) -> bool {
        self.cache.queued().iter().any(|q| q.id == id)
    }

    /// Starts listening to a note, joining it now if online.
    pub fn open(&self, id: &str, handler: Rc<dyn NoteHandler>) {
        let version = handler.version();
        self.notes.borrow_mut().insert(id.to_owned(), handler);
        if !self.is_queued(id) {
            self.sync.join(id, version.as_ref());
        }
    }

    /// With `handler`, only if it's still the one listening.
    pub fn close(&self, id: &str, handler: &Rc<dyn NoteHandler>) {
        let mut notes = self.notes.borrow_mut();
        if notes.get(id).is_some_and(|h| Rc::ptr_eq(h, handler)) {
            notes.remove(id);
            self.sync.leave(id);
        }
    }

    pub fn rejoin(&self, id: &str) {
        if let Some(h) = self.handler(id) {
            self.sync.join(id, h.version().as_ref());
        }
    }

    /// Pushes a closed note's offline edits: join with its saved version and send what the server lacks.
    pub fn flush_note(self: &Rc<Self>, id: &str) {
        let Some(saved) = self.cache.note(id) else {
            self.cache.clear_dirty(id);
            return;
        };
        let mut doc = NoteDoc::new();
        if doc.import(&saved).is_err() {
            return;
        }
        let h: Rc<dyn NoteHandler> =
            Rc::new(Flush { store: Rc::downgrade(self), id: id.to_owned(), doc: RefCell::new(doc), done: Cell::new(false) });
        self.open(id, h);
    }

    pub fn refresh_tree(self: &Rc<Self>) {
        if self.refreshing.replace(true) {
            self.refresh_again.set(true);
            return;
        }
        let store = self.clone();
        glib::spawn_future_local(async move {
            loop {
                store.refresh_again.set(false);
                let api = store.api.clone();
                match bg(async move { api.tree().await }).await {
                    Ok(mut tree) => {
                        store.cache.save_tree(&tree);
                        add_queued(&mut tree, &store.cache.queued());
                        *store.tree.borrow_mut() = tree;
                        store.tree_changed();
                        // A fresh tree (and every reconnect brings one): bring the copies up to date.
                        store.save_all();
                    }
                    Err(crate::api::Error::Unauthorized) => {
                        if let Some(f) = &*store.on_signed_out.borrow() {
                            f();
                        }
                    }
                    Err(_) => {}
                }
                if !store.refresh_again.get() {
                    break;
                }
            }
            store.refreshing.set(false);
        });
    }

    /// Keeps the notes on this computer up to date, a few at a time: the background pass behind
    /// "every note available offline". A note being edited, owed to the server, or open is left
    /// alone; a copy of a note gone from the tree is dropped.
    pub fn save_all(self: &Rc<Self>) {
        if self.saving_all.get() {
            self.save_again.set(true);
            return;
        }
        self.saving_all.set(true);
        let store = self.clone();
        glib::spawn_future_local(async move {
            loop {
                store.save_again.set(false);
                store.save_pass().await;
                if !store.save_again.get() {
                    break;
                }
            }
            store.saving_all.set(false);
        });
    }

    async fn save_pass(self: &Rc<Self>) {
        let tree = self.tree.borrow().clone();
        let ids: std::collections::BTreeSet<String> = tree.notes.iter().map(|n| n.id.clone()).collect();
        // Notes owed to the server or open (in an editor, or being pushed) keep their own copy.
        let busy = |store: &Store| -> std::collections::BTreeSet<String> {
            let mut out: std::collections::BTreeSet<String> = store.cache.dirty().into_iter().collect();
            out.extend(store.cache.queued().into_iter().map(|q| q.id));
            out.extend(store.notes.borrow().keys().cloned());
            out
        };

        // Drop copies of notes gone from the tree, unless we still owe them something.
        let held = busy(self);
        for id in self.cache.note_ids() {
            if !ids.contains(&id) && !held.contains(&id) {
                self.cache.forget(&id);
                self.saved.borrow_mut().remove(&id);
            }
        }

        let mut todo: Vec<String> = ids.into_iter().filter(|id| !held.contains(id)).collect();
        while !todo.is_empty() {
            let chunk: Vec<String> = todo.drain(..todo.len().min(20)).collect();
            let held = busy(self);
            let have: std::collections::BTreeMap<String, String> = chunk
                .into_iter()
                .filter(|id| !held.contains(id))
                .map(|id| {
                    let v = self.read_saved(&id).map(|s| s.version).unwrap_or_default();
                    (id, v)
                })
                .collect();
            if have.is_empty() {
                continue;
            }
            let api = self.api.clone();
            let (got, rest) = match bg(async move { api.note_snapshots(&have).await }).await {
                Ok(r) => r,
                Err(_) => return, // offline or failing: the next fresh tree tries again
            };
            // Read again now the reply is in: a note opened or edited meanwhile keeps its copy.
            let held = busy(self);
            for (id, data) in got {
                if held.contains(&id) {
                    continue;
                }
                if let Some(bytes) = decode64(&data) {
                    self.cache.save_note(&id, &bytes);
                }
            }
            // What didn't fit in the reply is asked for again.
            todo.splice(0..0, rest);
        }
    }

    /// The version and text of a note's saved copy, read once per change to the file.
    fn read_saved(&self, id: &str) -> Option<Saved> {
        let modified = self.cache.note_modified(id)?;
        if let Some(s) = self.saved.borrow().get(id).filter(|s| s.modified == modified) {
            return Some(s.clone());
        }
        let bytes = self.cache.note(id)?;
        let mut doc = NoteDoc::new();
        doc.import(&bytes).ok()?;
        let s = Saved { modified, version: encode64(&doc.version().encode()), text: doc.text() };
        self.saved.borrow_mut().insert(id.to_owned(), s.clone());
        Some(s)
    }

    /// A saved copy's full text, for offline search.
    pub fn cached_text(&self, id: &str) -> Option<String> {
        self.read_saved(id).map(|s| s.text)
    }

    /// Makes a note in `notebook_id` (None: the top level). The row shows at once; the server call
    /// happens in the background, and the row goes away again if it fails. Until the server has the
    /// note it stays queued, so an editor opened now doesn't join a note that isn't there.
    pub fn create_note(self: &Rc<Self>, notebook_id: Option<String>) -> Option<String> {
        self.create_note_after(notebook_id, |_, _| {})
    }

    /// Like `create_note`, and `after` runs once the server has the note (`Ok`) or refused it
    /// (`Err`), so a caller can chain a follow-up call without racing the background create —
    /// a request sent straight away can beat the create and come back 404. A note left queued
    /// offline never reaches `after`; it is made on reconnect instead.
    pub fn create_note_after(
        self: &Rc<Self>,
        notebook_id: Option<String>,
        after: impl FnOnce(&str, crate::api::Result<()>) + 'static,
    ) -> Option<String> {
        let id = uuid::Uuid::now_v7().to_string();
        self.fresh.borrow_mut().insert(id.clone());
        let default = notebook_id.as_deref().and_then(|nb| self.default_type_of(nb));
        if let Some(t) = default {
            self.fresh_type.borrow_mut().insert(id.clone(), t);
        }
        let note = placeholder(&id, notebook_id.clone(), &self.user());
        self.tree.borrow_mut().notes.push(note);
        self.cache.queue(Queued { id: id.clone(), notebook_id: notebook_id.clone() });
        self.tree_changed();
        let (store, nid) = (self.clone(), id.clone());
        glib::spawn_future_local(async move {
            let api = store.api.clone();
            let (nid2, nb) = (nid.clone(), notebook_id);
            match bg(async move { api.create_note(nb.as_deref(), Some(&nid2)).await }).await {
                Ok(_) => {
                    // The server has it: the queue no longer holds it, and an open editor joins.
                    store.cache.unqueue(&nid);
                    if store.discards.borrow_mut().remove(&nid) {
                        // Closed blank while the create was in flight: the note goes away again.
                        let api = store.api.clone();
                        let id = nid.clone();
                        glib::spawn_future_local(async move {
                            let _ = bg(async move { api.discard_note(&id).await }).await;
                        });
                    } else {
                        store.rejoin(&nid);
                    }
                    after(&nid, Ok(()));
                }
                // Offline it stays queued and is made on reconnect, as back_online does.
                Err(e) if e.is_offline() => {
                    store.discards.borrow_mut().remove(&nid);
                }
                Err(e) => {
                    store.cache.unqueue(&nid);
                    store.forget_note(&nid);
                    store.discards.borrow_mut().remove(&nid);
                    if let Some(f) = &*store.on_note_failed.borrow() {
                        f(&nid);
                    }
                    store.toast(&e.to_string());
                    after(&nid, Err(e));
                }
            }
        });
        Some(id)
    }

    /// Drops a note from the local tree right away (trash, discard), before the server's refresh.
    pub fn forget_note(&self, id: &str) {
        self.tree.borrow_mut().notes.retain(|n| n.id != id);
        self.tree_changed();
    }

    /// Changes a note's title and preview in the local tree as it's typed.
    pub fn retitle(&self, id: &str, text: &str) {
        let (title, preview) = title_and_preview(text);
        let mut tree = self.tree.borrow_mut();
        let Some(n) = tree.notes.iter_mut().find(|n| n.id == id) else { return };
        n.preview = preview;
        n.updated_at = now_ms();
        // Only titles show while a note is open; the rest catches up on the next change.
        if n.title == title {
            return;
        }
        n.title = title;
        drop(tree);
        self.tree_changed();
    }

    pub fn note(&self, id: &str) -> Option<TreeNote> {
        self.tree.borrow().notes.iter().find(|n| n.id == id).cloned()
    }
}

/// The notebook Today uses: the one picked in Preferences if you own it, else a top-level "Daily".
pub fn daily_notebook<'a>(picked: Option<&str>, notebooks: &'a [TreeNotebook]) -> Option<&'a TreeNotebook> {
    let owner = |n: &&TreeNotebook| n.role == Role::Owner;
    picked
        .and_then(|id| notebooks.iter().filter(owner).find(|n| n.id == id))
        .or_else(|| notebooks.iter().filter(owner).find(|n| n.name == "Daily" && n.parent_id.is_none()))
}

/// Today's date as the web writes it: "Friday, December 4, 2026".
pub fn today_title() -> String {
    const DAYS: [&str; 7] = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"];
    const MONTHS: [&str; 12] =
        ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
    let now = glib::DateTime::now_local().expect("a local time");
    format!(
        "{}, {} {}, {}",
        DAYS[(now.day_of_week() - 1) as usize],
        MONTHS[(now.month() - 1) as usize],
        now.day_of_month(),
        now.year()
    )
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or_default()
}

/// The first line without its heading marks, and some of the text after it, as the server makes them.
pub fn title_and_preview(text: &str) -> (String, String) {
    let mut lines = text.lines().map(str::trim).filter(|l| !l.is_empty());
    let title = lines.next().unwrap_or_default().trim_start_matches('#').trim().chars().take(200).collect();
    let preview = lines.collect::<Vec<_>>().join(" ").chars().take(200).collect();
    (title, preview)
}

fn placeholder(id: &str, notebook_id: Option<String>, user: &User) -> TreeNote {
    TreeNote {
        type_id: None,
        id: id.to_owned(),
        notebook_id,
        title: String::new(),
        preview: String::new(),
        owner: user.display_name.clone(),
        role: Role::Owner,
        updated_at: now_ms(),
        shared: false,
        shared_with: Vec::new(),
        hide_tasks: false,
        pinned: false,
    }
}

/// What a note's saved copy holds, as of the file's last change.
#[derive(Clone)]
struct Saved {
    modified: std::time::SystemTime,
    /// Base64 of its version vector, as `POST /notes/snapshots` wants.
    version: String,
    text: String,
}

/// Notes made offline aren't on the server yet; the tree shows them anyway.
fn add_queued(tree: &mut Tree, queued: &[Queued]) {
    for q in queued {
        if !tree.notes.iter().any(|n| n.id == q.id) {
            let mut n = placeholder(&q.id, q.notebook_id.clone(), &User {
                id: String::new(),
                username: String::new(),
                display_name: String::new(),
                is_admin: false,
                scribe_access: None,
                daily_notebook_id: None,
            });
            n.owner.clear();
            tree.notes.push(n);
        }
    }
}

/// A closed note being pushed after a reconnect.
struct Flush {
    store: std::rc::Weak<Store>,
    id: String,
    doc: RefCell<NoteDoc>,
    done: Cell<bool>,
}

impl Flush {
    fn finish(&self) {
        if self.done.replace(true) {
            return;
        }
        if let Some(store) = self.store.upgrade() {
            let me = store.notes.borrow().get(&self.id).cloned();
            if let Some(me) = me {
                store.close(&self.id, &me);
            }
        }
    }
}

impl NoteHandler for Flush {
    fn version(&self) -> Option<VersionVector> {
        Some(self.doc.borrow().version())
    }

    fn joined(&self, role: Role, server: VersionVector) {
        let Some(store) = self.store.upgrade() else { return };
        let doc = self.doc.borrow();
        let ahead = doc.version().partial_cmp(&server).is_none_or(|o| o == std::cmp::Ordering::Greater);
        if ahead && role.can_edit() {
            store.sync.send_update(&self.id, &doc.export_from(&server));
        } else {
            store.cache.clear_dirty(&self.id);
        }
        drop(doc);
        // The server answers a join with its catch-up; once that's in, the next join sees it all.
        self.finish();
    }

    fn update(&self, _: &[u8]) {}
    fn presence(&self, _: &[u8]) {}
    fn role(&self, _: Role) {}

    fn lost(&self, _: &str) {
        if let Some(store) = self.store.upgrade() {
            store.cache.forget(&self.id);
        }
        self.done.set(true);
    }

    fn out_of_sync(&self) {
        self.finish();
    }
}

/// This computer's time zone as an IANA name, like `Europe/Berlin`: `TZ` if it names one, else
/// where `/etc/localtime` points, else GLib's idea of it.
pub fn time_zone() -> Option<String> {
    let named = |s: &str| {
        let s = s.trim_start_matches(':');
        (s.contains('/') || s == "UTC").then(|| s.to_owned())
    };
    if let Some(tz) = std::env::var("TZ").ok().and_then(|t| named(&t)) {
        return Some(tz);
    }
    if let Ok(link) = std::fs::read_link("/etc/localtime")
        && let Some((_, name)) = link.to_string_lossy().split_once("zoneinfo/")
    {
        return Some(name.to_owned());
    }
    named(glib::TimeZone::local().identifier().as_str())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    fn nb(id: &str, name: &str, parent: Option<&str>, role: Role) -> TreeNotebook {
        TreeNotebook {
            id: id.into(),
            parent_id: parent.map(Into::into),
            name: name.into(),
            owner: String::new(),
            role,
            updated_at: 0,
            shared: false,
            shared_with: Vec::new(),
            default_type_id: None,
            owner_id: String::new(),
        }
    }

    #[test]
    fn today_finds_the_picked_notebook_then_daily() {
        let tree = [
            nb("a", "Daily", None, Role::Owner),
            nb("b", "Journal", None, Role::Owner),
            nb("c", "Theirs", None, Role::Editor),
            nb("d", "Daily", Some("b"), Role::Owner),
        ];
        let id = |p: Option<&str>| daily_notebook(p, &tree).map(|n| n.id.as_str());
        assert_eq!(id(None), Some("a"));
        assert_eq!(id(Some("b")), Some("b"));
        assert_eq!(id(Some("c")), Some("a"), "one you can only edit doesn't count");
        assert_eq!(id(Some("gone")), Some("a"));
        assert_eq!(daily_notebook(None, &tree[1..]).map(|n| n.id.as_str()), None, "a nested Daily isn't the default");
    }

    #[test]
    fn titles_skip_heading_marks() {
        assert_eq!(title_and_preview("# Groceries\n\n- milk\n- eggs"), ("Groceries".into(), "- milk - eggs".into()));
        assert_eq!(title_and_preview(""), (String::new(), String::new()));
    }

    /// The background pass behind "every note available offline": a note whose editor never opened
    /// still gets its snapshot on this computer. Against a real server, like tests/client.rs.
    #[tokio::test]
    async fn the_background_fetch_fills_the_cache_for_notes_never_opened() {
        // A server with one note holding text, typed in over a sync client as the app would.
        let dir = tempfile::tempdir().unwrap();
        let config = gnotes_server::Config {
            vision: None,
            summary: None,
            embed: None,
            whisper: None,
            data_dir: dir.path().to_path_buf(),
            bind: "127.0.0.1:0".parse().unwrap(),
            web_dir: dir.path().join("web"),
            public_url: None,
            extra_origins: vec![],
            invite_url: None,
        };
        let state = gnotes_server::build(config).await.unwrap();
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://127.0.0.1:{}", listener.local_addr().unwrap().port());
        tokio::spawn(gnotes_server::serve(state.clone(), listener));
        gnotes_server::auth::create_user(&state.db, "ann", "Ann", "password123", false).await.unwrap();
        let (api, me) = Api::login(&base, "ann", "password123").await.unwrap();
        let note = api.create_note(None, None).await.unwrap();

        let (sync, events) = SyncClient::start(api.clone());
        tokio::time::timeout(Duration::from_secs(5), async {
            loop {
                if let Event::Status(Status::Online) = events.recv().await.unwrap() {
                    break;
                }
            }
        })
        .await
        .unwrap();
        sync.join(&note, None);
        let mut doc = NoteDoc::new();
        let data = tokio::time::timeout(Duration::from_secs(5), async {
            loop {
                match events.recv().await.unwrap() {
                    Event::Update { data, .. } => break data,
                    _ => {}
                }
            }
        })
        .await
        .unwrap();
        doc.import(&data).unwrap();
        doc.insert(0, "bought milk");
        for u in doc.take_outbox() {
            assert!(sync.send_update(&note, &u));
        }
        drop(sync);
        // Wait until the server's tree shows the text, or the fetch could race it.
        loop {
            if api.tree().await.unwrap().notes[0].title == "bought milk" {
                break;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }

        // The client's own cache goes to a temp folder for this test only.
        let gdir = tempfile::tempdir().unwrap();
        unsafe { std::env::set_var("GNOTES_GTK_DIR", gdir.path()) };
        let session = Session { server: base, token: api.token, user: me, local: false };

        // The Store lives on its own thread with a main context, like the app's. The result comes
        // back over a oneshot, so this test's runtime keeps serving while the other thread runs.
        let (tx, rx) = tokio::sync::oneshot::channel();
        std::thread::spawn(move || {
            let context = glib::MainContext::default();
            let _guard = context.acquire();
            let store = Store::start(&session);
            store.refresh_tree();
            let deadline = std::time::Instant::now() + Duration::from_secs(10);
            while std::time::Instant::now() < deadline && store.cached_text(&note).is_none() {
                context.iteration(false);
                std::thread::sleep(Duration::from_millis(10));
            }
            let out = match (store.cached_text(&note), store.cache.note(&note)) {
                (Some(text), Some(file)) => format!("text={text};file={}", file.len() > 0),
                (Some(text), None) => format!("text={text};file=false"),
                (None, _) => "missing".to_owned(),
            };
            let _ = tx.send(out);
        });
        let out = rx.await.unwrap();
        assert!(out != "missing", "the background fetch never filled the cache for a note never opened");
        assert!(out.contains("text=bought milk"), "the cached copy must hold the server's text: {out}");
        assert!(out.ends_with("file=true"), "the copy must be on disk: {out}");
    }
}
