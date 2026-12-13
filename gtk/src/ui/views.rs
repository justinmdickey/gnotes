//! Saved views: a table of one type's notes, filtered and sorted, with the question shown as chips.

use std::{
    cell::{Cell, RefCell},
    rc::{Rc, Weak},
};

use adw::prelude::*;
use gtk::{gio, glib};
use serde_json::{Value, json};

mod board;

use super::{
    props::{parse_date, show_date, show_number, type_icon},
    window::{Main, Place},
};
use crate::{
    api::{NoteType, PropDef, SavedView, ViewCond, ViewLayout, ViewQuery, ViewRow, ViewRun, ViewSort},
    bg,
};

thread_local! {
    /// The page showing now, for the test driver to read.
    static CURRENT: RefCell<Weak<ViewPage>> = const { RefCell::new(Weak::new()) };
}

const BUILTIN: [(&str, &str, &str); 5] = [("title", "Title", "title"), ("tag", "Tag", "tag"), ("notebook", "Notebook", "notebook"), ("updated", "Edited", "updated"), ("pinned", "Pinned", "pinned")];

/// A field a condition or sort can use: a property of the type, or a built-in.
#[derive(Clone, Debug)]
struct Field {
    id: String,
    name: String,
    kind: String,
    prop: Option<PropDef>,
}

fn fields_of(ty: Option<&NoteType>) -> Vec<Field> {
    // A date range is two dates to a view: its start (the property's id) and its finish (`<id>.end`).
    let mut v: Vec<Field> = ty
        .map(|t| {
            t.properties
                .iter()
                .flat_map(|p| {
                    if p.kind == "daterange" {
                        vec![
                            Field { id: p.id.clone(), name: format!("{} (start)", p.name), kind: "date".into(), prop: Some(p.clone()) },
                            Field { id: format!("{}.end", p.id), name: format!("{} (end)", p.name), kind: "date".into(), prop: Some(p.clone()) },
                        ]
                    } else {
                        vec![Field { id: p.id.clone(), name: p.name.clone(), kind: p.kind.clone(), prop: Some(p.clone()) }]
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    v.extend(BUILTIN.iter().map(|(id, name, kind)| Field { id: (*id).into(), name: (*name).into(), kind: (*kind).into(), prop: None }));
    v
}

fn ops(kind: &str) -> &'static [&'static str] {
    match kind {
        "text" | "title" => &["contains", "is", "empty", "not_empty"],
        "number" | "rating" => &["eq", "lt", "lte", "gt", "gte", "empty", "not_empty"],
        "date" => &["is", "before", "after", "empty", "not_empty"],
        "updated" => &["is", "before", "after"],
        "choice" => &["is", "is_not", "empty", "not_empty"],
        "link" => &["empty", "not_empty"],
        "tag" | "pinned" => &["is"],
        "notebook" => &["in"],
        _ => &["is"],
    }
}

fn word(op: &str) -> &'static str {
    match op {
        "lt" => "is under",
        "gt" => "is over",
        "lte" => "is at most",
        "gte" => "is at least",
        "eq" | "is" => "is",
        "is_not" => "is not",
        "contains" => "contains",
        "before" => "is before",
        "after" => "is after",
        "empty" => "is empty",
        "not_empty" => "is not empty",
        "in" => "is in",
        _ => "is",
    }
}

fn needs_value(op: &str) -> bool {
    op != "empty" && op != "not_empty"
}

/// The two sort directions' wording for a kind, or none when it can't be sorted.
fn sort_words(kind: &str) -> Option<(&'static str, &'static str)> {
    Some(match kind {
        "title" | "text" => ("A to Z", "Z to A"),
        "updated" | "date" => ("Oldest first", "Newest first"),
        "number" | "rating" => ("Lowest first", "Highest first"),
        "choice" => ("Option order", "Reverse order"),
        _ => return None,
    })
}

fn stars(n: f64) -> String {
    "★".repeat(n.round().clamp(0.0, 5.0) as usize)
}

/// "Nov 12" this year, "Nov 12, 2025" otherwise.
fn short_date(iso: &str) -> String {
    let shown = show_date(iso);
    let year = glib::DateTime::now_local().map(|d| d.year()).unwrap_or(0);
    shown.strip_suffix(&format!(", {year}")).map(str::to_owned).unwrap_or(shown)
}

fn relative_date(v: &str) -> String {
    if v == "today" {
        return "today".into();
    }
    if let Some(rest) = v.strip_prefix("today") {
        let (sign, n) = rest.split_at(1);
        return if sign == "+" { format!("{n} days from now") } else { format!("{n} days ago") };
    }
    show_date(v)
}

pub struct ViewPage {
    main: Weak<Main>,
    /// A saved view's id, or "new".
    id: RefCell<String>,
    query: RefCell<Option<ViewQuery>>,
    layout: RefCell<Option<ViewLayout>>,
    run: RefCell<Option<ViewRun>>,
    rows: RefCell<Vec<ViewRow>>,
    ticket: Cell<u64>,
    stale: Cell<bool>,
    page: glib::WeakRef<adw::NavigationPage>,
    title: adw::WindowTitle,
    count: gtk::Label,
    chips: adw::WrapBox,
    state: gtk::Label,
    save: gtk::Button,
    save_new: gtk::Button,
    new_note: gtk::Button,
    stack: gtk::Stack,
    table: gtk::ColumnView,
    model: gio::ListStore,
    empty: adw::StatusPage,
    more: gtk::Button,
    scroller: gtk::ScrolledWindow,
    table_scroll: gtk::ScrolledWindow,
    cards: gtk::ListBox,
    bar: gtk::Box,
    /// The board layout: its columns, the page around them, and the Table/Board switch.
    board: gtk::Box,
    board_page: gtk::Box,
    board_more: gtk::Button,
    kind_table: gtk::ToggleButton,
    kind_board: gtk::ToggleButton,
    /// The table's columns, kept while the view is shown as a board.
    last_columns: RefCell<Option<Vec<String>>>,
    /// The pane is under 560px wide: cards instead of a table, and nobody drags.
    narrow: Cell<bool>,
}

/// The columns a new view over `ty` starts with: its properties in order, then tags.
fn default_layout(ty: &NoteType) -> ViewLayout {
    let mut columns: Vec<String> = ty.properties.iter().take(11).map(|p| p.id.clone()).collect();
    columns.push("tags".into());
    ViewLayout { kind: "table".into(), columns, group_by: None, card: Vec::new() }
}

pub fn page(main: &Rc<Main>, id: &str) -> adw::NavigationPage {
    let page = adw::NavigationPage::builder().title("View").tag("view").build();
    let title = adw::WindowTitle::new("View", "Views");
    let count = gtk::Label::builder().xalign(0.0).css_classes(["dim-label", "caption"]).build();
    let chips = adw::WrapBox::builder().child_spacing(6).line_spacing(6).css_classes(["view-chips"]).build();
    let state = gtk::Label::builder().xalign(0.0).hexpand(true).css_classes(["dim-label", "caption"]).build();
    let save = gtk::Button::builder().label("Save View").css_classes(["suggested-action", "pill"]).build();
    let save_new = gtk::Button::builder().label("Save as New…").css_classes(["pill"]).build();
    let new_note = gtk::Button::builder().icon_name("document-edit-symbolic").tooltip_text("New").css_classes(["suggested-action"]).build();
    let cards = gtk::ListBox::builder().selection_mode(gtk::SelectionMode::None).css_classes(["boxed-list", "view-cards"]).activate_on_single_click(true).visible(false).build();
    let model = gio::ListStore::new::<glib::BoxedAnyObject>();
    let table = gtk::ColumnView::builder()
        .model(&gtk::NoSelection::new(Some(model.clone())))
        .show_row_separators(true)
        .single_click_activate(true)
        .css_classes(["view-table", "card"])
        .hexpand(true)
        .build();
    let empty = adw::StatusPage::builder().icon_name("view-list-symbolic").title("No Notes Match").build();
    let more = gtk::Button::builder().label("Load More").css_classes(["flat"]).visible(false).halign(gtk::Align::Center).build();
    let stack = gtk::Stack::new();

    let me = Rc::new(ViewPage {
        main: Rc::downgrade(main),
        id: RefCell::new(id.to_owned()),
        query: Default::default(),
        layout: Default::default(),
        run: Default::default(),
        rows: Default::default(),
        ticket: Cell::new(0),
        stale: Cell::new(false),
        page: page.downgrade(),
        title: title.clone(),
        count: count.clone(),
        chips: chips.clone(),
        state: state.clone(),
        save: save.clone(),
        save_new: save_new.clone(),
        new_note: new_note.clone(),
        stack: stack.clone(),
        table: table.clone(),
        model,
        empty: empty.clone(),
        more: more.clone(),
        scroller: gtk::ScrolledWindow::new(),
        table_scroll: gtk::ScrolledWindow::new(),
        cards: cards.clone(),
        bar: gtk::Box::builder().spacing(8).build(),
        board: gtk::Box::builder().spacing(12).valign(gtk::Align::Start).build(),
        board_page: gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).build(),
        board_more: gtk::Button::builder().label("Load More").css_classes(["flat"]).visible(false).halign(gtk::Align::Center).build(),
        kind_table: gtk::ToggleButton::builder().label("Table").build(),
        kind_board: gtk::ToggleButton::builder().label("Board").build(),
        last_columns: RefCell::new(None),
        narrow: Cell::new(false),
    });
    board::build(&me);

    // The table scrolls sideways when it's wider than the pane; the page scrolls down.
    let table_scroll = me.table_scroll.clone();
    table_scroll.set_hscrollbar_policy(gtk::PolicyType::Automatic);
    table_scroll.set_vscrollbar_policy(gtk::PolicyType::Never);
    table_scroll.set_propagate_natural_height(true);
    table_scroll.set_child(Some(&table));
    let body = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(10).margin_top(12).margin_bottom(24).margin_start(12).margin_end(12).build();
    // The count, with the Table/Board switch at its end (a headerbar this crowded would cut the title on a phone).
    let top = gtk::Box::builder().spacing(8).build();
    count.set_hexpand(true);
    top.append(&count);
    top.append(&board::switch(&me));
    body.append(&top);
    body.append(&chips);
    let bar = me.bar.clone();
    bar.append(&state);
    bar.append(&save_new);
    bar.append(&save);
    body.append(&bar);
    let tbl = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).build();
    tbl.append(&table_scroll);
    tbl.append(&cards);
    tbl.append(&more);
    stack.add_named(&adw::Spinner::new(), Some("loading"));
    stack.add_named(&tbl, Some("table"));
    stack.add_named(&me.board_page, Some("board"));
    stack.add_named(&empty, Some("empty"));
    body.append(&stack);
    me.scroller.set_vexpand(true);
    me.scroller.set_hscrollbar_policy(gtk::PolicyType::Never);
    me.scroller.set_child(Some(&adw::Clamp::builder().maximum_size(1100).child(&body).build()));

    let header = adw::HeaderBar::new();
    header.set_title_widget(Some(&title));
    header.pack_end(&view_menu(&me));
    header.pack_end(&new_note);
    let toolbar = adw::ToolbarView::new();
    toolbar.add_top_bar(&header);
    toolbar.set_content(Some(&me.scroller));
    page.set_child(Some(&toolbar));

    // Under 560px the table becomes a list of cards, the same rows.
    {
        let weak = Rc::downgrade(&me);
        let narrow = Cell::new(false);
        me.scroller.add_tick_callback(move |sc, _| {
            let Some(p) = weak.upgrade() else { return glib::ControlFlow::Break };
            let w = sc.width();
            if w > 0 && (w < 560) != narrow.get() {
                narrow.set(w < 560);
                p.narrow.set(w < 560);
                p.update_hint();
                p.table_scroll.set_visible(w >= 560);
                p.cards.set_visible(w < 560);
            }
            glib::ControlFlow::Continue
        });
    }
    me.init();
    me.wire();
    CURRENT.with(|c| *c.borrow_mut() = Rc::downgrade(&me));
    // The page owns its state: this handler holds it for as long as the page lives.
    let keep = me.clone();
    page.connect_hidden(move |_| {
        let _ = &keep;
    });
    me.reload(false);
    page.clone()
}

impl ViewPage {
    fn main(&self) -> Option<Rc<Main>> {
        self.main.upgrade()
    }

    fn saved(&self) -> Option<SavedView> {
        let main = self.main()?;
        let id = self.id.borrow().clone();
        main.store.views.borrow().iter().find(|v| v.id == id).cloned()
    }

    fn ty(&self) -> Option<NoteType> {
        let main = self.main()?;
        let q = self.query.borrow();
        main.store.type_by_id(&q.as_ref()?.type_id)
    }

    /// Starts the working copy from what's saved, or from the first type for a new view.
    fn init(&self) {
        let Some(main) = self.main() else { return };
        if *self.id.borrow() == "new" {
            let first = main.store.my_types().into_iter().next().or_else(|| main.store.types.borrow().iter().find(|t| !t.deleted).cloned());
            if let Some(t) = first {
                *self.query.borrow_mut() = Some(ViewQuery { type_id: t.id.clone(), conds: Vec::new(), sort: Vec::new() });
                *self.layout.borrow_mut() = Some(default_layout(&t));
            }
        } else if let Some(v) = self.saved() {
            *self.query.borrow_mut() = Some(v.query.clone());
            *self.layout.borrow_mut() = Some(v.layout.clone());
        }
    }

    fn edited(&self) -> bool {
        let Some(v) = self.saved() else { return false };
        let (q, l) = (self.query.borrow(), self.layout.borrow());
        match (q.as_ref(), l.as_ref()) {
            (Some(q), Some(l)) => json!([q, l]) != json!([v.query, v.layout]),
            _ => false,
        }
    }

    /// Reacts to the store: saved views changing (take them in when nothing here is unsaved), and notes changing.
    fn wire(self: &Rc<Self>) {
        let Some(main) = self.main() else { return };
        let weak = Rc::downgrade(self);
        main.store.on_views(move || {
            let Some(p) = weak.upgrade() else { return false };
            if p.page.upgrade().is_none_or(|pg| pg.root().is_none()) {
                return false;
            }
            if !p.edited() {
                p.init();
                p.chrome();
                p.reload(false);
            }
            true
        });
        let weak = Rc::downgrade(self);
        main.store.on_tree(move || {
            let Some(p) = weak.upgrade() else { return false };
            if p.page.upgrade().is_none_or(|pg| pg.root().is_none()) {
                return false;
            }
            p.reload_soon();
            true
        });
        let weak = Rc::downgrade(self);
        main.store.on_props(move || {
            let Some(p) = weak.upgrade() else { return false };
            if p.page.upgrade().is_none_or(|pg| pg.root().is_none()) {
                return false;
            }
            p.reload_soon();
            true
        });
        let weak = Rc::downgrade(self);
        self.table.connect_activate(move |_, pos| {
            let Some(p) = weak.upgrade() else { return };
            let id = p.model.item(pos).and_downcast::<glib::BoxedAnyObject>().map(|o| o.borrow::<ViewRow>().id.clone());
            if let (Some(id), Some(main)) = (id, p.main()) {
                main.open_note(&id, true);
            }
        });
        let weak = Rc::downgrade(self);
        self.cards.connect_row_activated(move |_, row| {
            let Some(p) = weak.upgrade() else { return };
            let id = p.rows.borrow().get(row.index() as usize).map(|r| r.id.clone());
            if let (Some(id), Some(main)) = (id, p.main()) {
                main.open_note(&id, true);
            }
        });
        let weak = Rc::downgrade(self);
        self.more.connect_clicked(move |_| {
            if let Some(p) = weak.upgrade() {
                p.reload(true);
            }
        });
        let weak = Rc::downgrade(self);
        self.save.connect_clicked(move |_| {
            if let Some(p) = weak.upgrade() {
                p.save_view();
            }
        });
        let weak = Rc::downgrade(self);
        self.save_new.connect_clicked(move |_| {
            if let Some(p) = weak.upgrade() {
                p.ask_name("save-new");
            }
        });
        let weak = Rc::downgrade(self);
        self.new_note.connect_clicked(move |_| {
            if let Some(p) = weak.upgrade() {
                p.make_note();
            }
        });
        self.chrome();
    }

    fn reload_soon(self: &Rc<Self>) {
        let ticket = self.ticket.get();
        let weak = Rc::downgrade(self);
        glib::timeout_add_local_once(std::time::Duration::from_millis(800), move || {
            if let Some(p) = weak.upgrade()
                && p.ticket.get() == ticket
            {
                p.reload(false);
            }
        });
    }

    /// Runs the question; `more` adds the next page to what's shown.
    fn reload(self: &Rc<Self>, more: bool) {
        let Some(q) = self.query.borrow().clone() else {
            self.stack.set_visible_child_name("empty");
            return;
        };
        let Some(main) = self.main() else { return };
        let ticket = self.ticket.get() + 1;
        self.ticket.set(ticket);
        let floor = if self.is_board() { 500 } else { 200 };
        let (offset, limit) = if more { (self.rows.borrow().len() as i64, 200) } else { (0, (self.rows.borrow().len() as i64).clamp(floor, 500)) };
        let me = self.clone();
        glib::spawn_future_local(async move {
            let api = main.store.api.clone();
            let res = bg(async move { api.run_query(&q, limit, offset).await }).await;
            if me.ticket.get() != ticket {
                return;
            }
            match res {
                Ok(run) => {
                    me.stale.set(false);
                    if more {
                        me.rows.borrow_mut().extend(run.rows.clone());
                    } else {
                        *me.rows.borrow_mut() = run.rows.clone();
                    }
                    *me.run.borrow_mut() = Some(run);
                }
                Err(e) if e.is_offline() => me.stale.set(true),
                Err(e) => main.toast(&e.to_string()),
            }
            me.fill();
            me.chrome();
        });
    }

    fn noun(&self, n: i64) -> String {
        let w = self.ty().map_or("note".to_owned(), |t| t.name.to_lowercase());
        if n == 1 { w } else { format!("{w}s") }
    }

    /// The chips, title, count and save bar: everything but the table's rows.
    fn chrome(self: &Rc<Self>) {
        let Some(main) = self.main() else { return };
        let id = self.id.borrow().clone();
        let name = if id == "new" { "New View".to_owned() } else { self.saved().map(|v| v.name).unwrap_or_default() };
        self.title.set_title(&name);
        self.sync_kind();
        if let Some(pg) = self.page.upgrade() {
            pg.set_title(&name);
        }
        self.count.set_label(&match &*self.run.borrow() {
            Some(r) if r.total == r.type_total => format!("{} {}", r.total, self.noun(r.total)),
            Some(r) => format!("{} of {} {}", r.total, r.type_total, self.noun(r.type_total)),
            None => String::new(),
        });
        let ty = self.ty();
        match &ty {
            Some(t) if t.mine => {
                self.new_note.set_visible(true);
                self.new_note.set_tooltip_text(Some(&format!("New {}", t.name)));
                self.new_note.update_property(&[gtk::accessible::Property::Label(&format!("New {}", t.name))]);
            }
            _ => self.new_note.set_visible(false),
        }
        // Chips.
        while let Some(c) = self.chips.first_child() {
            self.chips.remove(&c);
        }
        let Some(q) = self.query.borrow().clone() else {
            self.stack.set_visible_child_name("empty");
            self.empty.set_title("Make a Type First");
            self.empty.set_description(Some("A view lists the notes of one type, like Recipe or Book. Add a type from a note's Type menu."));
            self.save.set_visible(false);
            self.save_new.set_visible(false);
            return;
        };
        let fields = fields_of(ty.as_ref());
        let weak = Rc::downgrade(self);

        // Type is …
        let types: Vec<NoteType> = main.store.types.borrow().iter().filter(|t| !t.deleted).cloned().collect();
        let type_items: Vec<(String, bool, Box<dyn Fn()>)> = types
            .iter()
            .map(|t| {
                let (weak, tid) = (weak.clone(), t.id.clone());
                let label = if t.mine { t.name.clone() } else { format!("{} ({})", t.name, t.owner) };
                (label, t.id == q.type_id, Box::new(move || weak.upgrade().iter().for_each(|p| p.change_type(&tid))) as Box<dyn Fn()>)
            })
            .collect();
        let type_btn = menu_chip("Type is", Some(ty.as_ref().map_or("gone", |t| t.name.as_str())), ty.as_ref().map(|t| type_icon(&t.icon)), type_items);
        self.chips.append(&type_btn);

        // Conditions.
        for (i, c) in q.conds.iter().enumerate() {
            let Some(f) = fields.iter().find(|f| f.id == c.field) else { continue };
            let (head, value) = self.cond_parts(f, c);
            let chip = gtk::Box::builder().css_classes(["view-chip", "linked-chip"]).halign(gtk::Align::Start).build();
            let main_btn = gtk::Button::builder().css_classes(["flat", "chip-main"]).build();
            main_btn.set_child(Some(&gtk::Label::builder().use_markup(true).label(chip_markup(&head, value.as_deref())).build()));
            main_btn.update_property(&[gtk::accessible::Property::Label(&format!("Change {} condition", f.name))]);
            let (w2, f2) = (weak.clone(), f.clone());
            main_btn.connect_clicked(move |_| {
                if let Some(p) = w2.upgrade() {
                    p.edit_cond(Some(i), &f2);
                }
            });
            let x = gtk::Button::builder().icon_name("window-close-symbolic").css_classes(["flat", "circular", "chip-x"]).tooltip_text("Remove").build();
            x.update_property(&[gtk::accessible::Property::Label(&format!("Remove {} condition", f.name))]);
            let w3 = weak.clone();
            x.connect_clicked(move |_| {
                if let Some(p) = w3.upgrade() {
                    if let Some(q) = p.query.borrow_mut().as_mut() {
                        q.conds.remove(i);
                    }
                    p.changed();
                }
            });
            chip.append(&main_btn);
            chip.append(&x);
            self.chips.append(&chip);
        }

        // + Filter
        let add_items: Vec<(String, bool, Box<dyn Fn()>)> = fields
            .iter()
            .map(|f| {
                let (w, f2) = (weak.clone(), f.clone());
                (f.name.clone(), false, Box::new(move || w.upgrade().iter().for_each(|p| p.edit_cond(None, &f2))) as Box<dyn Fn()>)
            })
            .collect();
        let add = menu_chip("Filter", None, Some("list-add-symbolic"), add_items);
        add.add_css_class("add-chip");
        self.chips.append(&add);

        if let Some(chip) = self.group_chip() {
            self.chips.append(&chip);
        }

        // Sort
        let cur = q.sort.first();
        let label = cur
            .and_then(|s| fields.iter().find(|f| f.id == s.field).map(|f| (f, s)))
            .and_then(|(f, s)| sort_words(&f.kind).map(|w| format!("{}, {}", f.name, if s.dir == "asc" { w.0 } else { w.1 })))
            .unwrap_or_else(|| "Newest edit first".into());
        let mut sort_items: Vec<(String, bool, Box<dyn Fn()>)> = Vec::new();
        {
            let w = weak.clone();
            sort_items.push(("Newest edit first".into(), q.sort.is_empty(), Box::new(move || w.upgrade().iter().for_each(|p| p.set_sort(None))) as Box<dyn Fn()>));
        }
        for f in fields.iter().filter(|f| sort_words(&f.kind).is_some()) {
            let words = sort_words(&f.kind).expect("sortable");
            for (dir, w) in [("asc", words.0), ("desc", words.1)] {
                let (wk, fid) = (weak.clone(), f.id.clone());
                let on = cur.is_some_and(|s| s.field == f.id && s.dir == dir);
                sort_items.push((format!("{}: {}", f.name, w), on, Box::new(move || wk.upgrade().iter().for_each(|p| p.set_sort(Some((fid.clone(), dir))))) as Box<dyn Fn()>));
            }
        }
        let sort = menu_chip("Sort:", Some(&label), None, sort_items);
        self.chips.append(&sort);

        // FlowBox spreads a line's spare room over its chips; keep each at its own width.
        let mut ch = self.chips.first_child();
        while let Some(w) = ch {
            w.set_halign(gtk::Align::Start);
            w.set_hexpand(false);
            if let Some(inner) = w.first_child() {
                inner.set_hexpand(false);
            }
            ch = w.next_sibling();
        }

        // State bar.
        let (saved, edited) = (self.saved().is_some(), self.edited());
        if id == "new" {
            self.state.set_label("Not saved yet");
            self.state.set_visible(true);
            self.bar.set_visible(true);
            self.save.set_visible(true);
            self.save_new.set_visible(false);
        } else if edited {
            self.state.set_label("Edited");
            self.state.set_visible(true);
            self.bar.set_visible(true);
            self.save.set_visible(true);
            self.save_new.set_visible(true);
        } else {
            // A saved view that hasn't changed needs no bar; only the offline note shows.
            let note = self.stale.get() && saved;
            self.state.set_label(if note { "Offline, showing the last result" } else { "" });
            self.state.set_visible(note);
            self.bar.set_visible(note);
            self.save.set_visible(false);
            self.save_new.set_visible(false);
        }
    }

    fn cond_parts(&self, f: &Field, c: &ViewCond) -> (String, Option<String>) {
        let head = format!("{} {}", f.name, word(&c.op));
        if !needs_value(&c.op) {
            return (head, None);
        }
        let v = c.value.clone().unwrap_or(Value::Null);
        let text = match f.kind.as_str() {
            "number" => v.as_f64().map_or_else(|| v.to_string(), |n| f.prop.as_ref().map_or_else(|| super::props::format_number(n), |p| show_number(n, p))),
            "rating" => {
                let n = v.as_f64().unwrap_or(0.0);
                format!("{} {}", super::props::format_number(n), if n == 1.0 { "star" } else { "stars" })
            }
            "date" | "updated" => relative_date(v.as_str().unwrap_or("")),
            "choice" => {
                let ids: Vec<String> = match &v {
                    Value::Array(a) => a.iter().filter_map(|x| x.as_str().map(str::to_owned)).collect(),
                    Value::String(s) => vec![s.clone()],
                    _ => Vec::new(),
                };
                ids.iter()
                    .map(|o| f.prop.as_ref().and_then(|p| p.options.as_ref()).and_then(|os| os.iter().find(|x| &x.id == o)).map_or("Unknown".to_owned(), |x| x.label.clone()))
                    .collect::<Vec<_>>()
                    .join(" or ")
            }
            "tag" => format!("#{}", v.as_str().unwrap_or("")),
            "notebook" => self
                .main()
                .and_then(|m| m.store.tree.borrow().notebooks.iter().find(|n| Some(n.id.as_str()) == v.as_str()).map(|n| n.name.clone()))
                .unwrap_or_else(|| "a notebook".into()),
            "pinned" => if v == json!(true) { "pinned".into() } else { "not pinned".into() },
            _ => v.as_str().map_or_else(|| v.to_string(), str::to_owned),
        };
        (head, Some(text))
    }

    /// The question or columns changed here: show it, run it.
    fn changed(self: &Rc<Self>) {
        self.chrome();
        self.reload(false);
    }

    fn change_type(self: &Rc<Self>, tid: &str) {
        let Some(main) = self.main() else { return };
        let Some(ty) = main.store.type_by_id(tid) else { return };
        let ids: Vec<String> = ty.properties.iter().map(|p| p.id.clone()).collect();
        let ok = |f: &str| BUILTIN.iter().any(|(b, _, _)| *b == f) || ids.iter().any(|i| i == f.strip_suffix(".end").unwrap_or(f));
        {
            let mut q = self.query.borrow_mut();
            let Some(q) = q.as_mut() else { return };
            if q.type_id == tid {
                return;
            }
            q.type_id = tid.to_owned();
            q.conds.retain(|c| ok(&c.field));
            q.sort.retain(|s| ok(&s.field));
        }
        *self.layout.borrow_mut() = Some(default_layout(&ty));
        self.fill_columns();
        self.changed();
    }

    fn set_sort(self: &Rc<Self>, to: Option<(String, &str)>) {
        if let Some(q) = self.query.borrow_mut().as_mut() {
            q.sort = to.map(|(field, dir)| vec![ViewSort { field, dir: dir.into() }]).unwrap_or_default();
        }
        self.changed();
    }

    // ---- the condition editor ------------------------------------------------------------------

    fn edit_cond(self: &Rc<Self>, at: Option<usize>, f: &Field) {
        let Some(main) = self.main() else { return };
        let existing = at.and_then(|i| self.query.borrow().as_ref().and_then(|q| q.conds.get(i).cloned()));
        let allowed = ops(&f.kind);
        let op0 = existing.as_ref().map(|c| c.op.as_str()).filter(|o| allowed.contains(o)).unwrap_or(allowed[0]);
        let dialog = adw::AlertDialog::new(Some(&format!("{} condition", f.name)), None);
        dialog.add_responses(&[("cancel", "Cancel"), ("ok", if at.is_some() { "Done" } else { "Add" })]);
        dialog.set_response_appearance("ok", adw::ResponseAppearance::Suggested);
        dialog.set_default_response(Some("ok"));
        dialog.set_close_response("cancel");
        let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(8).build();
        let words: Vec<&str> = allowed.iter().map(|o| word(o)).collect();
        let op_drop = gtk::DropDown::from_strings(&words);
        op_drop.set_selected(allowed.iter().position(|o| *o == op0).unwrap_or(0) as u32);
        col.append(&op_drop);

        // The value: a dropdown for choices, notebooks and pinned; an entry for the rest.
        let entry = gtk::Entry::builder().activates_default(true).build();
        let no_strings: [&str; 0] = [];
        let value_drop = gtk::DropDown::from_strings(&no_strings);
        let mut value_ids: Vec<Value> = Vec::new();
        let cur = existing.as_ref().and_then(|c| c.value.clone());
        match f.kind.as_str() {
            "choice" => {
                let opts = f.prop.as_ref().and_then(|p| p.options.clone()).unwrap_or_default();
                let labels: Vec<&str> = opts.iter().map(|o| o.label.as_str()).collect();
                value_drop.set_model(Some(&gtk::StringList::new(&labels)));
                value_ids = opts.iter().map(|o| json!(o.id)).collect();
                let first = match &cur {
                    Some(Value::Array(a)) => a.first().cloned(),
                    other => other.clone(),
                };
                if let Some(i) = first.and_then(|v| value_ids.iter().position(|x| *x == v)) {
                    value_drop.set_selected(i as u32);
                }
            }
            "notebook" => {
                let nbs: Vec<_> = main.store.tree.borrow().notebooks.iter().filter(|n| n.role == crate::api::Role::Owner).cloned().collect();
                let labels: Vec<&str> = nbs.iter().map(|n| n.name.as_str()).collect();
                value_drop.set_model(Some(&gtk::StringList::new(&labels)));
                value_ids = nbs.iter().map(|n| json!(n.id)).collect();
                if let Some(i) = cur.as_ref().and_then(|v| value_ids.iter().position(|x| x == v)) {
                    value_drop.set_selected(i as u32);
                }
            }
            "pinned" => {
                value_drop.set_model(Some(&gtk::StringList::new(&["Pinned", "Not pinned"])));
                value_ids = vec![json!(true), json!(false)];
                if cur == Some(json!(false)) {
                    value_drop.set_selected(1);
                }
            }
            "date" | "updated" => {
                entry.set_placeholder_text(Some("2026-12-31, today, or today-7"));
                if let Some(v) = cur.as_ref().and_then(Value::as_str) {
                    entry.set_text(v);
                }
            }
            _ => {
                if let Some(v) = &cur {
                    entry.set_text(&v.as_str().map_or_else(|| v.to_string(), str::to_owned));
                }
            }
        }
        let dropdown_value = matches!(f.kind.as_str(), "choice" | "notebook" | "pinned");
        if dropdown_value {
            col.append(&value_drop);
        } else {
            col.append(&entry);
        }
        let show_value = {
            let (entry, value_drop) = (entry.clone(), value_drop.clone());
            let allowed: Vec<&'static str> = allowed.to_vec();
            move |op_drop: &gtk::DropDown| {
                let v = needs_value(allowed[op_drop.selected() as usize]);
                entry.set_visible(v);
                value_drop.set_visible(v);
            }
        };
        show_value(&op_drop);
        op_drop.connect_selected_notify(show_value);
        dialog.set_extra_child(Some(&col));

        let (me, f, allowed2) = (self.clone(), f.clone(), allowed.to_vec());
        dialog.connect_response(None, move |_, r| {
            if r != "ok" {
                return;
            }
            let op = allowed2[op_drop.selected() as usize].to_owned();
            let mut cond = ViewCond { field: f.id.clone(), op: op.clone(), value: None };
            if needs_value(&op) {
                let text = entry.text().trim().to_owned();
                let value = match f.kind.as_str() {
                    "choice" | "notebook" | "pinned" => value_ids.get(value_drop.selected() as usize).cloned(),
                    "number" | "rating" => text.replace(',', "").parse::<f64>().ok().map(|n| if n.fract() == 0.0 { json!(n as i64) } else { json!(n) }),
                    "date" | "updated" => {
                        let rel = text.strip_prefix("today").is_some_and(|r| r.is_empty() || (r.len() > 1 && (r.starts_with('+') || r.starts_with('-')) && r[1..].chars().all(|c| c.is_ascii_digit())));
                        if rel { Some(json!(text)) } else { parse_date(&text).map(|d| json!(d)) }
                    }
                    "tag" => Some(json!(text.trim_start_matches('#').to_lowercase())).filter(|_| !text.is_empty()),
                    _ => Some(json!(text)).filter(|_| !text.is_empty()),
                };
                let Some(value) = value else {
                    if let Some(main) = me.main() {
                        main.toast(match f.kind.as_str() {
                            "date" | "updated" => "Use a date like 2026-12-31, or today",
                            "number" | "rating" => "Give the condition a number",
                            _ => "Give the condition a value",
                        });
                    }
                    return;
                };
                cond.value = Some(value);
            }
            if let Some(q) = me.query.borrow_mut().as_mut() {
                match at {
                    Some(i) if i < q.conds.len() => q.conds[i] = cond,
                    _ => q.conds.push(cond),
                }
            }
            me.changed();
        });
        dialog.present(Some(&main.window));
    }

    // ---- columns -------------------------------------------------------------------------------

    fn all_columns(&self) -> Vec<(String, String)> {
        let mut v: Vec<(String, String)> = self.ty().map(|t| t.properties.iter().map(|p| (p.id.clone(), p.name.clone())).collect()).unwrap_or_default();
        v.extend([("tags".into(), "Tags".into()), ("notebook".into(), "Notebook".into()), ("updated".into(), "Edited".into())]);
        v
    }

    fn pick_columns(self: &Rc<Self>) {
        let Some(main) = self.main() else { return };
        let dialog = adw::AlertDialog::new(Some("Columns"), Some("Choose what the table shows, up to 12."));
        dialog.add_response("done", "Done");
        dialog.set_close_response("done");
        let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(4).build();
        for (id, name) in self.all_columns() {
            let on = self.layout.borrow().as_ref().is_some_and(|l| l.columns.contains(&id));
            let check = gtk::CheckButton::builder().label(&name).active(on).build();
            let weak = Rc::downgrade(self);
            check.connect_toggled(move |c| {
                let Some(p) = weak.upgrade() else { return };
                let all: Vec<String> = p.all_columns().into_iter().map(|(i, _)| i).collect();
                {
                    let mut l = p.layout.borrow_mut();
                    let Some(l) = l.as_mut() else { return };
                    if c.is_active() && l.columns.len() >= 12 {
                        c.set_active(false);
                        return;
                    }
                    l.columns = all.into_iter().filter(|x| if *x == id { c.is_active() } else { l.columns.contains(x) }).collect();
                }
                p.fill_columns();
                p.chrome();
                p.fill();
            });
            col.append(&check);
        }
        dialog.set_extra_child(Some(&col));
        dialog.present(Some(&main.window));
    }

    /// Rebuilds the table's columns from the layout.
    fn fill_columns(self: &Rc<Self>) {
        let cols = self.table.columns();
        while let Some(c) = cols.item(0).and_downcast::<gtk::ColumnViewColumn>() {
            self.table.remove_column(&c);
        }
        let ty = self.ty();
        let make = |id: &str, title: &str, expand: bool, right: bool| {
            let factory = gtk::SignalListItemFactory::new();
            let right_aligned = right;
            // Only titles are cut short; the other columns keep their width and the table scrolls sideways.
            let is_title = id == "title";
            factory.connect_setup(move |_, item| {
                let Some(item) = item.downcast_ref::<gtk::ListItem>() else { return };
                let l = gtk::Label::builder().xalign(if right_aligned { 1.0 } else { 0.0 }).ellipsize(if is_title { gtk::pango::EllipsizeMode::End } else { gtk::pango::EllipsizeMode::None }).max_width_chars(if is_title { 36 } else { -1 }).margin_top(8).margin_bottom(8).margin_start(10).margin_end(10).build();
                item.set_child(Some(&l));
            });
            let (id2, ty2) = (id.to_owned(), ty.clone());
            let weak = Rc::downgrade(self);
            factory.connect_bind(move |_, item| {
                let Some(item) = item.downcast_ref::<gtk::ListItem>() else { return };
                let (Some(l), Some(obj)) = (item.child().and_downcast::<gtk::Label>(), item.item().and_downcast::<glib::BoxedAnyObject>()) else { return };
                let row = obj.borrow::<ViewRow>();
                let links = weak.upgrade().and_then(|p| p.run.borrow().as_ref().map(|r| r.links.clone())).unwrap_or_default();
                let nb = weak.upgrade().and_then(|p| p.main()).map(|m| super::sidebar::path_of(&m.store.tree.borrow(), row.notebook_id.clone())).unwrap_or_default();
                let (text, class) = cell(&row, &id2, ty2.as_ref(), &links, &nb);
                l.set_label(&text);
                for c in ["dim-label", "title-cell", "stars-cell", "status-pill", "pill-plain", "pill-accent", "pill-strong"] {
                    l.remove_css_class(c);
                }
                let pill = class.is_some_and(|c| c.starts_with("pill-"));
                l.set_halign(if pill { gtk::Align::Start } else { gtk::Align::Fill });
                if pill {
                    l.add_css_class("status-pill");
                }
                if let Some(c) = class {
                    l.add_css_class(c);
                }
            });
            let col = gtk::ColumnViewColumn::new(Some(title), Some(factory));
            col.set_expand(expand);
            if expand {
                col.set_fixed_width(220);
            }
            col.set_resizable(true);
            col
        };
        self.table.append_column(&make("title", "Title", true, false));
        let layout = self.layout.borrow().clone();
        for cid in layout.map(|l| l.columns).unwrap_or_default() {
            let Some((id, name)) = self.all_columns().into_iter().find(|(i, _)| *i == cid) else { continue };
            let numeric = ty.as_ref().and_then(|t| t.properties.iter().find(|p| p.id == id)).is_some_and(|p| p.kind == "number");
            self.table.append_column(&make(&id, &name, false, numeric));
        }
    }

    /// Puts the result in the table.
    fn fill(self: &Rc<Self>) {
        self.fill_columns_if_empty();
        self.model.remove_all();
        let run = self.run.borrow().clone();
        let Some(run) = run else {
            self.stack.set_visible_child_name(if self.stale.get() { "empty" } else { "loading" });
            return;
        };
        if run.total == 0 {
            self.empty.set_title("No Notes Match");
            self.empty.set_description(Some(&if run.type_total == 0 { format!("You have no {} notes yet.", self.ty().map_or(String::new(), |t| t.name.to_lowercase())) } else { String::new() }));
            self.stack.set_visible_child_name("empty");
            return;
        }
        // A Tags column with no tags in any row is a blank strip.
        let any_tags = self.rows.borrow().iter().any(|r| !r.tags.is_empty());
        let hidden = !any_tags;
        for c in self.table.columns().iter::<gtk::ColumnViewColumn>().flatten() {
            if c.title().as_deref() == Some("Tags") {
                c.set_visible(!hidden);
            }
        }
        if self.is_board() {
            self.fill_board();
            return;
        }
        self.cards.remove_all();
        for r in self.rows.borrow().iter() {
            self.model.append(&glib::BoxedAnyObject::new(r.clone()));
            self.cards.append(&self.card(r, any_tags));
        }
        self.more.set_visible(run.total > self.rows.borrow().len() as i64);
        self.stack.set_visible_child_name("table");
    }

    /// One row as a card for a narrow pane: the title, a dim line of plain values, then pills and stars, with only numbers labelled.
    fn card(&self, r: &ViewRow, any_tags: bool) -> gtk::ListBoxRow {
        let ty = self.ty();
        let links = self.run.borrow().as_ref().map(|x| x.links.clone()).unwrap_or_default();
        let nb = self.main().map(|m| super::sidebar::path_of(&m.store.tree.borrow(), r.notebook_id.clone())).unwrap_or_default();
        let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(4).margin_top(12).margin_bottom(12).margin_start(14).margin_end(14).build();
        let title = if r.title.trim().is_empty() { "New Note".to_owned() } else { r.title.clone() };
        col.append(&gtk::Label::builder().label(&title).xalign(0.0).wrap(true).css_classes(["heading"]).build());
        let mut meta: Vec<String> = Vec::new();
        let pills = gtk::FlowBox::builder().selection_mode(gtk::SelectionMode::None).column_spacing(6).row_spacing(6).max_children_per_line(30).halign(gtk::Align::Start).build();
        let pill_count = Cell::new(0);
        let add_pill = |text: &str, class: &str| {
            let l = gtk::Label::builder().label(text).css_classes(["status-pill", class]).halign(gtk::Align::Start).build();
            pills.append(&l);
            if let Some(p) = l.parent() {
                p.set_halign(gtk::Align::Start);
            }
            pill_count.set(pill_count.get() + 1);
        };
        let layout = self.layout.borrow().clone();
        for cid in layout.map(|l| l.columns).unwrap_or_default() {
            if cid == "tags" && !any_tags {
                continue;
            }
            let (text, class) = cell(r, &cid, ty.as_ref(), &links, &nb);
            if cid == "tags" {
                for t in &r.tags {
                    add_pill(&format!("#{t}"), "pill-plain");
                }
                continue;
            }
            if text.is_empty() {
                continue;
            }
            let kind = ty.as_ref().and_then(|t| t.properties.iter().find(|p| p.id == cid)).map(|p| p.kind.as_str());
            match (kind, class) {
                (_, Some(c)) if c.starts_with("pill-") => add_pill(&text, c),
                (Some("rating"), _) => {
                    // Bare stars, like the web.
                    let l = gtk::Label::builder().label(&text).css_classes(["stars-cell"]).halign(gtk::Align::Start).build();
                    pills.append(&l);
                    if let Some(p) = l.parent() {
                        p.set_halign(gtk::Align::Start);
                    }
                    pill_count.set(pill_count.get() + 1);
                }
                (Some("number"), _) => {
                    let name = self.all_columns().into_iter().find(|(i, _)| *i == cid).map(|(_, n)| n).unwrap_or_default();
                    meta.push(format!("\u{1}{name} {text}"));
                }
                _ => meta.push(text),
            }
        }
        let plain: Vec<&String> = meta.iter().filter(|m| !m.starts_with('\u{1}')).collect();
        let nums: Vec<String> = meta.iter().filter_map(|m| m.strip_prefix('\u{1}').map(str::to_owned)).collect();
        let line: Vec<String> = plain.iter().map(|s| s.to_string()).chain(nums).collect();
        if !line.is_empty() {
            col.append(&gtk::Label::builder().label(line.join(" · ")).xalign(0.0).wrap(true).css_classes(["dim-label"]).build());
        }
        if pill_count.get() > 0 {
            col.append(&pills);
        }
        let row = gtk::ListBoxRow::builder().activatable(true).child(&col).build();
        row.update_property(&[gtk::accessible::Property::Label(&title)]);
        row
    }

    fn fill_columns_if_empty(self: &Rc<Self>) {
        if self.table.columns().n_items() == 0 {
            self.fill_columns();
        }
    }

    // ---- saving and the view menu --------------------------------------------------------------

    fn save_view(self: &Rc<Self>) {
        if self.saved().is_none() {
            return self.ask_name("save-new");
        }
        let (Some(main), Some(q), Some(l)) = (self.main(), self.query.borrow().clone(), self.layout.borrow().clone()) else { return };
        let id = self.id.borrow().clone();
        let me = self.clone();
        glib::spawn_future_local(async move {
            let api = main.store.api.clone();
            let patch = json!({ "query": q, "layout": l });
            match bg(async move { api.update_view(&id, patch).await }).await {
                Ok(_) => {
                    main.store.refresh_views();
                    main.toast("View saved");
                    me.chrome();
                }
                Err(e) => main.toast(&e.to_string()),
            }
        });
    }

    /// Asks for a name: `save-new` for a new view or a copy, `rename` for this one.
    fn ask_name(self: &Rc<Self>, kind: &'static str) {
        let Some(main) = self.main() else { return };
        let dialog = adw::AlertDialog::new(Some(if kind == "rename" { "Rename View" } else { "Name This View" }), None);
        dialog.add_responses(&[("cancel", "Cancel"), ("ok", if kind == "rename" { "Rename" } else { "Save" })]);
        dialog.set_response_appearance("ok", adw::ResponseAppearance::Suggested);
        dialog.set_default_response(Some("ok"));
        dialog.set_close_response("cancel");
        let name = gtk::Entry::builder().activates_default(true).max_length(100).build();
        if let Some(v) = self.saved() {
            name.set_text(&if kind == "rename" { v.name } else { format!("{} copy", v.name) });
        }
        dialog.set_extra_child(Some(&name));
        let me = self.clone();
        dialog.connect_response(None, move |_, r| {
            let nm = name.text().trim().to_owned();
            if r != "ok" || nm.is_empty() {
                return;
            }
            me.submit_name(kind, nm);
        });
        dialog.present(Some(&main.window));
    }

    pub(super) fn submit_name(self: &Rc<Self>, kind: &'static str, nm: String) {
        let (Some(main), Some(q), Some(l)) = (self.main(), self.query.borrow().clone(), self.layout.borrow().clone()) else { return };
        let id = self.id.borrow().clone();
        glib::spawn_future_local(async move {
            let api = main.store.api.clone();
            if kind == "rename" {
                let nm2 = nm.clone();
                match bg(async move { api.update_view(&id, json!({ "name": nm2 })).await }).await {
                    Ok(_) => main.store.refresh_views(),
                    Err(e) => main.toast(&e.to_string()),
                }
                return;
            }
            match bg(async move { api.create_view(&nm, &q, &l).await }).await {
                Ok(v) => {
                    // Make sure the sidebar and this page know it before the page for it opens.
                    let api = main.store.api.clone();
                    if let Ok(list) = bg(async move { api.views().await }).await {
                        *main.store.views.borrow_mut() = list;
                    }
                    main.store.refresh_views();
                    main.toast("View saved");
                    main.show_place(Place::View(v.id.clone()));
                }
                Err(e) => main.toast(&e.to_string()),
            }
        });
    }

    fn confirm_delete(self: &Rc<Self>) {
        let (Some(main), Some(v)) = (self.main(), self.saved()) else { return };
        let dialog = adw::AlertDialog::new(Some(&format!("Delete “{}”?", v.name)), Some("The notes in it aren't touched."));
        dialog.add_responses(&[("cancel", "Cancel"), ("delete", "Delete View")]);
        dialog.set_response_appearance("delete", adw::ResponseAppearance::Destructive);
        dialog.set_close_response("cancel");
        let m2 = main.clone();
        dialog.connect_response(None, move |_, r| {
            if r != "delete" {
                return;
            }
            let (main, id, vid) = (m2.clone(), v.id.clone(), v.id.clone());
            glib::spawn_future_local(async move {
                let api = main.store.api.clone();
                match bg(async move { api.delete_view(&id).await }).await {
                    Ok(()) => {
                        main.store.views.borrow_mut().retain(|x| x.id != vid);
                        main.store.refresh_views();
                        main.show_place(Place::Nothing);
                    }
                    Err(e) => main.toast(&e.to_string()),
                }
            });
        });
        dialog.present(Some(&main.window));
    }

    /// Where a note made from this view goes: its notebook condition, else the one notebook that starts notes with this type.
    fn home_notebook(&self, q: &ViewQuery, main: &Main) -> Option<String> {
        let cond = q.conds.iter().find(|c| c.field == "notebook").and_then(|c| c.value.as_ref().and_then(Value::as_str).map(str::to_owned));
        let own: Vec<String> = main.store.tree.borrow().notebooks.iter().filter(|n| n.role == crate::api::Role::Owner && n.default_type_id.as_deref() == Some(q.type_id.as_str())).map(|n| n.id.clone()).collect();
        cond.or_else(|| (own.len() == 1).then(|| own[0].clone()))
    }

    /// "New Book": a note of this type, in the view's notebook condition, else the one notebook that starts notes with this type, else the top.
    fn make_note(self: &Rc<Self>) {
        let (Some(main), Some(q)) = (self.main(), self.query.borrow().clone()) else { return };
        let notebook = self.home_notebook(&q, &main);
        glib::spawn_future_local(async move {
            if let Some(id) = main.store.create_note(notebook).await {
                main.store.start_typed(&id, &q.type_id);
                main.open_note(&id, true);
            }
        });
    }

    // ---- what the test driver reads -------------------------------------------------------------

    fn dump(&self) -> Value {
        let heads: Vec<String> = self.table.columns().iter::<gtk::ColumnViewColumn>().flatten().filter(|c| c.is_visible()).filter_map(|c| c.title().map(|t| t.to_string())).collect();
        let ty = self.ty();
        let links = self.run.borrow().as_ref().map(|r| r.links.clone()).unwrap_or_default();
        let ids: Vec<String> = self.table.columns().iter::<gtk::ColumnViewColumn>().flatten().filter(|c| c.is_visible()).map(|c| c.title().map(|t| t.to_string()).unwrap_or_default()).collect();
        let nbp = |r: &ViewRow| self.main().map(|m| super::sidebar::path_of(&m.store.tree.borrow(), r.notebook_id.clone())).unwrap_or_default();
        let rows: Vec<Vec<String>> = self
            .rows
            .borrow()
            .iter()
            .map(|r| {
                let layout = self.layout.borrow().clone();
                let mut cells = vec![r.title.clone()];
                for cid in layout.map(|l| l.columns).unwrap_or_default() {
                    if cid == "tags" && ids.iter().all(|h| h != "Tags") {
                        continue;
                    }
                    cells.push(cell(r, &cid, ty.as_ref(), &links, &nbp(r)).0);
                }
                cells
            })
            .collect();
        let mut chips = Vec::new();
        let mut c = self.chips.first_child();
        while let Some(w) = c {
            chips.push(chip_text(&w));
            c = w.next_sibling();
        }
        json!({
            "title": self.title.title().to_string(),
            "count": self.count.label().to_string(),
            "chips": chips,
            "state": if self.bar.is_visible() { self.state.label().to_string() } else { "Saved".to_owned() },
            "save_shown": self.save.is_visible(),
            "heads": heads,
            "rows": rows,
            "shown": self.stack.visible_child_name().map(|s| s.to_string()),
            "kind": self.layout.borrow().as_ref().map(|l| l.kind.clone()),
            "board": self.dump_board(),
            "new_label": self.new_note.is_visible().then(|| self.new_note.tooltip_text().map(|l| l.to_string())),
        })
    }
}

/// The words on a chip, whatever it's made of.
fn chip_text(w: &gtk::Widget) -> String {
    fn walk(w: &gtk::Widget, out: &mut Vec<String>) {
        if let Some(l) = w.downcast_ref::<gtk::Label>() {
            out.push(l.text().to_string());
            return;
        }
        if let Some(b) = w.downcast_ref::<gtk::Button>() {
            if let Some(t) = b.label() {
                out.push(t.to_string());
                return;
            }
        }
        let mut c = w.first_child();
        while let Some(x) = c {
            walk(&x, out);
            c = x.next_sibling();
        }
    }
    let mut out = Vec::new();
    // A FlowBoxChild wraps the chip.
    walk(w, &mut out);
    out.join(" ")
}

/// A cell's text, and a class for how to draw it.
fn cell(r: &ViewRow, col: &str, ty: Option<&NoteType>, links: &std::collections::BTreeMap<String, String>, nb: &str) -> (String, Option<&'static str>) {
    match col {
        "title" => (if r.title.trim().is_empty() { "New Note".into() } else { r.title.clone() }, Some("title-cell")),
        "tags" => (r.tags.iter().map(|t| format!("#{t}")).collect::<Vec<_>>().join(" "), None),
        "notebook" => (nb.to_owned(), Some("dim-label")),
        "updated" => (super::lists::when(r.updated_at), Some("dim-label")),
        id => {
            let (Some(p), Some(v)) = (ty.and_then(|t| t.properties.iter().find(|p| p.id == id)), r.props.get(id)) else { return (String::new(), None) };
            match p.kind.as_str() {
                "number" => (v.as_f64().map(|n| show_number(n, p)).unwrap_or_default(), None),
                "rating" => (v.as_f64().map(stars).unwrap_or_default(), Some("stars-cell")),
                "date" => (v.as_str().map(short_date).unwrap_or_default(), None),
                "daterange" => {
                    let end = |k: &str| v.get(k).and_then(Value::as_str).filter(|s| !s.is_empty()).map(str::to_owned);
                    let year = glib::DateTime::now_local().map(|d| d.year()).unwrap_or(0);
                    (super::props::range_text(end("start").as_deref(), end("end").as_deref(), year).unwrap_or_default(), None)
                }
                "choice" => match p.options.as_ref().and_then(|os| os.iter().find(|o| Some(o.id.as_str()) == v.as_str())) {
                    Some(o) => (o.label.clone(), Some(match o.style.as_str() { "accent" => "pill-accent", "strong" => "pill-strong", _ => "pill-plain" })),
                    None => (String::new(), None),
                },
                "link" => {
                    let ids: Vec<&Value> = match v {
                        Value::Array(a) => a.iter().collect(),
                        other => vec![other],
                    };
                    (ids.iter().filter_map(|x| x.as_str().and_then(|s| links.get(s))).cloned().collect::<Vec<_>>().join(", "), None)
                }
                _ => (v.as_str().map_or_else(|| v.to_string(), str::to_owned), None),
            }
        }
    }
}

/// A chip's words as Pango markup: the sentence plain, the value in bold, like the web.
fn chip_markup(head: &str, value: Option<&str>) -> String {
    let esc = |t: &str| glib::markup_escape_text(t).to_string();
    match value {
        Some(v) => format!("{} <b>{}</b>", esc(head), esc(v)),
        None => esc(head),
    }
}

/// A menu button that looks like a chip, its popover a plain list. Each item: label, checked, action.
fn menu_chip(head: &str, value: Option<&str>, icon: Option<&str>, items: Vec<(String, bool, Box<dyn Fn()>)>) -> gtk::MenuButton {
    let inner = gtk::Box::builder().spacing(6).build();
    if let Some(i) = icon {
        inner.append(&gtk::Image::from_icon_name(i));
    }
    inner.append(&gtk::Label::builder().use_markup(true).label(chip_markup(head, value)).build());
    let btn = gtk::MenuButton::builder().child(&inner).css_classes(["view-chip", "flat"]).halign(gtk::Align::Start).build();
    btn.update_property(&[gtk::accessible::Property::Label(&format!("{head} {}", value.unwrap_or("")).trim().to_owned())]);
    let pop = gtk::Popover::new();
    let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).build();
    for (text, on, act) in items {
        let row = gtk::Button::builder().css_classes(["flat"]).build();
        let line = gtk::Box::builder().spacing(8).build();
        line.append(&gtk::Label::builder().label(&text).xalign(0.0).hexpand(true).build());
        if on {
            line.append(&gtk::Image::from_icon_name("object-select-symbolic"));
        }
        row.set_child(Some(&line));
        let p = pop.clone();
        row.connect_clicked(move |_| {
            p.popdown();
            act();
        });
        col.append(&row);
    }
    let scroll = gtk::ScrolledWindow::builder().child(&col).propagate_natural_height(true).max_content_height(360).hscrollbar_policy(gtk::PolicyType::Never).build();
    pop.set_child(Some(&scroll));
    btn.set_popover(Some(&pop));
    btn
}

fn view_menu(p: &Rc<ViewPage>) -> gtk::MenuButton {
    let btn = gtk::MenuButton::builder().icon_name("view-more-symbolic").tooltip_text("View menu").build();
    btn.update_property(&[gtk::accessible::Property::Label("View menu")]);
    let pop = gtk::Popover::new();
    let col = gtk::Box::builder().orientation(gtk::Orientation::Vertical).build();
    let item = |label: &str, destructive: bool, f: Box<dyn Fn(&Rc<ViewPage>)>| {
        let b = gtk::Button::builder().label(label).css_classes(["flat"]).build();
        if destructive {
            b.add_css_class("destructive-action");
        }
        if let Some(l) = b.child().and_downcast::<gtk::Label>() {
            l.set_xalign(0.0);
        }
        let (weak, pop) = (Rc::downgrade(p), pop.clone());
        b.connect_clicked(move |_| {
            pop.popdown();
            if let Some(p) = weak.upgrade() {
                f(&p);
            }
        });
        b
    };
    col.append(&item("Rename", false, Box::new(|p| if p.saved().is_some() { p.ask_name("rename") })));
    col.append(&item("Columns…", false, Box::new(|p| p.pick_columns())));
    col.append(&item("Delete View", true, Box::new(|p| p.confirm_delete())));
    pop.set_child(Some(&col));
    btn.set_popover(Some(&pop));
    btn
}

// ---- the test driver's handles --------------------------------------------------------------------

pub fn current() -> Option<Rc<ViewPage>> {
    CURRENT.with(|c| c.borrow().upgrade())
}

pub fn dump() -> Value {
    current().map_or(Value::Null, |p| p.dump())
}

/// Driver commands: `view-filter <field> <op> <value>`, `view-sort <field> <asc|desc|none>`, `view-save <name>`,
/// `view-save-new <name>`, `view-rename <name>`, `view-remove-cond <n>`, `view-delete`, `view-new-note`, `view-row <title>`, `view-type <name>`.
pub fn act(cmd: &str, arg: &str) -> Result<(), String> {
    let p = current().ok_or("no view page")?;
    let main = p.main().ok_or("no window")?;
    let ty = p.ty();
    let fields = fields_of(ty.as_ref());
    let field = |name: &str| fields.iter().find(|f| f.name == name).cloned().ok_or_else(|| format!("no field {name}"));
    match cmd {
        "view-filter" => {
            let mut it = arg.splitn(3, ' ');
            let (fname, op, val) = (it.next().unwrap_or(""), it.next().unwrap_or(""), it.next().unwrap_or(""));
            let f = field(fname)?;
            let value = match f.kind.as_str() {
                "number" | "rating" => val.parse::<f64>().ok().map(|n| json!(n as i64)),
                "choice" => f.prop.as_ref().and_then(|p| p.options.as_ref()).and_then(|o| o.iter().find(|x| x.label == val)).map(|o| json!(o.id)),
                "pinned" => Some(json!(val == "true")),
                _ if val.is_empty() => None,
                _ => Some(json!(val)),
            };
            if let Some(q) = p.query.borrow_mut().as_mut() {
                q.conds.push(ViewCond { field: f.id, op: op.into(), value });
            }
            p.changed();
        }
        "view-remove-cond" => {
            if let Some(q) = p.query.borrow_mut().as_mut() {
                let i: usize = arg.parse().map_err(|_| "bad index")?;
                if i < q.conds.len() {
                    q.conds.remove(i);
                }
            }
            p.changed();
        }
        "view-sort" => {
            let (fname, dir) = arg.rsplit_once(' ').ok_or("view-sort <field> <asc|desc|none>")?;
            if dir == "none" {
                p.set_sort(None);
            } else {
                let f = field(fname)?;
                p.set_sort(Some((f.id, if dir == "asc" { "asc" } else { "desc" })));
            }
        }
        "view-type" => {
            let t = main.store.types.borrow().iter().find(|t| t.name == arg && !t.deleted).cloned().ok_or("no such type")?;
            p.change_type(&t.id);
        }
        "view-save" => {
            if p.saved().is_none() {
                p.submit_name("save-new", arg.to_owned());
            } else {
                p.save_view();
            }
        }
        "view-save-new" => p.submit_name("save-new", arg.to_owned()),
        "view-rename" => p.submit_name("rename", arg.to_owned()),
        "view-delete" => {
            let (id, m2) = (p.id.borrow().clone(), main.clone());
            glib::spawn_future_local(async move {
                let api = m2.store.api.clone();
                let id2 = id.clone();
                if bg(async move { api.delete_view(&id2).await }).await.is_ok() {
                    m2.store.views.borrow_mut().retain(|x| x.id != id);
                    m2.store.refresh_views();
                    m2.show_place(Place::Nothing);
                }
            });
        }
        "view-new-note" => p.make_note(),
        "view-kind" => p.set_kind(arg),
        "view-group" => p.set_group(arg)?,
        "view-move" => {
            let (title, option) = arg.rsplit_once('|').ok_or("view-move <title>|<option or none>")?;
            p.move_by_name(title, option)?;
        }
        "view-new-in" => p.new_in_named(arg)?,
        "view-row" => {
            let id = p.rows.borrow().iter().find(|r| r.title == arg).map(|r| r.id.clone()).ok_or("no such row")?;
            main.open_note(&id, true);
        }
        _ => return Err(format!("unknown view command {cmd}")),
    }
    Ok(())
}
