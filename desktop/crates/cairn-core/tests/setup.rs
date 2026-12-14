use cairn_core::{
    codec, crypto,
    note::Note,
    setup::{self, Event},
    syncstate::SyncState,
};
use std::sync::{
    Arc, Mutex,
    atomic::{AtomicBool, Ordering},
    mpsc,
};
use std::time::Duration;

#[test]
fn joins_existing_vault_with_same_password_and_fresh_identity() {
    let original = SyncState::generate("Existing device");
    let public = original.public;
    let salt = crypto::random_salt();
    let key = crypto::derive(b"existing notebook password", &salt);
    let mut note = Note::new("login");
    note.title = "Already saved".into();
    let base = cairn_core::merge::manifest(&[note.clone()]);
    let saved_base = base.clone();
    let sealed = crypto::encrypt(&codec::encode(&[note]).unwrap(), &key, &salt).unwrap();
    let expected = sealed.clone();
    let (done_tx, done_rx) = mpsc::channel();
    let codes = Arc::new(Mutex::new(Vec::new()));
    let source_codes = codes.clone();
    let paired = Arc::new(Mutex::new(None));
    let paired_copy = paired.clone();
    let offer = setup::offer(
        original,
        Arc::new(move || {
            Ok(setup::Snapshot {
                sealed: sealed.clone(),
                base: base.clone(),
            })
        }),
        Arc::new(move |p| {
            *paired_copy.lock().unwrap() = Some(p);
            Ok(())
        }),
        Arc::new(move |e| match e {
            Event::Code { code, answer, .. } => {
                source_codes.lock().unwrap().push(code);
                answer.send(true).unwrap();
            }
            Event::Done => {
                let _ = done_tx.send(());
            }
            Event::Error(e) => panic!("source: {e}"),
            _ => {}
        }),
        false,
    )
    .unwrap();
    let (tx, rx) = mpsc::channel();
    let receiver_codes = codes.clone();
    let _receiver = setup::receive(
        format!("127.0.0.1:{}", offer.port),
        "New device".into(),
        Arc::new(move |e| match e {
            Event::Code { code, answer, .. } => {
                receiver_codes.lock().unwrap().push(code);
                answer.send(true).unwrap();
            }
            Event::Received(r) => {
                let _ = tx.send(r);
            }
            Event::Error(e) => panic!("receiver: {e}"),
            _ => {}
        }),
    );
    let got = rx.recv_timeout(Duration::from_secs(8)).unwrap();
    done_rx.recv_timeout(Duration::from_secs(8)).unwrap();
    assert_eq!(got.sealed, expected);
    assert_ne!(got.state.public, public);
    assert_eq!(got.state.peers.len(), 1);
    assert_eq!(got.state.peers[0].key, public);
    assert_eq!(
        paired.lock().unwrap().as_ref().unwrap().key,
        got.state.public
    );
    let initial = paired.lock().unwrap().as_ref().unwrap().base.clone();
    assert_eq!(initial, saved_base);
    let deletion =
        cairn_core::merge::plan(&Default::default(), &initial, &initial, &Default::default());
    assert_eq!(deletion.delete_remote.len(), 1);
    assert!(deletion.pull.is_empty());
    let plain = crypto::decrypt(&got.sealed, &key).unwrap();
    assert_eq!(codec::decode(&plain).unwrap()[0].title, "Already saved");
    let wrong = crypto::derive(b"wrong password", &salt);
    assert!(crypto::decrypt(&got.sealed, &wrong).is_err());
    let codes = codes.lock().unwrap();
    assert_eq!(codes.len(), 2);
    assert_eq!(codes[0], codes[1]);
}

#[test]
fn rejected_code_never_exports_the_vault_or_saves_pairing() {
    let exported = Arc::new(AtomicBool::new(false));
    let saved = Arc::new(AtomicBool::new(false));
    let export = exported.clone();
    let save = saved.clone();
    let (tx, rx) = mpsc::channel();
    let offer = setup::offer(
        SyncState::generate("Source"),
        Arc::new(move || {
            export.store(true, Ordering::Relaxed);
            Ok(setup::Snapshot {
                sealed: vec![],
                base: Default::default(),
            })
        }),
        Arc::new(move |_| {
            save.store(true, Ordering::Relaxed);
            Ok(())
        }),
        Arc::new(|e| {
            if let Event::Code { answer, .. } = e {
                let _ = answer.send(false);
            }
        }),
        false,
    )
    .unwrap();
    let _receiver = setup::receive(
        format!("127.0.0.1:{}", offer.port),
        "Receiver".into(),
        Arc::new(move |e| match e {
            Event::Code { answer, .. } => {
                let _ = answer.send(true);
            }
            Event::Error(e) => {
                let _ = tx.send(e);
            }
            Event::Received(_) => panic!("rejected transfer arrived"),
            _ => {}
        }),
    );
    assert!(rx.recv_timeout(Duration::from_secs(8)).is_ok());
    assert!(!exported.load(Ordering::Relaxed));
    assert!(!saved.load(Ordering::Relaxed));
}

#[test]
fn reads_old_pairing_state_and_preserves_new_bluetooth_routes() {
    let mut s = SyncState::generate("Old");
    let mut old = s.encode().unwrap().to_vec();
    old[..8].copy_from_slice(b"CSYNC001");
    old.remove(8 + 32 + 32 + 4 + 3 + 1);
    let migrated = SyncState::decode(&old).unwrap();
    assert_eq!(migrated.public, s.public);
    assert!(!migrated.bluetooth_enabled);
    s.bluetooth_enabled = true;
    s.peers.push(cairn_core::syncstate::Peer {
        key: [8; 32],
        name: "Phone".into(),
        host: "192.168.1.10".into(),
        port: 47812,
        bluetooth: "AA:BB:CC:DD:EE:FF".into(),
        last_sync: 0,
        base: Default::default(),
    });
    let decoded = SyncState::decode(&s.encode().unwrap()).unwrap();
    assert!(decoded.bluetooth_enabled);
    assert_eq!(decoded.peers[0].bluetooth, s.peers[0].bluetooth);
    assert_eq!(decoded.peers[0].host, s.peers[0].host);
}
