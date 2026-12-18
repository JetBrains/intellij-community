//! Tests of the change of a filter into the form of the runner before the build.

use super::*;
use pretty_assertions::assert_eq;

fn filter_of(fake: &FakeRuntime, raw: &str) -> Result<FilterForm, Refusal> {
    canonical_filter(raw, &ResolutionInputs::new(fake, areas()))
}

fn changed(value: &str, note: &str) -> FilterForm {
    FilterForm {
        value: value.to_owned(),
        note: Some(note.to_owned()),
    }
}

/// An agent gave `pkg.Class.method`. bt built the target for 1 min 27 s, and then the runner threw on the value.
#[test]
fn a_filter_with_a_clear_meaning_takes_the_form_of_the_runner_before_the_build() {
    let fake = fake_sample_tree();
    let identity = "com.intellij.sample.shared.core.AgentThreadIdentityTest#builds";
    for (raw, expected) in [
        (
            "a.b.FooTest.testBar",
            changed(
                "a.b.FooTest#testBar",
                "--filter a.b.FooTest.testBar runs as a.b.FooTest#testBar: the runner reads a method after #, not after a dot",
            ),
        ),
        (
            "AgentThreadIdentityTest#builds",
            changed(
                identity,
                &format!(
                    "--filter AgentThreadIdentityTest#builds runs as {identity}: the runner loads the class of a \
                     Class#method by its FQN"
                ),
            ),
        ),
        (
            "AgentThreadIdentityTest.builds",
            changed(
                identity,
                &format!("--filter AgentThreadIdentityTest.builds runs as {identity}: the runner reads a method after #, not after a dot"),
            ),
        ),
        (
            "a.b.Outer.Inner#test",
            changed(
                "a.b.Outer$Inner#test",
                "--filter a.b.Outer.Inner#test runs as a.b.Outer$Inner#test: the runner names a nested class with $ after its \
                 outer class",
            ),
        ),
        (
            "a.b.Outer.Inner.test",
            changed(
                "a.b.Outer$Inner#test",
                "--filter a.b.Outer.Inner.test runs as a.b.Outer$Inner#test: the runner names a nested class with $ after its \
                 outer class",
            ),
        ),
        (
            "a.b.Outer.Inner",
            changed(
                "a.b.Outer",
                "--filter a.b.Outer.Inner runs as a.b.Outer: the runner finds an @Nested class only through its outer class",
            ),
        ),
        (
            "a.b.Outer$Inner",
            changed(
                "a.b.Outer",
                "--filter a.b.Outer$Inner runs as a.b.Outer: the runner finds an @Nested class only through its outer class",
            ),
        ),
        (
            "com.intellij.sample.worktree.*",
            changed(
                "com.intellij.sample.worktree",
                "--filter com.intellij.sample.worktree.* runs as com.intellij.sample.worktree: --filter takes no wildcard, and a \
                 package runs every class of it",
            ),
        ),
    ] {
        assert_eq!(
            filter_of(&fake, raw).unwrap_or_else(|failure| panic!("{raw} refused: {failure}")),
            expected,
            "{raw}"
        );
    }
    // Each call of the test has its own memo, and only a simple name with a method asks accio.
    assert_eq!(
        fake.accio_calls(),
        [symbol_call("AgentThreadIdentityTest"), symbol_call("AgentThreadIdentityTest")]
    );
}

#[test]
fn a_filter_in_the_form_of_the_runner_stays_and_asks_no_accio() {
    let fake = fake_sample_tree();
    for raw in [
        "a.b.FooTest",
        "a.b.FooTest#testBar",
        "a.b.Outer$Inner#test",
        "a.b",
        "FooTest",
        "a.IDEA_355419.FooTest",
        "a.b.FooTest#a test name",
        // A libtest path, trailing module prefix, or single-segment snake_case substring.
        "agent_home::tests::reads_the_home",
        "agent_home::tests",
        "crate::reads_the_home",
        "local_ahp_tests::",
        "agent_home::",
        "a::b::",
        "contract",
        "diagram_engine_",
    ] {
        assert_eq!(
            filter_of(&fake, raw).unwrap_or_else(|failure| panic!("{raw} refused: {failure}")),
            FilterForm {
                value: raw.to_owned(),
                note: None
            },
            "{raw}"
        );
    }
    assert_eq!(fake.accio_calls(), Vec::<String>::new());
}

#[test]
fn a_filter_that_no_form_can_express_is_refused_before_the_build() {
    let fake = fake_sample_tree();
    for raw in [
        "com.intellij.sample.(ATest|BTest)",
        "a.ATest,a.BTest",
        "a.*Test",
        "a.b.FooTest#",
        "*Test",
        "::reads_the_home",
        "agent_home::::tests",
        "agent_home:tests",
        "agent_home::tests::*",
    ] {
        let failure = refusal(filter_of(&fake, raw));
        assert_eq!(failure.exit, exit::USAGE, "{raw}");
        assert!(
            failure.message.contains("no wildcard, no regex and no list"),
            "{raw}: {}",
            failure.message
        );
    }
}

#[test]
fn a_simple_name_of_two_classes_is_refused_and_of_no_class_runs_as_given() {
    let fake = fake_sample_tree();
    let failure = refusal(filter_of(&fake, "AgentPromptChangesTreeContextContributorTest#test"));
    assert_eq!(failure.exit, exit::USAGE);
    assert!(
        failure
            .message
            .starts_with("2 classes named AgentPromptChangesTreeContextContributorTest; pass the FQN in --filter"),
        "{}",
        failure.message
    );
    assert_eq!(
        filter_of(&fake, "NoSuchTest#test").expect("runs as given"),
        changed(
            "NoSuchTest#test",
            "--filter NoSuchTest#test: accio gave no class, so the runner gets the simple name and can find no test"
        )
    );
}

#[test]
fn a_method_after_a_dot_is_the_method_of_the_class() {
    assert_eq!(
        classify("FooTest.testBar"),
        Selector {
            kind: SelectorKind::SimpleName,
            name: "FooTest".to_owned(),
            method: Some("testBar".to_owned()),
        }
    );
    assert_eq!(
        classify("a.b.FooTest.testBar"),
        Selector {
            kind: SelectorKind::Fqn,
            name: "a.b.FooTest".to_owned(),
            method: Some("testBar".to_owned()),
        }
    );
}

#[test]
fn libtest_prefixes_and_snake_case_filters_route_to_filter_and_give_libtest_hint() {
    for raw in [
        "local_ahp_tests::",
        "a::b::",
        "contract",
        "diagram_engine_",
        "agent_home::tests::reads",
    ] {
        assert!(is_libtest_path(raw), "{raw}");
        assert_eq!(as_filter_or_package(Some(raw)), (Some(raw.to_owned()), None), "{raw}");
        assert_eq!(filter_class(raw), None, "{raw}");
        assert!(
            no_tests_hint(Some(raw)).is_some_and(|hint| hint.starts_with("a libtest filter")),
            "{raw}: {:?}",
            no_tests_hint(Some(raw))
        );
    }
    // A dotted lowercase value remains a Java package, not a libtest filter.
    assert!(!is_libtest_path("com.intellij.sample.threads"));
    assert_eq!(
        as_filter_or_package(Some("com.intellij.sample.threads")),
        (None, Some("com.intellij.sample.threads".to_owned()))
    );
    // A capitalized single segment stays a JVM class prefix, not a libtest filter.
    assert!(!is_libtest_path("FooTest"));
}
