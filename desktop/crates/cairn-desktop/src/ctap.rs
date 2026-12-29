//! Only called after Windows' signature on the operation has been verified.
use crate::keyring::{self, Entry, Keys, MAX, Result};
use ciborium::Value as V;
use p256::ecdsa::{Signature, SigningKey, signature::Signer};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;
const INVALID: &str = "Unsupported or invalid passkey request.";

fn map(items: Vec<(V, V)>) -> V {
    V::Map(items)
}
fn encode(obj: V) -> Result<Vec<u8>> {
    let mut out = Vec::new();
    ciborium::into_writer(&obj, &mut out).map_err(|_| INVALID)?;
    Ok(out)
}
fn field(value: &V, key: impl Into<V>) -> Result<Option<&V>> {
    let k = key.into();
    let mut values = value
        .as_map()
        .ok_or(INVALID)?
        .iter()
        .filter(|(x, _)| *x == k);
    let first = values.next().map(|(_, v)| v);
    if values.next().is_some() {
        return Err(INVALID);
    }
    Ok(first)
}
fn get(value: &V, key: impl Into<V>) -> Result<&V> {
    field(value, key)?.ok_or(INVALID)
}
fn string(value: &V, key: impl Into<V>) -> Result<String> {
    Ok(get(value, key)?.as_text().ok_or(INVALID)?.to_owned())
}

pub struct Request {
    pub rp: String,
    pub account: Option<(String, Vec<u8>)>,
    digest: [u8; 32],
    ids: Vec<Vec<u8>>,
}
impl Request {
    pub fn parse(make: bool, bytes: &[u8]) -> Result<Self> {
        if bytes.is_empty() || bytes.len() > 131072 {
            return Err(INVALID);
        }
        let mut input = bytes
            .strip_prefix(&[if make { 1 } else { 2 }])
            .unwrap_or(bytes);
        let req: V = ciborium::from_reader(&mut input).map_err(|_| INVALID)?;
        if !input.is_empty() {
            return Err(INVALID);
        }
        let digest = get(&req, if make { 1 } else { 2 })?
            .as_bytes()
            .ok_or(INVALID)?
            .as_slice()
            .try_into()
            .map_err(|_| INVALID)?;
        let rp = if make {
            string(get(&req, 2)?, "id")?
        } else {
            string(&req, 1)?
        };
        keyring::validate(&rp, "_", &[0])?;
        let account = if make {
            let user = get(&req, 3)?;
            let name = string(user, "name")?;
            let handle = get(user, "id")?.as_bytes().ok_or(INVALID)?.clone();
            keyring::validate(&rp, &name, &handle)?;
            let options = get(&req, 4)?.as_array().ok_or(INVALID)?;
            if !options.iter().any(|alg| {
                get(alg, "alg") == Ok(&V::from(-7))
                    && get(alg, "type") == Ok(&V::from("public-key"))
            }) {
                return Err(INVALID);
            }
            Some((name, handle))
        } else {
            None
        };
        let mut ids = vec![];
        if let Some(list) = field(&req, if make { 5 } else { 3 })? {
            for descriptor in list.as_array().ok_or(INVALID)? {
                if string(descriptor, "type")? != "public-key" || ids.len() >= 1024 {
                    return Err(INVALID);
                }
                ids.push(get(descriptor, "id")?.as_bytes().ok_or(INVALID)?.clone());
            }
        }
        Ok(Self {
            rp,
            account,
            digest,
            ids,
        })
    }
    pub fn matches(&self, e: &Entry) -> bool {
        self.rp == e.rp
            && ((self.account.is_none() && self.ids.is_empty())
                || self.ids.iter().any(|id| id == &e.id))
    }
    fn auth(&self, flags: u8) -> Vec<u8> {
        let mut data = Sha256::digest(self.rp.as_bytes()).to_vec();
        data.extend_from_slice(&[flags, 0, 0, 0, 0]);
        data
    }
    pub fn create(&self, keys: &mut Keys) -> Result<Vec<u8>> {
        let (label, user) = self.account.as_ref().ok_or(INVALID)?;
        if keys.0.iter().any(|e| self.matches(e)) {
            return Err("A passkey already exists for this account.");
        }
        if keys.0.len() >= MAX {
            return Err("The passkey limit is 500.");
        }
        let seed = Zeroizing::new(cairn_core::crypto::random_bytes::<32>());
        let key = SigningKey::from_slice(&seed[..]).map_err(|_| INVALID)?;
        let point = key.verifying_key().to_encoded_point(false);
        let cose = encode(map(vec![
            (1.into(), 2.into()),
            (3.into(), (-7).into()),
            ((-1).into(), 1.into()),
            ((-2).into(), V::Bytes(point.x().ok_or(INVALID)?.to_vec())),
            ((-3).into(), V::Bytes(point.y().ok_or(INVALID)?.to_vec())),
        ]))?;
        let id = cairn_core::crypto::random_bytes::<32>();
        let mut auth = self.auth(0x4d);
        auth.extend_from_slice(&[0; 16]);
        auth.extend_from_slice(&[0, 32]);
        auth.extend_from_slice(&id);
        auth.extend_from_slice(&cose);
        let response = encode(map(vec![
            (1.into(), "none".into()),
            (2.into(), V::Bytes(auth)),
            (3.into(), map(vec![])),
        ]))?;
        keys.0.push(Entry {
            rp: self.rp.clone(),
            label: label.clone(),
            user: user.clone(),
            id,
            key,
            backed: false,
        });
        Ok(response)
    }
    pub fn sign(&self, e: &Entry) -> Result<Vec<u8>> {
        if self.account.is_some() || !self.matches(e) {
            return Err(INVALID);
        }
        let auth = self.auth(if e.backed { 0x1d } else { 0x0d });
        let signature: Signature = e
            .key
            .try_sign(&[auth.as_slice(), &self.digest].concat())
            .map_err(|_| INVALID)?;
        encode(map(vec![
            (
                1.into(),
                map(vec![
                    ("id".into(), V::Bytes(e.id.to_vec())),
                    ("type".into(), "public-key".into()),
                ]),
            ),
            (2.into(), V::Bytes(auth)),
            (3.into(), V::Bytes(signature.to_der().as_bytes().to_vec())),
            (4.into(), map(vec![("id".into(), V::Bytes(e.user.clone()))])),
            (6.into(), true.into()),
        ]))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use p256::ecdsa::signature::Verifier;
    #[cfg(windows)]
    fn check_sdk(make: bool, bytes: &[u8]) {
        unsafe extern "C" {
            fn cairn_decode(make: i32, p: *const u8, n: u32) -> i32;
        }
        let decode = |b: &[u8]| unsafe { cairn_decode(make as i32, b.as_ptr(), b.len() as u32) };
        let prefixed = [&[if make { 1 } else { 2 }][..], bytes].concat();
        if decode(bytes) == 1 || decode(&prefixed) == 1 {
            return;
        }
        // Windows Server and early Windows 11 builds export these functions without implementing
        // them, so nothing decodes there. Only a build known to have them can fail this check.
        let build = std::process::Command::new("cmd")
            .args(["/c", "ver"])
            .output()
            .ok()
            .and_then(|o| {
                let text = String::from_utf8_lossy(&o.stdout).into_owned();
                text.split('.').nth(2)?.parse::<u32>().ok()
            })
            .unwrap_or(0);
        assert!(
            build < 26200,
            "Windows {build} rejected a well-formed request"
        );
    }
    fn make() -> Request {
        let bytes = encode(map(vec![
            (1.into(), V::Bytes(vec![7; 32])),
            (2.into(), map(vec![("id".into(), "example.org".into())])),
            (
                3.into(),
                map(vec![
                    ("id".into(), V::Bytes(vec![1, 2])),
                    ("name".into(), "Alice".into()),
                ]),
            ),
            (
                4.into(),
                V::Array(vec![map(vec![
                    ("type".into(), "public-key".into()),
                    ("alg".into(), (-7).into()),
                ])]),
            ),
        ]))
        .unwrap();
        #[cfg(windows)]
        check_sdk(true, &bytes);
        Request::parse(true, &bytes).unwrap()
    }
    fn login() -> Request {
        let bytes = encode(map(vec![
            (1.into(), "example.org".into()),
            (2.into(), V::Bytes(vec![8; 32])),
        ]))
        .unwrap();
        #[cfg(windows)]
        check_sdk(false, &bytes);
        Request::parse(false, &bytes).unwrap()
    }
    #[test]
    #[ignore = "run validation/passkeys.ps1 with a disposable emulator"]
    fn android_interop() {
        use std::fs;
        let dir = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"))
            .join("../../target/passkey-fixture");
        let pw = "Emulator only testing password 123";
        let mut keys = Keys::default();
        let source = Keys::open(&fs::read(dir.join("android.cairnkeys")).unwrap(), pw).unwrap();
        assert_eq!(keys.merge(source).unwrap(), 1);
        let proof = login().sign(&keys.0[0]).unwrap();
        let signed: V = ciborium::from_reader(proof.as_slice()).unwrap();
        fs::write(
            dir.join("win.auth"),
            get(&signed, 2).unwrap().as_bytes().unwrap(),
        )
        .unwrap();
        fs::write(
            dir.join("win.sig"),
            get(&signed, 3).unwrap().as_bytes().unwrap(),
        )
        .unwrap();
        make().create(&mut keys).unwrap();
        let mut spki = vec![
            0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01, 0x06,
            0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0,
        ];
        spki.extend_from_slice(
            keys.0[1]
                .key
                .verifying_key()
                .to_encoded_point(false)
                .as_bytes(),
        );
        fs::write(dir.join("windows.spki"), spki).unwrap();
        fs::write(dir.join("windows.cairnkeys"), keys.seal(pw).unwrap()).unwrap();
    }

    #[test]
    fn master_password_controls_first_use_migration_and_rotation() {
        use crate::{
            keyring::Locked,
            vault::{self, Paths, Unlocked},
        };
        let dir = tempfile::tempdir().unwrap();
        let paths = Paths {
            dir: dir.path().to_owned(),
        };
        let master = "test notebook 🔑";
        let legacy = "previous test password";
        let next = "updated fixture password";
        let opened = vault::open(Zeroizing::new(master.to_string()), None).unwrap();
        let mut vault = Unlocked::new(&paths, opened, None).unwrap();
        let old_key;
        let backup;
        {
            let file = Locked::get(dir.path()).unwrap();
            assert!(file.unlock("wrong", "").is_err());
            assert!(!dir.path().join("passkeys.cairnkeys").exists());
            let (mut keys, binding) = file.unlock(master, "").unwrap();
            make().create(&mut keys).unwrap();
            old_key = *keys.0[0].key.verifying_key();
            backup = keys.seal(master).unwrap();
            file.save(&keys, &binding).unwrap();
            assert_eq!(
                *file.unlock(master, "").unwrap().0.0[0].key.verifying_key(),
                old_key
            );
            let before = keys.seal(legacy).unwrap();
            let passfile = cairn_core::store::Store::new(dir.path().join("passkeys.cairnkeys"));
            passfile.write(&before).unwrap();
            assert!(file.unlock(legacy, legacy).is_err());
            assert!(file.unlock(master, "").is_err());
            assert_eq!(passfile.read().unwrap(), before);
            assert_eq!(
                *file.unlock(master, legacy).unwrap().0.0[0]
                    .key
                    .verifying_key(),
                old_key
            );
            assert!(file.unlock(master, "").is_ok());
        }
        let salt = cairn_core::crypto::random_salt();
        let next_key = cairn_core::crypto::derive(next.as_bytes(), &salt);
        vault.rekey(next_key, salt).unwrap();
        let file = Locked::get(dir.path()).unwrap();
        assert!(file.unlock(master, "").is_err());
        let (reloaded, _) = file.unlock(next, "").unwrap();
        assert_eq!(*reloaded.0[0].key.verifying_key(), old_key);
        assert!(login().sign(&reloaded.0[0]).is_ok());
        assert_eq!(
            *Keys::open(&backup, master).unwrap().0[0]
                .key
                .verifying_key(),
            old_key
        );
        assert!(Keys::open(&backup, next).is_err());
    }

    #[test]
    fn encrypted_recovery_and_ctap() {
        let mut keys = Keys::default();
        let mut reg = make();
        let response = reg.create(&mut keys).unwrap();
        let out: V = ciborium::from_reader(response.as_slice()).unwrap();
        let data = get(&out, 2).unwrap().as_bytes().unwrap();
        assert_eq!(data.len(), 164);
        assert_eq!(&data[55..87], &keys.0[0].id);
        reg.ids.push(keys.0[0].id.to_vec());
        assert!(reg.create(&mut keys).is_err());
        let pw = "only a test fixture";
        let mut bytes = keys.seal(pw).unwrap();
        let mut restored = Keys::default();
        assert_eq!(restored.merge(Keys::open(&bytes, pw).unwrap()).unwrap(), 1);
        assert_eq!(restored.merge(Keys::open(&bytes, pw).unwrap()).unwrap(), 0);
        let mut request = login();
        let signed = request.sign(&restored.0[0]).unwrap();
        let result: V = ciborium::from_reader(signed.as_slice()).unwrap();
        let auth = get(&result, 2).unwrap().as_bytes().unwrap();
        assert_eq!(auth[32], 0x1d);
        let sig = Signature::from_der(get(&result, 3).unwrap().as_bytes().unwrap()).unwrap();
        keys.0[0]
            .key
            .verifying_key()
            .verify(&[auth.as_slice(), &request.digest].concat(), &sig)
            .unwrap();
        request.ids.push(vec![2; 32]);
        assert!(request.sign(&restored.0[0]).is_err());
        request.ids.clear();
        request.rp = "other.org".into();
        assert!(request.sign(&restored.0[0]).is_err());
        assert!(Keys::open(&bytes, "wrong").is_err());
        bytes[40] ^= 1;
        assert!(Keys::open(&bytes, pw).is_err());
    }

    #[test]
    fn malformed_or_conflicting() {
        for bytes in [&[][..], &[0xff], &[0xa0], &[0x01, 0x02], &[0xa1, 1, 1]] {
            assert!(Request::parse(true, bytes).is_err());
            assert!(Request::parse(false, bytes).is_err());
        }
        let mut old = Keys::default();
        let mut new = Keys::default();
        make().create(&mut old).unwrap();
        make().create(&mut new).unwrap();
        new.0[0].id = old.0[0].id;
        assert!(old.merge(new).is_err());
        assert_eq!(old.0.len(), 1);
        assert!(!old.0[0].backed);
    }
}
