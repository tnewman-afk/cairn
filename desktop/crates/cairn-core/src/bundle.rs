//! An encrypted backup that carries attached files: the encrypted vault followed by each encrypted
//! file as stored. The files' keys are inside the vault. Without files a backup stays a plain
//! vault file, which older versions can open too. Shared with `BackupBundle.java`.

use crate::crypto::MAX_FILE;
use crate::files::{self, Files, Progress, Ref};
use std::fs::File;
use std::io::{self, Read, Write};

const MAGIC: &[u8; 8] = b"CAIRNBK1";

/// Returns how many attached files were not on this device and so are missing from the backup.
pub fn write(
    out: &mut impl Write,
    vault: &[u8],
    refs: &[Ref],
    files: &Files,
    progress: Progress,
) -> io::Result<usize> {
    let (present, missing): (Vec<&Ref>, Vec<&Ref>) = refs.iter().partition(|r| files.has(r));
    if present.is_empty() {
        out.write_all(vault)?;
        out.flush()?;
        return Ok(missing.len());
    }
    out.write_all(MAGIC)?;
    out.write_all(&(vault.len() as u32).to_be_bytes())?;
    out.write_all(vault)?;
    let mut done = vault.len() as u64;
    let mut buffer = vec![0u8; 1 << 16];
    for r in present {
        out.write_all(&[1])?;
        out.write_all(&files::id_bytes(&r.id))?;
        out.write_all(&r.sealed_len().to_be_bytes())?;
        let mut input = File::open(files.complete(&r.id))?.take(r.sealed_len());
        let mut left = r.sealed_len();
        while left > 0 {
            let n = input.read(&mut buffer)?;
            if n == 0 {
                return Err(io::Error::other("A file changed during the backup"));
            }
            out.write_all(&buffer[..n])?;
            left -= n as u64;
            done += n as u64;
            if !progress(done) {
                return Err(io::Error::new(io::ErrorKind::Interrupted, "Cancelled"));
            }
        }
    }
    out.write_all(&[0])?;
    out.flush()?;
    Ok(missing.len())
}

fn bad(m: &'static str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, m)
}

/// Reads a backup of either kind. Files are stored under their own IDs and stay unreadable until
/// the vault is unlocked; ones no record refers to are removed after the next unlock.
pub fn read(input: &mut impl Read, files: &Files, progress: Progress) -> io::Result<Vec<u8>> {
    let mut start = [0u8; 8];
    input.read_exact(&mut start)?;
    if &start != MAGIC {
        return crate::store::read_bounded(&mut (&start[..]).chain(input));
    }
    let mut word = [0u8; 4];
    input.read_exact(&mut word)?;
    let length = u32::from_be_bytes(word) as usize;
    if length > MAX_FILE {
        return Err(bad("Invalid vault size"));
    }
    let mut vault = vec![0u8; length];
    input.read_exact(&mut vault)?;
    crate::crypto::validate(&vault).map_err(|_| bad("Invalid vault"))?;
    let mut done = length as u64;
    let largest = files::MAX_SIZE
        + files::HEADER as u64
        + (files::MAX_SIZE / files::CHUNK as u64 + 1) * files::TAG as u64;
    loop {
        let mut kind = [0u8; 1];
        input.read_exact(&mut kind)?;
        match kind[0] {
            0 => return Ok(vault),
            1 => {}
            _ => return Err(bad("Unknown backup entry")),
        }
        let mut id = [0u8; 16];
        input.read_exact(&mut id)?;
        let id = uuid::Uuid::from_bytes(id).hyphenated().to_string();
        let mut size = [0u8; 8];
        input.read_exact(&mut size)?;
        let size = u64::from_be_bytes(size);
        if size < (files::HEADER + files::TAG) as u64 || size > largest {
            return Err(bad("Invalid file size"));
        }
        if files.complete(&id).exists() {
            // Never replace a stored file from a backup.
            if io::copy(&mut input.take(size), &mut io::sink())? != size {
                return Err(bad("The backup is incomplete"));
            }
        } else {
            files.adopt(&id, input, size)?;
        }
        done += size;
        if !progress(done) {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "Cancelled"));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn carries_files_to_an_empty_device() {
        let d = tempfile::tempdir().unwrap();
        let from = Files::new(d.path().join("a"));
        let to = Files::new(d.path().join("b"));
        let vault = crate::crypto::encrypt(b"vault", &[1; 32], &[2; 16]).unwrap();
        let data = vec![5u8; files::CHUNK + 9];
        let r = from.add(&mut &data[..], &mut |_| true).unwrap();
        let gone = Ref {
            id: crate::note::new_id(),
            ..r.clone()
        };
        let mut out = Vec::new();
        let missing = write(
            &mut out,
            &vault,
            &[r.clone(), gone.clone()],
            &from,
            &mut |_| true,
        )
        .unwrap();
        assert_eq!(missing, 1);
        assert_eq!(read(&mut &out[..], &to, &mut |_| true).unwrap(), vault);
        assert_eq!(&to.contents(&r, u64::MAX).unwrap()[..], &data[..]);
        assert!(
            read(
                &mut &out[..out.len() - 40],
                &Files::new(d.path().join("c")),
                &mut |_| true
            )
            .is_err()
        );
        // Without files the backup is the ordinary vault format.
        let mut plain = Vec::new();
        write(&mut plain, &vault, &[gone], &from, &mut |_| true).unwrap();
        assert_eq!(plain, vault);
        assert_eq!(read(&mut &plain[..], &to, &mut |_| true).unwrap(), vault);
    }
}
