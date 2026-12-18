//! Note history: the checkpoints `rooms.rs` writes as notes are edited, listed newest first.
//! A version is the doc's oplog frontiers at that point; its text is rebuilt by forking the
//! note's doc there. Restoring writes an old version's text back as a new edit, so nothing is
//! lost and open editors see it live.

use std::sync::Arc;

use axum::{
    Json,
    extract::{Path, State},
};
use loro::Frontiers;
use serde_json::{Value, json};
use uuid::Uuid;

use crate::{
    AppState,
    auth::CurrentUser,
    error::{ApiResult, AppError},
    perms::Role,
    props::{self, Props},
    rooms,
    tree::require_note,
    util::parse_id,
};

/// The text and raw `props` map of one saved version, or 404 when the note has no such version or
/// its doc no longer holds those ops.
async fn version_content(state: &AppState, note: &str, vid: i64) -> ApiResult<(String, serde_json::Map<String, Value>)> {
    let version: Option<Vec<u8>> =
        sqlx::query_scalar("SELECT version FROM note_versions WHERE id = ? AND note_id = ?")
            .bind(vid)
            .bind(note)
            .fetch_optional(&state.db)
            .await?;
    let frontiers = Frontiers::decode(&version.ok_or(AppError::NotFound)?).map_err(|_| AppError::NotFound)?;
    let id = Uuid::parse_str(note).map_err(|_| AppError::NotFound)?;
    // Like read_text: the open room when there is one, else a load that isn't kept around.
    let room = match state.rooms.get(&id).await {
        Some(room) => room,
        None => Arc::new(rooms::load(&state.db, id).await?),
    };
    room.version_at(&frontiers).await.ok_or(AppError::NotFound)
}

/// `GET /notes/:id/history`: the note's saved versions, newest first, as
/// `{ id, user_id, display_name, created_at }`. The client shows "Current" itself.
pub async fn list(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    Path(id): Path<String>,
) -> ApiResult<Json<Value>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    require_note(&state, &me.id, &id, Role::Viewer).await?;
    // sqlx rows are positional tuples; naming them wouldn't help readers.
    #[allow(clippy::type_complexity)]
    let rows: Vec<(i64, Option<String>, Option<String>, i64, Option<String>)> = sqlx::query_as(
        "SELECT v.id, v.user_id, u.display_name, v.created_at, v.key_name FROM note_versions v
         LEFT JOIN users u ON u.id = v.user_id WHERE v.note_id = ? ORDER BY v.created_at DESC, v.id DESC",
    )
    .bind(&id)
    .fetch_all(&state.db)
    .await?;
    Ok(Json(json!(rows
        .into_iter()
        .map(|(id, user_id, display_name, created_at, key_name)| {
            json!({ "id": id, "user_id": user_id, "display_name": display_name, "created_at": created_at, "key_name": key_name })
        })
        .collect::<Vec<_>>())))
}

/// `GET /notes/:id/history/:vid`: `{ text, type_id, props }`, the note as it was at that version.
/// `type_id` is the type its map named then, and `props` its values by property id.
pub async fn get_version(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    Path((id, vid)): Path<(String, i64)>,
) -> ApiResult<Json<Value>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    require_note(&state, &me.id, &id, Role::Viewer).await?;
    let (text, raw) = version_content(&state, &id, vid).await?;
    let props = Props::from_raw(&raw);
    Ok(Json(json!({ "text": text, "type_id": props.type_id, "props": props.values })))
}

/// `POST /notes/:id/history/:vid/restore`: that version's text and properties become the note's
/// current ones as one new edit through its room, credited to the restorer: every key the version's
/// map had is set, every other key deleted. Returns `{ text, type_id, props }`.
pub async fn restore(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    Path((id, vid)): Path<(String, i64)>,
) -> ApiResult<Json<Value>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    require_note(&state, &me.id, &id, Role::Editor).await?;
    let note = Uuid::parse_str(&id).map_err(|_| AppError::NotFound)?;
    let (old, old_props) = version_content(&state, &id, vid).await?;
    // The restore is its own entry, so the text it replaces stays in history and can be restored back.
    state.rooms.get_or_load(&state.db, note).await?.end_history_session().await;
    let written = rooms::write_doc_by(&state, note, &me.id, None, None, |_, map| {
        let now = props::raw_map_of(map);
        for key in now.keys().filter(|k| !old_props.contains_key(*k)) {
            props::set_key(map, key, None)?;
        }
        for (key, value) in &old_props {
            props::set_key(map, key, Some(value))?;
        }
        Ok(Some(old))
    })
    .await?;
    let (props, _) = rooms::read_props(&state, note).await?;
    Ok(Json(json!({ "text": written.text, "type_id": props.type_id, "props": props.values })))
}