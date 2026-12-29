//! Writes a made-up vault for screenshots and manual checks. Never point it at real data.
//!
//! Usage: `demo <new empty directory>`. The master password is `demo only mountain river`.

use cairn_core::files::Files;
use cairn_core::note::{Note, now_ms};
use cairn_core::{codec, crypto};
use std::path::PathBuf;

const DAY: i64 = 86_400_000;

fn item(all: &mut Vec<Note>, kind: &str, title: &str, age: i64, fields: &[(&str, &str)]) -> usize {
    let mut n = Note::new(kind);
    n.title = title.into();
    n.modified = now_ms() - age * DAY / 4;
    for (k, v) in fields {
        n.set_field(k, (*v).into());
    }
    if n.has_field("password") {
        n.password_changed = now_ms() - age * DAY;
    }
    all.push(n);
    all.len() - 1
}

fn main() {
    let dir = PathBuf::from(std::env::args().nth(1).expect("directory"));
    assert!(
        !dir.join("vault.cairn").exists(),
        "This directory already holds a vault"
    );
    std::fs::create_dir_all(&dir).unwrap();
    let files = Files::new(dir.join("files"));
    let mut v = Vec::new();
    let v = &mut v;

    let i = item(
        v,
        "login",
        "Northbank",
        1,
        &[
            ("url", "https://online.northbank.example"),
            ("username", "sam.field@example.com"),
            ("password", "tR7!vQ2p#Lm9xWc4sYh8"),
            ("totp", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"),
        ],
    );
    v[i].pinned = true;
    v[i].folder = "Money".into();
    v[i].body = "Branch: 14 Harbour Street.\nCall 0800 000 000 to report a lost card.".into();
    v[i].change_password("Kp4$wZ8n!Rj2qTv6mXb1");
    let statement: Vec<u8> =
        b"Date,Description,Amount\n2026-12-01,Harbour Cafe,-4.20\n2026-12-02,Salary,2100.00\n"
            .to_vec();
    let r = files.add(&mut &statement[..], &mut |_| true).unwrap();
    v[i].attachments
        .push(r.attachment("December statement.csv", "text/csv"));
    let forge = item(
        v,
        "login",
        "Forge",
        2,
        &[
            ("url", "https://forge.example"),
            ("username", "samfield"),
            ("password", "copper-lantern-orbit-meadow-tulip-anchor"),
        ],
    );
    let forge = v[forge].id.clone();
    item(
        v,
        "login",
        "Streamly",
        200,
        &[
            ("url", "https://streamly.example"),
            ("username", "sam.field@example.com"),
            ("password", "sunshine99"),
        ],
    );
    item(
        v,
        "login",
        "Parcelo",
        120,
        &[
            ("url", "https://parcelo.example"),
            ("username", "sam.field@example.com"),
            ("password", "sunshine99"),
        ],
    );
    item(
        v,
        "authenticator",
        "Forge",
        2,
        &[
            ("username", "samfield"),
            ("totp", "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"),
            ("linked_item", &forge),
        ],
    );
    item(
        v,
        "authenticator",
        "Mailroom",
        3,
        &[
            ("username", "sam.field@example.com"),
            ("totp", "KRUGS4ZANFZSAYJAMRSW23ZAONSWG4TF"),
        ],
    );
    item(
        v,
        "authenticator",
        "Cloud console",
        4,
        &[
            ("username", "admin@example.com"),
            (
                "totp",
                "otpauth://totp/Cairn?secret=MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U&digits=8",
            ),
        ],
    );
    let i = item(
        v,
        "card",
        "Northbank debit",
        3,
        &[
            ("cardholdername", "Sam Field"),
            ("cardnumber", "4000001234567899"),
            ("expirydate", "08/29"),
            ("cvc", "123"),
        ],
    );
    v[i].folder = "Money".into();
    let i = item(
        v,
        "document",
        "Passport",
        9,
        &[
            ("documenttype", "Passport"),
            ("idnumber", "SPECIMEN 000"),
            ("issuer", "Example Office"),
            ("documentexpiry", "2027-02-14"),
        ],
    );
    if let Some(path) = std::env::args().nth(2) {
        for (k, path) in path.split(',').enumerate() {
            let mut f = std::fs::File::open(path).unwrap();
            let r = files.add(&mut f, &mut |_| true).unwrap();
            let name = PathBuf::from(path)
                .file_name()
                .unwrap()
                .to_string_lossy()
                .into_owned();
            let _ = k;
            v[i].attachments.push(r.attachment(&name, ""));
        }
    }
    item(
        v,
        "identity",
        "Home address",
        12,
        &[
            ("full_name", "Sam Field"),
            ("email", "sam.field@example.com"),
            ("address1", "14 Harbour Street"),
            ("city", "Exampleton"),
        ],
    );
    for (title, body, pin) in [
        (
            "Weekend walk",
            "Take the 9.30 train to Exampleton.\nPick up the map from Sam.\n\n- Water\n- Waterproofs\n- Sandwiches",
            true,
        ),
        (
            "Wi-Fi for guests",
            "Network: harbour-guest\nThe password is on the card by the door.",
            false,
        ),
        (
            "Book ideas",
            "The one about lighthouses\nSomething short for the train",
            false,
        ),
    ] {
        let i = item(v, "note", title, 5, &[]);
        v[i].body = body.into();
        v[i].pinned = pin;
    }
    let salt = crypto::random_salt();
    let key = crypto::derive(b"demo only mountain river", &salt);
    let sealed = crypto::encrypt(&codec::encode(v).unwrap(), &key, &salt).unwrap();
    std::fs::write(dir.join("vault.cairn"), sealed).unwrap();
}
