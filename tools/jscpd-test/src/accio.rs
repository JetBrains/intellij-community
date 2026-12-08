// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The input of an accio test, and a query of `community/tools/accio.cmd` in the checkout, which the accio checks of the
//! runner share.

use crate::facts::Facts;
use crate::{env_var, resolve, root_of, rule_facts, wrapper_command};
use runfiles::Runfiles;
use std::error::Error;
use std::io;
use std::path::{Path, PathBuf};
use std::process::Output;

/// The input that the rule of an accio test gives in its variables. Each variable is the prefix of the rule and a
/// suffix: `ACCIO`, the runfiles path of `community/tools/accio.cmd`; `ANCHOR` and `ANCHOR_PATH`, the runfiles path of
/// the anchor file and its path inside its repository; `FACTS`, the runfiles path of the facts file; `CLASS` and
/// `CASE`, the class name and the name of the case of the answer.
pub(crate) struct RuleInput {
    /// The wrapper `accio.cmd` of the checkout.
    pub(crate) accio: PathBuf,
    /// The checkout that holds the anchor file.
    pub(crate) root: PathBuf,
    /// The directory of the anchor file, which is the directory of the system.
    pub(crate) system: PathBuf,
    pub(crate) facts: Facts,
    pub(crate) class: String,
    pub(crate) case: String,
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
            class: variable("CLASS")?,
            case: variable("CASE")?,
            root,
            system,
        })
    }
}

/// Runs the query `args` of the wrapper `accio` in `root` and answers its standard output. An exit code of `answered`
/// gives an answer, and 0 always does. A query without an answer, such as one without an index, builds the index and
/// runs again.
pub(crate) fn ask(accio: &Path, root: &Path, args: &[String], answered: &[i32]) -> Result<String, Box<dyn Error>> {
    let query = args.first().map_or("accio", String::as_str);
    let gives_answer = |output: &Output| output.status.success() || output.status.code().is_some_and(|code| answered.contains(&code));
    let first = wrapper_command(accio, root).args(args).output()?;
    if gives_answer(&first) {
        return Ok(String::from_utf8(first.stdout)?);
    }
    let index = wrapper_command(accio, root).arg("index").output()?;
    if !index.status.success() {
        return Err(failed("accio index", &index).into());
    }
    let second = wrapper_command(accio, root).args(args).output()?;
    if !gives_answer(&second) {
        return Err(failed(&format!("accio {query}"), &second).into());
    }
    Ok(String::from_utf8(second.stdout)?)
}

fn failed(what: &str, output: &Output) -> io::Error {
    io::Error::other(format!(
        "{what} failed with {}:\n{}{}",
        output.status,
        String::from_utf8_lossy(&output.stdout),
        String::from_utf8_lossy(&output.stderr)
    ))
}
