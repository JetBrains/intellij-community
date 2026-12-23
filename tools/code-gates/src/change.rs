// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The base of the change of a checkout, as `code-gates.cmd <system> --changed` reads it.
//!
//! accio limits the clones to the change itself, `accio duplicates --changed --base <base>`: a clone with a line that
//! `git diff <base>` adds or rewrites, or a line of a file that git does not track and does not ignore. The default
//! base is the merge base of `HEAD` and `origin/master`, the base of the next push, or of `master` when
//! `origin/master` does not exist. So the change holds each commit that the push carries, also the commits that a
//! lease already picked onto the local `master`.

use std::error::Error;
use std::io;
use std::path::Path;
use std::process::{Command, Stdio};

/// The branches whose merge base with `HEAD` is the default base: the first one that exists.
const DEFAULT_BRANCHES: [&str; 2] = ["origin/master", "master"];

/// The commit that the change of the checkout `root` starts from: `base`, or the default base.
pub(crate) fn base(root: &Path, base: Option<&str>) -> Result<String, Box<dyn Error>> {
    let base = match base {
        Some(base) => git(root, &["rev-parse", "--verify", &format!("{base}^{{commit}}")])?,
        None => {
            default_base(root).map_err(|error| io::Error::other(format!("{error}\nname the base of the change with --base <commit>")))?
        }
    };
    Ok(base.trim().to_owned())
}

/// Whether the change of the checkout `root` since the commit `base` holds the file `file`: `git diff <base>` lists it,
/// or git does not track it and does not ignore it.
pub(crate) fn holds(root: &Path, base: &str, file: &Path) -> io::Result<bool> {
    let file = file.to_string_lossy();
    let changed = git(root, &["diff", "--name-only", base, "--", &file])?;
    Ok(!changed.is_empty() || !git(root, &["ls-files", "--others", "--exclude-standard", "--", &file])?.is_empty())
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
