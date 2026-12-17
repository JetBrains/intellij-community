// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;

use crate::{finish, run, value};

fn arguments(values: &[&str]) -> Vec<OsString> {
    values.iter().map(OsString::from).collect()
}

fn options(values: &[&str]) -> cli::Options {
    cli::parse(arguments(values)).unwrap()
}

/// A valued option with no value or an empty value must fail. An absent option means the default. So a bare
/// `--profile` would read the profile of the last build, which nobody asked for. An empty `--profile=` would name no
/// file.
#[test]
fn an_option_with_no_value_is_refused() {
    for (name, values, refused) in [
        ("a value follows", &["--profile=x"][..], false),
        ("no option at all", &[], false),
        ("the value in the next argument", &["--profile", "x"], true),
        ("a bare option", &["--profile"], true),
        ("an empty value", &["--profile="], true),
    ] {
        let result = value(&mut options(values), "--profile");
        assert_eq!(result.is_err(), refused, "{name}: {values:?} = {result:?}");
    }
}

#[test]
fn a_parsed_value_and_flag_are_read_back() {
    let mut parsed = options(&["--profile=x", "--help"]);
    assert_eq!(value(&mut parsed, "--profile").unwrap().as_deref(), Some("x"));
    assert_eq!(value(&mut parsed, "--out").unwrap(), None);
    assert!(parsed.flag("--help").unwrap());
    assert_eq!(finish(parsed, 0, "usage").unwrap(), Vec::<String>::new());
}

/// A misspelled option fails and the usage names the options that the command knows, because a `--nobuild` that means
/// nothing would cost a distribution build.
#[test]
fn an_unknown_option_is_refused_by_name() {
    let error = format!("{:#}", run("trace", arguments(&["--nobuild"])).unwrap_err());
    assert!(
        error.contains("unknown option: --nobuild") && error.contains("usage: dist trace"),
        "{error}"
    );
    run("trace", arguments(&["--help", "--help"])).unwrap_err();
    run("trace", arguments(&["--profile=a", "--profile=b"])).unwrap_err();
}

/// Each command refuses by name each option that no documented caller passes, before any Bazel call.
#[test]
fn the_options_that_no_caller_passes_are_refused_by_name() {
    for (command, values, option) in [
        ("snapshot", &["take", "//build:x", "out.json", "--no-build"][..], "--no-build"),
        ("trace", &["--no-build"], "--no-build"),
    ] {
        let error = format!("{:#}", run(command, arguments(values)).unwrap_err());
        assert!(
            error.contains(&format!("unknown option: {option}")),
            "{command} {values:?}: {error}"
        );
    }
}

#[test]
fn a_positional_argument_count_is_checked() {
    run("snapshot", arguments(&["diff", "only-one.json"])).unwrap_err();
    run("snapshot", arguments(&["take", "//build:x"])).unwrap_err();
    run("snapshot", arguments(&["inventory"])).unwrap_err();
    run("trace", arguments(&["stray"])).unwrap_err();
    run("unknown", arguments(&[])).unwrap_err();
}

#[test]
fn help_prints_and_succeeds() {
    for command in ["trace", "keys", "update-ide"] {
        assert_eq!(run(command, arguments(&["--help"])).unwrap(), 0, "{command}");
    }
}

#[test]
fn update_ide_refuses_invalid_products_flag() {
    let error = format!("{:#}", run("update-ide", arguments(&["--products="])).unwrap_err());
    assert!(error.contains("--products must not be empty"), "{error}");
    let error = format!(
        "{:#}",
        run("update-ide", arguments(&["--products=/nonexistent/products.json", "--last"])).unwrap_err()
    );
    assert!(error.contains("cannot read products config"), "{error}");
}
