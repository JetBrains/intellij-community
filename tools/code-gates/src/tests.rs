// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Case, junit_report, root_of, suite_name, xml_text};
use crate::unused::CLASS;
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
            name: "a.kt function unusedHelper".to_owned(),
            failure: Some("a.kt:3: Nothing uses it.\nDelete it.".to_owned()),
        },
        Case {
            name: "answer_is_complete".to_owned(),
            failure: None,
        },
    ];
    let expected = r#"<?xml version="1.0" encoding="UTF-8"?>
<testsuites tests="2" failures="1">
  <testsuite name="//plugins/air:air-unused-code_test" tests="2" failures="1">
    <testcase classname="unused_code" name="a.kt function unusedHelper">
      <failure message="a.kt:3: Nothing uses it.">a.kt:3: Nothing uses it.
Delete it.</failure>
    </testcase>
    <testcase classname="unused_code" name="answer_is_complete"/>
  </testsuite>
</testsuites>
"#;
    assert_eq!(junit_report("//plugins/air:air-unused-code_test", CLASS, &cases), expected);
}

/// The suite is the label of the target, as a Rust test names it, or the class when Bazel names no target.
#[test]
fn the_suite_is_the_label_of_the_target() {
    assert_eq!(
        suite_name(Some("//plugins/air:air-unused-code_test".to_owned()), CLASS),
        "//plugins/air:air-unused-code_test"
    );
    assert_eq!(suite_name(None, CLASS), CLASS);
    assert_eq!(suite_name(Some(String::new()), CLASS), CLASS);
}

#[test]
fn xml_text_escapes_markup_and_drops_control_characters() {
    assert_eq!(xml_text("a<b>&\"c'\u{1b}[0m\td"), "a&lt;b&gt;&amp;&quot;c&apos;[0m\td");
}
