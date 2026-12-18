//! Tests of a run of the lane or pattern targets that a change reaches with --affected.

use super::*;
use pretty_assertions::assert_eq;

const AFFECTED_MERGE_BASE: &str = "base0123456789";

/// The `--affected` fixture with `bt.json`, whose change since `master` is `paths`, and whose query answers `labels`.
fn affected_checkout(paths: &[&str], labels: &[&str]) -> FakeRuntime {
    let fake = bt_core::fake::affected_tree();
    fake.set_changed("master", AFFECTED_MERGE_BASE, paths);
    bt_core::fake::answer_affected_query(&fake, 0, "", labels);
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

fn query_expression(fake: &FakeRuntime) -> String {
    fake.state()
        .files
        .get(bt_core::fake::AFFECTED_QUERY_EXPRESSION)
        .cloned()
        .unwrap_or_else(|| panic!("no query expression was written"))
}

/// The dry run runs the query and no test, and prints changed paths, selected targets, and commands.
#[test]
fn an_affected_dry_run_names_changed_paths_targets_and_query() {
    let fake = affected_checkout(&[bt_core::fake::AFFECTED_LEAF], &bt_core::fake::affected_labels());
    let outcome = run(&["--lane", "fast", "--affected", "--dry-run"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert_mentions(
        &outcome.text,
        &[
            "affected  --affected selects 3 test target(s) for 1 changed path(s) since base01234567 (the merge base of HEAD and master)",
            "path      plugins/sample/frontend/prompt/ui/src/Footer.kt",
            "target    //plugins/sample/frontend/prompt/ui:sample-frontend-prompt-ui-tests_test",
            "target    //plugins/sample/tests/architecture-gate:sample-source-gates_test",
            "target    //plugins/sample/tests/scan:sample-scan_test",
            "query     /bin/sh /repo/bazel.cmd query --keep_going --noshow_progress --curses=no --color=no --output=label",
            "--skip_incompatible_explicit_targets",
            "--target_pattern_file=/repo/out/bt/affected-targets.txt",
        ],
    );
    assert!(test_commands(&fake).is_empty(), "{:?}", fake.spawned());
    assert_eq!(query_commands(&fake).len(), 1);
    assert_eq!(
        fake.state().files.get("/repo/out/bt/affected-targets.txt").map(String::as_str),
        Some(
            "//plugins/sample/frontend/prompt/ui:sample-frontend-prompt-ui-tests_test\n\
             //plugins/sample/tests/architecture-gate:sample-source-gates_test\n\
             //plugins/sample/tests/scan:sample-scan_test\n"
        )
    );
}

/// A green run of `--affected` runs the targets of the selection from a target file, never the patterns of the lane.
#[test]
fn a_green_affected_run_runs_the_selected_targets() {
    let fake = affected_checkout(&[bt_core::fake::AFFECTED_LEAF], &bt_core::fake::affected_labels());
    affected_test_passes(&fake);
    let outcome = run(&["--lane", "fast", "--affected"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    let command = single_test_command(&fake);
    assert!(
        command.contains("--target_pattern_file=/repo/out/bt/affected-targets.txt"),
        "{command}"
    );
    assert!(!command.contains("//plugins/sample/..."), "{command}");
    assert_mentions(&fake.state().stderr.join("\n"), &["note: --affected selects 3 test target(s)"]);
}

/// `--affected` works with arbitrary patterns and directories without `--lane`, applying wildcard guards as tag
/// exclusions in the query and running the selected labels via `--target_pattern_file`.
#[test]
fn affected_works_with_arbitrary_patterns_and_directories() {
    let fake = affected_checkout(&[bt_core::fake::AFFECTED_LEAF], &[bt_core::fake::AFFECTED_TEST]);
    affected_test_passes(&fake);
    let outcome = run(
        &["plugins/sample/frontend/prompt/ui", "//community/tools/bt/...", "--affected"],
        &fake,
    );
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    let expression = query_expression(&fake);
    assert!(
        expression.contains("(//plugins/sample/frontend/prompt/ui/... + @community//tools/bt/...)"),
        "{expression}"
    );
    // Wildcard guards exclude broad-run integration tags in the native query.
    assert!(expression.contains("sample-integration-ui"), "{expression}");
    assert!(expression.contains("rdeps("), "{expression}");
    let command = single_test_command(&fake);
    assert!(
        command.contains("--target_pattern_file=/repo/out/bt/affected-targets.txt"),
        "{command}"
    );
    assert!(command.contains("--skip_incompatible_explicit_targets"), "{command}");
    assert_eq!(
        fake.state().files.get("/repo/out/bt/affected-targets.txt").map(String::as_str),
        Some("//plugins/sample/frontend/prompt/ui:sample-frontend-prompt-ui-tests_test\n")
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
    assert_mentions(&outcome.text, &["path      testData/sample.txt"]);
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

    // Same for arbitrary patterns without --lane.
    let fake = affected_checkout(&["testData/sample.txt"], &[]);
    let pattern_outcome = run(&["//plugins/sample/frontend/...", "--affected"], &fake);
    assert_eq!(pattern_outcome.exit_code, exit::GREEN, "{}", pattern_outcome.text);
    assert!(
        pattern_outcome
            .text
            .starts_with("NOTHING AFFECTED  no requested test target reads the 1 changed path(s)"),
        "{}",
        pattern_outcome.text
    );
    assert!(test_commands(&fake).is_empty(), "{:?}", fake.spawned());
}

/// A file of the Bazel configuration runs the lane as `--lane fast` does, with a note of the reason.
#[test]
fn an_affected_run_of_a_configuration_change_runs_the_whole_lane() {
    let fake = affected_checkout(&["MODULE.bazel"], &[]);
    affected_test_passes(&fake);
    run(&["--lane", "fast", "--affected"], &fake);
    let command = single_test_command(&fake);
    assert!(command.contains(" //plugins/sample/... @community//tools/bt/..."), "{command}");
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
fn affected_rejects_invalid_selector_and_filter_combinations() {
    let fake = fake_sample_tree();
    for argv in [
        &["--affected"][..],
        &["AgentThreadCliTest", "--affected"],
        &["com.intellij.sample.AgentThreadCliTest", "--affected"],
        &["--module", "intellij.sample.frontend.prompt.ui.tests", "--affected"],
        &["--lane", "fast", "--affected", "--filter", "com.A"],
        &["//plugins/sample/...", "--affected", "--filter", "com.A"],
        &["//plugins/sample/...", "--affected", "--", "--test_filter=com.A"],
        &["--lane", "fast", "--base", "main"],
    ] {
        let refused = refusal(execute(argv, &fake));
        assert_eq!(refused.exit, exit::USAGE, "{argv:?}: {}", refused.message);
    }
}
