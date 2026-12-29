//! Setup data for login codes: typed keys, otpauth:// addresses from setup QR codes and Google
//! Authenticator's export codes. `OtpAuth.java` on the phone follows the same rules.

use base64::Engine;
use zeroize::{Zeroize, Zeroizing};

pub const MIN_KEY_BYTES: usize = 5;
const ALPHABET: &[u8; 32] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Account {
    pub issuer: String,
    pub name: String,
    pub secret: Zeroizing<String>,
    pub algorithm: String,
    pub digits: u32,
    pub period: u64,
    pub steam: bool,
}

impl Default for Account {
    fn default() -> Self {
        Account {
            issuer: String::new(),
            name: String::new(),
            secret: Zeroizing::new(String::new()),
            algorithm: "SHA1".into(),
            digits: 6,
            period: 30,
            steam: false,
        }
    }
}

/// One Google Authenticator export code. Large exports are split over several.
#[derive(Debug, Default)]
pub struct Migration {
    pub accounts: Vec<Account>,
    pub skipped: usize,
    pub batch_size: i32,
    pub batch_index: i32,
    pub batch_id: i32,
}

fn escape(s: &str) -> String {
    percent_encoding::utf8_percent_encode(s, percent_encoding::NON_ALPHANUMERIC).to_string()
}

fn unescape(s: &str, plus_is_space: bool) -> String {
    let s = if plus_is_space {
        s.replace('+', " ")
    } else {
        s.to_string()
    };
    percent_encoding::percent_decode_str(&s)
        .decode_utf8()
        .map(|c| c.into_owned())
        .unwrap_or(s)
}

fn limit(s: &str, max: usize) -> String {
    let mut n = 0;
    s.chars()
        .take_while(|c| {
            n += c.len_utf16();
            n <= max
        })
        .collect()
}

/// Upper case without spaces, dashes or padding, or why it cannot be a Base32 key.
pub fn normalize(value: &str) -> Result<Zeroizing<String>, String> {
    let raw: Zeroizing<String> = Zeroizing::new(
        value
            .chars()
            .filter(|c| !c.is_whitespace() && *c != '-')
            .collect::<String>()
            .trim_end_matches('=')
            .to_uppercase(),
    );
    if raw.is_empty() {
        return Err("Enter a setup key".into());
    }
    if raw.len() > 1024 || !raw.bytes().all(|c| ALPHABET.contains(&c)) {
        return Err("A setup key has only the letters A–Z and digits 2–7".into());
    }
    if raw.len() * 5 / 8 < MIN_KEY_BYTES {
        return Err("This setup key is too short".into());
    }
    Ok(raw)
}

pub fn base32_encode(key: &[u8]) -> Zeroizing<String> {
    let mut out = Zeroizing::new(String::with_capacity(key.len() * 8 / 5 + 1));
    let (mut bits, mut value) = (0u32, 0u32);
    for b in key {
        value = (value << 8) | *b as u32;
        bits += 8;
        while bits >= 5 {
            bits -= 5;
            out.push(ALPHABET[(value >> bits) as usize & 31] as char);
        }
        value &= (1 << bits) - 1;
    }
    if bits > 0 {
        out.push(ALPHABET[(value << (5 - bits)) as usize & 31] as char);
    }
    out
}

pub fn is_migration(value: &str) -> bool {
    value
        .trim()
        .to_lowercase()
        .starts_with("otpauth-migration://")
}

pub fn is_address(value: &str) -> bool {
    let v = value.trim().to_lowercase();
    v.starts_with("otpauth://") || v.starts_with("steam://")
}

fn number<T: std::str::FromStr>(s: Option<&String>, fallback: T) -> Result<T, String> {
    match s.map(|s| s.trim()) {
        None | Some("") => Ok(fallback),
        Some(s) => s
            .parse()
            .map_err(|_| "This setup address has an invalid number".to_string()),
    }
}

impl Account {
    /// Reads a typed key or a setup address.
    pub fn parse(value: &str) -> Result<Account, String> {
        let s = value.trim();
        let lower = s.to_lowercase();
        let mut a = Account::default();
        if lower.starts_with("steam://") {
            a.issuer = "Steam".into();
            a.steam = true;
            a.digits = 5;
            a.secret = normalize(&s[8..])?;
            return Ok(a);
        }
        if !lower.starts_with("otpauth:") {
            a.secret = normalize(s)?;
            return Ok(a);
        }
        if lower.starts_with("otpauth://hotp") {
            return Err("Counter-based (HOTP) codes are not supported".into());
        }
        let bad = || "This is not a login code setup address".to_string();
        if !lower.starts_with("otpauth://totp") {
            return Err(bad());
        }
        let (path, tail) = s["otpauth://totp".len()..]
            .split_once('?')
            .ok_or_else(bad)?;
        let label = unescape(path.strip_prefix('/').unwrap_or(path), false);
        let label = label.trim();
        let tail = tail.split('#').next().unwrap_or("");
        let mut args: Vec<(String, String)> = Vec::new();
        for part in tail.split('&').filter(|p| !p.is_empty()) {
            let (k, v) = part.split_once('=').unwrap_or((part, ""));
            let k = unescape(k, true).to_lowercase();
            if args.iter().any(|(x, _)| *x == k) {
                return Err("This setup address repeats a setting".into());
            }
            args.push((k, unescape(v, true)));
        }
        let get = |k: &str| args.iter().find(|(x, _)| x == k).map(|(_, v)| v);
        let mut issuer = get("issuer")
            .map(|s| s.trim().to_string())
            .unwrap_or_default();
        let mut name = label.to_string();
        if let Some((before, after)) = label.split_once(':') {
            if issuer.is_empty() {
                issuer = before.trim().to_string();
            }
            name = after.trim().to_string();
        }
        if name.to_lowercase() == issuer.to_lowercase() {
            name.clear();
        }
        a.issuer = limit(&issuer, 200);
        a.name = limit(&name, 200);
        a.steam = get("encoder").is_some_and(|e| e.eq_ignore_ascii_case("steam"));
        let algorithm = get("algorithm")
            .map(|s| s.to_uppercase().replace("HMAC", "").replace('-', ""))
            .unwrap_or_default();
        if !algorithm.is_empty() {
            a.algorithm = algorithm;
        }
        a.digits = number(get("digits"), if a.steam { 5 } else { 6 })?;
        a.period = number(get("period"), 30)?;
        if !["SHA1", "SHA256", "SHA512"].contains(&a.algorithm.as_str()) {
            return Err(format!(
                "Unsupported code algorithm: {}",
                limit(&a.algorithm, 20)
            ));
        }
        if if a.steam {
            a.digits != 5
        } else {
            !(6..=8).contains(&a.digits)
        } {
            return Err("Codes must have 6 to 8 digits".into());
        }
        if !(5..=600).contains(&a.period) {
            return Err("Unsupported code period".into());
        }
        a.secret = normalize(get("secret").map(String::as_str).unwrap_or(""))?;
        Ok(a)
    }

    /// What Cairn stores: the bare key for ordinary settings, otherwise an otpauth address.
    pub fn stored(&self) -> String {
        if !self.steam && self.algorithm == "SHA1" && self.digits == 6 && self.period == 30 {
            self.secret.to_string()
        } else {
            self.address(false)
        }
    }

    /// A complete setup address, as encoded in a setup QR code.
    pub fn address(&self, labelled: bool) -> String {
        let label = match (self.issuer.is_empty(), self.name.is_empty()) {
            (true, _) => self.name.clone(),
            (_, true) => self.issuer.clone(),
            _ => format!("{}:{}", self.issuer, self.name),
        };
        let mut out = String::from("otpauth://totp/");
        out += &if labelled && !label.is_empty() {
            escape(&label)
        } else {
            "Cairn".into()
        };
        out += "?secret=";
        out += &self.secret;
        if labelled && !self.issuer.is_empty() {
            out += "&issuer=";
            out += &escape(&self.issuer);
        }
        if self.algorithm != "SHA1" {
            out += &format!("&algorithm={}", self.algorithm);
        }
        if self.digits != 6 {
            out += &format!("&digits={}", self.digits);
        }
        if self.period != 30 {
            out += &format!("&period={}", self.period);
        }
        if self.steam {
            out += "&encoder=steam";
        }
        out
    }

    pub fn display_name(&self) -> &str {
        if !self.issuer.is_empty() {
            &self.issuer
        } else if !self.name.is_empty() {
            &self.name
        } else {
            "Login code"
        }
    }
}

// Google Authenticator export: a small protobuf inside a Base64 query value.

struct Proto<'a>(&'a [u8]);

const DAMAGED: &str = "Damaged export code";

impl<'a> Proto<'a> {
    fn varint(&mut self) -> Result<u64, String> {
        let mut v = 0u64;
        for shift in (0..64).step_by(7) {
            let (x, rest) = self.0.split_first().ok_or(DAMAGED)?;
            self.0 = rest;
            v |= ((x & 127) as u64) << shift;
            if x & 128 == 0 {
                return Ok(v);
            }
        }
        Err(DAMAGED.into())
    }
    fn message(&mut self) -> Result<&'a [u8], String> {
        let n = self.varint()? as usize;
        if n > self.0.len() {
            return Err(DAMAGED.into());
        }
        let (m, rest) = self.0.split_at(n);
        self.0 = rest;
        Ok(m)
    }
    fn skip(&mut self, wire: u64) -> Result<(), String> {
        let n = match wire {
            0 => return self.varint().map(|_| ()),
            2 => return self.message().map(|_| ()),
            1 => 8,
            5 => 4,
            _ => return Err(DAMAGED.into()),
        };
        self.0 = self.0.get(n..).ok_or(DAMAGED)?;
        Ok(())
    }
}

pub fn migration(value: &str) -> Result<Migration, String> {
    let s = value.trim();
    let data = s
        .split_once("data=")
        .filter(|_| is_migration(s))
        .ok_or("This is not a Google Authenticator export code")?
        .1;
    let raw = data.split(['&', '#']).next().unwrap_or("");
    let raw: Zeroizing<String> = Zeroizing::new(
        unescape(raw, false)
            .replace([' ', '-'], "+")
            .replace('_', "/")
            .trim_end_matches('=')
            .to_string(),
    );
    let bytes = Zeroizing::new(
        base64::engine::general_purpose::STANDARD_NO_PAD
            .decode(raw.as_bytes())
            .map_err(|_| DAMAGED)?,
    );
    let mut m = Migration {
        batch_size: 1,
        ..Default::default()
    };
    let mut p = Proto(&bytes);
    while !p.0.is_empty() {
        let tag = p.varint()?;
        match (tag >> 3, tag & 7) {
            (1, 2) => entry(&mut m, Proto(p.message()?))?,
            (3, 0) => m.batch_size = p.varint()? as i32,
            (4, 0) => m.batch_index = p.varint()? as i32,
            (5, 0) => m.batch_id = p.varint()? as i32,
            (_, wire) => p.skip(wire)?,
        }
    }
    if !(1..=100).contains(&m.batch_size) || !(0..m.batch_size).contains(&m.batch_index) {
        return Err(DAMAGED.into());
    }
    if m.accounts.is_empty() && m.skipped == 0 {
        return Err("This export code has no accounts".into());
    }
    Ok(m)
}

fn entry(m: &mut Migration, mut p: Proto) -> Result<(), String> {
    let mut a = Account::default();
    let (mut algorithm, mut digits, mut kind) = (0, 0, 0);
    while !p.0.is_empty() {
        let tag = p.varint()?;
        match (tag >> 3, tag & 7) {
            (1, 2) => a.secret = base32_encode(p.message()?),
            (2, 2) => a.name = String::from_utf8_lossy(p.message()?).trim().to_string(),
            (3, 2) => a.issuer = String::from_utf8_lossy(p.message()?).trim().to_string(),
            (4, 0) => algorithm = p.varint()?,
            (5, 0) => digits = p.varint()?,
            (6, 0) => kind = p.varint()?,
            (_, wire) => p.skip(wire)?,
        }
    }
    if kind == 1 || algorithm == 4 || a.secret.len() * 5 / 8 < MIN_KEY_BYTES {
        a.secret.zeroize();
        m.skipped += 1;
        return Ok(());
    }
    a.algorithm = match algorithm {
        2 => "SHA256",
        3 => "SHA512",
        _ => "SHA1",
    }
    .into();
    a.digits = if digits == 2 { 8 } else { 6 };
    if let Some((before, after)) = a.name.clone().split_once(':') {
        let before = before.trim();
        if !before.is_empty() {
            if a.issuer.is_empty() {
                a.issuer = before.to_string();
            }
            if before.to_lowercase() == a.issuer.to_lowercase() {
                a.name = after.trim().to_string();
            }
        }
    }
    a.issuer = limit(&a.issuer, 200);
    a.name = limit(&a.name, 200);
    m.accounts.push(a);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn setup_addresses() {
        let a = Account::parse(
            "otpauth://totp/ACME%20Co:john@example.com?secret=JBSW Y3DP-ehpk3pxp&issuer=ACME%20Co&digits=8&algorithm=SHA256&period=60",
        )
        .unwrap();
        assert_eq!(
            (a.issuer.as_str(), a.name.as_str(), a.digits, a.period),
            ("ACME Co", "john@example.com", 8, 60)
        );
        assert_eq!(&*a.secret, "JBSWY3DPEHPK3PXP");
        assert_eq!(Account::parse(&a.address(true)).unwrap(), a);
        // The account keeps its settings through what the vault stores.
        assert_eq!(Account::parse(&a.stored()).unwrap().period, 60);
        assert_eq!(
            Account::parse("jbsw y3dp ehpk 3pxp").unwrap().stored(),
            "JBSWY3DPEHPK3PXP"
        );
        // Labels with raw spaces and stray percent signs appear in real QR codes.
        let raw = Account::parse("otpauth://totp/My Site 100%:me?secret=JBSWY3DPEHPK3PXP").unwrap();
        assert_eq!(
            (raw.issuer.as_str(), raw.name.as_str()),
            ("My Site 100%", "me")
        );
        for bad in [
            "",
            "hello!",
            "ABC",
            "otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP&counter=1",
            "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&secret=JBSWY3DPEHPK3PXP",
            "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&digits=12",
            "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&period=0",
            "otpauth://totp/x",
            "https://example.com",
        ] {
            assert!(Account::parse(bad).is_err(), "{bad}");
        }
    }

    #[test]
    fn google_authenticator_export() {
        // One TOTP account with a 10-byte key ("Hello!\xDE\xAD\xBE\xEF"), then an HOTP one.
        let mut entry = vec![0x0a, 10];
        entry.extend_from_slice(b"Hello!\xDE\xAD\xBE\xEF");
        entry.extend_from_slice(b"\x12\x0fExample:alice@g");
        entry.extend_from_slice(b"\x1a\x07Example\x20\x01\x28\x01\x30\x02");
        let mut hotp = entry.clone();
        *hotp.last_mut().unwrap() = 1;
        let mut payload = Vec::new();
        for e in [&entry, &hotp] {
            payload.push(0x0a);
            payload.push(e.len() as u8);
            payload.extend_from_slice(e);
        }
        payload.extend_from_slice(&[0x10, 1, 0x18, 2, 0x20, 1, 0x28, 7]);
        let data = base64::engine::general_purpose::STANDARD.encode(&payload);
        let m = migration(&format!(
            "otpauth-migration://offline?data={}",
            escape(&data)
        ))
        .unwrap();
        assert_eq!((m.accounts.len(), m.skipped), (1, 1));
        assert_eq!((m.batch_size, m.batch_index, m.batch_id), (2, 1, 7));
        let a = &m.accounts[0];
        assert_eq!(&*a.secret, "JBSWY3DPEHPK3PXP");
        assert_eq!((a.issuer.as_str(), a.name.as_str()), ("Example", "alice@g"));
        assert!(migration("otpauth-migration://offline?data=AAAA").is_err());
    }
}
