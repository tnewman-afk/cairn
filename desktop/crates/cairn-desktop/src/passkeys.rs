use crate::{
    app::App,
    keyring::{IO, Keys, Locked, Result},
    theme,
};
use eframe::egui::{self, Ui};
use std::{
    fs::File,
    path::{Path, PathBuf},
};
use zeroize::Zeroizing;

#[derive(Default)]
pub struct Passwords {
    pub local: Zeroizing<String>,
    pub previous: Zeroizing<String>,
}
impl Passwords {
    pub fn draw(&mut self, ui: &mut Ui, legacy: bool) {
        theme::input(ui, &mut self.local, "Master password", true, 1024);
        if legacy {
            theme::input(
                ui,
                &mut self.previous,
                "Previous passkey passphrase",
                true,
                256,
            );
        }
    }
    pub fn check(&self) -> Result<()> {
        if self.local.is_empty() {
            return Err("Enter your Cairn master password.");
        }
        Ok(())
    }
}

#[derive(Default)]
pub struct Manager {
    pw: Passwords,
    source: Zeroizing<String>,
    file: Option<PathBuf>,
    message: String,
    exporting: bool,
    legacy: bool,
    #[cfg(windows)]
    state: Option<i32>,
}
impl Manager {
    fn transfer(&self, dir: &Path) -> Result<String> {
        self.pw.check()?;
        let path = self.file.as_ref().ok_or(IO)?;
        let local = Locked::get(dir)?;
        let (mut keys, binding) = local.unlock(&self.pw.local, &self.pw.previous)?;
        if self.exporting {
            // Only create a fresh file. Never truncate a live vault or previous backup.
            use std::io::Write;
            let bytes = keys.seal(&self.pw.local)?;
            let mut dest = File::create_new(path)
                .map_err(|_| "Choose an unused file name in a writable folder.")?;
            dest.write_all(&bytes)
                .and_then(|_| dest.sync_all())
                .map_err(|_| IO)?;
            drop(dest);
            if read(path)? != bytes {
                return Err(IO);
            }
            for e in &mut keys.0 {
                e.backed = true;
            }
            local.save(&keys, &binding)?;
            Ok("Encrypted backup saved and verified.".into())
        } else {
            let backup = Keys::open(
                &read(path)?,
                if self.source.is_empty() {
                    &self.pw.local
                } else {
                    &self.source
                },
            )?;
            let count = keys.merge(backup)?;
            local.save(&keys, &binding)?;
            Ok(format!(
                "Restored {count} new passkeys. {} saved on this device.",
                keys.0.len()
            ))
        }
    }
}
fn read(path: &Path) -> Result<Vec<u8>> {
    cairn_core::store::read_bounded(&mut File::open(path).map_err(|_| IO)?).map_err(|_| IO)
}
pub fn exists(dir: &Path) -> bool {
    cairn_core::store::Store::new(dir.join("passkeys.cairnkeys")).exists()
}
impl App {
    pub fn passkeys_page(&mut self, ui: &mut Ui) {
        self.header(ui, "Passkeys", "Choose how to sign in");
        let mgr = &mut self.passkeys;
        let dir = &self.paths.dir;
        egui::ScrollArea::vertical().auto_shrink([false,false]).show(ui,|ui|{
            ui.set_max_width(ui.available_width().min(680.0));
            let new=!exists(dir);
            if let Some(path)=&mgr.file {
                theme::section_label(ui,if mgr.exporting{"BACK UP PASSKEYS"}else{"RESTORE PASSKEYS"});
                theme::muted(ui,&path.display().to_string());
                if !mgr.exporting{
                    theme::text(ui,"Only open files you trust. Existing passkeys are kept.",16.0,crate::theme::colour::ink());
                    theme::input(ui,&mut mgr.source,"Backup password (if different)",true,1024);
                }
                mgr.pw.draw(ui,mgr.legacy);
                if theme::primary(ui,if mgr.exporting{"Write encrypted backup"}else{"Merge passkeys"}).clicked(){
                    match mgr.transfer(dir){
                        Ok(message)=>*mgr=Manager{message,..Default::default()},
                        Err(error)=>{
                            mgr.legacy |= error==crate::keyring::LEGACY;
                            mgr.pw=Default::default();
                            mgr.source=Default::default();
                            mgr.message=error.into();
                        },
                    }
                }
                if theme::secondary(ui,"Cancel").clicked(){*mgr=Manager::default();}
                theme::muted(ui,&mgr.message);
                return;
            }
            theme::section_label(ui,"USE YOUR PHONE");
            theme::card(ui,false,|ui|{
                theme::strong(ui,"Sign in with a QR code",18.0,crate::theme::colour::ink());
                theme::text(ui,"1. Choose Sign in with a passkey on the site.",15.0,crate::theme::colour::ink());
                theme::text(ui,"2. In the system prompt choose another device, then a phone or tablet.",15.0,crate::theme::colour::ink());
                theme::text(ui,"3. Scan that QR with your phone camera. Choose Cairn if offered and approve the site.",15.0,crate::theme::colour::ink());
                theme::muted(ui,"Keep both devices online and nearby with Bluetooth on. The site starts the request. Cairn transfer codes are for backups only.");
                #[cfg(windows)]
                if theme::small(ui,"Bluetooth settings").clicked(){crate::winpass::settings(false);}
            });
            #[cfg(windows)] {
                theme::section_label(ui,"USE THIS PC");
                let status=*mgr.state.get_or_insert_with(crate::winpass::state);
                theme::text(ui,match status{
                    2=>"Cairn is enabled. Choose it when Windows offers to save or use a passkey.",
                    1=>"Enable Cairn under Windows passkey settings.",
                    0=>"Register Cairn with Windows to use it for passkeys. Phone QR stays available.",
                    _=>"Native sign-in needs the signed Cairn package and a compatible Windows 11 update. Phone QR and backup transfer remain available.",
                },16.0,crate::theme::colour::ink());
                if status==0 && theme::primary(ui,"Register with Windows").clicked(){
                    if !crate::winpass::register(){mgr.message="Registration unavailable. Check the installed package and Windows updates.".into();}
                    mgr.state=None;
                }
                if status>0 && theme::secondary(ui,"Windows passkey settings").clicked(){crate::winpass::settings(true);mgr.state=None;}
                if status>=0 && theme::small(ui,"Check again").clicked(){mgr.state=None;}
            }
            theme::section_label(ui,"MOVE TO ANOTHER DEVICE");
            theme::muted(ui,"Your master password protects passkeys. Use a separate .cairnkeys backup to move them. Notebook backups, sync and CSV exclude passkeys.");
            if !mgr.message.is_empty(){theme::strong(ui,&mgr.message,16.0,crate::theme::colour::ink());}
            let dialog=||rfd::FileDialog::new().add_filter("Encrypted passkeys",&["cairnkeys"]);
            if !new && theme::secondary(ui,"Back up passkeys").clicked(){
                mgr.exporting=true;
                mgr.file=dialog().set_file_name("Cairn-passkeys.cairnkeys").save_file();
                mgr.message.clear();
            }
            if theme::primary(ui,"Restore from backup").clicked(){
                mgr.exporting=false;
                mgr.file=dialog().pick_file();
                mgr.message.clear();
            }
        });
    }
}
