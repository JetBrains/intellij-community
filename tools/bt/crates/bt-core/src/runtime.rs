//! The runtime seam. Every side effect of this crate goes through it, which is what lets the tests drive the whole
//! wrapper (resolution, a bazel run, result collection, the digest) without a filesystem and without bazel.
//!
//! [`Runtime::platform`] in particular stays injectable rather than read from the host: [`crate::bazel_command`]
//! and the directory-selector rules branch on it, and the Windows dialect is tested from macOS.

use std::ffi::OsString;
use std::io;
use std::path::{Path, PathBuf};
use std::thread;

use refusal::Refusal;

/// The platform whose conventions a path or a command line follows.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Platform {
    Darwin,
    Linux,
    Windows,
}

impl Platform {
    /// The host this binary was compiled for. Anything that is neither Windows nor macOS follows the Linux rules,
    /// which are the POSIX ones.
    pub const fn current() -> Self {
        if cfg!(windows) {
            Self::Windows
        } else if cfg!(target_os = "macos") {
            Self::Darwin
        } else {
            Self::Linux
        }
    }
}

/// One name from a directory listing, and whether it is a directory. Deliberately not `std::fs::DirEntry`: this
/// seam must be satisfiable by a map in a test.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DirEntry {
    pub name: String,
    pub is_dir: bool,
}

/// A finished child process.
///
/// `output` is stdout and stderr merged, tail-truncated by the implementation. It is captured rather than streamed
/// because bazel's own chatter is what this wrapper exists to suppress; it is read only when something went wrong.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct SpawnResult {
    pub exit_code: i32,
    pub output: String,
}

/// The content of a checkout as git names it: the commit of HEAD, and the tree of the files with the local changes.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CheckoutTree {
    pub head: String,
    /// `HEAD^{tree}` for a clean checkout. With local changes, the tree that `git add -A` and `git write-tree` would
    /// give, untracked files included and ignored files left out.
    pub tree: String,
    /// The paths with local changes, repo-relative with `/`, as `git status` names them. Empty for a clean checkout.
    pub changed: Vec<String>,
}

/// Called with the elapsed milliseconds every 30 s while a child runs, so a long bazel run does not look hung.
pub type Heartbeat<'a> = &'a (dyn Fn(u64) + Sync);

/// The injection point. `Sync`, because a directory walk and the suite reads call it from worker threads.
pub trait Runtime: Sync {
    /// The checkout root. Every path this crate builds is relative to it, never to the process working directory:
    /// under the runfiles tree of a `bazel run` launcher the two differ, and a target pattern is repo-relative
    /// regardless.
    fn repo_root(&self) -> &Path;

    fn platform(&self) -> Platform;

    fn read_text_file(&self, path: &Path) -> io::Result<String>;

    /// Replaces a file in one step, so a concurrent reader sees the old text or the new, never a part. Creates the
    /// directory of the file when it is missing.
    fn write_text_file(&self, path: &Path, text: &str) -> io::Result<()>;

    /// Streams a file that may not exist and may end mid-line.
    ///
    /// No error: bazel never wrote the BEP file when it died during startup or option parsing, and a truncated
    /// final line is expected when it was killed mid-write. Both are diagnosable outcomes the BEP reader handles,
    /// so an absent file yields no lines.
    fn read_lines(&self, path: &Path) -> Box<dyn Iterator<Item = String> + '_>;

    fn read_dir(&self, path: &Path) -> io::Result<Vec<DirEntry>>;

    /// Every file under a directory that the checkout tracks, and every untracked file under it that the checkout
    /// does not ignore, as absolute paths in name order. A tracked file that is gone from the disk is not listed.
    /// An error is a directory the checkout cannot list.
    ///
    /// Separate from [`Runtime::read_dir`] because only the version control knows what a checkout ignores: a walk
    /// would answer every build output and every `node_modules` file under a module as a changed path.
    fn list_files(&self, dir: &Path) -> io::Result<Vec<PathBuf>>;

    /// The text of a repo-relative file at a revision of the checkout, or `None` when the revision holds no such file.
    /// An error is a revision that the checkout does not hold, or a checkout that the version control cannot read.
    fn revision_text(&self, revision: &str, path: &str) -> io::Result<Option<String>>;

    /// The commit where `HEAD` meets its upstream: the upstream of the current branch, or the default branch of
    /// `origin` for a detached `HEAD`. The commits after it are the changes that are not pushed yet. An error is a
    /// checkout without an upstream.
    fn upstream_base(&self) -> io::Result<String>;

    /// The commit where `HEAD` meets `revision`, as `git merge-base HEAD <revision>` gives it. An error is a revision
    /// that the checkout does not hold, or two histories without a common commit.
    fn merge_base(&self, revision: &str) -> io::Result<String>;

    /// Every repo-relative path, with `/`, whose file differs between `commit` and the work tree: the commits after
    /// `commit`, the index, the work tree, and each untracked file that the checkout does not ignore. A deleted file is
    /// listed too. The paths are sorted and unique.
    ///
    /// `local` holds the paths with local changes when the caller read them already, as [`CheckoutTree::changed`] of
    /// `HEAD`. Otherwise the runtime reads them.
    fn changed_paths(&self, commit: &str, local: Option<&[String]>) -> io::Result<Vec<String>>;

    /// Whether the checkout is a host slot of `brd-host`. The `master` of a host slot is not the `master` of the
    /// client, so a selection by changed paths there needs the base that the client names.
    fn host_slot(&self) -> bool {
        false
    }

    /// Answers for a directory as well as a file: every test source root this crate probes is a directory.
    fn exists(&self, path: &Path) -> bool;

    /// The content of the checkout now, or `None` when the checkout root is not a linked work tree of git or is a host
    /// slot of `brd-host`. Only a linked work tree, such as a lease of Branch Deck, is landed by `brd lease pick`, so only
    /// it needs the tree. No pick lands a host slot.
    ///
    /// It changes neither the index nor the work tree of the checkout. It writes the blobs and the trees of the local
    /// changes into the object database, so a later reader can compare two trees.
    fn checkout_tree(&self) -> io::Result<Option<CheckoutTree>>;

    /// The tree of a commit of the checkout.
    fn commit_tree(&self, commit: &str) -> io::Result<String>;

    /// The path of a file in the git directory of the checkout, as `git rev-parse --git-path` gives it. A linked work
    /// tree gives its own directory under `.git/worktrees/`.
    fn git_path(&self, name: &str) -> io::Result<PathBuf>;

    /// Runs a child to completion and never fails: a command that could not start is a [`SpawnResult`] with exit
    /// code 127, a run outcome the classifier can reason about rather than an error to re-classify.
    fn spawn(&self, command: &[OsString], heartbeat: Option<Heartbeat<'_>>) -> SpawnResult;

    /// Runs a child to completion, passes each line of its stderr to [`Runtime::write_error`] as it comes, and answers
    /// its whole stdout as the [`SpawnResult`] output. Never fails, as [`Runtime::spawn`].
    ///
    /// The stdin of the child is a pipe that the runtime keeps open and never writes, until the child exits. So the
    /// child sees the end of its stdin only when this process is gone. `bt --host` relies on it: ssh passes the end
    /// to the host, and the host stops the run.
    fn spawn_streaming(&self, command: &[OsString]) -> SpawnResult;

    /// The stdout of one call of the pinned accio of the checkout, as `--format json` prints it. `args` are the
    /// command and its arguments, such as `["symbol", "FooTest", "--kind", "class"]`. The runtime adds the project
    /// and the format.
    ///
    /// The production runtime runs the wrapper `community/tools/accio.cmd`, or `tools/accio.cmd` in a community
    /// checkout, never an accio of the PATH. It does not go through [`Runtime::spawn`], so a runtime that refuses to
    /// spawn still answers it. A call that cannot start or that exits with another code than 0 is a refusal with
    /// exit 6.
    fn accio(&self, args: &[&str]) -> Result<String, Refusal>;

    /// A fresh path for a temporary file. The caller owns it and removes it with [`Runtime::remove`], from a guard
    /// that runs even when the run blows up: a leaked BEP file is tens of MB for a lane run.
    fn temp_file(&self, prefix: &str) -> PathBuf;

    fn remove(&self, path: &Path) -> io::Result<()>;

    /// Copies one file, and creates the directories of `to` first.
    fn copy_file(&self, from: &Path, to: &Path) -> io::Result<()>;

    /// Creates a directory and its parents. A directory that is there already is no error.
    fn create_dir_all(&self, path: &Path) -> io::Result<()>;

    /// Removes a directory with everything in it. A directory that is not there is no error.
    fn remove_dir_all(&self, path: &Path) -> io::Result<()>;

    /// The home directory of the user, when the platform names one.
    fn home_dir(&self) -> Option<PathBuf>;

    /// Wall-clock milliseconds since the Unix epoch. A run takes differences for durations, and the absolute value for
    /// a stamp and a record time.
    fn now_ms(&self) -> u64;

    /// How long the wrapper built this binary before it started it, in milliseconds, or `None` when the wrapper named
    /// no time. `bt.cmd` names it in `BT_SELF_BUILD_MS`, from the build metrics of its `bazel build`.
    fn self_build_ms(&self) -> Option<u64> {
        None
    }

    /// The digest's destination. [`Runtime::write_error`] takes progress and diagnostics; the split is the whole
    /// reason `--json` stdout stays machine-clean.
    fn write(&self, text: &str);

    fn write_error(&self, text: &str);
}

/// The fan-out bound of a directory walk and of the document reads.
///
/// Walking a tree one directory at a time is latency-bound, while an unbounded fan-out would want more descriptors at
/// once than the default macOS `ulimit -n` of 256.
const IO_CONCURRENCY: usize = 32;

/// Maps `items` with bounded parallelism, answering results in input order.
///
/// Order is restored by index rather than by completion, and that is load-bearing: the listings of a walk are zipped
/// back against the frontier that produced them, and a resolution that reads several files must not depend on
/// which read finished first.
pub fn par_map<T: Sync, R: Send>(items: &[T], transform: impl Fn(&T) -> R + Sync) -> Vec<R> {
    let workers = IO_CONCURRENCY.min(items.len());
    if workers <= 1 {
        return items.iter().map(transform).collect();
    }
    let cursor = std::sync::atomic::AtomicUsize::new(0);
    let mut results: Vec<(usize, R)> = thread::scope(|scope| {
        let handles: Vec<_> = (0..workers)
            .map(|_| {
                scope.spawn(|| {
                    let mut done = Vec::new();
                    loop {
                        let index = cursor.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        let Some(item) = items.get(index) else {
                            return done;
                        };
                        done.push((index, transform(item)));
                    }
                })
            })
            .collect();
        handles
            .into_iter()
            .flat_map(|handle| handle.join().unwrap_or_else(|panic| std::panic::resume_unwind(panic)))
            .collect()
    });
    results.sort_unstable_by_key(|(index, _)| *index);
    results.into_iter().map(|(_, result)| result).collect()
}

/// The file of a repo-relative path. `/` is a separator on every platform, Windows included.
pub fn repo_file(runtime: &dyn Runtime, relative: &str) -> PathBuf {
    runtime.repo_root().join(relative)
}

/// The simple name of a Kotlin or Java source path.
pub fn source_simple_name(path: &str) -> Option<&str> {
    crate::regex!(r"([^/]+)\.(?:kt|java)$")
        .captures(path)
        .and_then(|found| found.get(1))
        .map(|name| name.as_str())
}

/// A repo-relative directory's listing, or `None` when it cannot be read. An empty directory is a real listing,
/// distinct from an unreadable one.
pub fn read_dir_or_none(runtime: &dyn Runtime, dir: &str) -> Option<Vec<DirEntry>> {
    runtime.read_dir(&repo_file(runtime, dir)).ok()
}

/// A repo-relative file that may legitimately not exist, saving the extra stat an `exists` probe would cost.
pub fn read_text_or_none(runtime: &dyn Runtime, file: &str) -> Option<String> {
    runtime.read_text_file(&repo_file(runtime, file)).ok()
}

/// A repo-relative file that must be readable.
pub fn read_text(runtime: &dyn Runtime, file: &str) -> Result<String, Refusal> {
    runtime
        .read_text_file(&repo_file(runtime, file))
        .map_err(|error| crate::exit::fail_infra(format!("{file} is unreadable: {error}")))
}

/// Walks the repo-relative directories breadth first, with one concurrent listing pass per level.
///
/// `visit` gets each readable directory with its entries, and pushes the subdirectories to walk into `next`. A
/// directory that cannot be read is skipped.
pub fn walk_dirs(runtime: &dyn Runtime, roots: Vec<String>, mut visit: impl FnMut(&str, Vec<DirEntry>, &mut Vec<String>)) {
    let mut frontier = roots;
    while !frontier.is_empty() {
        let listings = par_map(&frontier, |dir| read_dir_or_none(runtime, dir));
        let mut next = Vec::new();
        for (dir, entries) in frontier.iter().zip(listings) {
            if let Some(entries) = entries {
                visit(dir, entries, &mut next);
            }
        }
        frontier = next;
    }
}

#[cfg(test)]
mod tests {
    use super::par_map;

    #[test]
    fn par_map_answers_in_input_order() {
        let items: Vec<usize> = (0..500).collect();
        let doubled = par_map(&items, |item| item * 2);
        assert_eq!(doubled, items.iter().map(|item| item * 2).collect::<Vec<_>>());
        assert_eq!(par_map(&[] as &[usize], |item| *item), Vec::<usize>::new());
    }
}
