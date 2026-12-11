//! Tests of the kind of a selector, its method part, and the hints and names that a selector gives.

use super::*;
use pretty_assertions::assert_eq;

#[test]
fn classify_selector_reads_each_kind() {
    for (raw, kind) in [
        ("//plugins/air/shared/core:ai-agent-core-tests_test", SelectorKind::Label),
        ("//plugins/air/...", SelectorKind::Pattern),
        ("//plugins/air/shared/*:all", SelectorKind::Pattern),
        // A label of another repository, as the hint of a module outside the migrated list prints it.
        ("@community//platform/build-scripts/tests:tests_test", SelectorKind::Label),
        ("@@community//tools/bt:bt-core_test", SelectorKind::Label),
        ("@//plugins/air/shared/core:ai-agent-core-tests_test", SelectorKind::Label),
        ("@community//platform/...", SelectorKind::Pattern),
        ("AgentThreadCliTest", SelectorKind::SimpleName),
        ("com.intellij.air.threads.AgentThreadCliTest", SelectorKind::Fqn),
        ("plugins/air/backend/vcs", SelectorKind::Dir),
        ("plugins/air/backend/vcs/...", SelectorKind::Dir),
        ("/abs/path/plugins/air", SelectorKind::Dir),
        // What a Windows shell completes a path to. No other kind of selector holds a backslash.
        (r"plugins\air\backend\vcs", SelectorKind::Dir),
        (r"C:\repo\plugins\air", SelectorKind::Dir),
    ] {
        assert_eq!(classify(raw).kind, kind, "{raw}");
    }
}

#[test]
fn a_method_is_split_off_a_simple_name() {
    let selector = classify("AgentThreadIdentityTest#buildsAndParsesValidIdentity");
    assert_eq!(
        selector,
        Selector {
            kind: SelectorKind::SimpleName,
            name: "AgentThreadIdentityTest".to_owned(),
            method: Some("buildsAndParsesValidIdentity".to_owned()),
        }
    );
    // Kotlin backticked test names carry spaces, and a selector has to be able to name one.
    assert_eq!(
        classify("FooTest#resolves cwd from worktree").method.as_deref(),
        Some("resolves cwd from worktree")
    );
}

#[test]
fn selector_method_split_preserves_names_and_label_precedence() {
    for (raw, kind, name, method) in [
        (
            "FooTest#keeps [a,b] (value)",
            SelectorKind::SimpleName,
            "FooTest",
            Some("keeps [a,b] (value)"),
        ),
        ("a.b.FooTest#checks_value", SelectorKind::Fqn, "a.b.FooTest", Some("checks_value")),
        ("FooTest", SelectorKind::SimpleName, "FooTest", None),
        ("//pkg:target#method", SelectorKind::Label, "//pkg:target#method", None),
        ("//pkg/*#method", SelectorKind::Pattern, "//pkg/*#method", None),
    ] {
        let selector = classify(raw);
        assert_eq!(
            (selector.kind, selector.name.as_str(), selector.method.as_deref()),
            (kind, name, method),
            "{raw}"
        );
    }
}

#[test]
fn selector_method_split_rejects_empty_and_repeated_separators() {
    for raw in [
        "FooTest#",
        "FooTest##method",
        "FooTest#method#other",
        "#method",
        "a.b#method",
        r"a\b#method",
    ] {
        assert_eq!(refusal(Selector::classify(raw)).exit, exit::USAGE, "{raw}");
    }
}

#[test]
fn a_selector_that_cannot_carry_a_method_refuses_one() {
    let failure = refusal(Selector::classify("plugins/air/backend/vcs#foo"));
    assert!(failure.message.contains("cannot carry a #method"), "{}", failure.message);
}

/// A package and a JPS module name are both dotted lower-case words. bt takes neither as a selector, and the refusal
/// gives the two forms that run them.
#[test]
fn a_package_or_a_module_name_is_refused_with_the_module_hints() {
    for raw in [
        "com.intellij.air.shared.core",
        "intellij.air.plugin.tests",
        "util",
        "com.intellij.air.threads#foo",
    ] {
        let failure = refusal(Selector::classify(raw));
        assert_eq!(failure.exit, exit::USAGE, "{raw}");
        let head = raw.split('#').next().unwrap_or(raw);
        assert_eq!(
            failure.message,
            format!(
                "Cannot interpret selector: {raw}\nbt takes no package selector. For a JPS module, pass --module {head}. \
                 For a package, pass --module <module> --filter {head}"
            ),
            "{raw}"
        );
    }
}

#[test]
fn an_uninterpretable_selector_is_a_usage_refusal() {
    assert_eq!(refusal("not a selector".parse::<Selector>()).exit, exit::USAGE);
}

#[test]
fn as_filter_or_package_routes_by_what_the_field_can_express() {
    let class = "com.intellij.air.threads.AgentThreadCliTest";
    assert_eq!(as_filter_or_package(Some(class)), (Some(class.to_owned()), None));
    let method = "com.intellij.air.threads.AgentThreadCliTest#resolvesCwd";
    assert_eq!(as_filter_or_package(Some(method)), (Some(method.to_owned()), None));
    // An all-lowercase dotted value cannot be a class, and `--test_filter` would match nothing, which reads as "the
    // filter matched no test class" rather than as a package run.
    let package = "com.intellij.air.threads";
    assert_eq!(as_filter_or_package(Some(package)), (None, Some(package.to_owned())));
    assert_eq!(as_filter_or_package(None), (None, None));
}

/// The BEP names a repository by its canonical name, and the rerun hint names the label as a caller types it.
#[test]
fn an_apparent_label_drops_the_canonical_spelling_of_its_repository() {
    for (label, want) in [
        ("@@community+//tools/bt:bt_test", "@community//tools/bt:bt_test"),
        ("@@community//tools/bt:bt_test", "@community//tools/bt:bt_test"),
        ("@@//plugins/air/x:x_test", "//plugins/air/x:x_test"),
        ("//plugins/air/x:x_test", "//plugins/air/x:x_test"),
        ("@community//tools/bt:bt_test", "@community//tools/bt:bt_test"),
        // A repository of a module extension has no apparent name here.
        ("@@rules_x++ext+repo//p:t", "@@rules_x++ext+repo//p:t"),
    ] {
        assert_eq!(apparent_label(label), want, "{label}");
    }
}

fn hint_of(filter: &str) -> String {
    no_tests_hint(Some(filter)).unwrap_or_else(|| panic!("no hint for {filter}"))
}

/// A NO TESTS run with a filter in the form of the runner: the hint names what the filter selects.
#[test]
fn a_no_tests_hint_names_what_the_filter_selects() {
    assert!(
        hint_of("FooTest#testBar").starts_with("a Class#method needs the FQN of the class"),
        "{}",
        hint_of("FooTest#testBar")
    );
    // A package segment of a Spring test starts with an upper-case letter and has no lower-case letter.
    assert!(hint_of("a.IDEA_355419.FooTest").starts_with("a class filter is a prefix"));
    assert!(hint_of("a.b.FooTest").contains("package line of the file"));
    assert!(hint_of("a.b").starts_with("a package filter runs the classes of that package and its subpackages"));
    assert!(hint_of("agent_home::tests::reads").starts_with("a libtest filter matches the tests whose path holds it"));
    assert_eq!(no_tests_hint(None), None);
}

/// The cause line of the digest names the `#method` part of an FQN `Class#method`. The runner selects
/// `a.Outer$Inner#method` as a method, so that form runs a nested class. A hint about the class would contradict both.
#[test]
fn an_fqn_method_filter_gets_no_hint() {
    for filter in [
        "a.b.FooTest#testBar",
        "a.b.FooTest#testBar(java.lang.String)",
        "a.b.Outer$Inner#test",
    ] {
        assert_eq!(no_tests_hint(Some(filter)), None, "{filter}");
    }
}

#[test]
fn suggest_names_offers_only_near_names_closest_first() {
    let known = ["AgentThreadCliTest", "AgentThreadIdentityTest", "ZzzTest"];
    assert_eq!(suggest_names("AgentThreadCliTst", known, 3), ["AgentThreadCliTest"]);
    // A name nothing resembles suggests nothing rather than the least-bad match.
    assert_eq!(
        suggest_names("CompletelyUnrelated", ["AgentThreadCliTest"], 3),
        Vec::<String>::new()
    );
    // The threshold is max(2, len/4), the comparison ignores case, and ties go by name.
    assert_eq!(suggest_names("abc", ["abd", "abe", "xyz", "ABC"], 3), ["ABC", "abd", "abe"]);
    assert_eq!(suggest_names("abc", ["abd", "abe"], 1), ["abd"]);
}

/// A flow id and a suite id are lower-case words joined by hyphens, and the hyphen is what keeps them apart from
/// every other kind. Each row pins one neighbour a hyphenated name could be mistaken for.
#[test]
fn a_flow_id_and_a_suite_id_are_their_own_kinds() {
    for (raw, want) in [
        ("flow-rename-session", SelectorKind::Flow),
        ("flow-java-to-kotlin", SelectorKind::Flow),
        ("rename-session", SelectorKind::Suite),
        ("add-to-agent-context-send", SelectorKind::Suite),
        ("new-session-native-chat", SelectorKind::Suite),
        ("RenameSession", SelectorKind::SimpleName),
        ("a.b.RenameSession", SelectorKind::Fqn),
        ("//plugins/air/x:rename-session", SelectorKind::Label),
        ("//plugins/air/rename-session/...", SelectorKind::Pattern),
        ("plugins/air/tests/vm-lane", SelectorKind::Dir),
        ("rename-session/", SelectorKind::Dir),
    ] {
        let selector = classify(raw);
        assert_eq!((selector.kind, selector.name.as_str()), (want, raw), "{raw}");
        assert_eq!(
            selector.kind.names_suites(),
            matches!(want, SelectorKind::Flow | SelectorKind::Suite),
            "{raw}"
        );
    }
}

/// A suite runs all of its scenarios, so neither kind takes a method, and a name that only looks close to one is
/// refused rather than read as something else.
#[test]
fn a_malformed_flow_or_suite_id_is_refused() {
    for (raw, fragment) in [
        ("flow-rename-session#renames", "A flow selector cannot carry a #method"),
        ("rename-session#renames", "A suite selector cannot carry a #method"),
        ("Rename-Session", "Cannot interpret selector"),
        ("flow-", "Cannot interpret selector"),
        ("rename--session", "Cannot interpret selector"),
        ("com.example.rename-session", "Cannot interpret selector"),
        // A single lower-case word reads as a package, which is no selector.
        ("flow", "bt takes no package selector"),
        ("rename", "bt takes no package selector"),
    ] {
        let failure = refusal(Selector::classify(raw));
        assert_eq!(failure.exit, exit::USAGE, "{raw}");
        assert!(failure.message.contains(fragment), "{raw}: {}", failure.message);
    }
}
