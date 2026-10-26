//! RFC 6238 TOTP with the same accepted inputs as the phone's `Totp`.

use hmac::{Hmac, KeyInit, Mac};
use zeroize::Zeroizing;

#[derive(Debug, Clone)]
pub struct Totp {
    secret: Zeroizing<String>,
    pub algorithm: String,
    pub digits: u32,
    pub period: u64,
}

fn decode_component(s: &str) -> Option<String> {
    percent_encoding::percent_decode_str(&s.replace('+', " "))
        .decode_utf8()
        .ok()
        .map(|c| c.into_owned())
}

impl Totp {
    pub fn parse(value: &str) -> Result<Totp, &'static str> {
        let mut s = value.trim().to_string();
        let (mut algo, mut digits, mut period) = ("SHA1".to_string(), 6u32, 30u64);
        if s.starts_with("otpauth:") {
            let rest = s.strip_prefix("otpauth://").ok_or("Invalid TOTP URI")?;
            let (host, tail) = rest.split_once('/').ok_or("Invalid TOTP URI")?;
            if host != "totp" {
                return Err("Invalid TOTP URI");
            }
            let query = tail
                .split_once('?')
                .map(|(_, q)| q)
                .ok_or("Invalid TOTP URI")?;
            let query = query.split('#').next().unwrap_or("");
            let mut args: Vec<(String, String)> = Vec::new();
            for part in query.split('&') {
                let (k, v) = part.split_once('=').unwrap_or((part, ""));
                let k = decode_component(k).ok_or("Invalid TOTP URI")?;
                let v = decode_component(v).ok_or("Invalid TOTP URI")?;
                if args.iter().any(|(x, _)| *x == k) {
                    return Err("Invalid TOTP URI");
                }
                args.push((k, v));
            }
            let get = |k: &str, d: &str| {
                args.iter()
                    .find(|(x, _)| x == k)
                    .map(|(_, v)| v.clone())
                    .unwrap_or(d.into())
            };
            s = get("secret", "");
            algo = get("algorithm", "SHA1");
            digits = get("digits", "6").parse().map_err(|_| "Invalid TOTP URI")?;
            period = get("period", "30")
                .parse()
                .map_err(|_| "Invalid TOTP URI")?;
        }
        let algorithm = algo.to_uppercase();
        let secret = Zeroizing::new(s.replace(' ', "").to_uppercase());
        if !["SHA1", "SHA256", "SHA512"].contains(&algorithm.as_str())
            || (digits != 6 && digits != 8)
            || (period != 30 && period != 60)
        {
            return Err("Unsupported TOTP settings");
        }
        decode_base32(&secret)?;
        Ok(Totp {
            secret,
            algorithm,
            digits,
            period,
        })
    }

    pub fn code(&self, seconds: u64) -> String {
        let key = decode_base32(&self.secret).expect("validated");
        let counter = (seconds / self.period).to_be_bytes();
        let hash: Zeroizing<Vec<u8>> = Zeroizing::new(match self.algorithm.as_str() {
            "SHA256" => mac_sha256(&key, &counter),
            "SHA512" => mac_sha512(&key, &counter),
            _ => mac_sha1(&key, &counter),
        });
        let offset = (hash[hash.len() - 1] & 15) as usize;
        let n = ((hash[offset] as u32 & 127) << 24)
            | ((hash[offset + 1] as u32) << 16)
            | ((hash[offset + 2] as u32) << 8)
            | hash[offset + 3] as u32;
        let modulo = if self.digits == 6 {
            1_000_000
        } else {
            100_000_000
        };
        format!("{:0width$}", n % modulo, width = self.digits as usize)
    }

    pub fn remaining(&self, seconds: u64) -> u64 {
        self.period - seconds % self.period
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

pub fn decode_base32(s: &str) -> Result<Zeroizing<Vec<u8>>, &'static str> {
    let raw = s.trim_end_matches('=');
    let pad = s.len() - raw.len();
    let rem = raw.len() % 8;
    if raw.is_empty()
        || raw.len() > 1024
        || !raw
            .bytes()
            .all(|c| c.is_ascii_uppercase() || (b'2'..=b'7').contains(&c))
        || ![0, 2, 4, 5, 7].contains(&rem)
        || (pad > 0 && (!s.len().is_multiple_of(8) || pad != (8 - rem) % 8))
    {
        return Err("Invalid Base32 secret");
    }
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
    if bits > 0 && value != 0 {
        return Err("Invalid Base32 padding");
    }
    if out.len() < 10 {
        return Err("Secret is too short");
    }
    Ok(out)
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
        let sha256 = Totp::parse(
            "otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQGEZA&digits=8&algorithm=SHA256",
        )
        .unwrap();
        assert_eq!(sha256.code(59), "46119246");
        assert!(Totp::parse("abc").is_err());
        assert!(Totp::parse("otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&digits=7").is_err());
    }
}
