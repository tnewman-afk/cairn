//! Encrypted, mutually authenticated channel over TCP: Noise_XX_25519_ChaChaPoly_SHA256.
//!
//! Wire format: every frame is a big-endian u16 length and that many bytes. Three handshake frames
//! are followed by transport frames of at most 65,535 bytes of ciphertext. Application messages are
//! a u32 length and payload, split across as many transport frames as needed.
//! `NoiseXX.java` on the phone implements the same pattern; cross-language vectors live in
//! `desktop/testdata/noise_vectors.txt`.

use snow::StatelessTransportState;
use std::io::{self, Read, Write};
use std::net::TcpStream;
use std::sync::Arc;
use std::time::Duration;
use zeroize::Zeroizing;

pub const PATTERN: &str = "Noise_XX_25519_ChaChaPoly_SHA256";
pub const PROLOGUE: &[u8] = b"cairn-sync/1";
pub const MAX_MESSAGE: usize = 16 * 1024 * 1024;
const MAX_FRAME: usize = 65_535;
const TAG: usize = 16;

pub struct Secure {
    pub remote: [u8; 32],
    pub handshake_hash: [u8; 32],
    pub tx: Sender,
    pub rx: Receiver,
}

pub struct Sender {
    stream: TcpStream,
    state: Arc<StatelessTransportState>,
    nonce: u64,
}

pub struct Receiver {
    stream: TcpStream,
    state: Arc<StatelessTransportState>,
    nonce: u64,
    pending: Zeroizing<Vec<u8>>,
}

fn noise_err(e: snow::Error) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, format!("secure channel: {e}"))
}

fn write_frame(s: &mut impl Write, b: &[u8]) -> io::Result<()> {
    let mut frame = Vec::with_capacity(b.len() + 2);
    frame.extend_from_slice(&(b.len() as u16).to_be_bytes());
    frame.extend_from_slice(b);
    s.write_all(&frame)
}

fn read_frame(s: &mut impl Read) -> io::Result<Vec<u8>> {
    let mut len = [0u8; 2];
    s.read_exact(&mut len)?;
    let mut b = vec![0u8; u16::from_be_bytes(len) as usize];
    s.read_exact(&mut b)?;
    Ok(b)
}

fn builder<'a>(
    secret: &'a [u8; 32],
    ephemeral: Option<&'a [u8; 32]>,
) -> io::Result<snow::Builder<'a>> {
    let mut b = snow::Builder::new(PATTERN.parse().unwrap())
        .local_private_key(secret)
        .and_then(|b| b.prologue(PROLOGUE))
        .map_err(noise_err)?;
    if let Some(e) = ephemeral {
        b = b.fixed_ephemeral_key_for_testing_only(e);
    }
    Ok(b)
}

/// Client side. `check` sees the server's key before this device reveals its own identity.
pub fn connect(
    mut stream: TcpStream,
    secret: &[u8; 32],
    check: impl FnOnce(&[u8; 32]) -> bool,
) -> io::Result<Secure> {
    connect_with(&mut stream, secret, None, check).map(|(hs, _)| finish(stream, hs))?
}

/// Server side. The caller decides afterwards whether the client's key is acceptable.
pub fn accept(mut stream: TcpStream, secret: &[u8; 32]) -> io::Result<Secure> {
    accept_with(&mut stream, secret, None).map(|(hs, _)| finish(stream, hs))?
}

type Transcript = Vec<Vec<u8>>;

fn connect_with(
    stream: &mut TcpStream,
    secret: &[u8; 32],
    ephemeral: Option<&[u8; 32]>,
    check: impl FnOnce(&[u8; 32]) -> bool,
) -> io::Result<(snow::HandshakeState, Transcript)> {
    stream.set_read_timeout(Some(Duration::from_secs(15)))?;
    stream.set_nodelay(true)?;
    let mut hs = builder(secret, ephemeral)?
        .build_initiator()
        .map_err(noise_err)?;
    let mut buf = vec![0u8; MAX_FRAME];
    let mut transcript = Vec::new();
    let n = hs.write_message(&[], &mut buf).map_err(noise_err)?;
    write_frame(stream, &buf[..n])?;
    transcript.push(buf[..n].to_vec());
    let m2 = read_frame(stream)?;
    transcript.push(m2.clone());
    hs.read_message(&m2, &mut buf).map_err(noise_err)?;
    let remote: [u8; 32] = hs
        .get_remote_static()
        .and_then(|k| k.try_into().ok())
        .ok_or_else(|| io::Error::other("no key"))?;
    if !check(&remote) {
        return Err(io::Error::new(
            io::ErrorKind::PermissionDenied,
            "Unknown device",
        ));
    }
    let n = hs.write_message(&[], &mut buf).map_err(noise_err)?;
    write_frame(stream, &buf[..n])?;
    transcript.push(buf[..n].to_vec());
    Ok((hs, transcript))
}

fn accept_with(
    stream: &mut TcpStream,
    secret: &[u8; 32],
    ephemeral: Option<&[u8; 32]>,
) -> io::Result<(snow::HandshakeState, Transcript)> {
    stream.set_read_timeout(Some(Duration::from_secs(15)))?;
    stream.set_nodelay(true)?;
    let mut hs = builder(secret, ephemeral)?
        .build_responder()
        .map_err(noise_err)?;
    let mut buf = vec![0u8; MAX_FRAME];
    let mut transcript = Vec::new();
    let m1 = read_frame(stream)?;
    transcript.push(m1.clone());
    hs.read_message(&m1, &mut buf).map_err(noise_err)?;
    let n = hs.write_message(&[], &mut buf).map_err(noise_err)?;
    write_frame(stream, &buf[..n])?;
    transcript.push(buf[..n].to_vec());
    let m3 = read_frame(stream)?;
    transcript.push(m3.clone());
    hs.read_message(&m3, &mut buf).map_err(noise_err)?;
    Ok((hs, transcript))
}

fn finish(stream: TcpStream, hs: snow::HandshakeState) -> io::Result<Secure> {
    let remote: [u8; 32] = hs
        .get_remote_static()
        .and_then(|k| k.try_into().ok())
        .ok_or_else(|| io::Error::other("no key"))?;
    let handshake_hash: [u8; 32] = hs
        .get_handshake_hash()
        .try_into()
        .map_err(|_| io::Error::other("hash"))?;
    let state = Arc::new(hs.into_stateless_transport_mode().map_err(noise_err)?);
    // Pings arrive every 15 s; silence for longer than this means the peer is gone.
    stream.set_read_timeout(Some(Duration::from_secs(45)))?;
    let read = stream.try_clone()?;
    Ok(Secure {
        remote,
        handshake_hash,
        tx: Sender {
            stream,
            state: state.clone(),
            nonce: 0,
        },
        rx: Receiver {
            stream: read,
            state,
            nonce: 0,
            pending: Zeroizing::new(Vec::new()),
        },
    })
}

impl Sender {
    pub fn send(&mut self, msg: &[u8]) -> io::Result<()> {
        if msg.len() > MAX_MESSAGE {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "message too large",
            ));
        }
        let mut plain = Zeroizing::new(Vec::with_capacity(msg.len() + 4));
        plain.extend_from_slice(&(msg.len() as u32).to_be_bytes());
        plain.extend_from_slice(msg);
        let mut out = Vec::with_capacity(plain.len() + plain.len() / (MAX_FRAME - TAG) * 18 + 18);
        let mut ct = vec![0u8; MAX_FRAME];
        for chunk in plain.chunks(MAX_FRAME - TAG) {
            let n = self
                .state
                .write_message(self.nonce, chunk, &mut ct)
                .map_err(noise_err)?;
            self.nonce += 1;
            out.extend_from_slice(&(n as u16).to_be_bytes());
            out.extend_from_slice(&ct[..n]);
        }
        self.stream.write_all(&out)?;
        self.stream.flush()
    }

    pub fn shutdown(&self) {
        let _ = self.stream.shutdown(std::net::Shutdown::Both);
    }

    pub fn try_clone_stream(&self) -> io::Result<TcpStream> {
        self.stream.try_clone()
    }
}

impl Receiver {
    pub fn recv(&mut self) -> io::Result<Zeroizing<Vec<u8>>> {
        let mut plain = vec![0u8; MAX_FRAME];
        loop {
            if self.pending.len() >= 4 {
                let len = u32::from_be_bytes(self.pending[..4].try_into().unwrap()) as usize;
                if len > MAX_MESSAGE {
                    return Err(io::Error::new(
                        io::ErrorKind::InvalidData,
                        "message too large",
                    ));
                }
                if self.pending.len() >= 4 + len {
                    let msg = Zeroizing::new(self.pending[4..4 + len].to_vec());
                    self.pending.drain(..4 + len);
                    return Ok(msg);
                }
            }
            let frame = read_frame(&mut self.stream)?;
            let n = self
                .state
                .read_message(self.nonce, &frame, &mut plain)
                .map_err(noise_err)?;
            self.nonce += 1;
            self.pending.extend_from_slice(&plain[..n]);
            zeroize::Zeroize::zeroize(&mut plain[..n]);
        }
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::net::TcpListener;

    fn hex(b: &[u8]) -> String {
        b.iter().map(|x| format!("{x:02x}")).collect()
    }

    #[test]
    fn channel_round_trip() {
        let a = crate::syncstate::SyncState::generate("a");
        let b = crate::syncstate::SyncState::generate("b");
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let bs = b.secret.clone();
        let server = std::thread::spawn(move || {
            let (s, _) = listener.accept().unwrap();
            let mut sec = accept(s, &bs).unwrap();
            let m = sec.rx.recv().unwrap();
            sec.tx.send(&m).unwrap();
            (sec.remote, sec.handshake_hash)
        });
        let b_pub = b.public;
        let mut c = connect(TcpStream::connect(addr).unwrap(), &a.secret, |k| {
            *k == b_pub
        })
        .unwrap();
        let big: Vec<u8> = (0..200_000u32).map(|i| i as u8).collect();
        c.tx.send(&big).unwrap();
        assert_eq!(&c.rx.recv().unwrap()[..], &big[..]);
        let (remote, hash) = server.join().unwrap();
        assert_eq!(remote, a.public);
        assert_eq!(hash, c.handshake_hash);
    }

    /// Fixed keys and ephemerals so `NoiseXXTest.java` can check it produces identical bytes.
    #[test]
    fn cross_language_vectors() {
        let is: [u8; 32] = core::array::from_fn(|i| i as u8 + 1);
        let ie: [u8; 32] = core::array::from_fn(|i| i as u8 + 33);
        let rs: [u8; 32] = core::array::from_fn(|i| i as u8 + 65);
        let re: [u8; 32] = core::array::from_fn(|i| i as u8 + 97);
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let server = std::thread::spawn(move || {
            let (mut s, _) = listener.accept().unwrap();
            let (hs, _) = accept_with(&mut s, &rs, Some(&re)).unwrap();
            hs.into_stateless_transport_mode().unwrap()
        });
        let mut stream = TcpStream::connect(addr).unwrap();
        let (hs, transcript) = connect_with(&mut stream, &is, Some(&ie), |_| true).unwrap();
        let hash = hs.get_handshake_hash().to_vec();
        let initiator = hs.into_stateless_transport_mode().unwrap();
        let responder = server.join().unwrap();
        let mut a = vec![0u8; 64];
        let mut b = vec![0u8; 64];
        let na = initiator
            .write_message(0, b"\x00\x00\x00\x05hello", &mut a)
            .unwrap();
        let nb = responder
            .write_message(0, b"\x00\x00\x00\x05world", &mut b)
            .unwrap();
        let lines = [
            ("initiator_static", hex(&is)),
            ("initiator_ephemeral", hex(&ie)),
            ("responder_static", hex(&rs)),
            ("responder_ephemeral", hex(&re)),
            ("message1", hex(&transcript[0])),
            ("message2", hex(&transcript[1])),
            ("message3", hex(&transcript[2])),
            ("handshake_hash", hex(&hash)),
            ("initiator_transport_0", hex(&a[..na])),
            ("responder_transport_0", hex(&b[..nb])),
        ];
        let text: String = lines.iter().map(|(k, v)| format!("{k}={v}\n")).collect();
        let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../testdata/noise_vectors.txt");
        if std::env::var_os("CAIRN_WRITE_VECTORS").is_some() {
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(&path, &text).unwrap();
        } else {
            let saved = std::fs::read_to_string(&path).unwrap().replace('\r', "");
            assert_eq!(saved, text, "vectors changed");
        }
    }
}
