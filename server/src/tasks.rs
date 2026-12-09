//! Tasks: every checkbox line (`- [ ]` / `- [x]`) in the notes someone can see, kanban cards included.
//! The note's text is the only source; `note_tasks` (migration 0011) is an index of it, rewritten by
//! the note's room when its tasks change, so the Tasks list can show them all without opening notes.
//! Ticking one from the list edits the note's latest text on the server (`write_text`).
//!
//! `@YYYY-MM-DD` is a due date. A time after it (`@2026-12-10 14:30`, the person's own wall
//! time) makes it a reminder (`reminders.rs`), and `every day|weekday|week|month` after that makes
//! it repeat: ticking it moves the date to the next one and leaves it open.

use std::sync::atomic::{AtomicBool, Ordering};

use axum::{
    Json,
    extract::{Query, State},
};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

use crate::{
    AppState,
    auth::CurrentUser,
    error::{ApiResult, AppError},
    perms::{Role, note_role},
    rooms::{note_body, write_text},
    search::visible_notes,
    tree::add_note,
    util::new_id,
};

/// Settings key set once every note has been indexed with times and repeats (migration 0020);
/// before that it was `tasks_backfilled`, for notes that predate `note_tasks`.
const BACKFILLED: &str = "tasks_backfilled_2";
/// The longest task a quick add takes, in bytes.
const MAX_TASK: usize = 1000;

/// One checkbox line in a note.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Task {
    /// 0-based line in the note's text.
    pub line: usize,
    /// The task without its marker or due date.
    pub text: String,
    pub done: bool,
    /// `YYYY-MM-DD`, from an `@YYYY-MM-DD` in the line.
    pub due: Option<String>,
    /// `HH:MM`, 24-hour, from a time right after the due date: the task is a reminder.
    pub time: Option<String>,
    /// `day`, `weekday`, `week` or `month`, from `every …` right after the date or time.
    pub repeat: Option<String>,
    /// The `## Column` it sits under, for a card on a kanban board.
    pub column: Option<String>,
}

/// A fence line's marker (three or more backticks or tildes, indented at most three spaces) and
/// what follows it, e.g. `kanban`.
fn fence(line: &str) -> Option<&str> {
    let l = line.strip_prefix("   ").or(line.strip_prefix("  ")).or(line.strip_prefix(' ')).unwrap_or(line);
    let mark = l.chars().next().filter(|c| *c == '`' || *c == '~')?;
    let run = l.chars().take_while(|c| *c == mark).count();
    (run >= 3).then(|| l[run..].trim())
}

/// `- [ ] text`, `* [x] text`, `+ [X]`, indented or not: whether it's done and the rest of the line.
/// The same lines the editor draws as checkboxes and boards take as task cards (kanban.ts `CARD`).
fn checkbox(line: &str) -> Option<(bool, &str)> {
    let l = line.trim_start();
    let rest = l.strip_prefix(['-', '*', '+'])?;
    if !rest.starts_with([' ', '\t']) {
        return None;
    }
    let rest = rest.trim_start().strip_prefix('[')?;
    let done = match rest.chars().next()? {
        ' ' => false,
        'x' | 'X' => true,
        _ => return None,
    };
    let rest = rest[1..].strip_prefix(']')?;
    if !rest.is_empty() && !rest.starts_with([' ', '\t']) {
        return None;
    }
    Some((done, rest.trim()))
}

/// `text` without any `@YYYY-MM-DD` due dates (and their times and repeats), for search snippets.
pub fn without_dates(text: &str) -> String {
    let mut out = text.to_owned();
    loop {
        let (when, rest) = due_date(&out);
        if when.is_none() {
            return out;
        }
        out = rest;
    }
}

/// When a task is due, as written in its line.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct When {
    pub date: String,
    pub time: Option<String>,
    pub repeat: Option<String>,
    /// Byte range of the whole `@date time every x` in the text.
    pub span: std::ops::Range<usize>,
}

/// The repeats a line can say after `every`.
pub const REPEATS: [&str; 4] = ["day", "weekday", "week", "month"];

/// The first `@YYYY-MM-DD` standing on its own in `text`, with the time and repeat right after it.
pub fn find_when(text: &str) -> Option<When> {
    let bytes = text.as_bytes();
    // A word ends at the end of the text or before anything but a letter or digit.
    let ends = |at: usize| bytes.get(at).is_none_or(|b| !b.is_ascii_alphanumeric());
    for (i, _) in text.match_indices('@') {
        let Some(date) = text.get(i + 1..i + 11) else { continue };
        let before_ok = i == 0 || bytes[i - 1].is_ascii_whitespace();
        if !(before_ok && ends(i + 11) && is_date(date)) {
            continue;
        }
        let mut end = i + 11;
        let mut time = None;
        if let Some(t) = text.get(end + 1..end + 6)
            && bytes[end] == b' '
            && is_time(t)
            && ends(end + 6)
        {
            time = Some(t.to_owned());
            end += 6;
        }
        let mut repeat = None;
        if let Some(rest) = text.get(end..).and_then(|r| r.strip_prefix(" every ")) {
            if let Some(r) = REPEATS.iter().find(|r| rest.starts_with(**r) && ends(end + 7 + r.len())) {
                repeat = Some((*r).to_owned());
                end += 7 + r.len();
            }
        }
        return Some(When { date: date.to_owned(), time, repeat, span: i..end });
    }
    None
}

/// The first due date in `text`, and the text without it.
fn due_date(text: &str) -> (Option<When>, String) {
    match find_when(text) {
        Some(w) => {
            let rest = format!("{}{}", &text[..w.span.start], &text[w.span.end..]);
            (Some(w), rest.split_whitespace().collect::<Vec<_>>().join(" "))
        }
        None => (None, text.to_owned()),
    }
}

/// `HH:MM`, 24-hour.
pub fn is_time(s: &str) -> bool {
    let b = s.as_bytes();
    b.len() == 5
        && b[2] == b':'
        && s[..2].parse::<u32>().is_ok_and(|h| h < 24 && b[0].is_ascii_digit() && b[1].is_ascii_digit())
        && s[3..].parse::<u32>().is_ok_and(|m| m < 60 && b[3].is_ascii_digit() && b[4].is_ascii_digit())
}

/// The next date of a repeat after `date`: counted from the scheduled date, then on until it's
/// after `today`, so a repeat ticked late lands in the future. A month on the 31st keeps to the
/// month's last day.
pub fn next_date(date: &str, repeat: &str, today: &str) -> Option<String> {
    let start: jiff::civil::Date = date.parse().ok()?;
    let today: jiff::civil::Date = today.parse().ok()?;
    let mut n = 1i64;
    loop {
        let next = match repeat {
            "day" => start.checked_add(jiff::Span::new().days(n)).ok()?,
            "week" => start.checked_add(jiff::Span::new().weeks(n)).ok()?,
            "month" => start.checked_add(jiff::Span::new().months(n)).ok()?,
            "weekday" => {
                // n weekdays after the start.
                let mut d = start;
                let mut left = n;
                while left > 0 {
                    d = d.tomorrow().ok()?;
                    if !matches!(d.weekday(), jiff::civil::Weekday::Saturday | jiff::civil::Weekday::Sunday) {
                        left -= 1;
                    }
                }
                d
            }
            _ => return None,
        };
        if next > today {
            return Some(next.to_string());
        }
        n += 1;
        if n > 10_000 {
            return None;
        }
    }
}

/// `YYYY-MM-DD` with a real month and day.
pub fn is_date(s: &str) -> bool {
    let b = s.as_bytes();
    if b.len() != 10 || b[4] != b'-' || b[7] != b'-' {
        return false;
    }
    let num = |r: std::ops::Range<usize>| s.get(r).filter(|p| p.bytes().all(|c| c.is_ascii_digit())).and_then(|p| p.parse::<u32>().ok());
    matches!((num(0..4), num(5..7), num(8..10)), (Some(_), Some(1..=12), Some(1..=31)))
}

/// Every task in a note's Markdown. The first line is the title, never a task; lines in fenced
/// code are skipped, except a ```` ```kanban ```` block, whose `##` headings name the cards' column.
/// A checkbox with nothing after it is still being typed and isn't a task yet.
pub fn parse(body: &str) -> Vec<Task> {
    let mut out = Vec::new();
    let (mut in_fence, mut in_board) = (false, false);
    let mut column: Option<String> = None;
    for (i, line) in body.lines().enumerate().skip(1) {
        if let Some(info) = fence(line) {
            if in_board || in_fence {
                (in_board, in_fence, column) = (false, false, None);
            } else if info == "kanban" {
                in_board = true;
            } else {
                in_fence = true;
            }
            continue;
        }
        if in_fence {
            continue;
        }
        if in_board && let Some(h) = line.trim_start().strip_prefix("##") {
            if h.is_empty() || h.starts_with([' ', '\t']) {
                column = Some(h.trim().to_owned());
                continue;
            }
        }
        let Some((done, rest)) = checkbox(line) else { continue };
        let (when, text) = due_date(rest);
        if text.is_empty() {
            continue;
        }
        let (due, time, repeat) = match when {
            Some(w) => (Some(w.date), w.time, w.repeat),
            None => (None, None, None),
        };
        out.push(Task { line: i, text, done, due, time, repeat, column: if in_board { column.clone() } else { None } });
    }
    out
}

/// Replaces a note's rows in `note_tasks` with `tasks`, in one transaction.
pub async fn index(db: &sqlx::SqlitePool, note: &str, tasks: &[Task]) -> sqlx::Result<()> {
    let mut tx = db.begin().await?;
    index_in(&mut tx, note, tasks).await?;
    tx.commit().await
}

/// `index` inside a transaction the caller already has, e.g. an import's.
pub async fn index_in(tx: &mut sqlx::SqliteConnection, note: &str, tasks: &[Task]) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM note_tasks WHERE note_id = ?").bind(note).execute(&mut *tx).await?;
    for t in tasks {
        sqlx::query("INSERT INTO note_tasks (note_id, line, text, done, due, time, repeat, board_column) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
            .bind(note)
            .bind(t.line as i64)
            .bind(&t.text)
            .bind(t.done)
            .bind(&t.due)
            .bind(&t.time)
            .bind(&t.repeat)
            .bind(&t.column)
            .execute(&mut *tx)
            .await?;
    }
    Ok(())
}

/// Indexes the tasks of every note written before `note_tasks` existed. Runs at startup, once.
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
            Err(e) => tracing::error!("indexing tasks of note {id}: {e:#}"),
        }
    }
    sqlx::query("INSERT INTO settings (key, value) VALUES (?, 'true')").bind(BACKFILLED).execute(&state.db).await?;
    if !ids.is_empty() {
        tracing::info!("indexed tasks of {} notes", ids.len());
    }
    Ok(())
}

/// A task as the app and the agent API show it: where it is, and what it says.
#[derive(Serialize, Debug, Clone)]
pub struct TaskItem {
    pub note: String,
    /// The note's title.
    pub title: String,
    /// The note's notebook, `null` at the top level.
    pub notebook: Option<String>,
    pub line: i64,
    pub text: String,
    pub done: bool,
    pub due: Option<String>,
    /// `HH:MM`: a reminder at that time on `due`, in each person's own time zone.
    pub time: Option<String>,
    /// `day`, `weekday`, `week` or `month`.
    pub repeat: Option<String>,
    pub column: Option<String>,
}

/// Tasks in notes `user` can see right now, the same set as /tree, by due date (undated last),
/// then note and line. `done` keeps only open (`false`) or only done (`true`) ones;
/// `due_before` only those due before that date.
pub async fn visible(state: &AppState, user: &str, done: Option<bool>, due_before: Option<&str>) -> sqlx::Result<Vec<TaskItem>> {
    type Row = (String, String, Option<String>, i64, String, bool, Option<String>, Option<String>, Option<String>, Option<String>);
    let rows: Vec<Row> = sqlx::query_as(concat!(
        visible_notes!(),
        "SELECT n.id, n.title, n.notebook_id, t.line, t.text, t.done, t.due, t.time, t.repeat, t.board_column
         FROM note_tasks t JOIN notes n ON n.id = t.note_id
         WHERE n.deleted_at IS NULL AND n.hide_tasks = 0 AND n.id IN (SELECT id FROM visible)
           AND (?2 IS NULL OR t.done = ?2) AND (?3 IS NULL OR t.due < ?3)
         ORDER BY t.due IS NULL, t.due, t.time IS NULL, t.time, n.title, n.id, t.line"
    ))
    .bind(user)
    .bind(done)
    .bind(due_before)
    .fetch_all(&state.db)
    .await?;
    Ok(rows
        .into_iter()
        .map(|(note, title, notebook, line, text, done, due, time, repeat, column)| TaskItem { note, title, notebook, line, text, done, due, time, repeat, column })
        .collect())
}

/// What ticking a task did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Ticked {
    /// Its box changed (or already read that way).
    Box,
    /// It repeats, so it stayed open and its date moved to this one.
    Moved(String),
}

/// Sets the box of the task on `line` of `note` to `done`, as `user`, on the note's latest text.
/// Ticking a repeating task moves its date on instead (see `next_date`; `today` is the ticker's
/// own date). If that line isn't a task reading `text` any more (someone edited it since the list
/// was loaded), nothing changes and it's a conflict.
pub async fn set_done(state: &AppState, user: &str, note: &str, line: usize, text: &str, done: bool) -> ApiResult<Ticked> {
    set_done_on(state, user, note, line, text, done, None).await
}

/// `set_done`, with the ticker's date for a repeat (their local today); `None` uses the server's.
pub async fn set_done_on(state: &AppState, user: &str, note: &str, line: usize, text: &str, done: bool, today: Option<&str>) -> ApiResult<Ticked> {
    let today = match today {
        Some(t) if is_date(t) => t.to_owned(),
        _ => jiff::Timestamp::now().to_zoned_datetime(jiff::tz::TimeZone::UTC).date().to_string(),
    };
    match note_role(&state.db, user, note).await? {
        None => return Err(AppError::NotFound),
        Some(role) if role < Role::Editor => return Err(AppError::Forbidden),
        Some(_) => {}
    }
    let id: Uuid = note.parse().map_err(|_| AppError::NotFound)?;
    let found = AtomicBool::new(false);
    let moved = std::sync::Mutex::new(None);
    write_text(state, id, user, None, |body| {
        let Some(task) = parse(body).into_iter().find(|t| t.line == line && t.text == text) else {
            return body.to_owned();
        };
        found.store(true, Ordering::Relaxed);
        if done && !task.done && task.repeat.is_some() {
            let mut lines: Vec<&str> = body.split('\n').collect();
            let l = lines[line];
            let Some(w) = find_when(l) else { return body.to_owned() };
            let Some(next) = next_date(&w.date, w.repeat.as_deref().unwrap_or_default(), &today) else {
                return body.to_owned();
            };
            let at = w.span.start + 1;
            let changed = format!("{}{next}{}", &l[..at], &l[at + 10..]);
            *moved.lock().unwrap() = Some(next);
            lines[line] = &changed;
            return lines.join("\n");
        }
        if task.done == done {
            return body.to_owned();
        }
        let mut lines: Vec<&str> = body.split('\n').collect();
        let l = lines[line];
        let open = l.find('[').expect("a checkbox line has a [");
        let ticked = format!("{}[{}]{}", &l[..open], if done { 'x' } else { ' ' }, &l[open + 3..]);
        lines[line] = &ticked;
        lines.join("\n")
    })
    .await?;
    if !found.load(Ordering::Relaxed) {
        return Err(AppError::Conflict("That task changed in the note".into()));
    }
    Ok(match moved.into_inner().unwrap() {
        Some(next) => Ticked::Moved(next),
        None => Ticked::Box,
    })
}

/// The note `user`'s quick-added tasks go to: their Inbox, made at their top level the first time,
/// or again once the last one is trashed or gone.
async fn inbox(state: &AppState, user: &str) -> ApiResult<String> {
    let current: Option<String> = sqlx::query_scalar(
        "SELECT n.id FROM users u JOIN notes n ON n.id = u.inbox_note_id
         WHERE u.id = ? AND n.owner_id = u.id AND n.deleted_at IS NULL",
    )
    .bind(user)
    .fetch_optional(&state.db)
    .await?;
    if let Some(id) = current {
        return Ok(id);
    }
    let id = new_id();
    add_note(state, user, &id, None).await?;
    sqlx::query("UPDATE users SET inbox_note_id = ? WHERE id = ?").bind(&id).bind(user).execute(&state.db).await?;
    Ok(id)
}

/// Adds `- [ ] text @due` to the end of `user`'s Inbox, as its own line. Returns the Inbox's id.
pub async fn add(state: &AppState, user: &str, text: &str, due: Option<&str>) -> ApiResult<String> {
    add_when(state, user, text, due, None, None).await
}

/// `add` with a reminder time and a repeat, which both need a date.
pub async fn add_when(state: &AppState, user: &str, text: &str, due: Option<&str>, time: Option<&str>, repeat: Option<&str>) -> ApiResult<String> {
    let text = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if text.is_empty() {
        return Err(AppError::BadRequest("Say what the task is".into()));
    }
    if text.len() > MAX_TASK {
        return Err(AppError::BadRequest(format!("A task holds at most {MAX_TASK} bytes")));
    }
    if due.is_some_and(|d| !is_date(d)) {
        return Err(AppError::BadRequest("due is a date like 2026-10-20".into()));
    }
    if time.is_some_and(|t| !is_time(t)) {
        return Err(AppError::BadRequest("time is a 24-hour time like 14:30".into()));
    }
    if repeat.is_some_and(|r| !REPEATS.contains(&r)) {
        return Err(AppError::BadRequest("repeat is day, weekday, week or month".into()));
    }
    if due.is_none() && (time.is_some() || repeat.is_some()) {
        return Err(AppError::BadRequest("A time or repeat needs a due date".into()));
    }
    let id = inbox(state, user).await?;
    let mut line = format!("- [ ] {text}");
    if let Some(d) = due {
        line += &format!(" @{d}");
    }
    if let Some(t) = time {
        line += &format!(" {t}");
    }
    if let Some(r) = repeat {
        line += &format!(" every {r}");
    }
    let uuid: Uuid = id.parse().map_err(|_| AppError::NotFound)?;
    write_text(state, uuid, user, None, |current| {
        let current = current.trim_end_matches('\n');
        if current.trim().is_empty() { format!("Inbox\n{line}") } else { format!("{current}\n{line}") }
    })
    .await?;
    Ok(id)
}

#[derive(Deserialize)]
pub struct NewTask {
    pub text: String,
    pub due: Option<String>,
    pub time: Option<String>,
    pub repeat: Option<String>,
}

/// `POST /tasks {text, due?}`: a task for your Inbox note, from the quick add.
pub async fn create(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(t): Json<NewTask>) -> ApiResult<Json<serde_json::Value>> {
    let note = add_when(&state, &me.id, &t.text, t.due.as_deref(), t.time.as_deref(), t.repeat.as_deref()).await?;
    Ok(Json(serde_json::json!({ "note": note })))
}

#[derive(Deserialize)]
pub struct ListParams {
    pub done: Option<bool>,
}

#[derive(Serialize)]
pub struct TaskList {
    pub tasks: Vec<TaskItem>,
}

/// `GET /tasks?done=`: tasks in every note you can see.
pub async fn list(State(state): State<AppState>, CurrentUser(me): CurrentUser, Query(p): Query<ListParams>) -> ApiResult<Json<TaskList>> {
    Ok(Json(TaskList { tasks: visible(&state, &me.id, p.done, None).await? }))
}

#[derive(Deserialize)]
pub struct Toggle {
    pub note: String,
    pub line: usize,
    pub text: String,
    pub done: bool,
    /// The ticker's local date, so a repeat moves past their today, not the server's.
    pub today: Option<String>,
}

/// `POST /tasks/toggle {note, line, text, done, today?}`: ticks or unticks a task from the list.
/// A repeating task stays open and answers with its next date as `next`.
pub async fn toggle(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(t): Json<Toggle>) -> ApiResult<Json<serde_json::Value>> {
    let ticked = set_done_on(&state, &me.id, &t.note, t.line, &t.text, t.done, t.today.as_deref()).await?;
    Ok(Json(match ticked {
        Ticked::Moved(next) => serde_json::json!({ "ok": true, "next": next }),
        Ticked::Box => serde_json::json!({ "ok": true }),
    }))
}

#[cfg(test)]
mod tests {
    use super::{Task, find_when, next_date, parse};

    fn t(line: usize, text: &str, done: bool, due: Option<&str>, column: Option<&str>) -> Task {
        Task { line, text: text.into(), done, due: due.map(Into::into), time: None, repeat: None, column: column.map(Into::into) }
    }

    #[test]
    fn times_and_repeats_follow_the_date() {
        let body = "Errands\n- [ ] Tea @2026-12-10 14:30\n- [ ] Herbs @2026-12-11 08:00 every day\n- [ ] Bins @2026-12-12 every week!\n- [ ] Odd @2026-12-10 25:00 every year\n- [ ] Late @2026-12-10 9:30";
        let got: Vec<_> = parse(body).into_iter().map(|t| (t.text, t.due, t.time, t.repeat)).collect();
        let s = |v: &str| Some(v.to_owned());
        assert_eq!(
            got,
            vec![
                ("Tea".into(), s("2026-12-10"), s("14:30"), None),
                ("Herbs".into(), s("2026-12-11"), s("08:00"), s("day")),
                ("Bins !".into(), s("2026-12-12"), None, s("week")),
                ("Odd 25:00 every year".into(), s("2026-12-10"), None, None),
                ("Late 9:30".into(), s("2026-12-10"), None, None),
            ]
        );
        assert_eq!(find_when("x @2026-12-10 14:30 every weekday y").unwrap().span, 2..33);
    }

    #[test]
    fn repeats_move_past_today() {
        assert_eq!(next_date("2026-12-10", "day", "2026-12-10").as_deref(), Some("2026-12-11"));
        assert_eq!(next_date("2026-12-01", "day", "2026-12-10").as_deref(), Some("2026-12-11"));
        assert_eq!(next_date("2026-12-10", "week", "2026-12-10").as_deref(), Some("2026-12-17"));
        assert_eq!(next_date("2026-01-31", "month", "2026-01-31").as_deref(), Some("2026-02-28"));
        // Fri 2026-12-11 to Mon 2026-12-14.
        assert_eq!(next_date("2026-12-11", "weekday", "2026-12-11").as_deref(), Some("2026-12-14"));
        // Ticked early: the next one after the scheduled date.
        assert_eq!(next_date("2026-12-20", "week", "2026-12-10").as_deref(), Some("2026-12-27"));
        assert_eq!(next_date("2026-12-10", "year", "2026-12-10"), None);
    }

    #[test]
    fn checkbox_lines_are_tasks() {
        let body = "- [ ] Title is never a task\n- [ ] milk\n  * [x] eggs\n+ [X] bread\n- [ ]\n- [] nope\n-[ ] nope\n- [ ]nope\n- plain item\nText";
        assert_eq!(parse(body), vec![t(1, "milk", false, None, None), t(2, "eggs", true, None, None), t(3, "bread", true, None, None)]);
    }

    #[test]
    fn due_dates_come_out_of_the_text() {
        let body = "Garage\n- [ ] Call about the door @2026-10-12\n- [ ] Filter @2026-13-01\n- [ ] Mail me@2026-10-12 x\n- [ ] @2026-10-20 first, @2026-10-21 second";
        assert_eq!(
            parse(body),
            vec![
                t(1, "Call about the door", false, Some("2026-10-12"), None),
                t(2, "Filter @2026-13-01", false, None, None),
                t(3, "Mail me@2026-10-12 x", false, None, None),
                t(4, "first, @2026-10-21 second", false, Some("2026-10-20"), None),
            ]
        );
    }

    #[test]
    fn boards_give_columns_and_code_is_skipped() {
        let body = "Remodel\n```kanban\n## To do\n- [ ] Pick hardware\n- plain card\n## Doing\n- [x] Order tiles\n```\n- [ ] after\n```md\n- [ ] in code\n```\n~~~\n- [ ] tilde code\n~~~\n- [ ] last";
        assert_eq!(
            parse(body),
            vec![
                t(3, "Pick hardware", false, None, Some("To do")),
                t(6, "Order tiles", true, None, Some("Doing")),
                t(8, "after", false, None, None),
                t(15, "last", false, None, None),
            ]
        );
    }

    #[test]
    fn headings_outside_boards_are_not_columns() {
        assert_eq!(parse("Notes\n## Action items\n- [ ] Send estimate"), vec![t(2, "Send estimate", false, None, None)]);
    }
}
