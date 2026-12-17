//! Tests of the text helpers of the digest: the cut of lines and frames, durations and paths.

use super::*;
use pretty_assertions::assert_eq;

#[test]
fn clamp_lines_preserves_clipping_and_omitted_counts() {
    let long_body = "line\n".repeat(10_000);
    let cases: [(&str, &str, usize, usize, &[&str]); 11] = [
        ("empty", "", 1, 100, &[""]),
        ("zero lines", "", 0, 100, &["…(1 more lines)"]),
        ("omit all", "first\nsecond\n", 0, 100, &["…(3 more lines)"]),
        ("trailing newline", "first\n", 1, 100, &["first", "…(1 more lines)"]),
        ("keep trailing newline", "first\n", 2, 100, &["first", ""]),
        (
            "carriage returns",
            "first\r\nsecond\r\n",
            2,
            100,
            &["first\r", "second\r", "…(1 more lines)"],
        ),
        ("long body", &long_body, 1, 100_000, &["line", "…(10000 more lines)"]),
        ("unicode clip", "α🙂\nβγ\nlast", 3, 4, &["α🙂", "β…"]),
        ("line and character clip", "α🙂\nβγ\nlast", 1, 4, &["α🙂", "…(1 more lines)"]),
        ("zero characters", "text", 1, 0, &["…"]),
        ("maximum line limit", "first\nsecond", usize::MAX, 100, &["first", "second"]),
    ];
    for (name, value, max_lines, max_chars, want) in cases {
        assert_eq!(clamp_lines(value, max_lines, max_chars), want, "{name}");
    }
}

#[test]
fn trim_frames_keeps_the_first_frame_and_the_sample_frames() {
    let detail = [
        "org.opentest4j.AssertionFailedError: boom",
        "\tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:38)",
        "\tat com.intellij.sample.threads.AgentThreadCliTest.resolves(AgentThreadCliTest.kt:88)",
        "\tat java.base/java.lang.reflect.Method.invoke(Method.java:568)",
        "\tat com.intellij.testFramework.UsefulTestCase.runBare(UsefulTestCase.java:412)",
        "\tat kotlinx.coroutines.BuildersKt.runBlocking(Builders.kt:1)",
    ]
    .join("\n");
    let trimmed = trim_frames(&detail, DEFAULT_MAX_FRAMES);
    // The first frame survives even though it is runner noise: which assertion helper threw is the difference
    // between a failed assertion and a NullPointerException.
    assert_eq!(
        trimmed,
        TrimmedStack {
            frames: vec![
                "at org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:38)".to_owned(),
                "at com.intellij.sample.threads.AgentThreadCliTest.resolves(AgentThreadCliTest.kt:88)".to_owned(),
            ],
            omitted: 3,
        }
    );
}

#[test]
fn trim_frames_caps_the_kept_frames_and_reports_the_remainder() {
    let detail: Vec<String> = (0..20)
        .map(|index| format!("\tat com.intellij.sample.F{index}.m(F.kt:{index})"))
        .collect();
    let trimmed = trim_frames(&detail.join("\n"), DEFAULT_MAX_FRAMES);
    assert_eq!((trimmed.frames.len(), trimmed.omitted), (6, 14));
}

#[test]
fn trim_frames_returns_nothing_when_there_is_no_stack() {
    assert_eq!(trim_frames("just a message", DEFAULT_MAX_FRAMES), TrimmedStack::default());
}

#[test]
fn trim_frames_preserves_limits_and_ignores_non_frame_lines() {
    let detail = [
        "failure heading",
        "\tat java.lang.AssertionError.fail(AssertionError.java:1)",
        "Caused by: another exception",
        "    at kotlinx.coroutines.JobSupport.run(JobSupport.kt:2)",
        "\tat example.Helper.run(Helper.kt:3)",
        "   ... 5 more",
        "\tat com.intellij.sample.Sample.run(Sample.kt:4)",
        "\tat org.junit.platform.Runner.run(Runner.java:5)",
    ]
    .join("\n");
    let interesting = [
        "at java.lang.AssertionError.fail(AssertionError.java:1)",
        "at example.Helper.run(Helper.kt:3)",
        "at com.intellij.sample.Sample.run(Sample.kt:4)",
    ];
    for limit in [0, 1, 2, 3, 20] {
        let trimmed = trim_frames(&detail, limit);
        let want = &interesting[..limit.min(interesting.len())];
        assert_eq!(trimmed.frames, want, "limit {limit}");
        assert_eq!(trimmed.omitted, 5 - want.len(), "limit {limit}");
    }
}

#[test]
fn trim_frames_keeps_counts_across_line_endings() {
    let first = "at java.lang.AssertionError.fail(AssertionError.java:1)";
    let last = "at com.intellij.sample.Sample.run(Sample.kt:4)";
    for newline in ["\n", "\r\n"] {
        for suffix in [String::new(), newline.to_owned(), newline.repeat(2)] {
            let detail = format!(
                "{}\t{first}{newline}{}\t{last}{suffix}",
                format!("failure heading{newline}").repeat(128),
                format!("\tat org.junit.platform.Runner.run(Runner.java:5){newline}").repeat(1000),
            );
            let trimmed = trim_frames(&detail, DEFAULT_MAX_FRAMES);
            assert_eq!(trimmed.frames, [first, last], "{newline:?} {suffix:?}");
            assert_eq!(trimmed.omitted, 1000, "{newline:?} {suffix:?}");
        }
    }
    for detail in ["", "\n", "\r\n\r\n"] {
        assert_eq!(trim_frames(detail, DEFAULT_MAX_FRAMES), TrimmedStack::default(), "{detail:?}");
    }
}

#[test]
fn format_duration_renders_milliseconds_seconds_and_minutes() {
    for (milliseconds, want) in [
        (420, "420ms"),
        (12_300, "12.3s"),
        (252_000, "4m12s"),
        // Rounding the seconds remainder on its own used to render these as 1m60s and 2m60s.
        (119_600, "2m00s"),
        (179_500, "3m00s"),
        (119_400, "1m59s"),
        // Exact ties round up.
        (3_750, "3.8s"),
        (1_250, "1.3s"),
        (1_750, "1.8s"),
        // A tie in decimal is a tie here too: there is no binary fraction below the midpoint.
        (1_150, "1.2s"),
        (1_149, "1.1s"),
    ] {
        assert_eq!(format_duration(milliseconds), want, "{milliseconds} ms");
    }
}

#[test]
fn relativize_testlogs_names_the_checkouts_symlink() {
    use bt_core::result::relativize_testlogs;
    assert_eq!(
        relativize_testlogs(
            "/Users/x/.cache/bazel/_bazel_x/abc/execroot/_main/bazel-out/darwin_arm64-fastbuild/testlogs/plugins/sample/acp/acp-tests_test/shard_1_of_6/test.log"
        ),
        "out/bazel-testlogs/plugins/sample/acp/acp-tests_test/shard_1_of_6/test.log"
    );
    assert_eq!(relativize_testlogs("/tmp/other.log"), "/tmp/other.log");
    // A Windows execroot, whose separators the marker has to see through. Left alone, the digest names a path under
    // bazel's output base instead of one in the checkout.
    assert_eq!(
        relativize_testlogs(r"C:\exec\bazel-out\x64_windows-fastbuild\testlogs\plugins\sample\acp\acp-tests_test\test.log"),
        "out/bazel-testlogs/plugins/sample/acp/acp-tests_test/test.log"
    );
}

#[test]
fn tail_lines_keeps_only_the_end() {
    assert_eq!(tail_lines("a\nb\nc", 10), "a\nb\nc");
    assert_eq!(tail_lines("a\nb\nc\nd", 2), "c\nd");
}

#[test]
fn one_line_collapses_and_truncates() {
    assert_eq!(one_line("  a\n\tb   c  ", 120), "a b c");
    assert_eq!(one_line(&"x".repeat(200), 10), format!("{}…", "x".repeat(9)));
}
