use pretty_assertions::assert_eq;

use super::*;

const BUILD_FILE: &str = r#"load("//build:defs.bzl", "jps_test")

# A comment that names jps_test( is no call.
jps_test(
    name = "a_test",
    env = {"JB_TEST_JUNIT5_FILTERS": "include-classname=com\\.a\\.FooTest;include-tag=sample-slow"},
    runtime_deps = [":a_test_lib"],
    tags = [
        "sample-unit",
        "manual",
    ],
)

content_module_jar(module = ":a")

java_library(
    name = "lib",
    env = {
        "OTHER": "x",
        "JB_TEST_JUNIT5_FILTERS": "exclude-tag=sample-slow",
    },
)
"#;

/// Each call starts at the start of a line. A call that closes on its first line ends there, so it does not take the
/// name of the next call.
#[test]
fn reads_each_rule_call_at_the_start_of_a_line() {
    let calls: Vec<(&str, Option<&str>)> = rule_calls(BUILD_FILE).map(|call| (call.rule, call.name())).collect();
    assert_eq!(
        calls,
        [
            ("load", None),
            ("jps_test", Some("a_test")),
            ("content_module_jar", None),
            ("java_library", Some("lib")),
        ]
    );
}

#[test]
fn reads_the_strings_of_a_list_attribute_on_one_line_or_on_many() {
    let call = rule_calls(BUILD_FILE).nth(1).expect("the jps_test call");
    assert_eq!(call.strings("tags"), ["sample-unit", "manual"]);
    assert_eq!(call.strings("runtime_deps"), [":a_test_lib"]);
    assert_eq!(call.strings("data"), Vec::<String>::new());
    let one_line = rule_calls("rust_test(name = \"b\", tags = [\"sample-slow\"])\n")
        .next()
        .expect("a call");
    assert_eq!(
        (one_line.name(), one_line.strings("tags")),
        (Some("b"), vec!["sample-slow".to_owned()])
    );
}

/// The value of an `env` key is read on one line or on many, and the escapes of Starlark are gone.
#[test]
fn reads_the_value_of_an_env_key() {
    let calls: Vec<RuleCall<'_>> = rule_calls(BUILD_FILE).collect();
    assert_eq!(
        calls[1].env_value("JB_TEST_JUNIT5_FILTERS").as_deref(),
        Some(r"include-classname=com\.a\.FooTest;include-tag=sample-slow")
    );
    assert_eq!(
        calls[3].env_value("JB_TEST_JUNIT5_FILTERS").as_deref(),
        Some("exclude-tag=sample-slow")
    );
    assert_eq!(calls[3].env_value("MISSING"), None);
    let computed = rule_calls("jps_test(\n    name = \"c\",\n    env = FILTERS,\n)\n")
        .next()
        .expect("a call");
    assert_eq!(computed.env_value("JB_TEST_JUNIT5_FILTERS"), None);
}

/// A call without its closing line is no call.
#[test]
fn skips_a_call_without_its_closing_line() {
    assert_eq!(rule_calls("jps_test(\n    name = \"a_test\",\n").count(), 0);
}
