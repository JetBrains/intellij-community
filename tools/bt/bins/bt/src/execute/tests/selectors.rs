//! Tests of the selectors and the lanes that a run resolves to a Bazel command.

use super::*;
use pretty_assertions::assert_eq;

#[test]
fn every_lane_dry_runs_to_a_concrete_target() {
    for spec in lanes().iter() {
        let outcome = run(&["--lane", &spec.name, "--dry-run"], &fake_air_tree());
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
        (&["plugins/air/shared/core", "--filter", "Foo"], "only valid with an explicit label"),
        (&["//plugins/air/...", "--filter", "a.b.C"], "only valid with an explicit label"),
        (&["FooTest", "BarTest"], "BarTest"),
        (&["FooTest", "--shards", "six"], "six"),
        (&["--lane", "fast", "--lane", "ui"], "--lane"),
    ];
    for (argv, message) in cases {
        let fake = fake_air_tree();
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

/// `--lane` narrows only a flow or a suite selector. Beside any other selector it is still a second mode.
#[test]
fn lane_beside_a_class_selector_is_still_refused() {
    let failure = refusal(execute(["AgentThreadIdentityTest", "--lane", "ui", "--dry-run"], &fake_air_tree()));
    assert!(failure.message.contains("mutually exclusive"), "{}", failure.message);
}

/// A flow selector reaches `execute` as its lane narrowed to the flow's suites, and `--lane` beside it settles a
/// two-lane flow instead of being a second mode.
#[test]
fn a_flow_selector_dry_runs_as_its_lane_and_lane_settles_it() {
    let fake = with_areas(FakeRuntime::with_tree(&flow_catalog_tree()));
    let settled = run(&["flow-manage-launch-preset", "--lane", "ui", "--dry-run"], &fake);
    assert_mentions(
        &settled.text,
        &[
            "label   //plugins/air/tests/integration/ui:ui_lane_test",
            "suite   AirManageLaunchPresetQuickStartGeneratedFlowUiTest (manage-launch-preset-quick-start, lane ui)",
            r"filter  include-classname=(^|.*\.)AirManageLaunchPresetQuickStartGeneratedFlowUiTest$",
            "--test_sharding_strategy=disabled",
        ],
    );
    assert!(!settled.text.contains("--test_filter"), "{}", settled.text);
    let ambiguous = refusal(execute(["flow-manage-launch-preset", "--dry-run"], &fake));
    assert_eq!(ambiguous.code, "affected_lanes_ambiguous");
    assert_eq!(fake.spawned(), Vec::<Vec<String>>::new());
}

/// A label outside plugins/air is not resolved at all, which is what makes the wrapper usable for any target.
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

/// The hazard this closes: `//plugins/air/...` without the lane's flags builds every non-test target and launches
/// real IDEs through IDE Starter, one keystroke from the safe command.
#[test]
fn a_hand_written_wildcard_gets_the_fast_lane_guards() {
    for (selector, label) in [
        ("plugins/air/shared/core", "//plugins/air/shared/core/..."),
        ("//plugins/air/...", "//plugins/air/..."),
    ] {
        assert_mentions(
            &dry_run(&[selector]),
            &[
                &format!("label   {label}"),
                "--build_tests_only",
                "--test_tag_filters=-air-integration-ui,-air-integration-headless",
                " -k ",
            ],
        );
    }
}

#[test]
fn a_directory_inside_the_integration_tree_keeps_its_tags() {
    let fake = fake_air_tree();
    fake.put(
        "plugins/air/tests/integration/headless/acp/BUILD.bazel",
        &build_bazel_text("acp_test"),
    );
    let text = run(&["plugins/air/tests/integration/headless/acp", "--dry-run"], &fake).text;
    assert_mentions(&text, &["label   //plugins/air/tests/integration/headless/acp/..."]);
    assert!(!text.contains("--test_tag_filters"), "{text}");
}

/// A run names one pattern for a directory under `community/` of the ultimate root.
#[test]
fn a_directory_under_community_runs_in_the_community_repository() {
    let fake = fake_air_tree();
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
    let fake = fake_air_tree();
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
    let fake = fake_air_tree();
    let failure = refusal(execute(["plugins/air/does/not/exist"], &fake));
    assert!(failure.message.contains("No such directory"), "{}", failure.message);
    assert_eq!(fake.spawned(), Vec::<Vec<String>>::new());
}
