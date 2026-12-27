// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The facts file of a system, `code-gates.json` in its directory: the texts and the scopes that the entries of the
//! runner need. The Bazel rule of the unused test passes the file to the runner, and the command line reads it from
//! the directory of the system. The file marks the directory of a system, so each system has one. The guide of the
//! accio check is the `guide` of the rules file, [`RULES_FILE_NAME`], not a fact.
//!
//! ```json
//! {"guide": "See …", "duplicateScopes": [".", "!**/gen/**"], "duplicateLanguages": ["kotlin", "rust"],
//!  "unusedGuide": "See …", "unusedScopes": [".", "!**/generated/**"], "unusedLanguages": ["kotlin"],
//!  "checkScopes": [".", "../other"], "checkLanguages": ["rust"], "index": {"closure": "plugins/air/"}}
//! ```

use serde::Deserialize;
use std::error::Error;
use std::fs;
use std::io;
use std::path::Path;

/// The name of the facts file in the directory of a system.
pub(crate) const FILE_NAME: &str = "code-gates.json";

/// The name of the rules file of the accio check in the directory of a system, such as `plugins/air/code-rules.toml`.
/// A system with the check of the code rules has one; the root `.accio/rules.toml` belongs to no system.
pub(crate) const RULES_FILE_NAME: &str = "code-rules.toml";

/// The facts of one system.
#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Facts {
    /// One sentence that each failure of the copy-paste check prints, such as the guide to removing a clone.
    pub(crate) guide: String,
    /// The scope entries of the copy-paste check, relative to the directory of the system, or patterns of accio.
    pub(crate) duplicate_scopes: Vec<String>,
    /// The languages of the copy-paste check, as accio names them, such as `kotlin`, `tsx` or `rust`. Empty: every
    /// language that the runner knows the extensions of, see the `scope` module.
    pub(crate) duplicate_languages: Vec<String>,
    /// The second scan of the copy-paste check, for copies with other names. Without it, the check finds exact copies alone.
    pub(crate) duplicate_renamed: Option<RenamedFacts>,
    /// One sentence that a failure of the unused check prints, such as the guide to removing dead code.
    pub(crate) unused_guide: String,
    /// The scope entries of the unused check, relative to the directory of the system, or patterns of accio.
    pub(crate) unused_scopes: Vec<String>,
    /// The languages whose declarations the unused check reads, as `accio unused --lang` names them. Empty: every
    /// language. The check reads the `.properties` keys and the image variants under any list.
    pub(crate) unused_languages: Vec<String>,
    /// The scope entries of the accio check, relative to the directory of the system, or patterns of accio.
    pub(crate) check_scopes: Vec<String>,
    /// The languages of the files that the rules of the accio check read under the system, as `accio unused --lang`
    /// names them. Empty: every language. Only the gate of the prebuilt index reads the list, see [`Self::index_gate`].
    pub(crate) check_languages: Vec<String>,
    /// The accio index that CI builds for the system, see the `index` module.
    pub(crate) index: IndexFacts,
}

/// The scan for copies whose names or literals differ. It reads production code alone, because tests repeat their form.
#[derive(Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct RenamedFacts {
    /// The languages of the scan, some of [`Facts::duplicate_languages`].
    pub(crate) languages: Vec<String>,
    /// The tokens of the shortest copy that the scan finds.
    pub(crate) min_tokens: u32,
}

/// The accio index of a system on CI: `code-gates.cmd <system> --index` builds it, and a test with
/// `ACCIO_GATE_INDEX=prebuilt` reads it.
#[derive(Debug, Default, Deserialize, PartialEq, Eq)]
#[serde(default, deny_unknown_fields)]
pub(crate) struct IndexFacts {
    /// The value of `ACCIO_CLOSURE`: the directories of the index, relative to the checkout root and separated by a
    /// comma, such as `plugins/air/`. accio then indexes those directories, the modules that they compile against and
    /// the modules that use them. Empty: the index of the whole checkout. A closure also gets the gate of
    /// [`Facts::index_gate`].
    pub(crate) closure: String,
}

impl Default for Facts {
    fn default() -> Self {
        Self {
            guide: String::new(),
            duplicate_scopes: vec![".".to_owned()],
            duplicate_languages: Vec::new(),
            duplicate_renamed: None,
            unused_guide: String::new(),
            unused_scopes: vec![".".to_owned()],
            unused_languages: Vec::new(),
            check_scopes: vec![".".to_owned()],
            check_languages: Vec::new(),
            index: IndexFacts::default(),
        }
    }
}

impl Facts {
    /// Reads the facts file `file`.
    pub(crate) fn read(file: &Path) -> Result<Self, Box<dyn Error>> {
        let text = fs::read_to_string(file).map_err(|error| io::Error::other(format!("{}: {error}", file.display())))?;
        Self::parse(&text).map_err(|error| io::Error::other(format!("{}: {error}", file.display())).into())
    }

    /// Reads the facts file of the system directory `system`.
    pub(crate) fn of_system(system: &Path) -> Result<Self, Box<dyn Error>> {
        let file = system.join(FILE_NAME);
        if !file.is_file() {
            return Err(io::Error::other(format!("{} has no {FILE_NAME}", system.display())).into());
        }
        Self::read(&file)
    }

    pub(crate) fn parse(text: &str) -> serde_json::Result<Self> {
        serde_json::from_str(text)
    }

    /// The value of `ACCIO_GATE` of the prebuilt index: the queries that the accio checks of the runner ask, `check` of
    /// [`Self::check_languages`], `duplicates` of [`Self::duplicate_languages`] and `unused` of
    /// [`Self::unused_languages`], such as `check:java,rust duplicates:kotlin,rust unused:kotlin,java,rust`. A query
    /// without a language reads every language. accio then indexes only the files that those queries read, and it
    /// refuses every other query of the index. Empty without a closure, because a gate shapes only a closure index.
    pub(crate) fn index_gate(&self) -> String {
        if self.index.closure.is_empty() {
            return String::new();
        }
        format!(
            "{} {} {}",
            gate_query("check", &self.check_languages),
            self.duplicates_gate(),
            gate_query("unused", &self.unused_languages)
        )
    }

    /// The query of `ACCIO_GATE` that the copy-paste check asks, such as `duplicates:kotlin,rust`.
    pub(crate) fn duplicates_gate(&self) -> String {
        gate_query("duplicates", &self.duplicate_languages)
    }
}

/// One query of `ACCIO_GATE`: `name`, or `name:<languages>` when the list names any.
fn gate_query(name: &str, languages: &[String]) -> String {
    if languages.is_empty() {
        name.to_owned()
    } else {
        format!("{name}:{}", languages.join(","))
    }
}

#[cfg(test)]
mod tests;
