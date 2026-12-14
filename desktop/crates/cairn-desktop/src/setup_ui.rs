use crate::{
    app::{App, Gate, Modal},
    theme::{self, GREEN, INK, MUTED},
};
use cairn_core::{
    bluetooth,
    setup::{self, Event, Received, Session},
};
use eframe::egui::{self, Ui};
use std::sync::{
    Arc,
    mpsc::{self, Receiver, Sender},
};

pub struct SetupUi {
    pub joining: bool,
    pub address: String,
    pub session: Option<Session>,
    pub pending: Option<Received>,
    pub tx: Sender<(u64, Event)>,
    pub epoch: u64,
    pub rx: Receiver<(u64, Event)>,
    pub devices: Vec<bluetooth::Device>,
}
impl SetupUi {
    pub fn new() -> Self {
        let (tx, rx) = mpsc::channel();
        Self {
            joining: false,
            address: String::new(),
            session: None,
            pending: None,
            tx,
            epoch: 0,
            rx,
            devices: Vec::new(),
        }
    }
}
impl App {
    pub fn setup_choices(&mut self, ui: &mut Ui) {
        egui::ScrollArea::vertical().show(ui, |ui| {
            ui.vertical_centered(|ui| {
                ui.set_max_width(440.0);
                ui.add_space((ui.available_height() * 0.12).max(24.0));
                ui.vertical(|ui| {
                    theme::brand(ui, "ENCRYPTED STORAGE");
                    ui.add_space(30.0);
                    theme::heading(ui, "Welcome to Cairn", 38.0);
                    theme::text(ui, "Transfer a vault from another device and keep its password, or start a new vault on this computer.", 16.0, INK);
                    ui.add_space(20.0);
                    if theme::full(ui, "Use an existing vault", true).clicked() {
                        self.gate.error.clear();
                        self.setup.joining = true;
                    }
                    if theme::full(ui, "Create a new vault", false).clicked() {
                        self.gate.error.clear();
                        self.gate.create_new = true;
                    }
                    ui.add_space(12.0);
                    theme::line(ui);
                    ui.add_space(12.0);
                    theme::muted(ui, "Already have a .cairn file?");
                    if theme::full(ui, "Open encrypted backup", false).clicked()
                        && let Some(path) = rfd::FileDialog::new().add_filter("Cairn backup", &["cairn"]).pick_file() {
                        match std::fs::File::open(path).and_then(|mut f| cairn_core::store::read_bounded(&mut f)) {
                            Ok(b) => { self.gate.error.clear(); self.gate.importing = Some(b); }
                            Err(_) => self.gate.error = "The backup could not be read. Choose a complete Cairn backup.".into(),
                        }
                    }
                    if !self.gate.error.is_empty() {
                        theme::text(ui, &self.gate.error, 14.0, theme::RED);
                    }
                });
            });
        });
    }

    pub fn cancel_setup(&mut self) {
        self.setup.epoch += 1;
        self.work_epoch += 1;
        self.setup.session = None;
        self.setup.pending = None;
        self.setup.joining = false;
        self.setup.devices.clear();
    }
    fn setup_notify(&self) -> Arc<dyn Fn(Event) + Send + Sync> {
        let tx = self.setup.tx.clone();
        let epoch = self.setup.epoch;
        let ctx = self.ctx.clone();
        Arc::new(move |e| {
            let _ = tx.send((epoch, e));
            ctx.request_repaint();
        })
    }
    pub fn setup_event(&mut self, (epoch, event): (u64, Event)) {
        if epoch != self.setup.epoch {
            return;
        }
        match event {
            Event::Code { name, code, answer } => {
                if self.setup.session.is_some() {
                    self.modal = Some(Modal::SetupPair { name, code, answer });
                } else {
                    let _ = answer.send(false);
                }
            }
            Event::Received(r) => {
                if self.setup.session.is_none() || self.paths.vault().exists() {
                    return;
                }
                self.setup.session = None;
                self.gate = Gate::default();
                self.gate.importing = Some(r.sealed.clone());
                self.setup.pending = Some(r);
                self.setup.joining = false;
                self.modal = None;
            }
            Event::Done => {
                self.setup.session = None;
                self.modal = None;
                self.toast("Device added. Unlock the received vault with its existing password.");
            }
            Event::Error(e) => {
                if self.setup.session.is_some() {
                    self.gate.busy = false;
                    self.notice("Device transfer", &e);
                }
            }
        }
    }
    pub fn offer_setup(&mut self, with_bluetooth: bool) {
        self.setup.epoch += 1;
        self.setup.session = None;
        if with_bluetooth {
            let g = self.shared.lock().unwrap();
            if let Some(v) = g.as_ref() {
                let mut s = v.load_sync_state(&crate::app::hostname());
                s.bluetooth_enabled = true;
                if let Err(e) = v.save_sync_state(&s) {
                    drop(g);
                    self.notice("Bluetooth", &e);
                    return;
                }
            }
            drop(g);
            self.start_sync();
        }
        let Some(hub) = self.hub.clone() else {
            return;
        };
        let shared = self.shared.clone();
        let vault = Arc::new(move || {
            let g = shared.lock().unwrap();
            let v = g.as_ref().ok_or("The vault locked".to_string())?;
            Ok(setup::Snapshot {
                sealed: v.backup()?,
                base: cairn_core::merge::manifest(&v.notes),
            })
        });
        let paired_hub = hub.clone();
        let paired = Arc::new(move |p| paired_hub.register_peer(p));
        match setup::offer(
            hub.identity(),
            vault,
            paired,
            self.setup_notify(),
            with_bluetooth,
        ) {
            Ok(session) => {
                let addresses = crate::settings::local_addresses()
                    .iter()
                    .map(|a| format!("{a}:{}", session.port))
                    .collect::<Vec<_>>()
                    .join("\n");
                self.setup.session = Some(session);
                self.modal = Some(Modal::SetupOffer {
                    addresses: if addresses.is_empty() {
                        "No Wi-Fi address found. Connect to a local network or use Bluetooth."
                            .into()
                    } else {
                        addresses
                    },
                    bluetooth: with_bluetooth,
                });
            }
            Err(e) => self.notice("Could not offer transfer", &e.to_string()),
        }
    }
    pub fn setup_gate(&mut self, ui: &mut Ui) {
        egui::ScrollArea::vertical().show(ui,|ui|{ui.vertical_centered(|ui|{
            ui.set_max_width(440.0);ui.add_space(30.0);theme::heading(ui,"Use an existing vault",32.0);
            theme::text(ui,"On the device that already has your vault, unlock Cairn and choose Devices and sync > Set up another device. You will keep its existing password.",16.0,INK);
            theme::input(ui,&mut self.setup.address,"Transfer address, e.g. 192.168.1.20:47813",false,80);
            if !self.gate.busy && theme::full(ui,"Connect over Wi-Fi",true).clicked(){self.receive_setup(self.setup.address.trim().to_string());}
            if self.gate.busy{theme::text(ui,"Connecting… Keep both apps open and compare the code when it appears.",14.0,GREEN);}
            if bluetooth::supported(){
                if !self.gate.busy && theme::secondary(ui,"Connect over Bluetooth").clicked(){match bluetooth::devices(){Ok(d)=>self.setup.devices=d,Err(e)=>self.gate.error=e.to_string()};}
                for d in self.setup.devices.clone(){if theme::secondary(ui,&format!("{} · {}",d.name,d.address)).clicked()&&!self.gate.busy{self.receive_setup(format!("bt:{}",d.address));}}
                theme::text(ui,"Pair the devices in Windows Bluetooth settings first. Enable Bluetooth on the existing device's transfer screen.",13.0,MUTED);
                if theme::secondary(ui,"Open Bluetooth settings").clicked(){let _=std::process::Command::new("explorer.exe").arg("ms-settings:bluetooth").spawn();}
            }
            if !self.gate.error.is_empty(){theme::text(ui,&self.gate.error,14.0,MUTED);}
            if theme::secondary(ui,"Cancel").clicked(){self.cancel_setup();self.gate=Gate::default();}
        });});
    }
    fn receive_setup(&mut self, address: String) {
        self.setup.epoch += 1;
        if self.paths.vault().exists() {
            return;
        }
        self.setup.session = None;
        self.gate.busy = true;
        self.gate.error.clear();
        self.setup.session = Some(setup::receive(
            address,
            crate::app::hostname(),
            self.setup_notify(),
        ));
    }
}
