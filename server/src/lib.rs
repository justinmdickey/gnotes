pub mod account;
pub mod ai_edit;
pub mod api_keys;
pub mod ask;
pub mod attachments;
pub mod authors;
pub mod auth;
pub mod chat;
pub mod enex;
pub mod error;
pub mod export;
pub mod import;
pub mod history;
pub mod invites;
pub mod links;
pub mod live;
pub mod pdftext;
pub mod perms;
pub mod props;
pub mod push;
pub mod reminders;
pub mod rooms;
pub mod search;
pub mod semantic;
pub mod settings;
pub mod shares;
pub mod tags;
pub mod summary;
pub mod tasks;
pub mod throttle;
pub mod tidy;
pub mod tree;
pub mod types;
pub mod views;
pub mod util;
pub mod v1;
pub mod ws;

/// The release this was built from (`GNOTES_VERSION` at build time, set from the tag in CI), or "dev".
pub const VERSION: &str = match option_env!("GNOTES_VERSION") {
    Some(v) => v,
    None => "dev",
};

use std::{env, net::SocketAddr, path::PathBuf, sync::Arc, time::Duration};

use anyhow::Context;
use axum::{
    Json, Router,
    extract::DefaultBodyLimit,
    routing::{get, patch, post},
};
use serde_json::json;
use sqlx::{
    SqlitePool,
    sqlite::{SqliteConnectOptions, SqliteJournalMode, SqlitePoolOptions},
};
use tower_http::{
    services::{ServeDir, ServeFile},
    trace::TraceLayer,
};

pub struct Config {
    pub data_dir: PathBuf,
    pub bind: SocketAddr,
    pub web_dir: PathBuf,
    /// e.g. `https://notes.example.com`. Enables Secure cookies and pins the websocket Origin.
    pub public_url: Option<String>,
    /// More origins the websocket accepts besides `public_url`, e.g. a second hostname for the same
    /// server. From `GNOTES_EXTRA_ORIGINS`, comma-separated.
    pub extra_origins: Vec<String>,
    /// e.g. `https://notes.example.com`. Base for shareable invite links, when that differs from the address
    /// the admin is using (say a LAN name). Unset: clients use the address they were opened at.
    pub invite_url: Option<String>,
    /// Default speech-to-text for voice notes, from env. An admin's saved setting overrides it.
    pub whisper: Option<WhisperConfig>,
    /// Default photo reading, from env. An admin's saved setting overrides it.
    pub vision: Option<ChatConfig>,
    /// Default note summaries, from env. An admin's saved setting overrides it.
    pub summary: Option<ChatConfig>,
    /// Default embeddings service for semantic search, from env. An admin's saved setting overrides it.
    pub embed: Option<ChatConfig>,
}

/// An OpenAI-compatible API, e.g. Ollama, llama.cpp or vLLM on local hardware, or a hosted one.
/// Used with a vision model to read the text in photos, with a text model to summarize notes and
/// answer questions, and with an embedding model (`/embeddings`) for semantic search.
#[derive(Clone, serde::Serialize, serde::Deserialize)]
pub struct ChatConfig {
    /// Base URL including the version, e.g. `http://ollama:11434/v1`. `/chat/completions` is appended.
    pub url: String,
    pub model: String,
    pub key: Option<String>,
}

/// An OpenAI-compatible transcription API, e.g. faster-whisper-server or OpenAI itself.
#[derive(Clone, serde::Serialize, serde::Deserialize)]
pub struct WhisperConfig {
    /// Base URL including the version, e.g. `http://whisper:8000/v1`. `/audio/transcriptions` is appended.
    pub url: String,
    pub model: String,
    pub key: Option<String>,
    /// Optional realtime endpoint, e.g. `ws://whisper:8000/v1/realtime`, for live transcripts while recording.
    #[serde(default)]
    pub realtime_url: Option<String>,
}

/// `GNOTES_<PREFIX>_URL`, `_MODEL` and `_KEY`, when the URL is set.
fn chat_from_env(prefix: &str) -> Option<ChatConfig> {
    let var = |name: &str| env::var(format!("GNOTES_{prefix}_{name}")).ok().filter(|s| !s.is_empty());
    var("URL").map(|url| ChatConfig { url, model: var("MODEL").unwrap_or_default(), key: var("KEY") })
}

impl Config {
    pub fn from_env() -> anyhow::Result<Self> {
        Ok(Self {
            data_dir: env::var("GNOTES_DATA_DIR").unwrap_or_else(|_| "./data".into()).into(),
            bind: env::var("GNOTES_BIND")
                .unwrap_or_else(|_| "0.0.0.0:8080".into())
                .parse()
                .context("GNOTES_BIND must be host:port")?,
            web_dir: env::var("GNOTES_WEB_DIR").unwrap_or_else(|_| "./web/dist".into()).into(),
            public_url: env::var("GNOTES_PUBLIC_URL").ok().filter(|s| !s.is_empty()),
            extra_origins: env::var("GNOTES_EXTRA_ORIGINS")
                .unwrap_or_default()
                .split(',')
                .map(|s| s.trim().trim_end_matches('/').to_owned())
                .filter(|s| !s.is_empty())
                .collect(),
            invite_url: env::var("GNOTES_INVITE_URL").ok().filter(|s| !s.is_empty()),
            whisper: env::var("GNOTES_WHISPER_URL").ok().filter(|s| !s.is_empty()).map(|url| WhisperConfig {
                url,
                model: env::var("GNOTES_WHISPER_MODEL").unwrap_or_else(|_| "whisper-1".into()),
                key: env::var("GNOTES_WHISPER_KEY").ok().filter(|s| !s.is_empty()),
                realtime_url: env::var("GNOTES_WHISPER_REALTIME_URL").ok().filter(|s| !s.is_empty()),
            }),
            vision: chat_from_env("VISION"),
            summary: chat_from_env("SUMMARY"),
            embed: chat_from_env("EMBED"),
        })
    }

    pub fn secure_cookies(&self) -> bool {
        self.public_url.as_deref().is_some_and(|u| u.starts_with("https://"))
    }
}

#[derive(Clone)]
pub struct AppState {
    pub db: SqlitePool,
    pub config: Arc<Config>,
    pub rooms: Arc<rooms::Rooms>,
    pub hub: Arc<rooms::Hub>,
    /// Outgoing HTTP, for transcription.
    pub http: reqwest::Client,
    /// The speech-to-text service in use right now. Admins can change it while running.
    pub whisper: Arc<tokio::sync::RwLock<Option<WhisperConfig>>>,
    /// The photo-reading service in use right now.
    pub vision: Arc<tokio::sync::RwLock<Option<ChatConfig>>>,
    /// The note-summary service in use right now.
    pub summary: Arc<tokio::sync::RwLock<Option<ChatConfig>>>,
    /// The embeddings service for semantic search in use right now.
    pub embed: Arc<tokio::sync::RwLock<Option<ChatConfig>>>,
    /// Keeps the plain Markdown copies under `data/export` up to date.
    pub export: Arc<export::Exporter>,
    /// Keeps the notes' embeddings for semantic search up to date.
    pub embedder: Arc<semantic::Embedder>,
    /// Locks out password guessing.
    pub login_throttle: Arc<throttle::LoginThrottle>,
}

impl AppState {
    pub async fn recheck_access(&self) {
        rooms::recheck_access(self).await;
    }
}

pub async fn open_db(config: &Config) -> anyhow::Result<SqlitePool> {
    std::fs::create_dir_all(&config.data_dir)
        .with_context(|| format!("creating {}", config.data_dir.display()))?;
    let db = SqlitePoolOptions::new()
        .connect_with(
            SqliteConnectOptions::new()
                .filename(config.data_dir.join("gnotes.db"))
                .create_if_missing(true)
                .journal_mode(SqliteJournalMode::Wal)
                .foreign_keys(true),
        )
        .await?;
    sqlx::migrate!().run(&db).await?;
    Ok(db)
}

pub fn router(state: AppState) -> Router {
    let api = Router::new()
        .route("/health", get(|| async { Json(json!({ "ok": true, "version": VERSION })) }))
        .route("/auth/login", post(auth::login))
        .route("/auth/logout", post(auth::logout))
        .route("/auth/setup", get(auth::setup_needed).post(auth::setup))
        .route("/me", get(auth::me).patch(account::update_me))
        .route("/me/scribe", patch(account::set_scribe))
        .route("/me/daily", patch(account::set_daily))
        .route("/me/password", post(account::change_password))
        .route("/me/logout-others", post(account::logout_others))
        .route("/me/keys", get(api_keys::list_keys).post(api_keys::create_key))
        .route("/me/keys/{id}", axum::routing::delete(api_keys::revoke_key))
        .route("/users", get(auth::list_users))
        .route("/admin/users", get(account::admin_list_users).post(auth::admin_create_user))
        .route("/admin/users/{id}", patch(account::admin_update_user))
        .route("/admin/users/{id}/password", post(account::admin_reset_password))
        .route("/invites", get(invites::list_invites).post(invites::create_invite))
        .route("/invites/{id}", axum::routing::delete(invites::delete_invite))
        .route("/join/{token}", get(invites::preview_invite).post(invites::accept_invite))
        .route("/tree", get(tree::get_tree))
        .route("/notebooks", post(tree::create_notebook))
        .route("/notebooks/{id}", patch(tree::update_notebook).delete(tree::delete_notebook))
        .route("/notebooks/{id}/shares", get(shares::list_notebook_shares))
        .route("/notebooks/{id}/export", get(export::download))
        .route("/notes", post(tree::create_note))
        .route("/notes/snapshots", post(tree::note_snapshots))
        .route("/notes/{id}", patch(tree::update_note).delete(tree::delete_note))
        .route("/notes/{id}/pin", axum::routing::put(tree::set_pin))
        .route("/notes/{id}/backlinks", get(tree::backlinks))
        .route("/notes/{id}/relations", get(types::relations_api))
        .route("/notes/{id}/shares", get(shares::list_note_shares))
        .route("/trash", get(tree::get_trash).delete(tree::empty_trash))
        .route("/trash/{kind}/{id}", axum::routing::delete(tree::delete_forever))
        .route("/trash/{kind}/{id}/restore", post(tree::restore))
        .route("/shares", post(shares::create_share))
        .route("/shares/{id}", patch(shares::update_share).delete(shares::delete_share))
        .route(
            "/attachments",
            post(attachments::upload).layer(DefaultBodyLimit::max(attachments::MAX_UPLOAD + 64 * 1024)),
        )
        .route("/attachments/{id}", get(attachments::download))
        .route("/attachments/{id}/meta", get(attachments::meta))
        .route("/attachments/{id}/transcribe", post(attachments::transcribe))
        .route("/import", post(import::import).layer(DefaultBodyLimit::max(import::MAX_IMPORT)))
        .route("/features", get(attachments::features))
        .route("/transcribe/live", get(live::handler))
        .route("/admin/settings", get(settings::get_settings))
        .route("/admin/settings/whisper", axum::routing::put(settings::put_whisper))
        .route("/admin/settings/whisper/test", post(settings::test_whisper))
        .route("/admin/settings/{chat}", axum::routing::put(settings::put_chat))
        .route("/admin/settings/{chat}/test", post(settings::test_chat))
        .route("/admin/semantic/reindex", post(settings::reindex_embed))
        .route("/notes/{id}/summary", get(summary::get_summary).post(summary::summarize))
        .route("/notes/{id}/tidy", post(tidy::tidy))
        .route("/notes/{id}/edit", post(ai_edit::edit))
        .route("/notes/{id}/write", post(ai_edit::write))
        .route("/notes/{id}/authors", get(authors::list_authors))
        .route("/notes/{id}/history", get(history::list))
        .route("/notes/{id}/history/{vid}", get(history::get_version))
        .route("/notes/{id}/history/{vid}/restore", post(history::restore))
        .route("/search", get(search::search))
        .route("/types", get(types::list).post(types::create))
        .route("/types/starter", post(types::starter))
        .route("/types/{id}", patch(types::update).delete(types::delete))
        .route("/notes/{id}/props", patch(types::patch_note))
        .route("/query", post(views::query))
        .route("/views", get(views::list).post(views::create))
        .route("/views/{id}", patch(views::update).delete(views::delete))
        .route("/views/{id}/notes", get(views::notes))
        .route("/tags", get(tags::list))
        // Tags can hold "/" (like #home/garden), so the tag's page is a catch-all that splits itself.
        .route("/tags/{*tail}", get(tags::tag_notes))
        .route("/tasks", get(tasks::list).post(tasks::create))
        .route("/tasks/toggle", post(tasks::toggle))
        .route("/reminders/snooze", post(reminders::snooze))
        .route("/me/tz", axum::routing::put(reminders::set_tz))
        .route("/push/key", get(push::public_key))
        .route("/push/subscribe", post(push::subscribe))
        .route("/push/unsubscribe", post(push::unsubscribe))
        .route("/search/meaning", get(semantic::search))
        .route("/ask", post(ask::ask))
        .route("/ask/undo", post(ask::undo))
        .route("/attachments/{id}/text", post(attachments::photo_text))
        .route("/ws", get(ws::handler))
        // The agent API, for API keys only; the routes above take a logged-in session.
        .nest("/v1", v1::router())
        .fallback(|| async { error::AppError::NotFound });

    // Unknown paths fall back to index.html so the PWA's client-side routes load.
    let web = ServeDir::new(&state.config.web_dir)
        .fallback(ServeFile::new(state.config.web_dir.join("index.html")));

    Router::new()
        .nest("/api", api)
        .fallback_service(web)
        .layer(TraceLayer::new_for_http())
        .with_state(state)
}

pub async fn build(config: Config) -> anyhow::Result<AppState> {
    let db = open_db(&config).await?;
    let whisper = match settings::load_whisper(&db).await? {
        Some(saved) => saved,
        None => config.whisper.clone(),
    };
    let vision = match settings::load_chat(&db, settings::Chat::Vision).await? {
        Some(saved) => saved,
        None => config.vision.clone(),
    };
    let summary = match settings::load_chat(&db, settings::Chat::Summary).await? {
        Some(saved) => saved,
        None => config.summary.clone(),
    };
    let embed = match settings::load_chat(&db, settings::Chat::Embed).await? {
        Some(saved) => saved,
        None => config.embed.clone(),
    };
    let state = AppState {
        embed: Arc::new(tokio::sync::RwLock::new(embed)),
        embedder: Default::default(),
        whisper: Arc::new(tokio::sync::RwLock::new(whisper)),
        vision: Arc::new(tokio::sync::RwLock::new(vision)),
        summary: Arc::new(tokio::sync::RwLock::new(summary)),
        db,
        config: Arc::new(config),
        rooms: Default::default(),
        hub: Default::default(),
        export: Default::default(),
        login_throttle: Default::default(),
        http: reqwest::Client::builder().timeout(Duration::from_secs(300)).build()?,
    };
    search::backfill(&state).await?;
    tasks::backfill(&state).await?;
    links::backfill(&state).await?;
    tags::backfill(&state).await?;
    props::backfill(&state).await?;
    // Reading old PDFs can take a while; it doesn't hold up the server starting.
    let pdfs = state.clone();
    tokio::spawn(async move {
        if let Err(e) = pdftext::backfill(&pdfs).await {
            tracing::error!("reading text from PDFs: {e:#}");
        }
    });
    Ok(state)
}

/// Runs until the listener fails. Also purges old trash hourly, keeps the Markdown copies and
/// semantic search embeddings, and sends reminders.
pub async fn serve(state: AppState, listener: tokio::net::TcpListener) -> anyhow::Result<()> {
    export::spawn(state.clone());
    semantic::spawn(state.clone());
    reminders::spawn(state.clone());
    let db = state.db.clone();
    let data_dir = state.config.data_dir.clone();
    let exporter = state.export.clone();
    let embedder = state.embedder.clone();
    tokio::spawn(async move {
        let mut hourly = tokio::time::interval(Duration::from_secs(60 * 60));
        loop {
            hourly.tick().await;
            if let Err(e) = tree::purge_trash(&db, &data_dir).await {
                tracing::error!("purging trash: {e:#}");
            }
            exporter.changed();
            // Retries notes that failed and picks up restored ones that were never embedded.
            embedder.refresh_all();
        }
    });
    axum::serve(listener, router(state)).await?;
    Ok(())
}
