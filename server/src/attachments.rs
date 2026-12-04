//! Images and voice recordings attached to notes. See "Attachments" in docs/DESIGN.md.

use std::path::{Path, PathBuf};

use axum::{
    Json,
    body::Body,
    extract::{Multipart, Path as UrlPath, Request, State},
    http::{HeaderValue, header},
    response::{IntoResponse, Response},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde::Serialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tower_http::services::ServeFile;

use crate::{
    AppState,
    auth::CurrentUser,
    error::{ApiResult, AppError},
    perms::Role,
    tree::require_note,
    util::{new_id, now_ms, parse_id},
};

/// Big enough for a long voice memo or an unscaled phone photo.
pub const MAX_UPLOAD: usize = 50 * 1024 * 1024;

#[derive(Serialize, sqlx::FromRow)]
pub struct Attachment {
    pub(crate) id: String,
    note_id: String,
    pub(crate) filename: String,
    mime: String,
    size: i64,
    #[serde(skip)]
    sha256: String,
}

pub(crate) fn blob_path(data_dir: &Path, sha: &str) -> PathBuf {
    data_dir.join("blobs").join(&sha[..2]).join(sha)
}

/// After a purge has removed its notes' attachment rows: deletes the stored files none of the
/// remaining attachments reference any more (the same bytes can sit in another note). A missing
/// file is fine; anything else is logged, since the rows are already gone either way.
pub(crate) async fn remove_orphan_blobs(db: &sqlx::SqlitePool, data_dir: &Path, shas: &[String]) {
    for sha in shas {
        // Only a definite "no row uses it" deletes the file; a failed lookup keeps it.
        let referenced: Result<i64, _> =
            sqlx::query_scalar("SELECT EXISTS(SELECT 1 FROM attachments WHERE sha256 = ?)").bind(sha).fetch_one(db).await;
        match referenced {
            Ok(0) => {}
            Ok(_) => continue,
            Err(e) => {
                tracing::warn!("checking the attachment blob {sha} failed, keeping it: {e}");
                continue;
            }
        }
        match tokio::fs::remove_file(blob_path(data_dir, sha)).await {
            Ok(()) => tracing::info!("removed the orphaned attachment blob {sha}"),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => tracing::warn!("removing the attachment blob {sha} failed: {e}"),
        }
    }
}

/// Any file may be attached; the 50 MB limit is the only gate. What a file *is* decides how it's
/// sent back (inline image, sandboxed PDF, or a named download) in `download`.

pub(crate) fn clean_filename(name: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or("").trim();
    let cleaned: String = base.chars().filter(|c| !c.is_control()).take(120).collect();
    if cleaned.is_empty() { "attachment".into() } else { cleaned }
}

/// Whether a file is a PDF, by its MIME type or name, for text extraction.
pub(crate) fn is_pdf(mime: &str, filename: &str) -> bool {
    mime == "application/pdf" || filename.to_ascii_lowercase().ends_with(".pdf")
}

/// The MIME type for a file name, for files that arrive without one (e.g. inside a zip).
pub(crate) fn mime_for(filename: &str) -> Option<&'static str> {
    let ext = filename.rsplit_once('.')?.1.to_ascii_lowercase();
    Some(match ext.as_str() {
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "webp" => "image/webp",
        "avif" => "image/avif",
        "heic" => "image/heic",
        "bmp" => "image/bmp",
        "mp3" => "audio/mpeg",
        "m4a" => "audio/mp4",
        "ogg" | "oga" => "audio/ogg",
        "opus" => "audio/opus",
        "wav" => "audio/wav",
        "webm" => "audio/webm",
        "flac" => "audio/flac",
        "mid" | "midi" => "audio/midi",
        "mp4" => "video/mp4",
        "mov" => "video/quicktime",
        "ogv" => "video/ogg",
        "pdf" => "application/pdf",
        "zip" => "application/zip",
        "7z" => "application/x-7z-compressed",
        "tar" => "application/x-tar",
        "gz" => "application/gzip",
        "txt" => "text/plain",
        "csv" => "text/csv",
        "html" | "htm" => "text/html",
        "json" => "application/json",
        "xml" => "application/xml",
        "epub" => "application/epub+zip",
        "doc" => "application/msword",
        "docx" => "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" => "application/vnd.ms-excel",
        "xlsx" => "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" => "application/vnd.ms-powerpoint",
        "pptx" => "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        _ => return None,
    })
}

/// Stores a file for a note by content hash and records it; the attachment's link is
/// `[filename](att:id)`. Any type is allowed; the 50 MB limit is the only gate.
pub(crate) async fn store_file(
    state: &AppState,
    note_id: &str,
    uploader_id: &str,
    mime: &str,
    filename: &str,
    bytes: &[u8],
) -> ApiResult<Attachment> {
    if bytes.is_empty() {
        return Err(AppError::BadRequest("The file is empty".into()));
    }
    if bytes.len() > MAX_UPLOAD {
        return Err(AppError::BadRequest("Attachments can be up to 50 MB".into()));
    }
    let sha = store_blob(state, bytes).await?;
    let att = Attachment {
        id: new_id(),
        note_id: note_id.to_owned(),
        filename: clean_filename(filename),
        mime: mime.to_owned(),
        size: bytes.len() as i64,
        sha256: sha,
    };
    sqlx::query(
        "INSERT INTO attachments (id, note_id, uploader_id, filename, mime, size, sha256, created_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .bind(&att.id)
    .bind(&att.note_id)
    .bind(uploader_id)
    .bind(&att.filename)
    .bind(&att.mime)
    .bind(att.size)
    .bind(&att.sha256)
    .bind(now_ms())
    .execute(&state.db)
    .await?;
    Ok(att)
}

/// Stores bytes already in memory by content hash and returns the hash.
pub(crate) async fn store_blob(state: &AppState, bytes: &[u8]) -> std::io::Result<String> {
    let sha: String = Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect();
    let dest = blob_path(&state.config.data_dir, &sha);
    if tokio::fs::try_exists(&dest).await? {
        return Ok(sha);
    }
    tokio::fs::create_dir_all(dest.parent().unwrap()).await?;
    let tmp_dir = state.config.data_dir.join("blobs").join("tmp");
    tokio::fs::create_dir_all(&tmp_dir).await?;
    let tmp = tmp_dir.join(new_id());
    tokio::fs::write(&tmp, bytes).await?;
    tokio::fs::rename(&tmp, &dest).await?;
    Ok(sha)
}

/// Looks up an attachment the caller can at least read.
async fn find(state: &AppState, user_id: &str, id: &str, min: Role) -> ApiResult<Attachment> {
    let id = parse_id(id).ok_or(AppError::NotFound)?;
    let att: Attachment =
        sqlx::query_as("SELECT id, note_id, filename, mime, size, sha256 FROM attachments WHERE id = ?")
            .bind(&id)
            .fetch_optional(&state.db)
            .await?
            .ok_or(AppError::NotFound)?;
    require_note(state, user_id, &att.note_id, min).await?;
    Ok(att)
}

/// Kicks off background text extraction for a freshly uploaded PDF; never blocks or fails the upload.
pub(crate) fn maybe_extract(state: &AppState, att: &Attachment, bytes: &[u8]) {
    if is_pdf(&att.mime, &att.filename) {
        tokio::spawn(crate::pdftext::extract_and_store(state.clone(), att.id.clone(), bytes.to_vec()));
    }
}

/// `POST /attachments`, multipart with `note_id` then `file`. Stores the file by content hash.
pub async fn upload(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    mut form: Multipart,
) -> ApiResult<Json<Attachment>> {
    let bad = |m: &str| AppError::BadRequest(m.into());
    let mut note_id = None;
    while let Some(field) = form.next_field().await.map_err(|e| bad(&e.body_text()))? {
        match field.name() {
            Some("note_id") => {
                let text = field.text().await.map_err(|e| bad(&e.body_text()))?;
                let id = parse_id(&text).ok_or_else(|| bad("Unknown note"))?;
                require_note(&state, &me.id, &id, Role::Editor).await?;
                note_id = Some(id);
            }
            Some("file") => {
                // note_id comes first so nothing is written for a note the caller can't edit.
                let note_id = note_id.take().ok_or_else(|| bad("Send note_id before the file"))?;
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
                let att = store_file(&state, &note_id, &me.id, &mime, &filename, &bytes).await?;
                maybe_extract(&state, &att, &bytes);
                return Ok(Json(att));
            }
            _ => {}
        }
    }
    Err(bad("Missing file"))
}

/// `GET /attachments/:id/meta`: what kind of file it is, so the editor picks image or audio.
pub async fn meta(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    UrlPath(id): UrlPath<String>,
) -> ApiResult<Json<Attachment>> {
    Ok(Json(find(&state, &me.id, &id, Role::Viewer).await?))
}

/// `GET /attachments/:id`: the file itself. Supports Range requests, which Safari needs for audio.
pub async fn download(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    UrlPath(id): UrlPath<String>,
    req: Request,
) -> ApiResult<Response> {
    let att = find(&state, &me.id, &id, Role::Viewer).await?;
    let mime: mime::Mime = att.mime.parse().unwrap_or(mime::APPLICATION_OCTET_STREAM);
    let path = blob_path(&state.config.data_dir, &att.sha256);
    let mut res = ServeFile::new_with_mime(path, &mime)
        .try_call(req)
        .await
        .map_err(anyhow::Error::from)?
        .map(Body::new);
    let headers = res.headers_mut();
    // An attachment id always points at the same bytes.
    headers.insert(header::CACHE_CONTROL, HeaderValue::from_static("private, max-age=31536000, immutable"));
    headers.insert("x-content-type-options", HeaderValue::from_static("nosniff"));
    // What the browser does with it: an image or recording shows inline; a PDF opens in the viewer,
    // sandboxed, so its scripts can't reach the app; anything else is a named download, so an
    // uploaded HTML or SVG file never runs on the app's origin.
    let inline_media = att.mime.starts_with("image/") && att.mime != "image/svg+xml" || att.mime.starts_with("audio/");
    if att.mime == "application/pdf" {
        headers.insert(header::CONTENT_SECURITY_POLICY, HeaderValue::from_static("sandbox"));
    } else if !inline_media {
        let name: String = att.filename.chars().filter(|c| c.is_ascii() && *c != '"' && *c != '\\').collect();
        let name = if name.is_empty() { "download".to_owned() } else { name };
        // The real name, any language, for clients that read RFC 5987; the ASCII one for the rest.
        let utf8: String = att
            .filename
            .bytes()
            .map(|b| if b.is_ascii_alphanumeric() || b"!#$&+-.^_`|~".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") })
            .collect();
        headers.insert(header::CONTENT_DISPOSITION, format!("attachment; filename=\"{name}\"; filename*=UTF-8''{utf8}").parse().unwrap());
    }
    Ok(res.into_response())
}

/// `POST /attachments/:id/transcribe`: sends a recording to the configured speech-to-text endpoint.
pub async fn transcribe(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    UrlPath(id): UrlPath<String>,
) -> ApiResult<Json<Value>> {
    let att = find(&state, &me.id, &id, Role::Editor).await?;
    let Some(whisper) = state.whisper.read().await.clone() else {
        return Err(AppError::Conflict("Transcription isn't set up on this server".into()));
    };
    if !att.mime.starts_with("audio/") {
        return Err(AppError::BadRequest("Only recordings can be transcribed".into()));
    }
    let blob = blob_path(&state.config.data_dir, &att.sha256);
    let bytes = tokio::fs::read(&blob).await?;
    let mut res = send_recording(&state, &whisper, bytes, &att.filename, &att.mime).await?;
    // Some local servers (whisper.cpp and the like) only read WAV. Convert and try once more.
    if !res.status().is_success() && att.mime != "audio/wav" {
        let status = res.status();
        let body = res.text().await.unwrap_or_default();
        tracing::info!("transcription failed with {status}, retrying as WAV: {body}");
        let wav = to_wav(&blob).await.map_err(|e| {
            tracing::warn!("converting the recording to WAV failed: {e:#}");
            AppError::Conflict("The transcription service returned an error".into())
        })?;
        let name = format!("{}.wav", att.filename.rsplit_once('.').map_or(att.filename.as_str(), |(stem, _)| stem));
        res = send_recording(&state, &whisper, wav, &name, "audio/wav").await?;
    }
    if !res.status().is_success() {
        let status = res.status();
        let body = res.text().await.unwrap_or_default();
        tracing::warn!("transcription failed with {status}: {body}");
        return Err(AppError::Conflict("The transcription service returned an error".into()));
    }
    let body: Value = res.json().await?;
    let text = body.get("text").and_then(Value::as_str).unwrap_or_default().trim().to_owned();
    Ok(Json(json!({ "text": text })))
}

/// Posts one recording to the speech-to-text endpoint and returns its response, whatever the status.
async fn send_recording(
    state: &AppState,
    whisper: &crate::WhisperConfig,
    bytes: Vec<u8>,
    filename: &str,
    mime: &str,
) -> ApiResult<reqwest::Response> {
    let part = reqwest::multipart::Part::bytes(bytes).file_name(filename.to_owned()).mime_str(mime)?;
    let form = reqwest::multipart::Form::new()
        .text("model", whisper.model.clone())
        .text("response_format", "json")
        .part("file", part);
    let mut req = state
        .http
        .post(format!("{}/audio/transcriptions", whisper.url.trim_end_matches('/')))
        .multipart(form);
    if let Some(key) = &whisper.key {
        req = req.bearer_auth(key);
    }
    req.send().await.map_err(|e| {
        tracing::warn!("transcription request failed: {e:#}");
        AppError::Conflict("Couldn't reach the transcription service".into())
    })
}

/// Converts a recording to 16 kHz mono WAV with ffmpeg, the format every whisper server reads.
async fn to_wav(input: &Path) -> anyhow::Result<Vec<u8>> {
    let out = tempfile::Builder::new().suffix(".wav").tempfile()?;
    let status = tokio::process::Command::new("ffmpeg")
        .args(["-nostdin", "-loglevel", "error", "-y", "-i"])
        .arg(input)
        .args(["-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le"])
        .arg(out.path())
        .kill_on_drop(true)
        .status()
        .await?;
    anyhow::ensure!(status.success(), "ffmpeg exited with {status}");
    Ok(tokio::fs::read(out.path()).await?)
}

/// What the vision model is asked. NO_TEXT keeps a photo without words from adding a stray line.
const READ_PROMPT: &str = "Transcribe all readable text in this image exactly as written, keeping its line breaks. \
Reply with only the text, no commentary or formatting. If there is no readable text, reply with exactly NO_TEXT.";

/// A model's answer without code fences, quotes around the whole thing, or the no-text marker.
fn clean_reading(answer: &str) -> String {
    let mut text = answer.trim();
    if let Some(inner) = text.strip_prefix("```") {
        // Drop the fence line (which may name a language) and the closing fence.
        text = inner.split_once('\n').map_or("", |(_, rest)| rest).trim_end().trim_end_matches("```").trim();
    }
    if text.eq_ignore_ascii_case("NO_TEXT") || text.trim_matches(['.', ' ']).eq_ignore_ascii_case("NO_TEXT") {
        return String::new();
    }
    text.to_owned()
}

/// `POST /attachments/:id/text`: sends a photo to the configured vision model and returns the text it reads.
pub async fn photo_text(
    State(state): State<AppState>,
    CurrentUser(me): CurrentUser,
    UrlPath(id): UrlPath<String>,
) -> ApiResult<Json<Value>> {
    let att = find(&state, &me.id, &id, Role::Editor).await?;
    let Some(vision) = state.vision.read().await.clone() else {
        return Err(AppError::Conflict("Reading text from photos isn't set up on this server".into()));
    };
    if !att.mime.starts_with("image/") {
        return Err(AppError::BadRequest("Only photos can be read".into()));
    }
    let bytes = tokio::fs::read(blob_path(&state.config.data_dir, &att.sha256)).await?;
    let image = format!("data:{};base64,{}", att.mime, STANDARD.encode(&bytes));
    let content = json!([
        { "type": "text", "text": READ_PROMPT },
        { "type": "image_url", "image_url": { "url": image } },
    ]);
    let text = clean_reading(&crate::chat::complete(&state, &vision, content, "photo reading").await?);
    Ok(Json(json!({ "text": text })))
}

/// `GET /features`: what this server can do beyond the basics.
pub async fn features(State(state): State<AppState>, CurrentUser(_): CurrentUser) -> Json<Value> {
    let whisper = state.whisper.read().await;
    Json(json!({
        "transcription": whisper.is_some(),
        "live_transcription": whisper.as_ref().is_some_and(|w| w.realtime_url.is_some()),
        "photo_text": state.vision.read().await.is_some(),
        "summaries": state.summary.read().await.is_some(),
        "semantic_search": state.embed.read().await.is_some(),
        // Ask needs both: embeddings to find the notes, the summary chat model to write the answer.
        "ask": state.embed.read().await.is_some() && state.summary.read().await.is_some(),
        // Scribe acts when the chat service takes tools; false once it has rejected them.
        "ask_actions": state.embed.read().await.is_some() && state.summary.read().await.is_some() && !crate::ask::tools_rejected(),
        "max_upload": MAX_UPLOAD,
        "version": crate::VERSION,
    }))
}

#[cfg(test)]
mod tests {
    use super::clean_reading;

    #[test]
    fn readings_lose_fences_and_the_no_text_marker() {
        assert_eq!(clean_reading("  Milk\nEggs \n"), "Milk\nEggs");
        assert_eq!(clean_reading("```text\nMilk\nEggs\n```"), "Milk\nEggs");
        assert_eq!(clean_reading("NO_TEXT"), "");
        assert_eq!(clean_reading("no_text."), "");
    }
}
