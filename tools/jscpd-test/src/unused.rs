// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The runner of `accio_unused_test` (`defs.bzl`): a Bazel test that fails on a declaration that nothing uses.
//!
//! The test runs `accio unused` over the scope of the target. Its own case, [`ANSWER_CASE`], fails when accio gives no
//! complete answer, and each candidate that accio lists is a failed case of its own, named `<path> <kind> <parent>.<name>`. The name
//! holds no line, so a candidate keeps its case, its history and its mute on CI while the code above it moves. A
//! declaration that stays without a use carries the mark of its language that `accio unused --help` names, such as
//! `@Suppress("unused")` or `#[expect(dead_code, reason = "…")]`, and accio then leaves it out.
//!
//! The report has the form of a Rust test: the suite is the Bazel label of the target, and every case has the class
//! [`CLASS`].
//!
//! The test always reads the checkout that holds its anchor file, a file of the package of the target: the runner
//! resolves the link of the anchor in the runfiles to the checkout. It runs the `community/tools/accio.cmd` of that
//! checkout, which runs the pinned accio or a newer one on the PATH. The test inherits the index home of the user, so a
//! checkout with a ready index answers in seconds. A checkout without an index fails the first query, and the runner
//! then builds the index and asks again. With `ACCIO_GATE_INDEX=prebuilt`, the test reads a prebuilt index instead, as
//! the accio check does, see the `accio` module.

use crate::accio::{Accio, RuleInput};
use crate::facts::Facts;
use crate::{Case, finish, suite_name, test_target};
use serde::Deserialize;
use std::collections::HashSet;
use std::error::Error;
use std::fmt::Write as _;
use std::path::Path;

/// The runfiles path of `community/tools/accio.cmd`. The rule sets it only for an `accio_unused_test`, so it also
/// picks the runner of the test.
pub(crate) const ACCIO_ENV_VAR: &str = "ACCIO_UNUSED_TEST_ACCIO";

/// The prefix of the variables of the rule, see [`RuleInput`]. The facts file gives the guide and the scope entries.
const PREFIX: &str = "ACCIO_UNUSED_TEST_";

/// The class of every case of the report, as a Rust test names the module of its cases.
pub(crate) const CLASS: &str = "unused_code";

/// The name of the case that fails when accio gives no complete answer.
pub(crate) const ANSWER_CASE: &str = "answer_is_complete";

/// A limit above any scope of the repository, so the answer is complete.
const LIMIT: &str = "100000";

/// The answer of `accio unused --format json`.
#[derive(Debug, Deserialize)]
struct Answer {
    #[serde(default)]
    hits: Vec<Hit>,
    complete: Option<bool>,
    available: Option<bool>,
    note: Option<String>,
}

#[derive(Debug, Deserialize)]
struct Hit {
    file: String,
    line: u32,
    kind: String,
    name: String,
    parent: Option<String>,
}

/// Runs the case, prints its failure, writes the report, and answers whether it passed.
pub(crate) fn run() -> Result<bool, Box<dyn Error>> {
    let input = RuleInput::read(PREFIX)?;
    let cases = unused_cases(&input.accio()?, &input.system, &input.facts);
    Ok(finish(&suite_name(test_target(), CLASS), CLASS, &cases)?)
}

/// The cases of the unused check: `base` is the directory that the scope entries of `facts` are relative to.
pub(crate) fn unused_cases(accio: &Accio, base: &Path, facts: &Facts) -> Vec<Case> {
    let mut args = scope_args(base, &facts.unused_scopes);
    args.extend(language_args(&facts.unused_languages));
    match ask(accio, &args) {
        Ok(json) => cases_of(&json, &facts.unused_guide),
        Err(error) => vec![failed_case(ANSWER_CASE, error.to_string())],
    }
}

/// The `--lang` arguments of the languages of the check.
pub(crate) fn language_args(languages: &[String]) -> Vec<String> {
    languages
        .iter()
        .flat_map(|language| ["--lang".to_owned(), language.to_owned()])
        .collect()
}

/// The `--scope` arguments of the scope entries. A path entry is absolute under `base`; an entry that starts with `!`
/// or holds a `*` is a pattern, which accio reads as it is.
pub(crate) fn scope_args(base: &Path, entries: &[String]) -> Vec<String> {
    entries
        .iter()
        .flat_map(|entry| {
            let scope = if entry.starts_with('!') || entry.contains('*') {
                entry.to_owned()
            } else {
                crate::config::normalize(&base.join(entry)).display().to_string()
            };
            ["--scope".to_owned(), scope]
        })
        .collect()
}

/// Runs `accio unused` with `args`.
fn ask(accio: &Accio, args: &[String]) -> Result<String, Box<dyn Error>> {
    let mut unused = vec!["unused".to_owned()];
    unused.extend_from_slice(args);
    unused.extend(["--limit", LIMIT, "--format", "json"].map(str::to_owned));
    accio.ask(&unused, &[])
}

/// The cases of an answer of `accio unused --format json`. The case [`ANSWER_CASE`] fails on an answer that is not available
/// or not complete, and passes otherwise. Each listed declaration is a failed case named `<path> <kind> <parent>.<name>`;
/// a name that two declarations share gets the line of the later one.
pub(crate) fn cases_of(json: &str, guide: &str) -> Vec<Case> {
    let answer: Answer = match serde_json::from_str(json) {
        Ok(answer) => answer,
        Err(error) => {
            return vec![failed_case(
                ANSWER_CASE,
                format!("accio unused printed no answer ({error}):\n{json}"),
            )];
        }
    };
    let note = answer.note.as_deref().unwrap_or_default();
    if answer.available == Some(false) {
        return vec![failed_case(ANSWER_CASE, format!("accio unused has no answer: {note}"))];
    }
    if answer.complete == Some(false) {
        return vec![failed_case(
            ANSWER_CASE,
            format!("the answer of accio unused is not complete: {note}"),
        )];
    }
    let mut advice = "Nothing uses it. Delete it, or keep it with the mark of its language that `accio unused --help` \
                      names."
        .to_owned();
    if !guide.is_empty() {
        advice.push(' ');
        advice.push_str(guide);
    }
    let mut cases = vec![Case {
        name: ANSWER_CASE.to_owned(),
        failure: None,
    }];
    let mut names = HashSet::new();
    for hit in &answer.hits {
        let mut name = format!("{} {} ", hit.file, hit.kind);
        if let Some(parent) = &hit.parent {
            let _ = write!(name, "{parent}.");
        }
        name.push_str(&hit.name);
        if !names.insert(name.clone()) {
            let _ = write!(name, " (line {})", hit.line);
        }
        cases.push(failed_case(&name, format!("{}:{}: {advice}", hit.file, hit.line)));
    }
    cases
}

pub(crate) fn failed_case(name: &str, failure: String) -> Case {
    Case {
        name: name.to_owned(),
        failure: Some(failure),
    }
}

#[cfg(test)]
mod tests;
