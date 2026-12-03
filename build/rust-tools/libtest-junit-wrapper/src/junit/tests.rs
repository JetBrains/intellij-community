// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::{split_name, summary_of, write_report};
use crate::classes::Classes;
use crate::event::{Event, Outcome, TestResult};
use crate::report::Report;

fn report_of(results: Vec<TestResult>) -> String {
    report_with_class(results, None)
}

fn report_with_class(results: Vec<TestResult>, class: Option<&str>) -> String {
    report_with_classes(results, &Classes::new(class.map(str::to_owned), vec![]))
}

fn report_with_classes(results: Vec<TestResult>, classes: &Classes) -> String {
    let mut report = Report::new("//a/b:c".to_owned());
    report.record(Event::SuiteStarted {
        test_count: results.len(),
    });
    for result in results {
        report.record(Event::TestFinished(result));
    }

    let mut written = Vec::new();
    write_report(&report, 0.5, classes, &mut written).expect("the report");
    String::from_utf8(written).expect("valid UTF-8")
}

fn result(name: &str, outcome: Outcome) -> TestResult {
    TestResult {
        name: name.to_owned(),
        outcome,
        seconds: Some(0.125),
        message: None,
        stdout: None,
    }
}

#[test]
fn writes_one_test_case_per_test() {
    let written = report_of(vec![
        result("a::b::passes", Outcome::Passed),
        result("fails", Outcome::Failed),
    ]);

    assert!(written.starts_with("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"));
    assert!(written.contains(r#"<testsuites tests="2" failures="1" errors="0" skipped="0""#));
    assert!(written.contains(r#"<testsuite name="//a/b:c" tests="2""#));
    assert!(written.contains(r#"<testcase classname="a::b" name="passes" time="0.125"/>"#));
    assert!(written.contains(r#"<testcase classname="crate" name="fails" time="0.125">"#));
    assert!(written.contains(r#"<failure message="the test failed"/>"#));
    assert!(written.ends_with("</testsuites>\n"));
}

/// A Rust test that replaces a JUnit test keeps the class and the case names of the JUnit test.
#[test]
fn names_every_case_by_the_class_of_the_report() {
    let written = report_with_class(
        vec![
            result("model::authoredModelIsValid", Outcome::Passed),
            result("rootCase", Outcome::Failed),
        ],
        Some("com.example.ModelTest"),
    );

    assert!(
        written.contains(
            r#"<testcase classname="com.example.ModelTest" name="authoredModelIsValid" time="0.125"/>"#
        ),
        "{written}"
    );
    assert!(
        written.contains(r#"<testcase classname="com.example.ModelTest" name="rootCase" time="0.125">"#),
        "{written}"
    );
}

/// One target runs the tests of two JUnit classes. Each class gets its own suite, so TeamCity names a test
/// `<class>.<case>` and `bt` judges the time of each class. A test of no module keeps the suite of the target.
#[test]
fn writes_one_suite_for_each_class_of_a_module() {
    let classes = Classes::new(
        None,
        vec![
            ("hop".to_owned(), "com.example.HopTest".to_owned()),
            ("bundle".to_owned(), "com.example.BundleTest".to_owned()),
        ],
    );

    let written = report_with_classes(
        vec![
            result("hop::noHopSumsAContext", Outcome::Passed),
            result("bundle::everyKeyExists", Outcome::Failed),
            result("hop::tests::scan_reads_code", Outcome::Passed),
            result("root_case", Outcome::Passed),
        ],
        &classes,
    );

    let expected = r#"<testsuites tests="4" failures="1" errors="0" skipped="0" time="0.500">
  <testsuite name="com.example.HopTest" tests="2" failures="0" errors="0" skipped="0" time="0.250">
    <testcase classname="com.example.HopTest" name="noHopSumsAContext" time="0.125"/>
    <testcase classname="com.example.HopTest" name="scan_reads_code" time="0.125"/>
  </testsuite>
  <testsuite name="com.example.BundleTest" tests="1" failures="1" errors="0" skipped="0" time="0.125">
    <testcase classname="com.example.BundleTest" name="everyKeyExists" time="0.125">
      <failure message="the test failed"/>
    </testcase>
  </testsuite>
  <testsuite name="//a/b:c" tests="1" failures="0" errors="0" skipped="0" time="0.125">
    <testcase classname="crate" name="root_case" time="0.125"/>
  </testsuite>
</testsuites>
"#;
    assert!(written.ends_with(expected), "{written}");
}

/// The tests of a class run in parallel and wait for one shared setup, so the time of the class is the span of its
/// tests: here 1 s, while the sum of the times of its tests is 0.25 s.
#[test]
fn gives_the_suite_of_a_class_the_span_of_its_tests() {
    let classes = Classes::new(None, vec![("hop".to_owned(), "com.example.HopTest".to_owned())]);
    let mut report = Report::new("//a/b:c".to_owned());
    report.record_at(Event::SuiteStarted { test_count: 2 }, 0.0);
    report.record_at(Event::TestStarted { name: "hop::a".to_owned() }, 0.5);
    report.record_at(Event::TestStarted { name: "hop::b".to_owned() }, 0.5);
    report.record_at(Event::TestFinished(result("hop::a", Outcome::Passed)), 1.0);
    report.record_at(Event::TestFinished(result("hop::b", Outcome::Passed)), 1.5);

    let mut written = Vec::new();
    write_report(&report, 2.0, &classes, &mut written).expect("the report");
    let written = String::from_utf8(written).expect("valid UTF-8");

    assert!(
        written.contains(r#"<testsuite name="com.example.HopTest" tests="2" failures="0" errors="0" skipped="0" time="1.000">"#),
        "{written}"
    );
}

/// A run of no test still writes the suite of the target.
#[test]
fn writes_the_suite_of_the_target_for_a_run_of_no_test() {
    let classes = Classes::new(None, vec![("hop".to_owned(), "com.example.HopTest".to_owned())]);

    let written = report_with_classes(vec![], &classes);

    assert!(written.contains(r#"<testsuite name="//a/b:c" tests="0""#), "{written}");
}

#[test]
fn reports_the_duration_of_the_whole_run() {
    let written = report_of(vec![result("a", Outcome::Passed)]);

    // The sum of the durations of the tests is larger than the run, because libtest runs them in
    // parallel. The report holds the wall clock of the run instead.
    assert!(written
        .contains(r#"<testsuites tests="1" failures="0" errors="0" skipped="0" time="0.500">"#));
}

#[test]
fn escapes_the_output_of_a_test_which_failed() {
    let mut failed = result("fails", Outcome::Failed);
    failed.stdout = Some("a panic with <tags> & \"quotes\"".to_owned());

    let written = report_of(vec![failed]);

    assert!(written.contains(
        r#"<failure message="a panic with &lt;tags&gt; &amp; &quot;quotes&quot;">a panic with &lt;tags&gt; &amp; &quot;quotes&quot;</failure>"#
    ));
}

#[test]
fn puts_the_panic_of_a_test_in_its_message() {
    let mut failed = result("fails", Outcome::Failed);
    failed.stdout = Some(
        concat!(
            "the test wrote this\n\n",
            "thread 'main' panicked at src/a.rs:3:5:\n",
            "assertion failed\n",
            "note: run with `RUST_BACKTRACE=1`\n",
        )
        .to_owned(),
    );

    let written = report_of(vec![failed]);

    assert!(
        written.contains(
            r#"<failure message="thread 'main' panicked at src/a.rs:3:5: assertion failed">"#
        ),
        "{written}"
    );
    // The body still holds every word.
    assert!(
        written.contains("note: run with `RUST_BACKTRACE=1`"),
        "{written}"
    );
}

#[test]
fn reports_the_message_libtest_gave_over_the_output() {
    let mut failed = result("fails", Outcome::Failed);
    failed.message = Some("libtest said this".to_owned());
    failed.stdout = Some("thread 'main' panicked at src/a.rs:3:5:\nand this".to_owned());

    let written = report_of(vec![failed]);

    assert!(
        written.contains(r#"<failure message="libtest said this">"#),
        "{written}"
    );
}

#[test]
fn reports_a_failure_which_wrote_nothing() {
    let mut failed = result("fails", Outcome::Failed);
    failed.stdout = Some("  \n\n".to_owned());

    let written = report_of(vec![failed]);

    assert!(
        written.contains(r#"<failure message="the test failed""#),
        "{written}"
    );
}

#[test]
fn cuts_a_message_which_is_too_long() {
    let summary = summary_of(&"a".repeat(600)).expect("a summary");

    assert_eq!(summary.chars().count(), 501);
    assert!(summary.ends_with('\u{2026}'));
}

#[test]
fn escapes_the_message_of_a_test_which_failed() {
    let mut failed = result("fails", Outcome::Failed);
    failed.message = Some("expected <a> & got \"b\"".to_owned());

    let written = report_of(vec![failed]);

    assert!(written.contains(r#"<failure message="expected &lt;a&gt; &amp; got &quot;b&quot;"/>"#));
}

#[test]
fn reports_a_time_limit_as_an_error() {
    let written = report_of(vec![result("slow", Outcome::TimedOut)]);

    assert!(written.contains(r#"errors="1""#));
    assert!(written.contains(r#"<error message="the test exceeded its time limit"/>"#));
}

#[test]
fn reports_the_reason_a_test_was_ignored() {
    let mut ignored = result("ignored", Outcome::Ignored);
    ignored.message = Some("it needs a display".to_owned());

    let written = report_of(vec![ignored]);

    assert!(written.contains(r#"skipped="1""#));
    assert!(written.contains(r#"<skipped message="it needs a display"/>"#));
}

#[test]
fn drops_a_control_character_xml_forbids() {
    let mut failed = result("fails", Outcome::Failed);
    failed.stdout = Some("a \u{1b}[31mred\u{1b}[0m word".to_owned());

    let written = report_of(vec![failed]);

    assert!(written.contains(">a [31mred[0m word</failure>"));
}

#[test]
fn drops_a_character_xml_forbids_which_is_no_control_character() {
    let mut failed = result("fails", Outcome::Failed);
    failed.stdout = Some("a \u{fffe}b\u{ffff} word".to_owned());

    let written = report_of(vec![failed]);

    assert!(written.contains(">a b word</failure>"), "{written}");
}

#[test]
fn keeps_the_whitespace_xml_accepts() {
    let mut failed = result("fails", Outcome::Failed);
    failed.stdout = Some("a\tb\nc\r".to_owned());

    let written = report_of(vec![failed]);

    assert!(written.contains(">a\tb\nc\r</failure>"));
}

#[test]
fn splits_a_name_at_its_last_separator() {
    assert_eq!(split_name("a::b::c"), ("a::b", "c"));
    assert_eq!(split_name("c"), ("crate", "c"));
}
