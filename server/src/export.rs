//! Plain Markdown copies of every note under `data/export`, and a notebook as a zip. See "Plain
//! Markdown copies" in docs/DESIGN.md.
//!
//! One background task keeps the folder in step with the database. Edits and tree changes wake it;
//! it waits a moment so a burst of typing becomes one write, then compares what should exist with
//! what does. A copy's modified time is set to its note's `updated_at`, so a copy whose time differs
//! is stale. Anything at a path no live note wants (old titles, moves, trash) is removed.

use std::{
    collections::{HashMap, HashSet},
    path::{Component, Path, PathBuf},
    time::{Duration, UNIX_EPOCH},
};

use axum::{
    extract::State,
    http::{HeaderMap, header},
    response::IntoResponse,
};
use tokio::sync::Notify;
use uuid::Uuid;

use crate::{
    AppState,
    auth::CurrentUser,
    error::{ApiResult, AppError},
    perms::Role,
    util::new_id,
};

/// How long after a change the copies are brought up to date.
const DELAY: Duration = Duration::from_secs(2);

#[derive(Default)]
pub struct Exporter {
    wake: Notify,
}

impl Exporter {
    /// Asks for the copies to be brought up to date shortly. Cheap; call it after any change.
    pub fn changed(&self) {
        self.wake.notify_one();
    }
}

/// Runs the export task: once at startup, so existing notes get copies, then after each change.
pub fn spawn(state: AppState) {
    tokio::spawn(async move {
        loop {
            if let Err(e) = sync(&state).await {
                tracing::error!("writing Markdown copies: {e:#}");
            }
            state.export.wake.notified().await;
            tokio::time::sleep(DELAY).await;
        }
    });
}

pub fn root(data_dir: &Path) -> PathBuf {
    data_dir.join("export")
}

/// A title or name as a file name: no path separators or characters Windows refuses, no leading dot,
/// and short enough for any file system.
fn safe_name(name: &str, fallback: &str) -> String {
    let replaced: String = name
        .chars()
        .map(|c| if c.is_control() || matches!(c, '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|') { ' ' } else { c })
        .collect();
    let joined = replaced.split_whitespace().collect::<Vec<_>>().join(" ");
    let mut out = String::new();
    for c in joined.trim_matches(['.', ' ']).chars() {
        if out.len() + c.len_utf8() > 100 {
            break;
        }
        out.push(c);
    }
    let out = out.trim_end_matches(['.', ' ']);
    if out.is_empty() { fallback.into() } else { out.into() }
}

/// The end of an id, which is its random part for UUIDv7, so it tells apart notes made in the same minute.
fn short_id(id: &str) -> &str {
    &id[id.len().saturating_sub(8)..]
}

fn note_file(title: &str, id: &str) -> String {
    format!("{} ({}).md", safe_name(title, "Untitled"), short_id(id))
}

fn attachment_file(filename: &str, id: &str) -> String {
    let name = safe_name(filename, "attachment");
    match name.rsplit_once('.') {
        Some((stem, ext)) if !stem.is_empty() && !ext.contains(' ') => format!("{stem} ({}).{ext}", short_id(id)),
        _ => format!("{name} ({})", short_id(id)),
    }
}

/// `to` relative to the folder `from`, with `/` separators.
fn relative(from: &Path, to: &Path) -> String {
    let from: Vec<Component> = from.components().collect();
    let to: Vec<Component> = to.components().collect();
    let common = from.iter().zip(&to).take_while(|(a, b)| a == b).count();
    let mut parts: Vec<String> = vec!["..".into(); from.len() - common];
    parts.extend(to[common..].iter().map(|c| c.as_os_str().to_string_lossy().into_owned()));
    parts.join("/")
}

/// Escapes what would end or break a Markdown link destination.
fn link_path(path: &str) -> String {
    let mut out = String::new();
    for c in path.chars() {
        match c {
            ' ' | '(' | ')' | '<' | '>' | '[' | ']' | '%' | '#' | '?' => out.push_str(&format!("%{:02X}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

/// Points `](att:<id>)` links at the copied files, relative to the note's folder.
fn rewrite_links(body: &str, dir: &Path, attachments: &HashMap<String, PathBuf>) -> String {
    let mut out = String::with_capacity(body.len());
    let mut rest = body;
    while let Some(at) = rest.find("](att:") {
        let (before, after) = rest.split_at(at + 2);
        out.push_str(before);
        let id = after.get(4..40).unwrap_or("");
        match attachments.get(id) {
            Some(path) => {
                out.push_str(&link_path(&relative(dir, path)));
                rest = &after[40..];
            }
            None => rest = after,
        }
    }
    out.push_str(rest);
    out
}

/// A note's modified time as the zip entry's own, read as UTC like the zip format itself. Notes
/// older than zips go (before 1980) fall back to the default.
fn zip_time(modified: i64) -> zip::DateTime {
    let Ok(at) = time::OffsetDateTime::from_unix_timestamp(modified.div_euclid(1000)) else {
        return zip::DateTime::default_for_write();
    };
    let at = at.to_offset(time::UtcOffset::UTC);
    match time::Month::try_from(at.month()) {
        Ok(month) => zip::DateTime::from_date_and_time(
            at.year().try_into().unwrap_or(1980),
            month.into(),
            at.day(),
            at.hour(),
            at.minute(),
            at.second(),
        )
        .unwrap_or_else(|_| zip::DateTime::default_for_write()),
        Err(_) => zip::DateTime::default_for_write(),
    }
}

fn mtime_ms(meta: &std::fs::Metadata) -> Option<i64> {
    Some(meta.modified().ok()?.duration_since(UNIX_EPOCH).ok()?.as_millis() as i64)
}

/// Writes through a temporary file and a rename, so a reader never sees half a copy.
fn write_atomic(path: &Path, bytes: &[u8], modified: Option<i64>) -> std::io::Result<()> {
    let dir = path.parent().expect("export paths have a folder");
    std::fs::create_dir_all(dir)?;
    let tmp = dir.join(format!(".{}.tmp", new_id()));
    let written = (|| {
        std::fs::write(&tmp, bytes)?;
        if let Some(ms) = modified {
            let file = std::fs::File::options().write(true).open(&tmp)?;
            file.set_modified(UNIX_EPOCH + Duration::from_millis(ms.max(0) as u64))?;
        }
        std::fs::rename(&tmp, path)
    })();
    if written.is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
    written
}

/// `GET /notebooks/{id}/export`: the notebook and everything visible inside it, as a zip of
/// Markdown the app's Import reads back. One folder named after the notebook, one .md per note
/// (trashed notes skipped), sub-notebooks as folders, and each note's attachments in an
/// `attachments` folder beside it, with `att:` links rewritten to point there.
pub async fn notebook_zip(state: AppState, notebook_id: &str, user_id: &str) -> ApiResult<(String, Vec<u8>)> {
    let nb = sqlx::query_as::<_, (String, Option<i64>)>("SELECT name, deleted_at FROM notebooks WHERE id = ?1")
        .bind(notebook_id)
        .fetch_optional(&state.db)
        .await?;
    let (name, deleted) = nb.ok_or(AppError::NotFound)?;
    if deleted.is_some() {
        return Err(AppError::NotFound);
    }
    crate::tree::require_notebook(&state, user_id, notebook_id, Role::Viewer).await?;

    // Every notebook the caller can see, so sub-notebooks can be checked one by one.
    let all: Vec<(String, Option<String>, String)> =
        sqlx::query_as("SELECT id, parent_id, name FROM notebooks WHERE deleted_at IS NULL")
            .fetch_all(&state.db)
            .await?;
    // The full chains include the top notebook's own name, which the zip's folder already is.
    let dirs = notebook_dirs(&all);
    // The same safe name as the plain copies: a "/" or ".." in a notebook name must not become a path in the zip.
    let top = safe_name(&name, "Notebook");
    let visible: HashSet<&str> = futures_util::future::join_all(
        all.iter()
            .filter(|(id, ..)| id != notebook_id)
            .map(|(id, _, _)| async { if crate::perms::notebook_role(&state.db, user_id, id).await.ok().flatten().is_some() { Some(id.as_str()) } else { None } }),
    )
    .await
    .into_iter()
    .flatten()
    .collect();
    // The notebook itself and everything visible under it, recursively.
    let mut wanted = HashSet::from([notebook_id.to_owned()]);
    let mut todo = vec![notebook_id.to_owned()];
    while let Some(id) = todo.pop() {
        for (nb_id, parent, _) in &all {
            if parent.as_deref() == Some(id.as_str()) && visible.contains(nb_id.as_str()) && wanted.insert(nb_id.clone()) {
                todo.push(nb_id.clone());
            }
        }
    }

    // The notes inside, newest first, like the app's lists.
    let wanted: Vec<String> = wanted.into_iter().collect();
    let root = notebook_id.to_owned();
    let notes: Vec<(String, String, Option<String>, i64, String)> = sqlx::query_as(
        "SELECT n.id, n.title, n.notebook_id, n.updated_at, n.owner_id FROM notes n
         WHERE n.deleted_at IS NULL AND n.notebook_id IN (SELECT value FROM json_each(?1)) ORDER BY n.updated_at DESC",
    )
    .bind(serde_json::to_string(&wanted)?)
    .fetch_all(&state.db)
    .await?;
    // Where each file goes in the zip: `<top>/<notebook path>/…`, the same names the plain copies use.
    let paths: HashMap<&str, PathBuf> = notes
        .iter()
        .map(|(id, title, notebook_id, _, _)| {
            // The top notebook's own notes sit in the zip's root folder, not a subfolder; the
            // chains below it carry their own names, without the top's.
            let sub = match notebook_id.as_deref() {
                Some(nb) if nb != root => dirs
                    .get(nb)
                    .map(|chain| {
                        let parts: Vec<String> = chain.iter().skip(1).map(|c| c.to_string_lossy().into_owned()).collect();
                        parts.join("/")
                    })
                    .unwrap_or_default(),
                _ => String::new(),
            };
            let path = if sub.is_empty() { note_file(title, id) } else { format!("{sub}/{}", note_file(title, id)) };
            (id.as_str(), PathBuf::from(path))
        })
        .collect();
    // Each attachment's place next to its note (for the links) and its blob (for the file itself).
    let attachments: Vec<(String, String, PathBuf, String)> = {
        let rows: Vec<(String, String, String, String)> = sqlx::query_as(
            "SELECT a.id, a.note_id, a.filename, a.sha256 FROM attachments a
             WHERE a.note_id IN (SELECT value FROM json_each(?1))",
        )
        .bind(serde_json::to_string(&notes.iter().map(|(id, ..)| id.as_str()).collect::<Vec<_>>())?)
        .fetch_all(&state.db)
        .await?;
        rows.into_iter()
            .filter_map(|(id, note, filename, sha)| {
                let dir = paths.get(note.as_str())?.parent()?;
                let path = dir.join("attachments").join(attachment_file(&filename, &id));
                Some((id, sha, path.clone(), path.to_string_lossy().into_owned()))
            })
            .collect()
    };
    let attachment_paths: HashMap<String, PathBuf> =
        attachments.iter().map(|(id, _, path, _)| (id.clone(), path.clone())).collect();

    // Each note's Markdown, with its `att:` links pointing at its attachment's place in the zip.
    // A blank note has nothing to export, like the plain copies.
    let mut entries: Vec<(String, Vec<u8>, zip::DateTime)> = Vec::new();
    let types = crate::types::all_live(&state.db).await?;
    for (id, _, _, updated_at, owner) in &notes {
        let Ok(note_id) = Uuid::parse_str(id) else { continue };
        let (body, props) = match crate::rooms::note_content(&state, note_id).await {
            Ok(content) => content,
            Err(e) => {
                tracing::warn!("reading note {id} for the export zip: {e:#}");
                continue;
            }
        };
        if body.trim().is_empty() {
            continue;
        }
        let path = &paths[id.as_str()];
        let mut text = rewrite_links(&body, path.parent().unwrap_or(Path::new("")), &attachment_paths);
        if let Some(t) = props.type_id.as_ref().and_then(|t| types.get(&(owner.clone(), t.clone()))) {
            let titles = crate::types::live_titles(&state.db, &props, t).await.unwrap_or_default();
            text = format!("{}{text}", crate::types::front_matter(t, &props, &titles));
        }
        entries.push((path.to_string_lossy().into_owned(), text.into_bytes(), zip_time(*updated_at)));
    }

    // The attachments themselves come from their blobs, off the async runtime: a blob that's
    // missing is skipped with a warning, never a failure.
    let data_dir = state.config.data_dir.clone();
    let (bytes, skipped) = tokio::task::spawn_blocking(move || write_zip(&top, &entries, &attachments, &data_dir))
        .await
        .map_err(|e| AppError::Internal(anyhow::anyhow!("the export zip task died: {e}")))??;
    for id in skipped {
        tracing::warn!("an attachment of notebook {notebook_id} wasn't in the export zip, its blob is missing: {id}");
    }
    Ok((name, bytes))
}

/// Writes the zip: the note entries as given, then each attachment's blob by id and path.
/// Returns the ids whose blob was missing.
fn write_zip(
    top: &str,
    entries: &[(String, Vec<u8>, zip::DateTime)],
    attachments: &[(String, String, PathBuf, String)],
    data_dir: &Path,
) -> anyhow::Result<(Vec<u8>, Vec<String>)> {
    use std::io::Write;
    let mut zip = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
    let mut skipped = Vec::new();
    let mut add = |rel: String, bytes: &[u8], when: zip::DateTime| -> Result<(), zip::result::ZipError> {
        let options = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated)
            .last_modified_time(when);
        zip.start_file(rel, options)?;
        zip.write_all(bytes).map_err(zip::result::ZipError::Io)
    };
    for (rel, bytes, when) in entries {
        add(format!("{top}/{rel}"), bytes, *when).map_err(|e| anyhow::anyhow!("zipping {top}: {e}"))?;
    }
    for (id, sha, _, rel) in attachments {
        let id = id.clone();
        let blob = crate::attachments::blob_path(data_dir, sha);
        match std::fs::read(&blob) {
            Ok(bytes) => {
                add(format!("{top}/{rel}"), &bytes, zip::DateTime::default_for_write())
                    .map_err(|e| anyhow::anyhow!("zipping {top}: {e}"))?;
            }
            Err(e) => {
                tracing::warn!("skipping attachment {id} in the export zip, its blob isn't there: {e}");
                skipped.push(id);
            }
        }
    }
    let bytes = zip
        .finish()
        .map_err(|e| anyhow::anyhow!("finishing the export zip of {top}: {e}"))?
        .into_inner();
    Ok((bytes, skipped))
}

/// `GET /notebooks/{id}/export`: the notebook as a downloadable zip. See `notebook_zip`.
///
/// The zip re-imports with the app's own Import: one folder named after the notebook, .md per
/// note, sub-notebooks as folders, attachments beside the notes that use them.
pub async fn download(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    axum::extract::Path(id): axum::extract::Path<String>,
) -> ApiResult<axum::response::Response> {
    let (name, bytes) = notebook_zip(state, &id, &me.id).await?;
    let ascii: String = name
        .chars()
        .map(|c| if c.is_ascii_graphic() && c != '"' && c != '\\' { c } else { '_' })
        .collect();
    let ascii = if ascii.trim().is_empty() { "notebook.zip".to_owned() } else { format!("{ascii}.zip") };
    // The real name, any language, for clients that read RFC 5987; the ASCII one for the rest.
    let utf8: String =
        name.bytes().map(|b| if b.is_ascii_alphanumeric() || b"!#$&+-.^_`|~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") }).collect();
    let mut headers = HeaderMap::new();
    headers.insert(
        header::CONTENT_DISPOSITION,
        format!("attachment; filename=\"{ascii}\"; filename*=UTF-8''{utf8}").parse().unwrap(),
    );
    let res = axum::response::Response::builder()
        .header(header::CONTENT_TYPE, "application/zip")
        .header(header::CACHE_CONTROL, "no-store")
        .header(header::X_CONTENT_TYPE_OPTIONS, "nosniff")
        .body(axum::body::Body::from(bytes))
        .map_err(|e| AppError::Internal(anyhow::anyhow!("building the export response: {e}")))?;
    Ok((headers, res).into_response())
}


/// Every file under the export folder with its modified time, plus the folders, deepest first.
fn walk(root: &Path) -> std::io::Result<(HashMap<PathBuf, Option<i64>>, Vec<PathBuf>)> {
    let mut files = HashMap::new();
    let mut dirs = Vec::new();
    let mut todo = vec![root.to_path_buf()];
    while let Some(dir) = todo.pop() {
        let entries = match std::fs::read_dir(&dir) {
            Ok(entries) => entries,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => continue,
            Err(e) => return Err(e),
        };
        for entry in entries {
            let entry = entry?;
            let meta = entry.metadata()?;
            if meta.is_dir() {
                todo.push(entry.path());
                dirs.push(entry.path());
            } else if meta.is_file() {
                files.insert(entry.path(), mtime_ms(&meta));
            }
        }
    }
    dirs.sort_by_key(|d| std::cmp::Reverse(d.components().count()));
    Ok((files, dirs))
}

/// Removes copies no live note wants, and folders left empty. Files we didn't write are left alone.
fn clean(files: &HashMap<PathBuf, Option<i64>>, dirs: &[PathBuf], keep: &HashSet<PathBuf>) {
    for path in files.keys() {
        if keep.contains(path) {
            continue;
        }
        let name = path.file_name().unwrap_or_default().to_string_lossy();
        let in_attachments = path.parent().and_then(Path::file_name).is_some_and(|d| d == "attachments");
        let ours = name.ends_with(".md") || in_attachments || (name.starts_with('.') && name.ends_with(".tmp"));
        if ours && let Err(e) = std::fs::remove_file(path) {
            tracing::error!("removing old copy {}: {e}", path.display());
        }
    }
    for dir in dirs {
        // Fails when the folder isn't empty, which is fine.
        let _ = std::fs::remove_dir(dir);
    }
}

struct Note {
    id: String,
    owner: String,
    owner_id: String,
    notebook_id: Option<String>,
    title: String,
    updated_at: i64,
}

/// Each live notebook's folder, relative to its owner's folder.
fn notebook_dirs(notebooks: &[(String, Option<String>, String)]) -> HashMap<String, PathBuf> {
    let by_id: HashMap<&str, (Option<&str>, &str)> =
        notebooks.iter().map(|(id, parent, name)| (id.as_str(), (parent.as_deref(), name.as_str()))).collect();
    let mut dirs = HashMap::new();
    for (id, _, _) in notebooks {
        let mut names = Vec::new();
        let mut at = Some(id.as_str());
        // The depth limit only guards against a cycle in bad data.
        while let Some(nb) = at
            && names.len() < 64
        {
            let Some((parent, name)) = by_id.get(nb) else { break };
            names.push(safe_name(name, "Notebook"));
            at = *parent;
        }
        dirs.insert(id.clone(), names.into_iter().rev().collect());
    }
    dirs
}

/// Brings `data/export` in line with the database.
pub async fn sync(state: &AppState) -> anyhow::Result<()> {
    let root = root(&state.config.data_dir);
    // A typed note's copy also changes when its type does (a renamed property, a deleted type), so
    // the copy's time is the later of the two.
    let notes: Vec<(String, String, Option<String>, String, i64, String)> = sqlx::query_as(
        "SELECT n.id, u.username, n.notebook_id, n.title, MAX(n.updated_at, COALESCE(t.updated_at, 0)), n.owner_id
         FROM notes n JOIN users u ON u.id = n.owner_id
         LEFT JOIN note_types t ON t.id = n.type_id AND t.owner_id = n.owner_id AND t.deleted_at IS NULL
         WHERE n.deleted_at IS NULL",
    )
    .fetch_all(&state.db)
    .await?;
    let notebooks: Vec<(String, Option<String>, String)> =
        sqlx::query_as("SELECT id, parent_id, name FROM notebooks WHERE deleted_at IS NULL")
            .fetch_all(&state.db)
            .await?;
    let attachments: Vec<(String, String, String, String)> = sqlx::query_as(
        "SELECT a.id, a.note_id, a.filename, a.sha256
         FROM attachments a JOIN notes n ON n.id = a.note_id WHERE n.deleted_at IS NULL",
    )
    .fetch_all(&state.db)
    .await?;

    let notebook_dirs = notebook_dirs(&notebooks);
    let notes: Vec<Note> = notes
        .into_iter()
        .map(|(id, owner, notebook_id, title, updated_at, owner_id)| Note { id, owner, owner_id, notebook_id, title, updated_at })
        .collect();
    let paths: HashMap<&str, PathBuf> = notes
        .iter()
        .map(|n| {
            let mut dir = root.join(safe_name(&n.owner, "user"));
            if let Some(nb) = n.notebook_id.as_ref().and_then(|nb| notebook_dirs.get(nb)) {
                dir.push(nb);
            }
            (n.id.as_str(), dir.join(note_file(&n.title, &n.id)))
        })
        .collect();
    let attachment_paths: HashMap<String, PathBuf> = attachments
        .iter()
        .filter_map(|(id, note, filename, _)| {
            let dir = paths.get(note.as_str())?.parent()?;
            Some((id.clone(), dir.join("attachments").join(attachment_file(filename, id))))
        })
        .collect();

    let types = crate::types::all_live(&state.db).await?;
    let walk_root = root.clone();
    let (files, dirs) = tokio::task::spawn_blocking(move || walk(&walk_root)).await??;

    let mut keep = HashSet::new();
    let mut kept_notes = HashSet::new();
    for note in &notes {
        let path = &paths[note.id.as_str()];
        if files.get(path).copied().flatten() == Some(note.updated_at) {
            keep.insert(path.clone());
            kept_notes.insert(note.id.as_str());
            continue;
        }
        let written = async {
            let (body, props) = crate::rooms::note_content(state, Uuid::parse_str(&note.id)?).await?;
            if body.trim().is_empty() {
                return anyhow::Ok(false);
            }
            let mut text = rewrite_links(&body, path.parent().unwrap(), &attachment_paths);
            if let Some(t) = props.type_id.as_ref().and_then(|t| types.get(&(note.owner_id.clone(), t.clone()))) {
                let titles = crate::types::live_titles(&state.db, &props, t).await.unwrap_or_default();
                text = format!("{}{text}", crate::types::front_matter(t, &props, &titles));
            }
            let (path, at) = (path.clone(), note.updated_at);
            tokio::task::spawn_blocking(move || write_atomic(&path, text.as_bytes(), Some(at))).await??;
            Ok(true)
        }
        .await;
        match written {
            Ok(true) => {
                keep.insert(path.clone());
                kept_notes.insert(note.id.as_str());
            }
            // A blank note has no copy until something is typed.
            Ok(false) => {}
            Err(e) => {
                // Keep the old copy rather than losing it to a failed write.
                keep.insert(path.clone());
                tracing::error!("writing copy of note {}: {e:#}", note.id);
            }
        }
    }

    for (id, note, _, sha) in &attachments {
        if !kept_notes.contains(note.as_str()) {
            continue;
        }
        let Some(path) = attachment_paths.get(id) else { continue };
        keep.insert(path.clone());
        if files.contains_key(path) {
            continue;
        }
        let blob = crate::attachments::blob_path(&state.config.data_dir, sha);
        let path = path.clone();
        let copied = tokio::task::spawn_blocking(move || write_atomic(&path, &std::fs::read(&blob)?, None)).await;
        match copied {
            Ok(Ok(())) => {}
            Ok(Err(e)) => tracing::error!("copying attachment {id}: {e}"),
            Err(e) => tracing::error!("copying attachment {id}: {e}"),
        }
    }

    tokio::task::spawn_blocking(move || clean(&files, &dirs, &keep)).await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_are_safe_files() {
        assert_eq!(safe_name("a/b: c?", "x"), "a b c");
        assert_eq!(safe_name("  ..hidden. ", "x"), "hidden");
        assert_eq!(safe_name("", "Untitled"), "Untitled");
        assert!(safe_name(&"é".repeat(200), "x").len() <= 100);
        let id = "01a0d056-667e-733b-a280-1d118b647773";
        assert_eq!(note_file("Groceries", id), "Groceries (8b647773).md");
        assert_eq!(attachment_file("photo.png", id), "photo (8b647773).png");
        assert_eq!(attachment_file("memo", id), "memo (8b647773)");
    }

    #[test]
    fn links_point_at_copies() {
        let id = "01a0d056-667e-733b-a280-1d118b647773";
        let dir = Path::new("/x/ann/Home");
        let atts = HashMap::from([(id.to_owned(), PathBuf::from("/x/ann/Home/attachments/my photo (8b647773).png"))]);
        let body = format!("# Trip\n![Beach](att:{id})\n![Gone](att:01a0d056-667e-733b-a280-000000000000)");
        assert_eq!(
            rewrite_links(&body, dir, &atts),
            "# Trip\n![Beach](attachments/my%20photo%20%288b647773%29.png)\n![Gone](att:01a0d056-667e-733b-a280-000000000000)"
        );
        assert_eq!(relative(Path::new("/x/ann/Home/Kitchen"), Path::new("/x/ann/Work/a.png")), "../../Work/a.png");
    }
}
