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

/// A commit of [`Runtime::snapshot`].
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Snapshot {
    pub commit: String,
    pub parent: String,
}

/// Called with the elapsed milliseconds every 30 s while a child runs, so a long bazel run does not look hung.
pub type Heartbeat<'a> = &'a (dyn Fn(u64) + Sync);

/// Called with each line of a child's merged stdout and stderr as it arrives, without a trailing newline.
pub type OutputLine<'a> = &'a (dyn Fn(&str) + Sync);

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

    /// The text of a repo-relative file at a revision of the checkout, or `None` when the revision holds no such file.
    /// An error is a revision that the checkout does not hold, or a checkout that the version control cannot read.
    fn revision_text(&self, revision: &str, path: &str) -> io::Result<Option<String>>;

    /// The commit where `HEAD` left `revision`. A rebase of `revision` does not move it: when an earlier tip of the
    /// branch is an ancestor of `HEAD`, the commits up to that tip are not a change of `HEAD`. Otherwise it is the
    /// answer of `git merge-base HEAD <revision>`. An error is a revision that the checkout does not hold, or two
    /// histories without a common commit.
    fn merge_base(&self, revision: &str) -> io::Result<String>;

    /// Every repo-relative path, with `/`, whose file differs between `commit` and the work tree: the commits after
    /// `commit`, the index, the work tree, and each untracked file that the checkout does not ignore. A deleted file is
    /// listed too. The paths are sorted and unique.
    fn changed_paths(&self, commit: &str) -> io::Result<Vec<String>>;

    /// Writes the work tree as a commit with the one parent `parent`, and answers the commit. It holds the local changes
    /// and each untracked file that the checkout does not ignore. No branch, index or file of the checkout changes.
    fn snapshot(&self, parent: &str) -> io::Result<String>;

    /// Every repo-relative path, with `/`, whose file differs between two commits, sorted.
    fn paths_between(&self, from: &str, to: &str) -> io::Result<Vec<String>>;

    /// Writes a commit with the one parent `base`, and answers it. Its tree is the one of `snapshot`, but each file whose
    /// path ends with one of `endings` is as in `base`. So it differs from `snapshot` only in files with these endings. No
    /// branch, index or file of the checkout changes.
    fn narrow_base(&self, base: &str, snapshot: &str, endings: &[&str]) -> io::Result<String>;

    /// The snapshot that [`Runtime::set_green_snapshot`] kept last in this checkout, or `None`.
    fn green_snapshot(&self) -> io::Result<Option<Snapshot>>;

    /// Keeps a commit of [`Runtime::snapshot`] as the tree of the last green `--changed` run of this checkout.
    fn set_green_snapshot(&self, commit: &str) -> io::Result<()>;

    /// Whether the checkout is a host slot of `brd-host`. The `master` of a host slot is not the `master` of the
    /// client, so a selection by changed paths there needs the base that the client names.
    fn host_slot(&self) -> bool {
        false
    }

    /// The logical CPU count of the host that runs Bazel, or `None` when the runtime does not supply one.
    fn host_cpus(&self) -> Option<usize> {
        None
    }

    /// Whether this process runs on CI, where the CI configuration owns `--local_test_jobs`.
    fn is_ci(&self) -> bool {
        false
    }

    /// Whether a long child reports on the stderr that it still runs. A person at a terminal wants the line; a
    /// captured stderr, such as the one of an agent, only grows by it. The OS runtime answers for a terminal, and for
    /// `BT_HEARTBEAT` set to a true value.
    fn heartbeats(&self) -> bool {
        true
    }

    /// Answers for a directory as well as a file: every test source root this crate probes is a directory.
    fn exists(&self, path: &Path) -> bool;

    /// Runs a child to completion and never fails: a command that could not start is a [`SpawnResult`] with exit
    /// code 127, a run outcome the classifier can reason about rather than an error to re-classify.
    fn spawn(&self, command: &[OsString], heartbeat: Option<Heartbeat<'_>>) -> SpawnResult;

    /// Runs a child to completion and forwards each line of its merged stdout and stderr to `on_line` as it arrives,
    /// without truncating the streamed lines at the retained tail limit.
    ///
    /// Without `on_line`, behaves identically to [`Runtime::spawn`]. The default implementation runs [`Runtime::spawn`]
    /// and replays its captured output line by line so test doubles that implement only `spawn` keep working.
    fn spawn_streaming(&self, command: &[OsString], heartbeat: Option<Heartbeat<'_>>, on_line: Option<OutputLine<'_>>) -> SpawnResult {
        let result = self.spawn(command, heartbeat);
        if let Some(sink) = on_line {
            for line in result.output.lines() {
                sink(line);
            }
        }
        result
    }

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
