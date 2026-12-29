//! Three-way record merge used by sync. The phone's `SyncMerge.java` implements the same rules.
//!
//! Each side lists `id -> SHA-256(record bytes)`. The initiator also keeps the list both sides
//! agreed on after their last sync (the *base*). Comparing local, remote and base per record tells
//! an edit from a deletion without trusting clocks:
//!
//! | local | remote | base     | action                                   |
//! |-------|--------|----------|------------------------------------------|
//! | = R   | = L    | any      | in sync                                  |
//! | L     | absent | absent   | new here: send (or pair with a duplicate) |
//! | L     | absent | = L      | deleted there: delete here               |
//! | L     | absent | other    | edited here, deleted there: edit wins    |
//! | L ≠ R | both   | = L      | changed there: take remote               |
//! | L ≠ R | both   | = R      | changed here: send local                 |
//! | L ≠ R | both   | other    | changed on both: newest edit wins, histories merged |
//!
//! New records that exist only on one side each are compared by content. Identical items created
//! separately (for example the same CSV imported on two devices) collapse to the smaller ID.

use crate::codec;
use crate::note::{Note, Revision};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap, HashSet};

pub type Hash = [u8; 32];
pub type Manifest = BTreeMap<String, Hash>;

pub fn record_hash(n: &Note) -> Hash {
    let bytes = zeroize::Zeroizing::new(codec::record_bytes(n).expect("stored records are valid"));
    Sha256::digest(&bytes[..]).into()
}

pub fn manifest(notes: &[Note]) -> Manifest {
    notes
        .iter()
        .map(|n| (n.id.clone(), record_hash(n)))
        .collect()
}

fn put_str(h: &mut Sha256, s: &str) {
    h.update((s.len() as u32).to_be_bytes());
    h.update(s.as_bytes());
}

/// Content identity, ignoring ID, timestamps, favourite state and history.
pub fn fingerprint(n: &Note) -> Hash {
    let mut h = Sha256::new();
    h.update(b"cairn-fingerprint-1");
    for s in [&n.kind, &n.title, &n.body, &n.folder, &n.tags] {
        put_str(&mut h, s);
    }
    h.update([(n.trashed_at != 0) as u8]);
    let mut fields: Vec<&(String, String)> = n.fields.iter().collect();
    fields.sort();
    h.update((fields.len() as u32).to_be_bytes());
    for (k, v) in fields {
        put_str(&mut h, k);
        put_str(&mut h, v);
    }
    let mut files: Vec<(&str, &str, Hash)> = n
        .attachments
        .iter()
        .map(|a| {
            (
                a.name.as_str(),
                a.mime.as_str(),
                Sha256::digest(&a.data).into(),
            )
        })
        .collect();
    files.sort();
    h.update((files.len() as u32).to_be_bytes());
    for (name, mime, digest) in files {
        put_str(&mut h, name);
        put_str(&mut h, mime);
        h.update(digest);
    }
    h.finalize().into()
}

#[derive(Debug, Default, PartialEq, Eq)]
pub struct Plan {
    /// Remote records to fetch: everything in `pull` and `conflicts`.
    pub pull: Vec<String>,
    pub push: Vec<String>,
    pub delete_local: Vec<String>,
    pub delete_remote: Vec<String>,
    pub conflicts: Vec<String>,
    /// Subsets of push/pull that are new on one side only and may be duplicates of each other.
    pub new_local: Vec<String>,
    pub new_remote: Vec<String>,
    /// Records already equal on both sides.
    pub agreed: Vec<(String, Hash)>,
}

impl Plan {
    pub fn fetch(&self) -> Vec<String> {
        self.pull.iter().chain(&self.conflicts).cloned().collect()
    }
    pub fn is_noop(&self) -> bool {
        self.pull.is_empty()
            && self.push.is_empty()
            && self.delete_local.is_empty()
            && self.delete_remote.is_empty()
            && self.conflicts.is_empty()
    }
}

pub fn plan(local: &Manifest, remote: &Manifest, base: &Manifest, busy: &HashSet<String>) -> Plan {
    let mut p = Plan::default();
    let ids: std::collections::BTreeSet<&String> = local.keys().chain(remote.keys()).collect();
    for id in ids {
        if busy.contains(id) {
            continue;
        }
        let (l, r, b) = (local.get(id), remote.get(id), base.get(id));
        match (l, r) {
            (Some(l), Some(r)) if l == r => p.agreed.push((id.clone(), *l)),
            (Some(l), None) => match b {
                None => {
                    p.push.push(id.clone());
                    p.new_local.push(id.clone());
                }
                Some(b) if b == l => p.delete_local.push(id.clone()),
                Some(_) => p.push.push(id.clone()),
            },
            (None, Some(r)) => match b {
                None => {
                    p.pull.push(id.clone());
                    p.new_remote.push(id.clone());
                }
                Some(b) if b == r => p.delete_remote.push(id.clone()),
                Some(_) => p.pull.push(id.clone()),
            },
            (Some(l), Some(r)) => {
                if b == Some(l) {
                    p.pull.push(id.clone());
                } else if b == Some(r) {
                    p.push.push(id.clone());
                } else {
                    p.conflicts.push(id.clone());
                }
            }
            (None, None) => {}
        }
    }
    p
}

/// Changes to make on each side once remote records have been fetched.
#[derive(Debug, Default)]
pub struct Outcome {
    pub local_upserts: Vec<Note>,
    pub local_deletes: Vec<String>,
    pub remote_upserts: Vec<Note>,
    pub remote_deletes: Vec<String>,
    /// Hash of every record both sides hold after the changes; becomes the next base.
    pub agreed: Manifest,
}

impl Outcome {
    pub fn local_changes(&self) -> bool {
        !self.local_upserts.is_empty() || !self.local_deletes.is_empty()
    }
    pub fn remote_changes(&self) -> bool {
        !self.remote_upserts.is_empty() || !self.remote_deletes.is_empty()
    }
}

/// Builds the outcome. `local` holds the current local records; `fetched` the requested remote ones.
pub fn resolve(plan: &Plan, local: &[Note], fetched: Vec<Note>) -> Result<Outcome, &'static str> {
    let by_id: HashMap<&str, &Note> = local.iter().map(|n| (n.id.as_str(), n)).collect();
    let mut remote: HashMap<String, Note> = HashMap::new();
    for n in fetched {
        remote.insert(n.id.clone(), n);
    }
    let local_of = |id: &str| {
        by_id
            .get(id)
            .copied()
            .ok_or("Local record changed during sync")
    };
    let mut out = Outcome::default();
    out.agreed.extend(plan.agreed.iter().cloned());

    // Pair identical new records across sides before ordinary pushes and pulls.
    let mut skip_push: HashSet<String> = HashSet::new();
    let mut skip_pull: HashSet<String> = HashSet::new();
    let mut by_print: HashMap<Hash, Vec<String>> = HashMap::new();
    for id in &plan.new_remote {
        let n = remote
            .get(id)
            .ok_or("Peer did not send a requested record")?;
        by_print.entry(fingerprint(n)).or_default().push(id.clone());
    }
    for lid in &plan.new_local {
        let ln = local_of(lid)?;
        let Some(candidates) = by_print.get_mut(&fingerprint(ln)) else {
            continue;
        };
        let Some(rid) = candidates.pop() else {
            continue;
        };
        skip_push.insert(lid.clone());
        skip_pull.insert(rid.clone());
        if *lid < rid {
            out.remote_deletes.push(rid);
            out.remote_upserts.push(ln.clone());
            out.agreed.insert(lid.clone(), record_hash(ln));
        } else {
            out.local_deletes.push(lid.clone());
            let rn = remote.get(&rid).unwrap().clone();
            out.agreed.insert(rid.clone(), record_hash(&rn));
            out.local_upserts.push(rn);
        }
    }

    for id in plan.push.iter().filter(|id| !skip_push.contains(*id)) {
        let n = local_of(id)?;
        out.agreed.insert(id.clone(), record_hash(n));
        out.remote_upserts.push(n.clone());
    }
    for id in plan.pull.iter().filter(|id| !skip_pull.contains(*id)) {
        let n = remote
            .remove(id)
            .ok_or("Peer did not send a requested record")?;
        out.agreed.insert(id.clone(), record_hash(&n));
        out.local_upserts.push(n);
    }
    for id in &plan.conflicts {
        let r = remote
            .remove(id)
            .ok_or("Peer did not send a requested record")?;
        let merged = merge_conflict(local_of(id)?, &r);
        out.agreed.insert(id.clone(), record_hash(&merged));
        out.local_upserts.push(merged.clone());
        out.remote_upserts.push(merged);
    }
    out.local_deletes.extend(plan.delete_local.iter().cloned());
    out.remote_deletes
        .extend(plan.delete_remote.iter().cloned());
    Ok(out)
}

/// Both sides edited one record. The later edit wins (ties broken by hash so the choice is
/// deterministic); password history from both is kept so no saved password is lost.
pub fn merge_conflict(local: &Note, remote: &Note) -> Note {
    let local_wins = (local.modified, record_hash(local)) > (remote.modified, record_hash(remote));
    let (winner, loser) = if local_wins {
        (local, remote)
    } else {
        (remote, local)
    };
    let mut merged = winner.clone();
    let mut revisions: Vec<Revision> = winner
        .history
        .iter()
        .chain(&loser.history)
        .cloned()
        .collect();
    let lost = loser.field("password");
    if !lost.is_empty() && lost != winner.field("password") {
        let when = if loser.password_changed > 0 {
            loser.password_changed
        } else {
            loser.modified
        };
        revisions.push(Revision {
            value: lost.to_string(),
            when,
        });
    }
    revisions.sort_by(|a, b| b.when.cmp(&a.when).then_with(|| a.value.cmp(&b.value)));
    let current = merged.field("password").to_string();
    let mut seen = HashSet::new();
    revisions.retain(|r| r.value != current && seen.insert(r.value.clone()));
    revisions.truncate(10);
    merged.history = revisions;
    // A file added on either side survives. Removing one again is easy; losing one is not.
    for a in &loser.attachments {
        if merged.attachments.len() < crate::codec::MAX_ATTACHMENTS
            && !merged.attachments.iter().any(|x| x.id == a.id)
        {
            merged.attachments.push(a.clone());
        }
    }
    merged
}

/// Applies changes to a record list, replacing in place so list order stays stable.
pub fn apply(notes: &mut Vec<Note>, upserts: Vec<Note>, deletes: &[String]) {
    let gone: HashSet<&str> = deletes.iter().map(String::as_str).collect();
    notes.retain(|n| !gone.contains(n.id.as_str()));
    for u in upserts {
        match notes.iter_mut().find(|n| n.id == u.id) {
            Some(n) => *n = u,
            None => notes.push(u),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn note(title: &str) -> Note {
        let mut n = Note::new("login");
        n.title = title.into();
        n
    }

    /// Runs a full sync between two lists using the same steps as the network protocol.
    fn sync(a: &mut Vec<Note>, b: &mut Vec<Note>, base: &mut Manifest) {
        let p = plan(&manifest(a), &manifest(b), base, &HashSet::new());
        let fetched: Vec<Note> = p
            .fetch()
            .iter()
            .map(|id| b.iter().find(|n| &n.id == id).unwrap().clone())
            .collect();
        let o = resolve(&p, a, fetched).unwrap();
        apply(a, o.local_upserts, &o.local_deletes);
        apply(b, o.remote_upserts, &o.remote_deletes);
        *base = o.agreed;
        assert_eq!(manifest(a), manifest(b), "both sides converge");
        assert_eq!(&manifest(a), base);
    }

    #[test]
    fn first_sync_unions_and_dedupes() {
        let shared = note("Shared");
        let mut a = vec![note("Phone 1"), note("Phone 2"), shared.clone()];
        let mut b = vec![note("PC 1"), shared];
        // Same content created separately on both sides.
        let mut twin_a = note("Twin");
        twin_a.set_field("password", "x".into());
        let mut twin_b = twin_a.clone();
        twin_b.id = crate::note::new_id();
        twin_b.modified += 5;
        a.push(twin_a);
        b.push(twin_b);
        let mut base = Manifest::new();
        sync(&mut a, &mut b, &mut base);
        assert_eq!(
            a.len(),
            5,
            "no duplicates: 2 phone + 1 pc + shared + one twin"
        );
        assert_eq!(a.iter().filter(|n| n.title == "Twin").count(), 1);
    }

    #[test]
    fn edits_deletes_and_conflicts() {
        let mut a = vec![note("One"), note("Two"), note("Three"), note("Four")];
        let mut b = Vec::new();
        let mut base = Manifest::new();
        sync(&mut a, &mut b, &mut base);
        assert_eq!(b.len(), 4);

        // Edit on B, delete on A, untouched elsewhere.
        let one = b.iter().position(|n| n.title == "One").unwrap();
        b[one].title = "One edited".into();
        b[one].modified += 10;
        let two = a.iter().find(|n| n.title == "Two").unwrap().id.clone();
        a.retain(|n| n.id != two);
        sync(&mut a, &mut b, &mut base);
        assert!(a.iter().any(|n| n.title == "One edited"));
        assert!(
            !b.iter().any(|n| n.id == two),
            "deletion propagates instead of resurrecting"
        );

        // Edit on A while B deletes: the edit wins.
        let three = a.iter().position(|n| n.title == "Three").unwrap();
        a[three].body = "kept".into();
        let id3 = a[three].id.clone();
        b.retain(|n| n.id != id3);
        sync(&mut a, &mut b, &mut base);
        assert!(b.iter().any(|n| n.id == id3 && n.body == "kept"));

        // Both change a password: newest wins, the other is kept in history.
        let i = a.iter().position(|n| n.title == "Four").unwrap();
        let j = b.iter().position(|n| n.title == "Four").unwrap();
        a[i].change_password("from-phone");
        a[i].modified = 100;
        b[j].change_password("from-pc");
        b[j].modified = 200;
        sync(&mut a, &mut b, &mut base);
        let four = a.iter().find(|n| n.title == "Four").unwrap();
        assert_eq!(four.field("password"), "from-pc");
        assert!(four.history.iter().any(|r| r.value == "from-phone"));
    }

    #[test]
    fn busy_records_are_left_alone() {
        let mut a = vec![note("Editing")];
        let b: Vec<Note> = Vec::new();
        let busy: HashSet<String> = [a[0].id.clone()].into();
        let p = plan(&manifest(&a), &manifest(&b), &Manifest::new(), &busy);
        assert!(p.is_noop());
        a.clear();
    }

    #[test]
    fn three_devices_propagate_deletes() {
        let mut phone = vec![note("X"), note("Y")];
        let mut pc = Vec::new();
        let mut laptop = Vec::new();
        let (mut phone_pc, mut phone_laptop) = (Manifest::new(), Manifest::new());
        sync(&mut phone, &mut pc, &mut phone_pc);
        sync(&mut phone, &mut laptop, &mut phone_laptop);
        let x = phone[0].id.clone();
        pc.retain(|n| n.id != x);
        sync(&mut phone, &mut pc, &mut phone_pc);
        sync(&mut phone, &mut laptop, &mut phone_laptop);
        assert!(laptop.iter().all(|n| n.id != x));
        assert_eq!(laptop.len(), 1);
    }
}
