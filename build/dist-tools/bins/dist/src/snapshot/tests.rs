// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
#[cfg(unix)]
use std::fs;

use testkit::{TempDir, write_file};
#[cfg(unix)]
use testkit::{read_bytes, testdata};

use crate::snapshot::{
    EntryType, SNAPSHOT_VERSION, Snapshot, SnapshotEntry, diff_entries, lossy_text, read_snapshot, snapshot_diff, to_json, write_snapshot,
};

fn file_entry(sha256: &str) -> SnapshotEntry {
    SnapshotEntry {
        entry_type: EntryType::File,
        size: 1,
        sha256: sha256.to_owned(),
        ..SnapshotEntry::default()
    }
}

fn entries(values: &[(&str, SnapshotEntry)]) -> BTreeMap<String, SnapshotEntry> {
    values.iter().map(|(name, entry)| ((*name).to_owned(), entry.clone())).collect()
}

#[test]
fn diff_entries_buckets() {
    let before = entries(&[
        ("lib/a.jar", file_entry("1")),
        ("lib/b.jar", file_entry("2")),
        ("bin/idea", file_entry("3")),
    ]);
    let after = entries(&[
        ("lib/a.jar", file_entry("1")),
        ("lib/b.jar", file_entry("changed")),
        ("lib/c.jar", file_entry("4")),
    ]);
    let difference = diff_entries(&before, &after);
    assert_eq!(difference.added, ["lib/c.jar"]);
    assert_eq!(difference.removed, ["bin/idea"]);
    assert_eq!(difference.changed, ["lib/b.jar"]);
}

/// A snapshot is written on one side of a change and read on the other, so the file shape is the contract. The earlier
/// writer added a `files` map and the `mode` of each entry. The reader ignores both, so a baseline of that writer still
/// compares with a snapshot of this one.
#[test]
fn a_snapshot_of_the_earlier_writer_reads_as_the_current_form() {
    let earlier = r#"{
  "target": "//build:idea_air_dist",
  "files": {
    "lib/app.jar": "abc"
  },
  "sidecars": {
    "fingerprint": "deadbeef",
    "ide_config": "{}"
  },
  "version": 2,
  "entries": {
    "lib": {
      "type": "directory",
      "mode": 365
    },
    "lib/app.jar": {
      "type": "file",
      "mode": 365,
      "size": 3,
      "sha256": "abc"
    }
  }
}
"#;
    let current = r#"{
  "target": "//build:idea_air_dist",
  "sidecars": {
    "fingerprint": "deadbeef",
    "ide_config": "{}"
  },
  "version": 2,
  "entries": {
    "lib": {
      "type": "directory"
    },
    "lib/app.jar": {
      "type": "file",
      "size": 3,
      "sha256": "abc"
    }
  }
}
"#;
    let directory = TempDir::new();
    let files = [directory.path().join("before.json"), directory.path().join("after.json")];
    write_file(&files[0], earlier);
    write_file(&files[1], current);
    let snapshot = read_snapshot(&files[0]).unwrap();
    assert_eq!(snapshot, read_snapshot(&files[1]).unwrap());
    assert_eq!(String::from_utf8(to_json(&snapshot).unwrap()).unwrap(), current);
    assert_eq!(snapshot_diff(&files[0], &files[1]).unwrap(), 0);
}

/// A snapshot of another version fails, and the message names the version.
#[test]
fn a_snapshot_of_another_version_is_refused() {
    let directory = TempDir::new();
    let file = directory.path().join("old.json");
    write_file(&file, r#"{"target":"t","sidecars":{},"version":1,"entries":{}}"#);
    let error = format!("{:#}", read_snapshot(&file).unwrap_err());
    assert!(error.contains("a snapshot of version 1"), "{error}");
}

/// `testdata/snapshot-v2.json` is a committed snapshot of the tree that [`write_fixture_tree`] builds. The tool must
/// read that file, write the same bytes, and record the same inventory for the same tree.
#[cfg(unix)]
#[test]
fn a_version_two_snapshot_round_trips_and_matches_the_inventory() {
    let fixture = read_bytes(testdata("snapshot-v2.json"));
    let snapshot = read_snapshot(&testdata("snapshot-v2.json")).unwrap();
    assert_eq!(snapshot.version, SNAPSHOT_VERSION);
    assert_eq!(
        to_json(&snapshot).unwrap(),
        fixture,
        "the re-encoded snapshot differs from the fixture bytes"
    );

    let directory = TempDir::new();
    let root = directory.path().join("tree.dist");
    write_fixture_tree(&root);
    assert_eq!(crate::snapshot::inventory_tree(&root).unwrap(), snapshot.entries);
}

/// The tree of `testdata/snapshot-v2.json`: a file, an executable, an empty file, an empty directory, a nested file, a
/// file link and a directory link.
#[cfg(unix)]
pub(crate) fn write_fixture_tree(root: &std::path::Path) {
    use std::os::unix::fs::symlink;

    write_file(root.join("lib/app.jar"), "application bytes");
    write_file(root.join("bin/idea.sh"), "#!/bin/sh\nexit 0\n");
    write_file(root.join("lib/empty.txt"), "");
    fs::create_dir_all(root.join("plugins/empty")).unwrap();
    write_file(root.join("plugins/p/lib/p.jar"), "plugin bytes");
    symlink("app.jar", root.join("lib/linked.jar")).unwrap();
    symlink("plugins/p", root.join("p-link")).unwrap();
}

#[cfg(unix)]
#[test]
fn snapshot_inventory_records_directories_and_links() {
    use std::os::unix::fs::symlink;

    let directory = TempDir::new();
    let root = directory.path();
    write_file(root.join("file"), "bytes");
    fs::create_dir(root.join("empty")).unwrap();
    for (name, target) in [
        ("linked", "file"),
        ("directory-link", "empty"),
        ("broken", "absent"),
        ("cycle", "cycle"),
    ] {
        symlink(target, root.join(name)).unwrap();
    }
    let inventory = crate::snapshot::inventory_tree(root).unwrap();
    assert_eq!(inventory.len(), 6, "{inventory:?}");
    assert_eq!(inventory["empty"].entry_type, EntryType::Directory);
    let file = &inventory["file"];
    assert_eq!((file.entry_type, file.size, file.sha256.len()), (EntryType::File, 5, 64));
    for name in ["linked", "directory-link", "broken", "cycle"] {
        let entry = &inventory[name];
        assert!(
            entry.entry_type == EntryType::Symlink && !entry.link_target.is_empty(),
            "followed or lost link {name}: {entry:?}"
        );
    }
}

#[test]
fn snapshot_diff_detects_metadata_only_changes() {
    for field in ["type", "link", "size", "bytes"] {
        let mut before = SnapshotEntry {
            entry_type: EntryType::File,
            size: 5,
            sha256: "same".to_owned(),
            ..SnapshotEntry::default()
        };
        let mut after = before.clone();
        match field {
            "type" => after.entry_type = EntryType::Symlink,
            "link" => {
                before = SnapshotEntry {
                    entry_type: EntryType::Symlink,
                    link_target: "lib".to_owned(),
                    ..SnapshotEntry::default()
                };
                after = SnapshotEntry {
                    link_target: "./lib".to_owned(),
                    ..before.clone()
                };
            }
            "size" => after.size += 1,
            _ => after.sha256 = "different".to_owned(),
        }
        let difference = diff_entries(&entries(&[("entry", before)]), &entries(&[("entry", after)]));
        assert_eq!(difference.changed, ["entry"], "lost {field} change");
    }
}

#[test]
fn snapshot_diff_requires_complete_inventories_and_checks_sidecars() {
    for name in [
        "identical",
        "legacy",
        "missing inventory",
        "fingerprint",
        "config",
        "missing sidecar",
        "mac binaries",
        "mac binaries before the list",
    ] {
        let directory = TempDir::new();
        let snapshot = |target: &str| Snapshot {
            version: SNAPSHOT_VERSION,
            target: target.to_owned(),
            entries: entries(&[(
                "empty",
                SnapshotEntry {
                    entry_type: EntryType::Directory,
                    ..SnapshotEntry::default()
                },
            )]),
            sidecars: BTreeMap::from([
                ("fingerprint".to_owned(), "hash".to_owned()),
                ("ide_config".to_owned(), "{}".to_owned()),
                ("mac_binaries".to_owned(), r#"{"version": 1, "files": []}"#.to_owned()),
            ]),
        };
        let mut before = snapshot("before");
        let mut after = snapshot("after");
        match name {
            "legacy" => {
                before.version = 0;
                before.entries.clear();
            }
            "missing inventory" => after.entries.clear(),
            "fingerprint" => {
                after.sidecars.insert("fingerprint".to_owned(), "changed".to_owned());
            }
            "config" => after.sidecars.get_mut("ide_config").unwrap().push('\n'),
            "missing sidecar" => {
                after.sidecars.remove("ide_config");
            }
            "mac binaries" => {
                after.sidecars.insert("mac_binaries".to_owned(), "changed".to_owned());
            }
            // A snapshot of a tree without the list can still be compared, and the new sidecar is a change.
            "mac binaries before the list" => {
                before.sidecars.remove("mac_binaries");
            }
            _ => {}
        }
        let files = [directory.path().join("before.json"), directory.path().join("after.json")];
        for (file, snapshot) in files.iter().zip([&before, &after]) {
            write_file(file, serde_json::to_vec(snapshot).unwrap());
        }
        let result = snapshot_diff(&files[0], &files[1]);
        if name == "identical" {
            assert_eq!(result.unwrap(), 0, "matching snapshots");
        } else {
            assert!(!matches!(result, Ok(0)), "{name}: accepted incomplete or differing snapshots");
        }
    }
}

/// The text of a sidecar has one U+FFFD for each invalid byte: two for the truncated sequence `e2 82`, and one for
/// `ff`. Another count would make a diff against an older snapshot report a change that is not there.
#[test]
fn an_invalid_sidecar_byte_reads_as_one_replacement_character() {
    assert_eq!(lossy_text(b"k=<v>\n\xe2\x82\n\xff"), "k=<v>\n\u{FFFD}\u{FFFD}\n\u{FFFD}");
    assert_eq!(lossy_text("caf\u{e9}".as_bytes()), "caf\u{e9}");
}

#[test]
fn a_snapshot_goes_into_a_directory_that_does_not_exist_yet() {
    let directory = TempDir::new();
    let out = directory.path().join("dist-snapshots/nested/before.json");
    let snapshot = Snapshot {
        target: "//build:example_dist".to_owned(),
        version: SNAPSHOT_VERSION,
        entries: entries(&[("bin/idea.sh", file_entry("a"))]),
        ..Snapshot::default()
    };

    write_snapshot(&out, &snapshot).unwrap();

    assert_eq!(read_snapshot(&out).unwrap(), snapshot);
}
