//! The #tags a note holds, by the lowercased words after their "#". The note's text is the only
//! source; `note_tags` (migration 0018) is an index of it, rewritten by the note's room when its
//! tags change, so a Tags page can list every tag with the notes that hold it.
//!
//! A tag is a "#" followed by a letter, then letters, digits, "_" "-" or "/" (`#work`, `#home/garden`;
//! `#2026-plans` doesn't count, starting with a digit). The "#" must sit at the start of a line or
//! after whitespace or "(". Not tags: Markdown headings ("# Title"), anything inside inline code,
//! fenced code blocks, [[wiki links]], or a URL's fragment. Tags compare case-insensitively; they
//! are stored and shown lowercased. The web editor draws them by the same definition (web/src/lib/tags.ts),
//! and both sides test the same set of examples.

use axum::{
    Json,
    extract::{Path, State},
};
use serde::Serialize;
use sqlx::{SqlitePool, sqlite::SqliteConnection};
use uuid::Uuid;

use crate::{AppState, auth::CurrentUser, error::{ApiResult, AppError}, rooms::note_body};

/// Settings key set once every note that predates `note_tags` has been indexed.
const BACKFILLED: &str = "tags_backfilled";

/// Blanks out the spans a "#" in them never starts a tag: [[wiki links]] and `inline code`.
/// The blanks keep the line's length, so offsets into it still line up.
fn mask(line: &str) -> String {
    let mut chars: Vec<char> = line.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        let end = if chars[i..].starts_with(&['[', '[']) {
            chars[i + 2..].iter().position(|&c| c == ']').map(|p| (i + 2 + p + 2).min(chars.len()))
        } else if chars[i] == '`' {
            chars[i + 1..].iter().position(|&c| c == '`').map(|p| i + 1 + p + 1)
        } else {
            None
        };
        if let Some(end) = end {
            for c in &mut chars[i..end] {
                *c = ' ';
            }
            i = end;
        } else {
            i += 1;
        }
    }
    chars.into_iter().collect()
}

/// Every #tag in a note's Markdown, as the lowercased words after their "#", each once.
pub fn parse(body: &str) -> Vec<String> {
    let mut out = Vec::new();
    // Lines inside a fenced code block hold no tags; the fence is its run of backticks or tildes.
    let mut fence: Option<char> = None;
    for line in body.lines() {
        let trimmed = line.trim_start();
        if let Some(mark) = fence {
            if trimmed.starts_with(mark) {
                fence = None;
            }
            continue;
        }
        if trimmed.starts_with("```") || trimmed.starts_with("~~~") {
            fence = Some(trimmed.as_bytes()[0] as char);
            continue;
        }
        let masked = mask(line);
        let b = masked.as_bytes();
        let mut i = 0;
        while i < b.len() {
            // The "#" starts a tag only at the start of a line or after whitespace or "(".
            if b[i] != b'#' || !(i == 0 || b[i - 1].is_ascii_whitespace() || b[i - 1] == b'(') {
                i += 1;
                continue;
            }
            // A letter to start, then letters, digits, "_" "-" or "/". A heading's "#" is followed
            // by a space or more "#", so it never matches.
            let mut j = i + 1;
            if j >= b.len() || !b[j].is_ascii_alphabetic() {
                i += 1;
                continue;
            }
            j += 1;
            while j < b.len() && (b[j].is_ascii_alphanumeric() || b[j] == b'_' || b[j] == b'-' || b[j] == b'/') {
                j += 1;
            }
            let tag = masked[i + 1..j].to_lowercase();
            if !out.contains(&tag) {
                out.push(tag);
            }
            i = j;
        }
    }
    out
}

/// Replaces a note's rows in `note_tags` with `tags`, in one transaction.
pub async fn index(db: &SqlitePool, note: &str, tags: &[String]) -> sqlx::Result<()> {
    let mut tx = db.begin().await?;
    index_in(&mut tx, note, tags).await?;
    tx.commit().await
}

/// `index` inside a transaction the caller already has, e.g. an import's.
pub async fn index_in(tx: &mut SqliteConnection, note: &str, tags: &[String]) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM note_tags WHERE note_id = ?").bind(note).execute(&mut *tx).await?;
    for t in tags {
        sqlx::query("INSERT INTO note_tags (note_id, tag) VALUES (?, ?)").bind(note).bind(t).execute(&mut *tx).await?;
    }
    Ok(())
}

/// Indexes the tags of every note written before `note_tags` existed. Runs at startup, once.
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
            Err(e) => tracing::error!("indexing tags of note {id}: {e:#}"),
        }
    }
    sqlx::query("INSERT INTO settings (key, value) VALUES (?, 'true')").bind(BACKFILLED).execute(&state.db).await?;
    if !ids.is_empty() {
        tracing::info!("indexed tags of {} notes", ids.len());
    }
    Ok(())
}

/// A tag and how many notes hold it.
#[derive(Serialize)]
pub struct Tag {
    pub tag: String,
    pub count: i64,
}

/// `GET /api/tags`: every tag with its count, over the notes the caller can see and not trashed,
/// sorted by tag.
pub async fn list(State(state): State<AppState>, CurrentUser(me): CurrentUser) -> ApiResult<Json<Vec<Tag>>> {
    let rows: Vec<(String, i64)> = sqlx::query_as(concat!(
        crate::search::visible_notes!(),
        "SELECT t.tag, COUNT(*) FROM note_tags t JOIN notes n ON n.id = t.note_id
         WHERE n.deleted_at IS NULL AND n.id IN (SELECT id FROM visible)
         GROUP BY t.tag ORDER BY t.tag"
    ))
    .bind(&me.id)
    .fetch_all(&state.db)
    .await?;
    Ok(Json(rows.into_iter().map(|(tag, count)| Tag { tag, count }).collect()))
}

/// A note a tag's page lists: enough to show a row and open it.
#[derive(Serialize)]
pub struct TagNote {
    pub id: String,
    pub title: String,
    pub notebook_id: Option<String>,
    pub updated_at: i64,
}

/// `GET /api/tags/{tag}/notes`: the notes holding `tag`, newest first; only the ones the caller
/// can see, as in /tree. Tags can hold "/" (like #home/garden), so the route is a catch-all and
/// the tag and its "notes" suffix are split here.
pub async fn tag_notes(State(state): State<AppState>, CurrentUser(me): CurrentUser, Path(tail): Path<String>) -> ApiResult<Json<Vec<TagNote>>> {
    let Some(tag) = tail.strip_suffix("/notes") else {
        return Err(AppError::NotFound);
    };
    if tag.is_empty() {
        return Err(AppError::NotFound);
    }
    let rows: Vec<(String, String, Option<String>, i64)> = sqlx::query_as(concat!(
        crate::search::visible_notes!(),
        "SELECT n.id, n.title, n.notebook_id, n.updated_at
         FROM note_tags t JOIN notes n ON n.id = t.note_id
         WHERE t.tag = ?2 AND n.deleted_at IS NULL AND n.id IN (SELECT id FROM visible)
         ORDER BY n.updated_at DESC"
    ))
    .bind(&me.id)
    .bind(tag.to_lowercase())
    .fetch_all(&state.db)
    .await?;
    Ok(Json(
        rows.into_iter()
            .map(|(id, title, notebook_id, updated_at)| TagNote { id, title, notebook_id, updated_at })
            .collect(),
    ))
}

#[cfg(test)]
mod tests {
    use super::parse;

    /// The examples both sides test, kept in [tags.rs] and web/src/lib/tags.ts side by side.
    #[test]
    fn tags_are_words_after_a_hash() {
        // A tag: a letter, then letters, digits, "_" "-" or "/".
        assert_eq!(parse("#work"), vec!["work"]);
        assert_eq!(parse("buy milk #work #groceries"), vec!["work", "groceries"]);
        assert_eq!(parse("#home/garden"), vec!["home/garden"]);
        assert_eq!(parse("plan (for #2026-plans)? no: (#work-days_2)"), vec!["work-days_2"]);
        // The "#" starts a line or follows whitespace or "(".
        assert_eq!(parse("text #tag"), vec!["tag"]);
        // A digit first doesn't count.
        assert_eq!(parse("#2026-plans"), Vec::<String>::new());
        // Markdown headings aren't tags.
        assert_eq!(parse("# Title\n## Second\n####### x"), Vec::<String>::new());
        // Code holds none, inline or fenced.
        assert_eq!(parse("run `#work` now"), Vec::<String>::new());
        assert_eq!(parse("run `#work` and #real now"), vec!["real"]);
        assert_eq!(parse("```\n#notatag\n```\n#real"), vec!["real"]);
        // A URL's fragment isn't one.
        assert_eq!(parse("see https://x.com/#frag"), Vec::<String>::new());
        // Nor is one inside a [[wiki link]].
        assert_eq!(parse("[[see #wiki]] and [[Note]]"), Vec::<String>::new());
        // Tags compare case-insensitively and are stored lowercased, each once.
        assert_eq!(parse("#Work then #work then #WORK"), vec!["work"]);
    }
}