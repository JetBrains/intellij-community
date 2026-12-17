// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of `update-ide --last`: the saved choice without a question.

use super::*;

#[test]
fn the_saved_choice_updates_the_home_and_starts_it_without_a_question() {
    let temporary = TempDir::new();
    let (base, home) = make_product_home(temporary.path(), "Alt", "alt", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "all");
    let before = read_text(saved_file(temporary.path()));
    let host = FakeHost::default();
    let run = run_last(temporary.path(), &host).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert_eq!(run.installs.len(), 1);
    let options = &run.installs[0];
    assert_eq!(options.home, home);
    assert_eq!(options.product.as_deref(), Some("alt"));
    assert!(options.all_plugins);
    assert!(options.installed_plugins);
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
    assert_eq!(*host.launches.borrow(), [base]);
    assert_eq!(read_text(saved_file(temporary.path())), before);
    assert!(!run.output.contains('?'), "{}", run.output);
}

#[test]
fn the_saved_plugins_none_builds_no_plugin() {
    let temporary = TempDir::new();
    let (_, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let run = run_last(temporary.path(), &FakeHost::default()).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    let options = &run.installs[0];
    assert_eq!(options.product.as_deref(), Some("idea"));
    assert!(!options.all_plugins);
    assert!(!options.installed_plugins);
}

#[test]
fn an_absent_saved_home_takes_its_product_from_the_saved_homes() {
    let temporary = TempDir::new();
    let (base, home) = locate(temporary.path(), "Alt");
    let saved = SavedChoice {
        version: 2,
        home: home.clone(),
        plugins: Plugins::Installed,
        homes: BTreeMap::from([("alt".to_owned(), home)]),
    };
    write_file(saved_file(temporary.path()), serde_json::to_string(&saved).unwrap());
    let host = FakeHost::default();
    let run = run_last(temporary.path(), &host).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert_eq!(run.installs[0].product.as_deref(), Some("alt"));
    assert_eq!(*host.launches.borrow(), [base]);
}

#[test]
fn no_saved_choice_or_an_absent_home_of_an_unknown_product_is_an_error() {
    let temporary = TempDir::new();
    require_error(run_last(temporary.path(), &FakeHost::default()), "holds no saved choice");
    let (_, home) = locate(temporary.path(), "Absent");
    write_saved(temporary.path(), &home, "all");
    require_error(run_last(temporary.path(), &FakeHost::default()), "does not exist");
}
