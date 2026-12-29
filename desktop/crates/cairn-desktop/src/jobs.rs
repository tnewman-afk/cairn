//! File work off the interface thread, with progress and Cancel. Locking stops it, and anything
//! half done is removed.

use crate::app::{App, Modal, Pane, PasswordPrompt, Purpose, Work};
use crate::theme::{self, colour};
use cairn_core::files::{self, Files, Ref};
use cairn_core::note::{Attachment, now_ms};
use cairn_core::{bundle, codec};
use eframe::egui::{self, CornerRadius, Margin, Vec2};
use std::fs::File;
use std::io::{BufReader, BufWriter, Write};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::{Duration, Instant};
use zeroize::Zeroizing;

pub struct Job {
    pub ticket: u64,
    title: String,
    total: u64,
    done: Arc<AtomicU64>,
    stop: Arc<AtomicBool>,
    started: Instant,
}

impl Job {
    pub fn cancel(&self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

pub enum Finished {
    /// Files encrypted for an item, which is updated once the vault is available again.
    Added(String, Vec<Attachment>),
    Saved(String),
    /// A backup was written; some files were not on this computer and are missing from it.
    Backup(usize),
    /// An encrypted file was read and needs its password. `true` restores a new installation.
    Read(Vec<u8>, bool),
    Preview(String, crate::files_ui::Preview),
}

/// Files up to this size open inside Cairn.
pub const PREVIEW: u64 = 60 * 1024 * 1024;

impl App {
    fn run_job(
        &mut self,
        title: String,
        total: u64,
        work: impl FnOnce(files::Progress) -> Result<Finished, String> + Send + 'static,
    ) {
        if let Some(j) = &self.job {
            j.cancel();
        }
        self.job_ticket += 1;
        let ticket = self.job_ticket;
        let done = Arc::new(AtomicU64::new(0));
        let stop = Arc::new(AtomicBool::new(false));
        self.job = Some(Job {
            ticket,
            title,
            total,
            done: done.clone(),
            stop: stop.clone(),
            started: Instant::now(),
        });
        self.spawn(move || {
            let result = work(&mut |n| {
                done.store(n, Ordering::Relaxed);
                !stop.load(Ordering::Relaxed)
            });
            Work::Job(ticket, result)
        });
    }

    pub fn job_finished(&mut self, ticket: u64, result: Result<Finished, String>) {
        if self.job.as_ref().map(|j| j.ticket) != Some(ticket) {
            // Cancelled or locked meanwhile. Files already encrypted are swept at the next unlock.
            return;
        }
        self.job = None;
        match result {
            Err(e) => self.notice("That did not finish", &e),
            Ok(Finished::Added(id, made)) => {
                let shared = self.shared.clone();
                let mut g = shared.lock().unwrap();
                let Some(v) = g.as_mut() else { return };
                let Some(mut n) = v.find(&id).cloned() else {
                    self.notice("Files not added", "This item no longer exists.");
                    return;
                };
                let message = match &made[..] {
                    [one] => format!("{} added", one.name),
                    many => format!("{} files added", many.len()),
                };
                n.attachments.extend(made.iter().cloned());
                n.modified = now_ms();
                if self.store(v, n) {
                    // An open editor must keep the new files when it next saves.
                    if let Some(d) = self.draft.as_mut().filter(|d| d.id == id) {
                        d.note.attachments.extend(made);
                    }
                    self.toast(&message);
                }
            }
            Ok(Finished::Saved(message)) => self.toast(&message),
            Ok(Finished::Backup(missing)) => {
                self.settings.last_backup = now_ms() / 1000;
                self.settings.save(&self.paths);
                if missing == 0 {
                    self.toast("Encrypted backup saved");
                } else {
                    self.notice(
                        "Backup saved, with files missing",
                        &format!(
                            "{} not on this computer yet and could not be included. Sync first, then back up again.",
                            if missing == 1 {
                                "1 attached file is".to_string()
                            } else {
                                format!("{missing} attached files are")
                            }
                        ),
                    );
                }
            }
            Ok(Finished::Read(sealed, true)) => {
                self.gate = Default::default();
                self.gate.importing = Some(sealed);
            }
            Ok(Finished::Read(sealed, false)) => {
                self.modal = Some(Modal::Password(PasswordPrompt {
                    title: "Open encrypted file".into(),
                    purpose: Purpose::ImportFile(sealed),
                    first: Zeroizing::new(String::new()),
                    second: Zeroizing::new(String::new()),
                    error: String::new(),
                    working: false,
                }))
            }
            Ok(Finished::Preview(name, preview)) => {
                self.modal = Some(Modal::Preview { name, preview })
            }
        }
    }

    pub fn show_job(&mut self, ctx: &egui::Context) {
        let Some(job) = &self.job else { return };
        ctx.request_repaint_after(Duration::from_millis(100));
        // Quick work finishes without a card flashing past.
        if job.started.elapsed() < Duration::from_millis(300) {
            return;
        }
        let done = job.done.load(Ordering::Relaxed);
        let mut cancel = false;
        egui::Area::new(egui::Id::unique("job"))
            .anchor(egui::Align2::CENTER_BOTTOM, Vec2::new(0.0, -24.0))
            .order(egui::Order::Foreground)
            .show(ctx, |ui| {
                egui::Frame::new()
                    .fill(colour::surface())
                    .stroke(egui::Stroke::new(1.0, colour::line()))
                    .shadow(ui.visuals().popup_shadow)
                    .corner_radius(CornerRadius::same(16))
                    .inner_margin(Margin::symmetric(18, 14))
                    .show(ui, |ui| {
                        ui.set_width(380.0);
                        theme::strong(ui, &job.title, 15.0, colour::ink());
                        let share = if job.total > 0 {
                            (done as f32 / job.total as f32).min(1.0)
                        } else {
                            0.0
                        };
                        theme::progress(ui, share);
                        ui.horizontal(|ui| {
                            let amount = if job.total > 0 {
                                format!(
                                    "{} of {}",
                                    files::readable(done),
                                    files::readable(job.total)
                                )
                            } else {
                                files::readable(done)
                            };
                            theme::muted(ui, &amount);
                            ui.with_layout(
                                egui::Layout::right_to_left(egui::Align::Center),
                                |ui| cancel = theme::small(ui, "Cancel").clicked(),
                            );
                        });
                    });
            });
        if cancel {
            self.cancel_job();
            self.toast("Cancelled. Nothing was changed.");
        }
    }

    pub fn cancel_job(&mut self) {
        if let Some(j) = self.job.take() {
            j.cancel();
        }
    }

    /// Encrypts files into an item. The originals are left where they are.
    pub fn add_files(&mut self, id: &str, paths: Vec<PathBuf>) {
        if paths.is_empty() {
            return;
        }
        let (store, held) = {
            let g = self.shared.lock().unwrap();
            let Some(v) = g.as_ref() else { return };
            let Some(n) = v.find(id) else {
                drop(g);
                self.notice("Save this item first", "Give it a name, then add files.");
                return;
            };
            (v.files.clone(), n.attachments.len())
        };
        if held + paths.len() > codec::MAX_ATTACHMENTS {
            self.notice(
                "Too many files",
                &format!("An item can hold up to {} files.", codec::MAX_ATTACHMENTS),
            );
            return;
        }
        let mut total = 0;
        for p in &paths {
            match std::fs::metadata(p) {
                Ok(m) if m.is_dir() => {
                    self.notice(
                        "Folders can't be added",
                        "Choose the files inside, or compress the folder into one file first.",
                    );
                    return;
                }
                Ok(m) if m.len() > files::MAX_SIZE => {
                    self.notice("File is too large", "Each file can be up to 16 GB.");
                    return;
                }
                Ok(m) => total += m.len(),
                Err(_) => {
                    self.notice("Could not read file", "Check the file and try again.");
                    return;
                }
            }
        }
        let title = match &paths[..] {
            [one] => format!("Encrypting {}", name_of(one)),
            many => format!("Encrypting {} files", many.len()),
        };
        let id = id.to_string();
        self.run_job(title, total, move |progress| {
            let mut made: Vec<Attachment> = Vec::new();
            let mut before = 0;
            for p in &paths {
                let added = File::open(p).and_then(|f| {
                    store.add(&mut BufReader::with_capacity(1 << 20, f), &mut |n| {
                        progress(before + n)
                    })
                });
                match added {
                    Ok(r) => {
                        before += r.size;
                        made.push(r.attachment(&name_of(p), mime(p)));
                    }
                    Err(e) => {
                        for a in &made {
                            let _ = std::fs::remove_file(store.complete(&a.id));
                        }
                        return Err(format!("{} Nothing was changed.", explain(&e)));
                    }
                }
            }
            Ok(Finished::Added(id, made))
        });
    }

    fn attachment(&self, item: &str, file: &str) -> Option<(Files, Attachment)> {
        let g = self.shared.lock().unwrap();
        let v = g.as_ref()?;
        let a = v.find(item)?.attachments.iter().find(|a| a.id == file)?;
        Some((v.files.clone(), a.clone()))
    }

    /// Writes a readable copy of an attached file where the person chooses.
    pub fn export_file(&mut self, item: &str, file: &str) {
        let Some((store, a)) = self.attachment(item, file) else {
            return;
        };
        let Some(to) = rfd::FileDialog::new().set_file_name(&a.name).save_file() else {
            return;
        };
        let size = files::size(&a);
        self.run_job(format!("Saving {}", a.name), size, move |progress| {
            let mut write = || -> std::io::Result<()> {
                let mut out = BufWriter::with_capacity(1 << 20, File::create(&to)?);
                match Ref::of(&a) {
                    Some(r) => store.export(&r, &mut out, progress)?,
                    None => out.write_all(&a.data)?,
                }
                out.flush()?;
                out.get_ref().sync_all()
            };
            write()
                .map(|_| Finished::Saved("Saved. That copy is not encrypted.".into()))
                .map_err(|e| {
                    let _ = std::fs::remove_file(&to);
                    explain(&e)
                })
        });
    }

    pub fn preview_file(&mut self, item: &str, file: &str) {
        let Some((store, a)) = self.attachment(item, file) else {
            return;
        };
        let ctx = self.ctx.clone();
        self.run_job(format!("Opening {}", a.name), 0, move |_| {
            let bytes = match Ref::of(&a) {
                Some(r) => store.contents(&r, PREVIEW).map_err(|e| explain(&e))?,
                None => Zeroizing::new(a.data.clone()),
            };
            crate::files_ui::Preview::load(&ctx, &a.name, &bytes)
                .map(|p| Finished::Preview(a.name.clone(), p))
        });
    }

    pub fn save_backup(&mut self) {
        let (sealed, refs, store) = {
            let g = self.shared.lock().unwrap();
            let Some(v) = g.as_ref() else { return };
            let Ok(sealed) = v.backup() else {
                drop(g);
                self.notice("Could not create backup", "Check the vault and try again.");
                return;
            };
            (sealed, files::refs(&v.notes), v.files.clone())
        };
        let day = crate::app::day();
        self.write_bundle(&format!("Cairn-{day}.cairn"), sealed, refs, store, true);
    }

    /// Saves an encrypted vault or item together with its attached files.
    pub fn write_bundle(
        &mut self,
        name: &str,
        sealed: Vec<u8>,
        refs: Vec<Ref>,
        store: Files,
        backup: bool,
    ) {
        let Some(to) = rfd::FileDialog::new()
            .set_file_name(name)
            .add_filter("Cairn encrypted file", &["cairn"])
            .save_file()
        else {
            return;
        };
        let total = sealed.len() as u64
            + refs
                .iter()
                .filter(|r| store.has(r))
                .map(Ref::sealed_len)
                .sum::<u64>();
        self.run_job("Saving encrypted copy".into(), total, move |progress| {
            // Written beside the destination and moved into place, so an old backup survives a
            // failed new one.
            let part = to.with_extension("cairn-part");
            let mut write = || -> std::io::Result<usize> {
                let mut out = BufWriter::with_capacity(1 << 20, File::create(&part)?);
                let missing = bundle::write(&mut out, &sealed, &refs, &store, progress)?;
                out.flush()?;
                out.get_ref().sync_all()?;
                drop(out);
                std::fs::rename(&part, &to)?;
                Ok(missing)
            };
            match write() {
                Ok(missing) if backup => Ok(Finished::Backup(missing)),
                Ok(_) => Ok(Finished::Saved("Encrypted copy saved".into())),
                Err(e) => {
                    let _ = std::fs::remove_file(&part);
                    Err(explain(&e))
                }
            }
        });
    }

    /// Asks for a `.cairn` file and reads it, storing any attached files it carries.
    pub fn read_bundle(&mut self, restore: bool) {
        let Some(from) = rfd::FileDialog::new()
            .add_filter("Cairn encrypted file", &["cairn"])
            .pick_file()
        else {
            return;
        };
        let store = self.paths.files();
        let total = std::fs::metadata(&from).map(|m| m.len()).unwrap_or(0);
        self.run_job("Reading Cairn file".into(), total, move |progress| {
            File::open(&from)
                .and_then(|f| {
                    bundle::read(&mut BufReader::with_capacity(1 << 20, f), &store, progress)
                })
                .map(|sealed| Finished::Read(sealed, restore))
                .map_err(|_| "Choose a complete .cairn file made by Cairn.".into())
        });
    }

    /// Files dropped on the window go to the item that is open.
    pub fn take_drops(&mut self, ctx: &egui::Context) {
        let dropped: Vec<PathBuf> = ctx.input(|i| {
            i.raw
                .dropped_files
                .iter()
                .map(|f| f.path().to_path_buf())
                .filter(|p| !p.as_os_str().is_empty())
                .collect()
        });
        let target = match &self.pane {
            Pane::Detail(id) | Pane::Edit(id) => Some(id.clone()),
            _ => None,
        };
        if !dropped.is_empty() && self.modal.is_none() {
            match target {
                Some(id) => self.add_files(&id, dropped),
                None => self.toast("Open an item first, then drop files on it."),
            }
        } else if let Some(id) = target
            && ctx.input(|i| !i.raw.hovered_files.is_empty())
        {
            let name = self
                .shared
                .lock()
                .unwrap()
                .as_ref()
                .and_then(|v| v.find(&id).map(|n| n.display_title().to_string()))
                .unwrap_or_default();
            let area = ctx.content_rect();
            let painter = ctx.layer_painter(egui::LayerId::new(
                egui::Order::Foreground,
                egui::Id::unique("drop"),
            ));
            painter.rect_filled(area, 0.0, colour::paper().gamma_multiply(0.92));
            painter.rect_stroke(
                area.shrink(18.0),
                20.0,
                egui::Stroke::new(3.0, colour::green()),
                egui::StrokeKind::Inside,
            );
            painter.text(
                area.center(),
                egui::Align2::CENTER_CENTER,
                format!("Drop to encrypt into “{name}”"),
                theme::serif(28.0),
                colour::ink(),
            );
        }
    }
}

fn name_of(p: &std::path::Path) -> String {
    p.file_name()
        .map(|s| s.to_string_lossy().chars().take(200).collect())
        .unwrap_or_else(|| "file".into())
}

/// A type for the kinds of file that open inside the phone app.
fn mime(p: &std::path::Path) -> &'static str {
    let e = p
        .extension()
        .map(|e| e.to_string_lossy().to_lowercase())
        .unwrap_or_default();
    match e.as_str() {
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "webp" => "image/webp",
        "gif" => "image/gif",
        "pdf" => "application/pdf",
        "txt" | "md" | "log" | "csv" => "text/plain",
        _ => "",
    }
}

fn explain(e: &std::io::Error) -> String {
    match e.kind() {
        std::io::ErrorKind::StorageFull => "There is not enough free space.".into(),
        std::io::ErrorKind::NotFound => "The file has been moved or deleted.".into(),
        std::io::ErrorKind::PermissionDenied => "Windows or another program is blocking this file."
            .replace(
                "Windows",
                if cfg!(windows) {
                    "Windows"
                } else {
                    "The system"
                },
            ),
        _ => format!("{}.", e.to_string().trim_end_matches('.')),
    }
}
