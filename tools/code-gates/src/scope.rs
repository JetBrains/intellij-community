// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The scope of the copy-paste check: the `duplicateScopes` and the `duplicateLanguages` of the facts file.
//!
//! The scope gives the `--scope` arguments of `accio duplicates` and the seeds of the accio index that answers it. A
//! path entry is relative to the directory of the system. An entry that starts with `!` or holds a `*` is a pattern of
//! accio, relative to the checkout root, such as `!plugins/air/docs/scripts/vendor/**` or `!**/gen/**`.

use crate::facts::Facts;
use std::io;
use std::path::{Component, Path, PathBuf};

/// The file extensions of each language of accio that a system of the repository names. A language that is not here
/// is an error, so that a new language gets its extensions first.
const EXTENSIONS: &[(&str, &[&str])] = &[
    ("rust", &["rs"]),
    ("kotlin", &["kt", "kts"]),
    ("java", &["java"]),
    ("typescript", &["ts", "mts", "cts"]),
    ("tsx", &["tsx"]),
];

/// The scope of the copy-paste check of one system.
#[derive(Debug)]
pub(crate) struct Scope {
    /// The directories of the path entries, absolute.
    dirs: Vec<PathBuf>,
    /// The patterns of accio, as the facts file writes them.
    patterns: Vec<String>,
    /// The file-name globs of accio for the languages, such as `*.kt`.
    globs: Vec<String>,
    /// The languages that the facts file names, as accio names them. Empty: every language.
    languages: Vec<String>,
}

impl Scope {
    /// The scope of the system in the directory `system` with the facts `facts`, for their `duplicateLanguages`.
    pub(crate) fn of(system: &Path, facts: &Facts) -> io::Result<Self> {
        Self::of_languages(system, facts, &facts.duplicate_languages)
    }

    /// [`Self::of`] for `languages`. An empty list is every language.
    pub(crate) fn of_languages(system: &Path, facts: &Facts, languages: &[String]) -> io::Result<Self> {
        let mut dirs = Vec::new();
        let mut patterns = Vec::new();
        for entry in &facts.duplicate_scopes {
            if is_pattern(entry) {
                patterns.push(entry.clone());
            } else {
                dirs.push(normalize(&system.join(entry)));
            }
        }
        if dirs.is_empty() {
            return Err(io::Error::other(format!(
                "the duplicateScopes of {} name no directory",
                system.display()
            )));
        }
        let mut globs = Vec::new();
        let names: Vec<&str> = if languages.is_empty() {
            EXTENSIONS.iter().map(|(name, _)| *name).collect()
        } else {
            languages.iter().map(String::as_str).collect()
        };
        for language in names {
            let (_, known) = EXTENSIONS
                .iter()
                .find(|(name, _)| *name == language)
                .ok_or_else(|| io::Error::other(format!("the runner knows no extensions of the language {language}")))?;
            globs.extend(known.iter().map(|extension| format!("*.{extension}")));
        }
        Ok(Self {
            dirs,
            patterns,
            globs,
            languages: languages.to_vec(),
        })
    }

    /// The arguments of `accio duplicates`: a `--scope` for each directory, each pattern and the file-name glob of
    /// each extension, which narrows the directories to the languages, and the `--lang` of the languages. The index of
    /// a gate with languages holds only the files of those languages, and accio answers it completely only for a
    /// query of the same languages.
    pub(crate) fn args(&self) -> Vec<String> {
        let dirs = self.dirs.iter().map(|dir| format!("{}/", dir.display()));
        let mut args: Vec<String> = dirs
            .chain(self.patterns.iter().cloned())
            .chain(self.globs.iter().cloned())
            .flat_map(|scope| ["--scope".to_owned(), scope])
            .collect();
        if !self.languages.is_empty() {
            args.extend(["--lang".to_owned(), self.languages.join(",")]);
        }
        args
    }

    /// The value of `ACCIO_CLOSURE` for an index of the scope alone: each directory relative to `root`, with a slash
    /// at its end, separated by a comma.
    pub(crate) fn closure(&self, root: &Path) -> String {
        self.dirs
            .iter()
            .map(|dir| format!("{}/", slash_path(dir.strip_prefix(root).unwrap_or(dir))))
            .collect::<Vec<_>>()
            .join(",")
    }
}

fn is_pattern(entry: &str) -> bool {
    entry.starts_with('!') || entry.contains('*')
}

/// `path` without `.` and with each `..` applied to the part before it, as text.
pub(crate) fn normalize(path: &Path) -> PathBuf {
    let mut normal = PathBuf::new();
    for component in path.components() {
        match component {
            Component::CurDir => {}
            Component::ParentDir => {
                normal.pop();
            }
            other => normal.push(other),
        }
    }
    normal
}

/// `path` in slash form, as a place and git name it.
pub(crate) fn slash_path(path: &Path) -> String {
    path.to_string_lossy().replace('\\', "/")
}

#[cfg(test)]
mod tests;
