// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{base, git, holds};
use std::fs;

#[test]
fn a_change_holds_a_committed_an_edited_and_an_untracked_file() {
    let checkout = tempfile::tempdir().expect("a directory");
    let root = checkout.path();
    let write = |name: &str, text: &str| fs::write(root.join(name), text).expect("a file");
    let run = |args: &[&str]| git(root, args).expect("git");
    let commit = || {
        run(&["add", "."]);
        run(&[
            "-c",
            "user.name=a",
            "-c",
            "user.email=a@b",
            "-c",
            "commit.gpgsign=false",
            "commit",
            "-q",
            "-m",
            "a",
        ]);
    };
    run(&["init", "-q"]);
    for name in ["same", "edited", "committed"] {
        write(name, "1");
    }
    write(".gitignore", "ignored");
    commit();
    let start = base(root, Some("HEAD")).expect("a base");
    write("committed", "2");
    commit();
    write("edited", "2");
    write("untracked", "1");
    write("ignored", "1");

    let held = |name: &str| holds(root, &start, &root.join(name)).expect("an answer");

    assert!(held("committed"));
    assert!(held("edited"));
    assert!(held("untracked"));
    assert!(!held("same"));
    assert!(!held("ignored"));
}
