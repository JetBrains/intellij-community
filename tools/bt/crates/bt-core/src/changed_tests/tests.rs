use pretty_assertions::assert_eq;

use super::*;
use crate::fake::{FakeRuntime, SNAPSHOT, affected_tree, answer_crate_query, areas, build_bazel_text, fake_sample_tree};
use crate::modules::MODULE_WITHOUT_TEST_TARGET;
use crate::runtime::Snapshot;

/// An answer of accio: two methods of one class, a class of the same name in two files, and a Rust test.
fn answer(complete: bool) -> String {
    serde_json::json!({
        "base": "base0123456789",
        "quality": "structural",
        "complete": complete,
        "note": "Declaration changes only; incomplete: callers 3 calls away were not walked further",
        "tests": [
            {"file": "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt", "declaration": "AgentThreadIdentityTest.aThread", "framework": "junit5"},
            {"file": "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt", "declaration": "AgentThreadIdentityTest.Nested.anotherThread", "framework": "junit5"},
            {"file": "plugins/sample/backend/vcs/testSrc/context/AgentPromptChangesTreeContextContributorTest.kt", "declaration": "AgentPromptChangesTreeContextContributorTest.a", "framework": "junit5"},
            {"file": "plugins/sample/frontend/prompt/vcs/testSrc/context/AgentPromptChangesTreeContextContributorTest.kt", "declaration": "AgentPromptChangesTreeContextContributorTest.b", "framework": "junit5"},
            {"file": "tools/x/src/a.rs", "declaration": "a_test", "framework": "rust"},
            {"file": "tools/x/src/a.rs", "declaration": "b_test", "framework": "rust"},
        ],
    })
    .to_string()
}

/// A JVM test is one per file and outer class, a test of another framework is no part of the run, and an incomplete
/// answer keeps the note of accio as the reason.
#[test]
fn the_answer_gives_each_jvm_class_once_by_its_file() {
    let parsed = parse_answer(&answer(false)).expect("the answer reads");
    let jvm: Vec<(&str, &str)> = parsed.jvm.iter().map(|test| (test.file.as_str(), test.class.as_str())).collect();
    assert_eq!(
        jvm,
        [
            (
                "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt",
                "AgentThreadIdentityTest"
            ),
            (
                "plugins/sample/backend/vcs/testSrc/context/AgentPromptChangesTreeContextContributorTest.kt",
                "AgentPromptChangesTreeContextContributorTest"
            ),
            (
                "plugins/sample/frontend/prompt/vcs/testSrc/context/AgentPromptChangesTreeContextContributorTest.kt",
                "AgentPromptChangesTreeContextContributorTest"
            ),
        ]
    );
    assert_eq!(
        parsed.partial.as_deref(),
        Some("Declaration changes only; incomplete: callers 3 calls away were not walked further")
    );
    assert_eq!(parse_answer(&answer(true)).expect("the answer reads").partial, None);
    let long = format!("first clause; {}; last clause", "x".repeat(300));
    assert_eq!(short_reason(&long), "first clause…");
    assert_eq!(short_reason(&"y".repeat(300)), format!("{}…", "y".repeat(200)));
    assert_eq!(short_reason("a; b"), "a; b");
    let refused = parse_answer("not json").expect_err("a text that is no answer is refused");
    assert!(refused.message.contains("cannot read"), "{}", refused.message);
}

/// bt asks accio for the tests since the merge base, then for the classes of the names in one call, and takes the
/// FQN of the class of each file: a name that two files declare gives the class of each. The resolution of the FQNs
/// asks accio once for their classes and once for their modules.
#[test]
fn changed_tests_ask_accio_since_the_merge_base_and_name_the_class_of_each_file() {
    let fake: FakeRuntime = fake_sample_tree();
    fake.set_changed("master", "base0123456789", &["plugins/sample/shared/core/src/Thread.kt"]);
    let tests_call = format!("tests --changed --base base0123456789 --limit {TEST_LIMIT} --budget {BUDGET}");
    fake.answer_accio(&tests_call, Ok(answer(false)));
    let inputs = ResolutionInputs::new(&fake, areas());
    let changed = changed_tests(&fake, None, &inputs).expect("the change reads");
    assert_eq!(
        fake.accio_calls()[..2],
        [
            tests_call,
            "symbol AgentThreadIdentityTest AgentPromptChangesTreeContextContributorTest --kind class --limit 200".to_owned()
        ]
    );
    assert_eq!(fake.accio_calls().len(), 4, "{:?}", fake.accio_calls());
    assert_eq!(
        changed.classes,
        [
            "com.intellij.sample.shared.core.AgentThreadIdentityTest",
            "com.intellij.sample.backend.vcs.context.AgentPromptChangesTreeContextContributorTest",
            "com.intellij.sample.frontend.prompt.vcs.context.AgentPromptChangesTreeContextContributorTest",
        ]
    );
    assert_eq!(changed.unresolved, Vec::<String>::new());
    assert_eq!(changed.change.base, "master");
    assert_eq!(
        changed.summary(),
        "--changed runs 3 test class(es) that reach the change since base01234567 (the merge base of HEAD and master)"
    );
}

/// The fixture whose accio names the tests of [`answer`] and the given ones, each as its file and its class.
fn changed_of(fake: &FakeRuntime, tests: &[(&str, &str)]) -> ChangedTests {
    let tests: Vec<serde_json::Value> = tests
        .iter()
        .map(|(file, class)| serde_json::json!({"file": file, "declaration": format!("{class}.a"), "framework": "junit5"}))
        .collect();
    fake.set_changed("master", "base0123456789", &["plugins/sample/shared/core/src/Thread.kt"]);
    fake.answer_accio(
        &format!("tests --changed --base base0123456789 --limit {TEST_LIMIT} --budget {BUDGET}"),
        Ok(serde_json::json!({"complete": true, "tests": tests}).to_string()),
    );
    changed_tests(fake, None, &ResolutionInputs::new(fake, areas())).expect("the change reads")
}

const CORE_TEST: (&str, &str) = (
    "plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt",
    "AgentThreadIdentityTest",
);
const VCS_TEST: (&str, &str) = (
    "plugins/sample/backend/vcs/testSrc/context/AgentPromptChangesTreeContextContributorTest.kt",
    "AgentPromptChangesTreeContextContributorTest",
);

/// The edit loop runs no target with a tag that the fast lane excludes, and no `manual` target. A target with another
/// tag runs.
#[test]
fn a_slow_or_manual_target_is_skipped_and_named() {
    for (tags, excluding) in [
        (r#"["sample-unit", "sample-integration-ui"]"#, Some("sample-integration-ui")),
        (r#"["manual"]"#, Some("manual")),
        (r#"["sample-unit"]"#, None),
    ] {
        let fake = fake_sample_tree();
        let build = build_bazel_text("sample-backend-vcs-tests_test").replace("  sandbox = True,", &format!("  tags = {tags},"));
        fake.put("plugins/sample/backend/vcs/BUILD.bazel", &build);
        let changed = changed_of(&fake, &[CORE_TEST, VCS_TEST]);
        let vcs = "com.intellij.sample.backend.vcs.context.AgentPromptChangesTreeContextContributorTest".to_owned();
        let Some(tag) = excluding else {
            assert_eq!(changed.classes.len(), 2, "{tags}");
            assert_eq!(changed.notes(), Vec::<String>::new());
            continue;
        };
        assert_eq!(
            changed.classes,
            ["com.intellij.sample.shared.core.AgentThreadIdentityTest"],
            "{tags}"
        );
        assert_eq!(
            changed.skipped,
            [SkippedTarget {
                label: "//plugins/sample/backend/vcs:sample-backend-vcs-tests_test".to_owned(),
                tag: tag.to_owned(),
                classes: vec![vcs],
            }]
        );
        assert_eq!(
            changed.notes(),
            [format!(
                "--changed leaves out 1 test class(es), slow or manual; pass the label of a target to run it: //plugins/sample/backend/vcs:sample-backend-vcs-tests_test ({tag}, 1 class(es))"
            )]
        );
    }
}

/// A class that `bt <fqn>` refuses does not stop the run of the others: a class of a module without a test target, and
/// a class outside every test source root.
#[test]
fn a_class_that_bt_cannot_run_is_named_and_the_others_run() {
    let fake = fake_sample_tree();
    let changed = changed_of(
        &fake,
        &[
            ("plugins/sample/notest/testSrc/OrphanTest.kt", "OrphanTest"),
            CORE_TEST,
            ("plugins/sample/shared/api/src/Api.kt", "Api"),
        ],
    );
    assert_eq!(changed.classes, ["com.intellij.sample.shared.core.AgentThreadIdentityTest"]);
    let refused: Vec<&str> = changed.refused.iter().map(|class| class.fqn.as_str()).collect();
    assert_eq!(
        refused,
        ["com.intellij.sample.notest.OrphanTest", "com.intellij.sample.shared.api.Api"]
    );
    assert_eq!(
        changed.notes(),
        [
            "--changed cannot run 2 class(es): module intellij.sample.notest.tests of com.intellij.sample.notest.OrphanTest has no test target in plugins/sample/notest/BUILD.bazel. Run: ./tests.cmd --module intellij.sample.notest.tests --test com.intellij.sample.notest.OrphanTest; No test class named com.intellij.sample.shared.api.Api: accio finds it only outside a test source root: plugins/sample/shared/api/src/Api.kt"
        ]
    );

    // The same class named by the caller is refused, as before.
    let selector = Selector::new(SelectorKind::Fqn, "com.intellij.sample.notest.OrphanTest");
    let refused = resolve_selector(&fake, &selector, &ResolutionInputs::new(&fake, areas())).expect_err("no test target");
    assert_eq!(refused.code, MODULE_WITHOUT_TEST_TARGET);
}

/// A failed call of accio says nothing about one class, so it stops the run.
#[test]
fn a_failed_call_of_accio_stops_the_run() {
    let fake = fake_sample_tree();
    fake.answer_accio(
        "modules --paths plugins/sample/shared/core/testSrc/AgentThreadIdentityTest.kt",
        Err(accio_failed("boom")),
    );
    fake.set_changed("master", "base0123456789", &["a.kt"]);
    fake.answer_accio(
        &format!("tests --changed --base base0123456789 --limit {TEST_LIMIT} --budget {BUDGET}"),
        Ok(serde_json::json!({"complete": true, "tests": [{"file": CORE_TEST.0, "declaration": "AgentThreadIdentityTest.a"}]}).to_string()),
    );
    let refused = changed_tests(&fake, None, &ResolutionInputs::new(&fake, areas())).expect_err("accio failed");
    assert_eq!(refused.exit, exit::INFRA);
}

/// accio names an abstract test class and not its subclasses, and the runner finds no test in it. So its concrete
/// subclasses run, each once, and an abstract class without one is named in a note.
#[test]
fn the_subclasses_of_an_abstract_test_class_take_its_place() {
    let fake = fake_sample_tree();
    let dir = "plugins/sample/shared/core/testSrc";
    let package = "com.intellij.sample.shared.core";
    for (name, text) in [
        ("ContractTest", "internal abstract class ContractTest {"),
        ("LonelyTest", "sealed interface LonelyTest {"),
        ("MiddleTest", "public abstract static class MiddleTest extends ContractTest {"),
    ] {
        fake.add_class(&format!("{dir}/{name}.kt"), &format!("{package}.{name}"));
        fake.put(&format!("{dir}/{name}.kt"), text);
    }
    let hit = |name: &str| serde_json::json!({"file": format!("{dir}/{name}.kt"), "line": 1, "kind": "class", "language": "kotlin", "name": name, "package": package});
    fake.answer_accio(
        &format!("implementations {package}.ContractTest {package}.LonelyTest --limit 200"),
        Ok(serde_json::json!([
            {"complete": true, "total": 3, "hits": [hit("MiddleTest"), hit("AgentThreadCliTest"), hit("AgentThreadIdentityTest")]},
            {"complete": true, "total": 0, "hits": []},
        ])
        .to_string()),
    );
    let contract = format!("{dir}/ContractTest.kt");
    let lonely = format!("{dir}/LonelyTest.kt");
    let changed = changed_of(&fake, &[CORE_TEST, (&contract, "ContractTest"), (&lonely, "LonelyTest")]);
    assert_eq!(
        changed.classes,
        [
            format!("{package}.AgentThreadIdentityTest"),
            format!("{package}.AgentThreadCliTest")
        ]
    );
    assert_eq!(
        changed.notes(),
        [
            "--changed cannot run 1 class(es): com.intellij.sample.shared.core.LonelyTest is abstract, and accio names no subclass that runs its tests"
        ]
    );
}

fn tests_call(base: &str) -> String {
    format!("tests --changed --base {base} --limit {TEST_LIMIT} --budget {BUDGET}")
}

/// An answer of accio for the core test, with more fields.
fn core_answer(fields: &serde_json::Value) -> String {
    let mut answer = serde_json::json!({
        "complete": false,
        "tests": [{"file": CORE_TEST.0, "declaration": "AgentThreadIdentityTest.a"}],
        "changes": [{}],
        "total_changes": 1,
        "total_tests": 1,
        "note": "incomplete: callers 3 calls away were not walked further",
    });
    for (key, value) in fields.as_object().expect("an object") {
        answer[key] = value.clone();
    }
    answer.to_string()
}

fn green_since(parent: &str) -> Snapshot {
    Snapshot {
        commit: "green0123456789".to_owned(),
        parent: parent.to_owned(),
    }
}

/// After a green run, the next run takes only what changed since, and says so. Another merge base, as after a rebase,
/// drops the green run.
#[test]
fn a_green_run_is_the_base_of_the_next_one_until_the_merge_base_moves() {
    let fake = fake_sample_tree();
    fake.set_changed("master", "base0123456789", &["a.kt", "b.kt"]);
    fake.state()
        .changed_paths
        .insert("green0123456789".to_owned(), vec!["b.kt".to_owned()]);
    for base in ["base0123456789", "green0123456789"] {
        fake.answer_accio(&tests_call(base), Ok(core_answer(&serde_json::json!({}))));
    }
    fake.state().green_snapshot = Some(green_since("base0123456789"));
    let changed = changed_tests(&fake, None, &ResolutionInputs::new(&fake, areas())).expect("the change reads");
    assert_eq!(fake.accio_calls()[0], tests_call("green0123456789"));
    assert_eq!(changed.change.paths, ["b.kt"]);
    assert_eq!(
        changed.summary(),
        "--changed runs 1 test class(es) that reach the change since the last green --changed run (green0123456)"
    );
    assert_eq!(
        changed.notes()[0],
        "an earlier green run took the rest of the change; --changed --base master takes all of it"
    );
    assert_eq!(changed.green_candidate(), Some(SNAPSHOT));

    fake.state().green_snapshot = Some(green_since("before-the-rebase"));
    fake.state().accio_calls.clear();
    let changed = changed_tests(&fake, None, &ResolutionInputs::new(&fake, areas())).expect("the change reads");
    assert_eq!(fake.accio_calls()[0], tests_call("base0123456789"));
    assert_eq!(changed.change.paths, ["a.kt", "b.kt"]);
    assert_eq!(changed.green, None);
    assert_eq!(fake.state().snapshot_parents, ["base0123456789", "base0123456789"]);
}

/// A tree that equals the last green one needs no answer of accio.
#[test]
fn a_tree_without_a_change_since_the_green_run_asks_nothing() {
    let fake = fake_sample_tree();
    fake.set_changed("master", "base0123456789", &["a.kt"]);
    fake.state().changed_paths.insert("green0123456789".to_owned(), Vec::new());
    fake.state().green_snapshot = Some(green_since("base0123456789"));
    let changed = changed_tests(&fake, None, &ResolutionInputs::new(&fake, areas())).expect("the change reads");
    assert_eq!(changed.classes, Vec::<String>::new());
    assert_eq!(fake.accio_calls(), Vec::<String>::new());
}

/// A list that the depth of the walk makes partial is the base of the next run. A list that the time or a limit cut
/// short is not, because the next call can name more tests.
#[test]
fn an_answer_that_accio_cut_short_gives_no_green_run() {
    for (fields, want) in [
        (serde_json::json!({}), Some(SNAPSHOT)),
        (serde_json::json!({"total_changes": 2}), None),
        (serde_json::json!({"total_tests": 2}), None),
        (
            serde_json::json!({"note": "incomplete: the budget of the clock ran out before the walk read every caller (from 9 of the changes)"}),
            None,
        ),
    ] {
        let fake = fake_sample_tree();
        fake.set_changed("master", "base0123456789", &["a.kt"]);
        fake.answer_accio(&tests_call("base0123456789"), Ok(core_answer(&fields)));
        let changed = changed_tests(&fake, None, &ResolutionInputs::new(&fake, areas())).expect("the change reads");
        assert_eq!(changed.green_candidate(), want, "{fields}");
    }
}

/// A change of several languages gives accio a base that differs from the work tree only in Kotlin and Java files. The
/// report keeps the real base and every path. It works from the last green run and with `--base` too.
#[test]
fn accio_reads_only_the_kotlin_and_java_files_of_a_change() {
    for (base, green, from) in [
        (None, None, "base0123456789"),
        (None, Some(green_since("base0123456789")), "green0123456789"),
        (Some("master"), Some(green_since("base0123456789")), "base0123456789"),
    ] {
        let fake = fake_sample_tree();
        let paths = ["a.kt", "b.java", "c.rs", "d.mjs"];
        fake.set_changed("master", "base0123456789", &paths);
        fake.state()
            .changed_paths
            .insert("green0123456789".to_owned(), paths.map(str::to_owned).to_vec());
        fake.state().green_snapshot = green;
        let call = tests_call(&format!("{from}:.kt.java"));
        fake.answer_accio(&call, Ok(core_answer(&serde_json::json!({"complete": true}))));
        let changed = changed_tests(&fake, base, &ResolutionInputs::new(&fake, areas())).expect("the change reads");
        assert_eq!(fake.accio_calls()[0], call);
        assert_eq!(changed.classes, ["com.intellij.sample.shared.core.AgentThreadIdentityTest"]);
        assert_eq!(
            (changed.change.merge_base.as_str(), &changed.change.paths[..]),
            ("base0123456789", &paths.map(str::to_owned)[..])
        );
        assert_eq!(changed.unchecked, ["c.rs", "d.mjs"]);
        assert_eq!(
            changed.notes().last().map(String::as_str),
            Some(
                "--changed checks only Kotlin and Java files and the Rust files of a crate with tests; pass the label of a test target to check the 2 other changed file(s): c.rs; d.mjs"
            )
        );
        assert_eq!(changed.green_candidate().is_some(), base.is_none());
    }
}

/// Without the base of its own, accio reads the whole change since the real one.
#[test]
fn a_base_that_git_cannot_write_asks_accio_about_the_whole_change() {
    for snapshot_fails in [false, true] {
        let fake = fake_sample_tree();
        fake.set_changed("master", "base0123456789", &["a.kt", "c.rs"]);
        fake.answer_accio(&tests_call("base0123456789"), Ok(core_answer(&serde_json::json!({}))));
        let error = Some("disk full".to_owned());
        if snapshot_fails {
            fake.state().snapshot_error = error;
        } else {
            fake.state().narrow_base_error = error;
        }
        let changed = changed_tests(&fake, Some("master"), &ResolutionInputs::new(&fake, areas())).expect("the change reads");
        assert_eq!(fake.accio_calls()[0], tests_call("base0123456789"));
        assert_eq!(changed.classes, ["com.intellij.sample.shared.core.AgentThreadIdentityTest"]);
        assert_eq!(changed.unchecked, ["c.rs"]);
    }
}

/// `--base` names the change of the caller, so the green run neither shortens it nor moves. A snapshot that git cannot
/// write leaves the whole change and a note.
#[test]
fn a_base_of_the_caller_and_a_failed_snapshot_take_the_whole_change() {
    let fake = fake_sample_tree();
    fake.set_changed("master", "base0123456789", &["a.kt"]);
    fake.answer_accio(&tests_call("base0123456789"), Ok(core_answer(&serde_json::json!({}))));
    fake.state().green_snapshot = Some(green_since("base0123456789"));
    let changed = changed_tests(&fake, Some("master"), &ResolutionInputs::new(&fake, areas())).expect("the change reads");
    assert_eq!((changed.green.as_deref(), changed.green_candidate()), (None, None));

    fake.state().snapshot_error = Some("disk full".to_owned());
    let changed = changed_tests(&fake, None, &ResolutionInputs::new(&fake, areas())).expect("the change reads");
    assert_eq!((changed.green.as_deref(), changed.green_candidate()), (None, None));
    assert_eq!(changed.change.paths, ["a.kt"]);
    assert_eq!(
        changed.notes()[0],
        "the next --changed run takes the whole change again, because git cannot write the work tree: disk full"
    );
}

const CRATE: &str = "@community//tools/bt/crates/bt-core";

/// A changed Rust file runs each test target of its crate, without accio. A slow or manual target is skipped and named,
/// and the file counts as checked. A Rust file of no crate does not.
#[test]
fn a_changed_rust_file_runs_the_tests_of_its_crate() {
    let fake = affected_tree();
    fake.set_changed(
        "master",
        "base0123456789",
        &["README.md", "community/tools/bt/crates/bt-core/src/lanes.rs", "testData/sample.rs"],
    );
    let label = |name: &str| format!("{CRATE}:{name}");
    answer_crate_query(
        &fake,
        &[
            ("_rust_test_junit_test", &label("bt-core_cli_test"), &["sample-unit"]),
            ("_rust_test_junit_test", &label("bt-core_docker_test"), &["manual"]),
            ("_rust_test_junit_test", &label("bt-core_slow_test"), &["sample-integration-ui"]),
            ("_rust_test_junit_test", &label("bt-core_test"), &[]),
        ],
    );
    let changed = changed_tests(&fake, None, &ResolutionInputs::new(&fake, areas())).expect("the change reads");
    assert_eq!(fake.accio_calls(), Vec::<String>::new());
    assert_eq!(changed.targets, [label("bt-core_cli_test"), label("bt-core_test")]);
    assert_eq!(changed.classes, Vec::<String>::new());
    assert_eq!(changed.unchecked, ["README.md", "testData/sample.rs"]);
    assert_eq!(changed.green_candidate(), Some(SNAPSHOT));
    assert_eq!(
        changed.summary(),
        "--changed runs 2 Rust test target(s) of the changed crates since base01234567 (the merge base of HEAD and master)"
    );
    assert_eq!(
        changed.notes(),
        [
            "--changed checks only Kotlin and Java files and the Rust files of a crate with tests; pass the label of a test target to check the 2 other changed file(s): README.md; testData/sample.rs".to_owned(),
            "--changed does not run the tests of a crate that depends on a changed crate; --affected runs them".to_owned(),
            format!(
                "--changed leaves out 2 Rust test target(s), slow or manual; pass the label of a target to run it: {CRATE}:bt-core_docker_test (manual); {CRATE}:bt-core_slow_test (sample-integration-ui)"
            ),
        ]
    );
}
