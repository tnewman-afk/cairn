//! Native lifecycle fixture, isolated by the example's TempDir. No global input simulation.
//! WM_HOTKEY / close messages are sent only to this fixture's own eframe HWND.
use super::*;
use raw_window_handle::{HasWindowHandle, RawWindowHandle};
use windows_sys::Win32::UI::WindowsAndMessaging::*;
struct Check {
    app: App,
    step: usize,
    started: Instant,
}
impl eframe::App for Check {
    fn raw_input_hook(&mut self, _: &egui::Context, input: &mut egui::RawInput) {
        if (41..=43).contains(&self.step) {
            let pos = egui::pos2(270., 200.);
            input.events.push(egui::Event::PointerMoved(pos));
            if self.step >= 42 {
                input.events.push(egui::Event::PointerButton {
                    pos,
                    button: egui::PointerButton::Secondary,
                    pressed: self.step == 42,
                    modifiers: egui::Modifiers::NONE,
                });
            }
        }
    }
    fn logic(&mut self, ctx: &egui::Context, frame: &mut eframe::Frame) {
        self.app.logic(ctx, frame);
        assert!(
            self.started.elapsed() < Duration::from_secs(45),
            "fixture timeout at {}",
            self.step
        );
        if self.app.gate.busy {
            ctx.request_repaint_after(Duration::from_millis(75));
            return;
        }
        let RawWindowHandle::Win32(h) = frame.window_handle().unwrap().as_raw() else {
            unreachable!()
        };
        let hwnd = h.hwnd.get() as _;
        let send = |msg, k, l| unsafe { SendMessageW(hwnd, msg, k, l) };
        let toggle = || send(WM_HOTKEY, 0x451, 7 | (89 << 16));
        let shown = || unsafe { IsWindowVisible(hwnd) != 0 };
        let app = &mut self.app;
        match self.step {
            0 => {
                assert!(!app.unlocked());
            }
            2 => {
                *app.gate.password = FIXTURE.into();
                app.submit_gate(false);
            }
            4 => {
                assert!(app.unlocked());
                app.navigate(Nav::Go(Page::Settings));
            }
            8 => capture(ctx, "quick-preferences"),
            11 => {
                app.settings.lock_minimised = false;
                send(WM_CLOSE, 0, 0);
            }
            14 => {
                assert!(!shown() && app.unlocked());
                toggle();
            }
            17 => {
                assert!(app.quick.is_open());
                toggle();
            }
            19 => {
                assert!(!app.quick.is_open());
                send(WM_APP + 0x362, 0, WM_LBUTTONUP as _);
            }
            22 => {
                assert!(shown() && app.unlocked());
                toggle();
            }
            24 => {
                assert!(app.quick.is_open());
                send(WM_WTSSESSION_CHANGE, 7, 0);
            }
            26 => {
                assert!(!app.unlocked() && !app.quick.is_open());
                toggle();
            }
            28 => {
                assert!(!app.quick.is_open() && !app.unlocked());
                *app.gate.password = FIXTURE.into();
                app.submit_gate(false);
            }
            31 => {
                assert!(app.unlocked());
                app.settings.lock_minimised = true;
                send(WM_SYSCOMMAND, SC_MINIMIZE as _, 0);
            }
            35 => {
                assert!(!shown() && !app.unlocked());
                send(WM_APP + 0x362, 0, WM_LBUTTONUP as _);
            }
            36 => {
                *app.gate.password = FIXTURE.into();
                app.submit_gate(false);
            }
            39 => app.navigate(Nav::Go(Page::Vault("login".into()))),
            48 => {
                let g = app.shared.lock().unwrap();
                let n = g
                    .as_ref()
                    .unwrap()
                    .notes
                    .iter()
                    .find(|n| n.kind == "login")
                    .unwrap();
                assert!(egui::Popup::is_id_open(
                    ctx,
                    egui::Id::unique(("record-menu", &n.id))
                ));
                println!("PASS synthetic secondary click opens the correct record menu");
                std::thread::sleep(Duration::from_millis(350));
            }
            49 => capture(ctx, "record-menu"),
            52 => {
                app.lock();
            }
            54 => {
                assert!(shown());
                println!(
                    "PASS native eframe locked launch, close to tray, hotkey toggle while hidden, restore, session lock, locked toggle and minimise lock"
                );
                send(WM_CLOSE, 0, 0);
            }
            57 => {
                assert!(!shown());
                app.quick_event(4);
                println!("PASS exit requested from hidden state");
            }
            67 => panic!("Tray exit did not close the hidden host"),
            _ => (),
        }
        self.step += 1;
        ctx.request_repaint_after(Duration::from_millis(95));
    }
    fn ui(&mut self, ui: &mut egui::Ui, f: &mut eframe::Frame) {
        self.app.ui(ui, f);
    }
    fn on_exit(&mut self, gl: Option<&eframe::glow::Context>) {
        self.app.on_exit(gl);
    }
}
pub fn run(paths: &vault::Paths) -> eframe::Result {
    std::fs::write(paths.dir.join("quick-settings.txt"), "1 1 1 7 89\n").unwrap();
    let opt = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_title("Cairn synthetic review")
            .with_inner_size([900., 760.])
            .with_icon(theme::window_icon()),
        ..Default::default()
    };
    eframe::run_native(
        "Quick fixture",
        opt,
        Box::new(|cc| {
            Ok(Box::new(Check {
                app: App::new(cc),
                step: 0,
                started: Instant::now(),
            }))
        }),
    )
}
