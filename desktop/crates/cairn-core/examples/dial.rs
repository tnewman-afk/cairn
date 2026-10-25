//! Plays a phone for manual tests: dials a computer to pair, accepts the code, syncs and prints
//! what it holds. Usage: `dial <host> <port> [title,title,...]`.

use cairn_core::hub::{Event, Hub, VaultHost};
use cairn_core::merge::{self, Manifest};
use cairn_core::note::Note;
use cairn_core::syncstate::SyncState;
use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::time::Duration;

#[derive(Default)]
struct Mem(Mutex<(Vec<Note>, u64)>);

impl VaultHost for Mem {
    fn manifest(&self) -> Option<(Manifest, u64)> {
        let v = self.0.lock().unwrap();
        Some((merge::manifest(&v.0), v.1))
    }
    fn records(&self, ids: &[String]) -> Option<Vec<Note>> {
        Some(
            self.0
                .lock()
                .unwrap()
                .0
                .iter()
                .filter(|n| ids.contains(&n.id))
                .cloned()
                .collect(),
        )
    }
    fn apply(
        &self,
        if_version: u64,
        upserts: Vec<Note>,
        deletes: &[String],
    ) -> Result<Option<u64>, String> {
        let mut v = self.0.lock().unwrap();
        if v.1 != if_version {
            return Ok(None);
        }
        merge::apply(&mut v.0, upserts, deletes);
        v.1 += 1;
        Ok(Some(v.1))
    }
    fn busy(&self) -> HashSet<String> {
        HashSet::new()
    }
    fn save_state(&self, _: &SyncState) -> Result<(), String> {
        Ok(())
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let host: std::net::IpAddr = args[1].parse().expect("host");
    let port: u16 = args[2].parse().expect("port");
    let mem = Arc::new(Mem::default());
    for t in args
        .get(3)
        .map(String::as_str)
        .unwrap_or("")
        .split(',')
        .filter(|t| !t.is_empty())
    {
        let mut n = Note::new("login");
        n.title = t.into();
        mem.0.lock().unwrap().0.push(n);
    }
    let cell: Arc<Mutex<Option<Hub>>> = Arc::new(Mutex::new(None));
    let c = cell.clone();
    let hub = Hub::start(
        mem.clone(),
        SyncState::generate("Simulated phone"),
        move |e| {
            println!("{e:?}");
            if let Event::Pairing { conn, .. } = e {
                if let Some(h) = c.lock().unwrap().as_ref() {
                    h.answer(conn, true);
                }
            }
        },
        false,
    );
    *cell.lock().unwrap() = Some(hub.clone());
    hub.pair_with(host, port);
    std::thread::sleep(Duration::from_secs(
        args.get(4).and_then(|s| s.parse().ok()).unwrap_or(40),
    ));
    let mut titles: Vec<String> = mem
        .0
        .lock()
        .unwrap()
        .0
        .iter()
        .map(|n| n.title.clone())
        .collect();
    titles.sort();
    println!("TITLES {}", titles.join("|"));
    hub.stop();
}
