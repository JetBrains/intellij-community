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

/// The classes of accio run as `bt <fqn> <fqn>...` does: one command for the targets, and each target takes its own
/// classes, in the test target that the module of each class picks. The dry run names the selection and
/// says that the list is partial.
#[test]
fn a_changed_dry_run_runs_the_classes_of_accio_by_their_targets_and_notes_a_partial_list() {
    let fake = changed_checkout(&["plugins/sample/shared/core/src/Thread.kt"], &two_targets());
    let outcome = run(&["--changed", "--dry-run"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
    assert_eq!(fake.accio_calls()[0], ACCIO_CALL);
    let argv: Vec<&str> = outcome.text.lines().filter(|line| line.starts_with("argv    ")).collect();
    assert_eq!(argv.len(), 1, "{}", outcome.text);
    assert_mentions(
        argv[0],
        &[
            "--test_env=JB_TEST_FILTER_BY_TARGET=//plugins/sample/shared/core:ai-agent-core-tests_test;com.intellij.sample.shared.core.AgentThreadIdentityTest;com.intellij.sample.shared.core.AgentThreadCliTest;//plugins/sample/backend/vcs:sample-backend-vcs-tests_test;com.intellij.sample.backend.vcs.context.AgentPromptChangesTreeContextContributorTest",
        ],
    );
    assert_mentions(
        &outcome.text,
        &[
            "note    --changed runs 3 test class(es) that reach the change since base01234567 (the merge base of HEAD and master)",
            "note    the list of accio is partial, so a test outside it can reach the change too; the gate before a commit is --affected. accio: incomplete: callers 3 calls away were not walked further",
        ],
    );
}

/// A change that no test class reaches runs nothing and is green.
#[test]
fn a_change_that_no_test_class_reaches_runs_nothing() {
    let answer = serde_json::json!({"complete": true, "tests": []}).to_string();
    let fake = changed_checkout(&["plugins/sample/shared/core/src/Thread.kt"], &answer);
    let outcome = run(&["--changed", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
    assert_mentions(
        &outcome.text,
        &[
            "NOTHING CHANGED  no test class reaches the 1 changed path(s) since base01234567 (the merge base of HEAD and master), so no test ran.",
        ],
    );
    let payload = outcome.json.expect("--json answers a payload");
    assert_eq!(payload.status, RunStatus::Pass);
    let changed = payload.changed.expect("the payload names the selection");
    assert_eq!(changed.merge_base, CHANGED_MERGE_BASE);
    assert_eq!(changed.classes, Vec::<String>::new());
    assert_eq!(changed.partial, None);
}

/// accio is not asked about a change without a Kotlin or Java file. The answer names the files that nothing checked.
#[test]
fn a_change_of_other_languages_runs_nothing_and_names_its_files() {
    let fake = fake_sample_tree();
    fake.set_changed("master", CHANGED_MERGE_BASE, &["a.rs", "b.rs", "c.mjs", "d.md"]);
    let outcome = run(&["--changed", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert_eq!(fake.accio_calls(), Vec::<String>::new());
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
    assert_eq!(
        outcome.text,
        "NOTHING CHANGED  no Kotlin or Java file and no Rust file of a crate with tests is among the 4 changed path(s) since base01234567 (the merge base of HEAD and master), so no test ran.\n\
         note   --changed checks only Kotlin and Java files and the Rust files of a crate with tests; pass the label of a test target to check the 4 other changed file(s): a.rs; b.rs; c.mjs; … (+1 more)"
    );
    let changed = outcome.json.expect("--json answers a payload").changed.expect("the selection");
    assert_eq!((changed.merge_base.as_str(), changed.changed_paths), (CHANGED_MERGE_BASE, 4));
}

/// A change that reaches only classes which the run leaves out says so: no test ran, and the answer is not the one of a
/// change that no test reaches.
#[test]
fn a_change_whose_every_class_is_left_out_says_that_no_test_ran() {
    let fake = changed_checkout(&["plugins/sample/shared/core/src/Thread.kt"], &{
        serde_json::json!({
            "complete": true,
            "tests": [
                {"file": "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt", "declaration": "AgentThreadIdentityTest.a"},
                {"file": "plugins/sample/notest/testSrc/OrphanTest.kt", "declaration": "OrphanTest.a"},
            ],
        })
        .to_string()
    });
    let build = build_bazel_text("ai-agent-core-tests_test").replace("  sandbox = True,", "  tags = [\"manual\"],");
    fake.put("plugins/sample/shared/core/BUILD.bazel", &build);
    let outcome = run(&["--changed", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
    assert_mentions(
        &outcome.text,
        &[
            "NOTHING RUN  the run leaves out every test of the 1 changed path(s) since base01234567 (the merge base of HEAD and master): 2 test class(es). So no test ran.",
            &format!(
                "note   --changed leaves out 1 test class(es), slow or manual; pass the label of a target to run it: {CORE_LABEL} (manual, 1 class(es))"
            ),
            "note   --changed cannot run 1 class(es): module intellij.sample.notest.tests of",
        ],
    );
    let changed = outcome.json.expect("a payload").changed.expect("the selection");
    assert_eq!(changed.skipped[0].label, CORE_LABEL);
    assert_eq!(changed.refused[0].fqn, "com.intellij.sample.notest.OrphanTest");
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
        fake.state().stderr.iter().any(|line| line
            == "note: --changed runs 1 test class(es) that reach the change since base01234567 (the merge base of HEAD and master)"),
        "{:?}",
        fake.state().stderr
    );
}

/// The Rust tests run before the classes, in a bazel run of their own: the class list of the other run is an input of
/// each test action, so it would take the Rust tests out of the cache.
#[test]
fn the_rust_tests_of_a_change_run_apart_from_its_classes() {
    let crate_test = "@community//tools/bt/crates/bt-core:bt-core_test";
    for (argv, green) in [(&["--changed", "--dry-run"][..], false), (&["--changed"][..], true)] {
        let fake = bt_core::fake::affected_tree();
        let paths = [
            "community/tools/bt/crates/bt-core/src/lanes.rs",
            "plugins/sample/shared/core/src/Thread.kt",
        ];
        fake.set_changed("master", CHANGED_MERGE_BASE, &paths);
        fake.answer_accio(&ACCIO_CALL.replace("789 ", "789:.kt.java "), Ok(two_targets()));
        bt_core::fake::answer_crate_query(&fake, &[("_rust_test_junit_test", crate_test, &[])]);
        one_attempt(&fake, "PASSED", &suite_xml(&suite("AgentThreadIdentityTest", vec![case("a")])));
        let events = fake.state().files[BEP_PATH].clone();
        fake.put_absolute("/tmp/bt-test-bep-2.json", &events);
        let outcome = run(argv, &fake);
        assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
        let commands: Vec<String> = if green {
            test_commands(&fake)
        } else {
            outcome
                .text
                .lines()
                .filter(|line| line.starts_with("argv "))
                .map(str::to_owned)
                .collect()
        };
        assert_eq!(commands.len(), 2, "{commands:?}");
        assert_mentions(&commands[0], &["--skip_incompatible_explicit_targets", crate_test]);
        assert!(!commands[0].contains("JB_TEST_FILTER"), "{}", commands[0]);
        assert_mentions(&commands[1], &["--test_env=JB_TEST_FILTER_BY_TARGET=", CORE_LABEL]);
        assert!(!commands[1].contains(crate_test), "{}", commands[1]);
        assert_eq!(fake.state().green_snapshot.is_some(), green);
    }
}

/// The labels that do not fit the command line go through a file.
#[test]
fn many_rust_tests_go_through_a_target_pattern_file() {
    let fake = bt_core::fake::affected_tree();
    fake.set_changed("master", CHANGED_MERGE_BASE, &["community/tools/bt/crates/bt-core/src/lanes.rs"]);
    let labels: Vec<String> = (0..2000)
        .map(|index| format!("@community//tools/bt/crates/bt-core:bt-core_{index:04}_{}_test", "x".repeat(40)))
        .collect();
    let rules: Vec<(&str, &str, &[&str])> = labels
        .iter()
        .map(|label| ("_rust_test_junit_test", label.as_str(), &[][..]))
        .collect();
    bt_core::fake::answer_crate_query(&fake, &rules);
    let outcome = run(&["--changed", "--dry-run"], &fake);
    assert_mentions(&outcome.text, &["--target_pattern_file=", "(+1999 more)"]);
    assert!(outcome.text.len() < 2000, "{}", outcome.text.len());
    let file = fake
        .state()
        .files
        .iter()
        .find(|(path, _)| path.ends_with("out/bt/affected-targets.txt"))
        .map(|(_, text)| text.lines().count());
    assert_eq!(file, Some(2000));
}

/// Only a run whose every test passed is the base of the next one. A failed run keeps the earlier base, so its tests run
/// again. A flag for bazel can narrow the tests, and a dry run has none.
#[test]
fn only_a_green_run_is_the_base_of_the_next_one() {
    let answer = serde_json::json!({
        "complete": true,
        "tests": [{"file": "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt", "declaration": "AgentThreadIdentityTest.aThread"}],
    })
    .to_string();
    for (argv, status, exit_code, recorded) in [
        (&["--changed"][..], "PASSED", 0, true),
        (&["--changed"][..], "FAILED", 3, false),
        (&["--changed", "--base", "master"][..], "PASSED", 0, false),
        (&["--changed", "--", "--test_tag_filters=x"][..], "PASSED", 0, false),
        (&["--changed", "--dry-run"][..], "PASSED", 0, false),
    ] {
        let fake = changed_checkout(&["plugins/sample/shared/core/src/Thread.kt"], &answer);
        let case = if status == "PASSED" {
            case("a")
        } else {
            failing("a", "E", "boom", "")
        };
        one_attempt(&fake, status, &suite_xml(&suite("AgentThreadIdentityTest", vec![case])));
        spawn_answers(&fake, exit_code, "");
        run(argv, &fake);
        let green = fake.state().green_snapshot.clone().map(|green| green.commit);
        assert_eq!(green.is_some(), recorded, "{argv:?} {status}");

        if recorded {
            fake.state().changed_paths.insert(SNAPSHOT.to_owned(), Vec::new());
            let again = run(argv, &fake);
            assert_eq!(again.exit_code, exit::GREEN);
            assert_eq!(
                again.text,
                "NOTHING CHANGED  no test class reaches the 0 changed path(s) since the last green --changed run (snapshot0123), so no test ran.\n\
                 note   an earlier green run took the rest of the change; --changed --base master takes all of it"
            );
            single_test_command(&fake);
        }
    }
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
