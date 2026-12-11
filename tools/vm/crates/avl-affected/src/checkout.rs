//! What the suite join asks the version control of the checkout: the upstream base and the files under a directory.
//! `bt` asks neither, so the BT runtime does not answer them.

use std::io;
use std::path::{Path, PathBuf};
use std::process::Stdio;

use bt_core::os_runtime::git_command;

/// The version control of the checkout, as the suite join reads it.
pub trait Checkout: Sync {
    /// The commit where `HEAD` meets its upstream: the upstream of the current branch, or the default branch of `origin`
    /// for a detached `HEAD`. The commits after it are the changes that are not pushed yet. An error is a checkout
    /// without an upstream.
    fn upstream_base(&self) -> io::Result<String>;

    /// Every file under a directory that the checkout tracks, and every untracked file under it that the checkout does
    /// not ignore, as absolute paths in name order. A tracked file that is gone from the disk is not listed. An error is
    /// a directory that the checkout cannot list.
    ///
    /// Separate from a directory walk, because only the version control knows what a checkout ignores: a walk would
    /// answer every build output and every `node_modules` file under a module as a changed path.
    fn list_files(&self, dir: &Path) -> io::Result<Vec<PathBuf>>;
}

/// The checkout on the disk: git for the upstream base, and `checkout_files` for the listing.
///
/// Neither goes through the spawn of the BT runtime. The controller refuses that spawn, so that no resolution starts
/// bazel from inside a held lease. A read of the checkout is not such a subprocess.
pub struct DiskCheckout<'a> {
    root: &'a Path,
}

impl<'a> DiskCheckout<'a> {
    /// The checkout at `root`.
    pub const fn new(root: &'a Path) -> Self {
        Self { root }
    }

    /// The stdout of one git command in the checkout, or an error with what git said.
    fn git(&self, args: &[&str]) -> io::Result<String> {
        let ran = git_command().arg("-C").arg(self.root).args(args).stdin(Stdio::null()).output();
        let refused = |said: String| io::Error::other(format!("git {} failed in {}: {said}", args.join(" "), self.root.display()));
        let ran = ran.map_err(|error| refused(error.to_string()))?;
        if !ran.status.success() {
            let stderr = String::from_utf8_lossy(&ran.stderr).trim().to_owned();
            return Err(refused(if stderr.is_empty() { ran.status.to_string() } else { stderr }));
        }
        Ok(String::from_utf8_lossy(&ran.stdout).into_owned())
    }
}

impl Checkout for DiskCheckout<'_> {
    fn upstream_base(&self) -> io::Result<String> {
        let tracked = self
            .git(&["symbolic-ref", "--quiet", "HEAD"])
            .ok()
            .and_then(|branch| self.git(&["for-each-ref", "--format=%(upstream)", branch.trim()]).ok())
            .map(|upstream| upstream.trim().to_owned())
            .filter(|upstream| !upstream.is_empty());
        let upstream = match tracked {
            Some(upstream) => upstream,
            None => self
                .git(&["rev-parse", "--verify", "--quiet", "refs/remotes/origin/HEAD"])?
                .trim()
                .to_owned(),
        };
        Ok(self.git(&["merge-base", "HEAD", &upstream])?.trim().to_owned())
    }

    /// Reads the index and the ignore files of the checkout through `checkout_files`, which answers as
    /// `git ls-files --cached --others --exclude-standard` does, without the git executable. The paths start with `dir`
    /// as the caller spelled it. An unmerged file that the index holds three times is listed once.
    fn list_files(&self, dir: &Path) -> io::Result<Vec<PathBuf>> {
        let refused = |said: String| io::Error::other(format!("cannot list the files under {}: {said}", dir.display()));
        if !dir.is_dir() {
            return Err(refused("it is not a directory".to_owned()));
        }
        // The real path of the directory, as `git -C` reads it: a link or a `..` in `dir` does not change the answer.
        let (checkout, root) = checkout_files::locate(dir).map_err(|error| refused(format!("{error:#}")))?;
        let names = checkout_files::list(&checkout, &[&root]).map_err(|error| refused(format!("{error:#}")))?;
        let prefix = if root.is_empty() { String::new() } else { format!("{root}/") };
        let mut files: Vec<PathBuf> = names
            .iter()
            .filter_map(|name| name.strip_prefix(&prefix))
            .map(|name| {
                let name = if cfg!(windows) { name.replace('/', "\\") } else { name.to_owned() };
                dir.join(name)
            })
            // A symbolic link is listed as a path of its own. Only one to a file is a file a caller can have edited.
            .filter(|path| path.is_file())
            .collect();
        files.sort();
        Ok(files)
    }
}

#[cfg(test)]
pub(crate) mod fake;
#[cfg(test)]
mod tests;
