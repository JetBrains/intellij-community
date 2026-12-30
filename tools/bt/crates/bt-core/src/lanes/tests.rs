use std::path::Path;

use pretty_assertions::assert_eq;

use super::*;
use crate::fake::{areas, lanes};
use crate::runtime::Platform;
use crate::selector::Resolution;

fn lane(name: &str) -> &'static LaneSpec {
    lanes().get(name).unwrap_or_else(|| panic!("no lane {name}"))
}

fn base_plan(resolution: Resolution) -> RunPlan {
    RunPlan {
        resolution,
        bep_path: "/tmp/bep.json".to_owned(),
        owns_bep_file: true,
        ..RunPlan::default()
    }
}

fn labelled(label: &str) -> Resolution {
    Resolution {
        labels: vec![label.to_owned()],
        ..Resolution::default()
    }
}

fn has(args: &[String], wanted: &str) -> bool {
    args.iter().any(|argument| argument == wanted)
}

fn strategies(args: &[String]) -> Vec<&str> {
    args.iter()
        .map(String::as_str)
        .filter(|argument| argument.starts_with("--test_sharding_strategy"))
        .collect()
}

#[test]
fn the_repo_streamed_and_detailed_defaults_are_always_overridden() {
    let args = build_bazel_args(&base_plan(labelled("//p:t")));
    assert_eq!(args[0], "test");
    // `--test_output=streamed` is the repository default and it silently disables local sharding, so a run that
    // did not override it would ignore the `shard_count` of each target.
    for expected in [
        "--test_output=summary",
        "--test_summary=terse",
        "--noshow_progress",
        "--curses=no",
        "--color=no",
        "--show_result=0",
        "--build_event_json_file=/tmp/bep.json",
    ] {
        assert!(has(&args, expected), "{expected} is missing from {args:?}");
    }
    assert!(!has(&args, "--noincompatible_check_sharding_support"), "{args:?}");
}

/// A run without a filter names no strategy, so each target runs in the shards of its `shard_count`. A filter runs in
/// one JVM, also for a target that declares its own `shard_count`: `disabled`, not `explicit`.
#[test]
fn a_filter_runs_unsharded_and_a_run_without_one_takes_the_shard_count_of_each_target() {
    let single = build_bazel_args(&base_plan(Resolution {
        filter: Some("a.b.C".to_owned()),
        ..labelled("//p:t")
    }));
    assert_eq!(strategies(&single), ["--test_sharding_strategy=disabled"], "{single:?}");
    assert!(has(&single, "--test_filter=a.b.C"), "{single:?}");
    let whole = build_bazel_args(&base_plan(labelled("//p:t")));
    assert_eq!(strategies(&whole), Vec::<&str>::new(), "{whole:?}");
    assert!(!whole.iter().any(|argument| argument.starts_with("--test_filter")), "{whole:?}");
}

/// An unsharded run, such as `--shards 1` or a lane that names one shard, turns the sharding off.
#[test]
fn an_unsharded_run_turns_the_sharding_off() {
    let plan = RunPlan {
        unsharded: true,
        ..base_plan(labelled("//p/..."))
    };
    assert_eq!(strategies(&build_bazel_args(&plan)), ["--test_sharding_strategy=disabled"]);
}

/// The `shard_count` of a target gives its shards, so a lane names no other count than one.
#[test]
fn a_lane_with_more_than_one_shard_is_refused() {
    let text = crate::fake::lanes_text_with_fast_lane(|fast| {
        fast.insert("shards".to_owned(), serde_json::Value::from(4));
    });
    let error = Lanes::parse(&text).expect_err("a lane of four shards");
    assert!(
        error
            .starts_with("a lane names 4 shards; a lane names only 1, and the shard_count of the BUILD.bazel of a target gives its shards"),
        "{error}"
    );
}

/// A package goes through `--test_filter`, because the `JB_TEST_JUNIT5_FILTERS` of a target wins over a `--test_env`.
#[test]
fn a_package_runs_through_the_test_filter_and_keeps_the_shards() {
    let args = build_bazel_args(&base_plan(Resolution {
        include_package: Some("com.intellij.sample.threads".to_owned()),
        ..labelled("//p:t")
    }));
    assert!(has(&args, "--test_filter=com.intellij.sample.threads"), "{args:?}");
    assert!(!args.iter().any(|argument| argument.contains("JB_TEST_JUNIT5_FILTERS")), "{args:?}");
    assert_eq!(strategies(&args), Vec::<&str>::new(), "{args:?}");
}

/// One failing target must not hide the rest when the run covers many; on a single target `-k` would only delay
/// the report.
#[test]
fn keep_going_is_added_only_for_a_multi_target_run() {
    let broad = Resolution {
        multi_target: true,
        ..labelled("//p/...")
    };
    assert!(has(&build_bazel_args(&base_plan(broad)), "-k"));
    assert!(!has(&build_bazel_args(&base_plan(labelled("//p:t"))), "-k"));
}

#[test]
fn cache_suppression_is_opt_in() {
    let plan = base_plan(labelled("//p:t"));
    assert!(!has(&build_bazel_args(&plan), "--cache_test_results=no"));
    let no_cache = RunPlan { no_cache: true, ..plan };
    assert!(has(&build_bazel_args(&no_cache), "--cache_test_results=no"));
}

/// Caller args land last so they win over anything the wrapper chose, and the target has to precede them.
#[test]
fn the_target_precedes_caller_passthrough() {
    let plan = RunPlan {
        passthrough: vec!["--test_arg=--jvm_flag=-Dfoo=bar".to_owned()],
        ..base_plan(labelled("//p:t"))
    };
    let args = build_bazel_args(&plan);
    assert_eq!(args[args.len() - 2..], ["//p:t", "--test_arg=--jvm_flag=-Dfoo=bar"]);
}

/// About forwarding, not about the flags themselves: the lane's own extras are the expectation, so the exclusion
/// value stays spelled once rather than restated here to drift.
#[test]
fn lane_extras_and_test_env_names_are_forwarded() {
    let fast = lane("fast");
    assert!(!fast.extra.is_empty(), "the fast lane carries no extras, so this asserts nothing");
    let plan = RunPlan {
        extra: fast.extra.clone(),
        test_env: vec!["CLAUDE_BIN".to_owned()],
        ..base_plan(Resolution {
            multi_target: true,
            ..labelled(&fast.targets[0])
        })
    };
    let args = build_bazel_args(&plan);
    for expected in fast.extra.iter().map(String::as_str).chain(["--test_env=CLAUDE_BIN"]) {
        assert!(has(&args, expected), "{expected} is missing from {args:?}");
    }
}

/// The table is the one description of the tags, so the parser holds its two halves to each other. A table without
/// tags still parses: a lane without an `integrationTag` needs none.
#[test]
fn the_parser_refuses_a_table_whose_lanes_and_tags_disagree() {
    fn refused(tags: &str, lanes: &str) -> String {
        let text = format!(r#"{{ "tags": [{tags}], "lanes": [{lanes}] }}"#);
        Lanes::parse(&text).expect_err("the table parses, and it must not")
    }
    let ui = r#"{ "name": "ui", "target": "//ui:ui_test", "extra": [], "integrationTag": "sample-integration-ui-flow" }"#;
    let fast = r#"{ "name": "fast", "target": "//...", "extra": [] }"#;
    let category = r#"{ "name": "sample-integration-ui", "axis": "category", "excludedFromBroadRuns": "ci", "description": "x" }"#;
    let unit = r#"{ "name": "sample-unit", "axis": "category", "description": "x" }"#;
    let flow = r#"{ "name": "sample-integration-ui-flow", "axis": "lane", "category": "sample-integration-ui", "description": "x" }"#;
    assert_eq!(
        refused(category, ui),
        "the lane ui selects by sample-integration-ui-flow, which the table describes as no lane tag"
    );
    assert_eq!(
        refused(&format!("{category}, {flow}"), fast),
        "the lane tag sample-integration-ui-flow selects no lane"
    );
    assert_eq!(
        refused(flow, ui),
        "the lane tag sample-integration-ui-flow names the category sample-integration-ui, which the table does not describe"
    );
    assert_eq!(
        refused(&format!("{category}, {unit}, {unit}"), fast),
        "the tag sample-unit is described twice"
    );
    let self_category = unit.replace(r#""description""#, r#""category": "sample-unit", "description""#);
    assert_eq!(
        refused(&self_category, fast),
        "the category sample-unit names a category of its own"
    );
    let excluded_flow = flow.replace(r#""description""#, r#""excludedFromBroadRuns": "ci", "description""#);
    assert_eq!(
        refused(&format!("{category}, {excluded_flow}"), ui),
        "the lane tag sample-integration-ui-flow carries an exclusion; its category sample-integration-ui carries it"
    );
    Lanes::parse(&format!(r#"{{ "lanes": [{fast}] }}"#)).expect("a table without tags parses");
}

/// `bazel.cmd` has no shebang (its first line is the `:<<"::CMDLITERAL"` heredoc trick), so `posix_spawn` rejects
/// it with ENOEXEC and a shell has to interpret it.
#[test]
fn the_shebangless_wrapper_goes_through_a_shell() {
    let args = ["test".to_owned(), "//p:t".to_owned()];
    assert_eq!(
        bazel_command(Path::new("/repo"), Platform::Darwin, &args),
        ["/bin/sh", "/repo/bazel.cmd", "test", "//p:t"]
    );
    assert_eq!(
        bazel_command(Path::new(r"C:\repo"), Platform::Windows, &args[..1]),
        ["cmd.exe", "/c", r"C:\repo\bazel.cmd", "test"]
    );
}

#[test]
fn wildcard_guards_keep_a_broad_run_safe() {
    let labels = |values: &[&str]| values.iter().map(ToString::to_string).collect::<Vec<_>>();
    // The hazard this closes: `//plugins/sample/...` without the lane's flags builds every non-test target and
    // launches real IDEs through IDE Starter. The value is the one `--lane fast` carries without its `fast-lane`
    // categories: a hand-spelled subtree is a broad local run too.
    assert_eq!(
        wildcard_guards(areas(), &labels(&["//plugins/sample/shared/core/..."])),
        [
            "--build_tests_only",
            "--test_tag_filters=-sample-integration-ui,-sample-integration-headless,-sample-property,-sample-own-package"
        ]
    );
    // A pattern rooted inside the integration tree is asking for exactly those tests.
    for label in [
        "//plugins/sample/tests/integration/headless/acp/...",
        "//plugins/sample/tests/integration/...",
    ] {
        assert_eq!(wildcard_guards(areas(), &labels(&[label])), Vec::<String>::new(), "{label}");
    }
    let mixed = wildcard_guards(
        areas(),
        &labels(&["//plugins/sample/tests/integration/...", "//plugins/sample/shared/core/..."]),
    );
    assert!(has(&mixed, "--build_tests_only"), "{mixed:?}");
    // An empty list is not "all integration": guarding it is the safe reading.
    assert_ne!(wildcard_guards(areas(), &[]), Vec::<String>::new());
}

/// An `--affected` run drops the exclusion of an own-package tag and keeps each other filter and flag.
#[test]
fn the_exclusion_of_an_own_package_tag_goes_away_alone() {
    assert_eq!(own_package_tags(areas()), ["sample-own-package"]);
    let flags = [
        "--build_tests_only".to_owned(),
        "--test_tag_filters=-sample-slow,-sample-own-package,sample-own-package-2".to_owned(),
    ];
    assert_eq!(
        without_tag_exclusions(&flags, &["sample-own-package"]),
        ["--build_tests_only", "--test_tag_filters=-sample-slow,sample-own-package-2"]
    );
    assert_eq!(
        without_tag_exclusions(&["--test_tag_filters=-sample-own-package".to_owned()], &["sample-own-package"]),
        ["--test_tag_filters="]
    );
}

/// A `fast-lane` category leaves only the fast lane: a directory run is how a caller runs what the default loop leaves out.
#[test]
fn a_directory_run_keeps_the_fast_lane_categories() {
    let fast_lane: Vec<&str> = lanes()
        .category_tags()
        .filter(|tag| tag.excluded_from_broad_runs == Some(BroadRunExclusion::FastLane))
        .map(|tag| tag.name.as_str())
        .collect();
    assert_eq!(fast_lane, ["sample-slow"]);
    let guards = wildcard_guards(areas(), &["//plugins/sample/backend/workflows/...".to_owned()]).join(" ");
    for tag in fast_lane {
        assert!(
            lane("fast").extra.join(" ").contains(&format!("-{tag}")),
            "the fast lane runs {tag}"
        );
        assert!(!guards.contains(tag), "a directory run excludes {tag}: {guards}");
    }
}

/// The guards are the areas' own tags, so a checkout without an area adds none.
#[test]
fn wildcard_guards_come_from_the_areas() {
    let labels = ["//plugins/sample/shared/core/...".to_owned()];
    assert_eq!(wildcard_guards(&Areas::default(), &labels), Vec::<String>::new());
}

/// Passthrough args land last and win, so this flag used to redirect the events away from the file the wrapper then
/// parsed, reported as INFRA on a run that had in fact passed.
#[test]
fn bep_override_adopts_the_callers_path() {
    let over = |values: &[&str]| bep_override(&values.iter().map(ToString::to_string).collect::<Vec<_>>());
    assert_eq!(over(&["--build_event_json_file=/tmp/mine.json"]).as_deref(), Some("/tmp/mine.json"));
    assert_eq!(
        over(&["--build_event_json_file", "/tmp/mine.json"]).as_deref(),
        Some("/tmp/mine.json")
    );
    // The last one wins, exactly as bazel resolves a repeated flag.
    assert_eq!(
        over(&["--build_event_json_file=/a", "--build_event_json_file=/b"]).as_deref(),
        Some("/b")
    );
    // Bazel's own disable spelling is not a path.
    assert_eq!(over(&["--build_event_json_file="]), None);
    assert_eq!(over(&["--test_arg=x"]), None);
    assert_eq!(over(&["--build_event_json_filex=/a"]), None);
    // A trailing flag with no value cannot name a file.
    assert_eq!(over(&["--build_event_json_file"]), None);
}

/// The table holds the keys of bt alone, so a key of another tool is refused as unknown.
#[test]
fn a_key_that_bt_does_not_read_is_refused() {
    let misspelled = Lanes::parse(r#"{ "laneWideModules": {}, "lanes": [] }"#).expect_err("an unknown key is refused");
    assert!(misspelled.contains("laneWideModules"), "{misspelled}");
}

#[test]
fn test_output_flag_and_passthrough_overrides_are_respected() {
    // Direct `--test_output` replaces the default `--test_output=summary`.
    let direct = build_bazel_args(&RunPlan {
        test_output: Some(TestOutput::All),
        ..base_plan(labelled("//p:t"))
    });
    assert!(has(&direct, "--test_output=all"), "{direct:?}");
    assert!(!has(&direct, "--test_output=summary"), "{direct:?}");

    // Passthrough `--test_output` omits `--test_output=summary` so bt never contradicts the caller.
    for passthrough in [
        vec!["--test_output=streamed".to_owned()],
        vec!["--test_output".to_owned(), "errors".to_owned()],
    ] {
        let args = build_bazel_args(&RunPlan {
            passthrough,
            ..base_plan(labelled("//p:t"))
        });
        assert!(!has(&args, "--test_output=summary"), "{args:?}");
    }

    assert_eq!(test_output_override(&["--test_output=all".to_owned()]), Some("all"));
    assert_eq!(
        test_output_override(&["--test_output".to_owned(), "streamed".to_owned()]),
        Some("streamed")
    );
    assert_eq!(test_output_override(&["--test_output=".to_owned()]), None);
    assert!(TestOutput::All.is_streaming());
    assert!(TestOutput::Streamed.is_streaming());
    assert!(!TestOutput::Summary.is_streaming());
    assert!(!TestOutput::Errors.is_streaming());
    assert!(TestOutput::parse("bogus").unwrap_err().contains("bogus"));
}

#[test]
fn a_passthrough_test_filter_disables_sharding() {
    for passthrough in [
        vec!["--test_filter=com.example.FooTest".to_owned()],
        vec!["--test_filter".to_owned(), "local_ahp_tests::".to_owned()],
    ] {
        let args = build_bazel_args(&RunPlan {
            passthrough,
            ..base_plan(labelled("//p:t"))
        });
        assert_eq!(strategies(&args), ["--test_sharding_strategy=disabled"], "{args:?}");
    }
    assert_eq!(test_filter_override(&["--test_filter=a".to_owned()]), Some("a"));
    assert_eq!(test_filter_override(&["--test_filter".to_owned(), "b".to_owned()]), Some("b"));
    assert_eq!(test_filter_override(&["--test_filter=".to_owned()]), None);
}

#[test]
fn default_local_test_jobs_scales_to_eighty_percent_of_host_cpus() {
    for (host_cpus, expected) in [
        (0, 1),
        (1, 1),
        (2, 1),
        (4, 3),
        (8, 6),
        (12, 9),
        (14, 11),
        (16, 12),
        (20, 16),
        (32, 25),
    ] {
        assert_eq!(default_local_test_jobs(host_cpus), expected, "host_cpus={host_cpus}");
    }
}

#[test]
fn multi_target_runs_cap_local_test_jobs_unless_overridden_or_ci() {
    let multi = Resolution {
        multi_target: true,
        ..labelled("//p/...")
    };
    let single = labelled("//p:t");

    let capped = build_bazel_args(&RunPlan {
        local_test_jobs: Some(default_local_test_jobs(20)),
        ..base_plan(multi.clone())
    });
    assert!(has(&capped, "--local_test_jobs=16"), "{capped:?}");

    // A single-target run leaves `--local_test_jobs` unset so a sharded target can use its own shards.
    let single_args = build_bazel_args(&RunPlan {
        local_test_jobs: Some(default_local_test_jobs(20)),
        ..base_plan(single)
    });
    assert!(
        !single_args.iter().any(|argument| argument.starts_with(LOCAL_TEST_JOBS_FLAG)),
        "{single_args:?}"
    );

    // An explicit `--local_test_jobs` or `--config=ci` in passthrough or extra suppresses the default cap.
    for flags in [
        vec!["--local_test_jobs=8".to_owned()],
        vec!["--local_test_jobs".to_owned(), "8".to_owned()],
        vec!["--config=ci".to_owned()],
        vec!["--config".to_owned(), "ci".to_owned()],
    ] {
        let via_passthrough = build_bazel_args(&RunPlan {
            local_test_jobs: Some(16),
            passthrough: flags.clone(),
            ..base_plan(multi.clone())
        });
        assert!(!has(&via_passthrough, "--local_test_jobs=16"), "{via_passthrough:?}");

        let via_extra = build_bazel_args(&RunPlan {
            local_test_jobs: Some(16),
            extra: flags,
            ..base_plan(multi.clone())
        });
        assert!(!has(&via_extra, "--local_test_jobs=16"), "{via_extra:?}");
    }

    // Leaving `local_test_jobs` unset (such as on CI) adds no flag.
    let ci_args = build_bazel_args(&RunPlan {
        local_test_jobs: None,
        ..base_plan(multi)
    });
    assert!(
        !ci_args.iter().any(|argument| argument.starts_with(LOCAL_TEST_JOBS_FLAG)),
        "{ci_args:?}"
    );
}

/// Several classes of one target go to the runner through `JB_TEST_FILTER`, in its `class:method` form, with no
/// `--test_filter` and in one shard.
#[test]
fn several_classes_of_one_target_run_through_the_class_list_of_the_runner() {
    let plan = RunPlan {
        resolution: Resolution {
            labels: vec!["//p:t".to_owned()],
            classes: vec!["a.B".to_owned(), "a.C#method".to_owned()],
            ..Resolution::default()
        },
        bep_path: "/tmp/bep.json".to_owned(),
        ..RunPlan::default()
    };
    let args = build_bazel_args(&plan);
    assert!(args.contains(&"--test_env=JB_TEST_FILTER=a.B;a.C:method".to_owned()), "{args:?}");
    assert!(args.contains(&"--test_sharding_strategy=disabled".to_owned()), "{args:?}");
    assert!(!args.iter().any(|arg| arg.starts_with("--test_filter")), "{args:?}");
    assert_eq!(class_list_env(&["x.Y".to_owned()]), "JB_TEST_FILTER=x.Y");

    let one = Resolution::classes_of_one_target(vec![
        Resolution {
            labels: vec!["//p:t".to_owned()],
            filter: Some("a.B".to_owned()),
            notes: vec!["first".to_owned()],
            ..Resolution::default()
        },
        Resolution {
            labels: vec!["//p:t".to_owned()],
            filter: Some("a.B".to_owned()),
            ..Resolution::default()
        },
    ]);
    assert_eq!((one.filter.as_deref(), one.classes.len(), one.notes.len()), (Some("a.B"), 0, 1));
    let two = Resolution::classes_of_one_target(vec![
        Resolution {
            labels: vec!["//p:t".to_owned()],
            filter: Some("a.B".to_owned()),
            ..Resolution::default()
        },
        Resolution {
            labels: vec!["//p:t".to_owned()],
            filter: Some("a.C#m".to_owned()),
            ..Resolution::default()
        },
    ]);
    assert_eq!(two.filter_text(), Some("a.B;a.C#m".to_owned()));
    assert_eq!((two.filter, two.classes), (None, vec!["a.B".to_owned(), "a.C#m".to_owned()]));
}

/// `--runs N` repeats each test N times without the test cache. One run adds nothing.
#[test]
fn a_repeated_run_passes_runs_per_test_without_the_test_cache() {
    let plan = RunPlan {
        resolution: Resolution {
            labels: vec!["//p:t".to_owned()],
            ..Resolution::default()
        },
        bep_path: "/tmp/bep.json".to_owned(),
        runs: Some(12),
        ..RunPlan::default()
    };
    let args = build_bazel_args(&plan);
    assert!(args.contains(&"--runs_per_test=12".to_owned()), "{args:?}");
    assert_eq!(args.iter().filter(|arg| *arg == "--cache_test_results=no").count(), 1, "{args:?}");
    let once = build_bazel_args(&RunPlan { runs: Some(1), ..plan });
    assert!(
        !once
            .iter()
            .any(|arg| arg.starts_with("--runs_per_test") || arg == "--cache_test_results=no"),
        "{once:?}"
    );
}
