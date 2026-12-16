// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The input of an accio test, and a query of `community/tools/accio.cmd` in the checkout, which the checks of the
//! runner share. A gate either asks a query and reads its JSON answer, see [`Accio::ask`], or runs accio and passes its
//! output and its exit code on, see [`Accio::run`].
//!
//! A query reads one of two indexes, see [`IndexSource`]. By default it reads the index home of the user, and a query
//! without an answer builds the index and asks again. With `ACCIO_GATE_INDEX=prebuilt`, it reads the index that
//! `code-gates.cmd <system> --index` built before, see the `index` module, and it never builds an index. The closure
//! and the gate of the facts name that index, and the runner sets both variables of accio for each command that it
//! starts, see [`Accio::command`]. On the index home of the user, the copy-paste check reads the index of the whole
//! checkout when there is one, and an index of its scope alone otherwise, see [`Accio::of_duplicates`].

use crate::facts::Facts;
use crate::{env_var, resolve, root_of, rule_facts, wrapper_command};
use runfiles::Runfiles;
use std::env;
use std::error::Error;
use std::io::{self, Write as _};
use std::path::{Path, PathBuf};
use std::process::{Command, Output};

/// The variable that selects the index of a query, see [`IndexSource::parse`].
pub(crate) const GATE_INDEX_ENV_VAR: &str = "ACCIO_GATE_INDEX";

/// The value of [`GATE_INDEX_ENV_VAR`] that selects [`IndexSource::Prebuilt`].
const PREBUILT: &str = "prebuilt";

/// The variable of accio that names the directories of a partial index, see `accio index --help`.
const CLOSURE_ENV_VAR: &str = "ACCIO_CLOSURE";

/// The variable of accio that names the queries of a gate on a partial index, see `accio index --help`.
const GATE_ENV_VAR: &str = "ACCIO_GATE";

/// The variable of accio that stops a query from a build, a wait for a build, or a refresh of the index.
const NO_BUILD_ENV_VAR: &str = "ACCIO_NO_BUILD";

/// The variable of accio that takes the checkout as its HEAD with nothing dirty, for a CI checkout that nothing edits:
/// neither the build nor a query runs `git status`, and no watcher starts.
const TRUST_CHECKOUT_ENV_VAR: &str = "ACCIO_TRUST_CHECKOUT";

/// The variable of accio that builds the index without semantic search when it is `0`: no documents, embeddings or
/// history of commits, and no embedding model. No query of the gates ranks by meaning.
const SEMANTIC_ENV_VAR: &str = "ACCIO_SEMANTIC";

/// The exit code of a query without a usable index. The answer is on the standard output: `available` is false, and
/// `note` gives the reason.
const NO_INDEX_EXIT: i32 = 3;

/// The input that the rule of an accio test gives in its variables. Each variable is the prefix of the rule and a
/// suffix: `ACCIO`, the runfiles path of `community/tools/accio.cmd`; `ANCHOR` and `ANCHOR_PATH`, the runfiles path of
/// the anchor file and its path inside its repository; `FACTS`, the runfiles path of the facts file.
pub(crate) struct RuleInput {
    /// The wrapper `accio.cmd` of the checkout.
    pub(crate) accio: PathBuf,
    /// The checkout that holds the anchor file.
    pub(crate) root: PathBuf,
    /// The directory of the anchor file, which is the directory of the system.
    pub(crate) system: PathBuf,
    pub(crate) facts: Facts,
}

impl RuleInput {
    /// Reads the variables of the rule with `prefix`, such as `ACCIO_UNUSED_TEST_`. The test reads the checkout, so the
    /// links of the wrapper and of the anchor in the runfiles resolve to it.
    pub(crate) fn read(prefix: &str) -> Result<Self, Box<dyn Error>> {
        let variable = |suffix: &str| env_var(&format!("{prefix}{suffix}"));
        let runfiles = Runfiles::create()?;
        let accio = fscopy::resolve_links(&resolve(&runfiles, &variable("ACCIO")?)?)?;
        let anchor = fscopy::resolve_links(&resolve(&runfiles, &variable("ANCHOR")?)?)?;
        let root = root_of(&anchor, &variable("ANCHOR_PATH")?)?;
        let system = anchor.parent().unwrap_or(&root).to_path_buf();
        Ok(Self {
            accio,
            facts: rule_facts(&runfiles, &format!("{prefix}FACTS"))?,
            root,
            system,
        })
    }

    /// The accio of the checkout of the test, with the index that [`GATE_INDEX_ENV_VAR`] selects.
    pub(crate) fn accio(&self) -> Result<Accio, Box<dyn Error>> {
        Ok(Accio::of_system(&self.accio, &self.root, IndexSource::from_env()?, &self.facts))
    }
}

/// The index that a query reads.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum IndexSource {
    /// The index of the checkout in the index home of the user. A query without an answer builds the index and asks
    /// again.
    Shared,
    /// The index that `code-gates.cmd <system> --index` built in `ACCIO_HOME`, with the closure of the facts. A query
    /// never builds, waits for or refreshes an index, and an answer without an index is an answer.
    Prebuilt,
}

impl IndexSource {
    /// The index that the value of [`GATE_INDEX_ENV_VAR`] selects: [`Self::Prebuilt`] for `prebuilt`, and
    /// [`Self::Shared`] without a value.
    pub(crate) fn parse(value: Option<&str>) -> Result<Self, String> {
        match value {
            None | Some("") => Ok(Self::Shared),
            Some(PREBUILT) => Ok(Self::Prebuilt),
            Some(other) => Err(format!("{GATE_INDEX_ENV_VAR} is {other}, and only {PREBUILT} or no value is known")),
        }
    }

    /// The index that [`GATE_INDEX_ENV_VAR`] of the process selects.
    pub(crate) fn from_env() -> io::Result<Self> {
        Self::parse(env::var(GATE_INDEX_ENV_VAR).ok().as_deref()).map_err(io::Error::other)
    }
}

/// The wrapper `accio.cmd` of a checkout, and the index that its queries read.
pub(crate) struct Accio {
    pub(crate) wrapper: PathBuf,
    /// The checkout root, where each command runs.
    pub(crate) root: PathBuf,
    pub(crate) index: IndexSource,
    /// The closure of the prebuilt index, see `IndexFacts::closure`.
    pub(crate) closure: String,
    /// The gate of the prebuilt index, see [`Facts::index_gate`].
    pub(crate) gate: String,
}

impl Accio {
    /// The accio of the checkout `root` with the index home of the user.
    pub(crate) fn shared(wrapper: &Path, root: &Path) -> Self {
        Self {
            wrapper: wrapper.to_path_buf(),
            root: root.to_path_buf(),
            index: IndexSource::Shared,
            closure: String::new(),
            gate: String::new(),
        }
    }

    /// The accio of the checkout `root` with the index `index`, and with the closure and the gate of the facts of the
    /// system for a prebuilt index. The index home of the user gives the index of the whole checkout.
    pub(crate) fn of_system(wrapper: &Path, root: &Path, index: IndexSource, facts: &Facts) -> Self {
        let shared = Self::shared(wrapper, root);
        if index == IndexSource::Shared {
            return shared;
        }
        Self {
            index,
            closure: facts.index.closure.clone(),
            gate: facts.index_gate(),
            ..shared
        }
    }

    /// The accio of the copy-paste check of a system. A prebuilt index is the index of the facts, as for the other
    /// checks. On the index home of the user, the check reads the index of the whole checkout when accio has one, as
    /// the other checks do: a developer keeps that index, and accio refreshes it for the query. Without it, such as on
    /// a CI agent of a broad Bazel run, the closure is `closure`, the directories of the scope of the check, and the
    /// gate is the query of the check alone, see `Facts::duplicates_gate`. That index holds only the files of the scope
    /// and the build files, so its build takes seconds of CPU, not the minutes of the index of the whole checkout.
    pub(crate) fn of_duplicates(wrapper: &Path, root: &Path, index: IndexSource, facts: &Facts, closure: String) -> Self {
        if index == IndexSource::Prebuilt {
            return Self::of_system(wrapper, root, index, facts);
        }
        let shared = Self::shared(wrapper, root);
        if shared.has_index() {
            return shared;
        }
        Self {
            closure,
            gate: facts.duplicates_gate(),
            ..shared
        }
    }

    /// Whether accio has an index of the checkout, by `accio stats`, which builds none under `ACCIO_NO_BUILD`. A
    /// failed probe answers false, so the check builds the small index of its scope.
    fn has_index(&self) -> bool {
        self.command()
            .env(NO_BUILD_ENV_VAR, "1")
            .args(["stats", "--format", "json"])
            .output()
            .is_ok_and(|output| output.status.success() && is_indexed(&String::from_utf8_lossy(&output.stdout)))
    }

    /// A command of the wrapper, without arguments. A command of a closure index names its closure and its gate, and
    /// that index has no semantic search, so that its build loads no embedding model and a query writes no documents.
    /// accio keeps the index of each closure and gate apart, so the build and each query of one index name the same
    /// values. A command of the prebuilt index also builds nothing unless it is `accio index`, and it trusts the
    /// checkout of CI, which nothing edits. The command keeps every other variable of the process: accio opens an
    /// index with the library environment of its process, such as `CARGO_HOME` and `RUST_SRC_PATH`, so a query must
    /// see the environment that built the index.
    pub(crate) fn command(&self) -> Command {
        let mut command = wrapper_command(&self.wrapper, &self.root);
        if self.index == IndexSource::Prebuilt {
            command.env(NO_BUILD_ENV_VAR, "1");
            command.env(TRUST_CHECKOUT_ENV_VAR, "1");
        }
        if self.index == IndexSource::Prebuilt || !self.closure.is_empty() {
            command.env(SEMANTIC_ENV_VAR, "0");
            for (variable, value) in [(CLOSURE_ENV_VAR, &self.closure), (GATE_ENV_VAR, &self.gate)] {
                if value.is_empty() {
                    command.env_remove(variable);
                } else {
                    command.env(variable, value);
                }
            }
        }
        command
    }

    /// Runs the query `args` and answers its standard output. An exit code of `answered` gives an answer, and 0 always
    /// does. With the shared index, a query without an answer builds the index and runs again. With the prebuilt
    /// index, the answer of a query without an index is an answer too, and a query runs once.
    pub(crate) fn ask(&self, args: &[String], answered: &[i32]) -> Result<String, Box<dyn Error>> {
        let query = args.first().map_or("accio", String::as_str);
        let gives_answer = |output: &Output| {
            let code = output.status.code();
            output.status.success()
                || code.is_some_and(|code| answered.contains(&code))
                || (self.index == IndexSource::Prebuilt && code == Some(NO_INDEX_EXIT))
        };
        let first = self.command().args(args).output()?;
        if gives_answer(&first) {
            return Ok(String::from_utf8(first.stdout)?);
        }
        if self.index == IndexSource::Prebuilt {
            return Err(failed(&format!("accio {query}"), &first).into());
        }
        let index = self.command().arg("index").output()?;
        if !index.status.success() {
            return Err(failed("accio index", &index).into());
        }
        let second = self.command().args(args).output()?;
        if !gives_answer(&second) {
            return Err(failed(&format!("accio {query}"), &second).into());
        }
        Ok(String::from_utf8(second.stdout)?)
    }

    /// Runs the gate `args`, prints its standard output and its standard error, and answers its exit code. With the
    /// shared index, a gate without an index builds the index and runs again. With the prebuilt index, the exit code
    /// of a gate without an index is the answer.
    pub(crate) fn run(&self, args: &[String]) -> Result<i32, Box<dyn Error>> {
        let mut output = self.command().args(args).output()?;
        if self.index == IndexSource::Shared && output.status.code() == Some(NO_INDEX_EXIT) {
            let index = self.command().arg("index").output()?;
            if !index.status.success() {
                return Err(failed("accio index", &index).into());
            }
            output = self.command().args(args).output()?;
        }
        io::stdout().write_all(&output.stdout)?;
        io::stderr().write_all(&output.stderr)?;
        let query = args.first().map_or("accio", String::as_str);
        output
            .status
            .code()
            .ok_or_else(|| io::Error::other(format!("accio {query} ended with {}", output.status)).into())
    }
}

/// Whether an answer of `accio stats --format json` states an index: `"indexed": true`.
pub(crate) fn is_indexed(json: &str) -> bool {
    serde_json::from_str::<serde_json::Value>(json).is_ok_and(|stats| stats["indexed"] == serde_json::Value::Bool(true))
}

fn failed(what: &str, output: &Output) -> io::Error {
    io::Error::other(format!(
        "{what} failed with {}:\n{}{}",
        output.status,
        String::from_utf8_lossy(&output.stdout),
        String::from_utf8_lossy(&output.stderr)
    ))
}

#[cfg(test)]
mod tests;
