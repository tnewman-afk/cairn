//! Settings and the Devices page, where phones and computers are paired and monitored.

use crate::app::{AfterVerify, App, Deferred, Modal, Nav, Page, SyncState, TextAction};
use crate::theme::{self, colour};
use cairn_core::hub::{Hub, PeerStatus, Transport};
use eframe::egui::{self, Align, Layout, RichText, Ui};

const IDLE_CHOICES: [u64; 6] = [1, 2, 5, 10, 15, 30];

impl App {
    pub fn settings_page(&mut self, ui: &mut Ui) {
        self.header(ui, "Settings", "Make Cairn work for you");
        egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| {
            ui.set_max_width(760.0);
            theme::section_label(ui, "SYNC");
            let detail = if self.sync.configured {
                format!("{}. {}", self.sync.title, self.sync.detail)
            } else {
                "Keep your phone and computer in step. No account needed".into()
            };
            if theme::action_row(ui, "Devices and sync", &detail).clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Devices)));
            }
            theme::section_label(ui, "APPEARANCE");
            ui.horizontal(|ui| {
                theme::strong(ui, "Theme", 16.0, colour::ink());
                ui.add_space(10.0);
                for (label, value) in [("Same as system", None), ("Light", Some(false)), ("Dark", Some(true))] {
                    if theme::tab(ui, label, self.settings.dark == value).clicked() {
                        self.settings.dark = value;
                        self.settings.save(&self.paths);
                        ui.ctx().request_repaint();
                    }
                }
            });
            ui.add_space(6.0);
            let open = if self.settings.open_notes { "Notes" } else { "Password manager" };
            if theme::action_row(ui, &format!("Open after unlock: {open}"), "Choose your starting screen").clicked() {
                self.settings.open_notes = !self.settings.open_notes;
                self.settings.save(&self.paths);
            }
            theme::section_label(ui, "LOCKING");
            ui.horizontal_wrapped(|ui| {
                theme::strong(ui, "Lock when idle for", 16.0, colour::ink());
                ui.add_space(10.0);
                for minutes in IDLE_CHOICES {
                    if theme::tab(ui, &format!("{minutes} min"), self.settings.idle_minutes == minutes).clicked() {
                        self.settings.idle_minutes = minutes;
                        self.settings.save(&self.paths);
                    }
                }
            });
            ui.add_space(6.0);
            let min = if self.settings.lock_minimised { "On" } else { "Off" };
            if theme::action_row(ui, &format!("Lock when minimised: {min}"), "Cairn always locks when the computer locks").clicked() {
                self.settings.lock_minimised = !self.settings.lock_minimised;
                self.settings.save(&self.paths);
            }
            #[cfg(windows)]
            self.quick_settings(ui);
            theme::section_label(ui, "SECURITY");
            if theme::action_row(ui, "Passkeys", "Windows sign-in, phone QR and encrypted backups").clicked() {
                self.deferred.push(Deferred::Nav(Nav::Go(Page::Passkeys)));
            }
            if theme::action_row(ui, "Change master password", "Verify your current password first").clicked() {
                self.verify("Verify master password", AfterVerify::ChangeMaster);
            }
            theme::section_label(ui, "KEYBOARD SHORTCUTS");
            theme::text(ui, "Ctrl+1–5   Switch pages     ·     Ctrl+L   Lock     ·     Esc   Go back", 14.0, colour::ink());
            theme::text(ui, "Ctrl+N   Add an item     ·     Ctrl+F   Search the list     ·     Ctrl+B   Toggle sections", 14.0, colour::ink());
            theme::text(ui, "Ctrl+S   Save     ·     Ctrl+C   Copy selected text     ·     Drop files on an open item to add them", 14.0, colour::ink());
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
                colour::muted(),
            );
            ui.add_space(6.0);
            theme::text(ui, "Keep a tested encrypted backup. There is no master-password reset. This development preview has not had an independent security audit.", 12.0, colour::muted());
        });
    }

    pub fn devices(&mut self, ui: &mut Ui) {
        self.sub_header(ui, "Devices and sync", "Settings");
        egui::ScrollArea::vertical().auto_shrink([false, false]).show(ui, |ui| {
            ui.set_max_width(780.0);
            let Some(hub) = self.hub.clone() else {
                theme::inset(ui, |ui| {
                    theme::heading(ui, "Sync is paused", 22.0);
                    theme::muted(ui, "Paired devices keep their pairing but will not connect. Changes stay on this computer.");
                });
                ui.add_space(8.0);
                if theme::primary(ui, "Resume sync").clicked() {
                    self.set_sync(true);
                }
                return;
            };
            let peers = hub.status();
            self.sync_card(ui, &hub, &peers);
            if !peers.is_empty() {
                theme::section_label(ui, "YOUR DEVICES");
                for p in &peers {
                    self.device_row(ui, &hub, p);
                }
            }
            theme::section_label(ui, "WAYS TO CONNECT");
            self.routes(ui, &hub);
            if !peers.is_empty() {
                theme::section_label(ui, "RECENT ACTIVITY");
                let activity = hub.activity();
                if activity.is_empty() {
                    theme::muted(ui, "Nothing yet since you unlocked Cairn.");
                }
                for a in activity.iter().take(8) {
                    ui.horizontal(|ui| {
                        theme::text(ui, &a.text, 14.0, if a.problem { colour::amber() } else { colour::ink() });
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            theme::text(ui, &ago(a.when), 12.0, colour::muted());
                        });
                    });
                }
            }

            theme::section_label(ui, "PAIR A NEW DEVICE");
            match hub.pairing_remaining() {
                Some(left) => {
                    ui.ctx().request_repaint_after(std::time::Duration::from_millis(500));
                    theme::panel_frame().show(ui, |ui| {
                        ui.set_width(ui.available_width());
                        theme::heading(ui, "Pairing is open", 24.0);
                        theme::text(ui, &format!("For {}:{:02} more.", left.as_secs() / 60, left.as_secs() % 60), 14.0, colour::muted());
                        ui.add_space(8.0);
                        theme::text(ui, "On your phone, open Cairn and choose Settings > Sync with computer > Look for computers.", 15.0, colour::ink());
                        theme::text(ui, &format!("Choose \"{}\" in the list, or enter one of the addresses above.", hub.name()), 15.0, colour::ink());
                        theme::text(ui, "Both screens then show a six-digit code. Confirm only if the codes match.", 15.0, colour::ink());
                        ui.add_space(8.0);
                        if theme::small(ui, "Stop pairing").clicked() {
                            hub.close_pairing();
                        }
                    });
                }
                None => {
                    theme::text(ui, "Pair once by comparing a six-digit code. Use the same network, or a USB cable with USB tethering turned on.", 14.0, colour::muted());
                    ui.add_space(6.0);
                    if theme::primary(ui, "Pair a phone or computer").clicked() {
                        hub.open_pairing();
                    }
                }
            }
            let found = hub.found();
            if !found.is_empty() {
                ui.add_space(10.0);
                theme::text(ui, "Other computers on this network running Cairn", 13.0, colour::muted());
                for f in found {
                    ui.horizontal(|ui| {
                        theme::strong(ui, &f.name, 15.0, colour::ink());
                        theme::text(ui, &format!("{}:{}", f.host, f.port), 12.0, colour::muted());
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

            theme::section_label(ui, "SET UP A NEW PHONE OR COMPUTER");
            theme::muted(ui, "Copies this whole vault to a device that does not have Cairn set up yet.");
            ui.add_space(4.0);
            if theme::small(ui, "Set up another device").clicked() {
                self.offer_setup(false);
            }

            theme::section_label(ui, "THIS COMPUTER");
            ui.horizontal(|ui| {
                theme::strong(ui, &hub.name(), 16.0, colour::ink());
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
            theme::text(ui, &format!("Device key {}", hub.fingerprint()), 12.0, colour::muted());

            theme::section_label(ui, "HOW SYNC WORKS");
            for line in [
                "Paired devices connect directly over your local network. Nothing goes through the internet or a server.",
                "The connection is encrypted and authenticated with each device's key (Noise XX: X25519, ChaCha20-Poly1305). Unpaired devices are refused.",
                "While both apps are unlocked they stay connected, so changes appear within a second. Otherwise they catch up when you next unlock.",
                "Each device remembers what both last agreed on. Edits, new items and deletions are merged per item without duplicates; if both change the same item, the newest edit wins and older passwords stay in history.",
                "Each device keeps its own master password. Sync never sends it.",
            ] {
                ui.label(RichText::new(format!("•  {line}")).font(theme::sans(13.5)).color(colour::muted()));
            }
        });
    }

    /// The answer to "is it synced?", with the controls that change it.
    fn sync_card(&mut self, ui: &mut Ui, hub: &Hub, peers: &[PeerStatus]) {
        let configured = !peers.is_empty();
        let o = self.sync.clone();
        let (symbol, tint) = crate::app::sync_symbol(o.state);
        egui::Frame::new()
            .fill(if o.state == SyncState::Synced { colour::selected() } else { colour::surface() })
            .stroke(egui::Stroke::new(1.0, colour::line()))
            .corner_radius(16)
            .inner_margin(18)
            .show(ui, |ui| {
                ui.set_width(ui.available_width());
                ui.horizontal(|ui| {
                    let (r, _) = ui.allocate_exact_size(egui::Vec2::splat(44.0), egui::Sense::hover());
                    ui.painter().rect_filled(r, 14.0, colour::paper());
                    theme::glyph(ui.painter(), r.center(), symbol, tint);
                    ui.vertical(|ui| {
                        ui.set_width((ui.available_width() - 210.0).max(200.0));
                        ui.spacing_mut().item_spacing.y = 2.0;
                        theme::strong(ui, if configured { &o.title } else { "Keep your devices in step" }, 18.0, colour::ink());
                        theme::text(
                            ui,
                            if configured {
                                &o.detail
                            } else {
                                "After pairing, changes appear on the other device within a second. No account and no server."
                            },
                            14.0,
                            colour::muted(),
                        );
                        for t in peers.iter().filter_map(|p| p.transfer) {
                            theme::progress(ui, t.done as f32 / t.total.max(1) as f32);
                        }
                    });
                    if configured {
                        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                            if theme::small(ui, "Pause sync").clicked() {
                                self.set_sync(false);
                            }
                            if theme::small(ui, "Sync now").clicked() {
                                hub.sync_now();
                                self.toast("Looking for your devices…");
                            }
                        });
                    }
                });
            });
    }

    fn device_row(&mut self, ui: &mut Ui, hub: &Hub, p: &PeerStatus) {
        let pending = self
            .sync
            .pending
            .iter()
            .find(|x| x.0 == p.key)
            .map_or(0, |x| x.1);
        theme::inset(ui, |ui| {
            ui.horizontal(|ui| {
                let symbol = match p.transport {
                    Some(Transport::Usb) => "usb",
                    Some(Transport::Bluetooth) => "bluetooth",
                    Some(Transport::WiFi) => "wifi",
                    None => "device",
                };
                theme::badge(ui, "all", symbol, 38.0);
                ui.vertical(|ui| {
                    ui.set_width((ui.available_width() - 100.0).max(180.0));
                    ui.spacing_mut().item_spacing.y = 1.0;
                    theme::strong(ui, &p.name, 16.0, colour::ink());
                    let link = match p.transport {
                        Some(t) if p.syncing => format!("Connected over {} · syncing", t.label()),
                        Some(t) => format!("Connected over {}", t.label()),
                        None => "Not connected".into(),
                    };
                    let when = if p.last_sync > 0 {
                        format!("synced {}", ago(p.last_sync))
                    } else {
                        "never synced".into()
                    };
                    theme::text(ui, &format!("{link} · {when}"), 13.5, if p.connected { colour::green() } else { colour::muted() });
                    if pending > 0 {
                        theme::text(ui, &format!("{} to send", crate::items::plural(pending, "change")), 13.0, colour::muted());
                    }
                    if p.missing_files > 0 {
                        theme::text(ui, &format!("{} not received yet", crate::items::plural(p.missing_files, "file")), 13.0, colour::muted());
                    }
                    if !p.connected && !p.error.is_empty() {
                        theme::text(ui, &plain_problem(&p.error), 13.0, colour::amber());
                    }
                });
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    if theme::quiet(ui, "Remove", colour::red())
                        .on_hover_text(format!("Device key {}", p.fingerprint))
                        .clicked()
                    {
                        self.modal = Some(Modal::Confirm {
                            title: format!("Remove {}?", p.name),
                            message: "It stops syncing with this computer. Items already copied stay on both devices. Pair again to resume.".into(),
                            confirm: "Remove".into(),
                            action: crate::app::Action::RemovePeer(p.key),
                        });
                    }
                });
            });
        });
        let _ = hub;
    }

    /// Which connections could work right now, and what to do about the ones that cannot.
    fn routes(&mut self, ui: &mut Ui, hub: &Hub) {
        let addrs = local_addresses();
        let port = hub.port();
        let network = if addrs.is_empty() {
            "Not connected. Join the same network as your phone.".to_string()
        } else if port == 0 {
            "Ready. Cairn opens to other devices once you start pairing.".to_string()
        } else {
            format!(
                "Ready at {}",
                addrs
                    .iter()
                    .map(|a| format!("{a}:{port}"))
                    .collect::<Vec<_>>()
                    .join("  or  ")
            )
        };
        route(
            ui,
            "wifi",
            !addrs.is_empty(),
            "Wi-Fi or network cable",
            &network,
        );
        let cable = self.cable();
        route(
            ui,
            "usb",
            cable,
            "USB cable to your phone",
            if cable {
                "Ready. It connects by itself and takes over from Wi-Fi."
            } else {
                "Not connected. Plug in the phone and turn on USB tethering in Android settings. Fast, private and works without Wi-Fi."
            },
        );
        if cairn_core::bluetooth::supported() {
            let mut state = hub.identity();
            let on = state.bluetooth_enabled;
            route(
                ui,
                "bluetooth",
                on,
                "Bluetooth",
                if on {
                    "On. Used when Wi-Fi is not available, and slow for large files."
                } else {
                    "Off. A fallback for phones already paired in Windows Bluetooth settings."
                },
            );
            if theme::small(
                ui,
                if on {
                    "Turn off Bluetooth fallback"
                } else {
                    "Turn on Bluetooth fallback"
                },
            )
            .clicked()
            {
                state.bluetooth_enabled = !on;
                {
                    let g = self.shared.lock().unwrap();
                    if let Some(v) = g.as_ref() {
                        let _ = v.save_sync_state(&state);
                    }
                }
                self.deferred.push(Deferred::StartSync);
            }
        }
    }

    /// Whether a phone shares a USB network. Checked every few seconds while the page is open.
    fn cable(&mut self) -> bool {
        if self
            .cable_checked
            .is_none_or(|(at, _)| at.elapsed() > std::time::Duration::from_secs(3))
        {
            self.cable_checked = Some((
                std::time::Instant::now(),
                !cairn_core::usb::phones().is_empty(),
            ));
        }
        self.cable_checked.is_some_and(|(_, on)| on)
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

fn route(ui: &mut Ui, symbol: &str, ready: bool, title: &str, detail: &str) {
    theme::inset(ui, |ui| {
        ui.horizontal(|ui| {
            let (r, _) = ui.allocate_exact_size(egui::Vec2::splat(38.0), egui::Sense::hover());
            ui.painter().rect_filled(
                r,
                12.0,
                if ready {
                    colour::selected()
                } else {
                    colour::surface()
                },
            );
            let tint = if ready {
                colour::green()
            } else {
                colour::muted()
            };
            theme::glyph(ui.painter(), r.center(), symbol, tint);
            ui.vertical(|ui| {
                ui.spacing_mut().item_spacing.y = 1.0;
                theme::strong(ui, title, 15.0, colour::ink());
                theme::muted(ui, detail);
            });
        });
    });
}

/// Connection problems in words that say what to do.
fn plain_problem(error: &str) -> String {
    match error {
        "Not found on this network" | "Could not reach the device" => {
            "Not reachable. Unlock Cairn there and use the same network.".into()
        }
        "Connection closed" => {
            "It disconnected. It connects again when Cairn is unlocked there.".into()
        }
        e => format!("{}.", e.trim_end_matches('.')),
    }
}

/// How long ago, for example "5 min ago".
pub fn ago(ms: i64) -> String {
    let seconds = (cairn_core::note::now_ms() - ms) / 1000;
    match seconds {
        ..60 => "just now".into(),
        60..3600 => format!("{} min ago", seconds / 60),
        3600..86_400 => format!("{} h ago", seconds / 3600),
        _ => crate::app::date(ms),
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
