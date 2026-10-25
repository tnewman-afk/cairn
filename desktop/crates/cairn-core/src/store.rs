//! Atomic, verified writes for encrypted files. Mirrors the phone's AtomicFile + readback check.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};

pub struct Store {
    path: PathBuf,
}

impl Store {
    pub fn new(path: PathBuf) -> Store {
        Store { path }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn exists(&self) -> bool {
        self.path.exists() || backup(&self.path).exists()
    }

    pub fn read(&self) -> io::Result<Vec<u8>> {
        // The new file is synced before it is renamed into place, so it wins when both exist.
        // A backup on its own means a write stopped between the two renames.
        let bak = backup(&self.path);
        if bak.exists() {
            if self.path.exists() {
                let _ = fs::remove_file(&bak);
            } else {
                fs::rename(&bak, &self.path)?;
            }
        }
        read_bounded(&mut File::open(&self.path)?)
    }

    pub fn write(&self, encrypted: &[u8]) -> io::Result<()> {
        crate::crypto::validate(encrypted)
            .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
        if let Some(dir) = self.path.parent() {
            fs::create_dir_all(dir)?;
            restrict_dir(dir);
        }
        let tmp = self.path.with_extension("new");
        {
            let mut f = private_file(&tmp)?;
            f.write_all(encrypted)?;
            f.sync_all()?;
        }
        let bak = backup(&self.path);
        if self.path.exists() {
            if bak.exists() {
                fs::remove_file(&bak)?;
            }
            fs::rename(&self.path, &bak)?;
        }
        fs::rename(&tmp, &self.path)?;
        if read_bounded(&mut File::open(&self.path)?)? != encrypted {
            return Err(io::Error::other("Vault commit did not complete"));
        }
        let _ = fs::remove_file(&bak);
        Ok(())
    }

    pub fn delete(&self) -> io::Result<()> {
        for p in [self.path.clone(), backup(&self.path)] {
            if p.exists() {
                fs::remove_file(p)?;
            }
        }
        Ok(())
    }
}

fn backup(path: &Path) -> PathBuf {
    path.with_extension("bak")
}

pub fn read_bounded(r: &mut impl Read) -> io::Result<Vec<u8>> {
    let mut out = Vec::new();
    r.take(crate::crypto::MAX_FILE as u64 + 1)
        .read_to_end(&mut out)?;
    if out.len() > crate::crypto::MAX_FILE {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            "File is larger than 8 MiB",
        ));
    }
    crate::crypto::validate(&out).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    Ok(out)
}

fn private_file(path: &Path) -> io::Result<File> {
    let mut o = OpenOptions::new();
    o.write(true).create(true).truncate(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        o.mode(0o600);
    }
    o.open(path)
}

#[allow(unused_variables)]
fn restrict_dir(dir: &Path) {
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(dir, fs::Permissions::from_mode(0o700));
    }
}

/// Writes a user-chosen export (backup, CSV, attachment). Not verified like the vault.
pub fn write_export(path: &Path, bytes: &[u8]) -> io::Result<()> {
    let mut f = private_file(path)?;
    f.write_all(bytes)?;
    f.sync_all()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn write_read_recover() {
        let dir = tempfile::tempdir().unwrap();
        let store = Store::new(dir.path().join("vault.cairn"));
        let salt = crate::crypto::random_salt();
        let key = [7u8; 32];
        let a = crate::crypto::encrypt(b"a", &key, &salt).unwrap();
        let b = crate::crypto::encrypt(b"b", &key, &salt).unwrap();
        store.write(&a).unwrap();
        store.write(&b).unwrap();
        assert_eq!(store.read().unwrap(), b);
        // Simulate an interrupted write: only the backup remains.
        fs::rename(store.path(), backup(store.path())).unwrap();
        assert_eq!(store.read().unwrap(), b);
    }
}
