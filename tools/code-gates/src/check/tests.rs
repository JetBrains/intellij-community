// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{ANSWER_CASE as CASE, CLASS, LIMIT, cases_of};
use crate::tests::{failed, pairs, passed};
const GUIDE: &str = "See the guide.";
const RULES: &str = "plugins/air/code-rules.toml";

fn cases(json: &str) -> Vec<(String, Option<String>)> {
    pairs(cases_of(json, GUIDE, RULES).cases)
}

/// An answer of a full index: the fields of the object `fields` replace those of a passed check with no site.
fn answer(fields: &str) -> String {
    let defaults = r#"{"passed": true, "violations": 0, "undecided": 0, "exempted": 0, "files": 3, "kept": 0, "rules": [
        {"id": "json-macro", "matcher": "macro", "message": "build a struct with serde derives", "violations": 0, "undecided": 0, "exempted": 0, "files": 3, "unread": 0},
        {"id": "value-get", "matcher": "call", "message": "read a field of a struct", "violations": 0, "undecided": 0, "exempted": 0, "files": 3, "unread": 0}
    ], "hits": [], "undecided_hits": [], "marker_faults": [], "complete": true, "quality": "structural",
    "coverage": {"project": "ready", "libraries": "loaded"}}"#;
    let mut json: serde_json::Map<String, serde_json::Value> = serde_json::from_str(defaults).expect("the defaults");
    let replaced: serde_json::Map<String, serde_json::Value> = serde_json::from_str(&format!("{{{fields}}}")).expect("the fields");
    json.extend(replaced);
    serde_json::Value::Object(json).to_string()
}

#[test]
fn a_passed_check_on_a_full_index_passes_its_one_case() {
    let checked = cases_of(&answer(""), GUIDE, RULES);
    assert!(checked.undecided.is_none());
    assert_eq!(pairs(checked.cases), [passed(CASE)]);
}

#[test]
fn each_file_and_rule_with_violations_is_one_failed_case_named_without_a_line() {
    let json = answer(
        r#""passed": false, "violations": 3, "hits": [
        {"rule": "json-macro", "file": "plugins/air/native/a/src/x.rs", "line": 12, "column": 4, "what": "json!", "decided": "syntax"},
        {"rule": "json-macro", "file": "plugins/air/native/a/src/x.rs", "line": 40, "column": 8, "what": "json!", "decided": "syntax"},
        {"rule": "value-get", "file": "plugins/air/native/a/src/x.rs", "line": 7, "column": 2, "what": "serde_json::Value::get", "decided": "typed"}
    ]"#,
    );
    assert_eq!(
        cases(&json),
        [
            passed(CASE),
            failed(
                "plugins/air/native/a/src/x.rs json-macro",
                "The rule json-macro says: build a struct with serde derives. See the guide.\n\
                 plugins/air/native/a/src/x.rs:12: json!\n\
                 plugins/air/native/a/src/x.rs:40: json!"
            ),
            failed(
                "plugins/air/native/a/src/x.rs value-get",
                "The rule value-get says: read a field of a struct. See the guide.\n\
                 plugins/air/native/a/src/x.rs:7: serde_json::Value::get"
            ),
        ]
    );
}

#[test]
fn each_file_with_marker_faults_is_one_failed_case() {
    let json = answer(
        r#""passed": false, "marker_faults": [
        {"file": "plugins/air/native/a/src/y.rs", "line": 3, "rules": ["json-macro"], "why": "keeps out no hit"},
        {"file": "plugins/air/native/a/src/y.rs", "line": 9, "rules": [], "why": "names no rule"}
    ]"#,
    );
    assert_eq!(
        cases(&json),
        [
            passed(CASE),
            failed(
                "plugins/air/native/a/src/y.rs marker-fault",
                "A marker `accio: allow(rule-id) reason` must keep out a hit, name a rule of the file and state a reason. \
                 See the guide.\n\
                 plugins/air/native/a/src/y.rs:3: keeps out no hit (json-macro)\n\
                 plugins/air/native/a/src/y.rs:9: names no rule ()"
            ),
        ]
    );
}

#[test]
fn an_index_without_full_coverage_fails_the_case_of_the_answer() {
    let json = answer(r#""coverage": {"project": "partial", "libraries": "building"}"#);
    assert_eq!(
        cases(&json),
        [failed(
            CASE,
            "The project index of accio is partial, not ready, so accio checked only a part of the files.\n\
             The libraries of the accio index are building, not loaded, so a call into a library is an undecided site, not a \
             violation."
        )]
    );
    assert_eq!(
        cases(&answer(r#""coverage": null"#)),
        [failed(CASE, "The answer of accio check states no coverage of its index.")]
    );
}

#[test]
fn an_answer_that_is_not_complete_fails_unless_the_limit_cut_it() {
    assert_eq!(
        cases(&answer(
            r#""complete": false, "note": "the matchers of some rules cannot read some files""#
        )),
        [failed(
            CASE,
            "The answer of accio check is not complete: the matchers of some rules cannot read some files"
        )]
    );
    let cut = answer(&format!(r#""complete": false, "undecided": {}"#, LIMIT + 1));
    assert_eq!(cases_of(&cut, GUIDE, RULES).cases[0].failure, None);
}

#[test]
fn an_answer_without_an_index_or_without_json_fails_the_case_of_the_answer() {
    assert_eq!(
        cases(r#"{"available": false, "note": "no index of this checkout"}"#),
        [failed(CASE, "accio check has no answer: no index of this checkout")]
    );
    let [(name, failure)]: [(String, Option<String>); 1] = cases("Error: no rules file").try_into().expect("one case");
    assert_eq!(name, CASE);
    let failure = failure.expect("a failure");
    assert!(failure.starts_with("accio check printed no answer ("), "{failure}");
    assert!(failure.ends_with("):\nError: no rules file"), "{failure}");
}

#[test]
fn a_failed_check_that_lists_nothing_fails_the_case_of_the_answer() {
    assert_eq!(
        cases(&answer(r#""passed": false, "note": "a note""#)),
        [failed(
            CASE,
            "accio check failed and lists no violation, no marker fault and no rule fault: a note"
        )]
    );
}

#[test]
fn each_rule_fault_is_one_failed_case_named_by_the_rule() {
    let json = answer(
        r#""passed": false, "rule_faults": [
        {"rule": "shell-action", "why": "the rule reads no file: its scope `build` holds no file of a language it reads"}
    ]"#,
    );
    assert_eq!(
        cases(&json),
        [
            passed(CASE),
            failed(
                "shell-action rule-fault",
                "The rule shell-action of plugins/air/code-rules.toml: the rule reads no file: its scope `build` holds no file of a \
                 language it reads"
            ),
        ]
    );
}

#[test]
fn the_undecided_sites_are_counted_per_rule_and_fail_no_case() {
    let json = r#"{"passed": true, "undecided": 7, "rules": [
        {"id": "json-macro", "message": "m", "undecided": 0},
        {"id": "value-get", "message": "m", "undecided": 5},
        {"id": "mutex-lock", "message": "m", "undecided": 2}
    ], "complete": true, "coverage": {"project": "ready", "libraries": "loaded"}}"#;
    let checked = cases_of(json, GUIDE, RULES);
    assert_eq!(
        checked.undecided.as_deref(),
        Some("accio check did not decide 7 sites, and they fail no case: value-get 5, mutex-lock 2")
    );
    assert!(checked.cases.iter().all(|case| case.failure.is_none()));
}

/// The answer of exit code 5: no violation, but no verdict, because the index lacks the library tier of a build.
#[test]
fn an_answer_without_a_verdict_names_each_library_tier_that_the_index_lacks() {
    let json = answer(
        r#""passed": false, "complete": false,
        "note": "incomplete, no verdict (exit code 5): a typed rule's site that leads into a missing library is undecided",
        "coverage": {"project": "ready", "libraries": "partial", "missing": [
            {"lang": "rust", "build": "", "stdlib": true, "libraries": 1, "named": ["itoa-1.0.15"]},
            {"lang": "rust", "build": "plugins/air/native", "libraries": 3, "named": ["a-1.0", "b-2.0"]}
        ]}"#,
    );
    assert_eq!(
        cases(&json),
        [failed(
            CASE,
            "The answer of accio check is not complete: incomplete, no verdict (exit code 5): a typed rule's site that leads \
             into a missing library is undecided\n\
             The libraries of the accio index are partial, not loaded, so a call into a library is an undecided site, not a \
             violation.\n\
             The accio index lacks the library tier of rust of the checkout root: the standard library and 1 library \
             (itoa-1.0.15); rust of plugins/air/native: 3 libraries (a-1.0, b-2.0)."
        )]
    );
}

/// The class and the case of the answer have the form of a Rust test.
#[test]
fn the_class_and_the_case_of_the_answer_are_snake_case() {
    assert_eq!(CLASS, "code_rules");
    assert_eq!(CASE, "answer_is_complete");
}
