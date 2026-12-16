// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;

use crate::run;

#[test]
fn an_unknown_command_is_refused() {
    let mut errors = Vec::new();
    assert_eq!(run([OsString::from("unknown")], &mut errors), 1);
    assert!(String::from_utf8(errors).unwrap().contains("unknown command 'unknown'"));
}

#[test]
fn a_missing_command_is_refused() {
    let mut errors = Vec::new();
    assert_eq!(run(Vec::<OsString>::new(), &mut errors), 1);
    assert!(String::from_utf8(errors).unwrap().contains("usage: dist-installer"));
}
