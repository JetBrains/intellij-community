// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The runner of `accio_check_test` (`defs.bzl`): a Bazel test that fails on each violation of the rules file of the
//! repository, `.accio/rules.toml`.
//!
//! The test runs `accio check` over the directory of the system. Each file and rule with violations is a failed case
//! named `<path> <rule>`, and each file with marker faults is a failed case named `<path> marker-fault`. A name holds no
//! line, so a case keeps its history and its mute on CI while the code above it moves. The case of the answer fails
//! when accio gives no answer, an answer that is not complete, or an answer from an index that is not full, see
//! [`answer_failure`]. A site that the type index did not decide fails no case: the test prints the count of each rule.
//!
//! The test reads the checkout as the unused test does, see the `unused` module: the anchor file finds the checkout,
//! the `community/tools/accio.cmd` of that checkout runs accio, and the index home of the user holds the index.

use crate::accio::{self, RuleInput};
use crate::unused::failed_case;
use crate::{Case, finish};
use serde::Deserialize;
use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::Write as _;
use std::path::Path;

/// The runfiles path of `community/tools/accio.cmd`. The rule sets it only for an `accio_check_test`, so it also picks
/// the runner of the test.
pub(crate) const ACCIO_ENV_VAR: &str = "ACCIO_CHECK_TEST_ACCIO";

/// The prefix of the variables of the rule, see [`RuleInput`]. The facts file gives the check guide.
const PREFIX: &str = "ACCIO_CHECK_TEST_";

/// A limit above the violations and the undecided sites of any scope of the repository, so the answer lists each one.
const LIMIT: usize = 100_000;

/// The exit code of `accio check` when the check fails. The answer is on the standard output, as with exit 0.
const FAILED_CHECK_EXIT: i32 = 4;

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

#[derive(Debug, Deserialize)]
struct Coverage {
    project: String,
    libraries: String,
}

/// The outcome of a check: the cases, and the line that counts the undecided sites of each rule, if there are any.
pub(crate) struct Checked {
    pub(crate) cases: Vec<Case>,
    pub(crate) undecided: Option<String>,
}

/// Runs the cases, prints the undecided sites and the failures, writes the report, and answers whether all passed.
pub(crate) fn run() -> Result<bool, Box<dyn Error>> {
    let input = RuleInput::read(PREFIX)?;
    let cases = check_cases(&input.accio, &input.root, &input.system, &input.case, &input.facts.check_guide);
    Ok(finish(&input.class, &cases)?)
}

/// The cases of the check of the directory `system`: `accio` is the wrapper `accio.cmd`, and `root` the checkout. The
/// line of the undecided sites goes to the standard output.
pub(crate) fn check_cases(accio: &Path, root: &Path, system: &Path, case: &str, guide: &str) -> Vec<Case> {
    let args = [
        "check".to_owned(),
        "--scope".to_owned(),
        system.display().to_string(),
        "--limit".to_owned(),
        LIMIT.to_string(),
        "--format".to_owned(),
        "json".to_owned(),
    ];
    let checked = match accio::ask(accio, root, &args, &[FAILED_CHECK_EXIT]) {
        Ok(json) => cases_of(&json, case, guide),
        Err(error) => return vec![failed_case(case, error.to_string())],
    };
    if let Some(undecided) = checked.undecided {
        println!("{undecided}\n");
    }
    checked.cases
}

/// The cases of an answer of `accio check --format json`. The case `case` fails as [`answer_failure`] says. Each file
/// and rule with violations is a failed case named `<path> <rule>`, which lists each violation with its line. Each file
/// with marker faults is a failed case named `<path> marker-fault`.
pub(crate) fn cases_of(json: &str, case: &str, guide: &str) -> Checked {
    let answer: Answer = match serde_json::from_str(json) {
        Ok(answer) => answer,
        Err(error) => {
            return Checked {
                cases: vec![failed_case(case, format!("accio check printed no answer ({error}):\n{json}"))],
                undecided: None,
            };
        }
    };
    let mut cases = vec![Case {
        name: case.to_owned(),
        failure: answer_failure(&answer),
    }];
    let messages: BTreeMap<&str, &str> = answer.rules.iter().map(|rule| (rule.id.as_str(), rule.message.as_str())).collect();
    let mut violations: BTreeMap<(&str, &str), Vec<&Hit>> = BTreeMap::new();
    for hit in &answer.hits {
        violations.entry((hit.file.as_str(), hit.rule.as_str())).or_default().push(hit);
    }
    for ((file, rule), hits) in violations {
        let mut failure = format!(
            "The rule {rule} says: {}.",
            messages.get(rule).copied().unwrap_or("see .accio/rules.toml")
        );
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
/// undecided site and fails no case. An answer that fails the check and lists no violation and no marker fault fails
/// too.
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
        }
    }
    if answer.passed == Some(false) && answer.hits.is_empty() && answer.marker_faults.is_empty() {
        reasons.push(format!("accio check failed and lists no violation and no marker fault: {note}"));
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
