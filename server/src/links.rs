//! The [[wiki links]] a note holds, by the lowercased titles they point at. The note's text is
//! the only source; `note_links` (migration 0017) is an index of it, rewritten by the note's room
//! when its links change, so a note can list what links to it ("Linked From").

use sqlx::{SqlitePool, sqlite::SqliteConnection};
use uuid::Uuid;

use crate::{AppState, rooms::note_body};

/// Settings key set once every note that predates `note_links` has been indexed.
const BACKFILLED: &str = "links_backfilled";

/// Every [[wiki link]] in a note's Markdown, as the lowercased titles they point at, each once.
/// `[[Title]]` and `[[Title|alias]]` both count, read the way the editor draws them: the part
/// before the pipe, trimmed and lowercased. The words between the brackets hold at least one
/// character and no brackets, as in the editor's pattern.
pub fn parse(body: &str) -> Vec<String> {
    let mut out = Vec::new();
    for line in body.lines() {
        let b = line.as_bytes();
        let mut i = 0;
        while i + 1 < b.len() {
            if b[i] != b'[' || b[i + 1] != b'[' {
                i += 1;
                continue;
            }
            let mut j = i + 2;
            while j < b.len() && b[j] != b'[' && b[j] != b']' {
                j += 1;
            }
            // The editor's `[[` with its closing `]]`, or a step in: a stray bracket isn't a link.
            if j > i + 2 && line[j..].starts_with("]]") {
                let raw = &line[i + 2..j];
                let target = raw.split_once('|').map_or(raw, |(title, _)| title).trim().to_lowercase();
                if !target.is_empty() && !out.contains(&target) {
                    out.push(target);
                }
                i = j + 2;
            } else {
                i += 1;
            }
        }
    }
    out
}

/// Replaces a note's rows in `note_links` with `targets`, in one transaction.
pub async fn index(db: &SqlitePool, note: &str, targets: &[String]) -> sqlx::Result<()> {
    let mut tx = db.begin().await?;
    index_in(&mut tx, note, targets).await?;
    tx.commit().await
}

/// `index` inside a transaction the caller already has, e.g. an import's.
pub async fn index_in(tx: &mut SqliteConnection, note: &str, targets: &[String]) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM note_links WHERE note_id = ?").bind(note).execute(&mut *tx).await?;
    for t in targets {
        sqlx::query("INSERT INTO note_links (note_id, target) VALUES (?, ?)").bind(note).bind(t).execute(&mut *tx).await?;
    }
    Ok(())
}

/// Indexes the links of every note written before `note_links` existed. Runs at startup, once.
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
        let body = match Uuid::parse_str(id) {
            Ok(uuid) => note_body(state, uuid).await,
            Err(e) => Err(e.into()),
        };
        match body {
            Ok(body) => index(&state.db, id, &parse(&body)).await?,
            Err(e) => tracing::error!("indexing links of note {id}: {e:#}"),
        }
    }
    sqlx::query("INSERT INTO settings (key, value) VALUES (?, 'true')").bind(BACKFILLED).execute(&state.db).await?;
    if !ids.is_empty() {
        tracing::info!("indexed links of {} notes", ids.len());
    }
    Ok(())
}