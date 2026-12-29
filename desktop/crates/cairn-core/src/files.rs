//! Attached files, each encrypted under its own random key and stored beside the vault.
//!
//! Only the reference (ID, size and key) lives in the vault, so files can be far larger than the
//! vault, are never held whole in memory and need no re-encryption when the master password
//! changes. `FileVault.java` on the phone reads and writes the same layout: a 24-byte header
//! (magic and file ID) and then 1 MiB chunks sealed with AES-256-GCM. The nonce holds the chunk
//! number and a last-chunk flag and the header is authenticated, so chunks cannot be reordered,
//! dropped or moved between files. A partial download is a file with fewer chunks.

use crate::note::{Attachment, Note, new_id};
use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use std::collections::HashSet;
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use zeroize::{Zeroize, Zeroizing};

pub const CHUNK: usize = 1024 * 1024;
pub const TAG: usize = 16;
pub const HEADER: usize = 24;
pub const MAX_SIZE: u64 = 16 * 1024 * 1024 * 1024;
const MAGIC: &[u8; 8] = b"CFILE001";
const REFERENCE: usize = 48;

/// Where a file's contents are and the key that opens them.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Ref {
    pub id: String,
    pub size: u64,
    pub key: Zeroizing<[u8; 32]>,
}

impl Ref {
    /// The stored file behind an attachment, or `None` for a small one kept inside the vault.
    pub fn of(a: &Attachment) -> Option<Ref> {
        if a.data.len() != REFERENCE || &a.data[..8] != MAGIC {
            return None;
        }
        let size = i64::from_be_bytes(a.data[8..16].try_into().unwrap());
        if size < 0 || size as u64 > MAX_SIZE {
            return None;
        }
        Some(Ref {
            id: a.id.clone(),
            size: size as u64,
            key: Zeroizing::new(a.data[16..].try_into().unwrap()),
        })
    }

    pub fn attachment(&self, name: &str, mime: &str) -> Attachment {
        let mut data = Vec::with_capacity(REFERENCE);
        data.extend_from_slice(MAGIC);
        data.extend_from_slice(&(self.size as i64).to_be_bytes());
        data.extend_from_slice(&self.key[..]);
        Attachment {
            id: self.id.clone(),
            name: name.into(),
            mime: mime.into(),
            data,
        }
    }

    pub fn chunks(&self) -> u32 {
        self.size.div_ceil(CHUNK as u64).max(1) as u32
    }

    pub fn plain_len(&self, index: u32) -> usize {
        if index + 1 < self.chunks() {
            CHUNK
        } else {
            (self.size - index as u64 * CHUNK as u64) as usize
        }
    }

    pub fn sealed_len(&self) -> u64 {
        HEADER as u64 + self.size + self.chunks() as u64 * TAG as u64
    }
}

pub fn size(a: &Attachment) -> u64 {
    Ref::of(a).map(|r| r.size).unwrap_or(a.data.len() as u64)
}

/// Every stored file the records refer to, once each.
pub fn refs(notes: &[Note]) -> Vec<Ref> {
    let mut seen = HashSet::new();
    notes
        .iter()
        .flat_map(|n| &n.attachments)
        .filter_map(Ref::of)
        .filter(|r| seen.insert(r.id.clone()))
        .collect()
}

pub fn id_bytes(id: &str) -> [u8; 16] {
    uuid::Uuid::parse_str(id)
        .map(|u| u.into_bytes())
        .unwrap_or_default()
}

fn header(id: &str) -> [u8; HEADER] {
    let mut h = [0u8; HEADER];
    h[..8].copy_from_slice(MAGIC);
    h[8..].copy_from_slice(&id_bytes(id));
    h
}

fn nonce(index: u32, last: bool) -> [u8; 12] {
    let mut n = [0u8; 12];
    n[7..11].copy_from_slice(&index.to_be_bytes());
    n[11] = last as u8;
    n
}

fn damaged() -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, "This file is damaged")
}

pub fn seal(id: &str, key: &[u8; 32], index: u32, last: bool, plain: &[u8]) -> io::Result<Vec<u8>> {
    Aes256Gcm::new_from_slice(key)
        .map_err(|_| damaged())?
        .encrypt(
            &Nonce::from(nonce(index, last)),
            Payload {
                msg: plain,
                aad: &header(id),
            },
        )
        .map_err(|_| damaged())
}

fn open(r: &Ref, index: u32, sealed: &[u8]) -> io::Result<Zeroizing<Vec<u8>>> {
    Aes256Gcm::new_from_slice(&r.key[..])
        .map_err(|_| damaged())?
        .decrypt(
            &Nonce::from(nonce(index, index + 1 == r.chunks())),
            Payload {
                msg: sealed,
                aad: &header(&r.id),
            },
        )
        .map(Zeroizing::new)
        .map_err(|_| damaged())
}

fn offset(index: u32) -> u64 {
    HEADER as u64 + index as u64 * (CHUNK + TAG) as u64
}

fn fill(r: &mut impl Read, buffer: &mut [u8]) -> io::Result<usize> {
    let mut have = 0;
    while have < buffer.len() {
        match r.read(&mut buffer[have..]) {
            Ok(0) => break,
            Ok(n) => have += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => {}
            Err(e) => return Err(e),
        }
    }
    Ok(have)
}

/// Return `false` from a progress callback to stop.
pub type Progress<'a> = &'a mut dyn FnMut(u64) -> bool;

fn cancelled() -> io::Error {
    io::Error::new(io::ErrorKind::Interrupted, "Cancelled")
}

#[derive(Clone, Debug)]
pub struct Files {
    dir: PathBuf,
}

/// Deletes an unfinished file unless it was committed.
struct Unfinished(PathBuf);
impl Drop for Unfinished {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

impl Files {
    pub fn new(dir: PathBuf) -> Files {
        Files { dir }
    }

    pub fn complete(&self, id: &str) -> PathBuf {
        self.dir.join(format!("{id}.bin"))
    }

    fn partial(&self, id: &str) -> PathBuf {
        self.dir.join(format!("{id}.part"))
    }

    pub fn has(&self, r: &Ref) -> bool {
        fs::metadata(self.complete(&r.id)).is_ok_and(|m| m.len() == r.sealed_len())
    }

    /// Chunks already stored, for showing progress and resuming a download.
    pub fn received(&self, r: &Ref) -> u32 {
        if self.has(r) {
            return r.chunks();
        }
        let len = fs::metadata(self.partial(&r.id))
            .map(|m| m.len())
            .unwrap_or(0);
        let whole = len.saturating_sub(HEADER as u64) / (CHUNK + TAG) as u64;
        (whole as u32).min(r.chunks() - 1)
    }

    fn create(&self, path: &Path) -> io::Result<File> {
        fs::create_dir_all(&self.dir)?;
        let mut o = OpenOptions::new();
        o.write(true).create(true).truncate(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            o.mode(0o600);
        }
        o.open(path)
    }

    /// Encrypts a stream into a new file. Nothing is left behind when it fails or stops.
    pub fn add(&self, input: &mut impl Read, progress: Progress) -> io::Result<Ref> {
        let id = new_id();
        let key = Zeroizing::new(crate::crypto::random_bytes::<32>());
        let part = self.partial(&id);
        let mut out = BufWriter::new(self.create(&part)?);
        let guard = Unfinished(part.clone());
        out.write_all(&header(&id))?;
        let mut now = Zeroizing::new(vec![0u8; CHUNK]);
        let mut next = Zeroizing::new(vec![0u8; CHUNK]);
        let mut have = fill(input, &mut now)?;
        let (mut size, mut index) = (0u64, 0u32);
        loop {
            let ahead = if have == CHUNK {
                fill(input, &mut next)?
            } else {
                0
            };
            let last = ahead == 0;
            out.write_all(&seal(&id, &key, index, last, &now[..have])?)?;
            size += have as u64;
            if size > MAX_SIZE {
                return Err(io::Error::other("Files can be up to 16 GB"));
            }
            if !progress(size) {
                return Err(cancelled());
            }
            if last {
                break;
            }
            index += 1;
            std::mem::swap(&mut now, &mut next);
            have = ahead;
        }
        out.flush()?;
        out.get_ref().sync_all()?;
        drop(out);
        fs::rename(&part, self.complete(&id))?;
        std::mem::forget(guard);
        Ok(Ref { id, size, key })
    }

    /// One encrypted chunk as stored, for sync.
    pub fn sealed(&self, r: &Ref, index: u32) -> io::Result<Vec<u8>> {
        if index >= r.chunks() {
            return Err(damaged());
        }
        let mut f = File::open(self.complete(&r.id))?;
        f.seek(SeekFrom::Start(offset(index)))?;
        let mut b = vec![0u8; r.plain_len(index) + TAG];
        f.read_exact(&mut b)?;
        Ok(b)
    }

    pub fn chunk(&self, r: &Ref, index: u32) -> io::Result<Zeroizing<Vec<u8>>> {
        open(r, index, &self.sealed(r, index)?)
    }

    /// Adds the next chunk of a file arriving from another device, after checking that it opens
    /// with the file's key. Returns true when the file is complete.
    pub fn receive(&self, r: &Ref, index: u32, sealed: &[u8]) -> io::Result<bool> {
        if self.has(r) {
            return Ok(true);
        }
        if index != self.received(r) || sealed.len() != r.plain_len(index) + TAG {
            return Err(io::Error::other("Unexpected chunk"));
        }
        open(r, index, sealed)?;
        let part = self.partial(&r.id);
        let mut f = if index == 0 {
            let mut f = self.create(&part)?;
            f.write_all(&header(&r.id))?;
            f
        } else {
            OpenOptions::new().write(true).open(&part)?
        };
        f.set_len(offset(index))?;
        f.seek(SeekFrom::Start(offset(index)))?;
        f.write_all(sealed)?;
        let last = index + 1 == r.chunks();
        if last {
            f.sync_all()?;
            drop(f);
            fs::rename(&part, self.complete(&r.id))?;
        }
        Ok(last)
    }

    /// Writes the decrypted contents to a destination the person chose.
    pub fn export(&self, r: &Ref, out: &mut impl Write, progress: Progress) -> io::Result<()> {
        let mut done = 0;
        for i in 0..r.chunks() {
            let plain = self.chunk(r, i)?;
            out.write_all(&plain)?;
            done += plain.len() as u64;
            if !progress(done) {
                return Err(cancelled());
            }
        }
        out.flush()
    }

    /// Small files whole, for previews.
    pub fn contents(&self, r: &Ref, max: u64) -> io::Result<Zeroizing<Vec<u8>>> {
        if r.size > max {
            return Err(io::Error::other("This file is too large to preview"));
        }
        let mut out = Zeroizing::new(Vec::with_capacity(r.size as usize));
        for i in 0..r.chunks() {
            out.extend_from_slice(&self.chunk(r, i)?);
        }
        Ok(out)
    }

    /// Stores an already encrypted file from a backup. Its contents are checked whenever read.
    pub fn adopt(&self, id: &str, input: &mut impl Read, length: u64) -> io::Result<()> {
        let part = self.partial(id);
        let mut out = self.create(&part)?;
        let guard = Unfinished(part.clone());
        if io::copy(&mut input.take(length), &mut out)? != length {
            return Err(io::Error::new(
                io::ErrorKind::UnexpectedEof,
                "The backup is incomplete",
            ));
        }
        out.sync_all()?;
        drop(out);
        fs::rename(&part, self.complete(id))?;
        std::mem::forget(guard);
        Ok(())
    }

    /// Removes files no record refers to any more. Run right after unlocking, before any import.
    pub fn sweep(&self, notes: &[Note]) {
        let keep: HashSet<String> = refs(notes).into_iter().map(|r| r.id).collect();
        let Ok(entries) = fs::read_dir(&self.dir) else {
            return;
        };
        for e in entries.flatten() {
            let path = e.path();
            let known = path
                .file_stem()
                .and_then(|s| s.to_str())
                .is_some_and(|s| keep.contains(s));
            if !known {
                let _ = fs::remove_file(path);
            }
        }
    }
}

pub fn readable(bytes: u64) -> String {
    if bytes < 1024 {
        return format!("{bytes} byte{}", if bytes == 1 { "" } else { "s" });
    }
    let mut value = bytes as f64 / 1024.0;
    let mut unit = "KB";
    for next in ["MB", "GB"] {
        if value < 1023.95 {
            break;
        }
        value /= 1024.0;
        unit = next;
    }
    if value < 10.0 {
        format!("{value:.1} {unit}")
    } else {
        format!("{value:.0} {unit}")
    }
}

/// Wipes a buffer the caller no longer needs.
pub fn wipe(b: &mut [u8]) {
    b.zeroize();
}

#[cfg(test)]
mod tests {
    use super::*;

    fn store() -> (tempfile::TempDir, Files) {
        let d = tempfile::tempdir().unwrap();
        let f = Files::new(d.path().join("files"));
        (d, f)
    }

    #[test]
    fn round_trips_at_chunk_boundaries() {
        let (_d, files) = store();
        for len in [0, 1, CHUNK - 1, CHUNK, CHUNK + 1, 2 * CHUNK, 2 * CHUNK + 77] {
            let data: Vec<u8> = (0..len).map(|i| (i * 31) as u8).collect();
            let r = files.add(&mut &data[..], &mut |_| true).unwrap();
            assert_eq!(r.size, len as u64);
            assert!(files.has(&r));
            let mut out = Vec::new();
            files.export(&r, &mut out, &mut |_| true).unwrap();
            assert_eq!(out, data);
            let a = r.attachment("a.bin", "text/plain");
            assert_eq!(Ref::of(&a), Some(r));
            assert_eq!(size(&a), len as u64);
        }
    }

    #[test]
    fn resumes_and_rejects_tampering() {
        let (_a, from) = store();
        let (_b, to) = store();
        let data = vec![9u8; 2 * CHUNK + 5];
        let r = from.add(&mut &data[..], &mut |_| true).unwrap();
        assert!(!to.receive(&r, 0, &from.sealed(&r, 0).unwrap()).unwrap());
        assert_eq!(to.received(&r), 1);
        // A chunk out of order, altered or from another position never lands.
        assert!(to.receive(&r, 2, &from.sealed(&r, 2).unwrap()).is_err());
        assert!(to.receive(&r, 1, &from.sealed(&r, 0).unwrap()).is_err());
        let mut bad = from.sealed(&r, 1).unwrap();
        bad[4] ^= 1;
        assert!(to.receive(&r, 1, &bad).is_err());
        assert!(!to.receive(&r, 1, &from.sealed(&r, 1).unwrap()).unwrap());
        assert!(to.receive(&r, 2, &from.sealed(&r, 2).unwrap()).unwrap());
        assert_eq!(&to.contents(&r, u64::MAX).unwrap()[..], &data[..]);
        // Cutting off the end of a stored file is noticed.
        let cut = Ref {
            size: CHUNK as u64,
            ..r.clone()
        };
        fs::write(
            to.complete(&r.id),
            &fs::read(from.complete(&r.id)).unwrap()[..cut.sealed_len() as usize],
        )
        .unwrap();
        assert!(!to.has(&r));
        assert!(to.contents(&cut, u64::MAX).is_err());
    }

    #[test]
    fn cancel_and_sweep_leave_nothing() {
        let (d, files) = store();
        let data = vec![1u8; 3 * CHUNK];
        assert!(files.add(&mut &data[..], &mut |_| false).is_err());
        assert_eq!(fs::read_dir(d.path().join("files")).unwrap().count(), 0);
        let kept = files.add(&mut &data[..], &mut |_| true).unwrap();
        let gone = files.add(&mut &data[..], &mut |_| true).unwrap();
        let mut n = Note::new("document");
        n.attachments.push(kept.attachment("a", "b"));
        files.sweep(&[n]);
        assert!(files.has(&kept) && !files.has(&gone));
    }

    #[test]
    fn sizes_read_naturally() {
        assert_eq!(readable(1), "1 byte");
        assert_eq!(readable(1536), "1.5 KB");
        assert_eq!(readable(250 * 1024 * 1024), "250 MB");
        assert_eq!(readable(3 * 1024 * 1024 * 1024), "3.0 GB");
    }
}
