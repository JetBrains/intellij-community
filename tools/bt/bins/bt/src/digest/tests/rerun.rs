//! Tests of the rerun filter that the digest gives for a failed case.

use super::*;
use pretty_assertions::assert_eq;

/// [`test_case_id`] prints what test.xml carries and [`rerun_filter`] answers what the runner can select. The two
/// differ exactly where the renderer writes a display name instead of a method name.
#[test]
fn rerun_filter_keeps_a_method_only_when_the_method_is_selectable() {
    const CLASS: &str = "com.intellij.sample.x.FooTest";
    for (class_name, name, want) in [
        // An ordinary method, and a Kotlin backticked one, both round-trip whole.
        (CLASS, "resolvesCwd", "com.intellij.sample.x.FooTest#resolvesCwd"),
        (
            CLASS,
            "the client's token is not logged",
            "com.intellij.sample.x.FooTest#the client's token is not logged",
        ),
        // A dynamic test's display name, and a test-template child's parent-prefixed one.
        (CLASS, "[1] value=x", CLASS),
        (CLASS, "renders.[1] value=x", CLASS),
        // Each JVM-forbidden character on its own.
        (CLASS, "a.b", CLASS),
        (CLASS, "a;b", CLASS),
        (CLASS, "a/b", CLASS),
        (CLASS, "<init>", CLASS),
        // A `@Nested` class reaches test.xml as `Outer$Nested`. The outer class alone runs the nested one, and
        // `Outer#method` would look for the method in the outer class.
        ("com.intellij.sample.x.FooTest$Inner", "resolvesCwd", CLASS),
        ("com.intellij.sample.x.FooTest$Inner", "resolvesCwd()[MONOLITH]", CLASS),
        // The name of a test as TeamCity shows it: the method ends at the first `[`.
        (CLASS, "resolvesCwd()", "com.intellij.sample.x.FooTest#resolvesCwd()"),
        (CLASS, "resolvesCwd(Path)", "com.intellij.sample.x.FooTest#resolvesCwd(Path)"),
        (CLASS, "renders()[MONOLITH]", "com.intellij.sample.x.FooTest#renders()"),
        (CLASS, "renders[custom name]", "com.intellij.sample.x.FooTest#renders"),
        (CLASS, "parameterized[FIRST]", "com.intellij.sample.x.FooTest#parameterized"),
        // An array parameter type keeps its brackets.
        (CLASS, "main(String[])", CLASS),
        (CLASS, "main(String[])[MONOLITH]", CLASS),
        // A libtest test: the wrapper writes the module path as the class, and `crate` at the root of the crate.
        ("agent_home::tests", "reads_the_home", "agent_home::tests::reads_the_home"),
        ("crate", "reads_the_home", "crate::reads_the_home"),
        ("tests", "reads_the_home", "tests::reads_the_home"),
    ] {
        let failure = digest_failure(|failure| {
            failure.class_name = class_name.to_owned();
            failure.name = name.to_owned();
            // The libtest wrapper names the suite by the label of the target, and a JVM runner by the class.
            failure.suite_name = if class_name.contains('.') { class_name } else { DIGEST_LABEL }.to_owned();
        });
        assert_eq!(rerun_filter(&failure).as_deref(), Some(want), "{class_name} / {name:?}");
    }
}

/// A suite that names no class leaves no filter: the rerun runs the target.
#[test]
fn a_case_without_a_class_has_no_rerun_filter() {
    let failure = digest_failure(|failure| {
        failure.class_name = String::new();
        failure.name = "orphan".to_owned();
    });
    assert_eq!(rerun_filter(&failure), None);
    assert_eq!(test_case_id(&failure), "orphan");
}

/// Two failed containers of one target keep apart in the digest: each id takes the class from the suite.
#[test]
fn a_class_configuration_id_names_the_class_of_its_suite() {
    let failure = digest_failure(|failure| {
        failure.class_name = String::new();
        failure.name = "Class Configuration".to_owned();
        failure.suite_name = "com.intellij.sample.x.FooTest".to_owned();
    });
    assert_eq!(test_case_id(&failure), "FooTest#Class Configuration");
}

/// A JVM class that a Rust test names with `junit_class` keeps the JVM form, which the libtest wrapper reads.
#[test]
fn a_jvm_class_of_a_libtest_suite_stays_a_jvm_class() {
    let failure = digest_failure(|failure| {
        failure.class_name = "com.example.ModelTest".to_owned();
        failure.name = "authoredModelIsValid".to_owned();
        failure.suite_name = DIGEST_LABEL.to_owned();
    });
    assert_eq!(
        rerun_filter(&failure).as_deref(),
        Some("com.example.ModelTest#authoredModelIsValid")
    );
}

/// The digest names a libtest failure by the path that libtest and `--filter` take.
#[test]
fn a_libtest_id_is_the_path_of_the_test() {
    let failure = digest_failure(|failure| {
        failure.class_name = "agent_home::tests".to_owned();
        failure.name = "reads_the_home".to_owned();
    });
    assert_eq!(test_case_id(&failure), "agent_home::tests::reads_the_home");
}

/// A failed container has no class name in test.xml. Its suite name starts with the class.
#[test]
fn rerun_filter_takes_the_class_of_a_class_configuration_from_its_suite() {
    for (suite_name, want) in [
        ("com.intellij.sample.x.FooTest", Some("com.intellij.sample.x.FooTest")),
        ("com.intellij.sample.x.FooTest$Inner.Inner", Some("com.intellij.sample.x.FooTest")),
        (
            "com.intellij.sample.x.FooTest$Inner[MONOLITH].SPLIT",
            Some("com.intellij.sample.x.FooTest"),
        ),
        ("com.intellij.sample.x.FooTest.factory()", Some("com.intellij.sample.x.FooTest")),
        (
            "com.intellij.sample.x.AllTests: com.intellij.sample.x.FooTest",
            Some("com.intellij.sample.x.FooTest"),
        ),
        ("", None),
    ] {
        let failure = digest_failure(|failure| {
            failure.class_name = String::new();
            failure.name = "Class Configuration".to_owned();
            failure.suite_name = suite_name.to_owned();
        });
        assert_eq!(rerun_filter(&failure).as_deref(), want, "{suite_name:?}");
    }
}
