// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The runner of `accio_check_test` (`defs.bzl`): a Bazel test that fails on each violation of the rules file of the
//! system, [`RULES_FILE_NAME`] in its directory, such as `plugins/air/code-rules.toml`.
//!
//! The test runs `accio check --rules <rules file>` over the directory of the system; a system without a rules file
//! fails the case of the answer. Each file and rule with violations is a failed case named `<path> <rule>`, and each
//! file with marker faults is a failed case named `<path> marker-fault`. A name holds no line, so a case keeps its
//! history and its mute on CI while the code above it moves. The case of the answer,
//! [`ANSWER_CASE`], fails when accio gives no answer, an answer that is not complete, or an answer from an index that is
//! not full, see [`answer_failure`]. Each rule that reads no file of the tree is a failed case named `<rule> rule-fault`.
//! A site that the type index did not decide fails no case: the test prints the count of each rule.
//!
//! The report has the form of a Rust test: the suite is the Bazel label of the target, and every case has the class
//! [`CLASS`].
//!
//! The test reads the checkout as the unused test does, see the `unused` module: the anchor file finds the checkout,
//! and the `community/tools/accio.cmd` of that checkout runs accio. By default the index home of the user holds the
//! index. On CI, `code-gates.cmd <system> --index` builds the index first, and the test reads it with
//! `ACCIO_GATE_INDEX=prebuilt`, see the `accio` and `index` modules. The test then builds no index: an answer without an
//! index fails the case of the answer. The test needs the `CARGO_HOME` and the `RUST_SRC_PATH` of the index build too.

use crate::accio::{Accio, RuleInput};
use crate::facts::RULES_FILE_NAME;
use crate::unused::failed_case;
use crate::{Case, finish, suite_name, test_target};
use serde::Deserialize;
use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::Write as _;
use std::path::Path;

/// The runfiles path of `community/tools/accio.cmd`. The rule sets it only for an `accio_check_test`, so it also picks
/// the runner of the test.
pub(crate) const ACCIO_ENV_VAR: &str = "ACCIO_CHECK_TEST_ACCIO";

/// The prefix of the variables of the rule, see [`RuleInput`]. The facts file gives the check guide, and the closure and
/// the gate of the prebuilt index.
const PREFIX: &str = "ACCIO_CHECK_TEST_";

/// The class of every case of the report, as a Rust test names the module of its cases.
pub(crate) const CLASS: &str = "code_rules";

/// The name of the case that fails when accio gives no complete answer on a full index.
pub(crate) const ANSWER_CASE: &str = "answer_is_complete";

/// A limit above the violations and the undecided sites of any scope of the repository, so the answer lists each one.
const LIMIT: usize = 100_000;

/// The exit code of `accio check` when the check fails. The answer is on the standard output, as with exit 0.
const FAILED_CHECK_EXIT: i32 = 4;

/// The exit code of `accio check` when it finds no violation and no marker fault, but gives no verdict: the index
/// lacks a library tier, or it still builds one. The answer is on the standard output, and its `coverage.missing`
/// names each tier that the index lacks.
const NO_VERDICT_EXIT: i32 = 5;

/// The first line of the failure of a marker fault.
const MARKER_ADVICE: &str = "A marker `accio: allow(rule-id) reason` must keep out a hit, name a rule of the file and state a reason.";

/// The coverage of a full index: the project files and the libraries.
const READY_PROJECT: &str = "ready";
const LOADED_LIBRARIES: &str = "loaded";

/// The answer of `accio check --format json`. An answer without an index has the fields `available` and `note` only.
#[derive(Debug, Deserialize)]
struct Answer {
    passed: Option<bool>,
    #[serde(default)]
    violations: usize,
    #[serde(default)]
    undecided: usize,
    #[serde(default)]
    rules: Vec<RuleCount>,
    #[serde(default)]
    hits: Vec<Hit>,
    #[serde(default)]
    marker_faults: Vec<MarkerFault>,
    #[serde(default)]
    rule_faults: Vec<RuleFault>,
    #[serde(default)]
    complete: bool,
    available: Option<bool>,
    coverage: Option<Coverage>,
    note: Option<String>,
}

#[derive(Debug, Deserialize)]
struct RuleCount {
    id: String,
    message: String,
    undecided: usize,
}

/// A violation: `what` is the site that the rule matched, such as `json!` or a canonical callee.
#[derive(Debug, Deserialize)]
struct Hit {
    rule: String,
    file: String,
    line: u32,
    what: String,
}

/// A marker `accio: allow(…)` that fails the check, with the rules that it names and the reason of the fault.
#[derive(Debug, Deserialize)]
struct MarkerFault {
    file: String,
    line: u32,
    #[serde(default)]
    rules: Vec<String>,
    why: String,
}

/// A rule that fails the check because its scope holds no file that it reads, such as a scope of a moved path.
#[derive(Debug, Deserialize)]
struct RuleFault {
    rule: String,
    why: String,
}

#[derive(Debug, Deserialize)]
struct Coverage {
    project: String,
    libraries: String,
    /// The library tiers that the files of the answer need and the index lacks, one for each build.
    #[serde(default)]
    missing: Vec<MissingTier>,
}

/// What the library tier of one build lacks.
#[derive(Debug, Deserialize)]
struct MissingTier {
    /// The language of the files of the build, such as `rust`.
    lang: String,
    /// The root of the build, relative to the checkout root. It is empty for the checkout root.
    build: String,
    /// The index lacks the library of the language itself, such as the sources of the Rust standard library.
    #[serde(default)]
    stdlib: bool,
    /// The count of the libraries of the build that the machine does not hold.
    #[serde(default)]
    libraries: usize,
    /// The first of these libraries, by name and version.
    #[serde(default)]
    named: Vec<String>,
}

impl MissingTier {
    /// The tier as one phrase, such as `rust of plugins/air/native: the standard library and 2 libraries (a-1.0, b-2.0)`.
    fn describe(&self) -> String {
        let build = if self.build.is_empty() {
            "the checkout root"
        } else {
            self.build.as_str()
        };
        let mut parts = Vec::new();
        if self.stdlib {
            parts.push("the standard library".to_owned());
        }
        if self.libraries > 0 {
            let noun = if self.libraries == 1 { "library" } else { "libraries" };
            let mut libraries = format!("{} {noun}", self.libraries);
            if !self.named.is_empty() {
                let _ = write!(libraries, " ({})", self.named.join(", "));
            }
            parts.push(libraries);
        }
        if parts.is_empty() {
            parts.push("no library that it names".to_owned());
        }
        format!("{} of {build}: {}", self.lang, parts.join(" and "))
    }
}

/// The outcome of a check: the cases, and the line that counts the undecided sites of each rule, if there are any.
pub(crate) struct Checked {
    pub(crate) cases: Vec<Case>,
    pub(crate) undecided: Option<String>,
}

/// Runs the cases, prints the undecided sites and the failures, writes the report, and answers whether all passed.
pub(crate) fn run() -> Result<bool, Box<dyn Error>> {
    let input = RuleInput::read(PREFIX)?;
    let cases = check_cases(&input.accio()?, &input.system, &input.facts.check_guide);
    Ok(finish(&suite_name(test_target(), CLASS), CLASS, &cases)?)
}

/// The cases of the check of the directory `system` by its rules file. The line of the undecided sites goes to the
/// standard output.
pub(crate) fn check_cases(accio: &Accio, system: &Path, guide: &str) -> Vec<Case> {
    let rules = system.join(RULES_FILE_NAME);
    let rules_name = rules
        .strip_prefix(&accio.root)
        .unwrap_or(&rules)
        .display()
        .to_string()
        .replace('\\', "/");
    if !rules.is_file() {
        return vec![failed_case(
            ANSWER_CASE,
            format!("The system has no rules file {rules_name}: the accio check reads the rules of the system there."),
        )];
    }
    let args = [
        "check".to_owned(),
        "--rules".to_owned(),
        rules.display().to_string(),
        "--scope".to_owned(),
        system.display().to_string(),
        "--limit".to_owned(),
        LIMIT.to_string(),
        "--format".to_owned(),
        "json".to_owned(),
    ];
    let checked = match accio.ask(&args, &[FAILED_CHECK_EXIT, NO_VERDICT_EXIT]) {
        Ok(json) => cases_of(&json, guide, &rules_name),
        Err(error) => return vec![failed_case(ANSWER_CASE, error.to_string())],
    };
    if let Some(undecided) = checked.undecided {
        println!("{undecided}\n");
    }
    checked.cases
}

/// The cases of an answer of `accio check --format json`. The case [`ANSWER_CASE`] fails as [`answer_failure`] says.
/// Each file and rule with violations is a failed case named `<path> <rule>`, which lists each violation with its line.
/// Each file with marker faults is a failed case named `<path> marker-fault`. Each rule fault is a failed case named
/// `<rule> rule-fault`. `rules_name` is the path of the rules file that the failures name.
pub(crate) fn cases_of(json: &str, guide: &str, rules_name: &str) -> Checked {
    let answer: Answer = match serde_json::from_str(json) {
        Ok(answer) => answer,
        Err(error) => {
            return Checked {
                cases: vec![failed_case(
                    ANSWER_CASE,
                    format!("accio check printed no answer ({error}):\n{json}"),
                )],
                undecided: None,
            };
        }
    };
    let mut cases = vec![Case {
        name: ANSWER_CASE.to_owned(),
        failure: answer_failure(&answer),
    }];
    let messages: BTreeMap<&str, &str> = answer.rules.iter().map(|rule| (rule.id.as_str(), rule.message.as_str())).collect();
    let mut violations: BTreeMap<(&str, &str), Vec<&Hit>> = BTreeMap::new();
    for hit in &answer.hits {
        violations.entry((hit.file.as_str(), hit.rule.as_str())).or_default().push(hit);
    }
    for ((file, rule), hits) in violations {
        let mut failure = match messages.get(rule) {
            Some(message) => format!("The rule {rule} says: {message}."),
            None => format!("The rule {rule} says: see {rules_name}."),
        };
        append_guide(&mut failure, guide);
        for hit in hits {
            let _ = write!(failure, "\n{file}:{}: {}", hit.line, hit.what);
        }
        cases.push(failed_case(&format!("{file} {rule}"), failure));
    }
    let mut faults: BTreeMap<&str, Vec<&MarkerFault>> = BTreeMap::new();
    for fault in &answer.marker_faults {
        faults.entry(fault.file.as_str()).or_default().push(fault);
    }
    for (file, faults) in faults {
        let mut failure = MARKER_ADVICE.to_owned();
        append_guide(&mut failure, guide);
        for fault in faults {
            let _ = write!(failure, "\n{file}:{}: {} ({})", fault.line, fault.why, fault.rules.join(", "));
        }
        cases.push(failed_case(&format!("{file} marker-fault"), failure));
    }
    for fault in &answer.rule_faults {
        cases.push(failed_case(
            &format!("{} rule-fault", fault.rule),
            format!("The rule {} of {rules_name}: {}", fault.rule, fault.why),
        ));
    }
    Checked {
        cases,
        undecided: undecided_line(&answer),
    }
}

/// The failure of the case of the answer, or `None` when accio checked every file of the scope on a full index.
///
/// The case fails when accio has no answer, or the answer is not complete for a reason other than the limit. It also
/// fails when the coverage of the index is not full: a project index that is not ready, or libraries that are not
/// loaded. Without the libraries, the type index cannot decide a call into a library, so a violation becomes an
/// undecided site and fails no case. The failure then names each library tier that the index lacks. An answer that
/// fails the check for no other reason and lists no violation, no marker fault and no rule fault fails too.
fn answer_failure(answer: &Answer) -> Option<String> {
    let note = answer.note.as_deref().unwrap_or_default();
    if answer.available == Some(false) {
        return Some(format!("accio check has no answer: {note}"));
    }
    let mut reasons = Vec::new();
    let cut_by_limit = answer.violations > LIMIT || answer.undecided > LIMIT;
    if !answer.complete && !cut_by_limit {
        reasons.push(format!("The answer of accio check is not complete: {note}"));
    }
    match &answer.coverage {
        None => reasons.push("The answer of accio check states no coverage of its index.".to_owned()),
        Some(coverage) => {
            if coverage.project != READY_PROJECT {
                reasons.push(format!(
                    "The project index of accio is {}, not {READY_PROJECT}, so accio checked only a part of the files.",
                    coverage.project
                ));
            }
            if coverage.libraries != LOADED_LIBRARIES {
                reasons.push(format!(
                    "The libraries of the accio index are {}, not {LOADED_LIBRARIES}, so a call into a library is an undecided site, not \
                     a violation.",
                    coverage.libraries
                ));
            }
            if !coverage.missing.is_empty() {
                let tiers: Vec<String> = coverage.missing.iter().map(MissingTier::describe).collect();
                reasons.push(format!("The accio index lacks the library tier of {}.", tiers.join("; ")));
            }
        }
    }
    if reasons.is_empty()
        && answer.passed == Some(false)
        && answer.hits.is_empty()
        && answer.marker_faults.is_empty()
        && answer.rule_faults.is_empty()
    {
        reasons.push(format!(
            "accio check failed and lists no violation, no marker fault and no rule fault: {note}"
        ));
    }
    (!reasons.is_empty()).then(|| reasons.join("\n"))
}

/// The line that counts the undecided sites of each rule, or `None` when there are none.
fn undecided_line(answer: &Answer) -> Option<String> {
    if answer.undecided == 0 {
        return None;
    }
    let rules: Vec<String> = answer
        .rules
        .iter()
        .filter(|rule| rule.undecided > 0)
        .map(|rule| format!("{} {}", rule.id, rule.undecided))
        .collect();
    Some(format!(
        "accio check did not decide {} sites, and they fail no case: {}",
        answer.undecided,
        rules.join(", ")
    ))
}

fn append_guide(failure: &mut String, guide: &str) {
    if !guide.is_empty() {
        failure.push(' ');
        failure.push_str(guide);
    }
}

#[cfg(test)]
mod tests;
