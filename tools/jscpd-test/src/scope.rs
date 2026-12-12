// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The scope of the copy-paste check: the `duplicateScopes` and the `duplicateLanguages` of the facts file.
//!
//! The scope gives the `--scope` arguments of `accio duplicates`, the seeds of the accio index that answers it, and the
//! files of the marker case and of the test file case. A path entry is relative to the directory of the system. An
//! entry that starts with `!` or holds a `*` is a pattern of accio, relative to the checkout root, such as
//! `!plugins/air/docs/scripts/vendor/**` or `!**/gen/**`.

use crate::facts::Facts;
use regex::Regex;
use std::error::Error;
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

/// The directories that no listing of the marker case enters, as accio skips them through `.gitignore`.
const SKIPPED_DIRS: &[&str] = &["node_modules", "target"];

/// The scope of the copy-paste check of one system.
#[derive(Debug)]
pub(crate) struct Scope {
    /// The directories of the path entries, absolute.
    dirs: Vec<PathBuf>,
    /// The patterns of accio, as the facts file writes them.
    patterns: Vec<String>,
    /// The extensions of the languages.
    extensions: Vec<&'static str>,
    /// The file-name globs of accio for the languages, such as `*.kt`.
    globs: Vec<String>,
    /// The languages that the facts file names, as accio names them. Empty: every language.
    languages: Vec<String>,
}

impl Scope {
    /// The scope of the system in the directory `system` with the facts `facts`.
    pub(crate) fn of(system: &Path, facts: &Facts) -> io::Result<Self> {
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
        let mut extensions = Vec::new();
        let languages: Vec<&str> = if facts.duplicate_languages.is_empty() {
            EXTENSIONS.iter().map(|(name, _)| *name).collect()
        } else {
            facts.duplicate_languages.iter().map(String::as_str).collect()
        };
        for language in languages {
            let (_, known) = EXTENSIONS
                .iter()
                .find(|(name, _)| *name == language)
                .ok_or_else(|| io::Error::other(format!("the runner knows no extensions of the language {language}")))?;
            extensions.extend_from_slice(known);
        }
        let globs = extensions.iter().map(|extension| format!("*.{extension}")).collect();
        Ok(Self {
            dirs,
            patterns,
            extensions,
            globs,
            languages: facts.duplicate_languages.clone(),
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

    /// The files of the scope that git tracks or that `.gitignore` keeps, with an extension of a language, in no hidden
    /// or skipped directory, and that no exclusion pattern names.
    pub(crate) fn files(&self, root: &Path) -> Result<Vec<PathBuf>, Box<dyn Error>> {
        let filter = Filter {
            extensions: self.extensions.clone(),
            excluded: self
                .patterns
                .iter()
                .filter_map(|pattern| pattern.strip_prefix('!'))
                .map(glob)
                .collect::<Result<Vec<_>, _>>()?,
        };
        let mut files = Vec::new();
        for dir in &self.dirs {
            for relative in checkout_files_under(dir)? {
                let file = dir.join(&relative);
                let from_root = slash_path(file.strip_prefix(root).unwrap_or(&file));
                if filter.keeps_file(&relative, &from_root) {
                    files.push(file);
                }
            }
        }
        Ok(files)
    }
}

fn is_pattern(entry: &str) -> bool {
    entry.starts_with('!') || entry.contains('*')
}

/// What a file of the scope must have: an extension of a language, no hidden or skipped directory below its scope
/// directory, and no exclusion pattern that matches its path from the checkout root.
struct Filter {
    extensions: Vec<&'static str>,
    excluded: Vec<Regex>,
}

impl Filter {
    /// `relative` is the path below the scope directory and `from_root` the path from the checkout root, both with
    /// `/` separators.
    fn keeps_file(&self, relative: &str, from_root: &str) -> bool {
        let has_extension = Path::new(relative)
            .extension()
            .is_some_and(|extension| self.extensions.contains(&extension.to_string_lossy().as_ref()));
        let mut parents = relative.split('/').rev().skip(1);
        has_extension
            && parents.all(|name| !name.starts_with('.') && !SKIPPED_DIRS.contains(&name))
            && !self.excluded.iter().any(|pattern| pattern.is_match(from_root))
    }
}

/// The files of the checkout under `dir` that git tracks or that `.gitignore` keeps, relative to `dir`, with `/`
/// separators. The crate `checkout-files` gives the answer of `git ls-files --cached --others --exclude-standard`,
/// without the `git` executable.
///
/// `listCheckoutFiles` of `plugins/air/tests/plugin/testSrc/AirRepoScan.kt` and `list_files` of
/// `plugins/air/tests/architecture-gate/src/repo.rs` in the ultimate root list a checkout through the same crate.
fn checkout_files_under(dir: &Path) -> Result<Vec<String>, Box<dyn Error>> {
    let (checkout, root) = checkout_files::locate(dir)?;
    let prefix = if root.is_empty() { String::new() } else { format!("{root}/") };
    let files = checkout_files::list(&checkout, &[root.as_str()])?;
    Ok(files
        .into_iter()
        .filter_map(|path| path.strip_prefix(&prefix).map(str::to_owned))
        .collect())
}

/// A regular expression for a glob of an exclusion pattern: `**/` is any number of directories, `**` any text, `*` any
/// text without `/`, and `?` one character other than `/`. The glob matches the whole path from the checkout root.
pub(crate) fn glob(pattern: &str) -> Result<Regex, regex::Error> {
    let mut expression = String::from("^");
    let mut rest = pattern;
    while let Some(character) = rest.chars().next() {
        if let Some(after) = rest.strip_prefix("**/") {
            expression.push_str("(?:.*/)?");
            rest = after;
            continue;
        }
        if let Some(after) = rest.strip_prefix("**") {
            expression.push_str(".*");
            rest = after;
            continue;
        }
        match character {
            '*' => expression.push_str("[^/]*"),
            '?' => expression.push_str("[^/]"),
            _ => expression.push_str(&regex::escape(&character.to_string())),
        }
        rest = &rest[character.len_utf8()..];
    }
    expression.push('$');
    Regex::new(&expression)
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
