use crate::vault::{self, Paths, Unlocked};
use cairn_core::{
    codec, crypto,
    note::Note,
    syncstate::{Peer, SyncState},
};
use zeroize::Zeroizing;
const PASSWORD: &str = "existing notebook password";
fn fixture() -> Vec<u8> {
    let salt = crypto::random_salt();
    let key = crypto::derive(PASSWORD.as_bytes(), &salt);
    let mut n = Note::new("login");
    n.title = "Already saved on phone".into();
    crypto::encrypt(&codec::encode(&[n]).unwrap(), &key, &salt).unwrap()
}
#[test]
fn received_vault_and_fresh_identity_are_installed_with_existing_password() {
    let dir = tempfile::tempdir().unwrap();
    let paths = Paths {
        dir: dir.path().to_path_buf(),
    };
    let file = fixture();
    let mut opened = vault::open(Zeroizing::new(PASSWORD.into()), Some(file.clone())).unwrap();
    opened.sealed = Some(file.clone());
    let mut state = SyncState::generate("New PC");
    state.peers.push(Peer {
        key: [2; 32],
        name: "Existing phone".into(),
        host: String::new(),
        port: 47812,
        bluetooth: String::new(),
        last_sync: 0,
        base: Default::default(),
    });
    let unlocked = Unlocked::new(&paths, opened, Some(&state)).unwrap();
    assert_eq!(unlocked.notes[0].title, "Already saved on phone");
    assert_eq!(paths.vault().read().unwrap(), file);
    let saved = unlocked.load_sync_state("unused");
    assert_eq!(saved.public, state.public);
    assert_eq!(saved.peers[0].key, state.peers[0].key);
    assert_eq!(
        saved.peers[0].base,
        cairn_core::merge::manifest(&unlocked.notes)
    );
    let plan = cairn_core::merge::plan(
        &saved.peers[0].base,
        &Default::default(),
        &saved.peers[0].base,
        &Default::default(),
    );
    assert_eq!(plan.delete_local.len(), 1);
    assert!(plan.push.is_empty());
    let reopened = vault::open(
        Zeroizing::new(PASSWORD.into()),
        Some(paths.vault().read().unwrap()),
    )
    .unwrap();
    assert_eq!(reopened.notes[0].title, "Already saved on phone");
}
#[test]
fn receiving_cannot_replace_an_existing_vault_or_its_pairing() {
    let dir = tempfile::tempdir().unwrap();
    let paths = Paths {
        dir: dir.path().to_path_buf(),
    };
    let opened = vault::open(Zeroizing::new(PASSWORD.into()), None).unwrap();
    let current = Unlocked::new(&paths, opened, None).unwrap();
    let existing_state = SyncState::generate("Existing PC");
    current.save_sync_state(&existing_state).unwrap();
    let original = paths.vault().read().unwrap();
    let original_sync = paths.sync().read().unwrap();
    let incoming = fixture();
    let mut opened = vault::open(Zeroizing::new(PASSWORD.into()), Some(incoming.clone())).unwrap();
    opened.sealed = Some(incoming);
    assert!(Unlocked::new(&paths, opened, Some(&SyncState::generate("New"))).is_err());
    assert_eq!(paths.vault().read().unwrap(), original);
    assert_eq!(paths.sync().read().unwrap(), original_sync);
}
