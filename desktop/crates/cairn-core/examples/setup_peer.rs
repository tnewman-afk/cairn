//! Headless real-protocol peer for Java/Rust first-run setup tests; fixtures only.
use cairn_core::{
    codec, crypto,
    note::Note,
    setup::{self, Event},
    syncstate::SyncState,
};
use std::{
    sync::{Arc, mpsc},
    time::Duration,
};
fn main() {
    let (tx, rx) = mpsc::channel();
    let notify = Arc::new(move |e| match e {
        Event::Code { code, answer, .. } => {
            println!("CODE {code}");
            answer.send(true).unwrap();
        }
        Event::Received(r) => {
            let salt = crypto::salt(&r.sealed).unwrap();
            let key = crypto::derive(b"existing notebook password", &salt);
            let plain = crypto::decrypt(&r.sealed, &key).unwrap();
            let notes = codec::decode(&plain).unwrap();
            assert_eq!(notes[0].title, "Existing item");
            assert_eq!(r.state.peers.len(), 1);
            println!("RECEIVED");
            let _ = tx.send(());
        }
        Event::Done => {
            println!("DONE");
            let _ = tx.send(());
        }
        Event::Error(e) => panic!("{e}"),
    });
    let args: Vec<String> = std::env::args().collect();
    let _session = if args.get(1).map(String::as_str) == Some("receive") {
        setup::receive(args[2].clone(), "Rust receiver".into(), notify)
    } else {
        let salt = crypto::random_salt();
        let key = crypto::derive(b"existing notebook password", &salt);
        let mut n = Note::new("login");
        n.title = "Existing item".into();
        let base = cairn_core::merge::manifest(&[n.clone()]);
        let sealed = crypto::encrypt(&codec::encode(&[n]).unwrap(), &key, &salt).unwrap();
        let session = setup::offer(
            SyncState::generate("Rust source"),
            Arc::new(move || {
                Ok(setup::Snapshot {
                    sealed: sealed.clone(),
                    base: base.clone(),
                })
            }),
            Arc::new(|_| Ok(())),
            notify,
            false,
        )
        .unwrap();
        println!("PORT {}", session.port);
        session
    };
    rx.recv_timeout(Duration::from_secs(30)).unwrap();
}
