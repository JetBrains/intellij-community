// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The runner of `community/tools/code-gates.cmd`, see the `cli` module, and of `accio_unused_test` (`defs.bzl`), see
//! the `unused` module.
//!
//! The command line runs the copy-paste check and the accio check of a system: it runs accio, and accio prints the
//! TeamCity tests or the text of each failure. The command line also runs the unused check, and it builds the accio
//! index that CI gives to the gates, see the `index` module.
//!
//! The rule of `accio_unused_test` sets its own variable, which selects the test. The test reads the checkout through
//! its anchor file, see the `accio` module, and writes a JUnit report at `XML_OUTPUT_FILE`.

mod accio;
mod change;
mod cli;
mod facts;
mod index;
mod scope;
mod unused;

use crate::facts::Facts;
use runfiles::Runfiles;
use std::error::Error;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process::{self, Command, Stdio};
use std::{env, fmt::Write as _};

/// The variable of Bazel that holds the label of the test target, which names the suite of the report.
const TARGET_ENV_VAR: &str = "TEST_TARGET";

/// Where Bazel wants the report.
const REPORT_ENV_VAR: &str = "XML_OUTPUT_FILE";

/// The outcome of one case: `None` when it passed, or the reason of its failure.
struct Case {
    name: String,
    failure: Option<String>,
}

fn main() {
    let (result, error_code) = if env::var_os(unused::ACCIO_ENV_VAR).is_some() {
        (unused::run().map(|passed| i32::from(!passed)), 1)
    } else {
        (cli::run(&env::args().skip(1).collect::<Vec<_>>()), cli::INFRA_EXIT)
    };
    match result {
        Ok(code) => process::exit(code),
        Err(error) => {
            eprintln!("code-gates: {error}");
            process::exit(error_code);
        }
    }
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
