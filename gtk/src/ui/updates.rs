//! The Update section of Preferences and the dot on the main menu while a newer version is out (`update.rs` has the logic).

use std::{cell::RefCell, path::PathBuf};

use adw::prelude::*;
use gtk::{gio, glib};

use crate::{
    bg,
    update::{self, State},
};

type Watcher = Box<dyn Fn(&State) -> bool>;

thread_local! {
    static STATE: RefCell<State> = RefCell::new(if update::endpoint().is_some() { State::Idle } else { State::Disabled });
    static WATCHERS: RefCell<Vec<Watcher>> = const { RefCell::new(Vec::new()) };
}

fn state() -> State {
    STATE.with_borrow(Clone::clone)
}

fn set(s: State) {
    STATE.with_borrow_mut(|c| *c = s.clone());
    // Taken out while they run, so a watcher may add another one.
    let mut kept: Vec<Watcher> = WATCHERS.with_borrow_mut(std::mem::take).into_iter().filter(|f| f(&s)).collect();
    WATCHERS.with_borrow_mut(|w| {
        kept.append(w);
        *w = kept;
    });
}

/// Calls `f` now and on every change, until it returns false (its widget is gone).
fn watch(f: impl Fn(&State) -> bool + 'static) {
    if f(&state()) {
        WATCHERS.with_borrow_mut(|w| w.push(Box::new(f)));
    }
}

fn now() -> i64 {
    super::store::now_ms() / 1000
}

/// When the last check that found nothing ran, in seconds.
fn stamp() -> PathBuf {
    crate::cache::config_dir().join("update-checked")
}

/// The quiet check: on start and when Preferences opens. A failure is not shown.
pub fn check_if_due() {
    if matches!(state(), State::Checking | State::Available(_)) {
        return;
    }
    let last = std::fs::read_to_string(stamp()).ok().and_then(|s| s.trim().parse().ok()).unwrap_or(0);
    if update::due(last, now()) {
        check(true);
    }
}

fn check(quiet: bool) {
    let Some(base) = update::endpoint() else { return };
    let before = state();
    if before == State::Checking {
        return;
    }
    set(State::Checking);
    glib::spawn_future_local(async move {
        let next = match bg(async move { update::check(&base, crate::VERSION).await }).await {
            Ok(found) => {
                let checked = if found.is_some() { 0 } else { now() };
                if let Err(e) = crate::cache::write_atomic(&stamp(), checked.to_string().as_bytes(), false) {
                    eprintln!("saving when updates were checked: {e}");
                }
                found.map_or(State::UpToDate, State::Available)
            }
            Err(_) if quiet => before,
            Err(m) => State::Failed(m),
        };
        set(next);
    });
}

/// What the Update section says, for gtk/scripts/e2e.mjs.
pub fn dump() -> String {
    match state() {
        State::Available(r) => format!("{} available", r.version),
        s => s.check_line().to_owned(),
    }
}

/// A dot on the main menu button while an update is out; its tooltip and a screen reader say it in words.
pub fn mark_menu(b: &gtk::MenuButton) {
    let b = b.downgrade();
    watch(move |s| {
        let Some(b) = b.upgrade() else { return false };
        let words = if s.release().is_some() {
            b.add_css_class("has-update");
            "Main Menu, Update Available"
        } else {
            b.remove_css_class("has-update");
            "Main Menu"
        };
        b.set_tooltip_text(Some(words));
        b.update_property(&[gtk::accessible::Property::Label(words)]);
        true
    });
}

/// Always the last section: the installed version, then the check, or the newer version with the way to it.
pub fn group() -> adw::PreferencesGroup {
    let g = adw::PreferencesGroup::builder().title("Update").build();
    g.add(&super::settings::info_row("Version", crate::VERSION));
    let row = adw::ActionRow::builder().title("Check for updates").activatable(true).build();
    g.add(&row);
    row.connect_activated(|_| check(false));
    let offer = adw::ActionRow::new();
    let get = gtk::Button::builder().label("Get").valign(gtk::Align::Center).css_classes(["suggested-action"]).build();
    offer.add_suffix(&get);
    g.add(&offer);
    get.connect_clicked(|b| {
        if let Some(r) = state().release() {
            let window = b.root().and_downcast::<gtk::Window>();
            gtk::UriLauncher::new(&r.url).launch(window.as_ref(), gio::Cancellable::NONE, |_| {});
        }
    });
    let (row, offer) = (row.downgrade(), offer.downgrade());
    watch(move |s| {
        let (Some(row), Some(offer)) = (row.upgrade(), offer.upgrade()) else { return false };
        let release = s.release();
        row.set_visible(release.is_none() && *s != State::Disabled);
        row.set_sensitive(*s != State::Checking);
        row.set_subtitle(&glib::markup_escape_text(s.check_line()));
        if matches!(s, State::Failed(_)) {
            row.add_css_class("failed");
        } else {
            row.remove_css_class("failed");
        }
        offer.set_visible(release.is_some());
        if let Some(r) = release {
            offer.set_title(&glib::markup_escape_text(&format!("{} available", r.version)));
        }
        true
    });
    g
}
