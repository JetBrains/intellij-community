// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Facts, IndexFacts};

#[test]
fn a_missing_key_takes_its_default() {
    let facts = Facts::parse(r#"{"guide": "See the guide."}"#).expect("facts");
    assert_eq!(
        facts,
        Facts {
            guide: "See the guide.".to_owned(),
            ..Facts::default()
        }
    );
    assert_eq!(facts.unused_scopes, vec![".".to_owned()]);
    assert_eq!(facts.duplicate_scopes, vec![".".to_owned()]);
    assert_eq!(facts.check_scopes, vec![".".to_owned()]);
    assert!(facts.unused_languages.is_empty(), "every language by default");
    assert!(facts.index.closure.is_empty(), "the index of the whole checkout by default");
}

#[test]
fn every_key_is_read() {
    let facts = Facts::parse(
        r#"{"guide": "a", "duplicateScopes": [".", "!**/gen/**"], "duplicateLanguages": ["kotlin"], "unusedGuide": "b", "unusedScopes": ["../x", "!**/gen/**"], "unusedLanguages": ["kotlin", "rust"],
            "checkScopes": [".", "../y"], "checkLanguages": ["java", "rust"], "index": {"closure": "plugins/air/"}}"#,
    )
    .expect("facts");
    assert_eq!(
        facts,
        Facts {
            guide: "a".to_owned(),
            duplicate_scopes: vec![".".to_owned(), "!**/gen/**".to_owned()],
            duplicate_languages: vec!["kotlin".to_owned()],
            duplicate_renamed: None,
            unused_guide: "b".to_owned(),
            unused_scopes: vec!["../x".to_owned(), "!**/gen/**".to_owned()],
            unused_languages: vec!["kotlin".to_owned(), "rust".to_owned()],
            check_scopes: vec![".".to_owned(), "../y".to_owned()],
            check_languages: vec!["java".to_owned(), "rust".to_owned()],
            index: IndexFacts {
                closure: "plugins/air/".to_owned(),
            },
        }
    );
}

#[test]
fn the_gate_names_the_languages_of_each_query_of_a_closure() {
    let facts = Facts::parse(
        r#"{"duplicateLanguages": ["kotlin", "tsx"], "unusedLanguages": ["kotlin", "java", "rust"], "checkLanguages": ["java", "rust"],
            "index": {"closure": "plugins/air/"}}"#,
    )
    .expect("facts");
    assert_eq!(facts.index_gate(), "check:java,rust duplicates:kotlin,tsx unused:kotlin,java,rust");
    assert_eq!(facts.duplicates_gate(), "duplicates:kotlin,tsx");
}

#[test]
fn a_query_without_languages_reads_every_language() {
    let facts = Facts::parse(r#"{"index": {"closure": "plugins/air/"}}"#).expect("facts");
    assert_eq!(facts.index_gate(), "check duplicates unused");
}

#[test]
fn the_index_of_the_whole_checkout_has_no_gate() {
    let facts = Facts::parse(r#"{"unusedLanguages": ["kotlin"], "checkLanguages": ["rust"]}"#).expect("facts");
    assert_eq!(facts.index_gate(), "");
}

#[test]
fn an_unknown_key_is_an_error() {
    let error = Facts::parse(r#"{"guid": "a"}"#).expect_err("a typo");
    assert!(error.to_string().starts_with("unknown field `guid`"), "{error}");
}

#[test]
fn an_unknown_key_of_the_index_is_an_error() {
    let error = Facts::parse(r#"{"index": {"closures": "a/"}}"#).expect_err("a typo");
    assert!(error.to_string().starts_with("unknown field `closures`"), "{error}");
}

#[test]
fn a_system_without_the_renamed_scan_has_none_and_a_scan_states_its_languages_and_its_threshold() {
    assert_eq!(Facts::parse("{}").expect("facts").duplicate_renamed, None);
    for wrong in [r#"{"languages": ["rust"]}"#, r#"{"minTokens": 80}"#] {
        assert!(Facts::parse(&format!(r#"{{"duplicateRenamed": {wrong}}}"#)).is_err(), "{wrong}");
    }
}
