//! RFC 6238 TOTP with the same accepted inputs as the phone's `Totp`.

use crate::otpauth::Account;
use hmac::{Hmac, KeyInit, Mac};
use zeroize::Zeroizing;

const STEAM: &[u8] = b"23456789BCDFGHJKMNPQRTVWXY";

#[derive(Debug, Clone)]
pub struct Totp(Account);

impl Totp {
    pub fn parse(value: &str) -> Result<Totp, String> {
        Account::parse(value).map(Totp)
    }

    pub fn period(&self) -> u64 {
        self.0.period
    }

    pub fn code(&self, seconds: u64) -> String {
        let key = decode_base32(&self.0.secret);
        let counter = (seconds / self.0.period).to_be_bytes();
        let hash: Zeroizing<Vec<u8>> = Zeroizing::new(match self.0.algorithm.as_str() {
            "SHA256" => mac_sha256(&key, &counter),
            "SHA512" => mac_sha512(&key, &counter),
            _ => mac_sha1(&key, &counter),
        });
        let offset = (hash[hash.len() - 1] & 15) as usize;
        let mut n = ((hash[offset] as u32 & 127) << 24)
            | ((hash[offset + 1] as u32) << 16)
            | ((hash[offset + 2] as u32) << 8)
            | hash[offset + 3] as u32;
        if self.0.steam {
            return (0..self.0.digits)
                .map(|_| {
                    let c = STEAM[n as usize % STEAM.len()] as char;
                    n /= STEAM.len() as u32;
                    c
                })
                .collect();
        }
        format!(
            "{:0width$}",
            n % 10u32.pow(self.0.digits),
            width = self.0.digits as usize
        )
    }

    /// The code in readable groups, for example `123 456`.
    pub fn grouped(&self, seconds: u64) -> String {
        let c = self.code(seconds);
        if c.len() == 5 {
            return c;
        }
        let (a, b) = c.split_at(c.len() / 2);
        format!("{a} {b}")
    }

    pub fn remaining(&self, seconds: u64) -> u64 {
        self.0.period - seconds % self.0.period
    }
}

macro_rules! hmac_fn {
    ($name:ident, $hash:ty) => {
        fn $name(key: &[u8], msg: &[u8]) -> Vec<u8> {
            let mut m =
                <Hmac<$hash> as KeyInit>::new_from_slice(key).expect("HMAC accepts any key");
            m.update(msg);
            m.finalize().into_bytes().to_vec()
        }
    };
}
hmac_fn!(mac_sha1, sha1::Sha1);
hmac_fn!(mac_sha256, sha2::Sha256);
hmac_fn!(mac_sha512, sha2::Sha512);

/// Decodes a normalized key. Bits left over at the end are ignored, as other apps do.
fn decode_base32(raw: &str) -> Zeroizing<Vec<u8>> {
    let mut out = Zeroizing::new(Vec::with_capacity(raw.len() * 5 / 8));
    let (mut bits, mut value) = (0u32, 0u32);
    for c in raw.bytes() {
        let n = if c.is_ascii_uppercase() {
            c - b'A'
        } else {
            c - b'2' + 26
        } as u32;
        value = (value << 5) | n;
        bits += 5;
        if bits >= 8 {
            bits -= 8;
            out.push((value >> bits) as u8);
        }
        value &= (1 << bits) - 1;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rfc6238_vectors() {
        // RFC 6238 appendix B seeds, Base32 encoded, 8 digits.
        let sha1 = Totp::parse("otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=8")
            .unwrap();
        assert_eq!(sha1.code(59), "94287082");
        assert_eq!(sha1.code(1111111109), "07081804");
        assert_eq!(sha1.grouped(59), "9428 7082");
        let sha256 = Totp::parse(
            "otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA&digits=8&algorithm=SHA256",
        )
        .unwrap();
        assert_eq!(sha256.code(59), "46119246");
        assert!(Totp::parse("abc").is_err());
    }

    #[test]
    fn keys_as_sites_issue_them() {
        // Sites hand out keys of 26 or 13 characters whose last bits are not zero.
        let odd = Totp::parse("gezd-gnbv gy3t qojq gezd gnbv gz").unwrap();
        assert_eq!(odd.code(59).len(), 6);
        assert_eq!(
            Totp::parse("GEZDGNBVGY3TQ").unwrap().code(0).len(),
            6
        );
        let seven = Totp::parse("otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=7")
            .unwrap();
        assert_eq!(seven.code(59), "4287082");
        let steam = Totp::parse("steam://GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ").unwrap();
        assert_eq!(steam.code(59), "PV9M4");
        assert_eq!(steam.remaining(59), 1);
    }
}
