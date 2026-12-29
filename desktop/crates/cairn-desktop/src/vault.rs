//! The unlocked vault and its files. Locking drops `Unlocked`, which zeroes keys and records.

use cairn_core::codec;
use cairn_core::crypto::{self, Key};
use cairn_core::files::{self, Files, Ref};
use cairn_core::hub::VaultHost;
use cairn_core::merge::{self, Manifest};
use cairn_core::note::Note;
use cairn_core::store::Store;
use cairn_core::syncstate::SyncState;
use std::collections::HashSet;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

pub struct Paths {
    pub dir: PathBuf,
}

impl Paths {
    pub fn locate() -> Paths {
        let dir = std::env::var_os("CAIRN_DATA_DIR")
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                directories::BaseDirs::new()
                    .map(|b| {
                        b.data_local_dir()
                            .join(if cfg!(windows) { "Cairn" } else { "cairn" })
                    })
                    .unwrap_or_else(|| PathBuf::from("cairn-data"))
            });
        Paths { dir }
    }
    pub fn vault(&self) -> Store {
        Store::new(self.dir.join("vault.cairn"))
    }
    pub fn sync(&self) -> Store {
        Store::new(self.dir.join("sync.cairn"))
    }
    pub fn files(&self) -> Files {
        Files::new(self.dir.join("files"))
    }
    pub fn settings(&self) -> PathBuf {
        self.dir.join("settings.txt")
    }
}

pub struct Unlocked {
    store: Store,
    sync_store: Store,
    key: Key,
    pub salt: [u8; 16],
    pub notes: Vec<Note>,
    /// Advances on every commit so sync can detect concurrent edits.
    pub version: u64,
    /// IDs open in an editor; sync waits for them.
    pub busy: HashSet<String>,
    /// Attached files, encrypted beside the vault.
    pub files: Files,
}

pub type Shared = Arc<Mutex<Option<Unlocked>>>;

/// Result of a background unlock or create.
pub struct Opened {
    pub key: Key,
    pub salt: [u8; 16],
    pub notes: Vec<Note>,
    pub sealed: Option<Vec<u8>>,
}

/// Derives the key and opens `sealed`, or creates an empty vault when `sealed` is `None`.
pub fn open(password: Zeroizing<String>, sealed: Option<Vec<u8>>) -> Result<Opened, String> {
    match sealed {
        None => {
            let salt = crypto::random_salt();
            let key = crypto::derive(password.as_bytes(), &salt);
            let plain = Zeroizing::new(codec::encode(&[]).map_err(|e| e.to_string())?);
            let sealed = crypto::encrypt(&plain, &key, &salt).map_err(|e| e.to_string())?;
            Ok(Opened {
                key,
                salt,
                notes: Vec::new(),
                sealed: Some(sealed),
            })
        }
        Some(file) => {
            let salt = crypto::salt(&file).map_err(|e| e.to_string())?;
            let key = crypto::derive(password.as_bytes(), &salt);
            let plain = crypto::decrypt(&file, &key).map_err(|e| e.to_string())?;
            let notes = codec::decode(&plain).map_err(|e| e.to_string())?;
            Ok(Opened {
                key,
                salt,
                notes,
                sealed: None,
            })
        }
    }
}

impl Unlocked {
    pub fn new(
        paths: &Paths,
        mut o: Opened,
        pairing: Option<&SyncState>,
    ) -> Result<Unlocked, String> {
        let store = paths.vault();
        if o.sealed.is_some() && store.exists() {
            return Err("A notebook already exists on this computer".into());
        }
        let sealed = o.sealed.take();
        let v = Unlocked {
            store,
            sync_store: paths.sync(),
            key: o.key,
            salt: o.salt,
            notes: o.notes,
            version: 1,
            busy: HashSet::new(),
            files: paths.files(),
        };
        if let Some(sealed) = sealed {
            let had_sync = v.sync_store.exists();
            if let Some(state) = pairing {
                let mut initial = SyncState::decode(&state.encode().map_err(|e| e.to_string())?)
                    .map_err(|e| e.to_string())?;
                let base = merge::manifest(&v.notes);
                for peer in &mut initial.peers {
                    peer.base = base.clone();
                }
                v.save_sync_state(&initial)?;
            }
            if let Err(e) = v.store.write(&sealed) {
                if pairing.is_some() && !had_sync {
                    let _ = v.sync_store.delete();
                }
                return Err(e.to_string());
            }
        }
        Ok(v)
    }

    pub fn key(&self) -> &[u8; 32] {
        &self.key
    }

    fn seal(&self, notes: &[Note]) -> Result<Vec<u8>, String> {
        let plain = Zeroizing::new(codec::encode(notes).map_err(|e| e.to_string())?);
        crypto::encrypt(&plain, &self.key, &self.salt).map_err(|e| e.to_string())
    }

    /// Applies `edit` to a copy and commits it. On failure the previous records stay in memory.
    pub fn transaction(&mut self, edit: impl FnOnce(&mut Vec<Note>)) -> Result<(), String> {
        let mut updated = self.notes.clone();
        edit(&mut updated);
        let sealed = self.seal(&updated)?;
        self.store.write(&sealed).map_err(|e| e.to_string())?;
        self.notes = updated;
        self.version += 1;
        Ok(())
    }

    pub fn upsert(&mut self, n: Note) -> Result<(), String> {
        self.transaction(|all| merge::apply(all, vec![n], &[]))
    }

    pub fn find(&self, id: &str) -> Option<&Note> {
        self.notes.iter().find(|n| n.id == id)
    }

    /// Current ciphertext, for encrypted backups. It keeps the master password.
    pub fn backup(&self) -> Result<Vec<u8>, String> {
        self.seal(&self.notes)
    }

    pub fn load_sync_state(&self, default_name: &str) -> SyncState {
        let loaded = self.sync_store.read().ok().and_then(|file| {
            if crypto::salt(&file).ok()? != self.salt {
                return None;
            }
            let plain = crypto::decrypt(&file, &self.key).ok()?;
            SyncState::decode(&plain).ok()
        });
        loaded.unwrap_or_else(|| SyncState::generate(default_name))
    }

    pub fn save_sync_state(&self, s: &SyncState) -> Result<(), String> {
        let plain = s.encode().map_err(|e| e.to_string())?;
        let sealed = crypto::encrypt(&plain, &self.key, &self.salt).map_err(|e| e.to_string())?;
        self.sync_store.write(&sealed).map_err(|e| e.to_string())
    }

    /// Re-encrypts the vault and sync state under a new key and salt.
    pub fn rekey(&mut self, key: Key, salt: [u8; 16]) -> Result<(), String> {
        let state = self.sync_store.exists().then(|| self.load_sync_state(""));
        let old = (
            std::mem::replace(&mut self.key, key),
            std::mem::replace(&mut self.salt, salt),
        );
        let result = self.seal(&self.notes).and_then(|sealed| {
            let dir = self
                .store
                .path()
                .parent()
                .ok_or("Missing notebook folder")?;
            crate::keyring::Locked::get(dir)?
                .rotate(&old.0, old.1, &self.key, self.salt, &sealed)
                .map_err(str::to_owned)
        });
        if let Err(e) = result {
            self.key = old.0;
            self.salt = old.1;
            return Err(e);
        }
        if let Some(state) = state {
            let _ = self.save_sync_state(&state);
        }
        self.version += 1;
        Ok(())
    }
}

/// The sync engine's view of the vault. Every call fails cleanly once the vault is locked.
pub struct Host(pub Shared);

impl VaultHost for Host {
    fn manifest(&self) -> Option<(Manifest, u64)> {
        let g = self.0.lock().unwrap();
        let v = g.as_ref()?;
        Some((merge::manifest(&v.notes), v.version))
    }

    fn records(&self, ids: &[String]) -> Option<Vec<Note>> {
        let g = self.0.lock().unwrap();
        let v = g.as_ref()?;
        let want: HashSet<&str> = ids.iter().map(String::as_str).collect();
        Some(
            v.notes
                .iter()
                .filter(|n| want.contains(n.id.as_str()))
                .cloned()
                .collect(),
        )
    }

    fn apply(
        &self,
        if_version: u64,
        upserts: Vec<Note>,
        deletes: &[String],
    ) -> Result<Option<u64>, String> {
        let mut g = self.0.lock().unwrap();
        let v = g.as_mut().ok_or("locked")?;
        if v.version != if_version {
            return Ok(None);
        }
        v.transaction(|all| merge::apply(all, upserts, deletes))
            .map_err(|_| {
                "The other device's vault could not be saved here. Check free space.".to_string()
            })?;
        Ok(Some(v.version))
    }

    fn busy(&self) -> HashSet<String> {
        self.0
            .lock()
            .unwrap()
            .as_ref()
            .map(|v| v.busy.clone())
            .unwrap_or_default()
    }

    fn files(&self) -> Option<(Files, Vec<Ref>)> {
        let g = self.0.lock().unwrap();
        let v = g.as_ref()?;
        Some((v.files.clone(), files::refs(&v.notes)))
    }

    fn save_state(&self, state: &SyncState) -> Result<(), String> {
        let g = self.0.lock().unwrap();
        g.as_ref().ok_or("locked")?.save_sync_state(state)
    }
}

/// Plain preferences. Nothing secret is stored here.
pub struct Settings {
    pub open_notes: bool,
    pub idle_minutes: u64,
    pub lock_minimised: bool,
    /// `None` follows the system appearance.
    pub dark: Option<bool>,
    pub alphabetical: bool,
    /// Whether the one-time note about copying was shown.
    pub copy_explained: bool,
    /// Unix seconds of the last backup saved from this computer, or 0.
    pub last_backup: i64,
}

impl Settings {
    pub fn load(paths: &Paths) -> Settings {
        let mut s = Settings {
            open_notes: false,
            idle_minutes: 5,
            lock_minimised: true,
            dark: None,
            alphabetical: false,
            copy_explained: false,
            last_backup: 0,
        };
        if let Ok(text) = std::fs::read_to_string(paths.settings()) {
            for line in text.lines() {
                match line.split_once('=') {
                    Some(("open", v)) => s.open_notes = v == "notes",
                    Some(("idle", v)) => s.idle_minutes = v.parse().unwrap_or(5).clamp(1, 60),
                    Some(("minimised", v)) => s.lock_minimised = v != "0",
                    Some(("theme", v)) => {
                        s.dark = match v {
                            "dark" => Some(true),
                            "light" => Some(false),
                            _ => None,
                        }
                    }
                    Some(("order", v)) => s.alphabetical = v == "name",
                    Some(("copy_explained", v)) => s.copy_explained = v == "1",
                    Some(("last_backup", v)) => s.last_backup = v.parse().unwrap_or(0),
                    _ => {}
                }
            }
        }
        s
    }

    pub fn save(&self, paths: &Paths) {
        let _ = std::fs::create_dir_all(&paths.dir);
        let text = format!(
            "open={}\nidle={}\nminimised={}\ntheme={}\norder={}\ncopy_explained={}\nlast_backup={}\n",
            if self.open_notes { "notes" } else { "vault" },
            self.idle_minutes,
            self.lock_minimised as u8,
            match self.dark {
                Some(true) => "dark",
                Some(false) => "light",
                None => "system",
            },
            if self.alphabetical { "name" } else { "recent" },
            self.copy_explained as u8,
            self.last_backup,
        );
        let _ = std::fs::write(paths.settings(), text);
    }
}
