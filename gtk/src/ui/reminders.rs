//! Reminders as they come due, like the PWA's (web/src/lib/reminders.svelte.ts): the server sends a
//! `reminder` over the websocket when a task's time comes (server/src/reminders.rs). Shown as a
//! dialog in the window, and as a desktop notification too when the window isn't in front, each
//! with Done (not for a note you can only view), Snooze and Open Note. Whichever is used, the
//! other goes away.

use std::{cell::RefCell, collections::HashMap, rc::Rc};

use adw::prelude::*;
use gtk::{gio, glib};

use super::{tasks, window::Main};
use crate::{
    api::{Error, Reminder},
    bg,
};

thread_local! {
    /// The dialogs showing, by notification id, so a notification's button can close its dialog.
    static SHOWING: RefCell<HashMap<String, adw::AlertDialog>> = RefCell::default();
}

fn id(r: &Reminder) -> String {
    format!("reminder-{}-{}", r.note, r.line)
}

/// What it says under the task: its note, its time, and how it repeats.
fn detail(r: &Reminder) -> String {
    let title = if r.title.trim().is_empty() { super::sidebar::UNTITLED } else { &r.title };
    let mut parts = vec![title.to_owned()];
    if let Some(t) = &r.time {
        parts.push(tasks::time_label(t));
    }
    if let Some(rep) = &r.repeat {
        parts.push(format!("Every {rep}"));
    }
    parts.join(" · ")
}

/// Shows a reminder that came in.
pub fn show(main: &Rc<Main>, r: Reminder) {
    let key = id(&r);
    // The same one again (a reconnect, a second device's snooze running out) replaces the first.
    if let Some(old) = SHOWING.with_borrow_mut(|s| s.remove(&key)) {
        old.force_close();
    }
    let dialog = adw::AlertDialog::new(Some(&r.text), Some(&detail(&r)));
    dialog.add_responses(&[("snooze", "Snooze 10 Min"), ("open", "Open Note")]);
    if r.can_tick {
        dialog.add_response("done", "Done");
        dialog.set_response_appearance("done", adw::ResponseAppearance::Suggested);
        dialog.set_default_response(Some("done"));
    }
    dialog.set_close_response("dismiss");
    {
        let (weak, r, key) = (Rc::downgrade(main), r.clone(), key.clone());
        dialog.connect_response(None, move |_, response| {
            SHOWING.with_borrow_mut(|s| s.remove(&key));
            if let Some(main) = weak.upgrade() {
                act(&main, &r, response);
            }
        });
    }
    SHOWING.with_borrow_mut(|s| s.insert(key.clone(), dialog.clone()));
    dialog.present(Some(&main.window));

    if !main.window.is_active()
        && let Some(app) = main.window.application()
    {
        let n = gio::Notification::new(&r.text);
        n.set_body(Some(&detail(&r)));
        n.set_priority(gio::NotificationPriority::High);
        let target = serde_json::to_string(&r).unwrap_or_default().to_variant();
        n.set_default_action_and_target_value("app.reminder-open", Some(&target));
        if r.can_tick {
            n.add_button_with_target_value("Done", "app.reminder-done", Some(&target));
        }
        n.add_button_with_target_value("Snooze", "app.reminder-snooze", Some(&target));
        app.send_notification(Some(&key), &n);
    }
}

/// Done, Snooze or Open Note, from the dialog or the notification.
fn act(main: &Rc<Main>, r: &Reminder, what: &str) {
    let key = id(r);
    if let Some(d) = SHOWING.with_borrow_mut(|s| s.remove(&key)) {
        d.force_close();
    }
    if let Some(app) = main.window.application() {
        app.withdraw_notification(&key);
    }
    let (api, m, r) = (main.store.api.clone(), main.clone(), r.clone());
    match what {
        "done" => {
            glib::spawn_future_local(async move {
                let (note, line, text) = (r.note.clone(), r.line, r.text.clone());
                match bg(async move { api.tick(&note, line, &text, true).await }).await {
                    Ok(Some(next)) => m.toast(&format!("Next: {}", tasks::when_label(&next, r.time.as_deref()).0)),
                    Ok(None) => m.toast("Checked off"),
                    Err(Error::Server { status: 409, .. }) => m.toast("That task changed in its note"),
                    Err(e) => m.toast(&e.to_string()),
                }
            });
        }
        "snooze" => {
            glib::spawn_future_local(async move {
                let (note, line, text) = (r.note.clone(), r.line, r.text.clone());
                match bg(async move { api.snooze(&note, line, &text).await }).await {
                    Ok(()) => m.toast("Snoozed for 10 minutes"),
                    Err(e) => m.toast(&e.to_string()),
                }
            });
        }
        "open" => {
            m.window.present();
            m.open_task(&r.note, r.line);
        }
        _ => {}
    }
}

/// The app actions a notification's buttons call: `app.reminder-done`, `-snooze` and `-open`.
pub fn add_actions(main: &Rc<Main>, app: &gtk::Application) {
    for what in ["done", "snooze", "open"] {
        let a = gio::SimpleAction::new(&format!("reminder-{what}"), Some(glib::VariantTy::STRING));
        let weak = Rc::downgrade(main);
        a.connect_activate(move |_, v| {
            let (Some(main), Some(json)) = (weak.upgrade(), v.and_then(|v| v.str().map(str::to_owned))) else { return };
            if let Ok(r) = serde_json::from_str::<Reminder>(&json) {
                act(&main, &r, what);
            }
        });
        app.add_action(&a);
    }
}
