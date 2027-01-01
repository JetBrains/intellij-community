//! Result collection: the BEP says which test.xml files to open, the files say what actually ran, and one decision
//! table turns the whole into a status and an exit code.

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::path::Path;

use bt_junit::{self as junit, TestCase};
use serde::{Deserialize, Serialize};

use crate::bep::{BepAttempt, BepSummary};
use crate::exit;
use crate::runtime::Runtime;

/// The verdict a run gets. It pairs one-for-one with an exit code, and [`classify_run`] is the only place that
/// decides either.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RunStatus {
    Pass,
    Fail,
    /// A `--runs N` run in which each failed test also passed in another run. Its exit code is the one of [`Self::Fail`].
    Flaky,
    NoTests,
    BuildFailed,
    Infra,
}

/// One bazel test target's outcome, aggregated over its shards and attempts.
///
/// The serde names are the `--json` contract: this struct is published verbatim as the payload's `targets`, so a
/// field rename here is a breaking change for a caller nobody can recompile.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TargetResult {
    pub label: String,
    pub tests: u32,
    pub failed: u32,
    pub skipped: u32,
    pub flaky: u32,
    pub cached: bool,
    pub shards: u32,
    /// The target's own wall time: its slowest shard, since shards run concurrently. Their sum would report a 30 s
    /// target as costing three minutes.
    pub duration_ms: u64,
    /// The fixed cost of a shard: the median over the shards of the shard wall time less the seconds of its test
    /// classes. It is the start of the JVM and the work outside the classes. `None` without a shard that ran and passed.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fixed_ms: Option<u64>,
    /// The seconds of the test classes of the shards that ran and passed, summed. A nested class counts once, inside
    /// its outer class.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub test_ms: Option<u64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub log_path: Option<String>,
    /// The runner's own exit code, when bazel had to synthesize the report because the runner wrote none. 42 is
    /// "the filter matched no test class", which is why absent and 0 must stay distinguishable.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub wrapper_exit_code: Option<i32>,
}

/// The text that the JUnit runner writes as the failure of each test that had not ended when the runner was stopped.
/// `TestCaseXmlRenderer` of `community/platform/testFramework/bootstrap` writes it.
pub const INTERRUPTED_DETAIL: &str = "Test timed out and was interrupted";

/// One shard that Bazel stopped at the timeout of its target.
///
/// The JUnit runner then marks each test that had not ended as failed with [`INTERRUPTED_DETAIL`]. Such a test did not
/// fail: the shard ran out of time. So the run reports the shard, and the test only as the place where the shard
/// stopped.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShardTimeout {
    pub label: String,
    /// The shard, from 1.
    pub shard: u32,
    /// The shards of the target in this run.
    pub shards: u32,
    pub duration_ms: u64,
    /// The tests that had not ended, as `<class>#<name>`.
    pub interrupted: Vec<String>,
}

/// One failed test case and the label of the target that ran it, as the BEP names it.
#[derive(Clone, Debug, PartialEq)]
pub struct Failure {
    pub label: String,
    pub case: TestCase,
}

/// One test over the runs of `--runs N`: its last failure, and in how many of the runs it failed.
#[derive(Clone, Debug, PartialEq)]
pub struct RepeatedFailure {
    pub failure: Failure,
    pub failed: u32,
    pub runs: u32,
}

/// Folds the `--runs_per_test=N` runs of a result into one answer a test: one failure a test with the count of the
/// runs it failed in, the counts of each target as one run gives them, and the status `FLAKY` when every failed test
/// also passed in another run. The failures of the result become one a test, in the order of the first failure of
/// each, and the answer lists them in the same order.
///
/// Bazel reports each run as its own attempt, so [`collect_results`] counts the tests of a target N times and lists a
/// test that failed in k runs k times. The runs of one target do not all report a test when a run stopped early, so
/// the count of a run is the count over the runs divided by N, rounded up.
pub fn fold_runs(result: &mut RunResult, runs: u32) -> Vec<RepeatedFailure> {
    let runs = runs.max(1);
    let mut repeats: Vec<RepeatedFailure> = Vec::new();
    for failure in result.failures.drain(..) {
        let same = |known: &RepeatedFailure| {
            known.failure.label == failure.label
                && known.failure.case.class_name == failure.case.class_name
                && known.failure.case.name == failure.case.name
        };
        match repeats.iter_mut().find(|known| same(known)) {
            Some(known) => {
                known.failed = known.failed.saturating_add(1).min(runs);
                known.failure = failure;
            }
            None => repeats.push(RepeatedFailure { failure, failed: 1, runs }),
        }
    }
    result.failures = repeats.iter().map(|repeat| repeat.failure.clone()).collect();
    for target in &mut result.targets {
        target.tests = target.tests.div_ceil(runs);
        target.skipped = target.skipped.div_ceil(runs);
        target.failed = u32::try_from(repeats.iter().filter(|repeat| repeat.failure.label == target.label).count()).unwrap_or(u32::MAX);
    }
    if result.status == RunStatus::Fail && !repeats.is_empty() && repeats.iter().all(|repeat| repeat.failed < runs) {
        result.status = RunStatus::Flaky;
        result.exit_code = RunStatus::Flaky.exit_code();
    }
    repeats
}

/// One target or shard that passed only on a retry.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct FlakyRun {
    pub id: String,
    pub attempts: u32,
}

/// Everything one bazel run produced.
#[derive(Clone, Debug, PartialEq)]
pub struct RunResult {
    pub status: RunStatus,
    pub exit_code: u8,
    pub duration_ms: u64,
    pub targets: Vec<TargetResult>,
    pub failures: Vec<Failure>,
    pub flaky: Vec<FlakyRun>,
    pub build_errors: Vec<String>,
    /// The details are incomplete: a failed attempt whose test.xml was not there, or a BEP file with no events. The
    /// digest says so, and the classifier can turn it into [`RunStatus::Infra`], because a partial reading must
    /// never be reported as a confident green.
    pub degraded: bool,
    /// The class times of each target whose shards all ran in this run and passed. The class time budget of a lane and
    /// the shard advice read them.
    pub timings: Vec<TargetTiming>,
    /// The class times of each target with a shard timeout. They are lower bounds, because the classes after the
    /// timeout did not run. The shard advice reads them.
    pub lower_bounds: Vec<TargetTiming>,
    /// The shards that Bazel stopped at their timeout. Bazel exits 3 for them, so the run is FAIL.
    pub timeouts: Vec<ShardTimeout>,
    /// The class seconds of each target that reported a test result, cached and failed shards included, with what
    /// makes them incomplete. `bt shards --write` reads them.
    pub class_reports: Vec<ClassReport>,
}

impl RunStatus {
    /// How bad the status is: the status of several runs is the worst one.
    const fn severity(self) -> u8 {
        match self {
            Self::Pass => 0,
            Self::NoTests => 1,
            Self::Flaky => 2,
            Self::Fail => 3,
            Self::BuildFailed => 4,
            Self::Infra => 5,
        }
    }

    /// The exit code of a run with this status.
    pub const fn exit_code(self) -> u8 {
        match self {
            Self::Pass => exit::GREEN,
            Self::NoTests => exit::NO_TESTS,
            Self::Fail | Self::Flaky => exit::TEST_FAILED,
            Self::BuildFailed => exit::BUILD_FAILED,
            Self::Infra => exit::INFRA,
        }
    }
}

impl RunResult {
    /// One result of several bazel runs, such as the runs of the classes of several targets: the worst status, the
    /// durations summed, and the lists joined in the order of the runs.
    pub fn merge(results: Vec<Self>) -> Self {
        let mut merged = Self::empty();
        let mut status = RunStatus::Pass;
        for result in results {
            if result.status.severity() > status.severity() {
                status = result.status;
            }
            merged.duration_ms += result.duration_ms;
            merged.targets.extend(result.targets);
            merged.failures.extend(result.failures);
            merged.flaky.extend(result.flaky);
            merged.build_errors.extend(result.build_errors);
            merged.degraded |= result.degraded;
            merged.timings.extend(result.timings);
            merged.lower_bounds.extend(result.lower_bounds);
            merged.timeouts.extend(result.timeouts);
            merged.class_reports.extend(result.class_reports);
        }
        merged.status = status;
        merged.exit_code = status.exit_code();
        merged
    }

    /// A green result of nothing: the start of a merge, and the base of a result that a test builds.
    #[must_use]
    pub const fn empty() -> Self {
        Self {
            status: RunStatus::Pass,
            exit_code: exit::GREEN,
            duration_ms: 0,
            targets: Vec::new(),
            failures: Vec::new(),
            flaky: Vec::new(),
            build_errors: Vec::new(),
            degraded: false,
            timings: Vec::new(),
            lower_bounds: Vec::new(),
            timeouts: Vec::new(),
            class_reports: Vec::new(),
        }
    }
}

/// The class seconds of one target over the reports of all its shards, and what makes them incomplete.
#[derive(Clone, Debug, PartialEq)]
pub struct ClassReport {
    pub label: String,
    /// The shard count of the target: the `<n>` of `shard_<k>_of_<n>` in the paths of its reports, or the shards that
    /// reported when no path names a count.
    pub shards: u32,
    /// The shards that reported a test result in this run. An interrupted run reports fewer than [`Self::shards`].
    pub reported_shards: u32,
    /// The shards whose result came from the cache.
    pub cached_shards: u32,
    /// The test seconds of each class, by the suite name of test.xml, over all shards.
    pub class_seconds: BTreeMap<String, f64>,
    /// The shards without a report of the runner: no test.xml, a test.xml that cannot be read, or a report that Bazel
    /// wrote in place of the runner.
    pub missing_reports: u32,
    /// The shards that Bazel stopped at their timeout. Their reports miss the classes after the timeout.
    pub timed_out_shards: u32,
    /// The tests that failed in the reports.
    pub failed_tests: u32,
    /// The classes that the reports of two shards, or of two runs of one shard, name. A correct split runs a class
    /// once.
    pub repeated_classes: Vec<String>,
}

/// The test seconds of each class of one target, by the suite name of test.xml, over all its shards.
#[derive(Clone, Debug, PartialEq)]
pub struct TargetTiming {
    pub label: String,
    pub class_seconds: BTreeMap<String, f64>,
    /// The seconds of the test classes of each shard that ran and passed, in the order of the BEP. A nested class
    /// counts once, inside its outer class.
    pub shard_seconds: Vec<f64>,
}

/// The seconds of the classes, less each nested class whose outer class has a record. The suite of a class lasts until
/// its nested classes end, so the record of the outer class holds them already.
pub fn outer_class_seconds(class_seconds: &BTreeMap<String, f64>) -> f64 {
    outer_classes(class_seconds).map(|(_, seconds)| seconds).sum()
}

/// The classes that [`outer_class_seconds`] counts, with their seconds: each class whose outer classes have no record.
pub fn outer_classes(class_seconds: &BTreeMap<String, f64>) -> impl Iterator<Item = (&str, f64)> {
    class_seconds
        .iter()
        .filter(|(class, _)| {
            !class
                .match_indices('$')
                .any(|(position, _)| class_seconds.contains_key(&class[..position]))
        })
        .map(|(class, seconds)| (class.as_str(), *seconds))
}

/// The `<n>` of a directory `shard_<k>_of_<n>` in the path of a report, as Bazel names the logs of a sharded test.
fn shard_count_of_path(path: &str) -> Option<u32> {
    path.replace('\\', "/")
        .split('/')
        .find_map(|part| part.strip_prefix("shard_")?.split_once("_of_")?.1.parse().ok())
}

/// The median of the values, the mean of the two middle values for an even count. `None` for no value.
fn median(mut values: Vec<f64>) -> Option<f64> {
    values.sort_by(f64::total_cmp);
    let middle = values.len() / 2;
    match values.len() {
        0 => None,
        count if count % 2 == 1 => Some(values[middle]),
        _ => Some(f64::midpoint(values[middle - 1], values[middle])),
    }
}

/// The per-target counters, summed.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Totals {
    pub tests: u32,
    pub failed: u32,
    pub skipped: u32,
    pub flaky: u32,
}

pub fn totals_of(targets: &[TargetResult]) -> Totals {
    targets.iter().fold(Totals::default(), |sum, target| Totals {
        tests: sum.tests + target.tests,
        failed: sum.failed + target.failed,
        skipped: sum.skipped + target.skipped,
        flaky: sum.flaky + target.flaky,
    })
}

/// What the decision table reads. A struct rather than five parameters, because every one of them is consulted and
/// the order they are passed in must not be something a caller can get wrong.
#[derive(Clone, Copy, Debug)]
pub struct ClassifyInput<'a> {
    pub bazel_exit: i32,
    pub bep: &'a BepSummary,
    pub targets: &'a [TargetResult],
    pub build_errors: &'a [String],
    pub degraded: bool,
}

/// The status and exit code of a finished run.
///
/// Zero executed tests must never read as green. Bazel's own exit code cannot express it: a filter that matches
/// nothing exits the runner with 42, which bazel reports as an ordinary test failure, while a lane whose tag filter
/// matches no target exits 4 with nothing run at all.
///
/// The order of the branches is the table, and it is not arbitrary. Infrastructure comes first because a bazel that
/// never started says nothing about the tests. Build failures come before the test count because a target that did
/// not compile has no test count to be zero. `NO_TESTS` comes before failure counting because a runner that matched
/// nothing exits 3, and reading that as a test failure is a red run nobody can reproduce. A run of several targets in
/// which another target failed is a failure, because a target without tests must not hide it.
pub fn classify_run(input: ClassifyInput<'_>) -> (RunStatus, u8) {
    let sum = totals_of(input.targets);
    // A code that is no verdict says nothing about the tests: see [`is_verdict`].
    if !is_verdict(input.bazel_exit) || (input.degraded && input.targets.is_empty()) {
        return (RunStatus::Infra, exit::INFRA);
    }
    if input.bep.aborted.iter().any(|reason| reason == "ANALYSIS_FAILURE")
        || !input.bep.failed_to_build.is_empty()
        || !input.build_errors.is_empty()
        || input.bazel_exit == 1
    {
        return (RunStatus::BuildFailed, exit::BUILD_FAILED);
    }
    // Zero tests covers both an all-Bucketing sharding and an entirely assumeTrue-skipped lane.
    if input.bazel_exit == 4 || sum.tests == 0 || (filter_matched_no_class(input.targets) && !input.targets.iter().any(failed_with_tests)) {
        return (RunStatus::NoTests, exit::NO_TESTS);
    }
    if sum.failed > 0 || input.bazel_exit == 3 {
        return (RunStatus::Fail, exit::TEST_FAILED);
    }
    if input.bazel_exit != 0 {
        return (RunStatus::Infra, exit::INFRA);
    }
    (RunStatus::Pass, exit::GREEN)
}

/// Whether an exit code of bazel is a verdict on the build or the tests. The verdicts are 0, 1 for a failed build, 3 for a
/// failed test, and 4 for no test target. Each other code makes the run INFRA, such as 8 for an interrupt, 33 for no
/// memory, 127 for a wrapper that did not start, and a signal.
const fn is_verdict(code: i32) -> bool {
    matches!(code, 0 | 1 | 3 | 4)
}

/// Whether a target failed for another reason than a filter that matched no test class.
const fn failed_with_tests(target: &TargetResult) -> bool {
    match target.wrapper_exit_code {
        Some(42) => false,
        Some(code) => code != 0 || target.failed > 0,
        None => target.failed > 0,
    }
}

/// Whether any target's runner exited 42, "the test filter matched no test class". [`classify_run`] turns it into
/// NO_TESTS and the digest names it as the cause; both must agree.
pub fn filter_matched_no_class(targets: &[TargetResult]) -> bool {
    targets.iter().any(|target| target.wrapper_exit_code == Some(42))
}

/// The repository's out/bazel-testlogs spelling of the absolute execroot path bazel reports, so the path in a
/// digest is one an agent can open. A path with no `testlogs` segment is answered as it was.
///
/// Either separator, because a Windows BEP reports a backslash path: a marker spelled one way would never match it,
/// and the digest would then name a path under bazel's output base instead of one in the checkout. The answer is
/// forward-slash on both platforms, which Windows opens and which keeps one spelling in a digest an agent reads.
pub fn relativize_testlogs(path: &str) -> String {
    let normalized = path.replace('\\', "/");
    match normalized.split_once("/testlogs/") {
        Some((_, relative)) => format!("out/bazel-testlogs/{relative}"),
        None => path.to_owned(),
    }
}

/// Whether a case of `later`, the cases after `case` in its suite, passed under the class and the name of `case`.
fn passed_later(later: &[TestCase], case: &TestCase) -> bool {
    later
        .iter()
        .any(|next| next.outcome == junit::Outcome::Passed && next.class_name == case.class_name && next.name == case.name)
}

/// Strips the sandbox prefix off a compiler-reported path so it is clickable in the repo.
pub fn relativize_source_path(path: &str) -> &str {
    path.split_once("/execroot/_main/").map_or(path, |(_, relative)| relative)
}

/// One target under construction. The shard count is a set while it is built: the same shard can report several
/// attempts, and counting attempts as shards would make a flaky target look wider than it is.
struct Aggregate {
    label: String,
    tests: u32,
    failed: u32,
    skipped: u32,
    flaky: u32,
    cached: bool,
    shards: HashSet<(i64, i64)>,
    duration_ms: u64,
    log_path: Option<String>,
    wrapper_exit_code: Option<i32>,
    /// Whether every shard ran and passed, and its test.xml was read: only then are the class times whole.
    timed: bool,
    class_seconds: BTreeMap<String, f64>,
    /// The wall seconds and the outer class seconds of each shard that ran, passed and ran a test class.
    shard_costs: Vec<(f64, f64)>,
    /// The outer class seconds of each shard that ran and passed, also of a shard without a test class.
    shard_seconds: Vec<f64>,
    /// The shard of the first report of each class, as its run and its shard.
    class_shards: HashMap<String, (i64, i64)>,
    /// See [`ClassReport::missing_reports`].
    missing_reports: u32,
    /// See [`ClassReport::repeated_classes`].
    repeated_classes: BTreeSet<String>,
    /// The largest `<n>` of `shard_<k>_of_<n>` in the paths of the reports, see [`ClassReport::shards`].
    declared_shards: Option<u32>,
    /// See [`ClassReport::cached_shards`].
    cached_shards: u32,
    /// The shards that timed out, as [`ShardTimeout`] without the shard count, which is known only at the end.
    timeouts: Vec<ShardTimeout>,
}

/// Reads a finished run.
pub fn collect_results(runtime: &dyn Runtime, bep: &BepSummary, duration_ms: u64, bazel_exit: i32, bazel_output: &str) -> RunResult {
    // The last attempt per (label, run, shard) decides the outcome; earlier ones only signal flakiness. Groups keep
    // their first-seen order, because the `targets` array is part of the published payload.
    let mut groups: Vec<Vec<&BepAttempt>> = Vec::new();
    let mut group_of: HashMap<(&str, i64, i64), usize> = HashMap::new();
    for attempt in &bep.attempts {
        let key = (attempt.label.as_str(), attempt.run, attempt.shard);
        let index = *group_of.entry(key).or_insert_with(|| {
            groups.push(Vec::new());
            groups.len() - 1
        });
        groups[index].push(attempt);
    }

    let mut targets: Vec<Aggregate> = Vec::new();
    let mut target_of: HashMap<String, usize> = HashMap::new();
    let mut failures = Vec::new();
    let mut flaky = Vec::new();
    let mut degraded = false;

    for mut group in groups {
        // Attempts arrive in order already; a stable sort by attempt number is what makes "the last one decides"
        // true rather than merely usual.
        group.sort_by_key(|attempt| attempt.attempt);
        let Some(&last) = group.last() else {
            continue;
        };
        let index = *target_of.entry(last.label.clone()).or_insert_with(|| {
            targets.push(Aggregate {
                label: last.label.clone(),
                tests: 0,
                failed: 0,
                skipped: 0,
                flaky: 0,
                cached: true,
                shards: HashSet::new(),
                duration_ms: 0,
                log_path: None,
                wrapper_exit_code: None,
                timed: true,
                class_seconds: BTreeMap::new(),
                shard_costs: Vec::new(),
                shard_seconds: Vec::new(),
                class_shards: HashMap::new(),
                missing_reports: 0,
                repeated_classes: BTreeSet::new(),
                declared_shards: None,
                cached_shards: 0,
                timeouts: Vec::new(),
            });
            targets.len() - 1
        });
        let target = &mut targets[index];
        target.shards.insert((last.run, last.shard));
        // One shard that really ran makes the whole target not a cache hit: the cost line must not claim a target
        // was free when part of it was paid for.
        target.cached &= last.cached;
        target.cached_shards += u32::from(last.cached);
        if let Some(count) = last.xml_path.as_deref().and_then(shard_count_of_path) {
            target.declared_shards = Some(target.declared_shards.map_or(count, |declared| declared.max(count)));
        }
        target.duration_ms = target.duration_ms.max(last.duration_ms);
        let passed = last.status == "PASSED";
        let timed_out = last.status == "TIMEOUT";
        target.timed &= passed && !last.cached;
        // A failing shard's log is the one worth reading, so it wins over an already-recorded green one.
        if let Some(log) = &last.log_path
            && (!passed || target.log_path.is_none())
        {
            target.log_path = Some(relativize_testlogs(log));
        }

        let mut suites = Vec::new();
        match &last.xml_path {
            Some(xml) if runtime.exists(Path::new(xml)) => {
                // No error path: the reader is a scanner that answers partial suites rather than failing, so a
                // truncated document degrades the *counts* and not the run.
                if let Ok(text) = runtime.read_text_file(Path::new(xml)) {
                    suites = junit::parse(&text);
                } else {
                    degraded = true;
                    target.timed = false;
                    target.missing_reports += 1;
                }
            }
            _ if !passed => {
                degraded = true;
                target.missing_reports += 1;
            }
            _ => {
                target.timed = false;
                target.missing_reports += 1;
            }
        }

        let mut interrupted = Vec::new();
        let mut shard_seconds = BTreeMap::new();
        for suite in suites {
            if suite.empty_stub {
                continue;
            }
            if suite.wrapper_exit_code.is_some() {
                target.wrapper_exit_code = suite.wrapper_exit_code;
                target.timed = false;
                target.missing_reports += 1;
                continue;
            }
            let shard = (last.run, last.shard);
            if *target.class_shards.entry(suite.name.clone()).or_insert(shard) != shard {
                target.repeated_classes.insert(suite.name.clone());
            }
            *target.class_seconds.entry(suite.name.clone()).or_default() += suite.time_seconds;
            *shard_seconds.entry(suite.name.clone()).or_default() += suite.time_seconds;
            target.tests += suite.tests;
            target.skipped += suite.skipped;
            // In a shard that timed out, a test that had not ended is the place where the shard stopped, not a failure.
            let any_failed = suite.cases.iter().any(|case| case.outcome == junit::Outcome::Failed);
            let mut failing = Vec::new();
            for (index, case) in suite.cases.iter().enumerate() {
                if case.outcome != junit::Outcome::Failed {
                    continue;
                }
                if timed_out && is_interrupted(case) {
                    interrupted.push(format!("{}#{}", case.class_name, case.name));
                } else {
                    failing.push((index, case));
                }
            }
            // A runner that reruns a failed test writes each attempt as a case of the same name. A failure that a later
            // pass follows is flaky, not failed.
            let (retried, failed): (Vec<_>, Vec<_>) = failing
                .into_iter()
                .partition(|(index, case)| passed_later(&suite.cases[index + 1..], case));
            let retried: Vec<FlakyRun> = retried
                .into_iter()
                .map(|(_, case)| FlakyRun {
                    id: format!("{} {}.{}", last.label, case.class_name, case.name),
                    attempts: 2,
                })
                .collect();
            // Trust the suite header when a runner reported counts without per-case failure elements.
            target.failed += if any_failed {
                u32::try_from(failed.len()).unwrap_or(u32::MAX)
            } else {
                suite.failures + suite.errors
            };
            failures.extend(failed.into_iter().map(|(_, case)| Failure {
                label: last.label.clone(),
                case: case.clone(),
            }));
            target.flaky += u32::try_from(retried.len()).unwrap_or(u32::MAX);
            flaky.extend(retried);
        }

        if passed && !last.cached {
            target.shard_seconds.push(outer_class_seconds(&shard_seconds));
        }
        if passed && !last.cached && !shard_seconds.is_empty() {
            #[expect(clippy::cast_precision_loss, reason = "a shard lasts far less than 2^52 ms")]
            let wall = last.duration_ms as f64 / 1000.0;
            target.shard_costs.push((wall, outer_class_seconds(&shard_seconds)));
        }

        if timed_out {
            target.timeouts.push(ShardTimeout {
                label: last.label.clone(),
                shard: u32::try_from(last.shard).unwrap_or(0),
                shards: 0,
                duration_ms: last.duration_ms,
                interrupted,
            });
        }

        if group.len() > 1 && passed {
            target.flaky += 1;
            let retried_a_failure = group[..group.len() - 1].iter().any(|earlier| earlier.status != "PASSED");
            let id = if retried_a_failure {
                format!("{} shard {}", last.label, last.shard)
            } else {
                last.label.clone()
            };
            flaky.push(FlakyRun {
                id,
                attempts: u32::try_from(group.len()).unwrap_or(u32::MAX),
            });
        }
    }

    let mut build_errors = parse_compile_errors(bazel_output);
    if build_errors.is_empty() {
        // Three at most: the same broken file is reported by every action that consumed it, and the fourth stderr
        // has never added a diagnostic the first three did not have.
        for stderr in bep.action_stderr.iter().take(3) {
            let path = Path::new(stderr);
            if !runtime.exists(path) {
                continue;
            }
            if let Ok(text) = runtime.read_text_file(path) {
                build_errors.extend(parse_compile_errors(&text));
            }
        }
    }
    // A compiler that crashed reports no located diagnostic, so the failed action names the target and the cause. Only
    // a build that failed is read so: a test action that failed must stay a test failure.
    if build_errors.is_empty() && (!bep.failed_to_build.is_empty() || bazel_exit == 1) {
        build_errors = parse_action_failures(bazel_output, &runtime.repo_root().to_string_lossy());
    }
    // A pattern or a target that bazel could not load or analyse has no compile error and no test result.
    for error in &bep.abort_causes {
        if !build_errors.contains(error) {
            build_errors.push(error.clone());
        }
    }

    let class_reports: Vec<ClassReport> = targets
        .iter()
        .map(|target| ClassReport {
            label: target.label.clone(),
            shards: target
                .declared_shards
                .unwrap_or_else(|| u32::try_from(target.shards.len()).unwrap_or(u32::MAX)),
            reported_shards: u32::try_from(target.shards.len()).unwrap_or(u32::MAX),
            cached_shards: target.cached_shards,
            class_seconds: target.class_seconds.clone(),
            missing_reports: target.missing_reports,
            timed_out_shards: u32::try_from(target.timeouts.len()).unwrap_or(u32::MAX),
            failed_tests: target.failed,
            repeated_classes: target.repeated_classes.iter().cloned().collect(),
        })
        .collect();
    let timings = take_class_timings(&mut targets, |target| target.timed);
    let lower_bounds = take_class_timings(&mut targets, |target| !target.timeouts.is_empty());
    let mut timeouts = Vec::new();
    for target in &mut targets {
        let shards = u32::try_from(target.shards.len()).unwrap_or(u32::MAX);
        timeouts.extend(target.timeouts.drain(..).map(|timeout| ShardTimeout { shards, ..timeout }));
    }
    let mut targets: Vec<TargetResult> = targets
        .into_iter()
        .map(|target| TargetResult {
            fixed_ms: fixed_seconds(&target.shard_costs).map(seconds_to_ms),
            test_ms: (!target.shard_costs.is_empty()).then(|| seconds_to_ms(target.shard_costs.iter().map(|(_, seconds)| seconds).sum())),
            label: target.label,
            tests: target.tests,
            failed: target.failed,
            skipped: target.skipped,
            flaky: target.flaky,
            cached: target.cached,
            shards: u32::try_from(target.shards.len()).unwrap_or(u32::MAX),
            duration_ms: target.duration_ms,
            log_path: target.log_path,
            wrapper_exit_code: target.wrapper_exit_code,
        })
        .collect();
    // A target that failed to build emitted no testResult at all, so it would otherwise vanish from the digest that
    // is supposed to explain why nothing ran. Zero shards is what keeps it out of the cost line.
    for label in &bep.failed_to_build {
        if !targets.iter().any(|target| &target.label == label) {
            targets.push(TargetResult {
                label: label.clone(),
                ..TargetResult::default()
            });
        }
    }

    if !bep.saw_any_event {
        degraded = true;
    }

    let (status, exit_code) = classify_run(ClassifyInput {
        bazel_exit,
        bep,
        targets: &targets,
        build_errors: &build_errors,
        degraded,
    });
    RunResult {
        status,
        exit_code,
        duration_ms,
        targets,
        failures,
        flaky,
        build_errors,
        degraded,
        timings,
        lower_bounds,
        timeouts,
        class_reports,
    }
}

/// The class timings of each target that `selects` keeps. The timings move out of the target, so a later call does not
/// take them again.
fn take_class_timings(targets: &mut [Aggregate], selects: impl Fn(&Aggregate) -> bool) -> Vec<TargetTiming> {
    targets
        .iter_mut()
        .filter(|target| selects(target) && !target.class_seconds.is_empty())
        .map(|target| TargetTiming {
            label: target.label.clone(),
            class_seconds: std::mem::take(&mut target.class_seconds),
            shard_seconds: std::mem::take(&mut target.shard_seconds),
        })
        .collect()
}

/// The median over the shards of the wall seconds less the class seconds, at least 0.
fn fixed_seconds(shard_costs: &[(f64, f64)]) -> Option<f64> {
    median(shard_costs.iter().map(|(wall, classes)| (wall - classes).max(0.0)).collect())
}

fn seconds_to_ms(seconds: f64) -> u64 {
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "a nonnegative time far below u64::MAX"
    )]
    let ms = (seconds * 1000.0).round().max(0.0) as u64;
    ms
}

/// Whether the runner marked the case as failed because it had not ended when the runner was stopped.
fn is_interrupted(case: &TestCase) -> bool {
    case.failure
        .as_ref()
        .is_some_and(|failure| failure.message.as_deref().is_none_or(str::is_empty) && failure.detail.trim() == INTERRUPTED_DETAIL)
}

/// Compiler diagnostics normalised to `file:line:col: error: message`.
///
/// The input is bazel's captured output, not the BEP: the BEP's `action.stderr` URI points at
/// bazel-out/_tmp/actions/stderr-*, which bazel deletes before this code can read it.
/// The longest message of a failed action that [`parse_action_failures`] keeps. A compiler crash names a class and a
/// signature, and the rest of such a line repeats them.
const MAX_ACTION_MESSAGE: usize = 300;

/// The failed actions of a bazel output, for a build error without a located diagnostic, such as a crash of the
/// compiler. Bazel names each one on an `ERROR:` line with the BUILD file, the description of the action (its kind and
/// its target), and the exit code:
///
///   ERROR: /…/plugins/x/BUILD.bazel:74:12: compile //plugins/x:x_test_lib (kt: 463, java: 0) failed: (Exit -1): java failed: …
///   Kotlinc Runner: Error: [Internal Error] java.lang.RuntimeException: Error generating class file …: Method too large: …
///
/// Each answer is the BUILD file relative to `repo_root`, the description up to the exit code, and the first message of
/// the action without a location, when the action has one before the next `ERROR:` line.
pub fn parse_action_failures(text: &str, repo_root: &str) -> Vec<String> {
    let action = crate::regex!(r"^ERROR: (\S+/BUILD(?:\.bazel)?):(\d+):(\d+): (.+? failed: \(Exit -?\d+\))");
    let message = crate::regex!(r"^(?:[A-Za-z0-9_][A-Za-z0-9_ ]*: )?(?:Error|error):\s*(.+)$");
    let execroot = crate::regex!(r"[^\s\[\]()]*/execroot/_main/");
    let root = format!("{}/", repo_root.trim_end_matches('/'));
    let mut failures: Vec<String> = Vec::new();
    let mut open = false;
    for line in text.split('\n') {
        let line = line.trim_end();
        if let Some(found) = action.captures(line) {
            let file = found[1].strip_prefix(root.as_str()).unwrap_or(&found[1]);
            failures.push(format!("{file}:{}:{}: {}", &found[2], &found[3], &found[4]));
            open = true;
        } else if line.starts_with("ERROR: ") {
            open = false;
        } else if open && let Some(found) = message.captures(line.trim_start()) {
            let full = execroot.replace_all(found[1].trim(), "");
            let text = if full.chars().count() > MAX_ACTION_MESSAGE {
                format!("{}…", full.chars().take(MAX_ACTION_MESSAGE).collect::<String>())
            } else {
                full.into_owned()
            };
            if let Some(last) = failures.last_mut() {
                last.push_str(": ");
                last.push_str(&text);
            }
            open = false;
        }
    }
    failures
}

pub fn parse_compile_errors(text: &str) -> Vec<String> {
    // The repo's JvmCompile worker reports the message and the location on separate lines, with the location
    // indented and absolute:
    //
    //   Kotlinc Runner: Error: Unresolved reference 'foo'.
    //   \t/…/execroot/_main/platform/x/testSrc/FooTest.kt:17:16
    let worker_diagnostic = crate::regex!(r"^(?:[A-Za-z0-9_][A-Za-z0-9_ ]*: )?(?:Error|error):\s*(.+)$");
    let worker_location = crate::regex!(r"^(\S+\.(?:kt|java|kts)):(\d+)(?::(\d+))?$");
    // javac and plain kotlinc use the one-line form instead, so both are recognised.
    let inline_diagnostic = crate::regex!(r"(?i)^(?:ERROR: )?(\S+\.(?:kt|java|kts)):(\d+)(?::(\d+))?:\s*(?:error|e):\s*(.+)$");
    let render = |file: &str, line: &str, column: Option<regex::Match<'_>>, message: &str| {
        let column = column.map_or(String::new(), |column| format!(":{}", column.as_str()));
        format!("{}:{line}{column}: error: {}", relativize_source_path(file), message.trim())
    };

    let lines: Vec<&str> = text.split('\n').collect();
    let mut errors = Vec::new();
    for (position, line) in lines.iter().enumerate() {
        let line = line.trim();
        if let Some(worker) = worker_diagnostic.captures(line) {
            let next = lines.get(position + 1).map_or("", |next| next.trim());
            if let Some(location) = worker_location.captures(next) {
                errors.push(render(&location[1], &location[2], location.get(3), &worker[1]));
                continue;
            }
        }
        if let Some(inline) = inline_diagnostic.captures(line) {
            errors.push(render(&inline[1], &inline[2], inline.get(3), &inline[4]));
        }
    }
    errors
}

#[cfg(test)]
mod tests;
