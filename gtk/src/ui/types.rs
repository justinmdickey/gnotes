//! Note types: the picker a note's chip opens, the editor for a type, and the Settings list.

use std::{cell::RefCell, rc::Rc};

use adw::prelude::*;
use gtk::glib;
use serde_json::{Value, json};

use super::{
    props::{KINDS, type_icon},
    window::Main,
};
use crate::{
    api::{NoteType, PropDef},
    bg,
};

pub const ICONS: [&str; 12] = ["book", "recipe", "car", "plant", "person", "place", "project", "home", "money", "health", "star", "text"];

/// The picker: "No type", your types, and a way to make more. `apply` gets the choice.
pub fn pick(main: &Rc<Main>, current: Option<String>, notebook: Option<String>, apply: impl Fn(Option<String>) + 'static) {
    let dialog = adw::Dialog::builder().title("Note Type").content_width(380).build();
    let apply = Rc::new(apply);
    let body = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(12).margin_top(12).margin_bottom(12).margin_start(12).margin_end(12).build();
    let list = gtk::ListBox::builder().selection_mode(gtk::SelectionMode::None).css_classes(["boxed-list"]).build();
    let mut types = main.store.my_types();
    // A type someone else made for a note shared with you stays pickable while it's the note's.
    if let Some(t) = current.as_deref().and_then(|id| main.store.type_by_id(id)).filter(|t| !t.mine && !t.deleted) {
        types.push(t);
    }
    let mut group: Option<gtk::CheckButton> = None;
    let mut add = |title: String, subtitle: String, icon: &str, id: Option<String>| {
        let row = adw::ActionRow::builder().title(glib::markup_escape_text(&title)).subtitle(glib::markup_escape_text(&subtitle)).activatable(true).build();
        row.add_prefix(&gtk::Image::from_icon_name(icon));
        let radio = gtk::CheckButton::builder().valign(gtk::Align::Center).build();
        match &group {
            Some(g) => radio.set_group(Some(g)),
            None => group = Some(radio.clone()),
        }
        radio.set_active(id == current);
        row.add_suffix(&radio);
        row.set_activatable_widget(Some(&radio));
        let (apply, dialog) = (apply.clone(), dialog.clone());
        radio.connect_toggled(move |r| {
            if r.is_active() {
                dialog.close();
                apply(id.clone());
            }
        });
        list.append(&row);
    };
    add("No type".into(), "A plain note, as now".into(), "text-x-generic-symbolic", None);
    for t in &types {
        add(t.name.clone(), t.summary(), type_icon(&t.icon), Some(t.id.clone()));
    }
    body.append(&list);
    // The notebook's owner can make the note's type the one new notes there start with.
    let nb = notebook.as_deref().and_then(|id| main.store.tree.borrow().notebooks.iter().find(|n| n.id == id).cloned());
    if let (Some(nb), Some(cur)) = (nb.filter(|n| n.role == crate::api::Role::Owner), current.as_deref().and_then(|id| main.store.type_by_id(id)).filter(|t| t.mine && !t.deleted)) {
        let check = gtk::CheckButton::builder().label(format!("New notes in {} start as a {}", nb.name, cur.name)).active(nb.default_type_id.as_deref() == Some(cur.id.as_str())).build();
        let (main, nb_id, type_id) = (main.clone(), nb.id.clone(), cur.id.clone());
        check.connect_toggled(move |c| {
            let (main, nb_id, type_id, on) = (main.clone(), nb_id.clone(), type_id.clone(), c.is_active());
            glib::spawn_future_local(async move {
                let api = main.store.api.clone();
                match bg(async move { api.set_default_type(&nb_id, on.then_some(type_id.as_str())).await }).await {
                    Ok(()) => main.store.refresh_tree(),
                    Err(e) => main.toast(&e.to_string()),
                }
            });
        });
        body.append(&check);
    }

    let actions = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(6).build();
    let new = gtk::Button::builder().label("New Type…").build();
    {
        let (main, dialog, apply) = (main.clone(), dialog.clone(), apply.clone());
        new.connect_clicked(move |_| {
            dialog.close();
            let apply = apply.clone();
            edit(&main, None, move |t| apply(Some(t.id)));
        });
    }
    actions.append(&new);
    let starters_missing = !["Book", "Recipe", "Plant"].iter().any(|n| main.store.my_types().iter().any(|t| t.name == *n));
    if starters_missing {
        let starters = gtk::Button::builder().label("Add Starter Types").build();
        let (main, dialog) = (main.clone(), dialog.clone());
        starters.connect_clicked(move |_| {
            dialog.close();
            add_starters(&main);
        });
        actions.append(&starters);
    }
    body.append(&actions);
    body.append(&gtk::Label::builder().label("A type gives notes properties, such as an Author or a Rating. The note's text stays as it is.").wrap(true).xalign(0.0).css_classes(["dim-label", "caption"]).build());
    let toolbar = adw::ToolbarView::new();
    toolbar.add_top_bar(&adw::HeaderBar::new());
    toolbar.set_content(Some(&body));
    dialog.set_child(Some(&toolbar));
    dialog.present(Some(&main.window));
}

pub fn add_starters(main: &Rc<Main>) {
    let main = main.clone();
    glib::spawn_future_local(async move {
        let api = main.store.api.clone();
        match bg(async move { api.starter_types().await }).await {
            Ok(_) => main.store.refresh_types(),
            Err(e) => main.toast(&e.to_string()),
        }
    });
}

struct PropRow {
    id: Option<String>,
    kind: String,
    name: gtk::Entry,
    unit: gtk::Entry,
    options: gtk::Entry,
    multi: gtk::CheckButton,
    old_options: Vec<(String, String, String)>,
}

/// Makes or changes a type. `done` gets the saved type.
pub fn edit(main: &Rc<Main>, existing: Option<NoteType>, done: impl Fn(NoteType) + 'static) {
    let dialog = adw::Dialog::builder().title(if existing.is_some() { "Edit Type" } else { "New Type" }).content_width(460).content_height(560).build();
    let done = Rc::new(done);
    let body = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(12).margin_top(12).margin_bottom(12).margin_start(12).margin_end(12).build();
    let name = gtk::Entry::builder().placeholder_text("Name").text(existing.as_ref().map_or("", |t| t.name.as_str())).max_length(40).build();
    body.append(&name);
    let icon = Rc::new(RefCell::new(existing.as_ref().map_or("text".to_owned(), |t| t.icon.clone())));
    let icons = gtk::FlowBox::builder().selection_mode(gtk::SelectionMode::None).max_children_per_line(12).homogeneous(true).build();
    let buttons: Rc<RefCell<Vec<(String, gtk::ToggleButton)>>> = Default::default();
    for name in ICONS {
        let b = gtk::ToggleButton::builder().icon_name(type_icon(name)).css_classes(["flat"]).tooltip_text(name).active(*icon.borrow() == name).build();
        let (icon, buttons2) = (icon.clone(), buttons.clone());
        b.connect_clicked(move |_| {
            *icon.borrow_mut() = name.to_owned();
            for (n, b) in buttons2.borrow().iter() {
                b.set_active(n == name);
            }
        });
        buttons.borrow_mut().push((name.to_owned(), b.clone()));
        icons.append(&b);
    }
    body.append(&icons);

    body.append(&gtk::Label::builder().label("Properties").xalign(0.0).css_classes(["heading"]).build());
    let rows: Rc<RefCell<Vec<PropRow>>> = Default::default();
    let list = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).build();
    let add_row = {
        let (rows, list) = (rows.clone(), list.clone());
        Rc::new(move |p: Option<&PropDef>, kind: &str| {
            let frame = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(4).css_classes(["card"]).build();
            let inner = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(4).margin_top(8).margin_bottom(8).margin_start(8).margin_end(8).build();
            let top = gtk::Box::builder().spacing(6).build();
            let n = gtk::Entry::builder().placeholder_text("Property name").hexpand(true).text(p.map_or("", |p| p.name.as_str())).max_length(40).build();
            top.append(&n);
            top.append(&gtk::Label::builder().label(KINDS.iter().find(|k| k.0 == kind).map_or("Text", |k| k.1)).css_classes(["dim-label"]).build());
            let up = gtk::Button::builder().icon_name("go-up-symbolic").css_classes(["flat"]).tooltip_text("Move up").build();
            let down = gtk::Button::builder().icon_name("go-down-symbolic").css_classes(["flat"]).tooltip_text("Move down").build();
            let rm = gtk::Button::builder().icon_name("user-trash-symbolic").css_classes(["flat"]).tooltip_text("Remove").build();
            for b in [&up, &down, &rm] {
                top.append(b);
            }
            inner.append(&top);
            let unit = gtk::Entry::builder().placeholder_text("Unit, such as min or $").text(p.and_then(|p| p.unit.as_deref()).unwrap_or("")).visible(kind == "number").build();
            let old: Vec<(String, String, String)> = p.and_then(|p| p.options.clone()).unwrap_or_default().into_iter().map(|o| (o.id, o.label, o.style)).collect();
            let options = gtk::Entry::builder()
                .placeholder_text("Options, separated by commas")
                .text(old.iter().map(|o| o.1.as_str()).collect::<Vec<_>>().join(", "))
                .visible(kind == "choice")
                .build();
            let multi = gtk::CheckButton::builder().label("More than one").active(p.is_some_and(|p| p.multi)).visible(kind == "link").sensitive(p.is_none()).build();
            inner.append(&unit);
            inner.append(&options);
            inner.append(&multi);
            frame.append(&inner);
            list.append(&frame);
            rows.borrow_mut().push(PropRow { id: p.map(|p| p.id.clone()), kind: kind.to_owned(), name: n.clone(), unit, options, multi, old_options: old });
            let reorder = |rows: &Rc<RefCell<Vec<PropRow>>>, list: &gtk::Box, frame: &gtk::Box, by: i32| {
                let mut r = rows.borrow_mut();
                let kids: Vec<gtk::Widget> = std::iter::successors(list.first_child(), |w| w.next_sibling()).collect();
                let Some(i) = kids.iter().position(|w| w == frame.upcast_ref::<gtk::Widget>()) else { return };
                let j = i as i32 + by;
                if j < 0 || j as usize >= r.len() {
                    return;
                }
                r.swap(i, j as usize);
                let sibling = if by < 0 { kids[j as usize].prev_sibling() } else { Some(kids[j as usize].clone()) };
                list.reorder_child_after(frame, sibling.as_ref());
            };
            for (b, by) in [(&up, -1), (&down, 1)] {
                let (rows, list, frame) = (rows.clone(), list.clone(), frame.clone());
                b.connect_clicked(move |_| reorder(&rows, &list, &frame, by));
            }
            let (rows, list, frame) = (rows.clone(), list.clone(), frame.clone());
            rm.connect_clicked(move |_| {
                let kids: Vec<gtk::Widget> = std::iter::successors(list.first_child(), |w| w.next_sibling()).collect();
                if let Some(i) = kids.iter().position(|w| w == frame.upcast_ref::<gtk::Widget>()) {
                    rows.borrow_mut().remove(i);
                    list.remove(&frame);
                }
            });
        })
    };
    if let Some(t) = &existing {
        for p in &t.properties {
            add_row(Some(p), &p.kind);
        }
    }
    body.append(&list);
    let add_box = gtk::Box::builder().spacing(6).build();
    add_box.append(&gtk::Label::builder().label("Add").css_classes(["dim-label"]).build());
    for (k, label) in KINDS {
        let b = gtk::Button::builder().label(label).css_classes(["flat"]).build();
        let add_row = add_row.clone();
        b.connect_clicked(move |_| add_row(None, k));
        add_box.append(&b);
    }
    body.append(&add_box);

    let scroll = gtk::ScrolledWindow::builder().child(&body).vexpand(true).hscrollbar_policy(gtk::PolicyType::Never).build();
    let header = adw::HeaderBar::builder().show_end_title_buttons(false).show_start_title_buttons(false).build();
    let cancel = gtk::Button::with_label("Cancel");
    let save = gtk::Button::builder().label("Save").css_classes(["suggested-action"]).build();
    header.pack_start(&cancel);
    header.pack_end(&save);
    {
        let dialog = dialog.clone();
        cancel.connect_clicked(move |_| {
            dialog.close();
        });
    }
    {
        let button = save.clone();
        name.connect_changed(move |e| button.set_sensitive(!e.text().trim().is_empty()));
        save.set_sensitive(!name.text().trim().is_empty());
    }
    {
        let (main, dialog, name, icon, rows, existing, done) = (main.clone(), dialog.clone(), name.clone(), icon.clone(), rows.clone(), existing.clone(), done.clone());
        save.connect_clicked(move |_| {
            let props: Vec<Value> = rows
                .borrow()
                .iter()
                .filter(|r| !r.name.text().trim().is_empty())
                .map(|r| {
                    let mut v = json!({ "name": r.name.text().trim(), "kind": r.kind });
                    if let Some(id) = &r.id {
                        v["id"] = json!(id);
                    }
                    if r.kind == "link" && r.id.is_none() && r.multi.is_active() {
                        v["multi"] = json!(true);
                    }
                    if r.kind == "number" && !r.unit.text().trim().is_empty() {
                        v["unit"] = json!(r.unit.text().trim());
                    }
                    if r.kind == "choice" {
                        let opts: Vec<Value> = r
                            .options
                            .text()
                            .split(',')
                            .map(str::trim)
                            .filter(|s| !s.is_empty())
                            .map(|label| match r.old_options.iter().find(|o| o.1 == label) {
                                Some(o) => json!({ "id": o.0, "label": label, "style": o.2 }),
                                None => json!({ "label": label }),
                            })
                            .collect();
                        v["options"] = json!(opts);
                    }
                    v
                })
                .collect();
            let body = json!({ "name": name.text().trim(), "icon": *icon.borrow(), "properties": props });
            let (main, dialog, existing, done) = (main.clone(), dialog.clone(), existing.clone(), done.clone());
            glib::spawn_future_local(async move {
                let api = main.store.api.clone();
                let result = bg(async move {
                    match existing {
                        Some(t) => api.update_type(&t.id, body).await,
                        None => api.create_type(body).await,
                    }
                })
                .await;
                match result {
                    Ok(t) => {
                        main.store.refresh_types();
                        dialog.close();
                        done(t);
                    }
                    Err(e) => main.toast(&e.to_string()),
                }
            });
        });
    }
    let toolbar = adw::ToolbarView::new();
    toolbar.add_top_bar(&header);
    toolbar.set_content(Some(&scroll));
    dialog.set_child(Some(&toolbar));
    dialog.present(Some(&main.window));
}

/// Asks first; the notes keep their values.
pub fn delete(main: &Rc<Main>, t: NoteType) {
    let dialog = adw::AlertDialog::new(Some(&format!("Delete {}?", t.name)), Some("Notes of this type become plain notes. They keep their values, so putting the type back brings them back."));
    dialog.add_responses(&[("cancel", "Cancel"), ("delete", "Delete Type")]);
    dialog.set_response_appearance("delete", adw::ResponseAppearance::Destructive);
    dialog.set_close_response("cancel");
    let parent = main.clone();
    dialog.connect_response(None, move |_, r| {
        if r != "delete" {
            return;
        }
        let (main, id) = (parent.clone(), t.id.clone());
        glib::spawn_future_local(async move {
            let api = main.store.api.clone();
            match bg(async move { api.delete_type(&id).await }).await {
                Ok(()) => main.store.refresh_types(),
                Err(e) => main.toast(&e.to_string()),
            }
        });
    });
    dialog.present(Some(&main.window));
}

/// Preferences > Note types. Follows changes made while it is open.
pub fn page(main: &Rc<Main>) -> adw::PreferencesPage {
    let page = adw::PreferencesPage::new();
    let shown = std::cell::RefCell::new(groups(main));
    for g in shown.borrow().iter() {
        page.add(g);
    }
    let (weak, m) = (page.downgrade(), Rc::downgrade(main));
    main.store.on_types(move || {
        let (Some(page), Some(main)) = (weak.upgrade(), m.upgrade()) else { return false };
        let fresh = groups(&main);
        for g in shown.borrow().iter() {
            page.remove(g);
        }
        for g in &fresh {
            page.add(g);
        }
        shown.replace(fresh);
        true
    });
    page
}

/// The types, then the ways to add one.
fn groups(main: &Rc<Main>) -> [adw::PreferencesGroup; 2] {
    let group = adw::PreferencesGroup::builder().description("A type gives a note properties.").build();
    let types = main.store.my_types();
    for t in &types {
        let row = adw::ActionRow::builder()
            .title(glib::markup_escape_text(&t.name))
            .subtitle(glib::markup_escape_text(&format!("{} · {} {}", t.summary(), t.note_count, if t.note_count == 1 { "note" } else { "notes" })))
            .activatable(true)
            .build();
        row.add_prefix(&gtk::Image::from_icon_name(type_icon(&t.icon)));
        row.add_suffix(&gtk::Image::from_icon_name("go-next-symbolic"));
        let (m, t2) = (main.clone(), t.clone());
        row.connect_activated(move |_| {
            let (m2, t3) = (m.clone(), t2.clone());
            let dialog = adw::AlertDialog::new(Some(&t3.name), None);
            dialog.add_responses(&[("close", "Close"), ("delete", "Delete…"), ("edit", "Edit")]);
            dialog.set_response_appearance("delete", adw::ResponseAppearance::Destructive);
            dialog.set_response_appearance("edit", adw::ResponseAppearance::Suggested);
            dialog.set_close_response("close");
            dialog.connect_response(None, move |_, r| match r {
                "edit" => edit(&m2, Some(t3.clone()), |_| {}),
                "delete" => delete(&m2, t3.clone()),
                _ => {}
            });
            dialog.present(Some(&m.window));
        });
        group.add(&row);
    }
    if types.is_empty() {
        group.add(&adw::ActionRow::builder().title("No types yet").css_classes(["dim-label"]).build());
    }
    let more = adw::PreferencesGroup::new();
    let new = adw::ActionRow::builder().title("New type…").activatable(true).build();
    let m = main.clone();
    new.connect_activated(move |_| edit(&m, None, |_| {}));
    more.add(&new);
    if !["Book", "Recipe", "Plant"].iter().any(|n| types.iter().any(|t| t.name == *n)) {
        let starters = adw::ActionRow::builder().title("Add starter types").subtitle("Book, Recipe and Plant").activatable(true).build();
        let m = main.clone();
        starters.connect_activated(move |_| add_starters(&m));
        more.add(&starters);
    }
    [group, more]
}
