use super::*;
use egui::{
    Event, Id, Key, Modifiers, OutputCommand, RawInput, TextEdit,
    text::{CCursor, CCursorRange},
};

fn fixture() -> (tempfile::TempDir, App) {
    let dir = tempfile::tempdir().unwrap();
    let mut app = App::with_paths(
        egui::Context::default(),
        Paths {
            dir: dir.path().into(),
        },
    );
    let opened = vault::open(Zeroizing::new("synthetic notebook only".into()), None).unwrap();
    *app.shared.lock().unwrap() = Some(Unlocked::new(&app.paths, opened, None).unwrap());
    app.page = Page::Notes;
    (dir, app)
}

fn frame(app: &mut App, width: f32, events: Vec<Event>) {
    let input = RawInput {
        screen_rect: Some(egui::Rect::from_min_size(
            egui::Pos2::ZERO,
            Vec2::new(width, 720.0),
        )),
        events,
        ..Default::default()
    };
    let mut output = app.ctx.clone().run_ui(input, |ui| app.draw(ui));
    output.textures_delta.clear();
    assert!(!output.platform_output.commands.iter().any(|cmd| matches!(
        cmd,
        OutputCommand::CopyText(_) | OutputCommand::TextSelectionSettled(_)
    )));
}

fn key(key: Key, modifiers: Modifiers) -> Event {
    Event::Key {
        key,
        physical_key: None,
        pressed: true,
        repeat: false,
        modifiers,
    }
}

fn type_note(app: &mut App) -> String {
    app.navigate(Nav::NewNote);
    let n = app.note.as_mut().unwrap();
    n.title = "Field log".into();
    n.body = "North path\nCafé at noon".into();
    n.dirty_at = Some(Instant::now());
    n.focus_title = false;
    n.id.clone()
}

fn select_and_copy(app: &mut App, widget: Id) {
    frame(app, 1280.0, vec![]);
    app.ctx.memory_mut(|m| m.request_focus(widget));
    let mut state = TextEdit::load_state(&app.ctx, widget).unwrap();
    state
        .cursor
        .set_char_range(Some(CCursorRange::two(CCursor::new(11), CCursor::new(15))));
    state.store(&app.ctx, widget);
    frame(app, 1280.0, vec![Event::Copy]);
    assert!(matches!(&app.modal, Some(Modal::Copy {value}) if value.as_str() == "Café"));
    app.modal = None;
}

#[test]
fn native_selection_goes_to_confirmation_in_editor_and_read_view() {
    let (_dir, mut app) = fixture();
    let id = type_note(&mut app);
    select_and_copy(&mut app, Id::unique(("note-body", &id)));
    app.navigate(Nav::Go(Page::Vault("note".into())));
    app.navigate(Nav::Pane(Pane::Detail(id.clone())));
    select_and_copy(&mut app, Id::unique(("read-note", &id)));
    app.lock();
    assert!(app.modal.is_none());
    assert!(TextEdit::load_state(&app.ctx, Id::unique(("note-body", &id))).is_none());
}

#[test]
fn blank_drafts_are_transient_and_lock_commits_last_edit() {
    let (_dir, mut app) = fixture();
    app.navigate(Nav::NewNote);
    app.navigate(Nav::Back);
    assert!(
        app.shared
            .lock()
            .unwrap()
            .as_ref()
            .unwrap()
            .notes
            .is_empty()
    );
    type_note(&mut app);
    app.lock();
    assert!(!app.unlocked() && app.note.is_none());
    let bytes = app.paths.vault().read().unwrap();
    let restored = vault::open(
        Zeroizing::new("synthetic notebook only".into()),
        Some(bytes),
    )
    .unwrap();
    assert_eq!(restored.notes.len(), 1);
    assert!(restored.notes[0].body.ends_with("Café at noon"));
}

#[test]
fn failed_write_preserves_draft_and_previous_ciphertext_until_retry() {
    let (_dir, mut app) = fixture();
    type_note(&mut app);
    assert!(app.flush_drafts(false));
    let bytes = app.paths.vault().read().unwrap();
    let d = app.note.as_mut().unwrap();
    d.body = "x".repeat(cairn_core::codec::MAX_BODY + 1);
    d.dirty_at = Some(Instant::now() - Duration::from_secs(1));
    app.autosave();
    assert!(app.note.as_ref().unwrap().status.starts_with("Not saved"));
    app.navigate(Nav::Go(Page::Tools));
    assert_eq!(app.page, Page::Notes);
    assert!(app.note.as_ref().unwrap().dirty_at.is_some());
    assert!(app.paths.vault().read().unwrap() == bytes);
    app.note.as_mut().unwrap().body = "Recovered edit".into();
    app.navigate(Nav::Go(Page::Tools));
    assert_eq!(app.page, Page::Tools);
    assert!(app.note.is_none());
    assert!(app.shared.lock().unwrap().as_ref().unwrap().notes[0].body == "Recovered edit");
}

#[test]
fn keyboard_drawer_search_navigation_and_lock() {
    let (_dir, mut app) = fixture();
    frame(&mut app, 600.0, vec![key(Key::Num1, Modifiers::CTRL)]);
    frame(&mut app, 600.0, vec![key(Key::B, Modifiers::CTRL)]);
    assert!(app.compact_drawer);
    frame(&mut app, 600.0, vec![]);
    frame(&mut app, 600.0, vec![key(Key::Escape, Modifiers::NONE)]);
    assert!(!app.compact_drawer);
    frame(&mut app, 1300.0, vec![key(Key::B, Modifiers::CTRL)]);
    assert!(!app.sections_open);
    app.navigate(Nav::Go(Page::Vault("card".into())));
    app.navigate(Nav::Go(Page::Notes));
    app.navigate(Nav::Destination("Vault".into()));
    assert_eq!(app.page, Page::Vault("card".into()));
    frame(&mut app, 1300.0, vec![key(Key::F, Modifiers::CTRL)]);
    frame(&mut app, 1300.0, vec![Event::Text("fixture".into())]);
    assert!(app.query == "fixture");
    frame(&mut app, 1300.0, vec![key(Key::L, Modifiers::CTRL)]);
    assert!(!app.unlocked() && app.query.is_empty());
}

#[test]
fn explicit_copy_and_cancel_do_not_write_or_reveal_the_draft() {
    let (_dir, mut app) = fixture();
    type_note(&mut app);
    app.copy_secret("Synthetic\ncase");
    assert!(matches!(&app.modal, Some(Modal::Copy {value}) if value.as_str() == "Synthetic\ncase"));
    assert!(!app.clipboard.warned && app.clipboard.tick().is_none());
    app.modal = None;
    assert!(app.note.as_ref().unwrap().dirty_at.is_some());
    app.copy_secret("");
    assert!(app.modal.is_none() && app.toast.is_some());
}

#[test]
fn keyboard_save_and_empty_draft_shortcuts() {
    let (_dir, mut app) = fixture();
    frame(&mut app, 1120.0, vec![key(Key::N, Modifiers::CTRL)]);
    assert!(app.note.as_ref().unwrap().fresh);
    frame(&mut app, 1120.0, vec![Event::Text("Field log".into())]);
    frame(&mut app, 1120.0, vec![key(Key::S, Modifiers::CTRL)]);
    assert!(app.note.as_ref().unwrap().dirty_at.is_none());
    assert_eq!(app.shared.lock().unwrap().as_ref().unwrap().notes.len(), 1);
    frame(&mut app, 1120.0, vec![key(Key::Escape, Modifiers::NONE)]);
    assert!(app.note.is_none());
}

#[test]
fn trash_confirmation_keeps_current_revision_and_only_trashes_on_acceptance() {
    let (_dir, mut app) = fixture();
    let id = type_note(&mut app);
    app.navigate(Nav::Note(None));
    app.navigate(Nav::Note(Some(id.clone())));
    assert!(
        app.shared
            .lock()
            .unwrap()
            .as_ref()
            .unwrap()
            .find(&id)
            .unwrap()
            .trashed_at
            == 0
    );
    app.note.as_mut().unwrap().body = "Last edit".into();
    app.note.as_mut().unwrap().dirty_at = Some(Instant::now());
    app.run_action(Action::TrashNote(id.clone()));
    app.run_deferred();
    let guard = app.shared.lock().unwrap();
    let saved = guard.as_ref().unwrap().find(&id).unwrap();
    assert!(saved.trashed_at > 0 && saved.body == "Last edit" && app.note.is_none());
}

#[cfg(windows)]
#[test]
fn record_menu_copy_and_reversible_delete() {
    use crate::items::RowAction::*;
    let (_dir, mut app) = fixture();
    app.page = Page::Vault("login".into());
    let mut login = Note::new("login");
    let id = login.id.clone();
    login.set_field("username", "demo@example.test".into());
    login.change_password("sample-only");
    login.set_field("totp", "JBSWY3DPEHPK3PXP".into());
    app.shared
        .lock()
        .unwrap()
        .as_mut()
        .unwrap()
        .upsert(login)
        .unwrap();
    for action in [User, Pass, Code] {
        app.row_action(id.clone(), action);
        let Some(Modal::Copy { value }) = app.modal.take() else {
            panic!("confirmation missing")
        };
        match action {
            User => assert!(&**value == "demo@example.test"),
            Pass => assert!(&**value == "sample-only"),
            _ => assert!(value.len() == 6 && value.chars().all(|c| c.is_ascii_digit())),
        }
    }
    app.row_action(id.clone(), Trash);
    let Some(Modal::Confirm { action, .. }) = app.modal.take() else {
        panic!("confirmation missing")
    };
    assert_eq!(
        app.shared
            .lock()
            .unwrap()
            .as_ref()
            .unwrap()
            .find(&id)
            .unwrap()
            .trashed_at,
        0
    );
    app.run_action(action);
    app.row_action(id.clone(), Pass);
    assert!(app.modal.is_none());
    app.row_action(id.clone(), Restore);
    app.row_action(id.clone(), Pin);
    assert!(
        app.shared
            .lock()
            .unwrap()
            .as_ref()
            .unwrap()
            .find(&id)
            .unwrap()
            .pinned
    );
    app.lock();
    app.row_action(id, Pass);
    assert!(app.modal.is_none() && app.clipboard.tick().is_none());
}
