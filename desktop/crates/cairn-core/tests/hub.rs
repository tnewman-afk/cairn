//! Two sync engines in one process: pairing, first sync, live updates, deletion and reconnection.

use cairn_core::hub::{Event, Hub, VaultHost};
use cairn_core::merge::{self, Manifest};
use cairn_core::note::Note;
use cairn_core::syncstate::SyncState;
use std::collections::HashSet;
use std::net::{IpAddr, Ipv4Addr};
use std::sync::mpsc;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Default)]
struct MemHost {
    vault: Mutex<(Vec<Note>, u64)>,
    state: Mutex<Option<Vec<u8>>>,
}

impl VaultHost for MemHost {
    fn manifest(&self) -> Option<(Manifest, u64)> {
        let v = self.vault.lock().unwrap();
        Some((merge::manifest(&v.0), v.1))
    }
    fn records(&self, ids: &[String]) -> Option<Vec<Note>> {
        let v = self.vault.lock().unwrap();
        Some(
            v.0.iter()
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
        let mut v = self.vault.lock().unwrap();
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
    fn save_state(&self, state: &SyncState) -> Result<(), String> {
        *self.state.lock().unwrap() = Some(state.encode().unwrap().to_vec());
        Ok(())
    }
}

impl MemHost {
    fn edit(&self, f: impl FnOnce(&mut Vec<Note>)) {
        let mut v = self.vault.lock().unwrap();
        f(&mut v.0);
        v.1 += 1;
    }
    fn titles(&self) -> Vec<String> {
        let mut t: Vec<String> = self
            .vault
            .lock()
            .unwrap()
            .0
            .iter()
            .map(|n| n.title.clone())
            .collect();
        t.sort();
        t
    }
}

fn note(title: &str) -> Note {
    let mut n = Note::new("note");
    n.title = title.into();
    n
}

fn events() -> (
    impl Fn(Event) + Send + Sync + 'static,
    mpsc::Receiver<Event>,
) {
    let (tx, rx) = mpsc::channel();
    let tx = Mutex::new(tx);
    (move |e| drop(tx.lock().unwrap().send(e)), rx)
}

fn wait_for(rx: &mpsc::Receiver<Event>, pick: impl Fn(&Event) -> bool) -> Event {
    let deadline = Instant::now() + Duration::from_secs(20);
    loop {
        let e = rx
            .recv_timeout(deadline - Instant::now())
            .expect("event in time");
        if pick(&e) {
            return e;
        }
    }
}

fn eventually(what: &str, f: impl Fn() -> bool) {
    let deadline = Instant::now() + Duration::from_secs(20);
    while !f() {
        assert!(Instant::now() < deadline, "timed out waiting for {what}");
        std::thread::sleep(Duration::from_millis(25));
    }
}

#[test]
fn pair_sync_live_and_reconnect() {
    let desk = Arc::new(MemHost::default());
    let phone = Arc::new(MemHost::default());
    desk.edit(|v| v.push(note("Desk only")));
    phone.edit(|v| {
        for t in ["Phone 1", "Phone 2", "Phone 3", "Phone 4"] {
            v.push(note(t))
        }
    });

    let (desk_events, desk_rx) = events();
    let (phone_events, phone_rx) = events();
    let desk_hub = Hub::start(desk.clone(), SyncState::generate("Desk"), desk_events, true);
    let phone_hub = Hub::start(
        phone.clone(),
        SyncState::generate("Phone"),
        phone_events,
        false,
    );
    assert_eq!(
        desk_hub.port(),
        0,
        "nothing listens before pairing is opened"
    );

    desk_hub.open_pairing();
    assert!(desk_hub.port() != 0);
    phone_hub.pair_with(IpAddr::V4(Ipv4Addr::LOCALHOST), desk_hub.port());
    let Event::Pairing {
        conn: a, code: ca, ..
    } = wait_for(&desk_rx, |e| matches!(e, Event::Pairing { .. }))
    else {
        unreachable!()
    };
    let Event::Pairing {
        conn: b,
        code: cb,
        name,
    } = wait_for(&phone_rx, |e| matches!(e, Event::Pairing { .. }))
    else {
        unreachable!()
    };
    assert_eq!(ca, cb, "both screens show the same code");
    assert_eq!(name, "Desk");
    desk_hub.answer(a, true);
    phone_hub.answer(b, true);

    let all = vec!["Desk only", "Phone 1", "Phone 2", "Phone 3", "Phone 4"];
    eventually("first sync", || {
        desk.titles() == all && phone.titles() == all
    });

    // Live: a change on the desktop reaches the phone without reconnecting.
    desk.edit(|v| v.push(note("Added on desk")));
    desk_hub.local_changed();
    eventually("live desk change", || {
        phone.titles().contains(&"Added on desk".to_string())
    });

    // Deleting on the phone removes it on the desktop instead of resurrecting it.
    phone.edit(|v| v.retain(|n| n.title != "Phone 2"));
    phone_hub.local_changed();
    eventually("deletion", || {
        !desk.titles().contains(&"Phone 2".to_string())
    });
    assert_eq!(desk.titles().len(), 5);

    // The phone locks; changes made meanwhile on both sides merge when it reconnects.
    phone_hub.stop();
    desk.edit(|v| v.push(note("While locked")));
    phone.edit(|v| v.push(note("Offline phone edit")));
    let saved = SyncState::decode(phone.state.lock().unwrap().as_ref().unwrap()).unwrap();
    assert_eq!(saved.peers.len(), 1);
    let (phone_events, _rx) = events();
    let phone_hub = Hub::start(phone.clone(), saved, phone_events, false);
    eventually("reconnect merge", || {
        desk.titles() == phone.titles() && desk.titles().len() == 7
    });
    let titles = phone.titles();
    assert_eq!(
        titles.iter().collect::<HashSet<_>>().len(),
        titles.len(),
        "no duplicates"
    );
    phone_hub.stop();
    desk_hub.stop();
}

#[test]
fn unpaired_devices_are_refused() {
    let desk = Arc::new(MemHost::default());
    let other = Arc::new(MemHost::default());
    let (e1, _r1) = events();
    let (e2, r2) = events();
    let desk_hub = Hub::start(desk.clone(), SyncState::generate("Desk"), e1, true);
    let other_hub = Hub::start(other.clone(), SyncState::generate("Stranger"), e2, false);
    // Pairing was opened and closed again on the desktop.
    desk_hub.open_pairing();
    desk_hub.close_pairing();
    other_hub.pair_with(IpAddr::V4(Ipv4Addr::LOCALHOST), desk_hub.port());
    let e = wait_for(&r2, |e| matches!(e, Event::PairFailed { .. }));
    assert!(matches!(e, Event::PairFailed { reason } if reason.contains("not open")));
    assert!(desk_hub.status().is_empty());
    other_hub.stop();
    desk_hub.stop();
}

/// When Wi-Fi drops, the computer still believes the old connection is open. The same phone
/// coming back must be let in at once instead of being refused as a duplicate.
#[test]
fn a_returning_device_replaces_its_dead_connection() {
    let desk = Arc::new(MemHost::default());
    let phone = Arc::new(MemHost::default());
    let (desk_events, desk_rx) = events();
    let (phone_events, phone_rx) = events();
    let desk_hub = Hub::start(desk.clone(), SyncState::generate("Desk"), desk_events, true);
    let first = Hub::start(
        phone.clone(),
        SyncState::generate("Phone"),
        phone_events,
        false,
    );
    desk_hub.open_pairing();
    first.pair_with(IpAddr::V4(Ipv4Addr::LOCALHOST), desk_hub.port());
    for (rx, hub) in [(&desk_rx, &desk_hub), (&phone_rx, &first)] {
        let Event::Pairing { conn, .. } = wait_for(rx, |e| matches!(e, Event::Pairing { .. }))
        else {
            unreachable!()
        };
        hub.answer(conn, true);
    }
    eventually("first connection", || {
        desk_hub
            .status()
            .iter()
            .any(|p| p.connected && p.last_sync > 0)
    });
    // The first hub is left running, so its socket never says goodbye.
    let saved = SyncState::decode(phone.state.lock().unwrap().as_ref().unwrap()).unwrap();
    let after = Arc::new(MemHost::default());
    after.edit(|v| v.push(note("Written while away")));
    let (events, _rx) = events();
    let started = Instant::now();
    let second = Hub::start(after.clone(), saved, events, false);
    eventually("the new connection", || {
        desk.titles() == vec!["Written while away".to_string()]
    });
    assert!(started.elapsed() < Duration::from_secs(8));
    assert!(desk_hub.status()[0].connected);
    assert_eq!(desk_hub.status()[0].error, "");
    second.stop();
    first.stop();
    desk_hub.stop();
}
