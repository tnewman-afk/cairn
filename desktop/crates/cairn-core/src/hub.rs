//! The sync engine: listens on the local network, reconnects to paired devices, runs the pairing
//! ceremony and keeps each paired connection open so changes flow both ways within a second.
//!
//! Roles: the device that dials is the *initiator* and drives every merge round; the other side
//! only answers requests and says `Changed` when its vault changes. Phones always dial computers.
//! A computer dials the computers it paired with by dialling them.

use crate::channel::{self, Sender};
use crate::codec;
use crate::discovery::{self, Discovery, Found};
use crate::files::{Files, Ref};
use crate::merge::{self, Manifest};
use crate::note::{Note, now_ms};
use crate::syncstate::{self, Peer, SyncState};
use crate::wire::{Msg, PROTOCOL};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet, VecDeque};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const DEFAULT_PORT: u16 = 47812;
/// Tried in order. Windows can reserve whole blocks of ports for Hyper-V, WSL or Docker, so one
/// fixed port is not enough; phones try the same list when a saved address stops answering.
pub const PORTS: [u16; 4] = [DEFAULT_PORT, 38512, 28712, 21846];
const PAIR_WINDOW: Duration = Duration::from_secs(120);
const PING: Duration = Duration::from_secs(15);
const REPLY: Duration = Duration::from_secs(60);
const DEBOUNCE: Duration = Duration::from_millis(200);
const SUPERSEDED: &str = "Superseded connection";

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
    /// Where attached files are kept, and every file the unlocked vault refers to.
    fn files(&self) -> Option<(Files, Vec<Ref>)> {
        None
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Transport {
    WiFi,
    Bluetooth,
    Usb,
}

impl Transport {
    pub fn label(self) -> &'static str {
        match self {
            Transport::WiFi => "Wi-Fi",
            Transport::Bluetooth => "Bluetooth",
            Transport::Usb => "USB cable",
        }
    }
}

/// An attached file moving right now.
#[derive(Clone, Copy, Debug)]
pub struct Transfer {
    pub receiving: bool,
    pub done: u64,
    pub total: u64,
}

/// One line of the recent-activity list.
#[derive(Clone, Debug)]
pub struct Activity {
    pub when: i64,
    pub text: String,
    pub problem: bool,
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
    /// A merge round moved records.
    Exchanged {
        name: String,
        received: usize,
        sent: usize,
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
    pub transport: Option<Transport>,
    pub transfer: Option<Transfer>,
    /// Attached files no connected device has sent yet.
    pub missing_files: usize,
    /// What the two devices last agreed on, for counting changes that still have to sync.
    pub base: Manifest,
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
    transport: Transport,
}

/// The file moving to or from a device now, and how many it has yet to send.
type Moving = (Option<Transfer>, usize);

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
    transfers: Mutex<HashMap<[u8; 32], Moving>>,
    activity: Mutex<VecDeque<Activity>>,
    /// Phones on a USB cable that are being dialled or connected.
    usb: Mutex<HashSet<IpAddr>>,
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
            transfers: Mutex::new(HashMap::new()),
            activity: Mutex::new(VecDeque::new()),
            usb: Mutex::new(HashSet::new()),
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
        hub.watch_usb();
        hub
    }

    fn listen(&self) {
        if !self.0.may_listen.load(Ordering::Relaxed)
            || self.0.listening.swap(true, Ordering::Relaxed)
        {
            return;
        }
        // Automated checks stay on the loopback address. Release builds ignore this.
        let address = if cfg!(debug_assertions) && std::env::var_os("CAIRN_TEST_LOOPBACK").is_some()
        {
            "127.0.0.1"
        } else {
            "0.0.0.0"
        };
        let listener = PORTS
            .into_iter()
            .chain([0])
            .find_map(|p| TcpListener::bind((address, p)).ok());
        let Some(listener) = listener else {
            self.0.listening.store(false, Ordering::Relaxed);
            self.0.log(
                "Sync could not open a network port on this computer.".into(),
                true,
            );
            return;
        };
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
                                let (secret, bluetooth) = {
                                    let s = inner.state.lock().unwrap();
                                    (s.secret.clone(), s.bluetooth_enabled)
                                };
                                let peer = peer.unwrap();
                                // Bluetooth connections are relayed through the loopback address.
                                let via = if bluetooth && peer.ip().is_loopback() {
                                    Transport::Bluetooth
                                } else {
                                    Transport::WiFi
                                };
                                if let Ok(sec) = channel::accept(stream, &secret) {
                                    run(&inner, sec, false, peer, false, via);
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

    /// Looks for a phone on a USB cable while there is a reason to connect to one.
    fn watch_usb(&self) {
        if !self.0.may_listen.load(Ordering::Relaxed) {
            return;
        }
        let inner = self.0.clone();
        std::thread::Builder::new()
            .name("cairn-usb".into())
            .spawn(move || {
                while !inner.stop.load(Ordering::Relaxed) {
                    let wanted = {
                        let s = inner.state.lock().unwrap();
                        s.enabled && !s.peers.is_empty()
                    } || inner.pairing_remaining().is_some();
                    if wanted {
                        for phone in crate::usb::phones() {
                            dial_usb(&inner, phone);
                        }
                    }
                    for _ in 0..12 {
                        std::thread::sleep(Duration::from_millis(250));
                        if inner.stop.load(Ordering::Relaxed) {
                            return;
                        }
                    }
                }
            })
            .ok();
    }

    /// Recent sync activity, newest first.
    pub fn activity(&self) -> Vec<Activity> {
        self.0.activity.lock().unwrap().iter().cloned().collect()
    }

    pub fn enabled(&self) -> bool {
        self.0.state.lock().unwrap().enabled
    }

    /// Pausing keeps the pairings; resuming reconnects.
    pub fn set_enabled(&self, on: bool) {
        {
            let mut s = self.0.state.lock().unwrap();
            s.enabled = on;
            let _ = self.0.host.save_state(&s);
        }
        if on {
            self.sync_now();
        } else {
            for c in self.0.conns.lock().unwrap().values() {
                let _ = c.stream.shutdown(std::net::Shutdown::Both);
            }
        }
        (self.0.notify)(Event::Status);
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
        let transfers = self.0.transfers.lock().unwrap();
        s.peers
            .iter()
            .map(|p| PeerStatus {
                transport: conns
                    .values()
                    .find(|c| c.peer == Some(p.key))
                    .map(|c| c.transport),
                transfer: transfers.get(&p.key).and_then(|t| t.0),
                missing_files: transfers.get(&p.key).map(|t| t.1).unwrap_or(0),
                base: p.base.clone(),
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

    fn log(&self, text: String, problem: bool) {
        let mut a = self.activity.lock().unwrap();
        if a.front().is_some_and(|l| l.text == text) {
            a.pop_front();
        }
        a.push_front(Activity {
            when: now_ms(),
            text,
            problem,
        });
        a.truncate(30);
    }

    /// A batch of files reads as one line that counts up.
    fn log_file(&self, key: &[u8; 32], received: bool) {
        let name = self.peer_name(key);
        let line = |n: usize| {
            let files = if n == 1 {
                "a file".to_string()
            } else {
                format!("{n} files")
            };
            if received {
                format!("Received {files} from {name}")
            } else {
                format!("Sent {files} to {name}")
            }
        };
        let mut a = self.activity.lock().unwrap();
        let count = (1..1000)
            .find(|n| a.front().is_some_and(|l| l.text == line(*n)))
            .unwrap_or(0);
        if count > 0 {
            a.pop_front();
        }
        drop(a);
        self.log(line(count + 1), false);
    }

    fn peer_name(&self, key: &[u8; 32]) -> String {
        self.state
            .lock()
            .unwrap()
            .peer(key)
            .map(|p| p.name.clone())
            .unwrap_or_else(|| "the other device".into())
    }

    /// Records what a round moved and tells the interface.
    fn exchanged(&self, key: &[u8; 32], received: usize, sent: usize) {
        if received + sent == 0 {
            return;
        }
        let items = |n: usize| format!("{n} item{}", if n == 1 { "" } else { "s" });
        let name = self.peer_name(key);
        self.log(
            match (received, sent) {
                (0, _) => format!("Sent {} to {name}", items(sent)),
                (_, 0) => format!("Received {} from {name}", items(received)),
                _ => format!(
                    "Received {} and sent {}, {name}",
                    items(received),
                    items(sent)
                ),
            },
            false,
        );
        (self.notify)(Event::Exchanged {
            name,
            received,
            sent,
        });
    }

    fn set_transfer(&self, key: &[u8; 32], t: Option<Transfer>) {
        self.transfers.lock().unwrap().entry(*key).or_default().0 = t;
        (self.notify)(Event::Status);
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
                        if let Some(p) = s.peer(&key).filter(|p| !p.bluetooth.is_empty()) {
                            v.push(p.bluetooth.clone());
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
    match run(inner, sec, true, addr, pairing, Transport::WiFi) {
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
        Transport::Bluetooth,
    )
    .map_or(Ok(()), Err)
}

/// Opens a connection to a phone on a USB cable. The phone then drives the protocol as usual, so
/// this side answers the handshake although it opened the socket.
fn dial_usb(inner: &Arc<Inner>, addr: SocketAddr) {
    let ip = addr.ip();
    if !allowed(ip) || !inner.usb.lock().unwrap().insert(ip) {
        return;
    }
    let inner = inner.clone();
    std::thread::spawn(move || {
        if let Ok(stream) = TcpStream::connect_timeout(&addr, Duration::from_secs(2)) {
            let secret = inner.state.lock().unwrap().secret.clone();
            if let Ok(sec) = channel::accept(stream, &secret) {
                run(&inner, sec, false, addr, false, Transport::Usb);
            }
        }
        inner.usb.lock().unwrap().remove(&ip);
    });
}

/// Runs one authenticated connection. Returns the reason it ended, or `None` after a clean session.
fn run(
    inner: &Arc<Inner>,
    sec: channel::Secure,
    initiator: bool,
    addr: SocketAddr,
    pairing: bool,
    transport: Transport,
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
            transport,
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
        transport,
        moves: VecDeque::new(),
        skipped: HashSet::new(),
        sent: 0,
        received: 0,
    };
    let result = s.main(pairing);
    s.tx.shutdown();
    inner.conns.lock().unwrap().remove(&id);
    inner.syncing.lock().unwrap().remove(&sec.remote);
    inner.transfers.lock().unwrap().remove(&sec.remote);
    let ended = result.err().filter(|e| e != SUPERSEDED);
    let replaced = inner
        .conns
        .lock()
        .unwrap()
        .values()
        .any(|c| c.peer == Some(sec.remote));
    if !inner.stop.load(Ordering::Relaxed) {
        if let Some(e) = &ended
            && inner.state.lock().unwrap().peer(&sec.remote).is_some()
            && e != "locked"
            && !replaced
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
    transport: Transport,
    /// Files moving on this connection. Record rounds go before the next chunk.
    moves: VecDeque<Move>,
    skipped: HashSet<String>,
    /// Records moved since the devices last agreed, when the other device drives.
    sent: usize,
    received: usize,
}

struct Move {
    file: Ref,
    receiving: bool,
    next: u32,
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
                    // The same device dialling again means its old connection died without a
                    // goodbye, as when Wi-Fi drops. When both dialled at once, one rule on both
                    // sides picks the same survivor.
                    if c.initiator == self.initiator
                        || (self.initiator == preferred && c.initiator != preferred)
                    {
                        let _ = c.input.send(Input::Closed(SUPERSEDED.into()));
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
        self.inner.log(
            format!(
                "Connected to {} over {}",
                self.inner.peer_name(&self.remote),
                self.transport.label()
            ),
            false,
        );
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
                self.plan_files()?;
                continue;
            }
            let wait = if self.moves.is_empty() {
                self.due
                    .map(|d| d.saturating_duration_since(Instant::now()).min(PING))
                    .unwrap_or(PING)
            } else {
                Duration::ZERO
            };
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
                    if !self.moves.is_empty() {
                        self.move_chunk()?;
                    } else if self.due.is_none() {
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
                Some((m, version)) => self.send(Msg::Manifest {
                    version,
                    entries: m.into_iter().collect(),
                }),
                None => {
                    let _ = self.send(Msg::Locked);
                    Ok(())
                }
            },
            Msg::GetRecords(ids) => {
                let notes = host.records(&ids).unwrap_or_default();
                self.sent += notes.len();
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
                let changes = notes.len() + deletes.len();
                match host.apply(if_version, notes, &deletes) {
                    Ok(Some(version)) => {
                        self.received += changes;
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
            Msg::Synced { version, except } => {
                if let Some((now, v)) = host.manifest()
                    && v == version
                {
                    // Nothing changed here since the other device compared, so this is exactly
                    // what both hold. Anything less certain must not become the merge base.
                    let old = self.base();
                    let mut agreed = now;
                    for id in &except {
                        match old.get(id) {
                            Some(h) => agreed.insert(id.clone(), *h),
                            None => agreed.remove(id),
                        };
                    }
                    self.commit_base(agreed, &old, &HashSet::new())?;
                }
                let (received, sent) = (
                    std::mem::take(&mut self.received),
                    std::mem::take(&mut self.sent),
                );
                self.inner.exchanged(&self.remote, received, sent);
                (self.inner.notify)(Event::Status);
                Ok(())
            }
            Msg::GetFiles => {
                let (files, refs) = host
                    .files()
                    .unwrap_or_else(|| (Files::new(Default::default()), Vec::new()));
                let (have, need): (Vec<Ref>, Vec<Ref>) =
                    refs.into_iter().partition(|r| files.has(r));
                self.inner
                    .transfers
                    .lock()
                    .unwrap()
                    .entry(self.remote)
                    .or_default()
                    .1 = need.len();
                let wanted = need
                    .iter()
                    .filter(|r| !self.skipped.contains(&r.id))
                    .map(|r| (r.id.clone(), files.received(r)))
                    .collect();
                self.inner.set_transfer(&self.remote, None);
                self.send(Msg::Files {
                    have: have.into_iter().map(|r| r.id).collect(),
                    wanted,
                })
            }
            Msg::GetChunk { id, index } => {
                let found = host.files().and_then(|(files, refs)| {
                    let r = refs.into_iter().find(|r| r.id == id)?;
                    Some((files.sealed(&r, index).ok()?, r))
                });
                let (data, file) = match found {
                    Some((d, r)) => (d, Some(r)),
                    None => (Vec::new(), None),
                };
                if let Some(r) = file {
                    self.progress(&r, false, index);
                }
                self.send(Msg::Chunk { id, index, data })
            }
            Msg::PutChunk { id, index, data } => {
                let Some((files, refs)) = host.files() else {
                    return self.send(Msg::ChunkStored(false));
                };
                let Some(r) = refs.into_iter().find(|r| r.id == id) else {
                    return self.send(Msg::ChunkStored(false));
                };
                match files.receive(&r, index, &data) {
                    Ok(done) => {
                        self.progress(&r, true, index);
                        self.send(Msg::ChunkStored(true))?;
                        if done {
                            self.file_arrived();
                        }
                        Ok(())
                    }
                    Err(_) => {
                        self.skipped.insert(id);
                        self.inner.log(
                            "A file could not be stored here. Check free space.".into(),
                            true,
                        );
                        self.send(Msg::ChunkStored(false))
                    }
                }
            }
            _ => self.fail("Unexpected message"),
        }
    }

    fn base(&self) -> Manifest {
        self.inner
            .state
            .lock()
            .unwrap()
            .peer(&self.remote)
            .map(|p| p.base.clone())
            .unwrap_or_default()
    }

    fn progress(&self, r: &Ref, receiving: bool, index: u32) {
        let last = index + 1 >= r.chunks();
        if last && !receiving {
            self.inner.log_file(&self.remote, false);
        }
        self.inner.set_transfer(
            &self.remote,
            (!last).then(|| Transfer {
                receiving,
                done: ((index as u64 + 1) * crate::files::CHUNK as u64).min(r.size),
                total: r.size,
            }),
        );
    }

    fn file_arrived(&self) {
        self.inner.log_file(&self.remote, true);
        if let Some(t) = self.inner.transfers.lock().unwrap().get_mut(&self.remote) {
            t.1 = t.1.saturating_sub(1);
        }
        (self.inner.notify)(Event::VaultUpdated);
        // Other connected devices may be waiting for the same file.
        self.inner.broadcast(Some(self.id));
    }

    /// Compares which attached files each side holds and queues the ones that need to move.
    fn plan_files(&mut self) -> Result<(), String> {
        self.moves.clear();
        let Some((files, mut refs)) = self.inner.host.files() else {
            return Ok(());
        };
        self.send(Msg::GetFiles)?;
        let Msg::Files { have, wanted } = self.reply(REPLY)? else {
            return self.fail("Unexpected reply");
        };
        let have: HashSet<String> = have.into_iter().collect();
        let wanted: HashMap<String, u32> = wanted.into_iter().collect();
        let mut missing = 0;
        refs.sort_by_key(|r| r.size);
        for r in refs {
            let next = if files.has(&r) {
                wanted.get(&r.id).copied().filter(|n| *n < r.chunks())
            } else {
                missing += 1;
                have.contains(&r.id).then(|| files.received(&r))
            };
            if let Some(next) = next
                && !self.skipped.contains(&r.id)
            {
                self.moves.push_back(Move {
                    receiving: !files.has(&r),
                    file: r,
                    next,
                });
            }
        }
        self.inner
            .transfers
            .lock()
            .unwrap()
            .entry(self.remote)
            .or_default()
            .1 = missing;
        Ok(())
    }

    /// Moves one chunk, so edits made meanwhile still sync within a second.
    fn move_chunk(&mut self) -> Result<(), String> {
        let Some(m) = self.moves.pop_front() else {
            return Ok(());
        };
        let Some((files, _)) = self.inner.host.files() else {
            return Err("locked".into());
        };
        let id = m.file.id.clone();
        let problem = if m.receiving {
            self.send(Msg::GetChunk {
                id: id.clone(),
                index: m.next,
            })?;
            let Msg::Chunk {
                id: got,
                index,
                data,
            } = self.reply(REPLY)?
            else {
                return self.fail("Unexpected reply");
            };
            if got != id || index != m.next {
                return self.fail("Unexpected file data");
            }
            if data.is_empty() {
                Some("A file is no longer on the other device")
            } else {
                match files.receive(&m.file, m.next, &data) {
                    Ok(done) => {
                        if done {
                            self.file_arrived();
                        }
                        None
                    }
                    Err(_) => Some("A file could not be stored here. Check free space."),
                }
            }
        } else {
            match files.sealed(&m.file, m.next) {
                Err(_) => Some("A file on this computer could not be read"),
                Ok(data) => {
                    self.send(Msg::PutChunk {
                        id: id.clone(),
                        index: m.next,
                        data,
                    })?;
                    match self.reply(REPLY)? {
                        Msg::ChunkStored(true) => None,
                        Msg::ChunkStored(false) => {
                            Some("The other device could not store a file. Check its free space.")
                        }
                        _ => return self.fail("Unexpected reply"),
                    }
                }
            }
        };
        if let Some(p) = problem {
            self.skipped.insert(id);
            self.inner.log(p.into(), true);
            self.inner.set_transfer(&self.remote, None);
            return Ok(());
        }
        self.progress(&m.file, m.receiving, m.next);
        if m.next + 1 < m.file.chunks() {
            self.moves.push_front(Move {
                next: m.next + 1,
                ..m
            });
        }
        Ok(())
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
            let base = self.base();
            let busy = host.busy();
            let plan = merge::plan(&local_m, &remote_m, &base, &busy);
            if plan.is_noop() {
                let agreed: Manifest = plan.agreed.iter().cloned().collect();
                self.commit_base(agreed, &base, &busy)?;
                return self.send(Msg::Synced {
                    version: remote_v,
                    except: busy.into_iter().collect(),
                });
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
            let mut agreed_v = remote_v;
            let received = outcome.local_upserts.len() + outcome.local_deletes.len();
            let sent = outcome.remote_upserts.len() + outcome.remote_deletes.len();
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
                    Msg::Applied { ok: true, version } => agreed_v = version,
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
            self.commit_base(agreed, &base, &busy)?;
            self.inner.exchanged(&self.remote, received, sent);
            return self.send(Msg::Synced {
                version: agreed_v,
                except: busy.into_iter().collect(),
            });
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
