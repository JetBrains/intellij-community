// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The runner of `accio_duplicates_test` (`defs.bzl`): a Bazel test that fails on a copy-paste clone.
//!
//! The test has three cases, and it writes all to the JUnit report at `XML_OUTPUT_FILE`:
//!
//! - The clone case runs `accio duplicates --match exact` over the scope of the facts file, see the `scope` module. It
//!   fails when accio lists a clone or gives no complete answer, and it prints each clone as
//!   `<path>:<start>-<end> ~ <path>:<start>-<end>`, relative to the checkout root.
//! - The marker case checks the clone markers of the files of the scope, see the `markers` module.
//! - The test file case checks the length of the Rust test files of the scope, see the `test_files` module.
//!
//! The test reads the checkout as the other accio tests do, see the `accio` module: the facts file is the anchor that
//! finds the checkout, and `community/tools/accio.cmd` of that checkout runs accio.
//!
//! The same binary runs `accio_unused_test`, see the `unused` module, and `accio_check_test`, see the `check` module.
//! The rule of each sets its own variable, and the tests share the report and the resolution of the root. Without the
//! variables of a rule, the binary runs its command line, see the `cli` module. The command line also builds the accio
//! index that CI gives to the accio tests, see the `index` module.

mod accio;
mod change;
mod check;
mod cli;
mod clones;
mod facts;
mod index;
mod markers;
mod scope;
mod test_files;
mod unused;

use crate::accio::{Accio, IndexSource, RuleInput};
use crate::change::Change;
use crate::clones::{Answer, Clone};
use crate::facts::Facts;
use crate::scope::{Scope, slash_path};
use runfiles::Runfiles;
use std::error::Error;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process::{self, Command, Stdio};
use std::{env, fmt::Write as _};

/// The runfiles path of `community/tools/accio.cmd`. The rule sets it only for an `accio_duplicates_test`, so it also
/// picks the runner of the test.
const ACCIO_ENV_VAR: &str = "ACCIO_DUPLICATES_TEST_ACCIO";

/// The prefix of the variables of the rule, see [`RuleInput`].
const PREFIX: &str = "ACCIO_DUPLICATES_TEST_";

/// The class of every case of the copy-paste report, as a Rust test names the module of its cases.
pub(crate) const CLASS: &str = "copy_paste";

/// The three case names of the copy-paste report.
const CLONE_CASE: &str = "no_copy_paste_clone";
const MARKER_CASE: &str = "every_clone_marker_states_its_reason_and_ends";
const TEST_FILE_CASE: &str = "every_rust_test_file_has_at_most_1000_lines";

/// A limit above the clones of any scope of the repository, so the answer lists each one.
const LIMIT: &str = "100000";

/// The variable of Bazel that holds the label of the test target, which names the suite of the report.
const TARGET_ENV_VAR: &str = "TEST_TARGET";

/// Where Bazel wants the report.
const REPORT_ENV_VAR: &str = "XML_OUTPUT_FILE";

/// The outcome of one case: `None` when it passed, or the reason of its failure.
struct Case {
    name: String,
    failure: Option<String>,
}

/// The input of a copy-paste check: the checkout root, the directory of the system, its facts, the index of accio, and
/// the change that the check is limited to.
pub(crate) struct Scan<'a> {
    pub(crate) root: &'a Path,
    pub(crate) system: &'a Path,
    pub(crate) facts: &'a Facts,
    pub(crate) index: IndexSource,
    /// With a change, each case fails only on what the change holds: a clone with a changed line in one of its places,
    /// and a marker or a test file of a changed file. Without one, the cases check every file of the scope.
    pub(crate) change: Option<&'a Change>,
}

fn main() {
    let (result, error_code) = if env::var_os(unused::ACCIO_ENV_VAR).is_some() {
        (unused::run(), 1)
    } else if env::var_os(check::ACCIO_ENV_VAR).is_some() {
        (check::run(), 1)
    } else if env::var_os(ACCIO_ENV_VAR).is_some() {
        (run(), 1)
    } else {
        (cli::run(&env::args().skip(1).collect::<Vec<_>>()), cli::INFRA_EXIT)
    };
    match result {
        Ok(passed) => process::exit(i32::from(!passed)),
        Err(error) => {
            eprintln!("code-gates: {error}");
            process::exit(error_code);
        }
    }
}

/// Runs the cases, prints their failures, writes the report, and answers whether all of them passed.
fn run() -> Result<bool, Box<dyn Error>> {
    let input = RuleInput::read(PREFIX)?;
    let scan = Scan {
        root: &input.root,
        system: &input.system,
        facts: &input.facts,
        index: IndexSource::from_env()?,
        change: None,
    };
    let cases = copy_paste_cases(&input.accio, &scan)?;
    Ok(finish(&suite_name(test_target(), CLASS), CLASS, &cases)?)
}

/// The suite of the report of a Bazel test: the label of the test target, or `class` when Bazel names no target.
pub(crate) fn suite_name(target: Option<String>, class: &str) -> String {
    target.filter(|target| !target.is_empty()).unwrap_or_else(|| class.to_owned())
}

/// The label of the test target that Bazel runs, which [`suite_name`] reads.
pub(crate) fn test_target() -> Option<String> {
    env::var(TARGET_ENV_VAR).ok()
}

/// The facts of the system that the rule names in `variable`, or the defaults when the rule names no facts file.
pub(crate) fn rule_facts(runfiles: &Runfiles, variable: &str) -> Result<Facts, Box<dyn Error>> {
    match env::var(variable) {
        Ok(path) if !path.is_empty() => Facts::read(&resolve(runfiles, &path)?),
        _ => Ok(Facts::default()),
    }
}

/// The three cases of a copy-paste check: `wrapper` is `community/tools/accio.cmd` of the checkout.
pub(crate) fn copy_paste_cases(wrapper: &Path, scan: &Scan<'_>) -> Result<Vec<Case>, Box<dyn Error>> {
    let scope = Scope::of(scan.system, scan.facts)?;
    let accio = Accio::of_duplicates(wrapper, scan.root, scan.index, scan.facts, scope.closure(scan.root));
    let clone_case = Case {
        name: CLONE_CASE.to_owned(),
        failure: clone_failure(&accio, &scope, scan),
    };
    let files = scope.files(scan.root).map(|files| match scan.change {
        None => files,
        Some(change) => files
            .into_iter()
            .filter(|file| change.has_file(&slash_path(file.strip_prefix(scan.root).unwrap_or(file))))
            .collect(),
    });
    let marker_case = Case {
        name: MARKER_CASE.to_owned(),
        failure: match &files {
            Ok(files) => marker_failure(files, scan.root),
            Err(error) => Some(error.to_string()),
        },
    };
    let test_file_case = Case {
        name: TEST_FILE_CASE.to_owned(),
        failure: match &files {
            Ok(files) => test_file_failure(files, scan.root),
            Err(error) => Some(error.to_string()),
        },
    };
    Ok(vec![clone_case, marker_case, test_file_case])
}

/// The command that runs the polyglot wrapper `wrapper` in `root`: through bash, as the wrapper has no shebang, and
/// through `cmd` on Windows.
pub(crate) fn wrapper_command(wrapper: &Path, root: &Path) -> Command {
    let mut command = if cfg!(windows) {
        let mut command = Command::new("cmd");
        command.arg("/c").arg(wrapper);
        command
    } else {
        let mut command = Command::new("bash");
        command.arg(wrapper);
        command
    };
    command.current_dir(root).stdin(Stdio::null());
    command
}

/// Prints the failures of `cases`, writes their report with the suite `suite` and the class `class`, and answers whether
/// all of them passed.
fn finish(suite: &str, class: &str, cases: &[Case]) -> io::Result<bool> {
    for case in cases {
        if let Some(failure) = &case.failure {
            println!("{}: {failure}\n", case.name);
        }
    }
    if let Some(path) = env::var_os(REPORT_ENV_VAR) {
        fs::write(path, junit_report(suite, class, cases))?;
    }
    Ok(cases.iter().all(|case| case.failure.is_none()))
}

/// The failure of the clone case: accio gave no complete answer, or it found clones, of the change when the scan has
/// one.
fn clone_failure(accio: &Accio, scope: &Scope, scan: &Scan<'_>) -> Option<String> {
    let mut args = vec!["duplicates".to_owned()];
    args.extend(scope.args());
    args.extend(["--match", "exact", "--no-baseline", "--limit", LIMIT, "--format", "json"].map(str::to_owned));
    let answer = match accio.ask(&args, &[]).and_then(|json| Ok(Answer::read(&json)?)) {
        Ok(answer) => answer,
        Err(error) => return Some(error.to_string()),
    };
    if let Some(failure) = answer.failure() {
        return Some(failure);
    }
    clone_message(answer.clones(), scan.change, &scan.facts.guide)
}

/// The failure that `clones` make: each clone, or with `change` only the clones that it touches.
fn clone_message(clones: Vec<Clone>, change: Option<&Change>, guide: &str) -> Option<String> {
    let total = clones.len();
    let clones: Vec<Clone> = match change {
        None => clones,
        Some(change) => clones
            .into_iter()
            .filter(|clone| clone.places.iter().any(|place| change.touches(&place.path, place.start, place.end)))
            .collect(),
    };
    if clones.is_empty() {
        return None;
    }
    let mut message = match change {
        None => format!("accio found {} copy-paste clones.", clones.len()),
        Some(change) => format!(
            "accio found {} copy-paste clones with a line of the change since {}.",
            clones.len(),
            change.base
        ),
    };
    message.push_str(" Remove each one by an extraction.");
    if !guide.is_empty() {
        message.push(' ');
        message.push_str(guide);
    }
    for clone in &clones {
        let _ = write!(message, "\n{clone}");
    }
    if total > clones.len() {
        let _ = write!(
            message,
            "\n{} more clones have no line of the change. The check without --changed lists them.",
            total - clones.len()
        );
    }
    Some(message)
}

/// The failure of the marker case: a file of the scope holds a clone marker that is not valid.
fn marker_failure(files: &[PathBuf], root: &Path) -> Option<String> {
    let mut violations = Vec::new();
    for file in files {
        let Ok(text) = fs::read_to_string(file) else {
            continue;
        };
        let name = file.strip_prefix(root).unwrap_or(file).display().to_string();
        violations.extend(markers::check(&text).into_iter().map(|violation| format!("{name}:{violation}")));
    }
    if violations.is_empty() {
        None
    } else {
        Some(format!(
            "{} clone markers are not valid:\n{}",
            violations.len(),
            violations.join("\n")
        ))
    }
}

/// The failure of the test file case: a Rust test file of the scope has more lines than the Rust code style allows.
fn test_file_failure(files: &[PathBuf], root: &Path) -> Option<String> {
    let mut long = Vec::new();
    for file in files {
        let name = file.strip_prefix(root).unwrap_or(file);
        if !test_files::is_test_file(name) {
            continue;
        }
        let Ok(text) = fs::read_to_string(file) else {
            continue;
        };
        if let Some(lines) = test_files::excess_lines(&text) {
            long.push(format!("{}: {lines} lines", name.display()));
        }
    }
    if long.is_empty() {
        None
    } else {
        Some(format!(
            "{} Rust test files have more than {} lines. Split each one by topic, see the tests section of \
             community/.agents/skills/code-style/references/rust/rust.md:\n{}",
            long.len(),
            test_files::MAX_LINES,
            long.join("\n")
        ))
    }
}

/// The root of the repository that holds the anchor file: its resolved path without its path inside the repository.
pub(crate) fn root_of(config_file: &Path, config_path: &str) -> io::Result<PathBuf> {
    let mut root = config_file;
    for _ in Path::new(config_path).components() {
        root = root
            .parent()
            .ok_or_else(|| io::Error::other(format!("{} does not end with {config_path}", config_file.display())))?;
    }
    if root.join(config_path) == config_file {
        Ok(root.to_path_buf())
    } else {
        Err(io::Error::other(format!(
            "{} does not end with {config_path}",
            config_file.display()
        )))
    }
}

pub(crate) fn resolve(runfiles: &Runfiles, rlocation_path: &str) -> io::Result<PathBuf> {
    runfiles
        .rlocation(rlocation_path)
        .ok_or_else(|| io::Error::other(format!("cannot resolve the runfile {rlocation_path}")))
}

pub(crate) fn env_var(name: &str) -> io::Result<String> {
    env::var(name).map_err(|error| io::Error::other(format!("the rule sets {name}: {error}")))
}

/// The JUnit report of the cases in the form of a Rust test: one suite named `suite`, the label of the target, and all
/// cases under one class.
fn junit_report(suite: &str, class: &str, cases: &[Case]) -> String {
    let failures = cases.iter().filter(|case| case.failure.is_some()).count();
    let mut xml = String::from("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    let _ = writeln!(xml, "<testsuites tests=\"{}\" failures=\"{failures}\">", cases.len());
    let _ = writeln!(
        xml,
        "  <testsuite name=\"{}\" tests=\"{}\" failures=\"{failures}\">",
        xml_text(suite),
        cases.len()
    );
    for case in cases {
        let head = format!("    <testcase classname=\"{}\" name=\"{}\"", xml_text(class), xml_text(&case.name));
        match &case.failure {
            None => {
                let _ = writeln!(xml, "{head}/>");
            }
            Some(failure) => {
                let first = failure.lines().next().unwrap_or_default();
                let _ = writeln!(
                    xml,
                    "{head}>\n      <failure message=\"{}\">{}</failure>\n    </testcase>",
                    xml_text(first),
                    xml_text(failure)
                );
            }
        }
    }
    xml.push_str("  </testsuite>\n</testsuites>\n");
    xml
}

/// Text that XML 1.0 can hold between double quotes and in an element: the five markup characters as entities, and
/// no control character other than a tab or a line end.
fn xml_text(text: &str) -> String {
    text.chars()
        .filter(|&character| matches!(character, '\t' | '\n' | '\r') || !character.is_control())
        .fold(String::with_capacity(text.len()), |mut out, character| {
            match character {
                '&' => out.push_str("&amp;"),
                '<' => out.push_str("&lt;"),
                '>' => out.push_str("&gt;"),
                '"' => out.push_str("&quot;"),
                '\'' => out.push_str("&apos;"),
                _ => out.push(character),
            }
            out
        })
}

#[cfg(test)]
mod tests;
