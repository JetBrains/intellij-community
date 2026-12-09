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
    assert!(facts.unused_languages.is_empty(), "every language by default");
    assert!(facts.index.closure.is_empty(), "the index of the whole checkout by default");
}

#[test]
fn every_key_is_read() {
    let facts = Facts::parse(
        r#"{"guide": "a", "unusedGuide": "b", "unusedScopes": ["../x", "!**/gen/**"], "unusedLanguages": ["kotlin", "rust"],
            "checkGuide": "c", "index": {"closure": "plugins/air/"}}"#,
    )
    .expect("facts");
    assert_eq!(
        facts,
        Facts {
            guide: "a".to_owned(),
            unused_guide: "b".to_owned(),
            unused_scopes: vec!["../x".to_owned(), "!**/gen/**".to_owned()],
            unused_languages: vec!["kotlin".to_owned(), "rust".to_owned()],
            check_guide: "c".to_owned(),
            index: IndexFacts {
                closure: "plugins/air/".to_owned(),
            },
        }
    );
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
