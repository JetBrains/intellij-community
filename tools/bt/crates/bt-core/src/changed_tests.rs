//! `bt --changed`: the test classes that reach the local change, by `accio tests --changed`.
//!
//! `--affected` asks `bazel query` which test targets read a changed path and runs each whole: the gate before a
//! commit. `--changed` asks accio which tests call a changed declaration and runs those classes alone, in the test
//! target of each: the edit loop. The answer of accio is structural and can be partial, and a change outside a
//! declaration is not analysed, so the gate stays `--affected`.
//!
//! accio names each test by its file and its declaration, `Class.method`, without the FQN of the class. One
//! `accio symbol` call for the class names gives the FQN of the class of each file. bt then resolves each FQN as
//! `bt <fqn>` does: the module of its file picks the test target, so a class that several test targets of one module
//! run goes to the main one.

use refusal::Refusal;
use serde::Deserialize;

use crate::accio::accio_failed;
use crate::affected_targets::{Change, read_change};
use crate::runtime::Runtime;
use crate::selector::ResolutionInputs;

/// The tests that accio lists at most. A test outside the list is a class that bt does not run.
const TEST_LIMIT: &str = "2000";

/// The seconds that the walk of accio may take.
const BUDGET: &str = "120";

/// The name of the flag, for its refusals.
pub const FLAG: &str = "--changed";

/// The test classes that reach the change.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ChangedTests {
    pub change: Change,
    /// The FQN of each class of a JVM test that reaches the change, in the order of accio, each once.
    pub classes: Vec<String>,
    /// The tests of accio that are no JVM test, such as the Rust tests of a crate: the files, each once. bt does not
    /// run them through this flag.
    pub other: Vec<String>,
    /// The JVM test files whose class `accio symbol` does not name, each once.
    pub unresolved: Vec<String>,
    /// Why the list of accio is not complete, when it is not.
    pub partial: Option<String>,
}

impl ChangedTests {
    /// One sentence on the selection: the classes, since which commit, and what the flag does not run.
    pub fn summary(&self) -> String {
        let mut text = format!(
            "{} reaches {} test class(es) since {} (the merge base of HEAD and {})",
            FLAG,
            self.classes.len(),
            self.change.short_merge_base(),
            self.change.base
        );
        if !self.other.is_empty() {
            text.push_str(&format!(
                ", and {} test file(s) of another framework that it does not run",
                self.other.len()
            ));
        }
        text
    }
}

/// Reads the change against `base`, asks accio for the tests that reach it, and names the class of each JVM test.
pub fn changed_tests(runtime: &dyn Runtime, base: Option<&str>, inputs: &ResolutionInputs<'_>) -> Result<ChangedTests, Refusal> {
    let change = read_change(runtime, base, FLAG)?;
    let answer = runtime.accio(&[
        "tests",
        "--changed",
        "--base",
        &change.merge_base,
        "--limit",
        TEST_LIMIT,
        "--budget",
        BUDGET,
    ])?;
    let parsed = parse_answer(&answer)?;
    let names: Vec<&str> = parsed.jvm.iter().map(|test| test.class.as_str()).collect();
    inputs.prefetch_symbols(&names);
    let mut classes: Vec<String> = Vec::new();
    let mut unresolved: Vec<String> = Vec::new();
    for test in &parsed.jvm {
        let symbols = inputs.symbols(&test.class)?;
        let fqn = symbols
            .hits
            .iter()
            .find(|hit| hit.is_jvm() && hit.file == test.file)
            .and_then(|hit| hit.fqn.clone());
        match fqn {
            Some(fqn) => {
                if !classes.contains(&fqn) {
                    classes.push(fqn);
                }
            }
            None => {
                if !unresolved.contains(&test.file) {
                    unresolved.push(test.file.clone());
                }
            }
        }
    }
    Ok(ChangedTests {
        change,
        classes,
        other: parsed.other,
        unresolved,
        partial: parsed.partial,
    })
}

/// One JVM test of the answer of accio: its file and the simple name of its outer class.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct JvmTest {
    pub file: String,
    pub class: String,
}

/// What bt reads out of the answer of `accio tests --changed`.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct ParsedAnswer {
    /// The JVM tests, one per file and outer class, in the order of accio.
    pub jvm: Vec<JvmTest>,
    /// The files of the other tests, each once.
    pub other: Vec<String>,
    pub partial: Option<String>,
}

/// The JSON answer of `accio tests --changed`, the fields that bt reads.
#[derive(Deserialize)]
struct Answer {
    #[serde(default)]
    tests: Vec<ListedTest>,
    #[serde(default)]
    complete: bool,
    #[serde(default)]
    note: Option<String>,
    #[serde(default)]
    available: Option<bool>,
}

/// One test of the answer: its file, and its declaration as `Class.method`, or `Outer.Inner.method`.
#[derive(Deserialize)]
struct ListedTest {
    file: String,
    declaration: String,
}

/// Reads the tests and the completeness out of the answer of accio. A Kotlin or a Java file holds a JVM test; its
/// class is the first segment of the declaration, which is its outer class, the one a runner filter names.
pub fn parse_answer(text: &str) -> Result<ParsedAnswer, Refusal> {
    let answer: Answer =
        serde_json::from_str(text).map_err(|error| accio_failed(format!("accio tests printed an answer that bt cannot read: {error}")))?;
    if answer.available == Some(false) {
        return Err(accio_failed(format!(
            "accio tests is unavailable{}",
            answer.note.as_deref().map_or_else(String::new, |note| format!(": {note}"))
        )));
    }
    let mut parsed = ParsedAnswer {
        partial: (!answer.complete).then(|| {
            answer
                .note
                .as_deref()
                .map_or_else(|| "the answer of accio is partial".to_owned(), short_reason)
        }),
        ..ParsedAnswer::default()
    };
    for test in answer.tests {
        if test.file.ends_with(".kt") || test.file.ends_with(".java") {
            let class = test.declaration.split('.').next().unwrap_or_default().to_owned();
            let jvm = JvmTest { file: test.file, class };
            if !parsed.jvm.contains(&jvm) {
                parsed.jvm.push(jvm);
            }
        } else if !parsed.other.contains(&test.file) {
            parsed.other.push(test.file);
        }
    }
    Ok(parsed)
}

/// The characters of the note of accio that a `note` line of bt keeps.
const REASON_CHARS: usize = 200;

/// The first clauses of the note of accio within [`REASON_CHARS`]: the note is a paragraph of clauses after `; `,
/// and its first ones say what the answer left out.
fn short_reason(note: &str) -> String {
    let mut kept = String::new();
    for clause in note.split("; ") {
        let longer = if kept.is_empty() {
            clause.len()
        } else {
            kept.len() + 2 + clause.len()
        };
        if longer > REASON_CHARS {
            break;
        }
        if !kept.is_empty() {
            kept.push_str("; ");
        }
        kept.push_str(clause);
    }
    if kept.is_empty() {
        let end = note
            .char_indices()
            .map(|(at, _)| at)
            .take_while(|at| *at <= REASON_CHARS)
            .last()
            .unwrap_or(0);
        kept = note[..end].to_owned();
    }
    if kept.len() < note.len() {
        kept.push('…');
    }
    kept
}

#[cfg(test)]
mod tests;
