#![expect(
    clippy::float_cmp,
    reason = "each time is parsed from a short decimal literal and compared with the same literal"
)]

use pretty_assertions::assert_eq;
use proptest::prelude::*;

use super::*;

fn names(suites: &[Suite]) -> Vec<&str> {
    suites.iter().map(|suite| suite.name.as_str()).collect()
}

#[test]
fn a_complete_document_is_complete() {
    let report = parse_report(
        r#"<?xml version="1.0"?>
<testsuites>
  <testsuite name="A" timestamp="2026-08-22T10:00:00Z" tests="2" failures="1" errors="0" skipped="0" time="1.5">
    <testcase classname="p.A" name="ok" time="0.5"/>
    <testcase classname="p.A" name="bad" time="1.0"><failure message="boom" type="java.lang.AssertionError">at p.A.bad</failure></testcase>
  </testsuite>
</testsuites>"#,
    );
    assert_eq!(
        report.integrity,
        Integrity {
            status: IntegrityStatus::Complete,
            message: None
        }
    );
    assert!(report.integrity.is_complete());
    let [suite] = report.suites.as_slice() else {
        panic!("read {} suites", report.suites.len())
    };
    assert_eq!((suite.tests, suite.failures, suite.time_seconds), (2, 1, 1.5));
    assert_eq!(suite.cases.len(), 2);
    assert_eq!(suite.cases[0].suite_name, "A");
    assert_eq!(suite.cases[0].outcome, Outcome::Passed);
    assert_eq!(suite.cases[0].time_seconds, 0.5);
    let failed = &suite.cases[1];
    assert_eq!(failed.outcome, Outcome::Failed);
    assert_eq!(
        failed.failure,
        Some(CaseFailure {
            kind: FailureKind::Failure,
            r#type: Some("java.lang.AssertionError".to_owned()),
            message: Some("boom".to_owned()),
            detail: "at p.A.bad".to_owned(),
        })
    );
}

// The reason this is a scanner. `system-out` carries the captured platform log, which routinely contains text
// that looks like XML - including a whole second document, a bare `<` and an unbalanced tag.
#[test]
fn captured_output_is_never_interpreted() {
    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="A" tests="1">"#,
        r#"<testcase classname="p.A" name="ok"/>"#,
        r#"<system-out>&lt;testsuite name="NOT REAL"&gt;<testcase classname="x" name="y"/> a < b <init></system-out>"#,
        r#"<system-err><testsuite name="ALSO NOT REAL"></system-err>"#,
        r#"</testsuite></testsuites>"#,
    ));
    assert_eq!(report.integrity.status, IntegrityStatus::Complete, "{:?}", report.integrity);
    assert_eq!(names(&report.suites), ["A"]);
    assert_eq!(report.suites[0].cases.len(), 1, "captured output leaked into the structure");
}

// A `>` inside an attribute value is legal, and assertion messages reach the XML carrying one - and a raw `<`.
#[test]
fn a_greater_than_inside_an_attribute_does_not_end_the_tag() {
    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="A" tests="1">"#,
        r#"<testcase classname="p.A" name="t"><failure message="expected: &lt;&quot;/a&quot;> but was: <&quot;/b&quot;>">d</failure></testcase>"#,
        r#"</testsuite></testsuites>"#,
    ));
    assert_eq!(report.integrity.status, IntegrityStatus::Complete, "{:?}", report.integrity);
    let failure = report.suites[0].cases[0].failure.as_ref().expect("the failure was dropped");
    assert_eq!(failure.message.as_deref(), Some(r#"expected: <"/a"> but was: <"/b">"#));
}

#[test]
fn a_truncated_document_keeps_what_it_got() {
    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="A" tests="2">"#,
        r#"<testcase classname="p.A" name="ok"/>"#,
        r#"<testcase classname="p.A" name="cut"#,
    ));
    assert_eq!(report.integrity.status, IntegrityStatus::Truncated);
    assert!(!report.integrity.is_complete());
    assert_eq!(names(&report.suites), ["A"]);
    assert_eq!(report.suites[0].cases.len(), 1, "a truncated suite lost its finished case");
}

// `str::trim` does not strip a byte-order mark; a document made only of them is still empty.
#[test]
fn an_empty_document_is_empty_and_not_malformed() {
    for blank in ["", "   ", "\n\t", "\u{feff}", "\u{feff}\u{feff}"] {
        let report = parse_report(blank);
        assert_eq!(report.integrity.status, IntegrityStatus::Empty, "{blank:?}");
        assert_eq!(report.suites, []);
    }
}

#[test]
fn a_missing_root_is_malformed() {
    let report = parse_report(r#"<testsuite name="A" tests="0"></testsuite>"#);
    assert_eq!(report.integrity.status, IntegrityStatus::Malformed, "{:?}", report.integrity);
    assert_eq!(
        report.integrity.message.as_deref(),
        Some("<testsuite> lies outside the <testsuites> root")
    );
}

// Truncation explains its own structural oddities, so it wins the verdict.
#[test]
fn truncation_outranks_malformedness() {
    let report = parse_report(r#"<testsuite name="A" tests="0"><testcase classname="c" name="n""#);
    assert_eq!(report.integrity.status, IntegrityStatus::Truncated, "{:?}", report.integrity);
}

// Entities resolve in one pass: `&amp;lt;` is the text `&lt;` and never a `<`, which would turn escaped markup
// into markup inside a failure message a reader is shown. A numeric reference above U+FFFF is the code point it
// names, and text that is not well-formed is kept as written.
#[test]
fn ampersand_is_resolved_last() {
    assert_eq!(unescape("&amp;lt;"), "&lt;");
    assert_eq!(
        unescape("&lt;a&gt; &quot;b&quot; &apos;c&apos; &amp; &#65; &#x42;"),
        r#"<a> "b" 'c' & A B"#
    );
    assert_eq!(unescape("&#128512;"), "\u{1F600}");
    assert_eq!(unescape("fish & chips"), "fish & chips");

    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="A &amp;amp; B" tests="1"><testcase classname="p.A" name="t">"#,
        r#"<failure message="&amp;lt;init&amp;gt;">x &lt; y</failure></testcase></testsuite></testsuites>"#,
    ));
    assert_eq!(report.suites[0].name, "A &amp; B");
    let failure = report.suites[0].cases[0].failure.as_ref().unwrap();
    assert_eq!(
        (failure.message.as_deref(), failure.detail.as_str()),
        (Some("&lt;init&gt;"), "x < y")
    );
}

// Counts and times read plainly: surrounding whitespace is ignored, and anything that is not a number is zero.
#[test]
fn number_attributes_read_plainly() {
    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="A" tests=" 12 " failures="3" errors="lots" skipped="1.5" time="1.5">"#,
        r#"<testcase classname="p.A" name="t" time="nan"/></testsuite></testsuites>"#,
    ));
    let suite = &report.suites[0];
    assert_eq!(
        (suite.tests, suite.failures, suite.errors, suite.skipped, suite.time_seconds),
        (12, 3, 0, 0, 1.5)
    );
    assert_eq!(suite.cases[0].time_seconds, 0.0);
}

// Suites are ordered by instant and not by timestamp text: `10:00+02:00` is earlier than `09:00Z`.
#[test]
fn suites_are_ordered_by_instant_then_document_position() {
    let report = parse_report(concat!(
        "<testsuites>",
        r#"<testsuite name="second" timestamp="2026-08-22T09:00:00Z" tests="0"/>"#,
        r#"<testsuite name="first" timestamp="2026-08-22T10:00:00+02:00" tests="0"/>"#,
        r#"<testsuite name="undated" tests="0"/>"#,
        r#"<testsuite name="undated-too" timestamp="not a timestamp" tests="0"/>"#,
        "</testsuites>",
    ));
    assert_eq!(names(&report.suites), ["first", "second", "undated", "undated-too"]);
    assert_eq!(report.suites[0].document_index, 1, "sorting lost the document position");
}

#[test]
fn equal_timestamps_keep_document_order() {
    let report = parse_report(concat!(
        "<testsuites>",
        r#"<testsuite name="a" timestamp="2026-08-22T09:00:00Z" tests="0"/>"#,
        r#"<testsuite name="b" timestamp="2026-08-22T09:00:00Z" tests="0"/>"#,
        r#"<testsuite name="c" timestamp="2026-08-22T09:00:00Z" tests="0"/>"#,
        "</testsuites>",
    ));
    assert_eq!(names(&report.suites), ["a", "b", "c"]);
}

#[test]
fn parse_keeps_document_order() {
    let suites = parse(concat!(
        "<testsuites>",
        r#"<testsuite name="late" timestamp="2026-08-22T11:00:00Z" tests="0"/>"#,
        r#"<testsuite name="early" timestamp="2026-08-22T09:00:00Z" tests="0"/>"#,
        "</testsuites>",
    ));
    assert_eq!(names(&suites), ["late", "early"]);
}

#[test]
fn the_stub_of_a_shard_without_tests_is_recognized() {
    for name in ["Bucketing", "Sharding"] {
        let stub = parse_report(&format!(r#"<testsuites><testsuite name="{name}" tests="0"/></testsuites>"#));
        assert!(stub.suites[0].empty_stub, "the {name} stub was not recognized");
        let other = parse_report(&format!(r#"<testsuites><testsuite name="{name}" tests="1"/></testsuites>"#));
        assert!(!other.suites[0].empty_stub, "a suite that ran something was called a {name} stub");
    }
}

// A wrapper that reported 0 and no wrapper at all are different facts, and the second is the common one.
#[test]
fn the_wrapper_exit_code_is_absent_until_a_wrapper_reports_one() {
    let plain = parse_report(r#"<testsuites><testsuite name="A" tests="1"><testcase classname="p.A" name="t"/></testsuite></testsuites>"#);
    assert_eq!(plain.suites[0].wrapper_exit_code, None);
    let wrapped = parse_report(concat!(
        r#"<testsuites><testsuite name="A" tests="0">"#,
        r#"<testcase name="w"><failure message="exited with error code 0">x</failure></testcase>"#,
        r#"</testsuite></testsuites>"#,
    ));
    assert_eq!(wrapped.suites[0].wrapper_exit_code, Some(0));
    let crashed = parse_report(concat!(
        r#"<testsuites><testsuite name="A" tests="0">"#,
        r#"<testcase name="w"><error message="Test runner exited with error code 42"/></testcase>"#,
        r#"</testsuite></testsuites>"#,
    ));
    assert_eq!(crashed.suites[0].wrapper_exit_code, Some(42));
    assert_eq!(
        crashed.suites[0].cases[0].failure.as_ref().map(|failure| failure.kind),
        Some(FailureKind::Error)
    );
}

// The runner writes an empty classname for a failed container, `Class Configuration`. Its message can hold the words
// of the wrapper, and the suite stays a suite of the runner.
#[test]
fn a_case_with_an_empty_classname_is_no_wrapper() {
    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="p.A" tests="1">"#,
        r#"<testcase name="Class Configuration" classname=""><error message="Process exited with error code 1"/></testcase>"#,
        r#"</testsuite></testsuites>"#,
    ));
    assert_eq!(report.suites[0].wrapper_exit_code, None);
    assert_eq!(report.suites[0].cases[0].outcome, Outcome::Failed);
}

#[test]
fn skipped_and_its_reason_are_read() {
    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="A" tests="1" skipped="1">"#,
        r#"<testcase classname="p.A" name="t"><skipped>a condition ruled it out</skipped></testcase>"#,
        r#"</testsuite></testsuites>"#,
    ));
    assert_eq!(report.integrity.status, IntegrityStatus::Complete);
    assert_eq!(report.suites[0].cases[0].outcome, Outcome::Skipped);
    assert_eq!(report.suites[0].skipped, 1);
}

#[test]
fn cdata_and_comments_are_skipped_wholesale() {
    let report = parse_report(concat!(
        r#"<testsuites><!-- <testsuite name="fake" tests="9"/> -->"#,
        r#"<testsuite name="A" tests="1"><testcase classname="p.A" name="t">"#,
        r#"<failure message="m"><![CDATA[at p.A.t(<A.java>:1) </failure>]]></failure></testcase></testsuite></testsuites>"#,
    ));
    assert_eq!(report.integrity.status, IntegrityStatus::Complete, "{:?}", report.integrity);
    assert_eq!(names(&report.suites), ["A"], "a comment produced a suite");
    let failure = report.suites[0].cases[0].failure.as_ref().unwrap();
    assert_eq!(failure.detail, "at p.A.t(<A.java>:1) </failure>");
}

const DOCUMENT: &str = concat!(
    r#"<?xml version="1.0" encoding="UTF-8"?><testsuites>"#,
    r#"<testsuite name="A" timestamp="2026-08-22T10:00:00Z" tests="3" failures="1" skipped="1" time="2.5">"#,
    r#"<testcase classname="p.A" name="ok" time="0.5"/>"#,
    r#"<testcase classname="p.A" name="bad" time="1"><failure message="exp &lt;1&gt;" type="E"><![CDATA[at p.A]]> &amp; more</failure>"#,
    r#"<system-out>log <init> é 😀</system-out></testcase>"#,
    r#"<testcase classname="p.A" name="skip"><skipped/></testcase><!-- note -->"#,
    r#"</testsuite><testsuite name="B"><testcase classname="p.B" name="t"><error message="x"/></testcase></testsuite>"#,
    "</testsuites>",
);

proptest! {
    // A killed JVM cuts the file anywhere. Every prefix reads without panicking, never gains a case the whole
    // document lacks, and is complete only when it is the whole document.
    #[test]
    fn every_prefix_of_a_document_reads(cut in 0usize..=DOCUMENT.len()) {
        prop_assume!(DOCUMENT.is_char_boundary(cut));
        let whole = parse_report(DOCUMENT);
        prop_assert_eq!(whole.integrity.status, IntegrityStatus::Complete);
        let prefix = parse_report(&DOCUMENT[..cut]);
        let cases = |report: &Report| report.suites.iter().map(|suite| suite.cases.len()).sum::<usize>();
        prop_assert!(cases(&prefix) <= cases(&whole));
        if cut < DOCUMENT.len() {
            prop_assert_ne!(prefix.integrity.status, IntegrityStatus::Complete);
        }
    }

    // Arbitrary text never panics the reader.
    #[test]
    fn arbitrary_text_never_panics(text in "(<|>|/|\"|'|&|;|!|\\[|\\]|-|testsuites?|testcase|failure|system-out|CDATA| |=|a|é)*") {
        let _ = parse_report(&text);
    }
}

#[test]
fn a_simple_class_name_pattern_accepts_any_package_and_nothing_longer() {
    let pattern = regex::Regex::new(&simple_class_name_pattern("SampleSmokeTest")).unwrap();
    assert_eq!(pattern.as_str(), r"(^|.*\.)SampleSmokeTest$");
    for matched in ["SampleSmokeTest", "com.example.SampleSmokeTest"] {
        assert!(pattern.is_match(matched), "{matched}");
    }
    for unmatched in ["com.example.NotSampleSmokeTest", "com.example.SampleSmokeTestKt"] {
        assert!(!pattern.is_match(unmatched), "{unmatched}");
    }
}

/// The document of a run whose runner threw on `--filter a.FooTest.testBar` before its first test, as Bazel wrote it.
/// The digest said only `exited with error code 2`, and the cause was in the log.
#[test]
fn a_runner_that_threw_before_its_first_test_names_the_exception_of_its_log() {
    let report = parse_report(concat!(
        r#"<?xml version="1.0" encoding="UTF-8"?>"#,
        "\n<testsuites>\n",
        r#"  <testsuite name="community+/plugins/markdown/test/tests_test" tests="1" failures="0" errors="1">"#,
        "\n",
        r#"    <testcase name="community+/plugins/markdown/test/tests_test" classname="" status="run" duration="3" time="3"><error message="exited with error code 2"></error></testcase>"#,
        "\n      <system-out>\nGenerated test.log (if the file is not UTF-8, then this may be unreadable):\n<![CDATA[",
        "Running tests via com.intellij.tests.JUnit5BazelRunner\n",
        "WARN - a.b.Plugin - java.lang.IllegalStateException: an earlier exception of the log\n",
        "Test filter: a.FooTest.testBar\n",
        "java.lang.IllegalArgumentException: Class name should start with uppercase letter: testBar\n",
        "\tat com.intellij.tests.JUnit5BazelRunner.getClassNameFilter(JUnit5BazelRunner.java:649)\n",
        "\tat com.intellij.tests.JUnit5BazelRunner.main(JUnit5BazelRunner.java:265)]]>\n",
        "      </system-out>\n    </testsuite>\n</testsuites>",
    ));
    assert!(report.integrity.is_complete(), "{:?}", report.integrity);
    let failure = report.suites[0].cases[0].failure.as_ref().expect("a failure");
    assert_eq!(
        failure.message.as_deref(),
        Some(
            "exited with error code 2; the runner threw java.lang.IllegalArgumentException: Class name should start with \
             uppercase letter: testBar"
        )
    );
    assert_eq!(
        failure.detail,
        "at com.intellij.tests.JUnit5BazelRunner.getClassNameFilter(JUnit5BazelRunner.java:649)\n\
         at com.intellij.tests.JUnit5BazelRunner.main(JUnit5BazelRunner.java:265)"
    );
}

#[test]
fn a_failure_with_its_own_stack_keeps_it_and_a_log_without_an_exception_changes_nothing() {
    let report = parse_report(concat!(
        r#"<testsuites><testsuite name="t" tests="2">"#,
        r#"<testcase name="t" classname=""><error message="exited with error code 1">at p.A.run</error></testcase>"#,
        r#"<system-out><![CDATA[java.lang.IllegalStateException: not the cause]]></system-out>"#,
        r#"</testsuite><testsuite name="u" tests="1">"#,
        r#"<testcase name="u" classname=""><error message="exited with error code 1"/></testcase>"#,
        r#"<system-out><![CDATA[the JVM ran out of disk]]></system-out>"#,
        r#"</testsuite></testsuites>"#,
    ));
    let failure = |suite: usize| report.suites[suite].cases[0].failure.clone().expect("a failure");
    assert_eq!(failure(0).message.as_deref(), Some("exited with error code 1"));
    assert_eq!(failure(0).detail, "at p.A.run");
    assert_eq!(failure(1).message.as_deref(), Some("exited with error code 1"));
    assert_eq!(failure(1).detail, "");
}

#[test]
fn an_exception_line_is_a_dotted_throwable_name() {
    for line in [
        "java.lang.IllegalArgumentException: text",
        "java.lang.OutOfMemoryError",
        "a.b.Outer$InnerException: x",
    ] {
        assert!(is_exception_line(line), "{line}");
    }
    for line in [
        "IllegalArgumentException: text",
        "WARN - a.b.Plugin - java.lang.X: y",
        "a.b.NotACause: x",
        "Test filter: a.FooTest",
    ] {
        assert!(!is_exception_line(line), "{line}");
    }
}

/// TeamCity reads the names with an XML parser, so a name with a raw line end has a space there.
#[test]
fn a_raw_line_end_in_a_name_is_a_space_and_a_message_keeps_it() {
    let suites = parse(
        "<testsuites><testsuite name=\"p.\tA\"><testcase classname=\"p.\nA\" name=\"text[a\r\nb&#10;c]\">\
         <failure message=\"first\nsecond\"/></testcase></testsuite></testsuites>",
    );
    let case = &suites[0].cases[0];
    assert_eq!(
        (case.suite_name.as_str(), case.class_name.as_str(), case.name.as_str()),
        ("p. A", "p. A", "text[a b\nc]")
    );
    assert_eq!(
        case.failure.as_ref().and_then(|failure| failure.message.as_deref()),
        Some("first\nsecond")
    );
}
