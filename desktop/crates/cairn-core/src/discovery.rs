//! Local network discovery with mDNS/DNS-SD (`_cairn-sync._tcp`). The advertisement carries a
//! display name and a short device ID; it holds no vault data and proves nothing by itself.
//! Authentication happens in the Noise handshake.

use mdns_sd::{ServiceDaemon, ServiceEvent, ServiceInfo};
use std::net::IpAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

pub const SERVICE: &str = "_cairn-sync._tcp.local.";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Found {
    pub fullname: String,
    pub name: String,
    pub id: String,
    pub host: IpAddr,
    pub port: u16,
}

pub struct Discovery {
    daemon: ServiceDaemon,
    fullname: String,
    stop: Arc<AtomicBool>,
}

/// The advertised ID: a hash of the device key, so peers can recognise a changed address.
pub fn device_id(key: &[u8; 32]) -> String {
    use sha2::{Digest, Sha256};
    let d = Sha256::digest([b"cairn-device-id".as_slice(), key].concat());
    d[..8].iter().map(|b| format!("{b:02x}")).collect()
}

fn label(name: &str) -> String {
    let s: String = name
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-')
        .take(40)
        .collect();
    if s.is_empty() { "cairn".into() } else { s }
}

impl Discovery {
    pub fn start(
        name: &str,
        id: &str,
        port: u16,
        found: Arc<Mutex<Vec<Found>>>,
        changed: impl Fn() + Send + 'static,
    ) -> Result<Discovery, String> {
        let daemon = ServiceDaemon::new().map_err(|e| e.to_string())?;
        let instance = format!("{}-{}", label(name), &id[..6]);
        let host = format!("{}.local.", instance);
        let props = [("v", "1"), ("n", name), ("id", id)];
        let info = ServiceInfo::new(SERVICE, &instance, &host, "", port, &props[..])
            .map_err(|e| e.to_string())?
            .enable_addr_auto();
        let fullname = info.get_fullname().to_string();
        daemon.register(info).map_err(|e| e.to_string())?;
        let events = daemon.browse(SERVICE).map_err(|e| e.to_string())?;
        let stop = Arc::new(AtomicBool::new(false));
        let quit = stop.clone();
        let own = fullname.clone();
        std::thread::Builder::new()
            .name("cairn-discovery".into())
            .spawn(move || {
                while !quit.load(Ordering::Relaxed) {
                    let Ok(event) = events.recv_timeout(Duration::from_millis(500)) else {
                        continue;
                    };
                    match event {
                        ServiceEvent::ServiceResolved(s) if s.get_fullname() != own => {
                            // Prefer IPv4: phones and routers handle it most reliably.
                            let mut addrs: Vec<IpAddr> =
                                s.get_addresses().iter().map(|a| a.to_ip_addr()).collect();
                            addrs.sort_by_key(|a| !a.is_ipv4());
                            let Some(host) = addrs.into_iter().next() else {
                                continue;
                            };
                            let entry = Found {
                                fullname: s.get_fullname().to_string(),
                                name: s
                                    .get_property_val_str("n")
                                    .unwrap_or("Cairn device")
                                    .to_string(),
                                id: s.get_property_val_str("id").unwrap_or("").to_string(),
                                host,
                                port: s.get_port(),
                            };
                            let mut list = found.lock().unwrap();
                            list.retain(|f| f.fullname != entry.fullname);
                            list.push(entry);
                            drop(list);
                            changed();
                        }
                        ServiceEvent::ServiceRemoved(_, fullname) => {
                            found.lock().unwrap().retain(|f| f.fullname != fullname);
                            changed();
                        }
                        _ => {}
                    }
                }
            })
            .map_err(|e| e.to_string())?;
        Ok(Discovery {
            daemon,
            fullname,
            stop,
        })
    }
}

impl Drop for Discovery {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        let _ = self.daemon.unregister(&self.fullname);
        let _ = self.daemon.shutdown();
    }
}
