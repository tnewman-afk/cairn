//! Device identity, paired devices and per-device merge bases. Stored as `sync.cairn` beside the
//! vault in the same `CAIRN001` envelope and key, so it is unreadable while the vault is locked.
//! It is never part of backups or transfers: copying it would clone this device's identity.

use crate::codec::{CodecError, In, Out};
use crate::merge::{Hash, Manifest};
use zeroize::Zeroizing;

const MARKER: &[u8; 8] = b"CSYNC002";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Peer {
    pub key: [u8; 32],
    pub name: String,
    pub host: String,
    pub port: u16,
    pub bluetooth: String,
    pub last_sync: i64,
    /// Records both devices held after the last completed sync. Only the initiator uses it.
    pub base: Manifest,
}

pub struct SyncState {
    pub secret: Zeroizing<[u8; 32]>,
    pub public: [u8; 32],
    pub name: String,
    pub enabled: bool,
    pub bluetooth_enabled: bool,
    pub peers: Vec<Peer>,
}

impl SyncState {
    pub fn generate(name: &str) -> SyncState {
        let kp = snow::Builder::new(crate::channel::PATTERN.parse().unwrap())
            .generate_keypair()
            .expect("keypair");
        SyncState {
            secret: Zeroizing::new(kp.private[..].try_into().unwrap()),
            public: kp.public[..].try_into().unwrap(),
            name: name.to_string(),
            enabled: true,
            bluetooth_enabled: false,
            peers: Vec::new(),
        }
    }

    pub fn peer(&self, key: &[u8; 32]) -> Option<&Peer> {
        self.peers.iter().find(|p| &p.key == key)
    }

    pub fn peer_mut(&mut self, key: &[u8; 32]) -> Option<&mut Peer> {
        self.peers.iter_mut().find(|p| &p.key == key)
    }

    pub fn encode(&self) -> Result<Zeroizing<Vec<u8>>, CodecError> {
        let mut o = Out::default();
        o.bytes(MARKER);
        o.bytes(&self.secret[..]);
        o.bytes(&self.public);
        o.string(&self.name, 240)?;
        o.u8(self.enabled as u8);
        o.u8(self.bluetooth_enabled as u8);
        o.i32(self.peers.len() as i32);
        for p in &self.peers {
            o.bytes(&p.key);
            o.string(&p.name, 240)?;
            o.string(&p.host, 240)?;
            o.i32(p.port as i32);
            o.string(&p.bluetooth, 64)?;
            o.i64(p.last_sync);
            o.i32(p.base.len() as i32);
            for (id, h) in &p.base {
                o.string(id, 36)?;
                o.bytes(h);
            }
        }
        Ok(Zeroizing::new(o.take()))
    }

    pub fn decode(b: &[u8]) -> Result<SyncState, CodecError> {
        let mut i = In::new(b);
        let marker = i.take(8)?;
        let v2 = marker == MARKER;
        if !v2 && marker != b"CSYNC001" {
            return Err(CodecError("Not a sync state file"));
        }
        let secret = Zeroizing::new(i.take(32)?.try_into().unwrap());
        let public = i.take(32)?.try_into().unwrap();
        let name = i.string(240)?;
        let enabled = i.u8()? == 1;
        let bluetooth_enabled = v2 && i.u8()? == 1;
        let count = i.count(64)?;
        let mut peers = Vec::with_capacity(count);
        for _ in 0..count {
            let key = i.take(32)?.try_into().unwrap();
            let name = i.string(240)?;
            let host = i.string(240)?;
            let port = i.i32()?;
            if !(0..=65535).contains(&port) {
                return Err(CodecError("Invalid port"));
            }
            let bluetooth = if v2 { i.string(64)? } else { String::new() };
            let last_sync = i.i64()?;
            let n = i.count(crate::codec::MAX_NOTES * 2)?;
            let mut base = Manifest::new();
            for _ in 0..n {
                let id = i.string(36)?;
                let h: Hash = i.take(32)?.try_into().unwrap();
                base.insert(id, h);
            }
            peers.push(Peer {
                key,
                name,
                host,
                port: port as u16,
                bluetooth,
                last_sync,
                base,
            });
        }
        i.finish()?;
        Ok(SyncState {
            secret,
            public,
            name,
            enabled,
            bluetooth_enabled,
            peers,
        })
    }
}

/// Short, human-checkable form of a device key, shown in device details.
pub fn fingerprint(key: &[u8; 32]) -> String {
    use sha2::{Digest, Sha256};
    let d = Sha256::digest([b"cairn-device".as_slice(), key].concat());
    d[..6]
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(":")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip() {
        let mut s = SyncState::generate("Desk");
        let mut base = Manifest::new();
        base.insert(crate::note::new_id(), [3; 32]);
        s.peers.push(Peer {
            key: [9; 32],
            name: "Phone".into(),
            host: "192.168.1.4".into(),
            port: 47812,
            bluetooth: String::new(),
            last_sync: 5,
            base,
        });
        let d = SyncState::decode(&s.encode().unwrap()).unwrap();
        assert_eq!(d.public, s.public);
        assert_eq!(d.peers, s.peers);
        assert_eq!(&d.secret[..], &s.secret[..]);
    }
}
