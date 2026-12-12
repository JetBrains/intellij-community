// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `--index` mode of the command line: `code-gates.cmd <system> --index` builds the accio index that the accio
//! tests of the system read on CI.
//!
//! A CI build runs the command once, before the Bazel step. The command needs `ACCIO_HOME`, the index home of the
//! build, and it fails without it, so it never builds into the index home of the user. It sets `ACCIO_CLOSURE` to
//! `index.closure` of the facts file and `ACCIO_GATE` to the gate of the facts, see `Facts::index_gate`, and runs
//! `accio index` through `community/tools/accio.cmd` in the checkout, with `ACCIO_SEMANTIC=0`. The index then holds
//! only the files that the queries of the accio tests read, and no documents or embeddings, which none of them ranks. The tests set the same two variables for each query, see the `accio` module. The
//! rest of the environment, such as `CARGO_HOME` and `RUST_SRC_PATH`, goes to accio as it is. The Bazel step then runs
//! the tests with the same `ACCIO_HOME`, `CARGO_HOME` and `RUST_SRC_PATH`, and with `ACCIO_GATE_INDEX=prebuilt`, see the
//! `accio` module. accio opens an index with the library environment of its process, so the test must see the
//! environment of the build.
//!
//! The command measures the build: the wall time, the CPU time and the maximum resident set of the child processes, and
//! the file count of the index from `accio stats`. It prints them on one line. When `TEAMCITY_VERSION` is set, it also
//! prints each value as a statistic of the TeamCity build. A host without `getrusage`, such as Windows, gives no CPU
//! time and no resident set.

use crate::accio::{Accio, IndexSource};
use crate::facts::Facts;
use serde::Deserialize;
use std::env;
use std::error::Error;
use std::ffi::OsString;
use std::fmt::Write as _;
use std::path::Path;
use std::time::{Duration, Instant};

/// The index home of accio, which the command needs.
pub(crate) const HOME_ENV_VAR: &str = "ACCIO_HOME";

/// The variable that a TeamCity agent sets in a build.
const TEAMCITY_ENV_VAR: &str = "TEAMCITY_VERSION";

/// The prefix of the keys of the TeamCity statistics.
const STATISTIC_PREFIX: &str = "accio.index.";

/// The measures of one build of the index. A value that the host cannot give is `None`.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Measures {
    pub(crate) wall_ms: u64,
    /// The user and system CPU time of the child processes.
    pub(crate) cpu_ms: Option<u64>,
    /// The largest resident set of one child process, in MiB.
    pub(crate) max_rss_mb: Option<u64>,
    /// The file count of the index.
    pub(crate) files: Option<u64>,
}

impl Measures {
    /// The line that states the measures of the index of `system`, built with the closure and the gate of `accio` in
    /// `home`.
    pub(crate) fn summary(&self, system: &str, accio: &Accio, home: &str) -> String {
        let mut index = if accio.closure.is_empty() {
            "the whole checkout".to_owned()
        } else {
            accio.closure.clone()
        };
        if !accio.gate.is_empty() {
            let _ = write!(index, " for the gate {}", accio.gate);
        }
        let known = |value: Option<u64>, unit: &str| value.map_or_else(|| "unknown".to_owned(), |value| format!("{value} {unit}"));
        format!(
            "{system}: accio index of {index} in {home}: wall {} ms, CPU {}, max RSS {}, {} files",
            self.wall_ms,
            known(self.cpu_ms, "ms"),
            known(self.max_rss_mb, "MB"),
            self.files.map_or_else(|| "unknown".to_owned(), |files| files.to_string()),
        )
    }

    /// The TeamCity service messages of the measures, one for each known value.
    pub(crate) fn statistics(&self) -> Vec<String> {
        [
            ("wallMs", Some(self.wall_ms)),
            ("cpuMs", self.cpu_ms),
            ("maxRssMb", self.max_rss_mb),
            ("files", self.files),
        ]
        .into_iter()
        .filter_map(|(key, value)| {
            value.map(|value| format!("##teamcity[buildStatisticValue key='{STATISTIC_PREFIX}{key}' value='{value}']"))
        })
        .collect()
    }
}

/// The CPU time and the largest resident set of the child processes that ended.
struct ChildUsage {
    cpu_ms: u64,
    max_rss_mb: u64,
}

/// The fields of `accio stats --format json` that the command reads.
#[derive(Debug, Deserialize)]
struct Stats {
    files: Option<u64>,
}

/// Builds the index of the system `system` of the checkout `root` with the wrapper `accio`, and prints its measures.
/// Answers false, after a message, when `ACCIO_HOME` is not set or the build fails.
pub(crate) fn run(accio: &Path, root: &Path, system: &str, facts: &Facts) -> Result<bool, Box<dyn Error>> {
    let home = match index_home(env::var_os(HOME_ENV_VAR)) {
        Ok(home) => home,
        Err(message) => {
            eprintln!("code-gates: {message}");
            return Ok(false);
        }
    };
    let accio = Accio::of_system(accio, root, IndexSource::Prebuilt, facts);
    let started = Instant::now();
    let status = accio.command().arg("index").status()?;
    let wall = started.elapsed();
    let usage = child_usage();
    if !status.success() {
        eprintln!("code-gates: accio index failed with {status}");
        return Ok(false);
    }
    let stats = accio.command().args(["stats", "--format", "json"]).output()?;
    let measures = Measures {
        wall_ms: millis(wall),
        cpu_ms: usage.as_ref().map(|usage| usage.cpu_ms),
        max_rss_mb: usage.as_ref().map(|usage| usage.max_rss_mb),
        files: index_files(&String::from_utf8_lossy(&stats.stdout)),
    };
    println!("{}", measures.summary(system, &accio, &home));
    if env::var_os(TEAMCITY_ENV_VAR).is_some() {
        for statistic in measures.statistics() {
            println!("{statistic}");
        }
    }
    Ok(true)
}

/// The index home of the build: the value of `ACCIO_HOME`, which must be set and not empty.
pub(crate) fn index_home(value: Option<OsString>) -> Result<String, String> {
    match value {
        Some(home) if !home.is_empty() => Ok(home.to_string_lossy().into_owned()),
        _ => Err(format!(
            "--index needs {HOME_ENV_VAR}, the index home of the build; it never builds into the index home of the user"
        )),
    }
}

/// The file count of the index in the answer of `accio stats --format json`, or `None` when it states none.
pub(crate) fn index_files(json: &str) -> Option<u64> {
    serde_json::from_str::<Stats>(json).ok()?.files
}

fn millis(duration: Duration) -> u64 {
    u64::try_from(duration.as_millis()).unwrap_or(u64::MAX)
}

#[cfg(unix)]
fn child_usage() -> Option<ChildUsage> {
    // SAFETY: `rusage` is a C struct of integers, so all zero bytes are a valid value.
    let mut usage: libc::rusage = unsafe { std::mem::zeroed() };
    // SAFETY: `getrusage` writes one `rusage` to `usage`.
    if unsafe { libc::getrusage(libc::RUSAGE_CHILDREN, &raw mut usage) } != 0 {
        return None;
    }
    let micros = |time: libc::timeval| u64::try_from(time.tv_sec).unwrap_or(0) * 1_000_000 + u64::try_from(time.tv_usec).unwrap_or(0);
    // macOS gives the resident set in bytes, Linux in KiB.
    let max_rss = u64::try_from(usage.ru_maxrss).unwrap_or(0);
    let max_rss_bytes = if cfg!(target_os = "macos") { max_rss } else { max_rss * 1024 };
    Some(ChildUsage {
        cpu_ms: (micros(usage.ru_utime) + micros(usage.ru_stime)) / 1000,
        max_rss_mb: max_rss_bytes / (1024 * 1024),
    })
}

#[cfg(not(unix))]
const fn child_usage() -> Option<ChildUsage> {
    None
}

#[cfg(test)]
mod tests;
