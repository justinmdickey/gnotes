use axum::{
    Json,
    http::StatusCode,
    response::{IntoResponse, Response},
};
use serde_json::json;

pub type ApiResult<T> = Result<T, AppError>;

#[derive(Debug)]
pub enum AppError {
    BadRequest(String),
    Unauthorized,
    /// No API key, or one that's wrong, revoked, or whose user is disabled.
    BadKey,
    Forbidden,
    /// Not allowed, with the reason, e.g. a read-only API key trying to write.
    NotAllowed(String),
    /// Also used when the caller has no access, so hidden items don't leak.
    NotFound,
    Conflict(String),
    /// Too many wrong passwords; try again later.
    TooManyAttempts,
    /// The chat service answered 400 to a request that offered tools; fall back to answer-only.
    ToolsRejected,
    /// An AI service failed. `reason` is one of `offline`, `unreachable`, `timeout`, `rate_limit`,
    /// `auth`, `error`; `message` says it in plain words; `upstream` is the service's own message.
    Ai { reason: &'static str, message: String, upstream: Option<String> },
    Internal(anyhow::Error),
}

impl IntoResponse for AppError {
    fn into_response(self) -> Response {
        if let AppError::Ai { reason, message, upstream } = self {
            let body = json!({ "error": "conflict", "message": message, "reason": reason, "upstream": upstream });
            return (StatusCode::CONFLICT, Json(body)).into_response();
        }
        let (status, code, message) = match self {
            AppError::BadRequest(m) => (StatusCode::BAD_REQUEST, "bad_request", m),
            AppError::Unauthorized => (StatusCode::UNAUTHORIZED, "unauthorized", "Not logged in".into()),
            AppError::BadKey => (
                StatusCode::UNAUTHORIZED,
                "unauthorized",
                "Send a valid API key as Authorization: Bearer <key>".into(),
            ),
            AppError::Forbidden => (StatusCode::FORBIDDEN, "forbidden", "Not allowed".into()),
            AppError::NotAllowed(m) => (StatusCode::FORBIDDEN, "forbidden", m),
            AppError::NotFound => (StatusCode::NOT_FOUND, "not_found", "Not found".into()),
            AppError::Conflict(m) => (StatusCode::CONFLICT, "conflict", m),
            AppError::TooManyAttempts => (
                StatusCode::TOO_MANY_REQUESTS,
                "too_many_attempts",
                "Too many wrong passwords. Try again in 15 minutes.".into(),
            ),
            AppError::ToolsRejected => (StatusCode::CONFLICT, "conflict", "The chat service doesn't support tools".into()),
            AppError::Ai { .. } => unreachable!("answered above"),
            AppError::Internal(e) => {
                tracing::error!("internal error: {e:#}");
                (StatusCode::INTERNAL_SERVER_ERROR, "internal", "Internal error".into())
            }
        };
        (status, Json(json!({ "error": code, "message": message }))).into_response()
    }
}

impl<E: Into<anyhow::Error>> From<E> for AppError {
    fn from(e: E) -> Self {
        AppError::Internal(e.into())
    }
}
