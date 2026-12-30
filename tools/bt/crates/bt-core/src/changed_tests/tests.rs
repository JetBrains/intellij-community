use pretty_assertions::assert_eq;

use super::*;
use crate::areas::Areas;
use crate::fake::{FakeRuntime, fake_sample_tree};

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
/// FQN of the class of each file: a name that two files declare gives the class of each.
#[test]
fn changed_tests_ask_accio_since_the_merge_base_and_name_the_class_of_each_file() {
    let fake: FakeRuntime = fake_sample_tree();
    fake.set_changed("master", "base0123456789", &["plugins/sample/shared/core/src/Thread.kt"]);
    let tests_call = format!("tests --changed --base base0123456789 --limit {TEST_LIMIT} --budget {BUDGET}");
    fake.answer_accio(&tests_call, Ok(answer(false)));
    let areas = Areas::default();
    let inputs = ResolutionInputs::new(&fake, &areas);
    let changed = changed_tests(&fake, None, &inputs).expect("the change reads");
    assert_eq!(
        fake.accio_calls(),
        [
            tests_call,
            "symbol AgentThreadIdentityTest AgentPromptChangesTreeContextContributorTest --kind class --limit 200".to_owned()
        ]
    );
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
        "--changed reaches 3 test class(es) since base01234567 (the merge base of HEAD and master), and 1 test file(s) of another framework that it does not run"
    );
}
