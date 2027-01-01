use pretty_assertions::assert_eq;
use serde_json::json;

use super::*;
use crate::bep::parse_bep;
use crate::fake::{
    AttemptSpec, BUCKETING_XML, FakeRuntime, attempt, bep_lines, case, failing, loading_failure_events, suite, suite_xml,
    test_result_event, timed_report, wrapper_xml,
};

#[test]
fn relativized_paths_keep_first_markers_and_unmatched_values() {
    for (path, want) in [
        (r"C:\cache\testlogs\module\test.log", "out/bazel-testlogs/module/test.log"),
        (
            "/cache/testlogs/outer/testlogs/test.log",
            "out/bazel-testlogs/outer/testlogs/test.log",
        ),
        ("/cache/testlogs/", "out/bazel-testlogs/"),
    ] {
        assert_eq!(relativize_testlogs(path), want, "{path}");
    }
    // An unmatched path is answered verbatim, its own separators included.
    for path in ["", "/cache/testlogs", "testlogs/test.log", r"C:\cache\other\test.log"] {
        assert_eq!(relativize_testlogs(path), path);
    }
    for (path, want) in [
        ("/cache/execroot/_main/src/file.kt", "src/file.kt"),
        ("/cache/execroot/_main/other/execroot/_main/file.kt", "other/execroot/_main/file.kt"),
        ("/execroot/_main/", ""),
        ("/execroot/_main", "/execroot/_main"),
        (r"C:\execroot\_main\src\file.kt", r"C:\execroot\_main\src\file.kt"),
        ("", ""),
    ] {
        assert_eq!(relativize_source_path(path), want, "{path}");
    }
}

fn empty_bep() -> BepSummary {
    BepSummary {
        saw_any_event: true,
        ..BepSummary::default()
    }
}

fn classify_target(apply: impl FnOnce(&mut TargetResult)) -> TargetResult {
    let mut target = TargetResult {
        label: "//p:t".to_owned(),
        tests: 10,
        shards: 1,
        ..TargetResult::default()
    };
    apply(&mut target);
    target
}

fn plain_target() -> TargetResult {
    classify_target(|_| {})
}

fn classified(bazel_exit: i32, bep: &BepSummary, targets: &[TargetResult], build_errors: &[String], degraded: bool) -> (RunStatus, u8) {
    classify_run(ClassifyInput {
        bazel_exit,
        bep,
        targets,
        build_errors,
        degraded,
    })
}

/// The decision table that produces the exit-code contract.
#[test]
fn classify_run_maps_every_outcome_to_its_status_and_exit() {
    let failed_to_build = |label: &str| BepSummary {
        failed_to_build: vec![label.to_owned()],
        saw_any_event: true,
        ..BepSummary::default()
    };
    let analysis_failure = BepSummary {
        aborted: vec!["ANALYSIS_FAILURE".to_owned()],
        saw_any_event: true,
        ..BepSummary::default()
    };
    type Verdict = (RunStatus, u8);
    let cases: Vec<(&str, Verdict, Verdict)> = vec![
        (
            "green",
            classified(0, &empty_bep(), &[plain_target()], &[], false),
            (RunStatus::Pass, exit::GREEN),
        ),
        (
            // A retry that passed is a pass: the run's verdict is what the last attempt says.
            "a flaky but passed run",
            classified(0, &empty_bep(), &[classify_target(|target| target.flaky = 1)], &[], false),
            (RunStatus::Pass, exit::GREEN),
        ),
        (
            "failed tests",
            classified(3, &empty_bep(), &[classify_target(|target| target.failed = 2)], &[], false),
            (RunStatus::Fail, exit::TEST_FAILED),
        ),
        (
            // The runner exits 42 for "no test class matched", and bazel reports that as an ordinary test
            // failure. Reading it as one is a red run nobody can reproduce.
            "a filter that matched nothing",
            classified(
                3,
                &empty_bep(),
                &[classify_target(|target| {
                    target.tests = 0;
                    target.wrapper_exit_code = Some(42);
                })],
                &[],
                false,
            ),
            (RunStatus::NoTests, exit::NO_TESTS),
        ),
        (
            "a filter that matched nothing in one target, and a failed test in another",
            classified(
                3,
                &empty_bep(),
                &[
                    classify_target(|target| {
                        target.tests = 0;
                        target.wrapper_exit_code = Some(42);
                    }),
                    classify_target(|target| target.failed = 1),
                ],
                &[],
                false,
            ),
            (RunStatus::Fail, exit::TEST_FAILED),
        ),
        (
            // A lane whose every test skipped for a missing *_BIN asserted nothing, and green would hide it.
            "an entirely skipped run",
            classified(
                0,
                &empty_bep(),
                &[classify_target(|target| {
                    target.tests = 0;
                    target.skipped = 6;
                })],
                &[],
                false,
            ),
            (RunStatus::NoTests, exit::NO_TESTS),
        ),
        (
            "a lane whose tag filter matched no target",
            classified(4, &empty_bep(), &[], &[], false),
            (RunStatus::NoTests, exit::NO_TESTS),
        ),
        (
            "a compile failure",
            classified(1, &failed_to_build("//p:t"), &[], &["a.kt:1:1: error: nope".to_owned()], false),
            (RunStatus::BuildFailed, exit::BUILD_FAILED),
        ),
        (
            "an analysis failure",
            classified(1, &analysis_failure, &[], &[], false),
            (RunStatus::BuildFailed, exit::BUILD_FAILED),
        ),
        (
            // A build failure has no test count to be zero, so it must be classified before the count is read.
            "a build failure with tests reported anyway",
            classified(1, &failed_to_build("//p:other"), &[plain_target()], &[], false),
            (RunStatus::BuildFailed, exit::BUILD_FAILED),
        ),
        (
            "unusable results with no target at all",
            classified(0, &BepSummary::default(), &[], &[], true),
            (RunStatus::Infra, exit::INFRA),
        ),
        (
            // Bazel exited nonzero for a reason nothing structural explains.
            "an unexplained nonzero bazel exit",
            classified(37, &empty_bep(), &[plain_target()], &[], false),
            (RunStatus::Infra, exit::INFRA),
        ),
    ];
    for (what, got, want) in cases {
        assert_eq!(got, want, "{what}");
    }
    // An exit code that is no verdict is INFRA, also with a test result or a build error.
    for code in [2, 7, 8, 33, 36, 37, 127, -1, 130] {
        assert_eq!(
            classified(code, &empty_bep(), &[plain_target()], &["a.kt:1:1: error: nope".to_owned()], false),
            (RunStatus::Infra, exit::INFRA),
            "{code}"
        );
    }
}

/// 8 is an interrupt of bazel, 33 out of memory, 127 a wrapper that is not there. None of them says anything about the
/// tests.
#[test]
fn bazels_own_failure_exits_are_infrastructure() {
    for bazel_exit in [8, 33, 127] {
        assert_eq!(
            classified(bazel_exit, &empty_bep(), &[plain_target()], &[], false),
            (RunStatus::Infra, exit::INFRA),
            "bazel exit {bazel_exit}"
        );
    }
}

// --- result assembly ---------------------------------------------------------------------------------------------

fn bep_of(fake: &FakeRuntime, events: &[serde_json::Value]) -> BepSummary {
    fake.put_absolute("/tmp/bep.json", &bep_lines(events));
    parse_bep(fake.read_lines(Path::new("/tmp/bep.json")), fake.platform())
}

fn at(label: &'static str, xml: &'static str) -> AttemptSpec {
    AttemptSpec { xml, ..attempt(label) }
}

/// A failed attempt of `//p:t` with its test.xml.
fn failed_attempt() -> AttemptSpec {
    AttemptSpec {
        status: "FAILED",
        ..at("//p:t", "/exec/testlogs/p/t/test.xml")
    }
}

/// Collects one attempt with `xml` as its test.xml. Bazel ends the run with 3, its code for a failed test.
fn collect_failed(xml: &str, attempt: &AttemptSpec) -> RunResult {
    let fake = FakeRuntime::new([]);
    fake.put_absolute(attempt.xml, xml);
    let bep = bep_of(&fake, &[test_result_event(attempt)]);
    collect_results(&fake, &bep, 5000, 3, "")
}

/// Collects one green shard of `//p:t` that lasted 30 s, with `report` as its test.xml.
fn collect_a_30_second_shard(report: &str) -> RunResult {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/t/test.xml", report);
    let bep = bep_of(
        &fake,
        &[test_result_event(&AttemptSpec {
            duration_ms: 30_000,
            ..at("//p:t", "/exec/t/test.xml")
        })],
    );
    collect_results(&fake, &bep, 30_000, 0, "")
}

fn target_completed_failure(label: &str) -> serde_json::Value {
    json!({
        "id": {"targetCompleted": {"label": label}},
        "completed": {"failureDetail": {"message": "nope"}},
    })
}

#[test]
fn test_counts_are_summed_across_shards_and_reported_as_one_target() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute(
        "/exec/testlogs/p/t/shard_1_of_2/test.xml",
        &suite_xml(&suite("FooTest", vec![case("a"), case("b")])),
    );
    fake.put_absolute(
        "/exec/testlogs/p/t/shard_2_of_2/test.xml",
        &suite_xml(&suite("BarTest", vec![case("c")])),
    );
    let bep = bep_of(
        &fake,
        &[
            test_result_event(&AttemptSpec {
                shard: 1,
                ..at("//p:t", "/exec/testlogs/p/t/shard_1_of_2/test.xml")
            }),
            test_result_event(&AttemptSpec {
                shard: 2,
                ..at("//p:t", "/exec/testlogs/p/t/shard_2_of_2/test.xml")
            }),
        ],
    );
    let result = collect_results(&fake, &bep, 5000, 0, "");
    assert_eq!(result.status, RunStatus::Pass);
    assert_eq!(result.targets.len(), 1);
    assert_eq!((result.targets[0].tests, result.targets[0].shards), (3, 2));
}

/// The stub a non-matching shard writes contributes nothing, but it must not zero the run either: that would turn
/// a green sharded run into NO_TESTS.
#[test]
fn a_bucketing_only_shard_contributes_nothing_without_zeroing_the_run() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/testlogs/p/t/s1/test.xml", &suite_xml(&suite("FooTest", vec![case("a")])));
    fake.put_absolute("/exec/testlogs/p/t/s2/test.xml", BUCKETING_XML);
    let bep = bep_of(
        &fake,
        &[
            test_result_event(&AttemptSpec {
                shard: 1,
                ..at("//p:t", "/exec/testlogs/p/t/s1/test.xml")
            }),
            test_result_event(&AttemptSpec {
                shard: 2,
                ..at("//p:t", "/exec/testlogs/p/t/s2/test.xml")
            }),
        ],
    );
    let result = collect_results(&fake, &bep, 5000, 0, "");
    assert_eq!((result.targets[0].tests, result.status), (1, RunStatus::Pass));
}

#[test]
fn an_all_bucketing_run_is_no_tests() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/testlogs/p/t/s1/test.xml", BUCKETING_XML);
    let bep = bep_of(&fake, &[test_result_event(&at("//p:t", "/exec/testlogs/p/t/s1/test.xml"))]);
    assert_eq!(collect_results(&fake, &bep, 5000, 0, "").status, RunStatus::NoTests);
}

#[test]
fn failures_are_collected_and_the_log_path_is_relativized() {
    let result = collect_failed(
        &suite_xml(&crate::fake::SuiteSpec {
            // The body the digest must never read: 50 KB of captured platform log.
            system_out: "x".repeat(50_000),
            ..suite(
                "FooTest",
                vec![case("a"), failing("b", "E", "boom", "at com.intellij.sample.F.m(F.kt:1)")],
            )
        }),
        &AttemptSpec {
            log: "/cache/execroot/_main/bazel-out/darwin_arm64-fastbuild/testlogs/plugins/sample/x/t/test.log",
            ..failed_attempt()
        },
    );
    assert_eq!((result.status, result.exit_code), (RunStatus::Fail, exit::TEST_FAILED));
    assert_eq!(
        result.failures.iter().map(|failure| failure.case.name.as_str()).collect::<Vec<_>>(),
        ["b"]
    );
    // The rerun hint names the target that ran the case.
    assert_eq!(result.failures[0].label, "//p:t");
    assert_eq!(
        result.targets[0].log_path.as_deref(),
        Some("out/bazel-testlogs/plugins/sample/x/t/test.log")
    );
}

#[test]
fn the_failing_shard_log_wins_over_a_green_one() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/testlogs/p/t/s1/test.xml", &suite_xml(&suite("FooTest", vec![case("a")])));
    fake.put_absolute(
        "/exec/testlogs/p/t/s2/test.xml",
        &suite_xml(&suite("BarTest", vec![failing("b", "E", "boom", "")])),
    );
    let bep = bep_of(
        &fake,
        &[
            test_result_event(&AttemptSpec {
                shard: 1,
                log: "/exec/testlogs/p/t/s1/test.log",
                ..at("//p:t", "/exec/testlogs/p/t/s1/test.xml")
            }),
            test_result_event(&AttemptSpec {
                shard: 2,
                status: "FAILED",
                log: "/exec/testlogs/p/t/s2/test.log",
                ..at("//p:t", "/exec/testlogs/p/t/s2/test.xml")
            }),
        ],
    );
    let result = collect_results(&fake, &bep, 5000, 3, "");
    assert_eq!(result.targets[0].log_path.as_deref(), Some("out/bazel-testlogs/p/t/s2/test.log"));
}

/// Shards run concurrently, so the target costs its slowest one, not their sum.
#[test]
fn a_targets_duration_is_its_slowest_shard() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/testlogs/p/t/test.xml", &suite_xml(&suite("FooTest", vec![case("a")])));
    let shard = |shard: i64, duration_ms: u64| {
        test_result_event(&AttemptSpec {
            shard,
            duration_ms,
            ..at("//p:t", "/exec/testlogs/p/t/test.xml")
        })
    };
    let bep = bep_of(&fake, &[shard(1, 4_000), shard(2, 31_000), shard(3, 9_000)]);
    assert_eq!(collect_results(&fake, &bep, 40_000, 0, "").targets[0].duration_ms, 31_000);
}

/// Only the final attempt counts. Counting the failed first attempt too would report a red run that passed.
#[test]
fn only_the_final_attempt_counts_and_the_retry_is_reported_as_flaky() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute(
        "/exec/testlogs/p/t/a1/test.xml",
        &suite_xml(&suite("FooTest", vec![failing("a", "E", "boom", "")])),
    );
    fake.put_absolute("/exec/testlogs/p/t/a2/test.xml", &suite_xml(&suite("FooTest", vec![case("a")])));
    let bep = bep_of(
        &fake,
        &[
            test_result_event(&AttemptSpec {
                attempt: 1,
                status: "FAILED",
                ..at("//p:t", "/exec/testlogs/p/t/a1/test.xml")
            }),
            test_result_event(&AttemptSpec {
                attempt: 2,
                status: "PASSED",
                ..at("//p:t", "/exec/testlogs/p/t/a2/test.xml")
            }),
        ],
    );
    let result = collect_results(&fake, &bep, 5000, 0, "");
    assert_eq!(result.status, RunStatus::Pass);
    assert!(result.failures.is_empty(), "{:?}", result.failures);
    assert_eq!(result.targets[0].flaky, 1);
    assert_eq!(
        result.flaky,
        [FlakyRun {
            id: "//p:t shard 1".to_owned(),
            attempts: 2
        }]
    );
}

// A lane run reruns a failed scenario once and writes both attempts as cases of the same name. A failure that a
// later pass follows is flaky: the run is green, and the case is no failure. A case that fails both attempts stays a
// failure of the run.
#[test]
fn a_failed_case_that_a_later_case_of_its_name_passed_is_flaky() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute(
        "/exec/testlogs/p/t/test.xml",
        &suite_xml(&suite("FooTest", vec![failing("a", "E", "boom", ""), case("b"), case("a")])),
    );
    let bep = bep_of(&fake, &[test_result_event(&at("//p:t", "/exec/testlogs/p/t/test.xml"))]);
    let result = collect_results(&fake, &bep, 5000, 0, "");
    assert_eq!(result.status, RunStatus::Pass);
    assert!(result.failures.is_empty(), "{:?}", result.failures);
    assert_eq!((result.targets[0].failed, result.targets[0].flaky), (0, 1));
    assert_eq!(
        result.flaky,
        [FlakyRun {
            id: "//p:t FooTest.a".to_owned(),
            attempts: 2
        }]
    );

    let result = collect_failed(
        &suite_xml(&suite(
            "FooTest",
            vec![failing("a", "E", "boom", ""), failing("a", "E", "boom again", "")],
        )),
        &failed_attempt(),
    );
    assert_eq!(result.status, RunStatus::Fail);
    assert_eq!(result.failures.len(), 2);
    assert_eq!((result.targets[0].failed, result.targets[0].flaky), (2, 0));
}

/// A cache hit still has a test.xml, and reading it is what keeps a cached lane from reporting zero tests.
#[test]
fn a_cached_replay_still_reports_the_real_test_count() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute(
        "/exec/testlogs/p/t/test.xml",
        &suite_xml(&suite("FooTest", vec![case("a"), case("b")])),
    );
    let bep = bep_of(
        &fake,
        &[test_result_event(&AttemptSpec {
            cached: true,
            ..at("//p:t", "/exec/testlogs/p/t/test.xml")
        })],
    );
    let result = collect_results(&fake, &bep, 300, 0, "");
    assert_eq!((result.targets[0].tests, result.targets[0].cached), (2, true));
}

/// The synthesized wrapper suite carries the runner's exit code and a whole log in `<system-out>`. Reporting it as
/// a test failure would print the runner's stack dump instead of naming the real cause.
#[test]
fn the_synthesized_wrapper_suite_becomes_no_tests() {
    let result = collect_failed(
        &wrapper_xml(
            "plugins/sample/shared/core/ai-agent-core-tests_test",
            42,
            &format!("No tests found\n{}", "noise ".repeat(5000)),
        ),
        &failed_attempt(),
    );
    assert_eq!((result.status, result.exit_code), (RunStatus::NoTests, exit::NO_TESTS));
    assert!(result.failures.is_empty(), "{:?}", result.failures);
    assert_eq!(result.targets[0].wrapper_exit_code, Some(42));
}

/// A `#method` filter that names no method is a *discovery* failure, so the runner leaves by 2 rather than the 42
/// that means "the filter matched no test class". It is not 0 and it is not green: zero executed tests is NO_TESTS
/// for every wrapper code. `bt`'s digest tests pin which cause it names.
#[test]
fn a_discovery_failure_is_no_tests_rather_than_green() {
    for wrapper_code in [2, 1, 255] {
        // The bazel exit 3 of a failed test is how the runner's own code reaches the result.
        let result = collect_failed(
            &wrapper_xml(
                "plugins/sample/shared/session/sample-shared-session-tests_test",
                wrapper_code,
                "Could not find method with name [no such method]",
            ),
            &failed_attempt(),
        );
        assert_eq!(
            (result.status, result.exit_code),
            (RunStatus::NoTests, exit::NO_TESTS),
            "wrapper code {wrapper_code}"
        );
        assert_eq!(result.targets[0].wrapper_exit_code, Some(wrapper_code));
    }
}

#[test]
fn compiler_diagnostics_are_read_out_of_the_captured_output() {
    let fake = FakeRuntime::new([]);
    let bep = bep_of(&fake, &[target_completed_failure("//p:t")]);
    let output = "Kotlinc Runner: Error: Unresolved reference 'nope'.\n\
                  \t/c/execroot/_main/plugins/sample/x/testSrc/FooTest.kt:41:15\n";
    let result = collect_results(&fake, &bep, 5000, 1, output);
    assert_eq!((result.status, result.exit_code), (RunStatus::BuildFailed, exit::BUILD_FAILED));
    assert_eq!(
        result.build_errors,
        ["plugins/sample/x/testSrc/FooTest.kt:41:15: error: Unresolved reference 'nope'."]
    );
}

/// The captured output is the reliable source, but when it has nothing the action stderr file is worth a look, on
/// the runs where bazel has not deleted it yet.
#[test]
fn the_action_stderr_file_is_the_fallback() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute(
        "/exec/err.txt",
        "plugins/sample/x/testSrc/FooTest.kt:41:15: error: unresolved reference: nope\n",
    );
    let bep = bep_of(
        &fake,
        &[
            json!({
                "id": {"actionCompleted": {"label": "//p:t"}},
                "action": {"exitCode": 1, "stderr": {"uri": "file:///exec/err.txt"}},
            }),
            target_completed_failure("//p:t"),
        ],
    );
    let result = collect_results(&fake, &bep, 5000, 1, "");
    assert_eq!(
        result.build_errors,
        ["plugins/sample/x/testSrc/FooTest.kt:41:15: error: unresolved reference: nope"]
    );
}

/// A label that bazel cannot load fails the run before its first test, with no compile error and no test result. The
/// words of bazel in the BEP are then the build error.
#[test]
fn a_loading_failure_is_a_build_error_after_the_compile_errors() {
    let fake = FakeRuntime::new([]);
    let no_such_package = "no such package 'p/gone': BUILD file not found in any of the following directories.\n - p/gone";
    let bep = bep_of(&fake, &loading_failure_events("//p/gone:t", no_such_package));
    let result = collect_results(&fake, &bep, 5000, 1, "");
    assert_eq!((result.status, result.exit_code), (RunStatus::BuildFailed, exit::BUILD_FAILED));
    assert_eq!(result.build_errors, [no_such_package]);

    let output = "plugins/sample/x/testSrc/FooTest.kt:41:15: error: unresolved reference: nope\n";
    assert_eq!(
        collect_results(&fake, &bep, 5000, 1, output).build_errors,
        [
            "plugins/sample/x/testSrc/FooTest.kt:41:15: error: unresolved reference: nope",
            no_such_package
        ]
    );
}

/// A failed attempt with no report means the counts are a guess, and a guess must never be reported as green.
#[test]
fn a_missing_test_xml_on_a_failed_attempt_degrades_rather_than_reporting_green() {
    let fake = FakeRuntime::new([]);
    let bep = bep_of(
        &fake,
        &[test_result_event(&AttemptSpec {
            status: "FAILED",
            ..at("//p:t", "/exec/gone/test.xml")
        })],
    );
    let result = collect_results(&fake, &bep, 5000, 3, "");
    assert!(result.degraded, "{result:?}");
    assert_ne!(result.exit_code, exit::GREEN);
}

/// A target that failed to build emitted no testResult at all, so it would otherwise vanish from the digest that is
/// supposed to explain why nothing ran.
#[test]
fn a_target_that_failed_to_build_still_appears() {
    let fake = FakeRuntime::new([]);
    let bep = bep_of(&fake, &[target_completed_failure("//p:broken")]);
    let result = collect_results(&fake, &bep, 5000, 1, "");
    assert_eq!(
        result.targets.iter().map(|target| target.label.as_str()).collect::<Vec<_>>(),
        ["//p:broken"]
    );
    // Zero shards is what keeps it out of the cost line, which reports what actually ran.
    assert_eq!(result.targets[0].shards, 0);
}

/// A runner that reported counts in the suite header without per-case failure elements still failed.
#[test]
fn the_suite_header_is_trusted_when_there_are_no_per_case_failures() {
    let result = collect_failed(
        r#"<testsuites><testsuite name="FooTest" tests="2" failures="1" errors="1" skipped="0"><testcase name="a" classname="FooTest"/></testsuite></testsuites>"#,
        &failed_attempt(),
    );
    assert_eq!((result.targets[0].failed, result.status), (2, RunStatus::Fail));
}

#[test]
fn parse_compile_errors_reads_the_worker_and_the_inline_forms() {
    // Verbatim shape from a real failing build, sandbox path and all.
    let worker = [
        "ERROR: /repo/plugins/sample/shared/core/BUILD.bazel:84:12: compile //plugins/sample/shared/core:sample-shared-core-tests_test_lib (kt: 7, java: 0) failed: (Exit -1): java failed",
        "Kotlinc Runner: Error: Unresolved reference 'normalizeSamplePathhh'.",
        "\t/Users/x/Library/Caches/JetBrains/MonorepoBazel/4c6/execroot/_main/plugins/sample/shared/core/testSrc/SamplePathUtilTest.kt:17:16",
        "Kotlinc Runner: Error: Unresolved reference 'isEqualTo'.",
        "\t/Users/x/Library/Caches/JetBrains/MonorepoBazel/4c6/execroot/_main/plugins/sample/shared/core/testSrc/SamplePathUtilTest.kt:17:48",
        "Use --verbose_failures to see the command lines of failed build steps.",
    ]
    .join("\n");
    assert_eq!(
        parse_compile_errors(&worker),
        [
            "plugins/sample/shared/core/testSrc/SamplePathUtilTest.kt:17:16: error: Unresolved reference 'normalizeSamplePathhh'.",
            "plugins/sample/shared/core/testSrc/SamplePathUtilTest.kt:17:48: error: Unresolved reference 'isEqualTo'.",
        ]
    );

    let inline = [
        "plugins/sample/x/testSrc/FooTest.kt:41:15: error: unresolved reference: resolveCwdd",
        "plugins/sample/x/testSrc/FooTest.kt:52:3: warning: unused variable",
        "plugins/sample/x/src/Bar.java:7: error: cannot find symbol",
    ]
    .join("\n");
    assert_eq!(
        parse_compile_errors(&inline),
        [
            "plugins/sample/x/testSrc/FooTest.kt:41:15: error: unresolved reference: resolveCwdd",
            "plugins/sample/x/src/Bar.java:7: error: cannot find symbol",
        ]
    );

    assert_eq!(
        parse_compile_errors("INFO: Build completed successfully, 2 total actions\n"),
        Vec::<String>::new()
    );
}

/// A compiler that crashed reports no located diagnostic: the build error is the failed action, its target and its kind,
/// with the message of the crash. The fixture is the output of bazel of a real crash on the Studio, 2026-11-19, with the
/// paths of the slot and the cache replaced.
#[test]
fn a_compiler_crash_is_named_by_its_failed_action_and_its_message() {
    let output = include_str!("../../testdata/bazel-output-compiler-crash.txt");
    assert_eq!(
        parse_compile_errors(output),
        Vec::<String>::new(),
        "the crash has no located diagnostic"
    );
    let failures = parse_action_failures(output, "/repo");
    assert_eq!(failures.len(), 1, "{failures:?}");
    let failure = &failures[0];
    assert!(
        failure.starts_with(
            "plugins/sample/tests/integration/bridge/BUILD.bazel:74:12: compile //plugins/sample/tests/integration/bridge:bridge_test_lib \
             (kt: 463, java: 0) failed: (Exit -1): [Internal Error] java.lang.RuntimeException: Error generating class file \
             com/intellij/sample/integration/bridge/authored/SampleAuthoredBodies.class (compiled from \
             [plugins/sample/tests/integration/bridge/testGen/SampleAuthoredBodies.generated.kt]): Method too large: "
        ),
        "{failure}"
    );
    assert!(failure.ends_with('…'), "the message is cut: {failure}");

    // A build that failed with that output is BUILD FAILED, with the action as its error.
    let fake = FakeRuntime::new([]);
    let bep = BepSummary {
        failed_to_build: vec!["//plugins/sample/tests/integration/contract:contract_test".to_owned()],
        saw_any_event: true,
        ..BepSummary::default()
    };
    let result = collect_results(
        &fake,
        &bep,
        1000,
        1,
        &output.replace("/repo/", &format!("{}/", fake.repo_root().display())),
    );
    assert_eq!(result.status, RunStatus::BuildFailed);
    assert_eq!(result.build_errors.len(), 1, "{:?}", result.build_errors);
    assert!(
        result.build_errors[0].starts_with("plugins/sample/tests/integration/bridge/BUILD.bazel:74:12: compile "),
        "{:?}",
        result.build_errors
    );
}

/// An action line without its message, a later `ERROR:` line that ends the action, and a run without a failed action.
#[test]
fn a_failed_action_takes_only_its_own_message() {
    let output = [
        "ERROR: /repo/a/BUILD.bazel:3:14: Clippy //a:a failed: (Exit 1): process_wrapper failed: error executing Clippy command",
        "ERROR: Build did NOT complete successfully",
        "error: this message belongs to no action",
    ]
    .join("\n");
    assert_eq!(
        parse_action_failures(&output, "/repo"),
        ["a/BUILD.bazel:3:14: Clippy //a:a failed: (Exit 1)"]
    );
    assert_eq!(
        parse_action_failures("INFO: Build completed successfully\n", "/repo"),
        Vec::<String>::new()
    );
}

/// The test.xml of a shard that Bazel stopped at its timeout, as the JUnit runner writes it: the test that had not
/// ended fails with [`INTERRUPTED_DETAIL`], and no message.
fn timed_out_xml(real_failure: bool) -> String {
    let real = if real_failure {
        r#"<testcase name="b" classname="com.a.BarTest" time="0.2"><failure message="expected: 14" type="E">at x</failure></testcase>"#
    } else {
        ""
    };
    format!(
        r#"<testsuites><testsuite name="com.a.BarTest" tests="3" time="250" failures="0" errors="0" skipped="0">
<testcase name="a" classname="com.a.BarTest" time="0.1"/>{real}
<testcase name="a close stops the row" classname="com.a.BarTest" time="0.4"><failure><![CDATA[{INTERRUPTED_DETAIL}]]></failure></testcase>
</testsuite></testsuites>"#
    )
}

/// A timeout is the verdict of a shard, not of the test that ran when it came. The run is FAIL with the shard named,
/// and a real failure of the same shard stays a failure.
#[test]
fn a_shard_that_timed_out_is_a_shard_timeout_and_not_a_failure_of_its_last_test() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/testlogs/p/t/s1/test.xml", &timed_out_xml(true));
    fake.put_absolute(
        "/exec/testlogs/p/t/s2/test.xml",
        &suite_xml(&suite("com.a.FooTest", vec![case("c")])),
    );
    let bep = bep_of(
        &fake,
        &[
            test_result_event(&AttemptSpec {
                shard: 1,
                status: "TIMEOUT",
                duration_ms: 300_000,
                ..at("//p:t", "/exec/testlogs/p/t/s1/test.xml")
            }),
            test_result_event(&AttemptSpec {
                shard: 2,
                duration_ms: 2_500,
                ..at("//p:t", "/exec/testlogs/p/t/s2/test.xml")
            }),
        ],
    );
    let result = collect_results(&fake, &bep, 5000, 3, "");

    assert_eq!((result.status, result.exit_code), (RunStatus::Fail, exit::TEST_FAILED));
    assert_eq!(
        result.timeouts,
        [ShardTimeout {
            label: "//p:t".to_owned(),
            shard: 1,
            shards: 2,
            duration_ms: 300_000,
            interrupted: vec!["com.a.BarTest#a close stops the row".to_owned()],
        }]
    );
    assert_eq!(
        result.failures.iter().map(|failure| failure.case.name.as_str()).collect::<Vec<_>>(),
        ["b"]
    );
    assert_eq!((result.targets[0].tests, result.targets[0].failed), (4, 1));
    assert!(result.timings.is_empty(), "a timed out target has no whole record");
    assert_eq!(
        result.lower_bounds,
        [TargetTiming {
            label: "//p:t".to_owned(),
            class_seconds: [("com.a.BarTest".to_owned(), 250.0), ("com.a.FooTest".to_owned(), 0.5)].into(),
            // the shard that passed gives its seconds, and the shard that timed out gives none
            shard_seconds: vec![0.5],
        }]
    );
}

/// The marker alone is no timeout: only a shard that Bazel reports as TIMEOUT turns it into one.
#[test]
fn an_interrupted_test_of_a_shard_that_did_not_time_out_is_a_failure() {
    let result = collect_failed(&timed_out_xml(false), &failed_attempt());
    assert_eq!((result.status, result.exit_code), (RunStatus::Fail, exit::TEST_FAILED));
    assert_eq!(result.timeouts, []);
    assert_eq!(
        result.failures.iter().map(|failure| failure.case.name.as_str()).collect::<Vec<_>>(),
        ["a close stops the row"]
    );
}

/// A timeout whose shard stopped between two tests interrupts no test, and Bazel's exit still makes the run FAIL.
#[test]
fn a_shard_timeout_without_an_interrupted_test_still_fails_the_run() {
    let result = collect_failed(
        &suite_xml(&suite("com.a.FooTest", vec![case("c")])),
        &AttemptSpec {
            status: "TIMEOUT",
            ..failed_attempt()
        },
    );
    assert_eq!((result.status, result.exit_code), (RunStatus::Fail, exit::TEST_FAILED));
    assert_eq!(result.timeouts.len(), 1);
    assert_eq!(result.timeouts[0].interrupted, Vec::<String>::new());
    assert_eq!(result.failures, []);
}

/// The fixed seconds of a shard are its wall time less its class seconds, and the target takes the median of its shards.
#[test]
fn the_fixed_seconds_of_a_target_are_the_median_of_its_shards() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/t/shard_1/test.xml", &timed_report(&[("com.A", 30.0)]));
    fake.put_absolute("/exec/t/shard_2/test.xml", &timed_report(&[("com.B", 50.0)]));
    let shard = |shard: i64, duration_ms: u64, xml: &'static str| {
        test_result_event(&AttemptSpec {
            shard,
            duration_ms,
            ..at("//p:t", xml)
        })
    };
    let bep = bep_of(
        &fake,
        &[
            shard(1, 38_000, "/exec/t/shard_1/test.xml"),
            shard(2, 62_000, "/exec/t/shard_2/test.xml"),
        ],
    );
    let result = collect_results(&fake, &bep, 70_000, 0, "");

    assert_eq!(
        (result.targets[0].fixed_ms, result.targets[0].test_ms),
        (Some(10_000), Some(80_000))
    );
    assert_eq!(result.timings[0].shard_seconds, [30.0, 50.0]);
}

/// A cached shard ran in another run, and a failed shard can have stopped early: neither gives a fixed cost.
#[test]
fn a_cached_or_failed_shard_gives_no_fixed_seconds() {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/t/test.xml", &timed_report(&[("com.A", 30.0)]));
    for spec in [
        AttemptSpec {
            cached: true,
            duration_ms: 40_000,
            ..at("//p:t", "/exec/t/test.xml")
        },
        AttemptSpec {
            status: "FAILED",
            duration_ms: 40_000,
            ..at("//p:t", "/exec/t/test.xml")
        },
    ] {
        let bep = bep_of(&fake, &[test_result_event(&spec)]);
        let result = collect_results(&fake, &bep, 40_000, 0, "");
        assert_eq!((result.targets[0].fixed_ms, result.targets[0].test_ms), (None, None), "{spec:?}");
    }
}

/// The class seconds can exceed the wall time of the shard by rounding, and a cost is never below zero.
#[test]
fn class_seconds_above_the_wall_time_give_a_fixed_cost_of_zero() {
    let result = collect_a_30_second_shard(&timed_report(&[("com.A", 30.5)]));
    assert_eq!(result.targets[0].fixed_ms, Some(0));
}

/// The suite of a class lasts until its nested classes end, so a nested class with a recorded outer class counts once.
#[test]
fn a_nested_class_counts_once_in_the_class_seconds_of_a_shard() {
    let result = collect_a_30_second_shard(&timed_report(&[
        ("com.A", 20.0),
        ("com.A$Inner", 15.0),
        ("com.A$Inner$Deep", 5.0),
        ("com.B$Only", 4.0),
    ]));
    assert_eq!((result.targets[0].fixed_ms, result.targets[0].test_ms), (Some(6_000), Some(24_000)));
}

/// The result of several runs is the worst status with its exit code, the durations summed, and the targets and the
/// failures of every run in the order of the runs.
#[test]
fn the_results_of_several_runs_merge_to_the_worst_status() {
    let run = |status: RunStatus, label: &str, failed: u32| RunResult {
        status,
        exit_code: status.exit_code(),
        duration_ms: 1_000,
        targets: vec![TargetResult {
            label: label.to_owned(),
            tests: 3,
            failed,
            ..TargetResult::default()
        }],
        ..RunResult::empty()
    };
    let merged = RunResult::merge(vec![
        run(RunStatus::Pass, "//a:t", 0),
        run(RunStatus::Fail, "//b:t", 1),
        run(RunStatus::NoTests, "//c:t", 0),
    ]);
    assert_eq!(
        (merged.status, merged.exit_code, merged.duration_ms),
        (RunStatus::Fail, exit::TEST_FAILED, 3_000)
    );
    let labels: Vec<&str> = merged.targets.iter().map(|target| target.label.as_str()).collect();
    assert_eq!(labels, ["//a:t", "//b:t", "//c:t"]);

    let one_build_failure = RunResult::merge(vec![run(RunStatus::Fail, "//a:t", 1), run(RunStatus::BuildFailed, "//b:t", 0)]);
    assert_eq!(
        (one_build_failure.status, one_build_failure.exit_code),
        (RunStatus::BuildFailed, exit::BUILD_FAILED)
    );
    let all_green = RunResult::merge(vec![run(RunStatus::Pass, "//a:t", 0), run(RunStatus::Pass, "//b:t", 0)]);
    assert_eq!((all_green.status, all_green.exit_code), (RunStatus::Pass, exit::GREEN));
}

/// Three runs of one target: a test that failed in two of them is one failure with its count, a test that failed in
/// every run keeps the run FAIL, and the counts of the target are the counts of one run.
#[test]
fn the_runs_of_a_repeated_test_fold_to_one_failure_a_test_with_its_count() {
    let fake = FakeRuntime::new([]);
    let green = suite_xml(&suite("com.A", vec![case("stable"), case("shaky")]));
    let one_red = suite_xml(&suite("com.A", vec![case("stable"), failing("shaky", "E", "boom", "")]));
    fake.put_absolute("/exec/r1/test.xml", &green);
    fake.put_absolute("/exec/r2/test.xml", &one_red);
    fake.put_absolute("/exec/r3/test.xml", &one_red);
    let run = |run: i64, status: &'static str, xml: &'static str| AttemptSpec {
        status,
        run,
        ..at("//p:t", xml)
    };
    let bep = bep_of(
        &fake,
        &[
            test_result_event(&run(1, "PASSED", "/exec/r1/test.xml")),
            test_result_event(&run(2, "FAILED", "/exec/r2/test.xml")),
            test_result_event(&run(3, "FAILED", "/exec/r3/test.xml")),
        ],
    );
    let mut result = collect_results(&fake, &bep, 9_000, 3, "");
    assert_eq!((result.failures.len(), result.targets[0].tests), (2, 6));

    let repeats = fold_runs(&mut result, 3);
    assert_eq!(repeats.len(), 1);
    assert_eq!(
        (repeats[0].failed, repeats[0].runs, repeats[0].failure.case.name.as_str()),
        (2, 3, "shaky")
    );
    assert_eq!((result.status, result.exit_code), (RunStatus::Flaky, exit::TEST_FAILED));
    assert_eq!(result.failures.len(), 1);
    assert_eq!(
        (result.targets[0].tests, result.targets[0].failed, result.targets[0].skipped),
        (2, 1, 0)
    );

    // A test that failed in every run is a plain failure.
    fake.put_absolute("/exec/r1/test.xml", &one_red);
    let mut always = collect_results(&fake, &bep, 9_000, 3, "");
    let repeats = fold_runs(&mut always, 3);
    assert_eq!((repeats[0].failed, always.status), (3, RunStatus::Fail));
}
