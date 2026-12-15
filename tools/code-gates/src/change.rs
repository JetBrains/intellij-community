// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The change of a checkout: its base commit and the files that differ from it, as `code-gates.cmd <system> --changed`
//! reads them.
//!
//! accio limits the clones to the change itself, `accio duplicates --changed --base <base>`: a clone with a line that
//! `git diff <base>` adds or rewrites, or a line of a file that git does not track and does not ignore. The change here
//! holds only the files, for the cases that check whole files: the markers and the test files. The default base is the
//! merge base of `HEAD` and `origin/master`, the base of the next push, or of `master` when `origin/master` does not
//! exist. So the change holds each commit that the push carries, also the commits that a lease already picked onto the
//! local `master`. A deleted file is not in the change.

use std::collections::HashSet;
use std::error::Error;
use std::io;
use std::path::Path;
use std::process::{Command, Stdio};

/// The branches whose merge base with `HEAD` is the default base: the first one that exists.
const DEFAULT_BRANCHES: [&str; 2] = ["origin/master", "master"];

/// The changed files, by their paths relative to the checkout root in slash form.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Change {
    /// The commit that the change starts from.
    pub(crate) base: String,
    files: HashSet<String>,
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
        let changed = git(
            root,
            &[
                "-c",
                "core.quotePath=false",
                "diff",
                "--name-only",
                "--no-renames",
                "--diff-filter=d",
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
        Ok(Self::read(base, &changed, &untracked))
    }

    /// The change of the output of `git diff --name-only` and of `git ls-files --others`.
    pub(crate) fn read(base: String, changed: &str, untracked: &str) -> Self {
        let files = changed
            .lines()
            .chain(untracked.lines())
            .filter(|path| !path.is_empty())
            .map(str::to_owned)
            .collect();
        Self { base, files }
    }

    /// Whether the change holds `path`.
    pub(crate) fn has_file(&self, path: &str) -> bool {
        self.files.contains(path)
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
