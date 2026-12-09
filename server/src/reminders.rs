//! Reminders: a task with a time (`- [ ] Tea @2026-12-10 14:30`) is sent to everyone who sees it
//! in Tasks when that time comes on their own clock. Each person's app tells the server their time
//! zone (`users.tz`). A reminder goes to their open apps over the websocket (`reminder`), which
//! show it in the app, and by Web Push (`push.rs`) to every device they turned notifications on
//! for. `reminders_sent` keeps each one to once per person. Snoozing sends it again later, to that
//! person only, without changing the note.

use std::time::Duration;

use axum::{Json, extract::State};
use serde::Deserialize;
use serde_json::json;

use crate::{
    AppState,
    auth::CurrentUser,
    error::{ApiResult, AppError},
    perms::{Role, note_role},
    rooms::control,
    tasks::{self, TaskItem},
    util::now_ms,
};

/// How often the loop looks, besides when tasks change.
const ROUND: Duration = Duration::from_secs(20);
/// A reminder missed by more than this (the server was down) isn't sent late.
const LATE_LIMIT_HOURS: i64 = 12;
/// How long Snooze waits, in minutes, unless the app asks for another time.
pub const SNOOZE_MINUTES: i64 = 10;

/// Runs the reminder loop for as long as the server does.
pub fn spawn(state: AppState) {
    tokio::spawn(async move {
        loop {
            if let Err(e) = round(&state).await {
                tracing::error!("sending reminders: {e:#}");
            }
            tokio::select! {
                _ = tokio::time::sleep(ROUND) => {}
                // Tasks changed: wait a moment so a burst of typing is one round.
                _ = state.hub.tasks_moved.notified() => tokio::time::sleep(Duration::from_millis(500)).await,
            }
        }
    });
}

/// `zone`'s wall clock now, as `YYYY-MM-DD HH:MM`, and `LATE_LIMIT_HOURS` before.
fn window(zone: &str) -> Option<(String, String)> {
    let now = jiff::Timestamp::now().in_tz(zone).ok()?;
    let from = now.checked_sub(jiff::Span::new().hours(LATE_LIMIT_HOURS)).ok()?;
    let fmt = |z: &jiff::ZonedDateTime| z.strftime("%Y-%m-%d %H:%M").to_string();
    Some((fmt(&from), fmt(&now)))
}

/// One look: sends every reminder that's come due and every snooze that's over.
pub async fn round(state: &AppState) -> anyhow::Result<()> {
    let any: bool = sqlx::query_scalar("SELECT EXISTS (SELECT 1 FROM note_tasks WHERE time IS NOT NULL AND done = 0)").fetch_one(&state.db).await?;
    if any {
        let people: Vec<(String, String)> = sqlx::query_as("SELECT id, tz FROM users WHERE tz IS NOT NULL AND disabled_at IS NULL").fetch_all(&state.db).await?;
        for (user, zone) in people {
            let Some((from, now)) = window(&zone) else { continue };
            for t in tasks::visible(state, &user, Some(false), None).await? {
                let (Some(due), Some(time)) = (&t.due, &t.time) else { continue };
                let at = format!("{due} {time}");
                if at <= from || at > now {
                    continue;
                }
                let fresh = sqlx::query("INSERT INTO reminders_sent (user_id, note_id, text, at, sent_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING")
                    .bind(&user)
                    .bind(&t.note)
                    .bind(&t.text)
                    .bind(&at)
                    .bind(now_ms())
                    .execute(&state.db)
                    .await?
                    .rows_affected()
                    > 0;
                if fresh {
                    deliver(state, &user, &t).await?;
                }
            }
        }
    }

    let snoozed: Vec<(i64, String, String, i64, String)> =
        sqlx::query_as("SELECT id, user_id, note_id, line, text FROM reminder_snoozes WHERE due_at <= ?").bind(now_ms()).fetch_all(&state.db).await?;
    for (id, user, note, line, text) in snoozed {
        sqlx::query("DELETE FROM reminder_snoozes WHERE id = ?").bind(id).execute(&state.db).await?;
        // Still open and still theirs to see: the note's line as it reads now.
        let open: Vec<TaskItem> = tasks::visible(state, &user, Some(false), None).await?.into_iter().filter(|t| t.note == note && t.text == text).collect();
        if let Some(t) = open.iter().find(|t| t.line == line).or(open.first()) {
            deliver(state, &user, &t).await?;
        }
    }

    // A record sent a week ago is for a time long out of the window, so it can't be sent again anyway.
    sqlx::query("DELETE FROM reminders_sent WHERE sent_at < ?").bind(now_ms() - 7 * 24 * 60 * 60 * 1000).execute(&state.db).await?;
    Ok(())
}

/// Sends one reminder to `user`: to their open apps, and by push to their devices.
async fn deliver(state: &AppState, user: &str, t: &TaskItem) -> anyhow::Result<()> {
    let can_tick = note_role(&state.db, user, &t.note).await?.is_some_and(|r| r >= Role::Editor);
    let body = json!({
        "note": t.note,
        "line": t.line,
        "text": t.text,
        "title": t.title,
        "due": t.due,
        "time": t.time,
        "repeat": t.repeat,
        "can_tick": can_tick,
    });
    let mut msg = body.clone();
    msg["t"] = json!("reminder");
    state.hub.send_user(user, control(msg));
    let (state, user) = (state.clone(), user.to_owned());
    // A slow push service doesn't hold up the others' reminders.
    tokio::spawn(async move {
        if let Err(e) = crate::push::send_to_user(&state, &user, &json!({ "kind": "reminder", "task": body })).await {
            tracing::error!("pushing a reminder: {e:#}");
        }
    });
    Ok(())
}

#[derive(Deserialize)]
pub struct Snooze {
    pub note: String,
    pub line: i64,
    pub text: String,
    pub minutes: Option<i64>,
}

/// `POST /reminders/snooze {note, line, text, minutes?}`: sends this task's reminder to you again
/// in 10 minutes (or `minutes`, 1 to 1440). The note doesn't change.
pub async fn snooze(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(s): Json<Snooze>) -> ApiResult<Json<serde_json::Value>> {
    if note_role(&state.db, &me.id, &s.note).await?.is_none() {
        return Err(AppError::NotFound);
    }
    let minutes = s.minutes.unwrap_or(SNOOZE_MINUTES);
    if !(1..=1440).contains(&minutes) {
        return Err(AppError::BadRequest("minutes is 1 to 1440".into()));
    }
    let due_at = now_ms() + minutes * 60 * 1000;
    sqlx::query("INSERT INTO reminder_snoozes (user_id, note_id, line, text, due_at) VALUES (?, ?, ?, ?, ?)")
        .bind(&me.id)
        .bind(&s.note)
        .bind(s.line)
        .bind(&s.text)
        .bind(due_at)
        .execute(&state.db)
        .await?;
    Ok(Json(json!({ "ok": true, "at": due_at })))
}

#[derive(Deserialize)]
pub struct Zone {
    pub tz: String,
}

/// `PUT /me/tz {tz}`: your time zone, an IANA name like `America/Indiana/Indianapolis`, which your
/// reminders' times are in. The app sends it each time it opens.
pub async fn set_tz(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(z): Json<Zone>) -> ApiResult<Json<serde_json::Value>> {
    if jiff::tz::TimeZone::get(&z.tz).is_err() {
        return Err(AppError::BadRequest("tz is a time zone name like Europe/Berlin".into()));
    }
    sqlx::query("UPDATE users SET tz = ? WHERE id = ?").bind(&z.tz).bind(&me.id).execute(&state.db).await?;
    state.hub.tasks_moved.notify_one();
    Ok(Json(json!({ "ok": true })))
}
