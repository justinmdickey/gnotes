//! Preferences: one page of sections in the order every Gnotes client has (docs/design/DESIGN-SYSTEM.md, 6.11), Update
//! last. API keys, people, AI services and note types open as pages of their own.

use std::{
    cell::Cell,
    rc::Rc,
};

use adw::prelude::*;
use gtk::{gdk, gio, glib};

use super::{
    lists::{day, when},
    window::Main,
};
use crate::{
    api::{AdminUser, ApiKey, PendingInvite, Role, ServiceInput, ServiceSettings},
    bg,
};

const API_DOCS: &str = "https://github.com/justinmdickey/gnotes/blob/main/docs/API.md";

/// Runs a request off the GTK thread; a failure shows as a toast and gives None.
async fn call<T, F>(main: &Main, f: F) -> Option<T>
where
    F: std::future::Future<Output = crate::api::Result<T>> + Send + 'static,
    T: Send + 'static,
{
    match bg(f).await {
        Ok(v) => Some(v),
        Err(e) => {
            main.toast(&e.to_string());
            None
        }
    }
}

/// The invite link for a token, on this server.
pub fn invite_url(main: &Main, token: &str, url: Option<String>) -> String {
    url.unwrap_or_else(|| format!("{}/join/{token}", main.store.api.base))
}

fn copy(text: &str) {
    if let Some(display) = gdk::Display::default() {
        display.clipboard().set_text(text);
    }
}

fn button(label: &str) -> gtk::Button {
    gtk::Button::builder().label(label).valign(gtk::Align::Center).build()
}

pub fn open(main: &Rc<Main>) {
    open_at(main, "");
}

/// Opens Preferences, on one of its pages when `page` names it: keys, people, ai or types.
pub fn open_at(main: &Rc<Main>, page: &str) {
    super::updates::check_if_due();
    let dialog = adw::PreferencesDialog::builder().title("Preferences").search_enabled(false).build();
    dialog.add(&root_page(main, &dialog));
    dialog.present(Some(&main.window));
    let (admin, local) = (main.store.user().is_admin, main.store.local);
    match page {
        "keys" if !local => keys_page(main, &dialog),
        "people" if admin && !local => people_page(main, &dialog),
        "ai" if admin => services_page(main, &dialog),
        "types" => types_page(main, &dialog),
        _ => {}
    }
}

/// Opens `page` over the sections, with a way back; `action` sits in its header bar.
fn push(dialog: &adw::PreferencesDialog, title: &str, page: &adw::PreferencesPage, action: Option<&gtk::Button>) {
    let header = adw::HeaderBar::new();
    if let Some(b) = action {
        header.pack_end(b);
    }
    let view = adw::ToolbarView::new();
    view.add_top_bar(&header);
    view.set_content(Some(page));
    dialog.push_subpage(&adw::NavigationPage::builder().title(title).child(&view).build());
}

/// A row that opens something.
fn open_row(title: &str, open: impl Fn() + 'static) -> adw::ActionRow {
    let row = adw::ActionRow::builder().title(title).activatable(true).build();
    row.add_suffix(&gtk::Image::from_icon_name("go-next-symbolic"));
    row.connect_activated(move |_| open());
    row
}

/// A row that only says something, its value at the end.
pub fn info_row(title: &str, value: &str) -> adw::ActionRow {
    let row = adw::ActionRow::builder().title(title).build();
    row.add_suffix(&gtk::Label::builder().label(value).selectable(true).css_classes(["dim-label"]).build());
    row
}

fn boxed_list() -> gtk::ListBox {
    gtk::ListBox::builder().css_classes(["boxed-list"]).selection_mode(gtk::SelectionMode::None).build()
}

/// The list while its first load runs. A reload keeps what is there.
fn show_loading(list: &gtk::ListBox) {
    if list.first_child().is_none() {
        let row = adw::ActionRow::builder().title("Loading…").css_classes(["dim-label"]).build();
        row.add_prefix(&adw::Spinner::new());
        list.append(&row);
    }
}

/// The list when it could not be loaded: why, and Try again.
fn show_failed(list: &gtk::ListBox, title: &str, why: &str, again: impl Fn() + 'static) {
    list.remove_all();
    let row = adw::ActionRow::builder().title(title).subtitle(glib::markup_escape_text(why)).build();
    let retry = button("Try again");
    let l = list.clone();
    retry.connect_clicked(move |_| {
        l.remove_all();
        again();
    });
    row.add_suffix(&retry);
    list.append(&row);
}

fn show_empty(list: &gtk::ListBox, title: &str) {
    list.append(&adw::ActionRow::builder().title(title).css_classes(["dim-label"]).build());
}

fn root_page(main: &Rc<Main>, dialog: &adw::PreferencesDialog) -> adw::PreferencesPage {
    let page = adw::PreferencesPage::new();
    let (admin, local) = (main.store.user().is_admin, main.store.local);
    page.add(&server_group(main, dialog));
    let notes = notes_group(main, dialog);
    page.add(&notes);
    let (m, d) = (main.clone(), dialog.clone());
    let ai = open_row("AI services", move || services_page(&m, &d));
    ai.set_visible(admin);
    // Notes on this computer have no one else to manage and no API; AI services still apply.
    if local {
        notes.add(&ai);
    } else {
        let sharing = adw::PreferencesGroup::builder().title("Sharing").build();
        let (m, d) = (main.clone(), dialog.clone());
        sharing.add(&open_row("API keys", move || keys_page(&m, &d)));
        if admin {
            let (m, d) = (main.clone(), dialog.clone());
            sharing.add(&open_row("People", move || people_page(&m, &d)));
        }
        sharing.add(&ai);
        page.add(&sharing);
    }
    page.add(&super::appearance::group());
    page.add(&about_group(main, dialog));
    page.add(&super::updates::group());
    page
}

fn server_group(main: &Rc<Main>, dialog: &adw::PreferencesDialog) -> adw::PreferencesGroup {
    let me = main.store.user();
    let local = main.store.local;
    let account = adw::PreferencesGroup::builder().title(if local { "This computer" } else { "Server" }).build();
    let who = adw::ActionRow::builder()
        .title(glib::markup_escape_text(&me.display_name))
        .subtitle(if local { "Your notes are kept on this computer only".to_owned() } else { format!("@{}{}", me.username, if me.is_admin { " · Admin" } else { "" }) })
        .build();
    who.add_prefix(&super::person(&me.display_name, crate::note::color_for(&me.id), 32));
    account.add(&who);
    let name = adw::EntryRow::builder().title("Name").text(&me.display_name).show_apply_button(true).build();
    let m = main.clone();
    name.connect_apply(move |row| {
        let (m, name, who) = (m.clone(), row.text().trim().to_owned(), who.clone());
        glib::spawn_future_local(async move {
            if set_name(&m, &name).await {
                who.set_title(&glib::markup_escape_text(&name));
            }
        });
    });
    account.add(&name);
    if local {
        let row = adw::ActionRow::builder().title("Move to a server").subtitle("Use your notes on other devices, and share them").build();
        let go = button("Move…");
        go.add_css_class("suggested-action");
        let (m, d) = (main.clone(), dialog.clone());
        go.connect_clicked(move |_| move_dialog(&m, Some(&d)));
        row.add_suffix(&go);
        account.add(&row);
        return account;
    }
    let password = adw::ActionRow::builder().title("Password").build();
    let change = button("Change…");
    let (m, d) = (main.clone(), dialog.clone());
    change.connect_clicked(move |_| change_password(&m, &d));
    password.add_suffix(&change);
    account.add(&password);
    let others = adw::ActionRow::builder().title("Other devices").subtitle("Signs out everywhere but here").build();
    let out = button("Sign out others");
    let m = main.clone();
    out.connect_clicked(move |_| {
        let m = m.clone();
        glib::spawn_future_local(async move {
            let api = m.store.api.clone();
            if call(&m, async move { api.logout_others().await }).await.is_some() {
                m.toast("Other devices were signed out");
            }
        });
    });
    others.add_suffix(&out);
    account.add(&others);
    let here = adw::ActionRow::builder().title("This computer").subtitle("Signs out, and deletes the notes kept here").build();
    let logout = button("Sign out");
    logout.add_css_class("destructive-action");
    logout.set_action_name(Some("win.logout"));
    here.add_suffix(&logout);
    account.add(&here);
    account
}

fn notes_group(main: &Rc<Main>, dialog: &adw::PreferencesDialog) -> adw::PreferencesGroup {
    let notes = adw::PreferencesGroup::builder().title("Notes").build();
    let mut ids: Vec<Option<String>> = vec![None];
    let mut names = vec!["Default (Daily)".to_owned()];
    {
        let tree = main.store.tree.borrow();
        for (id, name) in notebook_choices(main) {
            if tree.notebooks.iter().any(|n| n.id == id && n.role == crate::api::Role::Owner) {
                ids.push(Some(id));
                names.push(name);
            }
        }
    }
    let picked = main.store.user().daily_notebook_id;
    let index = ids.iter().position(|i| *i == picked).unwrap_or(0) as u32;
    let names: Vec<&str> = names.iter().map(String::as_str).collect();
    let daily = adw::ComboRow::builder()
        .title("Daily notebook")
        .subtitle("Where Today keeps its notes")
        .model(&gtk::StringList::new(&names))
        .selected(index)
        .build();
    let m = main.clone();
    daily.connect_selected_notify(move |row| {
        let Some(id) = ids.get(row.selected() as usize).cloned() else { return };
        let m = m.clone();
        glib::spawn_future_local(async move {
            let api = m.store.api.clone();
            if let Some(user) = call(&m, async move { api.set_daily_notebook(id.as_deref()).await }).await {
                m.store.set_user(user);
                m.toast("Saved");
            }
        });
    });
    notes.add(&daily);

    let opts = gio::ListStore::new::<gtk::StringObject>();
    for label in ["Read only", "Add", "Full"] {
        opts.append(&gtk::StringObject::new(label));
    }
    let current = main.store.user().scribe_access.clone().unwrap_or_else(|| "add".into());
    let index = match current.as_str() { "read" => 0, "full" => 2, _ => 1 };
    let features = main.store.features.borrow().clone();
    let choice = adw::ComboRow::builder()
        .title("Scribe access")
        .subtitle(if features.ask_actions { "What Scribe may do with your notes" } else { "This chat model can only answer, not change notes" })
        .tooltip_text("Scribe acts as you. It never sees a note you can't, and never shares, unshares or empties the trash.")
        .model(&opts)
        .selected(index)
        .visible(features.ask)
        .build();
    let m = main.clone();
    choice.connect_selected_notify(move |choice| {
        let access = match choice.selected() { 0 => "read", 2 => "full", _ => "add" };
        let m = m.clone();
        glib::spawn_future_local(async move {
            let api = m.store.api.clone();
            if let Some(user) = call(&m, async move { api.set_scribe_access(access).await }).await {
                m.store.set_user(user);
                m.toast("Scribe saved");
            }
        });
    });
    notes.add(&choice);

    let import = adw::ActionRow::builder().title("Import notes").subtitle("Markdown, a zip from Obsidian or Bear, or Evernote (.enex)").build();
    let pick = button("Import…");
    let m = main.clone();
    pick.connect_clicked(move |_| pick_import(&m));
    import.add_suffix(&pick);
    notes.add(&import);
    let (m, d) = (main.clone(), dialog.clone());
    notes.add(&open_row("Note types", move || types_page(&m, &d)));
    notes
}

fn types_page(main: &Rc<Main>, dialog: &adw::PreferencesDialog) {
    push(dialog, "Note types", &super::types::page(main), None);
}

/// The open-source components and their licenses; the app's own comes first.
const LICENSES: [(&str, &str); 6] = [
    ("Gnotes", "MIT"),
    ("GTK and libadwaita", "LGPL 2.1 or later"),
    ("GStreamer", "LGPL 2.1 or later"),
    ("Loro", "MIT"),
    ("Tokio, reqwest and serde", "MIT or Apache 2.0"),
    ("gtk-rs", "MIT"),
];

fn about_group(main: &Rc<Main>, dialog: &adw::PreferencesDialog) -> adw::PreferencesGroup {
    let about = adw::PreferencesGroup::builder().title("About").build();
    let server = main.store.features.borrow().version.clone();
    if !main.store.local && !server.is_empty() {
        about.add(&info_row("Server version", &server));
    }
    let window = main.window.clone();
    about.add(&open_row("Source", move || gtk::UriLauncher::new(crate::update::SOURCE_URL).launch(Some(&window), gio::Cancellable::NONE, |_| {})));
    let d = dialog.clone();
    about.add(&open_row("Licenses", move || {
        let group = adw::PreferencesGroup::new();
        for (name, license) in LICENSES {
            group.add(&info_row(name, license));
        }
        let page = adw::PreferencesPage::new();
        page.add(&group);
        push(&d, "Licenses", &page, None);
    }));
    about
}

// API keys.

fn keys_page(main: &Rc<Main>, dialog: &adw::PreferencesDialog) {
    let page = adw::PreferencesPage::new();
    let keys = adw::PreferencesGroup::builder()
        .description(format!("Let an agent or script use your notes as you. <a href=\"{API_DOCS}\">API guide</a>"))
        .build();
    let list = boxed_list();
    keys.add(&list);
    page.add(&keys);
    let new_key = gtk::Button::builder().icon_name("list-add-symbolic").tooltip_text("New API Key").build();
    load_keys(main, dialog, &list);
    let (m, d) = (main.clone(), dialog.clone());
    new_key.connect_clicked(move |_| {
        let (m2, d2, l) = (m.clone(), d.clone(), list.clone());
        new_key_dialog(&m, &d, Rc::new(move || load_keys(&m2, &d2, &l)));
    });
    push(dialog, "API keys", &page, Some(&new_key));
}

fn load_keys(main: &Rc<Main>, dialog: &adw::PreferencesDialog, list: &gtk::ListBox) {
    show_loading(list);
    let (m, d, list) = (main.clone(), dialog.clone(), list.clone());
    glib::spawn_future_local(async move {
        let api = m.store.api.clone();
        match bg(async move { api.api_keys().await }).await {
            Ok(keys) => show_keys(&m, &d, &list, keys),
            Err(e) => {
                let l = list.clone();
                show_failed(&list, "Couldn't load your keys", &e.to_string(), move || load_keys(&m, &d, &l));
            }
        }
    });
}

/// Saves your display name; true when it worked.
pub async fn set_name(main: &Main, name: &str) -> bool {
    if name.is_empty() {
        return false;
    }
    let (api, n) = (main.store.api.clone(), name.to_owned());
    match call(main, async move { api.update_me(&n).await }).await {
        Some(user) => {
            main.store.set_user(user);
            main.toast("Name saved");
            true
        }
        None => false,
    }
}

fn change_password(main: &Rc<Main>, parent: &adw::PreferencesDialog) {
    let dialog = adw::AlertDialog::new(Some("Change Password"), Some("Your other devices are signed out."));
    let list = boxed_list();
    let current = adw::PasswordEntryRow::builder().title("Current Password").build();
    let next = adw::PasswordEntryRow::builder().title("New Password (8+ characters)").build();
    let again = adw::PasswordEntryRow::builder().title("Confirm New Password").build();
    for r in [&current, &next, &again] {
        list.append(r);
    }
    dialog.set_extra_child(Some(&list));
    dialog.add_responses(&[("cancel", "Cancel"), ("change", "Change")]);
    dialog.set_response_appearance("change", adw::ResponseAppearance::Suggested);
    dialog.set_default_response(Some("change"));
    dialog.set_close_response("cancel");
    let m = main.clone();
    dialog.connect_response(None, move |_, r| {
        if r != "change" {
            return;
        }
        let (cur, new) = (current.text().to_string(), next.text().to_string());
        if new != again.text().as_str() {
            m.toast("The new passwords don't match");
            return;
        }
        let m = m.clone();
        glib::spawn_future_local(async move {
            let api = m.store.api.clone();
            if call(&m, async move { api.change_password(&cur, &new).await }).await.is_some() {
                m.toast("Password changed. Your other devices were signed out.");
            }
        });
    });
    dialog.present(Some(parent));
}

fn show_keys(main: &Rc<Main>, dialog: &adw::PreferencesDialog, list: &gtk::ListBox, keys: Vec<ApiKey>) {
    list.remove_all();
    if keys.is_empty() {
        show_empty(list, "No keys yet");
    }
    for key in keys {
        let used = key.last_used_at.map_or("Never used".to_owned(), |t| format!("Used {}", when(t).to_lowercase()));
        let scope = match key.scope.as_str() {
            "write" => "Read and write",
            "add" => "Add only",
            _ => "Read only",
        };
        let place = match (&key.notebook_id, &key.notebook_name) {
            (None, _) => "All notes".to_owned(),
            (Some(_), Some(name)) => glib::markup_escape_text(name).to_string(),
            (Some(_), None) => "Notebook removed".to_owned(),
        };
        let row = adw::ActionRow::builder().title(glib::markup_escape_text(&key.name)).subtitle(format!("{scope} · {place} · {used}")).build();
        let revoke = button("Revoke");
        revoke.add_css_class("destructive-action");
        let (m, d, list2) = (main.clone(), dialog.clone(), list.clone());
        revoke.connect_clicked(move |_| {
            let ask = adw::AlertDialog::new(Some(&format!("Revoke “{}”?", key.name)), Some("Anything using this key stops working right away."));
            ask.add_responses(&[("cancel", "Cancel"), ("revoke", "Revoke")]);
            ask.set_response_appearance("revoke", adw::ResponseAppearance::Destructive);
            ask.set_close_response("cancel");
            let (m, id, d2, list2) = (m.clone(), key.id.clone(), d.clone(), list2.clone());
            ask.connect_response(None, move |_, r| {
                if r != "revoke" {
                    return;
                }
                let (m, id, d2, list2) = (m.clone(), id.clone(), d2.clone(), list2.clone());
                glib::spawn_future_local(async move {
                    if revoke_key(&m, &id).await {
                        load_keys(&m, &d2, &list2);
                    }
                });
            });
            ask.present(Some(&d));
        });
        row.add_suffix(&revoke);
        list.append(&row);
    }
}

/// Makes an API key; its token, shown only now.
pub async fn make_key(main: &Main, name: &str, scope: &str, notebook: Option<&str>) -> Option<String> {
    let (api, n, s, nb) = (main.store.api.clone(), name.to_owned(), scope.to_owned(), notebook.map(str::to_owned));
    call(main, async move { api.create_api_key(&n, &s, nb.as_deref()).await }).await
}

/// Every notebook you can see as (id, name with its depth shown as indent), in tree order.
fn notebook_choices(main: &Main) -> Vec<(String, String)> {
    let tree = main.store.tree.borrow();
    let ids: std::collections::HashSet<&str> = tree.notebooks.iter().map(|n| n.id.as_str()).collect();
    let mut out = Vec::new();
    fn walk(tree: &crate::api::Tree, ids: &std::collections::HashSet<&str>, parent: Option<&str>, depth: usize, out: &mut Vec<(String, String)>) {
        let mut kids: Vec<_> = tree
            .notebooks
            .iter()
            .filter(|n| match n.parent_id.as_deref() {
                Some(p) if ids.contains(p) => Some(p) == parent,
                _ => parent.is_none(),
            })
            .collect();
        kids.sort_by_key(|n| n.name.to_lowercase());
        for nb in kids {
            out.push((nb.id.clone(), format!("{}{}", "    ".repeat(depth), nb.name)));
            walk(tree, ids, Some(&nb.id), depth + 1, out);
        }
    }
    walk(&tree, &ids, None, 0, &mut out);
    out
}

pub async fn revoke_key(main: &Main, id: &str) -> bool {
    let (api, id) = (main.store.api.clone(), id.to_owned());
    let ok = call(main, async move { api.revoke_api_key(&id).await }).await.is_some();
    if ok {
        main.toast("Key revoked");
    }
    ok
}

fn new_key_dialog(main: &Rc<Main>, parent: &adw::PreferencesDialog, reload: Rc<dyn Fn()>) {
    let dialog = adw::AlertDialog::new(Some("New API Key"), None);
    let list = boxed_list();
    let name = adw::EntryRow::builder().title("Name, e.g. Claude agent").build();
    let read = gtk::CheckButton::new();
    let add = gtk::CheckButton::builder().group(&read).build();
    let write = gtk::CheckButton::builder().group(&read).build();
    read.set_active(true);
    let read_row = adw::ActionRow::builder().title("Read only").subtitle("Search and read notes").activatable_widget(&read).build();
    read_row.add_prefix(&read);
    let add_row = adw::ActionRow::builder()
        .title("Add only")
        .subtitle("Also make notes and add to the end of a note. Never edits or deletes")
        .activatable_widget(&add)
        .build();
    add_row.add_prefix(&add);
    let write_row = adw::ActionRow::builder().title("Read and write").subtitle("Also make, change, move and trash notes").activatable_widget(&write).build();
    write_row.add_prefix(&write);
    // Where it works: everything, or one notebook and the ones inside it.
    let all = gtk::CheckButton::new();
    let one = gtk::CheckButton::builder().group(&all).build();
    all.set_active(true);
    let all_row = adw::ActionRow::builder().title("All notes").subtitle("Everything you can see").activatable_widget(&all).build();
    all_row.add_prefix(&all);
    let choices = notebook_choices(main);
    let one_row = adw::ActionRow::builder().title("One notebook").subtitle("And the notebooks inside it").activatable_widget(&one).build();
    one_row.add_prefix(&one);
    one_row.set_sensitive(!choices.is_empty());
    let names: Vec<&str> = choices.iter().map(|(_, n)| n.as_str()).collect();
    let picker = adw::ComboRow::builder().title("Notebook").model(&gtk::StringList::new(&names)).visible(false).build();
    {
        let picker = picker.clone();
        one.connect_toggled(move |b| picker.set_visible(b.is_active()));
    }
    let where_list = boxed_list();
    where_list.append(&all_row);
    where_list.append(&one_row);
    where_list.append(&picker);
    let heading = gtk::Label::builder().label("Where").xalign(0.0).css_classes(["heading"]).build();
    list.append(&name);
    list.append(&read_row);
    list.append(&add_row);
    list.append(&write_row);
    let stack = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(12).build();
    stack.append(&list);
    stack.append(&heading);
    stack.append(&where_list);
    dialog.set_extra_child(Some(&stack));
    dialog.add_responses(&[("cancel", "Cancel"), ("create", "Create")]);
    dialog.set_response_appearance("create", adw::ResponseAppearance::Suggested);
    dialog.set_close_response("cancel");
    dialog.set_response_enabled("create", false);
    {
        let d = dialog.clone();
        name.connect_changed(move |e| d.set_response_enabled("create", !e.text().trim().is_empty()));
    }
    let (m, p) = (main.clone(), parent.clone());
    dialog.connect_response(None, move |_, r| {
        if r != "create" {
            return;
        }
        let (m, p, reload) = (m.clone(), p.clone(), reload.clone());
        let scope = if write.is_active() {
            "write"
        } else if add.is_active() {
            "add"
        } else {
            "read"
        };
        let n = name.text().trim().to_owned();
        let notebook = one.is_active().then(|| choices.get(picker.selected() as usize).map(|(id, _)| id.clone())).flatten();
        glib::spawn_future_local(async move {
            let Some(token) = make_key(&m, &n, scope, notebook.as_deref()).await else { return };
            reload();
            let show = adw::AlertDialog::new(
                Some("Copy Your Key"),
                Some("This is the only time it's shown. Give it to your agent as Authorization: Bearer <key>."),
            );
            let field = gtk::Entry::builder().text(&token).editable(false).css_classes(["monospace"]).build();
            show.set_extra_child(Some(&field));
            show.add_responses(&[("copy", "Copy"), ("done", "Done")]);
            show.set_response_appearance("done", adw::ResponseAppearance::Suggested);
            show.set_close_response("done");
            let m2 = m.clone();
            show.connect_response(Some("copy"), move |_, _| {
                copy(&token);
                m2.toast("Key copied");
            });
            show.present(Some(&p));
        });
    });
    dialog.present(Some(parent));
}

pub fn pick_import(main: &Rc<Main>) {
    let filter = gtk::FileFilter::new();
    filter.set_name(Some("Markdown, text, zip and Evernote files"));
    for p in ["*.md", "*.markdown", "*.txt", "*.zip", "*.enex"] {
        filter.add_pattern(p);
    }
    let filters = gio::ListStore::new::<gtk::FileFilter>();
    filters.append(&filter);
    let dialog = gtk::FileDialog::builder().title("Import Notes").filters(&filters).modal(true).build();
    let m = main.clone();
    dialog.open_multiple(Some(&main.window), gio::Cancellable::NONE, move |files| {
        let Ok(files) = files else { return };
        let files: Vec<gio::File> = (0..files.n_items()).filter_map(|i| files.item(i).and_downcast::<gio::File>()).collect();
        let m = m.clone();
        glib::spawn_future_local(async move { import(&m, files).await });
    });
}

/// Whether a file can be imported: Markdown, text, a zip of them, or an Evernote export.
pub fn importable(name: &str) -> bool {
    let lower = name.to_lowercase();
    [".md", ".markdown", ".txt", ".zip", ".enex"].iter().any(|e| lower.ends_with(e))
}

/// Imports files into the current notebook, as Settings › Import and dropping files on the window do.
pub async fn import(main: &Rc<Main>, files: Vec<gio::File>) {
    let mut parts = Vec::new();
    for f in files {
        let name = f.basename().map(|p| p.to_string_lossy().into_owned()).unwrap_or_default();
        if !importable(&name) {
            continue;
        }
        match f.load_contents_future().await {
            Ok((bytes, _)) => parts.push((name, bytes.to_vec())),
            Err(e) => main.toast(&format!("Couldn't read {name}: {e}")),
        }
    }
    if parts.is_empty() {
        main.toast("Only Markdown, text, zip and Evernote (.enex) files can be imported");
        return;
    }
    let (api, folder) = (main.store.api.clone(), main.folder.borrow().clone());
    let Some(r) = call(main, async move { api.import(folder.as_deref(), parts).await }).await else { return };
    let mut msg = format!("Imported {} {}", r.notes, if r.notes == 1 { "note" } else { "notes" });
    if r.notebooks > 0 {
        msg.push_str(&format!(" in {} {}", r.notebooks, if r.notebooks == 1 { "notebook" } else { "notebooks" }));
    }
    if !r.skipped.is_empty() {
        msg.push_str(&format!(", skipped {}", r.skipped.len()));
    }
    main.toast(&msg);
    main.store.refresh_tree();
    if let Some(nb) = r.notebook_id {
        main.sidebar().unfold(&nb);
    }
}

// People and invites, for admins.

fn people_page(main: &Rc<Main>, dialog: &adw::PreferencesDialog) {
    let page = adw::PreferencesPage::new();
    let people = adw::PreferencesGroup::new();
    let invite = gtk::Button::builder().icon_name("contact-new-symbolic").tooltip_text("Invite Someone").build();
    let list = boxed_list();
    people.add(&list);
    page.add(&people);
    let pending = adw::PreferencesGroup::builder().title("Unused invites").visible(false).build();
    let invites = boxed_list();
    pending.add(&invites);
    page.add(&pending);

    let view = Rc::new(People { main: main.clone(), dialog: dialog.clone(), list, invites, pending, reload: Default::default() });
    let reload: Rc<dyn Fn()> = {
        let view = Rc::downgrade(&view);
        Rc::new(move || {
            if let Some(v) = view.upgrade() {
                v.reload();
            }
        })
    };
    view.reload.replace(Some(reload.clone()));
    // The page keeps the view alive.
    unsafe { page.set_data("gnotes-people", view) };
    reload();
    let (m, d, r) = (main.clone(), dialog.clone(), reload.clone());
    invite.connect_clicked(move |_| {
        let (m, d, r) = (m.clone(), d.clone(), r.clone());
        glib::spawn_future_local(async move {
            let Some(link) = make_invite(&m).await else { return };
            r();
            let show = adw::AlertDialog::new(Some("Invite Someone"), Some("Send them this link. It works once, for 7 days."));
            show.set_extra_child(Some(&gtk::Entry::builder().text(&link).editable(false).build()));
            show.add_responses(&[("copy", "Copy"), ("done", "Done")]);
            show.set_response_appearance("done", adw::ResponseAppearance::Suggested);
            show.set_close_response("done");
            let m2 = m.clone();
            show.connect_response(Some("copy"), move |_, _| {
                copy(&link);
                m2.toast("Invite link copied");
            });
            show.present(Some(&d));
        });
    });
    push(dialog, "People", &page, Some(&invite));
}

/// The People page's lists, which reload after each change.
struct People {
    main: Rc<Main>,
    dialog: adw::PreferencesDialog,
    list: gtk::ListBox,
    invites: gtk::ListBox,
    pending: adw::PreferencesGroup,
    reload: std::cell::RefCell<Option<Rc<dyn Fn()>>>,
}

impl People {
    fn reload(self: &Rc<Self>) {
        show_loading(&self.list);
        let v = self.clone();
        glib::spawn_future_local(async move {
            let api = v.main.store.api.clone();
            let loaded = bg(async move { Ok::<_, crate::api::Error>((api.admin_users().await?, api.invites().await?)) }).await;
            let Some(again) = v.reload.borrow().clone() else { return };
            let (users, open) = match loaded {
                Ok(l) => l,
                Err(e) => {
                    v.pending.set_visible(false);
                    show_failed(&v.list, "Couldn't load people", &e.to_string(), move || again());
                    return;
                }
            };
            show_people(&v.main, &v.dialog, &v.list, users, again.clone());
            show_invites(&v.main, &v.invites, &v.pending, open, again);
        });
    }
}

/// A new account's invite link.
pub async fn make_invite(main: &Main) -> Option<String> {
    let api = main.store.api.clone();
    let (token, url) = call(main, async move { api.invite(None, Role::Editor).await }).await?;
    Some(invite_url(main, &token, url))
}

fn show_people(main: &Rc<Main>, dialog: &adw::PreferencesDialog, list: &gtk::ListBox, users: Vec<AdminUser>, reload: Rc<dyn Fn()>) {
    list.remove_all();
    let me = main.store.user();
    for u in users {
        let mut about = vec![format!("@{}", u.username)];
        if u.is_admin {
            about.push("Admin".into());
        }
        if u.disabled {
            about.push("Can't sign in".into());
        }
        let row = adw::ActionRow::builder().title(glib::markup_escape_text(&u.display_name)).subtitle(about.join(" · ")).build();
        row.add_prefix(&super::person(&u.display_name, crate::note::color_for(&u.id), 32));
        if u.id != me.id {
            let menu = gio::Menu::new();
            let group = gio::SimpleActionGroup::new();
            let action = |name: &str, label: &str, f: Box<dyn Fn()>| {
                let a = gio::SimpleAction::new(name, None);
                a.connect_activate(move |_, _| f());
                group.add_action(&a);
                menu.append(Some(label), Some(&format!("person.{name}")));
            };
            let patch = |body: serde_json::Value, done: String| -> Box<dyn Fn()> {
                let (m, id, r) = (main.clone(), u.id.clone(), reload.clone());
                Box::new(move || {
                    let (m, id, r, body, done) = (m.clone(), id.clone(), r.clone(), body.clone(), done.clone());
                    glib::spawn_future_local(async move {
                        let api = m.store.api.clone();
                        if call(&m, async move { api.admin_update_user(&id, body).await }).await.is_some() {
                            m.toast(&done);
                            r();
                        }
                    });
                })
            };
            let name = &u.display_name;
            if u.is_admin {
                action("admin", "Remove Admin", patch(serde_json::json!({ "is_admin": false }), format!("{name} is no longer an admin")));
            } else {
                action("admin", "Make Admin", patch(serde_json::json!({ "is_admin": true }), format!("{name} is now an admin")));
            }
            let (m, d, id, n) = (main.clone(), dialog.clone(), u.id.clone(), name.clone());
            action("reset", "Reset Password…", Box::new(move || reset_password(&m, &d, &id, &n)));
            if u.disabled {
                action("disable", "Enable Account", patch(serde_json::json!({ "disabled": false }), format!("{name} can sign in again")));
            } else {
                action("disable", "Disable Account", patch(serde_json::json!({ "disabled": true }), format!("{name} was signed out and can't sign in")));
            }
            let button = gtk::MenuButton::builder().icon_name("view-more-symbolic").menu_model(&menu).valign(gtk::Align::Center).css_classes(["flat"]).tooltip_text(format!("Manage {name}")).build();
            button.insert_action_group("person", Some(&group));
            row.add_suffix(&button);
        }
        list.append(&row);
    }
}

fn reset_password(main: &Rc<Main>, parent: &adw::PreferencesDialog, id: &str, name: &str) {
    let dialog = adw::AlertDialog::new(Some(&format!("Reset {name}'s Password")), Some("They're signed out everywhere and sign in with this one."));
    let field = adw::PasswordEntryRow::builder().title("New Password (8+ characters)").build();
    let list = boxed_list();
    list.append(&field);
    dialog.set_extra_child(Some(&list));
    dialog.add_responses(&[("cancel", "Cancel"), ("reset", "Reset")]);
    dialog.set_response_appearance("reset", adw::ResponseAppearance::Destructive);
    dialog.set_close_response("cancel");
    let (m, id, name) = (main.clone(), id.to_owned(), name.to_owned());
    dialog.connect_response(Some("reset"), move |_, _| {
        let (m, id, name, pw) = (m.clone(), id.clone(), name.clone(), field.text().to_string());
        glib::spawn_future_local(async move {
            let api = m.store.api.clone();
            if call(&m, async move { api.admin_reset_password(&id, &pw).await }).await.is_some() {
                m.toast(&format!("{name}'s password was reset"));
            }
        });
    });
    dialog.present(Some(parent));
}

fn show_invites(main: &Rc<Main>, list: &gtk::ListBox, group: &adw::PreferencesGroup, invites: Vec<PendingInvite>, reload: Rc<dyn Fn()>) {
    list.remove_all();
    group.set_visible(!invites.is_empty());
    let tree = main.store.tree.borrow().clone();
    for inv in invites {
        let what = match (&inv.resource_type, &inv.resource_id) {
            (Some(kind), Some(id)) => {
                let name = if kind == "notebook" {
                    tree.notebooks.iter().find(|n| &n.id == id).map(|n| n.name.clone())
                } else {
                    tree.notes.iter().find(|n| &n.id == id).map(|n| n.title.clone())
                };
                format!("Shares “{}”", name.unwrap_or_else(|| "a note".into()))
            }
            _ => "New account".into(),
        };
        let row = adw::ActionRow::builder().title(what).subtitle(format!("Made {} · expires {}", day(inv.created_at), day(inv.expires_at))).build();
        let cancel = button("Cancel");
        let (m, id, r) = (main.clone(), inv.id.clone(), reload.clone());
        cancel.connect_clicked(move |_| {
            let (m, id, r) = (m.clone(), id.clone(), r.clone());
            glib::spawn_future_local(async move {
                let api = m.store.api.clone();
                if call(&m, async move { api.revoke_invite(&id).await }).await.is_some() {
                    m.toast("Invite canceled");
                    r();
                }
            });
        });
        row.add_suffix(&cancel);
        list.append(&row);
    }
}

// AI services, for admins.

struct Service {
    kind: &'static str,
    title: &'static str,
    subtitle: &'static str,
    explain: &'static str,
    url: &'static str,
    model: &'static str,
}

const SERVICES: [Service; 4] = [
    Service {
        kind: "whisper",
        title: "Speech-to-text",
        subtitle: "Transcribe voice memos",
        explain: "Voice memos are sent here to be transcribed. Any OpenAI-compatible service works, such as faster-whisper-server or OpenAI. Add a live URL to see words in the note while you record.",
        url: "http://whisper:8000/v1",
        model: "whisper-1",
    },
    Service {
        kind: "vision",
        title: "Text from photos",
        subtitle: "Read the text in photos",
        explain: "Get Text on a photo sends it here, and the text in it is written under the photo. Any OpenAI-compatible service with a vision model works.",
        url: "http://ollama:11434/v1",
        model: "qwen2.5vl",
    },
    Service {
        kind: "summary",
        title: "AI summaries",
        subtitle: "Summarize notes, and answer Scribe",
        explain: "Summaries, Tidy Up, Edit with AI, the AI Prompt block and Scribe's answers use this chat model. Nothing is sent until someone asks. Any OpenAI-compatible chat service works.",
        url: "http://ollama:11434/v1",
        model: "llama3.1",
    },
    Service {
        kind: "embed",
        title: "Semantic search",
        subtitle: "Find notes by meaning in Scribe",
        explain: "Notes are sent here in pieces to be indexed, and again after edits, so Scribe finds them by meaning. Any OpenAI-compatible embeddings service works, such as Ollama with nomic-embed-text.",
        url: "http://ollama:11434/v1",
        model: "nomic-embed-text",
    },
];

fn services_page(main: &Rc<Main>, dialog: &adw::PreferencesDialog) {
    let page = adw::PreferencesPage::new();
    let group = adw::PreferencesGroup::builder().description("Each one sends data to a service you choose. Nothing is sent while it's off.").build();
    let list = boxed_list();
    group.add(&list);
    page.add(&group);
    load_services(main, &list);
    push(dialog, "AI services", &page, None);
}

fn load_services(main: &Rc<Main>, list: &gtk::ListBox) {
    show_loading(list);
    let (m, list) = (main.clone(), list.clone());
    glib::spawn_future_local(async move {
        let api = m.store.api.clone();
        let all = match bg(async move { api.services().await }).await {
            Ok(all) => all,
            Err(e) => {
                let l = list.clone();
                show_failed(&list, "Couldn't load the AI services", &e.to_string(), move || load_services(&m, &l));
                return;
            }
        };
        list.remove_all();
        for s in &SERVICES {
            let settings = match s.kind {
                "whisper" => all.whisper.clone(),
                "vision" => all.vision.clone(),
                "summary" => all.summary.clone(),
                _ => all.embed.clone(),
            };
            list.append(&service_row(&m, s, settings));
        }
    });
}

/// A service's row: a switch, and when open its URL, model, key, and Connect, which tests them
/// and saves only when the service answered.
fn service_row(main: &Rc<Main>, s: &'static Service, settings: ServiceSettings) -> adw::ExpanderRow {
    let row = adw::ExpanderRow::builder()
        .title(s.title)
        .subtitle(s.subtitle)
        .show_enable_switch(true)
        .enable_expansion(settings.enabled)
        .expanded(false)
        .build();
    let explain = gtk::Label::builder().label(s.explain).wrap(true).xalign(0.0).css_classes(["dim-label", "caption"]).margin_top(10).margin_bottom(10).margin_start(12).margin_end(12).build();
    row.add_row(&explain);
    let url = adw::EntryRow::builder().title(format!("URL, e.g. {}", s.url)).text(&settings.url).build();
    let model = adw::EntryRow::builder().title(format!("Model, e.g. {}", s.model)).text(&settings.model).build();
    let key = adw::PasswordEntryRow::builder().title(if settings.has_key { "API Key (saved; type to replace)" } else { "API Key (optional)" }).build();
    row.add_row(&url);
    row.add_row(&model);
    row.add_row(&key);
    let live = (s.kind == "whisper").then(|| {
        let live = adw::EntryRow::builder().title("Live URL (optional), e.g. ws://whisper:8000/v1/realtime").text(settings.realtime_url.clone().unwrap_or_default()).build();
        row.add_row(&live);
        live
    });
    if settings.from_env {
        row.add_row(&adw::ActionRow::builder().title("Set by the server's environment").subtitle("Saving here takes over from it").css_classes(["dim-label"]).build());
    }
    let actions = adw::ActionRow::new();
    let result = gtk::Label::builder().wrap(true).xalign(0.0).hexpand(true).build();
    actions.add_prefix(&result);
    let connect = button("Connect");
    connect.add_css_class("suggested-action");
    actions.add_suffix(&connect);
    if s.kind == "embed" {
        let reindex = button("Re-index");
        reindex.set_tooltip_text(Some("Embed every note again, e.g. after swapping the model under the same name"));
        let m = main.clone();
        reindex.connect_clicked(move |_| {
            let m = m.clone();
            glib::spawn_future_local(async move {
                let api = m.store.api.clone();
                if let Some(n) = call(&m, async move { api.reindex().await }).await {
                    m.toast(&format!("Re-indexing {n} {}", if n == 1 { "note" } else { "notes" }));
                }
            });
        });
        actions.add_suffix(&reindex);
    }
    row.add_row(&actions);

    let input = {
        let (url, model, key, live) = (url.clone(), model.clone(), key.clone(), live.clone());
        move |enabled: bool| ServiceInput {
            url: url.text().trim().to_owned(),
            model: model.text().trim().to_owned(),
            key: Some(key.text().to_string()).filter(|k| !k.is_empty()),
            realtime_url: live.as_ref().map(|l| l.text().trim().to_owned()),
            enabled,
        }
    };
    let input = Rc::new(input);
    // With the URL emptied, the button clears what was saved; there's nothing to test then.
    let had_url = Rc::new(Cell::new(!settings.url.is_empty()));
    let label = {
        let (connect, had_url) = (connect.clone(), had_url.clone());
        move |url: &adw::EntryRow| {
            let empty = url.text().trim().is_empty();
            connect.set_label(if empty && had_url.get() { "Remove" } else { "Connect" });
            connect.set_sensitive(!empty || had_url.get());
        }
    };
    label(&url);
    url.connect_changed(label.clone());
    // A check is running, or its answer is moving the switch: neither starts another.
    let busy = Rc::new(Cell::new(false));
    let go = {
        let busy = busy.clone();
        let (m, i, r, row, key, url, connect) = (main.clone(), input.clone(), result.clone(), row.clone(), key.clone(), url.clone(), connect.clone());
        Rc::new(move || {
            if busy.replace(true) {
                return;
            }
            let busy = busy.clone();
            let (m, body, r, row, key, url, connect) = (m.clone(), i(true), r.clone(), row.clone(), key.clone(), url.clone(), connect.clone());
            let (had_url, label) = (had_url.clone(), label.clone());
            r.set_label("Checking…");
            r.set_css_classes(&["dim-label"]);
            connect.set_sensitive(false);
            glib::spawn_future_local(async move {
                match connect_service(&m, s.kind, body).await {
                    Ok((saved, said)) => {
                        r.set_label(&said);
                        r.set_css_classes(&["success"]);
                        key.set_text("");
                        had_url.set(!saved.url.is_empty());
                        row.set_enable_expansion(saved.enabled);
                        m.toast(if saved.enabled { "Saved" } else { "Turned off" });
                    }
                    Err(e) => {
                        r.set_label(&e);
                        r.set_css_classes(&["error"]);
                    }
                }
                label(&url);
                busy.set(false);
            });
        })
    };
    let g = go.clone();
    connect.connect_clicked(move |_| g());
    // The switch turns a saved service on or off, keeping what's filled in; on is tested first, like Connect.
    let (m, i) = (main.clone(), input.clone());
    row.connect_enable_expansion_notify(move |row| {
        if busy.get() {
            return;
        }
        let on = row.enables_expansion();
        let body = i(on);
        if on {
            row.set_expanded(true);
        }
        // Nothing filled in yet to turn on or off.
        if body.url.is_empty() {
            return;
        }
        if on {
            go();
            return;
        }
        let m = m.clone();
        glib::spawn_future_local(async move {
            if save_service(&m, s.kind, body).await.is_some() {
                m.toast("Turned off");
            }
        });
    });
    row
}

/// Tests a service and saves it only when it answered as it should: what the server kept and what the test said, or why
/// not. An empty URL clears it, with no test.
pub async fn connect_service(main: &Rc<Main>, kind: &str, body: ServiceInput) -> Result<(ServiceSettings, String), String> {
    let mut said = String::new();
    let kind = kind.to_owned();
    if !body.url.is_empty() {
        let (api, k, b) = (main.store.api.clone(), kind.clone(), body.clone());
        let tested = bg(async move { api.test_service(&k, &b).await }).await.map_err(|e| e.to_string())?;
        if !tested.ok {
            return Err(tested.message);
        }
        said = tested.message;
    }
    let api = main.store.api.clone();
    let saved = bg(async move { api.save_service(&kind, &body).await }).await.map_err(|e| e.to_string())?;
    main.store.refresh_features();
    Ok((saved, said))
}

/// Saves a service's settings (an empty URL clears it); what the server kept.
pub async fn save_service(main: &Rc<Main>, kind: &str, body: ServiceInput) -> Option<ServiceSettings> {
    let (api, kind) = (main.store.api.clone(), kind.to_owned());
    let saved = call(main, async move { api.save_service(&kind, &body).await }).await;
    main.store.refresh_features();
    saved
}

/// Move to a Server: sign in (or set up, or join) on a server, then everything here moves there and
/// the app switches to it. The notes stay on this computer too, in a backup folder.
pub fn move_dialog(main: &Rc<Main>, parent: Option<&adw::PreferencesDialog>) {
    let dialog = adw::Dialog::builder().title("Move to a Server").content_width(460).content_height(640).build();
    let (m, d) = (main.clone(), dialog.clone());
    let signin = super::login::page(None, false, move |session| {
        let (m, d) = (m.clone(), d.clone());
        glib::spawn_future_local(async move { move_to(&m, &d, session).await });
    });
    dialog.set_child(Some(&signin));
    match parent {
        Some(p) => dialog.present(Some(p)),
        None => dialog.present(Some(&main.window)),
    }
}

/// Moves everything here to the server of `session`, showing how far it's got in `dialog`, then
/// switches to it. True when it did.
pub async fn move_to(main: &Rc<Main>, dialog: &adw::Dialog, session: crate::cache::Session) -> bool {
    let bar = gtk::ProgressBar::builder().show_text(true).text("Getting ready…").build();
    let page = adw::StatusPage::builder()
        .icon_name("send-to-symbolic")
        .title("Moving Your Notes…")
        .description(format!("To {}", session.server))
        .child(&adw::Clamp::builder().maximum_size(300).child(&bar).build())
        .build();
    dialog.set_child(Some(&page));
    dialog.set_can_close(false);
    let (tx, rx) = async_channel::unbounded::<(usize, usize)>();
    let b = bar.clone();
    glib::spawn_future_local(async move {
        while let Ok((done, total)) = rx.recv().await {
            b.set_fraction(if total == 0 { 1.0 } else { done as f64 / total as f64 });
            b.set_text(Some(&format!("{done} of {total} notes")));
        }
    });
    let (from, to) = (main.store.api.clone(), crate::api::Api::resume(session.server.clone(), session.token.clone()));
    let result = bg(async move { crate::migrate::move_all(&from, &to, move |d, t| { let _ = tx.try_send((d, t)); }).await }).await;
    dialog.set_can_close(true);
    match result {
        Ok(moved) => {
            // Kept, out of the way, so Start Writing begins afresh rather than with these again.
            let here = crate::local::data_dir();
            let stamp = glib::DateTime::now_local().ok().and_then(|t| t.format("%Y-%m-%d-%H%M%S").ok()).unwrap_or_default();
            if let Err(e) = std::fs::rename(&here, here.with_file_name(format!("local-moved-{stamp}"))) {
                eprintln!("keeping the moved notes aside: {e}");
            }
            dialog.force_close();
            main.switch_to(session);
            main.toast(&format!("Moved {} {} to the server", moved.notes, if moved.notes == 1 { "note" } else { "notes" }));
            true
        }
        Err(e) => {
            page.set_title("Couldn't Move Your Notes");
            page.set_description(Some(&glib::markup_escape_text(&format!("{e:#}. Your notes are still here."))));
            bar.set_visible(false);
            false
        }
    }
}
