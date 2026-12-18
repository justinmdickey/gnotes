//! A view as a board: cards in one column per option of a choice property. Moving a card sets that
//! property on the note, which is the only way a view changes a note.

use std::rc::Rc;

use adw::prelude::*;
use gtk::{gdk, glib};
use serde_json::{Value, json};

use super::{ViewPage, cell, menu_chip};
use crate::{
    api::{PropDef, ViewLayout, ViewRow},
    bg,
};

/// Wires the Table/Board switch; `switch` returns the widget for the header.
pub(super) fn build(me: &Rc<ViewPage>) {
    me.kind_board.set_group(Some(&me.kind_table));
    me.kind_table.set_active(true);
    for (btn, kind) in [(&me.kind_table, "table"), (&me.kind_board, "board")] {
        let weak = Rc::downgrade(me);
        btn.connect_clicked(move |_| {
            if let Some(p) = weak.upgrade() {
                p.set_kind(kind);
            }
        });
    }
    me.board.add_css_class("board");
    me.board.set_margin_bottom(12);
    let scroll = gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Automatic).vscrollbar_policy(gtk::PolicyType::Never).propagate_natural_height(true).child(&me.board).build();
    let hint = gtk::Label::builder().xalign(0.0).wrap(true).css_classes(["dim-label", "caption", "board-hint"]).build();
    hint.set_widget_name("board-hint");
    me.board_page.set_valign(gtk::Align::Start);
    me.board_page.append(&scroll);
    me.board_page.append(&me.board_more);
    me.board_page.append(&hint);
    let weak = Rc::downgrade(me);
    me.board_more.connect_clicked(move |_| {
        if let Some(p) = weak.upgrade() {
            p.reload(true);
        }
    });
}

pub(super) fn switch(me: &Rc<ViewPage>) -> gtk::Box {
    let b = gtk::Box::builder().css_classes(["linked"]).valign(gtk::Align::Center).build();
    b.append(&me.kind_table);
    b.append(&me.kind_board);
    b
}

const COL_WIDTH: i32 = 270;

struct Col {
    id: Option<String>,
    label: String,
    class: &'static str,
    rows: Vec<ViewRow>,
}

impl ViewPage {
    pub(super) fn is_board(&self) -> bool {
        self.layout.borrow().as_ref().is_some_and(|l| l.kind == "board")
    }

    fn choice_props(&self) -> Vec<PropDef> {
        self.ty().map(|t| t.properties.into_iter().filter(|p| p.kind == "choice").collect()).unwrap_or_default()
    }

    fn group_prop(&self) -> Option<PropDef> {
        let g = self.layout.borrow().as_ref()?.group_by.clone()?;
        self.choice_props().into_iter().find(|p| p.id == g)
    }

    /// What a card shows under its title: the view's choice, else the first two properties that aren't the group.
    fn card_props(&self) -> Vec<PropDef> {
        let (Some(ty), Some(group)) = (self.ty(), self.group_prop()) else { return Vec::new() };
        let chosen = self.layout.borrow().as_ref().map(|l| l.card.clone()).unwrap_or_default();
        if chosen.is_empty() {
            ty.properties.into_iter().filter(|p| p.id != group.id).take(2).collect()
        } else {
            chosen.iter().filter_map(|c| ty.properties.iter().find(|p| p.id == *c).cloned()).collect()
        }
    }

    /// Keeps the Table/Board switch showing what the layout is; Board needs a choice property.
    pub(super) fn sync_kind(&self) {
        let board = self.is_board();
        self.kind_board.set_active(board);
        self.kind_table.set_active(!board);
        let has = !self.choice_props().is_empty();
        self.kind_board.set_sensitive(has || board);
        self.kind_board.set_tooltip_text(if has { None } else { Some("Add a Choice property to use a board") });
    }

    pub(super) fn set_kind(self: &Rc<Self>, kind: &str) {
        let Some(cur) = self.layout.borrow().clone() else { return };
        if cur.kind == kind {
            return;
        }
        if kind == "board" {
            let Some(g) = self.choice_props().into_iter().next() else {
                return self.sync_kind();
            };
            *self.last_columns.borrow_mut() = Some(cur.columns);
            *self.layout.borrow_mut() = Some(ViewLayout { kind: "board".into(), columns: Vec::new(), group_by: Some(g.id), card: Vec::new() });
        } else {
            let columns = self.last_columns.borrow_mut().take().or_else(|| self.ty().map(|t| super::default_layout(&t).columns)).unwrap_or_default();
            *self.layout.borrow_mut() = Some(ViewLayout { kind: "table".into(), columns, group_by: None, card: Vec::new() });
        }
        self.fill_columns();
        self.changed();
    }

    pub(super) fn set_group(self: &Rc<Self>, name: &str) -> Result<(), String> {
        let p = self.choice_props().into_iter().find(|p| p.name == name).ok_or_else(|| format!("no choice property {name}"))?;
        self.group_by(&p.id);
        Ok(())
    }

    fn group_by(self: &Rc<Self>, id: &str) {
        if let Some(l) = self.layout.borrow_mut().as_mut() {
            l.group_by = Some(id.to_owned());
            l.card.retain(|c| c != id);
        }
        self.changed();
    }

    pub(super) fn group_chip(self: &Rc<Self>) -> Option<gtk::MenuButton> {
        if !self.is_board() {
            return None;
        }
        let cur = self.group_prop()?;
        let items: Vec<(String, bool, Box<dyn Fn()>)> = self
            .choice_props()
            .into_iter()
            .map(|p| {
                let (weak, id) = (Rc::downgrade(self), p.id.clone());
                (p.name.clone(), p.id == cur.id, Box::new(move || weak.upgrade().iter().for_each(|v| v.group_by(&id))) as Box<dyn Fn()>)
            })
            .collect();
        Some(menu_chip("Group by:", Some(&cur.name), None, items))
    }

    /// You can move a card when you can edit its note, whether it's in a notebook or was shared on its own.
    fn can_move(&self, r: &ViewRow) -> bool {
        let Some(main) = self.main() else { return false };
        let tree = main.store.tree.borrow();
        tree.notes.iter().find(|n| n.id == r.id).map(|n| n.role.can_edit()).or_else(|| r.notebook_id.as_ref().and_then(|nb| tree.notebooks.iter().find(|n| n.id == *nb)).map(|n| n.role.can_edit())).unwrap_or(false)
    }

    fn columns(&self, group: &PropDef) -> Vec<Col> {
        let rows = self.rows.borrow();
        let value = |r: &ViewRow| r.props.get(&group.id).and_then(Value::as_str).map(str::to_owned);
        let opts = group.options.clone().unwrap_or_default();
        let loose: Vec<ViewRow> = rows.iter().filter(|r| value(r).is_none_or(|v| !opts.iter().any(|o| o.id == v))).cloned().collect();
        let mut cols = Vec::new();
        if !loose.is_empty() {
            cols.push(Col { id: None, label: format!("No {}", group.name), class: "pill-plain", rows: loose });
        }
        for o in &opts {
            let class = match o.style.as_str() {
                "accent" => "pill-accent",
                "strong" => "pill-strong",
                _ => "pill-plain",
            };
            cols.push(Col { id: Some(o.id.clone()), label: o.label.clone(), class, rows: rows.iter().filter(|r| value(r).as_deref() == Some(o.id.as_str())).cloned().collect() });
        }
        cols
    }

    pub(super) fn fill_board(self: &Rc<Self>) {
        while let Some(c) = self.board.first_child() {
            self.board.remove(&c);
        }
        let Some(group) = self.group_prop() else {
            self.empty.set_title("Nothing to Group By");
            self.empty.set_description(Some("The property this board grouped by was removed. Switch back to a table."));
            self.stack.set_visible_child_name("empty");
            return;
        };
        let ty = self.ty();
        let make = ty.as_ref().is_some_and(|t| t.mine);
        for c in self.columns(&group) {
            self.board.append(&self.column(&group, &c, make));
        }
        self.board_more.set_visible(self.run.borrow().as_ref().is_some_and(|r| r.total > self.rows.borrow().len() as i64));
        self.update_hint();
        self.stack.set_visible_child_name("board");
        // A row of wrapped cards is taller than the scroller measures at its natural width, so give it the height
        // the tallest column really needs at its fixed width, and the page grows with it instead of clipping.
        // Re-measured on every frame for a moment: card text wraps only once the columns have their real width.
        let frames = std::cell::Cell::new(0u32);
        self.board.add_tick_callback(move |board, _| {
            let Some(scroll) = board.ancestor(gtk::ScrolledWindow::static_type()).and_downcast::<gtk::ScrolledWindow>() else { return glib::ControlFlow::Break };
            let mut tallest = 0;
            let mut c = board.first_child();
            while let Some(col) = c {
                tallest = tallest.max(col.measure(gtk::Orientation::Vertical, COL_WIDTH).1);
                c = col.next_sibling();
            }
            // The scroller never scrolls vertically, so its own min height is ignored; the board asks for the room.
            let want = tallest + board.margin_bottom() + 8;
            if board.height_request() != want {
                board.set_height_request(want);
            }
            let _ = &scroll;
            frames.set(frames.get() + 1);
            if frames.get() > 30 { glib::ControlFlow::Break } else { glib::ControlFlow::Continue }
        });
    }

    /// The line with the board: under it on a wide pane (dragging), above it on a narrow one (the card menu), where a
    /// short column would otherwise leave a gap before it.
    pub(super) fn update_hint(&self) {
        let (Some(group), Some(ty)) = (self.group_prop(), self.ty()) else { return };
        let mut c = self.board_page.first_child();
        let hint = loop {
            match c {
                Some(w) if w.widget_name() == "board-hint" => break w,
                Some(w) => c = w.next_sibling(),
                None => return,
            }
        };
        let Some(label) = hint.downcast_ref::<gtk::Label>() else { return };
        let (thing, what) = (ty.name.to_lowercase(), group.name.to_lowercase());
        if self.narrow.get() {
            label.set_label(&format!("Use \u{22ee} \u{203a} Move to to change a {thing}'s {what}."));
            self.board_page.reorder_child_after(&hint, None::<&gtk::Widget>);
        } else {
            label.set_label(&format!("Dragging a card to another column changes that {thing}'s {what}. Nothing else in the note changes."));
            self.board_page.reorder_child_after(&hint, self.board_page.last_child().as_ref());
        }
    }

    fn column(self: &Rc<Self>, group: &PropDef, c: &Col, make: bool) -> gtk::Widget {
        let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).css_classes(["board-col"]).valign(gtk::Align::Start).build();
        col.set_widget_name(&format!("col:{}", c.label));
        col.set_width_request(COL_WIDTH);
        let head = gtk::Box::builder().spacing(8).margin_start(4).build();
        head.append(&gtk::Label::builder().label(&c.label).css_classes(["status-pill", c.class]).halign(gtk::Align::Start).build());
        head.append(&gtk::Label::builder().label(c.rows.len().to_string()).css_classes(["dim-label", "caption"]).build());
        col.append(&head);
        for r in &c.rows {
            col.append(&self.card_widget(group, r));
        }
        if make {
            let weak = Rc::downgrade(self);
            let id = c.id.clone();
            let name = self.ty().map(|t| t.name).unwrap_or_default();
            let b = gtk::Button::builder().css_classes(["flat", "board-new"]).halign(gtk::Align::Start).build();
            let line = gtk::Box::builder().spacing(6).build();
            line.append(&gtk::Image::from_icon_name("list-add-symbolic"));
            line.append(&gtk::Label::new(Some(&format!("New {name}"))));
            b.set_child(Some(&line));
            b.connect_clicked(move |_| {
                if let Some(p) = weak.upgrade() {
                    p.new_in(id.clone());
                }
            });
            col.append(&b);
        }
        // Dropping a card here sets the property to this column's option.
        let target = gtk::DropTarget::new(glib::Type::STRING, gdk::DragAction::MOVE);
        let (weak, id) = (Rc::downgrade(self), c.id.clone());
        target.connect_drop(move |_, v, _, _| {
            let (Some(p), Ok(note)) = (weak.upgrade(), v.get::<String>()) else { return false };
            p.move_card(&note, id.clone());
            true
        });
        let w = col.downgrade();
        target.connect_enter(move |_, _, _| {
            w.upgrade().iter().for_each(|c| c.add_css_class("drop-over"));
            gdk::DragAction::MOVE
        });
        let w = col.downgrade();
        target.connect_leave(move |_| w.upgrade().iter().for_each(|c| c.remove_css_class("drop-over")));
        col.add_controller(target);
        col.upcast()
    }

    fn card_widget(self: &Rc<Self>, group: &PropDef, r: &ViewRow) -> gtk::Widget {
        let ty = self.ty();
        let links = self.run.borrow().as_ref().map(|x| x.links.clone()).unwrap_or_default();
        let props = self.card_props();
        let movable = self.can_move(r);
        let title = if r.title.trim().is_empty() { "New Note".to_owned() } else { r.title.clone() };
        let body = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(2).css_classes(["board-card"]).focusable(true).build();
        body.append(&gtk::Label::builder().label(&title).xalign(0.0).wrap(true).css_classes(["heading"]).max_width_chars(18).margin_end(34).build());
        let shown = |p: &PropDef| {
            let (text, _) = cell(r, &p.id, ty.as_ref(), &links, "");
            (!text.is_empty()).then_some(if p.kind == "date" { format!("{} {text}", p.name) } else { text })
        };
        if let Some(first) = props.first().and_then(|p| cell(r, &p.id, ty.as_ref(), &links, "").0.into()).filter(|t: &String| !t.is_empty()) {
            body.append(&gtk::Label::builder().label(first).xalign(0.0).wrap(true).max_width_chars(24).css_classes(["dim-label", "caption"]).build());
        }
        let foot: Vec<String> = props.iter().skip(1).filter_map(shown).collect();
        if !foot.is_empty() {
            body.append(&gtk::Label::builder().label(foot.join("   ")).xalign(0.0).wrap(true).max_width_chars(24).css_classes(["dim-label", "caption", "board-foot"]).margin_top(4).build());
        }
        let overlay = gtk::Overlay::builder().child(&body).build();
        overlay.set_widget_name(&format!("card:{title}"));
        overlay.update_property(&[gtk::accessible::Property::Label(&title)]);

        // Opening: a click, or Enter on the focused card.
        let click = gtk::GestureClick::builder().button(gdk::BUTTON_PRIMARY).build();
        let (weak, id) = (Rc::downgrade(self), r.id.clone());
        click.connect_released(move |_, _, _, _| {
            if let Some(p) = weak.upgrade().filter(|p| p.main().is_some()) {
                p.main().expect("checked").open_note(&id, true);
            }
        });
        body.add_controller(click);
        let key = gtk::EventControllerKey::new();
        let (weak, id) = (Rc::downgrade(self), r.id.clone());
        key.connect_key_pressed(move |_, k, _, _| {
            if matches!(k, gdk::Key::Return | gdk::Key::KP_Enter | gdk::Key::space) {
                if let Some(main) = weak.upgrade().and_then(|p| p.main()) {
                    main.open_note(&id, true);
                }
                return glib::Propagation::Stop;
            }
            glib::Propagation::Proceed
        });
        body.add_controller(key);

        if movable {
            let menu = gtk::MenuButton::builder().icon_name("view-more-symbolic").css_classes(["flat", "circular", "board-more"]).halign(gtk::Align::End).valign(gtk::Align::Start).tooltip_text("Move").build();
            menu.update_property(&[gtk::accessible::Property::Label(&format!("Move {title}"))]);
            menu.set_popover(Some(&self.move_popover(group, r)));
            overlay.add_overlay(&menu);
            // A right click opens the same menu.
            let right = gtk::GestureClick::builder().button(gdk::BUTTON_SECONDARY).build();
            let m = menu.downgrade();
            right.connect_pressed(move |_, _, _, _| m.upgrade().iter().for_each(|m| m.popup()));
            body.add_controller(right);
            // A mouse drags the card to another column; the menu is for touch and keyboard.
            let drag = gtk::DragSource::builder().actions(gdk::DragAction::MOVE).build();
            let id = r.id.clone();
            drag.connect_prepare(move |_, _, _| Some(gdk::ContentProvider::for_value(&id.to_value())));
            let b = body.downgrade();
            drag.connect_drag_begin(move |_, _| b.upgrade().iter().for_each(|b| b.add_css_class("dragging")));
            let b = body.downgrade();
            drag.connect_drag_end(move |_, _, _| b.upgrade().iter().for_each(|b| b.remove_css_class("dragging")));
            body.add_controller(drag);
        }
        overlay.upcast()
    }

    /// "Move to <column>" for each option, the card's current one ticked.
    fn move_popover(self: &Rc<Self>, group: &PropDef, r: &ViewRow) -> gtk::Popover {
        let pop = gtk::Popover::new();
        let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).build();
        let cur = r.props.get(&group.id).and_then(Value::as_str).map(str::to_owned);
        for o in group.options.clone().unwrap_or_default() {
            let row = gtk::Button::builder().css_classes(["flat"]).build();
            let line = gtk::Box::builder().spacing(8).build();
            line.append(&gtk::Label::builder().label(format!("Move to {}", o.label)).xalign(0.0).hexpand(true).build());
            if cur.as_deref() == Some(o.id.as_str()) {
                line.append(&gtk::Image::from_icon_name("object-select-symbolic"));
            }
            row.set_child(Some(&line));
            let (weak, note, opt, p) = (Rc::downgrade(self), r.id.clone(), o.id.clone(), pop.clone());
            row.connect_clicked(move |_| {
                p.popdown();
                if let Some(v) = weak.upgrade() {
                    v.move_card(&note, Some(opt.clone()));
                }
            });
            col.append(&row);
        }
        pop.set_child(Some(&col));
        pop
    }

    /// Sets the group property; the card moves at once and snaps back if the write fails.
    pub(super) fn move_card(self: &Rc<Self>, note: &str, option: Option<String>) {
        let (Some(main), Some(g)) = (self.main(), self.group_prop()) else { return };
        let before = self.rows.borrow().clone();
        let Some(row) = before.iter().find(|r| r.id == note) else { return };
        if row.props.get(&g.id).and_then(Value::as_str).map(str::to_owned) == option {
            return;
        }
        if !self.can_move(row) {
            return;
        }
        for r in self.rows.borrow_mut().iter_mut().filter(|r| r.id == note) {
            match &option {
                Some(o) => {
                    r.props.insert(g.id.clone(), json!(o));
                }
                None => {
                    r.props.remove(&g.id);
                }
            }
        }
        self.fill_board();
        let (me, id, body) = (self.clone(), note.to_owned(), json!({ "properties": { g.id.clone(): option } }));
        glib::spawn_future_local(async move {
            let api = main.store.api.clone();
            match bg(async move { api.patch_props(&id, body).await }).await {
                Ok(_) => me.reload(false),
                Err(e) => {
                    *me.rows.borrow_mut() = before;
                    me.fill_board();
                    main.toast(&if e.is_offline() { "Needs a connection".to_owned() } else { e.to_string() });
                }
            }
        });
    }

    /// "New Book" in a column: a note of this type with that column's option set.
    pub(super) fn new_in(self: &Rc<Self>, option: Option<String>) {
        let (Some(main), Some(q), Some(g)) = (self.main(), self.query.borrow().clone(), self.group_prop()) else { return };
        let notebook = self.home_notebook(&q, &main);
        let (main, store) = (main.clone(), main.store.clone());
        // The patch waits until the server has the note; sent straight after create_note it could
        // beat the background create and come back 404.
        store.create_note_after(notebook, move |nid, made| {
            if made.is_err() {
                return;
            }
            let mut props = serde_json::Map::new();
            if let Some(o) = option.as_ref() {
                props.insert(g.id.clone(), json!(o));
            }
            let (api, tid, id) = (main.store.api.clone(), q.type_id.clone(), nid.to_owned());
            glib::spawn_future_local(async move {
                let id2 = id.clone();
                match bg(async move { api.patch_props(&id2, json!({ "type": tid, "properties": props })).await }).await {
                    Ok(_) => main.open_note(&id, true),
                    Err(e) => main.toast(&e.to_string()),
                }
            });
        });
    }

    fn option_id(&self, label: &str) -> Result<Option<String>, String> {
        let g = self.group_prop().ok_or("not a board")?;
        if label == "none" {
            return Ok(None);
        }
        g.options.unwrap_or_default().into_iter().find(|o| o.label == label).map(|o| Some(o.id)).ok_or_else(|| format!("no option {label}"))
    }

    pub(super) fn move_by_name(self: &Rc<Self>, title: &str, option: &str) -> Result<(), String> {
        let id = self.rows.borrow().iter().find(|r| r.title == title).map(|r| r.id.clone()).ok_or("no such card")?;
        let o = self.option_id(option)?;
        self.move_card(&id, o);
        Ok(())
    }

    pub(super) fn new_in_named(self: &Rc<Self>, label: &str) -> Result<(), String> {
        let o = self.option_id(label)?;
        self.new_in(o);
        Ok(())
    }

    /// What the test driver reads: each column's name, count, cards and whether they can be moved.
    pub(super) fn dump_board(&self) -> Value {
        let Some(g) = self.group_prop().filter(|_| self.is_board()) else { return Value::Null };
        let cols: Vec<Value> = self.columns(&g).iter().map(|c| json!({ "name": c.label, "cards": c.rows.iter().map(|r| r.title.clone()).collect::<Vec<_>>(), "movable": c.rows.iter().all(|r| self.can_move(r)) })).collect();
        // Where each column and card sits in the window, so a test can aim a real pointer at them.
        let mut rects = serde_json::Map::new();
        if let Some(root) = self.board.root().map(|r| r.upcast::<gtk::Widget>()) {
            rects.insert("window".into(), json!([root.width(), root.height()]));
            let mut stack: Vec<gtk::Widget> = self.board.first_child().into_iter().collect();
            while let Some(w) = stack.pop() {
                if let Some(n) = w.next_sibling() {
                    stack.push(n);
                }
                let name = w.widget_name();
                if (name.starts_with("col:") || name.starts_with("card:")) && let Some(b) = w.compute_bounds(&root) {
                    rects.insert(name.to_string(), json!([b.x(), b.y(), b.width(), b.height()]));
                }
                if let Some(ch) = w.first_child() {
                    stack.push(ch);
                }
            }
        }
        json!({ "group": g.name, "columns": cols, "rects": rects })
    }
}
