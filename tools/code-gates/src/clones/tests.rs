// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Answer, Clone, Place};

#[test]
fn the_clones_of_an_answer_keep_every_place() {
    let json = r#"{"clones": [{"kind": "exact", "tokens": 68, "lines": 15, "instances": [
        {"path": "a/b.rs", "start_line": 3, "end_line": 9, "start_byte": 1, "end_byte": 2, "declaration": "f"},
        {"path": "a/c.rs", "start_line": 10, "end_line": 16},
        {"path": "a/d.rs", "start_line": 1, "end_line": 7}], "fingerprint": "f3"}],
        "total": {"clones": 1}, "complete": true, "quality": "exact", "note": "--match exact"}"#;
    let answer = Answer::read(json).expect("an answer");
    assert_eq!(answer.failure(), None);
    let clones = answer.clones();
    assert_eq!(
        clones,
        [Clone {
            places: vec![
                Place {
                    path: "a/b.rs".to_owned(),
                    start: 3,
                    end: 9,
                },
                Place {
                    path: "a/c.rs".to_owned(),
                    start: 10,
                    end: 16,
                },
                Place {
                    path: "a/d.rs".to_owned(),
                    start: 1,
                    end: 7,
                },
            ],
        }]
    );
    assert_eq!(clones[0].to_string(), "a/b.rs:3-9 ~ a/c.rs:10-16 ~ a/d.rs:1-7");
}

#[test]
fn an_answer_without_an_index_or_not_complete_fails() {
    let none = Answer::read(r#"{"available": false, "note": "no index"}"#).expect("an answer");
    assert_eq!(none.failure().as_deref(), Some("accio duplicates has no answer: no index"));
    let partial = Answer::read(r#"{"clones": [], "complete": false, "note": "cut"}"#).expect("an answer");
    assert_eq!(
        partial.failure().as_deref(),
        Some("The answer of accio duplicates is not complete: cut")
    );
}
