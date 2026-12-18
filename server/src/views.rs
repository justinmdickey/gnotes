//! Saved views: a stored question about the notes of one type, a sort and a layout. A view never
//! changes a note, belongs to one person and is private to them. See "Phase 3" in
//! docs/specs/properties-and-views.md.
//!
//! A query is validated into one SQL statement with every value bound, starting from the same
//! `visible_notes!()` as /tree, so a view obeys sharing and the trash.

use std::collections::{BTreeMap, HashMap, HashSet};

use axum::{
    Json,
    extract::{Path, Query, State},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

use crate::{
    AppState,
    auth::{CurrentUser, User},
    error::{ApiResult, AppError},
    types::{Property, TypeRow, visible_types},
    util::{new_id, now_ms, parse_id},
};

const MAX_WHERE: usize = 10;
const MAX_SORT: usize = 2;
const MAX_COLUMNS: usize = 12;
const MAX_VIEWS: i64 = 30;
const MAX_NAME: usize = 60;
const DEFAULT_LIMIT: i64 = 200;
const MAX_LIMIT: i64 = 500;
const BUILTIN_COLUMNS: &[&str] = &["tags", "notebook", "updated"];

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Cond {
    pub field: String,
    pub op: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub value: Option<Value>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Sort {
    pub field: String,
    #[serde(default = "asc")]
    pub dir: String,
}

fn asc() -> String {
    "asc".into()
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct ViewQuery {
    pub type_id: String,
    #[serde(default, rename = "where")]
    pub conds: Vec<Cond>,
    #[serde(default)]
    pub sort: Vec<Sort>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(deny_unknown_fields)]
pub struct Layout {
    pub kind: String,
    #[serde(default)]
    pub columns: Vec<String>,
    /// A board's columns are this choice property's options.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub group_by: Option<String>,
    /// The properties a board card shows under its title.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub card: Vec<String>,
}

fn bad<T>(msg: impl Into<String>) -> ApiResult<T> {
    Err(AppError::BadRequest(msg.into()))
}

/// What a condition or sort key names.
enum Field<'a> {
    Prop(&'a Property),
    /// The finish of a date range property, named `<id>.end`; the bare id is its start.
    PropEnd(&'a Property),
    Title,
    Tag,
    Notebook,
    Updated,
    Pinned,
}

/// `Ok(None)` for a property that is gone when `lenient`, else 400.
fn resolve<'a>(t: &'a TypeRow, name: &str, lenient: bool) -> ApiResult<Option<Field<'a>>> {
    Ok(Some(match name {
        "title" => Field::Title,
        "tag" => Field::Tag,
        "notebook" => Field::Notebook,
        "updated" => Field::Updated,
        "pinned" => Field::Pinned,
        id if id.ends_with(".end") => match t.live().find(|p| p.kind == "daterange" && p.id == id[..id.len() - 4]) {
            Some(p) => Field::PropEnd(p),
            None if lenient => return Ok(None),
            None => return bad(format!("{id} is not a field of {}", t.name)),
        },
        id => match t.live().find(|p| p.id == id) {
            Some(p) => Field::Prop(p),
            None if lenient => return Ok(None),
            None => return bad(format!("{id} is not a field of {}", t.name)),
        },
    }))
}

enum Bind {
    S(String),
    F(f64),
    I(i64),
}

/// The statement's binds in order; `?1` is always the asking user.
struct Sql(Vec<Bind>);

impl Sql {
    fn new(user: &str) -> Sql {
        Sql(vec![Bind::S(user.to_owned())])
    }
    fn add(&mut self, b: Bind) -> String {
        self.0.push(b);
        format!("?{}", self.0.len())
    }
    fn s(&mut self, v: &str) -> String {
        self.add(Bind::S(v.to_owned()))
    }
}

fn like_escape(s: &str) -> String {
    s.replace('\\', "\\\\").replace('%', "\\%").replace('_', "\\_")
}

fn today(tz: &jiff::tz::TimeZone) -> jiff::civil::Date {
    tz.to_datetime(jiff::Timestamp::now()).date()
}

/// `YYYY-MM-DD`, `today`, `today+N` or `today-N` in the asker's zone.
fn date_value(v: &str, tz: &jiff::tz::TimeZone) -> ApiResult<jiff::civil::Date> {
    if let Some(rest) = v.strip_prefix("today") {
        let n: i64 = if rest.is_empty() { 0 } else { rest.parse().map_err(|_| AppError::BadRequest(format!("{v} is not a date")))? };
        if !rest.is_empty() && !(rest.starts_with('+') || rest.starts_with('-')) {
            return bad(format!("{v} is not a date"));
        }
        return today(tz).checked_add(jiff::Span::new().days(n)).map_err(|_| AppError::BadRequest(format!("{v} is not a date")));
    }
    if v.len() != 10 {
        return bad(format!("{v} is not a date like 2026-09-18"));
    }
    v.parse::<jiff::civil::Date>().map_err(|_| AppError::BadRequest(format!("{v} is not a date like 2026-09-18")))
}

fn day_ms(d: jiff::civil::Date, tz: &jiff::tz::TimeZone) -> ApiResult<i64> {
    Ok(tz.to_timestamp(d.at(0, 0, 0, 0)).map_err(|_| AppError::BadRequest("That date is out of range".into()))?.as_millisecond())
}

fn need_str(c: &Cond) -> ApiResult<&str> {
    match &c.value {
        Some(Value::String(s)) => Ok(s),
        _ => bad(format!("{} {} needs a text value", c.field, c.op)),
    }
}

fn need_num(c: &Cond) -> ApiResult<f64> {
    match &c.value {
        Some(Value::Number(n)) => Ok(n.as_f64().unwrap_or(0.0)),
        _ => bad(format!("{} {} needs a number", c.field, c.op)),
    }
}

fn unfit<T>(c: &Cond) -> ApiResult<T> {
    bad(format!("{} can't be tested with {}", c.field, c.op))
}

/// `EXISTS` over a note's stored values of one property; `NOT EXISTS` when `not`.
fn exists(sql: &mut Sql, prop: &str, extra: &str, not: bool) -> String {
    let p = sql.s(prop);
    format!("{}EXISTS (SELECT 1 FROM note_props p WHERE p.note_id = n.id AND p.prop_id = {p}{extra})", if not { "NOT " } else { "" })
}

fn cond_sql(sql: &mut Sql, f: &Field, c: &Cond, tz: &jiff::tz::TimeZone) -> ApiResult<String> {
    let op = c.op.as_str();
    let empties = |sql: &mut Sql, prop: &Property| match op {
        "empty" => Some(exists(sql, &prop.id, " AND (p.text_value IS NOT NULL AND p.text_value != '' OR p.num_value IS NOT NULL)", true)),
        "not_empty" => Some(exists(sql, &prop.id, " AND (p.text_value IS NOT NULL AND p.text_value != '' OR p.num_value IS NOT NULL)", false)),
        _ => None,
    };
    Ok(match f {
        Field::Prop(p) | Field::PropEnd(p) if p.kind == "daterange" => {
            // Row 0 holds the start, row 1 the finish; an end left open is an empty string.
            let ord = i64::from(matches!(f, Field::PropEnd(_)));
            let set = " AND p.text_value IS NOT NULL AND p.text_value != ''";
            match op {
                "empty" => exists(sql, &p.id, &format!(" AND p.ord = {ord}{set}"), true),
                "not_empty" => exists(sql, &p.id, &format!(" AND p.ord = {ord}{set}"), false),
                "is" | "before" | "after" => {
                    let cmp = match op {
                        "is" => "=",
                        "before" => "<",
                        _ => ">",
                    };
                    let d = date_value(need_str(c)?, tz)?.to_string();
                    let b = sql.s(&d);
                    exists(sql, &p.id, &format!(" AND p.ord = {ord}{set} AND p.text_value {cmp} {b}"), false)
                }
                _ => return unfit(c),
            }
        }
        Field::PropEnd(_) => return unfit(c),
        Field::Prop(p) => {
            if let Some(s) = empties(sql, p) {
                return Ok(s);
            }
            match p.kind.as_str() {
                "text" => match op {
                    "contains" => {
                        let v = format!("%{}%", like_escape(need_str(c)?));
                        let b = sql.s(&v);
                        exists(sql, &p.id, &format!(" AND p.text_value LIKE {b} ESCAPE '\\'"), false)
                    }
                    "is" => {
                        let b = sql.s(need_str(c)?);
                        exists(sql, &p.id, &format!(" AND p.text_value = {b}"), false)
                    }
                    _ => return unfit(c),
                },
                "number" | "rating" => {
                    let cmp = match op {
                        "eq" => "=",
                        "lt" => "<",
                        "lte" => "<=",
                        "gt" => ">",
                        "gte" => ">=",
                        _ => return unfit(c),
                    };
                    let b = sql.add(Bind::F(need_num(c)?));
                    exists(sql, &p.id, &format!(" AND p.num_value {cmp} {b}"), false)
                }
                "date" => {
                    let cmp = match op {
                        "is" => "=",
                        "before" => "<",
                        "after" => ">",
                        _ => return unfit(c),
                    };
                    let d = date_value(need_str(c)?, tz)?.to_string();
                    let b = sql.s(&d);
                    exists(sql, &p.id, &format!(" AND p.text_value {cmp} {b}"), false)
                }
                "choice" => {
                    if op != "is" && op != "is_not" {
                        return unfit(c);
                    }
                    let ids: Vec<String> = match &c.value {
                        Some(Value::String(s)) => vec![s.clone()],
                        Some(Value::Array(a)) if !a.is_empty() && a.iter().all(Value::is_string) => a.iter().filter_map(|v| v.as_str().map(str::to_owned)).collect(),
                        _ => return bad(format!("{} {} needs an option id or a list of them", c.field, c.op)),
                    };
                    let known: HashSet<&str> = p.options.iter().flatten().map(|o| o.id.as_str()).collect();
                    if let Some(x) = ids.iter().find(|i| !known.contains(i.as_str())) {
                        return bad(format!("{x} is not an option of {}", p.name));
                    }
                    let marks: Vec<String> = ids.iter().map(|i| sql.s(i)).collect();
                    exists(sql, &p.id, &format!(" AND p.text_value IN ({})", marks.join(", ")), op == "is_not")
                }
                "link" => match op {
                    "is" => {
                        let id = need_str(c)?;
                        if parse_id(id).is_none() {
                            return bad("A link's value is a note id");
                        }
                        let b = sql.s(id);
                        exists(sql, &p.id, &format!(" AND p.text_value = {b}"), false)
                    }
                    _ => return unfit(c),
                },
                _ => return unfit(c),
            }
        }
        Field::Title => match op {
            "contains" => {
                let b = sql.s(&format!("%{}%", like_escape(need_str(c)?)));
                format!("n.title LIKE {b} ESCAPE '\\'")
            }
            "is" => {
                let b = sql.s(need_str(c)?);
                format!("n.title = {b} COLLATE NOCASE")
            }
            "empty" => "n.title = ''".into(),
            "not_empty" => "n.title != ''".into(),
            _ => return unfit(c),
        },
        Field::Tag => {
            if op != "is" {
                return unfit(c);
            }
            let tag = need_str(c)?.trim_start_matches('#').to_lowercase();
            let (a, b) = (sql.s(&tag), sql.s(&format!("{}/%", like_escape(&tag))));
            format!("EXISTS (SELECT 1 FROM note_tags g WHERE g.note_id = n.id AND (g.tag = {a} OR g.tag LIKE {b} ESCAPE '\\'))")
        }
        Field::Notebook => {
            if op != "in" {
                return unfit(c);
            }
            let id = need_str(c)?;
            if parse_id(id).is_none() {
                return bad("A notebook's value is a notebook id");
            }
            let b = sql.s(id);
            format!(
                "n.notebook_id IN (WITH RECURSIVE sub(id) AS (SELECT {b} UNION SELECT nb.id FROM notebooks nb JOIN sub ON nb.parent_id = sub.id WHERE nb.deleted_at IS NULL) SELECT id FROM sub)"
            )
        }
        Field::Pinned => {
            if op != "is" {
                return unfit(c);
            }
            match &c.value {
                Some(Value::Bool(v)) => format!("n.pinned = {}", i64::from(*v)),
                _ => return bad("pinned is true or false"),
            }
        }
        Field::Updated => {
            let d = date_value(need_str(c)?, tz)?;
            let start = day_ms(d, tz)?;
            let end = day_ms(d.tomorrow().map_err(|_| AppError::BadRequest("That date is out of range".into()))?, tz)?;
            match op {
                "is" => {
                    let (a, b) = (sql.add(Bind::I(start)), sql.add(Bind::I(end)));
                    format!("n.updated_at >= {a} AND n.updated_at < {b}")
                }
                "before" => format!("n.updated_at < {}", sql.add(Bind::I(start))),
                "after" => format!("n.updated_at >= {}", sql.add(Bind::I(end))),
                _ => return unfit(c),
            }
        }
    })
}

/// One row of a view's result.
#[derive(Serialize)]
pub struct Row {
    pub id: String,
    pub title: String,
    pub notebook_id: Option<String>,
    pub updated_at: i64,
    pub pinned: bool,
    pub tags: Vec<String>,
    pub props: BTreeMap<String, Value>,
}

#[derive(Serialize)]
pub struct Run {
    pub total: i64,
    pub type_total: i64,
    pub ignored: Vec<Value>,
    pub rows: Vec<Row>,
    pub links: BTreeMap<String, String>,
}

/// The asker's zone, UTC when unset or unknown.
async fn zone(state: &AppState, user: &str) -> jiff::tz::TimeZone {
    let name: Option<String> = sqlx::query_scalar("SELECT tz FROM users WHERE id = ?").bind(user).fetch_optional(&state.db).await.ok().flatten().flatten();
    name.and_then(|n| jiff::tz::TimeZone::get(&n).ok()).unwrap_or(jiff::tz::TimeZone::UTC)
}

/// A live type you can see, by id.
async fn find_type(state: &AppState, me: &User, id: &str) -> ApiResult<TypeRow> {
    visible_types(state, me)
        .await?
        .into_iter()
        .map(|s| s.row)
        .find(|t| t.id == id && t.deleted_at.is_none())
        .ok_or_else(|| AppError::BadRequest("No such type".into()))
}

/// Checks a query against the type and answers it. `lenient`: a saved view whose property was removed
/// still runs, and says so in `ignored`. `notebooks`: an API key's notebook limit.
pub async fn run(state: &AppState, me: &User, notebooks: Option<&HashSet<String>>, q: &ViewQuery, lenient: bool, limit: i64, offset: i64) -> ApiResult<Run> {
    if q.conds.len() > MAX_WHERE {
        return bad(format!("A view has at most {MAX_WHERE} conditions"));
    }
    if q.sort.len() > MAX_SORT {
        return bad(format!("A view sorts by at most {MAX_SORT} fields"));
    }
    let t = find_type(state, me, &q.type_id).await?;
    let tz = zone(state, &me.id).await;
    let mut sql = Sql::new(&me.id);
    let mut ignored = Vec::new();
    let ty = sql.s(&t.id);
    let owner = sql.s(&t.owner_id);
    let mut base = format!("n.deleted_at IS NULL AND n.id IN (SELECT id FROM visible) AND n.type_id = {ty} AND n.owner_id = {owner}");
    if let Some(set) = notebooks {
        let ids = sql.s(&serde_json::to_string(&set.iter().collect::<Vec<_>>())?);
        base.push_str(&format!(" AND n.notebook_id IN (SELECT value FROM json_each({ids}))"));
    }
    // type_total is counted before the conditions; its binds are the prefix of the statement's.
    let type_binds = sql.0.len();
    let mut conds = Vec::new();
    for c in &q.conds {
        match resolve(&t, &c.field, lenient)? {
            Some(f) => conds.push(cond_sql(&mut sql, &f, c, &tz)?),
            None => ignored.push(json!({ "field": c.field, "in": "where" })),
        }
    }
    let mut joins = String::new();
    let mut order = Vec::new();
    for (i, s) in q.sort.iter().enumerate() {
        let dir = match s.dir.as_str() {
            "asc" => "ASC",
            "desc" => "DESC",
            _ => return bad("A sort direction is asc or desc"),
        };
        match resolve(&t, &s.field, lenient)? {
            None => ignored.push(json!({ "field": s.field, "in": "sort" })),
            Some(Field::Title) => order.push(format!("n.title COLLATE NOCASE {dir}")),
            Some(Field::Updated) => order.push(format!("n.updated_at {dir}")),
            Some(Field::Pinned) => order.push(format!("n.pinned {dir}")),
            Some(Field::Tag | Field::Notebook) => return bad(format!("A view can't sort by {}", s.field)),
            Some(Field::Prop(p) | Field::PropEnd(p)) if p.kind == "daterange" => {
                let (b, ord) = (sql.s(&p.id), i64::from(matches!(resolve(&t, &s.field, lenient)?, Some(Field::PropEnd(_)))));
                joins.push_str(&format!(" LEFT JOIN note_props s{i} ON s{i}.note_id = n.id AND s{i}.prop_id = {b} AND s{i}.ord = {ord}"));
                order.push(format!("NULLIF(s{i}.text_value, '') IS NULL, s{i}.text_value {dir}"));
            }
            Some(Field::PropEnd(_)) => return bad(format!("A view can't sort by {}", s.field)),
            Some(Field::Prop(p)) => {
                let b = sql.s(&p.id);
                joins.push_str(&format!(" LEFT JOIN note_props s{i} ON s{i}.note_id = n.id AND s{i}.prop_id = {b} AND s{i}.ord = 0"));
                match p.kind.as_str() {
                    "number" | "rating" => order.push(format!("s{i}.num_value IS NULL, s{i}.num_value {dir}")),
                    "choice" => {
                        let mut case = format!("CASE s{i}.text_value");
                        for (n, o) in p.options.iter().flatten().enumerate() {
                            case.push_str(&format!(" WHEN {} THEN {n}", sql.s(&o.id)));
                        }
                        case.push_str(" ELSE 9999 END");
                        order.push(format!("s{i}.text_value IS NULL, {case} {dir}"));
                    }
                    "link" => return bad(format!("A view can't sort by {}", p.name)),
                    _ => order.push(format!("s{i}.text_value IS NULL, s{i}.text_value COLLATE NOCASE {dir}")),
                }
            }
        }
    }
    if order.is_empty() {
        order.push("n.updated_at DESC".into());
    }
    order.push("n.title COLLATE NOCASE".into());
    order.push("n.id".into());
    let where_all = std::iter::once(base.clone()).chain(conds).collect::<Vec<_>>().join(" AND ");
    let visible = crate::search::visible_notes!();

    let total = {
        let text = format!("{visible} SELECT COUNT(*) FROM notes n WHERE {where_all}");
        scalar(state, text, &sql.0, sql.0.len()).await?
    };
    let type_total = {
        let text = format!("{visible} SELECT COUNT(*) FROM notes n WHERE {base}");
        scalar(state, text, &sql.0, type_binds).await?
    };
    let limit = limit.clamp(0, MAX_LIMIT);
    let (l, o) = (sql.add(Bind::I(limit)), sql.add(Bind::I(offset.max(0))));
    let text = format!(
        "{visible} SELECT n.id, n.title, n.notebook_id, n.updated_at, n.pinned FROM notes n{joins} WHERE {where_all} ORDER BY {} LIMIT {l} OFFSET {o}",
        order.join(", ")
    );
    let mut query = sqlx::query_as::<_, (String, String, Option<String>, i64, bool)>(sqlx::AssertSqlSafe(text));
    for b in &sql.0 {
        query = match b {
            Bind::S(s) => query.bind(s),
            Bind::F(f) => query.bind(f),
            Bind::I(i) => query.bind(i),
        };
    }
    let found = query.fetch_all(&state.db).await?;
    let ids: Vec<&String> = found.iter().map(|r| &r.0).collect();
    let ids_json = serde_json::to_string(&ids)?;

    let mut tags: HashMap<String, Vec<String>> = HashMap::new();
    for (note, tag) in sqlx::query_as::<_, (String, String)>("SELECT note_id, tag FROM note_tags WHERE note_id IN (SELECT value FROM json_each(?)) ORDER BY tag")
        .bind(&ids_json)
        .fetch_all(&state.db)
        .await?
    {
        tags.entry(note).or_default().push(tag);
    }
    let kinds: HashMap<&str, &Property> = t.live().map(|p| (p.id.as_str(), p)).collect();
    let mut props: HashMap<String, BTreeMap<String, Value>> = HashMap::new();
    let mut targets: HashSet<String> = HashSet::new();
    // sqlx rows are positional tuples; naming them wouldn't help readers.
    #[allow(clippy::type_complexity)]
    let stored: Vec<(String, String, i64, Option<String>, Option<f64>)> = sqlx::query_as(
        "SELECT note_id, prop_id, ord, text_value, num_value FROM note_props WHERE note_id IN (SELECT value FROM json_each(?)) ORDER BY note_id, prop_id, ord",
    )
    .bind(&ids_json)
    .fetch_all(&state.db)
    .await?;
    for (note, prop, ord, text, num) in stored {
        let Some(p) = kinds.get(prop.as_str()) else { continue };
        let slot = props.entry(note).or_default();
        if p.kind == "daterange" {
            // `{ start, end }`, an open end as null; a range with both ends open isn't stored at all.
            let text = text.filter(|s| !s.is_empty()).map_or(Value::Null, Value::String);
            let o = slot.entry(prop).or_insert_with(|| json!({ "start": null, "end": null }));
            o[if ord == 0 { "start" } else { "end" }] = text;
            continue;
        }
        match (p.kind.as_str(), text, num) {
            ("link", Some(id), _) => {
                targets.insert(id.clone());
                if p.multi {
                    if let Value::Array(a) = slot.entry(prop).or_insert_with(|| json!([])) {
                        a.push(json!(id))
                    }
                } else {
                    slot.insert(prop, json!(id));
                }
            }
            (_, _, Some(n)) => {
                slot.insert(prop, json!(n));
            }
            (_, Some(s), _) => {
                slot.insert(prop, json!(s));
            }
            _ => {}
        }
    }
    let mut links = BTreeMap::new();
    if !targets.is_empty() {
        let mut text = format!("{visible} SELECT id, title FROM notes WHERE deleted_at IS NULL AND id IN (SELECT id FROM visible) AND id IN (SELECT value FROM json_each(?2))");
        if notebooks.is_some() {
            text.push_str(" AND notebook_id IN (SELECT value FROM json_each(?3))");
        }
        let mut query = sqlx::query_as::<_, (String, String)>(sqlx::AssertSqlSafe(text)).bind(&me.id).bind(serde_json::to_string(&targets)?);
        if let Some(set) = notebooks {
            query = query.bind(serde_json::to_string(&set.iter().collect::<Vec<_>>())?);
        }
        for (id, title) in query.fetch_all(&state.db).await? {
            links.insert(id, title);
        }
    }
    let rows = found
        .into_iter()
        .map(|(id, title, notebook_id, updated_at, pinned)| Row {
            tags: tags.remove(&id).unwrap_or_default(),
            props: props.remove(&id).unwrap_or_default(),
            id,
            title,
            notebook_id,
            updated_at,
            pinned,
        })
        .collect();
    Ok(Run { total, type_total, ignored, rows, links })
}

async fn scalar(state: &AppState, text: String, binds: &[Bind], keep: usize) -> ApiResult<i64> {
    let mut query = sqlx::query_scalar::<_, i64>(sqlx::AssertSqlSafe(text));
    for b in &binds[..keep] {
        query = match b {
            Bind::S(s) => query.bind(s),
            Bind::F(f) => query.bind(f),
            Bind::I(i) => query.bind(i),
        };
    }
    Ok(query.fetch_one(&state.db).await?)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct QueryBody {
    pub query: ViewQuery,
    pub limit: Option<i64>,
    pub offset: Option<i64>,
}

/// A body that doesn't fit its shape is 400 with what was wrong, not axum's 422.
fn parse<T: serde::de::DeserializeOwned>(v: Value) -> ApiResult<T> {
    serde_json::from_value(v).map_err(|e| AppError::BadRequest(e.to_string()))
}

/// `POST /api/query`: runs a query without saving it.
pub async fn query(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(body): Json<Value>) -> ApiResult<Json<Run>> {
    let body: QueryBody = parse(body)?;
    Ok(Json(run(&state, &me, None, &body.query, false, body.limit.unwrap_or(DEFAULT_LIMIT), body.offset.unwrap_or(0)).await?))
}

/// A stored view.
pub struct View {
    pub id: String,
    pub name: String,
    pub query: ViewQuery,
    pub layout: Layout,
    pub position: i64,
    pub updated_at: i64,
}

type Raw = (String, String, String, String, i64, i64);

fn view(r: Raw) -> Option<View> {
    Some(View { id: r.0, name: r.1, query: serde_json::from_str(&r.2).ok()?, layout: serde_json::from_str(&r.3).ok()?, position: r.4, updated_at: r.5 })
}

pub async fn list_of(state: &AppState, owner: &str) -> ApiResult<Vec<View>> {
    let rows: Vec<Raw> = sqlx::query_as("SELECT id, name, query, layout, position, updated_at FROM saved_views WHERE owner_id = ? ORDER BY position, created_at")
        .bind(owner)
        .fetch_all(&state.db)
        .await?;
    Ok(rows.into_iter().filter_map(view).collect())
}

pub async fn one(state: &AppState, owner: &str, id: &str) -> ApiResult<View> {
    let row: Option<Raw> = sqlx::query_as("SELECT id, name, query, layout, position, updated_at FROM saved_views WHERE id = ? AND owner_id = ?").bind(id).bind(owner).fetch_optional(&state.db).await?;
    row.and_then(view).ok_or(AppError::NotFound)
}

fn as_json(v: &View, count: Option<i64>) -> Value {
    json!({ "id": v.id, "name": v.name, "query": v.query, "layout": v.layout, "position": v.position, "updated_at": v.updated_at, "count": count })
}

/// A saved view's count; `null` when its type is gone.
async fn count(state: &AppState, me: &User, notebooks: Option<&HashSet<String>>, v: &View) -> Option<i64> {
    run(state, me, notebooks, &v.query, true, 0, 0).await.ok().map(|r| r.total)
}

/// `GET /api/views`.
pub async fn list(State(state): State<AppState>, CurrentUser(me): CurrentUser) -> ApiResult<Json<Value>> {
    let mut out = Vec::new();
    for v in list_of(&state, &me.id).await? {
        let n = count(&state, &me, None, &v).await;
        out.push(as_json(&v, n));
    }
    Ok(Json(json!({ "views": out })))
}

fn clean_name(s: &str) -> ApiResult<String> {
    let s = s.trim();
    if s.is_empty() || s.chars().count() > MAX_NAME || s.chars().any(char::is_control) {
        return bad(format!("A view's name is 1 to {MAX_NAME} characters"));
    }
    Ok(s.to_owned())
}

/// Checks a layout against the type: columns are its property ids or `tags`, `notebook`, `updated`.
fn check_layout(l: &Layout, t: &TypeRow) -> ApiResult<()> {
    if l.kind == "board" {
        let Some(g) = &l.group_by else { return bad("A board needs group_by") };
        if !t.live().any(|p| &p.id == g && p.kind == "choice") {
            return bad(format!("{g} is not a choice property of {}", t.name));
        }
        if !l.columns.is_empty() {
            return bad("A board has no columns");
        }
        if l.card.len() > 3 {
            return bad("A card shows at most 3 properties");
        }
        let mut seen = HashSet::new();
        for c in &l.card {
            if c == g || !t.live().any(|p| &p.id == c) {
                return bad(format!("{c} cannot be shown on a card of {}", t.name));
            }
            if !seen.insert(c) {
                return bad("A card property is listed once");
            }
        }
        return Ok(());
    }
    if l.kind != "table" {
        return bad("A layout is a table or a board");
    }
    if l.group_by.is_some() || !l.card.is_empty() {
        return bad("Only a board groups or has cards");
    }
    if l.columns.len() > MAX_COLUMNS {
        return bad(format!("A table has at most {MAX_COLUMNS} columns"));
    }
    for c in &l.columns {
        if !BUILTIN_COLUMNS.contains(&c.as_str()) && !t.live().any(|p| &p.id == c) {
            return bad(format!("{c} is not a column of {}", t.name));
        }
    }
    let mut seen = HashSet::new();
    if !l.columns.iter().all(|c| seen.insert(c)) {
        return bad("A column is listed once");
    }
    Ok(())
}

/// A new view starts with every live property in order, then `tags`.
fn default_layout(t: &TypeRow) -> Layout {
    let mut columns: Vec<String> = t.live().take(MAX_COLUMNS - 1).map(|p| p.id.clone()).collect();
    columns.push("tags".into());
    Layout { kind: "table".into(), columns, group_by: None, card: Vec::new() }
}

/// A query that runs: the type exists and every field, operator and value fits.
async fn check_query(state: &AppState, me: &User, q: &ViewQuery) -> ApiResult<TypeRow> {
    run(state, me, None, q, false, 0, 0).await?;
    find_type(state, me, &q.type_id).await
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NewView {
    pub name: String,
    pub query: ViewQuery,
    pub layout: Option<Layout>,
}

/// `POST /api/views`.
pub async fn create(State(state): State<AppState>, CurrentUser(me): CurrentUser, Json(body): Json<Value>) -> ApiResult<Json<Value>> {
    let body: NewView = parse(body)?;
    let name = clean_name(&body.name)?;
    let t = check_query(&state, &me, &body.query).await?;
    let layout = body.layout.unwrap_or_else(|| default_layout(&t));
    check_layout(&layout, &t)?;
    let have: i64 = sqlx::query_scalar("SELECT COUNT(*) FROM saved_views WHERE owner_id = ?").bind(&me.id).fetch_one(&state.db).await?;
    if have >= MAX_VIEWS {
        return Err(AppError::Conflict(format!("You can keep {MAX_VIEWS} views")));
    }
    let position: i64 = sqlx::query_scalar("SELECT COALESCE(MAX(position) + 1, 0) FROM saved_views WHERE owner_id = ?").bind(&me.id).fetch_one(&state.db).await?;
    let (id, now) = (new_id(), now_ms());
    sqlx::query("INSERT INTO saved_views (id, owner_id, name, query, layout, position, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
        .bind(&id)
        .bind(&me.id)
        .bind(&name)
        .bind(serde_json::to_string(&body.query)?)
        .bind(serde_json::to_string(&layout)?)
        .bind(position)
        .bind(now)
        .bind(now)
        .execute(&state.db)
        .await?;
    state.hub.views_changed(&me.id);
    let v = one(&state, &me.id, &id).await?;
    let n = count(&state, &me, None, &v).await;
    Ok(Json(as_json(&v, n)))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct ViewPatch {
    pub name: Option<String>,
    pub query: Option<ViewQuery>,
    pub layout: Option<Layout>,
    pub position: Option<i64>,
}

/// `PATCH /api/views/{id}`.
pub async fn update(State(state): State<AppState>, CurrentUser(me): CurrentUser, Path(id): Path<String>, Json(body): Json<Value>) -> ApiResult<Json<Value>> {
    let body: ViewPatch = parse(body)?;
    let mut v = one(&state, &me.id, &id).await?;
    if body.name.is_none() && body.query.is_none() && body.layout.is_none() && body.position.is_none() {
        return bad("Send name, query, layout or position");
    }
    if let Some(n) = &body.name {
        v.name = clean_name(n)?;
    }
    if let Some(q) = body.query {
        let t = check_query(&state, &me, &q).await?;
        // A view moved to another type gets that type's default columns unless it sends its own.
        if q.type_id != v.query.type_id && body.layout.is_none() {
            v.layout = default_layout(&t);
        }
        v.query = q;
    }
    if let Some(l) = body.layout {
        check_layout(&l, &find_type(&state, &me, &v.query.type_id).await?)?;
        v.layout = l;
    }
    if let Some(p) = body.position {
        v.position = p;
    }
    sqlx::query("UPDATE saved_views SET name = ?, query = ?, layout = ?, position = ?, updated_at = ? WHERE id = ? AND owner_id = ?")
        .bind(&v.name)
        .bind(serde_json::to_string(&v.query)?)
        .bind(serde_json::to_string(&v.layout)?)
        .bind(v.position)
        .bind(now_ms())
        .bind(&id)
        .bind(&me.id)
        .execute(&state.db)
        .await?;
    state.hub.views_changed(&me.id);
    let v = one(&state, &me.id, &id).await?;
    let n = count(&state, &me, None, &v).await;
    Ok(Json(as_json(&v, n)))
}

/// `DELETE /api/views/{id}`.
pub async fn delete(State(state): State<AppState>, CurrentUser(me): CurrentUser, Path(id): Path<String>) -> ApiResult<Json<Value>> {
    let done = sqlx::query("DELETE FROM saved_views WHERE id = ? AND owner_id = ?").bind(&id).bind(&me.id).execute(&state.db).await?;
    if done.rows_affected() == 0 {
        return Err(AppError::NotFound);
    }
    state.hub.views_changed(&me.id);
    Ok(Json(json!({ "ok": true })))
}

#[derive(Deserialize)]
pub struct Paging {
    pub limit: Option<i64>,
    pub offset: Option<i64>,
}

/// `GET /api/views/{id}/notes`.
pub async fn notes(State(state): State<AppState>, CurrentUser(me): CurrentUser, Path(id): Path<String>, Query(p): Query<Paging>) -> ApiResult<Json<Run>> {
    let v = one(&state, &me.id, &id).await?;
    Ok(Json(run(&state, &me, None, &v.query, true, p.limit.unwrap_or(DEFAULT_LIMIT), p.offset.unwrap_or(0)).await?))
}
