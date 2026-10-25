//! NordPass/browser CSV import and plaintext export, matching `CsvVault` on the phone.

use crate::codec::{self, MAX_BODY};
use crate::note::{Note, now_ms};

pub fn parse(text: &str) -> Result<Vec<Vec<String>>, &'static str> {
    if text.len() > 4 * 1024 * 1024 {
        return Err("CSV is too large");
    }
    let text = text.strip_prefix('\u{feff}').unwrap_or(text);
    let chars: Vec<char> = text.chars().collect();
    let mut rows = Vec::new();
    let mut row: Vec<String> = Vec::new();
    let mut cell = String::new();
    let (mut quote, mut closed, mut start) = (false, false, true);
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if quote {
            if c == '"' {
                if chars.get(i + 1) == Some(&'"') {
                    cell.push('"');
                    i += 1;
                } else {
                    quote = false;
                    closed = true;
                }
            } else {
                cell.push(c);
            }
        } else if c == '"' {
            if !start {
                return Err("Unexpected quote");
            }
            quote = true;
            start = false;
        } else if c == ',' || c == '\r' || c == '\n' {
            row.push(std::mem::take(&mut cell));
            closed = false;
            start = true;
            if c != ',' {
                if c == '\r' && chars.get(i + 1) == Some(&'\n') {
                    i += 1;
                }
                rows.push(std::mem::take(&mut row));
                if rows.len() > 3001 {
                    return Err("Too many rows");
                }
            }
        } else {
            if closed {
                return Err("Text after quote");
            }
            cell.push(c);
            start = false;
        }
        if codec::utf16_len(&cell) > MAX_BODY {
            return Err("CSV cell too large");
        }
        if row.len() > 100 {
            return Err("Too many columns");
        }
        i += 1;
    }
    if quote {
        return Err("Unclosed quote");
    }
    if !cell.is_empty() || !row.is_empty() || closed {
        row.push(cell);
        rows.push(row);
    }
    Ok(rows)
}

const KNOWN: [&str; 22] = [
    "url",
    "username",
    "password",
    "totp",
    "cardholdername",
    "cardnumber",
    "cvc",
    "pin",
    "expirydate",
    "zipcode",
    "full_name",
    "phone_number",
    "email",
    "address1",
    "address2",
    "city",
    "country",
    "state",
    "idnumber",
    "documenttype",
    "issuer",
    "documentexpiry",
];

pub fn read(text: &str) -> Result<Vec<Note>, &'static str> {
    let rows = parse(text)?;
    let first = rows.first().ok_or("Empty CSV")?;
    let headers: Vec<String> = first.iter().map(|h| h.trim().to_lowercase()).collect();
    let mut unique = headers.clone();
    unique.sort();
    unique.dedup();
    if unique.len() != headers.len() || headers.iter().any(String::is_empty) {
        return Err("Duplicate/empty headers");
    }
    let has = |h: &str| headers.iter().any(|x| x == h);
    if !has("name") && !has("title") && !has("url") {
        return Err("Unrecognised CSV columns");
    }
    let mut out = Vec::new();
    for r in rows.iter().skip(1) {
        if r.len() == 1 && r[0].is_empty() {
            continue;
        }
        if r.len() != headers.len() {
            return Err("Inconsistent CSV columns");
        }
        let get = |k: &str| headers.iter().position(|h| h == k).map(|i| r[i].clone());
        let mut n = Note::new("note");
        n.title = get("name")
            .or_else(|| get("title"))
            .unwrap_or_else(|| "Imported item".into());
        n.body = get("note").or_else(|| get("notes")).unwrap_or_default();
        n.folder = get("folder").unwrap_or_default();
        n.tags = get("tags").unwrap_or_default();
        let kind = get("type").unwrap_or_default();
        n.kind = if ["login", "card", "identity", "document", "custom", "note"]
            .contains(&kind.as_str())
        {
            kind
        } else if !get("cardnumber").unwrap_or_default().is_empty() {
            "card".into()
        } else if !get("full_name").unwrap_or_default().is_empty() {
            "identity".into()
        } else if has("password") || has("url") {
            "login".into()
        } else {
            "note".into()
        };
        for (k, v) in headers.iter().zip(r.iter()) {
            if v.is_empty()
                || [
                    "name",
                    "title",
                    "note",
                    "notes",
                    "folder",
                    "tags",
                    "type",
                    "android_package",
                    "android_signer",
                ]
                .contains(&k.as_str())
            {
                continue;
            }
            let mut k = match k.as_str() {
                "login_uri" => "url".to_string(),
                "login_username" => "username".to_string(),
                "login_password" => "password".to_string(),
                other => other.to_string(),
            };
            if !KNOWN.contains(&k.as_str()) && !k.starts_with("secret:") && !k.starts_with("text:")
            {
                k = format!("secret:{k}");
            }
            n.set_field(&k, v.clone());
        }
        if n.has_field("password") {
            n.password_changed = now_ms();
        }
        out.push(n);
    }
    codec::encode(&out).map_err(|e| e.0)?;
    Ok(out)
}

fn escape(v: &str) -> String {
    format!("\"{}\"", v.replace('"', "\"\""))
}

pub fn write(items: &[Note]) -> String {
    let mut headers: Vec<String> = ["name", "type", "note", "folder", "tags"]
        .iter()
        .map(|s| s.to_string())
        .collect();
    let live = || {
        items
            .iter()
            .filter(|n| n.trashed_at == 0 && n.kind != "folder")
    };
    for n in live() {
        for (k, _) in &n.fields {
            if !k.starts_with("android_") && !headers.contains(k) {
                headers.push(k.clone());
            }
        }
    }
    let mut out = headers
        .iter()
        .map(|h| escape(h))
        .collect::<Vec<_>>()
        .join(",")
        + "\r\n";
    for n in live() {
        let values: Vec<String> = headers
            .iter()
            .map(|k| {
                escape(match k.as_str() {
                    "name" => &n.title,
                    "type" => &n.kind,
                    "note" => &n.body,
                    "folder" => &n.folder,
                    "tags" => &n.tags,
                    other => n.field(other),
                })
            })
            .collect();
        out += &values.join(",");
        out += "\r\n";
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn import_export() {
        let csv = "name,url,username,password,note,extra\r\nBank,https://b,me,\"p,\"\"w\",hi,x\r\n";
        let items = read(csv).unwrap();
        assert_eq!(items[0].kind, "login");
        assert_eq!(items[0].field("password"), "p,\"w");
        assert_eq!(items[0].field("secret:extra"), "x");
        let again = read(&write(&items)).unwrap();
        assert_eq!(again[0].field("password"), "p,\"w");
        assert!(parse("a\"b").is_err());
    }
}
