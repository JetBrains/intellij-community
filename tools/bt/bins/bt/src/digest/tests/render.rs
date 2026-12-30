//! Tests of the digest of a run: the status line, the counts, the cost line and the failures.

use super::*;
use pretty_assertions::assert_eq;

#[test]
fn a_green_single_target_run_is_one_line() {
    let text = render(&digest_result(|result| {
        result.targets = vec![digest_target(|_| {})];
    }));
    assert_eq!(text, format!("PASS  47 tests  12.3s  {DIGEST_LABEL}"));
}

#[test]
fn a_class_time_budget_violation_has_a_separate_summary_line() {
    let advisory = render_digest(
        &digest_result(|_| {}),
        &RenderOptions {
            class_time_budget_violations: vec!["com.sample.SlowTest in //sample:tests: 35.4s > 30s".to_owned()],
            ..RenderOptions::default()
        },
    );
    assert!(
        advisory
            .lines()
            .any(|line| line == "class-time budget (advisory)  com.sample.SlowTest in //sample:tests: 35.4s > 30s"),
        "{advisory}"
    );

    let enforced = render_digest(
        &digest_result(|_| {}),
        &RenderOptions {
            class_time_budget_violations: vec!["com.sample.SlowTest in //sample:tests: 35.4s > 30s".to_owned()],
            class_time_budget_enforced: true,
            ..RenderOptions::default()
        },
    );
    assert!(
        enforced
            .lines()
            .any(|line| line == "class-time budget  com.sample.SlowTest in //sample:tests: 35.4s > 30s"),
        "{enforced}"
    );
}

/// 63 labels is the noise the digest exists to remove; the cost line carries what the run actually spent.
#[test]
fn a_green_multi_target_run_summarises_counts() {
    let targets = (0..63)
        .map(|index| {
            digest_target(|target| {
                target.label = format!("//p:t{index}");
                target.tests = 20;
                target.cached = index < 11;
                target.duration_ms = index * 1000;
            })
        })
        .collect();
    let text = render(&digest_result(|result| {
        result.duration_ms = 252_000;
        result.targets = targets;
    }));
    assert_eq!(
        text,
        "PASS  1260 tests  63 targets  4m12s\ncost   52 ran · 11 cached · slowest t62 1m02s"
    );
}

/// A cache hit still reports the duration of the run it was cached from, which was not paid here.
#[test]
fn the_cost_line_ignores_cache_hits_when_naming_the_slowest_target() {
    let cost = render_cost(&[target("//p:slow-but-cached", 6, true, 500_000), target("//p:ran", 6, false, 9_000)]);
    assert_eq!(cost.as_deref(), Some("cost   1 ran · 1 cached · slowest ran 9.0s"));
}

/// A shard timeout is named as one, with the test where the shard stopped, and the log of that target is the one shown.
#[test]
fn a_shard_timeout_is_named_as_the_cause_and_not_as_a_failure() {
    let label = "//plugins/sample/backend/session/acp:sample-backend-session-acp-tests_test";
    let timeout = |shard: u32, interrupted: &[&str]| ShardTimeout {
        label: label.to_owned(),
        shard,
        shards: 2,
        duration_ms: 300_000,
        interrupted: interrupted.iter().map(|id| (*id).to_owned()).collect(),
    };
    let text = render(&digest_result(|result| {
        result.status = RunStatus::Fail;
        result.exit_code = exit::TEST_FAILED;
        result.targets = vec![
            digest_target(|target| {
                target.label = "//p:green".to_owned();
                target.log_path = Some("out/bazel-testlogs/p/green/test.log".to_owned());
            }),
            digest_target(|target| {
                target.label = label.to_owned();
                target.log_path = Some("out/bazel-testlogs/acp/shard_1_of_2/test.log".to_owned());
            }),
        ];
        result.timeouts = vec![
            timeout(
                1,
                &["com.intellij.sample.acp.AcpSessionManagerBackgroundWorkRowTest#a close stops the row"],
            ),
            timeout(2, &["com.a.ATest#one", "com.a.BTest#two"]),
        ];
    }));
    assert_eq!(
        text.lines().take(4).collect::<Vec<_>>(),
        [
            "FAIL  0 of 94 tests, 2 shard timeouts  2 targets  12.3s",
            "",
            "shard timeout  sample-backend-session-acp-tests_test shard 1 of 2 after 5m00s, stopped in \
             AcpSessionManagerBackgroundWorkRowTest#a close stops the row",
            "shard timeout  sample-backend-session-acp-tests_test shard 2 of 2 after 5m00s, stopped in ATest#one (+1 more)",
        ]
    );
    assert!(text.contains("log    out/bazel-testlogs/acp/shard_1_of_2/test.log\n"), "{text}");
}

#[test]
fn a_red_multi_target_run_reports_its_cost_too() {
    let text = render(&digest_result(|result| {
        result.status = RunStatus::Fail;
        result.exit_code = exit::TEST_FAILED;
        result.targets = vec![
            digest_target(|target| {
                target.label = "//p:a".to_owned();
                target.failed = 1;
                target.duration_ms = 4_000;
            }),
            digest_target(|target| {
                target.label = "//p:b".to_owned();
                target.cached = true;
            }),
        ];
        result.failures = vec![failed(digest_failure(|_| {}))];
    }));
    assert!(text.contains("cost   1 ran · 1 cached · slowest a 4.0s"), "{text}");
}

#[test]
fn a_single_target_run_has_no_cost_line() {
    assert_eq!(render_cost(&[digest_target(|_| {})]), None);
}

/// Targets that failed to build never reached a test JVM, so "63 ran" would be a lie.
#[test]
fn targets_that_never_ran_are_left_out_of_the_cost_line() {
    let not_built: Vec<TargetResult> = (0..3).map(|index| target(&format!("//p:x{index}"), 0, false, 0)).collect();
    assert_eq!(render_cost(&not_built), None);
    let mut mixed = not_built;
    mixed.push(target("//p:a", 6, false, 1_000));
    mixed.push(target("//p:b", 6, true, 0));
    assert_eq!(render_cost(&mixed).as_deref(), Some("cost   1 ran · 1 cached · slowest a 1.0s"));
}

#[test]
fn cost_line_preserves_target_selection() {
    let cases: Vec<(&str, Vec<TargetResult>, Option<&str>)> = vec![
        ("empty run", vec![], None),
        (
            "only one target executed",
            vec![target("//p:not-built", 0, false, 0), target("//p:ran", 1, false, 1_000)],
            None,
        ),
        (
            "all targets cached",
            vec![target("//p:first", 1, true, 1_000), target("//p:second", 2, true, 9_000)],
            Some("cost   0 ran · 2 cached"),
        ),
        (
            "equal durations select the first uncached target",
            vec![
                target("//p:cached", 1, true, 1_000),
                target("//p:z-first", 1, false, 1_000),
                target("//p:a-second", 1, false, 1_000),
            ],
            Some("cost   2 ran · 1 cached · slowest z-first 1.0s"),
        ),
        (
            "zero durations omit the slowest target",
            vec![target("//p:first", 1, false, 0), target("//p:second", 1, false, 0)],
            Some("cost   2 ran · 0 cached"),
        ),
    ];
    for (name, targets, want) in cases {
        let original = targets.clone();
        let cost = render_cost(&targets);
        assert_eq!(targets, original, "{name}: the targets changed");
        assert_eq!(cost.as_deref(), want, "{name}");
    }
}

#[test]
fn a_flaky_pass_names_the_test_and_stays_green_shaped() {
    let text = render(&digest_result(|result| {
        result.duration_ms = 22_800;
        result.targets = vec![digest_target(|target| target.flaky = 1)];
        result.flaky = vec![FlakyRun {
            id: format!("{DIGEST_LABEL} shard 3"),
            attempts: 2,
        }];
    }));
    assert_eq!(
        text.lines().next(),
        Some(format!("PASS  47 tests  22.8s  (1 flaky)  {DIGEST_LABEL}").as_str())
    );
    assert!(text.contains("flaky  "), "{text}");
}

#[test]
fn a_single_failure_renders_id_type_message_and_trimmed_frames() {
    let hint = "bt.cmd 'AgentThreadCliTest#resolvesWorktreeCwd'";
    let text = render_digest(
        &digest_result(|result| {
            result.status = RunStatus::Fail;
            result.duration_ms = 18_400;
            result.targets = vec![digest_target(|target| {
                target.failed = 1;
                target.log_path = Some("out/bazel-testlogs/plugins/sample/x/test.log".to_owned());
            })];
            result.failures = vec![failed(digest_failure(|_| {}))];
        }),
        &RenderOptions {
            rerun_hint: Some(hint.to_owned()),
            ..RenderOptions::default()
        },
    );
    let want = [
        format!("FAIL  1 of 47 tests  18.4s  {DIGEST_LABEL}"),
        String::new(),
        "1) AgentThreadCliTest#resolvesWorktreeCwd".to_owned(),
        r#"   org.opentest4j.AssertionFailedError: expected: <"/repo/wt"> but was: <"/repo">"#.to_owned(),
        "   at com.intellij.sample.threads.AgentThreadCliTest.resolvesWorktreeCwd(AgentThreadCliTest.kt:88)".to_owned(),
        String::new(),
        "log    out/bazel-testlogs/plugins/sample/x/test.log".to_owned(),
        format!("rerun  {hint}"),
    ]
    .join("\n");
    assert_eq!(text, want);
}

#[test]
fn failures_past_the_cap_collapse_to_one_liners() {
    let failures = (0..5)
        .map(|index| failed(digest_failure(|failure| failure.name = format!("case{index}"))))
        .collect();
    let text = render_digest(
        &digest_result(|result| {
            result.status = RunStatus::Fail;
            result.targets = vec![digest_target(|target| target.failed = 5)];
            result.failures = failures;
        }),
        &RenderOptions {
            max_failures: 2,
            ..RenderOptions::default()
        },
    );
    let rendered = text
        .lines()
        .filter(|line| line.starts_with("1) ") || line.starts_with("2) "))
        .count();
    let collapsed = text.lines().filter(|line| line.starts_with("+ AgentThreadCliTest#case")).count();
    assert_eq!((rendered, collapsed), (2, 3), "{text}");
}

#[test]
fn a_build_failure_lists_diagnostics_and_no_test_counts() {
    let text = render(&digest_result(|result| {
        result.status = RunStatus::BuildFailed;
        result.targets = vec![digest_target(|target| target.tests = 0)];
        result.build_errors = vec!["plugins/sample/x/testSrc/FooTest.kt:41:15: error: unresolved reference: resolveCwdd".to_owned()];
    }));
    assert!(text.contains("BUILD FAILED  0 tests ran"), "{text}");
    assert!(
        text.contains("FooTest.kt:41:15: error: unresolved reference: resolveCwdd"),
        "{text}"
    );
}

fn no_tests(apply: impl FnOnce(&mut TargetResult), options: &RenderOptions) -> String {
    render_digest(
        &digest_result(|result| {
            result.status = RunStatus::NoTests;
            result.targets = vec![digest_target(|target| {
                target.tests = 0;
                apply(target);
            })];
        }),
        options,
    )
}

/// The NO_TESTS causes look identical from the outside and need different fixes, so the digest names one.
#[test]
fn each_no_tests_cause_explains_itself() {
    let filtered = no_tests(|target| target.wrapper_exit_code = Some(42), &RenderOptions::default());
    assert!(filtered.contains("NO TESTS  0 executed"), "{filtered}");
    assert!(
        filtered.contains("the test filter matched no test class (runner exit 42)"),
        "{filtered}"
    );

    let skipped = no_tests(
        |target| {
            target.label = "//plugins/sample/tests/integration/headless/acp:acp_test".to_owned();
            target.skipped = 6;
        },
        &RenderOptions::default(),
    );
    assert!(skipped.contains("NO TESTS  0 executed, 6 skipped"), "{skipped}");
    assert!(skipped.contains("assumeTrue"), "{skipped}");

    let nothing = render(&digest_result(|result| {
        result.status = RunStatus::NoTests;
    }));
    assert!(nothing.contains("no test target matched"), "{nothing}");
}

/// A `#method` run that executed nothing is the fourth cause, and it is the one a reader can act on: the method
/// filter matched no method, so the next command is the class alone.
#[test]
fn a_method_filtered_no_tests_run_blames_the_method_filter() {
    let method_filtered = RenderOptions {
        method_filtered: true,
        ..RenderOptions::default()
    };
    let named = no_tests(|_| {}, &method_filtered);
    assert!(named.contains("cause     the #method filter matched no method"), "{named}");
    assert!(named.contains("rerun the class alone"), "{named}");
    // It replaces only the cause the digest could not name; a run that narrowed to no method keeps that one.
    assert!(!no_tests(|_| {}, &RenderOptions::default()).contains("#method filter"));
    // A skipped test was matched, so the filter did its job and the skip is the cause worth naming.
    let skipped = no_tests(|target| target.skipped = 1, &method_filtered);
    assert!(skipped.contains("assumeTrue"), "{skipped}");
    assert!(!skipped.contains("#method filter"), "{skipped}");
}

/// A wildcard filter ran no test, and the digest named no fix. The hint names the form of the filter that works.
#[test]
fn a_no_tests_run_gives_the_hint_of_its_filter() {
    let hinted = RenderOptions {
        no_tests_hint: Some("--filter takes no wildcard. To run every class of the package, pass --filter a.b".to_owned()),
        ..RenderOptions::default()
    };
    let named = no_tests(|_| {}, &hinted);
    assert!(
        named.contains("\nhint      --filter takes no wildcard. To run every class of the package, pass --filter a.b"),
        "{named}"
    );
    // A skipped test was matched, so the filter did its job.
    let skipped = no_tests(|target| target.skipped = 1, &hinted);
    assert!(!skipped.contains("hint "), "{skipped}");
    // A passing run gives no hint.
    let passed = render_digest(&digest_result(|_| {}), &hinted);
    assert!(!passed.contains("hint "), "{passed}");
}

#[test]
fn a_degraded_run_says_so() {
    let text = render(&digest_result(|result| {
        result.status = RunStatus::Fail;
        result.targets = vec![digest_target(|target| target.failed = 1)];
        result.degraded = true;
    }));
    assert!(text.contains("details were incomplete"), "{text}");
}

/// The whole reason the digest exists: a failing test's captured output measured 146 KB, and none of it may reach
/// an agent's context through here.
#[test]
fn no_digest_ever_leaks_captured_output() {
    let poison = "x".repeat(1000);
    let text = render(&digest_result(|result| {
        result.status = RunStatus::Fail;
        result.targets = vec![digest_target(|target| target.failed = 1)];
        result.failures = vec![failed(digest_failure(|failure| {
            if let Some(detail) = failure.failure.as_mut() {
                detail.message = Some(format!("boom {poison}"));
            }
        }))];
    }));
    assert!(text.len() < 1200, "the digest is {} bytes", text.len());
}

/// A 61-target lane run has 61 logs; only the ones belonging to a target that actually failed are worth pointing an
/// agent at.
#[test]
fn only_the_logs_of_failing_targets_are_blamed() {
    let text = render(&digest_result(|result| {
        result.status = RunStatus::Fail;
        result.exit_code = exit::TEST_FAILED;
        result.duration_ms = 1000;
        result.targets = vec![
            TargetResult {
                label: "//p:green".to_owned(),
                tests: 10,
                shards: 1,
                log_path: Some("green.log".to_owned()),
                ..TargetResult::default()
            },
            TargetResult {
                label: "//p:red".to_owned(),
                tests: 10,
                failed: 1,
                shards: 1,
                log_path: Some("red.log".to_owned()),
                ..TargetResult::default()
            },
        ];
    }));
    assert!(text.contains("log    red.log"), "{text}");
    assert!(!text.contains("green.log"), "{text}");
}

/// A digest over the bound keeps its first lines and its last block, and a `more` line names the file of the whole
/// text. A digest within the bound stays as it is.
#[test]
fn a_long_digest_keeps_its_head_and_its_tail_block_within_the_bound() {
    let mut lines = vec!["FAIL  50 of 60 tests  1m00s  //p:t".to_owned(), String::new()];
    for position in 1..=50 {
        lines.push(format!("{position}) FooTest#case{position}"));
        lines.push("   AssertionError: boom".to_owned());
        lines.push(String::new());
    }
    lines.push("log    out/bazel-testlogs/p/t/test.log".to_owned());
    lines.push("kept   out/bt-runs/0000000001000".to_owned());
    lines.push("rerun  ./community/tools/bt.cmd 'a.FooTest'".to_owned());
    let text = lines.join("\n");
    let bounded = bound_digest(&text, "out/bt-runs/0000000001000/digest.txt");
    let out: Vec<&str> = bounded.lines().collect();
    assert!(out.len() <= DIGEST_MAX_LINES, "{} lines:\n{bounded}", out.len());
    assert!(bounded.len() <= DIGEST_MAX_BYTES, "{} bytes", bounded.len());
    assert_eq!(out[0], "FAIL  50 of 60 tests  1m00s  //p:t");
    assert!(out.contains(&"1) FooTest#case1"), "{bounded}");
    assert!(
        out.iter()
            .any(|line| line.starts_with("more   out/bt-runs/0000000001000/digest.txt  (the whole digest, ")),
        "{bounded}"
    );
    assert_eq!(
        out[out.len() - 3..],
        [
            "log    out/bazel-testlogs/p/t/test.log",
            "kept   out/bt-runs/0000000001000",
            "rerun  ./community/tools/bt.cmd 'a.FooTest'"
        ]
    );

    let short = "PASS  2 tests  5.0s  //p:t";
    assert_eq!(bound_digest(short, "unused"), short);

    // One very long line is cut at the byte bound, and the tail block stays whole.
    let long = format!("FAIL  1 of 1 tests\n\n1) X\n   {}\n\nlog    out/l.log", "x".repeat(10_000));
    let bounded = bound_digest(&long, "out/bt-runs/2/digest.txt");
    assert!(bounded.len() <= DIGEST_MAX_BYTES, "{}", bounded.len());
    assert!(bounded.ends_with("\nlog    out/l.log"), "{bounded}");
    assert!(bounded.contains("…\nmore   "), "{bounded}");
}
