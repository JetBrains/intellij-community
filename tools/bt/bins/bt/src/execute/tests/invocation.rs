//! Tests of the help, the dry run, the excluded build and the exits of the Bazel invocation.

use super::*;
use pretty_assertions::assert_eq;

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
