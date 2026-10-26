//! A headless sync peer for cross-language tests. It listens with pairing open, accepts the
//! pairing code automatically, and reports its records on stdout.
//!
//! Usage: `peer [title,title,...]`. Prints `PORT n`, `CODE ddd ddd` and `TITLES a|b|c`.
//! Reads `add <title>`, `delete <title>`, `titles` and `quit` from stdin.

use cairn_core::hub::{Event, Hub, VaultHost};
use cairn_core::merge::{self, Manifest};
use cairn_core::note::Note;
use cairn_core::syncstate::SyncState;
use std::collections::HashSet;
use std::io::BufRead;
use std::sync::{Arc, Mutex};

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

fn titles(m: &Mem) -> String {
    let mut t: Vec<String> =
        m.0.lock()
            .unwrap()
            .0
            .iter()
            .map(|n| n.title.clone())
            .collect();
    t.sort();
    format!("TITLES {}", t.join("|"))
}

fn main() {
    let host = Arc::new(Mem::default());
    for t in std::env::args()
        .nth(1)
        .unwrap_or_default()
        .split(',')
        .filter(|t| !t.is_empty())
    {
        let mut n = Note::new("login");
        n.title = t.into();
        host.0.lock().unwrap().0.push(n);
    }
    let hub_cell: Arc<Mutex<Option<Hub>>> = Arc::new(Mutex::new(None));
    let (cell, events_host) = (hub_cell.clone(), host.clone());
    let hub = Hub::start(
        host.clone(),
        SyncState::generate("Test desktop"),
        move |e| match e {
            Event::Pairing { conn, code, .. } => {
                println!("CODE {code}");
                if let Some(h) = cell.lock().unwrap().as_ref() {
                    h.answer(conn, true);
                }
            }
            Event::VaultUpdated => println!("{}", titles(&events_host)),
            Event::Paired { .. } => println!("PAIRED"),
            _ => {}
        },
        true,
    );
    *hub_cell.lock().unwrap() = Some(hub.clone());
    hub.open_pairing();
    println!("PORT {}", hub.port());
    for line in std::io::stdin().lock().lines() {
        let line = line.unwrap_or_default();
        let (cmd, arg) = line.split_once(' ').unwrap_or((line.as_str(), ""));
        match cmd {
            "add" => {
                let mut n = Note::new("login");
                n.title = arg.into();
                let mut v = host.0.lock().unwrap();
                v.0.push(n);
                v.1 += 1;
            }
            "delete" => {
                let mut v = host.0.lock().unwrap();
                v.0.retain(|n| n.title != arg);
                v.1 += 1;
            }
            "titles" => {}
            _ => break,
        }
        if cmd != "titles" {
            hub.local_changed();
        }
        println!("{}", titles(&host));
    }
    hub.stop();
}
