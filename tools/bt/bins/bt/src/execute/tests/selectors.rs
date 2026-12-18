//! Tests of the selectors and the lanes that a run resolves to a Bazel command.

use super::*;
use pretty_assertions::assert_eq;

#[test]
fn every_lane_dry_runs_to_a_concrete_target() {
    for spec in lanes().iter() {
        let outcome = run(&["--lane", &spec.name, "--dry-run"], &fake_sample_tree());
        assert_eq!(outcome.exit_code, exit::GREEN, "lane {}", spec.name);
        assert!(outcome.text.contains(&spec.targets[0]), "lane {}:\n{}", spec.name, outcome.text);
    }
}

/// bt's own mode rules are pinned by their wording; the parse errors clap raises are pinned by the flag or the
/// value they name, since clap words those.
#[test]
fn the_invocation_modes_are_refused_when_they_conflict() {
    let cases: [(&[&str], &str); 9] = [
        (&["FooTest", "--lane", "fast"], "mutually exclusive"),
        (&["--lane", "nope"], "Unknown lane: nope"),
        // The same rule raw bazel has: a wildcard pattern and a test filter cannot be combined.
        (
            &["--lane", "fast", "--filter", "a.b.C"],
            "cannot be combined with the wildcard pattern",
        ),
        (&["FooTest", "--filter", "a.b.C"], "only valid with an explicit label"),
        (
            &["plugins/sample/shared/core", "--filter", "Foo"],
            "only valid with an explicit label",
        ),
        (&["//plugins/sample/...", "--filter", "a.b.C"], "only valid with an explicit label"),
        (&["FooTest", "BarTest"], "BarTest"),
        (&["FooTest", "--shards", "six"], "six"),
        (&["--lane", "fast", "--lane", "ui"], "--lane"),
    ];
    for (argv, message) in cases {
        let fake = fake_sample_tree();
        let failure = refusal(execute(argv, &fake));
        assert!(
            failure.message.contains(message),
            "{argv:?} refused with {:?}, want {message:?}",
            failure.message
        );
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(fake.spawned().is_empty(), "{argv:?} spawned before refusing");
    }
}

/// `--lane` beside a selector is a second mode, whatever the selector.
#[test]
fn lane_beside_a_class_selector_is_refused() {
    let failure = refusal(execute(
        ["AgentThreadIdentityTest", "--lane", "ui", "--dry-run"],
        &fake_sample_tree(),
    ));
    assert!(failure.message.contains("mutually exclusive"), "{}", failure.message);
}

/// A label outside plugins/sample is not resolved at all, which is what makes the wrapper usable for any target.
#[test]
fn an_external_label_with_a_filter_passes_both_through_untouched() {
    assert_mentions(
        &dry_run(&[
            "//tests/ideaProjectStructure:projectStructureTests_test",
            "--filter",
            "com.intellij.ideaProjectStructure.fast.KotlinFacetsConfigurationTest",
        ]),
        &[
            "label   //tests/ideaProjectStructure:projectStructureTests_test",
            "--test_filter=com.intellij.ideaProjectStructure.fast.KotlinFacetsConfigurationTest",
        ],
    );
}

/// The hazard this closes: `//plugins/sample/...` without the lane's flags builds every non-test target and launches
/// real IDEs through IDE Starter, one keystroke from the safe command.
#[test]
fn a_hand_written_wildcard_gets_the_fast_lane_guards() {
    for (selector, label) in [
        ("plugins/sample/shared/core", "//plugins/sample/shared/core/..."),
        ("//plugins/sample/...", "//plugins/sample/..."),
    ] {
        assert_mentions(
            &dry_run(&[selector]),
            &[
                &format!("label   {label}"),
                "--build_tests_only",
                "--test_tag_filters=-sample-integration-ui,-sample-integration-headless",
                " -k ",
            ],
        );
    }
}

#[test]
fn a_directory_inside_the_integration_tree_keeps_its_tags() {
    let fake = fake_sample_tree();
    fake.put(
        "plugins/sample/tests/integration/headless/acp/BUILD.bazel",
        &build_bazel_text("acp_test"),
    );
    let text = run(&["plugins/sample/tests/integration/headless/acp", "--dry-run"], &fake).text;
    assert_mentions(&text, &["label   //plugins/sample/tests/integration/headless/acp/..."]);
    assert!(!text.contains("--test_tag_filters"), "{text}");
}

/// A run names one pattern for a directory under `community/` of the ultimate root.
#[test]
fn a_directory_under_community_runs_in_the_community_repository() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    fake.put("community/tools/vm/BUILD.bazel", "");
    assert_mentions(
        &run(&["community/tools/vm", "--dry-run"], &fake).text,
        &["label   @community//tools/vm/..."],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

/// A run names the `@community` label for a label under `community/` of the ultimate root.
#[test]
fn a_label_under_community_runs_in_the_community_repository() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    assert_mentions(
        &run(&["//community/tools/bt/...", "--dry-run"], &fake).text,
        &["label   @community//tools/bt/..."],
    );
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
}

#[test]
fn the_all_lane_carries_no_extras_so_it_still_covers_integration() {
    let text = dry_run(&["--lane", "all"]);
    for forbidden in ["--test_tag_filters", "--build_tests_only"] {
        assert!(!text.contains(forbidden), "{text}");
    }
}

#[test]
fn a_directory_that_does_not_exist_fails_before_bazel_is_spawned() {
    let fake = fake_sample_tree();
    let failure = refusal(execute(["plugins/sample/does/not/exist"], &fake));
    assert!(failure.message.contains("No such directory"), "{}", failure.message);
    assert_eq!(fake.spawned(), Vec::<Vec<String>>::new());
}

#[test]
fn multiple_explicit_labels_run_with_keep_going_and_no_wildcard_guards() {
    let fake = fake_sample_tree();
    fake.put("community/MODULE.bazel", "");
    let text = run(
        &[
            "//a:test",
            "//a:clippy",
            "//community/tools/bt:bt_test",
            "//a:test",
            "@community//tools/bt:bt_test",
            "--dry-run",
        ],
        &fake,
    )
    .text;
    assert_mentions(
        &text,
        &[
            "label   //a:test (+2 more)",
            " -k ",
            "//a:test //a:clippy @community//tools/bt:bt_test",
        ],
    );
    assert!(!text.contains("--test_tag_filters"), "{text}");
    assert!(!text.contains("--build_tests_only"), "{text}");
    // Duplicates were removed.
    assert_eq!(text.matches("//a:test").count(), 2, "once in label line, once in argv:\n{text}");
}

#[test]
fn multiple_patterns_or_dirs_get_keep_going_and_wildcard_guards() {
    let patterns = dry_run(&["//plugins/sample/shared/core/...", "//plugins/sample/backend/..."]);
    assert_mentions(
        &patterns,
        &[
            "label   //plugins/sample/shared/core/... (+1 more)",
            " -k ",
            "--build_tests_only",
            "--test_tag_filters=-sample-integration-ui,-sample-integration-headless",
            "//plugins/sample/shared/core/... //plugins/sample/backend/...",
        ],
    );

    let fake = fake_sample_tree();
    fake.put("plugins/sample/backend/vcs/BUILD.bazel", "");
    let mixed = run(&["//a:test", "plugins/sample/backend/vcs", "--dry-run"], &fake).text;
    assert_mentions(
        &mixed,
        &[
            " -k ",
            "--build_tests_only",
            "--test_tag_filters=",
            "//a:test //plugins/sample/backend/vcs/...",
        ],
    );
}

#[test]
fn multiple_selectors_refuse_class_names_and_filters() {
    let cases: [(&[&str], &str); 6] = [
        (&["FooTest", "BarTest"], "BarTest"),
        (&["//a:a_test", "FooTest"], "FooTest"),
        (&["a.b.FooTest", "//a:a_test"], "a.b.FooTest"),
        (&["//a:a_test", "//b:b_test", "--filter", "a.b.C"], "multiple selectors"),
        (&["//a:a_test", "//b:b_test", "--test_filter", "contract"], "multiple selectors"),
        (&["//a:a_test", "//b:b_test", "--", "--test_filter=contract"], "multiple selectors"),
    ];
    for (argv, expected) in cases {
        let fake = fake_sample_tree();
        let failure = refusal(execute(argv, &fake));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(
            failure.message.contains(expected),
            "{argv:?} refused with {:?}, want {expected:?}",
            failure.message
        );
        assert!(fake.spawned().is_empty(), "{argv:?} spawned before refusing");
    }
}

#[test]
fn rust_libtest_filters_pass_through_and_disable_sharding() {
    for filter in ["local_ahp_tests::", "a::b::", "contract", "diagram_engine_"] {
        let text = dry_run(&["//plugins/sample/native:native_test", "--filter", filter]);
        assert_mentions(
            &text,
            &[
                &format!("filter  {filter}"),
                "--test_sharding_strategy=disabled",
                &format!("--test_filter={filter}"),
            ],
        );
    }
}
