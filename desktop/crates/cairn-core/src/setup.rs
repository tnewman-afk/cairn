//! First-device setup transfers an encrypted vault only after matching-code approval on both
//! screens. The receiver must unlock it locally with the existing password; no key/password moves.
use crate::{
    bluetooth, channel, crypto, hub,
    syncstate::{Peer, SyncState},
};
use std::{
    io,
    net::{TcpListener, TcpStream},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
        mpsc,
    },
    time::{Duration, Instant},
};

pub const PORT: u16 = 47813;
pub enum Event {
    Code {
        name: String,
        code: String,
        answer: mpsc::Sender<bool>,
    },
    Received(Received),
    Done,
    Error(String),
}
#[derive(Clone)]
pub struct Snapshot {
    pub sealed: Vec<u8>,
    pub base: crate::merge::Manifest,
}
pub struct Received {
    pub sealed: Vec<u8>,
    pub state: SyncState,
}
pub struct Session {
    stop: Arc<AtomicBool>,
    streams: Arc<Mutex<Vec<TcpStream>>>,
    pub port: u16,
}
impl Drop for Session {
    fn drop(&mut self) {
        self.cancel();
    }
}
impl Session {
    pub fn cancel(&self) {
        self.stop.store(true, Ordering::Relaxed);
        for s in self.streams.lock().unwrap().drain(..) {
            let _ = s.shutdown(std::net::Shutdown::Both);
        }
    }
}
fn invalid() -> io::Error {
    io::Error::other("The other device sent an invalid setup message")
}
fn text(kind: u8, name: &str) -> Vec<u8> {
    let name: String = name.chars().take(60).collect();
    let mut b = vec![kind];
    b.extend(name.as_bytes());
    b
}
fn name(b: &[u8], kind: u8) -> io::Result<String> {
    if b.first() != Some(&kind) || b.len() > 241 {
        return Err(invalid());
    }
    String::from_utf8(b[1..].to_vec()).map_err(|_| invalid())
}
fn hash(b: &[u8], kind: u8) -> io::Result<[u8; 32]> {
    if b.len() != 33 || b[0] != kind {
        return Err(invalid());
    }
    b[1..].try_into().map_err(|_| invalid())
}
fn send_hash(sec: &mut channel::Secure, kind: u8, h: &[u8; 32]) -> io::Result<()> {
    let mut b = vec![kind];
    b.extend(h);
    sec.tx.send(&b)
}
fn commit(b: &[u8; 32]) -> [u8; 32] {
    use sha2::{Digest, Sha256};
    Sha256::digest([b"cairn-setup-commit".as_slice(), b].concat()).into()
}
fn approve(
    sec: &mut channel::Secure,
    who: String,
    code: String,
    notify: &dyn Fn(Event),
    stop: &AtomicBool,
) -> io::Result<()> {
    let (tx, rx) = mpsc::channel();
    notify(Event::Code {
        name: who,
        code,
        answer: tx,
    });
    let deadline = Instant::now() + Duration::from_secs(120);
    let accepted = loop {
        if stop.load(Ordering::Relaxed) || Instant::now() >= deadline {
            break false;
        }
        match rx.recv_timeout(Duration::from_millis(200)) {
            Ok(b) => break b,
            Err(mpsc::RecvTimeoutError::Disconnected) => break false,
            _ => {}
        }
    };
    sec.tx.send(&[if accepted { 45 } else { 46 }])?;
    if !accepted {
        return Err(io::Error::other("Transfer cancelled"));
    }
    if sec.rx.recv()?.as_slice() != [45] {
        return Err(io::Error::other("The other device declined the transfer"));
    }
    Ok(())
}
type Notify = Arc<dyn Fn(Event) + Send + Sync>;
pub fn receive(address: String, device_name: String, notify: Notify) -> Session {
    let stop = Arc::new(AtomicBool::new(false));
    let streams = Arc::new(Mutex::new(Vec::new()));
    let result = Session {
        stop: stop.clone(),
        streams: streams.clone(),
        port: 0,
    };
    std::thread::spawn(move || {
        let run = || -> io::Result<Received> {
            let (stream, host) = if let Some(mac) = address.strip_prefix("bt:") {
                (bluetooth::connect(mac, bluetooth::SETUP)?, String::new())
            } else {
                let addr: std::net::SocketAddr = address.parse().map_err(|_| {
                    io::Error::other(
                        "Enter the address shown on the other device, including its port",
                    )
                })?;
                if !hub::allowed(addr.ip()) {
                    return Err(io::Error::other("Only local network addresses can be used"));
                }
                (
                    TcpStream::connect_timeout(&addr, Duration::from_secs(5))?,
                    addr.ip().to_string(),
                )
            };
            streams.lock().unwrap().push(stream.try_clone()?);
            if stop.load(Ordering::Relaxed) {
                return Err(io::Error::other("Transfer cancelled"));
            }
            let mut state = SyncState::generate(&device_name);
            let mut sec = channel::connect(stream, &state.secret, |_| true)?;
            sec.tx
                .try_clone_stream()?
                .set_read_timeout(Some(Duration::from_secs(125)))?;
            sec.tx.send(&text(40, &device_name))?;
            let who = name(&sec.rx.recv()?, 41)?;
            let commitment = hash(&sec.rx.recv()?, 42)?;
            let mine: [u8; 32] = rand::random();
            send_hash(&mut sec, 43, &mine)?;
            let theirs = hash(&sec.rx.recv()?, 44)?;
            if commit(&theirs) != commitment {
                return Err(invalid());
            }
            let code = hub::pairing_code(&sec.handshake_hash, &mine, &theirs);
            approve(&mut sec, who.clone(), code, &*notify, &stop)?;
            let payload = sec.rx.recv()?;
            if payload.first() != Some(&47) || payload.len() > crypto::MAX_FILE + 1 {
                return Err(invalid());
            }
            crypto::salt(&payload[1..]).map_err(|_| invalid())?;
            state.bluetooth_enabled = address.starts_with("bt:");
            state.peers.push(Peer {
                key: sec.remote,
                name: who,
                host,
                port: hub::DEFAULT_PORT,
                bluetooth: address.strip_prefix("bt:").unwrap_or("").to_string(),
                last_sync: 0,
                base: Default::default(),
            });
            sec.tx.send(&[48])?;
            sec.tx.shutdown();
            Ok(Received {
                sealed: payload[1..].to_vec(),
                state,
            })
        };
        match run() {
            Ok(r) if !stop.load(Ordering::Relaxed) => notify(Event::Received(r)),
            Err(e) if !stop.load(Ordering::Relaxed) => notify(Event::Error(e.to_string())),
            _ => {}
        }
    });
    result
}

pub fn offer(
    identity: SyncState,
    vault: Arc<dyn Fn() -> Result<Snapshot, String> + Send + Sync>,
    paired: Arc<dyn Fn(Peer) -> Result<(), String> + Send + Sync>,
    notify: Notify,
    use_bluetooth: bool,
) -> io::Result<Session> {
    let listener =
        TcpListener::bind(("0.0.0.0", PORT)).or_else(|_| TcpListener::bind(("0.0.0.0", 0)))?;
    listener.set_nonblocking(true)?;
    let port = listener.local_addr()?.port();
    let stop = Arc::new(AtomicBool::new(false));
    let streams = Arc::new(Mutex::new(Vec::new()));
    let result = Session {
        stop: stop.clone(),
        streams: streams.clone(),
        port,
    };
    if use_bluetooth {
        let s = stop.clone();
        let n = notify.clone();
        std::thread::spawn(move || {
            if let Err(e) = bluetooth::listen(bluetooth::SETUP, port, s) {
                n(Event::Error(format!(
                    "Bluetooth: {e}. Wi-Fi transfer remains available."
                )));
            }
        });
    }
    std::thread::spawn(move || {
        let deadline = Instant::now() + Duration::from_secs(120);
        while !stop.load(Ordering::Relaxed) && Instant::now() < deadline {
            let (stream, addr) = match listener.accept() {
                Ok(v) => v,
                Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(100));
                    continue;
                }
                Err(_) => break,
            };
            if !hub::allowed(addr.ip()) {
                continue;
            }
            if stop.load(Ordering::Relaxed) {
                break;
            }
            // Winsock inherits listener nonblocking mode; Unix accept does not.
            if stream.set_nonblocking(false).is_err() {
                continue;
            }
            if let Ok(s) = stream.try_clone() {
                streams.lock().unwrap().push(s);
            }
            let run = || -> io::Result<()> {
                let mut sec = channel::accept(stream, &identity.secret)?;
                sec.tx
                    .try_clone_stream()?
                    .set_read_timeout(Some(Duration::from_secs(125)))?;
                let who = name(&sec.rx.recv()?, 40)?;
                sec.tx.send(&text(41, &identity.name))?;
                let mine: [u8; 32] = rand::random();
                send_hash(&mut sec, 42, &commit(&mine))?;
                let theirs = hash(&sec.rx.recv()?, 43)?;
                send_hash(&mut sec, 44, &mine)?;
                let code = hub::pairing_code(&sec.handshake_hash, &theirs, &mine);
                approve(&mut sec, who.clone(), code, &*notify, &stop)?;
                let snapshot = vault().map_err(io::Error::other)?;
                let mut payload = vec![47];
                payload.extend(snapshot.sealed);
                sec.tx.send(&payload)?;
                if sec.rx.recv()?.as_slice() != [48] {
                    return Err(invalid());
                }
                if stop.load(Ordering::Relaxed) {
                    return Err(io::Error::other("Transfer cancelled"));
                }
                paired(Peer {
                    key: sec.remote,
                    name: who,
                    host: if addr.ip().is_loopback() {
                        String::new()
                    } else {
                        addr.ip().to_string()
                    },
                    port: hub::DEFAULT_PORT,
                    bluetooth: String::new(),
                    last_sync: 0,
                    base: snapshot.base,
                })
                .map_err(io::Error::other)?;
                sec.tx.shutdown();
                Ok(())
            };
            let outcome = run();
            streams.lock().unwrap().clear();
            match outcome {
                Ok(()) => {
                    notify(Event::Done);
                    break;
                }
                Err(e) => {
                    if !stop.load(Ordering::Relaxed) {
                        notify(Event::Error(e.to_string()));
                    }
                }
            }
        }
        if Instant::now() >= deadline && !stop.load(Ordering::Relaxed) {
            notify(Event::Error(
                "Transfer offer expired. Open a new offer to try again.".into(),
            ));
        }
        stop.store(true, Ordering::Relaxed);
        for s in streams.lock().unwrap().drain(..) {
            let _ = s.shutdown(std::net::Shutdown::Both);
        }
    });
    Ok(result)
}
