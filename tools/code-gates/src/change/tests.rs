// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::Change;

fn change() -> Change {
    Change::read("abc".to_owned(), "plugins/air/a.kt\n", "plugins/air/new.rs\n")
}

#[test]
fn a_changed_and_an_untracked_file_are_in_the_change() {
    let change = change();
    assert!(change.has_file("plugins/air/a.kt"));
    assert!(change.has_file("plugins/air/new.rs"));
    assert!(!change.has_file("plugins/air/other.kt"));
}
