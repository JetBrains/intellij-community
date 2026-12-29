// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Turns the output of a libtest binary into the JUnit XML report Bazel reads from `XML_OUTPUT_FILE`.
//!
//! libtest writes no report of its own. Without one, Bazel synthesizes a report which holds a single test
//! case for the whole target. This tool runs the test binary with `--format json`, and it writes one test
//! case per test.
//!
//! The JSON format needs `-Z unstable-options`, which a stable toolchain accepts only when
//! `RUSTC_BOOTSTRAP` is in the environment of the test process. The JUnit format of libtest needs the same
//! flag, but it buffers the whole document, it escapes no message, and it holds no output of a test which
//! failed. A test which forks then writes the document twice. The JSON format has none of these faults,
//! because libtest writes one self-contained line per event.
//!
//! libtest knows nothing of Bazel's sharding, and Bazel fails a sharded test whose runner does not say it
//! shards. So this tool does: it lists the tests, runs the slice of the sorted list that belongs to its shard,
//! and touches the status file Bazel checks.
//!
//! A target can split the tests of its binary by a module, with `--wrapper-include-module=<module>` or
//! `--wrapper-exclude-module=<module>`, so two targets run the two parts of one binary. libtest would read a
//! filter and a `--skip` as alternatives, and `--exact` changes the meaning of both. So this tool chooses the
//! tests itself: it lists them, keeps the part of the split, applies the filters of the target and of Bazel as
//! libtest does, and runs the result by the exact names. A shard chooses its tests the same way, so a
//! positional filter of the target holds once and runs no test of another shard.
//!
//! A target can run the tests of several JUnit classes in one process, with
//! `--wrapper-class-for-module=<module>=<class>` for each module. The report then holds one suite for each class, as
//! the report of a JUnit run does. [`classes`] describes the option.

mod classes;
mod event;
mod junit;
mod report;

use crate::classes::Classes;
use crate::event::{Event, Outcome, TestResult};
use crate::junit::{ROOT_CLASS_NAME, write_report};
use crate::report::Report;
use runfiles::Runfiles;
use std::error::Error;
use std::ffi::{OsStr, OsString};
use std::fs::File;
use std::io::{self, BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, ExitStatus, Stdio};
use std::time::Instant;
use std::{env, process};

/// Runfiles path of the test binary to run. The `rust_test_junit` rule sets it.
const TEST_ENV_VAR: &str = "LIBTEST_JUNIT_TEST";

/// Where Bazel wants the report of the test.
const REPORT_ENV_VAR: &str = "XML_OUTPUT_FILE";

/// The test names `--test_filter` asks for, separated by a comma.
const FILTER_ENV_VAR: &str = "TESTBRIDGE_TEST_ONLY";

/// How many shards run the target, and which one this process is. Bazel sets both only for a sharded test.
const TOTAL_SHARDS_ENV_VAR: &str = "TEST_TOTAL_SHARDS";
const SHARD_INDEX_ENV_VAR: &str = "TEST_SHARD_INDEX";

/// The file a test runner touches to tell Bazel that it shards. Bazel fails a sharded test that leaves it alone,
/// because each shard would then run every test.
const SHARD_STATUS_ENV_VAR: &str = "TEST_SHARD_STATUS_FILE";

/// The label of the test target, which names the suite of the report.
const TARGET_ENV_VAR: &str = "TEST_TARGET";

/// The one class name of every test case of the report. The `junit_class` argument of the `rust_test_junit` rule sets
/// it, so a Rust test that replaces a JUnit test keeps the names of its cases.
const CLASS_ENV_VAR: &str = "LIBTEST_JUNIT_CLASS";

/// The name of the suite when Bazel names no target, such as in a local run of this tool.
const DEFAULT_SUITE: &str = "test";

/// The most bytes of test names that one run of the test binary gets on its command line. A selection with more names
/// runs in several batches, one after the other.
///
/// Windows ends a command line at 32 767 characters, and `CreateProcess` fails with "The filename or extension is too
/// long" (os error 206) above that. The names of a large crate fill more. The rest of the line holds the path of the
/// test binary and the arguments of the target. Other systems take far more, so they run every test at once.
const MAX_NAMES_BYTES: usize = if cfg!(windows) { 24_000 } else { usize::MAX };

/// The flags which make libtest write the JSON format and the duration of every test.
const JSON_FORMAT_ARGS: [&str; 5] = [
    "-Z",
    "unstable-options",
    "--format",
    "json", // why not `junit` and no wrapper instead? Because that Rust options is not ready yet, if the test itself could start a process that pollutes stdout which breaks the produced XML...
    "--report-time",
];

/// The variable which unlocks `-Z unstable-options` on a stable toolchain. libtest accepts any value.
const BOOTSTRAP_ENV_VAR: &str = "RUSTC_BOOTSTRAP";

/// The option of Bazel's Java launcher. A CI build that runs every test under a pattern passes it with
/// `--test_arg` to each target of the pattern, a Rust one too, and libtest fails on an option it does not know.
const JVM_FLAG_PREFIX: &str = "--jvm_flag=";

/// The temporary directory of the test, which Bazel sets.
const TEST_TMPDIR_ENV_VAR: &str = "TEST_TMPDIR";

/// The variable that names the home directory on Windows. `std::env::home_dir` reads it there, and not `HOME`.
const WINDOWS_HOME_ENV_VAR: &str = "USERPROFILE";

/// The name of the case which reports a test binary that died before it reported the fault.
const CRASH_CASE_NAME: &str = "the_test_binary_exited_early";

fn main() {
    match run() {
        Ok(exit_code) => process::exit(exit_code),
        Err(error) => {
            eprintln!("Failed to run the test: {error}");
            process::exit(1);
        }
    }
}

/// Runs the test binary, prints a readable log, writes the report, and returns the exit code of the test.
///
/// The arguments of the target come first, because libtest keeps the first value of an option. An explicit
/// `--format` in `--test_arg` then wins, and libtest writes no event this tool can read.
fn run() -> Result<i32, Box<dyn Error>> {
    let test = test_binary()?;
    let args = env::args_os().skip(1).filter(|arg| !is_jvm_flag(arg));
    let (split, rest) = ModuleSplit::take_from(args);
    let class = env::var(CLASS_ENV_VAR).ok().filter(|class| !class.is_empty());
    let (classes, mut target_args) = Classes::take_from(class, rest)?;
    let report_path = env::var_os(REPORT_ENV_VAR).map(PathBuf::from);
    let suite = env::var(TARGET_ENV_VAR).unwrap_or_else(|_| DEFAULT_SUITE.to_owned());

    let filters = filters(&env::var(FILTER_ENV_VAR).unwrap_or_default(), &classes);
    let shard = shard();
    if shard.is_some() {
        if let Some(status) = env::var_os(SHARD_STATUS_ENV_VAR) {
            File::create(status)?;
        }
    }
    // A filter of Bazel can ask for the tests of the class of a module, which no filter of libtest expresses.
    let chooses = split.is_active() || shard.is_some() || classes.maps_modules();
    let listing = if chooses || classes.is_active() {
        list_tests(&test, &[])?
    } else {
        Vec::new()
    };
    classes.check(&listing)?;
    let chosen = if chooses {
        // The tool chooses the tests itself and runs them by their exact names, so the filters of the
        // target, of Bazel and of the split all hold once, and libtest gets no filter that would add an
        // alternative to the names or that `--exact` changes.
        let (libtest_filters, rest) = LibtestFilters::take_from(target_args);
        target_args = rest;
        let names = select(listing, &filters, &libtest_filters, &split, &classes);
        Some(match &shard {
            Some(shard) => shard.slice(names),
            None => names,
        })
    } else {
        None
    };
    let selections = match chosen {
        Some(mine) if mine.is_empty() => {
            // More shards than tests, or a split that keeps no test: this one has nothing to run, which is
            // a pass with an empty report rather than a test binary that reported nothing.
            if let Some(path) = &report_path {
                let mut file = File::create(path)?;
                write_report(&Report::new(suite), 0.0, &classes, &mut file)?;
            }
            return Ok(0);
        }
        Some(mine) => batches(mine, MAX_NAMES_BYTES)
            .into_iter()
            .map(|names| std::iter::once("--exact".to_owned()).chain(names).collect())
            .collect(),
        None => vec![libtest_positional(&filters)],
    };

    let started = Instant::now();
    let mut report = Report::new(suite);
    let mut code = 0;
    for (index, selection) in selections.iter().enumerate() {
        let failed_before = failed(&report);
        let batch_code = run_batch(&test, &target_args, selection, started, &mut report)?;
        if code == 0 {
            code = batch_code;
        }
        // A batch which aborts or overflows its stack ends the whole process, and every test which did finish
        // passed. Without this case the report holds a green list of tests under a target which failed. The case
        // belongs to its batch, so a failure in another batch hides no crash and a crash hides no failure.
        let name = if selections.len() > 1 {
            format!("{CRASH_CASE_NAME}_{}", index + 1)
        } else {
            CRASH_CASE_NAME.to_owned()
        };
        record_crash(&mut report, name, batch_code, failed_before);
    }
    let seconds = started.elapsed().as_secs_f64();

    if !report.started() {
        // libtest writes no event when it runs no test, as `--list` does, and none when it failed to
        // start. A test which exited well and reported nothing means this tool never reached the JSON
        // format. The target must not pass then, because it ran no test at all.
        if report_path.is_some() && code == 0 {
            return Err(io::Error::other(
                "The test binary reported no event and exited with 0. An explicit `--format` or a bare \
                 `--` in the arguments of the target stops libtest from writing the JSON format.",
            )
            .into());
        }
        return Ok(code);
    }

    print_summary(&mut io::stdout().lock(), &report)?;
    if let Some(path) = &report_path {
        let mut file = File::create(path)?;
        write_report(&report, seconds, &classes, &mut file)?;
        file.flush()?;
    }
    Ok(code)
}

/// How many tests of `report` failed or timed out.
fn failed(report: &Report) -> usize {
    let counts = report.counts();
    counts.failures + counts.errors
}

/// Records the case `name` for a batch that ended with `code` and reported no failure of its own, when the run
/// started. `failed_before` is `failed(report)` before the batch. The tests that still ran belong to this batch alone.
fn record_crash(report: &mut Report, name: String, code: i32, failed_before: usize) {
    let message = crash_message(code, &report.running());
    report.forget_running();
    if report.started() && code != 0 && failed(report) == failed_before {
        report.record(Event::TestFinished(TestResult {
            name,
            outcome: Outcome::Failed,
            seconds: None,
            message: Some(message),
            stdout: None,
        }));
    }
}

/// The command that starts the test binary `test`, with the variables that no test binary gets as Bazel gives them.
///
/// Bazel gives each test a home directory of its own with `HOME`. A test on Windows would keep the home of the user, and
/// write the files of the user there, so `USERPROFILE` names the temporary directory of the test too. Windows finds the
/// folder of the local application data in that home, and only when it exists.
fn test_command(test: &Path) -> io::Result<Command> {
    let mut command = Command::new(test);
    // This tool owns the report, and it gives the filters to libtest as positional arguments.
    command.env_remove(REPORT_ENV_VAR).env_remove(FILTER_ENV_VAR);
    if let Some(home) = windows_home(cfg!(windows), env::var_os(TEST_TMPDIR_ENV_VAR)) {
        std::fs::create_dir_all(Path::new(&home).join("AppData").join("Local"))?;
        command.env(WINDOWS_HOME_ENV_VAR, home);
    }
    Ok(command)
}

/// The home directory of a test on Windows, its temporary directory `temporary`. It is `None` on another OS and in a run
/// without Bazel.
fn windows_home(windows: bool, temporary: Option<OsString>) -> Option<OsString> {
    temporary.filter(|temporary| windows && !temporary.is_empty())
}

/// Runs the test binary once with the arguments of the target and the tests of `selection`, records its events in
/// `report` with their time since `started`, and returns its exit code.
fn run_batch(
    test: &Path,
    target_args: &[OsString],
    selection: &[String],
    started: Instant,
    report: &mut Report,
) -> Result<i32, Box<dyn Error>> {
    let mut child = test_command(test)?
        .args(target_args)
        .args(JSON_FORMAT_ARGS)
        .args(selection)
        .env(BOOTSTRAP_ENV_VAR, "1")
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::inherit())
        .spawn()?;
    let output = child.stdout.take().expect("the piped output of the test");
    read_events(output, started, report)?;
    Ok(exit_code(child.wait()?))
}

/// The message of the case which reports a test binary that died before it reported the fault.
///
/// libtest writes the start of a test and its result apart, so a test which ran and reported nothing
/// names the fault. There is more than one such test whenever libtest runs tests in parallel, and the
/// message then holds every candidate.
fn crash_message(code: i32, running: &[&str]) -> String {
    let exit = format!("The test binary exited with {code} and reported no failure of its own.");
    match running {
        [] => exit,
        [name] => format!("{exit} The test which still ran is {name}."),
        names => format!("{exit} The tests which still ran are {}.", names.join(", ")),
    }
}

/// The test binary the `rust_test_junit` rule named, resolved through the runfiles of this process.
fn test_binary() -> Result<PathBuf, Box<dyn Error>> {
    let rlocation_path = env::var(TEST_ENV_VAR)
        .map_err(|error| io::Error::other(format!("Expected the runfiles path of the test binary in {TEST_ENV_VAR}: {error}")))?;
    let runfiles = Runfiles::create()?;
    let test = runfiles
        .rlocation(&rlocation_path)
        .ok_or_else(|| io::Error::other(format!("Cannot resolve runfile '{rlocation_path}'")))?;
    Ok(test)
}

/// This process's part of a sharded test.
#[derive(Debug, PartialEq)]
struct Shard {
    index: usize,
    total: usize,
}

impl Shard {
    /// The tests of this shard: every `total`-th name of the sorted list, starting at `index`, so the shards
    /// together run each test once whatever order libtest listed them in.
    fn slice(&self, mut names: Vec<String>) -> Vec<String> {
        names.sort();
        names
            .into_iter()
            .enumerate()
            .filter(|(position, _)| position % self.total == self.index)
            .map(|(_, name)| name)
            .collect()
    }
}

/// The shard Bazel asked this process to run, when the test is sharded at all.
fn shard() -> Option<Shard> {
    let total = env::var(TOTAL_SHARDS_ENV_VAR).ok()?.parse().ok()?;
    let index = env::var(SHARD_INDEX_ENV_VAR).ok()?.parse().ok()?;
    parse_shard(total, index)
}

fn parse_shard(total: usize, index: usize) -> Option<Shard> {
    (total > 1 && index < total).then_some(Shard { index, total })
}

/// The option of the tool that keeps only the tests of a module: `--wrapper-include-module=real_git`.
const INCLUDE_MODULE_OPTION: &str = "--wrapper-include-module=";

/// The option of the tool that drops the tests of a module: `--wrapper-exclude-module=real_git`.
const EXCLUDE_MODULE_OPTION: &str = "--wrapper-exclude-module=";

/// The split of the tests of one binary into two targets by a module. A test is in a module when one
/// segment of the module path of its name, which is every segment but the last, is the module:
/// `a::real_git::b::c` is in `real_git` and in `b`, and `a::real_git_cache::c` is in neither. The tool reads
/// the options and never gives them to libtest.
#[derive(Debug, Default, PartialEq)]
struct ModuleSplit {
    include: Vec<String>,
    exclude: Vec<String>,
}

impl ModuleSplit {
    /// The split of the options of the tool in `args`, and the other arguments in their order.
    fn take_from(args: impl IntoIterator<Item = OsString>) -> (Self, Vec<OsString>) {
        let mut split = Self::default();
        let mut rest = Vec::new();
        for arg in args {
            let text = arg.to_str().unwrap_or_default();
            if let Some(module) = text.strip_prefix(INCLUDE_MODULE_OPTION) {
                split.include.push(module.to_owned());
            } else if let Some(module) = text.strip_prefix(EXCLUDE_MODULE_OPTION) {
                split.exclude.push(module.to_owned());
            } else {
                rest.push(arg);
            }
        }
        (split, rest)
    }

    const fn is_active(&self) -> bool {
        !self.include.is_empty() || !self.exclude.is_empty()
    }

    /// Whether the test `name` is in the part of the split: in a module of `include`, when it names one,
    /// and in no module of `exclude`.
    fn keeps(&self, name: &str) -> bool {
        let is_in = |module: &String| is_in_module(name, module);
        (self.include.is_empty() || self.include.iter().any(is_in)) && !self.exclude.iter().any(is_in)
    }
}

/// Whether the test `name` is in `module`: one segment of its module path, which is every segment but the last, is
/// the module.
pub(crate) fn is_in_module(name: &str, module: &str) -> bool {
    name.rsplit_once("::")
        .is_some_and(|(path, _)| path.split("::").any(|segment| segment == module))
}

/// The options of libtest whose value is the next argument. An argument after one of them is no filter.
const VALUED_OPTIONS: [&str; 7] = [
    "--logfile",
    "--test-threads",
    "--color",
    "--format",
    "-Z",
    "--shuffle-seed",
    "--skip",
];

/// The filters of libtest in the arguments of a target: each positional filter, `--exact` and each
/// `--skip`. A split or a shard reads them, because the tool then runs the tests by their exact names, and
/// libtest would add a positional filter as an alternative to the names and read `--skip` as exact too.
#[derive(Debug, Default, PartialEq)]
struct LibtestFilters {
    filters: Vec<String>,
    exact: bool,
    skip: Vec<String>,
}

impl LibtestFilters {
    /// The filters in `args`, and the other arguments in their order. An argument that is no option and
    /// no value of an option of [`VALUED_OPTIONS`] is a positional filter.
    fn take_from(args: Vec<OsString>) -> (Self, Vec<OsString>) {
        let mut filters = Self::default();
        let mut rest = Vec::new();
        let mut args = args.into_iter();
        while let Some(arg) = args.next() {
            let Some(text) = arg.to_str() else {
                rest.push(arg);
                continue;
            };
            if text == "--exact" {
                filters.exact = true;
            } else if text == "--skip" {
                filters.skip.extend(args.next().map(|value| value.to_string_lossy().into_owned()));
            } else if let Some(skip) = text.strip_prefix("--skip=") {
                filters.skip.push(skip.to_owned());
            } else if VALUED_OPTIONS.contains(&text) {
                rest.push(arg);
                rest.extend(args.next());
            } else if text.starts_with('-') {
                rest.push(arg);
            } else {
                filters.filters.push(text.to_owned());
            }
        }
        (filters, rest)
    }

    /// Whether `name` matches `filter` as libtest matches it: the whole name with `--exact`, else a part.
    fn matches(&self, name: &str, filter: &str) -> bool {
        if self.exact { name == filter } else { name.contains(filter) }
    }
}

/// The tests of `names` that a split or a shard chooses from, in their order: each one that a filter of
/// Bazel in `filters` or a positional filter of the target matches, when there is one, that no `--skip`
/// matches, and that the split keeps. A filter of a class matches the tests that `classes` gives that class.
fn select(names: Vec<String>, filters: &[Filter], libtest: &LibtestFilters, split: &ModuleSplit, classes: &Classes) -> Vec<String> {
    let unfiltered = filters.is_empty() && libtest.filters.is_empty();
    let matches = |name: &str| {
        filters.iter().any(|filter| {
            filter.class.as_deref().is_none_or(|class| classes.class_of(name) == Some(class))
                && filter.name.as_deref().is_none_or(|text| libtest.matches(name, text))
        }) || libtest.filters.iter().any(|filter| libtest.matches(name, filter))
    };
    names
        .into_iter()
        .filter(|name| unfiltered || matches(name))
        .filter(|name| !libtest.skip.iter().any(|skip| libtest.matches(name, skip)))
        .filter(|name| split.keeps(name))
        .collect()
}

/// `names` in order, split into batches whose names, each with a separator, take at most `limit` bytes. A name longer
/// than `limit` gets a batch of its own.
fn batches(names: Vec<String>, limit: usize) -> Vec<Vec<String>> {
    let mut batches: Vec<Vec<String>> = Vec::new();
    let mut size: usize = 0;
    for name in names {
        let cost = name.len().saturating_add(1);
        match batches.last_mut() {
            Some(batch) if size.saturating_add(cost) <= limit => {
                batch.push(name);
                size += cost;
            }
            _ => {
                batches.push(vec![name]);
                size = cost;
            }
        }
    }
    batches
}

/// The names of the tests the filters select, from libtest's own listing.
fn list_tests(test: &Path, filters: &[String]) -> io::Result<Vec<String>> {
    let output = test_command(test)?
        .args(["--list", "--format", "terse"])
        .args(filters)
        .stdin(Stdio::null())
        .stderr(Stdio::inherit())
        .output()?;
    if !output.status.success() {
        return Err(io::Error::other(format!(
            "The test binary could not list its tests: {}",
            output.status
        )));
    }
    Ok(test_names(&String::from_utf8_lossy(&output.stdout)))
}

/// The test names of a `--list --format terse` listing, whose lines read `<name>: test` or `<name>: bench`.
fn test_names(listing: &str) -> Vec<String> {
    listing
        .lines()
        .filter_map(|line| line.strip_suffix(": test"))
        .map(str::to_owned)
        .collect()
}

/// Whether an argument of the target is meant for the Java launcher, which a Rust test never has.
fn is_jvm_flag(arg: &OsStr) -> bool {
    arg.to_str().is_some_and(|arg| arg.starts_with(JVM_FLAG_PREFIX))
}

/// One test name that Bazel asks for.
#[derive(Debug, PartialEq)]
struct Filter {
    /// The class of the report whose tests the filter asks for, or `None` for the tests of every class.
    class: Option<String>,
    /// The text that libtest matches against the name of a test, or `None` for every test of `class`.
    name: Option<String>,
}

/// The test names Bazel asks for.
///
/// With a class for the report, a filter can name a case as JUnit does: `<class>#<case>` asks for the case of the
/// class, and the class alone asks for every test of the class.
///
/// Without a class of the target, a filter can name a test at the root of the crate as the report names it:
/// `crate::<name>` asks for `<name>`. libtest names no test with the prefix `crate::`, so this changes no other filter.
fn filters(value: &str, classes: &Classes) -> Vec<Filter> {
    value
        .split(',')
        .filter(|filter| !filter.is_empty())
        .map(|filter| {
            if classes.names(filter) {
                return Filter {
                    class: Some(filter.to_owned()),
                    name: None,
                };
            }
            if let Some((class, case)) = filter.split_once('#').filter(|(class, _)| classes.names(class)) {
                return Filter {
                    class: Some(class.to_owned()),
                    name: Some(case.to_owned()),
                };
            }
            let name = if classes.is_active() {
                filter
            } else {
                filter
                    .strip_prefix(ROOT_CLASS_NAME)
                    .and_then(|name| name.strip_prefix("::"))
                    .unwrap_or(filter)
            };
            Filter {
                class: None,
                name: Some(name.to_owned()),
            }
        })
        .collect()
}

/// The positional filters of libtest for the `filters` of Bazel, when the tool does not choose the tests itself. Every
/// test then has the one class of the target, so a filter of the class alone asks for no test in particular.
fn libtest_positional(filters: &[Filter]) -> Vec<String> {
    filters.iter().filter_map(|filter| filter.name.clone()).collect()
}

/// Reads the output of the test, prints a readable log, and records every event.
fn read_events(output: impl Read, started: Instant, report: &mut Report) -> io::Result<()> {
    let mut log = io::stdout().lock();
    let mut reader = BufReader::new(output);
    let mut line = Vec::new();
    loop {
        line.clear();
        // A test which writes bytes of its own can break the encoding, which must not end the run.
        if reader.read_until(b'\n', &mut line)? == 0 {
            break;
        }
        let text = String::from_utf8_lossy(&line);
        let text = text.trim_end_matches(['\n', '\r']);
        match split_event(text) {
            Some((noise, event)) => {
                // The words of a test come before the event, and they carry no break of their own.
                if !noise.is_empty() {
                    writeln!(log, "{noise}")?;
                }
                print_event(&mut log, &event)?;
                report.record_at(event, started.elapsed().as_secs_f64());
            }
            // A line this tool does not understand still belongs in the log of the test.
            None => writeln!(log, "{text}")?,
        }
    }
    log.flush()
}

/// The event at the end of one line, and the words a test wrote in front of it.
///
/// `--nocapture` lets a test write to the output of the process while libtest writes its events.
/// libtest writes one whole line for each event, and it holds the lock of the output for that line. A
/// test which wrote no break of its own therefore puts its words in front of the next event, and the
/// event stays whole at the end of the line. Without this split the report loses that event, and it
/// reports fewer tests than the run holds.
fn split_event(text: &str) -> Option<(&str, Event)> {
    match Event::parse(text) {
        Some(event) => Some(("", event)),
        // An event ends with a brace. The condition keeps a long line of a test off the scan.
        None if text.ends_with('}') => text
            .match_indices('{')
            .find_map(|(start, _)| Some((&text[..start], Event::parse(&text[start..])?))),
        None => None,
    }
}

/// Prints one event the way the default format of libtest does, so the log of the test stays readable.
fn print_event(log: &mut impl Write, event: &Event) -> io::Result<()> {
    match event {
        Event::Other | Event::TestStarted { .. } => Ok(()),
        Event::SuiteStarted { test_count } => writeln!(log, "running {test_count} tests"),
        Event::TestStillRunning { name } => writeln!(log, "test {name} ... still running"),
        Event::TestFinished(result) => print_result(log, result),
    }
}

fn print_result(log: &mut impl Write, result: &TestResult) -> io::Result<()> {
    let outcome = match result.outcome {
        Outcome::Passed => "ok",
        Outcome::Failed => "FAILED",
        Outcome::Ignored => "ignored",
        Outcome::TimedOut => "TIMED OUT",
    };
    match result.seconds {
        Some(seconds) => writeln!(log, "test {} ... {outcome} ({seconds:.3}s)", result.name)?,
        None => writeln!(log, "test {} ... {outcome}", result.name)?,
    }

    if let Some(message) = &result.message {
        writeln!(log, "  {message}")?;
    }
    if let Some(stdout) = &result.stdout {
        writeln!(log, "---- {} output ----", result.name)?;
        write!(log, "{stdout}")?;
        if !stdout.ends_with('\n') {
            writeln!(log)?;
        }
    }
    Ok(())
}

fn print_summary(log: &mut impl Write, report: &Report) -> io::Result<()> {
    let counts = report.counts();
    let outcome = if counts.failures + counts.errors == 0 { "ok" } else { "FAILED" };
    writeln!(
        log,
        "test result: {outcome}. {} passed; {} failed; {} timed out; {} ignored",
        counts.passed(),
        counts.failures,
        counts.errors,
        counts.skipped,
    )
}

/// The exit code of the test, or the signal which ended it.
#[cfg(unix)]
fn exit_code(status: ExitStatus) -> i32 {
    use std::os::unix::process::ExitStatusExt;

    status.code().unwrap_or_else(|| 128 + status.signal().unwrap_or_default())
}

/// The exit code of the test. Windows ends a process with a code, never with a signal.
#[cfg(not(unix))]
fn exit_code(status: ExitStatus) -> i32 {
    status.code().unwrap_or(1)
}

#[cfg(test)]
mod tests;
