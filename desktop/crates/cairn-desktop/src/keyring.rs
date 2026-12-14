//! Passkey backups are a separate authenticated binary schema shared with Android.
use cairn_core::{crypto, store::Store};
use p256::ecdsa::SigningKey;
use std::{fs, path::Path};
use zeroize::Zeroizing;

pub type Result<T> = std::result::Result<T, &'static str>;
pub const BAD: &str = "Check the backup password and file. Cairn could not open these passkeys.";
pub const LEGACY: &str =
    "Enter the previous passkey passphrase once to link existing passkeys to your master password.";
const MASTER: &str = "Check your Cairn master password and try again.";
pub const IO: &str = "Could not verify the saved file. Check the location and free space.";
pub const MAX: usize = 500;
pub struct Entry {
    pub rp: String,
    pub label: String,
    pub user: Vec<u8>,
    pub id: [u8; 32],
    pub key: SigningKey,
    pub backed: bool,
}

pub fn validate(rp: &str, label: &str, user: &[u8]) -> Result<()> {
    if rp.len()>253 || !rp.contains('.') || !rp.rsplit('.').next().unwrap_or("").starts_with(|c: char| c.is_ascii_lowercase())
        || rp.split('.').any(|l|l.is_empty() || l.len()>63 || l.starts_with('-') || l.ends_with('-')
        || !l.bytes().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c==b'-'))
        || label.trim().is_empty() || label.len()>256 || label.chars().any(|c|c.is_control() ||
        matches!(c,'\u{061c}'|'\u{200b}'..='\u{200f}'|'\u{202a}'..='\u{202e}'|'\u{2060}'..='\u{206f}'|'\u{feff}'))
        || !(1..=64).contains(&user.len()) {return Err(BAD);}
    Ok(())
}
fn take<'a>(src: &mut &'a [u8], n: usize) -> Result<&'a [u8]> {
    let (bytes, tail) = src.split_at_checked(n).ok_or(BAD)?;
    *src = tail;
    Ok(bytes)
}
fn size(src: &mut &[u8]) -> Result<usize> {
    Ok(u16::from_be_bytes(take(src, 2)?.try_into().map_err(|_| BAD)?) as usize)
}
fn text(src: &mut &[u8]) -> Result<String> {
    let n = size(src)?;
    if n > 256 {
        return Err(BAD);
    }
    Ok(std::str::from_utf8(take(src, n)?)
        .map_err(|_| BAD)?
        .to_owned())
}

#[derive(Default)]
pub struct Keys(pub Vec<Entry>);
impl Keys {
    pub fn open(bytes: &[u8], pw: &str) -> Result<Self> {
        let salt = crypto::salt(bytes).map_err(|_| BAD)?;
        let key = crypto::derive(pw.as_bytes(), &salt);
        Self::decrypt(bytes, &key)
    }
    fn decrypt(bytes: &[u8], key: &crypto::Key) -> Result<Self> {
        let plain = crypto::decrypt(bytes, key).map_err(|_| BAD)?;
        let mut src = plain.as_slice();
        if take(&mut src, 8)? != b"CRNKEY01" {
            return Err(BAD);
        }
        let count = size(&mut src)?;
        if count > MAX {
            return Err(BAD);
        }
        let mut keys = Self::default();
        for _ in 0..count {
            let rp = text(&mut src)?;
            let label = text(&mut src)?;
            let n = take(&mut src, 1)?[0] as usize;
            let user = take(&mut src, n)?.to_vec();
            validate(&rp, &label, &user)?;
            let id: [u8; 32] = take(&mut src, 32)?.try_into().map_err(|_| BAD)?;
            let flags = take(&mut src, 1)?[0];
            if flags > 1 || keys.0.iter().any(|e| e.id == id) {
                return Err(BAD);
            }
            let key = SigningKey::from_slice(take(&mut src, 32)?).map_err(|_| BAD)?;
            keys.0.push(Entry {
                rp,
                label,
                user,
                id,
                key,
                backed: flags == 1,
            });
        }
        if !src.is_empty() {
            return Err(BAD);
        }
        Ok(keys)
    }
    pub fn seal(&self, pw: &str) -> Result<Vec<u8>> {
        if pw.is_empty() {
            return Err(BAD);
        }
        let salt = crypto::random_salt();
        self.encrypt(&crypto::derive(pw.as_bytes(), &salt), &salt)
    }
    fn encrypt(&self, key: &crypto::Key, salt: &[u8; 16]) -> Result<Vec<u8>> {
        if self.0.len() > MAX {
            return Err(BAD);
        }
        let mut out = Zeroizing::new(Vec::with_capacity(10 + 650 * self.0.len()));
        out.extend_from_slice(b"CRNKEY01");
        out.extend_from_slice(&(self.0.len() as u16).to_be_bytes());
        for e in &self.0 {
            validate(&e.rp, &e.label, &e.user)?;
            for field in [&e.rp, &e.label] {
                out.extend_from_slice(&(field.len() as u16).to_be_bytes());
                out.extend_from_slice(field.as_bytes());
            }
            out.push(e.user.len() as u8);
            out.extend_from_slice(&e.user);
            out.extend_from_slice(&e.id);
            out.push(e.backed as u8);
            let secret = Zeroizing::new(e.key.to_bytes());
            out.extend_from_slice(&secret);
        }
        crypto::encrypt(&out, key, salt).map_err(|_| IO)
    }

    pub fn merge(&mut self, other: Self) -> Result<usize> {
        let mut new = Vec::new();
        let mut matched = Vec::new();
        for mut e in other.0 {
            if let Some(i) = self.0.iter().position(|old| old.id == e.id) {
                let old = &self.0[i];
                if old.rp != e.rp
                    || old.user != e.user
                    || old.key.verifying_key() != e.key.verifying_key()
                {
                    return Err("Conflicting credential. Nothing was imported.");
                }
                matched.push(i);
            } else {
                e.backed = true;
                new.push(e);
            }
        }
        let added = new.len();
        if added + self.0.len() > MAX {
            return Err("The passkey limit is 500.");
        }
        for i in matched {
            self.0[i].backed = true;
        }
        self.0.extend(new);
        Ok(added)
    }
}

/// Serialize the desktop and COM process across the entire read/modify/write.
pub struct Locked {
    _guard: fs::File,
    file: Store,
    notebook: Store,
    pending: Store,
}
impl Locked {
    pub fn get(dir: &Path) -> Result<Self> {
        fs::create_dir_all(dir).map_err(|_| IO)?;
        let guard = fs::File::options()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .open(dir.join("passkeys.lock"))
            .map_err(|_| IO)?;
        guard
            .try_lock()
            .map_err(|_| "Passkeys are busy. Try again.")?;
        Ok(Self {
            _guard: guard,
            file: Store::new(dir.join("passkeys.cairnkeys")),
            notebook: Store::new(dir.join("vault.cairn")),
            pending: Store::new(dir.join("passkeys-rotation.cairnkeys")),
        })
    }
    fn read_notebook(&self) -> Result<Vec<u8>> {
        // A separate desktop process may be saving a note. Never touch its recovery file.
        let mut f = fs::File::open(self.notebook.path())
            .map_err(|_| "Open or create your notebook in Cairn first.")?;
        cairn_core::store::read_bounded(&mut f).map_err(|_| MASTER)
    }

    // The notebook salt determines which write committed, even across a process crash.
    fn recover(&self, binding: &Binding) -> Result<Option<Vec<u8>>> {
        let current = if self.file.exists() {
            Some(self.file.read().map_err(|_| IO)?)
        } else {
            None
        };
        if !self.pending.exists() {
            return Ok(current);
        }
        if let Some(ref bytes) = current
            && crypto::salt(bytes).map_err(|_| BAD)? == binding.salt
        {
            Keys::decrypt(bytes, &binding.key)?;
            self.pending.delete().map_err(|_| IO)?;
            return Ok(current);
        }
        let bytes = self.pending.read().map_err(|_| IO)?;
        if crypto::salt(&bytes).map_err(|_| BAD)? != binding.salt {
            return Err(IO);
        }
        Keys::decrypt(&bytes, &binding.key)?;
        self.file.write(&bytes).map_err(|_| IO)?;
        self.pending.delete().map_err(|_| IO)?;
        Ok(Some(bytes))
    }

    pub fn unlock(&self, pw: &str, previous: &str) -> Result<(Keys, Binding)> {
        let vault = self.read_notebook()?;
        let salt = crypto::salt(&vault).map_err(|_| MASTER)?;
        let master = crypto::derive(pw.as_bytes(), &salt);
        drop(crypto::decrypt(&vault, &master).map_err(|_| MASTER)?);
        let binding = Binding::new(&master, salt);
        drop(master);
        let keys = match self.recover(&binding)? {
            None => Keys::default(),
            Some(bytes) if crypto::salt(&bytes).map_err(|_| BAD)? == salt => {
                Keys::decrypt(&bytes, &binding.key)?
            }
            Some(bytes) => {
                let keys = Keys::open(&bytes, if previous.is_empty() { pw } else { previous })
                    .map_err(|_| LEGACY)?;
                self.save(&keys, &binding)?;
                keys
            }
        };
        Ok((keys, binding))
    }

    pub fn save(&self, keys: &Keys, binding: &Binding) -> Result<()> {
        if crypto::salt(&self.read_notebook()?).map_err(|_| IO)? != binding.salt {
            return Err(IO);
        }
        self.file
            .write(&keys.encrypt(&binding.key, &binding.salt)?)
            .map_err(|_| IO)
    }

    pub fn rotate(
        &self,
        old: &crypto::Key,
        old_salt: [u8; 16],
        next: &crypto::Key,
        new_salt: [u8; 16],
        notebook: &[u8],
    ) -> Result<()> {
        if crypto::salt(&self.read_notebook()?).map_err(|_| IO)? != old_salt
            || crypto::salt(notebook).map_err(|_| IO)? != new_salt
        {
            return Err(IO);
        }
        let binding = Binding::new(old, old_salt);
        let mut staged = None;
        if let Some(bytes) = self.recover(&binding)?
            && crypto::salt(&bytes).map_err(|_| BAD)? == old_salt
        {
            let keys = Keys::decrypt(&bytes, &binding.key)?;
            let sealed = keys.encrypt(&crypto::passkey_key(next), &new_salt)?;
            self.pending.write(&sealed).map_err(|_| IO)?;
            staged = Some(sealed);
        }
        self.notebook.write(notebook).map_err(|_| IO)?;
        // After notebook commit, leave the verified staging file for recovery on any I/O failure.
        if let Some(bytes) = staged
            && self.file.write(&bytes).is_ok()
        {
            let _ = self.pending.delete();
        }
        Ok(())
    }
}

pub struct Binding {
    key: crypto::Key,
    salt: [u8; 16],
}
impl Binding {
    fn new(master: &crypto::Key, salt: [u8; 16]) -> Self {
        Self {
            key: crypto::passkey_key(master),
            salt,
        }
    }
}
