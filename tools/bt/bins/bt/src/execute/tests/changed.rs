//! Tests of a run of the test classes that a change reaches with --changed, by accio.

use super::*;
use pretty_assertions::assert_eq;

const CHANGED_MERGE_BASE: &str = "base0123456789";

/// The accio call of `--changed` against the fixture merge base.
const ACCIO_CALL: &str = "tests --changed --base base0123456789 --limit 2000 --budget 120";

/// The fixture tree whose change since `master` is `paths`, and whose accio lists the tests of `answer`.
fn changed_checkout(paths: &[&str], answer: &str) -> FakeRuntime {
    let fake = fake_sample_tree();
    fake.set_changed("master", CHANGED_MERGE_BASE, paths);
    fake.answer_accio(ACCIO_CALL, Ok(answer.to_owned()));
    fake
}

/// An answer of accio with the classes of two test targets.
fn two_targets() -> String {
    serde_json::json!({
        "complete": false,
        "note": "incomplete: callers 3 calls away were not walked further",
        "tests": [
            {"file": "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt", "declaration": "AgentThreadIdentityTest.aThread", "framework": "junit5"},
            {"file": "plugins/sample/shared/core/testSrc/AgentThreadCliTest.kt", "declaration": "AgentThreadCliTest.aCli", "framework": "junit5"},
            {"file": "plugins/sample/backend/vcs/testSrc/context/AgentPromptChangesTreeContextContributorTest.kt", "declaration": "AgentPromptChangesTreeContextContributorTest.a", "framework": "junit5"},
        ],
    })
    .to_string()
}

/// The classes of accio run as `bt <fqn> <fqn>...` does: the classes of one target in one JVM, each target in a
/// command of its own, in the test target that the module of each class picks. The dry run names the selection and
/// says that the list is partial.
#[test]
fn a_changed_dry_run_runs_the_classes_of_accio_by_their_targets_and_notes_a_partial_list() {
    let fake = changed_checkout(&["plugins/sample/shared/core/src/Thread.kt"], &two_targets());
    let outcome = run(&["--changed", "--dry-run"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
    assert_eq!(fake.accio_calls()[0], ACCIO_CALL);
    let argv: Vec<&str> = outcome.text.lines().filter(|line| line.starts_with("argv    ")).collect();
    assert_eq!(argv.len(), 2, "{}", outcome.text);
    assert!(
        argv[0].contains(
            "--test_env=JB_TEST_FILTER=com.intellij.sample.shared.core.AgentThreadIdentityTest;com.intellij.sample.shared.core.AgentThreadCliTest"
        ) && argv[0].contains(CORE_LABEL),
        "{}",
        argv[0]
    );
    assert!(
        argv[1].contains("--test_filter=com.intellij.sample.backend.vcs.context.AgentPromptChangesTreeContextContributorTest"),
        "{}",
        argv[1]
    );
    assert_mentions(
        &outcome.text,
        &[
            "note    --changed reaches 3 test class(es) since base01234567 (the merge base of HEAD and master)",
            "note    the list of accio is partial, so a test outside it can reach the change too; the gate before a commit is --affected. accio: incomplete: callers 3 calls away were not walked further",
        ],
    );
}

/// A change that no test class reaches runs nothing and is green. A test of another framework is named, not run.
#[test]
fn a_change_that_no_test_class_reaches_runs_nothing() {
    let answer = serde_json::json!({
        "complete": true,
        "tests": [{"file": "tools/x/src/a.rs", "declaration": "a_test", "framework": "rust"}],
    })
    .to_string();
    let fake = changed_checkout(&["tools/x/src/lib.rs"], &answer);
    let outcome = run(&["--changed", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
    assert_mentions(
        &outcome.text,
        &[
            "NOTHING CHANGED  no test class reaches the 1 changed path(s) since base01234567 (master), so no test ran.",
            "note   1 test file(s) of another framework reach the change, which --changed does not run: tools/x/src/a.rs",
        ],
    );
    let payload = outcome.json.expect("--json answers a payload");
    assert_eq!(payload.status, RunStatus::Pass);
    let changed = payload.changed.expect("the payload names the selection");
    assert_eq!(changed.merge_base, CHANGED_MERGE_BASE);
    assert_eq!(changed.classes, Vec::<String>::new());
    assert_eq!(changed.partial, None);
}

/// A real run of `--changed` is a run of its classes: the digest of the classes, and the payload names the selection.
#[test]
fn a_changed_run_answers_the_digest_of_its_classes_and_names_them_in_the_payload() {
    let answer = serde_json::json!({
        "complete": true,
        "tests": [{"file": "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt", "declaration": "AgentThreadIdentityTest.aThread", "framework": "junit5"}],
    })
    .to_string();
    let fake = changed_checkout(&["plugins/sample/shared/core/src/Thread.kt"], &answer);
    one_attempt(
        &fake,
        "PASSED",
        &suite_xml(&suite("AgentThreadIdentityTest", vec![case("a"), case("b")])),
    );
    let outcome = run(&["--changed", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(
        outcome.text.starts_with(&format!("PASS  2 tests  5.0s  {CORE_LABEL}")),
        "{}",
        outcome.text
    );
    let command = single_test_command(&fake);
    assert_mentions(
        &command,
        &["--test_filter=com.intellij.sample.shared.core.AgentThreadIdentityTest", CORE_LABEL],
    );
    let changed = outcome.json.expect("a payload").changed.expect("the selection");
    assert_eq!(changed.classes, ["com.intellij.sample.shared.core.AgentThreadIdentityTest"]);
    assert!(
        fake.state()
            .stderr
            .iter()
            .any(|line| line == "note: --changed reaches 1 test class(es) since base01234567 (the merge base of HEAD and master)"),
        "{:?}",
        fake.state().stderr
    );
}

/// `--changed` stands alone: a selector, a lane, a module, a filter or `--affected` beside it is refused, and `--base`
/// needs one of the two change flags.
#[test]
fn changed_rejects_a_selector_a_lane_and_the_other_change_flags() {
    for argv in [
        &["--changed", "AgentThreadIdentityTest"][..],
        &["--changed", "--lane", "fast"][..],
        &["--changed", "--module", "intellij.sample.shared.core.tests"][..],
        &["--changed", "--affected"][..],
        &["--changed", "--filter", "a.B"][..],
        &["AgentThreadIdentityTest", "--base", "HEAD~1"][..],
    ] {
        let fake = fake_sample_tree();
        let refused = refusal(execute(argv, &fake));
        assert_eq!(refused.exit, exit::USAGE, "{argv:?}: {}", refused.message);
    }
}
