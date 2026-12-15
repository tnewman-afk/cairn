//! Window shell: unlock gate, navigation rail, locking rules, background work and dialogs.

use crate::platform::{self, Clipboard};
use crate::theme::{self, GREEN, INK, LINE, MUTED, PAPER, RED, SELECTED, WHITE};
use crate::vault::{self, Host, Opened, Paths, Settings, Shared, Unlocked};
use cairn_core::crypto::{self, Key};
use cairn_core::hub::{Event, Hub};
use cairn_core::note::Note;
use eframe::egui::{self, CornerRadius, Margin, RichText, Sense, Ui, Vec2};
use std::collections::HashMap;
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use zeroize::{Zeroize, Zeroizing};

fn valid_totp(n: &Note) -> bool {
    let totp = n.field("totp");
    totp.is_empty() || cairn_core::totp::Totp::parse(totp).is_ok()
}

pub const DESTINATIONS: [&str; 5] = ["Vault", "Folders", "Notes", "Codes", "Tools"];

#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Page {
    Vault(String),
    Codes,
    Folders,
    Folder(String),
    Notes,
    Tools,
    Generator,
    Health,
    DueDates,
    Passkeys,
    Settings,
    Devices,
}

impl Page {
    pub fn destination(&self) -> &'static str {
        match self {
            Page::Vault(_) => "Vault",
            Page::Codes => "Codes",
            Page::Folders | Page::Folder(_) => "Folders",
            Page::Notes => "Notes",
            Page::Settings | Page::Devices => "Settings",
            _ => "Tools",
        }
    }
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Pane {
    Empty,
    Detail(String),
    Edit(String),
    History(String),
}

/// An item being edited. Non-password fields autosave; the password waits for Save changes.
pub struct Draft {
    pub id: String,
    pub note: Note,
    pub password: Zeroizing<String>,
    pub show_password: bool,
    pub dirty_at: Option<Instant>,
    pub status: String,
}

pub struct NoteDraft {
    pub id: String,
    /// Put the cursor in the title on the first frame, for a fresh note.
    pub focus_title: bool,
    pub fresh: bool,
    pub words: usize,
    pub title: String,
    pub body: String,
    pub dirty_at: Option<Instant>,
    pub status: String,
}

pub enum Modal {
    SetupPair {
        name: String,
        code: String,
        answer: Sender<bool>,
    },
    SetupOffer {
        addresses: String,
        bluetooth: bool,
    },
    Notice {
        title: String,
        message: String,
    },
    Confirm {
        title: String,
        message: String,
        confirm: String,
        action: Action,
    },
    Text {
        title: String,
        hint: String,
        value: String,
        error: String,
        action: TextAction,
    },
    ChooseFolder {
        current: String,
        target: FolderTarget,
    },
    ChooseType {
        folder: String,
    },
    FolderItems {
        name: String,
        items: Vec<(String, String, bool)>,
    },
    Password(PasswordPrompt),
    Copy {
        value: Zeroizing<String>,
    },
    Pair {
        conn: u64,
        name: String,
        code: String,
    },
    /// Leaving an editor with an unsaved password: Save changes, Discard password or Keep editing.
    PendingPassword(Nav),
    CustomField {
        id: String,
        label: String,
        value: Zeroizing<String>,
        secret: bool,
    },
    Import {
        items: Vec<Note>,
        skipped: usize,
    },
    Generator,
    Licences,
}

pub enum Action {
    TrashNote(String),
    #[cfg(windows)]
    TrashRecord(String, i64),
    DeletePermanently(String),
    DeleteFolder(String),
    ExportCsv,
    RemoveAttachment(String, String),
    RemovePeer([u8; 32]),
}

/// Navigation requested while a page was drawing; it runs once the vault lock is released.
#[derive(Clone, Debug)]
pub enum Nav {
    Go(Page),
    Back,
    Pane(Pane),
    Destination(String),
    Note(Option<String>),
    NewNote,
}

pub enum TextAction {
    NewFolder {
        assign: Option<FolderTarget>,
        open: bool,
    },
    RenameFolder(String),
    ManualPair,
    DeviceName,
}

#[derive(Clone)]
pub enum FolderTarget {
    Item(String),
    Draft,
}

pub struct PasswordPrompt {
    pub title: String,
    pub purpose: Purpose,
    pub first: Zeroizing<String>,
    pub second: Zeroizing<String>,
    pub error: String,
    pub working: bool,
}

pub enum Purpose {
    Verify(AfterVerify),
    NewMaster,
    Transfer(String),
    ImportFile(Vec<u8>),
}

#[derive(Clone)]
pub enum AfterVerify {
    ChangeMaster,
    ExportCsv,
    ExportAttachment(String, String),
}

pub enum Work {
    Opened(Result<Opened, String>, bool, u64),
    Verified(bool, AfterVerify),
    NewKey(Key, [u8; 16]),
    TransferKey(String, Key, [u8; 16]),
    Imported(Result<Vec<Note>, String>),
}

/// Changes that must run after the vault lock is released, because they reach the sync engine.
pub enum Deferred {
    #[cfg(windows)]
    Row(String, crate::items::RowAction),
    Nav(Nav),
    Lock,
    RemovePeer([u8; 32]),
    Rename(String),
    StartSync,
}

#[derive(Default)]
pub struct Gate {
    pub create_new: bool,
    pub password: Zeroizing<String>,
    pub confirm: Zeroizing<String>,
    pub error: String,
    pub busy: bool,
    pub failures: u32,
    pub retry_after: Option<Instant>,
    pub importing: Option<Vec<u8>>,
    pub focused: bool,
}

pub struct Generator {
    pub mode: usize,
    pub length: String,
    pub groups: [bool; 5],
    pub output: Zeroizing<String>,
}

#[cfg(windows)]
#[path = "quick.rs"]
pub mod quick;

pub struct App {
    #[cfg(windows)]
    pub quick: quick::Quick,
    pub passkeys: crate::passkeys::Manager,
    pub paths: Paths,
    pub work_epoch: u64,
    pub settings: Settings,
    pub shared: Shared,
    pub hub: Option<Hub>,
    sync_rx: Receiver<Event>,
    sync_tx: Sender<Event>,
    pub work_tx: Sender<Work>,
    work_rx: Receiver<Work>,
    pub ctx: egui::Context,
    pub gate: Gate,
    pub setup: crate::setup_ui::SetupUi,
    pub page: Page,
    pub history: Vec<Page>,
    pub pane: Pane,
    pub draft: Option<Draft>,
    pub note: Option<NoteDraft>,
    pub query: String,
    pub sections_open: bool,
    pub compact_drawer: bool,
    pub focus_sections: bool,
    pub focus_toggle: bool,
    pub focus_search: bool,
    pub last_section: String,
    pub pinned_only: bool,
    pub alphabetical: bool,
    pub reading_size: f32,
    pub folder_query: String,
    pub revealed: HashMap<String, Instant>,
    pub modal: Option<Modal>,
    pub clipboard: Clipboard,
    pub generator: Generator,
    pub deferred: Vec<Deferred>,
    pub toast: Option<(String, Instant)>,
    last_input: Instant,
    last_os_check: Instant,
    protected: bool,
}

impl App {
    pub fn new(cc: &eframe::CreationContext) -> App {
        Self::with_paths(cc.egui_ctx.clone(), Paths::locate())
    }

    fn with_paths(ctx: egui::Context, paths: Paths) -> App {
        theme::install(&ctx);
        let settings = Settings::load(&paths);
        let (sync_tx, sync_rx) = mpsc::channel();
        let (work_tx, work_rx) = mpsc::channel();
        App {
            #[cfg(windows)]
            quick: quick::Quick::load(&paths.dir),
            paths,
            passkeys: Default::default(),
            work_epoch: 0,
            settings,
            shared: Arc::new(Mutex::new(None)),
            hub: None,
            sync_rx,
            sync_tx,
            work_tx,
            work_rx,
            ctx,
            gate: Gate::default(),
            setup: crate::setup_ui::SetupUi::new(),
            page: Page::Vault("login".into()),
            history: Vec::new(),
            pane: Pane::Empty,
            draft: None,
            note: None,
            query: String::new(),
            sections_open: true,
            compact_drawer: false,
            focus_sections: false,
            focus_toggle: false,
            focus_search: false,
            last_section: "login".into(),
            pinned_only: false,
            alphabetical: false,
            reading_size: 17.0,
            folder_query: String::new(),
            revealed: HashMap::new(),
            modal: None,
            clipboard: Clipboard::new(),
            generator: Generator {
                mode: 0,
                length: "24".into(),
                groups: [true; 5],
                output: Zeroizing::new(String::new()),
            },
            deferred: Vec::new(),
            toast: None,
            last_input: Instant::now(),
            last_os_check: Instant::now(),
            protected: false,
        }
    }

    pub fn unlocked(&self) -> bool {
        self.shared.lock().unwrap().is_some()
    }

    pub fn notice(&mut self, title: &str, message: &str) {
        self.modal = Some(Modal::Notice {
            title: title.into(),
            message: message.into(),
        });
    }

    pub fn toast(&mut self, message: &str) {
        self.toast = Some((message.into(), Instant::now()));
    }

    /// Commits a change and tells connected devices. Shows a notice and keeps the old copy on failure.
    pub fn commit(&mut self, v: &mut Unlocked, edit: impl FnOnce(&mut Vec<Note>)) -> bool {
        match v.transaction(edit) {
            Ok(()) => {
                if let Some(h) = &self.hub {
                    h.local_changed();
                }
                true
            }
            Err(_) => {
                self.notice(
                    "Could not save changes",
                    "Check storage and the 8 MiB vault limit. Your previous saved vault is intact.",
                );
                false
            }
        }
    }

    pub fn store(&mut self, v: &mut Unlocked, n: Note) -> bool {
        self.commit(v, |all| cairn_core::merge::apply(all, vec![n], &[]))
    }

    pub fn go(&mut self, page: Page) {
        if !self.flush_drafts(true) {
            return;
        }
        if self.page != page {
            self.history.push(self.page.clone());
            if self.history.len() > 50 {
                self.history.remove(0);
            }
        }
        self.leave_page();
        if let Page::Vault(section) = &page {
            self.last_section = section.clone();
        }
        self.page = page;
    }

    pub fn back(&mut self) {
        if self.note.is_some() {
            self.flush_drafts(true);
            return;
        }
        if self.pane != Pane::Empty
            && matches!(self.page, Page::Vault(_) | Page::Codes | Page::Folder(_))
        {
            self.close_pane();
            return;
        }
        if !self.history.is_empty()
            && self.flush_drafts(true)
            && let Some(p) = self.history.pop()
        {
            if let Page::Vault(section) = &p {
                self.last_section = section.clone();
            }
            self.leave_page();
            self.page = p;
        }
    }

    /// Masks secrets and closes editors when the visible page changes. Unsaved passwords are dropped
    /// only after the person chose to (see `confirm_leave`).
    pub fn leave_page(&mut self) {
        self.passkeys = Default::default();
        self.revealed.clear();
        self.query.clear();
        self.pane = Pane::Empty;
        self.compact_drawer = false;
        self.focus_sections = false;
        self.focus_search = false;
    }

    pub fn close_pane(&mut self) {
        self.revealed.clear();
        if self.flush_drafts(true) {
            self.pane = Pane::Empty;
        }
    }

    /// Saves pending non-password edits. With `close`, also ends the editors.
    pub fn flush_drafts(&mut self, close: bool) -> bool {
        let shared = self.shared.clone();
        let mut g = shared.lock().unwrap();
        let Some(v) = g.as_mut() else {
            self.draft = None;
            self.note = None;
            return true;
        };
        if self.draft.as_ref().is_some_and(|d| d.dirty_at.is_some()) && !self.save_draft(v, false) {
            return false;
        }
        if !self.flush_note_now(v) {
            return false;
        }
        if close {
            if let Some(d) = self.draft.take() {
                v.busy.remove(&d.id);
            }
            if let Some(n) = self.note.take() {
                v.busy.remove(&n.id);
            }
            if let Some(h) = &self.hub {
                h.sync_now();
            }
        }
        true
    }

    /// True when a password edit is waiting for a decision; shows the dialog.
    pub fn pending_password(&self) -> bool {
        self.draft
            .as_ref()
            .map(|d| *d.password != d.note.field("password"))
            .unwrap_or(false)
    }

    /// Runs a navigation request, asking first when it would leave an unsaved password behind.
    pub fn navigate(&mut self, nav: Nav) {
        let stays =
            matches!((&self.pane, &nav), (Pane::Edit(a), Nav::Pane(Pane::Edit(b))) if a == b);
        if self.draft.is_some() && !stays && self.pending_password() {
            self.modal = Some(Modal::PendingPassword(nav));
            return;
        }
        match nav {
            Nav::Go(p) => self.go(p),
            Nav::Back => self.back(),
            Nav::Destination(l) => self.open_destination(&l),
            Nav::Pane(p) => {
                if p == self.pane {
                    return;
                }
                self.close_pane();
                if self.pane != Pane::Empty {
                    return;
                }
                if let Pane::Edit(id) = &p {
                    self.start_edit(id);
                }
                self.pane = p;
            }
            Nav::NewNote => {
                if !self.flush_drafts(true) {
                    return;
                }
                let shared = self.shared.clone();
                let mut guard = shared.lock().unwrap();
                let Some(v) = guard.as_mut() else {
                    return;
                };
                if v.notes.len() >= cairn_core::codec::MAX_NOTES {
                    self.notice(
                        "Notebook is full",
                        "Free space in Trash before creating another note.",
                    );
                    return;
                }
                let id = Note::new("note").id.clone();
                v.busy.insert(id.clone());
                self.note = Some(NoteDraft {
                    id,
                    fresh: true,
                    focus_title: true,
                    words: 0,
                    title: String::new(),
                    body: String::new(),
                    dirty_at: None,
                    status: "New note".into(),
                });
            }
            Nav::Note(id) => {
                if !self.flush_drafts(true) {
                    return;
                }
                if let Some(id) = id {
                    self.open_note(&id);
                }
            }
        }
    }

    fn start_edit(&mut self, id: &str) {
        let mut g = self.shared.lock().unwrap();
        let Some(v) = g.as_mut() else { return };
        let Some(n) = v.find(id).cloned() else { return };
        v.busy.insert(id.to_string());
        self.draft = Some(Draft {
            id: id.to_string(),
            password: Zeroizing::new(n.field("password").to_string()),
            note: n,
            show_password: false,
            dirty_at: None,
            status: "Saved on this computer".into(),
        });
    }

    fn open_note(&mut self, id: &str) {
        let mut g = self.shared.lock().unwrap();
        let Some(v) = g.as_mut() else { return };
        let Some(n) = v.find(id) else { return };
        let draft = NoteDraft {
            id: id.into(),
            fresh: false,
            words: crate::notes::words(&n.body),
            focus_title: n.title.is_empty() && n.body.is_empty(),
            title: n.title.clone(),
            body: n.body.clone(),
            dirty_at: None,
            status: "Saved on this computer".into(),
        };
        v.busy.insert(id.to_string());
        self.note = Some(draft);
    }

    /// Saves the item editor. Only an explicit save changes the password and its history.
    pub fn save_draft(&mut self, v: &mut Unlocked, explicit: bool) -> bool {
        let Some(d) = self.draft.as_mut() else {
            return true;
        };
        let mut n = d.note.clone();
        if explicit {
            n.change_password(&d.password);
        }
        if !valid_totp(&n) {
            d.status = "Not saved: check the authenticator secret/settings.".into();
            d.dirty_at = Some(Instant::now());
            return false;
        }
        n.modified = cairn_core::note::now_ms();
        let saved = n.clone();
        match v.upsert(n) {
            Ok(()) => {
                d.note = saved;
                d.dirty_at = None;
                d.status = if *d.password != d.note.field("password") {
                    "Password not saved · choose Save changes".into()
                } else {
                    "Saved on this computer".into()
                };
                if let Some(h) = &self.hub {
                    h.local_changed();
                }
                true
            }
            Err(_) => {
                d.dirty_at = Some(Instant::now());
                d.status = "Not saved. Check storage or shorten this item.".into();
                false
            }
        }
    }

    pub fn lock(&mut self) {
        #[cfg(windows)]
        {
            self.quick.clear();
            self.clipboard.clear_now();
        }
        self.passkeys = Default::default();
        self.cancel_setup();
        let saved = self.flush_drafts(true);
        self.note = None;
        self.draft = None;
        self.toast = None;
        self.compact_drawer = false;
        self.focus_search = false;
        self.focus_sections = false;
        self.focus_toggle = false;
        self.last_section = "login".into();
        self.alphabetical = false;
        self.pinned_only = false;
        // TextEdit undo histories are scoped to the unlocked session.
        self.ctx.memory_mut(|memory| {
            if let Some(id) = memory.focused() {
                memory.surrender_focus(id);
            }
            memory.data.clear();
        });
        if let Some(h) = self.hub.take() {
            h.stop();
        }
        self.modal = None;
        self.revealed.clear();
        self.pane = Pane::Empty;
        self.page = Page::Notes;
        self.history.clear();
        self.query.clear();
        self.folder_query.clear();
        self.generator.output.zeroize();
        *self.shared.lock().unwrap() = None;
        self.gate = Gate {
            error: if saved {
                String::new()
            } else {
                "The last edit could not be saved before locking. The previous saved vault remains."
                    .into()
            },
            failures: self.gate.failures,
            retry_after: self.gate.retry_after,
            ..Gate::default()
        };
    }

    fn after_unlock(&mut self, o: Opened) {
        match Unlocked::new(
            &self.paths,
            o,
            self.setup.pending.as_ref().map(|r| &r.state),
        ) {
            Ok(v) => {
                self.setup.pending = None;
                *self.shared.lock().unwrap() = Some(v);
                self.gate = Gate::default();
                self.page = if self.settings.open_notes {
                    Page::Notes
                } else {
                    Page::Vault("login".into())
                };
                self.history.clear();
                self.last_input = Instant::now();
                self.start_sync();
            }
            Err(e) => {
                self.gate.busy = false;
                self.gate.error = if e.contains("already exists") {
                    e
                } else {
                    "Could not save the notebook. Check available storage and try again.".into()
                };
            }
        }
    }

    pub fn start_sync(&mut self) {
        if let Some(h) = self.hub.take() {
            h.stop();
        }
        let state = {
            let g = self.shared.lock().unwrap();
            let Some(v) = g.as_ref() else { return };
            let name = hostname();
            let state = v.load_sync_state(&name);
            if !self.paths.sync().exists() {
                let _ = v.save_sync_state(&state);
            }
            state
        };
        if !state.enabled {
            return;
        }
        let tx = self.sync_tx.clone();
        let ctx = self.ctx.clone();
        let notify = move |e: Event| {
            let _ = tx.send(e);
            ctx.request_repaint();
        };
        // Debug builds can skip listening so interface checks do not trigger firewall prompts.
        let listen = !(cfg!(debug_assertions) && std::env::var_os("CAIRN_NO_LISTEN").is_some());
        self.hub = Some(Hub::start(
            Arc::new(Host(self.shared.clone())),
            state,
            notify,
            listen,
        ));
    }

    fn poll(&mut self) {
        while let Ok(w) = self.work_rx.try_recv() {
            self.handle_work(w);
        }
        while let Ok(e) = self.setup.rx.try_recv() {
            self.setup_event(e);
        }
        while let Ok(e) = self.sync_rx.try_recv() {
            match e {
                Event::Pairing { conn, name, code } => {
                    self.modal = Some(Modal::Pair { conn, name, code })
                }
                Event::Paired { name } => {
                    if self.pairing_dialog_open() {
                        self.modal = None;
                    }
                    self.toast(&format!("Paired with {name}. Syncing now."));
                }
                Event::PairFailed { reason } => {
                    if self.pairing_dialog_open() {
                        self.modal = None;
                    }
                    self.notice("Pairing did not finish", &reason);
                }
                Event::VaultUpdated | Event::Status => {}
            }
        }
    }

    fn pairing_dialog_open(&self) -> bool {
        match &self.modal {
            Some(Modal::Pair { .. }) => true,
            Some(Modal::Notice { title, .. }) => title.starts_with("Waiting for the other device"),
            _ => false,
        }
    }

    fn handle_work(&mut self, w: Work) {
        match w {
            Work::Opened(_, _, ticket) if ticket != self.work_epoch => {}
            Work::Opened(Ok(o), _, _) => self.after_unlock(o),
            Work::Opened(Err(_), creating, _) => {
                self.gate.busy = false;
                self.gate.failures += 1;
                let wait =
                    Duration::from_millis((1000u64 << self.gate.failures.min(5)).min(30_000));
                self.gate.retry_after = Some(Instant::now() + wait);
                self.gate.error = if creating {
                    "Could not create the notebook.".into()
                } else {
                    "Could not open the notebook. Check the password and that the backup is complete.".into()
                };
            }
            Work::Verified(ok, after) => {
                if !ok {
                    self.gate.failures += 1;
                    if let Some(Modal::Password(p)) = &mut self.modal {
                        p.working = false;
                        p.error = "Incorrect password. Wait a moment and try again.".into();
                    }
                    return;
                }
                self.gate.failures = 0;
                self.modal = None;
                self.after_verify(after);
            }
            Work::NewKey(key, salt) => {
                let shared = self.shared.clone();
                let mut g = shared.lock().unwrap();
                let Some(v) = g.as_mut() else { return };
                match v.rekey(key, salt) {
                    Ok(()) => {
                        drop(g);
                        self.lock();
                        self.notice(
                            "Password changed",
                            "Unlock with the new password. Older backups keep their original password. Paired devices stay paired.",
                        );
                    }
                    Err(_) => {
                        if let Some(Modal::Password(p)) = &mut self.modal {
                            p.working = false;
                            p.error =
                                "Could not save. The previous password remains in use.".into();
                        }
                    }
                }
            }
            Work::TransferKey(id, key, salt) => {
                self.modal = None;
                let sealed = {
                    let g = self.shared.lock().unwrap();
                    let Some(v) = g.as_ref() else { return };
                    let Some(n) = v.find(&id) else { return };
                    cairn_core::codec::encode(std::slice::from_ref(n))
                        .ok()
                        .map(Zeroizing::new)
                        .and_then(|plain| crypto::encrypt(&plain, &key, &salt).ok())
                };
                match sealed {
                    Some(bytes) => {
                        self.save_file("Cairn-item.cairn", "Cairn encrypted file", "cairn", &bytes)
                    }
                    None => self.notice("Could not prepare copy", "Check the item and vault size."),
                }
            }
            Work::Imported(Ok(items)) => {
                let skipped = {
                    let g = self.shared.lock().unwrap();
                    let Some(v) = g.as_ref() else { return };
                    items.iter().filter(|n| v.find(&n.id).is_some()).count()
                };
                self.modal = Some(Modal::Import { items, skipped });
            }
            Work::Imported(Err(_)) => {
                if let Some(Modal::Password(p)) = &mut self.modal {
                    p.working = false;
                    p.error =
                        "Could not open file. Check its password and that the copy is complete."
                            .into();
                }
            }
        }
    }

    pub fn save_file(&mut self, name: &str, label: &str, ext: &str, bytes: &[u8]) {
        let Some(path) = rfd::FileDialog::new()
            .set_file_name(name)
            .add_filter(label, &[ext])
            .save_file()
        else {
            return;
        };
        match cairn_core::store::write_export(&path, bytes) {
            Ok(()) => self.toast("Saved"),
            Err(_) => self.notice(
                "Could not save file",
                "Check the destination and try again.",
            ),
        }
    }

    /// Runs Argon2 off the interface thread.
    pub fn spawn(&self, job: impl FnOnce() -> Work + Send + 'static) {
        let tx = self.work_tx.clone();
        let ctx = self.ctx.clone();
        std::thread::spawn(move || {
            let _ = tx.send(job());
            ctx.request_repaint();
        });
    }

    pub fn verify(&mut self, title: &str, after: AfterVerify) {
        self.modal = Some(Modal::Password(PasswordPrompt {
            title: title.into(),
            purpose: Purpose::Verify(after),
            first: Zeroizing::new(String::new()),
            second: Zeroizing::new(String::new()),
            error: String::new(),
            working: false,
        }));
    }

    fn security_checks(&mut self, ctx: &egui::Context) {
        let input =
            ctx.input(|i| !i.events.is_empty() || i.pointer.is_moving() || i.pointer.any_down());
        if !self.unlocked() {
            return;
        }
        let minimised = ctx.input(|i| i.viewport().minimized.unwrap_or(false));
        let idle =
            self.last_input.elapsed() >= Duration::from_secs(self.settings.idle_minutes * 60);
        let mut locked = false;
        if self.last_os_check.elapsed() >= Duration::from_secs(2) {
            self.last_os_check = Instant::now();
            locked = platform::session_locked();
        }
        if idle || locked || (minimised && self.settings.lock_minimised) {
            self.lock();
        } else if input
            && (!cfg!(windows)
                || ctx.input(|i| {
                    i.focused
                        && (i.pointer.is_moving()
                            || i.pointer.any_down()
                            || i.events.iter().any(|ev| {
                                matches!(
                                    ev,
                                    egui::Event::Key { pressed: true, .. }
                                        | egui::Event::Text(_)
                                        | egui::Event::MouseWheel { .. }
                                        | egui::Event::Paste(_)
                                )
                            }))
                }))
        {
            self.last_input = Instant::now();
        }
    }

    fn autosave(&mut self) {
        let due = |t: &Option<Instant>| {
            t.map(|t| t.elapsed() >= Duration::from_millis(600))
                .unwrap_or(false)
        };
        let item_due = self
            .draft
            .as_ref()
            .is_some_and(|d| due(&d.dirty_at) && !d.status.starts_with("Not saved"));
        let note_due = self
            .note
            .as_ref()
            .is_some_and(|n| due(&n.dirty_at) && !n.status.starts_with("Not saved"));
        if item_due || note_due {
            self.flush_drafts(false);
        }
        let now = Instant::now();
        self.revealed
            .retain(|_, t| now.duration_since(*t) < Duration::from_secs(15));
    }

    fn rail(&mut self, ui: &mut Ui) {
        ui.vertical_centered(|ui| {
            ui.add_space(14.0);
            let (r, _) = ui.allocate_exact_size(Vec2::splat(34.0), Sense::hover());
            theme::mark(ui.painter(), r);
            ui.add_space(18.0);
            let current = self.page.destination();
            for (i, label) in DESTINATIONS.iter().enumerate() {
                let active = *label == current;
                let (rect, resp) = ui.allocate_exact_size(Vec2::new(72.0, 62.0), Sense::click());
                let fill = if active {
                    SELECTED
                } else if resp.hovered() {
                    PAPER
                } else {
                    WHITE
                };
                ui.painter().rect_filled(rect, 18.0, fill);
                let colour = if active { GREEN } else { MUTED };
                let icon = egui::Rect::from_center_size(
                    rect.center() - Vec2::new(0.0, 9.0),
                    Vec2::splat(24.0),
                );
                theme::nav_icon(ui.painter(), icon, i, colour);
                ui.painter().text(
                    rect.center() + Vec2::new(0.0, 17.0),
                    egui::Align2::CENTER_CENTER,
                    *label,
                    if active {
                        theme::bold(11.0)
                    } else {
                        theme::sans(11.0)
                    },
                    colour,
                );
                if resp.has_focus() {
                    ui.painter().rect_stroke(
                        rect,
                        18.0,
                        egui::Stroke::new(2.0, GREEN),
                        egui::StrokeKind::Inside,
                    );
                }
                let resp = resp.on_hover_cursor(egui::CursorIcon::PointingHand);
                resp.widget_info(|| {
                    egui::WidgetInfo::selected(egui::Role::Button, true, active, *label)
                });
                if resp.clicked() {
                    self.navigate(Nav::Destination(label.to_string()));
                }
                ui.add_space(6.0);
            }
        });
    }

    pub fn open_destination(&mut self, label: &str) {
        let page = match label {
            "Folders" => Page::Folders,
            "Notes" => Page::Notes,
            "Codes" => Page::Codes,
            "Tools" => Page::Tools,
            "Settings" => Page::Settings,
            _ => Page::Vault(self.last_section.clone()),
        };
        self.go(page);
    }

    /// The page header used by top-level destinations: serif title, Settings and Lock.
    pub fn header(&mut self, ui: &mut Ui, title: &str, subtitle: &str) {
        ui.horizontal(|ui| {
            if ui.available_width() < 465.0 {
                ui.spacing_mut().button_padding.x = 9.0;
                ui.spacing_mut().item_spacing.x = 5.0;
            }
            if matches!(self.page, Page::Vault(_)) {
                let docked = ui.ctx().content_rect().width() >= 1100.0;
                let toggle = theme::small(
                    ui,
                    if docked && self.sections_open {
                        "Hide sections"
                    } else {
                        "Sections"
                    },
                )
                .on_hover_text("Toggle vault sections (Ctrl+B)");
                if std::mem::take(&mut self.focus_toggle) {
                    toggle.request_focus();
                }
                if toggle.clicked() {
                    self.toggle_sections(docked);
                }
            }
            let size = if ui.available_width() < 390.0 {
                22.0
            } else {
                30.0
            };
            theme::heading(ui, title, size);
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                if theme::small(ui, "Lock").clicked() {
                    self.deferred.push(Deferred::Lock);
                }
                if title != "Settings" && theme::small(ui, "Settings").clicked() {
                    self.deferred.push(Deferred::Nav(Nav::Go(Page::Settings)));
                }
                if ui.available_width() > 145.0
                    && let Some(h) = &self.hub
                {
                    let status = h.status();
                    let live = status.iter().filter(|p| p.connected).count();
                    if !status.is_empty() {
                        let label = if live > 0 {
                            format!("● Synced with {live}")
                        } else {
                            "○ Not connected".into()
                        };
                        let r = ui.add(
                            egui::Label::new(
                                RichText::new(label)
                                    .font(theme::sans(12.0))
                                    .color(if live > 0 { GREEN } else { MUTED }),
                            )
                            .sense(Sense::click()),
                        );
                        if r.on_hover_text("Devices and sync").clicked() {
                            self.deferred.push(Deferred::Nav(Nav::Go(Page::Devices)));
                        }
                    }
                }
            });
        });
        if !subtitle.is_empty() {
            theme::muted(ui, subtitle);
        }
        ui.add_space(12.0);
    }

    /// Sub-page header with Back, as the phone's `pageHeading`.
    pub fn sub_header(&mut self, ui: &mut Ui, title: &str, caption: &str) {
        ui.horizontal(|ui| {
            if theme::small(ui, "‹ Back").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Back));
            }
            ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                theme::muted(ui, caption);
            });
        });
        ui.add_space(12.0);
        theme::heading(ui, title, 30.0);
        ui.add_space(10.0);
    }

    fn gate_ui(&mut self, ui: &mut Ui) {
        let existing = self.paths.vault().exists();
        let importing = self.gate.importing.is_some();
        let creating = !existing && !importing;
        if creating && !self.setup.joining && !self.gate.create_new {
            self.setup_choices(ui);
            return;
        }
        if creating && self.setup.joining {
            self.setup_gate(ui);
            return;
        }
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.vertical_centered(|ui| {
                ui.set_max_width(440.0);
                ui.add_space((ui.available_height() * 0.12).max(24.0));
                ui.vertical(|ui| {
                    theme::brand(ui, "ENCRYPTED STORAGE");
                    ui.add_space(30.0);
                    let label = if importing { "RESTORE NOTEBOOK" } else if existing { "NOTEBOOK LOCKED" } else { "WELCOME" };
                    ui.label(RichText::new(label).font(theme::bold(11.0)).color(GREEN).extra_letter_spacing(1.4));
                    ui.add_space(10.0);
                    theme::heading(
                        ui,
                        if importing {
                            "Open your\ntransferred notes"
                        } else if existing {
                            "Welcome back"
                        } else {
                            "Create your vault"
                        },
                        38.0,
                    );
                    ui.add_space(12.0);
                    theme::text(
                        ui,
                        if importing {
                            "Enter the password used on your other device."
                        } else if existing {
                            "Unlock your notes and passwords on this computer."
                        } else {
                            "Use at least 12 characters. Choose a unique password you can remember. It cannot be reset."
                        },
                        16.0,
                        MUTED,
                    );
                    ui.add_space(20.0);
                    let enter = ui.input(|i| i.key_pressed(egui::Key::Enter));
                    let r = theme::input(ui, &mut self.gate.password, "Password", true, 1024);
                    if !self.gate.focused {
                        r.request_focus();
                        self.gate.focused = true;
                    }
                    let mut submit = enter && (r.lost_focus() || r.has_focus());
                    if creating {
                        ui.add_space(4.0);
                        let c = theme::input(ui, &mut self.gate.confirm, "Confirm password", true, 1024);
                        if submit {
                            c.request_focus();
                            submit = false;
                        } else {
                            submit = enter && (c.lost_focus() || c.has_focus());
                        }
                    }
                    ui.add_space(4.0);
                    if !self.gate.error.is_empty() {
                        theme::text(ui, &self.gate.error, 14.0, if self.gate.busy { MUTED } else { RED });
                    }
                    ui.add_space(6.0);
                    let label = if creating { "Create notebook" } else { "Unlock notebook" };
                    submit |= theme::full(ui, label, true).clicked();
                    if submit && !self.gate.busy {
                        self.submit_gate(creating);
                    }
                    ui.add_space(16.0);
                    if creating && !self.gate.busy && theme::full(ui, "Back to setup", false).clicked() {
                        self.gate = Gate { failures: self.gate.failures, retry_after: self.gate.retry_after, ..Gate::default() };
                    }
                    if importing && theme::full(ui, "Cancel restore", false).clicked() {
                        self.cancel_setup();
                        self.gate.importing = None;
                    }
                    ui.add_space(16.0);
                    theme::text(
                        ui,
                        if creating {
                            "Keep your password somewhere safe. Losing it means losing access to your notes."
                        } else {
                            "Cairn locks with your computer and according to your idle and minimise settings."
                        },
                        13.0,
                        MUTED,
                    );
                });
            });
        });
    }

    pub(crate) fn submit_gate(&mut self, creating: bool) {
        if let Some(t) = self.gate.retry_after
            && Instant::now() < t
        {
            self.gate.error = "Wait a moment before trying again.".into();
            return;
        }
        if creating {
            let valid = self.gate.password.chars().count() >= 12;
            if *self.gate.password != *self.gate.confirm || !valid {
                self.gate.error = if *self.gate.password != *self.gate.confirm {
                    "The passwords do not match.".into()
                } else {
                    "Use at least 12 characters. Several random words work well.".into()
                };
                return;
            }
        }
        let password = std::mem::take(&mut self.gate.password);
        self.gate.confirm.zeroize();
        let sealed = if creating {
            None
        } else if let Some(b) = self.gate.importing.clone() {
            Some(b)
        } else {
            match self.paths.vault().read() {
                Ok(b) => Some(b),
                Err(_) => {
                    self.gate.error = "The notebook file could not be read.".into();
                    return;
                }
            }
        };
        self.gate.busy = true;
        self.gate.error = if creating {
            "Creating notebook…".into()
        } else {
            "Opening notebook…".into()
        };
        let imported = self.gate.importing.clone();
        let ticket = self.work_epoch;
        self.spawn(move || {
            let opened = vault::open(password, sealed).map(|mut o| {
                if let Some(file) = imported {
                    o.sealed = Some(file);
                }
                o
            });
            Work::Opened(opened, creating, ticket)
        });
    }

    fn shortcuts(&mut self, ctx: &egui::Context) {
        use egui::{Key, Modifiers};
        let pressed = |k| ctx.input_mut(|i| i.consume_key(Modifiers::CTRL, k));
        if pressed(Key::L) {
            self.lock();
            return;
        }
        if self.modal.is_some() {
            return;
        }
        if matches!(self.page, Page::Vault(_)) && pressed(Key::B) {
            self.toggle_sections(ctx.content_rect().width() >= 1100.0);
            return;
        }
        if self.compact_drawer {
            return;
        }
        if ctx.input_mut(|i| i.consume_key(Modifiers::NONE, Key::Escape)) {
            if matches!(self.page, Page::Vault(_))
                && self.sections_open
                && ctx.content_rect().width() >= 1100.0
                && self.pane == Pane::Empty
            {
                self.toggle_sections(true);
            } else {
                self.navigate(Nav::Back);
            }
            return;
        }
        for (index, key) in [Key::Num1, Key::Num2, Key::Num3, Key::Num4, Key::Num5]
            .iter()
            .enumerate()
        {
            if pressed(*key) {
                self.navigate(Nav::Destination(DESTINATIONS[index].into()));
                return;
            }
        }
        if self.page == Page::Notes && pressed(Key::N) {
            self.navigate(Nav::NewNote);
        }
        if self.note.is_some() && pressed(Key::S) {
            self.flush_drafts(false);
        }
        if pressed(Key::F)
            && matches!(
                self.page,
                Page::Notes | Page::Vault(_) | Page::Codes | Page::Folder(_)
            )
        {
            let width = ctx.content_rect().width();
            let dock = matches!(self.page, Page::Vault(_)) && self.sections_open && width >= 1100.0;
            let list_hidden = if self.page == Page::Notes {
                width < 1010.0
            } else {
                width < 910.0 || (dock && width < 1150.0)
            };
            if list_hidden {
                if self.note.is_some() {
                    self.navigate(Nav::Note(None));
                } else if self.pane != Pane::Empty {
                    self.navigate(Nav::Pane(Pane::Empty));
                }
            }
            self.focus_search = true;
        }
    }

    // Take egui's native selection output before eframe forwards it to the normal clipboard.
    fn protect_selection(&mut self, ctx: &egui::Context) {
        let mut selection = None;
        ctx.output_mut(|output| {
            output.commands.retain_mut(|cmd| {
                if let egui::OutputCommand::CopyText(text) = cmd {
                    selection = Some(Zeroizing::new(std::mem::take(text)));
                    false
                } else {
                    true
                }
            });
        });
        if self.modal.is_none()
            && self.unlocked()
            && let Some(value) = selection
            && !value.is_empty()
        {
            self.copy_secret(&value);
        }
    }

    fn run_deferred(&mut self) {
        for d in std::mem::take(&mut self.deferred) {
            match d {
                #[cfg(windows)]
                Deferred::Row(id, action) => self.row_action(id, action),
                Deferred::Nav(n) => self.navigate(n),
                Deferred::Lock => self.lock(),
                Deferred::RemovePeer(k) => {
                    if let Some(h) = &self.hub {
                        h.remove_peer(&k)
                    }
                }
                Deferred::Rename(n) => {
                    if let Some(h) = &self.hub {
                        h.rename(&n);
                    }
                    self.start_sync();
                }
                Deferred::StartSync => self.start_sync(),
            }
        }
    }

    fn content(&mut self, ui: &mut Ui) {
        let shared = self.shared.clone();
        match self.page.clone() {
            Page::Devices => self.devices(ui),
            Page::Settings => self.settings_page(ui),
            Page::Passkeys => self.passkeys_page(ui),
            Page::Generator => self.generator_page(ui),
            page => {
                let mut g = shared.lock().unwrap();
                let Some(v) = g.as_mut() else { return };
                match page {
                    Page::Vault(section) => self.vault_page(ui, v, &section),
                    Page::Codes => self.codes_page(ui, v),
                    Page::Folders => self.folders_page(ui, v),
                    Page::Folder(name) => self.folder_page(ui, v, &name),
                    Page::Notes => self.notes_page(ui, v),
                    Page::Tools => self.tools_page(ui, v),
                    Page::Health => self.health_page(ui, v),
                    Page::DueDates => self.due_page(ui, v),
                    _ => {}
                }
            }
        }
    }

    fn show_toast(&mut self, ctx: &egui::Context) {
        let Some((msg, at)) = &self.toast else { return };
        if at.elapsed() > Duration::from_secs(4) {
            self.toast = None;
            return;
        }
        egui::Area::new(egui::Id::unique("toast"))
            .anchor(egui::Align2::CENTER_BOTTOM, Vec2::new(0.0, -24.0))
            .show(ctx, |ui| {
                egui::Frame::new()
                    .fill(INK)
                    .corner_radius(CornerRadius::same(14))
                    .inner_margin(Margin::symmetric(18, 10))
                    .show(ui, |ui| {
                        ui.label(
                            RichText::new(msg.as_str())
                                .font(theme::sans(14.0))
                                .color(WHITE),
                        );
                    });
            });
        ctx.request_repaint_after(Duration::from_millis(500));
    }
}

impl eframe::App for App {
    #[cfg(windows)]
    fn logic(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        self.quick_logic(ctx, frame);
    }

    fn ui(&mut self, ui: &mut Ui, frame: &mut eframe::Frame) {
        if !self.protected {
            platform::protect_window(frame);
            self.protected = true;
        }
        self.draw(ui);
    }

    fn on_exit(&mut self, _gl: Option<&eframe::glow::Context>) {
        self.lock();
        #[cfg(windows)]
        self.quick.stop();
        self.clipboard.clear_now();
    }
}

impl App {
    fn draw(&mut self, ui: &mut Ui) {
        let ctx = ui.ctx().clone();
        self.poll();
        self.security_checks(&ctx);
        if self.unlocked() {
            self.shortcuts(&ctx);
        }
        // Cut must never delete a selection before a cancelled or failed clipboard write.
        ctx.input_mut(|i| i.events.retain(|event| !matches!(event, egui::Event::Cut)));
        let unlocked = self.unlocked();
        if unlocked {
            self.autosave();
            egui::Panel::left("rail")
                .exact_size(92.0)
                .resizable(false)
                .frame(
                    egui::Frame::new()
                        .fill(WHITE)
                        .stroke(egui::Stroke::new(1.0, LINE)),
                )
                .show(ui, |ui| self.rail(ui));
        }
        egui::CentralPanel::default()
            .frame(
                egui::Frame::new()
                    .fill(PAPER)
                    .inner_margin(Margin::symmetric(28, 20)),
            )
            .show(ui, |ui| {
                if unlocked {
                    self.content(ui);
                } else {
                    self.gate_ui(ui);
                }
            });
        self.protect_selection(&ctx);
        self.modals(&ctx);
        // No secondary modal content should bypass the protected clipboard.
        ctx.output_mut(|out| {
            out.commands.retain(|cmd| {
                !matches!(
                    cmd,
                    egui::OutputCommand::CopyText(_) | egui::OutputCommand::TextSelectionSettled(_)
                )
            })
        });
        self.show_toast(&ctx);
        self.run_deferred();
        if let Some(wait) = self.clipboard.tick() {
            ctx.request_repaint_after(wait);
        }
        if self.unlocked() {
            // Codes count down and idle locking needs a clock even without input.
            let writing =
                self.note
                    .as_ref()
                    .is_some_and(|n| n.dirty_at.is_some() && !n.status.starts_with("Not saved"))
                    || self.draft.as_ref().is_some_and(|d| {
                        d.dirty_at.is_some() && !d.status.starts_with("Not saved")
                    });
            ctx.request_repaint_after(Duration::from_millis(if writing { 200 } else { 1000 }));
        }
        if self.gate.busy {
            ctx.request_repaint_after(Duration::from_millis(100));
        }
    }
}

pub fn pick_cairn_file() -> Option<Vec<u8>> {
    let path = rfd::FileDialog::new()
        .add_filter("Cairn encrypted file", &["cairn"])
        .pick_file()?;
    let mut f = std::fs::File::open(path).ok()?;
    cairn_core::store::read_bounded(&mut f).ok()
}

pub fn hostname() -> String {
    let n = std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .unwrap_or_default();
    let n = if n.is_empty() {
        std::fs::read_to_string("/etc/hostname")
            .map(|s| s.trim().to_string())
            .unwrap_or_default()
    } else {
        n
    };
    if n.is_empty() {
        "Cairn computer".into()
    } else {
        n.chars().take(60).collect()
    }
}

pub fn date(ms: i64) -> String {
    let fmt = time::macros::format_description!(
        "[day padding:none] [month repr:short] [year] · [hour]:[minute]"
    );
    let offset = time::UtcOffset::current_local_offset().unwrap_or(time::UtcOffset::UTC);
    time::OffsetDateTime::from_unix_timestamp(ms / 1000)
        .map(|t| t.to_offset(offset).format(&fmt).unwrap_or_default())
        .unwrap_or_default()
}

#[cfg(test)]
#[path = "interaction_tests.rs"]
mod interaction_tests;
