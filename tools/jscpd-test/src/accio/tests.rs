// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

#[cfg(unix)]
use super::Accio;
use super::IndexSource;
#[cfg(unix)]
use std::fs;
#[cfg(unix)]
use std::path::Path;

/// A wrapper that logs each call to `calls.log` of the checkout. `accio index` creates the index, a marker file. A
/// query answers `{"answer": 1}` with the index, and the answer of accio without an index otherwise, with exit code 3.
/// A query with the argument `broken` fails with exit code 1.
#[cfg(unix)]
const FAKE_WRAPPER: &str = r#"echo "$* NO_BUILD=${ACCIO_NO_BUILD-} CLOSURE=${ACCIO_CLOSURE-}" >> calls.log
case "$1" in
  index) touch indexed; exit 0 ;;
  broken) echo 'Error: broken' >&2; exit 1 ;;
esac
if [ -f indexed ]; then echo '{"answer": 1}'; exit 0; fi
echo '{"available": false, "note": "no index of this repository", "state": "none"}'
exit 3
"#;

#[cfg(unix)]
const NO_INDEX_ANSWER: &str = "{\"available\": false, \"note\": \"no index of this repository\", \"state\": \"none\"}\n";

#[cfg(unix)]
fn accio(root: &Path, index: IndexSource) -> Accio {
    let wrapper = root.join("accio.cmd");
    fs::write(&wrapper, FAKE_WRAPPER).expect("the wrapper");
    Accio {
        index,
        closure: "plugins/air/".to_owned(),
        ..Accio::shared(&wrapper, root)
    }
}

#[cfg(unix)]
fn calls(root: &Path) -> Vec<String> {
    fs::read_to_string(root.join("calls.log"))
        .expect("the calls")
        .lines()
        .map(str::to_owned)
        .collect()
}

#[cfg(unix)]
fn args(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| (*value).to_owned()).collect()
}

#[test]
fn the_variable_selects_the_index() {
    assert_eq!(IndexSource::parse(None), Ok(IndexSource::Shared));
    assert_eq!(IndexSource::parse(Some("")), Ok(IndexSource::Shared));
    assert_eq!(IndexSource::parse(Some("prebuilt")), Ok(IndexSource::Prebuilt));
    assert_eq!(
        IndexSource::parse(Some("shared")),
        Err("ACCIO_GATE_INDEX is shared, and only prebuilt or no value is known".to_owned())
    );
}

#[cfg(unix)]
#[test]
fn a_query_of_the_prebuilt_index_builds_no_index_and_takes_the_answer_without_an_index() {
    let root = tempfile::tempdir().expect("a checkout");
    let answer = accio(root.path(), IndexSource::Prebuilt)
        .ask(&args(&["check", "--format", "json"]), &[4, 5])
        .expect("an answer");
    assert_eq!(answer, NO_INDEX_ANSWER);
    assert_eq!(calls(root.path()), ["check --format json NO_BUILD=1 CLOSURE=plugins/air/"]);
}

#[cfg(unix)]
#[test]
fn a_failed_query_of_the_prebuilt_index_is_an_error_and_builds_no_index() {
    let root = tempfile::tempdir().expect("a checkout");
    let error = accio(root.path(), IndexSource::Prebuilt)
        .ask(&args(&["broken"]), &[])
        .expect_err("a failed query");
    assert_eq!(error.to_string(), "accio broken failed with exit status: 1:\nError: broken\n");
    assert_eq!(calls(root.path()), ["broken NO_BUILD=1 CLOSURE=plugins/air/"]);
}

#[cfg(unix)]
#[test]
fn a_query_of_the_shared_index_without_an_answer_builds_the_index_and_asks_again() {
    let root = tempfile::tempdir().expect("a checkout");
    let answer = accio(root.path(), IndexSource::Shared)
        .ask(&args(&["unused"]), &[])
        .expect("an answer");
    assert_eq!(answer, "{\"answer\": 1}\n");
    let calls = calls(root.path());
    let commands: Vec<&str> = calls
        .iter()
        .map(|call| call.split(" NO_BUILD=").next().unwrap_or_default())
        .collect();
    assert_eq!(commands, ["unused", "index", "unused"]);
    assert!(calls.iter().all(|call| call.contains(" NO_BUILD= ")), "{calls:?}");
}

#[cfg(unix)]
#[test]
fn the_check_of_the_prebuilt_index_without_an_index_fails_the_case_of_the_answer() {
    let root = tempfile::tempdir().expect("a checkout");
    let cases = crate::check::check_cases(&accio(root.path(), IndexSource::Prebuilt), root.path(), "");
    assert_eq!(
        crate::tests::pairs(cases),
        [crate::tests::failed(
            "answer_is_complete",
            "accio check has no answer: no index of this repository"
        )]
    );
}
