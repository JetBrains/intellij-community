use pretty_assertions::assert_eq;

use super::{Args, BUILD_USAGE, Invocation, SHARDS_USAGE, USAGE, parse_args, usage};
use bt_core::exit;
use bt_core::fake::{areas, refusal};
use bt_core::lanes::TestOutput;

fn run(argv: &[&str]) -> Args {
    match parse_args(argv, areas()) {
        Ok(Invocation::Run(args)) => args,
        other => panic!("{argv:?} parsed as {other:?}"),
    }
}

#[test]
fn parse_options_separates_positionals_flags_values_and_passthrough() {
    let args = run(&["FooTest", "--shards", "1", "--json", "--", "--test_arg=--x"]);
    assert_eq!(args.selectors, ["FooTest"]);
    assert!(args.shared.json);
    assert_eq!(args.shards, Some(1));
    assert_eq!(args.max_failures, 3, "the default");
    // Everything past `--` is bazel's, including a token that looks like one of ours.
    assert_eq!(args.passthrough, ["--test_arg=--x"]);

    let passthrough = run(&["--lane", "fast", "--", "--json", "-k"]);
    assert!(!passthrough.shared.json);
    assert_eq!(passthrough.passthrough, ["--json", "-k"]);

    let multi = run(&["//a:a_test", "//b:b_test", "//c/..."]);
    assert_eq!(multi.selectors, ["//a:a_test", "//b:b_test", "//c/..."]);

    let affected_patterns = run(&["//a/...", "dir/b", "--affected", "--base", "HEAD~1"]);
    assert_eq!(affected_patterns.selectors, ["//a/...", "dir/b"]);
    assert!(affected_patterns.affected);
    assert_eq!(affected_patterns.base.as_deref(), Some("HEAD~1"));
}

#[test]
fn native_bazel_flag_aliases_and_new_options_parse() {
    let args = run(&[
        "//a:a_test",
        "--nocache_test_results",
        "--test_env",
        "FOO=bar",
        "--test_env=BAZ",
        "--test_filter",
        "local_ahp_tests::",
        "--unsharded",
        "--test_output=streamed",
        "--enforce-time-budget",
    ]);
    assert!(args.no_cache);
    assert_eq!(args.test_env, ["FOO=bar", "BAZ"]);
    assert_eq!(args.filter.as_deref(), Some("local_ahp_tests::"));
    assert!(args.unsharded);
    assert_eq!(args.test_output, Some(TestOutput::Streamed));
    assert!(args.enforce_time_budget);

    // Repeated boolean flags (including aliases) are accepted.
    let repeated = run(&[
        "--lane",
        "fast",
        "--no-cache",
        "--nocache_test_results",
        "--unsharded",
        "--unsharded",
        "--enforce-time-budget",
        "--enforce-time-budget",
    ]);
    assert!(repeated.no_cache && repeated.unsharded && repeated.enforce_time_budget);

    // Invalid or missing `--test_output` value is refused before work starts.
    for argv in [
        &["//a:a_test", "--test_output=loud"][..],
        &["//a:a_test", "--test_output", "--json"][..],
    ] {
        assert_eq!(refusal(parse_args(argv, areas())).exit, exit::USAGE, "{argv:?}");
    }
}

#[test]
fn a_repeated_test_env_is_collected() {
    let args = run(&["--lane", "headless", "--test-env", "AGENT_BIN", "--test-env", "NODE_BIN"]);
    assert_eq!(args.test_env, ["AGENT_BIN", "NODE_BIN"]);
}

/// clap words the message; the contract is the code, the exit and the flag named in it.
#[test]
fn an_unknown_flag_is_refused() {
    let failure = refusal(parse_args(["--nope"], areas()));
    assert_eq!((failure.code.as_ref(), failure.exit), ("usage", exit::USAGE));
    assert!(failure.message.contains("--nope"), "{}", failure.message);
    assert!(!failure.message.contains("Usage:"), "{}", failure.message);
}

/// `--lane --json` is a missing value, not a lane called "--json": adopting it would report an unknown lane rather
/// than the real mistake.
#[test]
fn a_value_flag_with_no_value_is_refused() {
    let failure = refusal(parse_args(["--lane", "--json"], areas()));
    assert_eq!(failure.exit, exit::USAGE);
    assert!(failure.message.contains("--lane"), "{}", failure.message);
    assert!(failure.message.contains("value is required"), "{}", failure.message);
}

/// A flag that may appear once is refused when repeated, rather than one occurrence silently winning.
#[test]
fn a_single_value_flag_is_refused_when_repeated() {
    for flag in ["--lane", "--filter", "--shards", "--max-failures"] {
        let failure = refusal(parse_args([flag, "1", flag, "2"], areas()));
        assert_eq!(failure.exit, exit::USAGE, "{flag}");
        assert!(failure.message.contains(flag), "{flag}: {}", failure.message);
    }
    let mixed_filter = refusal(parse_args(["//a:a_test", "--filter", "a.A", "--test_filter", "a.B"], areas()));
    assert_eq!(mixed_filter.exit, exit::USAGE);
}

/// A repeated boolean flag asks for the same thing twice; unlike a repeated `--lane`, nothing is lost by accepting it.
#[test]
fn a_repeated_boolean_flag_is_accepted() {
    let args = run(&[
        "--lane",
        "fast",
        "--json",
        "--json",
        "--dry-run",
        "--dry-run",
        "--verbose",
        "--verbose",
        "--no-cache",
        "--no-cache",
    ]);
    assert!(args.shared.json && args.shared.dry_run && args.shared.verbose && args.no_cache);
}

/// A bazel-style `-k` can legitimately be a value, so only a long flag is taken for a missing one.
#[test]
fn a_single_dash_value_is_kept() {
    let args = run(&["//a:b_test", "--filter", "-k", "--test-env", "-X"]);
    assert_eq!(args.filter.as_deref(), Some("-k"));
    assert_eq!(args.test_env, ["-X"]);
    for argv in [["--filter", "--json"], ["--filter", "--"]] {
        let failure = refusal(parse_args(argv, areas()));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(failure.message.contains("value is required"), "{argv:?}: {}", failure.message);
    }
}

/// clap's `tip:` lines suggest `-- -k`, which for bt would hand the value to bazel instead.
#[test]
fn a_refusal_carries_no_clap_tip() {
    for argv in [vec!["--bogus"], vec!["FooTest", "-k"], vec!["--shards", "07"], vec!["--lane"]] {
        let failure = refusal(parse_args(argv.clone(), areas()));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(!failure.message.contains("tip:"), "{argv:?}: {}", failure.message);
        assert!(!failure.message.contains("--help"), "{argv:?}: {}", failure.message);
    }
}

/// An agent typed `--nocache` and got no hint, because the suggestion of clap is a `tip:` line.
#[test]
fn a_mistyped_flag_names_the_similar_flag() {
    let failure = refusal(parse_args(["FooTest", "--nocache"], areas()));
    assert_eq!(failure.exit, exit::USAGE);
    assert!(
        failure.message.contains("a similar argument exists: '--no-cache'"),
        "{}",
        failure.message
    );
    assert!(!failure.message.contains("tip:"), "{}", failure.message);
    assert!(!failure.message.contains("'-- --nocache'"), "{}", failure.message);
}

/// A selector beside `--lane` is refused at parse time with a clear mutual-exclusion message.
#[test]
fn a_selector_beside_lane_is_refused() {
    for argv in [["FooTest", "--lane", "fast"], ["--lane", "fast", "//a:a_test"]] {
        let failure = refusal(parse_args(argv, areas()));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(failure.message.contains("mutually exclusive"), "{argv:?}: {}", failure.message);
    }
}

/// An agent gave `--module` and a class name. The answer names `--filter`, in both orders of the arguments. clap names
/// only `[SELECTOR]`, not its value, so a label or a package beside `--module` gets the same answer, and it names no
/// class only.
#[test]
fn a_selector_beside_module_names_the_filter() {
    for argv in [
        ["--module", "intellij.x.tests", "FooTest"],
        ["FooTest", "--module", "intellij.x.tests"],
        ["--module", "intellij.x.tests", "//a:a_test"],
        ["--module", "intellij.x.tests", "plugins/sample/backend"],
    ] {
        let failure = refusal(parse_args(argv, areas()));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(
            failure
                .message
                .contains("Give a class or a package with --filter: --module <module> --filter <FQN|package>"),
            "{argv:?}: {}",
            failure.message
        );
    }
    let lane = refusal(parse_args(["--module", "intellij.x.tests", "--lane", "fast"], areas()));
    assert!(!lane.message.contains("--filter"), "{}", lane.message);
}

/// Agents gave one --filter for each class to run them in one call. bt takes one filter, and the answer names the
/// forms that work.
#[test]
fn a_second_filter_names_one_call_for_each_class() {
    let failure = refusal(parse_args(
        ["--module", "intellij.x.tests", "--filter", "a.FooTest", "--filter", "a.BarTest"],
        areas(),
    ));
    assert_eq!(failure.exit, exit::USAGE);
    assert!(failure.message.contains("cannot be used multiple times"), "{}", failure.message);
    assert!(
        failure
            .message
            .contains("Pass several classes as selectors, bt <Class> <Class>..., or give the package of the classes: --filter <package>"),
        "{}",
        failure.message
    );
    let shards = refusal(parse_args(["FooTest", "--shards", "2", "--shards", "3"], areas()));
    assert!(!shards.message.contains("--filter"), "{}", shards.message);
}

/// A typo in a count must not surface after a five-minute build.
#[test]
fn a_count_is_checked_before_any_work_starts() {
    for argv in [
        ["--shards", "six"],
        ["--shards", "0"],
        ["--shards", "2"],
        ["--shards", "51"],
        ["--max-failures", "101"],
        ["--max-failures", "-1"],
        ["--shards", "07"],
        ["--shards", "+7"],
        ["--shards", "99999999999"],
    ] {
        assert_eq!(refusal(parse_args(argv, areas())).exit, exit::USAGE, "{argv:?}");
    }
    assert_eq!(run(&["--lane", "fast"]).shards, None);
    assert_eq!(run(&["--lane", "fast", "--shards", "1", "--max-failures", "100"]).shards, Some(1));
}

/// `--shards` takes only 1, and the refusal names the `shard_count` of the BUILD file. clap refuses it before a run
/// starts, so a `--host` run sends nothing.
#[test]
fn a_shard_count_above_one_names_the_build_file() {
    for argv in [
        &["FooTest", "--shards", "2"][..],
        &["--host", "studio", "--lane", "fast", "--shards", "6"][..],
    ] {
        let failure = refusal(parse_args(argv, areas()));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(failure.message.contains("set shard_count ="), "{argv:?}: {}", failure.message);
    }
}

/// The help is one screen: the selectors, the flags an agent reaches for, the names of the lanes and the exit codes.
/// The README holds the rest, and the help names it.
#[test]
fn usage_text_names_the_selectors_the_flags_and_the_exit_codes_in_one_screen() {
    let text = usage(areas());
    for expected in [
        "Agent-friendly wrapper",
        "ClassName#method",
        "--runs <N>",
        "--affected",
        "--changed",
        "bt lanes",
        "Exit codes: 0 green, 2 usage, 3 tests failed, 4 zero tests executed",
        "community/tools/bt/README.md",
    ] {
        assert!(text.contains(expected), "the usage text does not mention {expected:?}");
    }
    assert!(text.lines().count() <= 45, "{} lines:\n{text}", text.lines().count());
    assert!(text.len() <= 4000, "{} bytes", text.len());
    assert!(!text.contains("shards"), "the maintenance command stays out of the help:\n{text}");
}

/// The curated text names no area, no lane and no path of an area. The lanes come from the lane tables alone.
#[test]
fn the_curated_text_names_no_area() {
    for text in [USAGE, BUILD_USAGE, SHARDS_USAGE] {
        for word in ["plugins/", "fast", "air"] {
            assert!(!text.contains(word), "the curated text names {word:?}");
        }
    }
}

/// `--help` is a green answer carrying the curated text; no arguments at all is a usage failure that still prints
/// it, because the help is the answer to it.
#[test]
fn help_is_the_curated_text_and_no_arguments_is_a_usage_failure() {
    for flag in ["--help", "-h"] {
        assert_eq!(
            parse_args([flag], areas()),
            Ok(Invocation::Help {
                text: usage(areas()),
                exit: exit::GREEN
            })
        );
    }
    assert_eq!(
        parse_args(Vec::<String>::new(), areas()),
        Ok(Invocation::Help {
            text: usage(areas()),
            exit: exit::USAGE
        })
    );
}

/// The help names the lanes of every area on one line, and `bt lanes` describes them. Without an area, both say so.
#[test]
fn the_help_names_the_lanes_and_bt_lanes_describes_them() {
    let text = usage(areas());
    assert!(text.contains("Lanes of plugins/sample: fast, "), "{text}");
    assert!(text.contains("headless"), "{text}");
    assert!(!text.contains("{lanes}"), "{text}");
    let none = usage(&bt_core::Areas::default());
    assert!(none.contains("Lanes: none, because bt.json names no area."), "{none}");

    assert_eq!(parse_args(["lanes"], areas()), Ok(Invocation::Lanes));
    let described = super::lanes_text(areas());
    assert!(described.contains("Lanes of plugins/sample:\n  fast       "), "{described}");
    assert!(described.contains("\n  headless   "), "{described}");
    let extra = parse_args(["lanes", "fast"], areas()).expect_err("an argument is refused");
    assert!(extra.message.contains("takes no argument"), "{}", extra.message);
}

/// `--module` is a selector of its own, so a second selector or a lane beside it is a usage refusal.
#[test]
fn module_conflicts_with_a_selector_and_a_lane() {
    for argv in [
        ["--module", "intellij.x.tests", "FooTest"],
        ["--module", "intellij.x.tests", "--lane=fast"],
    ] {
        let failure = refusal(parse_args(argv, areas()));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(failure.message.contains("--module"), "{argv:?}: {}", failure.message);
    }
    let missing = refusal(parse_args(["--module", "--json"], areas()));
    assert!(missing.message.contains("value is required"), "{}", missing.message);

    let args = run(&["--module", "intellij.x.tests", "--filter", "a.b.FooTest"]);
    assert_eq!(args.module.as_deref(), Some("intellij.x.tests"));
    assert_eq!(args.filter.as_deref(), Some("a.b.FooTest"));
    assert_eq!(args.selectors, Vec::<String>::new());
}

#[test]
fn usage_text_names_the_module_selector() {
    let text = usage(areas());
    assert!(text.contains("bt --module <jps module> [--filter <value>] [options]"), "{text}");
}
