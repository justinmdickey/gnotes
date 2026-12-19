//! Calls to an OpenAI-compatible chat API (`/chat/completions`): reading photos, summarizing notes,
//! and Ask's conversation.

use std::collections::BTreeMap;

use serde_json::{Value, json};

use crate::{AppState, ChatConfig, error::AppError};

/// Sends one user message (text, or text and an image) and returns the model's reply.
/// `what` names the service in errors, e.g. "photo reading".
pub async fn complete(state: &AppState, cfg: &ChatConfig, content: Value, what: &str) -> Result<String, AppError> {
    let body = json!({
        "model": cfg.model,
        "temperature": 0,
        "messages": [{ "role": "user", "content": content }],
    });
    let res = send(state, cfg, &body, what, false).await?;
    let answer: Value = res.json().await?;
    Ok(reply_text(&answer))
}

/// Sends a conversation (`[{role, content}]`) with `stream: true` and calls `each` with every piece
/// of the reply as it arrives, or with "" for an event without any (a reasoning model thinking);
/// `each` returns false to stop early. Returns the whole reply.
/// A service that ignores `stream` and answers with one JSON body gives a single piece.
/// Only the reply's `content` counts; a reasoning model's separate `reasoning` is dropped.
pub async fn stream(
    state: &AppState,
    cfg: &ChatConfig,
    messages: Value,
    what: &str,
    mut each: impl FnMut(&str) -> bool,
) -> Result<String, AppError> {
    let body = json!({ "model": cfg.model, "temperature": 0, "stream": true, "messages": messages });
    let mut res = send(state, cfg, &body, what, false).await?;
    let sse = res
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|t| t.starts_with("text/event-stream"));
    if !sse {
        let text = reply_text(&res.json().await?);
        each(&text);
        return Ok(text);
    }
    let lost = |e: reqwest::Error| lost_stream(what, &e);
    let mut full = String::new();
    let mut buf: Vec<u8> = Vec::new();
    while let Some(chunk) = res.chunk().await.map_err(lost)? {
        buf.extend_from_slice(&chunk);
        // Server-sent events, one `data: {…}` line each; a piece can end mid-line.
        while let Some(end) = buf.iter().position(|&b| b == b'\n') {
            let line: Vec<u8> = buf.drain(..=end).collect();
            let line = String::from_utf8_lossy(&line);
            let Some(data) = line.trim().strip_prefix("data:").map(str::trim) else { continue };
            if data == "[DONE]" {
                return Ok(full);
            }
            let Ok(event) = serde_json::from_str::<Value>(data) else { continue };
            let piece = event["choices"][0]["delta"]["content"].as_str().unwrap_or_default();
            full.push_str(piece);
            if !each(piece) {
                return Ok(full);
            }
        }
    }
    Ok(full)
}

/// `stream` with OpenAI-style `tools` offered. `on_text` gets the pieces of the reply's
/// `content` as they arrive. Returns the whole `content` and the `tool_calls` the reply asks
/// for, if any; with `None` tools the reply can't call tools. A service that rejects the tools
/// (400) is `Err(ToolsRejected)`; the caller falls back to an answer-only turn.
pub async fn stream_tools(
    state: &AppState,
    cfg: &ChatConfig,
    messages: Value,
    tools: Option<Value>,
    what: &str,
    mut each: impl FnMut(&str) -> bool,
) -> Result<(String, Vec<Value>), AppError> {
    let mut body = json!({ "model": cfg.model, "temperature": 0, "stream": true, "messages": messages });
    if let Some(tools) = &tools {
        body["tools"] = tools.clone();
        body["tool_choice"] = json!("auto");
    }
    let mut res = send(state, cfg, &body, what, tools.is_some()).await?;
    let sse = res
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|t| t.starts_with("text/event-stream"));
    let lost = |e: reqwest::Error| lost_stream(what, &e);
    if !sse {
        let answer: Value = res.json().await.map_err(lost)?;
        let text = reply_text(&answer);
        let calls = answer["choices"][0]["message"]["tool_calls"].as_array().cloned().unwrap_or_default();
        each(&text);
        return Ok((text, calls));
    }
    let mut full = String::new();
    // A tool call's pieces arrive spread over the stream: its id and name once, its arguments
    // in fragments. Kept by the call's index, in order.
    let mut calls: BTreeMap<usize, (Option<String>, Option<String>, String)> = BTreeMap::new();
    let mut buf: Vec<u8> = Vec::new();
    while let Some(chunk) = res.chunk().await.map_err(lost)? {
        buf.extend_from_slice(&chunk);
        // Server-sent events, one `data: {…}` line each; a piece can end mid-line.
        while let Some(end) = buf.iter().position(|&b| b == b'\n') {
            let line: Vec<u8> = buf.drain(..=end).collect();
            let line = String::from_utf8_lossy(&line);
            let Some(data) = line.trim().strip_prefix("data:").map(str::trim) else { continue };
            if data == "[DONE]" {
                return Ok((full, tool_calls(&calls)));
            }
            let Ok(event) = serde_json::from_str::<Value>(data) else { continue };
            let delta = &event["choices"][0]["delta"];
            if let Some(piece) = delta["content"].as_str() {
                full.push_str(piece);
                if !each(piece) {
                    return Ok((full, tool_calls(&calls)));
                }
            }
            if let Some(list) = delta["tool_calls"].as_array() {
                for tc in list {
                    let i = tc["index"].as_u64().unwrap_or(u64::MAX) as usize;
                    let slot = calls.entry(i).or_insert((None, None, String::new()));
                    if let Some(id) = tc["id"].as_str() {
                        slot.0 = Some(id.to_owned());
                    }
                    if let Some(name) = tc["function"]["name"].as_str() {
                        slot.1 = Some(name.to_owned());
                    }
                    if let Some(args) = tc["function"]["arguments"].as_str() {
                        slot.2.push_str(args);
                    }
                }
            }
        }
    }
    Ok((full, tool_calls(&calls)))
}

/// A streamed tool call's accumulated pieces as the reply's `tool_calls` entry.
fn tool_calls(calls: &BTreeMap<usize, (Option<String>, Option<String>, String)>) -> Vec<Value> {
    calls
        .values()
        .map(|(id, name, args)| {
            json!({ "id": id, "type": "function", "function": { "name": name, "arguments": args } })
        })
        .collect()
}

/// What went wrong with an AI service, in plain words. `status` is the HTTP status it answered
/// with, if it answered; `body` is what it said. Returns the reason, the message for people and
/// the service's own one-line message.
pub fn explain(what: &str, status: Option<u16>, timed_out: bool, body: &str) -> AppError {
    let upstream = upstream_message(body);
    let (reason, message) = match status {
        _ if timed_out => ("timeout", "The AI took too long to answer. Try again.".to_owned()),
        None => ("unreachable", format!("Couldn't reach the {what} service. Check that it is running.")),
        Some(503) => ("offline", "The AI model is offline right now. Try again in a few minutes.".to_owned()),
        Some(408 | 504) => ("timeout", "The AI took too long to answer. Try again.".to_owned()),
        Some(429) => ("rate_limit", "The AI service is busy or over its limit. Try again in a minute.".to_owned()),
        Some(401 | 403) => ("auth", "The AI service refused this server's API key. An admin needs to fix it in Settings.".to_owned()),
        Some(code) => (
            "error",
            match &upstream {
                Some(m) => format!("The AI service said: {m}"),
                None => format!("The AI service answered with an error ({code})."),
            },
        ),
    };
    AppError::Ai { reason, message, upstream }
}

/// The service's error text as one short line: OpenAI-style `{"error":{"message":…}}`, a plain
/// `{"error":"…"}` or `{"message":…}`, or else the raw body.
fn upstream_message(body: &str) -> Option<String> {
    let text = match serde_json::from_str::<Value>(body) {
        Ok(v) => v["error"]["message"]
            .as_str()
            .or_else(|| v["error"].as_str())
            .or_else(|| v["message"].as_str())
            .or_else(|| v["detail"].as_str())
            .map(str::to_owned),
        Err(_) => Some(body.to_owned()),
    }?;
    let line = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if line.is_empty() {
        return None;
    }
    Some(if line.chars().count() > 200 { format!("{}…", line.chars().take(200).collect::<String>()) } else { line })
}

fn lost_stream(what: &str, e: &reqwest::Error) -> AppError {
    tracing::warn!("{what} stream broke off: {e:#}");
    if e.is_timeout() {
        explain(what, None, true, "")
    } else {
        AppError::Ai {
            reason: "unreachable",
            message: format!("Lost the connection to the {what} service. Try again."),
            upstream: None,
        }
    }
}

async fn send(state: &AppState, cfg: &ChatConfig, body: &Value, what: &str, tools: bool) -> Result<reqwest::Response, AppError> {
    let mut req = state.http.post(format!("{}/chat/completions", cfg.url)).json(body);
    if let Some(key) = &cfg.key {
        req = req.bearer_auth(key);
    }
    let res = req.send().await.map_err(|e| {
        tracing::warn!("{what} request failed: {e:#}");
        explain(what, None, e.is_timeout(), "")
    })?;
    if !res.status().is_success() {
        let status = res.status();
        let body = res.text().await.unwrap_or_default();
        tracing::warn!("{what} failed with {status}: {body}");
        if tools && status.as_u16() == 400 {
            return Err(AppError::ToolsRejected);
        }
        return Err(explain(what, Some(status.as_u16()), false, &body));
    }
    Ok(res)
}

fn reply_text(answer: &Value) -> String {
    answer["choices"][0]["message"]["content"].as_str().unwrap_or_default().to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parts(e: AppError) -> (&'static str, String, Option<String>) {
        match e {
            AppError::Ai { reason, message, upstream } => (reason, message, upstream),
            _ => panic!("not an AI error"),
        }
    }

    #[test]
    fn no_models_online_is_offline() {
        let body = r#"{"error":{"message":"someone has no chat models online right now"}}"#;
        let (reason, message, upstream) = parts(explain("AI", Some(503), false, body));
        assert_eq!(reason, "offline");
        assert_eq!(message, "The AI model is offline right now. Try again in a few minutes.");
        assert_eq!(upstream.as_deref(), Some("someone has no chat models online right now"));
    }

    #[test]
    fn network_failure_is_unreachable() {
        let (reason, message, _) = parts(explain("AI", None, false, ""));
        assert_eq!(reason, "unreachable");
        assert!(message.starts_with("Couldn't reach the AI service"));
    }

    #[test]
    fn timeouts() {
        assert_eq!(parts(explain("AI", None, true, "")).0, "timeout");
        assert_eq!(parts(explain("AI", Some(504), false, "")).0, "timeout");
        assert_eq!(parts(explain("AI", Some(408), false, "")).1, "The AI took too long to answer. Try again.");
    }

    #[test]
    fn rate_limit() {
        assert_eq!(parts(explain("AI", Some(429), false, "slow down")).0, "rate_limit");
    }

    #[test]
    fn bad_key_blames_the_servers_key() {
        for code in [401, 403] {
            let (reason, message, _) = parts(explain("AI", Some(code), false, ""));
            assert_eq!(reason, "auth");
            assert!(message.contains("this server's API key"));
        }
    }

    #[test]
    fn other_errors_use_the_upstream_message_on_one_line() {
        let (reason, message, upstream) = parts(explain("AI", Some(500), false, r#"{"error":"model\ncrashed   hard"}"#));
        assert_eq!(reason, "error");
        assert_eq!(message, "The AI service said: model crashed hard");
        assert_eq!(upstream.as_deref(), Some("model crashed hard"));
    }

    #[test]
    fn long_or_missing_upstream_messages() {
        let long = "x".repeat(500);
        let upstream = parts(explain("AI", Some(500), false, &long)).2.unwrap();
        assert_eq!(upstream.chars().count(), 201);
        let (_, message, upstream) = parts(explain("AI", Some(502), false, ""));
        assert_eq!(message, "The AI service answered with an error (502).");
        assert_eq!(upstream, None);
    }
}
