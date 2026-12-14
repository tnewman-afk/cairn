//! The `CAIRN001` envelope shared with the phone: Argon2id v1.3 (64 MiB, t=3, p=1) and
//! AES-256-GCM with the 36-byte header as associated data.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use zeroize::{Zeroize, Zeroizing};

pub const MAX_FILE: usize = 8 * 1024 * 1024;
pub const HEADER: usize = 36;
pub const MEMORY_KIB: u32 = 65_536;
pub const ITERATIONS: u32 = 3;
pub const LANES: u32 = 1;
pub const MAGIC: &[u8; 8] = b"CAIRN001";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CryptoError {
    Format(&'static str),
    Authentication,
}

impl std::fmt::Display for CryptoError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            CryptoError::Format(m) => f.write_str(m),
            CryptoError::Authentication => f.write_str("Wrong password or damaged file"),
        }
    }
}
impl std::error::Error for CryptoError {}

pub type Key = Zeroizing<[u8; 32]>;

/// Domain separation for the device-local passkey file. See MasterPasskeys.java.
pub fn passkey_key(master: &[u8; 32]) -> Key {
    use hmac::{Hmac, Mac};
    let mut mac = <Hmac<sha2::Sha256> as hmac::KeyInit>::new_from_slice(master)
        .expect("HMAC accepts a 32-byte key");
    mac.update(b"Cairn/local-passkeys/v1");
    Zeroizing::new(mac.finalize().into_bytes().into())
}

pub fn random_bytes<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    rand::fill(&mut b);
    b
}

pub fn random_salt() -> [u8; 16] {
    random_bytes()
}

/// Derives the vault key. Untrusted files cannot choose costs: they are fixed here.
pub fn derive(password: &[u8], salt: &[u8; 16]) -> Key {
    let params =
        argon2::Params::new(MEMORY_KIB, ITERATIONS, LANES, Some(32)).expect("fixed params");
    let kdf = argon2::Argon2::new(argon2::Algorithm::Argon2id, argon2::Version::V0x13, params);
    let mut key = Zeroizing::new([0u8; 32]);
    kdf.hash_password_into(password, salt, key.as_mut())
        .expect("valid KDF input");
    key
}

pub fn validate(file: &[u8]) -> Result<(), CryptoError> {
    if file.len() < HEADER + 16 || file.len() > MAX_FILE {
        return Err(CryptoError::Format("Invalid vault size"));
    }
    if &file[..8] != MAGIC {
        return Err(CryptoError::Format("Unsupported vault format"));
    }
    Ok(())
}

pub fn salt(file: &[u8]) -> Result<[u8; 16], CryptoError> {
    validate(file)?;
    Ok(file[8..24].try_into().unwrap())
}

pub fn encrypt(plain: &[u8], key: &[u8; 32], salt: &[u8; 16]) -> Result<Vec<u8>, CryptoError> {
    if plain.len() > MAX_FILE - HEADER - 16 {
        return Err(CryptoError::Format("Vault limit exceeded"));
    }
    let mut header = [0u8; HEADER];
    header[..8].copy_from_slice(MAGIC);
    header[8..24].copy_from_slice(salt);
    let nonce: [u8; 12] = random_bytes();
    header[24..36].copy_from_slice(&nonce);
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| CryptoError::Format("Key length"))?;
    let sealed = cipher
        .encrypt(
            &Nonce::from(nonce),
            Payload {
                msg: plain,
                aad: &header,
            },
        )
        .map_err(|_| CryptoError::Format("Encryption failed"))?;
    let mut file = Vec::with_capacity(HEADER + sealed.len());
    file.extend_from_slice(&header);
    file.extend_from_slice(&sealed);
    Ok(file)
}

pub fn decrypt(file: &[u8], key: &[u8; 32]) -> Result<Zeroizing<Vec<u8>>, CryptoError> {
    validate(file)?;
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| CryptoError::Format("Key length"))?;
    let nonce: [u8; 12] = file[24..36].try_into().unwrap();
    cipher
        .decrypt(
            &Nonce::from(nonce),
            Payload {
                msg: &file[HEADER..],
                aad: &file[..HEADER],
            },
        )
        .map(Zeroizing::new)
        .map_err(|_| CryptoError::Authentication)
}

/// Constant-time comparison for verifying a re-entered master password.
pub fn same_key(a: &[u8; 32], b: &[u8; 32]) -> bool {
    let mut diff = 0u8;
    for i in 0..32 {
        diff |= a[i] ^ b[i];
    }
    diff == 0
}

pub fn wipe(b: &mut Vec<u8>) {
    b.zeroize();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_and_tamper() {
        let salt = random_salt();
        let key = derive(b"correct horse battery", &salt);
        let file = encrypt(b"hello", &key, &salt).unwrap();
        assert_eq!(&decrypt(&file, &key).unwrap()[..], b"hello");
        let mut bad = file.clone();
        bad[10] ^= 1; // header is authenticated
        assert_eq!(decrypt(&bad, &key), Err(CryptoError::Authentication));
        let other = derive(b"wrong", &salt);
        assert!(decrypt(&file, &other).is_err());
    }
}
