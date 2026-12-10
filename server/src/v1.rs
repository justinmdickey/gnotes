//! The agent API, /api/v1: what an agent or script needs to find, read and write notes as a user,
//! with an API key (api_keys.rs). Its shapes are a contract, documented in docs/API.md and kept
//! apart from the app's own routes so those can change freely. Add to it; don't change what's here.
//!
//! Every handler takes a `KeyUser`, which also stops read-only keys from writing. Access is the
//! key's user's, checked the same way as in the app (tree.rs, perms.rs).

use axum::{
    Json, Router,
    extract::{DefaultBodyLimit, FromRequest, FromRequestParts, Multipart, Path, Request, State},
    http::request::Parts,
    routing::{get, patch, post},
};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use time::{OffsetDateTime, format_description::well_known::Rfc3339};
use uuid::Uuid;

use crate::{
    AppState,
    api_keys::{KeyUser, Scope},
    attachments::{clean_filename, store_file},
    error::{ApiResult, AppError},
    perms::{Role, note_role},
    rooms::{ByKey, read_text, write_doc_by, write_text_by},
    search::{SearchResult, by_words},
    semantic::by_meaning,
    tasks,
    tree::{add_note, add_notebook, change_notebook, load_tree, move_note, trash_note},
    util::{double_option, new_id, parse_id},
};

/// The most text one note may hold through the API, in bytes.
const MAX_TEXT: usize = 1_000_000;
const DEFAULT_LIMIT: usize = 100;
const MAX_LIMIT: usize = 1000;
const MAX_SEARCH: usize = 50;
/// How many hits a notebook-limited key's search looks through before dropping those outside.
const SCOPED_SEARCH: usize = 500;

pub fn router() -> Router<AppState> {
    Router::new()
        .route("/me", get(me))
        .route("/notebooks", get(list_notebooks).post(create_notebook))
        .route("/notebooks/{id}", patch(update_notebook))
        .route("/types", get(list_types).post(create_type))
        .route("/types/{id}", patch(update_type).delete(delete_type))
        .route("/views", get(list_views))
        .route("/views/{id}/notes", get(view_notes))
        .route("/notes", get(list_notes).post(create_note))
        .route("/notes/{id}", get(get_note).patch(update_note).delete(delete_note))
        .route("/notes/{id}/append", post(append))
        .route("/notes/{id}/props", patch(set_props))
        .route("/notes/{id}/relations", get(relations))
        .route(
            "/notes/{id}/attachments",
            post(attach_file).layer(DefaultBodyLimit::max(crate::attachments::MAX_UPLOAD + 64 * 1024)),
        )
        .route("/search", get(search))
        .route("/tasks", get(list_tasks).post(add_task))
        .fallback(|| async { AppError::BadRequest("No such endpoint; see docs/API.md".into()) })
}

// Request bodies and queries that don't parse answer 400 with what was wrong, not axum's plain text.

pub struct Body<T>(T);

impl<T: DeserializeOwned, S: Send + Sync> FromRequest<S> for Body<T> {
    type Rejection = AppError;

    async fn from_request(req: Request, state: &S) -> Result<Self, AppError> {
        match Json::<T>::from_request(req, state).await {
            Ok(Json(v)) => Ok(Body(v)),
            Err(e) => Err(AppError::BadRequest(e.body_text())),
        }
    }
}

pub struct Query<T>(T);

impl<T: DeserializeOwned, S: Send + Sync> FromRequestParts<S> for Query<T> {
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, state: &S) -> Result<Self, AppError> {
        match axum::extract::Query::<T>::from_request_parts(parts, state).await {
            Ok(axum::extract::Query(v)) => Ok(Query(v)),
            Err(e) => Err(AppError::BadRequest(e.body_text())),
        }
    }
}

/// Milliseconds since 1970 as an RFC 3339 time in UTC, e.g. `2026-10-06T14:03:51.123Z`.
fn timestamp(ms: i64) -> String {
    OffsetDateTime::from_unix_timestamp_nanos(ms as i128 * 1_000_000)
        .ok()
        .and_then(|t| t.format(&Rfc3339).ok())
        .unwrap_or_default()
}

fn note_id(id: &str) -> ApiResult<Uuid> {
    id.parse().map_err(|_| AppError::NotFound)
}

fn check_text(text: &str) -> ApiResult<()> {
    if text.len() > MAX_TEXT {
        return Err(AppError::BadRequest(format!("Notes hold at most {MAX_TEXT} bytes of text")));
    }
    Ok(())
}

#[derive(Serialize)]
struct Me {
    user: UserInfo,
    key: KeyInfo,
}

#[derive(Serialize)]
struct UserInfo {
    id: String,
    username: String,
    display_name: String,
    /// The notebook Today uses; `null` when unset or outside the key's notebooks.
    daily_notebook_id: Option<String>,
}

#[derive(Serialize)]
struct KeyInfo {
    name: String,
    /// `read`, `add` (also makes notes and adds to the end of them, never edits) or `write`.
    scope: Scope,
    /// The notebook, and the ones inside it, the key is limited to; `null` for all notes.
    notebook_id: Option<String>,
}

/// `GET /v1/me`: who the key acts as, and what it may do.
async fn me(key: KeyUser) -> Json<Me> {
    let daily = key.user.daily_notebook_id.clone().filter(|id| key.allows_notebook(Some(id)));
    Json(Me {
        user: UserInfo { id: key.user.id, username: key.user.username, display_name: key.user.display_name, daily_notebook_id: daily },
        key: KeyInfo { name: key.key_name, scope: key.scope, notebook_id: key.notebook_id },
    })
}

#[derive(Serialize)]
struct Notebook {
    id: String,
    /// `null` at the top level, or when the parent isn't visible to you.
    parent_id: Option<String>,
    name: String,
    /// The owner's display name.
    owner: String,
    /// `owner`, `editor` or `viewer`.
    role: Role,
    updated_at: String,
}

/// `GET /v1/notebooks`: every notebook you can see, yours and shared with you, A–Z.
async fn list_notebooks(State(state): State<AppState>, key: KeyUser) -> ApiResult<Json<Vec<Notebook>>> {
    let tree = load_tree(&state, &key.user).await?;
    let visible: Vec<_> = tree.notebooks.iter().filter(|nb| key.allows_notebook(Some(&nb.id))).collect();
    let ids: std::collections::HashSet<&str> = visible.iter().map(|nb| nb.id.as_str()).collect();
    let notebooks = visible
        .into_iter()
        .map(|nb| Notebook {
            id: nb.id.clone(),
            parent_id: nb.parent_id.clone().filter(|p| ids.contains(p.as_str())),
            name: nb.name.clone(),
            owner: nb.owner.clone(),
            role: nb.role,
            updated_at: timestamp(nb.updated_at),
        })
        .collect();
    Ok(Json(notebooks))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewNotebook {
    name: String,
    #[serde(default)]
    parent_id: Option<String>,
}

/// `POST /v1/notebooks`: makes a notebook, at the top level or inside `parent_id`.
async fn create_notebook(State(state): State<AppState>, key: KeyUser, Body(body): Body<NewNotebook>) -> ApiResult<Json<Notebook>> {
    key.require_full()?;
    // A limited key makes notebooks inside its own; with no parent given, directly in it.
    let parent = body.parent_id.as_deref().or(key.notebook_id.as_deref());
    if key.notebooks.is_some() {
        key.check_notebook(parent)?;
    }
    let id = add_notebook(&state, &key.user.id, &body.name, parent).await?;
    load_notebook(&state, &key.user, &id).await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NotebookPatch {
    name: Option<String>,
    /// Moves the notebook into this one; `null` moves it to the top level.
    #[serde(default, deserialize_with = "double_option")]
    parent_id: Option<Option<String>>,
    /// The type new notes here start with: one of your live types, or `null` for none. Owner only.
    #[serde(default, deserialize_with = "double_option")]
    default_type_id: Option<Option<String>>,
}

/// `PATCH /v1/notebooks/:id`: renames a notebook, moves it, sets its default type, or any of these.
async fn update_notebook(
    State(state): State<AppState>,
    key: KeyUser,
    Path(id): Path<String>,
    Body(body): Body<NotebookPatch>,
) -> ApiResult<Json<Notebook>> {
    key.require_full()?;
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    key.check_notebook(Some(&id))?;
    if let Some(target) = &body.parent_id {
        key.check_notebook(target.as_deref())?;
    }
    if body.name.is_none() && body.parent_id.is_none() && body.default_type_id.is_none() {
        return Err(AppError::BadRequest("Send name, parent_id, default_type_id or a mix".into()));
    }
    if let Some(default) = &body.default_type_id {
        crate::tree::set_default_type(&state, &key.user.id, &id, default.as_deref()).await?;
    }
    if body.name.is_some() || body.parent_id.is_some() {
        change_notebook(&state, &key.user.id, &id, body.name.as_deref(), body.parent_id.as_ref().map(|p| p.as_deref())).await?;
    }
    load_notebook(&state, &key.user, &id).await
}

/// One notebook as the lists show it.
async fn load_notebook(state: &AppState, user: &crate::auth::User, id: &str) -> ApiResult<Json<Notebook>> {
    let tree = load_tree(state, user).await?;
    let nb = tree.notebooks.iter().find(|nb| nb.id == id).ok_or(AppError::NotFound)?;
    Ok(Json(Notebook {
        id: id.to_owned(),
        parent_id: nb.parent_id.clone().filter(|p| tree.notebooks.iter().any(|x| &x.id == p)),
        name: nb.name.clone(),
        owner: nb.owner.clone(),
        role: nb.role,
        updated_at: timestamp(nb.updated_at),
    }))
}

/// A note without its text, as lists show it.
#[derive(Serialize)]
struct NoteSummary {
    id: String,
    /// `null` for a note at the top level, or when its notebook isn't visible to you.
    notebook_id: Option<String>,
    /// The first line of the text, without Markdown marks.
    title: String,
    /// The line after the title.
    preview: String,
    owner: String,
    role: Role,
    updated_at: String,
    /// Pinned to the top of every list it appears in.
    pinned: bool,
    /// The note's type, when it has one (see `GET /v1/types`); else `null`.
    type_id: Option<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NotesQuery {
    /// Only the notes directly in this notebook.
    notebook_id: Option<String>,
    /// Only the notes of this type.
    type_id: Option<String>,
    limit: Option<usize>,
}

/// A type as the agent API lists it.
#[derive(Serialize)]
struct TypeInfo {
    id: String,
    owner: String,
    name: String,
    icon: String,
    updated_at: String,
    deleted: bool,
    note_count: i64,
    properties: Vec<crate::types::Property>,
    removed_properties: Vec<serde_json::Value>,
}

fn type_info(s: crate::types::Seen) -> TypeInfo {
    TypeInfo {
        id: s.row.id.clone(),
        owner: s.owner,
        name: s.row.name.clone(),
        icon: s.row.icon.clone(),
        updated_at: timestamp(s.row.updated_at),
        deleted: s.row.deleted_at.is_some(),
        note_count: s.count,
        properties: s.row.live().cloned().collect(),
        removed_properties: s.row.properties.iter().filter(|p| p.removed).map(|p| serde_json::json!({ "id": p.id, "name": p.name, "kind": p.kind })).collect(),
    }
}

/// `GET /v1/types`: the note types you can see, with their properties. A key limited to a notebook
/// sees only the types in use on notes inside it.
async fn list_types(State(state): State<AppState>, key: KeyUser) -> ApiResult<Json<Vec<TypeInfo>>> {
    let seen = crate::types::visible_types(&state, &key.user).await?;
    let in_use: Option<std::collections::HashSet<String>> = if key.notebooks.is_some() {
        let tree = load_tree(&state, &key.user).await?;
        Some(tree.notes.iter().filter(|n| key.allows_notebook(n.notebook_id.as_deref())).filter_map(|n| n.type_id.clone()).collect())
    } else {
        None
    };
    Ok(Json(seen.into_iter().filter(|s| in_use.as_ref().is_none_or(|ids| ids.contains(&s.row.id))).map(type_info).collect()))
}

/// Types belong to the whole account, so only a full key with no notebook limit may change them.
fn types_key(key: &KeyUser) -> ApiResult<()> {
    key.require_full()?;
    if key.notebooks.is_some() {
        return Err(AppError::NotAllowed("Types belong to the whole account; use a key without a notebook limit".into()));
    }
    Ok(())
}

async fn one_type(state: &AppState, key: &KeyUser, id: &str) -> ApiResult<Json<TypeInfo>> {
    let seen = crate::types::visible_types(state, &key.user).await?;
    Ok(Json(type_info(seen.into_iter().find(|s| s.row.id == id).ok_or(AppError::NotFound)?)))
}

/// `POST /v1/types`: makes a type. The same body and checks as the app's.
async fn create_type(State(state): State<AppState>, key: KeyUser, Body(body): Body<crate::types::NewType>) -> ApiResult<Json<TypeInfo>> {
    types_key(&key)?;
    let made = crate::types::create_for(&state, &key.user, body).await?;
    one_type(&state, &key, made["id"].as_str().unwrap_or_default()).await
}

/// `PATCH /v1/types/:id`: renames a type, changes its icon, or edits its properties.
async fn update_type(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>, Body(body): Body<crate::types::TypePatch>) -> ApiResult<Json<TypeInfo>> {
    types_key(&key)?;
    let made = crate::types::update_for(&state, &key.user, &id, body).await?;
    one_type(&state, &key, made["id"].as_str().unwrap_or_default()).await
}

/// `DELETE /v1/types/:id`: removes a type. Notes keep their values.
async fn delete_type(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>) -> ApiResult<Json<serde_json::Value>> {
    types_key(&key)?;
    crate::types::delete_for(&state, &key.user, &id).await?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

/// `PATCH /v1/notes/:id/props`: sets a note's type and values and nothing else; the same body as
/// `type` and `properties` on `PATCH /v1/notes/:id`. Reads back `{ type_id, props, version }`.
async fn set_props(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>, Body(body): Body<crate::types::PropsBody>) -> ApiResult<Json<serde_json::Value>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    key.check_note(&state, &id).await?;
    key.require_full()?;
    Ok(Json(crate::types::patch_note_for(&state, &key.user, &id, body, Some(&by(&key))).await?))
}

/// `GET /v1/views`: your saved views with how many notes each holds, inside the key's notebook limit.
async fn list_views(State(state): State<AppState>, key: KeyUser) -> ApiResult<Json<serde_json::Value>> {
    let mut out = Vec::new();
    for v in crate::views::list_of(&state, &key.user.id).await? {
        let count = crate::views::run(&state, &key.user, key.notebooks.as_ref(), &v.query, true, 0, 0).await.ok().map(|r| r.total);
        out.push(serde_json::json!({ "id": v.id, "name": v.name, "query": v.query, "layout": v.layout, "updated_at": timestamp(v.updated_at), "count": count }));
    }
    Ok(Json(serde_json::json!({ "views": out })))
}

#[derive(Deserialize)]
struct ViewPaging {
    limit: Option<i64>,
    offset: Option<i64>,
}

/// `GET /v1/views/{id}/notes`: runs a saved view of yours.
async fn view_notes(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>, Query(p): Query<ViewPaging>) -> ApiResult<Json<serde_json::Value>> {
    let v = crate::views::one(&state, &key.user.id, &id).await?;
    let run = crate::views::run(&state, &key.user, key.notebooks.as_ref(), &v.query, true, p.limit.unwrap_or(200), p.offset.unwrap_or(0)).await?;
    let mut out = serde_json::to_value(&run).map_err(|e| AppError::Internal(e.into()))?;
    for row in out["rows"].as_array_mut().into_iter().flatten() {
        let ms = row["updated_at"].as_i64().unwrap_or(0);
        row["updated_at"] = serde_json::json!(timestamp(ms));
    }
    Ok(Json(out))
}

/// `GET /v1/notes`: notes you can see, most recently changed first.
async fn list_notes(State(state): State<AppState>, key: KeyUser, Query(q): Query<NotesQuery>) -> ApiResult<Json<Vec<NoteSummary>>> {
    let limit = q.limit.unwrap_or(DEFAULT_LIMIT).clamp(1, MAX_LIMIT);
    if q.notebook_id.is_some() {
        key.check_notebook(q.notebook_id.as_deref())?;
    }
    let tree = load_tree(&state, &key.user).await?;
    let notes = tree
        .notes
        .iter()
        .filter(|n| key.allows_notebook(n.notebook_id.as_deref()))
        .filter(|n| q.notebook_id.is_none() || n.notebook_id == q.notebook_id)
        .filter(|n| q.type_id.is_none() || n.type_id == q.type_id)
        .take(limit)
        .map(|n| NoteSummary {
            id: n.id.clone(),
            notebook_id: n.notebook_id.clone().filter(|nb| tree.notebooks.iter().any(|x| &x.id == nb)),
            title: n.title.clone(),
            preview: n.preview.clone(),
            owner: n.owner.clone(),
            role: n.role,
            updated_at: timestamp(n.updated_at),
            pinned: n.pinned,
            type_id: n.type_id.clone(),
        })
        .collect();
    Ok(Json(notes))
}

/// A note with its Markdown text.
#[derive(Serialize)]
struct Note {
    id: String,
    notebook_id: Option<String>,
    title: String,
    owner: String,
    role: Role,
    updated_at: String,
    /// Pinned to the top of every list it appears in.
    pinned: bool,
    /// The note's type as `{ id, name, icon }`, or `null` for a plain note.
    r#type: serde_json::Value,
    /// Every property of that type, in order, as `{ id, name, kind, value }` (a choice's value is
    /// its label, with `option_id`); `value` is `null` when empty. `[]` for a plain note.
    properties: Vec<serde_json::Value>,
    /// The text as of this read. Send it back with a change to merge with edits made since.
    version: String,
    text: String,
}

/// The note as `user` sees it now; not found when they can't see it.
async fn load_note(state: &AppState, user: &str, id: &str) -> ApiResult<Note> {
    let role = note_role(&state.db, user, id).await?.ok_or(AppError::NotFound)?;
    let (notebook_id, title, owner, updated_at, pinned): (Option<String>, String, String, i64, bool) = sqlx::query_as(
        "SELECT n.notebook_id, n.title, u.display_name, n.updated_at, n.pinned FROM notes n JOIN users u ON u.id = n.owner_id WHERE n.id = ?",
    )
    .bind(id)
    .fetch_one(&state.db)
    .await?;
    // A notebook the user can't see stays hidden, as in the lists.
    let notebook_id = match notebook_id {
        Some(nb) if crate::perms::notebook_role(&state.db, user, &nb).await?.is_some() => Some(nb),
        _ => None,
    };
    let text = read_text(state, note_id(id)?).await?;
    let (r#type, properties) = crate::types::note_view(state, user, id).await?;
    Ok(Note { id: id.to_owned(), notebook_id, title, owner, role, updated_at: timestamp(updated_at), pinned, r#type, properties, version: text.version, text: text.text })
}

async fn require_editor(state: &AppState, user: &str, id: &str) -> ApiResult<()> {
    match note_role(&state.db, user, id).await? {
        None => Err(AppError::NotFound),
        Some(r) if r < Role::Editor => Err(AppError::NotAllowed("You can only view this note".into())),
        Some(_) => Ok(()),
    }
}

/// `GET /v1/notes/:id`: a note and its text.
async fn get_note(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>) -> ApiResult<Json<Note>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    key.check_note(&state, &id).await?;
    Ok(Json(load_note(&state, &key.user.id, &id).await?))
}

/// `GET /v1/notes/:id/relations`: notes whose link properties point at this one.
async fn relations(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>) -> ApiResult<Json<serde_json::Value>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    key.check_note(&state, &id).await?;
    note_role(&state.db, &key.user.id, &id).await?.ok_or(AppError::NotFound)?;
    let groups = crate::types::relations(&state, &key.user.id, &id, |ms| serde_json::Value::String(timestamp(ms))).await?;
    Ok(Json(groups))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewNote {
    #[serde(default)]
    notebook_id: Option<String>,
    #[serde(default)]
    text: String,
    /// A type's id or name, for the note's owner's types.
    r#type: Option<String>,
    /// Values by property name or id, for that type.
    properties: Option<serde_json::Map<String, serde_json::Value>>,
}

/// `POST /v1/notes`: makes a note, at the top level or in `notebook_id`, with `text`, a `type`
/// and `properties`.
async fn create_note(State(state): State<AppState>, key: KeyUser, Body(body): Body<NewNote>) -> ApiResult<Json<Note>> {
    check_text(&body.text)?;
    // A limited key makes notes in its notebook, by default and only.
    let notebook = body.notebook_id.as_deref().or(key.notebook_id.as_deref());
    if key.notebooks.is_some() {
        key.check_notebook(notebook)?;
    }
    let id = new_id();
    add_note(&state, &key.user.id, &id, notebook).await?;
    // No `type` asked for: the notebook's default type, when it has one this writer may use.
    let default: Option<String> = if body.r#type.is_none() {
        sqlx::query_scalar(
            "SELECT t.id FROM notes n JOIN notebooks nb ON nb.id = n.notebook_id
             JOIN note_types t ON t.id = nb.default_type_id AND t.owner_id = nb.owner_id AND t.deleted_at IS NULL WHERE n.id = ?",
        )
        .bind(&id)
        .fetch_optional(&state.db)
        .await?
    } else {
        None
    };
    let prepared = match &default {
        Some(t) => match crate::types::prepare(&state, &key.user, &id, Some(Some(t.as_str())), body.properties.as_ref()).await {
            Ok(w) => Ok(w),
            Err(_) => crate::types::prepare(&state, &key.user, &id, None, body.properties.as_ref()).await,
        },
        None => crate::types::prepare(&state, &key.user, &id, body.r#type.as_deref().map(Some), body.properties.as_ref()).await,
    };
    let writes = match prepared {
        Ok(w) => w,
        Err(e) => {
            // Nothing was written to the new note yet, so a refused request leaves no note behind.
            let _ = sqlx::query("DELETE FROM notes WHERE id = ?").bind(&id).execute(&state.db).await;
            state.hub.tree_changed();
            return Err(e);
        }
    };
    if !body.text.is_empty() || !writes.is_empty() {
        let text = body.text;
        write_doc_by(&state, note_id(&id)?, &key.user.id, Some(&by(&key)), None, |_, map| {
            writes.apply(map)?;
            Ok((!text.is_empty()).then_some(text))
        })
        .await?;
    }
    Ok(Json(load_note(&state, &key.user.id, &id).await?))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NotePatch {
    /// The note's whole new text.
    text: Option<String>,
    /// The `version` the text was based on. With it, edits made since are kept; without it, `text`
    /// replaces whatever the note holds now.
    version: Option<String>,
    /// Moves the note into this notebook; `null` moves it to the top level.
    #[serde(default, deserialize_with = "double_option")]
    notebook_id: Option<Option<String>>,
    /// Sets the note's type by id or name; `null` removes it. Values stay in the note.
    #[serde(default, deserialize_with = "double_option")]
    r#type: Option<Option<String>>,
    /// Sets values by property name or id; `null` clears one.
    properties: Option<serde_json::Map<String, serde_json::Value>>,
}

/// `PATCH /v1/notes/:id`: changes a note's text, type or properties, moves it, or any of these.
async fn update_note(
    State(state): State<AppState>,
    key: KeyUser,
    Path(id): Path<String>,
    Body(body): Body<NotePatch>,
) -> ApiResult<Json<Note>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    key.check_note(&state, &id).await?;
    if let Some(target) = &body.notebook_id {
        key.check_notebook(target.as_deref())?;
    }
    key.require_full()?;
    if body.text.is_none() && body.notebook_id.is_none() && body.r#type.is_none() && body.properties.is_none() {
        return Err(AppError::BadRequest("Send text, notebook_id, type or properties".into()));
    }
    if body.version.is_some() && body.text.is_none() {
        return Err(AppError::BadRequest("version goes with text".into()));
    }
    require_editor(&state, &key.user.id, &id).await?;
    let writes = crate::types::prepare(&state, &key.user, &id, body.r#type.as_ref().map(|t| t.as_deref()), body.properties.as_ref()).await?;
    if let Some(text) = &body.text {
        check_text(text)?;
    }
    if body.text.is_some() || !writes.is_empty() {
        let text = body.text;
        write_doc_by(&state, note_id(&id)?, &key.user.id, Some(&by(&key)), body.version.as_deref(), |_, map| {
            writes.apply(map)?;
            Ok(text)
        })
        .await?;
    }
    if let Some(target) = body.notebook_id {
        move_note(&state, &key.user.id, &id, target.as_deref()).await?;
    }
    Ok(Json(load_note(&state, &key.user.id, &id).await?))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Append {
    text: String,
}

/// `POST /v1/notes/:id/append`: adds `text` at the end of the note, after a blank line. Nothing is
/// overwritten, so it needs no version: good for logs and journals.
async fn append(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>, Body(body): Body<Append>) -> ApiResult<Json<Note>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    if body.text.trim().is_empty() {
        return Err(AppError::BadRequest("Send some text to append".into()));
    }
    key.check_note(&state, &id).await?;
    require_editor(&state, &key.user.id, &id).await?;
    let mut too_long = false;
    write_text_by(&state, note_id(&id)?, &key.user.id, Some(&by(&key)), None, |current| {
        let gap = if current.is_empty() || current.ends_with("\n\n") {
            ""
        } else if current.ends_with('\n') {
            "\n"
        } else {
            "\n\n"
        };
        let text = format!("{current}{gap}{}", body.text);
        too_long = text.len() > MAX_TEXT;
        if too_long { current.to_owned() } else { text }
    })
    .await?;
    if too_long {
        return Err(AppError::BadRequest(format!("Notes hold at most {MAX_TEXT} bytes of text")));
    }
    Ok(Json(load_note(&state, &key.user.id, &id).await?))
}

#[derive(Serialize)]
struct Attached {
    id: String,
    filename: String,
    /// The Markdown to put in the note: `[filename](att:id)`.
    markdown: String,
}

/// `POST /v1/notes/:id/attachments`: attaches a file (multipart `file`) to a note and answers its
/// id, file name and the Markdown link for it. Any file type is allowed, up to 50 MB.
async fn attach_file(
    State(state): State<AppState>,
    key: KeyUser,
    Path(id): Path<String>,
    mut form: Multipart,
) -> ApiResult<Json<Attached>> {
    let bad = |m: &str| AppError::BadRequest(m.into());
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    key.check_note(&state, &id).await?;
    require_editor(&state, &key.user.id, &id).await?;
    let mut file = None;
    while let Some(field) = form.next_field().await.map_err(|e| bad(&e.body_text()))? {
        if field.name() != Some("file") {
            continue;
        }
        let mime = field
            .content_type()
            .unwrap_or("application/octet-stream")
            .split(';')
            .next()
            .unwrap_or_default()
            .trim()
            .to_ascii_lowercase();
        let filename = clean_filename(field.file_name().unwrap_or(""));
        let bytes = field.bytes().await.map_err(|e| bad(&e.body_text()))?.to_vec();
        file = Some((mime, filename, bytes));
    }
    let (mime, filename, bytes) = file.ok_or_else(|| bad("Send the file as a multipart field named file"))?;
    let att = store_file(&state, &id, &key.user.id, &mime, &filename, &bytes).await?;
    crate::attachments::maybe_extract(&state, &att, &bytes);
    let markdown = format!("[{}](att:{})", att.filename, att.id);
    Ok(Json(Attached { id: att.id, filename: att.filename, markdown }))
}

/// `DELETE /v1/notes/:id`: moves a note you own to the trash, where it can be restored for 30 days.
async fn delete_note(State(state): State<AppState>, key: KeyUser, Path(id): Path<String>) -> ApiResult<Json<serde_json::Value>> {
    key.require_full()?;
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    key.check_note(&state, &id).await?;
    trash_note(&state, &key.user.id, &id).await?;
    Ok(Json(serde_json::json!({ "ok": true })))
}

#[derive(Deserialize, Default, PartialEq)]
#[serde(rename_all = "lowercase")]
enum Mode {
    /// Notes with every word, as prefixes.
    #[default]
    Words,
    /// Notes about what the query means, even without its words. Needs semantic search set up.
    Meaning,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct SearchQuery {
    q: String,
    #[serde(default)]
    mode: Mode,
    limit: Option<usize>,
}

#[derive(Serialize)]
struct Hit {
    id: String,
    title: String,
    /// Text around the match; for `words`, the matched words are wrapped in `**`.
    snippet: String,
}

/// `GET /v1/search?q=`: notes you can see that match, best first.
async fn search(State(state): State<AppState>, key: KeyUser, Query(q): Query<SearchQuery>) -> ApiResult<Json<Vec<Hit>>> {
    let limit = q.limit.unwrap_or(20).clamp(1, MAX_SEARCH);
    // A limited key asks for more than `limit` and drops what's outside its notebook, so its
    // best hits aren't crowded out by notes it may not see.
    let ask = if key.notebooks.is_some() { SCOPED_SEARCH } else { limit };
    let mut found: Vec<SearchResult> = match q.mode {
        Mode::Words => by_words(&state, &key.user.id, &q.q, ask as i64).await?,
        Mode::Meaning => by_meaning(&state, &key.user.id, &q.q, ask)
            .await?
            .ok_or_else(|| AppError::Conflict("Search by meaning isn't set up on this server".into()))?,
    };
    if key.notebooks.is_some() {
        let mut kept = Vec::new();
        for r in found {
            if key.check_note(&state, &r.note).await.is_ok() {
                kept.push(r);
            }
        }
        kept.truncate(limit);
        found = kept;
    }
    let hits = found
        .into_iter()
        .map(|r| Hit {
            id: r.note,
            title: r.title,
            snippet: r.snippet.into_iter().map(|s| if s.hit { format!("**{}**", s.text) } else { s.text }).collect(),
        })
        .collect();
    Ok(Json(hits))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct TasksQuery {
    done: Option<bool>,
    due_before: Option<String>,
}

#[derive(Serialize)]
struct Task {
    /// The note it's in.
    note_id: String,
    note_title: String,
    notebook_id: Option<String>,
    /// 0-based line in the note's text.
    line: i64,
    text: String,
    done: bool,
    /// `YYYY-MM-DD`, from an `@YYYY-MM-DD` in the line.
    due: Option<String>,
    /// `HH:MM`, 24-hour, from a time after the date: a reminder then, in the reader's own time zone.
    time: Option<String>,
    /// `day`, `weekday`, `week` or `month`, from `every …` after the date or time.
    repeat: Option<String>,
    /// The column, for a card on a kanban board.
    column: Option<String>,
}

/// `GET /v1/tasks?done=&due_before=`: checkbox lines in every note you can see, by due date.
async fn list_tasks(State(state): State<AppState>, key: KeyUser, Query(q): Query<TasksQuery>) -> ApiResult<Json<Vec<Task>>> {
    if let Some(d) = &q.due_before
        && !tasks::is_date(d)
    {
        return Err(AppError::BadRequest("due_before is a date like 2026-10-20".into()));
    }
    let found = tasks::visible(&state, &key.user.id, q.done, q.due_before.as_deref()).await?;
    Ok(Json(
        found
            .into_iter()
            .filter(|t| key.allows_notebook(t.notebook.as_deref()))
            .map(|t| Task {
                note_id: t.note,
                note_title: t.title,
                notebook_id: t.notebook,
                line: t.line,
                text: t.text,
                done: t.done,
                due: t.due,
                time: t.time,
                repeat: t.repeat,
                column: t.column,
            })
            .collect(),
    ))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct NewTask {
    text: String,
    due: Option<String>,
    time: Option<String>,
    repeat: Option<String>,
}

/// `POST /v1/tasks {text, due?, time?, repeat?}`: adds a task to the end of your Inbox note, making it if needed.
async fn add_task(State(state): State<AppState>, key: KeyUser, Body(body): Body<NewTask>) -> ApiResult<Json<Note>> {
    if key.notebooks.is_some() {
        return Err(AppError::NotAllowed(
            "This key is limited to one notebook, and tasks go to your top-level Inbox; add the line to a note there with append".into(),
        ));
    }
    let id = tasks::add_when(&state, &key.user.id, &body.text, body.due.as_deref(), body.time.as_deref(), body.repeat.as_deref()).await?;
    Ok(Json(load_note(&state, &key.user.id, &id).await?))
}

/// How an API key's writes are recorded and limited, for `write_text_by`.
fn by(key: &KeyUser) -> ByKey<'_> {
    ByKey { name: &key.key_name, add_only: key.scope == Scope::Add }
}
