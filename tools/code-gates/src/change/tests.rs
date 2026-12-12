// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Change, new_range};

const DIFF: &str = "\
diff --git plugins/air/a.kt plugins/air/a.kt
index 1111111..2222222 100644
--- plugins/air/a.kt
+++ plugins/air/a.kt
@@ -3,0 +4,2 @@ fun a() {
+  val b = 1
+  val c = 2
@@ -20 +22 @@ fun d() {
-  old()
+  new()
@@ -40,3 +41,0 @@ fun e() {
-  gone()
diff --git plugins/air/gone.kt plugins/air/gone.kt
deleted file mode 100644
--- plugins/air/gone.kt
+++ /dev/null
@@ -1,9 +0,0 @@
-fun gone() {}
";

fn change() -> Change {
    Change::read("abc".to_owned(), DIFF, "plugins/air/new.rs\n")
}

#[test]
fn a_hunk_header_names_its_added_lines() {
    assert_eq!(new_range("-3,0 +4,2 @@ fun a() {"), Some((4, 5)));
    assert_eq!(new_range("-20 +22 @@"), Some((22, 22)));
    assert_eq!(new_range("-40,3 +41,0 @@"), None);
}

#[test]
fn a_place_is_in_the_change_when_an_added_line_is_in_it() {
    let change = change();
    assert!(change.touches("plugins/air/a.kt", 1, 4));
    assert!(change.touches("plugins/air/a.kt", 5, 9));
    assert!(change.touches("plugins/air/a.kt", 22, 22));
    assert!(!change.touches("plugins/air/a.kt", 6, 21));
    assert!(!change.touches("plugins/air/a.kt", 38, 45), "a deletion makes no clone");
    assert!(!change.touches("plugins/air/other.kt", 1, 100));
}

#[test]
fn each_line_of_an_untracked_file_is_in_the_change() {
    let change = change();
    assert!(change.touches("plugins/air/new.rs", 500, 510));
    assert!(change.has_file("plugins/air/new.rs"));
}

#[test]
fn a_deleted_file_is_not_in_the_change() {
    let change = change();
    assert!(!change.has_file("plugins/air/gone.kt"));
    assert!(change.has_file("plugins/air/a.kt"));
}
