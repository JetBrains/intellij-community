// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The command line of the runner, which `community/tools/code-gates.cmd` starts:
//! `code-gates.cmd <system> [--changed [--base <commit>] | --unused | --check | --index]`. `<system>` is the directory
//! of a `code-gates.json`, relative to the checkout root.
//!
//! The copy-paste check, the default, runs `accio duplicates --match exact` over the scope of the facts file, see the
//! `scope` module, with the `guide` of the facts. When the facts have `duplicateRenamed`, a second scan with
//! `--match renamed` reads the production code of its languages, and the check passes only when both scans pass. `--check` runs `accio check` with the rules file of the system,
//! `code-rules.toml` in its directory, over the `checkScopes` of the facts. accio decides each failure and prints it:
//! TeamCity tests when `TEAMCITY_VERSION` is set, and text otherwise. The command passes the exit code of accio on.
//! Under TeamCity, a violation fails a test and accio exits 0. In text, a violation exits 4 and an answer without a
//! verdict exits 5. `--changed` limits the copy-paste check and, when `code-rules.toml` exists in the system directory,
//! the accio check to the change of the checkout: a clone fails only when a line of the change is in one of its places,
//! and `accio check --changed` checks the files of the change. A change of `code-rules.toml` can fail a file that the
//! change does not touch, so it runs the accio check over all `checkScopes`, as `--check` does. Both checks run
//! independently, and the command exits 0 only when both pass. `--base` names the commit that the change starts from, see the `change` module.
//!
//! `--unused` runs the unused check, see the `unused` module, and prints the failure of each case. `--index` runs no
//! check: it builds the accio index of the system for CI and prints its measures, see the `index` module. The accio
//! checks read the index that `ACCIO_GATE_INDEX` selects, see the `accio` module. On the prebuilt index, `--check`
//! also asks for a loaded library tier, `--libraries required`. The command starts accio through `accio.cmd`, so accio
//! needs no Bazel once its path is in the cache of the user. A run that could not start accio exits [`INFRA_EXIT`].
//!
//! The wrapper sets `BUILD_WORKSPACE_DIRECTORY` to the checkout root, as `bt.cmd` does: the path of the binary is in a
//! cache and says nothing about the checkout.

use crate::accio::{Accio, IndexSource};
use crate::change;
use crate::facts::{Facts, RULES_FILE_NAME};
use crate::finish;
use crate::index;
use crate::scope::Scope;
use crate::unused::{scope_args, unused_cases};
use std::env;
use std::error::Error;
use std::io;
use std::path::{Path, PathBuf};

/// The exit code of a run that could not check anything, as the polyglot wrappers use it.
pub(crate) const INFRA_EXIT: i32 = 78;

/// The exit code of an accio check that found a violation in text format.
const VIOLATION_EXIT: i32 = 4;

/// The variable that names the checkout root.
const ROOT_ENV_VAR: &str = "BUILD_WORKSPACE_DIRECTORY";

/// The variable that a TeamCity agent sets in a build.
pub(crate) const TEAMCITY_ENV_VAR: &str = "TEAMCITY_VERSION";

/// A limit above the clones and the violations of any scope of the repository, so a text answer lists each one. A
/// TeamCity answer lists each one without a limit.
const LIMIT: &str = "100000";

const USAGE: &str = "usage: code-gates.cmd <directory of a code-gates.json, relative to the checkout root> \
                     [--changed [--base <commit>] | --unused | --check | --index]";

/// The check that a run does.
#[derive(Debug, PartialEq, Eq, Clone)]
pub(crate) enum Gate {
    /// The copy-paste check, the default.
    CopyPaste,
    /// The copy-paste check and, when the system has a rules file, the accio check of the change since `base`,
    /// `--changed`, or since the merge base with `origin/master`.
    Changed { base: Option<String> },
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

/// The output of accio: TeamCity tests or text.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Format {
    TeamCity,
    Text,
}

impl Format {
    /// TeamCity tests when the variable of a TeamCity agent is set, text otherwise.
    fn from_env() -> Self {
        if env::var_os(TEAMCITY_ENV_VAR).is_some() {
            Self::TeamCity
        } else {
            Self::Text
        }
    }

    /// The arguments of the format: `--format teamcity`, or a text answer that lists each failure and exits with the
    /// verdict of the gate.
    fn args(self) -> Vec<String> {
        let args: &[&str] = match self {
            Self::TeamCity => &["--format", "teamcity"],
            Self::Text => &["--limit", LIMIT, "--format", "text"],
        };
        args.iter().map(|&arg| arg.to_owned()).collect()
    }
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
            "--changed" => gate = Gate::Changed { base: None },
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
        let Gate::Changed { base: slot } = &mut gate else {
            return Err(format!("--base goes with --changed\n{USAGE}"));
        };
        *slot = Some(base);
    }
    Ok(Request { system, gate })
}

/// Runs the check that `args` asks for and answers the exit code of the command.
pub(crate) fn run(args: &[String]) -> Result<i32, Box<dyn Error>> {
    let request = parse(args).map_err(io::Error::other)?;
    let root = PathBuf::from(env::var_os(ROOT_ENV_VAR).ok_or_else(|| {
        io::Error::other(format!(
            "{ROOT_ENV_VAR} is not set; run the command through community/tools/code-gates.cmd"
        ))
    })?);
    let system = root.join(&request.system);
    let facts = Facts::of_system(&system)?;
    let wrapper = tools_dir(&root).join("accio.cmd");
    let index = IndexSource::from_env()?;
    let format = Format::from_env();
    let duplicates = |base: Option<&str>| -> Result<i32, Box<dyn Error>> {
        let scope = Scope::of(&system, &facts)?;
        let accio = Accio::of_duplicates(&wrapper, &root, index, &facts, scope.closure(&root));
        let exact = accio.run(&duplicates_args(&scope, None, &facts.guide, base, format))?;
        let Some(renamed) = &facts.duplicate_renamed else {
            return Ok(exact);
        };
        let scope = Scope::of_languages(&system, &facts, &renamed.languages)?;
        let renamed = accio.run(&duplicates_args(&scope, Some(renamed.min_tokens), &facts.guide, base, format))?;
        Ok(combine_exit_codes(exact, renamed))
    };
    match &request.gate {
        Gate::CopyPaste => duplicates(None),
        Gate::Changed { base } => {
            let base = change::base(&root, base.as_deref())?;
            let duplicates_code = duplicates(Some(&base))?;
            let rules = system.join(RULES_FILE_NAME);
            if rules.is_file() {
                let check_base = (!change::holds(&root, &base, &rules)?).then_some(base.as_str());
                let check_code =
                    Accio::of_system(&wrapper, &root, index, &facts).run(&check_args(&system, &facts, check_base, index, format))?;
                Ok(combine_exit_codes(duplicates_code, check_code))
            } else {
                Ok(duplicates_code)
            }
        }
        Gate::Check => Accio::of_system(&wrapper, &root, index, &facts).run(&check_args(&system, &facts, None, index, format)),
        Gate::Unused => {
            let cases = unused_cases(&Accio::of_system(&wrapper, &root, index, &facts), &system, &facts);
            let passed = finish(&request.system, &request.system, &cases)?;
            if passed {
                println!("{}: {} checks passed", request.system, cases.len());
            }
            Ok(i32::from(!passed))
        }
        Gate::Index => Ok(i32::from(!index::run(&wrapper, &root, &request.system, &facts)?)),
    }
}

/// The arguments of `accio duplicates` for the scope `scope`: exact clones without a baseline, the guide `guide` in
/// each failure, and the change since `base` when there is one. With `renamed_min_tokens`, the clones are the ones of
/// production code with at least that many tokens, whose names and literals can differ. A text answer exits 4 on a clone or
/// a broken marker.
pub(crate) fn duplicates_args(
    scope: &Scope,
    renamed_min_tokens: Option<u32>,
    guide: &str,
    base: Option<&str>,
    format: Format,
) -> Vec<String> {
    let mut args = vec!["duplicates".to_owned()];
    args.extend(scope.args());
    if let Some(min_tokens) = renamed_min_tokens {
        args.extend(["--match", "renamed", "--no-tests", "--min-tokens"].map(str::to_owned));
        args.push(min_tokens.to_string());
    } else {
        args.extend(["--match", "exact"].map(str::to_owned));
    }
    args.push("--no-baseline".to_owned());
    if !guide.is_empty() {
        args.extend(["--guide".to_owned(), guide.to_owned()]);
    }
    if let Some(base) = base {
        args.extend(["--changed".to_owned(), "--base".to_owned(), base.to_owned()]);
    }
    args.extend(format.args());
    if format == Format::Text {
        args.push("--exit-code".to_owned());
    }
    args
}

/// Combines the exit codes of two independent checks: `0` only when both return `0`; any non-zero, non-violation
/// exit code takes precedence over [`VIOLATION_EXIT`].
pub(crate) const fn combine_exit_codes(first: i32, second: i32) -> i32 {
    match (first, second) {
        (0, 0) => 0,
        (code, _) | (_, code) if code != 0 && code != VIOLATION_EXIT => code,
        _ => VIOLATION_EXIT,
    }
}

/// The arguments of `accio check` for the system in the directory `system`: its rules file, the `checkScopes` of
/// its facts, and the change since `base` when there is one. The prebuilt index of CI needs its library tier, so an
/// index without one gives no verdict.
pub(crate) fn check_args(system: &Path, facts: &Facts, base: Option<&str>, index: IndexSource, format: Format) -> Vec<String> {
    let mut args = vec![
        "check".to_owned(),
        "--rules".to_owned(),
        system.join(RULES_FILE_NAME).display().to_string(),
    ];
    args.extend(scope_args(system, &facts.check_scopes));
    if let Some(base) = base {
        args.extend(["--changed".to_owned(), "--base".to_owned(), base.to_owned()]);
    }
    if index == IndexSource::Prebuilt {
        args.extend(["--libraries", "required"].map(str::to_owned));
    }
    args.extend(format.args());
    args
}

/// The directory of the polyglot wrappers: `community/tools` of an Ultimate checkout, `tools` of a Community one.
pub(crate) fn tools_dir(root: &Path) -> PathBuf {
    let ultimate = root.join("community").join("tools");
    if ultimate.is_dir() { ultimate } else { root.join("tools") }
}

#[cfg(test)]
mod tests;
