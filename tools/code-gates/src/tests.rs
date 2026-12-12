// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{CLASS, Case, clone_message, junit_report, root_of, suite_name, xml_text};
use crate::change::Change;
use crate::clones::{Clone, Place};
use std::path::{Path, PathBuf};

/// The cases as (name, failure) pairs, which a test of a check compares whole.
pub(crate) fn pairs(cases: Vec<Case>) -> Vec<(String, Option<String>)> {
    cases.into_iter().map(|case| (case.name, case.failure)).collect()
}

pub(crate) fn passed(name: &str) -> (String, Option<String>) {
    (name.to_owned(), None)
}

pub(crate) fn failed(name: &str, failure: &str) -> (String, Option<String>) {
    (name.to_owned(), Some(failure.to_owned()))
}

#[test]
fn the_root_is_the_resolved_path_without_the_repository_path() {
    let root = root_of(Path::new("/c/idea/plugins/air/code-gates.json"), "plugins/air/code-gates.json").expect("a root");
    assert_eq!(root, PathBuf::from("/c/idea"));
    let error = root_of(Path::new("/c/idea/other/code-gates.json"), "plugins/air/code-gates.json").expect_err("no suffix");
    assert_eq!(
        error.to_string(),
        "/c/idea/other/code-gates.json does not end with plugins/air/code-gates.json"
    );
}

#[test]
fn the_report_holds_the_cases_under_one_class_in_the_suite_of_the_label() {
    let cases = [
        Case {
            name: "no_copy_paste_clone".to_owned(),
            failure: Some("accio found 1 copy-paste clones.\na.rs:1-5 ~ b.rs:2-6".to_owned()),
        },
        Case {
            name: "every_clone_marker_states_its_reason_and_ends".to_owned(),
            failure: None,
        },
    ];
    let expected = r#"<?xml version="1.0" encoding="UTF-8"?>
<testsuites tests="2" failures="1">
  <testsuite name="//plugins/air:air-duplicate-code_test" tests="2" failures="1">
    <testcase classname="copy_paste" name="no_copy_paste_clone">
      <failure message="accio found 1 copy-paste clones.">accio found 1 copy-paste clones.
a.rs:1-5 ~ b.rs:2-6</failure>
    </testcase>
    <testcase classname="copy_paste" name="every_clone_marker_states_its_reason_and_ends"/>
  </testsuite>
</testsuites>
"#;
    assert_eq!(junit_report("//plugins/air:air-duplicate-code_test", CLASS, &cases), expected);
}

/// The suite is the label of the target, as a Rust test names it, or the class when Bazel names no target.
#[test]
fn the_suite_is_the_label_of_the_target() {
    assert_eq!(
        suite_name(Some("//plugins/air:air-code-rules_test".to_owned()), "code_rules"),
        "//plugins/air:air-code-rules_test"
    );
    assert_eq!(suite_name(None, "code_rules"), "code_rules");
    assert_eq!(suite_name(Some(String::new()), "code_rules"), "code_rules");
}

#[test]
fn xml_text_escapes_markup_and_drops_control_characters() {
    assert_eq!(xml_text("a<b>&\"c'\u{1b}[0m\td"), "a&lt;b&gt;&amp;&quot;c&apos;[0m\td");
}

fn clone(first: (&str, u32, u32), second: (&str, u32, u32)) -> Clone {
    let place = |(path, start, end): (&str, u32, u32)| Place {
        path: path.to_owned(),
        start,
        end,
    };
    Clone {
        places: vec![place(first), place(second)],
    }
}

fn clones() -> Vec<Clone> {
    vec![clone(("a.kt", 1, 9), ("b.kt", 20, 28)), clone(("c.kt", 1, 9), ("a.kt", 40, 48))]
}

#[test]
fn without_a_change_each_clone_fails_the_check() {
    assert_eq!(
        clone_message(clones(), None, "See the guide.").as_deref(),
        Some(
            "accio found 2 copy-paste clones. Remove each one by an extraction. See the guide.\na.kt:1-9 ~ b.kt:20-28\nc.kt:1-9 ~ a.kt:40-48"
        )
    );
}

#[test]
fn with_a_change_only_a_clone_with_a_changed_line_fails_the_check() {
    let diff = "+++ a.kt\n@@ -44 +44 @@\n+x\n";
    let change = Change::read("abc".to_owned(), diff, "");
    assert_eq!(
        clone_message(clones(), Some(&change), "").as_deref(),
        Some(
            "accio found 1 copy-paste clones with a line of the change since abc. Remove each one by an extraction.\n\
             c.kt:1-9 ~ a.kt:40-48\n1 more clones have no line of the change. The check without --changed lists them."
        )
    );
    let elsewhere = Change::read("abc".to_owned(), "+++ d.kt\n@@ -1 +1 @@\n+x\n", "");
    assert_eq!(clone_message(clones(), Some(&elsewhere), ""), None);
}
