//! Tasks, like the PWA's (web/src/Tasks.svelte): every open checkbox in every note you can see,
//! by due date, from the server's task index. Ticking one edits its note on the server; activating
//! one opens the note at that line. Also the New Task dialog, which adds to your Inbox note.
//! A task with a time is a reminder: it reads "Tomorrow 8:00 AM", and in the coming hour (or the
//! last day, still open) it moves up to Up Next with how long until it, or since. A repeating one
//! says so under it, and ticking it moves it to its next date.

use std::{cell::RefCell, rc::Rc};

use adw::prelude::*;
use gtk::glib;

use super::{sidebar, window::Main};
use crate::{
    api::{Error, TaskItem},
    bg,
};

/// Today as "YYYY-MM-DD" in local time, the form due dates are written in.
pub fn today() -> String {
    glib::DateTime::now_local().ok().and_then(|d| d.format("%Y-%m-%d").ok()).map(|s| s.to_string()).unwrap_or_default()
}

/// "YYYY-MM-DD" `n` days from today.
pub fn in_days(n: i32) -> String {
    glib::DateTime::now_local()
        .ok()
        .and_then(|d| d.add_days(n).ok())
        .and_then(|d| d.format("%Y-%m-%d").ok())
        .map(|s| s.to_string())
        .unwrap_or_default()
}

fn date(s: &str) -> Option<glib::DateTime> {
    let mut parts = s.split('-').map(|p| p.parse::<i32>().ok());
    let (y, m, d) = (parts.next()??, parts.next()??, parts.next()??);
    glib::DateTime::from_local(y, m, d, 12, 0, 0.0).ok()
}

/// "Today", "Tomorrow", "2 days late", "Fri", "Oct 20", and the style class it reads in.
pub fn due_label(due: &str) -> (String, &'static str) {
    let (Some(then), Some(now)) = (date(due), date(&today())) else { return (due.to_owned(), "") };
    let days = (then.difference(&now).as_seconds() as f64 / 86_400.0).round() as i64;
    match days {
        0 => ("Today".into(), "accent"),
        1 => ("Tomorrow".into(), ""),
        -1 => ("Yesterday".into(), "error"),
        d if d < 0 => (format!("{} days late", -d), "error"),
        d if d < 7 => (then.format("%a").map(|s| s.to_string()).unwrap_or_default(), ""),
        _ => (then.format("%b %-d").map(|s| s.to_string()).unwrap_or_default(), ""),
    }
}

/// Whether the desktop shows times on a 24-hour clock (GNOME's own setting, when it's there).
fn clock_24h() -> bool {
    let schema = "org.gnome.desktop.interface";
    gtk::gio::SettingsSchemaSource::default()
        .and_then(|s| s.lookup(schema, true))
        .is_some_and(|s| s.has_key("clock-format") && gtk::gio::Settings::new(schema).string("clock-format") == "24h")
}

/// "HH:MM" as the desktop writes times: "2:30 PM" or "14:30".
pub fn time_label(time: &str) -> String {
    let (h, m) = time.split_once(':').unwrap_or((time, "0"));
    let (h, m) = (h.parse::<u32>().unwrap_or(0), m.parse::<u32>().unwrap_or(0));
    if clock_24h() {
        return format!("{h:02}:{m:02}");
    }
    let twelve = if h % 12 == 0 { 12 } else { h % 12 };
    format!("{twelve}:{m:02} {}", if h < 12 { "AM" } else { "PM" })
}

/// "Today 2:30 PM", "Tomorrow 8:00 AM", "Thu 7:00 PM"; a late one only says how late.
pub fn when_label(due: &str, time: Option<&str>) -> (String, &'static str) {
    let (day, class) = due_label(due);
    match time {
        Some(t) if class != "error" => (format!("{day} {}", time_label(t)), class),
        _ => (day, class),
    }
}

/// "Every day", "Every weekday", "Every week", "Every month".
fn repeat_label(r: &str) -> String {
    format!("Every {r}")
}

/// Seconds until a task's reminder, negative once it's come; None without a date and time.
fn until(t: &TaskItem) -> Option<i64> {
    let (due, time) = (t.due.as_deref()?, t.time.as_deref()?);
    let mut d = due.split('-').map(|p| p.parse::<i32>().ok());
    let (y, mo, da) = (d.next()??, d.next()??, d.next()??);
    let (h, mi) = time.split_once(':')?;
    let at = glib::DateTime::from_local(y, mo, da, h.parse().ok()?, mi.parse().ok()?, 0.0).ok()?;
    Some(at.difference(&glib::DateTime::now_local().ok()?).as_seconds())
}

/// Up Next: reminders in the coming hour, and ones that came in the last day and are still open.
fn up_next(t: &TaskItem) -> bool {
    !t.done && until(t).is_some_and(|s| s < 60 * 60 && s > -24 * 60 * 60)
}

/// What an Up Next row shows: "In 38 min", "Now", "5 min ago", and its style class.
fn countdown(t: &TaskItem) -> (String, &'static str) {
    let s = until(t).unwrap_or(0);
    if s > 0 {
        let min = (s + 59) / 60;
        return (format!("In {min} min"), "accent");
    }
    if s > -60 {
        return ("Now".into(), "accent");
    }
    let ago = -s / 60;
    (if ago < 60 { format!("{ago} min ago") } else { format!("{} hr ago", ago / 60) }, "error")
}

/// What a row says under the task: its note, its column on a board, and how it repeats.
fn note_line(t: &TaskItem) -> String {
    let title = if t.title.trim().is_empty() { sidebar::UNTITLED } else { &t.title };
    let mut line = match &t.column {
        Some(c) => format!("{title} › {c}"),
        None => title.to_owned(),
    };
    if let Some(r) = &t.repeat {
        line.push_str(&format!(" · {}", repeat_label(r)));
    }
    line
}

/// A notebook's path, outermost first: (id, name, yours).
fn place_of(tree: &crate::api::Tree, mut id: Option<String>) -> Vec<(String, String, bool)> {
    let mut out = Vec::new();
    while let Some(nb) = id.and_then(|i| tree.notebooks.iter().find(|n| n.id == i)) {
        out.insert(0, (nb.id.clone(), nb.name.clone(), nb.role == crate::api::Role::Owner));
        id = nb.parent_id.clone();
    }
    out
}

/// The place a task's chip picks it with: your top notebook's id, "shared", or "notes" for loose notes.
fn scope_of(tree: &crate::api::Tree, t: &TaskItem) -> String {
    match place_of(tree, t.notebook.clone()).first() {
        Some((id, _, true)) => id.clone(),
        Some(_) => "shared".into(),
        None if tree.notes.iter().any(|n| n.id == t.note && n.role == crate::api::Role::Owner) => "notes".into(),
        None => "shared".into(),
    }
}

/// A task's section: the notebooks under the chosen top one ("Kitchen › Pantry"), or the top one's
/// own name for notes right in it, which come after its sub-notebooks. Elsewhere, the whole path.
/// Returns (key, label, rank) for ordering.
fn section_of(tree: &crate::api::Tree, t: &TaskItem, showing: &str) -> (String, String, usize) {
    let path = place_of(tree, t.notebook.clone());
    let mut tops: Vec<&crate::api::TreeNotebook> = tree.notebooks.iter().filter(|n| n.role == crate::api::Role::Owner && n.parent_id.is_none()).collect();
    tops.sort_by(|a, b| a.name.cmp(&b.name));
    let Some((top, _, mine)) = path.first() else {
        return if scope_of(tree, t) == "notes" { ("notes".into(), "Notes".into(), 2_000_000) } else { ("shared-notes".into(), "Shared with You".into(), 1_000_000) };
    };
    let rank = if *mine { tops.iter().position(|n| &n.id == top).unwrap_or(0) * 2 } else { 1_000_000 };
    let below = if showing == top && path.len() > 1 { &path[1..] } else { &path[..] };
    let label = below.iter().map(|p| p.1.as_str()).collect::<Vec<_>>().join(" › ");
    (path.last().map(|p| p.0.clone()).unwrap_or_default(), label, rank + usize::from(path.len() == 1))
}

struct State {
    items: Option<Vec<TaskItem>>,
    query: String,
    show_done: bool,
}

pub fn page(main: &Rc<Main>) -> adw::NavigationPage {
    let state = Rc::new(RefCell::new(State { items: None, query: String::new(), show_done: false }));
    let col = gtk::Box::builder()
        .orientation(gtk::Orientation::Vertical)
        .spacing(12)
        .margin_top(18)
        .margin_bottom(24)
        .margin_start(12)
        .margin_end(12)
        .build();
    let search = gtk::SearchEntry::builder().placeholder_text("Search tasks").build();
    let groups = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(18).build();
    col.append(&search);
    col.append(&groups);
    let clamp = adw::Clamp::builder().maximum_size(720).child(&col).build();
    let scroll = gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Never).vexpand(true).child(&clamp).build();

    let header = adw::HeaderBar::new();
    let add = gtk::Button::builder().icon_name("list-add-symbolic").tooltip_text("New Task (Ctrl+T)").action_name("win.new-task").build();
    header.pack_start(&add);

    let fill: Rc<dyn Fn()> = {
        let (main, state, groups) = (Rc::downgrade(main), state.clone(), groups.downgrade());
        Rc::new_cyclic(|me: &std::rc::Weak<Box<dyn Fn()>>| {
            let me = me.clone();
            Box::new(move || {
                let (Some(main), Some(groups)) = (main.upgrade(), groups.upgrade()) else { return };
                fill(&main, &state, &groups, &me);
            }) as Box<dyn Fn()>
        })
    };
    {
        let (state, fill) = (state.clone(), fill.clone());
        search.connect_search_changed(move |s| {
            state.borrow_mut().query = s.text().trim().to_lowercase();
            fill();
        });
    }

    let load = {
        let (weak, state, fill) = (Rc::downgrade(main), state.clone(), fill.clone());
        move || {
            let Some(main) = weak.upgrade() else { return };
            let (state, fill) = (state.clone(), fill.clone());
            glib::spawn_future_local(async move {
                let api = main.store.api.clone();
                match bg(async move { api.tasks().await }).await {
                    Ok(items) => state.borrow_mut().items = Some(items),
                    Err(Error::Offline(_)) => {
                        let mut s = state.borrow_mut();
                        s.items.get_or_insert_with(Vec::new);
                    }
                    Err(e) => main.toast(&e.to_string()),
                }
                fill();
            });
        }
    };
    load();
    // Countdowns move on: redrawn each half minute while Up Next has something in it.
    {
        let (alive, state, fill) = (groups.downgrade(), state.clone(), fill.clone());
        glib::timeout_add_seconds_local(30, move || {
            if alive.upgrade().is_none() {
                return glib::ControlFlow::Break;
            }
            if state.borrow().items.as_ref().is_some_and(|items| items.iter().any(up_next)) {
                fill();
            }
            glib::ControlFlow::Continue
        });
    }
    // Refetched whenever a note's tasks change anywhere, and redrawn when names or hidden notes change.
    {
        let (alive, reload) = (groups.downgrade(), load.clone());
        main.store.on_tasks(move || {
            if alive.upgrade().is_none() {
                return false;
            }
            reload();
            true
        });
        let alive = groups.downgrade();
        main.store.on_tree(move || {
            if alive.upgrade().is_none() {
                return false;
            }
            load();
            true
        });
    }

    let view = adw::ToolbarView::new();
    view.add_top_bar(&header);
    view.set_content(Some(&scroll));
    adw::NavigationPage::builder().title("Tasks").tag("tasks").child(&view).build()
}

/// Draws the groups: Overdue, Today, Upcoming, No Date, then Done if asked for.
fn fill(main: &Rc<Main>, state: &Rc<RefCell<State>>, groups: &gtk::Box, me: &std::rc::Weak<Box<dyn Fn()>>) {
    while let Some(c) = groups.first_child() {
        groups.remove(&c);
    }
    let s = state.borrow();
    let Some(items) = &s.items else {
        groups.append(&adw::Spinner::builder().height_request(32).build());
        return;
    };
    let q = &s.query;
    let tree = main.store.tree.borrow().clone();
    // Chips for the places with open tasks: your top notebooks A–Z, Shared, Notes, then All.
    let used: std::collections::HashSet<String> = items.iter().filter(|t| !t.done).map(|t| scope_of(&tree, t)).collect();
    let mut tops: Vec<&crate::api::TreeNotebook> = tree.notebooks.iter().filter(|n| n.role == crate::api::Role::Owner && n.parent_id.is_none() && used.contains(&n.id)).collect();
    tops.sort_by(|a, b| a.name.cmp(&b.name));
    let mut scopes: Vec<(String, String)> = tops.iter().map(|n| (n.id.clone(), n.name.clone())).collect();
    for (id, label) in [("shared", "Shared"), ("notes", "Notes")] {
        if used.contains(id) {
            scopes.push((id.into(), label.into()));
        }
    }
    if scopes.len() > 1 {
        scopes.push(("all".into(), "All".into()));
    } else {
        scopes.clear();
    }
    // A search looks through everything; otherwise the chosen place, or everything with nothing to choose.
    let picked = main.tasks_scope.borrow().clone();
    let showing = if !q.is_empty() || !scopes.iter().any(|(id, _)| *id == picked) { "all".to_owned() } else { picked };
    if !scopes.is_empty() && q.is_empty() {
        let chips = adw::ToggleGroup::builder().halign(gtk::Align::Start).css_classes(["round"]).build();
        for (id, label) in &scopes {
            chips.add(adw::Toggle::builder().label(label.as_str()).name(id.as_str()).build());
        }
        chips.set_active_name(Some(&showing));
        let (weak, me) = (Rc::downgrade(main), me.clone());
        chips.connect_active_name_notify(move |g| {
            let (Some(main), Some(name)) = (weak.upgrade(), g.active_name()) else { return };
            if *main.tasks_scope.borrow() == name.as_str() {
                return;
            }
            main.tasks_scope.replace(name.to_string());
            // Not from inside the toggle's own signal: redrawing removes it.
            let me = me.clone();
            glib::idle_add_local_once(move || {
                if let Some(f) = me.upgrade() {
                    f();
                }
            });
        });
        groups.append(&chips);
    }
    let shown: Vec<&TaskItem> = items
        .iter()
        .filter(|t| (showing == "all" || scope_of(&tree, t) == showing) && (q.is_empty() || t.text.to_lowercase().contains(q) || t.title.to_lowercase().contains(q)))
        .collect();
    let mut soon: Vec<&TaskItem> = shown.iter().copied().filter(|t| up_next(t)).collect();
    soon.sort_by_key(|t| until(t).unwrap_or(0));
    let open: Vec<&TaskItem> = shown.iter().copied().filter(|t| !t.done && !up_next(t)).collect();
    // One section per notebook, sub-notebooks A–Z before the top one's own, each soonest due first.
    let mut sections: Vec<(String, String, usize, Vec<&TaskItem>)> = Vec::new();
    for t in &open {
        let (key, label, rank) = section_of(&tree, t, &showing);
        match sections.iter_mut().find(|s| s.0 == key) {
            Some(s) => s.3.push(t),
            None => sections.push((key, label, rank, vec![t])),
        }
    }
    sections.sort_by(|a, b| a.2.cmp(&b.2).then_with(|| a.1.cmp(&b.1)));
    let done: Vec<&TaskItem> = shown.iter().copied().filter(|t| t.done).collect();
    let any = !sections.is_empty() || !soon.is_empty();
    if !soon.is_empty() {
        group(main, groups, "Up Next", &soon, me);
    }
    // Soonest first; on the same day by time, untimed last.
    let key = |t: &TaskItem| t.due.as_ref().map(|d| format!("{d} {}", t.time.as_deref().unwrap_or("~")));
    for (_, label, _, mut list) in sections {
        list.sort_by(|a, b| match (key(a), key(b)) {
            (Some(x), Some(y)) => x.cmp(&y),
            (Some(_), None) => std::cmp::Ordering::Less,
            (None, Some(_)) => std::cmp::Ordering::Greater,
            (None, None) => std::cmp::Ordering::Equal,
        });
        group(main, groups, &label, &list, me);
    }
    if !any {
        let status = if q.is_empty() {
            adw::StatusPage::builder()
                .icon_name("checkbox-checked-symbolic")
                .title("Nothing to Do")
                .description("Checkboxes in your notes show up here. Type “- [ ]” in a note, or add one with +.")
                .build()
        } else {
            adw::StatusPage::builder().icon_name("system-search-symbolic").title("No Results").description("No open task has those words").build()
        };
        status.add_css_class("compact");
        groups.append(&status);
    }
    if !done.is_empty() {
        if s.show_done {
            group(main, groups, "Done", &done, me);
        }
        let toggle = gtk::Button::builder()
            .label(if s.show_done { "Hide Done".to_owned() } else { format!("Show {} Done", done.len()) })
            .halign(gtk::Align::Center)
            .css_classes(["flat"])
            .build();
        let (state, me) = (state.clone(), me.clone());
        toggle.connect_clicked(move |_| {
            let show = !state.borrow().show_done;
            state.borrow_mut().show_done = show;
            if let Some(f) = me.upgrade() {
                f();
            }
        });
        groups.append(&toggle);
    }
    let hidden = main.store.tree.borrow().notes.iter().filter(|n| n.hide_tasks).count();
    if hidden > 0 {
        let line = if hidden == 1 { "1 note is hidden from Tasks".to_owned() } else { format!("{hidden} notes are hidden from Tasks") };
        groups.append(&gtk::Label::builder().label(line).css_classes(["dim-label", "caption"]).build());
    }
}

fn group(main: &Rc<Main>, groups: &gtk::Box, label: &str, items: &[&TaskItem], me: &std::rc::Weak<Box<dyn Fn()>>) {
    let title = gtk::Label::builder().label(label).xalign(0.0).css_classes(["heading"]).build();
    let list = gtk::ListBox::builder().css_classes(["boxed-list"]).selection_mode(gtk::SelectionMode::None).build();
    for t in items {
        list.append(&row(main, t, me));
    }
    let b = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).build();
    b.append(&title);
    b.append(&list);
    groups.append(&b);
}

fn row(main: &Rc<Main>, t: &TaskItem, me: &std::rc::Weak<Box<dyn Fn()>>) -> adw::ActionRow {
    let row = adw::ActionRow::builder()
        .title(glib::markup_escape_text(&t.text))
        .subtitle(glib::markup_escape_text(&note_line(t)))
        .activatable(true)
        .build();
    let check = gtk::CheckButton::builder().active(t.done).valign(gtk::Align::Center).tooltip_text(if t.done { "Mark Not Done" } else { "Mark Done" }).build();
    check.add_css_class("selection-mode");
    row.add_prefix(&check);
    if t.done {
        row.add_css_class("dim-label");
    }
    if let Some(due) = &t.due {
        let soon = up_next(t);
        let (text, class) = if soon { countdown(t) } else { when_label(due, t.time.as_deref()) };
        let when = gtk::Box::builder().spacing(4).valign(gtk::Align::Center).build();
        if t.time.is_some() && !t.done {
            when.append(&gtk::Image::builder().icon_name("alarm-symbolic").pixel_size(12).build());
        }
        let l = gtk::Label::builder().label(text).name("when").css_classes(["caption"]).build();
        when.append(&l);
        if !class.is_empty() && !t.done {
            when.add_css_class(class);
            l.add_css_class("heading");
        }
        row.add_suffix(&when);
    }
    {
        let (weak, task, me) = (Rc::downgrade(main), t.clone(), me.clone());
        check.connect_toggled(move |c| {
            let Some(main) = weak.upgrade() else { return };
            set_done(&main, &task, c.is_active(), me.clone());
        });
    }
    {
        let (weak, note, line) = (Rc::downgrade(main), t.note.clone(), t.line);
        row.connect_activated(move |_| {
            if let Some(main) = weak.upgrade() {
                main.open_task(&note, line);
            }
        });
    }
    row
}

/// Ticks or unticks a task in its note, with Undo; the list redraws from the server after.
pub fn set_done(main: &Rc<Main>, task: &TaskItem, done: bool, redraw: std::rc::Weak<Box<dyn Fn()>>) {
    let (api, m, task) = (main.store.api.clone(), main.clone(), task.clone());
    glib::spawn_future_local(async move {
        let (a, t) = (api.clone(), task.clone());
        match bg(async move { a.toggle_task(&t, done).await }).await {
            // A repeat stays open, on its next date.
            Ok(Some(next)) => m.toast(&format!("Next: {}", when_label(&next, task.time.as_deref()).0)),
            Ok(None) if done => {
                let (api, task) = (api.clone(), task.clone());
                m.toast_undo("Checked off", move || {
                    let (api, task) = (api.clone(), task.clone());
                    glib::spawn_future_local(async move {
                        let _ = bg(async move { api.toggle_task(&TaskItem { done: true, ..task }, false).await }).await;
                    });
                });
            }
            Ok(None) => {}
            Err(Error::Server { status: 409, .. }) => m.toast("That task changed in its note"),
            Err(Error::Offline(_)) => m.toast("Tasks can't be checked off offline yet"),
            Err(e) => m.toast(&e.to_string()),
        }
        // The server's tasks_changed redraws the list; this covers a failure, which sends none.
        if let Some(f) = redraw.upgrade() {
            f();
        }
    });
}

/// When a new task is due: a day, maybe a time and a repeat, or a timer in minutes from now.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct When {
    pub due: Option<String>,
    pub time: Option<String>,
    pub repeat: Option<String>,
    pub timer: Option<i64>,
}

impl When {
    /// The (due, time, repeat) to send: a timer is now plus its minutes, today or tomorrow.
    fn resolve(&self) -> (Option<String>, Option<String>, Option<String>) {
        if let Some(min) = self.timer
            && let Some(at) = glib::DateTime::now_local().ok().and_then(|d| d.add_minutes(min as i32).ok())
        {
            let fmt = |f: &str| at.format(f).ok().map(|s| s.to_string());
            return (fmt("%Y-%m-%d"), fmt("%H:%M"), None);
        }
        match &self.due {
            Some(_) => (self.due.clone(), self.time.clone(), self.repeat.clone()),
            None => (None, None, None),
        }
    }
}

/// Adds a task to the end of your Inbox note, from the New Task dialog or a driven run.
pub fn add(main: &Rc<Main>, text: String, when: When) {
    let (api, m) = (main.store.api.clone(), main.clone());
    let (due, time, repeat) = when.resolve();
    glib::spawn_future_local(async move {
        match bg(async move { api.add_task(&text, due.as_deref(), time.as_deref(), repeat.as_deref()).await }).await {
            Ok(_) => {
                m.toast("Added to Inbox");
                m.store.refresh_tree();
            }
            Err(Error::Offline(_)) => m.toast("Tasks can't be added offline yet"),
            Err(e) => m.toast(&e.to_string()),
        }
    });
}

/// New Task: one line, a due date, a reminder or timer, and a repeat, for the end of your Inbox note.
pub fn new_task(main: &Rc<Main>) {
    let dialog = adw::AlertDialog::new(Some("New Task"), Some("It goes on the end of your Inbox note"));
    let entry = gtk::Entry::builder().placeholder_text("What needs doing?").activates_default(true).build();
    let picked: Rc<RefCell<When>> = Default::default();
    let weekend = {
        let weekday = glib::DateTime::now_local().map(|d| d.day_of_week()).unwrap_or(1);
        let ahead = (6 - weekday).rem_euclid(7);
        in_days(if ahead == 0 { 7 } else { ahead })
    };
    let days = [None, Some(in_days(0)), Some(in_days(1)), Some(weekend), Some(in_days(7))];
    // A timer in minutes from now, or a time on the day it's due (today without one).
    let alarms: [(Option<i64>, Option<&str>); 6] = [(None, None), (Some(10), None), (Some(30), None), (Some(60), None), (None, Some("09:00")), (None, Some("18:00"))];
    let repeats = [None, Some("day"), Some("weekday"), Some("week"), Some("month")];
    let combo = |title: &str, labels: &[&str]| {
        adw::ComboRow::builder().title(title).model(&gtk::StringList::new(labels)).build()
    };
    let due_row = combo("Due", &["None", "Today", "Tomorrow", "Weekend", "Next Week"]);
    let alarm_labels: Vec<String> =
        ["No Reminder", "In 10 Minutes", "In 30 Minutes", "In 1 Hour"].into_iter().map(str::to_owned).chain([time_label("09:00"), time_label("18:00")]).collect();
    let alarm_row = combo("Remind Me", &alarm_labels.iter().map(String::as_str).collect::<Vec<_>>());
    let repeat_row = combo("Repeat", &["Never", "Every Day", "Every Weekday", "Every Week", "Every Month"]);
    // What the rows say, into `picked`; a repeat needs a day, and a timer doesn't repeat.
    let read = {
        let (picked, due_row, alarm_row, repeat_row) = (picked.clone(), due_row.clone(), alarm_row.clone(), repeat_row.clone());
        move || {
            let (timer, time) = alarms[alarm_row.selected() as usize % alarms.len()];
            let mut due = days[due_row.selected() as usize % days.len()].clone();
            if time.is_some() && due.is_none() {
                due = Some(in_days(0));
            }
            repeat_row.set_sensitive(due.is_some() && timer.is_none());
            let repeat = if repeat_row.is_sensitive() { repeats[repeat_row.selected() as usize % repeats.len()].map(str::to_owned) } else { None };
            picked.replace(When { due, time: time.map(str::to_owned), repeat, timer });
        }
    };
    read();
    for row in [&due_row, &alarm_row, &repeat_row] {
        let read = read.clone();
        row.connect_selected_notify(move |_| read());
    }
    let rows = gtk::ListBox::builder().css_classes(["boxed-list"]).selection_mode(gtk::SelectionMode::None).build();
    rows.append(&due_row);
    rows.append(&alarm_row);
    rows.append(&repeat_row);
    let body = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(12).build();
    body.append(&entry);
    body.append(&rows);
    dialog.set_extra_child(Some(&body));
    dialog.add_responses(&[("cancel", "Cancel"), ("add", "Add")]);
    dialog.set_response_appearance("add", adw::ResponseAppearance::Suggested);
    dialog.set_default_response(Some("add"));
    dialog.set_close_response("cancel");
    dialog.set_response_enabled("add", false);
    {
        let dialog = dialog.clone();
        entry.connect_changed(move |e| dialog.set_response_enabled("add", !e.text().trim().is_empty()));
    }
    let m = main.clone();
    dialog.connect_response(None, move |_, response| {
        let text = entry.text().trim().to_owned();
        if response == "add" && !text.is_empty() {
            add(&m, text, picked.borrow().clone());
        }
    });
    dialog.present(Some(&main.window));
}

/// Each task row on the Tasks page as "<task> | <what it says on the right>", with the section
/// it's in first ("Up Next: …"), for driven runs.
pub fn row_texts(main: &Main) -> Vec<String> {
    fn walk(w: &gtk::Widget, section: &mut String, out: &mut Vec<String>) {
        if let Some(l) = w.downcast_ref::<gtk::Label>()
            && l.has_css_class("heading")
            && l.parent().is_some_and(|p| p.downcast_ref::<gtk::Box>().is_some_and(|b| b.orientation() == gtk::Orientation::Vertical))
        {
            *section = l.label().to_string();
        }
        if let Some(row) = w.downcast_ref::<adw::ActionRow>() {
            let mut when = String::new();
            find_when(row.upcast_ref(), &mut when);
            out.push(format!("{section}: {} | {} | {when}", row.title(), row.subtitle().unwrap_or_default()));
            return;
        }
        let mut child = w.first_child();
        while let Some(c) = child {
            walk(&c, section, out);
            child = c.next_sibling();
        }
    }
    fn find_when(w: &gtk::Widget, out: &mut String) {
        if let Some(l) = w.downcast_ref::<gtk::Label>()
            && l.widget_name() == "when"
        {
            *out = l.label().to_string();
        }
        let mut child = w.first_child();
        while let Some(c) = child {
            find_when(&c, out);
            child = c.next_sibling();
        }
    }
    let mut out = Vec::new();
    if let Some(page) = main.nav.visible_page() {
        walk(page.upcast_ref(), &mut String::new(), &mut out);
    }
    out
}

/// The row on the Tasks page showing the task `text`, and its checkbox (for driven runs).
pub fn find_row(main: &Main, text: &str) -> Option<(adw::ActionRow, gtk::CheckButton)> {
    fn walk<T: IsA<gtk::Widget>>(w: &gtk::Widget, out: &mut Vec<T>) {
        if let Some(t) = w.downcast_ref::<T>() {
            out.push(t.clone());
        }
        let mut child = w.first_child();
        while let Some(c) = child {
            walk(&c, out);
            child = c.next_sibling();
        }
    }
    let page = main.nav.visible_page()?;
    let mut rows: Vec<adw::ActionRow> = Vec::new();
    walk(page.upcast_ref(), &mut rows);
    let row = rows.into_iter().find(|r| r.title() == glib::markup_escape_text(text).as_str())?;
    let mut checks: Vec<gtk::CheckButton> = Vec::new();
    walk(row.upcast_ref(), &mut checks);
    Some((row, checks.into_iter().next()?))
}

#[cfg(test)]
mod tests {
    use super::{due_label, in_days, when_label};

    #[test]
    fn due_dates_read_relative_to_today() {
        assert_eq!(due_label(&in_days(0)).0, "Today");
        assert_eq!(due_label(&in_days(1)).0, "Tomorrow");
        assert_eq!(due_label(&in_days(-1)), ("Yesterday".into(), "error"));
        assert_eq!(due_label(&in_days(-3)), ("3 days late".into(), "error"));
        assert_eq!(due_label("not a date").0, "not a date");
    }

    #[test]
    fn reminders_read_with_their_time() {
        let (text, class) = when_label(&in_days(1), Some("08:00"));
        assert!(text == "Tomorrow 8:00 AM" || text == "Tomorrow 08:00", "{text}");
        assert_eq!(class, "");
        // Late is late, whatever the time.
        assert_eq!(when_label(&in_days(-2), Some("08:00")).0, "2 days late");
    }
}
