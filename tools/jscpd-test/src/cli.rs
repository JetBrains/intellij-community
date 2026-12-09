// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The command line of the runner, which `community/tools/code-gates.cmd` starts:
//! `code-gates.cmd <system> [--changed [--base <commit>] | --unused | --check | --index]`. `<system>` is the directory
//! of a `.jscpd.json`, relative to the checkout root.
//!
//! The command runs the same cases as the Bazel tests, with no Bazel: the copy-paste check by default, the unused check
//! with `--unused`, and the accio check with `--check`. `--changed` limits the copy-paste check to the change of the
//! checkout, see the `change` module: a clone fails it only when a line of the change is in one of its places. So the
//! check of a change stays green when only the clones of other work are in the checkout. `--base` names the commit that
//! the change starts from. The accio checks read the index that `ACCIO_GATE_INDEX` selects, as the tests do, see the
//! `accio` module. `--index` runs no check: it builds the accio index of the system for CI and prints its measures, see
//! the `index` module. It always reads the checkout. It starts jscpd through
//! `jscpd.cmd` and accio through `accio.cmd`, so neither tool needs Bazel once its path is in the cache of the user. It prints the failure of each
//! case, as the test does, and writes no JUnit report. The exit code is 0 when every case passes, 1 when a case fails,
//! and [`INFRA_EXIT`] when the command could not run.
//!
//! The wrapper sets `BUILD_WORKSPACE_DIRECTORY` to the checkout root, as `bt.cmd` does: the path of the binary is in a
//! cache and says nothing about the checkout.

use crate::accio::{Accio, GATE_INDEX_ENV_VAR, IndexSource};
use crate::change::Change;
use crate::check::check_cases;
use crate::facts::Facts;
use crate::index;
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

const USAGE: &str = "usage: code-gates.cmd <directory of a .jscpd.json, relative to the checkout root> \
                     [--changed [--base <commit>] | --unused | --check | --index]";

/// The check that a run does.
#[derive(Debug, PartialEq, Eq, Clone)]
pub(crate) enum Gate {
    /// The copy-paste check, the default.
    CopyPaste,
    /// The copy-paste check of the change since `base`, `--changed`, or since the merge base with `master`.
    CopyPasteOfChange { base: Option<String> },
    /// The unused check, `--unused`.
    Unused,
    /// The accio check, `--check`.
    Check,
    /// The build of the accio index for CI, `--index`.
    Index,
}

/// What the command line asks for.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Request {
    /// The directory of the system, relative to the checkout root.
    pub(crate) system: String,
    pub(crate) gate: Gate,
}

/// Reads the arguments: one system directory, and at most one of the flags `--changed`, `--unused`, `--check` and
/// `--index` before or after it. `--base <commit>` goes with `--changed`.
pub(crate) fn parse(args: &[String]) -> Result<Request, String> {
    let mut system = None;
    let mut gate = Gate::CopyPaste;
    let mut base = None;
    let mut args = args.iter();
    while let Some(arg) = args.next() {
        match arg.as_str() {
            flag @ ("--changed" | "--unused" | "--check" | "--index") if gate != Gate::CopyPaste => {
                return Err(format!("one check only, got also {flag}\n{USAGE}"));
            }
            "--changed" => gate = Gate::CopyPasteOfChange { base: None },
            "--unused" => gate = Gate::Unused,
            "--check" => gate = Gate::Check,
            "--index" => gate = Gate::Index,
            "--base" => match args.next() {
                Some(commit) if base.is_none() && !commit.starts_with('-') => base = Some(commit.clone()),
                _ => return Err(format!("--base takes one commit\n{USAGE}")),
            },
            "-h" | "--help" => return Err(USAGE.to_owned()),
            flag if flag.starts_with('-') => return Err(format!("unknown option {flag}\n{USAGE}")),
            directory if system.is_none() => system = Some(directory.trim_end_matches(['/', '\\']).to_owned()),
            extra => return Err(format!("one system only, got also {extra}\n{USAGE}")),
        }
    }
    let system = system.filter(|system| !system.is_empty()).ok_or_else(|| USAGE.to_owned())?;
    if let Some(base) = base {
        let Gate::CopyPasteOfChange { base: slot } = &mut gate else {
            return Err(format!("--base goes with --changed\n{USAGE}"));
        };
        *slot = Some(base);
    }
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
    let wrapper = tools.join("accio.cmd");
    let jscpd = tools.join("jscpd.cmd");
    let accio = || -> Result<Accio, Box<dyn Error>> {
        let index = IndexSource::parse(env::var(GATE_INDEX_ENV_VAR).ok().as_deref()).map_err(io::Error::other)?;
        Ok(Accio {
            index,
            closure: facts.index.closure.clone(),
            ..Accio::shared(&wrapper, &root)
        })
    };
    let cases = match &request.gate {
        Gate::CopyPaste => copy_paste(&jscpd, &root, &config_file, &facts.guide, None)?,
        Gate::CopyPasteOfChange { base } => {
            let change = Change::of_checkout(&root, &request.system, base.as_deref())?;
            copy_paste(&jscpd, &root, &config_file, &facts.guide, Some(&change))?
        }
        Gate::Unused => unused_cases(&accio()?, &system, &facts, UNUSED_CASE),
        Gate::Check => check_cases(&accio()?, &system, &facts.check_guide),
        Gate::Index => return index::run(&wrapper, &root, &request.system, &facts),
    };
    let passed = finish(&request.system, &request.system, &cases)?;
    if passed {
        println!("{}: {} checks passed", request.system, cases.len());
    }
    Ok(passed)
}

/// The cases of the copy-paste check of the checkout, or of its `change`, with a work directory of its own.
fn copy_paste(jscpd: &Path, root: &Path, config_file: &Path, guide: &str, change: Option<&Change>) -> Result<Vec<Case>, Box<dyn Error>> {
    let work = env::temp_dir().join(format!("code-gates-{}", process::id()));
    fs::create_dir_all(&work)?;
    let scan = Scan {
        config_file,
        root,
        work: &work,
        working_copy: true,
        guide,
        change,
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
