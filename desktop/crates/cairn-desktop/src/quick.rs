//! Windows notification area and Quick Search. Only the app thread can read vault records.
//! The native surface holds up to eight display rows, never a second vault or a saved password.
use super::*;
use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use std::{ffi::c_void, path::Path, ptr};

unsafe extern "C" {
    fn cq_start(hwnd: isize, wake: extern "C" fn(*mut c_void), data: *mut c_void) -> bool;
    fn cq_stop();
    fn cq_config(close: bool, min: bool, mods: u32, key: u32) -> i32;
    fn cq_event() -> i32;
    fn cq_show() -> bool;
    fn cq_hide();
    fn cq_open();
    fn cq_background();
    fn cq_row(i: i32, title: *const u16, detail: *const u16);
    fn cq_results(total: i32, current: i32, selected: i32, count: i32, show: bool, expanded: bool);
    fn cq_message(msg: *const u16, confirm: bool);
    fn cq_edit(title: *const u16, user: *const u16);
    fn cq_dirty() -> bool;
    fn cq_read(i: i32, out: *mut u16, n: i32) -> i32;
}

fn wide(s: &str) -> Zeroizing<Vec<u16>> {
    Zeroizing::new(s.encode_utf16().chain([0]).collect())
}
fn read(i: i32) -> Zeroizing<String> {
    let mut buf = Zeroizing::new(vec![0u16; 16386]);
    let len = unsafe { cq_read(i, buf.as_mut_ptr(), buf.len() as i32) };
    Zeroizing::new(String::from_utf16_lossy(&buf[..len as usize]))
}
fn message(msg: &str) {
    unsafe { cq_message(wide(msg).as_ptr(), false) }
}
extern "C" fn wake(ctx: *mut c_void) {
    // Box is stable until cq_stop removes the window subclass, on this same thread.
    unsafe { &*ctx.cast::<egui::Context>() }.request_repaint();
}

#[derive(Clone, Copy, PartialEq, Debug)]
struct Preferences {
    close: bool,
    min: bool,
    enabled: bool,
    mods: u32,
    key: u32,
}
impl Default for Preferences {
    fn default() -> Self {
        Self {
            close: false,
            min: false,
            enabled: false,
            mods: 3,
            key: 32,
        }
    }
}
impl Preferences {
    fn parse(text: &str) -> Self {
        let values: Vec<_> = text
            .split_whitespace()
            .map(str::parse::<u32>)
            .collect::<Result<_, _>>()
            .unwrap_or_default();
        match values.as_slice() {
            &[
                close @ 0..=1,
                min @ 0..=1,
                on @ 0..=1,
                mods @ (3 | 6 | 7),
                key @ (32 | 65..=90),
            ] => Self {
                close: close == 1,
                min: min == 1,
                enabled: on == 1,
                mods,
                key,
            },
            _ => Self::default(),
        }
    }
    fn encode(self) -> String {
        format!(
            "{} {} {} {} {}\n",
            self.close as u8, self.min as u8, self.enabled as u8, self.mods, self.key
        )
    }
    fn label(self) -> String {
        format!(
            "{} + {}",
            match self.mods {
                3 => "Ctrl + Alt",
                6 => "Ctrl + Shift",
                _ => "Ctrl + Alt + Shift",
            },
            if self.key == 32 {
                "Space".into()
            } else {
                (self.key as u8 as char).to_string()
            }
        )
    }
    fn apply(self) -> i32 {
        unsafe {
            cq_config(
                self.close,
                self.min,
                self.mods,
                if self.enabled { self.key } else { 0 },
            )
        }
    }
}
#[derive(Default)]
pub struct Quick {
    prefs: Preferences,
    ctx: Option<Box<egui::Context>>,
    error: &'static str,
    active: bool,
    expanded: bool,
    showing: bool,
    hidden: bool,
    index: usize,
    top: usize,
    ids: Vec<String>,
    version: u64,
    editing: bool,
    pending: Option<i32>,
    discard: Option<i32>,
}
impl Quick {
    #[allow(clippy::field_reassign_with_default)]
    pub fn load(dir: &Path) -> Self {
        let prefs = Preferences::parse(
            &std::fs::read_to_string(dir.join("quick-settings.txt")).unwrap_or_default(),
        );
        let mut quick = Self::default();
        quick.prefs = prefs;
        quick
    }
    #[allow(dead_code)]
    pub fn is_open(&self) -> bool {
        self.active
    }
    fn configure(&mut self) {
        self.error = match self.prefs.apply() {
            0 => "",
            1 => {
                self.prefs.min = false;
                self.prefs.close = false;
                if self.prefs.apply() != 0 {
                    self.prefs.enabled = false;
                }
                "Windows notification area unavailable. Check Explorer and try again."
            }
            2 => {
                self.prefs.enabled = false;
                "Shortcut unavailable or reserved. Choose another chord and enable again."
            }
            _ => "Windows integration unavailable.",
        };
    }
    pub fn clear(&mut self) {
        if self.ctx.is_some() {
            unsafe { cq_hide() }
        }
        self.active = false;
        self.expanded = false;
        self.showing = false;
        self.ids.clear();
        self.index = 0;
        self.top = 0;
        self.version = 0;
        self.editing = false;
        self.pending = None;
        self.discard = None;
    }
    pub fn stop(&mut self) {
        if self.ctx.is_some() {
            unsafe { cq_stop() };
            self.ctx = None;
        }
    }
    fn ready_to_leave(&mut self, action: i32) -> bool {
        if self.editing && unsafe { cq_dirty() } && self.discard != Some(action) {
            self.discard = Some(action);
            message("Unsaved changes. Repeat this action to discard or save to keep.");
            return false;
        }
        true
    }
    fn results(&mut self, v: &Unlocked, refresh: bool) {
        if refresh {
            self.pending = None;
            message("");
            let term = Zeroizing::new(read(0).to_lowercase());
            let terms: Vec<_> = term.split_whitespace().collect();
            self.showing = self.expanded || !terms.is_empty();
            let mut hits: Vec<_> = if !self.showing {
                Vec::new()
            } else {
                v.notes
                    .iter()
                    .filter(|n| matches_login(n, &terms))
                    .collect()
            };
            hits.sort_by_key(|n| (!n.pinned, std::cmp::Reverse(n.modified)));
            self.ids = hits.iter().map(|n| n.id.clone()).collect();
            self.version = v.version;
        }
        self.index = self.index.min(self.ids.len().saturating_sub(1));
        let limit = if self.expanded { 8 } else { 4 };
        self.top = self
            .top
            .min(self.index)
            .max(self.index.saturating_sub(limit - 1))
            .min(self.ids.len().saturating_sub(limit));
        let rows = self.ids.iter().skip(self.top).take(limit);
        let count = rows.clone().count();
        for (i, id) in rows.enumerate() {
            if let Some(n) = v.find(id) {
                let user = n.field("username");
                let domain = domain(n.field("url"));
                let detail = Zeroizing::new(match (user.is_empty(), domain.is_empty()) {
                    (false, false) => format!("{user}   ·   {domain}"),
                    _ => format!("{user}{domain}"),
                });
                unsafe {
                    cq_row(
                        i as i32,
                        wide(n.display_title()).as_ptr(),
                        wide(&detail).as_ptr(),
                    )
                }
            }
        }
        unsafe {
            cq_results(
                self.ids.len() as _,
                self.index as _,
                (self.index - self.top) as _,
                count as _,
                self.showing,
                self.expanded,
            )
        }
    }
}
impl Drop for Quick {
    fn drop(&mut self) {
        self.stop();
    }
}
fn domain(url: &str) -> &str {
    let authority = url
        .split_once("://")
        .map_or(url, |(_, s)| s)
        .split(['/', '?', '#'])
        .next()
        .unwrap_or("");
    let host = authority
        .rsplit('@')
        .next()
        .unwrap_or("")
        .split(':')
        .next()
        .unwrap_or("");
    if host.contains('.')
        && host
            .chars()
            .all(|c| c.is_alphanumeric() || c == '.' || c == '-')
    {
        host
    } else {
        ""
    }
}
fn matches_login(n: &Note, terms: &[&str]) -> bool {
    if n.kind != "login" || n.trashed_at != 0 {
        return false;
    }
    if terms.is_empty() {
        return true;
    }
    let fields = [
        n.display_title(),
        &n.tags,
        &n.folder,
        n.field("username"),
        n.field("email"),
        domain(n.field("url")),
    ];
    terms.iter().all(|term| {
        fields
            .iter()
            .any(|f| Zeroizing::new(f.to_lowercase()).contains(term))
    })
}
fn update(
    v: &mut Unlocked,
    id: &str,
    version: u64,
    title: &str,
    user: &str,
    password: &str,
) -> Result<(), &'static str> {
    if v.version != version || v.busy.contains(id) {
        return Err("Vault changed. Go back and reopen this login before editing.");
    }
    if title.trim().is_empty() {
        return Err("Enter a login title.");
    }
    let mut n = v
        .find(id)
        .filter(|n| matches_login(n, &[]))
        .cloned()
        .ok_or("Login unavailable.")?;
    if totp_problem(&n).is_some() {
        return Err("Check the authenticator settings in the full editor.");
    }
    n.title.zeroize();
    n.title.push_str(title);
    if n.field("username") != user {
        n.set_field("username", user.to_owned());
    }
    if !password.is_empty() {
        n.change_password(password);
    }
    n.modified = cairn_core::note::now_ms();
    v.upsert(n)
        .map_err(|_| "Save failed. Check storage or field lengths. Changes kept here.")
}
impl App {
    pub fn quick_settings(&mut self, ui: &mut Ui) {
        theme::section_label(ui, "QUICK SEARCH  /  WINDOWS");
        let old = self.quick.prefs;
        let p = &mut self.quick.prefs;
        ui.checkbox(&mut p.close, "Close to notification area");
        ui.checkbox(&mut p.min, "Minimise to notification area");
        theme::muted(
            ui,
            "Hiding follows Lock when minimised. Use the tray menu to exit.",
        );
        ui.checkbox(&mut p.enabled, "Enable global shortcut");
        let open = ui
            .horizontal_wrapped(|ui| {
                let mut clicked = false;
                egui::ComboBox::from_id_salt("quick-mod")
                    .selected_text(match p.mods {
                        3 => "Ctrl + Alt",
                        6 => "Ctrl + Shift",
                        _ => "Ctrl + Alt + Shift",
                    })
                    .show_ui(ui, |ui| {
                        for (value, label) in [
                            (3, "Ctrl + Alt"),
                            (6, "Ctrl + Shift"),
                            (7, "Ctrl + Alt + Shift"),
                        ] {
                            ui.selectable_value(&mut p.mods, value, label);
                        }
                    });
                egui::ComboBox::from_id_salt("quick-key")
                    .selected_text(if p.key == 32 {
                        "Space".into()
                    } else {
                        (p.key as u8 as char).to_string()
                    })
                    .show_ui(ui, |ui| {
                        ui.selectable_value(&mut p.key, 32, "Space");
                        for k in b'A'..=b'Z' {
                            ui.selectable_value(&mut p.key, k as u32, (k as char).to_string());
                        }
                    });
                if ui.button("Open Quick Search").clicked() {
                    clicked = true;
                }
                clicked
            })
            .inner;
        if *p != old {
            self.quick.configure();
            let path = self.paths.dir.join("quick-settings.txt");
            if std::fs::write(path, self.quick.prefs.encode()).is_err() {
                self.quick.error = "Preferences changed for this session only. Check storage.";
            }
        }
        if !self.quick.error.is_empty() {
            theme::text(ui, self.quick.error, 14., colour::red());
        } else if self.quick.prefs.enabled {
            theme::muted(
                ui,
                &format!(
                    "{} toggles Quick Search. Esc hides it.",
                    self.quick.prefs.label()
                ),
            );
        } else {
            theme::muted(
                ui,
                "Choose a key with modifiers. Modifier-only shortcuts are unavailable.",
            );
        }
        if open && self.quick.ctx.is_some() {
            self.quick_event(2);
        }
    }
    fn quick_open_main(&mut self) {
        self.quick.hidden = false;
        self.ctx
            .send_viewport_cmd(egui::ViewportCommand::Visible(true));
        self.ctx
            .send_viewport_cmd(egui::ViewportCommand::Minimized(false));
        unsafe { cq_open() }
        self.ctx.request_repaint();
    }
    pub(crate) fn expired(&self) -> bool {
        self.last_input.elapsed() >= Duration::from_secs(self.settings.idle_minutes * 60)
    }
    pub(super) fn quick_logic(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        if self.quick.ctx.is_none() {
            let Ok(h) = frame.window_handle() else {
                return;
            };
            let RawWindowHandle::Win32(w) = h.as_raw() else {
                return;
            };
            let mut cb = Box::new(ctx.clone());
            if !unsafe { cq_start(w.hwnd.get(), wake, ptr::from_mut(&mut *cb).cast()) } {
                return;
            }
            self.quick.ctx = Some(cb);
            self.quick.configure();
        }
        if self.unlocked()
            && (self.expired()
                || (self.quick.active || self.quick.hidden) && platform::session_locked())
        {
            self.lock();
        }
        for _ in 0..64 {
            let e = unsafe { cq_event() };
            if e == 0 {
                break;
            }
            self.quick_event(e);
        }
        if self.quick.hidden || ctx.input(|i| i.viewport().minimized == Some(true)) {
            self.poll();
            if self.unlocked() {
                if self.settings.lock_minimised || self.expired() || platform::session_locked() {
                    self.lock();
                } else {
                    self.autosave();
                }
            }
            if let Some(wait) = self.clipboard.tick() {
                ctx.request_repaint_after(wait);
            }
            ctx.request_repaint_after(Duration::from_millis(500));
        }
        if self.quick.active {
            ctx.request_repaint_after(Duration::from_millis(300));
            let g = self.shared.lock().unwrap();
            if let Some(v) = g.as_ref()
                && !self.quick.editing
                && self.quick.version != v.version
            {
                self.quick.results(v, true);
                message("Logins refreshed.");
            }
        }
    }

    // Numeric event ABI follows Event in quick.cpp. Every credential action rechecks the
    // session and version under the vault mutex. The native side never gets a vault pointer.
    pub(crate) fn quick_event(&mut self, e: i32) {
        if e == 20 {
            self.quick.discard = None;
            return;
        }
        if e == 3 || e == 19 {
            self.lock();
            return;
        }
        if e == 18 {
            self.quick.prefs.close = false;
            self.quick.prefs.min = false;
            self.quick.error = "Tray unavailable. Enable again after Explorer starts.";
            self.quick_open_main();
            return;
        }
        if e == 1 {
            if !self.quick.editing {
                self.quick.clear();
            }
            self.quick_open_main();
            return;
        }
        if e == 4 || e == 5 {
            if !self.quick.ready_to_leave(e) {
                return;
            }
            if self.pending_password()
                || self.modal.is_some()
                || self.gate.busy
                || !self.flush_drafts(false)
            {
                self.quick_open_main();
                self.toast("Finish the current action or save pending edits first.");
                return;
            }
            self.quick.clear();
            if e == 4 {
                self.lock();
                self.quick.stop();
                self.ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            } else {
                if self.settings.lock_minimised {
                    self.lock();
                }
                self.quick.hidden = true;
                self.ctx
                    .send_viewport_cmd(egui::ViewportCommand::Visible(false));
                unsafe { cq_background() }
            }
            return;
        }
        if (self.expired() || platform::session_locked()) && self.unlocked() {
            self.lock();
        }
        if !self.unlocked() {
            self.quick.clear();
            if e == 2 {
                self.quick_open_main();
            }
            return;
        }
        if e == 2 && self.quick.active || e == 15 {
            if self.quick.ready_to_leave(15) {
                self.quick.clear();
            }
            return;
        }
        if e != 2 && !self.quick.active {
            return;
        }
        let shared = self.shared.clone();
        let mut g = shared.lock().unwrap();
        let Some(v) = g.as_mut() else {
            return;
        };
        if self.expired() || platform::session_locked() {
            drop(g);
            self.lock();
            return;
        }
        let q = &mut self.quick;
        if e == 2 {
            q.active = true;
            q.results(v, true);
            if !unsafe { cq_show() } {
                q.clear();
                drop(g);
                self.quick_open_main();
                self.toast("Could not open Quick Search.");
            }
            return;
        }
        if e == 13 && q.editing {
            if !q.ready_to_leave(13) {
                return;
            }
            q.editing = false;
            q.discard = None;
            unsafe { cq_edit(ptr::null(), ptr::null()) }
            q.results(v, true);
            return;
        }
        if q.editing && e != 12 {
            return;
        }
        if e == 21 || e == 6 {
            if e == 21 {
                q.expanded = !q.expanded;
            } else if read(0).trim().is_empty() {
                q.expanded = false;
            }
            q.index = 0;
            q.results(v, true);
            return;
        }
        if v.version != q.version {
            if !q.editing {
                q.results(v, true);
            }
            message("Vault changed. Check the current login before continuing.");
            return;
        }
        if matches!(e, 7 | 8 | 100..=107) {
            q.pending = None;
            message("");
            q.index = match e {
                7 => q.index.saturating_sub(1),
                8 => q.index + 1,
                _ => q.top + (e - 100) as usize,
            };
            q.results(v, false);
            return;
        }
        let Some(id) = q.ids.get(q.index).cloned() else {
            return;
        };
        if v.busy.contains(&id) {
            message("Finish editing this login in Cairn first.");
            return;
        }
        let Some(n) = v.find(&id).filter(|n| matches_login(n, &[])) else {
            return;
        };
        match e {
            9 | 10 | 16 => {
                let which = if e == 16 {
                    let Some(field) = q.pending.take() else {
                        return;
                    };
                    self.clipboard.warned = true;
                    field
                } else {
                    e
                };
                let value = n.field(if which == 9 { "username" } else { "password" });
                if value.is_empty() {
                    message("No value saved for this field.");
                    return;
                }
                if !self.clipboard.warned {
                    q.pending = Some(which);
                    unsafe {
                        cq_message(
                            wide("Other apps can read the clipboard. Clears after 30 seconds.")
                                .as_ptr(),
                            true,
                        )
                    }
                } else if self.clipboard.copy(value) {
                    message(if which == 9 {
                        "Username copied. Clears in 30 seconds."
                    } else {
                        "Password copied. Clears in 30 seconds."
                    });
                    self.ctx.request_repaint_after(Duration::from_secs(30));
                } else {
                    message("Clipboard unavailable. Try again.");
                }
            }
            11 => {
                if q.pending.is_some() {
                    return;
                }
                let user = n.field("username");
                if [n.title.as_str(), user]
                    .iter()
                    .any(|s| s.contains(['\r', '\n', '\0']))
                    || n.title.encode_utf16().count() > 240
                    || user.encode_utf16().count() > 16384
                {
                    message("Use Open full for this login.");
                    return;
                }
                q.editing = true;
                unsafe { cq_edit(wide(&n.title).as_ptr(), wide(user).as_ptr()) }
            }
            12 if q.editing => {
                q.discard = None;
                match update(v, &id, q.version, &read(1), &read(2), &read(3)) {
                    Ok(()) => {
                        if let Some(h) = &self.hub {
                            h.local_changed();
                        }
                        q.editing = false;
                        unsafe { cq_edit(ptr::null(), ptr::null()) }
                        q.results(v, true);
                        message("Saved in Cairn.");
                    }
                    Err(msg) => message(msg),
                }
            }
            14 => {
                drop(g);
                if self.pending_password() || self.modal.is_some() || !self.flush_drafts(true) {
                    self.quick_open_main();
                    message("Finish the open action in Cairn first.");
                    return;
                }
                self.quick.clear();
                self.quick_open_main();
                self.go(Page::Vault("login".into()));
                self.navigate(Nav::Pane(Pane::Edit(id)));
            }
            _ => (),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn sample() -> (tempfile::TempDir, App, String) {
        let dir = tempfile::tempdir().unwrap();
        let mut app = App::with_paths(
            egui::Context::default(),
            Paths {
                dir: dir.path().into(),
            },
        );
        let opened = vault::open(Zeroizing::new("synthetic quick test".into()), None).unwrap();
        let mut v = Unlocked::new(&app.paths, opened, None).unwrap();
        let mut n = Note::new("login");
        n.title = "Google".into();
        n.tags = "work".into();
        n.set_field("username", "demo".into());
        n.set_field(
            "url",
            "https://user:excluded@accounts.example.org/path-only?q=test".into(),
        );
        n.change_password("secret-only");
        n.body = "body-only".into();
        let id = n.id.clone();
        v.upsert(n).unwrap();
        *app.shared.lock().unwrap() = Some(v);
        app.quick.active = true;
        app.quick.ids.push(id.clone());
        app.quick.version = 2;
        (dir, app, id)
    }
    #[test]
    fn settings_off_by_default_and_fail_closed() {
        let d = Preferences::default();
        assert!(!d.enabled && !d.close && !d.min);
        for invalid in [
            "",
            "1 1 1 3 0",
            "1 1 1 1 32",
            "1 1 1 3 123",
            "1 1 1 3 16",
            "1 1 1 3 17",
            "1 1 1 9 32",
        ] {
            assert_eq!(Preferences::parse(invalid), d);
        }
        let on = Preferences::parse("1 1 1 3 32");
        assert!(on.enabled && on.close && on.min);
        assert_eq!(Preferences::parse(&on.encode()), on);
    }
    #[test]
    fn empty_search_requires_expansion_and_resets_on_hide() {
        let (_dir, mut app, _) = sample();
        app.quick_event(6);
        assert!(app.quick.ids.is_empty() && !app.quick.showing);
        app.quick_event(21);
        assert!(app.quick.expanded && app.quick.ids.len() == 1);
        app.quick_event(21);
        assert!(app.quick.ids.is_empty());
        app.quick_event(21);
        app.quick_event(15);
        assert!(!app.quick.expanded && !app.quick.showing);
    }
    #[test]
    fn metadata_only() {
        let (_dir, app, id) = sample();
        let mut n = app
            .shared
            .lock()
            .unwrap()
            .as_ref()
            .unwrap()
            .find(&id)
            .unwrap()
            .clone();
        assert!(matches_login(
            &n,
            &["google", "demo", "accounts.example", "work"]
        ));
        for bad in ["secret-only", "body-only", "path-only", "excluded"] {
            assert!(!matches_login(&n, &[bad]));
        }
        n.trashed_at = 123;
        assert!(!matches_login(&n, &[]));
        n.trashed_at = 0;
        n.kind = "note".into();
        assert!(!matches_login(&n, &[]));
    }
    #[test]
    fn transaction_and_conflict() {
        let (_dir, app, id) = sample();
        let mut g = app.shared.lock().unwrap();
        let v = g.as_mut().unwrap();
        let ver = v.version;
        v.busy.insert(id.clone());
        assert!(update(v, &id, ver, "Test", "u", "").is_err());
        v.busy.remove(&id);
        assert!(update(v, &id, ver, " ", "u", "").is_err());
        update(v, &id, ver, "Firefox", "new", "").unwrap();
        assert_eq!(v.find(&id).unwrap().field("password"), "secret-only");
        assert!(update(v, &id, ver, "Stale", "u", "").is_err());
        update(v, &id, v.version, "Firefox", "new", "changed").unwrap();
        let opened = vault::open(
            Zeroizing::new("synthetic quick test".into()),
            Some(app.paths.vault().read().unwrap()),
        )
        .unwrap();
        let n = &opened.notes[0];
        assert_eq!(n.history.len(), 1);
        assert_eq!(n.field("password"), "changed");
        assert_eq!(n.tags, "work");
        assert_eq!(n.field("username"), "new");
    }
    #[test]
    fn verified_write_failure_keeps_both_copies() {
        let (_dir, app, id) = sample();
        let mut g = app.shared.lock().unwrap();
        let v = g.as_mut().unwrap();
        let before = app.paths.vault().read().unwrap();
        std::fs::create_dir(app.paths.dir.join("vault.new")).unwrap();
        let ver = v.version;
        assert!(update(v, &id, ver, "Test", "new", "new").is_err());
        assert_eq!(v.version, ver);
        assert_eq!(v.find(&id).unwrap().title, "Google");
        assert!(app.paths.vault().read().unwrap() == before);
    }
    #[test]
    fn idle_and_session_lock_clear_before_action() {
        for event in [3, 19, 9, 10, 11, 12, 16] {
            let (_dir, mut app, _) = sample();
            app.quick.editing = event == 12;
            app.quick.pending = Some(10);
            if event != 3 && event != 19 {
                app.last_input = Instant::now() - Duration::from_secs(3601);
            }
            app.quick_event(event);
            assert!(
                !app.unlocked()
                    && !app.quick.active
                    && app.quick.ids.is_empty()
                    && app.quick.pending.is_none()
            );
            assert!(!app.clipboard.warned && app.clipboard.tick().is_none());
        }
    }
    #[test]
    fn first_copy_requires_explicit_confirmation_and_hiding_cancels_it() {
        let (_dir, mut app, _) = sample();
        let last = app.last_input;
        app.quick_event(10);
        assert_eq!(app.quick.pending, Some(10));
        assert_eq!(app.last_input, last);
        app.quick_event(15);
        app.quick_event(16);
        assert!(
            app.quick.pending.is_none() && !app.clipboard.warned && app.clipboard.tick().is_none()
        );
    }
}
