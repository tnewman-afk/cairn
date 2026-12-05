//! The sync engine: listens on the local network, reconnects to paired devices, runs the pairing
//! ceremony and keeps each paired connection open so changes flow both ways within a second.
//!
//! Roles: the device that dials is the *initiator* and drives every merge round; the other side
//! only answers requests and says `Changed` when its vault changes. Phones always dial computers.
//! A computer dials the computers it paired with by dialling them.

use crate::channel::{self, Sender};
use crate::codec;
use crate::discovery::{self, Discovery, Found};
use crate::merge::{self, Manifest};
use crate::note::{Note, now_ms};
use crate::syncstate::{self, Peer, SyncState};
use crate::wire::{Msg, PROTOCOL};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const DEFAULT_PORT: u16 = 47812;
const PAIR_WINDOW: Duration = Duration::from_secs(120);
const PING: Duration = Duration::from_secs(15);
const REPLY: Duration = Duration::from_secs(60);
const DEBOUNCE: Duration = Duration::from_millis(200);

/// What the sync engine needs from the unlocked vault. Every call may fail once the vault locks.
pub trait VaultHost: Send + Sync + 'static {
    /// Hashes of every record and a version that changes with each commit. `None` when locked.
    fn manifest(&self) -> Option<(Manifest, u64)>;
    /// Copies of the requested records that still exist.
    fn records(&self, ids: &[String]) -> Option<Vec<Note>>;
    /// Commits the change if the vault is still at `if_version`. `Ok(None)` means it moved on.
    fn apply(
        &self,
        if_version: u64,
        upserts: Vec<Note>,
        deletes: &[String],
    ) -> Result<Option<u64>, String>;
    /// Records open in an editor. Sync leaves them for a later round.
    fn busy(&self) -> HashSet<String>;
    /// Encrypts and stores the sync state with the vault key.
    fn save_state(&self, state: &SyncState) -> Result<(), String>;
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Event {
    /// Connection or sync status changed; read `Hub::status`.
    Status,
    /// Sync changed the local vault; refresh any open lists.
    VaultUpdated,
    /// Ask the person to compare this code with the other screen, then call `Hub::answer`.
    Pairing {
        conn: u64,
        name: String,
        code: String,
    },
    Paired {
        name: String,
    },
    PairFailed {
        reason: String,
    },
}

#[derive(Clone, Debug)]
pub struct PeerStatus {
    pub key: [u8; 32],
    pub name: String,
    pub fingerprint: String,
    pub connected: bool,
    pub syncing: bool,
    pub last_sync: i64,
    pub address: String,
    pub error: String,
}

enum Input {
    Remote(Msg),
    Local,
    User(bool),
    Closed(String),
}

struct Conn {
    initiator: bool,
    peer: Option<[u8; 32]>,
    input: mpsc::Sender<Input>,
    stream: TcpStream,
}

struct Inner {
    host: Arc<dyn VaultHost>,
    state: Mutex<SyncState>,
    notify: Box<dyn Fn(Event) + Send + Sync>,
    conns: Mutex<HashMap<u64, Conn>>,
    next: AtomicU64,
    pairing_until: Mutex<Option<Instant>>,
    found: Arc<Mutex<Vec<Found>>>,
    errors: Mutex<HashMap<[u8; 32], String>>,
    syncing: Mutex<HashSet<[u8; 32]>>,
    dialing: Mutex<HashMap<[u8; 32], Instant>>,
    stop: Arc<AtomicBool>,
    /// Whether this device may accept connections, and whether it has started to.
    may_listen: AtomicBool,
    listening: AtomicBool,
    port: AtomicU16,
    kick: Mutex<Option<mpsc::Sender<()>>>,
    discovery: Mutex<Option<Discovery>>,
}

#[derive(Clone)]
pub struct Hub(Arc<Inner>);

fn commit(nonce: &[u8; 32]) -> [u8; 32] {
    Sha256::digest([b"cairn-pair-commit".as_slice(), nonce].concat()).into()
}

/// Six digits both screens show. Binding both nonces after a commitment stops a relay from
/// choosing keys until the codes match.
pub fn pairing_code(
    handshake: &[u8; 32],
    initiator_nonce: &[u8; 32],
    responder_nonce: &[u8; 32],
) -> String {
    let d = Sha256::digest(
        [
            b"cairn-pair-code".as_slice(),
            handshake,
            initiator_nonce,
            responder_nonce,
        ]
        .concat(),
    );
    let n = u32::from_be_bytes(d[..4].try_into().unwrap()) % 1_000_000;
    format!("{:03} {:03}", n / 1000, n % 1000)
}

impl Hub {
    /// Starts sync for an unlocked vault. `listen` accepts connections and advertises this device.
    pub fn start(
        host: Arc<dyn VaultHost>,
        state: SyncState,
        notify: impl Fn(Event) + Send + Sync + 'static,
        listen: bool,
    ) -> Hub {
        let inner = Arc::new(Inner {
            host,
            state: Mutex::new(state),
            notify: Box::new(notify),
            conns: Mutex::new(HashMap::new()),
            next: AtomicU64::new(1),
            pairing_until: Mutex::new(None),
            found: Arc::new(Mutex::new(Vec::new())),
            errors: Mutex::new(HashMap::new()),
            syncing: Mutex::new(HashSet::new()),
            dialing: Mutex::new(HashMap::new()),
            stop: Arc::new(AtomicBool::new(false)),
            may_listen: AtomicBool::new(listen),
            listening: AtomicBool::new(false),
            port: AtomicU16::new(0),
            kick: Mutex::new(None),
            discovery: Mutex::new(None),
        });
        let hub = Hub(inner);
        // Stay off the network until there is something to sync with or pairing is opened.
        if listen && !hub.0.state.lock().unwrap().peers.is_empty() {
            hub.listen();
        }
        if hub.0.state.lock().unwrap().bluetooth_enabled {
            hub.listen();
        }
        hub.start_dialer();
        hub
    }

    fn listen(&self) {
        if !self.0.may_listen.load(Ordering::Relaxed)
            || self.0.listening.swap(true, Ordering::Relaxed)
        {
            return;
        }
        let listener = TcpListener::bind(("0.0.0.0", DEFAULT_PORT))
            .or_else(|_| TcpListener::bind(("0.0.0.0", 0)));
        let Ok(listener) = listener else { return };
        let port = listener.local_addr().map(|a| a.port()).unwrap_or(0);
        self.0.port.store(port, Ordering::Relaxed);
        if self.0.state.lock().unwrap().bluetooth_enabled {
            let stop = self.0.stop.clone();
            let inner = self.0.clone();
            std::thread::spawn(move || {
                if let Err(e) = crate::bluetooth::listen(crate::bluetooth::SYNC, port, stop) {
                    (inner.notify)(Event::PairFailed {
                        reason: format!(
                            "Bluetooth could not start: {e}. Wi-Fi is still available."
                        ),
                    });
                }
            });
        }
        let inner = self.0.clone();
        std::thread::Builder::new()
            .name("cairn-listen".into())
            .spawn(move || {
                for stream in listener.incoming() {
                    if inner.stop.load(Ordering::Relaxed) {
                        break;
                    }
                    let Ok(stream) = stream else { continue };
                    let peer = stream.peer_addr().ok();
                    if !peer.map(|a| allowed(a.ip())).unwrap_or(false) {
                        continue;
                    }
                    let inner = inner.clone();
                    let _ =
                        std::thread::Builder::new()
                            .name("cairn-conn".into())
                            .spawn(move || {
                                let secret = inner.state.lock().unwrap().secret.clone();
                                if let Ok(sec) = channel::accept(stream, &secret) {
                                    run(&inner, sec, false, peer.unwrap(), false);
                                }
                            });
                }
            })
            .ok();
        let (name, id) = {
            let s = self.0.state.lock().unwrap();
            (s.name.clone(), discovery::device_id(&s.public))
        };
        let inner = self.0.clone();
        let changed = move || {
            if let Some(k) = inner.kick.lock().unwrap().as_ref() {
                let _ = k.send(());
            }
            (inner.notify)(Event::Status);
        };
        if let Ok(d) = Discovery::start(&name, &id, port, self.0.found.clone(), changed) {
            *self.0.discovery.lock().unwrap() = Some(d);
        }
    }

    fn start_dialer(&self) {
        let (tx, rx) = mpsc::channel();
        *self.0.kick.lock().unwrap() = Some(tx);
        let inner = self.0.clone();
        std::thread::Builder::new()
            .name("cairn-dialer".into())
            .spawn(move || {
                while !inner.stop.load(Ordering::Relaxed) {
                    dial_known(&inner);
                    match rx.recv_timeout(Duration::from_secs(10)) {
                        Err(RecvTimeoutError::Disconnected) => break,
                        _ => while rx.try_recv().is_ok() {},
                    }
                }
            })
            .ok();
    }

    /// Closes every connection and stops listening. Call when the vault locks.
    pub fn stop(&self) {
        if self.0.stop.swap(true, Ordering::Relaxed) {
            return;
        }
        *self.0.kick.lock().unwrap() = None;
        *self.0.discovery.lock().unwrap() = None;
        let port = self.0.port.load(Ordering::Relaxed);
        if port != 0 {
            // Wake the blocking accept so its thread can exit.
            let _ = TcpStream::connect_timeout(
                &SocketAddr::from(([127, 0, 0, 1], port)),
                Duration::from_millis(200),
            );
        }
        for (_, c) in self.0.conns.lock().unwrap().drain() {
            let _ = c.input.send(Input::Closed("locked".into()));
            let _ = c.stream.shutdown(std::net::Shutdown::Both);
        }
        let mut s = self.0.state.lock().unwrap();
        for p in s.peers.iter_mut() {
            p.base.clear();
        }
        zeroize::Zeroize::zeroize(&mut s.secret[..]);
    }

    /// Tell connected devices that this vault changed.
    pub fn local_changed(&self) {
        self.0.broadcast(None);
    }

    pub fn sync_now(&self) {
        self.0.broadcast(None);
        self.0.dialing.lock().unwrap().clear();
        if let Some(k) = self.0.kick.lock().unwrap().as_ref() {
            let _ = k.send(());
        }
    }

    pub fn open_pairing(&self) {
        self.listen();
        *self.0.pairing_until.lock().unwrap() = Some(Instant::now() + PAIR_WINDOW);
        (self.0.notify)(Event::Status);
    }

    pub fn close_pairing(&self) {
        *self.0.pairing_until.lock().unwrap() = None;
        (self.0.notify)(Event::Status);
    }

    pub fn pairing_remaining(&self) -> Option<Duration> {
        self.0.pairing_remaining()
    }

    /// Dials another device to pair. Both screens then show a code via `Event::Pairing`.
    pub fn pair_with(&self, host: IpAddr, port: u16) {
        let inner = self.0.clone();
        std::thread::spawn(move || {
            if let Err(e) = dial(&inner, SocketAddr::new(host, port), true) {
                (inner.notify)(Event::PairFailed { reason: e });
            }
        });
    }

    /// The person's answer to `Event::Pairing`.
    pub fn answer(&self, conn: u64, accept: bool) {
        if let Some(c) = self.0.conns.lock().unwrap().get(&conn) {
            let _ = c.input.send(Input::User(accept));
        }
    }

    pub fn remove_peer(&self, key: &[u8; 32]) {
        {
            let mut s = self.0.state.lock().unwrap();
            s.peers.retain(|p| &p.key != key);
            let _ = self.0.host.save_state(&s);
        }
        for c in self.0.conns.lock().unwrap().values() {
            if c.peer.as_ref() == Some(key) {
                let _ = c.stream.shutdown(std::net::Shutdown::Both);
            }
        }
        (self.0.notify)(Event::Status);
    }

    pub fn rename(&self, name: &str) {
        let mut s = self.0.state.lock().unwrap();
        s.name = name.chars().take(60).collect();
        let _ = self.0.host.save_state(&s);
    }

    pub fn status(&self) -> Vec<PeerStatus> {
        let s = self.0.state.lock().unwrap();
        let conns = self.0.conns.lock().unwrap();
        let errors = self.0.errors.lock().unwrap();
        let syncing = self.0.syncing.lock().unwrap();
        s.peers
            .iter()
            .map(|p| PeerStatus {
                key: p.key,
                name: p.name.clone(),
                fingerprint: syncstate::fingerprint(&p.key),
                connected: conns.values().any(|c| c.peer == Some(p.key)),
                syncing: syncing.contains(&p.key),
                last_sync: p.last_sync,
                address: if p.host.is_empty() {
                    String::new()
                } else {
                    format!("{}:{}", p.host, p.port)
                },
                error: errors.get(&p.key).cloned().unwrap_or_default(),
            })
            .collect()
    }

    /// Devices advertising on this network that are not paired yet.
    pub fn found(&self) -> Vec<Found> {
        let s = self.0.state.lock().unwrap();
        let paired: HashSet<String> = s
            .peers
            .iter()
            .map(|p| discovery::device_id(&p.key))
            .collect();
        self.0
            .found
            .lock()
            .unwrap()
            .iter()
            .filter(|f| !paired.contains(&f.id))
            .cloned()
            .collect()
    }

    pub fn port(&self) -> u16 {
        self.0.port.load(Ordering::Relaxed)
    }

    /// False until pairing is opened or a paired device exists.
    pub fn listening(&self) -> bool {
        self.0.listening.load(Ordering::Relaxed)
    }

    pub fn identity(&self) -> SyncState {
        let s = self.0.state.lock().unwrap();
        SyncState::decode(&s.encode().expect("sync state")).expect("sync state")
    }

    pub fn register_peer(&self, peer: Peer) -> Result<(), String> {
        if self.0.stop.load(Ordering::Relaxed) {
            return Err("The vault locked".into());
        }
        let mut s = self.0.state.lock().unwrap();
        if s.peer(&peer.key).is_none() {
            if s.peers.len() >= 64 {
                return Err("Remove an old paired device first".into());
            }
            s.peers.push(peer);
        }
        self.0.host.save_state(&s)?;
        drop(s);
        self.listen();
        (self.0.notify)(Event::Status);
        Ok(())
    }

    pub fn name(&self) -> String {
        self.0.state.lock().unwrap().name.clone()
    }

    pub fn fingerprint(&self) -> String {
        syncstate::fingerprint(&self.0.state.lock().unwrap().public)
    }
}

impl Inner {
    fn pairing_remaining(&self) -> Option<Duration> {
        let mut until = self.pairing_until.lock().unwrap();
        match *until {
            Some(t) if t > Instant::now() => Some(t - Instant::now()),
            Some(_) => {
                *until = None;
                None
            }
            None => None,
        }
    }

    fn broadcast(&self, except: Option<u64>) {
        for (id, c) in self.conns.lock().unwrap().iter() {
            if Some(*id) != except && c.peer.is_some() {
                let _ = c.input.send(Input::Local);
            }
        }
    }

    fn set_error(&self, key: &[u8; 32], e: &str) {
        let mut errors = self.errors.lock().unwrap();
        if e.is_empty() {
            errors.remove(key);
        } else {
            errors.insert(*key, e.to_string());
        }
    }
}

/// Only local-network addresses: private, link-local, loopback and carrier-grade NAT ranges.
pub fn allowed(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => {
            let o = v.octets();
            v.is_private()
                || v.is_link_local()
                || v.is_loopback()
                || (o[0] == 100 && (64..128).contains(&o[1]))
        }
        IpAddr::V6(v) => {
            if let Some(v4) = v.to_ipv4_mapped() {
                return allowed(IpAddr::V4(v4));
            }
            let s = v.segments();
            v.is_loopback() || (s[0] & 0xfe00) == 0xfc00 || (s[0] & 0xffc0) == 0xfe80
        }
    }
}

fn dial_known(inner: &Arc<Inner>) {
    let targets: Vec<([u8; 32], Vec<SocketAddr>)> = {
        let s = inner.state.lock().unwrap();
        if !s.enabled {
            return;
        }
        let found = inner.found.lock().unwrap();
        let conns = inner.conns.lock().unwrap();
        let dialing = inner.dialing.lock().unwrap();
        s.peers
            .iter()
            .filter(|p| !p.host.is_empty() || s.bluetooth_enabled)
            .filter(|p| !conns.values().any(|c| c.peer == Some(p.key)))
            .filter(|p| {
                dialing
                    .get(&p.key)
                    .map(|t| *t <= Instant::now())
                    .unwrap_or(true)
            })
            .map(|p| {
                let id = discovery::device_id(&p.key);
                let mut addrs: Vec<SocketAddr> = found
                    .iter()
                    .filter(|f| f.id == id)
                    .map(|f| SocketAddr::new(f.host, f.port))
                    .collect();
                if let Ok(ip) = p.host.parse::<IpAddr>() {
                    let saved = SocketAddr::new(ip, p.port);
                    if !addrs.contains(&saved) {
                        addrs.push(saved);
                    }
                }
                (p.key, addrs)
            })
            .collect()
    };
    for (key, addrs) in targets {
        // Hold off retries for a while; a successful connection clears this when it ends.
        inner
            .dialing
            .lock()
            .unwrap()
            .insert(key, Instant::now() + Duration::from_secs(3600));
        let inner = inner.clone();
        std::thread::spawn(move || {
            let mut last = String::from("Not found on this network");
            for addr in addrs {
                match dial(&inner, addr, false) {
                    Ok(()) => {
                        last.clear();
                        break;
                    }
                    Err(e) => last = e,
                }
            }
            if !last.is_empty() && !inner.stop.load(Ordering::Relaxed) {
                let routes = {
                    let s = inner.state.lock().unwrap();
                    if !s.bluetooth_enabled {
                        Vec::new()
                    } else {
                        let mut v = Vec::new();
                        if let Some(p) = s.peer(&key) {
                            if !p.bluetooth.is_empty() {
                                v.push(p.bluetooth.clone());
                            }
                        }
                        for d in crate::bluetooth::devices().unwrap_or_default() {
                            if !v.contains(&d.address) {
                                v.push(d.address);
                            }
                        }
                        v
                    }
                };
                for address in routes {
                    match dial_bluetooth(&inner, &address, key) {
                        Ok(()) => {
                            last.clear();
                            break;
                        }
                        Err(e) => last = e,
                    }
                }
            }
            if !inner.stop.load(Ordering::Relaxed) {
                inner.set_error(&key, &last);
                let retry = if last.is_empty() {
                    Duration::ZERO
                } else {
                    Duration::from_secs(20)
                };
                inner
                    .dialing
                    .lock()
                    .unwrap()
                    .insert(key, Instant::now() + retry);
                (inner.notify)(Event::Status);
            }
        });
    }
}

/// Connects and runs the connection until it closes. Errors before the session starts return.
fn dial(inner: &Arc<Inner>, addr: SocketAddr, pairing: bool) -> Result<(), String> {
    if !allowed(addr.ip()) {
        return Err("Only devices on your local network can sync".into());
    }
    let stream = TcpStream::connect_timeout(&addr, Duration::from_secs(4))
        .map_err(|_| "Could not reach the device".to_string())?;
    let (secret, known): ([u8; 32], HashSet<[u8; 32]>) = {
        let s = inner.state.lock().unwrap();
        (*s.secret, s.peers.iter().map(|p| p.key).collect())
    };
    let secret = zeroize::Zeroizing::new(secret);
    let sec = channel::connect(stream, &secret, |k| pairing || known.contains(k))
        .map_err(|e| e.to_string())?;
    match run(inner, sec, true, addr, pairing) {
        Some(e) => Err(e),
        None => Ok(()),
    }
}

fn dial_bluetooth(inner: &Arc<Inner>, address: &str, key: [u8; 32]) -> Result<(), String> {
    let stream =
        crate::bluetooth::connect(address, crate::bluetooth::SYNC).map_err(|e| e.to_string())?;
    let secret = inner.state.lock().unwrap().secret.clone();
    let sec =
        channel::connect(stream, &secret, |remote| *remote == key).map_err(|e| e.to_string())?;
    {
        let mut s = inner.state.lock().unwrap();
        if let Some(p) = s.peer_mut(&key) {
            p.bluetooth = address.to_string();
        }
        let _ = inner.host.save_state(&s);
    }
    run(
        inner,
        sec,
        true,
        SocketAddr::from(([127, 0, 0, 1], 0)),
        false,
    )
    .map_or(Ok(()), Err)
}

/// Runs one authenticated connection. Returns the reason it ended, or `None` after a clean session.
fn run(
    inner: &Arc<Inner>,
    sec: channel::Secure,
    initiator: bool,
    addr: SocketAddr,
    pairing: bool,
) -> Option<String> {
    let id = inner.next.fetch_add(1, Ordering::Relaxed);
    let (tx, rx) = mpsc::channel();
    let stream = sec.tx.try_clone_stream().ok()?;
    if inner.stop.load(Ordering::Relaxed) {
        return Some("locked".into());
    }
    inner.conns.lock().unwrap().insert(
        id,
        Conn {
            initiator,
            peer: None,
            input: tx.clone(),
            stream,
        },
    );
    let mut reader = sec.rx;
    let reader_tx = tx;
    std::thread::spawn(move || {
        loop {
            match reader.recv() {
                Ok(b) => match Msg::decode(&b) {
                    Ok(m) => {
                        if reader_tx.send(Input::Remote(m)).is_err() {
                            break;
                        }
                    }
                    Err(_) => {
                        let _ = reader_tx.send(Input::Closed(
                            "The other device sent an invalid message".into(),
                        ));
                        break;
                    }
                },
                Err(_) => {
                    let _ = reader_tx.send(Input::Closed("Connection closed".into()));
                    break;
                }
            }
        }
    });
    let mut s = Session {
        inner: inner.clone(),
        id,
        tx: sec.tx,
        rx,
        remote: sec.remote,
        hash: sec.handshake_hash,
        initiator,
        addr,
        due: None,
    };
    let result = s.main(pairing);
    s.tx.shutdown();
    inner.conns.lock().unwrap().remove(&id);
    inner.syncing.lock().unwrap().remove(&sec.remote);
    let ended = result.err();
    if !inner.stop.load(Ordering::Relaxed) {
        if let Some(e) = &ended
            && inner.state.lock().unwrap().peer(&sec.remote).is_some()
            && e != "locked"
        {
            inner.set_error(&sec.remote, e);
        }
        inner.dialing.lock().unwrap().remove(&sec.remote);
        (inner.notify)(Event::Status);
    }
    ended
}

struct Session {
    inner: Arc<Inner>,
    id: u64,
    tx: Sender,
    rx: mpsc::Receiver<Input>,
    remote: [u8; 32],
    hash: [u8; 32],
    initiator: bool,
    addr: SocketAddr,
    /// When the initiator should run its next round.
    due: Option<Instant>,
}

impl Session {
    fn send(&mut self, m: Msg) -> Result<(), String> {
        let b = m.encode().map_err(|e| e.to_string())?;
        self.tx
            .send(&b)
            .map_err(|_| "Connection closed".to_string())
    }

    /// Waits for the next reply, answering pings and remembering change notices meanwhile.
    fn reply(&mut self, timeout: Duration) -> Result<Msg, String> {
        let deadline = Instant::now() + timeout;
        loop {
            let left = deadline.saturating_duration_since(Instant::now());
            match self.rx.recv_timeout(left) {
                Ok(Input::Remote(Msg::Ping)) => self.send(Msg::Pong)?,
                Ok(Input::Remote(Msg::Pong)) => {}
                Ok(Input::Remote(Msg::Changed)) | Ok(Input::Local) => {
                    self.due = Some(Instant::now() + DEBOUNCE)
                }
                Ok(Input::Remote(Msg::Error(m))) => return Err(m),
                Ok(Input::Remote(Msg::Locked)) => return Err("locked".into()),
                Ok(Input::Remote(m)) => return Ok(m),
                Ok(Input::User(_)) => {}
                Ok(Input::Closed(e)) => return Err(e),
                Err(_) => return Err("The other device stopped responding".into()),
            }
        }
    }

    fn fail(&mut self, message: &str) -> Result<(), String> {
        let _ = self.send(Msg::Error(message.into()));
        Err(message.into())
    }

    fn main(&mut self, pairing: bool) -> Result<(), String> {
        let name = self.inner.state.lock().unwrap().name.clone();
        let offer = if self.initiator {
            pairing
        } else {
            self.inner.pairing_remaining().is_some()
        };
        self.send(Msg::Hello {
            protocol: PROTOCOL,
            name,
            pairing: offer,
        })?;
        let Msg::Hello {
            protocol,
            name: their_name,
            pairing: asked,
        } = self.reply(Duration::from_secs(15))?
        else {
            return self.fail("Unexpected message");
        };
        if protocol != PROTOCOL {
            return self.fail("Update Cairn on both devices to the same version");
        }
        let their_name = match their_name.trim() {
            "" => "Cairn device".to_string(),
            n => n.to_string(),
        };
        let pair_now = if self.initiator { pairing } else { asked };
        if pair_now {
            if !self.initiator && !offer {
                return self.fail(
                    "Pairing is not open on the other device. Choose Pair a device there first.",
                );
            }
            self.ceremony(&their_name)?;
        } else if self
            .inner
            .state
            .lock()
            .unwrap()
            .peer(&self.remote)
            .is_none()
        {
            return self.fail("These devices are not paired. Pair them again from both devices.");
        }
        {
            let mut s = self.inner.state.lock().unwrap();
            let addr = self.addr;
            let initiator = self.initiator;
            if let Some(p) = s.peer_mut(&self.remote) {
                p.name = their_name;
                if initiator && addr.port() != 0 {
                    p.host = addr.ip().to_string();
                    p.port = addr.port();
                }
            }
            let _ = self.inner.host.save_state(&s);
        }
        {
            let preferred = self.inner.state.lock().unwrap().public < self.remote;
            let mut conns = self.inner.conns.lock().unwrap();
            for (id, c) in conns.iter() {
                if *id != self.id && c.peer == Some(self.remote) {
                    if self.initiator == preferred && c.initiator != preferred {
                        let _ = c.input.send(Input::Closed("Superseded connection".into()));
                        let _ = c.stream.shutdown(std::net::Shutdown::Both);
                    } else {
                        return Err("A connection to this device is already open".into());
                    }
                }
            }
            if let Some(c) = conns.get_mut(&self.id) {
                c.peer = Some(self.remote);
            }
        }
        self.inner.set_error(&self.remote, "");
        (self.inner.notify)(Event::Status);
        if self.initiator {
            self.due = Some(Instant::now());
        }
        self.serve()
    }

    fn ceremony(&mut self, their_name: &str) -> Result<(), String> {
        let (na, nb): ([u8; 32], [u8; 32]);
        if self.initiator {
            let Msg::PairCommit(c) = self.reply(Duration::from_secs(15))? else {
                return self.fail("Pairing failed");
            };
            na = crate::crypto::random_bytes();
            self.send(Msg::PairNonce(na))?;
            let Msg::PairNonce(revealed) = self.reply(Duration::from_secs(15))? else {
                return self.fail("Pairing failed");
            };
            if commit(&revealed) != c {
                return self.fail("Pairing check failed");
            }
            nb = revealed;
        } else {
            nb = crate::crypto::random_bytes();
            self.send(Msg::PairCommit(commit(&nb)))?;
            let Msg::PairNonce(theirs) = self.reply(Duration::from_secs(15))? else {
                return self.fail("Pairing failed");
            };
            na = theirs;
            self.send(Msg::PairNonce(nb))?;
        }
        let code = pairing_code(&self.hash, &na, &nb);
        (self.inner.notify)(Event::Pairing {
            conn: self.id,
            name: their_name.to_string(),
            code,
        });
        let deadline = Instant::now() + PAIR_WINDOW;
        let (mut mine, mut theirs) = (false, false);
        while !(mine && theirs) {
            match self
                .rx
                .recv_timeout(deadline.saturating_duration_since(Instant::now()))
            {
                Ok(Input::User(true)) => {
                    mine = true;
                    self.send(Msg::PairConfirm)?;
                }
                Ok(Input::User(false)) => {
                    let _ = self.send(Msg::PairReject);
                    return Err("Pairing cancelled".into());
                }
                Ok(Input::Remote(Msg::PairConfirm)) => theirs = true,
                Ok(Input::Remote(Msg::PairReject)) => {
                    (self.inner.notify)(Event::PairFailed {
                        reason: format!("{their_name} declined pairing"),
                    });
                    return Err("Pairing declined".into());
                }
                Ok(Input::Remote(Msg::Ping)) => self.send(Msg::Pong)?,
                Ok(Input::Remote(Msg::Error(m))) => return Err(m),
                Ok(Input::Closed(e)) => return Err(e),
                Ok(_) => {}
                Err(_) => {
                    (self.inner.notify)(Event::PairFailed {
                        reason: "Pairing timed out".into(),
                    });
                    return Err("Pairing timed out".into());
                }
            }
        }
        {
            let mut s = self.inner.state.lock().unwrap();
            s.peers.retain(|p| p.key != self.remote);
            let host = if self.initiator {
                self.addr.ip().to_string()
            } else {
                String::new()
            };
            s.peers.push(Peer {
                bluetooth: String::new(),
                key: self.remote,
                name: their_name.into(),
                host,
                port: self.addr.port(),
                last_sync: 0,
                base: Manifest::new(),
            });
            self.inner.host.save_state(&s)?;
        }
        if !self.initiator {
            *self.inner.pairing_until.lock().unwrap() = None;
        }
        (self.inner.notify)(Event::Paired {
            name: their_name.into(),
        });
        Ok(())
    }

    fn serve(&mut self) -> Result<(), String> {
        loop {
            if self.initiator
                && let Some(due) = self.due
                && due <= Instant::now()
            {
                self.due = None;
                self.round()?;
                continue;
            }
            let wait = self
                .due
                .map(|d| d.saturating_duration_since(Instant::now()).min(PING))
                .unwrap_or(PING);
            match self.rx.recv_timeout(wait) {
                Ok(Input::Remote(Msg::Ping)) => self.send(Msg::Pong)?,
                Ok(Input::Remote(Msg::Pong)) => {}
                Ok(Input::Remote(Msg::Changed)) if self.initiator => {
                    self.due = Some(Instant::now() + DEBOUNCE)
                }
                Ok(Input::Local) if self.initiator => self.due = Some(Instant::now() + DEBOUNCE),
                Ok(Input::Local) => self.send(Msg::Changed)?,
                Ok(Input::Remote(Msg::Locked)) => return Ok(()),
                Ok(Input::Remote(Msg::Error(m))) => return Err(m),
                Ok(Input::Remote(m)) if !self.initiator => self.answer(m)?,
                Ok(Input::Remote(_)) => return self.fail("Unexpected message"),
                Ok(Input::User(_)) => {}
                Ok(Input::Closed(e)) => return if e == "locked" { Ok(()) } else { Err(e) },
                Err(RecvTimeoutError::Timeout) => {
                    if self.due.is_none() {
                        self.send(Msg::Ping)?
                    }
                }
                Err(RecvTimeoutError::Disconnected) => return Err("Connection closed".into()),
            }
        }
    }

    /// Responder side of a round.
    fn answer(&mut self, m: Msg) -> Result<(), String> {
        let host = self.inner.host.clone();
        match m {
            Msg::GetManifest => match host.manifest() {
                Some((m, version)) => {
                    // The initiator only asks while it syncs, so this marks the device as up to date.
                    if let Some(p) = self.inner.state.lock().unwrap().peer_mut(&self.remote) {
                        p.last_sync = now_ms();
                    }
                    self.send(Msg::Manifest {
                        version,
                        entries: m.into_iter().collect(),
                    })
                }
                None => {
                    let _ = self.send(Msg::Locked);
                    Ok(())
                }
            },
            Msg::GetRecords(ids) => {
                let notes = host.records(&ids).unwrap_or_default();
                let mut out = Vec::with_capacity(notes.len());
                for n in &notes {
                    out.push(codec::record_bytes(n).map_err(|e| e.to_string())?);
                }
                let r = self.send(Msg::Records(out.clone()));
                out.iter_mut().for_each(zeroize::Zeroize::zeroize);
                r
            }
            Msg::Apply {
                if_version,
                upserts,
                deletes,
            } => {
                let mut notes = Vec::with_capacity(upserts.len());
                for b in &upserts {
                    match codec::parse_record(b) {
                        Ok(n) => notes.push(n),
                        Err(_) => return self.fail("Invalid record"),
                    }
                }
                if deletes.iter().any(|d| !codec::valid_uuid(d)) {
                    return self.fail("Invalid record ID");
                }
                match host.apply(if_version, notes, &deletes) {
                    Ok(Some(version)) => {
                        (self.inner.notify)(Event::VaultUpdated);
                        self.inner.broadcast(Some(self.id));
                        self.send(Msg::Applied { ok: true, version })
                    }
                    Ok(None) => self.send(Msg::Applied {
                        ok: false,
                        version: 0,
                    }),
                    Err(e) => self.fail(&e),
                }
            }
            _ => self.fail("Unexpected message"),
        }
    }

    fn round(&mut self) -> Result<(), String> {
        self.inner.syncing.lock().unwrap().insert(self.remote);
        (self.inner.notify)(Event::Status);
        let result = self.round_inner();
        self.inner.syncing.lock().unwrap().remove(&self.remote);
        match &result {
            Ok(()) => self.inner.set_error(&self.remote, ""),
            Err(e) => self.inner.set_error(&self.remote, e),
        }
        (self.inner.notify)(Event::Status);
        result
    }

    fn round_inner(&mut self) -> Result<(), String> {
        let host = self.inner.host.clone();
        for _ in 0..4 {
            let Some((local_m, local_v)) = host.manifest() else {
                return Err("locked".into());
            };
            self.send(Msg::GetManifest)?;
            let Msg::Manifest {
                version: remote_v,
                entries,
            } = self.reply(REPLY)?
            else {
                return self.fail("Unexpected reply");
            };
            if entries.iter().any(|(id, _)| !codec::valid_uuid(id)) {
                return self.fail("Invalid record ID");
            }
            let remote_m: Manifest = entries.into_iter().collect();
            let base = self
                .inner
                .state
                .lock()
                .unwrap()
                .peer(&self.remote)
                .map(|p| p.base.clone())
                .unwrap_or_default();
            let busy = host.busy();
            let plan = merge::plan(&local_m, &remote_m, &base, &busy);
            if plan.is_noop() {
                let agreed: Manifest = plan.agreed.iter().cloned().collect();
                return self.commit_base(agreed, &base, &busy);
            }
            let fetch = plan.fetch();
            let mut fetched = Vec::new();
            if !fetch.is_empty() {
                self.send(Msg::GetRecords(fetch.clone()))?;
                let Msg::Records(blobs) = self.reply(REPLY)? else {
                    return self.fail("Unexpected reply");
                };
                let wanted: HashSet<&String> = fetch.iter().collect();
                for b in &blobs {
                    let n = codec::parse_record(b)
                        .map_err(|_| "The other device sent an invalid record".to_string())?;
                    if !wanted.contains(&n.id) {
                        return self.fail("Unexpected record");
                    }
                    fetched.push(n);
                }
            }
            let mut want: Vec<String> = plan.push.iter().chain(&plan.conflicts).cloned().collect();
            want.sort();
            want.dedup();
            let local = host.records(&want).ok_or("locked")?;
            let Ok(mut outcome) = merge::resolve(&plan, &local, fetched) else {
                continue;
            };
            if outcome.remote_changes() {
                let mut upserts = Vec::with_capacity(outcome.remote_upserts.len());
                for n in &outcome.remote_upserts {
                    upserts.push(codec::record_bytes(n).map_err(|e| e.to_string())?);
                }
                self.send(Msg::Apply {
                    if_version: remote_v,
                    upserts,
                    deletes: outcome.remote_deletes.clone(),
                })?;
                match self.reply(REPLY)? {
                    Msg::Applied { ok: true, .. } => {}
                    Msg::Applied { ok: false, .. } => continue,
                    _ => return self.fail("Unexpected reply"),
                }
            }
            if outcome.local_changes() {
                let upserts = std::mem::take(&mut outcome.local_upserts);
                match host.apply(local_v, upserts, &outcome.local_deletes)? {
                    Some(_) => {
                        (self.inner.notify)(Event::VaultUpdated);
                        self.inner.broadcast(Some(self.id));
                    }
                    None => continue,
                }
            }
            let agreed = std::mem::take(&mut outcome.agreed);
            return self.commit_base(agreed, &base, &busy);
        }
        Err("Items kept changing during sync. Cairn will try again.".into())
    }

    fn commit_base(
        &mut self,
        mut agreed: Manifest,
        old: &Manifest,
        busy: &HashSet<String>,
    ) -> Result<(), String> {
        for id in busy {
            if let Some(h) = old.get(id) {
                agreed.insert(id.clone(), *h);
            }
        }
        let mut s = self.inner.state.lock().unwrap();
        if let Some(p) = s.peer_mut(&self.remote) {
            p.base = agreed;
            p.last_sync = now_ms();
        }
        self.inner.host.save_state(&s)
    }
}
