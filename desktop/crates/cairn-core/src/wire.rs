//! Sync messages carried inside the encrypted channel. `SyncWire.java` uses the same layout:
//! one type byte, then big-endian fields; strings and records are length-prefixed.

use crate::codec::{CodecError, In, Out};
use crate::merge::Hash;

/// 2 adds attached files and login-code items; both devices must understand them.
pub const PROTOCOL: u16 = 2;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Msg {
    /// First message from each side. `pairing` asks to run the pairing ceremony.
    Hello {
        protocol: u16,
        name: String,
        pairing: bool,
    },
    /// Pairing step 1 (responder): SHA-256 commitment to its nonce.
    PairCommit(Hash),
    /// Pairing steps 2 and 3: initiator nonce, then responder's revealed nonce.
    PairNonce(Hash),
    /// The person confirmed that both screens show the same code.
    PairConfirm,
    PairReject,
    GetManifest,
    Manifest {
        version: u64,
        entries: Vec<(String, Hash)>,
    },
    GetRecords(Vec<String>),
    Records(Vec<Vec<u8>>),
    Apply {
        if_version: u64,
        upserts: Vec<Vec<u8>>,
        deletes: Vec<String>,
    },
    Applied {
        ok: bool,
        version: u64,
    },
    /// The sender's vault changed; the initiator should run another round.
    Changed,
    Ping,
    Pong,
    /// The vault was locked; the connection closes.
    Locked,
    Error(String),
    /// Which attached files does the other device hold and still need?
    GetFiles,
    Files {
        have: Vec<String>,
        /// File IDs with the next chunk the sender wants.
        wanted: Vec<(String, u32)>,
    },
    GetChunk {
        id: String,
        index: u32,
    },
    /// Empty data means the file is no longer available.
    Chunk {
        id: String,
        index: u32,
        data: Vec<u8>,
    },
    PutChunk {
        id: String,
        index: u32,
        data: Vec<u8>,
    },
    ChunkStored(bool),
    /// Both vaults agreed when the responder's was at `version`, except for these records.
    Synced {
        version: u64,
        except: Vec<String>,
    },
}

fn ids(o: &mut Out, v: &[String]) -> Result<(), CodecError> {
    o.i32(v.len() as i32);
    for id in v {
        o.string(id, 36)?;
    }
    Ok(())
}

fn blobs(o: &mut Out, v: &[Vec<u8>]) {
    o.i32(v.len() as i32);
    for b in v {
        o.blob(b);
    }
}

const MAX_ITEMS: usize = 6000;
const MAX_FILES: usize = 300_000;
const MAX_RECORD: usize = crate::crypto::MAX_FILE;

fn read_ids(i: &mut In) -> Result<Vec<String>, CodecError> {
    let n = i.count(MAX_ITEMS)?;
    (0..n).map(|_| i.string(36)).collect()
}

fn read_blobs(i: &mut In) -> Result<Vec<Vec<u8>>, CodecError> {
    let n = i.count(MAX_ITEMS)?;
    (0..n).map(|_| i.blob(MAX_RECORD)).collect()
}

fn hash(i: &mut In) -> Result<Hash, CodecError> {
    Ok(i.take(32)?.try_into().unwrap())
}

impl Msg {
    pub fn encode(&self) -> Result<zeroize::Zeroizing<Vec<u8>>, CodecError> {
        let mut o = Out::default();
        match self {
            Msg::Hello {
                protocol,
                name,
                pairing,
            } => {
                o.u8(1);
                o.i32(*protocol as i32);
                o.string(name, 240)?;
                o.u8(*pairing as u8);
            }
            Msg::PairCommit(h) => {
                o.u8(2);
                o.bytes(h);
            }
            Msg::PairNonce(h) => {
                o.u8(3);
                o.bytes(h);
            }
            Msg::PairConfirm => o.u8(4),
            Msg::PairReject => o.u8(5),
            Msg::GetManifest => o.u8(6),
            Msg::Manifest { version, entries } => {
                o.u8(7);
                o.i64(*version as i64);
                o.i32(entries.len() as i32);
                for (id, h) in entries {
                    o.string(id, 36)?;
                    o.bytes(h);
                }
            }
            Msg::GetRecords(v) => {
                o.u8(8);
                ids(&mut o, v)?;
            }
            Msg::Records(v) => {
                o.u8(9);
                blobs(&mut o, v);
            }
            Msg::Apply {
                if_version,
                upserts,
                deletes,
            } => {
                o.u8(10);
                o.i64(*if_version as i64);
                blobs(&mut o, upserts);
                ids(&mut o, deletes)?;
            }
            Msg::Applied { ok, version } => {
                o.u8(11);
                o.u8(*ok as u8);
                o.i64(*version as i64);
            }
            Msg::Changed => o.u8(12),
            Msg::Ping => o.u8(13),
            Msg::Pong => o.u8(14),
            Msg::Locked => o.u8(15),
            Msg::Error(m) => {
                o.u8(16);
                o.string(m, 1000)?;
            }
            Msg::GetFiles => o.u8(17),
            Msg::Files { have, wanted } => {
                o.u8(18);
                ids(&mut o, have)?;
                o.i32(wanted.len() as i32);
                for (id, next) in wanted {
                    o.string(id, 36)?;
                    o.u32(*next);
                }
            }
            Msg::GetChunk { id, index } => {
                o.u8(19);
                o.string(id, 36)?;
                o.u32(*index);
            }
            Msg::Chunk { id, index, data } | Msg::PutChunk { id, index, data } => {
                o.u8(if matches!(self, Msg::Chunk { .. }) {
                    20
                } else {
                    21
                });
                o.string(id, 36)?;
                o.u32(*index);
                o.blob(data);
            }
            Msg::ChunkStored(ok) => {
                o.u8(22);
                o.u8(*ok as u8);
            }
            Msg::Synced { version, except } => {
                o.u8(23);
                o.i64(*version as i64);
                ids(&mut o, except)?;
            }
        }
        Ok(zeroize::Zeroizing::new(o.take()))
    }

    pub fn decode(b: &[u8]) -> Result<Msg, CodecError> {
        let mut i = In::new(b);
        let m = match i.u8()? {
            1 => {
                let protocol = i.i32()?;
                let name = i.string(240)?;
                let pairing = i.u8()? == 1;
                Msg::Hello {
                    protocol: protocol.clamp(0, u16::MAX as i32) as u16,
                    name,
                    pairing,
                }
            }
            2 => Msg::PairCommit(hash(&mut i)?),
            3 => Msg::PairNonce(hash(&mut i)?),
            4 => Msg::PairConfirm,
            5 => Msg::PairReject,
            6 => Msg::GetManifest,
            7 => {
                let version = i.i64()? as u64;
                let n = i.count(MAX_ITEMS)?;
                let mut entries = Vec::with_capacity(n);
                for _ in 0..n {
                    let id = i.string(36)?;
                    entries.push((id, hash(&mut i)?));
                }
                Msg::Manifest { version, entries }
            }
            8 => Msg::GetRecords(read_ids(&mut i)?),
            9 => Msg::Records(read_blobs(&mut i)?),
            10 => {
                let if_version = i.i64()? as u64;
                let upserts = read_blobs(&mut i)?;
                let deletes = read_ids(&mut i)?;
                Msg::Apply {
                    if_version,
                    upserts,
                    deletes,
                }
            }
            11 => {
                let ok = i.u8()? == 1;
                Msg::Applied {
                    ok,
                    version: i.i64()? as u64,
                }
            }
            12 => Msg::Changed,
            13 => Msg::Ping,
            14 => Msg::Pong,
            15 => Msg::Locked,
            16 => Msg::Error(i.string(1000)?),
            17 => Msg::GetFiles,
            18 => {
                let n = i.count(MAX_FILES)?;
                let have = (0..n).map(|_| i.string(36)).collect::<Result<_, _>>()?;
                let n = i.count(MAX_FILES)?;
                let wanted = (0..n)
                    .map(|_| Ok((i.string(36)?, i.u32()?)))
                    .collect::<Result<_, CodecError>>()?;
                Msg::Files { have, wanted }
            }
            19 => Msg::GetChunk {
                id: i.string(36)?,
                index: i.u32()?,
            },
            t @ (20 | 21) => {
                let id = i.string(36)?;
                let index = i.u32()?;
                let data = i.blob(MAX_RECORD)?;
                if t == 20 {
                    Msg::Chunk { id, index, data }
                } else {
                    Msg::PutChunk { id, index, data }
                }
            }
            22 => Msg::ChunkStored(i.u8()? == 1),
            23 => Msg::Synced {
                version: i.i64()? as u64,
                except: read_ids(&mut i)?,
            },
            _ => return Err(CodecError("Unknown message")),
        };
        i.finish()?;
        Ok(m)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip() {
        let all = vec![
            Msg::Hello {
                protocol: 1,
                name: "Pixel".into(),
                pairing: true,
            },
            Msg::PairCommit([1; 32]),
            Msg::Manifest {
                version: 9,
                entries: vec![(crate::note::new_id(), [2; 32])],
            },
            Msg::Apply {
                if_version: 3,
                upserts: vec![vec![1, 2]],
                deletes: vec![crate::note::new_id()],
            },
            Msg::Applied {
                ok: true,
                version: 4,
            },
            Msg::Error("x".into()),
            Msg::Files {
                have: vec![crate::note::new_id()],
                wanted: vec![(crate::note::new_id(), 7)],
            },
            Msg::GetChunk {
                id: crate::note::new_id(),
                index: 4,
            },
            Msg::PutChunk {
                id: crate::note::new_id(),
                index: 4,
                data: vec![1, 2, 3],
            },
            Msg::ChunkStored(true),
            Msg::Synced {
                version: 8,
                except: vec![crate::note::new_id()],
            },
        ];
        for m in all {
            assert_eq!(Msg::decode(&m.encode().unwrap()).unwrap(), m);
        }
    }
}
