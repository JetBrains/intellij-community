// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The change of a checkout: the lines that differ from a base commit, as `code-gates.cmd <system> --changed` reads
//! them.
//!
//! The change holds each line that `git diff <base>` adds or rewrites in the working tree, and each line of a file
//! that git does not track and does not ignore. The default base is the merge base of `HEAD` and `origin/master`, the
//! base of the next push, or of `master` when `origin/master` does not exist. So the change holds each commit that the
//! push carries, also the commits that a lease already picked onto the local `master`. A deleted line is not in the
//! change, because a deletion cannot make a clone.

use std::collections::HashMap;
use std::error::Error;
use std::io;
use std::path::Path;
use std::process::{Command, Stdio};

/// The branches whose merge base with `HEAD` is the default base: the first one that exists.
const DEFAULT_BRANCHES: [&str; 2] = ["origin/master", "master"];

/// The lines of one file that the change holds.
#[derive(Debug, PartialEq, Eq)]
enum Lines {
    /// Each line: git does not track the file.
    All,
    /// The ranges of the lines, first and last line, from 1.
    Ranges(Vec<(u32, u32)>),
}

/// The changed lines of each file, by its path relative to the checkout root in slash form.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Change {
    /// The commit that the change starts from.
    pub(crate) base: String,
    files: HashMap<String, Lines>,
}

impl Change {
    /// The change of the checkout `root` under `system` since `base`, or since the default base.
    pub(crate) fn of_checkout(root: &Path, system: &str, base: Option<&str>) -> Result<Self, Box<dyn Error>> {
        let base = match base {
            Some(base) => git(root, &["rev-parse", "--verify", &format!("{base}^{{commit}}")])?,
            None => default_base(root)
                .map_err(|error| io::Error::other(format!("{error}\nname the base of the change with --base <commit>")))?,
        };
        let base = base.trim().to_owned();
        let diff = git(
            root,
            &[
                "-c",
                "core.quotePath=false",
                "diff",
                "--unified=0",
                "--no-color",
                "--no-ext-diff",
                "--no-renames",
                "--no-prefix",
                "--relative",
                &base,
                "--",
                system,
            ],
        )?;
        let untracked = git(
            root,
            &[
                "-c",
                "core.quotePath=false",
                "ls-files",
                "--others",
                "--exclude-standard",
                "--",
                system,
            ],
        )?;
        Ok(Self::read(base, &diff, &untracked))
    }

    /// The change of the output of `git diff --unified=0 --no-prefix` and of `git ls-files --others`.
    pub(crate) fn read(base: String, diff: &str, untracked: &str) -> Self {
        let mut files = HashMap::new();
        let mut current: Option<String> = None;
        for line in diff.lines() {
            if let Some(path) = line.strip_prefix("+++ ") {
                current = (path != "/dev/null").then(|| path.to_owned());
            } else if let (Some(path), Some(range)) = (&current, line.strip_prefix("@@ ").and_then(new_range))
                && let Lines::Ranges(ranges) = files.entry(path.clone()).or_insert_with(|| Lines::Ranges(Vec::new()))
            {
                ranges.push(range);
            }
        }
        for path in untracked.lines().filter(|path| !path.is_empty()) {
            files.insert(path.to_owned(), Lines::All);
        }
        Self { base, files }
    }

    /// Whether the change holds a line of `path` from `start` to `end`.
    pub(crate) fn touches(&self, path: &str, start: u32, end: u32) -> bool {
        match self.files.get(path) {
            None => false,
            Some(Lines::All) => true,
            Some(Lines::Ranges(ranges)) => ranges.iter().any(|&(first, last)| first <= end && start <= last),
        }
    }

    /// Whether the change holds a line of `path`.
    pub(crate) fn has_file(&self, path: &str) -> bool {
        self.files.contains_key(path)
    }
}

/// The merge base of `HEAD` and the first of [`DEFAULT_BRANCHES`] that exists.
fn default_base(root: &Path) -> io::Result<String> {
    let branch = DEFAULT_BRANCHES
        .into_iter()
        .find(|branch| git(root, &["rev-parse", "--verify", "--quiet", &format!("{branch}^{{commit}}")]).is_ok())
        .ok_or_else(|| io::Error::other(format!("none of {} exists", DEFAULT_BRANCHES.join(", "))))?;
    git(root, &["merge-base", "HEAD", branch])
}

/// The added lines of a hunk header after its `@@ `, such as `-3,2 +4,5 @@`: `None` for a hunk that only deletes.
fn new_range(header: &str) -> Option<(u32, u32)> {
    let new = header.split_whitespace().find_map(|part| part.strip_prefix('+'))?;
    let (start, count) = match new.split_once(',') {
        Some((start, count)) => (start.parse::<u32>().ok()?, count.parse::<u32>().ok()?),
        None => (new.parse::<u32>().ok()?, 1),
    };
    (count > 0).then(|| (start, start + count - 1))
}

/// The standard output of `git <args>` in `root`, or the failure with its standard error.
fn git(root: &Path, args: &[&str]) -> io::Result<String> {
    let output = Command::new("git")
        .args(args)
        .current_dir(root)
        .stdin(Stdio::null())
        .output()
        .map_err(|error| io::Error::other(format!("cannot run git: {error}")))?;
    if !output.status.success() {
        return Err(io::Error::other(format!(
            "git {} failed with {}: {}",
            args.join(" "),
            output.status,
            String::from_utf8_lossy(&output.stderr).trim()
        )));
    }
    String::from_utf8(output.stdout).map_err(io::Error::other)
}

#[cfg(test)]
mod tests;
