use pretty_assertions::assert_eq;

use super::*;
use crate::fake::{FakeRuntime, areas, build_bazel_text, fake_sample_tree};
use crate::modules::MODULE_WITHOUT_TEST_TARGET;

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

/// A JVM test is one per file and outer class, a test of another framework is its file, and an incomplete answer
/// keeps the note of accio as the reason.
#[test]
fn the_answer_gives_each_jvm_class_once_by_its_file_and_the_other_tests_by_their_files() {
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
    assert_eq!(parsed.other, ["tools/x/src/a.rs"]);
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
        "--changed runs 3 test class(es) that reach the change since base01234567 (the merge base of HEAD and master), and 1 test file(s) of another framework that it does not run"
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
                "--changed leaves out 1 class(es) of slow or manual targets; pass the label of one to run it: //plugins/sample/backend/vcs:sample-backend-vcs-tests_test ({tag}, 1 class(es))"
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
    fake.set_changed("master", "base0123456789", &[]);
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
