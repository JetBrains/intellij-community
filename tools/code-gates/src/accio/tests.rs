// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{Accio, IndexSource};
use std::ffi::OsStr;
#[cfg(unix)]
use std::fs;
use std::path::Path;

/// A wrapper that logs each call to `calls.log` of the checkout. `accio index` creates the index, a marker file. A
/// query answers `{"answer": 1}` with the index, and the answer of accio without an index otherwise, with exit code 3.
/// A query with the argument `broken` fails with exit code 1.
#[cfg(unix)]
const FAKE_WRAPPER: &str = r#"echo "$* NO_BUILD=${ACCIO_NO_BUILD-} CLOSURE=${ACCIO_CLOSURE-} GATE=${ACCIO_GATE-}" >> calls.log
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
        gate: "check:rust unused:kotlin".to_owned(),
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
    assert_eq!(
        calls(root.path()),
        ["check --format json NO_BUILD=1 CLOSURE=plugins/air/ GATE=check:rust unused:kotlin"]
    );
}

#[cfg(unix)]
#[test]
fn a_failed_query_of_the_prebuilt_index_is_an_error_and_builds_no_index() {
    let root = tempfile::tempdir().expect("a checkout");
    let error = accio(root.path(), IndexSource::Prebuilt)
        .ask(&args(&["broken"]), &[])
        .expect_err("a failed query");
    assert_eq!(error.to_string(), "accio broken failed with exit status: 1:\nError: broken\n");
    assert_eq!(
        calls(root.path()),
        ["broken NO_BUILD=1 CLOSURE=plugins/air/ GATE=check:rust unused:kotlin"]
    );
}

#[test]
fn a_command_of_the_prebuilt_index_names_its_closure_and_its_gate_or_neither() {
    let variables = |closure: &str, gate: &str| {
        let accio = Accio {
            index: IndexSource::Prebuilt,
            closure: closure.to_owned(),
            gate: gate.to_owned(),
            ..Accio::shared(Path::new("accio.cmd"), Path::new("."))
        };
        let command = accio.command();
        let mut variables: Vec<(String, Option<String>)> = command
            .get_envs()
            .map(|(name, value)| {
                let text = |text: &OsStr| text.to_string_lossy().into_owned();
                (text(name), value.map(text))
            })
            .filter(|(name, _)| name.starts_with("ACCIO_"))
            .collect();
        variables.sort();
        variables
    };
    let set = |name: &str, value: &str| (name.to_owned(), Some(value.to_owned()));
    let removed = |name: &str| (name.to_owned(), None);
    assert_eq!(
        variables("plugins/air/", "check:rust unused:kotlin"),
        [
            set("ACCIO_CLOSURE", "plugins/air/"),
            set("ACCIO_GATE", "check:rust unused:kotlin"),
            set("ACCIO_NO_BUILD", "1"),
            set("ACCIO_SEMANTIC", "0"),
            set("ACCIO_TRUST_CHECKOUT", "1")
        ]
    );
    assert_eq!(
        variables("", ""),
        [
            removed("ACCIO_CLOSURE"),
            removed("ACCIO_GATE"),
            set("ACCIO_NO_BUILD", "1"),
            set("ACCIO_SEMANTIC", "0"),
            set("ACCIO_TRUST_CHECKOUT", "1")
        ]
    );
}

/// A wrapper whose `accio stats` answers `stats`, for the choice of the index of the copy-paste check.
#[cfg(unix)]
fn stats_wrapper(root: &Path, stats: &str) -> std::path::PathBuf {
    let wrapper = root.join("accio.cmd");
    fs::write(&wrapper, format!("echo '{stats}'\n")).expect("the wrapper");
    wrapper
}

#[cfg(unix)]
#[test]
fn the_copy_paste_check_reads_the_index_of_the_checkout_or_else_an_index_of_its_scope_alone() {
    let facts = crate::facts::Facts::parse(
        r#"{"duplicateLanguages": ["kotlin", "rust"], "unusedLanguages": ["kotlin"], "index": {"closure": "plugins/air/"}}"#,
    )
    .expect("facts");
    let root = tempfile::tempdir().expect("a checkout");
    let duplicates = |stats: &str, index| {
        let wrapper = stats_wrapper(root.path(), stats);
        let accio = Accio::of_duplicates(&wrapper, root.path(), index, &facts, "a/,b/".to_owned());
        (accio.closure, accio.gate)
    };
    let pair = |closure: &str, gate: &str| (closure.to_owned(), gate.to_owned());
    assert_eq!(duplicates(r#"{"indexed": true}"#, IndexSource::Shared), pair("", ""));
    assert_eq!(
        duplicates(r#"{"indexed": false}"#, IndexSource::Shared),
        pair("a/,b/", "duplicates:kotlin,rust")
    );
    assert_eq!(
        duplicates(r#"{"indexed": true}"#, IndexSource::Prebuilt),
        pair("plugins/air/", "check duplicates:kotlin,rust unused:kotlin")
    );
}

#[test]
fn an_answer_of_stats_states_an_index_only_with_indexed_true() {
    assert!(super::is_indexed(r#"{"indexed": true, "files": 3}"#));
    assert!(!super::is_indexed(r#"{"indexed": false}"#));
    assert!(!super::is_indexed(r#"{"available": false}"#));
    assert!(!super::is_indexed("not json"));
}

#[test]
fn the_other_checks_read_the_index_of_the_whole_checkout_on_the_shared_index() {
    let facts = crate::facts::Facts::parse(r#"{"index": {"closure": "plugins/air/"}}"#).expect("facts");
    let other = Accio::of_system(Path::new("accio.cmd"), Path::new("."), IndexSource::Shared, &facts);
    assert_eq!((other.closure.as_str(), other.gate.as_str()), ("", ""));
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
    let system = root.path().join("plugins/air");
    fs::create_dir_all(&system).expect("the system");
    fs::write(system.join(crate::facts::RULES_FILE_NAME), "").expect("the rules file");
    let cases = crate::check::check_cases(&accio(root.path(), IndexSource::Prebuilt), &system, "");
    assert_eq!(
        crate::tests::pairs(cases),
        [crate::tests::failed(
            "answer_is_complete",
            "accio check has no answer: no index of this repository"
        )]
    );
    let rules = system.join("code-rules.toml");
    let expected = format!("check --rules {} --scope {} ", rules.display(), system.display());
    assert!(calls(root.path())[0].starts_with(&expected), "{:?}", calls(root.path()));
}

#[cfg(unix)]
#[test]
fn a_system_without_a_rules_file_fails_the_case_of_the_answer_and_asks_nothing() {
    let root = tempfile::tempdir().expect("a checkout");
    let system = root.path().join("plugins/air");
    fs::create_dir_all(&system).expect("the system");
    let cases = crate::check::check_cases(&accio(root.path(), IndexSource::Prebuilt), &system, "");
    assert_eq!(
        crate::tests::pairs(cases),
        [crate::tests::failed(
            "answer_is_complete",
            "The system has no rules file plugins/air/code-rules.toml: the accio check reads the rules of the system there."
        )]
    );
    assert!(!root.path().join("calls.log").exists());
}
