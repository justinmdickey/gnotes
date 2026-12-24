//! The content pane's pages besides a note: nothing open, Recent, Search, Shared and Trash.

use std::rc::Rc;

use adw::prelude::*;
use gtk::glib;

use super::{
    sidebar::{self, title_of},
    store::now_ms,
    window::Main,
};
use crate::{
    api::{Role, TreeNote},
    bg,
};

fn page(tag: &str, title: &str, header: adw::HeaderBar, content: &impl IsA<gtk::Widget>) -> adw::NavigationPage {
    let view = adw::ToolbarView::new();
    view.add_top_bar(&header);
    view.set_content(Some(content));
    adw::NavigationPage::builder().title(title).tag(tag).child(&view).build()
}

fn header() -> adw::HeaderBar {
    adw::HeaderBar::new()
}

/// A scrolling column of boxed lists.
fn column() -> (gtk::ScrolledWindow, gtk::Box) {
    let b = gtk::Box::builder()
        .orientation(gtk::Orientation::Vertical)
        .spacing(24)
        .margin_top(24)
        .margin_bottom(24)
        .margin_start(12)
        .margin_end(12)
        .build();
    let clamp = adw::Clamp::builder().maximum_size(720).child(&b).build();
    let s = gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Never).vexpand(true).child(&clamp).build();
    (s, b)
}

fn boxed_list() -> gtk::ListBox {
    gtk::ListBox::builder().css_classes(["boxed-list"]).selection_mode(gtk::SelectionMode::None).build()
}

/// The date alone, "Oct 3", for days ahead as well as past ones (an invite's end).
pub fn day(ms: i64) -> String {
    glib::DateTime::from_unix_local(ms / 1000).ok().and_then(|t| t.format("%b %-d").ok()).map(|s| s.to_string()).unwrap_or_default()
}

/// "5 min ago", "Yesterday", "Oct 3".
pub fn when(ms: i64) -> String {
    let secs = (now_ms() - ms).max(0) / 1000;
    if secs < 60 {
        return "Just now".into();
    }
    if secs < 3600 {
        return format!("{} min ago", secs / 60);
    }
    let then = glib::DateTime::from_unix_local(ms / 1000).ok();
    let now = glib::DateTime::now_local().ok();
    match (then, now) {
        (Some(t), Some(n)) => {
            let days = n.ymd().2 as i64 - t.ymd().2 as i64;
            if secs < 86_400 && days == 0 {
                t.format("%-l:%M %p").map(|s| s.trim().to_string()).unwrap_or_default()
            } else if secs < 2 * 86_400 && (days == 1 || days < 0) {
                "Yesterday".into()
            } else if t.year() == n.year() {
                t.format("%b %-d").map(|s| s.to_string()).unwrap_or_default()
            } else {
                t.format("%b %-d, %Y").map(|s| s.to_string()).unwrap_or_default()
            }
        }
        _ => String::new(),
    }
}

/// A note's time as its row says it: "3:05 PM" today, "Yesterday", "Oct 3", "Oct 3, 2025". No "5 min ago".
pub fn note_time(ms: i64) -> String {
    let (Ok(then), Ok(now)) = (glib::DateTime::from_unix_local(ms / 1000), glib::DateTime::now_local()) else { return String::new() };
    let day = |d: &glib::DateTime| (d.year(), d.day_of_year());
    let yesterday = now.add_days(-1).ok();
    if day(&then) == day(&now) {
        then.format("%-l:%M %p").map(|s| s.trim().to_string()).unwrap_or_default()
    } else if yesterday.as_ref().is_some_and(|y| day(y) == day(&then)) {
        "Yesterday".into()
    } else if then.year() == now.year() {
        then.format("%b %-d").map(|s| s.to_string()).unwrap_or_default()
    } else {
        then.format("%b %-d, %Y").map(|s| s.to_string()).unwrap_or_default()
    }
}

/// Which group of Recent a note falls in: Pinned, Today, Yesterday, Previous 7 Days, Previous 30 Days, then its month.
fn day_group(n: &TreeNote) -> String {
    if n.pinned {
        return "Pinned".into();
    }
    let (Ok(then), Ok(now)) = (glib::DateTime::from_unix_local(n.updated_at / 1000), glib::DateTime::now_local()) else { return String::new() };
    let start = glib::DateTime::from_local(now.year(), now.month(), now.day_of_month(), 0, 0, 0.0).map(|d| d.to_unix() * 1000).unwrap_or(0);
    let day = 86_400_000;
    let t = n.updated_at;
    if t >= start {
        "Today".into()
    } else if t >= start - day {
        "Yesterday".into()
    } else if t >= start - 7 * day {
        "Previous 7 Days".into()
    } else if t >= start - 30 * day {
        "Previous 30 Days".into()
    } else {
        then.format("%B %Y").map(|s| s.to_string()).unwrap_or_default()
    }
}

fn note_row(main: &Rc<Main>, n: &TreeNote, subtitle: &str) -> adw::ActionRow {
    let row = adw::ActionRow::builder()
        .title(glib::markup_escape_text(title_of(n)))
        .subtitle(subtitle)
        .subtitle_lines(2)
        .activatable(true)
        .build();
    row.add_prefix(&gtk::Image::from_icon_name("text-x-generic-symbolic"));
    if n.pinned {
        let pin = gtk::Image::from_icon_name("view-pin-symbolic");
        pin.set_tooltip_text(Some("Pinned"));
        pin.add_css_class("dim-label");
        row.add_suffix(&pin);
    }
    if n.shared || n.role != Role::Owner {
        let badge = gtk::Image::from_icon_name("avatar-default-symbolic");
        badge.add_css_class("shared-badge");
        row.add_suffix(&badge);
    }
    let weak = Rc::downgrade(main);
    let id = n.id.clone();
    row.connect_activated(move |_| {
        if let Some(m) = weak.upgrade() {
            m.open_note(&id, true);
        }
    });
    row
}

/// Text with its Markdown marks taken out, for a one-line preview: `*good*` reads "good", a table
/// row `| Room | Paint |` reads "Room · Paint".
fn plain(text: &str) -> String {
    let text = text.replace(['*', '`'], "").replace("~~", "");
    text.split('|')
        .map(str::trim)
        .filter(|cell| !cell.is_empty() && !cell.chars().all(|c| matches!(c, '-' | ':' | ' ')))
        .collect::<Vec<_>>()
        .join(" · ")
}

/// The note's notebook, and its preview, as a list row says it.
fn where_and_preview(main: &Main, n: &TreeNote) -> String {
    let tree = main.store.tree.borrow();
    let path = sidebar::path_of(&tree, n.notebook_id.clone());
    let place = if path.is_empty() && n.role == Role::Owner { "Notes".to_owned() } else if path.is_empty() { n.owner.clone() } else { path };
    let preview = plain(&n.preview);
    let line = if preview.is_empty() { place } else { format!("{place} · {preview}") };
    glib::markup_escape_text(&line).to_string()
}

pub fn empty_page(_main: &Rc<Main>) -> adw::NavigationPage {
    let button = gtk::Button::builder()
        .label("New Note")
        .action_name("win.new-note")
        .halign(gtk::Align::Center)
        .css_classes(["suggested-action", "pill"])
        .build();
    let status = adw::StatusPage::builder()
        .icon_name(super::APP_ID)
        .title("No Note Selected")
        .description("Pick a note from the list, or start a new one.")
        .child(&button)
        .vexpand(true)
        .build();
    let h = adw::HeaderBar::builder().show_title(false).build();
    let p = page("empty", "Gnotes", h, &status);
    // Enter starts a note.
    p.connect_shown(move |_| {
        button.grab_focus();
    });
    p
}

pub fn recent_page(main: &Rc<Main>) -> adw::NavigationPage {
    let (scroll, col) = column();
    let stack = gtk::Stack::new();
    let empty = adw::StatusPage::builder()
        .icon_name("document-open-recent-symbolic")
        .title("No Notes Yet")
        .description("Notes you write or open show up here, newest first.")
        .build();
    stack.add_named(&scroll, Some("list"));
    stack.add_named(&empty, Some("empty"));
    let fill = {
        let (main, col, stack) = (Rc::downgrade(main), col.downgrade(), stack.downgrade());
        move || {
            let (Some(main), Some(col), Some(stack)) = (main.upgrade(), col.upgrade(), stack.upgrade()) else { return false };
            while let Some(c) = col.first_child() {
                col.remove(&c);
            }
            let mut notes = main.store.tree.borrow().notes.clone();
            notes.sort_by_key(|n| (!n.pinned, -n.updated_at));
            // Pinned, Today, Yesterday, Previous 7 Days, Previous 30 Days, then by month, as on the web.
            let mut group: Option<(String, adw::PreferencesGroup)> = None;
            for n in notes.iter().take(100) {
                let label = day_group(n);
                if group.as_ref().is_none_or(|(l, _)| *l != label) {
                    if let Some((_, g)) = group.take() {
                        col.append(&g);
                    }
                    group = Some((label.clone(), adw::PreferencesGroup::builder().title(label).build()));
                }
                let row = note_row(&main, n, &where_and_preview(&main, n));
                let time = gtk::Label::builder().label(note_time(n.updated_at)).css_classes(["dim-label", "caption"]).build();
                row.add_suffix(&time);
                if let Some((_, g)) = &group {
                    g.add(&row);
                }
            }
            if let Some((_, g)) = group {
                col.append(&g);
            }
            stack.set_visible_child_name(if notes.is_empty() { "empty" } else { "list" });
            true
        }
    };
    fill();
    main.store.on_tree(fill);
    page("recent", "Recent", header(), &stack)
}

/// Tags: every #tag in the notes you can see, with how many notes hold it; one opens its notes.
pub fn tags_page(main: &Rc<Main>) -> adw::NavigationPage {
    let (scroll, col) = column();
    let stack = gtk::Stack::new();
    let empty = adw::StatusPage::builder()
        .icon_name("bookmark-new-symbolic")
        .title("No Tags Yet")
        .description("Write #something in a note and it shows up here with its notes.")
        .build();
    stack.add_named(&adw::Spinner::new(), Some("loading"));
    stack.add_named(&scroll, Some("list"));
    stack.add_named(&empty, Some("empty"));
    let (weak, col2, stack2) = (Rc::downgrade(main), col.clone(), stack.clone());
    let fill = move || {
        let Some(main) = weak.upgrade() else { return false };
        let (col, stack) = (col2.clone(), stack2.clone());
        glib::spawn_future_local(async move {
            let api = main.store.api.clone();
            let tags = match bg(async move { api.tags().await }).await {
                Ok(t) => t,
                Err(e) => {
                    main.toast(&e.to_string());
                    Vec::new()
                }
            };
            while let Some(c) = col.first_child() {
                col.remove(&c);
            }
            let list = boxed_list();
            for t in &tags {
                let row = adw::ActionRow::builder().title(glib::markup_escape_text(&format!("#{}", t.tag))).activatable(true).build();
                row.add_suffix(&gtk::Label::builder().label(t.count.to_string()).css_classes(["dim-label"]).build());
                row.add_suffix(&gtk::Image::from_icon_name("go-next-symbolic"));
                let (weak, tag) = (Rc::downgrade(&main), t.tag.clone());
                row.connect_activated(move |_| {
                    if let Some(m) = weak.upgrade() {
                        m.nav.push(&tag_page(&m, &tag));
                    }
                });
                list.append(&row);
            }
            col.append(&list);
            stack.set_visible_child_name(if tags.is_empty() { "empty" } else { "list" });
        });
        true
    };
    fill();
    main.store.on_tree(fill);
    page("tags", "Tags", header(), &stack)
}

/// One tag's page: the notes holding it, newest first.
pub fn tag_page(main: &Rc<Main>, tag: &str) -> adw::NavigationPage {
    let (scroll, col) = column();
    let stack = gtk::Stack::new();
    let empty = adw::StatusPage::builder().icon_name("bookmark-new-symbolic").title("No Notes").description(format!("No note you can see holds #{}.", glib::markup_escape_text(tag))).build();
    stack.add_named(&adw::Spinner::new(), Some("loading"));
    stack.add_named(&scroll, Some("list"));
    stack.add_named(&empty, Some("empty"));
    let (main2, tag2, col2, stack2) = (main.clone(), tag.to_owned(), col.clone(), stack.clone());
    glib::spawn_future_local(async move {
        let (api, t) = (main2.store.api.clone(), tag2.clone());
        let notes = bg(async move { api.tag_notes(&t).await }).await.unwrap_or_default();
        let list = boxed_list();
        for n in &notes {
            let Some(note) = main2.store.note(&n.id) else { continue };
            let row = note_row(&main2, &note, &where_and_preview(&main2, &note));
            row.add_suffix(&gtk::Label::builder().label(note_time(n.updated_at)).css_classes(["dim-label", "caption"]).build());
            list.append(&row);
        }
        col2.append(&list);
        stack2.set_visible_child_name(if list.first_child().is_none() { "empty" } else { "list" });
    });
    page("tag", &format!("#{tag}"), header(), &stack)
}

fn snippet_markup(parts: &[crate::api::SnippetPart]) -> String {
    parts
        .iter()
        .map(|p| {
            // Pieces of a line: marks out, spaces kept.
            let t = glib::markup_escape_text(&p.text.replace(['*', '`'], "").replace("~~", "").replace(['\n', '|'], " "));
            if p.hit { format!("<b>{t}</b>") } else { t.to_string() }
        })
        .collect()
}

pub fn search_page(main: &Rc<Main>) -> adw::NavigationPage {
    let entry = gtk::SearchEntry::builder().placeholder_text("Search all notes").hexpand(true).build();
    let clamp = adw::Clamp::builder().maximum_size(480).child(&entry).build();
    let h = header();
    h.set_title_widget(Some(&clamp));

    let (scroll, col) = column();
    let stack = gtk::Stack::new();
    let start = adw::StatusPage::builder()
        .icon_name("system-search-symbolic")
        .title("Search Your Notes")
        .description("Find notes by any word in them.")
        .build();
    let none = adw::StatusPage::builder().icon_name("system-search-symbolic").title("No Results").build();
    stack.add_named(&start, Some("start"));
    stack.add_named(&scroll, Some("list"));
    stack.add_named(&none, Some("none"));

    // Each search gets a number, so a slow answer to an old query never replaces a newer one.
    let generation = Rc::new(std::cell::Cell::new(0u32));
    let weak = Rc::downgrade(main);
    let results = stack.clone();
    entry.connect_search_changed(move |entry| {
        let stack = &results;
        let Some(main) = weak.upgrade() else { return };
        let q = entry.text().trim().to_owned();
        let n = generation.get() + 1;
        generation.set(n);
        if q.is_empty() {
            stack.set_visible_child_name("start");
            return;
        }
        let (col, stack, none, generation) = (col.clone(), stack.clone(), none.clone(), generation.clone());
        glib::spawn_future_local(async move {
            let api = main.store.api.clone();
            let query = q.clone();
            let found = bg(async move { api.search(&query).await }).await;
            if generation.get() != n {
                return;
            }
            while let Some(c) = col.first_child() {
                col.remove(&c);
            }
            let list = boxed_list();
            let mut count = 0;
            match found {
                Ok(results) => {
                    for r in results {
                        let Some(note) = main.store.note(&r.note) else { continue };
                        list.append(&note_row(&main, &note, &snippet_markup(&r.snippet)));
                        count += 1;
                    }
                }
                Err(_) => {
                    // Offline: titles, previews, and the full text of the notes on this computer.
                    let words: Vec<String> = q.to_lowercase().split_whitespace().map(str::to_owned).collect();
                    let notes = main.store.tree.borrow().notes.clone();
                    for n in notes {
                        let mut hay = format!("{} {}", n.title, n.preview).to_lowercase();
                        if let Some(text) = main.store.cached_text(&n.id) {
                            hay.push(' ');
                            hay.push_str(&text.to_lowercase());
                        }
                        if words.iter().all(|w| hay.contains(w.as_str())) {
                            list.append(&note_row(&main, &n, &where_and_preview(&main, &n)));
                            count += 1;
                        }
                    }
                }
            }
            // Ask Your Notes: first when the search reads like a question, otherwise last.
            if main.store.features.borrow().ask {
                let row = adw::ActionRow::builder().title("Ask Scribe").subtitle(glib::markup_escape_text(&q)).activatable(true).build();
                row.add_prefix(&gtk::Image::from_icon_name("starred-symbolic"));
                let (m, question) = (main.clone(), q.clone());
                row.connect_activated(move |_| m.ask_question(&question));
                if super::ask::questionish(&q) { list.prepend(&row) } else { list.append(&row) }
                count += 1;
            }
            col.append(&list);
            none.set_description(Some(&format!("Nothing matches “{}”.", glib::markup_escape_text(&q))));
            stack.set_visible_child_name(if count == 0 { "none" } else { "list" });
        });
    });
    let query = main.query.take();
    if !query.is_empty() {
        entry.set_text(&query);
    }
    let p = page("search", "Search", h, &stack);
    let e = entry.clone();
    p.connect_shown(move |_| {
        e.grab_focus();
    });
    p
}

pub fn shared_page(main: &Rc<Main>) -> adw::NavigationPage {
    let (scroll, col) = column();
    let stack = gtk::Stack::new();
    let empty = adw::StatusPage::builder()
        .icon_name("folder-publicshare-symbolic")
        .title("Nothing Shared Yet")
        .description("Notes and notebooks you share, and ones people share with you, show up here.")
        .build();
    stack.add_named(&scroll, Some("list"));
    stack.add_named(&empty, Some("empty"));

    let fill = {
        let (weak, col, stack) = (Rc::downgrade(main), col.downgrade(), stack.downgrade());
        move || {
            let (Some(main), Some(col), Some(stack)) = (weak.upgrade(), col.upgrade(), stack.upgrade()) else { return false };
            while let Some(c) = col.first_child() {
                col.remove(&c);
            }
            let tree = main.store.tree.borrow().clone();
            let with_me = adw::PreferencesGroup::builder().title("Shared with You").build();
            let by_me = adw::PreferencesGroup::builder().title("Shared by You").build();
            let (mut a, mut b) = (0, 0);
            for s in tree.shared.iter().filter(|s| !s.hidden) {
                let row = if s.resource_type == "note" {
                    let Some(n) = tree.notes.iter().find(|n| n.id == s.resource_id) else { continue };
                    note_row(&main, n, &glib::markup_escape_text(&format!("From {}", n.owner)))
                } else {
                    let Some(nb) = tree.notebooks.iter().find(|n| n.id == s.resource_id) else { continue };
                    notebook_row(&main, &nb.id, &nb.name, &format!("From {}", nb.owner))
                };
                let hide = gtk::Button::builder().icon_name("window-close-symbolic").tooltip_text("Hide from Your List").valign(gtk::Align::Center).css_classes(["flat"]).build();
                let (weak, share_id) = (Rc::downgrade(&main), s.share_id.clone());
                hide.connect_clicked(move |_| {
                    let Some(main) = weak.upgrade() else { return };
                    let (api, id) = (main.store.api.clone(), share_id.clone());
                    glib::spawn_future_local(async move {
                        match bg(async move { api.hide_share(&id, true).await }).await {
                            Ok(()) => main.store.refresh_tree(),
                            Err(e) => main.toast(&e.to_string()),
                        }
                    });
                });
                row.add_suffix(&hide);
                with_me.add(&row);
                a += 1;
            }
            let label = |names: &[String]| match names.len() {
                0 => "Shared".to_owned(),
                1 | 2 => format!("Shared with {}", names.join(" and ")),
                n => format!("Shared with {n} people"),
            };
            for nb in tree.notebooks.iter().filter(|n| n.role == Role::Owner && n.shared) {
                by_me.add(&notebook_row(&main, &nb.id, &nb.name, &label(&nb.shared_with)));
                b += 1;
            }
            for n in tree.notes.iter().filter(|n| n.role == Role::Owner && n.shared) {
                by_me.add(&note_row(&main, n, &glib::markup_escape_text(&label(&n.shared_with))));
                b += 1;
            }
            if a > 0 {
                col.append(&with_me);
            }
            if b > 0 {
                col.append(&by_me);
            }
            stack.set_visible_child_name(if a + b == 0 { "empty" } else { "list" });
            true
        }
    };
    fill();
    main.store.on_tree(fill);
    page("shared", "Shared", header(), &stack)
}

/// A notebook in a list: opens it in the sidebar.
fn notebook_row(main: &Rc<Main>, id: &str, name: &str, subtitle: &str) -> adw::ActionRow {
    let row = adw::ActionRow::builder()
        .title(glib::markup_escape_text(name))
        .subtitle(glib::markup_escape_text(subtitle))
        .activatable(true)
        .build();
    let icon = gtk::Image::from_icon_name("folder-symbolic");
    row.add_prefix(&icon);
    let (weak, id) = (Rc::downgrade(main), id.to_owned());
    row.connect_activated(move |_| {
        if let Some(m) = weak.upgrade() {
            m.sidebar().unfold(&id);
            m.split.set_show_content(false);
        }
    });
    row
}

pub fn trash_page(main: &Rc<Main>) -> adw::NavigationPage {
    let (scroll, col) = column();
    let stack = gtk::Stack::new();
    let empty = adw::StatusPage::builder()
        .icon_name("user-trash-symbolic")
        .title("Trash Is Empty")
        .description("Deleted notes and notebooks stay here for 30 days.")
        .build();
    let spinner = adw::Spinner::new();
    stack.add_named(&spinner, Some("loading"));
    stack.add_named(&scroll, Some("list"));
    stack.add_named(&empty, Some("empty"));

    let h = header();
    let empty_button = gtk::Button::builder().label("Empty Trash").css_classes(["destructive-action"]).visible(false).build();
    h.pack_end(&empty_button);

    let load: Rc<dyn Fn()> = {
        let (weak, col, stack, empty_button) = (Rc::downgrade(main), col.clone(), stack.clone(), empty_button.clone());
        Rc::new_cyclic(|me: &std::rc::Weak<Box<dyn Fn()>>| {
            let me = me.clone();
            Box::new(move || {
                let Some(main) = weak.upgrade() else { return };
                let (col, stack, empty_button, me) = (col.clone(), stack.clone(), empty_button.clone(), me.clone());
                glib::spawn_future_local(async move {
                    let api = main.store.api.clone();
                    let items = match bg(async move { api.trash().await }).await {
                        Ok(items) => items,
                        Err(e) => {
                            main.toast(&e.to_string());
                            Vec::new()
                        }
                    };
                    while let Some(c) = col.first_child() {
                        col.remove(&c);
                    }
                    let list = boxed_list();
                    for item in &items {
                        let days = ((item.purge_at - now_ms()) / 86_400_000).max(0);
                        let row = adw::ActionRow::builder()
                            .title(glib::markup_escape_text(if item.name.trim().is_empty() { sidebar::UNTITLED } else { &item.name }))
                            .subtitle(format!("Deleted {} · gone in {days} days", when(item.deleted_at)))
                            .build();
                        let icon = if item.resource_type == "note" { "text-x-generic-symbolic" } else { "folder-symbolic" };
                        row.add_prefix(&gtk::Image::from_icon_name(icon));
                        let restore = gtk::Button::builder().label("Restore").valign(gtk::Align::Center).build();
                        let forever = gtk::Button::builder()
                            .icon_name("user-trash-full-symbolic")
                            .tooltip_text("Delete Forever")
                            .valign(gtk::Align::Center)
                            .css_classes(["flat"])
                            .build();
                        row.add_suffix(&restore);
                        row.add_suffix(&forever);
                        for (button, kind) in [(restore, "restore"), (forever, "forever")] {
                            let (weak, me) = (Rc::downgrade(&main), me.clone());
                            let (rt, id) = (item.resource_type.clone(), item.id.clone());
                            button.connect_clicked(move |_| {
                                let Some(main) = weak.upgrade() else { return };
                                let (api, rt, id, me) = (main.store.api.clone(), rt.clone(), id.clone(), me.clone());
                                if kind == "restore" {
                                    super::dialogs::restore(&main, &rt, &id, move || {
                                        if let Some(f) = me.upgrade() {
                                            f();
                                        }
                                    });
                                    return;
                                }
                                glib::spawn_future_local(async move {
                                    let r = bg(async move { api.delete_forever(&rt, &id).await }).await;
                                    match r {
                                        Ok(()) => {
                                            main.store.refresh_tree();
                                            if let Some(f) = me.upgrade() {
                                                f();
                                            }
                                        }
                                        Err(e) => main.toast(&e.to_string()),
                                    }
                                });
                            });
                        }
                        list.append(&row);
                    }
                    col.append(&list);
                    empty_button.set_visible(!items.is_empty());
                    stack.set_visible_child_name(if items.is_empty() { "empty" } else { "list" });
                });
            })
        })
    };
    load();
    {
        let (weak, load) = (Rc::downgrade(main), load.clone());
        empty_button.connect_clicked(move |b| {
            let Some(main) = weak.upgrade() else { return };
            let dialog = adw::AlertDialog::new(Some("Empty Trash?"), Some("Everything in the trash will be deleted for good."));
            dialog.add_responses(&[("cancel", "Cancel"), ("empty", "Empty Trash")]);
            dialog.set_response_appearance("empty", adw::ResponseAppearance::Destructive);
            dialog.set_default_response(Some("cancel"));
            let load = load.clone();
            let m = main.clone();
            dialog.connect_response(None, move |_, r| {
                if r != "empty" {
                    return;
                }
                let (api, m, load) = (m.store.api.clone(), m.clone(), load.clone());
                glib::spawn_future_local(async move {
                    match bg(async move { api.empty_trash().await }).await {
                        Ok(()) => load(),
                        Err(e) => m.toast(&e.to_string()),
                    }
                });
            });
            dialog.present(Some(b));
        });
    }
    page("trash", "Trash", h, &stack)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_invites_end_is_its_date_not_just_now() {
        let next_week = now_ms() + 7 * 86_400_000;
        assert_ne!(day(next_week), when(next_week));
        let noon = glib::DateTime::from_local(2026, 10, 3, 12, 0, 0.0).unwrap().to_unix() * 1000;
        assert_eq!(day(noon), "Oct 3");
    }

    #[test]
    fn previews_read_plain() {
        assert_eq!(plain("Eggs and *good* butter"), "Eggs and good butter");
        assert_eq!(plain("| Room | Paint | Done by |\n|---|---|"), "Room · Paint · Done by");
    }
}
