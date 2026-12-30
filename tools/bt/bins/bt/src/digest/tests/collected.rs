//! Tests of the digest of a run that bt collected from the BEP and the test reports.

use super::*;
use pretty_assertions::assert_eq;

fn collected(xml: &str, status: &'static str, bazel_exit: i32) -> RunResult {
    let fake = FakeRuntime::new([]);
    fake.put_absolute("/exec/testlogs/p/t/test.xml", xml);
    fake.put_absolute(
        "/tmp/bep.json",
        &bep_lines(&[test_result_event(&AttemptSpec {
            status,
            xml: "/exec/testlogs/p/t/test.xml",
            cached: status == "PASSED",
            ..attempt("//p:t")
        })]),
    );
    let bep = parse_bep(fake.read_lines(Path::new("/tmp/bep.json")), fake.platform());
    collect_results(&fake, &bep, 5000, bazel_exit, "")
}

/// A cache hit still has a test.xml, and the digest names the target as cached.
#[test]
fn a_cached_replay_is_named_cached() {
    let result = collected(&suite_xml(&suite("FooTest", vec![case("a"), case("b")])), "PASSED", 0);
    let digest = render_digest(&result, &RenderOptions::default());
    assert!(digest.contains("(cached)"), "{digest}");
}

/// The synthesized wrapper suite carries a whole log in `<system-out>`, and none of it reaches the digest.
#[test]
fn the_synthesized_wrapper_suite_leaks_no_log_into_the_digest() {
    let result = collected(
        &wrapper_xml(
            "plugins/sample/shared/core/ai-agent-core-tests_test",
            42,
            &format!("No tests found\n{}", "noise ".repeat(5000)),
        ),
        "FAILED",
        3,
    );
    assert_eq!(result.exit_code, exit::NO_TESTS);
    let digest = render_digest(&result, &RenderOptions::default());
    assert!(!digest.contains("noise"), "the captured log leaked into the digest:\n{digest}");
}

/// Only the wrapper code 42 earns the "the test filter matched no test class" cause; the rest fall to the
/// method-filter cause, which is the one a `#method` run can act on.
#[test]
fn a_discovery_failure_names_the_method_filter() {
    for wrapper_code in [2, 1, 255] {
        let result = collected(
            &wrapper_xml(
                "plugins/sample/shared/session/sample-shared-session-tests_test",
                wrapper_code,
                "Could not find method with name [no such method]",
            ),
            "FAILED",
            3,
        );
        let digest = render_digest(
            &result,
            &RenderOptions {
                method_filtered: true,
                ..RenderOptions::default()
            },
        );
        assert!(
            digest.contains("the #method filter matched no method"),
            "wrapper code {wrapper_code}:\n{digest}"
        );
    }
}

/// The advice names the label, the shards and the seconds of the run, and the `shard_count` to set. A target with a shard
/// timeout that more shards cannot help gets another fix.
#[test]
fn the_shard_advice_names_the_count_to_set_in_the_build_file() {
    let advice = |shards: u32, shard_count: Option<u32>, timed_out: bool| ShardAdvice {
        label: "//p:t".to_owned(),
        shards,
        seconds: 226,
        shard_count,
        timed_out,
        uneven: None,
    };
    assert_eq!(
        render_shard_advice(&advice(1, Some(3), false)),
        "shards //p:t ran 226 s of test classes in 1 shard: set shard_count = 3 in its BUILD.bazel"
    );
    assert_eq!(
        render_shard_advice(&advice(2, Some(3), true)),
        "shards //p:t ran 226 s of test classes in 2 shards, and a shard timed out: set shard_count = 3 in its BUILD.bazel"
    );
    assert_eq!(
        render_shard_advice(&advice(8, None, true)),
        "shards //p:t ran 226 s of test classes in 8 shards, and a shard timed out: more shards cannot help, so raise its timeout or split the class"
    );
    let uneven = ShardAdvice {
        label: "@@community+//p:t".to_owned(),
        uneven: Some(UnevenShards {
            slowest_seconds: 200,
            even_seconds: 90,
        }),
        ..advice(4, None, false)
    };
    assert_eq!(
        render_shard_advice(&uneven),
        "shards @@community+//p:t are uneven (slowest 200 s, even 90 s): run bt shards --write @community//p:t"
    );
    let options = RenderOptions {
        shard_advice: vec![advice(1, Some(3), false)],
        ..RenderOptions::default()
    };
    let text = render_digest(&digest_result(|result| result.targets = vec![digest_target(|_| {})]), &options);
    assert_eq!(
        text.lines().nth(1),
        Some(render_shard_advice(&advice(1, Some(3), false)).as_str()),
        "{text}"
    );
}

/// `//pkg:all --filter a.b.FooTest` is a label, so bt takes the filter. The target without the class exits 42 and
/// makes the run NO TESTS, but the filter matched in the other target. The hint must not blame the filter.
#[test]
fn a_no_tests_run_where_a_target_ran_tests_gives_no_filter_hint() {
    let hinted = RenderOptions {
        no_tests_hint: Some("H".to_owned()),
        ..RenderOptions::default()
    };
    let result = digest_result(|result| {
        result.status = RunStatus::NoTests;
        result.exit_code = exit::NO_TESTS;
        result.targets = vec![
            digest_target(|_| {}),
            digest_target(|target| {
                target.label = "//a:other_test".to_owned();
                target.tests = 0;
                target.wrapper_exit_code = Some(42);
            }),
        ];
    });
    let digest = render_digest(&result, &hinted);
    assert!(!digest.contains("hint      H"), "{digest}");
}

/// The `time` line names each part of a run with a slow part. A run of short parts gets no line: its duration is on
/// the first line. A part without a time, such as the build of a binary that no wrapper started, is left out. A slow
/// part gets a `note` with its cause and its fix.
#[test]
fn the_time_line_names_the_parts_of_a_run_with_a_slow_part_and_a_note_for_each_slow_one() {
    let quick = RunTime {
        self_build_ms: Some(2_100),
        bazel_ms: 4_000,
        analysis_ms: 1_100,
    };
    assert_eq!(render_time(&quick), Vec::<String>::new());
    let bare = RunTime {
        bazel_ms: 40_000,
        ..RunTime::default()
    };
    assert_eq!(render_time(&bare), Vec::<String>::new());
    let slow_analysis = render_time(&RunTime {
        bazel_ms: 40_000,
        analysis_ms: 12_000,
        ..RunTime::default()
    });
    assert_eq!(slow_analysis, ["time   bazel 40.0s (analysis 12.0s)"]);

    let slow = render_time(&RunTime {
        self_build_ms: Some(34_800),
        bazel_ms: 30_000,
        analysis_ms: 20_000,
    });
    assert_eq!(slow[0], "time   bt build 34.8s · bazel 30.0s (analysis 20.0s)");
    assert!(slow[1].starts_with("note   bt built itself for 34.8s: "), "{slow:?}");
    assert!(slow[2].starts_with("note   bazel spent 20.0s of 30.0s in analysis: "), "{slow:?}");
    assert_eq!(slow.len(), 3);
}

/// The digest of a run ends with its `time` line when the run measured a slow part.
#[test]
fn the_digest_ends_with_the_time_line() {
    let text = render_digest(
        &digest_result(|_| {}),
        &RenderOptions {
            time: Some(RunTime {
                self_build_ms: Some(30_000),
                bazel_ms: 3_300,
                ..RunTime::default()
            }),
            ..RenderOptions::default()
        },
    );
    assert!(text.contains("\ntime   bt build 30.0s · bazel 3.3s\n"), "{text}");
    assert!(
        text.lines().last().is_some_and(|line| line.starts_with("note   bt built itself")),
        "{text}"
    );
}

/// A lane whose build failed for some targets still ran the tests of the others. The digest counts them, names each
/// target that did not build, the build error, and the file that keeps the output of bazel.
#[test]
fn a_build_failure_of_a_lane_names_the_targets_that_did_not_build_and_the_bazel_log() {
    let error = "plugins/sample/tests/integration/bridge/BUILD.bazel:74:12: compile //plugins/sample/tests/integration/bridge:bridge_test_lib \
                 (kt: 463, java: 0) failed: (Exit -1): [Internal Error] java.lang.RuntimeException: Method too large";
    let result = digest_result(|result| {
        result.status = RunStatus::BuildFailed;
        result.exit_code = exit::BUILD_FAILED;
        result.build_errors = vec![error.to_owned()];
        result.targets = vec![
            digest_target(|target| {
                target.label = "//p:ran".to_owned();
                target.tests = 313;
            }),
            TargetResult {
                label: "//plugins/sample/tests/integration/bridge:bridge_test".to_owned(),
                ..TargetResult::default()
            },
            TargetResult {
                label: "//plugins/sample/tests/integration/contract:contract_test".to_owned(),
                ..TargetResult::default()
            },
        ];
    });
    let text = render_digest(
        &result,
        &RenderOptions {
            bazel_log: Some("out/bt-runs/0000000001000/bazel-output.log".to_owned()),
            ..RenderOptions::default()
        },
    );
    let lines: Vec<&str> = text.lines().collect();
    assert_eq!(lines[0], "BUILD FAILED  313 tests ran, 2 targets did not build", "{text}");
    assert_eq!(lines[2], error, "{text}");
    assert_eq!(
        lines[3], "did not build  //plugins/sample/tests/integration/bridge:bridge_test",
        "{text}"
    );
    assert_eq!(
        lines[4], "did not build  //plugins/sample/tests/integration/contract:contract_test",
        "{text}"
    );
    assert!(text.contains("bazel  out/bt-runs/0000000001000/bazel-output.log"), "{text}");
    assert!(!text.contains("cause"), "a known build error needs no cause line: {text}");

    let unknown = render_digest(
        &digest_result(|result| {
            result.status = RunStatus::BuildFailed;
            result.exit_code = exit::BUILD_FAILED;
        }),
        &RenderOptions {
            bazel_log: Some("out/bt-runs/0000000001000/bazel-output.log".to_owned()),
            ..RenderOptions::default()
        },
    );
    assert!(
        unknown.contains("cause  bt recognised no build error; the output of bazel is in out/bt-runs/0000000001000/bazel-output.log"),
        "{unknown}"
    );
}

/// A runner that threw before its first test: the digest names the exception of its log and the frame that threw it.
#[test]
fn a_runner_crash_shows_the_exception_of_its_log() {
    let suites = bt_junit::parse(concat!(
        r#"<testsuites><testsuite name="community+/plugins/markdown/test/tests_test" tests="1" errors="1">"#,
        r#"<testcase name="community+/plugins/markdown/test/tests_test" classname=""><error message="exited with error code 2"></error></testcase>"#,
        "<system-out><![CDATA[Test filter: a.FooTest.testBar\n",
        "java.lang.IllegalArgumentException: Class name should start with uppercase letter: testBar\n",
        "\tat com.intellij.tests.JUnit5BazelRunner.getClassNameFilter(JUnit5BazelRunner.java:649)\n",
        "\tat com.intellij.tests.JUnit5BazelRunner.main(JUnit5BazelRunner.java:265)]]></system-out>",
        "</testsuite></testsuites>",
    ));
    assert_eq!(
        render_failure(1, &suites[0].cases[0]),
        [
            "1) community+/plugins/markdown/test/tests_test",
            "   exited with error code 2; the runner threw java.lang.IllegalArgumentException: Class name should start with \
             uppercase letter: testBar",
            "   at com.intellij.tests.JUnit5BazelRunner.getClassNameFilter(JUnit5BazelRunner.java:649)",
            "   ... 1 frames omitted",
        ]
    );
}

/// The note names the three targets with the most fixed seconds above 30 s, and skips a target without test seconds.
#[test]
fn the_fixed_cost_note_names_the_targets_with_the_most_time_outside_the_test_classes() {
    let timed = |label: &str, duration_ms: u64, fixed_ms: u64, test_ms: u64| TargetResult {
        fixed_ms: Some(fixed_ms),
        test_ms: Some(test_ms),
        ..target(label, 1, false, duration_ms)
    };
    let targets = [
        timed("//p:a_test", 138_000, 89_000, 49_000),
        timed("//p:b_test", 101_000, 76_400, 25_000),
        timed("//p:c_test", 60_000, 31_000, 29_000),
        timed("//p:d_test", 90_000, 40_000, 50_000),
        timed("//p:short_test", 40_000, 30_000, 10_000),
        timed("//p:rust_test", 200_000, 200_000, 0),
    ];
    assert_eq!(
        render_fixed_cost(&targets).as_deref(),
        Some("note   fixed cost: a_test 89 s of 138 s, b_test 76 s of 101 s, d_test 40 s of 90 s; this time is outside the test classes")
    );
    assert_eq!(render_fixed_cost(&targets[4..]), None);

    let digest = render_digest(
        &digest_result(|result| result.targets = targets.to_vec()),
        &RenderOptions::default(),
    );
    assert!(digest.contains("note   fixed cost: a_test 89 s"), "{digest}");
}

/// The payload names the fixed and the test milliseconds of a target, and leaves them out when they are unknown.
#[test]
fn the_payload_of_a_target_has_its_fixed_and_test_milliseconds() {
    let timed = TargetResult {
        fixed_ms: Some(8_000),
        test_ms: Some(40_000),
        ..target("//p:t", 2, false, 30_000)
    };
    let wire = serde_json::to_value(&timed).expect("encodes");
    assert_eq!((wire["fixedMs"].as_u64(), wire["testMs"].as_u64()), (Some(8_000), Some(40_000)));
    let wire = serde_json::to_value(target("//p:t", 2, true, 30_000)).expect("encodes");
    assert!(wire.get("fixedMs").is_none() && wire.get("testMs").is_none(), "{wire}");
}
