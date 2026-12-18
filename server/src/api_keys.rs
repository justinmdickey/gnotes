//! API keys: you make one in Account and give it to an agent or script, which sends it as
//! `Authorization: Bearer <key>` to reach /api/v1 as you. Keys are managed with a logged-in session
//! only, so a key can't make more keys. The agent API itself is in v1.rs; docs/API.md documents it.

use std::collections::HashSet;

use axum::{
    Json,
    extract::{FromRequestParts, Path, State},
    http::{Method, header::AUTHORIZATION, request::Parts},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

use crate::{
    AppState,
    auth::{CurrentUser, ScribeAccess, User, hash_token, random_token},
    error::{ApiResult, AppError},
    perms::notebook_role,
    util::{new_id, now_ms},
};

/// Starts every key, so it's easy to recognize, e.g. by secret scanners.
pub const KEY_PREFIX: &str = "gnk_";
const MAX_KEYS: i64 = 50;
/// How stale `last_used_at` may get, so a busy agent doesn't write to the database on every request.
const TOUCH_EVERY_MS: i64 = 60_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Scope {
    /// GET requests only.
    Read,
    /// Reading, plus making notes and adding text at the end of one. Never changes, moves or
    /// deletes anything that is already there.
    Add,
    /// Everything in /api/v1.
    Write,
}

impl Scope {
    fn parse(s: &str) -> Scope {
        match s {
            "write" => Scope::Write,
            "add" => Scope::Add,
            _ => Scope::Read,
        }
    }

    fn as_str(self) -> &'static str {
        match self {
            Scope::Read => "read",
            Scope::Add => "add",
            Scope::Write => "write",
        }
    }
}

#[derive(Serialize)]
pub struct ApiKey {
    id: String,
    name: String,
    scope: Scope,
    created_at: i64,
    last_used_at: Option<i64>,
    /// The notebook (and the ones inside it) the key is limited to; `null` for all notes.
    notebook_id: Option<String>,
    /// That notebook's name, for the list; `null` when there's no limit or the notebook is gone.
    notebook_name: Option<String>,
}

/// `GET /me/keys`: your keys, newest first. Never the keys themselves, which aren't stored.
pub async fn list_keys(State(state): State<AppState>, CurrentUser(me): CurrentUser) -> ApiResult<Json<Vec<ApiKey>>> {
    // sqlx rows are positional tuples; naming them wouldn't help readers.
    #[allow(clippy::type_complexity)]
    let rows: Vec<(String, String, String, i64, Option<i64>, Option<String>, Option<String>)> = sqlx::query_as(
        "SELECT k.id, k.name, k.scope, k.created_at, k.last_used_at, k.notebook_id, nb.name
         FROM api_keys k LEFT JOIN notebooks nb ON nb.id = k.notebook_id AND nb.deleted_at IS NULL
         WHERE k.user_id = ? ORDER BY k.created_at DESC",
    )
    .bind(&me.id)
    .fetch_all(&state.db)
    .await?;
    Ok(Json(
        rows.into_iter()
            .map(|(id, name, scope, created_at, last_used_at, notebook_id, notebook_name)| ApiKey {
                id,
                name,
                scope: Scope::parse(&scope),
                created_at,
                last_used_at,
                notebook_id,
                notebook_name,
            })
            .collect(),
    ))
}

#[derive(Deserialize)]
pub struct NewKey {
    name: String,
    scope: Scope,
    /// Limit the key to this notebook and the ones inside it. You must own it or have it shared.
    #[serde(default)]
    notebook_id: Option<String>,
}

/// `POST /me/keys`: a new key. The response is the only time the key itself is shown.
pub async fn create_key(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    Json(body): Json<NewKey>,
) -> ApiResult<Json<Value>> {
    let name = body.name.trim();
    if name.is_empty() || name.chars().count() > 60 {
        return Err(AppError::BadRequest("Key names need 1-60 characters".into()));
    }
    let count: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM api_keys WHERE user_id = ?")
        .bind(&me.id)
        .fetch_one(&state.db)
        .await?;
    if count >= MAX_KEYS {
        return Err(AppError::Conflict(format!("You have {MAX_KEYS} keys already; revoke one first")));
    }
    let mut notebook_name = None;
    if let Some(nb) = &body.notebook_id {
        // 404 like anywhere else when the notebook isn't one you can see.
        if notebook_role(&state.db, &me.id, nb).await?.is_none() {
            return Err(AppError::NotFound);
        }
        notebook_name = sqlx::query_scalar("SELECT name FROM notebooks WHERE id = ?").bind(nb).fetch_optional(&state.db).await?;
    }
    let token = format!("{KEY_PREFIX}{}", random_token()?);
    let key = ApiKey {
        id: new_id(),
        name: name.to_owned(),
        scope: body.scope,
        created_at: now_ms(),
        last_used_at: None,
        notebook_id: body.notebook_id.clone(),
        notebook_name,
    };
    sqlx::query("INSERT INTO api_keys (id, user_id, name, scope, token_hash, created_at, notebook_id) VALUES (?, ?, ?, ?, ?, ?, ?)")
        .bind(&key.id)
        .bind(&me.id)
        .bind(&key.name)
        .bind(key.scope.as_str())
        .bind(hash_token(&token))
        .bind(key.created_at)
        .bind(&key.notebook_id)
        .execute(&state.db)
        .await?;
    Ok(Json(json!({ "key": key, "token": token })))
}

/// `DELETE /me/keys/:id`: revokes a key; it stops working at once.
pub async fn revoke_key(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    Path(id): Path<String>,
) -> ApiResult<Json<Value>> {
    let result = sqlx::query("DELETE FROM api_keys WHERE id = ? AND user_id = ?")
        .bind(&id)
        .bind(&me.id)
        .execute(&state.db)
        .await?;
    if result.rows_affected() == 0 {
        return Err(AppError::NotFound);
    }
    Ok(Json(json!({ "ok": true })))
}

/// The caller of an /api/v1 route: the user an API key acts as, and the key.
///
/// Extracting it also enforces the key's scope by HTTP method: a read key may only GET, an add
/// key may also POST (the handlers that POST only ever add: see `require_full`). A key limited to a
/// notebook carries the ids it may reach in `notebooks`; every route that takes an id or lists notes
/// checks it, and what's outside answers 404 so it doesn't leak that it exists. Every v1 route
/// takes a `KeyUser`, so new routes get the method check without doing anything.
pub struct KeyUser {
    pub user: User,
    pub key_name: String,
    pub scope: Scope,
    /// The notebook the key is limited to, as set when it was made.
    pub notebook_id: Option<String>,
    /// That notebook and every notebook inside it; `None` when unlimited.
    /// Empty (not `None`) when the limit's notebook was trashed or deleted: such a key sees nothing.
    pub notebooks: Option<HashSet<String>>,
}

impl KeyUser {
    /// True if a notebook (`None` = top level) is within the key's limit.
    pub fn allows_notebook(&self, notebook: Option<&str>) -> bool {
        match &self.notebooks {
            None => true,
            Some(set) => notebook.is_some_and(|nb| set.contains(nb)),
        }
    }

    /// 404 unless the notebook is within the key's limit.
    pub fn check_notebook(&self, notebook: Option<&str>) -> ApiResult<()> {
        if self.allows_notebook(notebook) { Ok(()) } else { Err(AppError::NotFound) }
    }

    /// 404 unless the note is in the key's notebook. Missing notes pass: the caller's own check
    /// answers 404 for them.
    pub async fn check_note(&self, state: &AppState, note: &str) -> ApiResult<()> {
        if self.notebooks.is_none() {
            return Ok(());
        }
        let notebook: Option<Option<String>> =
            sqlx::query_scalar("SELECT notebook_id FROM notes WHERE id = ?").bind(note).fetch_optional(&state.db).await?;
        match notebook {
            Some(nb) => self.check_notebook(nb.as_deref()),
            None => Ok(()),
        }
    }

    /// For the routes that change or remove what's there: an Add only key is refused.
    pub fn require_full(&self) -> ApiResult<()> {
        if self.scope == Scope::Add {
            return Err(AppError::NotAllowed("This key can only add; make a Read and write key to change, move or delete notes".into()));
        }
        Ok(())
    }
}

impl FromRequestParts<AppState> for KeyUser {
    type Rejection = AppError;

    async fn from_request_parts(parts: &mut Parts, state: &AppState) -> Result<Self, Self::Rejection> {
        let token = parts
            .headers
            .get(AUTHORIZATION)
            .and_then(|v| v.to_str().ok())
            .and_then(|v| v.strip_prefix("Bearer "))
            .map(str::trim)
            .filter(|t| t.starts_with(KEY_PREFIX))
            .ok_or(AppError::BadKey)?;
        // sqlx rows are positional tuples; naming them wouldn't help readers.
        #[allow(clippy::type_complexity)]
        let row: Option<(String, String, String, Option<i64>, Option<String>, String, String, String, bool, ScribeAccess, Option<String>)> = sqlx::query_as(
            "SELECT k.id, k.name, k.scope, k.last_used_at, k.notebook_id, u.id, u.username, u.display_name, u.is_admin, u.scribe_access, u.daily_notebook_id
             FROM api_keys k JOIN users u ON u.id = k.user_id
             WHERE k.token_hash = ? AND u.disabled_at IS NULL",
        )
        .bind(hash_token(token))
        .fetch_optional(&state.db)
        .await?;
        let (key_id, key_name, scope, last_used_at, limit, id, username, display_name, is_admin, scribe_access, daily_notebook_id) =
            row.ok_or(AppError::BadKey)?;
        let scope = Scope::parse(&scope);
        let get = matches!(parts.method, Method::GET | Method::HEAD);
        if scope == Scope::Read && !get {
            return Err(AppError::NotAllowed("This key can only read; make a Read and write key to change notes".into()));
        }
        if scope == Scope::Add && !get && parts.method != Method::POST {
            return Err(AppError::NotAllowed("This key can only add; make a Read and write key to change, move or delete notes".into()));
        }
        let notebooks = match &limit {
            None => None,
            Some(root) => Some(descendants(&state.db, root).await?),
        };
        let now = now_ms();
        if last_used_at.is_none_or(|t| now - t > TOUCH_EVERY_MS) {
            sqlx::query("UPDATE api_keys SET last_used_at = ? WHERE id = ?").bind(now).bind(&key_id).execute(&state.db).await?;
        }
        Ok(KeyUser { user: User { id, username, display_name, is_admin, scribe_access, daily_notebook_id }, key_name, scope, notebook_id: limit, notebooks })
    }
}

/// A notebook and every notebook inside it, none of them trashed; empty when it is itself gone.
async fn descendants(db: &sqlx::SqlitePool, root: &str) -> sqlx::Result<HashSet<String>> {
    let ids: Vec<String> = sqlx::query_scalar(
        "WITH RECURSIVE sub(id, depth) AS (
            SELECT id, 0 FROM notebooks WHERE id = ?1 AND deleted_at IS NULL
            UNION ALL
            SELECT n.id, sub.depth + 1 FROM notebooks n JOIN sub ON n.parent_id = sub.id
            WHERE n.deleted_at IS NULL AND sub.depth < 64
        ) SELECT id FROM sub",
    )
    .bind(root)
    .fetch_all(db)
    .await?;
    Ok(ids.into_iter().collect())
}
