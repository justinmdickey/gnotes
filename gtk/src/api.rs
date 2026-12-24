//! The server's REST API, as `web/src/lib/api.ts` uses it. Runs on the tokio runtime; no GTK here.

use reqwest::{Method, StatusCode, header};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};

pub const SESSION_COOKIE: &str = "gnotes_session";

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Role {
    Viewer,
    Editor,
    Owner,
}

impl Role {
    pub fn can_edit(self) -> bool {
        self >= Role::Editor
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct User {
    pub id: String,
    pub username: String,
    pub display_name: String,
    #[serde(default)]
    pub is_admin: bool,
    /// What Scribe may do: "read", "add" or "full"; absent from older servers.
    #[serde(default)]
    pub scribe_access: Option<String>,
    /// The notebook Today uses; none means a top-level notebook named Daily.
    #[serde(default)]
    pub daily_notebook_id: Option<String>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct TreeNotebook {
    pub id: String,
    pub parent_id: Option<String>,
    pub name: String,
    pub owner: String,
    pub role: Role,
    pub updated_at: i64,
    /// Has a share of its own, either given by you or to you.
    pub shared: bool,
    #[serde(default)]
    pub shared_with: Vec<String>,
    /// New notes made here start with this type (its owner's live type).
    #[serde(default)]
    pub default_type_id: Option<String>,
    #[serde(default)]
    pub owner_id: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct TreeNote {
    pub id: String,
    pub notebook_id: Option<String>,
    pub title: String,
    pub preview: String,
    pub owner: String,
    pub role: Role,
    pub updated_at: i64,
    pub shared: bool,
    #[serde(default)]
    pub shared_with: Vec<String>,
    /// Its checkboxes are a plain list, kept out of Tasks.
    #[serde(default)]
    pub hide_tasks: bool,
    /// Its note type's id, if it has one. Absent from older servers and saved trees.
    #[serde(default)]
    pub type_id: Option<String>,
    /// Sits at the top of the lists it appears in. Absent from older servers and saved trees.
    #[serde(default)]
    pub pinned: bool,
}

/// A tag and how many notes you can see hold it.
#[derive(Clone, Debug, Deserialize)]
pub struct Tag {
    pub tag: String,
    pub count: i64,
}

/// A note a tag's page lists.
#[derive(Clone, Debug, Deserialize)]
pub struct TagNote {
    pub id: String,
    pub title: String,
    pub notebook_id: Option<String>,
    pub updated_at: i64,
}

/// A note that links to another one with [[its title]], as /notes/:id/backlinks lists them.
#[derive(Clone, Debug, Deserialize)]
pub struct Backlink {
    pub id: String,
    pub title: String,
    pub notebook_id: Option<String>,
    pub updated_at: i64,
}

/// One saved version of a note, as its history lists it.
#[derive(Clone, Debug, Deserialize)]
pub struct Version {
    pub id: i64,
    pub display_name: Option<String>,
    pub created_at: i64,
    #[serde(default)]
    pub key_name: Option<String>,
}

/// One choice of a choice property.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct PropOption {
    pub id: String,
    pub label: String,
    /// "plain", "accent" or "strong".
    #[serde(default)]
    pub style: String,
}

/// One property of a note type; a note's value for it lives in the note under `p.<id>`.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct PropDef {
    pub id: String,
    pub name: String,
    /// "text", "number", "date", "choice", "rating" or "link".
    pub kind: String,
    #[serde(default)]
    pub options: Option<Vec<PropOption>>,
    #[serde(default)]
    pub unit: Option<String>,
    #[serde(default)]
    pub unit_before: Option<bool>,
    /// A link that holds a list of notes.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub multi: bool,
}

/// A note whose link property points at the open note.
#[derive(Clone, Debug, Deserialize, PartialEq)]
pub struct Related {
    pub id: String,
    pub title: String,
    pub notebook_id: Option<String>,
}

/// Notes grouped by the pointing note's type and property, as `/notes/{id}/relations` lists them.
#[derive(Clone, Debug, Deserialize, PartialEq)]
pub struct RelationGroup {
    pub type_name: String,
    pub prop_name: String,
    pub notes: Vec<Related>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct RemovedProp {
    pub id: String,
    pub name: String,
    pub kind: String,
}

/// One condition of a saved view: `{field, op, value}`.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ViewCond {
    pub field: String,
    pub op: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub value: Option<Value>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ViewSort {
    pub field: String,
    pub dir: String,
}

/// The question a view asks: the notes of one type, filtered and sorted.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ViewQuery {
    pub type_id: String,
    #[serde(default, rename = "where")]
    pub conds: Vec<ViewCond>,
    #[serde(default)]
    pub sort: Vec<ViewSort>,
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct ViewLayout {
    /// "table" or "board".
    pub kind: String,
    #[serde(default)]
    pub columns: Vec<String>,
    /// A board's columns are the options of this choice property.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub group_by: Option<String>,
    /// Properties shown on a board card under its title.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub card: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, PartialEq)]
pub struct SavedView {
    pub id: String,
    pub name: String,
    pub query: ViewQuery,
    pub layout: ViewLayout,
    #[serde(default)]
    pub count: i64,
}

#[derive(Clone, Debug, Deserialize, PartialEq)]
pub struct ViewRow {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub notebook_id: Option<String>,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub props: std::collections::BTreeMap<String, Value>,
}

/// A page of a view's result.
#[derive(Clone, Debug, Deserialize, PartialEq)]
pub struct ViewRun {
    pub total: i64,
    pub type_total: i64,
    #[serde(default)]
    pub ignored: Vec<Value>,
    pub rows: Vec<ViewRow>,
    #[serde(default)]
    pub links: std::collections::BTreeMap<String, String>,
}

/// A note type, as `/types` lists it: yours, and others' that a note you can see uses.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
pub struct NoteType {
    pub id: String,
    pub owner_id: String,
    #[serde(default)]
    pub owner: String,
    #[serde(default)]
    pub mine: bool,
    pub name: String,
    pub icon: String,
    #[serde(default)]
    pub position: i64,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub deleted: bool,
    #[serde(default)]
    pub note_count: i64,
    #[serde(default)]
    pub properties: Vec<PropDef>,
    #[serde(default)]
    pub removed_properties: Vec<RemovedProp>,
}

impl NoteType {
    /// "Time · Serves · Source": the property names, for a picker's second line.
    pub fn summary(&self) -> String {
        self.properties.iter().map(|p| p.name.as_str()).collect::<Vec<_>>().join(" · ")
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct SharedRoot {
    pub share_id: String,
    /// "note" or "notebook".
    pub resource_type: String,
    pub resource_id: String,
    pub hidden: bool,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Tree {
    pub notebooks: Vec<TreeNotebook>,
    pub notes: Vec<TreeNote>,
    #[serde(default)]
    pub shared: Vec<SharedRoot>,
}

/// Something you deleted directly, not what was swept along inside a deleted notebook.
#[derive(Clone, Debug, Deserialize)]
pub struct TrashItem {
    pub resource_type: String,
    pub id: String,
    pub name: String,
    pub deleted_at: i64,
    pub purge_at: i64,
}

#[derive(Clone, Debug, Deserialize)]
pub struct ShareInfo {
    pub id: String,
    pub username: String,
    pub display_name: String,
    pub role: Role,
}

#[derive(Clone, Debug, Deserialize)]
pub struct UserSummary {
    pub id: String,
    pub username: String,
    pub display_name: String,
}

/// A piece of a search snippet; `hit` pieces are the words that matched.
#[derive(Clone, Debug, Deserialize)]
pub struct SnippetPart {
    pub text: String,
    pub hit: bool,
}

/// A checkbox line in a note, from the server's task index (server/src/tasks.rs).
#[derive(Clone, Debug, Deserialize, PartialEq)]
pub struct TaskItem {
    pub note: String,
    /// The note's title.
    pub title: String,
    pub notebook: Option<String>,
    /// 0-based line in the note's text.
    pub line: usize,
    /// The task without its "- [ ]" or due date.
    pub text: String,
    pub done: bool,
    /// "YYYY-MM-DD", from an "@YYYY-MM-DD" in the line.
    pub due: Option<String>,
    /// "HH:MM", 24-hour, from a time after the date: a reminder then, in local time. Absent from
    /// servers before reminders.
    #[serde(default)]
    pub time: Option<String>,
    /// "day", "weekday", "week" or "month", from "every …" after the date or time.
    #[serde(default)]
    pub repeat: Option<String>,
    /// The column, for a card on a kanban board.
    pub column: Option<String>,
}

/// A task whose reminder time came, as the server sends it over the websocket (server/src/reminders.rs).
#[derive(Clone, Debug, Deserialize, Serialize, PartialEq)]
pub struct Reminder {
    pub note: String,
    pub line: usize,
    pub text: String,
    /// The note's title.
    pub title: String,
    pub due: Option<String>,
    pub time: Option<String>,
    pub repeat: Option<String>,
    /// False for a note you can only view: it can be snoozed but not ticked.
    pub can_tick: bool,
}

#[derive(Clone, Debug, Deserialize)]
pub struct SearchResult {
    pub note: String,
    pub title: String,
    pub snippet: Vec<SnippetPart>,
}

#[derive(Clone, Debug, Deserialize)]
pub struct AttachmentMeta {
    pub id: String,
    pub note_id: String,
    pub filename: String,
    pub mime: String,
    pub size: u64,
}

/// Which optional services the server has on.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct Features {
    pub transcription: bool,
    /// Text appears in the note while a voice memo is being recorded.
    pub live_transcription: bool,
    pub photo_text: bool,
    pub summaries: bool,
    pub semantic_search: bool,
    pub ask: bool,
    /// Scribe can act, not just answer (the chat model takes tools); absent from older servers.
    #[serde(default)]
    pub ask_actions: bool,
    pub max_upload: u64,
    pub version: String,
}

/// A key an agent or script uses to reach /api/v1 as you. The key itself is only shown when made.
#[derive(Clone, Debug, Deserialize)]
pub struct ApiKey {
    pub id: String,
    pub name: String,
    /// "read", "add" (also makes notes and adds to the end of one, never edits) or "write".
    pub scope: String,
    pub created_at: i64,
    pub last_used_at: Option<i64>,
    /// The notebook (and the ones inside it) the key is limited to; none for all notes.
    #[serde(default)]
    pub notebook_id: Option<String>,
    /// That notebook's name; none with no limit, or when the notebook is gone.
    #[serde(default)]
    pub notebook_name: Option<String>,
}

#[derive(Clone, Debug, Deserialize)]
pub struct AdminUser {
    pub id: String,
    pub username: String,
    pub display_name: String,
    pub is_admin: bool,
    pub disabled: bool,
    pub created_at: i64,
}

#[derive(Clone, Debug, Deserialize)]
pub struct PendingInvite {
    pub id: String,
    pub resource_type: Option<String>,
    pub resource_id: Option<String>,
    pub role: String,
    pub created_at: i64,
    pub expires_at: i64,
}

#[derive(Clone, Debug, Deserialize)]
pub struct InvitePreview {
    pub inviter: String,
    /// The shared note's or notebook's name, if the invite shares one.
    pub shared: Option<String>,
    pub expires_at: i64,
}

/// An outside service the server calls, as Settings shows it. Never the key.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct ServiceSettings {
    pub enabled: bool,
    pub url: String,
    pub model: String,
    pub has_key: bool,
    pub from_env: bool,
    /// Speech-to-text only: the live (websocket) endpoint.
    pub realtime_url: Option<String>,
}

#[derive(Clone, Debug, Default, Deserialize)]
pub struct AllServices {
    pub whisper: ServiceSettings,
    pub vision: ServiceSettings,
    pub summary: ServiceSettings,
    pub embed: ServiceSettings,
}

/// What Settings sends for a service. `key`: None keeps the saved one, Some("") clears it.
#[derive(Clone, Debug, Serialize)]
pub struct ServiceInput {
    pub url: String,
    pub model: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub key: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub realtime_url: Option<String>,
    pub enabled: bool,
}

#[derive(Clone, Debug, Deserialize)]
pub struct TestResult {
    pub ok: bool,
    pub message: String,
}

#[derive(Clone, Debug, Default, Deserialize)]
pub struct ImportResult {
    pub notes: u64,
    pub notebooks: u64,
    pub attachments: u64,
    #[serde(default)]
    pub skipped: Vec<String>,
    pub notebook_id: Option<String>,
}

/// A note's AI summary; `summary` is None until someone asks for one.
#[derive(Clone, Debug, Default, Deserialize)]
pub struct NoteSummary {
    pub summary: Option<String>,
    #[serde(default)]
    pub stale: bool,
    pub created_at: Option<i64>,
}

/// Whose editing session a Loro peer was.
#[derive(Clone, Debug, Deserialize)]
pub struct Author {
    pub user_id: Option<String>,
    pub name: Option<String>,
}

/// One message of an Ask conversation: role "user" or "assistant".
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct AskMessage {
    pub role: String,
    pub text: String,
}

/// A note Ask found; `n` is its number in the answer's [n] citations.
#[derive(Clone, Debug, Deserialize)]
pub struct AskNote {
    pub n: u32,
    pub note: String,
    pub title: String,
    pub snippet: Vec<SnippetPart>,
}

#[derive(Clone, Debug, Deserialize)]
pub struct AskSources {
    pub query: String,
    #[serde(default)]
    pub terms: Vec<String>,
    pub notes: Vec<AskNote>,
}

/// Ask's finished answer, with [n] citations; None when the notes don't say.
#[derive(Clone, Debug, Deserialize)]
pub struct AskDone {
    pub answer: Option<String>,
    #[serde(default)]
    pub cited: Vec<u32>,
}

/// What an Ask answer streams.
#[derive(Clone, Debug)]
pub enum AskEvent {
    Sources(AskSources),
    Text(String),
    Action(AskAction),
    Done(AskDone),
    Error(String),
}

/// One thing Scribe did in a turn, as an `action` event. Undo sends it back as it came; `before`
/// and `after` are for the server.
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct AskAction {
    /// `created`, `appended`, `task_added`, `task_done`, `replaced`, `moved` or `trashed`.
    pub kind: String,
    pub note: String,
    pub title: String,
    /// What was written.
    pub text: String,
    #[serde(default)]
    pub before: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub after: Option<String>,
    /// The task's line, for task actions.
    #[serde(default)]
    pub line: Option<i64>,
}

#[derive(Debug)]
pub enum Error {
    /// The server couldn't be reached, and what the network said, for the log.
    Offline(String),
    /// The session is gone (logged out elsewhere, expired).
    Unauthorized,
    /// The server said no, with its message.
    Server { status: u16, code: String, message: String },
}

impl std::fmt::Display for Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Error::Offline(_) => write!(f, "Couldn't reach the server"),
            Error::Unauthorized => write!(f, "Signed out"),
            Error::Server { message, .. } => write!(f, "{message}"),
        }
    }
}

impl std::error::Error for Error {}

impl Error {
    pub fn is_offline(&self) -> bool {
        matches!(self, Error::Offline(_))
    }

    pub fn status(&self) -> Option<u16> {
        match self {
            Error::Server { status, .. } => Some(*status),
            Error::Unauthorized => Some(401),
            Error::Offline(_) => None,
        }
    }
}

pub type Result<T> = std::result::Result<T, Error>;

/// A signed-in connection to one server. Cheap to clone.
#[derive(Clone)]
pub struct Api {
    http: reqwest::Client,
    /// e.g. `http://localhost:8080`, without a trailing slash.
    pub base: String,
    pub token: String,
}

/// The token from an invite link (`https://notes.example.com/join/<token>`), or the token itself.
pub fn invite_token(link: &str) -> &str {
    let link = link.trim().trim_end_matches('/');
    link.rsplit_once("/join/").map_or(link, |(_, t)| t)
}

/// `notes.example.com` becomes `https://notes.example.com`; a trailing slash or `/api` goes.
pub fn normalize_server(input: &str) -> String {
    let s = input.trim().trim_end_matches('/');
    let s = s.strip_suffix("/api").unwrap_or(s);
    if s.contains("://") { s.to_owned() } else { format!("https://{s}") }
}

fn client() -> reqwest::Client {
    reqwest::Client::builder()
        .user_agent(format!("Gnotes GTK/{}", crate::VERSION))
        .connect_timeout(std::time::Duration::from_secs(10))
        .build()
        .expect("HTTP client")
}

async fn read<T: DeserializeOwned>(res: reqwest::Response) -> Result<T> {
    let status = res.status();
    if status == StatusCode::UNAUTHORIZED {
        return Err(Error::Unauthorized);
    }
    if !status.is_success() {
        let body: Value = res.json().await.unwrap_or_default();
        let text = |k: &str| body.get(k).and_then(Value::as_str).map(str::to_owned);
        return Err(Error::Server {
            status: status.as_u16(),
            code: text("error").unwrap_or_else(|| "unknown".into()),
            message: text("message").unwrap_or_else(|| status.canonical_reason().unwrap_or("Error").into()),
        });
    }
    res.json().await.map_err(|e| Error::Offline(e.to_string()))
}

impl Api {
    /// Signs in with a password and keeps the session cookie it gets.
    pub async fn login(server: &str, username: &str, password: &str) -> Result<(Api, User)> {
        let body = json!({ "username": username, "password": password });
        match Api::start_session(server, "/auth/login", body).await {
            Err(Error::Unauthorized) => Err(Error::Server {
                status: 401,
                code: "unauthorized".into(),
                message: "Wrong username or password".into(),
            }),
            r => r,
        }
    }

    /// Makes a fresh server's first account, an admin, and signs in.
    pub async fn setup(server: &str, username: &str, display_name: &str, password: &str) -> Result<(Api, User)> {
        let body = json!({ "username": username, "display_name": display_name, "password": password });
        Api::start_session(server, "/auth/setup", body).await
    }

    /// Whether a server still needs its first account.
    pub async fn setup_needed(server: &str) -> Result<bool> {
        let res = client()
            .get(format!("{}/api/auth/setup", normalize_server(server)))
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        let v: Value = read(res).await?;
        Ok(v["needed"].as_bool().unwrap_or(false))
    }

    /// Who an invite link is from and what it shares. `link` is the whole link or just its token.
    pub async fn preview_invite(server: &str, link: &str) -> Result<InvitePreview> {
        let res = client()
            .get(format!("{}/api/join/{}", normalize_server(server), invite_token(link)))
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        read(res).await
    }

    /// Makes an account with an invite link and signs in.
    pub async fn join(server: &str, link: &str, username: &str, display_name: &str, password: &str) -> Result<(Api, User)> {
        let body = json!({ "username": username, "display_name": display_name, "password": password });
        Api::start_session(server, &format!("/join/{}", invite_token(link)), body).await
    }

    async fn start_session(server: &str, path: &str, body: Value) -> Result<(Api, User)> {
        let base = normalize_server(server);
        let http = client();
        let res = http
            .post(format!("{base}/api{path}"))
            .json(&body)
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        let token = res
            .headers()
            .get_all(header::SET_COOKIE)
            .iter()
            .filter_map(|v| v.to_str().ok())
            .find_map(|c| c.strip_prefix(&format!("{SESSION_COOKIE}=")))
            .map(|c| c.split(';').next().unwrap_or_default().to_owned());
        let user: User = read(res).await?;
        let token = token.ok_or_else(|| Error::Offline("the server sent no session".into()))?;
        Ok((Api { http, base, token }, user))
    }

    /// A saved session, not yet checked.
    pub fn resume(base: String, token: String) -> Api {
        Api { http: client(), base, token }
    }

    /// `ws://` or `wss://` URL of the sync socket.
    pub fn ws_url(&self) -> String {
        let rest = self.base.split_once("://").map_or(self.base.as_str(), |(_, r)| r);
        let scheme = if self.base.starts_with("https://") { "wss" } else { "ws" };
        format!("{scheme}://{rest}/api/ws")
    }

    pub fn cookie(&self) -> String {
        format!("{SESSION_COOKIE}={}", self.token)
    }

    fn request(&self, method: Method, path: &str) -> reqwest::RequestBuilder {
        self.http
            .request(method, format!("{}/api{path}", self.base))
            .header(header::COOKIE, self.cookie())
    }

    async fn send<T: DeserializeOwned>(&self, method: Method, path: &str, body: Option<Value>) -> Result<T> {
        let mut req = self.request(method, path);
        if let Some(body) = body {
            req = req.json(&body);
        }
        let res = req.send().await.map_err(|e| Error::Offline(e.to_string()))?;
        read(res).await
    }

    async fn get<T: DeserializeOwned>(&self, path: &str) -> Result<T> {
        self.send(Method::GET, path, None).await
    }

    async fn post<T: DeserializeOwned>(&self, path: &str, body: Value) -> Result<T> {
        self.send(Method::POST, path, Some(body)).await
    }

    async fn patch(&self, path: &str, body: Value) -> Result<Value> {
        self.send(Method::PATCH, path, Some(body)).await
    }

    async fn delete(&self, path: &str) -> Result<Value> {
        self.send(Method::DELETE, path, None).await
    }

    pub async fn me(&self) -> Result<User> {
        self.get("/me").await
    }

    pub async fn logout(&self) -> Result<()> {
        self.post::<Value>("/auth/logout", json!({})).await.map(drop)
    }

    pub async fn tree(&self) -> Result<Tree> {
        self.get("/tree").await
    }

    /// The note types you can see.
    pub async fn types(&self) -> Result<Vec<NoteType>> {
        #[derive(Deserialize)]
        struct Reply {
            types: Vec<NoteType>,
        }
        Ok(self.get::<Reply>("/types").await?.types)
    }

    /// Makes a type; `body` is `{ id?, name, icon?, properties: [...] }`.
    pub async fn create_type(&self, body: Value) -> Result<NoteType> {
        self.post("/types", body).await
    }

    /// Changes a type; `properties`, when sent, is the whole ordered list.
    pub async fn update_type(&self, id: &str, patch: Value) -> Result<NoteType> {
        self.send(Method::PATCH, &format!("/types/{id}"), Some(patch)).await
    }

    pub async fn delete_type(&self, id: &str) -> Result<()> {
        self.delete(&format!("/types/{id}")).await.map(drop)
    }

    /// Your saved views.
    pub async fn views(&self) -> Result<Vec<SavedView>> {
        #[derive(Deserialize)]
        struct Reply {
            views: Vec<SavedView>,
        }
        Ok(self.get::<Reply>("/views").await?.views)
    }

    /// Runs a question without saving it.
    pub async fn run_query(&self, query: &ViewQuery, limit: i64, offset: i64) -> Result<ViewRun> {
        self.post("/query", json!({ "query": query, "limit": limit, "offset": offset })).await
    }

    /// Sets a note's type and values over REST; a moved board card is one of these. A `null` clears a value.
    pub async fn patch_props(&self, id: &str, body: Value) -> Result<Value> {
        self.send(Method::PATCH, &format!("/notes/{id}/props"), Some(body)).await
    }

    pub async fn create_view(&self, name: &str, query: &ViewQuery, layout: &ViewLayout) -> Result<SavedView> {
        self.post("/views", json!({ "name": name, "query": query, "layout": layout })).await
    }

    /// Changes a view; `patch` holds any of `name`, `query`, `layout`.
    pub async fn update_view(&self, id: &str, patch: Value) -> Result<SavedView> {
        self.send(Method::PATCH, &format!("/views/{id}"), Some(patch)).await
    }

    pub async fn delete_view(&self, id: &str) -> Result<()> {
        self.delete(&format!("/views/{id}")).await.map(drop)
    }

    /// Makes the starter types you lack (Book, Recipe, Plant).
    pub async fn starter_types(&self) -> Result<Vec<NoteType>> {
        #[derive(Deserialize)]
        struct Reply {
            types: Vec<NoteType>,
        }
        Ok(self.post::<Reply>("/types/starter", json!({})).await?.types)
    }

    /// What this device's copies lack, for the notes asked about: each `(id, base64 snapshot)`,
    /// plus the ids it didn't get to come back in `rest` to ask for again. `have` maps a note id
    /// to the base64 of the version vector its copy has ("" for a full snapshot).
    pub async fn note_snapshots(
        &self,
        have: &std::collections::BTreeMap<String, String>,
    ) -> Result<(Vec<(String, String)>, Vec<String>)> {
        let v: Value = self.post("/notes/snapshots", json!({ "have": have })).await?;
        let notes: Vec<(String, String)> = v["notes"]
            .as_array()
            .map(|a| {
                a.iter()
                    .filter_map(|n| Some((n["id"].as_str()?.to_owned(), n["data"].as_str()?.to_owned())))
                    .collect()
            })
            .unwrap_or_default();
        let rest: Vec<String> = v["rest"]
            .as_array()
            .map(|a| a.iter().filter_map(|r| r.as_str().map(str::to_owned)).collect())
            .unwrap_or_default();
        Ok((notes, rest))
    }

    pub async fn features(&self) -> Result<Features> {
        self.get("/features").await
    }

    pub async fn users(&self) -> Result<Vec<UserSummary>> {
        self.get("/users").await
    }

    pub async fn create_notebook(&self, name: &str, parent_id: Option<&str>) -> Result<String> {
        let v: Value = self.post("/notebooks", json!({ "name": name, "parent_id": parent_id })).await?;
        Ok(v["id"].as_str().unwrap_or_default().to_owned())
    }

    /// The notes whose link properties point at `id`, grouped by type and property.
    pub async fn relations(&self, id: &str) -> Result<Vec<RelationGroup>> {
        #[derive(Deserialize)]
        struct Reply {
            groups: Vec<RelationGroup>,
        }
        let r: Reply = self.get(&format!("/notes/{id}/relations")).await?;
        Ok(r.groups)
    }

    pub async fn set_pin(&self, id: &str, pinned: bool) -> Result<()> {
        self.send::<Value>(Method::PUT, &format!("/notes/{id}/pin"), Some(json!({ "pinned": pinned }))).await.map(drop)
    }

    /// The notes that link to this one with [[its title]], newest first; only the ones you can see.
    pub async fn backlinks(&self, note_id: &str) -> Result<Vec<Backlink>> {
        self.get(&format!("/notes/{note_id}/backlinks")).await
    }

    pub async fn tags(&self) -> Result<Vec<Tag>> {
        self.get("/tags").await
    }

    /// The notes holding a tag, newest first.
    pub async fn tag_notes(&self, tag: &str) -> Result<Vec<TagNote>> {
        self.get(&format!("/tags/{tag}/notes")).await
    }

    /// A note's saved versions, newest first.
    pub async fn history(&self, id: &str) -> Result<Vec<Version>> {
        self.get(&format!("/notes/{id}/history")).await
    }

    /// The text a note had at one version.
    pub async fn version_text(&self, id: &str, version: i64) -> Result<String> {
        let v: Value = self.get(&format!("/notes/{id}/history/{version}")).await?;
        Ok(v["text"].as_str().unwrap_or_default().to_owned())
    }

    pub async fn restore_version(&self, id: &str, version: i64) -> Result<()> {
        self.post::<Value>(&format!("/notes/{id}/history/{version}/restore"), json!({})).await.map(drop)
    }

    /// Sets (or with `None` clears) the type new notes in a notebook start with.
    pub async fn set_default_type(&self, id: &str, type_id: Option<&str>) -> Result<()> {
        self.patch(&format!("/notebooks/{id}"), json!({ "default_type_id": type_id })).await.map(drop)
    }

    pub async fn rename_notebook(&self, id: &str, name: &str) -> Result<()> {
        self.patch(&format!("/notebooks/{id}"), json!({ "name": name })).await.map(drop)
    }

    pub async fn move_notebook(&self, id: &str, parent_id: Option<&str>) -> Result<()> {
        self.patch(&format!("/notebooks/{id}"), json!({ "parent_id": parent_id })).await.map(drop)
    }

    pub async fn delete_notebook(&self, id: &str) -> Result<()> {
        self.delete(&format!("/notebooks/{id}")).await.map(drop)
    }

    /// A notebook as a zip of Markdown files.
    pub async fn export_notebook(&self, id: &str) -> Result<Vec<u8>> {
        let res = self
            .request(Method::GET, &format!("/notebooks/{id}/export"))
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        if !res.status().is_success() {
            return read::<Value>(res).await.map(|_| Vec::new());
        }
        res.bytes().await.map(|b| b.to_vec()).map_err(|e| Error::Offline(e.to_string()))
    }

    /// `id` is a client-made UUIDv7, so a note made offline keeps the same id.
    pub async fn create_note(&self, notebook_id: Option<&str>, id: Option<&str>) -> Result<String> {
        let v: Value = self.post("/notes", json!({ "id": id, "notebook_id": notebook_id })).await?;
        Ok(v["id"].as_str().unwrap_or_default().to_owned())
    }

    pub async fn move_note(&self, id: &str, notebook_id: Option<&str>) -> Result<()> {
        self.patch(&format!("/notes/{id}"), json!({ "notebook_id": notebook_id })).await.map(drop)
    }

    pub async fn delete_note(&self, id: &str) -> Result<()> {
        self.delete(&format!("/notes/{id}")).await.map(drop)
    }

    /// Permanently removes the note only if it's blank; the server refuses otherwise.
    pub async fn discard_note(&self, id: &str) -> Result<()> {
        self.delete(&format!("/notes/{id}?discard=true")).await.map(drop)
    }

    pub async fn trash(&self) -> Result<Vec<TrashItem>> {
        self.get("/trash").await
    }

    pub async fn restore(&self, kind: &str, id: &str) -> Result<()> {
        self.post::<Value>(&format!("/trash/{kind}/{id}/restore"), json!({})).await.map(drop)
    }

    pub async fn delete_forever(&self, kind: &str, id: &str) -> Result<()> {
        self.delete(&format!("/trash/{kind}/{id}")).await.map(drop)
    }

    pub async fn empty_trash(&self) -> Result<()> {
        self.delete("/trash").await.map(drop)
    }

    pub async fn search(&self, q: &str) -> Result<Vec<SearchResult>> {
        #[derive(Deserialize)]
        struct Results {
            results: Vec<SearchResult>,
        }
        let mut url = reqwest::Url::parse("http://x/search").expect("url");
        url.query_pairs_mut().append_pair("q", q);
        let path = format!("/search?{}", url.query().unwrap_or_default());
        Ok(self.get::<Results>(&path).await?.results)
    }

    /// Every task in the notes you can see.
    pub async fn tasks(&self) -> Result<Vec<TaskItem>> {
        #[derive(Deserialize)]
        struct Tasks {
            tasks: Vec<TaskItem>,
        }
        Ok(self.get::<Tasks>("/tasks").await?.tasks)
    }

    /// Ticks or unticks a task on its note's latest text; a 409 when that line changed since.
    /// Ticking a repeating task moves it to its next date instead, which comes back.
    pub async fn toggle_task(&self, t: &TaskItem, done: bool) -> Result<Option<String>> {
        self.tick(&t.note, t.line, &t.text, done).await
    }

    /// `toggle_task` by where the task is: its note, line and text. `today` is local, so a repeat
    /// moves past this computer's today.
    pub async fn tick(&self, note: &str, line: usize, text: &str, done: bool) -> Result<Option<String>> {
        let today = gtk::glib::DateTime::now_local().ok().and_then(|d| d.format("%Y-%m-%d").ok()).map(|s| s.to_string());
        let body = json!({ "note": note, "line": line, "text": text, "done": done, "today": today });
        let v: Value = self.post("/tasks/toggle", body).await?;
        Ok(v["next"].as_str().map(str::to_owned))
    }

    /// Adds a task to the end of your Inbox note, made the first time. Returns the Inbox's id.
    /// A time (`HH:MM`) or repeat needs a date.
    pub async fn add_task(&self, text: &str, due: Option<&str>, time: Option<&str>, repeat: Option<&str>) -> Result<String> {
        let v: Value = self.post("/tasks", json!({ "text": text, "due": due, "time": time, "repeat": repeat })).await?;
        Ok(v["note"].as_str().unwrap_or_default().to_owned())
    }

    /// Sends a task's reminder to you again in 10 minutes. The note doesn't change.
    pub async fn snooze(&self, note: &str, line: usize, text: &str) -> Result<()> {
        self.post::<Value>("/reminders/snooze", json!({ "note": note, "line": line, "text": text })).await.map(drop)
    }

    /// Tells the server this computer's time zone (an IANA name), which reminder times are in.
    pub async fn set_time_zone(&self, tz: &str) -> Result<()> {
        self.send::<Value>(Method::PUT, "/me/tz", Some(json!({ "tz": tz }))).await.map(drop)
    }

    /// Keeps a note's checkboxes out of Tasks, or lets them back in.
    pub async fn hide_tasks(&self, id: &str, hide: bool) -> Result<()> {
        self.patch(&format!("/notes/{id}"), json!({ "hide_tasks": hide })).await.map(drop)
    }

    /// `kind` is "note" or "notebook".
    pub async fn shares(&self, kind: &str, id: &str) -> Result<Vec<ShareInfo>> {
        self.get(&format!("/{kind}s/{id}/shares")).await
    }

    pub async fn share(&self, kind: &str, id: &str, username: &str, role: Role) -> Result<()> {
        let body = json!({ "resource_type": kind, "resource_id": id, "username": username, "role": role });
        self.post::<Value>("/shares", body).await.map(drop)
    }

    pub async fn set_share_role(&self, share_id: &str, role: Role) -> Result<()> {
        self.patch(&format!("/shares/{share_id}"), json!({ "role": role })).await.map(drop)
    }

    pub async fn unshare(&self, share_id: &str) -> Result<()> {
        self.delete(&format!("/shares/{share_id}")).await.map(drop)
    }

    /// Hides or shows something shared with you in your own Shared list.
    pub async fn hide_share(&self, share_id: &str, hidden: bool) -> Result<()> {
        self.patch(&format!("/shares/{share_id}"), json!({ "hidden": hidden })).await.map(drop)
    }

    pub async fn update_me(&self, display_name: &str) -> Result<User> {
        self.send(Method::PATCH, "/me", Some(json!({ "display_name": display_name }))).await
    }

    pub async fn change_password(&self, current: &str, new: &str) -> Result<()> {
        self.post::<Value>("/me/password", json!({ "current": current, "new": new })).await.map(drop)
    }

    pub async fn logout_others(&self) -> Result<()> {
        self.post::<Value>("/me/logout-others", json!({})).await.map(drop)
    }

    pub async fn api_keys(&self) -> Result<Vec<ApiKey>> {
        self.get("/me/keys").await
    }

    /// The new key's token, shown only this once.
    pub async fn create_api_key(&self, name: &str, scope: &str, notebook_id: Option<&str>) -> Result<String> {
        let v: Value = self.post("/me/keys", json!({ "name": name, "scope": scope, "notebook_id": notebook_id })).await?;
        Ok(v["token"].as_str().unwrap_or_default().to_owned())
    }

    pub async fn revoke_api_key(&self, id: &str) -> Result<()> {
        self.delete(&format!("/me/keys/{id}")).await.map(drop)
    }

    pub async fn admin_users(&self) -> Result<Vec<AdminUser>> {
        self.get("/admin/users").await
    }

    pub async fn admin_update_user(&self, id: &str, patch: Value) -> Result<()> {
        self.patch(&format!("/admin/users/{id}"), patch).await.map(drop)
    }

    pub async fn admin_reset_password(&self, id: &str, password: &str) -> Result<()> {
        self.post::<Value>(&format!("/admin/users/{id}/password"), json!({ "password": password })).await.map(drop)
    }

    /// An invite link's token and, when the server sets `GNOTES_INVITE_URL`, the full link; with `share`,
    /// joining also shares that ("note" or "notebook", id).
    pub async fn invite(&self, share: Option<(&str, &str)>, role: Role) -> Result<(String, Option<String>)> {
        let body = json!({ "resource_type": share.map(|s| s.0), "resource_id": share.map(|s| s.1), "role": role });
        let v: Value = self.post("/invites", body).await?;
        let url = v["url"].as_str().map(str::to_owned);
        Ok((v["token"].as_str().unwrap_or_default().to_owned(), url))
    }

    pub async fn invites(&self) -> Result<Vec<PendingInvite>> {
        self.get("/invites").await
    }

    pub async fn revoke_invite(&self, id: &str) -> Result<()> {
        self.delete(&format!("/invites/{id}")).await.map(drop)
    }

    pub async fn services(&self) -> Result<AllServices> {
        self.get("/admin/settings").await
    }

    /// `kind` is whisper, vision, summary or embed. Returns what the server kept.
    pub async fn save_service(&self, kind: &str, body: &ServiceInput) -> Result<ServiceSettings> {
        let mut v: Value = self.send(Method::PUT, &format!("/admin/settings/{kind}"), Some(json!(body))).await?;
        serde_json::from_value(v[kind].take()).map_err(|e| Error::Offline(e.to_string()))
    }

    pub async fn test_service(&self, kind: &str, body: &ServiceInput) -> Result<TestResult> {
        self.post(&format!("/admin/settings/{kind}/test"), json!(body)).await
    }

    /// Embeds every note again; how many.
    pub async fn reindex(&self) -> Result<u64> {
        let v: Value = self.post("/admin/semantic/reindex", json!({})).await?;
        Ok(v["notes"].as_u64().unwrap_or(0))
    }

    /// Markdown files or zips of them, as (file name, bytes); a zip becomes a notebook.
    pub async fn import(&self, notebook_id: Option<&str>, files: Vec<(String, Vec<u8>)>) -> Result<ImportResult> {
        let mut form = reqwest::multipart::Form::new();
        if let Some(nb) = notebook_id {
            form = form.text("notebook_id", nb.to_owned());
        }
        for (name, bytes) in files {
            form = form.part("file", reqwest::multipart::Part::bytes(bytes).file_name(name));
        }
        let res = self
            .request(Method::POST, "/import")
            .multipart(form)
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        if res.status() == StatusCode::PAYLOAD_TOO_LARGE {
            return Err(Error::Server { status: 413, code: "too_large".into(), message: "Imports can be up to 200 MB at a time".into() });
        }
        read(res).await
    }

    pub async fn summary(&self, note: &str) -> Result<NoteSummary> {
        self.get(&format!("/notes/{note}/summary")).await
    }

    pub async fn summarize(&self, note: &str) -> Result<NoteSummary> {
        self.post(&format!("/notes/{note}/summary"), json!({})).await
    }

    /// `text` improved by the summary chat model, with nothing of it lost; nothing saved.
    pub async fn tidy(&self, note: &str, text: &str) -> Result<String> {
        let v: Value = self.post(&format!("/notes/{note}/tidy"), json!({ "text": text })).await?;
        Ok(v["text"].as_str().unwrap_or_default().to_owned())
    }

    pub async fn edit_with_ai(&self, note: &str, instruction: &str, text: &str) -> Result<String> {
        let v: Value = self.post(&format!("/notes/{note}/edit"), json!({ "instruction": instruction, "text": text })).await?;
        Ok(v["text"].as_str().unwrap_or_default().to_owned())
    }

    /// Markdown for position `at` (UTF-16 code units, as the PWA counts) of `text`.
    pub async fn write_with_ai(&self, note: &str, prompt: &str, text: &str, at: usize) -> Result<String> {
        let v: Value = self.post(&format!("/notes/{note}/write"), json!({ "prompt": prompt, "text": text, "at": at })).await?;
        Ok(v["text"].as_str().unwrap_or_default().to_owned())
    }

    /// Whose editing session each Loro peer (by its number) was.
    pub async fn authors(&self, note: &str) -> Result<std::collections::HashMap<String, Author>> {
        let mut v: Value = self.get(&format!("/notes/{note}/authors")).await?;
        serde_json::from_value(v["peers"].take()).map_err(|e| Error::Offline(e.to_string()))
    }

    pub async fn photo_text(&self, attachment: &str) -> Result<String> {
        let v: Value = self.post(&format!("/attachments/{attachment}/text"), json!({})).await?;
        Ok(v["text"].as_str().unwrap_or_default().to_owned())
    }

    pub async fn transcribe(&self, attachment: &str) -> Result<String> {
        let v: Value = self.post(&format!("/attachments/{attachment}/transcribe"), json!({})).await?;
        Ok(v["text"].as_str().unwrap_or_default().to_owned())
    }

    /// Notes about what `q` means, even without its words. Empty when semantic search is off.
    pub async fn search_meaning(&self, q: &str) -> Result<Vec<SearchResult>> {
        #[derive(Deserialize)]
        struct Results {
            results: Vec<SearchResult>,
        }
        let mut url = reqwest::Url::parse("http://x/search/meaning").expect("url");
        url.query_pairs_mut().append_pair("q", q);
        let path = format!("/search/meaning?{}", url.query().unwrap_or_default());
        Ok(self.get::<Results>(&path).await?.results)
    }

    /// The next turn of an Ask conversation (`messages` ends with the new question). Each piece of
    /// the answer goes to `on` as it streams in.
    pub async fn ask(&self, messages: &[AskMessage], on: impl Fn(AskEvent)) -> Result<()> {
        let res = self
            .request(Method::POST, "/ask")
            .json(&json!({ "messages": messages }))
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        if !res.status().is_success() {
            return read::<Value>(res).await.map(drop);
        }
        let mut res = res;
        // Server-sent events: blocks of "event: <name>" and "data: <json>" lines, a blank line apart.
        let mut buffer = String::new();
        while let Some(chunk) = res.chunk().await.map_err(|e| Error::Offline(e.to_string()))? {
            buffer.push_str(&String::from_utf8_lossy(&chunk));
            while let Some(end) = buffer.find("\n\n") {
                let block: String = buffer.drain(..end + 2).collect();
                let field = |name: &str| {
                    block.lines().find_map(|l| l.strip_prefix(name)).map(|v| v.strip_prefix(' ').unwrap_or(v).to_owned())
                };
                let (Some(event), Some(data)) = (field("event:"), field("data:")) else { continue };
                let Ok(body) = serde_json::from_str::<Value>(&data) else { continue };
                let ev = match event.as_str() {
                    "sources" => serde_json::from_value(body).ok().map(AskEvent::Sources),
                    "delta" => body["text"].as_str().map(|t| AskEvent::Text(t.to_owned())),
                    "action" => serde_json::from_value(body).ok().map(AskEvent::Action),
                    "done" => serde_json::from_value(body).ok().map(AskEvent::Done),
                    "error" => Some(AskEvent::Error(body["message"].as_str().unwrap_or("Couldn't answer").to_owned())),
                    _ => None,
                };
                if let Some(ev) = ev {
                    let last = matches!(ev, AskEvent::Done(_) | AskEvent::Error(_));
                    on(ev);
                    if last {
                        return Ok(());
                    }
                }
            }
        }
        on(AskEvent::Error("The answer stopped partway".into()));
        Ok(())
    }

    /// What Scribe may do with your notes; the server's answer, with the new level.
    pub async fn set_scribe_access(&self, access: &str) -> Result<User> {
        self.send(Method::PATCH, "/me/scribe", Some(json!({ "access": access }))).await
    }

    /// Picks the notebook Today uses; None goes back to the default. The server's answer is the user.
    pub async fn set_daily_notebook(&self, notebook_id: Option<&str>) -> Result<User> {
        self.send(Method::PATCH, "/me/daily", Some(json!({ "notebook_id": notebook_id }))).await
    }

    /// Takes one of Scribe's changes back (an `action` event's data).
    pub async fn undo_ask_action(&self, action: &AskAction) -> Result<()> {
        self.post::<Value>("/ask/undo", json!({ "action": action })).await.map(drop)
    }

    pub async fn attachment(&self, id: &str) -> Result<Vec<u8>> {
        let res = self
            .request(Method::GET, &format!("/attachments/{id}"))
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        if !res.status().is_success() {
            return read::<Value>(res).await.map(|_| Vec::new());
        }
        res.bytes().await.map(|b| b.to_vec()).map_err(|e| Error::Offline(e.to_string()))
    }

    pub async fn attachment_meta(&self, id: &str) -> Result<AttachmentMeta> {
        self.get(&format!("/attachments/{id}/meta")).await
    }

    pub async fn upload(&self, note_id: &str, filename: &str, mime: &str, bytes: Vec<u8>) -> Result<AttachmentMeta> {
        let part = reqwest::multipart::Part::bytes(bytes)
            .file_name(filename.to_owned())
            .mime_str(mime)
            .map_err(|e| Error::Offline(e.to_string()))?;
        let form = reqwest::multipart::Form::new().text("note_id", note_id.to_owned()).part("file", part);
        let res = self
            .request(Method::POST, "/attachments")
            .multipart(form)
            .send()
            .await
            .map_err(|e| Error::Offline(e.to_string()))?;
        read(res).await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_unreachable_server_is_said_without_the_networks_words() {
        let e = Error::Offline("error sending request for url (http://127.0.0.1:9/api/me)".into());
        assert_eq!(e.to_string(), "Couldn't reach the server");
        assert!(e.is_offline());
    }
}
