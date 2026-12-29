//! Byte-compatible with `app.cairn.notes.NoteCodec`: big-endian integers, length-prefixed strict
//! UTF-8 and limits counted in UTF-16 units, exactly as Java counts `String.length()`.

use crate::crypto::{HEADER, MAX_FILE};
use crate::note::{Attachment, Note, Revision};
use std::collections::HashSet;
use zeroize::Zeroize;

pub const MAX_NOTES: usize = 3000;
pub const MAX_TITLE: usize = 240;
pub const MAX_BODY: usize = 262_144;
pub const MAX_FIELD: usize = 16_384;
pub const MAX_ATTACHMENT: usize = 1024 * 1024;
pub const VERSION: i32 = -20_261_021;
pub const MAX_ATTACHMENTS: usize = 100;
pub const TYPES: [&str; 8] = [
    "note",
    "login",
    "card",
    "identity",
    "document",
    "custom",
    "folder",
    "authenticator",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CodecError(pub &'static str);

impl std::fmt::Display for CodecError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(self.0)
    }
}
impl std::error::Error for CodecError {}

type Result<T> = std::result::Result<T, CodecError>;

pub fn utf16_len(s: &str) -> usize {
    s.chars().map(char::len_utf16).sum()
}

/// A growable buffer that is wiped when dropped, like the Java `WipeBuffer`.
#[derive(Default)]
pub struct Out(pub Vec<u8>);

impl Out {
    pub fn i32(&mut self, v: i32) {
        self.0.extend_from_slice(&v.to_be_bytes());
    }
    pub fn u32(&mut self, v: u32) {
        self.0.extend_from_slice(&v.to_be_bytes());
    }
    pub fn i64(&mut self, v: i64) {
        self.0.extend_from_slice(&v.to_be_bytes());
    }
    pub fn u8(&mut self, v: u8) {
        self.0.push(v);
    }
    pub fn bytes(&mut self, b: &[u8]) {
        self.0.extend_from_slice(b);
    }
    pub fn string(&mut self, s: &str, max: usize) -> Result<()> {
        if utf16_len(s) > max {
            return Err(CodecError("Text is too long"));
        }
        self.i32(s.len() as i32);
        self.0.extend_from_slice(s.as_bytes());
        Ok(())
    }
    pub fn blob(&mut self, b: &[u8]) {
        self.u32(b.len() as u32);
        self.0.extend_from_slice(b);
    }
    pub fn take(mut self) -> Vec<u8> {
        std::mem::take(&mut self.0)
    }
}

impl Drop for Out {
    fn drop(&mut self) {
        self.0.zeroize();
    }
}

pub struct In<'a> {
    b: &'a [u8],
    pub pos: usize,
}

impl<'a> In<'a> {
    pub fn new(b: &'a [u8]) -> Self {
        In { b, pos: 0 }
    }
    pub fn available(&self) -> usize {
        self.b.len() - self.pos
    }
    pub fn take(&mut self, n: usize) -> Result<&'a [u8]> {
        if n > self.available() {
            return Err(CodecError("Truncated data"));
        }
        let s = &self.b[self.pos..self.pos + n];
        self.pos += n;
        Ok(s)
    }
    pub fn i32(&mut self) -> Result<i32> {
        Ok(i32::from_be_bytes(self.take(4)?.try_into().unwrap()))
    }
    pub fn u32(&mut self) -> Result<u32> {
        Ok(u32::from_be_bytes(self.take(4)?.try_into().unwrap()))
    }
    pub fn i64(&mut self) -> Result<i64> {
        Ok(i64::from_be_bytes(self.take(8)?.try_into().unwrap()))
    }
    pub fn u8(&mut self) -> Result<u8> {
        Ok(self.take(1)?[0])
    }
    pub fn count(&mut self, max: usize) -> Result<usize> {
        let n = self.i32()?;
        if n < 0 || n as usize > max {
            return Err(CodecError("Invalid count"));
        }
        Ok(n as usize)
    }
    pub fn string(&mut self, max: usize) -> Result<String> {
        let n = self.i32()?;
        if n < 0 || n as usize > max * 4 || n as usize > self.available() {
            return Err(CodecError("Invalid text length"));
        }
        let raw = self.take(n as usize)?;
        let s = std::str::from_utf8(raw).map_err(|_| CodecError("Malformed text"))?;
        if utf16_len(s) > max {
            return Err(CodecError("Text limit"));
        }
        Ok(s.to_string())
    }
    pub fn blob(&mut self, max: usize) -> Result<Vec<u8>> {
        let n = self.u32()? as usize;
        if n > max || n > self.available() {
            return Err(CodecError("Invalid data length"));
        }
        Ok(self.take(n)?.to_vec())
    }
    pub fn finish(&self) -> Result<()> {
        if self.available() != 0 {
            return Err(CodecError("Trailing data"));
        }
        Ok(())
    }
}

pub fn valid_uuid(id: &str) -> bool {
    uuid::Uuid::parse_str(id)
        .map(|u| u.hyphenated().to_string() == id)
        .unwrap_or(false)
}

fn check_id(id: &str) -> Result<()> {
    if valid_uuid(id) {
        Ok(())
    } else {
        Err(CodecError("Invalid ID"))
    }
}

/// Writes one record in the expanded format. The same bytes identify a record during sync.
pub fn write_record(o: &mut Out, n: &Note) -> Result<()> {
    check_id(&n.id)?;
    if !TYPES.contains(&n.kind.as_str())
        || n.modified < 0
        || n.trashed_at < 0
        || n.password_changed < 0
    {
        return Err(CodecError("Invalid item"));
    }
    o.string(&n.id, 36)?;
    o.string(&n.title, MAX_TITLE)?;
    o.string(&n.body, MAX_BODY)?;
    o.i64(n.modified);
    o.u8(n.pinned as u8);
    o.string(&n.kind, 20)?;
    o.string(&n.folder, 240)?;
    o.string(&n.tags, 1024)?;
    o.i64(n.trashed_at);
    o.i64(n.password_changed);
    if n.fields.len() > 64 || n.history.len() > 10 || n.attachments.len() > MAX_ATTACHMENTS {
        return Err(CodecError("Item limit"));
    }
    let mut keys = HashSet::new();
    o.i32(n.fields.len() as i32);
    for (k, v) in &n.fields {
        if k.is_empty() || !keys.insert(k.as_str()) {
            return Err(CodecError("Duplicate/empty field"));
        }
        o.string(k, 240)?;
        o.string(v, MAX_FIELD)?;
    }
    o.i32(n.history.len() as i32);
    for r in &n.history {
        if r.when < 0 {
            return Err(CodecError("History date"));
        }
        o.string(&r.value, MAX_FIELD)?;
        o.i64(r.when);
    }
    o.i32(n.attachments.len() as i32);
    let mut aids = HashSet::new();
    for a in &n.attachments {
        check_id(&a.id)?;
        if !aids.insert(a.id.as_str()) || a.data.len() > MAX_ATTACHMENT {
            return Err(CodecError("Attachment limit"));
        }
        o.string(&a.id, 36)?;
        o.string(&a.name, 240)?;
        o.string(&a.mime, 240)?;
        o.i32(a.data.len() as i32);
        o.bytes(&a.data);
    }
    Ok(())
}

pub fn read_record(i: &mut In, modern: bool) -> Result<Note> {
    let id = i.string(36)?;
    check_id(&id)?;
    let title = i.string(MAX_TITLE)?;
    let body = i.string(MAX_BODY)?;
    let modified = i.i64()?;
    let pin = i.u8()?;
    if modified < 0 || pin > 1 {
        return Err(CodecError("Invalid metadata"));
    }
    let mut n = Note::new("note");
    n.id = id;
    n.title = title;
    n.body = body;
    n.modified = modified;
    n.pinned = pin == 1;
    if modern {
        n.kind = i.string(20)?;
        if !TYPES.contains(&n.kind.as_str()) {
            return Err(CodecError("Unknown item type"));
        }
        n.folder = i.string(240)?;
        n.tags = i.string(1024)?;
        n.trashed_at = i.i64()?;
        n.password_changed = i.i64()?;
        if n.trashed_at < 0 || n.password_changed < 0 {
            return Err(CodecError("Invalid date"));
        }
        let fields = i.count(64)?;
        for _ in 0..fields {
            let k = i.string(240)?;
            let v = i.string(MAX_FIELD)?;
            if k.is_empty() || n.has_field(&k) {
                return Err(CodecError("Duplicate/empty field"));
            }
            n.fields.push((k, v));
        }
        let history = i.count(10)?;
        for _ in 0..history {
            let value = i.string(MAX_FIELD)?;
            let when = i.i64()?;
            if when < 0 {
                return Err(CodecError("Invalid history date"));
            }
            n.history.push(Revision { value, when });
        }
        let attachments = i.count(MAX_ATTACHMENTS)?;
        for _ in 0..attachments {
            let aid = i.string(36)?;
            check_id(&aid)?;
            let name = i.string(240)?;
            let mime = i.string(240)?;
            if n.attachments.iter().any(|a| a.id == aid) {
                return Err(CodecError("Duplicate attachment"));
            }
            let len = i.count(MAX_ATTACHMENT)?;
            let data = i.take(len)?.to_vec();
            n.attachments.push(Attachment {
                id: aid,
                name,
                mime,
                data,
            });
        }
    }
    Ok(n)
}

pub fn encode(notes: &[Note]) -> Result<Vec<u8>> {
    if notes.len() > MAX_NOTES {
        return Err(CodecError("Too many records"));
    }
    let mut o = Out::default();
    o.i32(VERSION);
    o.i32(notes.len() as i32);
    let mut ids = HashSet::new();
    for n in notes {
        if !ids.insert(n.id.as_str()) {
            return Err(CodecError("Invalid item"));
        }
        write_record(&mut o, n)?;
        if o.0.len() > MAX_FILE - HEADER - 16 {
            return Err(CodecError("Vault is full"));
        }
    }
    Ok(o.take())
}

pub fn decode(bytes: &[u8]) -> Result<Vec<Note>> {
    if bytes.len() > MAX_FILE {
        return Err(CodecError("Vault is too large"));
    }
    let mut i = In::new(bytes);
    let marker = i.i32()?;
    let modern = marker == VERSION;
    let size = if modern {
        i.count(MAX_NOTES)?
    } else if (0..=MAX_NOTES as i32).contains(&marker) {
        marker as usize
    } else {
        return Err(CodecError("Invalid count"));
    };
    let mut notes = Vec::with_capacity(size);
    let mut ids = HashSet::new();
    for _ in 0..size {
        let n = read_record(&mut i, modern)?;
        if !ids.insert(n.id.clone()) {
            return Err(CodecError("Duplicate ID"));
        }
        notes.push(n);
    }
    i.finish()?;
    Ok(notes)
}

/// Encodes one record on its own, as sent over sync and hashed for comparison.
pub fn record_bytes(n: &Note) -> Result<Vec<u8>> {
    let mut o = Out::default();
    write_record(&mut o, n)?;
    Ok(o.take())
}

pub fn parse_record(b: &[u8]) -> Result<Note> {
    let mut i = In::new(b);
    let n = read_record(&mut i, true)?;
    i.finish()?;
    Ok(n)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> Note {
        let mut n = Note::new("login");
        n.title = "Bank ✓ 𝄞".into();
        n.body = "line\nnext".into();
        n.folder = "Work".into();
        n.tags = "a,b".into();
        n.set_field("username", "me@example.com".into());
        n.set_field("password", "first".into());
        n.change_password("second");
        n.attachments.push(Attachment {
            id: crate::note::new_id(),
            name: "a.txt".into(),
            mime: "text/plain".into(),
            data: vec![1, 2, 3],
        });
        n
    }

    #[test]
    fn round_trip() {
        let notes = vec![sample(), Note::new("note")];
        let bytes = encode(&notes).unwrap();
        assert_eq!(decode(&bytes).unwrap(), notes);
    }

    #[test]
    fn rejects_trailing_and_duplicates() {
        let n = sample();
        let mut bytes = encode(std::slice::from_ref(&n)).unwrap();
        bytes.push(0);
        assert!(decode(&bytes).is_err());
        assert!(encode(&[n.clone(), n]).is_err());
    }

    #[test]
    fn counts_utf16_like_java() {
        let mut n = Note::new("note");
        n.title = "𝄞".repeat(120); // 240 UTF-16 units
        assert!(record_bytes(&n).is_ok());
        n.title.push('a');
        assert!(record_bytes(&n).is_err());
    }

    #[test]
    fn legacy_format() {
        let mut o = Out::default();
        o.i32(1);
        let id = crate::note::new_id();
        o.string(&id, 36).unwrap();
        o.string("t", 240).unwrap();
        o.string("b", 1000).unwrap();
        o.i64(5);
        o.u8(1);
        let notes = decode(&o.take()).unwrap();
        assert_eq!(notes[0].id, id);
        assert!(notes[0].pinned);
        assert_eq!(notes[0].kind, "note");
    }
}
