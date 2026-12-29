use zeroize::Zeroize;

/// One vault record. Mirrors `app.cairn.notes.Note` field for field so both apps share a format.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Note {
    pub id: String,
    pub title: String,
    pub body: String,
    pub modified: i64,
    pub pinned: bool,
    pub kind: String,
    pub folder: String,
    pub tags: String,
    pub trashed_at: i64,
    pub password_changed: i64,
    /// Ordered like Java's LinkedHashMap; order is part of the encoded record.
    pub fields: Vec<(String, String)>,
    pub history: Vec<Revision>,
    pub attachments: Vec<Attachment>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Revision {
    pub value: String,
    pub when: i64,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Attachment {
    pub id: String,
    pub name: String,
    pub mime: String,
    pub data: Vec<u8>,
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn new_id() -> String {
    uuid::Uuid::new_v4().to_string()
}

impl Note {
    pub fn new(kind: &str) -> Note {
        Note {
            id: new_id(),
            title: String::new(),
            body: String::new(),
            modified: now_ms(),
            pinned: false,
            kind: kind.to_string(),
            folder: String::new(),
            tags: String::new(),
            trashed_at: 0,
            password_changed: 0,
            fields: Vec::new(),
            history: Vec::new(),
            attachments: Vec::new(),
        }
    }

    pub fn field(&self, key: &str) -> &str {
        self.fields
            .iter()
            .find(|(k, _)| k == key)
            .map(|(_, v)| v.as_str())
            .unwrap_or("")
    }

    pub fn has_field(&self, key: &str) -> bool {
        self.fields.iter().any(|(k, _)| k == key)
    }

    /// Inserts or replaces in place, keeping the field's original position.
    pub fn set_field(&mut self, key: &str, value: String) {
        match self.fields.iter_mut().find(|(k, _)| k == key) {
            Some((_, v)) => {
                v.zeroize();
                *v = value;
            }
            None => self.fields.push((key.to_string(), value)),
        }
    }

    pub fn remove_field(&mut self, key: &str) {
        if let Some(i) = self.fields.iter().position(|(k, _)| k == key) {
            let (mut k, mut v) = self.fields.remove(i);
            k.zeroize();
            v.zeroize();
        }
    }

    /// Same rule as the phone: only a changed value adds the old one to history.
    pub fn change_password(&mut self, value: &str) {
        let old = self.field("password").to_string();
        if value != old {
            if !old.is_empty() {
                self.history.insert(
                    0,
                    Revision {
                        value: old,
                        when: now_ms(),
                    },
                );
            }
            while self.history.len() > 10 {
                if let Some(mut r) = self.history.pop() {
                    r.value.zeroize();
                }
            }
            self.password_changed = now_ms();
            self.set_field("password", value.to_string());
        }
    }

    pub fn display_title(&self) -> &str {
        if !self.title.trim().is_empty() {
            &self.title
        } else if self.kind == "note" {
            "Untitled note"
        } else {
            "Untitled item"
        }
    }

    pub fn clear(&mut self) {
        self.title.zeroize();
        self.body.zeroize();
        self.folder.zeroize();
        self.tags.zeroize();
        for (k, v) in self.fields.iter_mut() {
            k.zeroize();
            v.zeroize();
        }
        self.fields.clear();
        for r in self.history.iter_mut() {
            r.value.zeroize();
        }
        self.history.clear();
        for a in self.attachments.iter_mut() {
            a.data.zeroize();
            a.name.zeroize();
        }
        self.attachments.clear();
    }
}

pub fn type_name(kind: &str) -> &'static str {
    match kind {
        "login" => "Login",
        "card" => "Card",
        "identity" => "Identity",
        "document" => "Document",
        "custom" => "Custom item",
        "folder" => "Folder",
        "authenticator" => "Login code",
        _ => "Secure note",
    }
}

pub fn field_label(key: &str) -> String {
    let fixed = match key {
        "url" => "Website",
        "username" => "Username or email",
        "password" => "Password",
        "totp" => "Login code setup key",
        "issuer" => "Service",
        "account" => "Account",
        "cardholdername" => "Cardholder",
        "cardnumber" => "Card number",
        "expirydate" => "Expiry (MM/YY)",
        "cvc" => "CVC (optional)",
        "pin" => "PIN (optional)",
        "zipcode" => "Postcode",
        "full_name" => "Full name",
        "phone_number" => "Phone number",
        "address1" => "Address",
        "address2" => "Address line 2",
        "idnumber" => "ID / passport number",
        "documentexpiry" => "Expiry date (YYYY-MM-DD)",
        "documenttype" => "Document type",
        _ => "",
    };
    if !fixed.is_empty() {
        return fixed.to_string();
    }
    if let Some(s) = key.strip_prefix("secret:") {
        return s.to_string();
    }
    if let Some(s) = key.strip_prefix("text:") {
        return s.to_string();
    }
    let mut c = key.chars();
    match c.next() {
        None => "Field".to_string(),
        Some(f) => f.to_uppercase().collect::<String>() + c.as_str(),
    }
}

pub fn template(kind: &str) -> &'static [&'static str] {
    match kind {
        "login" => &["url", "username", "password", "totp"],
        "card" => &[
            "cardholdername",
            "cardnumber",
            "expirydate",
            "cvc",
            "pin",
            "zipcode",
        ],
        "identity" => &[
            "full_name",
            "phone_number",
            "email",
            "address1",
            "address2",
            "city",
            "state",
            "zipcode",
            "country",
            "idnumber",
        ],
        "document" => &["documenttype", "idnumber", "issuer", "documentexpiry"],
        _ => &[],
    }
}

impl Drop for Note {
    fn drop(&mut self) {
        self.clear();
    }
}
