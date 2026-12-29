//! Fixtures the Android tests read to prove both apps share one format. Regenerate with
//! `CAIRN_WRITE_VECTORS=1 cargo test -p cairn-core --test vectors`.

use cairn_core::note::{Attachment, Note, Revision};
use cairn_core::{codec, crypto, merge};
use std::path::PathBuf;

fn sample() -> Note {
    let mut n = Note::new("login");
    n.id = "3f2a6c1e-8b4d-4e7a-9c0f-1d2e3f4a5b6c".into();
    n.title = "Bank £ 第二 𝄞".into();
    n.body = "line one\nline two".into();
    n.modified = 1_761_400_000_000;
    n.pinned = true;
    n.folder = "Work".into();
    n.tags = "money,urgent".into();
    n.password_changed = 1_761_300_000_000;
    n.fields = vec![
        ("url".into(), "https://bank.example".into()),
        ("username".into(), "me".into()),
        ("password".into(), "s3cret".into()),
    ];
    n.history = vec![Revision {
        value: "old".into(),
        when: 1_700_000_000_000,
    }];
    n.attachments = vec![Attachment {
        id: "0b1c2d3e-4f50-4617-8293-a4b5c6d7e8f9".into(),
        name: "a.txt".into(),
        mime: "text/plain".into(),
        data: vec![1, 2, 3, 250],
    }];
    n
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

#[test]
fn shared_format_vectors() {
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../testdata");
    let n = sample();
    let record = codec::record_bytes(&n).unwrap();
    let text = format!(
        "record={}\nrecord_sha256={}\n",
        hex(&record),
        hex(&merge::record_hash(&n))
    );
    let record_path = dir.join("record_vector.txt");
    let vault_path = dir.join("vault_vector.cairn");
    if std::env::var_os("CAIRN_WRITE_VECTORS").is_some() {
        std::fs::write(&record_path, &text).unwrap();
        let salt = [7u8; 16];
        let key = crypto::derive(b"correct horse battery staple", &salt);
        let sealed = crypto::encrypt(
            &codec::encode(std::slice::from_ref(&n)).unwrap(),
            &key,
            &salt,
        )
        .unwrap();
        std::fs::write(&vault_path, sealed).unwrap();
    }
    assert_eq!(
        std::fs::read_to_string(&record_path)
            .unwrap()
            .replace('\r', ""),
        text
    );
    let file = std::fs::read(&vault_path).unwrap();
    let key = crypto::derive(
        b"correct horse battery staple",
        &crypto::salt(&file).unwrap(),
    );
    let notes = codec::decode(&crypto::decrypt(&file, &key).unwrap()).unwrap();
    assert_eq!(notes, vec![n]);
}
