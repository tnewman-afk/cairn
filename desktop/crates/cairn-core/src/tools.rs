//! Generators and local password review, matching `PasswordTools` on the phone.

use crate::note::{Note, now_ms};
use rand::RngExt;
use std::collections::HashMap;
use std::sync::OnceLock;

const WORDLIST: &str = include_str!("../../../../app/src/main/assets/eff_large_wordlist.txt");

pub fn words() -> &'static [&'static str] {
    static WORDS: OnceLock<Vec<&'static str>> = OnceLock::new();
    WORDS.get_or_init(|| {
        WORDLIST
            .lines()
            .filter_map(|l| {
                let mut p = l.split_whitespace();
                match (p.next(), p.next(), p.next()) {
                    (Some(_), Some(w), None) => Some(w),
                    _ => None,
                }
            })
            .collect()
    })
}

pub fn password(
    length: usize,
    lower: bool,
    upper: bool,
    digits: bool,
    symbols: bool,
    unambiguous: bool,
) -> Result<String, &'static str> {
    if !(12..=128).contains(&length) {
        return Err("Choose 12–128 characters");
    }
    let mut groups: Vec<Vec<char>> = Vec::new();
    if lower {
        groups.push("abcdefghijklmnopqrstuvwxyz".chars().collect());
    }
    if upper {
        groups.push("ABCDEFGHIJKLMNOPQRSTUVWXYZ".chars().collect());
    }
    if digits {
        groups.push("0123456789".chars().collect());
    }
    if symbols {
        groups.push("!@#$%^&*()-_=+[]{}:,.?".chars().collect());
    }
    if groups.is_empty() {
        return Err("Select a character group");
    }
    if unambiguous {
        for g in groups.iter_mut() {
            g.retain(|c| !"Il1O0o".contains(*c));
        }
    }
    let all: Vec<char> = groups.concat();
    let mut rng = rand::rng();
    let mut out: Vec<char> = groups
        .iter()
        .map(|g| g[rng.random_range(0..g.len())])
        .collect();
    while out.len() < length {
        out.push(all[rng.random_range(0..all.len())]);
    }
    for i in (1..out.len()).rev() {
        let j = rng.random_range(0..=i);
        out.swap(i, j);
    }
    Ok(out.into_iter().collect())
}

pub fn passphrase(count: usize) -> Result<String, &'static str> {
    let w = words();
    if w.len() != 7776 || !(6..=12).contains(&count) {
        return Err("Use 6–12 words");
    }
    let mut rng = rand::rng();
    Ok((0..count)
        .map(|_| w[rng.random_range(0..w.len())])
        .collect::<Vec<_>>()
        .join("-"))
}

pub fn username() -> String {
    let w = words();
    let mut rng = rand::rng();
    format!(
        "{}{}",
        w[rng.random_range(0..w.len())],
        rng.random_range(0..10000)
    )
}

pub fn secret(key: &str) -> bool {
    key.starts_with("secret:")
        || [
            "password",
            "cardnumber",
            "cvc",
            "pin",
            "idnumber",
            "totp",
            "recoverycodes",
        ]
        .contains(&key)
}

pub fn weak(password: &str) -> bool {
    let s = password.to_lowercase();
    let chars: Vec<char> = s.chars().collect();
    // Java's matches("(.)\\1{5,}") is a whole-string match: one character repeated 6+ times.
    let repeated = chars.len() >= 6 && chars.iter().all(|c| *c == chars[0]);
    s.chars().map(char::len_utf16).sum::<usize>() < 14
        || repeated
        || ["password", "qwerty", "123456", "letmein"]
            .iter()
            .any(|p| s.contains(p))
}

/// Returns (item id, flags) in vault order.
pub fn review(items: &[Note]) -> Vec<(String, Vec<&'static str>)> {
    let live =
        |n: &&Note| n.kind == "login" && n.trashed_at == 0 && !n.field("password").is_empty();
    let mut counts: HashMap<&str, usize> = HashMap::new();
    for n in items.iter().filter(live) {
        *counts.entry(n.field("password")).or_default() += 1;
    }
    let now = now_ms();
    items
        .iter()
        .filter(live)
        .filter_map(|n| {
            let mut flags = Vec::new();
            if weak(n.field("password")) {
                flags.push("Short or common pattern");
            }
            if counts[n.field("password")] > 1 {
                flags.push("Reused");
            }
            if n.password_changed > 0 && now - n.password_changed > 90 * 86_400_000 {
                flags.push("Over 90 days old");
            }
            (!flags.is_empty()).then(|| (n.id.clone(), flags))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn generators() {
        assert_eq!(words().len(), 7776);
        let p = password(24, true, true, true, true, true).unwrap();
        assert_eq!(p.chars().count(), 24);
        assert!(!p.contains('0') && !p.contains('l'));
        // Some list words contain hyphens themselves ("t-shirt"), so count at least six parts.
        assert!(passphrase(6).unwrap().split('-').count() >= 6);
        assert!(password(8, true, false, false, false, false).is_err());
        assert!(weak("password12345678") && weak("short") && !weak("correct-horse-battery-staple"));
    }
}
