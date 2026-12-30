//! Tests of the rerun hint that the digest of a failed run gives.

use super::*;
use pretty_assertions::assert_eq;

/// The words of the digest's rerun hint after the wrapper, unquoted. Parsed out of the rendered digest rather than
/// taken from [`rerun_command`], because the defect this covers was in the rendering: bare single quotes around a name
/// that holds an apostrophe.
fn rerun_line(digest: &str) -> Vec<String> {
    let command = digest
        .lines()
        .find_map(|line| line.strip_prefix("rerun  "))
        .unwrap_or_else(|| panic!("no rerun hint in:\n{digest}"));
    let (_, quoted) = command
        .split_once(' ')
        .unwrap_or_else(|| panic!("no words after the wrapper: {command}"));
    shell_words(quoted)
}

/// The words of a command line that quotes each word as [`posix_shell_quote`] does, or holds a bare word.
fn shell_words(line: &str) -> Vec<String> {
    let mut words = Vec::new();
    let mut rest = line;
    while !rest.is_empty() {
        let mut word = String::new();
        while let Some(char) = rest.chars().next()
            && char != ' '
        {
            if let Some(quoted) = rest.strip_prefix('\'') {
                let end = quoted.find('\'').unwrap_or_else(|| panic!("an unclosed quote in {line}"));
                word.push_str(&quoted[..end]);
                rest = &quoted[end + 1..];
            } else if let Some(escaped) = rest.strip_prefix("\\'") {
                word.push('\'');
                rest = escaped;
            } else {
                word.push(char);
                rest = &rest[char.len_utf8()..];
            }
        }
        words.push(word);
        rest = rest.trim_start_matches(' ');
    }
    words
}

#[test]
fn a_rerun_hint_names_the_target_and_the_filter_of_the_first_failure() {
    assert_mentions(
        &failed_run("broken"),
        &[&format!(
            "rerun  ./community/tools/bt.cmd '{CORE_LABEL}' --filter 'com.intellij.sample.shared.core.AgentThreadIdentityTest#broken'"
        )],
    );
}

/// Kotlin backticked test names hold apostrophes, which the method pattern admits on purpose. Bare single quotes
/// around one produced a command the shell could not even parse.
#[test]
fn a_rerun_hint_quotes_an_apostrophe_in_the_method_name() {
    assert_mentions(
        &failed_run("the client's token is not logged"),
        &[r"--filter 'com.intellij.sample.shared.core.AgentThreadIdentityTest#the client'\''s token is not logged'"],
    );
}

/// A dynamic test reaches test.xml under its display name, which names no method. The class rerun is the one that
/// works, so the filter is the class.
#[test]
fn a_rerun_hint_falls_back_to_the_class_for_a_display_name() {
    for name in ["[1] value=x", "template.[1] value=x", "a/b", "holds; a semicolon"] {
        assert_eq!(rerun_line(&failed_run(name)), [CORE_LABEL, "--filter", FAILED_CLASS], "{name:?}");
    }
}

/// The libtest wrapper writes the module path of a Rust test as its class. The hint names the path, which the
/// selector parser refused when the hint was a selector.
#[test]
fn a_rerun_hint_of_a_libtest_failure_names_the_path_of_the_test() {
    let fake = fake_sample_tree();
    for (class_name, want) in [
        ("agent_home::tests", "agent_home::tests::reads_the_home"),
        ("crate", "crate::reads_the_home"),
        ("tests", "tests::reads_the_home"),
    ] {
        assert_eq!(
            rerun_line(&failed_run_in(&fake, class_name, "reads_the_home")),
            [CORE_LABEL, "--filter", want],
            "{class_name}"
        );
    }
}

/// A community checkout runs `./tools/bt.cmd`, and the hint names that path.
#[test]
fn a_rerun_hint_in_a_community_checkout_names_its_own_wrapper() {
    let digest = failed_run_in(&fake_sample_tree(), FAILED_CLASS, "broken");
    assert!(
        digest.contains(&format!("rerun  ./tools/bt.cmd '{CORE_LABEL}' --filter ")),
        "{digest}"
    );
}

/// The hint and the command line parser are one grammar, not two. Every hint this tool prints has to be something
/// bt runs as it stands, or the one command a reader copies after a failure refuses at exit 2. The run takes the
/// filter as it is: no note, and no accio call.
#[test]
fn every_rerun_hint_runs_as_it_stands() {
    let names = [
        "broken",
        "the client's token is not logged",
        "a name with spaces",
        "[1] value=x",
        "template.[1] value=x",
        "holds; a semicolon",
        "<init>",
        "a/b",
    ];
    let hints = names
        .iter()
        .map(|name| (FAILED_CLASS, *name))
        .chain([
            ("agent_home::tests", "reads_the_home"),
            ("crate", "reads_the_home"),
            ("tests", "reads_the_home"),
        ])
        .map(|(class_name, name)| (name, rerun_line(&failed_run_in(&fake_sample_tree(), class_name, name))));
    for (name, hint) in hints {
        let fake = fake_sample_tree();
        let mut argv: Vec<&str> = hint.iter().map(String::as_str).collect();
        argv.push("--dry-run");
        let outcome = execute(argv.clone(), &fake).unwrap_or_else(|failure| panic!("the hint for {name:?} refused: {failure:?}"));
        assert_mentions(&outcome.text, &[&format!("--test_filter={}", hint[2])]);
        assert!(!outcome.text.contains("note "), "{name:?}: {}", outcome.text);
        assert!(fake.spawned().is_empty(), "{name:?}: {:?}", fake.spawned());
    }
}

/// Failures of two classes rerun as one call that names each class, so the hint is one command for the red set. A
/// method survives as `a.B#method`; a nested class reruns through its outer class.
#[test]
fn a_rerun_hint_of_several_classes_names_each_class_once() {
    let wrapper = "./community/tools/bt.cmd";
    let failed_case = |class_name: &str, name: &str, suite_name: &str| bt_junit::TestCase {
        class_name: class_name.to_owned(),
        name: name.to_owned(),
        suite_name: suite_name.to_owned(),
        outcome: bt_junit::Outcome::Failed,
        failure: None,
        time_seconds: 0.0,
    };
    let failure = |class_name: &str, name: &str| Failure {
        label: CORE_LABEL.to_owned(),
        case: failed_case(class_name, name, class_name),
    };
    let failures = [
        failure("com.intellij.sample.shared.core.AgentThreadIdentityTest", "broken"),
        failure("com.intellij.sample.shared.core.AgentThreadCliTest$Nested", "inner"),
        failure("com.intellij.sample.shared.core.AgentThreadIdentityTest", "broken"),
    ];
    let hint = rerun_hint(wrapper, &failures).expect("failures give a hint");
    assert_eq!(
        hint,
        format!(
            "{wrapper} 'com.intellij.sample.shared.core.AgentThreadIdentityTest#broken' 'com.intellij.sample.shared.core.AgentThreadCliTest'"
        )
    );
    // One class keeps the form of the target and the filter, which needs no accio.
    assert_eq!(rerun_hint(wrapper, &failures[..1]), Some(rerun_command(wrapper, &failures[0])));
    // A libtest failure beside a class keeps that form too: a module path is no class selector.
    let rust = Failure {
        label: "//plugins/sample/native:native_test".to_owned(),
        case: failed_case("proto::tests", "roundtrip", "//plugins/sample/native:native_test"),
    };
    assert_eq!(
        rerun_hint(wrapper, &[failures[0].clone(), rust]),
        Some(rerun_command(wrapper, &failures[0]))
    );
    assert_eq!(rerun_hint(wrapper, &[]), None);
}
