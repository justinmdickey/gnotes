//! A note's properties: the `props` map beside its text in the Loro doc, and the SQL index of it.
//! See "Phase 1" in docs/specs/properties-and-views.md.
//!
//! The doc is the only source. `note_props` and `notes.type_id` are derived from the map on every
//! edit that changes it (`rooms.rs`) and rebuilt from the docs by `backfill`. The index is a pure
//! function of the map and never looks at type definitions, so it can always be rebuilt. A doc with
//! no `props` map is read as an empty one and is never written to until a property is set.

use std::collections::BTreeMap;

use loro::{LoroDoc, LoroMap, LoroValue};
use serde_json::{Map, Value};
use sqlx::SqlitePool;
use uuid::Uuid;

use crate::{AppState, rooms::note_doc_props};

/// Settings key set once every note that predates `note_props` has been indexed.
const BACKFILLED: &str = "props_backfilled";
/// Text values are one line of at most this many characters.
pub const MAX_TEXT: usize = 500;
/// Keys past this many are not indexed.
const MAX_KEYS: usize = 100;
/// List values hold at most this many items.
const MAX_LIST: usize = 50;

/// A note's properties as indexed: the type it names and the values it holds, by property id.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Props {
    /// The map's `type` key when it is an id, whether or not that type still exists.
    pub type_id: Option<String>,
    /// Text and choice as strings, numbers, dates as strings, links as lists of strings.
    pub values: BTreeMap<String, Value>,
}

/// An id as the app writes them: lowercase, hyphenated.
pub fn is_id(s: &str) -> bool {
    s.len() == 36 && Uuid::parse_str(s).is_ok() && s == s.to_lowercase()
}

/// The doc's whole `props` map as JSON, `{}` when it has none. Reading never creates it.
pub fn raw_map(doc: &LoroDoc) -> Map<String, Value> {
    // Asking for a root container that isn't there registers it in the doc, and a later snapshot
    // would carry the name; a doc nobody set a property on must stay as it was. Reading the doc's
    // whole value only lists the roots that exist.
    match serde_json::to_value(doc.get_deep_value()) {
        Ok(Value::Object(mut root)) => match root.remove("props") {
            Some(Value::Object(m)) => m,
            _ => Map::new(),
        },
        _ => Map::new(),
    }
}

/// A `props` map handle's contents as JSON.
pub fn raw_map_of(map: &LoroMap) -> Map<String, Value> {
    match serde_json::to_value(map.get_deep_value()) {
        Ok(Value::Object(m)) => m,
        _ => Map::new(),
    }
}

impl Props {
    /// What the index keeps of a raw map: see the rules in the spec's "Indexing".
    pub fn from_raw(raw: &Map<String, Value>) -> Props {
        let type_id = raw.get("type").and_then(Value::as_str).filter(|t| is_id(t)).map(str::to_owned);
        let mut values = BTreeMap::new();
        for (key, v) in raw {
            let Some(id) = key.strip_prefix("p.").filter(|id| is_id(id)) else { continue };
            if values.len() >= MAX_KEYS {
                break;
            }
            let keep = match v {
                Value::String(s) => s.chars().count() <= MAX_TEXT,
                Value::Number(n) => n.as_f64().is_some_and(f64::is_finite),
                Value::Array(items) => items.len() <= MAX_LIST && items.iter().all(Value::is_string),
                _ => false,
            };
            if keep {
                values.insert(id.to_owned(), v.clone());
            }
        }
        Props { type_id, values }
    }

    pub fn from_doc(doc: &LoroDoc) -> Props {
        Props::from_raw(&raw_map(doc))
    }

    /// The words of the text values that aren't ids, for search.
    pub fn search_words(&self) -> Vec<String> {
        let mut out = Vec::new();
        for v in self.values.values() {
            match v {
                Value::String(s) if !is_id(s) => out.push(s.clone()),
                Value::Array(items) => out.extend(items.iter().filter_map(|i| i.as_str()).filter(|s| !is_id(s)).map(str::to_owned)),
                _ => {}
            }
        }
        out
    }
}

/// A JSON value as the Loro value stored in the map; `None` for what the map never holds.
pub fn to_loro(v: &Value) -> Option<LoroValue> {
    match v {
        Value::String(s) => Some(LoroValue::from(s.as_str())),
        Value::Bool(b) => Some(LoroValue::from(*b)),
        Value::Number(n) => match n.as_i64() {
            Some(i) => Some(LoroValue::from(i)),
            None => n.as_f64().map(LoroValue::from),
        },
        Value::Array(items) => {
            let list: Option<Vec<LoroValue>> = items.iter().map(to_loro).collect();
            list.map(LoroValue::from)
        }
        _ => None,
    }
}

/// Sets `key` to `value` (or deletes it for `None`), only when that changes the map, so a write
/// that changes nothing makes no ops.
pub fn set_key(map: &LoroMap, key: &str, value: Option<&Value>) -> anyhow::Result<()> {
    let current = serde_json::to_value(map.get(key).map(|v| v.get_deep_value())).unwrap_or(Value::Null);
    match value.and_then(to_loro) {
        Some(lv) => {
            let new = serde_json::to_value(&lv).unwrap_or(Value::Null);
            // 4 and 4.0 are the same number to a reader; leave the stored one alone.
            if !same_value(&current, &new) {
                map.insert(key, lv)?;
            }
        }
        None => {
            if !current.is_null() {
                map.delete(key)?;
            }
        }
    }
    Ok(())
}

fn same_value(a: &Value, b: &Value) -> bool {
    match (a, b) {
        (Value::Number(x), Value::Number(y)) => x.as_f64() == y.as_f64(),
        _ => a == b,
    }
}

/// Rewrites a note's rows in `note_props`, and `notes.type_id`, from its props.
pub async fn index(db: &SqlitePool, note: &str, props: &Props) -> sqlx::Result<()> {
    let mut tx = db.begin().await?;
    index_in(&mut tx, note, props).await?;
    tx.commit().await
}

/// `index`, inside a transaction the caller owns (an import indexes as it writes).
pub async fn index_in(tx: &mut sqlx::SqliteConnection, note: &str, props: &Props) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM note_props WHERE note_id = ?").bind(note).execute(&mut *tx).await?;
    for (id, v) in &props.values {
        let rows: Vec<(i64, Option<String>, Option<f64>)> = match v {
            Value::String(s) => vec![(0, Some(s.clone()), None)],
            Value::Number(n) => vec![(0, None, n.as_f64())],
            Value::Array(items) => {
                items.iter().filter_map(Value::as_str).enumerate().map(|(i, s)| (i as i64, Some(s.to_owned()), None)).collect()
            }
            _ => vec![],
        };
        for (ord, text, num) in rows {
            sqlx::query("INSERT INTO note_props (note_id, prop_id, ord, text_value, num_value) VALUES (?, ?, ?, ?, ?)")
                .bind(note)
                .bind(id)
                .bind(ord)
                .bind(text)
                .bind(num)
                .execute(&mut *tx)
                .await?;
        }
    }
    sqlx::query("UPDATE notes SET type_id = ? WHERE id = ?").bind(&props.type_id).bind(note).execute(&mut *tx).await?;
    Ok(())
}

/// Indexes the properties of every note written before `note_props` existed. Runs at startup, once.
pub async fn backfill(state: &AppState) -> anyhow::Result<()> {
    let done: Option<String> = sqlx::query_scalar("SELECT value FROM settings WHERE key = ?")
        .bind(BACKFILLED)
        .fetch_optional(&state.db)
        .await?;
    if done.is_some() {
        return Ok(());
    }
    let ids: Vec<String> = sqlx::query_scalar("SELECT id FROM notes").fetch_all(&state.db).await?;
    for id in &ids {
        let props = match Uuid::parse_str(id) {
            Ok(uuid) => note_doc_props(state, uuid).await,
            Err(e) => Err(e.into()),
        };
        match props {
            Ok(props) => index(&state.db, id, &props).await?,
            Err(e) => tracing::error!("indexing properties of note {id}: {e:#}"),
        }
    }
    sqlx::query("INSERT INTO settings (key, value) VALUES (?, 'true')").bind(BACKFILLED).execute(&state.db).await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    const A: &str = "019b0000-0000-7000-8000-000000000001";
    const B: &str = "019b0000-0000-7000-8000-000000000002";

    #[test]
    fn indexes_what_the_rules_allow() {
        let raw = json!({
            "type": A,
            format!("p.{A}"): "Richard Powers",
            format!("p.{B}"): 4,
            "p.not-an-id": "x",
            "other": "y",
            "p.019b0000-0000-7000-8000-000000000003": true,
            "p.019b0000-0000-7000-8000-000000000004": "x".repeat(501),
            "p.019b0000-0000-7000-8000-000000000005": [A, B],
            "p.019b0000-0000-7000-8000-000000000006": { "a": 1 },
        });
        let props = Props::from_raw(raw.as_object().unwrap());
        assert_eq!(props.type_id.as_deref(), Some(A));
        assert_eq!(props.values.len(), 3);
        assert_eq!(props.search_words(), vec!["Richard Powers".to_owned()]);
        assert!(Props::from_raw(json!({ "type": "Book" }).as_object().unwrap()).type_id.is_none());
    }

    #[test]
    fn an_untouched_doc_has_no_map_and_stays_untouched() {
        let doc = LoroDoc::new();
        doc.get_text("body").insert(0, "hello").unwrap();
        doc.commit();
        let (vv, snapshot) = (doc.oplog_vv(), doc.export(loro::ExportMode::Snapshot).unwrap());
        assert_eq!(Props::from_doc(&doc), Props::default());
        assert!(raw_map(&doc).is_empty());
        doc.commit();
        assert_eq!(doc.oplog_vv(), vv);
        assert_eq!(doc.export(loro::ExportMode::Snapshot).unwrap(), snapshot);
        // Writing nothing through set_key is still writing nothing.
        set_key(&doc.get_map("props"), "type", None).unwrap();
        doc.commit();
        assert_eq!(doc.oplog_vv(), vv);
        set_key(&doc.get_map("props"), "type", Some(&json!(A))).unwrap();
        doc.commit();
        assert_ne!(doc.oplog_vv(), vv);
        assert_eq!(Props::from_doc(&doc).type_id.as_deref(), Some(A));
    }
}
