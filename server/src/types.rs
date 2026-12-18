//! Note types: a person's named lists of properties (Book, Recipe), and the checks on the values
//! a note holds for them. The definition lives here, in SQL (`note_types`); the values live in the
//! note's doc (`props.rs`). See "Phase 1" in docs/specs/properties-and-views.md.
//!
//! Nothing a person typed is destroyed by a type edit: a removed property keeps its definition with
//! `removed: true`, a deleted type keeps its row with `deleted_at`, and values stay in the notes.

use std::collections::{BTreeSet, HashMap, HashSet};

use axum::{
    Json,
    extract::{Path, State},
};
use loro::LoroMap;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};

use crate::{
    AppState,
    auth::{CurrentUser, User},
    error::{ApiResult, AppError},
    props::{self, MAX_TEXT, Props},
    tree::visible_note_ids,
    util::{new_id, now_ms, parse_id},
};

const MAX_TYPES: i64 = 50;
const MAX_PROPERTIES: usize = 30;
const MAX_NAME: usize = 40;
const MAX_OPTIONS: usize = 30;
const MAX_UNIT: usize = 8;
const KINDS: &[&str] = &["text", "number", "date", "choice", "rating", "link", "daterange"];
/// A multi link holds at most this many notes.
const MAX_LINKS: usize = 50;
const ICONS: &[&str] = &["note", "book", "recipe", "car", "plant", "person", "place", "project", "money", "health", "home", "star"];
const STYLES: &[&str] = &["plain", "accent", "strong"];
/// Names the note itself already answers to.
const RESERVED: &[&str] = &["type", "title", "tags"];

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Opt {
    pub id: String,
    pub label: String,
    pub style: String,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Property {
    pub id: String,
    pub name: String,
    pub kind: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub options: Option<Vec<Opt>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub unit: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub unit_before: Option<bool>,
    /// A link that holds a list of notes rather than one. Fixed once made.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub multi: bool,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub removed: bool,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct OptIn {
    pub(crate) id: Option<String>,
    pub(crate) label: String,
    pub(crate) style: Option<String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PropIn {
    pub(crate) id: Option<String>,
    pub(crate) name: Option<String>,
    pub(crate) kind: Option<String>,
    pub(crate) options: Option<Vec<OptIn>>,
    pub(crate) unit: Option<String>,
    pub(crate) unit_before: Option<bool>,
    pub(crate) multi: Option<bool>,
}

/// A row of `note_types`.
#[derive(Clone, Debug)]
pub struct TypeRow {
    pub id: String,
    pub owner_id: String,
    pub name: String,
    pub icon: String,
    pub properties: Vec<Property>,
    pub position: i64,
    pub updated_at: i64,
    pub deleted_at: Option<i64>,
}

type Raw = (String, String, String, String, String, i64, i64, Option<i64>);

fn row(raw: Raw) -> TypeRow {
    let (id, owner_id, name, icon, properties, position, updated_at, deleted_at) = raw;
    TypeRow { id, owner_id, name, icon, properties: serde_json::from_str(&properties).unwrap_or_default(), position, updated_at, deleted_at }
}

impl TypeRow {
    pub fn live(&self) -> impl Iterator<Item = &Property> {
        self.properties.iter().filter(|p| !p.removed)
    }

    /// A live property by id, or by name ignoring case.
    pub fn find(&self, key: &str) -> Option<&Property> {
        self.live().find(|p| p.id == key).or_else(|| self.live().find(|p| p.name.eq_ignore_ascii_case(key) || p.name.to_lowercase() == key.to_lowercase()))
    }
}

fn bad<T>(msg: impl Into<String>) -> ApiResult<T> {
    Err(AppError::BadRequest(msg.into()))
}

fn clean_text(s: &str, what: &str) -> ApiResult<String> {
    let s = s.trim();
    if s.is_empty() || s.chars().count() > MAX_NAME {
        return bad(format!("{what} must be 1 to {MAX_NAME} characters"));
    }
    if s.chars().any(char::is_control) {
        return bad(format!("{what} can't hold line breaks"));
    }
    Ok(s.to_owned())
}

fn clean_options(input: &[OptIn], old: &[Opt]) -> ApiResult<Vec<Opt>> {
    if input.is_empty() || input.len() > MAX_OPTIONS {
        return bad(format!("A choice needs 1 to {MAX_OPTIONS} options"));
    }
    let mut out: Vec<Opt> = Vec::new();
    for o in input {
        let label = clean_text(&o.label, "An option's label")?;
        if out.iter().any(|x| x.label.to_lowercase() == label.to_lowercase()) {
            return bad(format!("Two options are called {label}"));
        }
        let prior = o.id.as_deref().and_then(|id| old.iter().find(|x| x.id == id));
        let style = match (&o.style, prior) {
            (Some(s), _) => s.clone(),
            (None, Some(p)) => p.style.clone(),
            (None, None) => "plain".into(),
        };
        if !STYLES.contains(&style.as_str()) {
            return bad("An option's style is plain, accent or strong");
        }
        let id = match &o.id {
            Some(id) if props::is_id(id) => id.clone(),
            Some(_) => return bad("Invalid option id"),
            None => new_id(),
        };
        if out.iter().any(|x| x.id == id) {
            return bad("Two options share an id");
        }
        out.push(Opt { id, label, style });
    }
    Ok(out)
}

/// The type's property list after `input`, the whole ordered list of live properties: known ids
/// update, new ones are added, live ones left out become removed, and removed ones sent again are
/// brought back. Removed ones that stay removed follow the live ones.
fn clean_properties(existing: &[Property], input: &[PropIn]) -> ApiResult<Vec<Property>> {
    let mut out: Vec<Property> = Vec::new();
    for p in input {
        let old = match &p.id {
            Some(id) => Some(existing.iter().find(|e| &e.id == id).ok_or_else(|| AppError::BadRequest("Unknown property id".into()))?),
            None => None,
        };
        let name = match (&p.name, old) {
            (Some(n), _) => clean_text(n, "A property's name")?,
            (None, Some(o)) => o.name.clone(),
            (None, None) => return bad("Every property needs a name"),
        };
        let kind = match (&p.kind, old) {
            (Some(k), Some(o)) if k != &o.kind => return bad(format!("{}'s kind can't change", o.name)),
            (_, Some(o)) => o.kind.clone(),
            (Some(k), None) if KINDS.contains(&k.as_str()) => k.clone(),
            (Some(k), None) => return bad(format!("Unknown kind {k}")),
            (None, None) => return bad(format!("{name} needs a kind")),
        };
        let id = old.map(|o| o.id.clone()).unwrap_or_else(new_id);
        if out.iter().any(|x| x.id == id) {
            return bad("A property is listed twice");
        }
        let mut prop = Property { id, name, kind: kind.clone(), options: None, unit: None, unit_before: None, multi: false, removed: false };
        if kind == "choice" {
            let old_options = old.and_then(|o| o.options.clone()).unwrap_or_default();
            prop.options = Some(match &p.options {
                Some(o) => clean_options(o, &old_options)?,
                None if !old_options.is_empty() => old_options,
                None => return bad(format!("{} needs options", prop.name)),
            });
        } else if p.options.is_some() {
            return bad("Only a choice has options");
        }
        if kind == "number" {
            let unit = p.unit.clone().or_else(|| old.and_then(|o| o.unit.clone())).unwrap_or_default();
            let unit = unit.trim().to_owned();
            if unit.chars().count() > MAX_UNIT {
                return bad(format!("A unit is at most {MAX_UNIT} characters"));
            }
            if !unit.is_empty() {
                prop.unit = Some(unit);
                prop.unit_before = Some(p.unit_before.or_else(|| old.and_then(|o| o.unit_before)).unwrap_or(false));
            }
        } else if p.unit.is_some() || p.unit_before.is_some() {
            return bad("Only a number has a unit");
        }
        if kind == "link" {
            let multi = p.multi.or_else(|| old.map(|o| o.multi)).unwrap_or(false);
            if let Some(o) = old
                && o.multi != multi
            {
                return bad(format!("{}'s \"more than one\" can't change", o.name));
            }
            prop.multi = multi;
        } else if p.multi.is_some() {
            return bad("Only a link can hold more than one");
        }
        out.push(prop);
    }
    if out.len() > MAX_PROPERTIES {
        return bad(format!("A type holds at most {MAX_PROPERTIES} properties"));
    }
    let mut names = HashSet::new();
    for p in &out {
        if RESERVED.contains(&p.name.to_lowercase().as_str()) {
            return bad(format!("{} is already something a note has", p.name));
        }
        if !names.insert(p.name.to_lowercase()) {
            return bad(format!("Two properties are called {}", p.name));
        }
    }
    let kept: HashSet<String> = out.iter().map(|p| p.id.clone()).collect();
    for e in existing {
        if !kept.contains(&e.id) {
            out.push(Property { removed: true, ..e.clone() });
        }
    }
    Ok(out)
}

fn clean_icon(icon: Option<&str>) -> String {
    icon.filter(|i| ICONS.contains(i)).unwrap_or("note").to_owned()
}

/// The type as the app lists it. `count` is how many notes the caller can see that use it.
fn out(t: &TypeRow, owner: &str, me: &str, count: i64) -> Value {
    json!({
        "id": t.id, "owner_id": t.owner_id, "owner": owner, "mine": t.owner_id == me,
        "name": t.name, "icon": t.icon, "position": t.position, "updated_at": t.updated_at,
        "deleted": t.deleted_at.is_some(), "note_count": count,
        "properties": t.live().collect::<Vec<_>>(),
        "removed_properties": t.properties.iter().filter(|p| p.removed).map(|p| json!({ "id": p.id, "name": p.name, "kind": p.kind })).collect::<Vec<_>>(),
    })
}

/// A type the caller can see, with its owner's display name and the notes of theirs that use it.
pub struct Seen {
    pub row: TypeRow,
    pub owner: String,
    pub count: i64,
}

/// Your types, and other people's that a note you can see uses. Tombstones included.
pub async fn visible_types(state: &AppState, me: &User) -> ApiResult<Vec<Seen>> {
    let ids = visible_note_ids(state, me).await?;
    let used: Vec<(String, String)> = sqlx::query_as(
        "SELECT type_id, owner_id FROM notes WHERE type_id IS NOT NULL AND id IN (SELECT value FROM json_each(?))",
    )
    .bind(serde_json::to_string(&ids)?)
    .fetch_all(&state.db)
    .await?;
    let mut counts: HashMap<(String, String), i64> = HashMap::new();
    for pair in used {
        *counts.entry(pair).or_default() += 1;
    }
    let others: Vec<String> = counts.keys().filter(|(_, owner)| owner != &me.id).map(|(t, _)| t.clone()).collect();
    let mut rows: Vec<Raw> = sqlx::query_as(
        "SELECT id, owner_id, name, icon, properties, position, updated_at, deleted_at FROM note_types
         WHERE owner_id = ?1 OR (id IN (SELECT value FROM json_each(?2)) AND owner_id != ?1) ORDER BY position, created_at",
    )
    .bind(&me.id)
    .bind(serde_json::to_string(&others)?)
    .fetch_all(&state.db)
    .await?;
    // Another person's type only counts when one of their notes you can see uses it.
    rows.retain(|r| r.1 == me.id || counts.contains_key(&(r.0.clone(), r.1.clone())));
    let owners: HashMap<String, String> = sqlx::query_as::<_, (String, String)>("SELECT id, display_name FROM users")
        .fetch_all(&state.db)
        .await?
        .into_iter()
        .collect();
    Ok(rows
        .into_iter()
        .map(row)
        .map(|t| {
            let count = counts.get(&(t.id.clone(), t.owner_id.clone())).copied().unwrap_or(0);
            let owner = owners.get(&t.owner_id).cloned().unwrap_or_default();
            Seen { row: t, owner, count }
        })
        .collect())
}

/// The note's effective type: its `type_id` row, when that is owned by the note's owner and not deleted.
pub async fn effective_type(db: &sqlx::SqlitePool, note: &str) -> sqlx::Result<Option<TypeRow>> {
    let raw: Option<Raw> = sqlx::query_as(
        "SELECT t.id, t.owner_id, t.name, t.icon, t.properties, t.position, t.updated_at, t.deleted_at
         FROM notes n JOIN note_types t ON t.id = n.type_id AND t.owner_id = n.owner_id AND t.deleted_at IS NULL WHERE n.id = ?",
    )
    .bind(note)
    .fetch_optional(db)
    .await?;
    Ok(raw.map(row))
}

/// Every live type by (owner, id), for the Markdown copies.
pub async fn all_live(db: &sqlx::SqlitePool) -> sqlx::Result<HashMap<(String, String), TypeRow>> {
    let raws: Vec<Raw> = sqlx::query_as("SELECT id, owner_id, name, icon, properties, position, updated_at, deleted_at FROM note_types WHERE deleted_at IS NULL")
        .fetch_all(db).await?;
    Ok(raws.into_iter().map(row).map(|t| ((t.owner_id.clone(), t.id.clone()), t)).collect())
}

/// `GET /types`
pub async fn list(State(state): State<AppState>, CurrentUser(me): CurrentUser) -> ApiResult<Json<Value>> {
    let seen = visible_types(&state, &me).await?;
    Ok(Json(json!({ "types": seen.iter().map(|s| out(&s.row, &s.owner, &me.id, s.count)).collect::<Vec<_>>() })))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NewType {
    pub(crate) id: Option<String>,
    pub(crate) name: String,
    pub(crate) icon: Option<String>,
    #[serde(default)]
    pub(crate) properties: Vec<PropIn>,
}

async fn live_count(state: &AppState, owner: &str) -> sqlx::Result<i64> {
    sqlx::query_scalar("SELECT COUNT(*) FROM note_types WHERE owner_id = ? AND deleted_at IS NULL").bind(owner).fetch_one(&state.db).await
}

async fn insert(state: &AppState, me: &User, id: Option<&str>, name: &str, icon: Option<&str>, properties: &[PropIn]) -> ApiResult<TypeRow> {
    let name = clean_text(name, "A type's name")?;
    let id = match id {
        Some(id) if props::is_id(id) => id.to_owned(),
        Some(_) => return bad("Invalid type id"),
        None => new_id(),
    };
    let properties = clean_properties(&[], properties)?;
    if live_count(state, &me.id).await? >= MAX_TYPES {
        return bad(format!("You can have at most {MAX_TYPES} types"));
    }
    let exists: Option<i64> = sqlx::query_scalar("SELECT 1 FROM note_types WHERE id = ?").bind(&id).fetch_optional(&state.db).await?;
    if exists.is_some() {
        return Err(AppError::Conflict("A type with this id already exists".into()));
    }
    let now = now_ms();
    let icon = clean_icon(icon);
    let position: i64 =
        sqlx::query_scalar("SELECT COALESCE(MAX(position) + 1, 0) FROM note_types WHERE owner_id = ?").bind(&me.id).fetch_one(&state.db).await?;
    let result = sqlx::query(
        "INSERT INTO note_types (id, owner_id, name, icon, properties, position, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .bind(&id)
    .bind(&me.id)
    .bind(&name)
    .bind(&icon)
    .bind(serde_json::to_string(&properties)?)
    .bind(position)
    .bind(now)
    .bind(now)
    .execute(&state.db)
    .await;
    match result {
        Ok(_) => {}
        Err(sqlx::Error::Database(e)) if e.is_unique_violation() => {
            return Err(AppError::Conflict(format!("You already have a type called {name}")));
        }
        Err(e) => return Err(e.into()),
    }
    Ok(TypeRow { id, owner_id: me.id.clone(), name, icon, properties, position, updated_at: now, deleted_at: None })
}

/// `POST /types`
pub async fn create(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(body): Json<NewType>) -> ApiResult<Json<Value>> {
    Ok(Json(create_for(&state, &me, body).await?))
}

/// Makes a type for `me`; the session route and the agent API share it.
pub async fn create_for(state: &AppState, me: &User, body: NewType) -> ApiResult<Value> {
    let t = insert(state, me, body.id.as_deref(), &body.name, body.icon.as_deref(), &body.properties).await?;
    state.hub.types_changed();
    Ok(out(&t, &me.display_name, &me.id, 0))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TypePatch {
    pub(crate) name: Option<String>,
    pub(crate) icon: Option<String>,
    pub(crate) position: Option<i64>,
    pub(crate) properties: Option<Vec<PropIn>>,
}

async fn load_own(state: &AppState, me: &User, id: &str) -> ApiResult<TypeRow> {
    let raw: Option<Raw> = sqlx::query_as("SELECT id, owner_id, name, icon, properties, position, updated_at, deleted_at FROM note_types WHERE id = ? AND deleted_at IS NULL")
        .bind(id)
        .fetch_optional(&state.db)
        .await?;
    let t = row(raw.ok_or(AppError::NotFound)?);
    if t.owner_id != me.id {
        // Someone else's type: seen only through a note, never changed from here.
        return Err(AppError::Forbidden);
    }
    Ok(t)
}

async fn count_of(state: &AppState, me: &User, t: &TypeRow) -> ApiResult<i64> {
    Ok(visible_types(state, me).await?.into_iter().find(|s| s.row.id == t.id).map_or(0, |s| s.count))
}

/// `PATCH /types/{id}`
pub async fn update(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    Path(id): Path<String>,
    Json(body): Json<TypePatch>,
) -> ApiResult<Json<Value>> {
    Ok(Json(update_for(&state, &me, &id, body).await?))
}

/// Changes one of `me`'s types; the session route and the agent API share it.
pub async fn update_for(state: &AppState, me: &User, id: &str, body: TypePatch) -> ApiResult<Value> {
    let id = parse_id(id).ok_or(AppError::NotFound)?;
    let mut t = load_own(state, me, &id).await?;
    if let Some(name) = &body.name {
        t.name = clean_text(name, "A type's name")?;
    }
    if let Some(icon) = &body.icon {
        t.icon = clean_icon(Some(icon));
    }
    if let Some(position) = body.position {
        t.position = position;
    }
    if let Some(list) = &body.properties {
        t.properties = clean_properties(&t.properties, list)?;
    }
    t.updated_at = now_ms();
    let result = sqlx::query("UPDATE note_types SET name = ?, icon = ?, position = ?, properties = ?, updated_at = ? WHERE id = ?")
        .bind(&t.name)
        .bind(&t.icon)
        .bind(t.position)
        .bind(serde_json::to_string(&t.properties)?)
        .bind(t.updated_at)
        .bind(&id)
        .execute(&state.db)
        .await;
    match result {
        Ok(_) => {}
        Err(sqlx::Error::Database(e)) if e.is_unique_violation() => {
            return Err(AppError::Conflict(format!("You already have a type called {}", t.name)));
        }
        Err(e) => return Err(e.into()),
    }
    state.hub.types_changed();
    state.export.changed();
    let count = count_of(state, me, &t).await?;
    Ok(out(&t, &me.display_name, &me.id, count))
}

/// `DELETE /types/{id}`: a tombstone; notes keep their `type` key and values.
pub async fn delete(State(state): State<AppState>, CurrentUser(me): CurrentUser, Path(id): Path<String>) -> ApiResult<Json<Value>> {
    delete_for(&state, &me, &id).await?;
    Ok(Json(json!({ "ok": true })))
}

/// Tombstones one of `me`'s types; the session route and the agent API share it.
pub async fn delete_for(state: &AppState, me: &User, id: &str) -> ApiResult<()> {
    let id = parse_id(id).ok_or(AppError::NotFound)?;
    load_own(state, me, &id).await?;
    let now = now_ms();
    sqlx::query("UPDATE note_types SET deleted_at = ?, updated_at = ? WHERE id = ?").bind(now).bind(now).bind(&id).execute(&state.db).await?;
    state.hub.types_changed();
    state.hub.tree_changed();
    state.export.changed();
    Ok(())
}

fn pi(name: &str, kind: &str) -> PropIn {
    PropIn { id: None, name: Some(name.into()), kind: Some(kind.into()), options: None, unit: None, unit_before: None, multi: None }
}

fn choice(name: &str, options: &[(&str, &str)]) -> PropIn {
    PropIn {
        options: Some(options.iter().map(|(l, s)| OptIn { id: None, label: (*l).into(), style: Some((*s).into()) }).collect()),
        ..pi(name, "choice")
    }
}

fn starters() -> Vec<(&'static str, &'static str, Vec<PropIn>)> {
    vec![
        (
            "Book",
            "book",
            vec![
                pi("Author", "text"),
                choice("Status", &[("To read", "plain"), ("Reading", "accent"), ("Done", "strong")]),
                pi("Rating", "rating"),
                pi("Started", "date"),
            ],
        ),
        (
            "Recipe",
            "recipe",
            vec![PropIn { unit: Some("min".into()), ..pi("Time", "number") }, pi("Serves", "number"), pi("Source", "text"), pi("Last made", "date")],
        ),
        (
            "Plant",
            "plant",
            vec![
                pi("Bed", "text"),
                pi("Planted", "date"),
                choice("Sun", &[("Full sun", "plain"), ("Part shade", "plain"), ("Shade", "plain")]),
                choice("Water", &[("Daily", "plain"), ("Twice a week", "plain"), ("Weekly", "plain")]),
            ],
        ),
        (
            "Car service",
            "car",
            vec![
                pi("Belongs to", "link"),
                pi("Date", "date"),
                PropIn { unit: Some("mi".into()), ..pi("Odometer", "number") },
                PropIn { unit: Some("$".into()), unit_before: Some(true), ..pi("Cost", "number") },
                pi("Next due", "text"),
            ],
        ),
    ]
}

/// `POST /types/starter`: the starter types you don't have by name.
pub async fn starter(State(state): State<AppState>, CurrentUser(me): CurrentUser) -> ApiResult<Json<Value>> {
    let have: Vec<String> =
        sqlx::query_scalar("SELECT name FROM note_types WHERE owner_id = ? AND deleted_at IS NULL").bind(&me.id).fetch_all(&state.db).await?;
    let have: HashSet<String> = have.into_iter().map(|n| n.to_lowercase()).collect();
    let mut made = Vec::new();
    for (name, icon, properties) in starters() {
        if have.contains(&name.to_lowercase()) {
            continue;
        }
        let t = insert(&state, &me, None, name, Some(icon), &properties).await?;
        made.push(out(&t, &me.display_name, &me.id, 0));
    }
    if !made.is_empty() {
        state.hub.types_changed();
    }
    Ok(Json(json!({ "types": made })))
}

// ---- values -------------------------------------------------------------------------------

/// A real calendar date as `YYYY-MM-DD`.
fn valid_date(s: &str) -> bool {
    let parts: Vec<&str> = s.split('-').collect();
    let [y, m, d] = parts[..] else { return false };
    if y.len() != 4 || m.len() != 2 || d.len() != 2 || !s.chars().all(|c| c.is_ascii_digit() || c == '-') {
        return false;
    }
    let (y, m, d): (u32, u32, u32) = match (y.parse(), m.parse(), d.parse()) {
        (Ok(y), Ok(m), Ok(d)) => (y, m, d),
        _ => return false,
    };
    let leap = y % 4 == 0 && (y % 100 != 0 || y % 400 == 0);
    let days = match m {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if leap => 29,
        2 => 28,
        _ => return false,
    };
    (1..=days).contains(&d)
}

/// What to store for `v` as property `p`'s value: `Ok(None)` clears it.
fn coerce(p: &Property, v: &Value) -> ApiResult<Option<Value>> {
    if v.is_null() {
        return Ok(None);
    }
    let name = &p.name;
    match p.kind.as_str() {
        "text" => {
            let Some(s) = v.as_str() else { return bad(format!("{name} takes text")) };
            let s = s.replace(['\r', '\n'], " ");
            let s = s.trim();
            if s.chars().count() > MAX_TEXT {
                return bad(format!("{name} holds at most {MAX_TEXT} characters"));
            }
            Ok((!s.is_empty()).then(|| Value::String(s.to_owned())))
        }
        "number" => match v.as_f64() {
            Some(n) if n.is_finite() && n.abs() <= 1e15 && v.is_number() => Ok(Some(v.clone())),
            _ => bad(format!("{name} takes a number")),
        },
        "date" => match v.as_str() {
            Some(s) if valid_date(s) => Ok(Some(v.clone())),
            _ => bad(format!("{name} takes a date as YYYY-MM-DD")),
        },
        "choice" => {
            let Some(s) = v.as_str() else { return bad(format!("{name} takes one of its options")) };
            let options = p.options.as_deref().unwrap_or_default();
            let found = options.iter().find(|o| o.id == s).or_else(|| options.iter().find(|o| o.label.to_lowercase() == s.trim().to_lowercase()));
            match found {
                Some(o) => Ok(Some(Value::String(o.id.clone()))),
                None => bad(format!("{name} has no option {s}")),
            }
        }
        "rating" => match v.as_i64().filter(|_| v.is_number()) {
            Some(0) => Ok(None),
            Some(n) if (1..=5).contains(&n) => Ok(Some(json!(n))),
            // 4.0 is a whole number too (the Linux client used to write ratings that way).
            _ => match v.as_f64().filter(|f| f.fract() == 0.0 && (1.0..=5.0).contains(f)) {
                Some(f) => Ok(Some(json!(f as i64))),
                None if v.as_f64() == Some(0.0) => Ok(None),
                None => bad(format!("{name} takes a whole number from 1 to 5")),
            },
        },
        "daterange" => coerce_range(name, v),
        _ => bad(format!("{name} can't be set here")),
    }
}

/// A date range as the two strings stored: `[start, end]`, `""` for an end left open. Takes `{ "start", "end" }`
/// (either `null` or empty) or a list of two. Both ends open clears it; an end before the start is refused.
fn coerce_range(name: &str, v: &Value) -> ApiResult<Option<Value>> {
    let end = |x: Option<&Value>| -> ApiResult<String> {
        match x {
            None | Some(Value::Null) => Ok(String::new()),
            Some(Value::String(s)) if s.is_empty() => Ok(String::new()),
            Some(Value::String(s)) if valid_date(s) => Ok(s.clone()),
            _ => bad(format!("{name} takes dates as YYYY-MM-DD")),
        }
    };
    let (a, b) = match v {
        Value::Object(o) => {
            if o.keys().any(|k| k != "start" && k != "end") {
                return bad(format!("{name} takes start and end"));
            }
            (end(o.get("start"))?, end(o.get("end"))?)
        }
        Value::Array(l) if l.len() == 2 => (end(l.first())?, end(l.get(1))?),
        // "2026-12-03/2026-12-12", "2026-12-03/" or "/2026-12-12": how a Markdown copy's header writes it.
        Value::String(t) if t.contains('/') => {
            let (a, b) = t.split_once('/').unwrap_or_default();
            (end(Some(&json!(a.trim())))?, end(Some(&json!(b.trim())))?)
        }
        _ => return bad(format!("{name} takes a start and an end date")),
    };
    if a.is_empty() && b.is_empty() {
        return Ok(None);
    }
    if !a.is_empty() && !b.is_empty() && b < a {
        return bad(format!("{name} can't end before it starts"));
    }
    Ok(Some(json!([a, b])))
}

/// A stored range as `(start, end)`, `None` for an end left open; `None` overall when it isn't a range.
pub fn range_ends(v: &Value) -> Option<(Option<String>, Option<String>)> {
    let l = v.as_array()?;
    let end = |i: usize| l.get(i).and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_owned);
    (l.len() == 2 && l.iter().all(Value::is_string)).then(|| (end(0), end(1)))
}

/// A link value as the note ids to store: an id, or a list of ids for a multi link. Each must be
/// a note `visible` to the writer and not the note itself. `Ok(None)` clears.
fn coerce_link(p: &Property, v: &Value, note: &str, visible: &BTreeSet<String>) -> ApiResult<Option<Value>> {
    let name = &p.name;
    let ids: Vec<&str> = match (v, p.multi) {
        (Value::String(s), false) => vec![s.as_str()],
        (Value::Array(items), true) => {
            let mut out = Vec::new();
            for i in items {
                let Some(s) = i.as_str() else { return bad(format!("{name} takes a list of note ids")) };
                out.push(s);
            }
            out
        }
        (_, false) => return bad(format!("{name} takes one note id")),
        (_, true) => return bad(format!("{name} takes a list of note ids")),
    };
    if ids.len() > MAX_LINKS {
        return bad(format!("{name} holds at most {MAX_LINKS} notes"));
    }
    let mut seen = HashSet::new();
    for id in &ids {
        if *id == note {
            return bad(format!("A note can't link to itself in {name}"));
        }
        if !visible.contains(*id) {
            return bad(format!("{name} points at a note you can't see"));
        }
        if !seen.insert(*id) {
            return bad(format!("{name} lists a note twice"));
        }
    }
    Ok(match (p.multi, ids.as_slice()) {
        (_, []) => None,
        (false, [one]) => Some(Value::String((*one).to_owned())),
        (_, many) => Some(json!(many)),
    })
}

/// A front-matter value as JSON for `p`: one line of YAML as `front_matter` writes it (a JSON string,
/// a bare number or date, a one-line list) or as a person would type it (single quotes, bare words).
fn front_value(raw: &str) -> Value {
    let raw = raw.trim();
    if (raw.starts_with('"') || raw.starts_with('['))
        && let Ok(v) = serde_json::from_str::<Value>(raw)
    {
        return v;
    }
    if let Some(inner) = raw.strip_prefix('\'').and_then(|r| r.strip_suffix('\'')) {
        return Value::String(inner.to_owned());
    }
    if let Ok(n) = raw.parse::<f64>()
        && let Some(n) = serde_json::Number::from_f64(n)
    {
        return if n.as_f64().is_some_and(|f| f.fract() == 0.0 && f.abs() < 1e15) { json!(n.as_f64().unwrap() as i64) } else { Value::Number(n) };
    }
    Value::String(raw.to_owned())
}

/// What an import makes of a note's front matter for type `t`: the `props` keys to write. A value
/// that matches no live property or doesn't parse is dropped, as all front matter used to be.
/// `resolve` maps a link's title to a note id when exactly one note has it.
pub fn import_props(t: &TypeRow, entries: &[(String, String)], resolve: &mut dyn FnMut(&str) -> Option<String>) -> Vec<(String, Value)> {
    let mut out = vec![("type".to_owned(), Value::String(t.id.clone()))];
    for (key, raw) in entries {
        let Some(p) = t.find(key.trim()) else { continue };
        let v = front_value(raw);
        let v = if matches!(p.kind.as_str(), "text" | "choice") && !v.is_string() { Value::String(raw.trim().to_owned()) } else { v };
        let value = if p.kind == "link" {
            let titles: Vec<String> = match &v {
                Value::String(s) => vec![s.clone()],
                Value::Array(a) => a.iter().filter_map(|x| x.as_str().map(str::to_owned)).collect(),
                _ => continue,
            };
            let mut ids: Vec<String> = Vec::new();
            for title in &titles {
                let inner = title.trim().strip_prefix("[[").and_then(|x| x.strip_suffix("]]")).map(str::trim);
                if let Some(id) = inner.and_then(&mut *resolve)
                    && !ids.contains(&id)
                {
                    ids.push(id);
                }
            }
            ids.truncate(MAX_LINKS);
            match (p.multi, ids.as_slice()) {
                (_, []) => continue,
                (false, [one, ..]) => Value::String(one.clone()),
                (true, many) => json!(many),
            }
        } else {
            match coerce(p, &v) {
                Ok(Some(v)) => v,
                _ => continue,
            }
        };
        out.push((format!("p.{}", p.id), value));
    }
    out
}

/// The map keys a request sets (`None` deletes the key), checked and ready to write.
pub struct PropWrites(Vec<(String, Option<Value>)>);

impl PropWrites {
    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    /// Sets and deletes the keys on the doc's `props` map.
    pub fn apply(&self, map: &LoroMap) -> anyhow::Result<()> {
        for (key, value) in &self.0 {
            props::set_key(map, key, value.as_ref())?;
        }
        Ok(())
    }
}

/// Checks a change to a note's type and values as `me` (an editor of the note) may make it.
/// `type_ref` is `Some(None)` to remove the type, `Some(Some(id or name))` to set one; `values` is
/// keyed by property id or name, `null` clearing.
pub async fn prepare(
    state: &AppState,
    me: &User,
    note: &str,
    type_ref: Option<Option<&str>>,
    values: Option<&Map<String, Value>>,
) -> ApiResult<PropWrites> {
    let mut writes = Vec::new();
    let owner: String = sqlx::query_scalar("SELECT owner_id FROM notes WHERE id = ?").bind(note).fetch_optional(&state.db).await?.ok_or(AppError::NotFound)?;
    let mut effective = effective_type(&state.db, note).await?;
    if let Some(wanted) = type_ref {
        match wanted {
            None => {
                writes.push(("type".to_owned(), None));
                effective = None;
            }
            Some(r) => {
                let r = r.trim();
                let usable: Vec<TypeRow> =
                    visible_types(state, me).await?.into_iter().map(|s| s.row).filter(|t| t.owner_id == owner && t.deleted_at.is_none()).collect();
                let found = usable
                    .iter()
                    .find(|t| t.id == r)
                    .or_else(|| usable.iter().find(|t| t.name.to_lowercase() == r.to_lowercase()))
                    .cloned();
                let t = found.ok_or_else(|| AppError::BadRequest(format!("No type {r} you can use on this note")))?;
                writes.push(("type".to_owned(), Some(Value::String(t.id.clone()))));
                effective = Some(t);
            }
        }
    }
    if let Some(values) = values.filter(|v| !v.is_empty()) {
        let Some(t) = &effective else { return bad("This note has no type; set one first") };
        let mut visible: Option<BTreeSet<String>> = None;
        for (key, v) in values {
            let p = t.find(key.trim()).ok_or_else(|| AppError::BadRequest(format!("{} has no property {key}", t.name)))?;
            let value = if p.kind == "link" && !v.is_null() {
                if visible.is_none() {
                    visible = Some(visible_note_ids(state, me).await?);
                }
                coerce_link(p, v, note, visible.as_ref().unwrap())?
            } else {
                coerce(p, v)?
            };
            writes.push((format!("p.{}", p.id), value));
        }
    }
    Ok(PropWrites(writes))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PropsBody {
    #[serde(default, deserialize_with = "crate::util::double_option")]
    pub(crate) r#type: Option<Option<String>>,
    pub(crate) properties: Option<Map<String, Value>>,
}

/// The raw state of a note's properties after a write: `{ type_id, props, version }`.
pub async fn state_json(state: &AppState, note: &str) -> ApiResult<Value> {
    let id = uuid::Uuid::parse_str(note).map_err(|_| AppError::NotFound)?;
    let (props, version) = crate::rooms::read_props(state, id).await?;
    Ok(json!({ "type_id": props.type_id, "props": props.values, "version": version }))
}

/// `PATCH /notes/{id}/props`: for clients without the note's doc in hand.
pub async fn patch_note(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    Path(id): Path<String>,
    Json(body): Json<PropsBody>,
) -> ApiResult<Json<Value>> {
    Ok(Json(patch_note_for(&state, &me, &id, body, None).await?))
}

/// Sets a note's type and values as `me`, who must be able to edit it; `by` names an API key.
pub async fn patch_note_for(state: &AppState, me: &User, id: &str, body: PropsBody, by: Option<&crate::rooms::ByKey<'_>>) -> ApiResult<Value> {
    let id = parse_id(id).ok_or(AppError::NotFound)?;
    crate::tree::require_note(state, &me.id, &id, crate::perms::Role::Editor).await?;
    if body.r#type.is_none() && body.properties.is_none() {
        return bad("Send type, properties or both");
    }
    let writes = prepare(state, me, &id, body.r#type.as_ref().map(|t| t.as_deref()), body.properties.as_ref()).await?;
    let note = uuid::Uuid::parse_str(&id).map_err(|_| AppError::NotFound)?;
    if !writes.is_empty() {
        crate::rooms::write_doc_by(state, note, &me.id, by, None, |_, map| {
            writes.apply(map)?;
            Ok(None)
        })
        .await?;
    }
    state_json(state, &id).await
}

// ---- relations ------------------------------------------------------------------------------

/// The notes `me` can see whose link properties point at `target`, grouped by the pointing note's
/// type and property, newest first inside a group. A row counts only when that property is a live
/// `link` property of the pointing note's effective type. `stamp` renders `updated_at`.
pub async fn relations(state: &AppState, me: &str, target: &str, stamp: impl Fn(i64) -> Value) -> ApiResult<Value> {
    // sqlx rows are positional tuples; naming them wouldn't help readers.
    #[allow(clippy::type_complexity)]
    let rows: Vec<(String, String, Option<String>, i64, String, Option<String>, String)> = sqlx::query_as(concat!(
        crate::search::visible_notes!(),
        "SELECT n.id, n.title, n.notebook_id, n.updated_at, np.prop_id, n.type_id, n.owner_id
         FROM note_props np JOIN notes n ON n.id = np.note_id
         WHERE np.text_value = ?2 AND n.id != ?2 AND n.deleted_at IS NULL AND n.id IN (SELECT id FROM visible)
         ORDER BY n.updated_at DESC, n.id"
    ))
    .bind(me)
    .bind(target)
    .fetch_all(&state.db)
    .await?;
    let types = all_live(&state.db).await?;
    let mut groups: Vec<((String, String), Value, Vec<Value>)> = Vec::new();
    for (id, title, notebook_id, updated_at, prop_id, type_id, owner_id) in rows {
        let Some(t) = type_id.and_then(|t| types.get(&(owner_id, t))) else { continue };
        let Some(p) = t.live().find(|p| p.id == prop_id && p.kind == "link") else { continue };
        let note = json!({ "id": id, "title": title, "notebook_id": notebook_id, "updated_at": stamp(updated_at) });
        let key = (t.id.clone(), p.id.clone());
        match groups.iter_mut().find(|g| g.0 == key) {
            Some(g) => g.2.push(note),
            None => groups.push((key, json!({ "type_id": t.id, "type_name": t.name, "prop_id": p.id, "prop_name": p.name }), vec![note])),
        }
    }
    let groups: Vec<Value> = groups
        .into_iter()
        .map(|(_, mut head, notes)| {
            head["notes"] = Value::Array(notes);
            head
        })
        .collect();
    Ok(json!({ "groups": groups }))
}

/// `GET /notes/{id}/relations`
pub async fn relations_api(State(state): State<AppState>, CurrentUser(me): CurrentUser, Path(id): Path<String>) -> ApiResult<Json<Value>> {
    let id = parse_id(&id).ok_or(AppError::NotFound)?;
    crate::tree::require_note(&state, &me.id, &id, crate::perms::Role::Viewer).await?;
    Ok(Json(relations(&state, &me.id, &id, |ms| json!(ms)).await?))
}

// ---- how a note shows them ------------------------------------------------------------------

/// A value as an agent or a reader sees it: a choice by its label, the rest as stored.
fn shown(p: &Property, v: Option<&Value>) -> (Value, Option<String>) {
    let Some(v) = v else { return (Value::Null, None) };
    if p.kind == "choice" {
        let option = p.options.as_deref().unwrap_or_default().iter().find(|o| v.as_str() == Some(o.id.as_str()));
        return match option {
            Some(o) => (Value::String(o.label.clone()), Some(o.id.clone())),
            None => (Value::Null, None),
        };
    }
    if p.kind == "daterange" {
        return match range_ends(v) {
            Some((a, b)) => (json!({ "start": a, "end": b }), None),
            None => (Value::Null, None),
        };
    }
    if p.kind == "rating" {
        // Whole stars as an integer, whoever wrote them (a client may have stored 4.0).
        return match v.as_f64() {
            Some(f) => (json!(f.round() as i64), None),
            None => (Value::Null, None),
        };
    }
    (v.clone(), None)
}

/// The note ids a props value points at, whichever shape it has.
fn link_ids(v: &Value) -> Vec<String> {
    match v {
        Value::String(s) => vec![s.clone()],
        Value::Array(items) => items.iter().filter_map(|i| i.as_str().map(str::to_owned)).collect(),
        _ => vec![],
    }
}

/// Titles of the notes in `ids` that `me` can see and that aren't in the trash.
async fn visible_titles(state: &AppState, me: &str, ids: &[String]) -> ApiResult<HashMap<String, String>> {
    if ids.is_empty() {
        return Ok(HashMap::new());
    }
    let rows: Vec<(String, String)> = sqlx::query_as(concat!(
        crate::search::visible_notes!(),
        "SELECT n.id, n.title FROM notes n WHERE n.id IN (SELECT value FROM json_each(?2)) AND n.deleted_at IS NULL
           AND n.id IN (SELECT id FROM visible)"
    ))
    .bind(me)
    .bind(serde_json::to_string(ids)?)
    .fetch_all(&state.db)
    .await?;
    Ok(rows.into_iter().collect())
}

/// Titles of the notes in `ids` that aren't in the trash, for the Markdown copies.
pub async fn live_titles(db: &sqlx::SqlitePool, props: &Props, t: &TypeRow) -> sqlx::Result<HashMap<String, String>> {
    let ids: Vec<String> = t.live().filter(|p| p.kind == "link").filter_map(|p| props.values.get(&p.id)).flat_map(link_ids).collect();
    if ids.is_empty() {
        return Ok(HashMap::new());
    }
    let rows: Vec<(String, String)> =
        sqlx::query_as("SELECT id, title FROM notes WHERE id IN (SELECT value FROM json_each(?)) AND deleted_at IS NULL")
            .bind(serde_json::to_string(&ids).unwrap_or_default())
            .fetch_all(db)
            .await?;
    Ok(rows.into_iter().collect())
}

/// A note's `type` and `properties` for the agent API, as `me` sees them: `null` and `[]` when it
/// has no effective type. A link shows `{ id, title }`; targets `me` can't see are left out.
pub async fn note_view(state: &AppState, me: &str, note: &str) -> ApiResult<(Value, Vec<Value>)> {
    let Some(t) = effective_type(&state.db, note).await? else { return Ok((Value::Null, vec![])) };
    let id = uuid::Uuid::parse_str(note).map_err(|_| AppError::NotFound)?;
    let props: Props = crate::rooms::note_doc_props(state, id).await?;
    let wanted: Vec<String> = t.live().filter(|p| p.kind == "link").filter_map(|p| props.values.get(&p.id)).flat_map(link_ids).collect();
    let titles = visible_titles(state, me, &wanted).await?;
    let one = |id: &String| titles.get(id).map(|title| json!({ "id": id, "title": title }));
    let properties = t
        .live()
        .map(|p| {
            if p.kind == "link" {
                let found = match props.values.get(&p.id) {
                    Some(Value::String(id)) => one(id),
                    _ => None,
                };
                let list: Vec<Value> = match props.values.get(&p.id) {
                    Some(Value::Array(items)) => items.iter().filter_map(|i| i.as_str().map(str::to_owned)).filter_map(|i| one(&i)).collect(),
                    _ => vec![],
                };
                let value = if p.multi { Value::Array(list) } else { found.unwrap_or(Value::Null) };
                return json!({ "id": p.id, "name": p.name, "kind": p.kind, "multi": p.multi, "value": value });
            }
            let (value, option_id) = shown(p, props.values.get(&p.id));
            let mut o = json!({ "id": p.id, "name": p.name, "kind": p.kind, "value": value });
            if let Some(opt) = option_id {
                o["option_id"] = Value::String(opt);
            }
            o
        })
        .collect();
    Ok((json!({ "id": t.id, "name": t.name, "icon": t.icon }), properties))
}

// ---- the Markdown copy's header -----------------------------------------------------------------

fn yaml_key(name: &str) -> String {
    if name.chars().all(|c| c.is_alphanumeric() || matches!(c, ' ' | '_' | '-')) && !name.is_empty() {
        name.to_owned()
    } else {
        serde_json::to_string(name).unwrap_or_default()
    }
}

/// The front matter written before a typed note's text in its Markdown copy: `type:` first, then
/// each live property that has a value, in order. Empty when the note has no effective type.
pub fn front_matter(t: &TypeRow, props: &Props, titles: &HashMap<String, String>) -> String {
    let mut out = format!("---\ntype: {}\n", serde_json::to_string(&t.name).unwrap_or_default());
    for p in t.live() {
        if p.kind == "link" {
            // `[[Title]]`; a target that is gone or has no title is left out.
            let links: Vec<String> = props
                .values
                .get(&p.id)
                .map(link_ids)
                .unwrap_or_default()
                .iter()
                .filter_map(|id| titles.get(id))
                .filter(|t| !t.trim().is_empty() && !t.contains(['\n', ']']))
                .map(|t| serde_json::to_string(&format!("[[{t}]]")).unwrap_or_default())
                .collect();
            let text = match (p.multi, links.as_slice()) {
                (_, []) => continue,
                (false, [one, ..]) => one.clone(),
                (true, many) => format!("[{}]", many.join(", ")),
            };
            out.push_str(&format!("{}: {text}\n", yaml_key(&p.name)));
            continue;
        }
        let (value, _) = shown(p, props.values.get(&p.id));
        let text = match (&value, p.kind.as_str()) {
            (Value::Null, _) => continue,
            (Value::String(s), "date") => s.clone(),
            (Value::Object(o), "daterange") => {
                let end = |k: &str| o.get(k).and_then(Value::as_str).unwrap_or_default().to_owned();
                serde_json::to_string(&format!("{}/{}", end("start"), end("end"))).unwrap_or_default()
            }
            (Value::String(s), _) => serde_json::to_string(s).unwrap_or_default(),
            (v, _) => v.to_string(),
        };
        out.push_str(&format!("{}: {text}\n", yaml_key(&p.name)));
    }
    out.push_str("---\n");
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dates_are_real() {
        assert!(valid_date("2026-11-12"));
        assert!(valid_date("2024-02-29"));
        assert!(!valid_date("2026-02-29"));
        assert!(!valid_date("2026-13-01"));
        assert!(!valid_date("2026-1-1"));
        assert!(!valid_date("tomorrow"));
    }
}
