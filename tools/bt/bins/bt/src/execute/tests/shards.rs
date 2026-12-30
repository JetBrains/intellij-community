//! Tests of the shard count of a run, the shard advice and the class time budget.

use super::*;
use pretty_assertions::assert_eq;

/// A run without a filter names no sharding strategy, so each target runs in the shards of its `shard_count`. The run
/// passes no shard plan, and it has one invocation, also for a lane.
#[test]
fn a_run_without_a_filter_takes_the_shard_count_of_each_target() {
    let lane = dry_run(&["--lane", "fast"]);
    assert_mentions(&lane, &[" -k "]);
    let single = dry_run(&[CORE_LABEL]);
    assert!(!single.contains(" -k "), "{single}");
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
        "com.intellij.sample.shared.core.AgentThreadIdentityTest",
        "com.intellij.sample.shared.core.AgentThreadIdentityTest#one",
    ] {
        let fake = fake_sample_tree();
        run(&[CORE_LABEL, "--filter", filter], &fake);
        let test = single_test_command(&fake);
        assert_mentions(&test, &["--test_sharding_strategy=disabled", &format!("--test_filter={filter}")]);
    }
}

/// A package filter keeps the `shard_count` of the target, because it can select many classes.
#[test]
fn a_package_filter_keeps_the_shard_count_of_the_target() {
    let fake = fake_sample_tree();
    run(&[CORE_LABEL, "--filter", "com.intellij.sample.shared.core"], &fake);
    let test = single_test_command(&fake);
    assert_mentions(&test, &["--test_filter=com.intellij.sample.shared.core"]);
    assert!(!test.contains("--test_sharding_strategy"), "{test}");
}

/// `--unsharded`, `--shards 1`, and a lane that names one shard turn sharding off. A count above one is a usage
/// refusal that names the `shard_count` of the BUILD file, and the run starts nothing.
#[test]
fn only_one_shard_is_an_explicit_shard_count() {
    assert_mentions(
        &dry_run(&["--lane", "fast", "--shards", "1"]),
        &["--test_sharding_strategy=disabled"],
    );
    assert_mentions(&dry_run(&["--lane", "fast", "--unsharded"]), &["--test_sharding_strategy=disabled"]);
    assert_mentions(&dry_run(&[CORE_LABEL, "--shards", "1"]), &["--test_sharding_strategy=disabled"]);
    assert_mentions(&dry_run(&[CORE_LABEL, "--unsharded"]), &["--test_sharding_strategy=disabled"]);
    assert_mentions(&dry_run(&["--lane", "ui"]), &["--test_sharding_strategy=disabled"]);
    for argv in [&["--lane", "fast", "--shards", "3"][..], &[CORE_LABEL, "--shards", "2"][..]] {
        let fake = fake_sample_tree();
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
/// payload with `--advice`, and in CI. bt changes no count and writes no file of its own for it. A run without the
/// flag outside CI shows no advice: the maintainer of a lane acts on it, not the agent in its edit loop.
#[test]
fn a_run_names_the_shard_count_that_the_class_times_want() {
    let fake = fake_sample_tree();
    one_attempt(&fake, "PASSED", HEAVY_TEST_XML);
    let quiet = run(&["--lane", "fast", "--json"], &fake);
    assert!(!quiet.text.contains("shards "), "{}", quiet.text);
    assert_eq!(quiet.json.expect("--json builds a payload").shard_advice, Vec::<ShardAdvice>::new());

    let fake = fake_sample_tree();
    one_attempt(&fake, "PASSED", HEAVY_TEST_XML);
    fake.state().is_ci = true;
    let in_ci = run(&["--lane", "fast"], &fake);
    assert!(in_ci.text.contains("shards "), "{}", in_ci.text);

    let fake = fake_sample_tree();
    one_attempt(&fake, "PASSED", HEAVY_TEST_XML);
    let files_before: Vec<String> = fake.state().files.keys().cloned().collect();
    let outcome = run(&["--lane", "fast", "--json", "--advice"], &fake);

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
        let fake = fake_sample_tree();
        one_attempt(&fake, "TIMEOUT", xml);
        spawn_answers(&fake, 3, "");
        let outcome = run(&[CORE_LABEL, "--advice"], &fake);

        assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
        assert_mentions(&outcome.text, &[&format!("shards {CORE_LABEL} {fix}")]);
    }
}

/// A run with a test filter times only some classes of a target, so it gives no advice. An unsharded run gives each
/// target one shard on purpose, and a strategy of the caller gives each target other shards, so they give none either.
#[test]
fn a_filtered_or_an_unsharded_run_gives_no_shard_advice() {
    for argv in [
        &[CORE_LABEL, "--filter", "com.intellij.sample.shared.core", "--json"][..],
        &[CORE_LABEL, "--shards", "1", "--json"][..],
        &[CORE_LABEL, "--unsharded", "--json"][..],
        &[CORE_LABEL, "--test_output=streamed", "--json"][..],
        &[CORE_LABEL, "--json", "--", "--test_filter=com.A"][..],
        &[CORE_LABEL, "--json", "--", "--test_filter", "com.A"][..],
        &[CORE_LABEL, "--json", "--", "--test_sharding_strategy=disabled"][..],
    ] {
        let fake = fake_sample_tree();
        one_attempt(&fake, "PASSED", HEAVY_TEST_XML);
        let mut argv = argv.to_vec();
        argv.insert(1, "--advice");
        let outcome = run(&argv, &fake);

        assert_eq!(outcome.exit_code, exit::GREEN, "{argv:?}: {}", outcome.text);
        assert!(!outcome.text.contains("shard_count"), "{argv:?}: {}", outcome.text);
        assert_eq!(outcome.json.map(|payload| payload.shard_advice), Some(Vec::new()), "{argv:?}");
    }
    // A passthrough `--test_filter` also disables sharding on the Bazel command line.
    for argv in [
        &[CORE_LABEL, "--", "--test_filter=com.A"][..],
        &[CORE_LABEL, "--", "--test_filter", "com.A"][..],
    ] {
        let fake = fake_sample_tree();
        run(argv, &fake);
        assert_mentions(&single_test_command(&fake), &["--test_sharding_strategy=disabled"]);
    }
}

/// A filtered run times only some classes of a target, so its times judge no budget and give no shard advice.
#[test]
fn only_a_run_of_all_classes_records_the_class_times() {
    let resolution = Resolution {
        labels: vec!["//plugins/sample/...".to_owned()],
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
fn a_full_lane_reports_a_class_over_budget_as_advisory_by_default_and_fails_when_enforced() {
    let violation = "com.sample.NewTest in //plugins/sample/shared/core:ai-agent-core-tests_test: 31.0s > 30s";

    // Without a flag: green exit 0, and no line of the digest; the payload keeps the list.
    let fake = class_time_budget_tree("");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.sample.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );
    let quiet = run(&["--lane", "fast", "--json"], &fake);
    assert_eq!(quiet.exit_code, exit::GREEN, "{}", quiet.text);
    assert!(!quiet.text.contains("class-time budget"), "{}", quiet.text);
    assert_eq!(
        quiet.json.expect("--json builds a payload").class_time_budget_violations,
        [violation]
    );

    // `--advice` (without `--enforce-time-budget`): green exit 0, advisory digest line, populated JSON list.
    let fake = class_time_budget_tree("");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.sample.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );
    let advisory = run(&["--lane", "fast", "--json", "--advice"], &fake);
    assert_eq!(advisory.exit_code, exit::GREEN, "{}", advisory.text);
    assert!(
        advisory.text.contains(&format!("class-time budget (advisory)  {violation}")),
        "{}",
        advisory.text
    );
    let payload = advisory.json.expect("--json builds a payload");
    assert_eq!(payload.status, RunStatus::Pass);
    assert_eq!(payload.class_time_budget_violations, [violation]);

    // Enforced (`--enforce-time-budget`): fails with exit 3 and RunStatus::Fail.
    let fake = class_time_budget_tree("");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.sample.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );
    let enforced = run(&["--lane", "fast", "--enforce-time-budget", "--json"], &fake);
    assert_eq!(enforced.exit_code, exit::TEST_FAILED, "{}", enforced.text);
    assert!(
        enforced.text.contains(&format!("class-time budget  {violation}")),
        "{}",
        enforced.text
    );
    let payload = enforced.json.expect("--json builds a payload");
    assert_eq!(payload.status, RunStatus::Fail);
    assert_eq!(payload.class_time_budget_violations, [violation]);
}

#[test]
fn a_full_lane_allows_a_class_over_the_budget_when_the_baseline_has_a_reason() {
    let fake = class_time_budget_tree("com.sample.NewTest\tThe project fixture is required by this test.\n");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.sample.NewTest" tests="1" time="31.0"/></testsuites>"#,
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
        r#"<testsuites><testsuite name="com.sample.NewTest" tests="1" failures="1" time="1.0"/></testsuites>"#,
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
        r#"<testsuites><testsuite name="com.sample.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );

    let outcome = run(&["--lane", "fast", "--shards", "1", "--enforce-time-budget"], &fake);

    assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
    assert!(outcome.text.contains("class-time budget  com.sample.NewTest"), "{}", outcome.text);
}

#[test]
fn a_filtered_lane_skips_the_class_time_budget_baseline() {
    let fake = class_time_budget_tree("malformed baseline row\n");
    one_attempt(
        &fake,
        "PASSED",
        r#"<testsuites><testsuite name="com.sample.NewTest" tests="1" time="31.0"/></testsuites>"#,
    );

    let outcome = run(&["--lane", "fast", "--", "--test_filter=com.sample.NewTest"], &fake);

    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(!outcome.text.contains("class-time budget"), "{}", outcome.text);
}
