//! Tests of a run of the lane targets that a change reaches with --affected.

use super::*;
use pretty_assertions::assert_eq;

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
