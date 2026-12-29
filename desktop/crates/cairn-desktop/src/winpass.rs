//! One packaged COM activation, one signed operation, one fresh master password check.
use crate::{
    ctap::Request,
    keyring::{Keys, Locked, Result},
    passkeys::{Passwords, exists},
    platform, theme,
    vault::Paths,
};
use eframe::egui::{self, Ui};
use std::{
    sync::{OnceLock, mpsc},
    time::{Duration, Instant},
};

unsafe extern "C" {
    fn cairn_state() -> i32;
    fn cairn_register(data: *const u8, n: u32) -> i32;
    fn cairn_cancelled() -> i32;
    fn cairn_serve(callback: extern "C" fn(i32, *const u8, u32, *mut u8) -> u32);
}
pub fn state() -> i32 {
    unsafe { cairn_state() }
}
fn cancelled() -> bool {
    unsafe { cairn_cancelled() != 0 }
}
pub fn settings(passkeys: bool) {
    use std::os::windows::process::CommandExt;
    let _ = std::process::Command::new("explorer.exe")
        .arg(if passkeys {
            "ms-settings:passkeys"
        } else {
            "ms-settings:bluetooth"
        })
        .creation_flags(0x08000000)
        .spawn();
}
pub fn register() -> bool {
    // CTAP GetInfo, discoverable credentials, UP, UV, internal transport and ES256.
    let info=b"\xa5\x01\x82\x68FIDO_2_0\x68FIDO_2_1\x03\x50\x12\x57\x2e\x11\x09\xc2\x48\xa4\x92\x5f\x36\x80\xaf\xe3\x80\xd1\x04\xa3\x62rk\xf5\x62up\xf5\x62uv\xf5\x09\x81\x68internal\x0a\x81\xa2\x63alg\x26\x64type\x6apublic-key";
    unsafe { cairn_register(info.as_ptr(), info.len() as u32) != 0 }
}
struct Pending {
    request: Request,
    reply: mpsc::Sender<Vec<u8>>,
}
static HANDOFF: OnceLock<mpsc::Sender<Pending>> = OnceLock::new();

extern "C" fn operation(make: i32, p: *const u8, n: u32, out: *mut u8) -> u32 {
    if p.is_null() || out.is_null() || n == 0 || n > 131072 {
        return 0;
    }
    // The native wrapper checks the request signature first and owns both buffers until return.
    let bytes = unsafe { std::slice::from_raw_parts(p, n as usize) };
    let Ok(request) = Request::parse(make == 1, bytes) else {
        return 0;
    };
    let Some(tx) = HANDOFF.get() else {
        return 0;
    };
    let (reply, rx) = mpsc::channel();
    if tx.send(Pending { request, reply }).is_err() {
        return 0;
    }
    let Ok(response) = rx.recv_timeout(Duration::from_secs(135)) else {
        return 0;
    };
    if response.len() > 4096 || response.is_empty() || cancelled() {
        return 0;
    }
    unsafe {
        std::ptr::copy_nonoverlapping(response.as_ptr(), out, response.len());
    }
    response.len() as u32
}

pub fn run() -> eframe::Result {
    let (tx, rx) = mpsc::channel();
    if HANDOFF.set(tx).is_err() {
        return Ok(());
    }
    let server = std::thread::spawn(|| unsafe { cairn_serve(operation) });
    if let Ok(pending) = rx.recv_timeout(Duration::from_secs(26)) {
        let dir = Paths::locate().dir;
        let new = !exists(&dir);
        let options = eframe::NativeOptions {
            viewport: egui::ViewportBuilder::default()
                .with_title("Cairn passkeys")
                .with_inner_size([480.0, 500.0])
                .with_min_inner_size([360.0, 360.0])
                .with_icon(theme::window_icon()),
            ..Default::default()
        };
        eframe::run_native(
            "Cairn passkeys",
            options,
            Box::new(move |cc| {
                theme::install(&cc.egui_ctx);
                Ok(Box::new(Prompt {
                    pending,
                    dir,
                    new,
                    started: Instant::now(),
                    pw: Default::default(),
                    error: "",
                    choices: None,
                    protected: false,
                    finished: false,
                    legacy: false,
                }))
            }),
        )?;
    }
    let _ = server.join();
    Ok(())
}

struct Prompt {
    pending: Pending,
    dir: std::path::PathBuf,
    new: bool,
    started: Instant,
    pw: Passwords,
    error: &'static str,
    choices: Option<(Locked, Keys)>,
    protected: bool,
    finished: bool,
    legacy: bool,
}
impl Prompt {
    fn approve(&mut self) -> Result<()> {
        self.pw.check()?;
        let file = Locked::get(&self.dir)?;
        let (mut keys, binding) = file.unlock(&self.pw.local, &self.pw.previous)?;
        let req = &self.pending.request;
        if req.account.is_some() {
            let response = req.create(&mut keys)?;
            if cancelled() || platform::session_locked() {
                return Err("Request expired.");
            }
            file.save(&keys, &binding)?;
            self.finish(response);
        } else {
            keys.0.retain(|e| req.matches(e));
            if keys.0.is_empty() {
                return Err("No matching passkey. Try your phone or restore a backup.");
            }
            self.choices = Some((file, keys));
        }
        Ok(())
    }
    fn finish(&mut self, response: Vec<u8>) {
        self.finished = true;
        if !cancelled()
            && !platform::session_locked()
            && self.started.elapsed() < Duration::from_secs(120)
        {
            let _ = self.pending.reply.send(response);
        }
    }
}
impl eframe::App for Prompt {
    fn ui(&mut self, ui: &mut Ui, frame: &mut eframe::Frame) {
        if !self.protected {
            platform::protect_window(frame);
            self.protected = true;
        }
        let ctx = ui.ctx().clone();
        ctx.request_repaint_after(Duration::from_millis(150));
        if self.finished
            || cancelled()
            || platform::session_locked()
            || self.started.elapsed() >= Duration::from_secs(120)
            || ctx
                .input(|i| i.key_pressed(egui::Key::Escape) || i.viewport().minimized == Some(true))
        {
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
            return;
        }
        egui::CentralPanel::default().frame(egui::Frame::new().fill(crate::theme::colour::paper()).inner_margin(24)).show(ui,|ui|{
            egui::ScrollArea::vertical().show(ui,|ui|{
                theme::section_label(ui,"CAIRN    /    PASSKEYS");
                let req=&self.pending.request;
                let make=req.account.is_some();
                theme::heading(ui,if make{"Save passkey"}else{"Sign in"},30.0);
                theme::strong(ui,&req.rp,20.0,crate::theme::colour::green());
                if let Some((label,_))=&req.account{theme::text(ui,label,17.0,crate::theme::colour::ink());}
                ui.add_space(12.0);
                if let Some((_,keys))=&self.choices{
                    let mut result=None;
                    for entry in &keys.0 {
                        if theme::full(ui,&entry.label,true).clicked(){result=Some(req.sign(entry));}
                    }
                    if let Some(result)=result {
                        match result {Ok(data)=>self.finish(data),Err(msg)=>self.error=msg}
                    }
                } else if self.new && !make {
                    theme::muted(ui,"No passkeys here yet. Restore a backup in Cairn or choose your phone in Windows.");
                } else {
                    self.pw.draw(ui,self.legacy);
                    if theme::full(ui,if make{"Save to Cairn"}else{"Choose account"},true).clicked(){
                        self.error=self.approve().err().unwrap_or("");
                        self.legacy |= self.error==crate::keyring::LEGACY;
                        self.pw=Default::default();
                    }
                }
                if !self.error.is_empty(){theme::text(ui,self.error,15.0,crate::theme::colour::red());}
                if theme::secondary(ui,"Cancel").clicked() || self.finished {
                    ctx.send_viewport_cmd(egui::ViewportCommand::Close);
                }
            });
        });
    }
}
