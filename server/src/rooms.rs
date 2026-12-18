//! In-memory rooms: one per open note, holding its LoroDoc and connected clients.
//! Wire format and rules are under "Websocket protocol" in docs/DESIGN.md.

use std::{
    collections::{HashMap, HashSet},
    sync::{
        Arc,
        atomic::{AtomicU64, Ordering},
    },
    time::Duration,
};

use axum::extract::ws::Message;
use base64::{
    Engine,
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
};
use loro::{ExportMode, Frontiers, LoroDoc, LoroMap, UpdateOptions, VersionVector, awareness::EphemeralStore};
use serde_json::json;
use tokio::sync::{Mutex, mpsc};
use uuid::Uuid;

use crate::{
    AppState,
    error::{ApiResult, AppError},
    perms::Role,
    util::now_ms,
};

pub const KIND_UPDATE: u8 = 0x01;
pub const KIND_PRESENCE: u8 = 0x02;

const PRESENCE_TIMEOUT_MS: i64 = 30_000;
const SNAPSHOT_EVERY: usize = 500;
const IDLE_CLOSE: Duration = Duration::from_secs(60);
/// Edits by the same user within this window fold into one history checkpoint, holding the
/// session's end state, so one editing session is one entry in the note's history.
const CHECKPOINT_WINDOW_MS: i64 = 10 * 60 * 1000;

pub type Tx = mpsc::UnboundedSender<Message>;

pub fn frame(kind: u8, note: &Uuid, payload: &[u8]) -> Message {
    let mut buf = Vec::with_capacity(17 + payload.len());
    buf.push(kind);
    buf.extend_from_slice(note.as_bytes());
    buf.extend_from_slice(payload);
    Message::Binary(buf.into())
}

pub fn control(value: serde_json::Value) -> Message {
    Message::Text(value.to_string().into())
}

/// Tracks every open websocket so tree changes can be announced.
#[derive(Default)]
pub struct Hub {
    next_id: AtomicU64,
    conns: std::sync::Mutex<HashMap<u64, (String, Tx)>>,
    /// Wakes the reminder loop (`reminders.rs`) when tasks change, so a reminder set for now
    /// fires at once instead of on its next round.
    pub tasks_moved: tokio::sync::Notify,
}

impl Hub {
    pub fn register(&self, user_id: &str, tx: Tx) -> u64 {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        self.conns.lock().unwrap().insert(id, (user_id.to_owned(), tx));
        id
    }

    /// Closes every live connection a user has, e.g. after disabling them or resetting their password.
    pub fn disconnect_user(&self, user_id: &str) {
        for (owner, tx) in self.conns.lock().unwrap().values() {
            if owner == user_id {
                let _ = tx.send(Message::Close(None));
            }
        }
    }

    pub fn unregister(&self, id: u64) {
        self.conns.lock().unwrap().remove(&id);
    }

    /// Sends `msg` to every live connection `user_id` has.
    pub fn send_user(&self, user_id: &str, msg: Message) {
        for (owner, tx) in self.conns.lock().unwrap().values() {
            if owner == user_id {
                let _ = tx.send(msg.clone());
            }
        }
    }

    /// Tells every client to refetch /tasks, like `tree_changed`.
    pub fn tasks_changed(&self) {
        self.tasks_moved.notify_one();
        let msg = control(json!({ "t": "tasks_changed" }));
        for (_, tx) in self.conns.lock().unwrap().values() {
            let _ = tx.send(msg.clone());
        }
    }

    /// Tells every client that some note's properties changed, so lists built from them refetch.
    pub fn props_changed(&self) {
        let msg = control(json!({ "t": "props_changed" }));
        for (_, tx) in self.conns.lock().unwrap().values() {
            let _ = tx.send(msg.clone());
        }
    }

    /// Tells one person's apps that their saved views changed.
    pub fn views_changed(&self, user: &str) {
        self.send_user(user, control(json!({ "t": "views_changed" })));
    }

    /// Tells every client to refetch /types after a type was made, changed or deleted.
    pub fn types_changed(&self) {
        let msg = control(json!({ "t": "types_changed" }));
        for (_, tx) in self.conns.lock().unwrap().values() {
            let _ = tx.send(msg.clone());
        }
    }

    /// Tells every client to refetch /tree. It carries no content, so it goes to everyone.
    pub fn tree_changed(&self) {
        let msg = control(json!({ "t": "tree_changed" }));
        for (_, tx) in self.conns.lock().unwrap().values() {
            let _ = tx.send(msg.clone());
        }
    }
}

struct Client {
    user_id: String,
    role: Role,
    tx: Tx,
    presence_keys: HashSet<String>,
}

struct RoomState {
    doc: LoroDoc,
    presence: EphemeralStore,
    clients: HashMap<u64, Client>,
    last_seq: i64,
    unsnapshotted: usize,
    title: String,
    preview: String,
    /// The note's tasks as last indexed, so an edit that doesn't touch them doesn't rewrite them.
    tasks: Vec<crate::tasks::Task>,
    /// The note's links as last indexed, for the same reason.
    links: Vec<String>,
    /// The note's tags as last indexed, for the same reason.
    tags: Vec<String>,
    /// The note's properties as last indexed, for the same reason.
    props: crate::props::Props,
    /// The note's latest history checkpoint as (id, user, created_at), so a new edit can extend
    /// the session's entry with one write instead of reading the row back.
    version_row: Option<(i64, Option<String>, i64, Option<String>)>,
    /// Bumped on every join so a pending idle close can tell someone came back.
    generation: u64,
    closed: bool,
}

pub struct Room {
    pub id: Uuid,
    state: Mutex<RoomState>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum RoomError {
    Forbidden,
    BadUpdate,
    /// The update depends on changes the server never got. The client should rejoin with its version.
    OutOfSync,
}

impl RoomError {
    pub fn code(&self) -> &'static str {
        match self {
            RoomError::Forbidden => "forbidden",
            RoomError::BadUpdate => "bad_update",
            RoomError::OutOfSync => "out_of_sync",
        }
    }
}

/// A line without its Markdown block marks (headings, bullets, checkboxes, quotes).
fn plain_line(line: &str) -> String {
    let mut l = line.trim();
    l = l.trim_start_matches('#').trim_start();
    l = l.trim_start_matches('>').trim_start();
    for marker in ["- [ ] ", "- [x] ", "- [X] ", "* ", "- ", "+ "] {
        if let Some(rest) = l.strip_prefix(marker) {
            l = rest;
            break;
        }
    }
    if let Some((num, rest)) = l.split_once(". ")
        && !num.is_empty()
        && num.chars().all(|c| c.is_ascii_digit())
    {
        l = rest;
    }
    // An embedded photo or recording reads as its label, e.g. "Voice memo".
    if let Some(rest) = l.strip_prefix("![")
        && let Some((alt, link)) = rest.split_once("](att:")
        && link.ends_with(')')
    {
        return alt.trim().chars().take(120).collect();
    }
    l.replace("**", "").replace("~~", "").replace('`', "").replace("[[", "").replace("]]", "").trim().chars().take(120).collect()
}

/// Title (first non-empty line) and preview (the next one), as shown in note lists.
pub fn summarize(body: &str) -> (String, String) {
    let mut lines = body.lines().map(plain_line).filter(|l| !l.is_empty());
    let title = lines.next().unwrap_or_default();
    let preview = lines.next().unwrap_or_default();
    (title, preview)
}

#[cfg(test)]
mod tests {
    use super::{load, summarize, write_snapshot};
    use uuid::Uuid;

    #[test]
    fn summary_skips_markdown_marks() {
        assert_eq!(summarize("\n# Groceries\n\n- [ ] **milk**\n- eggs"), ("Groceries".into(), "milk".into()));
        assert_eq!(summarize("1. first\n> quoted"), ("first".into(), "quoted".into()));
        assert_eq!(summarize(""), (String::new(), String::new()));
        let memo = "![Voice memo](att:01a0d056-667e-733b-a280-1d118b647773)\nbuy milk";
        assert_eq!(summarize(memo), ("Voice memo".into(), "buy milk".into()));
        let marked = "Trip\n# ![Photo](att:01a0d056-667e-733b-a280-1d118b647773)";
        assert_eq!(summarize(marked), ("Trip".into(), "Photo".into()));
        // A wiki link reads as its title, without the brackets.
        assert_eq!(summarize("[[Groceries]]\nbuy milk"), ("Groceries".into(), "buy milk".into()));
        assert_eq!(summarize("See [[Groceries]] for the list"), ("See Groceries for the list".into(), String::new()));
    }

    #[tokio::test]
    async fn snapshot_skips_a_note_deleted_while_its_room_is_open() {
        let dir = tempfile::TempDir::new().unwrap();
        let config = crate::Config {
            vision: None,
            summary: None,
            embed: None,
            data_dir: dir.path().to_path_buf(),
            bind: "127.0.0.1:0".parse().unwrap(),
            web_dir: dir.path().join("web"),
            public_url: None,
            extra_origins: vec![],
            invite_url: None,
            whisper: None,
        };
        let db = crate::open_db(&config).await.unwrap();
        let alice = crate::auth::create_user(&db, "alice", "", "password123", false).await.unwrap();
        let id = Uuid::now_v7();
        sqlx::query("INSERT INTO notes (id, owner_id, notebook_id, created_at, updated_at) VALUES (?, ?, NULL, 0, 0)")
            .bind(id.to_string())
            .bind(&alice.id)
            .execute(&db)
            .await
            .unwrap();
        let room = load(&db, id).await.unwrap();
        let mut st = room.state.lock().await;
        st.doc.get_text("body").insert(0, "text").unwrap();
        st.doc.commit();
        st.unsnapshotted = 1;
        write_snapshot(&db, &id, &mut st).await.unwrap();
        let snapshots: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM note_snapshots").fetch_one(&db).await.unwrap();
        assert_eq!(snapshots, 1);

        // The note is deleted for good while the room stays open; a snapshot after that must skip
        // quietly instead of failing on the gone note row.
        sqlx::query("DELETE FROM notes WHERE id = ?").bind(id.to_string()).execute(&db).await.unwrap();
        st.doc.get_text("body").insert(4, " more").unwrap();
        st.doc.commit();
        st.unsnapshotted = 1;
        write_snapshot(&db, &id, &mut st).await.unwrap();
        let snapshots: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM note_snapshots").fetch_one(&db).await.unwrap();
        assert_eq!(snapshots, 0, "the snapshot went with the note");
    }
}

#[derive(Default)]
pub struct Rooms {
    map: Mutex<HashMap<Uuid, Arc<Room>>>,
}

impl Rooms {
    pub async fn get(&self, id: &Uuid) -> Option<Arc<Room>> {
        self.map.lock().await.get(id).cloned()
    }

    pub(crate) async fn get_or_load(&self, db: &sqlx::SqlitePool, id: Uuid) -> anyhow::Result<Arc<Room>> {
        let mut map = self.map.lock().await;
        if let Some(room) = map.get(&id) {
            return Ok(room.clone());
        }
        let room = Arc::new(load(db, id).await?);
        map.insert(id, room.clone());
        Ok(room)
    }

    pub async fn all(&self) -> Vec<Arc<Room>> {
        self.map.lock().await.values().cloned().collect()
    }
}

pub(crate) async fn load(db: &sqlx::SqlitePool, id: Uuid) -> anyhow::Result<Room> {
    let key = id.to_string();
    let doc = LoroDoc::new();
    let snapshot: Option<Vec<u8>> = sqlx::query_scalar("SELECT snapshot FROM note_snapshots WHERE note_id = ?")
        .bind(&key)
        .fetch_optional(db)
        .await?;
    if let Some(snapshot) = snapshot {
        doc.import(&snapshot)?;
    }
    let updates: Vec<(i64, Vec<u8>)> =
        sqlx::query_as("SELECT seq, data FROM note_updates WHERE note_id = ? ORDER BY seq")
            .bind(&key)
            .fetch_all(db)
            .await?;
    let mut last_seq = 0;
    for (seq, data) in &updates {
        doc.import(data)?;
        last_seq = *seq;
    }
    let (title, preview): (String, String) = sqlx::query_as("SELECT title, preview FROM notes WHERE id = ?")
        .bind(&key)
        .fetch_optional(db)
        .await?
        .unwrap_or_default();
    let version_row: Option<(i64, Option<String>, i64, Option<String>)> =
        sqlx::query_as("SELECT id, user_id, created_at, key_name FROM note_versions WHERE note_id = ? ORDER BY created_at DESC, id DESC LIMIT 1")
            .bind(&key)
            .fetch_optional(db)
            .await?;
    let body = doc.get_text("body").to_string();
    let tasks = crate::tasks::parse(&body);
    let links = crate::links::parse(&body);
    let tags = crate::tags::parse(&body);
    let props = crate::props::Props::from_doc(&doc);
    Ok(Room {
        id,
        state: Mutex::new(RoomState {
            doc,
            presence: EphemeralStore::new(PRESENCE_TIMEOUT_MS),
            clients: HashMap::new(),
            last_seq,
            unsnapshotted: updates.len(),
            title,
            preview,
            tasks,
            links,
            tags,
            props,
            version_row,
            generation: 0,
            closed: false,
        }),
    })
}

/// Writes a snapshot and drops the update log it covers.
async fn write_snapshot(db: &sqlx::SqlitePool, id: &Uuid, st: &mut RoomState) -> anyhow::Result<()> {
    let key = id.to_string();
    // The note can be deleted for good while its room stays open (Delete Forever, Empty Trash,
    // discarding a blank note); there is nothing left to snapshot then.
    let exists: Option<i64> = sqlx::query_scalar("SELECT 1 FROM notes WHERE id = ?").bind(&key).fetch_optional(db).await?;
    if exists.is_none() {
        return Ok(());
    }
    let snapshot = st.doc.export(ExportMode::Snapshot)?;
    let version = st.doc.oplog_vv().encode();
    let mut tx = db.begin().await?;
    sqlx::query(
        "INSERT INTO note_snapshots (note_id, snapshot, version, updated_at) VALUES (?, ?, ?, ?)
         ON CONFLICT (note_id) DO UPDATE SET snapshot = excluded.snapshot, version = excluded.version,
           updated_at = excluded.updated_at",
    )
    .bind(&key)
    .bind(snapshot)
    .bind(version)
    .bind(now_ms())
    .execute(&mut *tx)
    .await?;
    sqlx::query("DELETE FROM note_updates WHERE note_id = ? AND seq <= ?")
        .bind(&key)
        .bind(st.last_seq)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    st.unsnapshotted = 0;
    Ok(())
}

impl Room {
    /// Closes the open history session, so the next edit starts a new entry: a restore must
    /// never fold into the entry holding the text it replaces.
    pub async fn end_history_session(&self) {
        self.state.lock().await.version_row = None;
    }

    /// The note's text as of a saved history version's frontiers, or None if the doc doesn't
    /// hold that version.
    pub async fn text_at(&self, frontiers: &Frontiers) -> Option<String> {
        let st = self.state.lock().await;
        let known = st.doc.oplog_vv();
        if !frontiers.iter().all(|id| known.includes_id(id)) {
            return None;
        }
        let fork = st.doc.fork_at(frontiers).ok()?;
        Some(fork.get_text("body").to_string())
    }

    /// The note's text and raw `props` map as of a saved version's frontiers, or None if the doc
    /// doesn't hold that version.
    pub async fn version_at(&self, frontiers: &Frontiers) -> Option<(String, serde_json::Map<String, serde_json::Value>)> {
        let st = self.state.lock().await;
        let known = st.doc.oplog_vv();
        if !frontiers.iter().all(|id| known.includes_id(id)) {
            return None;
        }
        let fork = st.doc.fork_at(frontiers).ok()?;
        Some((fork.get_text("body").to_string(), crate::props::raw_map(&fork)))
    }

    /// The whole note as a snapshot, and its current version.
    pub async fn export_snapshot(&self) -> anyhow::Result<(Vec<u8>, Vec<u8>)> {
        let st = self.state.lock().await;
        if st.closed {
            anyhow::bail!("the room is closed");
        }
        Ok((st.doc.export(ExportMode::Snapshot)?, st.doc.oplog_vv().encode()))
    }

    /// Adds a client and sends `joined`, the missing document data and current presence.
    /// Returns false if the room closed meanwhile; the caller should load it again.
    async fn join(&self, conn: u64, user_id: &str, role: Role, tx: &Tx, since: Option<VersionVector>) -> anyhow::Result<bool> {
        let mut st = self.state.lock().await;
        if st.closed {
            return Ok(false);
        }
        st.generation += 1;
        let version = STANDARD.encode(st.doc.oplog_vv().encode());
        let data = match &since {
            Some(vv) => st.doc.export(ExportMode::updates(vv))?,
            None => st.doc.export(ExportMode::Snapshot)?,
        };
        let _ = tx.send(control(json!({
            "t": "joined", "note": self.id, "role": role.as_str(), "version": version,
        })));
        let _ = tx.send(frame(KIND_UPDATE, &self.id, &data));
        st.presence.remove_outdated();
        if !st.presence.keys().is_empty() {
            let _ = tx.send(frame(KIND_PRESENCE, &self.id, &st.presence.encode_all()));
        }
        st.clients.insert(
            conn,
            Client { user_id: user_id.into(), role, tx: tx.clone(), presence_keys: HashSet::new() },
        );
        Ok(true)
    }

    fn broadcast(st: &RoomState, except: u64, msg: &Message) {
        for (id, client) in &st.clients {
            if *id != except {
                let _ = client.tx.send(msg.clone());
            }
        }
    }

    /// Clears a departing client's cursors for everyone else.
    fn drop_client(&self, st: &mut RoomState, conn: u64) -> Option<Client> {
        let client = st.clients.remove(&conn)?;
        for key in &client.presence_keys {
            st.presence.delete(key);
            let msg = frame(KIND_PRESENCE, &self.id, &st.presence.encode(key));
            Self::broadcast(st, conn, &msg);
        }
        Some(client)
    }

    pub async fn apply_update(&self, state: &AppState, conn: u64, data: &[u8]) -> Result<(), RoomError> {
        let mut st = self.state.lock().await;
        let client = st.clients.get(&conn).ok_or(RoomError::Forbidden)?;
        if client.role < Role::Editor {
            return Err(RoomError::Forbidden);
        }
        let user_id = client.user_id.clone();
        let before = st.doc.oplog_vv();
        let status = st.doc.import(data).map_err(|_| RoomError::BadUpdate)?;
        if status.pending.is_some() {
            // Loro keeps pending changes and applies them once the gap is filled by the rejoin.
            return Err(RoomError::OutOfSync);
        }
        let persisted_write = self.record(state, &mut st, conn, data, &user_id, None, &before).await;
        // Tell the client that wrote it that the server now holds the edit: the header's "Saved"
        // means on the server, not just stored on this device. Rejected updates never get here,
        // and a write that failed earns nothing either.
        if persisted_write && let Some(client) = st.clients.get(&conn) {
            let _ = client.tx.send(control(json!({
                "t": "saved", "note": self.id, "version": STANDARD.encode(st.doc.oplog_vv().encode()),
            })));
        }
        Ok(())
    }

    /// After `data` was imported into the doc: sends it to every client but `from`, and saves it,
    /// the note's title, preview, search text and tasks, and which sessions (Loro peers) were `user_id`'s.
    /// Returns whether the write to the database succeeded.
    // The args mirror the call sites; bundling them into a struct would only move the field list.
    #[allow(clippy::too_many_arguments)]
    async fn record(&self, state: &AppState, st: &mut RoomState, from: u64, data: &[u8], user_id: &str, key_name: Option<&str>, before: &VersionVector) -> bool {
        Self::broadcast(st, from, &frame(KIND_UPDATE, &self.id, data));
        // Sessions with new edits in this update are this user's, for showing who wrote what.
        let peers: Vec<String> =
            st.doc.oplog_vv().iter().filter(|(p, c)| before.get(p).is_none_or(|b| b < c)).map(|(p, _)| p.to_string()).collect();

        st.last_seq += 1;
        st.unsnapshotted += 1;
        let key = self.id.to_string();
        let now = now_ms();
        let body = st.doc.get_text("body").to_string();
        // `updated_at` marks the last edit, so a resend or a no-op update must not move it.
        let edited = st.doc.oplog_vv() != *before;
        // A checkpoint of the doc's state for the note's history. The snapshots keep the whole op
        // history, so the row only needs the frontiers to rebuild any version from them.
        let checkpoint = edited.then(|| st.doc.oplog_frontiers().encode());
        let (title, preview) = summarize(&body);
        let summary_changed = title != st.title || preview != st.preview;
        let tasks = crate::tasks::parse(&body);
        let tasks_changed = tasks != st.tasks;
        let links = crate::links::parse(&body);
        let links_changed = links != st.links;
        let tags = crate::tags::parse(&body);
        let tags_changed = tags != st.tags;
        let props = crate::props::Props::from_doc(&st.doc);
        let props_changed = props != st.props;
        let type_changed = props.type_id != st.props.type_id;
        let persisted = async {
            sqlx::query("INSERT INTO note_updates (note_id, seq, data, user_id, created_at) VALUES (?, ?, ?, ?, ?)")
                .bind(&key)
                .bind(st.last_seq)
                .bind(data)
                .bind(user_id)
                .bind(now)
                .execute(&state.db)
                .await?;
            for peer in &peers {
                sqlx::query("INSERT OR IGNORE INTO note_peers (note_id, peer, user_id, first_seen) VALUES (?, ?, ?, ?)")
                    .bind(&key)
                    .bind(peer)
                    .bind(user_id)
                    .bind(now)
                    .execute(&state.db)
                    .await?;
            }
            if edited {
                sqlx::query("UPDATE notes SET title = ?, preview = ?, updated_at = ? WHERE id = ?")
                    .bind(&title)
                    .bind(&preview)
                    .bind(now)
                    .bind(&key)
                    .execute(&state.db)
                    .await?;
            } else {
                sqlx::query("UPDATE notes SET title = ?, preview = ? WHERE id = ?")
                    .bind(&title)
                    .bind(&preview)
                    .bind(&key)
                    .execute(&state.db)
                    .await?;
            }
            if props_changed {
                crate::props::index(&state.db, &key, &props).await?;
            }
            crate::search::index(state, &key, &body).await?;
            if tasks_changed {
                crate::tasks::index(&state.db, &key, &tasks).await?;
            }
            if links_changed {
                crate::links::index(&state.db, &key, &links).await?;
            }
            if tags_changed {
                crate::tags::index(&state.db, &key, &tags).await?;
            }
            // The checkpoint: extend the user's open session entry, or start a new one. The result
            // is the cached latest row, so the next edit knows where this one landed.
            let mut new_row = None;
            if let Some(version) = checkpoint.as_deref() {
                let row = match &st.version_row {
                    // This user's session entry is still open: extend it with the doc's new state.
                    Some((vid, Some(owner), created, key)) if owner == user_id && key.as_deref() == key_name && now - *created < CHECKPOINT_WINDOW_MS => {
                        sqlx::query("UPDATE note_versions SET version = ?, created_at = ? WHERE id = ?")
                            .bind(version)
                            .bind(now)
                            .bind(vid)
                            .execute(&state.db)
                            .await?;
                        *vid
                    }
                    _ => {
                        sqlx::query_scalar(
                            "INSERT INTO note_versions (note_id, version, user_id, created_at, key_name) VALUES (?, ?, ?, ?, ?) RETURNING id",
                        )
                        .bind(&key)
                        .bind(version)
                        .bind(user_id)
                        .bind(now)
                        .bind(key_name)
                        .fetch_one(&state.db)
                        .await?
                    }
                };
                new_row = Some((row, Some(user_id.to_owned()), now, key_name.map(str::to_owned)));
            }
            anyhow::Ok(new_row)
        }
        .await;
        if let Err(e) = &persisted {
            tracing::error!("saving update for note {key}: {e:#}");
        }
        if let Ok(Some(row)) = &persisted {
            st.version_row = Some(row.clone());
        }
        state.export.changed();
        state.embedder.changed(&key);
        if tasks_changed {
            st.tasks = tasks;
            state.hub.tasks_changed();
        }
        if links_changed {
            st.links = links;
        }
        if tags_changed {
            st.tags = tags;
        }
        if props_changed {
            st.props = props;
            state.hub.props_changed();
        }
        if summary_changed {
            st.title = title;
            st.preview = preview;
        }
        // Linked From lists and the Tags pages refetch on tree changes, so a new link or tag counts as one,
        // and so does a new type, which the tree carries.
        if summary_changed || links_changed || tags_changed || type_changed {
            state.hub.tree_changed();
        }
        if st.unsnapshotted >= SNAPSHOT_EVERY
            && let Err(e) = write_snapshot(&state.db, &self.id, st).await
        {
            tracing::error!("snapshot for note {key}: {e:#}");
        }
        persisted.is_ok()
    }

    pub async fn apply_presence(&self, conn: u64, data: &[u8]) -> Result<(), RoomError> {
        let mut st = self.state.lock().await;
        if !st.clients.contains_key(&conn) {
            return Err(RoomError::Forbidden);
        }
        // Decode separately to learn which keys this client owns, so they can be cleared when it leaves.
        let incoming = EphemeralStore::new(PRESENCE_TIMEOUT_MS);
        incoming.apply(data).map_err(|_| RoomError::BadUpdate)?;
        st.presence.apply(data).map_err(|_| RoomError::BadUpdate)?;
        if let Some(client) = st.clients.get_mut(&conn) {
            client.presence_keys.extend(incoming.keys());
        }
        Self::broadcast(&st, conn, &frame(KIND_PRESENCE, &self.id, data));
        Ok(())
    }
}

/// The note's current Markdown, from its open room or from storage.
pub async fn note_body(state: &AppState, note: Uuid) -> anyhow::Result<String> {
    let room = match state.rooms.get(&note).await {
        Some(room) => room,
        None => Arc::new(load(&state.db, note).await?),
    };
    let st = room.state.lock().await;
    Ok(st.doc.get_text("body").to_string())
}

/// A note's text and the version it was read at.
pub struct NoteText {
    pub text: String,
    /// The doc's frontiers, URL-safe base64. A writer hands it back so its change merges with
    /// anything written since, instead of undoing it.
    pub version: String,
}

/// No websocket: the conn id a server-side write records its update under, so every client gets it.
const SERVER: u64 = u64::MAX;

fn version_of(doc: &LoroDoc) -> String {
    URL_SAFE_NO_PAD.encode(doc.oplog_frontiers().encode())
}

/// The note's current text and version, from its open room or from storage.
pub async fn read_text(state: &AppState, note: Uuid) -> anyhow::Result<NoteText> {
    let room = match state.rooms.get(&note).await {
        Some(room) => room,
        None => Arc::new(load(&state.db, note).await?),
    };
    let st = room.state.lock().await;
    Ok(NoteText { text: st.doc.get_text("body").to_string(), version: version_of(&st.doc) })
}

/// Changes a note's text from the server as `user_id`: an agent's write through /api/v1. It goes
/// through the note's room like a client's edit, so open editors see it live and it's saved,
/// indexed and credited to `user_id` the same way.
///
/// `change` gets the text as of `base` (a version from `read_text`; the latest when `None`) and
/// returns the new text. The difference is applied to the doc at `base` and merged, so edits made
/// since `base` stay. Returns the text and version after the merge.
pub async fn write_text(
    state: &AppState,
    note: Uuid,
    user_id: &str,
    base: Option<&str>,
    change: impl FnOnce(&str) -> String,
) -> ApiResult<NoteText> {
    write_text_by(state, note, user_id, None, base, change).await
}

/// An API key making a write: its name goes in the note's history, and an Add only key's write
/// must leave the text it found untouched.
pub struct ByKey<'a> {
    pub name: &'a str,
    pub add_only: bool,
}

/// `write_text` for an API key (see `ByKey`). `by: None` is a plain write by the user.
///
/// The rule for an Add only key: the new text must start with the text the note holds right now
/// (checked under the room's lock), so the write is pure insertion at the end and nothing before it
/// is removed or altered. Anything else is refused with 403 and nothing is written. A `base` older
/// than the latest is refused for such a key too, since the diff against it could delete text.
pub async fn write_text_by(
    state: &AppState,
    note: Uuid,
    user_id: &str,
    by: Option<&ByKey<'_>>,
    base: Option<&str>,
    change: impl FnOnce(&str) -> String,
) -> ApiResult<NoteText> {
    write_doc_by(state, note, user_id, by, base, |text, _| Ok(Some(change(text)))).await
}

/// How long a write against an explicit base is remembered, for `write_doc_by`'s retry check.
const REPLAY_TTL: Duration = Duration::from_secs(15 * 60);
const REPLAY_MAX: usize = 4096;

/// Identifies a write of `text` against `base` by `user` to `note`, by hash.
fn replay_key(note: Uuid, user: &str, base: &Frontiers, text: &str) -> u64 {
    use std::hash::{Hash, Hasher};
    let mut h = std::collections::hash_map::DefaultHasher::new();
    (note, user, base.encode(), text).hash(&mut h);
    h.finish()
}

/// The writes `write_doc_by` applied lately against an explicit base. In memory only: a retry
/// comes seconds after the first try, and a server restart in between just loses the guard.
#[derive(Default)]
struct RecentWrites(std::sync::Mutex<std::collections::HashMap<u64, std::time::Instant>>);

impl RecentWrites {
    fn seen(&self, key: &u64) -> bool {
        let map = self.0.lock().unwrap_or_else(|e| e.into_inner());
        map.get(key).is_some_and(|at| at.elapsed() < REPLAY_TTL)
    }

    fn remember(&self, key: u64) {
        let mut map = self.0.lock().unwrap_or_else(|e| e.into_inner());
        if map.len() >= REPLAY_MAX {
            map.retain(|_, at| at.elapsed() < REPLAY_TTL);
            if map.len() >= REPLAY_MAX {
                map.clear();
            }
        }
        map.insert(key, std::time::Instant::now());
    }
}

fn recent_writes() -> &'static RecentWrites {
    static RECENT: std::sync::OnceLock<RecentWrites> = std::sync::OnceLock::new();
    RECENT.get_or_init(RecentWrites::default)
}

/// `write_text_by` that may also change the note's `props` map. `change` gets the text as of
/// `base` and the map of the fork the change is made on; it returns the new text (`None` leaves it
/// alone) and sets or deletes keys on the map itself. Both land in one update and one history
/// entry. A map key resolves last-writer-wins when it merges, so `base` doesn't matter to it.
pub async fn write_doc_by(
    state: &AppState,
    note: Uuid,
    user_id: &str,
    by: Option<&ByKey<'_>>,
    base: Option<&str>,
    change: impl FnOnce(&str, &LoroMap) -> ApiResult<Option<String>>,
) -> ApiResult<NoteText> {
    let base = match base {
        Some(v) => Some(
            URL_SAFE_NO_PAD
                .decode(v)
                .ok()
                .and_then(|b| Frontiers::decode(&b).ok())
                .ok_or_else(|| AppError::BadRequest("That version isn't one this note has had".into()))?,
        ),
        None => None,
    };
    let mut change = Some(change);
    loop {
        let room = state.rooms.get_or_load(&state.db, note).await?;
        let mut st = room.state.lock().await;
        if st.closed {
            // It closed while we waited for the lock; load it again.
            continue;
        }
        let at = base.clone().unwrap_or_else(|| st.doc.oplog_frontiers());
        let known = st.doc.oplog_vv();
        if !at.iter().all(|id| known.includes_id(id)) {
            return Err(AppError::BadRequest("That version isn't one this note has had".into()));
        }
        let fork = st
            .doc
            .fork_at(&at)
            .map_err(|_| AppError::BadRequest("That version isn't one this note has had".into()))?;
        // A peer of its own, so who-wrote-what can tell this write from the room's other writers.
        fork.set_peer_id(getrandom::u64().map_err(|e| anyhow::anyhow!("getrandom: {e}"))?)?;
        let from = fork.oplog_vv();
        let body = fork.get_text("body");
        // Merging a keyed value needs no base; only touching the map creates it, so a text-only
        // change leaves a doc without one alone.
        let props = fork.get_map("props");
        let mut new = change.take().expect("runs once")(&body.to_string(), &props)?;
        // A client retrying a save whose reply it lost sends the same text against the same old
        // version. Diffing it onto that version again would insert the edit a second time next to
        // the first, so a write already applied is left alone (map keys are last-writer-wins, so
        // running `change` again was harmless).
        let replay = match (&base, &new) {
            (Some(base), Some(text)) => Some(replay_key(note, user_id, base, text)),
            _ => None,
        };
        if let Some(key) = &replay
            && recent_writes().seen(key)
        {
            new = None;
        }
        if let Some(new) = &new
            && by.is_some_and(|b| b.add_only)
        {
            let latest = st.doc.get_text("body").to_string();
            if base.is_some() || !new.starts_with(&latest) {
                return Err(AppError::NotAllowed("This key can only add to the end of a note".into()));
            }
        }
        if let Some(new) = &new {
            body.update(new, UpdateOptions::default()).map_err(|e| anyhow::anyhow!("diffing text: {e:?}"))?;
        }
        fork.commit();
        if fork.oplog_vv() != from {
            let data = fork.export(ExportMode::updates(&from))?;
            let before = st.doc.oplog_vv();
            st.doc.import(&data)?;
            room.record(state, &mut st, SERVER, &data, user_id, by.map(|b| b.name), &before).await;
        }
        if let Some(key) = replay
            && new.is_some()
        {
            recent_writes().remember(key);
        }
        let written = NoteText { text: st.doc.get_text("body").to_string(), version: version_of(&st.doc) };
        // Nobody has it open: the room snapshots and closes like one a client left.
        if st.clients.is_empty() {
            schedule_close(state.clone(), room.clone(), st.generation);
        }
        return Ok(written);
    }
}

/// The note's text and its properties as indexed, from its open room or from storage.
pub async fn note_content(state: &AppState, note: Uuid) -> anyhow::Result<(String, crate::props::Props)> {
    let room = match state.rooms.get(&note).await {
        Some(room) => room,
        None => Arc::new(load(&state.db, note).await?),
    };
    let st = room.state.lock().await;
    Ok((st.doc.get_text("body").to_string(), crate::props::Props::from_doc(&st.doc)))
}

/// The note's properties as indexed, and the version they were read at.
pub async fn read_props(state: &AppState, note: Uuid) -> anyhow::Result<(crate::props::Props, String)> {
    let room = match state.rooms.get(&note).await {
        Some(room) => room,
        None => Arc::new(load(&state.db, note).await?),
    };
    let st = room.state.lock().await;
    Ok((crate::props::Props::from_doc(&st.doc), version_of(&st.doc)))
}

pub async fn note_doc_props(state: &AppState, note: Uuid) -> anyhow::Result<crate::props::Props> {
    Ok(read_props(state, note).await?.0)
}

/// Gives a note that has never been opened its first content, e.g. from an import.
pub async fn seed<'c>(
    db: impl sqlx::SqliteExecutor<'c>,
    note: &str,
    body: &str,
    props: &[(String, serde_json::Value)],
) -> anyhow::Result<()> {
    let doc = LoroDoc::new();
    doc.get_text("body").insert(0, body)?;
    // The `props` map is only created when there is something to put in it.
    if !props.is_empty() {
        let map = doc.get_map("props");
        for (key, value) in props {
            crate::props::set_key(&map, key, Some(value))?;
        }
    }
    doc.commit();
    sqlx::query("INSERT INTO note_snapshots (note_id, snapshot, version, updated_at) VALUES (?, ?, ?, ?)")
        .bind(note)
        .bind(doc.export(ExportMode::Snapshot)?)
        .bind(doc.oplog_vv().encode())
        .bind(now_ms())
        .execute(db)
        .await?;
    Ok(())
}

/// Joins `conn` to a note's room, loading it if needed.
pub async fn join(
    state: &AppState,
    note: Uuid,
    conn: u64,
    user_id: &str,
    role: Role,
    tx: &Tx,
    since: Option<VersionVector>,
) -> anyhow::Result<()> {
    loop {
        let room = state.rooms.get_or_load(&state.db, note).await?;
        if room.join(conn, user_id, role, tx, since.clone()).await? {
            return Ok(());
        }
    }
}

pub async fn leave(state: &AppState, note: &Uuid, conn: u64) {
    let Some(room) = state.rooms.get(note).await else { return };
    let mut st = room.state.lock().await;
    room.drop_client(&mut st, conn);
    if st.clients.is_empty() {
        schedule_close(state.clone(), room.clone(), st.generation);
    }
}

/// Closes a room that stays empty for IDLE_CLOSE, writing a final snapshot.
fn schedule_close(state: AppState, room: Arc<Room>, generation: u64) {
    tokio::spawn(async move {
        tokio::time::sleep(IDLE_CLOSE).await;
        let mut map = state.rooms.map.lock().await;
        let mut st = room.state.lock().await;
        if st.closed || !st.clients.is_empty() || st.generation != generation {
            return;
        }
        if st.unsnapshotted > 0
            && let Err(e) = write_snapshot(&state.db, &room.id, &mut st).await
        {
            tracing::error!("snapshot for note {}: {e:#}", room.id);
        }
        st.closed = true;
        map.remove(&room.id);
    });
}

/// Re-resolves every connected client's role after shares, moves or deletes.
/// Clients that lost access get `revoked`; changed roles get a `role` message.
pub async fn recheck_access(state: &AppState) {
    for room in state.rooms.all().await {
        let mut st = room.state.lock().await;
        let had_clients = !st.clients.is_empty();
        let note = room.id.to_string();
        let clients: Vec<(u64, String, Role)> =
            st.clients.iter().map(|(id, c)| (*id, c.user_id.clone(), c.role)).collect();
        for (conn, user_id, old) in clients {
            let role = match crate::perms::note_role(&state.db, &user_id, &note).await {
                Ok(r) => r,
                Err(e) => {
                    tracing::error!("rechecking access to {note}: {e:#}");
                    continue;
                }
            };
            match role {
                None => {
                    if let Some(client) = room.drop_client(&mut st, conn) {
                        let _ = client.tx.send(control(json!({ "t": "revoked", "note": room.id })));
                    }
                }
                Some(role) if role != old => {
                    if let Some(client) = st.clients.get_mut(&conn) {
                        client.role = role;
                        let _ = client.tx.send(control(json!({ "t": "role", "note": room.id, "role": role.as_str() })));
                    }
                }
                Some(_) => {}
            }
        }
        if had_clients && st.clients.is_empty() {
            schedule_close(state.clone(), room.clone(), st.generation);
        }
    }
}
