use pretty_assertions::assert_eq;
use serde_json::json;

use super::*;
use bt_core::fake::{
    AttemptSpec, CaseSpec, FakeRuntime, LANES_FILE, REPO_ROOT, area_files, attempt, bep_lines, build_bazel_text, case, failing,
    flow_catalog_tree, lanes, loading_failure_events, refusal, suite, suite_xml, test_result_event,
};
use bt_core::runtime::SpawnResult;

/// A fake tree with `bt.json` and the fixture lane table, which every invocation reads first.
fn with_areas(fake: FakeRuntime) -> FakeRuntime {
    for (path, text) in area_files() {
        fake.put(&path, &text);
    }
    fake
}

/// The Air tree with `bt.json` and the fixture lane table.
fn fake_air_tree() -> FakeRuntime {
    with_areas(bt_core::fake::fake_air_tree())
}

const CLASS_TIME_BUDGET_FILE: &str = "plugins/air/tests/integration/class-time-budget.tsv";

fn class_time_budget_tree(baseline: &str) -> FakeRuntime {
    let fake = fake_air_tree();
    let lanes = bt_core::fake::lanes_text_with_fast_lane(|fast| {
        fast.insert(
            "classTimeBudget".to_owned(),
            json!({
                "seconds": 30,
                "baseline": CLASS_TIME_BUDGET_FILE,
            }),
        );
    });
    fake.put(LANES_FILE, &lanes);
    fake.put(CLASS_TIME_BUDGET_FILE, baseline);
    fake
}

const CORE_LABEL: &str = "//plugins/air/shared/core:ai-agent-core-tests_test";
const BEP_PATH: &str = "/tmp/air-bazel-test-bep.json";
const XML_PATH: &str = "/exec/testlogs/p/t/test.xml";

fn run(argv: &[&str], fake: &FakeRuntime) -> Outcome {
    execute(argv, fake).unwrap_or_else(|failure| panic!("{argv:?} refused: {failure:?}"))
}

fn dry_run(argv: &[&str]) -> String {
    let fake = fake_air_tree();
    let mut argv = argv.to_vec();
    argv.push("--dry-run");
    let outcome = run(&argv, &fake);
    assert!(fake.spawned().is_empty(), "--dry-run spawned {:?}", fake.spawned());
    outcome.text
}

#[track_caller]
fn assert_mentions(text: &str, expected: &[&str]) {
    for expected in expected {
        assert!(text.contains(expected), "no {expected:?} in:\n{text}");
    }
}

fn spawn_answers(fake: &FakeRuntime, exit_code: i32, output: &str) {
    fake.state().spawn_result = SpawnResult {
        exit_code,
        output: output.to_owned(),
    };
}

/// Runs the fast lane over a tree whose excluded build fails, and checks that the run answers `BUILD_FAILED`.
fn run_with_a_failed_excluded_build() -> FakeRuntime {
    let fake = fake_air_tree();
    spawn_answers(&fake, 1, "ERROR: ui_test does not compile");
    let outcome = run(&["--lane", "fast"], &fake);
    assert_eq!(outcome.exit_code, exit::BUILD_FAILED, "{}", outcome.text);
    fake
}

/// A run of the core target whose BEP names one attempt with this status, reading the given test.xml.
fn one_attempt(fake: &FakeRuntime, status: &'static str, xml: &str) {
    fake.put_absolute(XML_PATH, xml);
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[test_result_event(&AttemptSpec {
            status,
            xml: XML_PATH,
            ..attempt(CORE_LABEL)
        })]),
    );
}

#[test]
fn help_exits_green_with_the_usage_text() {
    let outcome = run(&["--help"], &fake_air_tree());
    assert_eq!(outcome.exit_code, exit::GREEN);
    assert!(outcome.text.contains("Agent-friendly wrapper"), "{}", outcome.text);
}

/// No arguments still prints the help, because the help is the answer; but it is a usage failure, so a script that
/// ran `bt` with an unset variable does not read green.
#[test]
fn no_arguments_is_a_usage_failure_that_still_prints_the_help() {
    let outcome = run(&[], &fake_air_tree());
    assert_eq!(outcome.exit_code, exit::USAGE);
    assert!(outcome.text.contains("Usage:"), "{}", outcome.text);
}

#[test]
fn dry_run_resolves_without_spawning_bazel() {
    assert_mentions(
        &dry_run(&["AgentThreadIdentityTest"]),
        &[
            &format!("label   {CORE_LABEL}"),
            "filter  com.intellij.air.shared.core.AgentThreadIdentityTest",
            "--test_sharding_strategy=disabled",
        ],
    );
}

#[test]
fn dry_run_on_a_lane_prints_the_lane_flags() {
    assert_mentions(
        &dry_run(&["--lane", "fast"]),
        &[
            "label   //plugins/air/...",
            "--test_tag_filters=-air-integration-ui,-air-integration-headless",
        ],
    );
}

/// The excluded targets are compiled before the test invocation, in their own spawn, so `--lane fast` still answers
/// whether they build. Order matters: a compile break must not cost a whole lane run first.
#[test]
fn the_fast_lane_builds_the_excluded_targets_before_it_runs_anything() {
    let fake = fake_air_tree();
    run(&["--lane", "fast"], &fake);
    let spawned = fake.spawned();
    assert_eq!(spawned.len(), 2, "{spawned:?}");
    let build = spawned[0].join(" ");
    assert!(build.contains(" build "), "{build}");
    assert!(
        build.contains("//plugins/air/frontend/llm:air-frontend-llm-tests_test_lib"),
        "{build}"
    );
    assert!(spawned[1].join(" ").contains(" test "), "{:?}", spawned[1]);
}

/// A target that does not compile is the answer, not a footnote after a green lane.
#[test]
fn a_failed_excluded_build_stops_the_lane_and_reports_build_failed() {
    let fake = run_with_a_failed_excluded_build();
    assert!(
        !fake.spawned().iter().any(|argv| argv.join(" ").contains(" test ")),
        "the lane ran anyway"
    );
    assert!(
        fake.state().stderr.join("\n").contains("ui_test does not compile"),
        "bazel's own words are the only evidence of a failed build"
    );
}

/// A run that bazel failed before its first test names the cause in the words of bazel, in the digest and in the
/// payload, not only "0 tests ran".
#[test]
fn a_run_that_failed_to_load_a_label_names_the_bazel_error() {
    let fake = fake_air_tree();
    let no_such_package =
        "no such package 'plugins/air/gone': BUILD file not found in any of the following directories.\n - plugins/air/gone";
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&loading_failure_events("//plugins/air/gone:gone_test", no_such_package)),
    );
    let answer = |exit_code| SpawnResult {
        exit_code,
        output: "ERROR: Build did NOT complete successfully".to_owned(),
    };
    fake.state().spawn_results = [answer(0), answer(1)].into();
    let outcome = run(&["--lane", "fast", "--json"], &fake);

    assert_eq!(outcome.exit_code, exit::BUILD_FAILED, "{}", outcome.text);
    assert_mentions(&outcome.text, &["BUILD FAILED  0 tests ran", no_such_package]);
    assert_eq!(outcome.json.map(|payload| payload.errors), Some(vec![no_such_package.to_owned()]));
    assert!(
        !fake.state().stderr.join("\n").contains("Build did NOT complete"),
        "a named error needs no tail of bazel"
    );
}

/// A lane run whose excluded build passes and whose `bazel test` fails with `output` and no BEP error.
fn failed_build_tree(output: &str) -> FakeRuntime {
    let fake = fake_air_tree();
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[json!({"id": {"buildFinished": {}}, "finished": {"exitCode": {"name": "BUILD_FAILURE", "code": 1}}})]),
    );
    let answer = |exit_code, output: &str| SpawnResult {
        exit_code,
        output: output.to_owned(),
    };
    fake.state().spawn_results = [answer(0, ""), answer(1, output)].into();
    fake
}

/// A failed build with no error that bt recognises shows the tail of bazel, as an INFRA run does, and keeps the whole
/// output of bazel in a file that the digest names.
#[test]
fn a_failed_build_without_a_known_error_shows_the_tail_of_bazel() {
    let output = "ERROR: a genrule failed\nERROR: Build did NOT complete successfully";
    let fake = failed_build_tree(output);
    let outcome = run(&["--lane", "fast"], &fake);

    assert_eq!(outcome.exit_code, exit::BUILD_FAILED, "{}", outcome.text);
    let log = outcome
        .text
        .lines()
        .find_map(|line| line.strip_prefix("bazel  ")?.split_once("  ").map(|(path, _)| path.to_owned()))
        .unwrap_or_else(|| panic!("no bazel line in:\n{}", outcome.text));
    assert!(log.starts_with("out/bt-runs/") && log.ends_with("/bazel-output.log"), "{log}");
    assert_mentions(
        &outcome.text,
        &[
            &format!("cause  bt recognised no build error; the output of bazel is in {log}"),
            &format!("bazel  {log}  (the output of bazel, where the build failed)"),
        ],
    );
    assert_eq!(
        fake.state().files.get(&format!("{REPO_ROOT}/{log}")).map(String::as_str),
        Some(output)
    );
    assert_mentions(&fake.state().stderr.join("\n"), &["ERROR: a genrule failed"]);

    // `--verbose` shows the whole output of bazel once, and no tail after it
    let fake = failed_build_tree("ERROR: a genrule failed");
    run(&["--lane", "fast", "--verbose"], &fake);
    assert_eq!(fake.state().stderr.join("\n").matches("ERROR: a genrule failed").count(), 1);
}

/// The OS runtime creates the BEP file to reserve its name, so the early answers must remove it too, not only a run.
#[test]
fn the_bep_file_is_deleted_after_a_dry_run_and_after_a_failed_excluded_build() {
    let fake = fake_air_tree();
    let outcome = run(&["--lane", "fast", "--dry-run"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert_eq!(fake.state().removed, [BEP_PATH], "after --dry-run");

    let fake = run_with_a_failed_excluded_build();
    assert!(fake.state().removed.contains(&BEP_PATH.to_owned()), "after a failed excluded build");
}

/// The `bazel test` command lines of a run, in their order.
fn test_commands(fake: &FakeRuntime) -> Vec<String> {
    fake.spawned()
        .iter()
        .map(|argv| argv.join(" "))
        .filter(|command| command.contains(" test "))
        .collect()
}

/// Checks that the run started one test invocation, and returns it.
#[track_caller]
fn single_test_command(fake: &FakeRuntime) -> String {
    let mut tests = test_commands(fake);
    assert_eq!(tests.len(), 1, "{tests:#?}");
    tests.remove(0)
}

/// A run without a filter names no sharding strategy, so each target runs in the shards of its `shard_count`. The run
/// passes no shard plan, and it has one invocation, also for a lane.
#[test]
fn a_run_without_a_filter_takes_the_shard_count_of_each_target() {
    let lane = dry_run(&["--lane", "fast"]);
    assert_mentions(&lane, &["--profile=/repo/out/bt/profile.json.gz"]);
    let single = dry_run(&[CORE_LABEL]);
    assert!(!single.contains("--profile") && !single.contains(" -k "), "{single}");
    for text in [&lane, &single] {
        assert_eq!(text.lines().filter(|line| line.starts_with("argv    ")).count(), 1, "{text}");
        for forbidden in [
            "--test_sharding_strategy",
            "JB_TEST_SHARD_PLAN",
            "--noincompatible_check_sharding_support",
            " -- -",
        ] {
            assert!(!text.contains(forbidden), "{forbidden} in:\n{text}");
        }
    }
}

/// A class or a method filter runs in one JVM, also for a target that declares its own `shard_count`.
#[test]
fn a_filtered_single_target_runs_unsharded() {
    for filter in [
        "com.intellij.air.shared.core.AgentThreadIdentityTest",
        "com.intellij.air.shared.core.AgentThreadIdentityTest#one",
    ] {
        let fake = fake_air_tree();
        run(&[CORE_LABEL, "--filter", filter], &fake);
        let test = single_test_command(&fake);
        assert_mentions(&test, &["--test_sharding_strategy=disabled", &format!("--test_filter={filter}")]);
    }
}

/// A package filter keeps the `shard_count` of the target, because it can select many classes.
#[test]
fn a_package_filter_keeps_the_shard_count_of_the_target() {
    let fake = fake_air_tree();
    run(&[CORE_LABEL, "--filter", "com.intellij.air.shared.core"], &fake);
    let test = single_test_command(&fake);
    assert_mentions(&test, &["--test_filter=com.intellij.air.shared.core"]);
    assert!(!test.contains("--test_sharding_strategy"), "{test}");
}

/// `--shards 1` and a lane that names one shard turn the sharding off. A count above one is a usage refusal that names
/// the `shard_count` of the BUILD file, and the run starts nothing.
#[test]
fn only_one_shard_is_an_explicit_shard_count() {
    assert_mentions(
        &dry_run(&["--lane", "fast", "--shards", "1"]),
        &["--test_sharding_strategy=disabled"],
    );
    assert_mentions(&dry_run(&[CORE_LABEL, "--shards", "1"]), &["--test_sharding_strategy=disabled"]);
    assert_mentions(&dry_run(&["--lane", "ui"]), &["--test_sharding_strategy=disabled"]);
    for argv in [&["--lane", "fast", "--shards", "3"][..], &[CORE_LABEL, "--shards", "2"][..]] {
        let fake = fake_air_tree();
        let failure = refusal(execute(argv, &fake));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(failure.message.contains("shard_count"), "{argv:?}: {}", failure.message);
        assert!(fake.spawned().is_empty(), "{argv:?} spawned before refusing");
    }
}

/// The test.xml of three top-level classes of 100 s each, which want three shards.
const HEAVY_TEST_XML: &str = concat!(
    r#"<testsuites><testsuite name="com.A" tests="1" time="100"/><testsuite name="com.B" tests="1" time="100"/>"#,
    r#"<testsuite name="com.C" tests="1" time="100"/></testsuites>"#
);

/// A target whose class times of the run want more shards than it ran gets a line of the digest and an entry of the
/// payload. bt changes no count and writes no file of its own for it.
#[test]
fn a_run_names_the_shard_count_that_the_class_times_want() {
    let fake = fake_air_tree();
    one_attempt(&fake, "PASSED", HEAVY_TEST_XML);
    let files_before: Vec<String> = fake.state().files.keys().cloned().collect();
    let outcome = run(&["--lane", "fast", "--json"], &fake);

    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert_mentions(
        &outcome.text,
        &[&format!(
            "shards {CORE_LABEL} ran 300 s of test classes in 1 shard: set shard_count = 3 in its BUILD.bazel"
        )],
    );
    let payload = outcome.json.expect("--json builds a payload");
    assert_eq!(
        payload.shard_advice,
        [ShardAdvice {
            label: CORE_LABEL.to_owned(),
            shards: 1,
            seconds: 300,
            shard_count: Some(3),
            timed_out: false,
            uneven: None,
        }]
    );
    let written: Vec<String> = fake
        .state()
        .files
        .keys()
        .filter(|path| !files_before.contains(path))
        .cloned()
        .collect();
    assert!(written.iter().all(|path| !path.contains("shard-plan")), "{written:?}");
}

/// A target with a shard timeout gets advice, because its times are lower bounds. One class cannot use a second shard,
/// so its line names no count.
#[test]
fn a_shard_timeout_names_a_higher_shard_count_while_a_shard_can_help() {
    for (xml, fix) in [
        (
            r#"<testsuites><testsuite name="com.A" tests="1" time="250"/></testsuites>"#,
            "ran 250 s of test classes in 1 shard, and a shard timed out: more shards cannot help, so raise its timeout or split the class",
        ),
        (
            r#"<testsuites><testsuite name="com.A" tests="1" time="150"/><testsuite name="com.B" tests="1" time="100"/></testsuites>"#,
            "ran 250 s of test classes in 1 shard, and a shard timed out: set shard_count = 2 in its BUILD.bazel",
        ),
    ] {
        let fake = fake_air_tree();
        one_attempt(&fake, "TIMEOUT", xml);
        spawn_answers(&fake, 3, "");
        let outcome = run(&[CORE_LABEL], &fake);

        assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
        assert_mentions(&outcome.text, &[&format!("shards {CORE_LABEL} {fix}")]);
    }
}

/// A run with a test filter times only some classes of a target, so it gives no advice. An unsharded run gives each
/// target one shard on purpose, and a strategy of the caller gives each target other shards, so they give none either.
#[test]
fn a_filtered_or_an_unsharded_run_gives_no_shard_advice() {
    for argv in [
        &[CORE_LABEL, "--filter", "com.intellij.air.shared.core", "--json"][..],
        &[CORE_LABEL, "--shards", "1", "--json"][..],
        &[CORE_LABEL, "--json", "--", "--test_sharding_strategy=disabled"][..],
    ] {
        let fake = fake_air_tree();
        one_attempt(&fake, "PASSED", HEAVY_TEST_XML);
        let outcome = run(argv, &fake);

        assert_eq!(outcome.exit_code, exit::GREEN, "{argv:?}: {}", outcome.text);
        assert!(!outcome.text.contains("shard_count"), "{argv:?}: {}", outcome.text);
        assert_eq!(outcome.json.map(|payload| payload.shard_advice), Some(Vec::new()), "{argv:?}");
    }
}

/// A filtered run times only some classes of a target, so its times judge no budget and give no shard advice.
#[test]
fn only_a_run_of_all_classes_records_the_class_times() {
    let resolution = Resolution {
        labels: vec!["//plugins/air/...".to_owned()],
        multi_target: true,
        ..Resolution::default()
    };
    let plan = |apply: &dyn Fn(&mut RunPlan)| {
        let mut plan = RunPlan {
            resolution: resolution.clone(),
            ..RunPlan::default()
        };
        apply(&mut plan);
        plan
    };
    assert!(runs_all_classes(&plan(&|_| {})));
    assert!(!runs_all_classes(&plan(
        &|plan| plan.resolution.junit5_filters = vec!["include-class=com.A".to_owned()]
    )));
    assert!(!runs_all_classes(&plan(
        &|plan| plan.resolution.include_package = Some("com.a".to_owned())
    )));
    assert!(!runs_all_classes(&plan(&|plan| plan.resolution.filter = Some("com.A".to_owned()))));
    assert!(!runs_all_classes(&plan(
        &|plan| plan.passthrough = vec!["--test_filter=com.A".to_owned()]
    )));
    assert!(!runs_all_classes(&plan(&|plan| {
        plan.passthrough = vec!["--test_env=JB_TEST_JUNIT5_FILTERS=include-class=com.A".to_owned()];
    })));
    assert!(!runs_all_classes(&plan(
        &|plan| plan.test_env = vec!["JB_TEST_JUNIT5_FILTERS".to_owned()]
    )));
}

#[test]
fn a_full_lane_fails_and_reports_a_class_over_the_budget() {
    let fake = class_time_budget_tree("");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.air.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );

    let outcome = run(&["--lane", "fast", "--json"], &fake);

    let violation = "com.air.NewTest in //plugins/air/shared/core:ai-agent-core-tests_test: 31.0s > 30s";
    assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
    assert!(
        outcome.text.contains(&format!("class-time budget  {violation}")),
        "{}",
        outcome.text
    );
    let payload = outcome.json.expect("--json builds a payload");
    assert_eq!(payload.status, RunStatus::Fail);
    assert_eq!(payload.class_time_budget_violations, [violation]);
}

#[test]
fn a_full_lane_allows_a_class_over_the_budget_when_the_baseline_has_a_reason() {
    let fake = class_time_budget_tree("com.air.NewTest\tThe project fixture is required by this test.\n");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.air.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );

    let outcome = run(&["--lane", "fast"], &fake);

    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(!outcome.text.contains("class-time budget"), "{}", outcome.text);
}

#[test]
fn a_failed_target_is_not_judged_by_its_class_times() {
    let fake = class_time_budget_tree("");
    one_attempt(
        &fake,
        "FAILED",
        r#"<testsuites><testsuite name="com.air.NewTest" tests="1" failures="1" time="1.0"/></testsuites>"#,
    );

    let outcome = run(&["--lane", "fast"], &fake);

    assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
    assert!(!outcome.text.contains("class-time budget"), "{}", outcome.text);
}

#[test]
fn a_full_lane_with_one_shard_still_enforces_its_class_time_budget() {
    let fake = class_time_budget_tree("");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.air.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );

    let outcome = run(&["--lane", "fast", "--shards", "1"], &fake);

    assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
    assert!(outcome.text.contains("class-time budget  com.air.NewTest"), "{}", outcome.text);
}

#[test]
fn a_filtered_lane_skips_the_class_time_budget_baseline() {
    let fake = class_time_budget_tree("malformed baseline row\n");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.air.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );

    let outcome = run(&["--lane", "fast", "--", "--test_filter=com.air.NewTest"], &fake);

    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(!outcome.text.contains("class-time budget"), "{}", outcome.text);
}

/// Exit codes of bazel that are no verdict: an interrupt (8), a refused command line (2), an analysis failure without
/// `--keep_going` (7), no memory (33), a failure of the local machine (36), an internal error (37), no wrapper (127),
/// and a signal (-1 from the runtime, 130 from a shell).
const NO_VERDICT_CODES: [i32; 9] = [8, 2, 7, 33, 36, 37, 127, -1, 130];

/// A test invocation whose exit code is no verdict is INFRA, with the tail of bazel on the stderr.
#[test]
fn a_test_invocation_without_a_verdict_is_infra_with_the_tail_of_bazel() {
    for code in NO_VERDICT_CODES {
        let fake = fake_air_tree();
        fake.put_absolute(BEP_PATH, &bep_lines(&[json!({"id": {"started": {}}, "started": {}})]));
        let answer = |exit_code, output: &str| SpawnResult {
            exit_code,
            output: output.to_owned(),
        };
        fake.state().spawn_results = [answer(0, ""), answer(code, "ERROR: the server crashed")].into();
        let outcome = run(&["--lane", "fast"], &fake);
        assert_eq!(outcome.exit_code, exit::INFRA, "{code}: {}", outcome.text);
        assert_mentions(&fake.state().stderr.join("\n"), &["ERROR: the server crashed"]);
    }
}

#[test]
fn every_lane_dry_runs_to_a_concrete_target() {
    for spec in lanes().iter() {
        let outcome = run(&["--lane", &spec.name, "--dry-run"], &fake_air_tree());
        assert_eq!(outcome.exit_code, exit::GREEN, "lane {}", spec.name);
        assert!(outcome.text.contains(&spec.targets[0]), "lane {}:\n{}", spec.name, outcome.text);
    }
}

/// bt's own mode rules are pinned by their wording; the parse errors clap raises are pinned by the flag or the
/// value they name, since clap words those.
#[test]
fn the_invocation_modes_are_refused_when_they_conflict() {
    let cases: [(&[&str], &str); 9] = [
        (&["FooTest", "--lane", "fast"], "mutually exclusive"),
        (&["--lane", "nope"], "Unknown lane: nope"),
        // The same rule raw bazel has: a wildcard pattern and a test filter cannot be combined.
        (
            &["--lane", "fast", "--filter", "a.b.C"],
            "cannot be combined with the wildcard pattern",
        ),
        (&["FooTest", "--filter", "a.b.C"], "only valid with an explicit label"),
        (&["plugins/air/shared/core", "--filter", "Foo"], "only valid with an explicit label"),
        (&["//plugins/air/...", "--filter", "a.b.C"], "only valid with an explicit label"),
        (&["FooTest", "BarTest"], "BarTest"),
        (&["FooTest", "--shards", "six"], "six"),
        (&["--lane", "fast", "--lane", "ui"], "--lane"),
    ];
    for (argv, message) in cases {
        let fake = fake_air_tree();
        let failure = refusal(execute(argv, &fake));
        assert!(
            failure.message.contains(message),
            "{argv:?} refused with {:?}, want {message:?}",
            failure.message
        );
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(fake.spawned().is_empty(), "{argv:?} spawned before refusing");
    }
}

/// `--lane` narrows only a flow or a suite selector. Beside any other selector it is still a second mode.
#[test]
fn lane_beside_a_class_selector_is_still_refused() {
    let failure = refusal(execute(["AgentThreadIdentityTest", "--lane", "ui", "--dry-run"], &fake_air_tree()));
    assert!(failure.message.contains("mutually exclusive"), "{}", failure.message);
}

/// A flow selector reaches `execute` as its lane narrowed to the flow's suites, and `--lane` beside it settles a
/// two-lane flow instead of being a second mode.
#[test]
fn a_flow_selector_dry_runs_as_its_lane_and_lane_settles_it() {
    let fake = with_areas(FakeRuntime::with_tree(&flow_catalog_tree()));
    let settled = run(&["flow-manage-launch-preset", "--lane", "ui", "--dry-run"], &fake);
    assert_mentions(
        &settled.text,
        &[
            "label   //plugins/air/tests/integration/ui:ui_lane_test",
            "suite   AirManageLaunchPresetQuickStartGeneratedFlowUiTest (manage-launch-preset-quick-start, lane ui)",
            r"filter  include-classname=(^|.*\.)AirManageLaunchPresetQuickStartGeneratedFlowUiTest$",
            "--test_sharding_strategy=disabled",
        ],
    );
    assert!(!settled.text.contains("--test_filter"), "{}", settled.text);
    let ambiguous = refusal(execute(["flow-manage-launch-preset", "--dry-run"], &fake));
    assert_eq!(ambiguous.code, "affected_lanes_ambiguous");
    assert_eq!(fake.spawned(), Vec::<Vec<String>>::new());
}

/// A label outside plugins/air is not resolved at all, which is what makes the wrapper usable for any target.
#[test]
fn an_external_label_with_a_filter_passes_both_through_untouched() {
    assert_mentions(
        &dry_run(&[
            "//tests/ideaProjectStructure:projectStructureTests_test",
            "--filter",
            "com.intellij.ideaProjectStructure.fast.KotlinFacetsConfigurationTest",
        ]),
        &[
            "label   //tests/ideaProjectStructure:projectStructureTests_test",
            "--test_filter=com.intellij.ideaProjectStructure.fast.KotlinFacetsConfigurationTest",
        ],
    );
}

/// The hazard this closes: `//plugins/air/...` without the lane's flags builds every non-test target and launches
/// real IDEs through IDE Starter, one keystroke from the safe command.
#[test]
fn a_hand_written_wildcard_gets_the_fast_lane_guards() {
    for (selector, label) in [
        ("plugins/air/shared/core", "//plugins/air/shared/core/..."),
        ("//plugins/air/...", "//plugins/air/..."),
    ] {
        assert_mentions(
            &dry_run(&[selector]),
            &[
                &format!("label   {label}"),
                "--build_tests_only",
                "--test_tag_filters=-air-integration-ui,-air-integration-headless",
                " -k ",
            ],
        );
    }
}

#[test]
fn a_directory_inside_the_integration_tree_keeps_its_tags() {
    let fake = fake_air_tree();
    fake.put(
        "plugins/air/tests/integration/headless/acp/BUILD.bazel",
        &build_bazel_text("acp_test"),
    );
    let text = run(&["plugins/air/tests/integration/headless/acp", "--dry-run"], &fake).text;
    assert_mentions(&text, &["label   //plugins/air/tests/integration/headless/acp/..."]);
    assert!(!text.contains("--test_tag_filters"), "{text}");
}

/// A run names one pattern for a directory under `community/` of the ultimate root.
#[test]
fn a_directory_under_community_runs_in_the_community_repository() {
    let fake = fake_air_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put("community/tools/vm/BUILD.bazel", "");
    assert_mentions(
        &run(&["community/tools/vm", "--dry-run"], &fake).text,
        &["label   @community//tools/vm/..."],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// A run names the `@community` label for a label under `community/` of the ultimate root.
#[test]
fn a_label_under_community_runs_in_the_community_repository() {
    let fake = fake_air_tree();
    fake.put("community/MODULE.bazel", "");
    assert_mentions(
        &run(&["//community/tools/bt/...", "--dry-run"], &fake).text,
        &["label   @community//tools/bt/..."],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

#[test]
fn the_all_lane_carries_no_extras_so_it_still_covers_integration() {
    let text = dry_run(&["--lane", "all"]);
    for forbidden in ["--test_tag_filters", "--build_tests_only"] {
        assert!(!text.contains(forbidden), "{text}");
    }
}

#[test]
fn a_directory_that_does_not_exist_fails_before_bazel_is_spawned() {
    let fake = fake_air_tree();
    let failure = refusal(execute(["plugins/air/does/not/exist"], &fake));
    assert!(failure.message.contains("No such directory"), "{}", failure.message);
    assert_eq!(fake.spawned(), Vec::<Vec<String>>::new());
}

fn green_run(cases: Vec<CaseSpec>) -> FakeRuntime {
    let fake = fake_air_tree();
    fake.put_absolute(XML_PATH, &suite_xml(&suite("AgentThreadIdentityTest", cases)));
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[
            test_result_event(&AttemptSpec {
                xml: XML_PATH,
                ..attempt(CORE_LABEL)
            }),
            json!({"id": {"buildFinished": {}}, "finished": {"overallSuccess": true}}),
        ]),
    );
    fake
}

#[test]
fn a_full_run_spawns_bazel_once_digests_the_result_and_deletes_the_bep_file() {
    let fake = green_run(vec![case("a"), case("b")]);
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    let spawned = fake.spawned();
    assert_eq!(spawned.len(), 1);
    assert_eq!(spawned[0][..2], ["/bin/sh", &format!("{REPO_ROOT}/bazel.cmd")]);
    assert!(
        spawned[0]
            .iter()
            .any(|argument| argument == "--test_filter=com.intellij.air.shared.core.AgentThreadIdentityTest"),
        "{:?}",
        spawned[0]
    );
    assert_eq!(outcome.exit_code, exit::GREEN);
    // The fake bazel takes 5 s; the fake wrapper names no build time, and the fake checkout is no linked work tree.
    assert_eq!(outcome.text, format!("PASS  2 tests  5.0s  {CORE_LABEL}\ntime   bazel 5.0s"));
    // No payload without --json: stdout stays untouched for a caller that did not ask for one.
    assert_eq!(outcome.json, None);
    assert_eq!(fake.state().removed, [BEP_PATH]);
}

/// The `--json` payload is the stable contract.
#[test]
fn json_returns_a_structured_payload_alongside_the_digest() {
    let fake = fake_air_tree();
    one_attempt(
        &fake,
        "FAILED",
        &suite_xml(&suite(
            "AgentThreadIdentityTest",
            vec![failing(
                "a",
                "org.opentest4j.AssertionFailedError",
                "boom",
                "\tat com.intellij.air.shared.core.AgentThreadIdentityTest.a(X.kt:9)",
            )],
        )),
    );
    spawn_answers(&fake, 3, "");

    let outcome = run(&["AgentThreadIdentityTest", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::TEST_FAILED);
    assert!(outcome.text.starts_with("FAIL"), "the digest travels beside the payload");
    let payload = outcome.json.expect("--json builds a payload");
    assert_eq!((payload.status, payload.exit_code), (RunStatus::Fail, exit::TEST_FAILED));
    assert_eq!(payload.failures.len(), 1);
    assert_eq!(payload.failures[0].name, "a");
    assert!(
        payload.failures[0]
            .frames
            .first()
            .is_some_and(|frame| frame.contains("AgentThreadIdentityTest.a(X.kt:9)")),
        "{:?}",
        payload.failures[0].frames
    );

    // The payload has to round-trip, so a downstream skill can parse stdout unconditionally, and the empty
    // collections have to be `[]` rather than `null`, or every reader needs a null check.
    let decoded: serde_json::Value = serde_json::from_str(&serde_json::to_string(&payload).expect("encodes")).expect("decodes");
    assert_eq!(decoded["targets"][0]["label"], CORE_LABEL);
    assert_eq!(decoded["flaky"], json!([]));
    assert_eq!(decoded["errors"], json!([]));
    assert_eq!(decoded["shardTimeouts"], json!([]));
    assert_eq!(decoded["shardAdvice"], json!([]));
    // Every key of the published contract, in its published order, so a rename cannot pass unnoticed.
    let mut keys: Vec<&str> = decoded.as_object().expect("an object").keys().map(String::as_str).collect();
    keys.sort_unstable();
    let mut sorted_contract = [
        "status",
        "exitCode",
        "durationMs",
        "cachedTargets",
        "ranTargets",
        "targets",
        "failures",
        "flaky",
        "shardTimeouts",
        "errors",
        "shardAdvice",
        "degraded",
    ];
    sorted_contract.sort_unstable();
    assert_eq!(keys, sorted_contract);
    let wire = serde_json::to_string(&payload).expect("encodes");
    assert!(
        wire.starts_with(r#"{"status":"FAIL","exitCode":3,"durationMs":5000,"cachedTargets":0,"ranTargets":1,"targets":[{"label":"#),
        "{wire}"
    );
    let failure = decoded["failures"][0].as_object().expect("an object");
    for key in ["className", "name", "type", "message", "frames", "framesOmitted"] {
        assert!(failure.contains_key(key), "a failure has no {key:?}");
    }
    assert_eq!(
        serde_json::from_value::<JsonPayload>(decoded).expect("the payload reads back"),
        payload
    );
}

/// The digest goes to the caller and progress goes to stderr, which is what keeps `--json` stdout machine-clean.
#[test]
fn the_invoked_command_line_is_echoed_to_stderr_never_to_stdout() {
    let fake = fake_air_tree();
    fake.put_absolute(BEP_PATH, "");
    run(&["AgentThreadIdentityTest"], &fake);
    let state = fake.state();
    assert!(
        state.stderr.iter().any(|line| line.starts_with("> bazel test ")),
        "{:?}",
        state.stderr
    );
    // The BEP path is a temporary file nobody can act on, and it would make every echo differ.
    assert!(
        !state.stderr.iter().any(|line| line.contains("--build_event_json_file")),
        "{:?}",
        state.stderr
    );
    assert!(state.stdout.is_empty(), "{:?}", state.stdout);
}

#[test]
fn a_bazel_that_cannot_even_start_is_infrastructure() {
    let fake = fake_air_tree();
    fake.put_absolute(BEP_PATH, "");
    spawn_answers(&fake, 127, "bazel.cmd: not found");
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    assert_eq!(outcome.exit_code, exit::INFRA);
    assert!(outcome.text.contains("INFRA"), "{}", outcome.text);
    // INFRA is the one status where bazel's own words are the only evidence there is.
    assert!(
        fake.state().stderr.join("\n").contains("bazel.cmd: not found"),
        "{:?}",
        fake.state().stderr
    );
}

/// Passthrough args land last and win, so this flag used to redirect the events away from the file the wrapper then
/// parsed, reported as INFRA on a run that had in fact passed.
#[test]
fn a_passthrough_bep_path_is_adopted_rather_than_breaking_result_collection() {
    for passthrough in [
        &["--build_event_json_file=/tmp/mine.json"][..],
        &["--build_event_json_file", "/tmp/mine.json"][..],
    ] {
        let fake = fake_air_tree();
        fake.put_absolute(XML_PATH, &suite_xml(&suite("AgentThreadIdentityTest", vec![case("a")])));
        fake.put_absolute(
            "/tmp/mine.json",
            &bep_lines(&[test_result_event(&AttemptSpec {
                xml: XML_PATH,
                ..attempt(CORE_LABEL)
            })]),
        );
        let mut argv = vec!["AgentThreadIdentityTest", "--"];
        argv.extend_from_slice(passthrough);
        let outcome = run(&argv, &fake);
        assert_eq!(outcome.exit_code, exit::GREEN, "{passthrough:?}: {}", outcome.text);
        assert!(outcome.text.contains("PASS  1 test"), "{}", outcome.text);
        // The file is the caller's, so it outlives the run.
        assert!(fake.state().removed.is_empty(), "{passthrough:?}");
    }
}

#[test]
fn the_bep_file_is_deleted_even_when_the_run_blows_up() {
    // No BEP file written at all: the reader sees nothing, and the cleanup must still happen.
    let fake = fake_air_tree();
    spawn_answers(&fake, 1, "boom");
    run(&["AgentThreadIdentityTest"], &fake);
    assert_eq!(fake.state().removed, [BEP_PATH]);

    // And a run that unwinds: the guard runs on the panic's way out.
    struct Exploding(FakeRuntime);
    impl Runtime for Exploding {
        fn repo_root(&self) -> &Path {
            self.0.repo_root()
        }
        fn platform(&self) -> bt_core::runtime::Platform {
            self.0.platform()
        }
        fn read_text_file(&self, path: &Path) -> std::io::Result<String> {
            self.0.read_text_file(path)
        }
        fn write_text_file(&self, path: &Path, text: &str) -> std::io::Result<()> {
            self.0.write_text_file(path, text)
        }
        fn read_lines(&self, _: &Path) -> Box<dyn Iterator<Item = String> + '_> {
            panic!("the BEP reader blew up")
        }
        fn read_dir(&self, path: &Path) -> std::io::Result<Vec<bt_core::runtime::DirEntry>> {
            self.0.read_dir(path)
        }
        fn list_files(&self, dir: &Path) -> std::io::Result<Vec<PathBuf>> {
            self.0.list_files(dir)
        }
        fn revision_text(&self, revision: &str, path: &str) -> std::io::Result<Option<String>> {
            self.0.revision_text(revision, path)
        }
        fn upstream_base(&self) -> std::io::Result<String> {
            self.0.upstream_base()
        }
        fn merge_base(&self, revision: &str) -> std::io::Result<String> {
            self.0.merge_base(revision)
        }
        fn changed_paths(&self, commit: &str, local: Option<&[String]>) -> std::io::Result<Vec<String>> {
            self.0.changed_paths(commit, local)
        }
        fn exists(&self, path: &Path) -> bool {
            self.0.exists(path)
        }
        fn checkout_tree(&self) -> std::io::Result<Option<bt_core::runtime::CheckoutTree>> {
            self.0.checkout_tree()
        }
        fn commit_tree(&self, commit: &str) -> std::io::Result<String> {
            self.0.commit_tree(commit)
        }
        fn git_path(&self, name: &str) -> std::io::Result<PathBuf> {
            self.0.git_path(name)
        }
        fn spawn(&self, command: &[OsString], heartbeat: Option<bt_core::runtime::Heartbeat<'_>>) -> SpawnResult {
            self.0.spawn(command, heartbeat)
        }
        fn spawn_streaming(&self, command: &[OsString]) -> SpawnResult {
            self.0.spawn_streaming(command)
        }
        fn home_dir(&self) -> Option<PathBuf> {
            self.0.home_dir()
        }
        fn accio(&self, args: &[&str]) -> Result<String, Refusal> {
            self.0.accio(args)
        }
        fn temp_file(&self, prefix: &str) -> PathBuf {
            self.0.temp_file(prefix)
        }
        fn remove(&self, path: &Path) -> std::io::Result<()> {
            self.0.remove(path)
        }
        fn copy_file(&self, from: &Path, to: &Path) -> std::io::Result<()> {
            self.0.copy_file(from, to)
        }
        fn create_dir_all(&self, path: &Path) -> std::io::Result<()> {
            self.0.create_dir_all(path)
        }
        fn remove_dir_all(&self, path: &Path) -> std::io::Result<()> {
            self.0.remove_dir_all(path)
        }
        fn now_ms(&self) -> u64 {
            self.0.now_ms()
        }
        fn write(&self, text: &str) {
            self.0.write(text);
        }
        fn write_error(&self, text: &str) {
            self.0.write_error(text);
        }
    }
    let exploding = Exploding(fake_air_tree());
    let unwound = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| execute(["AgentThreadIdentityTest"], &exploding)));
    assert!(unwound.is_err(), "the run was supposed to blow up");
    assert_eq!(exploding.0.state().removed, [BEP_PATH]);
}

/// The FQN of the class of the cases of [`failed_run`].
const FAILED_CLASS: &str = "com.intellij.air.shared.core.AgentThreadIdentityTest";

/// The digest of a run in `fake` whose one test failed under the given class and name. A class without a dot is a
/// module path of libtest, whose wrapper names the suite by the label of the target.
fn failed_run_in(fake: &FakeRuntime, class_name: &str, name: &str) -> String {
    one_attempt(
        fake,
        "FAILED",
        &suite_xml(&suite(
            if class_name.contains('.') { FAILED_CLASS } else { CORE_LABEL },
            vec![CaseSpec {
                class_name: class_name.to_owned(),
                ..failing(name, "E", "boom", "\tat com.intellij.air.X.y(X.kt:1)")
            }],
        )),
    );
    spawn_answers(fake, 3, "");
    run(&["AgentThreadIdentityTest"], fake).text
}

/// The digest of a run in an ultimate checkout whose one test of [`FAILED_CLASS`] failed under the given name.
fn failed_run(name: &str) -> String {
    let fake = fake_air_tree();
    fake.put("community/MODULE.bazel", "");
    failed_run_in(&fake, FAILED_CLASS, name)
}

/// The words of the digest's rerun hint after the wrapper, unquoted. Parsed out of the rendered digest rather than
/// taken from [`rerun_command`], because the defect this covers was in the rendering: bare single quotes around a name
/// that holds an apostrophe.
fn rerun_line(digest: &str) -> Vec<String> {
    let command = digest
        .lines()
        .find_map(|line| line.strip_prefix("rerun  "))
        .unwrap_or_else(|| panic!("no rerun hint in:\n{digest}"));
    let (_, quoted) = command
        .split_once(' ')
        .unwrap_or_else(|| panic!("no words after the wrapper: {command}"));
    shell_words(quoted)
}

/// The words of a command line that quotes each word as [`posix_shell_quote`] does, or holds a bare word.
fn shell_words(line: &str) -> Vec<String> {
    let mut words = Vec::new();
    let mut rest = line;
    while !rest.is_empty() {
        let mut word = String::new();
        while let Some(char) = rest.chars().next()
            && char != ' '
        {
            if let Some(quoted) = rest.strip_prefix('\'') {
                let end = quoted.find('\'').unwrap_or_else(|| panic!("an unclosed quote in {line}"));
                word.push_str(&quoted[..end]);
                rest = &quoted[end + 1..];
            } else if let Some(escaped) = rest.strip_prefix("\\'") {
                word.push('\'');
                rest = escaped;
            } else {
                word.push(char);
                rest = &rest[char.len_utf8()..];
            }
        }
        words.push(word);
        rest = rest.trim_start_matches(' ');
    }
    words
}

#[test]
fn a_rerun_hint_names_the_target_and_the_filter_of_the_first_failure() {
    assert_mentions(
        &failed_run("broken"),
        &[&format!(
            "rerun  ./community/tools/bt.cmd '{CORE_LABEL}' --filter 'com.intellij.air.shared.core.AgentThreadIdentityTest#broken'"
        )],
    );
}

/// Kotlin backticked test names hold apostrophes, which the method pattern admits on purpose. Bare single quotes
/// around one produced a command the shell could not even parse.
#[test]
fn a_rerun_hint_quotes_an_apostrophe_in_the_method_name() {
    assert_mentions(
        &failed_run("the client's token is not logged"),
        &[r"--filter 'com.intellij.air.shared.core.AgentThreadIdentityTest#the client'\''s token is not logged'"],
    );
}

/// A dynamic test reaches test.xml under its display name, which names no method. The class rerun is the one that
/// works, so the filter is the class.
#[test]
fn a_rerun_hint_falls_back_to_the_class_for_a_display_name() {
    for name in ["[1] value=x", "template.[1] value=x", "a/b", "holds; a semicolon"] {
        assert_eq!(rerun_line(&failed_run(name)), [CORE_LABEL, "--filter", FAILED_CLASS], "{name:?}");
    }
}

/// The libtest wrapper writes the module path of a Rust test as its class. The hint names the path, which the
/// selector parser refused when the hint was a selector.
#[test]
fn a_rerun_hint_of_a_libtest_failure_names_the_path_of_the_test() {
    let fake = fake_air_tree();
    for (class_name, want) in [
        ("agent_home::tests", "agent_home::tests::reads_the_home"),
        ("crate", "crate::reads_the_home"),
        ("tests", "tests::reads_the_home"),
    ] {
        assert_eq!(
            rerun_line(&failed_run_in(&fake, class_name, "reads_the_home")),
            [CORE_LABEL, "--filter", want],
            "{class_name}"
        );
    }
}

/// A community checkout runs `./tools/bt.cmd`, and the hint names that path.
#[test]
fn a_rerun_hint_in_a_community_checkout_names_its_own_wrapper() {
    let digest = failed_run_in(&fake_air_tree(), FAILED_CLASS, "broken");
    assert!(
        digest.contains(&format!("rerun  ./tools/bt.cmd '{CORE_LABEL}' --filter ")),
        "{digest}"
    );
}

/// The hint and the command line parser are one grammar, not two. Every hint this tool prints has to be something
/// bt runs as it stands, or the one command a reader copies after a failure refuses at exit 2. The run takes the
/// filter as it is: no note, and no accio call.
#[test]
fn every_rerun_hint_runs_as_it_stands() {
    let names = [
        "broken",
        "the client's token is not logged",
        "a name with spaces",
        "[1] value=x",
        "template.[1] value=x",
        "holds; a semicolon",
        "<init>",
        "a/b",
    ];
    let hints = names
        .iter()
        .map(|name| (FAILED_CLASS, *name))
        .chain([
            ("agent_home::tests", "reads_the_home"),
            ("crate", "reads_the_home"),
            ("tests", "reads_the_home"),
        ])
        .map(|(class_name, name)| (name, rerun_line(&failed_run_in(&fake_air_tree(), class_name, name))));
    for (name, hint) in hints {
        let fake = fake_air_tree();
        let mut argv: Vec<&str> = hint.iter().map(String::as_str).collect();
        argv.push("--dry-run");
        let outcome = execute(argv.clone(), &fake).unwrap_or_else(|failure| panic!("the hint for {name:?} refused: {failure:?}"));
        assert_mentions(&outcome.text, &[&format!("--test_filter={}", hint[2])]);
        assert!(!outcome.text.contains("note "), "{name:?}: {}", outcome.text);
        assert!(fake.spawned().is_empty(), "{name:?}: {:?}", fake.spawned());
    }
}

/// A `#method` run that executes nothing has one known cause, and the digest has to name it: the reader's next
/// command is the class rerun, not a third guess at what went wrong.
#[test]
fn a_method_filtered_run_that_executes_nothing_names_the_method_filter() {
    let fake = fake_air_tree();
    one_attempt(&fake, "FAILED", &suite_xml(&suite("AgentThreadIdentityTest", Vec::new())));
    spawn_answers(&fake, 3, "");
    let outcome = run(&["AgentThreadIdentityTest#no such method"], &fake);
    // Zero executed tests never read as green, whatever the runner did with the filter.
    assert_eq!(outcome.exit_code, exit::NO_TESTS, "{}", outcome.text);
    assert_mentions(&outcome.text, &["the #method filter matched no method"]);
    // The class-level run of the same class keeps the generic cause: nothing narrowed to a method there.
    let class_level = run(&["AgentThreadIdentityTest"], &fake);
    assert!(!class_level.text.contains("#method filter"), "{}", class_level.text);
}

/// A long run reports that it is still running, through the progress sink and never in the answer.
#[test]
fn the_heartbeat_reaches_stderr_as_a_progress_line() {
    let fake = green_run(vec![case("a")]);
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    assert!(
        fake.state().stderr.iter().any(|line| line == "  … still running, 30.0s elapsed"),
        "{:?}",
        fake.state().stderr
    );
    assert!(!outcome.text.contains("still running"), "{}", outcome.text);
}

/// The air tree with a migrated community module of the ultimate root: the module list, its BUILD.bazel and the
/// migrated list.
fn fake_module_tree() -> FakeRuntime {
    let fake = fake_air_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put(
        ".idea/modules.xml",
        r#"<module fileurl="file://$PROJECT_DIR$/community/platform/util/intellij.platform.util.tests.iml" filepath="$PROJECT_DIR$/community/platform/util/intellij.platform.util.tests.iml" />
<module fileurl="file://$PROJECT_DIR$/goland/tests/intellij.goland.tests.iml" filepath="$PROJECT_DIR$/goland/tests/intellij.goland.tests.iml" />
<module fileurl="file://$PROJECT_DIR$/community/platform/build-scripts/tests/intellij.platform.buildScripts.tests.iml" filepath="$PROJECT_DIR$/community/platform/build-scripts/tests/intellij.platform.buildScripts.tests.iml" />"#,
    );
    for (dir, module, target) in [
        ("community/platform/util", "intellij.platform.util.tests", "util-tests_test"),
        ("goland/tests", "intellij.goland.tests", "go-tests_test"),
        (
            "community/platform/build-scripts/tests",
            "intellij.platform.buildScripts.tests",
            "tests_test",
        ),
    ] {
        let main = module.strip_suffix(".tests").unwrap_or(module);
        fake.add_module(bt_core::fake::tests_module_json(dir, main, module, target));
    }
    fake.put("community/build/bazel-migrated-test-modules.txt", "intellij.platform.util.tests\n");
    fake
}

const UTIL_LABEL: &str = "@community//platform/util:util-tests_test";

/// An agent gave `--filter pkg.Class.method`. bt built the target, and then the runner threw on the value. Now the dry
/// run shows the form of the runner and the note, and a value that no form expresses is refused before bazel starts.
#[test]
fn a_filter_takes_the_form_of_the_runner_before_bazel_starts() {
    let fake = fake_module_tree();
    let dry_run = |filter: &str| {
        run(
            &["--module", "intellij.platform.util.tests", "--filter", filter, "--dry-run"],
            &fake,
        )
    };
    let method = dry_run("com.intellij.openapi.util.io.FileUtilLightTest.isAncestor");
    assert_mentions(
        &method.text,
        &[
            "filter  com.intellij.openapi.util.io.FileUtilLightTest#isAncestor",
            "note    --filter com.intellij.openapi.util.io.FileUtilLightTest.isAncestor runs as \
             com.intellij.openapi.util.io.FileUtilLightTest#isAncestor: the runner reads a method after #, not after a dot",
            "--test_filter=com.intellij.openapi.util.io.FileUtilLightTest#isAncestor",
        ],
    );
    let wildcard = dry_run("com.intellij.openapi.util.io.*");
    assert_mentions(
        &wildcard.text,
        &["filter  com.intellij.openapi.util.io", "--test_filter=com.intellij.openapi.util.io"],
    );
    assert!(!wildcard.text.contains("--test_sharding_strategy"), "{}", wildcard.text);
    let regex = refusal(execute(
        [
            "--module",
            "intellij.platform.util.tests",
            "--filter",
            "com.intellij.openapi.util.io.(ATest|BTest)",
        ],
        &fake,
    ));
    assert_eq!(regex.exit, exit::USAGE, "{}", regex.message);
    assert!(regex.message.contains("no wildcard, no regex and no list"), "{}", regex.message);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

#[test]
fn a_module_runs_its_jps_test_with_the_filter() {
    let fake = fake_module_tree();
    let class = run(
        &[
            "--module",
            "intellij.platform.util.tests",
            "--filter",
            "com.intellij.openapi.util.io.FileUtilLightTest",
            "--dry-run",
        ],
        &fake,
    );
    assert_mentions(
        &class.text,
        &[
            &format!("label   {UTIL_LABEL}"),
            "filter  com.intellij.openapi.util.io.FileUtilLightTest",
            "--test_filter=com.intellij.openapi.util.io.FileUtilLightTest",
        ],
    );
    let package = run(
        &[
            "--module",
            "intellij.platform.util.tests",
            "--filter",
            "com.intellij.openapi.util.io",
            "--dry-run",
        ],
        &fake,
    );
    assert_mentions(
        &package.text,
        &["filter  com.intellij.openapi.util.io", "--test_filter=com.intellij.openapi.util.io"],
    );
    assert!(!package.text.contains("JB_TEST_JUNIT5_FILTERS"), "{}", package.text);
    let unfiltered = run(&["--module", "intellij.platform.util.tests", "--dry-run"], &fake);
    assert_mentions(&unfiltered.text, &[&format!("label   {UTIL_LABEL}"), "filter  (none)"]);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

#[test]
fn a_module_outside_the_migrated_list_is_refused_before_bazel_starts() {
    let fake = fake_module_tree();
    let failure = refusal(execute(["--module", "intellij.goland.tests", "--dry-run"], &fake));
    assert_eq!((failure.code.as_ref(), failure.exit), ("module_not_migrated", exit::USAGE));
    assert_mentions(
        &failure.message,
        &[
            "./tests.cmd --module intellij.goland.tests --test <FQN>",
            "./community/tools/bt.cmd //goland/tests:go-tests_test --filter <FQN>",
        ],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// The hint of a refused community module names an `@community//` label, and the hint runs as printed: the parser reads
/// that label as a label, so `--filter` goes with it.
#[test]
fn the_hint_of_a_refused_community_module_runs_with_its_filter() {
    let fake = fake_module_tree();
    let failure = refusal(execute(["--module", "intellij.platform.buildScripts.tests", "--dry-run"], &fake));
    assert_eq!(failure.code.as_ref(), "module_not_migrated");
    let hint = failure
        .message
        .split("./community/tools/bt.cmd ")
        .nth(1)
        .unwrap_or_else(|| panic!("no bt hint in: {}", failure.message));
    let mut argv: Vec<&str> = hint.split_whitespace().collect();
    assert_eq!(argv, ["@community//platform/build-scripts/tests:tests_test", "--filter", "<FQN>"]);
    argv[2] = "org.jetbrains.intellij.build.FooTest";
    argv.push("--dry-run");
    assert_mentions(
        &run(&argv, &fake).text,
        &[
            "label   @community//platform/build-scripts/tests:tests_test",
            "--test_filter=org.jetbrains.intellij.build.FooTest",
        ],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// The next run of a failed target overwrites out/bazel-testlogs, so a red run copies the logs of its failed shards to
/// a run directory of its own, and the digest names it.
#[test]
fn a_red_run_keeps_the_logs_of_its_failed_shard_and_names_the_run_directory() {
    let fake = fake_air_tree();
    one_attempt(
        &fake,
        "FAILED",
        &suite_xml(&suite(
            "AgentThreadIdentityTest",
            vec![failing("a", "E", "boom", "\tat com.intellij.air.X.y(X.kt:1)")],
        )),
    );
    // The log path that the fixture BEP reports for an attempt without its own.
    fake.put_absolute("/exec/testlogs/pkg/target/test.log", "the log of the failed shard");
    spawn_answers(&fake, 3, "");

    let digest = run(&["AgentThreadIdentityTest"], &fake).text;

    let kept = digest
        .lines()
        .find_map(|line| line.strip_prefix("kept   "))
        .unwrap_or_else(|| panic!("no kept line in:\n{digest}"));
    let run_dir = kept.split_whitespace().next().unwrap_or_default();
    assert!(run_dir.starts_with("out/bt-runs/"), "{digest}");
    let copied: Vec<String> = fake.state().files.keys().filter(|path| path.contains(run_dir)).cloned().collect();
    assert_eq!(
        copied,
        [
            format!("/repo/{run_dir}/pkg/target/test.log"),
            format!("/repo/{run_dir}/pkg/target/test.xml")
        ]
    );
}

/// bt takes the FQN of a class selector from the `package` line itself, so the agent gave no filter to correct. The
/// NO TESTS digest must not tell it to fix the form of a filter.
#[test]
fn a_class_selector_that_runs_no_test_gets_no_filter_hint() {
    let fake = fake_air_tree();
    one_attempt(&fake, "FAILED", &suite_xml(&suite("AgentThreadIdentityTest", Vec::new())));
    spawn_answers(&fake, 3, "");
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    assert_eq!(outcome.exit_code, exit::NO_TESTS, "{}", outcome.text);
    assert!(!outcome.text.contains("\nhint "), "{}", outcome.text);
}

/// The note of a nested class goes into the dry run, and a run writes it to the stderr before bazel starts.
#[test]
fn the_note_of_a_nested_class_is_in_the_dry_run_and_on_the_stderr() {
    let fake = fake_air_tree();
    fake.add_class(
        "plugins/air/shared/core/testSrc/AgentIdTest.kt",
        "com.intellij.air.shared.core.AgentIdTest$Parsing",
    );
    let note = "com.intellij.air.shared.core.AgentIdTest$Parsing is a nested class, so the filter is its outer class \
                com.intellij.air.shared.core.AgentIdTest: the runner finds an @Nested class only through its outer class";
    let dry = run(&["Parsing", "--dry-run"], &fake);
    assert_mentions(
        &dry.text,
        &["filter  com.intellij.air.shared.core.AgentIdTest", &format!("note    {note}")],
    );
    spawn_answers(&fake, 0, "");
    run(&["Parsing"], &fake);
    assert!(
        fake.state().stderr.iter().any(|line| *line == format!("note: {note}")),
        "{:?}",
        fake.state().stderr
    );
}

/// `--module` with a `--filter` class that carries a JUnit tag runs the target of the module that includes the tag. A
/// package filter names no class, so it runs the main target.
#[test]
fn a_module_runs_the_class_of_a_tag_in_the_target_that_includes_the_tag() {
    let root = "plugins/air/m";
    let fake = fake_air_tree();
    fake.put(
        ".idea/modules.xml",
        &format!(r#"<module filepath="$PROJECT_DIR$/{root}/intellij.air.m.tests.iml" />"#),
    );
    let tests = bt_core::fake::jps_json("intellij.air.m.tests", root, &[("testSrc", true)], None);
    let target = |name: &str| bt_core::fake::target_json(root, "jps_test", name, None, &["JB_TEST_JUNIT5_FILTERS"], &["m_test_lib"]);
    fake.add_module(bt_core::fake::module_entry_json(
        root,
        Some(&bt_core::fake::jps_json("intellij.air.m", root, &[("src", false)], Some(&tests))),
        &[],
        Some(&[
            target("m_test"),
            target("m-slow_test"),
            bt_core::fake::target_json(root, "jvm_library", "m_test_lib", Some("intellij.air.m.tests"), &[], &[]),
        ]),
    ));
    fake.put(
        &format!("{root}/BUILD.bazel"),
        "jps_test(\n    name = \"m_test\",\n    env = {\"JB_TEST_JUNIT5_FILTERS\": \"exclude-tag=air-slow\"},\n)\n\n\
         jps_test(\n    name = \"m-slow_test\",\n    env = {\"JB_TEST_JUNIT5_FILTERS\": \"include-tag=air-slow\"},\n)\n",
    );
    fake.add_class_source(
        &format!("{root}/testSrc/SweepTest.kt"),
        "com.m.SweepTest",
        "import org.junit.jupiter.api.Tag\n\n@Tag(\"air-slow\")\nclass SweepTest\n",
    );
    let label_of = |filter: &str| {
        run(&["--module", "intellij.air.m.tests", "--filter", filter, "--dry-run"], &fake)
            .text
            .lines()
            .find_map(|line| line.strip_prefix("label   ").map(str::to_owned))
    };
    assert_eq!(label_of("com.m.SweepTest#sweeps").as_deref(), Some("//plugins/air/m:m-slow_test"));
    assert_eq!(label_of("com.m.SweepTest").as_deref(), Some("//plugins/air/m:m-slow_test"));
    assert_eq!(label_of("com.m").as_deref(), Some("//plugins/air/m:m_test"));
}

const AFFECTED_MERGE_BASE: &str = "base0123456789";

/// The `--affected` fixture with `bt.json`, whose change since `master` is `paths`, and whose query answers `graph`.
fn affected_checkout(paths: &[&str], graph: &[String]) -> FakeRuntime {
    let fake = bt_core::fake::affected_tree();
    fake.set_changed("master", AFFECTED_MERGE_BASE, paths);
    bt_core::fake::answer_affected_query(&fake, 0, "", graph);
    fake
}

/// A green run of the one test target of the `--affected` fixture.
fn affected_test_passes(fake: &FakeRuntime) {
    fake.put_absolute(XML_PATH, &suite_xml(&suite("FooterTest", vec![case("a")])));
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[test_result_event(&AttemptSpec {
            status: "PASSED",
            xml: XML_PATH,
            ..attempt(bt_core::fake::AFFECTED_TEST)
        })]),
    );
}

fn query_commands(fake: &FakeRuntime) -> Vec<String> {
    fake.spawned()
        .iter()
        .map(|argv| argv.join(" "))
        .filter(|command| command.contains(" query "))
        .collect()
}

/// The dry run runs the query and no test, and names each target with its reason and the commands of a real run.
#[test]
fn an_affected_dry_run_names_each_target_with_its_reason() {
    let fake = affected_checkout(&[bt_core::fake::AFFECTED_LEAF], &bt_core::fake::affected_graph());
    let outcome = run(&["--lane", "fast", "--affected", "--dry-run"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert_mentions(
        &outcome.text,
        &[
            "affected  --affected selects 3 test target(s) for 1 changed path(s) since base01234567 (the merge base of HEAD and master)",
            "path      plugins/air/frontend/prompt/ui/src/Footer.kt: 2 target(s)",
            "target    //plugins/air/frontend/prompt/ui:air-frontend-prompt-ui-tests_test  plugins/air/frontend/prompt/ui/src/Footer.kt",
            "target    //plugins/air/tests/architecture-gate:air-source-gates_test  reads plugins/air/frontend/prompt/ui/src/Footer.kt from the checkout",
            "target    //plugins/air/tests/scan:air-scan_test  reads the checkout outside the sandbox",
            "query     /bin/sh /repo/bazel.cmd query --keep_going",
            "--skip_incompatible_explicit_targets",
            "--target_pattern_file=/repo/out/bt/affected-targets.txt",
        ],
    );
    assert!(test_commands(&fake).is_empty(), "{:?}", fake.spawned());
    assert_eq!(query_commands(&fake).len(), 1);
    assert_eq!(
        fake.state().files.get("/repo/out/bt/affected-targets.txt").map(String::as_str),
        Some(
            "//plugins/air/frontend/prompt/ui:air-frontend-prompt-ui-tests_test\n\
             //plugins/air/tests/architecture-gate:air-source-gates_test\n\
             //plugins/air/tests/scan:air-scan_test\n"
        )
    );
}

/// The run reads the tree for the check record first, then the change. A green run records the patterns of the lane
/// and the merge base, so the record of a selection reads apart from the record of the whole lane.
#[test]
fn a_green_affected_run_records_the_lane_and_its_merge_base() {
    let fake = affected_checkout(&[bt_core::fake::AFFECTED_LEAF], &bt_core::fake::affected_graph());
    let tree = bt_core::runtime::CheckoutTree {
        head: "head-a".to_owned(),
        tree: "tree-a".to_owned(),
        changed: Vec::new(),
    };
    fake.state().checkout_trees = [tree.clone(), tree].into_iter().collect();
    affected_test_passes(&fake);
    let outcome = run(&["--lane", "fast", "--affected"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    let command = single_test_command(&fake);
    assert!(
        command.contains("--target_pattern_file=/repo/out/bt/affected-targets.txt"),
        "{command}"
    );
    assert!(!command.contains("//plugins/air/..."), "{command}");
    // The fixture graph reaches no library that the lane builds apart, so no build runs.
    assert!(
        !fake.spawned().iter().any(|argv| argv.contains(&"build".to_owned())),
        "{:?}",
        fake.spawned()
    );
    let order = fake.state().order.clone();
    let tree_at = order.iter().position(|step| step == "tree").expect("the tree was read");
    let changed_at = order
        .iter()
        .position(|step| step.starts_with("changed "))
        .expect("the change was read");
    assert!(tree_at < changed_at, "{order:?}");
    let records = fake.state().files.get("/repo/.git/bd-checks.jsonl").cloned().unwrap_or_default();
    assert!(
        records.contains(
            r#""patterns":["//plugins/air/...","@community//tools/bt/...","@community//tools/vm/...","--affected","base0123456789"]"#
        ),
        "{records}"
    );
    assert_mentions(&fake.state().stderr.join("\n"), &["note: --affected selects 3 test target(s)"]);
}

/// A library that the lane builds apart builds when the change reaches it.
#[test]
fn an_affected_run_builds_the_excluded_libraries_that_the_change_reaches() {
    let mut graph = bt_core::fake::affected_graph();
    graph.push(bt_core::fake::query_rule(
        "//plugins/air/frontend/llm:air-frontend-llm-tests_test_lib",
        "jvm_library",
        &[],
        &["//plugins/air/frontend/prompt/ui:ui"],
    ));
    let fake = affected_checkout(&[bt_core::fake::AFFECTED_LEAF], &graph);
    affected_test_passes(&fake);
    run(&["--lane", "fast", "--affected"], &fake);
    let build = fake
        .spawned()
        .iter()
        .map(|argv| argv.join(" "))
        .find(|command| command.contains(" build "))
        .unwrap_or_else(|| panic!("no build ran: {:?}", fake.spawned()));
    assert!(
        build.ends_with(" build //plugins/air/frontend/llm:air-frontend-llm-tests_test_lib"),
        "{build}"
    );
}

/// No target of the lane reads the change: exit 0, no test runs, and no record names the tree.
#[test]
fn an_affected_run_that_reaches_no_target_runs_nothing() {
    let fake = affected_checkout(&["testData/sample.txt"], &[]);
    let outcome = run(&["--lane", "fast", "--affected", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(
        outcome
            .text
            .starts_with("NOTHING AFFECTED  no test target of the lane reads the 1 changed path(s)"),
        "{}",
        outcome.text
    );
    assert_mentions(&outcome.text, &["path      testData/sample.txt: nothing: Bazel ignores testData"]);
    assert!(test_commands(&fake).is_empty(), "{:?}", fake.spawned());
    let payload = outcome.json.expect("a --json run answers a payload");
    assert_eq!(payload.status, RunStatus::Pass);
    assert_eq!(
        payload.affected,
        Some(AffectedPayload {
            base: "master".to_owned(),
            merge_base: AFFECTED_MERGE_BASE.to_owned(),
            changed_paths: 1,
            whole_lane: None,
            selected: Vec::new(),
        })
    );
    assert!(!fake.state().files.contains_key("/repo/.git/bd-checks.jsonl"));
}

/// A file of the Bazel configuration runs the lane as `--lane fast` does, with a note of the reason.
#[test]
fn an_affected_run_of_a_configuration_change_runs_the_whole_lane() {
    let fake = affected_checkout(&["MODULE.bazel"], &[]);
    affected_test_passes(&fake);
    run(&["--lane", "fast", "--affected"], &fake);
    let command = single_test_command(&fake);
    assert!(
        command.contains(" //plugins/air/... @community//tools/bt/... @community//tools/vm/..."),
        "{command}"
    );
    assert!(!command.contains("--target_pattern_file"), "{command}");
    assert!(query_commands(&fake).is_empty(), "{:?}", fake.spawned());
    assert_mentions(
        &fake.state().stderr.join("\n"),
        &[
            "note: --affected runs the whole lane for 1 changed path(s) since base01234567 (the merge base of HEAD and master): MODULE.bazel is a file of the Bazel configuration",
        ],
    );
}

#[test]
fn affected_takes_a_lane_and_no_selector_or_filter() {
    let fake = fake_air_tree();
    for argv in [
        &["--affected"][..],
        &["AgentThreadCliTest", "--affected"],
        &["--lane", "fast", "--affected", "--filter", "com.A"],
        &["--lane", "fast", "--base", "main"],
    ] {
        let refused = refusal(execute(argv, &fake));
        assert_eq!(refused.exit, exit::USAGE, "{argv:?}: {}", refused.message);
    }
}
