// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The command line of the runner, which `community/tools/code-gates.cmd` starts:
//! `code-gates.cmd <system> [--changed [--base <commit>] | --unused | --check | --index]`. `<system>` is the directory
//! of a `code-gates.json`, relative to the checkout root.
//!
//! The command runs the same cases as the Bazel tests, with no Bazel: the copy-paste check by default, the unused check
//! with `--unused`, and the accio check with `--check`. `--changed` limits the copy-paste check to the change of the
//! checkout, see the `change` module: a clone fails it only when a line of the change is in one of its places, as
//! `accio duplicates --changed` decides. So the
//! check of a change stays green when only the clones of other work are in the checkout. `--base` names the commit that
//! the change starts from. The accio checks read the index that `ACCIO_GATE_INDEX` selects, as the tests do, see the
//! `accio` module. `--index` runs no check: it builds the accio index of the system for CI and prints its measures, see
//! the `index` module. It always reads the checkout. It starts accio through `accio.cmd`, so accio needs no Bazel once
//! its path is in the cache of the user. It prints the failure of each case, as the test does, and writes no JUnit report. The exit code is 0 when every case passes, 1 when a case fails,
//! and [`INFRA_EXIT`] when the command could not run.
//!
//! The wrapper sets `BUILD_WORKSPACE_DIRECTORY` to the checkout root, as `bt.cmd` does: the path of the binary is in a
//! cache and says nothing about the checkout.

use crate::accio::{Accio, IndexSource};
use crate::change::Change;
use crate::check::check_cases;
use crate::facts::Facts;
use crate::index;
use crate::unused::unused_cases;
use crate::{Scan, copy_paste_cases, finish};
use std::env;
use std::error::Error;
use std::io;
use std::path::{Path, PathBuf};

/// The exit code of a run that could not check anything, as the polyglot wrappers use it.
pub(crate) const INFRA_EXIT: i32 = 78;

/// The variable that names the checkout root.
const ROOT_ENV_VAR: &str = "BUILD_WORKSPACE_DIRECTORY";

const USAGE: &str = "usage: code-gates.cmd <directory of a code-gates.json, relative to the checkout root> \
                     [--changed [--base <commit>] | --unused | --check | --index]";

/// The check that a run does.
#[derive(Debug, PartialEq, Eq, Clone)]
pub(crate) enum Gate {
    /// The copy-paste check, the default.
    CopyPaste,
    /// The copy-paste check of the change since `base`, `--changed`, or since the merge base with `origin/master`.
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
    let facts = Facts::of_system(&system)?;
    let wrapper = tools_dir(&root).join("accio.cmd");
    let accio = || IndexSource::from_env().map(|index| Accio::of_system(&wrapper, &root, index, &facts));
    let copy_paste = |change: Option<&Change>| -> Result<_, Box<dyn Error>> {
        let scan = Scan {
            root: &root,
            system: &system,
            facts: &facts,
            index: IndexSource::from_env()?,
            change,
        };
        copy_paste_cases(&wrapper, &scan)
    };
    let cases = match &request.gate {
        Gate::CopyPaste => copy_paste(None)?,
        Gate::CopyPasteOfChange { base } => {
            let change = Change::of_checkout(&root, &request.system, base.as_deref())?;
            copy_paste(Some(&change))?
        }
        Gate::Unused => unused_cases(&accio()?, &system, &facts),
        Gate::Check => check_cases(&accio()?, &system, &facts.check_guide),
        Gate::Index => return index::run(&wrapper, &root, &request.system, &facts),
    };
    let passed = finish(&request.system, &request.system, &cases)?;
    if passed {
        println!("{}: {} checks passed", request.system, cases.len());
    }
    Ok(passed)
}

/// The directory of the polyglot wrappers: `community/tools` of an Ultimate checkout, `tools` of a Community one.
pub(crate) fn tools_dir(root: &Path) -> PathBuf {
    let ultimate = root.join("community").join("tools");
    if ultimate.is_dir() { ultimate } else { root.join("tools") }
}

#[cfg(test)]
mod tests;
