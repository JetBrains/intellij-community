// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The command line of the runner, which `community/tools/code-gates.cmd` starts:
//! `code-gates.cmd <system> [--unused | --check]`. `<system>` is the directory of a `.jscpd.json`, relative to the
//! checkout root.
//!
//! The command runs the same cases as the Bazel tests, with no Bazel: the copy-paste check by default, the unused check
//! with `--unused`, and the accio check with `--check`. It always reads the checkout. It starts jscpd through
//! `jscpd.cmd` and accio through `accio.cmd`, so neither tool needs Bazel once its path is in the cache of the user. It prints the failure of each
//! case, as the test does, and writes no JUnit report. The exit code is 0 when every case passes, 1 when a case fails,
//! and [`INFRA_EXIT`] when the command could not run.
//!
//! The wrapper sets `BUILD_WORKSPACE_DIRECTORY` to the checkout root, as `bt.cmd` does: the path of the binary is in a
//! cache and says nothing about the checkout.

use crate::check::check_cases;
use crate::facts::Facts;
use crate::unused::unused_cases;
use crate::{Case, CaseNames, Scan, copy_paste_cases, finish, wrapper_command};
use std::env;
use std::error::Error;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process;

/// The exit code of a run that could not check anything, as `jscpd.cmd` uses it.
pub(crate) const INFRA_EXIT: i32 = 78;

/// The variable that names the checkout root.
const ROOT_ENV_VAR: &str = "BUILD_WORKSPACE_DIRECTORY";

/// The name of the jscpd configuration in the directory of a system.
const CONFIG_NAME: &str = ".jscpd.json";

/// The case names of the command line: the defaults of `code_gates`, which the Bazel tests of most systems keep.
const CLONE_CASE: &str = "noCopyPasteClone";
const MARKER_CASE: &str = "everyCloneMarkerStatesItsReasonAndEnds";
const TEST_FILE_CASE: &str = "everyRustTestFileHasAtMost1000Lines";
const UNUSED_CASE: &str = "noUnusedDeclaration";
const CHECK_CASE: &str = "everyRuleIsCheckedOnAFullIndex";

const USAGE: &str = "usage: code-gates.cmd <directory of a .jscpd.json, relative to the checkout root> [--unused | --check]";

/// The check that a run does.
#[derive(Debug, PartialEq, Eq, Clone, Copy)]
pub(crate) enum Gate {
    /// The copy-paste check, the default.
    CopyPaste,
    /// The unused check, `--unused`.
    Unused,
    /// The accio check, `--check`.
    Check,
}

/// What the command line asks for.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Request {
    /// The directory of the system, relative to the checkout root.
    pub(crate) system: String,
    pub(crate) gate: Gate,
}

/// Reads the arguments: one system directory, and at most one of the flags `--unused` and `--check` before or after
/// it.
pub(crate) fn parse(args: &[String]) -> Result<Request, String> {
    let mut system = None;
    let mut gate = Gate::CopyPaste;
    for arg in args {
        match arg.as_str() {
            flag @ ("--unused" | "--check") if gate != Gate::CopyPaste => {
                return Err(format!("one check only, got also {flag}\n{USAGE}"));
            }
            "--unused" => gate = Gate::Unused,
            "--check" => gate = Gate::Check,
            "-h" | "--help" => return Err(USAGE.to_owned()),
            flag if flag.starts_with('-') => return Err(format!("unknown option {flag}\n{USAGE}")),
            directory if system.is_none() => system = Some(directory.trim_end_matches(['/', '\\']).to_owned()),
            extra => return Err(format!("one system only, got also {extra}\n{USAGE}")),
        }
    }
    let system = system.filter(|system| !system.is_empty()).ok_or_else(|| USAGE.to_owned())?;
    Ok(Request { system, gate })
}

/// Runs the check that `args` asks for, prints its failures, and answers whether every case passed.
pub(crate) fn run(args: &[String]) -> Result<bool, Box<dyn Error>> {
    let request = parse(args).map_err(io::Error::other)?;
    let root = PathBuf::from(env::var_os(ROOT_ENV_VAR).ok_or_else(|| {
        io::Error::other(format!(
            "{ROOT_ENV_VAR} is not set; run the command through community/tools/code-gates.cmd"
        ))
    })?);
    let system = root.join(&request.system);
    let config_file = system.join(CONFIG_NAME);
    if !config_file.is_file() {
        return Err(io::Error::other(format!("{} has no {CONFIG_NAME}", system.display())).into());
    }
    let facts = Facts::of_system(&system)?;
    let tools = tools_dir(&root);
    let accio = tools.join("accio.cmd");
    let cases = match request.gate {
        Gate::CopyPaste => copy_paste(&tools.join("jscpd.cmd"), &root, &config_file, &facts.guide)?,
        Gate::Unused => unused_cases(&accio, &root, &system, &facts.unused_scopes, UNUSED_CASE, &facts.unused_guide),
        Gate::Check => check_cases(&accio, &root, &system, CHECK_CASE, &facts.check_guide),
    };
    let passed = finish(&request.system, &cases)?;
    if passed {
        println!("{}: {} checks passed", request.system, cases.len());
    }
    Ok(passed)
}

/// The cases of the copy-paste check of the checkout, with a work directory of its own.
fn copy_paste(jscpd: &Path, root: &Path, config_file: &Path, guide: &str) -> Result<Vec<Case>, Box<dyn Error>> {
    let work = env::temp_dir().join(format!("code-gates-{}", process::id()));
    fs::create_dir_all(&work)?;
    let scan = Scan {
        config_file,
        root,
        work: &work,
        working_copy: true,
        guide,
    };
    let names = CaseNames {
        clone: CLONE_CASE.to_owned(),
        marker: MARKER_CASE.to_owned(),
        test_file: TEST_FILE_CASE.to_owned(),
    };
    let cases = copy_paste_cases(wrapper_command(jscpd, root), &scan, names);
    let _ = fs::remove_dir_all(&work);
    cases
}

/// The directory of the polyglot wrappers: `community/tools` of an Ultimate checkout, `tools` of a Community one.
pub(crate) fn tools_dir(root: &Path) -> PathBuf {
    let ultimate = root.join("community").join("tools");
    if ultimate.is_dir() { ultimate } else { root.join("tools") }
}

#[cfg(test)]
mod tests;
