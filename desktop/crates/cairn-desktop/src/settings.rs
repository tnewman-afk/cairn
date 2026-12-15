//! Settings and the Devices page, where phones and computers are paired and monitored.

use crate::app::{AfterVerify, App, Deferred, Modal, Nav, Page, TextAction};
use crate::theme::{self, GREEN, INK, MUTED, RED};
use eframe::egui::{self, Align, Layout, RichText, Ui};

const IDLE_CHOICES: [u64; 6] = [1, 2, 5, 10, 15, 30];

impl App {
    pub fn settings_page(&mut self, ui: &mut Ui) {
        self.header(ui, "Settings", "Make Cairn work for you");
        egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| {
            ui.set_max_width(760.0);
            theme::section_label(ui, "PREFERENCES");
            let open = if self.settings.open_notes { "Notes" } else { "Password manager" };
            if theme::action_row(ui, &format!("Open after unlock: {open}"), "Choose your starting screen").clicked() {
                self.settings.open_notes = !self.settings.open_notes;
                self.settings.save(&self.paths);
            }
            let idle = self.settings.idle_minutes;
            if theme::action_row(ui, &format!("Lock after {idle} idle minute{}", if idle == 1 { "" } else { "s" }), "Choose to cycle through 1, 2, 5, 10, 15 and 30 minutes").clicked() {
                let i = IDLE_CHOICES.iter().position(|c| *c == idle).unwrap_or(2);
                self.settings.idle_minutes = IDLE_CHOICES[(i + 1) % IDLE_CHOICES.len()];
                self.settings.save(&self.paths);
            }
            let min = if self.settings.lock_minimised { "On" } else { "Off" };
            if theme::action_row(ui, &format!("Lock when minimised: {min}"), "Cairn always locks when the computer locks").clicked() {
                self.settings.lock_minimised = !self.settings.lock_minimised;
                self.settings.save(&self.paths);
            }
            #[cfg(windows)]
            self.quick_settings(ui);
            theme::section_label(ui, "SYNC");
            if theme::action_row(ui, "Devices and sync", "Pair devices and manage local connections").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Devices)));
            }
            theme::section_label(ui, "SECURITY");
            if theme::action_row(ui, "Passkeys", "Windows sign-in, phone QR and encrypted backups").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Passkeys)));
            }
            if theme::action_row(ui, "Change master password", "Verify your current password first").clicked() {
                self.verify("Verify master password", AfterVerify::ChangeMaster);
            }
            theme::section_label(ui, "KEYBOARD SHORTCUTS");
            theme::text(ui, "Ctrl+1–5   Switch pages     ·     Ctrl+L   Lock     ·     Esc   Go back", 14.0, INK);
            theme::text(ui, "Ctrl+B   Toggle sections     ·     Ctrl+F   Search the list", 14.0, INK);
            theme::text(ui, "In Notes     Ctrl+N   New note     ·     Ctrl+S   Save     ·     Ctrl+C   Copy selection", 14.0, INK);
            theme::section_label(ui, "ABOUT CAIRN");
            theme::muted(ui, concat!("Version ", env!("CARGO_PKG_VERSION")));
            if theme::action_row(ui, "Open-source licences", "Libraries, fonts and acknowledgements").clicked() {
                self.modal = Some(Modal::Licences);
            }
            if theme::action_row(ui, "Data folder", &self.paths.dir.display().to_string()).clicked() {
                let _ = std::fs::create_dir_all(&self.paths.dir);
                open_folder(&self.paths.dir);
            }
            ui.add_space(14.0);
            theme::text(
                ui,
                "Encrypted on this device. Sync only talks to devices you paired, through an encrypted local connection. \
                 Cairn locks with your computer and according to your idle and minimise settings.",
                13.0,
                MUTED,
            );
            ui.add_space(6.0);
            theme::text(ui, "Keep a tested encrypted backup. There is no master-password reset. This development preview has not had an independent security audit.", 12.0, MUTED);
        });
    }

    pub fn devices(&mut self, ui: &mut Ui) {
        self.sub_header(ui, "Devices and sync", "Settings");
        egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| {
            ui.set_max_width(780.0);
            let Some(hub) = self.hub.clone() else {
                theme::text(ui, "Sync is off on this computer. Paired devices keep their pairing but will not connect.", 15.0, MUTED);
                ui.add_space(8.0);
                if theme::primary(ui, "Turn on sync").clicked() {
                    self.set_sync(true);
                }
                return;
            };
            theme::panel_frame().show(ui, |ui| {
                ui.set_width(ui.available_width());
                ui.horizontal(|ui| {
                    ui.vertical(|ui| {
                        theme::text(ui, "THIS COMPUTER", 11.0, GREEN);
                        theme::heading(ui, &hub.name(), 24.0);
                        let addrs = local_addresses();
                        let port = hub.port();
                        let listen = if !hub.listening() {
                            "Not on the network yet. Choose Pair a phone or computer to start.".to_string()
                        } else if port == 0 {
                            "Not listening. Another program may be using the port.".to_string()
                        } else if addrs.is_empty() {
                            format!("Port {port} · no local network found")
                        } else {
                            addrs.iter().map(|a| format!("{a}:{port}")).collect::<Vec<_>>().join("  ·  ")
                        };
                        theme::text(ui, &listen, 13.0, MUTED);
                        theme::text(ui, &format!("Device key {}", hub.fingerprint()), 12.0, MUTED);
                    });
                    ui.with_layout(Layout::right_to_left(Align::TOP), |ui| {
                        if theme::small(ui, "Turn off sync").clicked() {
                            self.set_sync(false);
                        }
                        if theme::small(ui, "Rename").clicked() {
                            self.modal = Some(Modal::Text {
                                title: "Rename this computer".into(),
                                hint: "Name shown on your other devices".into(),
                                value: hub.name(),
                                error: String::new(),
                                action: TextAction::DeviceName,
                            });
                        }
                    });
                });
            });

            if theme::primary(ui,"Set up another device").clicked(){self.offer_setup(false);}
            if cairn_core::bluetooth::supported(){
                let mut state=hub.identity();
                let mut on=state.bluetooth_enabled;
                if ui.checkbox(&mut on,"Bluetooth fallback (Wi-Fi first)").changed(){
                    state.bluetooth_enabled=on;
                    {let g=self.shared.lock().unwrap();if let Some(v)=g.as_ref(){let _=v.save_sync_state(&state);}}
                    self.deferred.push(Deferred::StartSync);
                }
                theme::text(ui,"Pair devices in system Bluetooth settings and enable fallback on the phone. Both transports use the same Cairn pairing.",13.0,MUTED);
            }
            theme::section_label(ui, "PAIRED DEVICES");
            let peers = hub.status();
            if peers.is_empty() {
                theme::text(ui, "No devices yet. Pair your phone below.", 15.0, MUTED);
            }
            for p in &peers {
                ui.horizontal(|ui| {
                    ui.vertical(|ui| {
                        ui.set_width(ui.available_width() - 200.0);
                        theme::strong(ui, &p.name, 16.0, INK);
                        let (status, colour) = if p.connected && p.syncing {
                            ("Connected · syncing…".to_string(), GREEN)
                        } else if p.connected {
                            let when = if p.last_sync > 0 { format!(" · up to date ({})", crate::app::date(p.last_sync)) } else { String::new() };
                            (format!("● Connected{when}"), GREEN)
                        } else if !p.error.is_empty() {
                            (format!("Not connected · {}", p.error), RED)
                        } else if p.last_sync > 0 {
                            (format!("Last synced {}", crate::app::date(p.last_sync)), MUTED)
                        } else {
                            ("Waiting to connect".into(), MUTED)
                        };
                        theme::text(ui, &status, 13.0, colour);
                        let hint = if p.address.is_empty() { "Connects to this computer when it is unlocked".to_string() } else { format!("Reached at {}", p.address) };
                        theme::text(ui, &format!("{hint} · key {}", p.fingerprint), 11.5, MUTED);
                    });
                    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                        if theme::small(ui, "Remove").clicked() {
                            self.modal = Some(Modal::Confirm {
                                title: format!("Remove {}?", p.name),
                                message: "It stops syncing with this computer. Items already copied stay on both devices. Pair again to resume.".into(),
                                confirm: "Remove".into(),
                                action: crate::app::Action::RemovePeer(p.key),
                            });
                        }
                        if theme::small(ui, "Sync now").clicked() {
                            hub.sync_now();
                        }
                    });
                });
                theme::line(ui);
            }

            theme::section_label(ui, "PAIR A NEW DEVICE");
            match hub.pairing_remaining() {
                Some(left) => {
                    ui.ctx().request_repaint_after(std::time::Duration::from_millis(500));
                    theme::panel_frame().show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        theme::heading(ui, "Pairing is open", 24.0);
                        theme::text(ui, &format!("For {}:{:02} more.", left.as_secs() / 60, left.as_secs() % 60), 14.0, MUTED);
                        ui.add_space(8.0);
                        theme::text(ui, "On your phone, open Cairn and choose Settings > Sync with computer > Look for computers.", 15.0, INK);
                        theme::text(ui, &format!("Choose \"{}\" in the list, or enter one of the addresses above.", hub.name()), 15.0, INK);
                        theme::text(ui, "Both screens then show a six-digit code. Confirm only if the codes match.", 15.0, INK);
                        ui.add_space(8.0);
                        if theme::small(ui, "Stop pairing").clicked() {
                            hub.close_pairing();
                        }
                    });
                }
                None => {
                    theme::text(ui, "Your phone and this computer must be on the same Wi-Fi network.", 14.0, MUTED);
                    ui.add_space(6.0);
                    if theme::primary(ui, "Pair a phone or computer").clicked() {
                        hub.open_pairing();
                    }
                }
            }
            let found = hub.found();
            if !found.is_empty() {
                ui.add_space(10.0);
                theme::text(ui, "Other computers on this network running Cairn", 13.0, MUTED);
                for f in found {
                    ui.horizontal(|ui| {
                        theme::strong(ui, &f.name, 15.0, INK);
                        theme::text(ui, &format!("{}:{}", f.host, f.port), 12.0, MUTED);
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            if theme::small(ui, "Pair").clicked() {
                                hub.pair_with(f.host, f.port);
                                self.toast("Connecting. Open pairing on the other computer first.");
                            }
                        });
                    });
                }
            }
            ui.add_space(8.0);
            if theme::small(ui, "Pair with another computer by address").clicked() {
                self.modal = Some(Modal::Text {
                    title: "Pair by address".into(),
                    hint: "192.168.1.20:47812".into(),
                    value: String::new(),
                    error: String::new(),
                    action: TextAction::ManualPair,
                });
            }

            theme::section_label(ui, "HOW SYNC WORKS");
            for line in [
                "Paired devices connect directly over your local network. Nothing goes through the internet or a server.",
                "The connection is encrypted and authenticated with each device's key (Noise XX: X25519, ChaCha20-Poly1305). Unpaired devices are refused.",
                "While both apps are unlocked they stay connected, so changes appear within a second. Otherwise they catch up when you next unlock.",
                "Each device remembers what both last agreed on. Edits, new items and deletions are merged per item without duplicates; if both change the same item, the newest edit wins and older passwords stay in history.",
                "Each device keeps its own master password. Sync never sends it.",
            ] {
                ui.label(RichText::new(format!("•  {line}")).font(theme::sans(13.5)).color(MUTED));
            }
        });
    }

    fn set_sync(&mut self, on: bool) {
        if !on && let Some(h) = self.hub.take() {
            h.stop();
        }
        {
            let g = self.shared.lock().unwrap();
            if let Some(v) = g.as_ref() {
                let mut s = v.load_sync_state(&crate::app::hostname());
                s.enabled = on;
                let _ = v.save_sync_state(&s);
            }
        }
        if on {
            self.deferred.push(Deferred::StartSync);
        }
    }
}

/// Local network addresses other devices can use to reach this computer.
pub fn local_addresses() -> Vec<std::net::IpAddr> {
    let mut out: Vec<std::net::IpAddr> = if_addrs::get_if_addrs()
        .unwrap_or_default()
        .into_iter()
        .map(|i| i.ip())
        .filter(|ip| ip.is_ipv4() && !ip.is_loopback() && cairn_core::hub::allowed(*ip))
        .collect();
    out.sort();
    out.dedup();
    out
}

fn open_folder(path: &std::path::Path) {
    #[cfg(windows)]
    let _ = std::process::Command::new("explorer").arg(path).spawn();
    #[cfg(not(windows))]
    let _ = std::process::Command::new("xdg-open").arg(path).spawn();
}
